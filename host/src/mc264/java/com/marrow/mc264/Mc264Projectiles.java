package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.SharedConstants;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.TagKey;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.CombatRules;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.MobCategory;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.entity.projectile.ProjectileUtil;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.BowItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe registry, sync-op / command handlers, and bytecode hook targets for
 * {@code MENB} custom projectiles ({@code ARROW}, {@code THROWN_WEAPON}, {@code FUSED_THROWN}),
 * {@code WorldWrite.explode}, {@code entity_set_invulnerable_time}, armor-piercing damage,
 * {@code MITX_FLAG_CAN_SWEEP}, attack-strength queries/resets, explicit {@code startUsingItem},
 * and skeleton {@link MarrowRangedItems.MarrowBowItem} AI compatibility.
 */
public final class Mc264Projectiles {
    record ArrowEntry(int defId, long typeHash, EntityType<MarrowArrowEntity> type, EntityBase base, McntExtDir.ProjectileExtraDef extra) {}
    record FusedEntry(int defId, long typeHash, EntityType<MarrowFusedThrownEntity> type, EntityBase base, McntExtDir.ProjectileExtraDef extra) {}

    private static final ConcurrentHashMap<Integer, ArrowEntry> ARROWS_BY_DEF = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, ArrowEntry> ARROWS_BY_HASH = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, FusedEntry> FUSED_BY_DEF = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, FusedEntry> FUSED_BY_HASH = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Float> ITEM_ARMOR_PIERCE = new ConcurrentHashMap<>();
    private static volatile int armorPierceItemCount;

    private static final class PendingArmorPierce {
        int victimId;
        float pct = -1.0f;
    }
    private static final ThreadLocal<PendingArmorPierce> PENDING_AP = ThreadLocal.withInitial(PendingArmorPierce::new);

    private Mc264Projectiles() {}

    static void reset() {
        ARROWS_BY_DEF.clear();
        ARROWS_BY_HASH.clear();
        FUSED_BY_DEF.clear();
        FUSED_BY_HASH.clear();
        ITEM_ARMOR_PIERCE.clear();
        armorPierceItemCount = 0;
        resetWatches();
    }

    static void registerItemArmorPierce(long itemHash, float pct) {
        if (itemHash != 0L && Float.isFinite(pct) && pct > 0.0f) {
            ITEM_ARMOR_PIERCE.put(Long.valueOf(itemHash), Float.valueOf(Math.min(1.0f, pct)));
            armorPierceItemCount = ITEM_ARMOR_PIERCE.size();
        }
    }

    static List<ArrowEntry> sortedArrowEntries() {
        if (ARROWS_BY_DEF.isEmpty()) return List.of();
        ArrayList<Integer> keys = new ArrayList<>(ARROWS_BY_DEF.keySet());
        Collections.sort(keys);
        ArrayList<ArrowEntry> out = new ArrayList<>(keys.size());
        for (Integer k : keys) {
            ArrowEntry e = ARROWS_BY_DEF.get(k);
            if (e != null) out.add(e);
        }
        return out;
    }

    static List<FusedEntry> sortedFusedEntries() {
        if (FUSED_BY_DEF.isEmpty()) return List.of();
        ArrayList<Integer> keys = new ArrayList<>(FUSED_BY_DEF.keySet());
        Collections.sort(keys);
        ArrayList<FusedEntry> out = new ArrayList<>(keys.size());
        for (Integer k : keys) {
            FusedEntry e = FUSED_BY_DEF.get(k);
            if (e != null) out.add(e);
        }
        return out;
    }

    static EntityType<?> register(McntDefs.EntityDef ed, Identifier parsed, HostCoreRuntime runtime) {
        EntityBase base = ed.base;
        long typeHash = Xxh64.hash(parsed.toString());
        McntExtDir.ProjectileExtraDef ex = runtime != null ? runtime.projExtra(typeHash) : null;
        if (ex == null) ex = McntExtDir.ProjectileExtraDef.DEFAULT;
        final McntExtDir.ProjectileExtraDef fex = ex;
        final int defId = ed.defId;
        float width = Float.isFinite(ed.width) && ed.width > 0.0f ? ed.width : 0.5f;
        float height = Float.isFinite(ed.height) && ed.height > 0.0f ? ed.height : 0.5f;
        int range = ed.trackingRange > 0 ? ed.trackingRange : 4;
        int interval = ed.updateInterval > 0 ? ed.updateInterval : 10;
        ResourceKey<EntityType<?>> key = ResourceKey.create(Registries.ENTITY_TYPE, parsed);

        if (base.isFusedThrown()) {
            EntityType.Builder<MarrowFusedThrownEntity> b = EntityType.Builder
                .<MarrowFusedThrownEntity>of((t, lvl) -> new MarrowFusedThrownEntity(t, lvl, defId, typeHash, base, fex), MobCategory.MISC)
                .sized(width, height).clientTrackingRange(range).updateInterval(interval);
            applyCommonFlags(b, ed.flags);
            EntityType<MarrowFusedThrownEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, buildNoDfu(b, key));
            FusedEntry entry = new FusedEntry(defId, typeHash, type, base, fex);
            FUSED_BY_DEF.put(Integer.valueOf(defId), entry);
            FUSED_BY_HASH.put(Long.valueOf(typeHash), entry);
            return type;
        }
        EntityType.Builder<MarrowArrowEntity> b = EntityType.Builder
            .<MarrowArrowEntity>of((t, lvl) -> new MarrowArrowEntity(t, lvl, defId, typeHash, base, fex), MobCategory.MISC)
            .sized(width, height).eyeHeight(height * 0.26f).clientTrackingRange(range).updateInterval(interval);
        applyCommonFlags(b, ed.flags);
        EntityType<MarrowArrowEntity> type = Registry.register(BuiltInRegistries.ENTITY_TYPE, key, buildNoDfu(b, key));
        ArrowEntry entry = new ArrowEntry(defId, typeHash, type, base, fex);
        ARROWS_BY_DEF.put(Integer.valueOf(defId), entry);
        ARROWS_BY_HASH.put(Long.valueOf(typeHash), entry);
        return type;
    }

    private static void applyCommonFlags(EntityType.Builder<?> b, int flags) {
        if ((flags & McntDefs.ENT_FIRE_IMMUNE) != 0) b.fireImmune();
        if ((flags & McntDefs.ENT_SUMMONABLE) == 0) b.noSummon();
        if ((flags & McntDefs.ENT_SAVEABLE) == 0) b.noSave();
    }

    static <T extends Entity> EntityType<T> buildNoDfu(EntityType.Builder<T> b, ResourceKey<EntityType<?>> key) {
        boolean prev = SharedConstants.CHECK_DATA_FIXER_SCHEMA;
        SharedConstants.CHECK_DATA_FIXER_SCHEMA = false;
        try {
            return b.build(key);
        } finally {
            SharedConstants.CHECK_DATA_FIXER_SCHEMA = prev;
        }
    }

    static MarrowArrowEntity createArrowByTypeHash(
        long typeHash, Level level, double x, double y, double z, ItemStack ammo, ItemStack weapon
    ) {
        ArrowEntry e = ARROWS_BY_HASH.get(Long.valueOf(typeHash));
        if (e == null || level == null) return null;
        return new MarrowArrowEntity(e.type(), x, y, z, level, ammo, weapon, e.defId(), e.typeHash(), e.base(), e.extra());
    }

    static Holder<DamageType> resolveDamageType(MinecraftServer srv, long dtHash) {
        if (srv == null || dtHash == 0L) return null;
        Optional<Registry<DamageType>> regOpt = srv.registryAccess().lookup(Registries.DAMAGE_TYPE);
        if (regOpt.isEmpty()) return null;
        Registry<DamageType> reg = regOpt.get();
        for (var entry : reg.entrySet()) {
            if (Xxh64.hash(entry.getKey().identifier().toString()) == dtHash) {
                return reg.getOrThrow(entry.getKey());
            }
        }
        return null;
    }

    static Vec3 reflectVelocity(Vec3 v, Direction face, float restitution) {
        float r = Float.isFinite(restitution) ? Math.clamp(restitution, 0.0f, 1.0f) : 0.5f;
        double damp = 0.8d;
        return switch (face.getAxis()) {
            case X -> new Vec3(-v.x * r, v.y * damp, v.z * damp);
            case Y -> new Vec3(v.x * damp, -v.y * r, v.z * damp);
            case Z -> new Vec3(v.x * damp, v.y * damp, -v.z * r);
        };
    }

    // -----------------------------------------------------------------------
    // .ProjectileEvent dispatch helpers
    // -----------------------------------------------------------------------

    static HostCoreRuntime.ProjectileEventResult dispatchArrowEvent(
        MarrowArrowEntity proj, ServerLevel sl, int kind, int face, Entity target,
        Vec3 pos, int bx, int by, int bz, int blockStateId, float damage
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.runtime().hasActiveExtHooks()) {
            return new HostCoreRuntime.ProjectileEventResult(false, damage);
        }
        int flags = (proj.isInGroundPublic() ? CombatEntityCodec.PROJ_EV_FLAG_IN_GROUND : 0)
            | (proj.isInWater() ? CombatEntityCodec.PROJ_EV_FLAG_IN_WATER : 0)
            | (proj.isCritArrow() ? CombatEntityCodec.PROJ_EV_FLAG_CRIT : 0)
            | (proj.isReturning() ? CombatEntityCodec.PROJ_EV_FLAG_RETURNING : 0)
            | (proj.isOnFire() ? CombatEntityCodec.PROJ_EV_FLAG_ON_FIRE : 0);
        return dispatchCommon(ad, sl, proj, proj.defId(), proj.typeHash(), kind, face, flags,
            proj.getOwner(), target, proj.getPickupItemStackOrigin(), proj.getWeaponItem(),
            pos, bx, by, bz, blockStateId, damage);
    }

    static HostCoreRuntime.ProjectileEventResult dispatchFusedEvent(
        MarrowFusedThrownEntity proj, ServerLevel sl, int kind, int face, Entity target,
        Vec3 pos, int bx, int by, int bz, int blockStateId, float damage
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.runtime().hasActiveExtHooks()) {
            return new HostCoreRuntime.ProjectileEventResult(false, damage);
        }
        return dispatchThrowableEvent(ad, sl, proj, proj.defId(), proj.typeHash(), kind, face, target,
            pos, bx, by, bz, blockStateId, damage);
    }

    static HostCoreRuntime.ProjectileEventResult dispatchThrownItemEvent(
        MarrowThrownItemEntity proj, ServerLevel sl, int kind, int face, Entity target,
        Vec3 pos, int bx, int by, int bz, int blockStateId, float damage
    ) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.runtime().hasActiveExtHooks()) {
            return new HostCoreRuntime.ProjectileEventResult(false, damage);
        }
        return dispatchThrowableEvent(ad, sl, proj, proj.defId(), proj.typeHash(), kind, face, target,
            pos, bx, by, bz, blockStateId, damage);
    }

    private static HostCoreRuntime.ProjectileEventResult dispatchThrowableEvent(
        Mc264Adapter ad, ServerLevel sl, ThrowableItemProjectile proj, int defId, long typeHash,
        int kind, int face, Entity target, Vec3 pos, int bx, int by, int bz, int blockStateId, float damage
    ) {
        int flags = (proj.onGround() ? CombatEntityCodec.PROJ_EV_FLAG_IN_GROUND : 0)
            | (proj.isInWater() ? CombatEntityCodec.PROJ_EV_FLAG_IN_WATER : 0)
            | (proj.isOnFire() ? CombatEntityCodec.PROJ_EV_FLAG_ON_FIRE : 0);
        Vec3 loc = pos != null ? pos : proj.position();
        return dispatchCommon(ad, sl, proj, defId, typeHash, kind, face, flags,
            proj.getOwner(), target, proj.getItem(), null,
            loc, bx, by, bz, blockStateId, damage);
    }

    private static HostCoreRuntime.ProjectileEventResult dispatchCommon(
        Mc264Adapter ad, ServerLevel sl, Entity proj, int defId, long typeHash,
        int kind, int face, int flags, Entity owner, Entity target,
        ItemStack item, ItemStack weapon, Vec3 pos, int bx, int by, int bz, int blockStateId, float damage
    ) {
        long ih = 0L;
        int im = 0;
        if (item != null && !item.isEmpty()) {
            ih = Mc264PortBeOps.itemHashOf(item.getItem());
            if (!item.getComponentsPatch().isEmpty()) {
                int m = ad.internItemStackMeta(item);
                if (m != ComponentInternBridge.META_ID_INVALID) im = m;
            }
        }
        long wh = 0L;
        int wm = 0;
        if (weapon != null && !weapon.isEmpty()) {
            wh = Mc264PortBeOps.itemHashOf(weapon.getItem());
            if (!weapon.getComponentsPatch().isEmpty()) {
                int m = ad.internItemStackMeta(weapon);
                if (m != ComponentInternBridge.META_ID_INVALID) wm = m;
            }
        }
        return ad.runtime().dispatchProjectileEvent(
            kind, face, flags, Mc264Adapter.dimensionId(sl),
            Mc264Adapter.liveEntityId(proj.getId()), damage,
            owner != null ? Mc264Adapter.liveEntityId(owner.getId()) : 0L,
            target != null ? Mc264Adapter.liveEntityId(target.getId()) : 0L,
            typeHash, ih, im, defId,
            pos.x, pos.y, pos.z, bx, by, bz, blockStateId, proj.tickCount,
            wh, wm);
    }

    // -----------------------------------------------------------------------
    // Sync ops (502..505) & queued CMD_PLAYER_OP handlers (28..30)
    // -----------------------------------------------------------------------

    static int syncSpawnProjectileEx(MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.PROJ_SPAWN_SPEC_BYTES || outCap < 8) return -2;
        PlayerOpsCodec.putLe64(out, 0, 0L);
        if (srv == null || !srv.isSameThread() || ad == null) return 8;
        int defId = PlayerOpsCodec.le32(in, 0);
        int dim = PlayerOpsCodec.le32(in, 4);
        long typeHash = PlayerOpsCodec.le64(in, 8);
        long ownerBits = PlayerOpsCodec.le64(in, 16);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 32));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 40));
        double vx = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 48));
        double vy = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 56));
        double vz = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 64));
        long itemHash = PlayerOpsCodec.le64(in, 72);
        long weaponHash = PlayerOpsCodec.le64(in, 80);
        long dtHash = PlayerOpsCodec.le64(in, 88);
        int metaId = PlayerOpsCodec.le32(in, 96);
        int weaponMetaId = PlayerOpsCodec.le32(in, 100);
        float inaccuracy = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 104));
        float baseDmg = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 108));
        float waterInertia = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 112));
        int pierce = in[116] & 0xFF;
        int pickup = in[117] & 0xFF;
        int loyalty = in[118] & 0xFF;
        int flags = in[119] & 0xFF;
        int fireSecs = PlayerOpsCodec.le16(in, 120);
        int fuseTicks = PlayerOpsCodec.le16(in, 122);
        float armorPierce = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 124));

        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)
            || !Float.isFinite(inaccuracy) || inaccuracy < 0.0f
            || !Float.isFinite(baseDmg) || baseDmg < 0.0f
            || !Float.isFinite(waterInertia) || waterInertia < 0.0f || waterInertia > 1.0f
            || !Float.isFinite(armorPierce) || armorPierce < 0.0f || armorPierce > 1.0f
            || pierce > 127 || pickup > 2 || (flags & ~CombatEntityCodec.PROJ_SPAWN_FLAGS_MASK) != 0) {
            return 8;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return 8;
        Entity owner = ownerBits != 0L ? ad.resolveTargetEntity(srv, ownerBits, (int) ownerBits) : null;
        boolean addOwnerMovement = (flags & CombatEntityCodec.PROJ_SPAWN_ADD_OWNER_MOVEMENT) != 0;
        ItemStack itemStack = buildOptionalStack(ad, itemHash, metaId, "PROJ_SPAWN_ITEM");
        ItemStack weaponStack = buildOptionalStack(ad, weaponHash, weaponMetaId, "PROJ_SPAWN_WEAPON");

        ArrowEntry ae = typeHash != 0L ? ARROWS_BY_HASH.get(Long.valueOf(typeHash)) : ARROWS_BY_DEF.get(Integer.valueOf(defId));
        if (ae != null) {
            MarrowArrowEntity ent = new MarrowArrowEntity(
                ae.type(), x, y, z, lvl, itemStack, weaponStack, ae.defId(), ae.typeHash(), ae.base(), ae.extra());
            if (owner != null) ent.setOwner(owner);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_USE_DEF_DAMAGE) == 0) ent.setBaseDamage(baseDmg);
            if (waterInertia > 0.0f) ent.setWaterInertia(waterInertia);
            if (dtHash != 0L) ent.setDamageTypeHash(dtHash);
            if (pierce > 0) ent.setPierceLevelSafe((byte) pierce);
            ent.pickup = AbstractArrow.Pickup.byOrdinal(pickup);
            if (loyalty > 0) ent.setLoyaltyLevel(loyalty);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_CRIT) != 0) ent.setCritArrow(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_NO_PHYSICS) != 0) ent.setNoPhysics(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_NO_GRAVITY) != 0) ent.setNoGravity(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_RETURNING) != 0) ent.setReturning(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_TICK_HOOK) != 0) ent.setTickHook(true);
            if (fireSecs > 0) ent.igniteForSeconds(fireSecs);
            if (armorPierce > 0.0f) ent.setArmorPiercePct(armorPierce);
            applyVelocity(ent, vx, vy, vz, inaccuracy, owner, addOwnerMovement);
            if (lvl.addFreshEntity(ent)) {
                PlayerOpsCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(ent.getId()));
            }
            return 8;
        }

        FusedEntry fe = typeHash != 0L ? FUSED_BY_HASH.get(Long.valueOf(typeHash)) : FUSED_BY_DEF.get(Integer.valueOf(defId));
        if (fe != null) {
            ItemStack st = itemStack;
            if (st == null || st.isEmpty()) {
                Item defIt = Mc264ThrownItem.resolveItem(fe.base().defaultItemHash);
                st = new ItemStack((defIt != null && defIt != Items.AIR) ? defIt : Items.TNT);
            }
            MarrowFusedThrownEntity ent = new MarrowFusedThrownEntity(
                fe.type(), x, y, z, lvl, st, fe.defId(), fe.typeHash(), fe.base(), fe.extra());
            if (owner != null) ent.setOwner(owner);
            if (fuseTicks > 0) ent.setFuseTicks(fuseTicks);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_NO_GRAVITY) != 0) ent.setNoGravity(true);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_TICK_HOOK) != 0) ent.setTickHook(true);
            if (fireSecs > 0) ent.igniteForSeconds(fireSecs);
            applyVelocity(ent, vx, vy, vz, inaccuracy, owner, addOwnerMovement);
            if (lvl.addFreshEntity(ent)) {
                PlayerOpsCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(ent.getId()));
            }
            return 8;
        }

        Mc264ThrownItem.Entry te = Mc264ThrownItem.find(typeHash, defId);
        if (te != null) {
            ItemStack st = itemStack;
            if (st == null || st.isEmpty()) {
                Item defIt = Mc264ThrownItem.resolveItem(te.base().defaultItemHash);
                st = new ItemStack((defIt != null && defIt != Items.AIR) ? defIt : Items.SNOWBALL);
            }
            MarrowThrownItemEntity ent = new MarrowThrownItemEntity(
                te.type(), x, y, z, lvl, st, te.defId(), te.typeHash(), te.base());
            if (owner != null) ent.setOwner(owner);
            if ((flags & CombatEntityCodec.PROJ_SPAWN_NO_GRAVITY) != 0) ent.setNoGravity(true);
            if (fireSecs > 0) ent.igniteForSeconds(fireSecs);
            applyVelocity(ent, vx, vy, vz, inaccuracy, owner, addOwnerMovement);
            if (lvl.addFreshEntity(ent)) {
                PlayerOpsCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(ent.getId()));
            }
            return 8;
        }
        return 8;
    }

    private static ItemStack buildOptionalStack(Mc264Adapter ad, long hash, int metaId, String diag) {
        if (hash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) return null;
        Item it = ad.resolveItemByHash(hash);
        if (it == null || it == Items.AIR) return null;
        return ad.buildItemStack(it, hash, 1, metaId, diag);
    }

    static void applyVelocity(
        Projectile proj, double vx, double vy, double vz, float inaccuracy,
        Entity owner, boolean addOwnerMovement
    ) {
        double speed = Math.sqrt(vx * vx + vy * vy + vz * vz);
        if (speed > 1e-6d) {
            proj.shoot(vx, vy, vz, (float) Math.min(speed, 16.0d), inaccuracy);
        } else {
            proj.setDeltaMovement(Vec3.ZERO);
        }
        if (addOwnerMovement && owner != null) {
            addOwnerKnownMovement(proj, owner);
        }
    }

    /**
     * Computes the finite owner-movement offset matching {@code 26.4.1}
     * {@link Projectile#shootFromRotation}: {@code x} and {@code z} always, {@code y} only when
     * {@code !onGround}. Non-finite components become {@code 0.0}.
     */
    static Vec3 ownerMovementDelta(Vec3 known, boolean onGround) {
        if (known == null) return Vec3.ZERO;
        double mx = Double.isFinite(known.x) ? known.x : 0.0d;
        double my = (!onGround && Double.isFinite(known.y)) ? known.y : 0.0d;
        double mz = Double.isFinite(known.z) ? known.z : 0.0d;
        return (mx == 0.0d && my == 0.0d && mz == 0.0d) ? Vec3.ZERO : new Vec3(mx, my, mz);
    }

    static void addOwnerKnownMovement(Projectile proj, Entity owner) {
        if (proj == null || owner == null) return;
        Vec3 delta = ownerMovementDelta(owner.getKnownMovement(), owner.onGround());
        if (delta == Vec3.ZERO) return;
        Vec3 cur = proj.getDeltaMovement();
        if (cur == null) return;
        double dx = Double.isFinite(cur.x + delta.x) ? delta.x : 0.0d;
        double dy = Double.isFinite(cur.y + delta.y) ? delta.y : 0.0d;
        double dz = Double.isFinite(cur.z + delta.z) ? delta.z : 0.0d;
        if (dx != 0.0d || dy != 0.0d || dz != 0.0d) {
            proj.addDeltaMovement(dx, dy, dz);
        }
    }

    static int syncProjectileSetState(MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.PROJ_SET_STATE_BYTES || outCap < 1) return -2;
        out[0] = 0;
        if (srv == null || !srv.isSameThread() || ad == null) return 1;
        long eid = PlayerOpsCodec.le64(in, 0);
        int mask = PlayerOpsCodec.le32(in, 8);
        int flags = PlayerOpsCodec.le32(in, 12);
        double vx = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double vy = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        double vz = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 32));
        long carryBits = PlayerOpsCodec.le64(in, 40);
        if (eid == 0L || mask == 0 || (mask & ~CombatEntityCodec.PROJ_STATE_MASK) != 0
            || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
            return 1;
        }
        Entity e = ad.resolveTargetEntity(srv, eid, (int) eid);
        if (!(e instanceof Projectile)) return 1;
        if ((mask & CombatEntityCodec.PROJ_STATE_NO_PHYSICS) != 0) {
            boolean on = (flags & CombatEntityCodec.PROJ_STATE_NO_PHYSICS) != 0;
            if (e instanceof AbstractArrow aa) aa.setNoPhysics(on);
            else e.noPhysics = on;
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_NO_GRAVITY) != 0) {
            e.setNoGravity((flags & CombatEntityCodec.PROJ_STATE_NO_GRAVITY) != 0);
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_CRIT) != 0 && e instanceof AbstractArrow aa) {
            aa.setCritArrow((flags & CombatEntityCodec.PROJ_STATE_CRIT) != 0);
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_IN_GROUND) != 0 && e instanceof MarrowArrowEntity ma) {
            ma.setInGroundPublic((flags & CombatEntityCodec.PROJ_STATE_IN_GROUND) != 0);
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_RETURNING) != 0 && e instanceof MarrowArrowEntity ma) {
            ma.setReturning((flags & CombatEntityCodec.PROJ_STATE_RETURNING) != 0);
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_VELOCITY) != 0) {
            e.setDeltaMovement(Math.clamp(vx, -16.0d, 16.0d), Math.clamp(vy, -16.0d, 16.0d), Math.clamp(vz, -16.0d, 16.0d));
            e.needsSync = true;
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_BOUNCE) != 0) {
            if (e instanceof MarrowArrowEntity ma) ma.requestBounce();
            else if (e instanceof MarrowFusedThrownEntity mf) mf.requestBounce();
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_CARRY_ENTITY) != 0) {
            if (carryBits == 0L) {
                e.ejectPassengers();
            } else {
                Entity cargo = ad.resolveTargetEntity(srv, carryBits, (int) carryBits);
                if (cargo != null && cargo != e && cargo.level() == e.level() && !(cargo instanceof ServerPlayer)) {
                    cargo.startRiding(e, true, false);
                }
            }
        }
        if ((mask & CombatEntityCodec.PROJ_STATE_DISCARD) != 0) {
            e.ejectPassengers();
            e.discard();
        }
        out[0] = 1;
        return 1;
    }

    static int syncPlayerAttackStrength(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 8 || outCap < 4) return -2;
        int pid = PlayerOpsCodec.le32(in, 0);
        float adj = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 4));
        float val = 0.0f;
        if (srv != null && pid != 0 && Float.isFinite(adj)) {
            ServerPlayer sp = findPlayer(srv, pid);
            if (sp != null) {
                val = sp.getAttackStrengthScale(adj);
            }
        }
        PlayerOpsCodec.putLe32(out, 0, Float.floatToRawIntBits(val));
        return 4;
    }

    static int syncPlayerStartUsingItem(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != 8 || outCap < 1) return -2;
        out[0] = 0;
        if (srv == null || !srv.isSameThread()) return 1;
        int pid = PlayerOpsCodec.le32(in, 0);
        int hand = in[4] & 0xFF;
        ServerPlayer sp = findPlayer(srv, pid);
        if (sp == null) return 1;
        if (hand == CombatEntityCodec.USE_HAND_STOP) {
            sp.stopUsingItem();
            out[0] = 1;
        } else if (hand == CombatEntityCodec.USE_HAND_MAIN) {
            sp.startUsingItem(InteractionHand.MAIN_HAND);
            out[0] = 1;
        } else if (hand == CombatEntityCodec.USE_HAND_OFF) {
            sp.startUsingItem(InteractionHand.OFF_HAND);
            out[0] = 1;
        }
        return 1;
    }

    private static ServerPlayer findPlayer(MinecraftServer srv, int mcId) {
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp.getId() == mcId) return sp;
        }
        return null;
    }

    static boolean handleSetInvulnTime(MinecraftServer srv, Mc264Adapter ad, byte[] payload, int off, int len) {
        if (srv == null || ad == null || len != CombatEntityCodec.SET_INVULN_CMD_BYTES) return false;
        long eid = PlayerOpsCodec.le64(payload, off + 8);
        int ticks = Math.clamp(PlayerOpsCodec.le32(payload, off + 16), 0, 6000);
        Entity e = ad.resolveTargetEntity(srv, eid, (int) eid);
        if (e == null) return true;
        applyInvulnTime(e, ticks);
        return true;
    }

    static void applyInvulnTime(Entity e, int ticks) {
        if (e instanceof LivingEntity le) {
            le.damageCooldownTime = ticks;
        } else {
            e.setInvulnerableTime(ticks);
        }
    }

    // -----------------------------------------------------------------------
    // Armor-pierce, sweep, and skeleton bow AI hook callbacks
    // -----------------------------------------------------------------------

    static void stageArmorPierce(int victimId, float pct) {
        PendingArmorPierce p = PENDING_AP.get();
        p.victimId = victimId;
        p.pct = (Float.isFinite(pct) && pct >= 0.0f && pct <= 1.0f) ? pct : -1.0f;
    }

    static void clearArmorPierce(int victimId) {
        PendingArmorPierce p = PENDING_AP.get();
        if (p.victimId == victimId) {
            p.victimId = 0;
            p.pct = -1.0f;
        }
    }

    /** {@code LivingEntity.getDamageAfterArmorAbsorb} redirectInvoke on {@code CombatRules.getDamageAfterAbsorb}. */
    public static float applyArmorPierceAbsorb(
        LivingEntity victim, float amount, DamageSource source, float armor, float toughness
    ) {
        float pct = -1.0f;
        PendingArmorPierce p = PENDING_AP.get();
        if (victim != null && p.victimId == victim.getId() && p.pct >= 0.0f) {
            pct = p.pct;
            p.victimId = 0;
            p.pct = -1.0f;
        } else if (source != null) {
            if (source.getDirectEntity() instanceof MarrowArrowEntity ma && ma.armorPiercePct() > 0.0f) {
                pct = ma.armorPiercePct();
            } else if (armorPierceItemCount != 0) {
                ItemStack w = source.getWeaponItem();
                if (w != null && !w.isEmpty()) {
                    Float f = ITEM_ARMOR_PIERCE.get(Long.valueOf(Mc264PortBeOps.itemHashOf(w.getItem())));
                    if (f != null) pct = f.floatValue();
                }
            }
        }
        if (pct <= 0.0f || amount <= 0.0f) {
            return CombatRules.getDamageAfterAbsorb(victim, amount, source, armor, toughness);
        }
        return splitArmorPierce(victim, amount, source, armor, toughness, Math.min(1.0f, pct));
    }

    static float splitArmorPierce(
        LivingEntity victim, float amount, DamageSource source, float armor, float toughness, float pct
    ) {
        if (pct >= 1.0f) return amount;
        float piercing = amount * pct;
        float normal = amount - piercing;
        return CombatRules.getDamageAfterAbsorb(victim, normal, source, armor, toughness) + piercing;
    }

    /** {@code Player.isSweepAttack} redirectInvoke on {@code ItemStack.is(TagKey)}. */
    public static boolean canItemSweep(ItemStack stack, TagKey<Item> tag) {
        if (stack == null || stack.isEmpty()) return false;
        if (stack.is(tag)) return true;
        Item it = stack.getItem();
        if (it instanceof MarrowItem mi) return mi.isCanSweep();
        if (it instanceof MarrowRangedItems.HashedMarrowItem hm) return hm.marrowCanSweep();
        return false;
    }

    /** Redirect for {@code ProjectileUtil.getWeaponHoldingHand} in skeleton bow AI. */
    public static InteractionHand getBowHoldingHand(LivingEntity entity, Item expected) {
        if (expected == Items.BOW && entity != null) {
            if (entity.getMainHandItem().getItem() instanceof BowItem) return InteractionHand.MAIN_HAND;
            if (entity.getOffhandItem().getItem() instanceof BowItem) return InteractionHand.OFF_HAND;
        }
        return ProjectileUtil.getWeaponHoldingHand(entity, expected);
    }

    /** Redirect for {@code ItemStack.is(Object)} in {@code AbstractSkeleton.reassessWeaponGoal}. */
    public static boolean isBowStack(ItemStack stack, Object expected) {
        if (stack == null || stack.isEmpty()) return false;
        if (expected == Items.BOW && stack.getItem() instanceof MarrowRangedItems.MarrowBowItem) return true;
        return expected instanceof Item it && stack.is(it);
    }

    /** {@code AbstractSkeleton.canUseNonMeleeWeapon} tailFilterReturn. */
    public static boolean filterCanUseNonMeleeWeapon(boolean orig, ItemStack stack) {
        return orig || (stack != null && stack.getItem() instanceof MarrowRangedItems.MarrowBowItem);
    }

    /** {@code RangedBowAttackGoal.isHoldingBow} tailFilterReturn. */
    public static boolean filterIsHoldingBow(boolean orig, Monster mob) {
        if (orig || mob == null) return orig;
        return mob.getMainHandItem().getItem() instanceof MarrowRangedItems.MarrowBowItem
            || mob.getOffhandItem().getItem() instanceof MarrowRangedItems.MarrowBowItem;
    }

    // -----------------------------------------------------------------------
    // WorldWrite.projectile_watch (SYNC_OP_PROJECTILE_WATCH) & Projectile.onHit (#1643)
    // -----------------------------------------------------------------------

    private record WatchSnapshot(
        long seq,
        long packEpoch,
        int registrySize,
        ReferenceOpenHashSet<EntityType<?>> types
    ) {}

    private static final WatchSnapshot EMPTY_WATCH_SNAPSHOT =
        new WatchSnapshot(-1L, -1L, -1, new ReferenceOpenHashSet<>(0));
    private static final Object WATCH_LOCK = new Object();
    private static final Int2ObjectOpenHashMap<long[]> WATCH_BY_SLOT = new Int2ObjectOpenHashMap<>();
    private static int totalWatchEntries;
    private static volatile long watchSeq;
    private static volatile boolean hasWatchedProjectiles;
    private static volatile WatchSnapshot watchSnapshot = EMPTY_WATCH_SNAPSHOT;

    /** Clears all per-slot watched projectile {@link EntityType} sets (pack swap, world load, server stop, uninstall). */
    static void resetWatches() {
        if (!hasWatchedProjectiles && watchSnapshot == EMPTY_WATCH_SNAPSHOT) {
            return;
        }
        synchronized (WATCH_LOCK) {
            WATCH_BY_SLOT.clear();
            totalWatchEntries = 0;
            hasWatchedProjectiles = false;
            watchSeq++;
            watchSnapshot = EMPTY_WATCH_SNAPSHOT;
        }
    }

    /** Clears a single mod slot's watched projectile {@link EntityType} set (slot clear {@code 133}). */
    static void clearWatchSlot(int slot) {
        if (!hasWatchedProjectiles) {
            return;
        }
        synchronized (WATCH_LOCK) {
            long[] prev = WATCH_BY_SLOT.remove(slot);
            if (prev == null) {
                return;
            }
            totalWatchEntries = Math.max(0, totalWatchEntries - prev.length);
            hasWatchedProjectiles = totalWatchEntries > 0;
            watchSeq++;
            if (!hasWatchedProjectiles) {
                watchSnapshot = EMPTY_WATCH_SNAPSHOT;
            }
        }
    }

    /** Returns {@code true} when at least one slot has a non-empty projectile watch set (for tests). */
    static boolean hasWatchedProjectiles() {
        return hasWatchedProjectiles;
    }

    /** Returns the total number of {@code (slot, typeHash)} watch entries across all slots (for tests). */
    static int totalWatchEntries() {
        synchronized (WATCH_LOCK) {
            return totalWatchEntries;
        }
    }

    /**
     * Replaces {@code slot}'s watched projectile {@link EntityType} hashes. Empty clears. Rejects
     * {@code 0}, duplicates, {@code > 64} per slot, and {@code > 512} global entries without
     * modifying the slot's prior valid set.
     */
    static boolean setProjectileWatch(int slot, long[] hashes) {
        if (slot < 0 || hashes == null || hashes.length > CombatEntityCodec.PROJECTILE_WATCH_MAX_PER_SLOT) {
            return false;
        }
        int n = hashes.length;
        for (int i = 0; i < n; i++) {
            long h = hashes[i];
            if (h == 0L) {
                return false;
            }
            for (int j = 0; j < i; j++) {
                if (hashes[j] == h) {
                    return false;
                }
            }
        }
        synchronized (WATCH_LOCK) {
            long[] prev = WATCH_BY_SLOT.get(slot);
            int prevLen = prev != null ? prev.length : 0;
            int nextTotal = totalWatchEntries - prevLen + n;
            if (nextTotal > CombatEntityCodec.PROJECTILE_WATCH_MAX_GLOBAL) {
                return false;
            }
            if (n == 0) {
                if (prev == null) {
                    return true;
                }
                WATCH_BY_SLOT.remove(slot);
            } else {
                WATCH_BY_SLOT.put(slot, hashes.clone());
            }
            totalWatchEntries = nextTotal;
            hasWatchedProjectiles = nextTotal > 0;
            watchSeq++;
            if (!hasWatchedProjectiles) {
                watchSnapshot = EMPTY_WATCH_SNAPSHOT;
            }
            return true;
        }
    }

    private static WatchSnapshot currentWatchSnapshot(long packEpoch) {
        long seq = watchSeq;
        int regSize = BuiltInRegistries.ENTITY_TYPE.size();
        WatchSnapshot cur = watchSnapshot;
        if (cur.seq == seq && cur.packEpoch == packEpoch && cur.registrySize == regSize) {
            return cur;
        }
        synchronized (WATCH_LOCK) {
            seq = watchSeq;
            regSize = BuiltInRegistries.ENTITY_TYPE.size();
            cur = watchSnapshot;
            if (cur.seq == seq && cur.packEpoch == packEpoch && cur.registrySize == regSize) {
                return cur;
            }
            if (WATCH_BY_SLOT.isEmpty()) {
                WatchSnapshot empty = new WatchSnapshot(seq, packEpoch, regSize, new ReferenceOpenHashSet<>(0));
                watchSnapshot = empty;
                return empty;
            }
            LongOpenHashSet wanted = new LongOpenHashSet(totalWatchEntries);
            for (long[] arr : WATCH_BY_SLOT.values()) {
                if (arr != null) {
                    for (long h : arr) {
                        wanted.add(h);
                    }
                }
            }
            ReferenceOpenHashSet<EntityType<?>> resolved = new ReferenceOpenHashSet<>(wanted.size());
            for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
                if (type != null && wanted.contains(Mc264SpawnHooks.entityTypeHash(type))) {
                    resolved.add(type);
                }
            }
            WatchSnapshot built = new WatchSnapshot(seq, packEpoch, regSize, resolved);
            watchSnapshot = built;
            return built;
        }
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_PROJECTILE_WATCH}
     * ({@code 8 + 8*N B: slot:u32, count:u32, types:[u64;N] -> 1 B bool}).
     */
    static int syncProjectileWatch(
        MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null
            || inLen < CombatEntityCodec.PROJECTILE_WATCH_HDR_BYTES
            || inLen > CombatEntityCodec.PROJECTILE_WATCH_MAX_REQ_BYTES
            || in.length < inLen || outCap < 1 || out.length < 1) {
            return -2;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int count = PlayerOpsCodec.le32(in, 4);
        if (count < 0 || count > CombatEntityCodec.PROJECTILE_WATCH_MAX_PER_SLOT
            || CombatEntityCodec.PROJECTILE_WATCH_HDR_BYTES + count * 8 != inLen) {
            return -2;
        }
        if (slot < 0 || srv == null || ad == null || ad.isServerStoppingOrStopped() || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        long[] hashes = new long[count];
        for (int i = 0; i < count; i++) {
            hashes[i] = PlayerOpsCodec.le64(in, CombatEntityCodec.PROJECTILE_WATCH_HDR_BYTES + i * 8);
        }
        out[0] = setProjectileWatch(slot, hashes) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Head-veto hook on {@code Projectile.onHit(HitResult)}. Fires {@code .ProjectileEvent}
     * ({@code PROJ_EV_HIT_BLOCK} or {@code PROJ_EV_HIT_ENTITY}) on the server thread for watched
     * non-Marrow projectiles, returning {@code true} when a mod calls {@code Core.cancel_event()}.
     * Marrow's own projectile subclasses already emit {@code .ProjectileEvent} directly and are
     * skipped here so they never double-fire.
     */
    public static boolean onProjectileHit(Projectile proj, HitResult hit) {
        if (!hasWatchedProjectiles) {
            return false;
        }
        if (proj == null || hit == null || proj.isRemoved()
            || proj instanceof MarrowArrowEntity
            || proj instanceof MarrowFusedThrownEntity
            || proj instanceof MarrowThrownItemEntity) {
            return false;
        }
        if (!(proj.level() instanceof ServerLevel sl) || sl.isClientSide()) {
            return false;
        }
        HitResult.Type ht = hit.getType();
        if (ht != HitResult.Type.BLOCK && ht != HitResult.Type.ENTITY) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_PROJECTILE_EVENT)) {
            return false;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread()) {
            return false;
        }
        EntityType<?> type = proj.getType();
        if (type == null || !currentWatchSnapshot(rt.packEpoch()).types().contains(type)) {
            return false;
        }
        int flags = (proj.onGround() ? CombatEntityCodec.PROJ_EV_FLAG_IN_GROUND : 0)
            | (proj.isInWater() ? CombatEntityCodec.PROJ_EV_FLAG_IN_WATER : 0)
            | (proj.isOnFire() ? CombatEntityCodec.PROJ_EV_FLAG_ON_FIRE : 0);
        ItemStack item = null;
        ItemStack weapon = null;
        if (proj instanceof AbstractArrow aa) {
            if (aa.isCritArrow()) {
                flags |= CombatEntityCodec.PROJ_EV_FLAG_CRIT;
            }
            item = aa.getPickupItemStackOrigin();
            weapon = aa.getWeaponItem();
        } else if (proj instanceof ThrowableItemProjectile tip) {
            item = tip.getItem();
        }
        long typeHash = Mc264SpawnHooks.entityTypeHash(type);
        if (ht == HitResult.Type.BLOCK && hit instanceof BlockHitResult bhr) {
            BlockPos bp = bhr.getBlockPos();
            if (bp == null) {
                return false;
            }
            Vec3 loc = bhr.getLocation() != null ? bhr.getLocation() : proj.position();
            if (bhr instanceof Mc264BlockCollider.ColliderBlockHitResult cbhr) {
                Mc264BlockCollider.RayHit rh = cbhr.rayHit;
                return dispatchCommon(ad, sl, proj, 0, typeHash, CombatEntityCodec.PROJ_EV_HIT_BLOCK,
                    rh.localFace(), flags | CombatEntityCodec.PROJ_EV_FLAG_BLOCK_COLLIDER,
                    proj.getOwner(), null, item, weapon, loc,
                    rh.localX(), rh.localY(), rh.localZ(), rh.stateId(), 0.0f).cancelled();
            }
            Direction dir = bhr.getDirection();
            int face = dir != null ? dir.get3DDataValue() : 255;
            int sid = Block.getId(sl.getBlockState(bp));
            return dispatchCommon(ad, sl, proj, 0, typeHash, CombatEntityCodec.PROJ_EV_HIT_BLOCK,
                face, flags, proj.getOwner(), null, item, weapon, loc,
                bp.getX(), bp.getY(), bp.getZ(), sid, 0.0f).cancelled();
        }
        if (ht == HitResult.Type.ENTITY && hit instanceof EntityHitResult ehr) {
            Entity target = ehr.getEntity();
            if (target == null) {
                return false;
            }
            Vec3 loc = ehr.getLocation() != null ? ehr.getLocation() : proj.position();
            return dispatchCommon(ad, sl, proj, 0, typeHash, CombatEntityCodec.PROJ_EV_HIT_ENTITY,
                255, flags, proj.getOwner(), target, item, weapon, loc,
                0, 0, 0, 0, 0.0f).cancelled();
        }
        return false;
    }
}
