package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.EntityBase;
import com.marrow.hostcore.HostCoreRuntime;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.projectile.throwableitemprojectile.ThrowableItemProjectile;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Typed Minecraft {@code 26.4.1} {@link ThrowableItemProjectile} backing an {@code MCNT}
 * {@code MENB} {@link EntityBase#KIND_THROWN_ITEM} entity definition. Dispatches server-side
 * {@link CombatEntityCodec#PROJ_EV_HIT_ENTITY} and {@link CombatEntityCodec#PROJ_EV_HIT_BLOCK}
 * before built-in damage, block hit, break particles, hit sound, and discard.
 */
public final class MarrowThrownItemEntity extends ThrowableItemProjectile {
    private final EntityBase base;
    private final int defId;
    private final long typeHash;
    private boolean hitCancelled;

    public MarrowThrownItemEntity(
        EntityType<? extends MarrowThrownItemEntity> type,
        Level level,
        int defId,
        long typeHash,
        EntityBase base
    ) {
        // Assign before super() (JDK 25 JEP 513): Entity.<init> calls defineSynchedData -> getDefaultItem().
        this.defId = defId;
        this.typeHash = typeHash;
        this.base = base != null ? base : EntityBase.NONE;
        super(type, level);
    }

    public MarrowThrownItemEntity(
        EntityType<? extends MarrowThrownItemEntity> type,
        double x,
        double y,
        double z,
        Level level,
        ItemStack stack,
        int defId,
        long typeHash,
        EntityBase base
    ) {
        this.defId = defId;
        this.typeHash = typeHash;
        this.base = base != null ? base : EntityBase.NONE;
        super(type, x, y, z, level, stack);
    }

    /** Zero-based Marrow {@code TBL_ENTITY} definition ID. */
    public int defId() {
        return defId;
    }

    /** {@code xxh64("ns:path", 0)} of the registered {@link EntityType}. */
    public long typeHash() {
        return typeHash;
    }

    @Override
    protected Item getDefaultItem() {
        Item resolved = Mc264ThrownItem.resolveItem(base.defaultItemHash);
        return (resolved != null && resolved != Items.AIR) ? resolved : Items.SNOWBALL;
    }

    @Override
    protected double getDefaultGravity() {
        if (base.noGravity()) {
            return 0.0d;
        }
        return base.gravity > 0.0f ? (double) base.gravity : super.getDefaultGravity();
    }

    @Override
    protected void onHitEntity(EntityHitResult hit) {
        if (hit == null || hit.getEntity() == null) {
            return;
        }
        if (this.level() instanceof ServerLevel sl && !sl.isClientSide()) {
            if (this.isRemoved()) {
                return;
            }
            Entity target = hit.getEntity();
            HostCoreRuntime.ProjectileEventResult res = Mc264Projectiles.dispatchThrownItemEvent(
                this, sl, CombatEntityCodec.PROJ_EV_HIT_ENTITY, 255, target,
                hit.getLocation(), 0, 0, 0, 0, base.hitDamage);
            if (res.cancelled()) {
                this.hitCancelled = true;
                return;
            }
            if (this.isRemoved()) {
                return;
            }
            super.onHitEntity(hit);
            // 0.0f still calls hurtServer for vanilla aggro, knockback, and advancements.
            target.hurtServer(sl, this.damageSources().thrown(this, this.getOwner()), res.outDamage());
            return;
        }
        super.onHitEntity(hit);
    }

    @Override
    protected void onHitBlock(BlockHitResult hit) {
        if (hit == null) {
            return;
        }
        if (this.level() instanceof ServerLevel sl && !sl.isClientSide()) {
            if (this.isRemoved()) {
                return;
            }
            BlockPos bp = hit.getBlockPos();
            Direction dir = hit.getDirection();
            int face = dir != null ? dir.get3DDataValue() : 255;
            int sid = Block.getId(sl.getBlockState(bp));
            HostCoreRuntime.ProjectileEventResult res = Mc264Projectiles.dispatchThrownItemEvent(
                this, sl, CombatEntityCodec.PROJ_EV_HIT_BLOCK, face, null,
                hit.getLocation(), bp.getX(), bp.getY(), bp.getZ(), sid, base.hitDamage);
            if (res.cancelled()) {
                this.hitCancelled = true;
                return;
            }
            if (this.isRemoved()) {
                return;
            }
        }
        super.onHitBlock(hit);
    }

    @Override
    protected void onHit(HitResult hit) {
        if (hit == null) {
            return;
        }
        boolean prevCancelled = this.hitCancelled;
        this.hitCancelled = false;
        boolean cancelled;
        try {
            super.onHit(hit);
            cancelled = this.hitCancelled;
        } finally {
            this.hitCancelled = prevCancelled;
        }
        if (cancelled || this.isRemoved()) {
            return;
        }
        if (this.level() instanceof ServerLevel sl && !sl.isClientSide()) {
            if (base.breakParticleCount > 0) {
                ItemStack stack = this.getItem();
                if (stack == null || stack.isEmpty()) {
                    stack = new ItemStack(getDefaultItem());
                }
                if (!stack.isEmpty()) {
                    ItemParticleOption opt = new ItemParticleOption(
                        ParticleTypes.ITEM, ItemStackTemplate.fromNonEmptyStack(stack));
                    sl.sendParticles(opt, this.getX(), this.getY(), this.getZ(),
                        base.breakParticleCount, 0.0d, 0.0d, 0.0d, 0.08d);
                }
            }
            if (base.hitSoundHash != 0L) {
                SoundEvent sound = Mc264ThrownItem.resolveSound(base.hitSoundHash);
                if (sound != null) {
                    sl.playSound(null, this.getX(), this.getY(), this.getZ(),
                        sound, SoundSource.NEUTRAL, 1.0f, 1.0f);
                }
            }
            this.discard();
        }
    }
}
