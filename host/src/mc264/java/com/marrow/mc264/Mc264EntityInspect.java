package com.marrow.mc264;

import com.marrow.bridge.MarrowArmadilloAccess;
import com.marrow.bridge.MarrowMobEffectInstanceAccess;
import com.marrow.bridge.MarrowTadpoleAccess;
import com.marrow.bridge.MarrowVillagerAccess;
import com.marrow.bridge.MarrowZombieVillagerAccess;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.EntityAliasCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ServerEventCodec;
import com.marrow.hostcore.Xxh64;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.players.NameAndId;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectCategory;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityReference;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.NeutralMob;
import net.minecraft.world.entity.OwnableEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.TamableAnimal;
import net.minecraft.world.entity.TraceableEntity;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.control.LookControl;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.entity.animal.armadillo.Armadillo;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.bee.Bee;
import net.minecraft.world.entity.animal.camel.Camel;
import net.minecraft.world.entity.animal.chicken.Chicken;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.feline.Cat;
import net.minecraft.world.entity.animal.fox.Fox;
import net.minecraft.world.entity.animal.frog.Tadpole;
import net.minecraft.world.entity.animal.golem.CopperGolem;
import net.minecraft.world.entity.animal.panda.Panda;
import net.minecraft.world.entity.animal.sniffer.Sniffer;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import net.minecraft.world.entity.boss.enderdragon.EnderDragonPart;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.item.FallingBlockEntity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.item.PrimedTnt;
import net.minecraft.world.entity.monster.cubemob.SulfurCube;
import net.minecraft.world.entity.monster.zombie.ZombieVillager;
import net.minecraft.world.entity.vehicle.minecart.MinecartTNT;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerData;
import net.minecraft.world.entity.npc.villager.VillagerDataHolder;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.entity.projectile.arrow.Arrow;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.level.block.BeehiveBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.WeatheringCopper;
import net.minecraft.world.level.block.entity.BeehiveBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.sounds.BlockSoundSet;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;

/**
 * Common (dedicated-server-safe) Minecraft {@code 26.4.1} bridge for {@code HOOK_LIVING_DEATH},
 * {@code HOOK_ENTITY_INTERACT}, extended entity inspection, {@code BlockSoundSet} queries,
 * {@code ServerLevel.sendParticles} (including {@link ItemParticleOption} and {@code TBL_PARTICLE}),
 * exact-velocity {@link ItemEntity} drops, atomic {@link ItemEntity} partial takes, and
 * entity heal/fire/knockback commands.
 */
public final class Mc264EntityInspect {
    /** {@code MEM1} {@code EntityInfo.flags} bit 11: {@link LivingEntity}. */
    public static final int ENTITY_FLAG_LIVING = 1 << 11;
    /** {@code MEM1} {@code EntityInfo.flags} bit 12: {@link Entity#isSpectator()}. */
    public static final int ENTITY_FLAG_SPECTATOR = 1 << 12;
    /** {@code MEM1} {@code EntityInfo.flags} bit 13: {@link Mob}. */
    public static final int ENTITY_FLAG_MOB = 1 << 13;
    /** {@code MEM1} {@code EntityInfo.flags} bit 14: {@link TamableAnimal} or {@link AbstractHorse}. */
    public static final int ENTITY_FLAG_TAMABLE = 1 << 14;
    /** {@code MEM1} {@code EntityInfo.flags} bit 15: {@link AgeableMob}. */
    public static final int ENTITY_FLAG_AGEABLE = 1 << 15;
    /** {@code MEM1} {@code EntityInfo.flags} bit 16: {@link LivingEntity#isBaby()}. */
    public static final int ENTITY_FLAG_BABY = 1 << 16;
    /** {@code MEM1} {@code EntityInfo.flags} bit 17: charged {@code Creeper.isPowered()}. */
    public static final int ENTITY_FLAG_POWERED = 1 << 17;
    /** {@code MEM1} {@code EntityInfo.flags} bit 18: {@link Entity#isInWater()}. */
    public static final int ENTITY_FLAG_IN_WATER = 1 << 18;
    /** {@code MEM1} {@code EntityInfo.flags} bit 19: {@link Entity#isInLava()}. */
    public static final int ENTITY_FLAG_IN_LAVA = 1 << 19;
    /** {@code MEM1} {@code EntityInfo.flags} bit 20: {@link Entity#isUnderWater()} (eye in water). */
    public static final int ENTITY_FLAG_UNDER_WATER = 1 << 20;
    /** {@code MEM1} {@code EntityInfo.flags} bit 21: real (non-synthetic) {@link Player}. */
    public static final int ENTITY_FLAG_PLAYER = 1 << 21;
    /** {@code MEM1} {@code EntityInfo.flags} bit 22: {@link LivingEntity#isJumping()} (or held {@link ServerPlayer} jump input). */
    public static final int ENTITY_FLAG_JUMPING = 1 << 22;
    /** {@code MEM1} {@code EntityInfo.flags} bit 23: client-only {@link Entity#isInvisibleTo(Player)} for the local player. */
    public static final int ENTITY_FLAG_INVISIBLE_TO_LOCAL = 1 << 23;
    /** {@code MEM1} {@code EntityInfo.flags} bit 24: client-only; vanilla does not display a name tag for this entity. */
    public static final int ENTITY_FLAG_NAME_TAG_HIDDEN = 1 << 24;
    /** {@code MEM1} {@code EntityInfo.flags} bit 25: {@link Camel#isDashing()} (covers camels and camel husks, synced on server and client). */
    public static final int ENTITY_FLAG_DASHING = 1 << 25;

    private static final double DEFAULT_NAME_TAG_DISTANCE = 64.0;
    private static final double DISCRETE_NAME_TAG_DIST_SQ = 32.0 * 32.0;

    /**
     * Immutable, primitive-only snapshot of the local client viewer state used to evaluate
     * {@link #ENTITY_FLAG_INVISIBLE_TO_LOCAL} and {@link #ENTITY_FLAG_NAME_TAG_HIDDEN} without
     * referencing client-only classes or sharing entity instances across threads.
     */
    record LocalViewSnapshot(
        boolean active,
        int playerId,
        boolean hasCameraEntity,
        int cameraEntityId,
        boolean hasCrosshairEntity,
        int crosshairEntityId,
        int dim,
        boolean hudHidden,
        boolean hasCameraPos,
        double camX,
        double camY,
        double camZ
    ) {
        static final LocalViewSnapshot NONE = new LocalViewSnapshot(
            false, 0, false, 0, false, 0, 0, false, false, 0.0, 0.0, 0.0
        );
    }

    private final HostCoreRuntime runtime;
    private final byte[] deathScratch = new byte[ServerEventCodec.LIVING_DEATH_EVENT_BYTES];
    private final byte[] interactScratch = new byte[ServerEventCodec.ENTITY_INTERACT_EVENT_BYTES];
    private Map<Long, ParticleType<?>> particleByHash64;
    private int particleRegistrySize = -1;
    private int navPathsThisTick;

    Mc264EntityInspect(HostCoreRuntime runtime) {
        this.runtime = runtime;
    }

    void onServerTickBefore() {
        this.navPathsThisTick = 0;
    }

    void invalidateParticleCache() {
        this.particleByHash64 = null;
        this.particleRegistrySize = -1;
    }

    void reset() {
        invalidateParticleCache();
        this.navPathsThisTick = 0;
    }

    /** Returns {@code true} when {@code e} is a real (non-synthetic) {@link Player} on client or server. */
    static boolean isRealPlayer(Entity e) {
        return e instanceof Player && !Mc264FakePlayer.isSyntheticPlayer(e);
    }

    /**
     * Returns {@code true} when {@code le} is jumping: {@link LivingEntity#isJumping()}, plus
     * held {@link ServerPlayer#getLastClientInput()} jump input on the server so players match
     * {@code PLAYER_FLAG_JUMPING} (vanilla does not copy input packets into
     * {@code ServerPlayer.jumping}).
     */
    static boolean isLivingJumping(LivingEntity le) {
        if (le == null) {
            return false;
        }
        if (le.isJumping()) {
            return true;
        }
        if (le instanceof ServerPlayer sp) {
            Input in = sp.getLastClientInput();
            return in != null && in.jump();
        }
        return false;
    }

    /** Computes additive {@code MEM1} {@code ENTITY_FLAG_*} bits {@code 11..22} and {@code 25} for {@code e}. */
    static int extraEntityFlags(Entity e) {
        int f = 0;
        if (e instanceof LivingEntity le) {
            f |= ENTITY_FLAG_LIVING;
            if (le.isBaby()) {
                f |= ENTITY_FLAG_BABY;
            }
            if (isLivingJumping(le)) {
                f |= ENTITY_FLAG_JUMPING;
            }
        }
        if (e.isSpectator()) {
            f |= ENTITY_FLAG_SPECTATOR;
        }
        if (e instanceof Mob) {
            f |= ENTITY_FLAG_MOB;
        }
        if (e instanceof TamableAnimal || e instanceof AbstractHorse) {
            f |= ENTITY_FLAG_TAMABLE;
        }
        if (e instanceof AgeableMob) {
            f |= ENTITY_FLAG_AGEABLE;
        }
        if (e instanceof net.minecraft.world.entity.monster.Creeper c && c.isPowered()) {
            f |= ENTITY_FLAG_POWERED;
        }
        if (e.isInWater()) {
            f |= ENTITY_FLAG_IN_WATER;
        }
        if (e.isInLava()) {
            f |= ENTITY_FLAG_IN_LAVA;
        }
        if (e.isUnderWater()) {
            f |= ENTITY_FLAG_UNDER_WATER;
        }
        if (isRealPlayer(e)) {
            f |= ENTITY_FLAG_PLAYER;
        }
        if (e instanceof Camel camel && camel.isDashing()) {
            f |= ENTITY_FLAG_DASHING;
        }
        return f;
    }

    /**
     * Computes client-only {@code MEM1} {@code ENTITY_FLAG_*} bits {@code 23..24} for {@code e}
     * relative to {@code viewer} and {@code view}. Returns {@code 0} when {@code viewer} or
     * {@code view} is absent/inactive or when {@code e} is in a different {@code Level}.
     *
     * <p>Uses only common {@code net.minecraft.world.*} types so dedicated servers never load
     * client-only classes, and so an integrated server can evaluate against its own
     * {@link ServerPlayer} using a primitive {@link LocalViewSnapshot} (the runtime masks these
     * bits back to {@code 0} in server hooks and on dedicated servers).
     */
    static int clientVisibilityFlags(Entity e, Player viewer, LocalViewSnapshot view) {
        if (e == null || viewer == null || view == null || !view.active()
            || e.level() == null || e.level() != viewer.level()) {
            return 0;
        }
        boolean invisibleToLocal = e.isInvisibleTo(viewer);
        int f = invisibleToLocal ? ENTITY_FLAG_INVISIBLE_TO_LOCAL : 0;
        double dx;
        double dy;
        double dz;
        if (view.hasCameraPos()) {
            dx = view.camX() - e.getX();
            dy = view.camY() - e.getY();
            dz = view.camZ() - e.getZ();
        } else {
            dx = viewer.getX() - e.getX();
            dy = viewer.getEyeY() - e.getY();
            dz = viewer.getZ() - e.getZ();
        }
        double distSq = dx * dx + dy * dy + dz * dz;
        int eid = e.getId();
        boolean isCameraEntity = view.hasCameraEntity() && eid == view.cameraEntityId();
        boolean isCrosshairEntity = view.hasCrosshairEntity() && eid == view.crosshairEntityId();
        if (!shouldShowNameTag(
            e, viewer, !invisibleToLocal, distSq, view.hudHidden(), isCameraEntity, isCrosshairEntity
        )) {
            f |= ENTITY_FLAG_NAME_TAG_HIDDEN;
        }
        return f;
    }

    /**
     * Mirrors vanilla Minecraft {@code 26.4.1} {@code EntityRenderer.shouldShowName} overrides and
     * the {@code nameTag} distance gate in {@code EntityRenderer.extractNameTags} /
     * {@code LivingEntityRenderer.extractNameTags}.
     */
    static boolean shouldShowNameTag(
        Entity e,
        Player viewer,
        boolean visibleToViewer,
        double distSq,
        boolean hudHidden,
        boolean isCameraEntity,
        boolean isCrosshairEntity
    ) {
        boolean show;
        boolean usesLivingRenderer = e instanceof LivingEntity && !(e instanceof EnderDragon);
        if (e instanceof ArmorStand stand) {
            // ArmorStandRenderer.shouldShowName
            show = stand.isCustomNameVisible();
        } else if (usesLivingRenderer) {
            LivingEntity le = (LivingEntity) e;
            // LivingEntityRenderer.shouldShowName
            show = livingShouldShowName(le, viewer, visibleToViewer, distSq, hudHidden, isCameraEntity);
            if (show && (le instanceof Avatar || le instanceof Mob)) {
                // AvatarRenderer.shouldShowName / MobRenderer.shouldShowName
                // (Player.shouldShowName() returns true; Mannequin and Mob check isCustomNameVisible().)
                show = le.shouldShowName() || (le.hasCustomName() && isCrosshairEntity);
            }
        } else if (e instanceof ItemFrame frame) {
            // ItemFrameRenderer.shouldShowName
            show = !hudHidden && isCrosshairEntity && frame.getItem().getCustomName() != null;
        } else {
            // EntityRenderer.shouldShowName (also used by EnderDragonRenderer)
            show = e.shouldShowName() || (e.hasCustomName() && isCrosshairEntity);
        }
        if (!show) {
            return false;
        }
        double maxDist = DEFAULT_NAME_TAG_DISTANCE;
        if (usesLivingRenderer) {
            LivingEntity le = (LivingEntity) e;
            if (le.getAttributes() != null) {
                AttributeInstance inst = le.getAttribute(Attributes.NAME_TAG_DISTANCE);
                if (inst != null) {
                    maxDist = inst.getValue();
                }
            }
        }
        return maxDist > 0.0 && distSq < maxDist * maxDist;
    }

    private static boolean livingShouldShowName(
        LivingEntity le,
        Player viewer,
        boolean visibleToViewer,
        double distSq,
        boolean hudHidden,
        boolean isCameraEntity
    ) {
        if (le.isDiscrete() && !(distSq < DISCRETE_NAME_TAG_DIST_SQ)) {
            return false;
        }
        if (le != viewer) {
            Team team = le.getTeam();
            Team viewerTeam = viewer.getTeam();
            if (team != null) {
                return switch (team.getNameTagVisibility()) {
                    case ALWAYS -> visibleToViewer;
                    case NEVER -> false;
                    case HIDE_FOR_OTHER_TEAMS -> viewerTeam == null
                        ? visibleToViewer
                        : team.isAlliedTo(viewerTeam) && (team.canSeeFriendlyInvisibles() || visibleToViewer);
                    case HIDE_FOR_OWN_TEAM -> viewerTeam == null
                        ? visibleToViewer
                        : !team.isAlliedTo(viewerTeam) && visibleToViewer;
                };
            }
        }
        return !hudHidden && !isCameraEntity && visibleToViewer && !le.isVehicle();
    }

    /** Computes additive {@code COMBAT_FLAG_*} bits {@code 3..7} from {@code source}'s damage-type tags. */
    static int damageSourceCombatFlags(DamageSource source) {
        if (source == null) {
            return 0;
        }
        int f = 0;
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            f |= HostCoreRuntime.COMBAT_FLAG_BYPASSES_INVULN;
        }
        if (source.is(DamageTypeTags.BYPASSES_ARMOR)) {
            f |= HostCoreRuntime.COMBAT_FLAG_BYPASSES_ARMOR;
        }
        if (source.is(DamageTypeTags.IS_FIRE)) {
            f |= HostCoreRuntime.COMBAT_FLAG_IS_FIRE;
        }
        if (source.is(DamageTypeTags.IS_FALL)) {
            f |= HostCoreRuntime.COMBAT_FLAG_IS_FALL;
        }
        if (source.is(DamageTypeTags.IS_EXPLOSION)) {
            f |= HostCoreRuntime.COMBAT_FLAG_IS_EXPLOSION;
        }
        return f;
    }

    private static long damageTypeHash(DamageSource source) {
        if (source == null) {
            return 0L;
        }
        Optional<ResourceKey<DamageType>> key = source.typeHolder().unwrapKey();
        return key.isPresent() ? Xxh64.hash(key.get().identifier().toString()) : 0L;
    }

    private static int livingDeathSourceFlags(DamageSource source) {
        if (source == null) {
            return 0;
        }
        int f = 0;
        if (source.isDirect()) {
            f |= ServerEventCodec.LIVING_DEATH_FLAG_DIRECT;
        }
        if (source.is(DamageTypeTags.IS_PROJECTILE)) {
            f |= ServerEventCodec.LIVING_DEATH_FLAG_PROJECTILE;
        }
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) {
            f |= ServerEventCodec.LIVING_DEATH_FLAG_BYPASSES_INVULN;
        }
        if (source.is(DamageTypeTags.BYPASSES_ARMOR)) {
            f |= ServerEventCodec.LIVING_DEATH_FLAG_BYPASSES_ARMOR;
        }
        if (source.is(DamageTypeTags.IS_FIRE)) {
            f |= ServerEventCodec.LIVING_DEATH_FLAG_IS_FIRE;
        }
        if (source.is(DamageTypeTags.IS_FALL)) {
            f |= ServerEventCodec.LIVING_DEATH_FLAG_IS_FALL;
        }
        if (source.is(DamageTypeTags.IS_EXPLOSION)) {
            f |= ServerEventCodec.LIVING_DEATH_FLAG_IS_EXPLOSION;
        }
        return f;
    }

    private int dispatchDeathEvent(
        Mc264Adapter ad,
        int kind,
        LivingEntity entity,
        DamageSource source,
        int extraFlags,
        int fromDim,
        int oldPlayerId
    ) {
        if (!(entity.level() instanceof ServerLevel lvl)) {
            return 0;
        }
        int dim = Mc264Adapter.dimensionId(lvl);
        int flags = extraFlags | livingDeathSourceFlags(source);
        int playerId = 0;
        if (entity instanceof ServerPlayer sp) {
            flags |= ServerEventCodec.LIVING_DEATH_FLAG_IS_PLAYER;
            playerId = sp.getId();
            if (Boolean.TRUE.equals(lvl.getGameRules().get(GameRules.KEEP_INVENTORY)) || sp.isSpectator()) {
                flags |= ServerEventCodec.LIVING_DEATH_FLAG_KEEP_INVENTORY;
            }
        }
        Entity attacker = source != null ? source.getEntity() : null;
        Entity direct = source != null ? source.getDirectEntity() : null;
        long eid = Mc264Adapter.liveEntityId(entity.getId());
        int len = ServerEventCodec.encodeLivingDeathEvent(
            deathScratch, 0,
            kind, flags, dim,
            kind == ServerEventCodec.LIVING_DEATH_EV_RESPAWN ? fromDim : dim,
            playerId, oldPlayerId,
            eid,
            attacker != null ? Mc264Adapter.liveEntityId(attacker.getId()) : 0L,
            direct != null ? Mc264Adapter.liveEntityId(direct.getId()) : 0L,
            damageTypeHash(source),
            ad.entityTypeHash(entity.getType()),
            entity.getX(), entity.getY(), entity.getZ()
        );
        if (len != ServerEventCodec.LIVING_DEATH_EVENT_BYTES) {
            return 0;
        }
        if (entity instanceof ServerPlayer sp) {
            Mc264Adapter.refreshActingPlayer(sp);
        }
        if (attacker instanceof ServerPlayer asp && asp != entity) {
            Mc264Adapter.refreshActingPlayer(asp);
        }
        boolean isDeath = kind == ServerEventCodec.LIVING_DEATH_EV_DEATH;
        boolean hasDeathCtx = isDeath || kind == ServerEventCodec.LIVING_DEATH_EV_TOTEM_CHECK;
        long preHead = isDeath ? runtime.serverCmdHead() : 0L;
        Mc264WorldOps.DeathContext prevDeath = hasDeathCtx ? Mc264WorldOps.pushDeathContext(entity, source) : null;
        int out;
        try {
            out = runtime.dispatchServerEvent(
                HostAbi.HOOK_LIVING_DEATH, ServerEventCodec.KIND_LIVING_DEATH, deathScratch, len, dim,
                entity.getBlockX(), entity.getBlockY(), entity.getBlockZ()
            );
        } finally {
            if (hasDeathCtx) {
                Mc264WorldOps.popDeathContext(prevDeath);
            }
        }
        if (isDeath) {
            runtime.drainDeathCommandsForActor(eid, preHead);
        } else {
            runtime.drainServerCommandsForActor(eid);
        }
        return out;
    }

    /**
     * Head-veto (returns {@code true} on veto to save the entity) on
     * {@code LivingEntity.checkTotemDeathProtection(DamageSource)}.
     */
    public static boolean onCheckTotemDeathProtection(LivingEntity entity, DamageSource source) {
        if (entity == null || entity.level().isClientSide()) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || (ad.runtime().activeHooksMask() & HostAbi.HOOK_LIVING_DEATH) == 0L) {
            return false;
        }
        int out = ad.entityInspect().dispatchDeathEvent(
            ad, ServerEventCodec.LIVING_DEATH_EV_TOTEM_CHECK, entity, source, 0, 0, 0
        );
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    /** Head hook on {@code LivingEntity.die(DamageSource)} (skips {@link ServerPlayer}, handled by {@link #onServerPlayerDeath}). */
    public static void onLivingDie(LivingEntity entity, DamageSource source) {
        if (entity == null || entity instanceof ServerPlayer || entity.level().isClientSide()) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || (ad.runtime().activeHooksMask() & HostAbi.HOOK_LIVING_DEATH) == 0L) {
            return;
        }
        ad.entityInspect().dispatchDeathEvent(
            ad, ServerEventCodec.LIVING_DEATH_EV_DEATH, entity, source, 0, 0, 0
        );
    }

    /** Called from {@link Mc264Adapter#onPlayerDeath} before {@code dropAllDeathLoot}. */
    static int onServerPlayerDeath(Mc264Adapter ad, ServerPlayer player, DamageSource source) {
        if ((ad.runtime().activeHooksMask() & HostAbi.HOOK_LIVING_DEATH) == 0L) {
            return 0;
        }
        return ad.entityInspect().dispatchDeathEvent(
            ad, ServerEventCodec.LIVING_DEATH_EV_DEATH, player, source, 0, 0, 0
        );
    }

    /** Called from {@link Mc264Adapter#onPlayerRespawn} after {@code PlayerList.respawn}. */
    static void onPlayerRespawn(Mc264Adapter ad, ServerPlayer newPlayer, ServerPlayer oldPlayer, boolean keepEverything) {
        if ((ad.runtime().activeHooksMask() & HostAbi.HOOK_LIVING_DEATH) == 0L) {
            return;
        }
        int fromDim = (oldPlayer != null && oldPlayer.level() != null)
            ? Mc264Adapter.dimensionId(oldPlayer.level())
            : Mc264Adapter.dimensionId(newPlayer.level());
        int oldId = oldPlayer != null ? oldPlayer.getId() : newPlayer.getId();
        int extra = keepEverything
            ? (ServerEventCodec.LIVING_DEATH_FLAG_RESPAWN_ALIVE | ServerEventCodec.LIVING_DEATH_FLAG_KEEP_INVENTORY)
            : 0;
        ad.entityInspect().dispatchDeathEvent(
            ad, ServerEventCodec.LIVING_DEATH_EV_RESPAWN, newPlayer, null, extra, fromDim, oldId
        );
    }

    private static boolean isEntityTamed(Entity e) {
        if (e instanceof TamableAnimal ta) {
            return ta.isTame();
        }
        if (e instanceof AbstractHorse ah) {
            return ah.isTamed();
        }
        return e instanceof OwnableEntity oe && oe.getOwnerReference() != null;
    }

    private boolean dispatchEntityInteract(
        Mc264Adapter ad,
        int kind,
        ServerPlayer sp,
        Entity target,
        InteractionHand hand,
        ItemStack stack,
        Vec3 hitPos
    ) {
        InteractionHand useHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        ItemStack held = stack != null ? stack : sp.getItemInHand(useHand);
        long itemHash = 0L;
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        int count = 0;
        if (held != null && !held.isEmpty()) {
            itemHash = ad.itemHash(held.getItem());
            metaId = ad.internItemStackMeta(held);
            count = held.getCount();
        }
        int flags = computeEntityInteractFlags(sp, target, hitPos);
        double hx = hitPos != null ? hitPos.x : 0.0;
        double hy = hitPos != null ? hitPos.y : 0.0;
        double hz = hitPos != null ? hitPos.z : 0.0;
        int dim = Mc264Adapter.dimensionId(sp.level());
        int len = ServerEventCodec.encodeEntityInteractEvent(
            interactScratch, 0,
            kind, useHand == InteractionHand.OFF_HAND ? 1 : 0, flags,
            dim, sp.getId(),
            Mc264Adapter.liveEntityId(target.getId()),
            ad.entityTypeHash(target.getType()),
            itemHash, metaId, count,
            hx, hy, hz
        );
        if (len != ServerEventCodec.ENTITY_INTERACT_EVENT_BYTES) {
            return false;
        }
        Mc264Adapter.refreshActingPlayer(sp);
        if (target instanceof ServerPlayer tsp && tsp != sp) {
            Mc264Adapter.refreshActingPlayer(tsp);
        }
        int out = runtime.dispatchServerEvent(
            HostAbi.HOOK_ENTITY_INTERACT, ServerEventCodec.KIND_ENTITY_INTERACT, interactScratch, len, dim,
            target.getBlockX(), target.getBlockY(), target.getBlockZ()
        );
        runtime.drainServerCommandsForActor(Mc264Adapter.liveEntityId(sp.getId()));
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0;
    }

    static InteractionResult recordHandledEntityInteract(
        HostCoreRuntime rt,
        Player player,
        InteractionHand hand,
        long gameTime
    ) {
        InteractionHand useHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        rt.recordHandledItemUseOn(player.getId(), useHand.ordinal(), gameTime);
        if (useHand == InteractionHand.MAIN_HAND) {
            rt.recordSuppressedOffhandUse(player.getId(), gameTime);
        }
        if (player.inventoryMenu != null) {
            player.inventoryMenu.sendAllDataToRemote();
        }
        return InteractionResult.SUCCESS_SERVER;
    }

    private static int computeEntityInteractFlags(Player player, Entity target, Vec3 hitPos) {
        int flags = 0;
        if (player.isShiftKeyDown()) {
            flags |= ServerEventCodec.ENTITY_INTERACT_FLAG_SNEAKING;
        }
        if (player.getAbilities().instabuild) {
            flags |= ServerEventCodec.ENTITY_INTERACT_FLAG_CREATIVE;
        }
        if (target instanceof Player) {
            flags |= ServerEventCodec.ENTITY_INTERACT_FLAG_TARGET_PLAYER;
        }
        if (target instanceof LivingEntity) {
            flags |= ServerEventCodec.ENTITY_INTERACT_FLAG_TARGET_LIVING;
        }
        if (isEntityTamed(target)) {
            flags |= ServerEventCodec.ENTITY_INTERACT_FLAG_TARGET_TAMED;
        }
        if (hitPos != null) {
            flags |= ServerEventCodec.ENTITY_INTERACT_FLAG_HAS_HIT_POS;
        }
        return flags;
    }

    /**
     * {@code HEAD_OVERRIDE_REF} hook on
     * {@code MultiPlayerGameMode.interact(Player, Entity, EntityHitResult, InteractionHand)},
     * running before {@code ensureHasSentCarriedItem()} and {@code ServerboundInteractPacket}.
     * Uses only common {@code net.minecraft.world.*} types and {@link Mc264BlockOps#clientLookup()}
     * so this class keeps zero {@code net.minecraft.client.*} references.
     *
     * <p>Spectators ({@code mode == GameType.SPECTATOR} or {@code player.isSpectator()}) and items
     * on cooldown return {@code null} to preserve vanilla behavior (including spectator
     * {@code MenuProvider} packets). When cancelled by a mod subscribing to
     * {@code .ClientEntityInteract}, returns {@link InteractionResult#CONSUME}
     * ({@code Success(SwingSource.NONE)}), so neither {@code ServerboundInteractPacket} nor
     * {@code Player.interactOn} runs, the client does not swing, and
     * {@code Minecraft.startUseItem}'s {@code ENTITY} branch returns without falling through to
     * {@code useItem} or {@code OFF_HAND}.
     */
    public static InteractionResult onClientGameModeInteract(
        Player player,
        Entity target,
        EntityHitResult hitResult,
        InteractionHand hand,
        GameType mode
    ) {
        if (player == null || target == null || player instanceof ServerPlayer
            || mode == GameType.SPECTATOR || player.isSpectator()) {
            return null;
        }
        Vec3 hitPos = (hitResult != null && hitResult.getLocation() != null)
            ? hitResult.getLocation().subtract(target.getX(), target.getY(), target.getZ())
            : null;
        return onClientPlayerInteractOn(player, target, hand, hitPos);
    }

    /**
     * Dispatches {@code .ClientEntityInteract} for {@link #onClientGameModeInteract} using
     * {@link Mc264BlockOps#clientLookup()} (installed only on non-dedicated hosts by
     * {@code Mc264BlockOpsClient}).
     */
    private static InteractionResult onClientPlayerInteractOn(
        Player player,
        Entity target,
        InteractionHand hand,
        Vec3 hitPos
    ) {
        if (player.level() == null || !player.level().isClientSide()) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return null;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer()
            || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_CLIENT_ENTITY_INTERACT)
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return null;
        }
        Mc264BlockOps.ClientLookup cl = Mc264BlockOps.clientLookup();
        if (cl == null || !cl.isClientThread() || cl.localPlayer() != player) {
            return null;
        }
        InteractionHand useHand = hand != null ? hand : InteractionHand.MAIN_HAND;
        ItemStack held = player.getItemInHand(useHand);
        if (held != null && !held.isEmpty() && player.getCooldowns() != null
            && player.getCooldowns().isOnCooldown(held)) {
            return null;
        }
        long itemHash = 0L;
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        int count = 0;
        if (held != null && !held.isEmpty()) {
            itemHash = ad.itemHash(held.getItem());
            metaId = held.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(held);
            if (metaId == ComponentInternBridge.META_ID_INVALID) {
                return null;
            }
            count = held.getCount();
        }
        int flags = computeEntityInteractFlags(player, target, hitPos);
        double hx = hitPos != null ? hitPos.x : 0.0;
        double hy = hitPos != null ? hitPos.y : 0.0;
        double hz = hitPos != null ? hitPos.z : 0.0;
        int out = rt.dispatchClientEntityInteract(
            ServerEventCodec.ENTITY_INTERACT_EV_INTERACT_ON,
            useHand == InteractionHand.OFF_HAND ? 1 : 0,
            flags,
            Mc264Adapter.dimensionId(player.level()),
            player.getId(),
            Mc264Adapter.liveEntityId(target.getId()),
            ad.entityTypeHash(target.getType()),
            itemHash,
            metaId,
            count,
            hx,
            hy,
            hz
        );
        return (out & HostAbi.OUT_CANCEL_EVENT) != 0 ? InteractionResult.CONSUME : null;
    }

    /**
     * {@code HEAD_OVERRIDE_REF} hook on {@code Player.interactOn(Entity, InteractionHand, Vec3)}.
     * On the server, suppresses same-tick offhand fallthrough with {@link InteractionResult#PASS}
     * before {@code Mob.interact} runs (even when {@link HostAbi#HOOK_ENTITY_INTERACT} is
     * inactive), and returns {@link InteractionResult#SUCCESS_SERVER} when handled by a mod.
     * Client-side {@code .ClientEntityInteract} runs strictly once at the head of
     * {@code MultiPlayerGameMode.interact} via {@link #onClientGameModeInteract} (before
     * {@code ServerboundInteractPacket} is sent), so non-{@link ServerPlayer} calls return
     * {@code null} here without double-firing. Returns {@code null} to run vanilla.
     */
    public static InteractionResult onPlayerInteractOn(
        Player player,
        Entity target,
        InteractionHand hand,
        Vec3 hitPos
    ) {
        if (!(player instanceof ServerPlayer sp) || target == null || sp.isSpectator()) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return null;
        }
        HostCoreRuntime rt = ad.runtime();
        if (hand == InteractionHand.OFF_HAND
            && rt.consumeSuppressedOffhandUseOn(sp.getId(), sp.level().getGameTime())) {
            if (sp.inventoryMenu != null) {
                sp.inventoryMenu.sendAllDataToRemote();
            }
            return InteractionResult.PASS;
        }
        if ((rt.activeHooksMask() & HostAbi.HOOK_ENTITY_INTERACT) == 0L) {
            return null;
        }
        long gameTime = sp.level().getGameTime();
        boolean handled = ad.entityInspect().dispatchEntityInteract(
            ad, ServerEventCodec.ENTITY_INTERACT_EV_INTERACT_ON, sp, target, hand, null, hitPos
        );
        return handled ? recordHandledEntityInteract(rt, sp, hand, gameTime) : null;
    }

    /** Called from {@link MarrowItem#interactLivingEntity}. */
    static InteractionResult onItemInteractLivingEntity(
        ItemStack stack,
        Player player,
        LivingEntity target,
        InteractionHand hand
    ) {
        if (!(player instanceof ServerPlayer sp) || target == null || sp.isSpectator()) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null || (ad.runtime().activeHooksMask() & HostAbi.HOOK_ENTITY_INTERACT) == 0L) {
            return null;
        }
        HostCoreRuntime rt = ad.runtime();
        long gameTime = sp.level().getGameTime();
        if (hand == InteractionHand.OFF_HAND && rt.consumeSuppressedOffhandUseOn(sp.getId(), gameTime)) {
            if (sp.inventoryMenu != null) {
                sp.inventoryMenu.sendAllDataToRemote();
            }
            return InteractionResult.PASS;
        }
        boolean handled = ad.entityInspect().dispatchEntityInteract(
            ad, ServerEventCodec.ENTITY_INTERACT_EV_ITEM_LIVING, sp, target, hand, stack, null
        );
        return handled ? recordHandledEntityInteract(rt, sp, hand, gameTime) : null;
    }

    // -----------------------------------------------------------------------
    // Synchronous server-thread upcalls (SYNC_OP 7..12)
    // -----------------------------------------------------------------------

    int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        return switch (op) {
            case PlayerOpsCodec.SYNC_OP_ENTITY_DETAILS -> syncEntityDetails(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS -> syncEntityEffects(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_DISPLAY_NAME -> syncEntityDisplayName(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_USERNAME_FOR_UUID -> syncUsernameForUuid(srv, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_BLOCK_SOUNDS -> syncBlockSounds(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_ITEM_TAKE -> syncEntityItemTake(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_BEEHIVE_INFO -> syncBeehiveInfo(adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_ANGER -> syncEntityAnger(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_BEE_INFO -> syncBeeInfo(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_MOVE_TO -> syncEntityMoveTo(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_STOP_NAV -> syncEntityStopNav(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_LOOK_AT -> syncEntityLookAt(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_SET_ANGER -> syncEntitySetAnger(srv, adapter, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static Mob resolveLiveNavMob(MinecraftServer srv, Mc264Adapter adapter, long rawId) {
        if (rawId == 0L) {
            return null;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (!(e instanceof Mob mob) || mob.isRemoved() || !mob.isAlive() || mob.isNoAi()) {
            return null;
        }
        return mob;
    }

    private int syncBeehiveInfo(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16 || outCap < 1 + ServerEventCodec.BEEHIVE_INFO_BYTES) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null || lvl.isOutsideBuildHeight(y)) {
            out[0] = 0;
            return 1;
        }
        LevelChunk chunk = lvl.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null || chunk.isEmpty()) {
            out[0] = 0;
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (!(be instanceof BeehiveBlockEntity hive) || hive.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        BlockState state = chunk.getBlockState(pos);
        int honey = (state != null && state.hasProperty(BeehiveBlock.HONEY_LEVEL))
            ? BeehiveBlockEntity.getHoneyLevel(state)
            : 0;
        boolean sedated = hive.getLevel() != null && hive.isSedated();
        out[0] = 1;
        ServerEventCodec.encodeBeehiveInfo(out, 1, hive.getOccupantCount(), honey, sedated);
        return 1 + ServerEventCodec.BEEHIVE_INFO_BYTES;
    }

    private int syncEntityAnger(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 1 + ServerEventCodec.ANGER_INFO_BYTES) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        Entity e = rawId != 0L ? adapter.resolveTargetEntity(srv, rawId, (int) rawId) : null;
        if (!(e instanceof NeutralMob nm) || e.isRemoved() || (e instanceof LivingEntity le && !le.isAlive())) {
            out[0] = 0;
            return 1;
        }
        boolean angry = nm.isAngry();
        int remaining = ServerEventCodec.remainingAngerTicks(
            nm.getPersistentAngerEndTime(),
            e.level().getGameTime()
        );
        EntityReference<LivingEntity> ref = nm.getPersistentAngerTarget();
        LivingEntity target = ref != null ? EntityReference.getLivingEntity(ref, e.level()) : null;
        long targetBits = (target != null && !target.isRemoved())
            ? Mc264Adapter.liveEntityId(target.getId())
            : 0L;
        out[0] = 1;
        ServerEventCodec.encodeAngerInfo(out, 1, angry, remaining, targetBits);
        return 1 + ServerEventCodec.ANGER_INFO_BYTES;
    }

    private int syncBeeInfo(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 1 + ServerEventCodec.BEE_INFO_BYTES) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        Entity e = rawId != 0L ? adapter.resolveTargetEntity(srv, rawId, (int) rawId) : null;
        if (!(e instanceof Bee bee) || bee.isRemoved() || !bee.isAlive()) {
            out[0] = 0;
            return 1;
        }
        BlockPos hive = bee.getHivePos();
        BlockPos flower = bee.getSavedFlowerPos();
        out[0] = 1;
        ServerEventCodec.encodeBeeInfo(
            out,
            1,
            bee.hasNectar(),
            bee.hasStung(),
            hive != null,
            hive != null ? hive.getX() : 0,
            hive != null ? hive.getY() : 0,
            hive != null ? hive.getZ() : 0,
            flower != null,
            flower != null ? flower.getX() : 0,
            flower != null ? flower.getY() : 0,
            flower != null ? flower.getZ() : 0
        );
        return 1 + ServerEventCodec.BEE_INFO_BYTES;
    }

    private int syncEntityMoveTo(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 36 || outCap < 1) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 8));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        float speed = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 32));
        if (!ServerEventCodec.isValidNavPos(x, y, z) || !Float.isFinite(speed)) {
            out[0] = 0;
            return 1;
        }
        Mob mob = resolveLiveNavMob(srv, adapter, rawId);
        if (mob == null || !(mob.level() instanceof ServerLevel sl)) {
            out[0] = 0;
            return 1;
        }
        BlockPos mobPos = mob.blockPosition();
        if (sl.getChunkSource().getChunkNow(mobPos.getX() >> 4, mobPos.getZ() >> 4) == null
            || sl.getChunkSource().getChunkNow(Mth.floor(x) >> 4, Mth.floor(z) >> 4) == null) {
            out[0] = 0;
            return 1;
        }
        PathNavigation nav = mob.getNavigation();
        if (nav == null || navPathsThisTick >= ServerEventCodec.ENTITY_NAV_MAX_PATHS_PER_TICK) {
            out[0] = 0;
            return 1;
        }
        navPathsThisTick++;
        float clamped = ServerEventCodec.clampNavSpeed(speed);
        out[0] = nav.moveTo(x, y, z, clamped) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Server-only, read-only handler for {@link CombatEntityCodec#SYNC_OP_ENTITY_NAVIGATION}
     * ({@code WorldRead.entity_navigation}). Reads only the {@link Mob}'s existing
     * {@link PathNavigation} and {@link Path}; never computes a path, never loads chunks, and uses
     * zero reflection.
     */
    static int syncEntityNavigation(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != CombatEntityCodec.ENTITY_NAV_REQ_BYTES || outCap < 1) {
            return -2;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        int reqMaxRaw = PlayerOpsCodec.le32(in, 8);
        int want = reqMaxRaw < 0
            ? CombatEntityCodec.ENTITY_NAV_MAX_NODES
            : Math.min(reqMaxRaw, CombatEntityCodec.ENTITY_NAV_MAX_NODES);
        int minCap = CombatEntityCodec.ENTITY_NAV_HDR_BYTES + want * CombatEntityCodec.ENTITY_NAV_NODE_BYTES;
        if (outCap < minCap || out.length < minCap) {
            return -2;
        }
        if (srv == null || adapter == null || rawId == 0L
            || adapter.isServerStoppingOrStopped() || !srv.isRunning() || srv.isStopped()
            || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (!(e instanceof Mob mob) || mob.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        return encodeMobNavigation(mob, want, out);
    }

    /** Encodes {@code mob.getNavigation()}'s current state into {@code out} without searching or loading chunks. */
    static int encodeMobNavigation(Mob mob, int want, byte[] out) {
        if (mob == null || mob.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        PathNavigation nav = mob.getNavigation();
        if (nav == null) {
            out[0] = 0;
            return 1;
        }
        Path path = nav.getPath();
        BlockPos target = (path != null && path.getTarget() != null) ? path.getTarget() : nav.getTargetPos();
        boolean hasTarget = target != null;
        boolean following = path != null && nav.isInProgress();
        boolean reachesTarget = path != null && path.canReach();
        int nodeCount = path != null ? Math.max(0, path.getNodeCount()) : 0;
        int nextNode = path != null ? Math.max(0, path.getNextNodeIndex()) : 0;
        int clampedWant = Math.min(Math.max(0, want), CombatEntityCodec.ENTITY_NAV_MAX_NODES);
        int written = Math.min(nodeCount, clampedWant);

        int flags = 0;
        if (hasTarget) flags |= CombatEntityCodec.ENTITY_NAV_FLAG_HAS_TARGET;
        if (following) flags |= CombatEntityCodec.ENTITY_NAV_FLAG_FOLLOWING;
        if (reachesTarget) flags |= CombatEntityCodec.ENTITY_NAV_FLAG_REACHES_TARGET;

        out[0] = 1;
        out[1] = (byte) flags;
        out[2] = 0;
        out[3] = 0;
        PlayerOpsCodec.putLe32(out, 4, hasTarget ? target.getX() : 0);
        PlayerOpsCodec.putLe32(out, 8, hasTarget ? target.getY() : 0);
        PlayerOpsCodec.putLe32(out, 12, hasTarget ? target.getZ() : 0);
        PlayerOpsCodec.putLe32(out, 16, nextNode);
        PlayerOpsCodec.putLe32(out, 20, nodeCount);
        PlayerOpsCodec.putLe32(out, 24, written);
        for (int i = 0; i < written; i++) {
            Node n = path.getNode(i);
            int at = CombatEntityCodec.ENTITY_NAV_HDR_BYTES + i * CombatEntityCodec.ENTITY_NAV_NODE_BYTES;
            PlayerOpsCodec.putLe32(out, at, n != null ? n.x : 0);
            PlayerOpsCodec.putLe32(out, at + 4, n != null ? n.y : 0);
            PlayerOpsCodec.putLe32(out, at + 8, n != null ? n.z : 0);
        }
        return CombatEntityCodec.ENTITY_NAV_HDR_BYTES + written * CombatEntityCodec.ENTITY_NAV_NODE_BYTES;
    }

    private int syncEntityStopNav(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 1) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        Mob mob = resolveLiveNavMob(srv, adapter, rawId);
        if (mob == null) {
            out[0] = 0;
            return 1;
        }
        PathNavigation nav = mob.getNavigation();
        if (nav == null) {
            out[0] = 0;
            return 1;
        }
        nav.stop();
        out[0] = 1;
        return 1;
    }

    private int syncEntityLookAt(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 32 || outCap < 1) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 8));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        if (!ServerEventCodec.isValidNavPos(x, y, z)) {
            out[0] = 0;
            return 1;
        }
        Mob mob = resolveLiveNavMob(srv, adapter, rawId);
        if (mob == null) {
            out[0] = 0;
            return 1;
        }
        LookControl look = mob.getLookControl();
        if (look == null) {
            out[0] = 0;
            return 1;
        }
        look.setLookAt(x, y, z);
        out[0] = 1;
        return 1;
    }

    private int syncEntitySetAnger(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 20 || outCap < 1) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long targetBits = PlayerOpsCodec.le64(in, 8);
        int ticks = PlayerOpsCodec.le32(in, 16);
        Entity e = rawId != 0L ? adapter.resolveTargetEntity(srv, rawId, (int) rawId) : null;
        if (!(e instanceof NeutralMob nm) || e.isRemoved() || (e instanceof LivingEntity le && !le.isAlive())) {
            out[0] = 0;
            return 1;
        }
        if (ticks <= 0 || targetBits == 0L) {
            nm.stopBeingAngry();
            out[0] = 1;
            return 1;
        }
        Entity te = adapter.resolveTargetEntity(srv, targetBits, (int) targetBits);
        if (!(te instanceof LivingEntity targetLe) || te == e || targetLe.isRemoved()
            || !targetLe.isAlive() || targetLe.level() != e.level()) {
            out[0] = 0;
            return 1;
        }
        int clamped = ServerEventCodec.clampAngerTicks(ticks);
        nm.setPersistentAngerTarget(EntityReference.of(targetLe));
        nm.setTarget(targetLe);
        nm.setTimeToRemainAngry(clamped);
        out[0] = 1;
        return 1;
    }

    private static float safeF32(float v) {
        return Float.isFinite(v) ? v : 0.0f;
    }

    private static double safeF64(double v) {
        return Double.isFinite(v) ? v : 0.0;
    }

    /**
     * Handles {@link PlayerOpsCodec#SYNC_OP_ENTITY_EYE_HEIGHT} ({@code WorldRead.entity_eye_height})
     * on either the server thread or the client thread (never loading client classes on a dedicated
     * server). Returns {@code -1} on malformed buffers, {@code 1} with {@code out[0] == 0} when
     * absent/invalid/removed/off-thread/non-finite/negative, or {@code 5} with {@code out[0] == 1}
     * and the little-endian IEEE-754 {@code f32} eye height in {@code out[1..5]}.
     */
    static int syncEntityEyeHeight(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.ENTITY_EYE_HEIGHT_REQ_BYTES
            || in.length < PlayerOpsCodec.ENTITY_EYE_HEIGHT_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.ENTITY_EYE_HEIGHT_RESP_BYTES
            || out.length < PlayerOpsCodec.ENTITY_EYE_HEIGHT_RESP_BYTES) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        }
        return encodeEntityEyeHeight(e, out);
    }

    /**
     * Encodes {@link Entity#getEyeHeight()} into {@code out} (at least
     * {@link PlayerOpsCodec#ENTITY_EYE_HEIGHT_RESP_BYTES} bytes). Returns {@code 1} with
     * {@code out[0] == 0} for null or removed entities and non-finite or negative values; folds
     * {@code -0.0f} to {@code +0.0f}.
     */
    static int encodeEntityEyeHeight(Entity e, byte[] out) {
        if (e == null || e.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        float eye = e.getEyeHeight();
        if (!Float.isFinite(eye) || eye < 0.0f) {
            out[0] = 0;
            return 1;
        }
        float clean = eye == 0.0f ? 0.0f : eye;
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, Float.floatToRawIntBits(clean));
        return PlayerOpsCodec.ENTITY_EYE_HEIGHT_RESP_BYTES;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_MAX_HEALTH}
     * ({@code WorldRead.entity_max_health}) on the calling side only: server thread reads the
     * server's {@link LivingEntity}; client thread reads {@code Minecraft.getInstance().level}'s
     * client copy via {@link Mc264BiomeClimate#clientEntityOnClientThread(int)} without ever
     * falling back to the server entity (even in singleplayer), loading client classes on a
     * dedicated server, or using reflection.
     */
    static int syncEntityMaxHealth(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_MAX_HEALTH_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_MAX_HEALTH_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ENTITY_MAX_HEALTH_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_MAX_HEALTH_RESP_BYTES) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
            if (e == null || e.level() == null || e.level().isClientSide()) {
                out[0] = 0;
                return 1;
            }
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        }
        return encodeEntityMaxHealth(e, out);
    }

    /** Encodes {@link LivingEntity#getMaxHealth()} for a non-removed {@link LivingEntity} into {@code out[0..5)}. */
    static int encodeEntityMaxHealth(Entity e, byte[] out) {
        if (!(e instanceof LivingEntity living) || living.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        return encodeEntityMaxHealthRaw(living.getMaxHealth(), out);
    }

    /** Encodes a raw {@code getMaxHealth()} value, rejecting non-finite/negative and folding {@code -0.0f} to {@code +0.0f}. */
    static int encodeEntityMaxHealthRaw(float maxHealth, byte[] out) {
        if (!Float.isFinite(maxHealth) || maxHealth < 0.0f) {
            out[0] = 0;
            return 1;
        }
        float clean = maxHealth == 0.0f ? 0.0f : maxHealth;
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, Float.floatToRawIntBits(clean));
        return CombatEntityCodec.ENTITY_MAX_HEALTH_RESP_BYTES;
    }

    /**
     * Resolves {@code rawId} strictly on the calling side: server thread reads the server entity;
     * client thread reads {@code ClientLevel} via
     * {@link Mc264BiomeClimate#clientEntityOnClientThread(int)} without ever falling back to the
     * server entity (even in singleplayer), loading client classes on a dedicated server, or using
     * reflection.
     */
    private static Entity resolveSideLocalEntity(MinecraftServer srv, Mc264Adapter adapter, long rawId) {
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            return null;
        }
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                return null;
            }
            Entity e = adapter.resolveTargetEntity(srv, rawId, lowId);
            return (e == null || e.level() == null || e.level().isClientSide()) ? null : e;
        }
        if (gen != 1L || adapter == null) {
            return null;
        }
        HostCoreRuntime rt = adapter.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) {
            return null;
        }
        return Mc264BiomeClimate.clientEntityOnClientThread(lowId);
    }

    private static double foldZero(double v) {
        return v == 0.0 ? 0.0 : v;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_RIDING_POSITION}
     * ({@code WorldRead.entity_riding_position}) on the calling side only (8 B -> 1 B absent or
     * 25 B {@code present:u8, x:f64, y:f64, z:f64} LE).
     */
    static int syncEntityRidingPosition(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_RIDING_POS_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_RIDING_POS_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ENTITY_RIDING_POS_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_RIDING_POS_RESP_BYTES) {
            return -1;
        }
        Entity e = resolveSideLocalEntity(srv, adapter, PlayerOpsCodec.le64(in, 0));
        return encodeEntityRidingPosition(e, out);
    }

    /** Encodes {@code e.getVehicle().getPassengerRidingPosition(e)} for a non-removed riding entity. */
    static int encodeEntityRidingPosition(Entity e, byte[] out) {
        if (e == null || e.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        Entity vehicle = e.getVehicle();
        if (vehicle == null || vehicle.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        Vec3 pos = vehicle.getPassengerRidingPosition(e);
        if (pos == null) {
            out[0] = 0;
            return 1;
        }
        return encodeEntityRidingPositionRaw(pos.x, pos.y, pos.z, out);
    }

    /** Encodes a raw riding position, rejecting non-finite values and folding {@code -0.0} to {@code +0.0}. */
    static int encodeEntityRidingPositionRaw(double x, double y, double z, byte[] out) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe64(out, 1, Double.doubleToRawLongBits(foldZero(x)));
        PlayerOpsCodec.putLe64(out, 9, Double.doubleToRawLongBits(foldZero(y)));
        PlayerOpsCodec.putLe64(out, 17, Double.doubleToRawLongBits(foldZero(z)));
        return CombatEntityCodec.ENTITY_RIDING_POS_RESP_BYTES;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_LEASH_HOLDER}
     * ({@code WorldRead.entity_leash_holder}) on the calling side only (8 B -> 8 B
     * {@code holder:u64} LE; {@code 0} when absent).
     */
    static int syncEntityLeashHolder(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_LEASH_HOLDER_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_LEASH_HOLDER_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ENTITY_LEASH_HOLDER_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_LEASH_HOLDER_RESP_BYTES) {
            return -1;
        }
        Entity e = resolveSideLocalEntity(srv, adapter, PlayerOpsCodec.le64(in, 0));
        return encodeEntityLeashHolder(e, out);
    }

    /**
     * Encodes {@link Leashable#getLeashHolder()} for a non-removed {@link Leashable} entity into
     * {@code out[0..8)} ({@code 0L} when null, removed, detached, non-{@link Leashable}, unleashed,
     * unassigned ID where 26.4.1 {@link Entity#getId()} throws {@link IllegalStateException}, or
     * when the holder is removed or no longer tracked in its level).
     */
    static int encodeEntityLeashHolder(Entity e, byte[] out) {
        if (!(e instanceof Leashable leashable) || e.isRemoved() || e.level() == null) {
            return encodeEntityLeashHolderId(0, out);
        }
        Entity holder = leashable.getLeashHolder();
        if (holder == null || holder.isRemoved() || holder.level() == null
            || holder.level().isClientSide() != e.level().isClientSide()) {
            return encodeEntityLeashHolderId(0, out);
        }
        int holderId;
        try {
            holderId = holder.getId();
        } catch (IllegalStateException unassigned) {
            return encodeEntityLeashHolderId(0, out);
        }
        if (holderId == 0 || holder.level().getEntity(holderId) != holder) {
            return encodeEntityLeashHolderId(0, out);
        }
        return encodeEntityLeashHolderId(holderId, out);
    }

    /** Encodes a raw Minecraft entity ID into {@code out[0..8)} ({@code 0L} when {@code holderId == 0}). */
    static int encodeEntityLeashHolderId(int holderId, byte[] out) {
        long packed = holderId == 0 ? 0L : Mc264Adapter.liveEntityId(holderId);
        PlayerOpsCodec.putLe64(out, 0, packed);
        return CombatEntityCodec.ENTITY_LEASH_HOLDER_RESP_BYTES;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_FUSE} ({@code WorldRead.entity_fuse}) on the
     * calling side only (8 B -> 4 B {@code fuse:i32} LE; {@code -1} when absent or not a live
     * {@link PrimedTnt}, primed {@link SulfurCube}, or primed {@link MinecartTNT}).
     */
    static int syncEntityFuse(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_FUSE_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_FUSE_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ENTITY_FUSE_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_FUSE_RESP_BYTES) {
            return -1;
        }
        Entity e = resolveSideLocalEntity(srv, adapter, PlayerOpsCodec.le64(in, 0));
        return encodeEntityFuse(e, out);
    }

    /**
     * Encodes {@code Math.max(0, getFuse())} for a non-removed {@link PrimedTnt}, primed
     * {@link SulfurCube}, or primed {@link MinecartTNT} into {@code out[0..4)}, or {@code -1} for
     * null, removed, unprimed, or other entities (including {@code Creeper}).
     */
    static int encodeEntityFuse(Entity e, byte[] out) {
        if (e == null || e.isRemoved()) {
            PlayerOpsCodec.putLe32(out, 0, -1);
            return CombatEntityCodec.ENTITY_FUSE_RESP_BYTES;
        }
        if (e instanceof PrimedTnt tnt) {
            return encodeEntityFuseRaw(tnt.getFuse(), out);
        }
        if (e instanceof SulfurCube cube && cube.isPrimed()) {
            return encodeEntityFuseRaw(cube.getFuse(), out);
        }
        if (e instanceof MinecartTNT cart && cart.isPrimed()) {
            return encodeEntityFuseRaw(cart.getFuse(), out);
        }
        PlayerOpsCodec.putLe32(out, 0, -1);
        return CombatEntityCodec.ENTITY_FUSE_RESP_BYTES;
    }

    /** Encodes a raw {@code getFuse()} value, clamping negative client-predicted ticks to {@code 0}. */
    static int encodeEntityFuseRaw(int rawFuse, byte[] out) {
        PlayerOpsCodec.putLe32(out, 0, Math.max(0, rawFuse));
        return CombatEntityCodec.ENTITY_FUSE_RESP_BYTES;
    }

    /**
     * Server-only, read-only handler for {@link CombatEntityCodec#SYNC_OP_ENTITY_FIRE_TICKS}
     * ({@code WorldRead.entity_fire_ticks}, 8 B -> 4 B {@code i32} LE; {@code -1} when null,
     * unknown, removed, unloaded, off-thread, or no active server).
     */
    static int syncEntityFireTicks(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_FIRE_TICKS_REQ_BYTES || in.length < inLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < CombatEntityCodec.ENTITY_FIRE_TICKS_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_FIRE_TICKS_RESP_BYTES) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        PlayerOpsCodec.putLe32(out, 0, -1);
        if (srv == null || adapter == null || adapter.isServerStoppingOrStopped()
            || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return CombatEntityCodec.ENTITY_FIRE_TICKS_RESP_BYTES;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        if (entityBits == 0L) {
            return CombatEntityCodec.ENTITY_FIRE_TICKS_RESP_BYTES;
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved() || !(e.level() instanceof ServerLevel sl)
            || !sl.hasChunk(e.getBlockX() >> 4, e.getBlockZ() >> 4)) {
            return CombatEntityCodec.ENTITY_FIRE_TICKS_RESP_BYTES;
        }
        return encodeEntityFireTicks(e, out);
    }

    /**
     * Encodes {@code Math.max(0, e.getRemainingFireTicks())} (clamping vanilla's negative
     * {@code -fireImmuneTicks} to {@code 0}) for a non-removed {@link Entity}, or {@code -1}.
     */
    static int encodeEntityFireTicks(Entity e, byte[] out) {
        int v = (e == null || e.isRemoved()) ? -1 : Math.max(0, e.getRemainingFireTicks());
        PlayerOpsCodec.putLe32(out, 0, v);
        return CombatEntityCodec.ENTITY_FIRE_TICKS_RESP_BYTES;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_FROZEN_TICKS}
     * ({@code WorldRead.entity_frozen_ticks}) on the calling side only (8 B -> 4 B {@code i32} LE;
     * {@code -1} when absent, removed, off-thread, or no world).
     */
    static int syncEntityFrozenTicks(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_FROZEN_TICKS_REQ_BYTES || in.length < inLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < CombatEntityCodec.ENTITY_FROZEN_TICKS_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_FROZEN_TICKS_RESP_BYTES) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        Entity e = resolveSideLocalEntity(srv, adapter, PlayerOpsCodec.le64(in, 0));
        return encodeEntityFrozenTicks(e, out);
    }

    /** Encodes {@code Math.max(0, e.getTicksFrozen())} for a non-removed {@link Entity}, or {@code -1}. */
    static int encodeEntityFrozenTicks(Entity e, byte[] out) {
        int v = (e == null || e.isRemoved()) ? -1 : Math.max(0, e.getTicksFrozen());
        PlayerOpsCodec.putLe32(out, 0, v);
        return CombatEntityCodec.ENTITY_FROZEN_TICKS_RESP_BYTES;
    }

    /**
     * Server-only, mutating handler for {@link CombatEntityCodec#SYNC_OP_ENTITY_SET_FROZEN_TICKS}
     * ({@code WorldWrite.entity_set_frozen_ticks}, 12 B -> 1 B bool). Clamps {@code ticks} to
     * {@code 0..=1200}; allows {@code 0} to thaw even when {@code !e.canFreeze()}.
     */
    static int syncEntitySetFrozenTicks(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_SET_FROZEN_TICKS_REQ_BYTES || in.length < inLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (srv == null || adapter == null || adapter.isServerStoppingOrStopped()
            || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int ticks = PlayerOpsCodec.le32(in, 8);
        if (entityBits == 0L) {
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved() || !(e.level() instanceof ServerLevel sl)
            || !sl.hasChunk(e.getBlockX() >> 4, e.getBlockZ() >> 4)) {
            return 1;
        }
        out[0] = applyEntityFrozenTicks(e, ticks) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Clamps {@code ticks} to {@code 0..=1200} and applies it to {@code e} (including players). */
    static boolean applyEntityFrozenTicks(Entity e, int ticks) {
        if (e == null || e.isRemoved()) {
            return false;
        }
        int clamped = Math.max(0, Math.min(CombatEntityCodec.ENTITY_FROZEN_TICKS_MAX, ticks));
        if (clamped > 0) {
            final boolean can;
            try {
                can = e.canFreeze();
            } catch (IllegalStateException unboundTags) {
                return false;
            }
            if (!can) {
                return false;
            }
        }
        e.setTicksFrozen(clamped);
        return true;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_PARTS} ({@code WorldRead.entity_parts}) on
     * the calling side only (8 B -> {@code 4 + written * 48} B, capped at
     * {@link CombatEntityCodec#ENTITY_PARTS_MAX}).
     */
    static int syncEntityParts(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_PARTS_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_PARTS_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ENTITY_PARTS_HDR_BYTES
            || out.length < CombatEntityCodec.ENTITY_PARTS_HDR_BYTES) {
            return -1;
        }
        int effCap = Math.min(outCap, out.length);
        Entity e = resolveSideLocalEntity(srv, adapter, PlayerOpsCodec.le64(in, 0));
        return encodeEntityParts(e, out, effCap);
    }

    /** Encodes sub-part AABBs for a non-removed {@link EnderDragon} (0 parts for all other entities). */
    static int encodeEntityParts(Entity e, byte[] out, int outCap) {
        if (!(e instanceof EnderDragon dragon) || dragon.isRemoved()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return CombatEntityCodec.ENTITY_PARTS_HDR_BYTES;
        }
        EnderDragonPart[] parts = dragon.getSubEntities();
        if (parts == null || parts.length == 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return CombatEntityCodec.ENTITY_PARTS_HDR_BYTES;
        }
        int maxWrite = Math.min(
            CombatEntityCodec.ENTITY_PARTS_MAX,
            (outCap - CombatEntityCodec.ENTITY_PARTS_HDR_BYTES) / CombatEntityCodec.ENTITY_PART_BYTES);
        int written = 0;
        for (int i = 0; i < parts.length && written < maxWrite; i++) {
            EnderDragonPart part = parts[i];
            if (part == null || part.isRemoved()) {
                continue;
            }
            if (writePartAabb(part.getBoundingBox(), out,
                CombatEntityCodec.ENTITY_PARTS_HDR_BYTES + written * CombatEntityCodec.ENTITY_PART_BYTES)) {
                written++;
            }
        }
        PlayerOpsCodec.putLe32(out, 0, written);
        return CombatEntityCodec.ENTITY_PARTS_HDR_BYTES + written * CombatEntityCodec.ENTITY_PART_BYTES;
    }

    /** Encodes an array of {@link AABB}s for unit testing, matching {@link #encodeEntityParts}. */
    static int encodeEntityPartBoxes(AABB[] boxes, byte[] out, int outCap) {
        if (boxes == null || boxes.length == 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return CombatEntityCodec.ENTITY_PARTS_HDR_BYTES;
        }
        int maxWrite = Math.min(
            CombatEntityCodec.ENTITY_PARTS_MAX,
            (outCap - CombatEntityCodec.ENTITY_PARTS_HDR_BYTES) / CombatEntityCodec.ENTITY_PART_BYTES);
        int written = 0;
        for (int i = 0; i < boxes.length && written < maxWrite; i++) {
            if (writePartAabb(boxes[i], out,
                CombatEntityCodec.ENTITY_PARTS_HDR_BYTES + written * CombatEntityCodec.ENTITY_PART_BYTES)) {
                written++;
            }
        }
        PlayerOpsCodec.putLe32(out, 0, written);
        return CombatEntityCodec.ENTITY_PARTS_HDR_BYTES + written * CombatEntityCodec.ENTITY_PART_BYTES;
    }

    private static boolean writePartAabb(AABB bb, byte[] out, int off) {
        if (bb == null || !Double.isFinite(bb.minX) || !Double.isFinite(bb.minY) || !Double.isFinite(bb.minZ)
            || !Double.isFinite(bb.maxX) || !Double.isFinite(bb.maxY) || !Double.isFinite(bb.maxZ)) {
            return false;
        }
        PlayerOpsCodec.putLe64(out, off, Double.doubleToRawLongBits(foldZero(bb.minX)));
        PlayerOpsCodec.putLe64(out, off + 8, Double.doubleToRawLongBits(foldZero(bb.minY)));
        PlayerOpsCodec.putLe64(out, off + 16, Double.doubleToRawLongBits(foldZero(bb.minZ)));
        PlayerOpsCodec.putLe64(out, off + 24, Double.doubleToRawLongBits(foldZero(bb.maxX)));
        PlayerOpsCodec.putLe64(out, off + 32, Double.doubleToRawLongBits(foldZero(bb.maxY)));
        PlayerOpsCodec.putLe64(out, off + 40, Double.doubleToRawLongBits(foldZero(bb.maxZ)));
        return true;
    }

    /**
     * Server-only, read-only handler for {@link CombatEntityCodec#SYNC_OP_ENTITY_CAN_TAKE_EFFECT}
     * ({@code WorldRead.entity_can_take_effect}, 20 B -> 1 B bool). Zero side effects.
     */
    static int syncEntityCanTakeEffect(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_CAN_TAKE_EFFECT_REQ_BYTES || in.length < inLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in[17] != 0 || in[18] != 0 || in[19] != 0) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (srv == null || adapter == null || adapter.isServerStoppingOrStopped()
            || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        long effectHash = PlayerOpsCodec.le64(in, 8);
        int amplifier = in[16] & 0xFF;
        if (entityBits == 0L || effectHash == 0L) {
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved() || !(e.level() instanceof ServerLevel sl)
            || !sl.hasChunk(e.getBlockX() >> 4, e.getBlockZ() >> 4)) {
            return 1;
        }
        out[0] = canEntityTakeEffect(e, effectHash, amplifier) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Returns {@code true} when {@code e} is a live {@link LivingEntity} that accepts
     * {@code effectHash} at {@code amplifier} ({@code 0..255}) without side effects. In
     * Minecraft {@code 26.4.1}, {@code LivingEntity.canBeAffected} is {@code final} (checking
     * {@code EntityTypeTags.IMMUNE_TO_*}), while {@code WitherBoss} and {@code EnderDragon} are
     * the only subclasses overriding {@code addEffect(MobEffectInstance, Entity)} to return
     * {@code false}.
     */
    static boolean canEntityTakeEffect(Entity e, long effectHash, int amplifier) {
        if (effectHash == 0L || !(e instanceof LivingEntity living) || living.isRemoved()) {
            return false;
        }
        if (living instanceof net.minecraft.world.entity.boss.wither.WitherBoss
            || living instanceof net.minecraft.world.entity.boss.enderdragon.EnderDragon) {
            return false;
        }
        if (living.isDeadOrDying()) {
            return false;
        }
        MobEffect eff = Mc264SpawnHooks.resolveMobEffectByHash(effectHash);
        if (eff == null) {
            return false;
        }
        Holder<MobEffect> holder = BuiltInRegistries.MOB_EFFECT.wrapAsHolder(eff);
        if (holder == null) {
            return false;
        }
        try {
            return living.canBeAffected(new MobEffectInstance(holder, 1, amplifier & 0xFF));
        } catch (IllegalStateException unboundTags) {
            return false;
        }
    }

    /**
     * Server-only, read-only handler for {@link CombatEntityCodec#SYNC_OP_ENTITY_ALLIED}
     * ({@code WorldRead.entity_allied}, 16 B -> 1 B bool).
     */
    static int syncEntityAllied(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_ALLIED_REQ_BYTES || in.length < inLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (srv == null || adapter == null || adapter.isServerStoppingOrStopped()
            || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        long aBits = PlayerOpsCodec.le64(in, 0);
        long bBits = PlayerOpsCodec.le64(in, 8);
        if (aBits == 0L || bBits == 0L) {
            return 1;
        }
        Entity ea = adapter.resolveTargetEntity(srv, aBits, (int) aBits);
        Entity eb = adapter.resolveTargetEntity(srv, bBits, (int) bBits);
        if (ea == null || eb == null || ea.isRemoved() || eb.isRemoved()
            || !(ea.level() instanceof ServerLevel sla)
            || !(eb.level() instanceof ServerLevel slb)) {
            return 1;
        }
        if (!sla.hasChunk(ea.getBlockX() >> 4, ea.getBlockZ() >> 4)
            || !slb.hasChunk(eb.getBlockX() >> 4, eb.getBlockZ() >> 4)) {
            return 1;
        }
        out[0] = ea.isAlliedTo(eb) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_OWNER} ({@code WorldRead.entity_owner}) on
     * either the server thread or the client thread (never loading client classes on a dedicated
     * server, never using reflection, and never loading chunks). Returns {@code -1} on malformed
     * buffers, {@code 1} with {@code out[0] == 0} when absent/invalid/removed/unowned/off-thread or
     * when the server is stopping/stopped, or {@code 9} with {@code out[0] == 1} and the
     * little-endian {@code u64} {@link Mc264Adapter#liveEntityId(int)} in {@code out[1..9]}.
     */
    static int syncEntityOwner(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_OWNER_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_OWNER_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ENTITY_OWNER_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_OWNER_RESP_BYTES) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        }
        return encodeEntityOwner(e, out);
    }

    /**
     * Resolves {@code e}'s live owner without reflection or chunk loads, checking
     * {@link FishingHook#getPlayerOwner()}, {@link TraceableEntity#getOwner()}, and
     * {@link OwnableEntity#getOwner()} in that order. Returns {@code null} when {@code e} or its
     * owner is null, removed, or detached.
     */
    static Entity resolveEntityOwner(Entity e) {
        if (e == null || e.isRemoved() || e.level() == null) {
            return null;
        }
        Entity owner = null;
        if (e instanceof FishingHook fh) {
            owner = fh.getPlayerOwner();
        }
        if (owner == null && e instanceof TraceableEntity te) {
            owner = te.getOwner();
        }
        if (owner == null && e instanceof OwnableEntity oe) {
            owner = oe.getOwner();
        }
        if (owner == null || owner.isRemoved()) {
            return null;
        }
        return owner;
    }

    /**
     * Encodes {@link #resolveEntityOwner(Entity)} into {@code out} (at least
     * {@link CombatEntityCodec#ENTITY_OWNER_RESP_BYTES} bytes). Returns {@code 1} with
     * {@code out[0] == 0} when absent or before the owner has an assigned entity ID (26.4.1
     * {@link Entity#getId()} throws {@link IllegalStateException} when {@code id == 0}), or
     * {@code 9} with {@code out[0] == 1} and the live owner ID.
     */
    static int encodeEntityOwner(Entity e, byte[] out) {
        Entity owner = resolveEntityOwner(e);
        if (owner == null) {
            out[0] = 0;
            return 1;
        }
        int ownerId;
        try {
            ownerId = owner.getId();
        } catch (IllegalStateException unassigned) {
            out[0] = 0;
            return 1;
        }
        if (ownerId == 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe64(out, 1, Mc264Adapter.liveEntityId(ownerId));
        return CombatEntityCodec.ENTITY_OWNER_RESP_BYTES;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_OWNER_UUID}
     * ({@code WorldRead.entity_owner_uuid}) strictly on the calling side (8 B -> 1 B absent or
     * 17 B {@code present:u8, hi:u64, lo:u64} LE). Reads
     * {@link OwnableEntity#getOwnerReference()} and {@link EntityReference#getUUID()} without
     * resolving the owner entity, loading chunks, using reflection, or loading client classes on a
     * dedicated server.
     */
    static int syncEntityOwnerUuid(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_OWNER_UUID_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_OWNER_UUID_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ENTITY_OWNER_UUID_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_OWNER_UUID_RESP_BYTES) {
            return -1;
        }
        Entity e = resolveSideLocalEntity(srv, adapter, PlayerOpsCodec.le64(in, 0));
        return encodeEntityOwnerUuid(e, out);
    }

    /**
     * Encodes {@code e}'s {@link OwnableEntity} owner UUID into {@code out} (at least
     * {@link CombatEntityCodec#ENTITY_OWNER_UUID_RESP_BYTES} bytes). Returns {@code 1} with
     * {@code out[0] == 0} when {@code e} is null, removed, detached, not an {@link OwnableEntity},
     * or has a null owner reference or UUID (including entities such as {@code AbstractHorse} that
     * do not sync their owner to the client), or {@code 17} with {@code out[0] == 1} and
     * little-endian {@code (msb, lsb)}.
     */
    static int encodeEntityOwnerUuid(Entity e, byte[] out) {
        if (e == null || e.isRemoved() || e.level() == null || !(e instanceof OwnableEntity oe)) {
            out[0] = 0;
            return 1;
        }
        EntityReference<LivingEntity> ref = oe.getOwnerReference();
        if (ref == null) {
            out[0] = 0;
            return 1;
        }
        UUID u = ref.getUUID();
        if (u == null) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe64(out, 1, u.getMostSignificantBits());
        PlayerOpsCodec.putLe64(out, 9, u.getLeastSignificantBits());
        return CombatEntityCodec.ENTITY_OWNER_UUID_RESP_BYTES;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_ENTITY_PLACEMENT}
     * ({@code WorldRead.entity_placement}) on the calling side only: server thread reads the
     * server's {@link Entity}; client thread reads {@code Minecraft.getInstance().level}'s client
     * copy via {@link Mc264BiomeClimate#clientEntityOnClientThread(int)} without ever falling back
     * to the server entity (even in singleplayer), loading client classes on a dedicated server,
     * using reflection, or loading chunks.
     *
     * <p>Returns {@code -1} on malformed/undersized buffers, {@code 1} with {@code out[0] == 0}
     * when absent/invalid/removed/off-thread, when {@code partial_tick} or any output coordinate
     * is non-finite, or when the server is stopping/stopped, or {@code 41} with
     * {@code out[0] == 1} and {@code dim:i32, x/y/z:f64, yaw/pitch/body_yaw:f32} (LE).
     */
    static int syncEntityPlacement(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_PLACEMENT_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_PLACEMENT_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ENTITY_PLACEMENT_RESP_BYTES
            || out.length < CombatEntityCodec.ENTITY_PLACEMENT_RESP_BYTES) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        float partialTick = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 8));
        if (rawId == 0L || gen == 0L || lowId == 0 || !Float.isFinite(partialTick)) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
            if (e == null || e.level() == null || e.level().isClientSide()) {
                out[0] = 0;
                return 1;
            }
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
            if (e == null || e.level() == null || !e.level().isClientSide()) {
                out[0] = 0;
                return 1;
            }
        }
        return encodeEntityPlacement(e, partialTick, out);
    }

    /**
     * Matches Minecraft {@code 26.4.1} {@code LivingEntityRenderer.solveBodyRot}: interpolates
     * {@code yBodyRotO -> yBodyRot} via {@link Mth#rotLerp}, or clamps against a ridden
     * {@link LivingEntity}'s interpolated body yaw within {@code [-85, 85]} degrees with the
     * vanilla {@code 0.2f} pull beyond {@code 50} degrees.
     */
    static float solveLivingBodyRot(LivingEntity living, float headRot, float partialTick) {
        if (living.getVehicle() instanceof LivingEntity vehicle) {
            float bodyRot = partialTick == 1.0f
                ? vehicle.yBodyRot
                : Mth.rotLerp(partialTick, vehicle.yBodyRotO, vehicle.yBodyRot);
            float diff = Math.clamp(Mth.wrapDegrees(headRot - bodyRot), -85.0f, 85.0f);
            bodyRot = headRot - diff;
            if (Math.abs(diff) > 50.0f) {
                bodyRot += diff * 0.2f;
            }
            return bodyRot;
        }
        return partialTick == 1.0f
            ? living.yBodyRot
            : Mth.rotLerp(partialTick, living.yBodyRotO, living.yBodyRot);
    }

    /**
     * Encodes {@code e}'s interpolated placement at {@code partialTick} (clamped to
     * {@code [0.0, 1.0]}) using the same interpolation as {@code 26.4.1}
     * {@code EntityRenderer.extractRenderState} ({@code xOld/yOld/zOld -> getX/getY/getZ}) and
     * {@code LivingEntityRenderer.extractRenderState} ({@code getViewYRot}, {@code getViewXRot},
     * {@link #solveLivingBodyRot}). Non-living entities report {@code body_yaw == yaw}.
     */
    static int encodeEntityPlacement(Entity e, float partialTick, byte[] out) {
        if (e == null || e.isRemoved() || e.level() == null || !Float.isFinite(partialTick)) {
            out[0] = 0;
            return 1;
        }
        float pt = Math.clamp(partialTick, 0.0f, 1.0f);
        if (pt == 0.0f) {
            pt = 0.0f;
        }
        double x = pt == 1.0f ? e.getX() : Mth.lerp((double) pt, e.xOld, e.getX());
        double y = pt == 1.0f ? e.getY() : Mth.lerp((double) pt, e.yOld, e.getY());
        double z = pt == 1.0f ? e.getZ() : Mth.lerp((double) pt, e.zOld, e.getZ());
        float yaw = e.getViewYRot(pt);
        float pitch = e.getViewXRot(pt);
        float bodyYaw = e instanceof LivingEntity living ? solveLivingBodyRot(living, yaw, pt) : yaw;
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Float.isFinite(yaw) || !Float.isFinite(pitch) || !Float.isFinite(bodyYaw)) {
            out[0] = 0;
            return 1;
        }
        if (x == 0.0) x = 0.0;
        if (y == 0.0) y = 0.0;
        if (z == 0.0) z = 0.0;
        if (yaw == 0.0f) yaw = 0.0f;
        if (pitch == 0.0f) pitch = 0.0f;
        if (bodyYaw == 0.0f) bodyYaw = 0.0f;
        int dim = Mc264Adapter.dimensionId(e.level());
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, dim);
        PlayerOpsCodec.putLe64(out, 5, Double.doubleToRawLongBits(x));
        PlayerOpsCodec.putLe64(out, 13, Double.doubleToRawLongBits(y));
        PlayerOpsCodec.putLe64(out, 21, Double.doubleToRawLongBits(z));
        PlayerOpsCodec.putLe32(out, 29, Float.floatToRawIntBits(yaw));
        PlayerOpsCodec.putLe32(out, 33, Float.floatToRawIntBits(pitch));
        PlayerOpsCodec.putLe32(out, 37, Float.floatToRawIntBits(bodyYaw));
        return CombatEntityCodec.ENTITY_PLACEMENT_RESP_BYTES;
    }

    /**
     * Handles {@link PlayerOpsCodec#SYNC_OP_ENTITY_BLOCK_STATE} ({@code WorldRead.entity_block_state})
     * on either the server thread or the client thread (never loading client classes on a dedicated
     * server). Returns {@code -1} on malformed buffers or insufficient {@code outCap}, {@code 1}
     * with {@code out[0] == 0} when absent/invalid/removed/unsupported/unpatched/off-thread, or
     * {@code 5} ({@code 1}, {@code state_id: u32} LE, including {@code 0} for {@code minecraft:air})
     * when present.
     */
    static int syncEntityBlockState(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.ENTITY_BLOCK_STATE_REQ_BYTES
            || in.length < PlayerOpsCodec.ENTITY_BLOCK_STATE_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.ENTITY_BLOCK_STATE_RESP_BYTES
            || out.length < PlayerOpsCodec.ENTITY_BLOCK_STATE_RESP_BYTES) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        }
        return encodeEntityBlockState(e, out);
    }

    /**
     * Encodes {@link Block#getId(BlockState)} for a live {@link Display.BlockDisplay} (via
     * zero-reflection {@link BlockDisplayAccess}) or {@link FallingBlockEntity} into {@code out}
     * (at least {@link PlayerOpsCodec#ENTITY_BLOCK_STATE_RESP_BYTES} bytes). Preserves {@code 0}
     * ({@code minecraft:air}) as present ({@code out[0] == 1}, length {@code 5}). Returns
     * {@code -1} when {@code out} is null or shorter than
     * {@link PlayerOpsCodec#ENTITY_BLOCK_STATE_RESP_BYTES}, or {@code 1} with {@code out[0] == 0}
     * for null, removed, unsupported, or unpatched entities, or a {@code null} {@link BlockState}.
     */
    static int encodeEntityBlockState(Entity e, byte[] out) {
        if (out == null || out.length < PlayerOpsCodec.ENTITY_BLOCK_STATE_RESP_BYTES) {
            return -1;
        }
        if (e == null || e.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        BlockState state;
        if (e instanceof Display.BlockDisplay) {
            if (!(e instanceof BlockDisplayAccess acc)) {
                out[0] = 0;
                return 1;
            }
            state = acc.marrow$getBlockState();
        } else if (e instanceof FallingBlockEntity falling) {
            state = falling.getBlockState();
        } else {
            out[0] = 0;
            return 1;
        }
        if (state == null) {
            out[0] = 0;
            return 1;
        }
        int stateId = Block.getId(state);
        if (stateId < 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, stateId);
        return PlayerOpsCodec.ENTITY_BLOCK_STATE_RESP_BYTES;
    }

    /**
     * Handles {@link PlayerOpsCodec#SYNC_OP_VILLAGER_INFO} ({@code WorldRead.villager_info}) on
     * either the server thread or the client thread (never loading client classes on a dedicated
     * server). Returns {@code -1} on malformed buffers or insufficient {@code outCap}, {@code 1}
     * with {@code out[0] == 0} when absent/invalid/removed/non-{@link VillagerDataHolder}/off-thread,
     * or {@code 29 + name_len + key_len} when present.
     */
    static int syncVillagerInfo(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.VILLAGER_INFO_REQ_BYTES
            || in.length < PlayerOpsCodec.VILLAGER_INFO_REQ_BYTES
            || out == null || outCap < 1 || out.length < outCap) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        }
        return encodeVillagerInfo(e, out, outCap);
    }

    /**
     * Encodes synced {@link VillagerData} for a live {@link VillagerDataHolder} ({@link Villager}
     * or {@code ZombieVillager}) into {@code out[0..outCap)}. Returns {@code 1} with
     * {@code out[0] == 0} for null, removed, or non-{@link VillagerDataHolder} entities, or
     * {@code -1} when {@code out}/{@code outCap} cannot hold the response.
     */
    static int encodeVillagerInfo(Entity e, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved() || !(e instanceof VillagerDataHolder holder)) {
            out[0] = 0;
            return 1;
        }
        return encodeVillagerData(holder.getVillagerData(), out, outCap);
    }

    /**
     * Encodes a {@link VillagerData} record into {@code out[0..outCap)} using
     * {@link PlayerOpsCodec#encodeVillagerInfo}. Returns {@code 1} with {@code out[0] == 0} when
     * {@code data} or its profession holder is null or unbound.
     */
    static int encodeVillagerData(VillagerData data, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return -1;
        }
        if (data == null) {
            out[0] = 0;
            return 1;
        }
        Holder<VillagerProfession> profHolder = data.profession();
        if (profHolder == null || !profHolder.isBound()) {
            out[0] = 0;
            return 1;
        }
        VillagerProfession prof = profHolder.value();
        if (prof == null) {
            out[0] = 0;
            return 1;
        }
        long profHash = holderIdHash(profHolder, BuiltInRegistries.VILLAGER_PROFESSION);
        long typeHash = holderIdHash(data.type(), BuiltInRegistries.VILLAGER_TYPE);
        int flags = prof.workSound() != null ? PlayerOpsCodec.VILLAGER_FLAG_HAS_WORK_SOUND : 0;
        Component nameComp = prof.name();
        String profName = Mc264ItemDetails.componentPlain(nameComp, PlayerOpsCodec.VILLAGER_INFO_MAX_NAME_BYTES);
        String profKey = "";
        if (nameComp != null && nameComp.getContents() instanceof TranslatableContents tc && tc.getKey() != null) {
            profKey = tc.getKey();
        }
        return PlayerOpsCodec.encodeVillagerInfo(
            out, 0, outCap, profHash, typeHash, data.level(), flags, profName, profKey);
    }

    private static <T> long holderIdHash(Holder<T> holder, Registry<T> registry) {
        if (holder == null) {
            return 0L;
        }
        Optional<ResourceKey<T>> key = holder.unwrapKey();
        if (key.isPresent()) {
            return Xxh64.hash(key.get().identifier().toString());
        }
        if (registry != null && holder.isBound()) {
            T val = holder.value();
            if (val != null) {
                // Use getResourceKey instead of getKey so DefaultedRegistry never maps an
                // unregistered direct holder to its default entry (such as minecraft:none).
                Optional<ResourceKey<T>> regKey = registry.getResourceKey(val);
                if (regKey.isPresent()) {
                    return Xxh64.hash(regKey.get().identifier().toString());
                }
            }
        }
        return 0L;
    }

    /**
     * Strictly read-only, server-thread handler for {@link PlayerOpsCodec#SYNC_OP_VILLAGER_RESTOCK}
     * ({@code WorldRead.villager_restock}). Never calls {@code getOffers()},
     * {@code needsToRestock()}, or {@code shouldRestock()}, never initializes offers, and never
     * loads chunks. Returns {@code -1} on malformed buffers, {@code 1} with {@code out[0] == 0}
     * when absent/refused, or {@code 22} when present.
     */
    static int syncVillagerRestock(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.VILLAGER_RESTOCK_REQ_BYTES
            || in.length < PlayerOpsCodec.VILLAGER_RESTOCK_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.VILLAGER_RESTOCK_RESP_BYTES
            || out.length < outCap) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null || adapter.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0
            || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, lowId);
        return encodeVillagerRestock(e, out, outCap);
    }

    /**
     * Encodes restock state for a live server-side {@link Villager} into {@code out[0..outCap)}
     * using zero-reflection {@link MarrowVillagerAccess} and {@link AbstractVillagerOffersAccess}.
     * Leaves {@code AbstractVillager.offers} untouched when {@code null}. Returns {@code 1} with
     * {@code out[0] == 0} for null, removed, non-{@link Villager} (including
     * {@code ZombieVillager} and {@code WanderingTrader}), non-{@link ServerLevel}, or unpatched
     * entities.
     */
    static int encodeVillagerRestock(Entity e, byte[] out, int outCap) {
        if (out == null || outCap < PlayerOpsCodec.VILLAGER_RESTOCK_RESP_BYTES || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved() || !(e instanceof Villager villager)) {
            out[0] = 0;
            return 1;
        }
        if (!(villager.level() instanceof ServerLevel sl)) {
            out[0] = 0;
            return 1;
        }
        if (!(villager instanceof MarrowVillagerAccess vAcc)
            || !(villager instanceof AbstractVillagerOffersAccess oAcc)) {
            out[0] = 0;
            return 1;
        }
        MerchantOffers offers = oAcc.marrow$getRawOffers();
        boolean hasUsedOffer = false;
        if (offers != null) {
            for (int i = 0, n = offers.size(); i < n; i++) {
                MerchantOffer offer = offers.get(i);
                if (offer != null && offer.getUses() > 0) {
                    hasUsedOffer = true;
                    break;
                }
            }
        }
        return PlayerOpsCodec.encodeVillagerRestock(
            out,
            0,
            outCap,
            hasUsedOffer,
            vAcc.marrow$getNumberOfRestocksToday(),
            vAcc.marrow$getLastRestockGameTime(),
            sl.getGameTime());
    }

    /**
     * Handles {@link PlayerOpsCodec#SYNC_OP_ZOMBIE_VILLAGER_CONVERTING}
     * ({@code WorldRead.zombie_villager_converting}) on either the server thread or the client
     * thread (never loading client classes on a dedicated server). Returns {@code -1} on malformed
     * buffers, {@code 1} with {@code out[0] == 0} when absent/invalid/removed/non-{@link ZombieVillager}/off-thread,
     * or {@code 2} ({@code 1, 0|1}) when present.
     */
    static int syncZombieVillagerConverting(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_REQ_BYTES
            || in.length < PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES
            || out.length < outCap) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        }
        return encodeZombieVillagerConverting(e, out, outCap);
    }

    /**
     * Encodes synced {@link ZombieVillager#isConverting()} into {@code out[0..outCap)}. Returns
     * {@code 1} with {@code out[0] == 0} for null, removed, or non-{@link ZombieVillager} entities,
     * or {@code -1} on invalid output bounds.
     */
    static int encodeZombieVillagerConverting(Entity e, byte[] out, int outCap) {
        if (out == null || outCap < PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERTING_RESP_BYTES || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved() || !(e instanceof ZombieVillager zv)) {
            out[0] = 0;
            return 1;
        }
        return PlayerOpsCodec.encodeZombieVillagerConverting(out, 0, outCap, zv.isConverting());
    }

    /**
     * Strictly read-only, server-thread handler for
     * {@link PlayerOpsCodec#SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS}
     * ({@code WorldRead.zombie_villager_conversion_ticks}). Never loads chunks, reads NBT, exposes
     * {@code conversionStarter}, or mutates state. Returns {@code -1} on malformed buffers,
     * {@code 1} with {@code out[0] == 0} when absent/refused/not converting/{@code <= 0}, or
     * {@code 5} ({@code 1, ticks:i32} LE) when present.
     */
    static int syncZombieVillagerConversionTicks(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_REQ_BYTES
            || in.length < PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES
            || out.length < outCap) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null || adapter.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0
            || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, lowId);
        return encodeZombieVillagerConversionTicks(e, out, outCap);
    }

    /**
     * Encodes positive remaining {@code ZombieVillager.villagerConversionTime} for a live
     * server-side converting {@link ZombieVillager} using zero-reflection
     * {@link MarrowZombieVillagerAccess}. Returns {@code 1} with {@code out[0] == 0} for null,
     * removed, non-{@link ZombieVillager}, non-{@link ServerLevel}, non-converting, unpatched, or
     * {@code ticks <= 0} entities.
     */
    static int encodeZombieVillagerConversionTicks(Entity e, byte[] out, int outCap) {
        if (out == null || outCap < PlayerOpsCodec.ZOMBIE_VILLAGER_CONVERSION_TICKS_RESP_BYTES || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved() || !(e instanceof ZombieVillager zv)) {
            out[0] = 0;
            return 1;
        }
        if (!(zv.level() instanceof ServerLevel) || !zv.isConverting()) {
            out[0] = 0;
            return 1;
        }
        if (!(zv instanceof MarrowZombieVillagerAccess acc)) {
            out[0] = 0;
            return 1;
        }
        int ticks = acc.marrow$getVillagerConversionTime();
        if (ticks <= 0) {
            out[0] = 0;
            return 1;
        }
        return PlayerOpsCodec.encodeZombieVillagerConversionTicks(out, 0, outCap, ticks);
    }

    /**
     * Handles {@link PlayerOpsCodec#SYNC_OP_ENTITY_POSE_INFO} ({@code WorldRead.entity_pose_info})
     * on either the server thread or the client thread (never loading client classes on a dedicated
     * server). Reads only synced entity data with zero reflection, zero chunk loads, zero AI orders,
     * zero NBT, and zero mutation. Returns {@code -1} on malformed buffers, {@code 1} with
     * {@code out[0] == 0} when absent/invalid/removed/unloaded/off-thread/stopping, or {@code 6}
     * ({@code 1, pose_id:u8, flags:u32} LE) when present.
     */
    static int syncEntityPoseInfo(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.ENTITY_POSE_INFO_REQ_BYTES
            || in.length < PlayerOpsCodec.ENTITY_POSE_INFO_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.ENTITY_POSE_INFO_RESP_BYTES
            || out.length < outCap) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        }
        return encodeEntityPoseInfo(e, out, outCap);
    }

    /**
     * Encodes synced {@link Entity#getPose()} {@link Pose#id()} and visible posture flags into
     * {@code out[0..outCap)}. Never reads {@link TamableAnimal#isOrderedToSit()} (which stays
     * exclusively on {@link ServerEventCodec#ED_FLAG_SITTING}). Returns {@code 1} with
     * {@code out[0] == 0} for null or removed entities or null/out-of-range poses, or {@code -1} on
     * invalid output bounds.
     */
    static int encodeEntityPoseInfo(Entity e, byte[] out, int outCap) {
        if (out == null || outCap < PlayerOpsCodec.ENTITY_POSE_INFO_RESP_BYTES || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        Pose pose = e.getPose();
        if (pose == null) {
            out[0] = 0;
            return 1;
        }
        int poseId = pose.id();
        if (poseId < 0 || poseId > 0xFF) {
            out[0] = 0;
            return 1;
        }
        int flags = 0;
        if (e instanceof TamableAnimal ta) {
            if (ta.isInSittingPose()) {
                flags |= PlayerOpsCodec.ENTITY_POSTURE_SITTING;
            }
        } else if (e instanceof Panda panda) {
            if (panda.isSitting()) {
                flags |= PlayerOpsCodec.ENTITY_POSTURE_SITTING;
            }
        } else if (e instanceof Camel camel) {
            if (camel.isCamelSitting()) {
                flags |= PlayerOpsCodec.ENTITY_POSTURE_SITTING;
            }
        } else if (e instanceof Fox fox) {
            if (fox.isSitting()) {
                flags |= PlayerOpsCodec.ENTITY_POSTURE_SITTING;
            }
        } else if (e instanceof Axolotl axolotl) {
            if (axolotl.isPlayingDead()) {
                flags |= PlayerOpsCodec.ENTITY_POSTURE_PLAYING_DEAD;
            }
        } else if (e instanceof Armadillo armadillo) {
            if (armadillo.getState() == Armadillo.ArmadilloState.ROLLING) {
                flags |= PlayerOpsCodec.ENTITY_POSTURE_ROLLING;
            }
        }
        if (e instanceof LivingEntity le && le.isSleeping()) {
            flags |= PlayerOpsCodec.ENTITY_POSTURE_SLEEPING;
        }
        return PlayerOpsCodec.encodeEntityPoseInfo(out, 0, outCap, poseId, flags);
    }
    /**
     * Handles {@link PlayerOpsCodec#SYNC_OP_COPPER_GOLEM_WEATHER_STATE}
     * ({@code WorldRead.copper_golem_weather_state}) on either the server thread or the client
     * thread (never loading client classes on a dedicated server). Returns {@code -1} on malformed
     * buffers, {@code 1} with {@code out[0] == 0} when absent/invalid/removed/non-{@link CopperGolem}/off-thread,
     * or {@code 2} ({@code 1, 0..=3}) when present.
     */
    static int syncCopperGolemWeatherState(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_REQ_BYTES
            || in.length < PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_RESP_BYTES
            || out.length < outCap) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e;
        if (srv != null && srv.isSameThread()) {
            if (adapter == null || adapter.isServerStoppingOrStopped()
                || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
                out[0] = 0;
                return 1;
            }
            e = adapter.resolveTargetEntity(srv, rawId, lowId);
        } else {
            if (gen != 1L || adapter == null) {
                out[0] = 0;
                return 1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer()) {
                out[0] = 0;
                return 1;
            }
            e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        }
        return encodeCopperGolemWeatherState(e, out, outCap);
    }

    /**
     * Encodes synced {@link CopperGolem#getWeatherState()} into {@code out[0..outCap)}. Returns
     * {@code 1} with {@code out[0] == 0} for null, removed, or non-{@link CopperGolem} entities,
     * or {@code -1} on invalid output bounds.
     */
    static int encodeCopperGolemWeatherState(Entity e, byte[] out, int outCap) {
        if (out == null || outCap < PlayerOpsCodec.COPPER_GOLEM_WEATHER_STATE_RESP_BYTES || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved() || !(e instanceof CopperGolem golem)) {
            out[0] = 0;
            return 1;
        }
        WeatheringCopper.WeatherState ws = golem.getWeatherState();
        if (ws == null) {
            out[0] = 0;
            return 1;
        }
        int code = switch (ws) {
            case UNAFFECTED -> PlayerOpsCodec.COPPER_WEATHER_UNAFFECTED;
            case EXPOSED -> PlayerOpsCodec.COPPER_WEATHER_EXPOSED;
            case WEATHERED -> PlayerOpsCodec.COPPER_WEATHER_WEATHERED;
            case OXIDIZED -> PlayerOpsCodec.COPPER_WEATHER_OXIDIZED;
        };
        return PlayerOpsCodec.encodeCopperGolemWeatherState(out, 0, outCap, code);
    }

    /**
     * Strictly read-only, server-thread handler for
     * {@link PlayerOpsCodec#SYNC_OP_COPPER_GOLEM_IS_WAXED}
     * ({@code WorldRead.copper_golem_is_waxed}). Calls {@link CopperGolem#isWaxed()} directly
     * (which in Minecraft 26.4.1 evaluates {@code nextWeatheringTick == IGNORE_WEATHERING_TICK})
     * and never loads chunks, reads NBT, exposes the weathering schedule, or mutates state.
     */
    static int syncCopperGolemIsWaxed(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_REQ_BYTES
            || in.length < PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_RESP_BYTES
            || out.length < outCap) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null || adapter.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0
            || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, lowId);
        return encodeCopperGolemIsWaxed(e, out, outCap);
    }

    /**
     * Encodes {@link CopperGolem#isWaxed()} for a live server-side {@link CopperGolem}. Returns
     * {@code 1} with {@code out[0] == 0} for null, removed, non-{@link CopperGolem}, or
     * non-{@link ServerLevel} entities, or {@code -1} on invalid output bounds.
     */
    static int encodeCopperGolemIsWaxed(Entity e, byte[] out, int outCap) {
        if (out == null || outCap < PlayerOpsCodec.COPPER_GOLEM_IS_WAXED_RESP_BYTES || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved() || !(e instanceof CopperGolem golem)
            || !(golem.level() instanceof ServerLevel)) {
            out[0] = 0;
            return 1;
        }
        return PlayerOpsCodec.encodeCopperGolemIsWaxed(out, 0, outCap, golem.isWaxed());
    }

    private static volatile Component cachedDefaultMannequinDescription;

    /**
     * Returns a cached {@link Component} matching vanilla Minecraft 26.4.1
     * {@code Mannequin.DEFAULT_DESCRIPTION}
     * ({@code Component.translatable("entity.minecraft.mannequin.label")}), initialized lazily so
     * loading {@code Mc264EntityInspect} does not touch chat codecs on compile-only classpaths.
     */
    static Component defaultMannequinDescription() {
        Component c = cachedDefaultMannequinDescription;
        if (c == null) {
            c = Component.translatable(PlayerOpsCodec.MANNEQUIN_DEFAULT_DESCRIPTION_KEY);
            cachedDefaultMannequinDescription = c;
        }
        return c;
    }

    /**
     * Strictly client-only, read-only handler for {@link CombatEntityCodec#SYNC_OP_ARROW_COLOR}
     * ({@code WorldRead.arrow_color}). Resolves the client-tracked entity through
     * {@link Mc264BiomeClimate#clientEntityOnClientThread(int)} (never importing or loading
     * {@code net.minecraft.client.*} here, never reading the server entity even in singleplayer,
     * and never using reflection). Returns {@code -1} on malformed/undersized buffers, {@code 1}
     * with {@code out[0] == 0} when unavailable/non-{@link Arrow}/removed/uncolored, or {@code 5}
     * with {@code out[0] == 1} and opaque canonical {@code 0xRRGGBBAA} LE in {@code out[1..5]}.
     */
    static int syncArrowColor(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ARROW_COLOR_REQ_BYTES
            || in.length < CombatEntityCodec.ARROW_COLOR_REQ_BYTES
            || out == null || outCap < CombatEntityCodec.ARROW_COLOR_RESP_BYTES
            || out.length < CombatEntityCodec.ARROW_COLOR_RESP_BYTES) {
            return -1;
        }
        if ((srv != null && srv.isSameThread()) || adapter == null) {
            out[0] = 0;
            return 1;
        }
        HostCoreRuntime rt = adapter.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) {
            out[0] = 0;
            return 1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen != 1L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Entity e = Mc264BiomeClimate.clientEntityOnClientThread(lowId);
        return encodeArrowColor(e, out);
    }

    /** Encodes {@link Arrow#getColor()} for a non-removed {@link Arrow} into {@code out[0..5)}. */
    static int encodeArrowColor(Entity e, byte[] out) {
        if (!(e instanceof Arrow arrow) || arrow.isRemoved()) {
            out[0] = 0;
            return 1;
        }
        return encodeArrowColorRaw(arrow.getColor(), out);
    }

    /**
     * Encodes a raw {@link Arrow#getColor()} value ({@code -1} = {@code NO_EFFECT_COLOR}) into
     * {@code out[0..5)} as opaque canonical {@code 0xRRGGBBAA}.
     */
    static int encodeArrowColorRaw(int rawColor, byte[] out) {
        if (rawColor == CombatEntityCodec.ARROW_NO_EFFECT_COLOR) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, CombatEntityCodec.arrowColorToRgba(rawColor));
        return CombatEntityCodec.ARROW_COLOR_RESP_BYTES;
    }

    /**
     * Strictly client-only, read-only handler for
     * {@link PlayerOpsCodec#SYNC_OP_MANNEQUIN_DESCRIPTION}
     * ({@code WorldRead.mannequin_description}). Resolves the client-tracked mannequin through
     * {@link Mc264BiomeClimate#clientMannequinDescriptionOnClientThread(int)} (never importing or
     * loading {@code net.minecraft.client.*} here and never invoking {@code ClientLookup} on a
     * dedicated server or server thread). Never uses reflection, loads chunks, serializes server
     * entity data, or mutates state. Returns {@code -1} on malformed/undersized buffers, {@code 1}
     * with {@code out[0] == 0} when unavailable, or {@code 10..=1290} when the mannequin is found.
     */
    static int syncMannequinDescription(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.MANNEQUIN_DESCRIPTION_REQ_BYTES
            || in.length < PlayerOpsCodec.MANNEQUIN_DESCRIPTION_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.MANNEQUIN_DESCRIPTION_HDR_BYTES
            || out.length < outCap) {
            return -1;
        }
        if ((srv != null && srv.isSameThread()) || adapter == null) {
            out[0] = 0;
            return 1;
        }
        HostCoreRuntime rt = adapter.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) {
            out[0] = 0;
            return 1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen != 1L || lowId == 0) {
            out[0] = 0;
            return 1;
        }
        Optional<Component> descOpt = Mc264BiomeClimate.clientMannequinDescriptionOnClientThread(lowId);
        if (descOpt == null) {
            out[0] = 0;
            return 1;
        }
        return encodeMannequinDescription(descOpt.orElse(null), out, outCap);
    }

    /**
     * Encodes a client-tracked mannequin's synced {@code Mannequin.getDescription()} component
     * ({@code null} when absent/hidden) into {@code out[0..outCap)}. Distinguishes absent
     * ({@code desc == null}), empty (non-null component whose {@link Component#getString()} is
     * {@code ""}), default ({@code desc.equals(defaultMannequinDescription())}), and custom values,
     * and records the complete UTF-8 byte length before truncation alongside the root
     * {@link TranslatableContents} key when present. Returns {@code -1} on invalid or undersized
     * output buffers.
     */
    static int encodeMannequinDescription(Component desc, byte[] out, int outCap) {
        if (out == null || outCap < PlayerOpsCodec.MANNEQUIN_DESCRIPTION_HDR_BYTES || out.length < outCap) {
            return -1;
        }
        if (desc == null) {
            return PlayerOpsCodec.encodeMannequinDescription(out, 0, outCap, false, false, null, null);
        }
        boolean isDefault = desc.equals(defaultMannequinDescription());
        String plain = desc.getString();
        if (plain == null) {
            plain = "";
        }
        String key = "";
        if (desc.getContents() instanceof TranslatableContents tc && tc.getKey() != null) {
            key = tc.getKey();
        }
        return PlayerOpsCodec.encodeMannequinDescription(out, 0, outCap, true, isDefault, plain, key);
    }


    /**
     * Strictly read-only, server-thread handler for {@link PlayerOpsCodec#SYNC_OP_ENTITY_DROP_TIMER}
     * ({@code WorldRead.entity_drop_timer}). Never uses reflection, loads chunks, reads NBT, or
     * mutates entity/brain state. Returns {@code -1} on malformed buffers, {@code 1} with
     * {@code out[0] == 0} when absent/refused, or {@code 10} when present.
     */
    static int syncEntityDropTimer(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.ENTITY_DROP_TIMER_REQ_BYTES
            || in.length < PlayerOpsCodec.ENTITY_DROP_TIMER_REQ_BYTES
            || out == null || outCap < PlayerOpsCodec.ENTITY_DROP_TIMER_RESP_BYTES
            || out.length < outCap) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null || adapter.isServerStoppingOrStopped()) {
            out[0] = 0;
            return 1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0
            || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, lowId);
        return encodeEntityDropTimer(e, out, outCap);
    }

    /**
     * Encodes the remaining drop or sniff cooldown timer for a live server-side {@link Chicken},
     * {@link Armadillo}, or {@link Sniffer} into {@code out[0..outCap)}.
     *
     * <ul>
     *   <li>{@link Chicken}: raw {@code Chicken.eggTime} widened to {@code long} (does not filter
     *       babies, dead mobs, or {@code isChickenJockey()}).</li>
     *   <li>{@link Armadillo}: raw {@code Armadillo.scuteTime} via zero-reflection
     *       {@link MarrowArmadilloAccess}, widened to {@code long} (does not filter babies or
     *       {@code shouldDropLoot}; returns absent if unpatched).</li>
     *   <li>{@link Sniffer}: checks {@link Brain#hasMemoryValue} for
     *       {@link MemoryModuleType#SNIFF_COOLDOWN} first (so unregistered or empty slots never
     *       throw {@code IllegalStateException} or report a sentinel), then reads
     *       {@link Brain#getTimeUntilExpiry} as a full {@code long}. Preserves a present {@code 0L}
     *       separately from absent, and returns absent when {@code ttl == Long.MAX_VALUE}
     *       ({@code MemorySlot.NEVER_EXPIRE}, i.e. {@code canExpire() == false}).</li>
     * </ul>
     *
     * <p>Returns {@code 1} with {@code out[0] == 0} for null, removed, non-{@link ServerLevel},
     * unsupported, unpatched, or absent/non-expiring entities, or {@code -1} on invalid buffer
     * bounds.
     */
    static int encodeEntityDropTimer(Entity e, byte[] out, int outCap) {
        if (out == null || outCap < PlayerOpsCodec.ENTITY_DROP_TIMER_RESP_BYTES || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved() || !(e.level() instanceof ServerLevel)) {
            out[0] = 0;
            return 1;
        }
        if (e instanceof Chicken chicken) {
            return PlayerOpsCodec.encodeEntityDropTimer(
                out, 0, outCap, PlayerOpsCodec.ENTITY_DROP_TIMER_EGG, chicken.eggTime);
        }
        if (e instanceof Armadillo armadillo) {
            if (!(armadillo instanceof MarrowArmadilloAccess acc)) {
                out[0] = 0;
                return 1;
            }
            return PlayerOpsCodec.encodeEntityDropTimer(
                out, 0, outCap, PlayerOpsCodec.ENTITY_DROP_TIMER_SCUTE, acc.marrow$getScuteTime());
        }
        if (e instanceof Sniffer sniffer) {
            Brain<Sniffer> brain = sniffer.getBrain();
            if (brain == null || !brain.hasMemoryValue(MemoryModuleType.SNIFF_COOLDOWN)) {
                out[0] = 0;
                return 1;
            }
            long ttl = brain.getTimeUntilExpiry(MemoryModuleType.SNIFF_COOLDOWN);
            if (ttl == Long.MAX_VALUE) {
                out[0] = 0;
                return 1;
            }
            return PlayerOpsCodec.encodeEntityDropTimer(
                out, 0, outCap, PlayerOpsCodec.ENTITY_DROP_TIMER_SNIFF, ttl);
        }
        out[0] = 0;
        return 1;
    }

    private int syncEntityDetails(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 1 + ServerEventCodec.ENTITY_DETAILS_BYTES) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e == null) {
            out[0] = 0;
            return 1;
        }
        return encodeEntityDetails(e, out, outCap);
    }

    /**
     * Encodes a server-side {@code EntityDetails} reply ({@code 1 + 72} B v1 or {@code 1 + 104} B v2)
     * for a non-null {@link Entity}. Package-private for direct {@code mc264} unit tests.
     */
    static int encodeEntityDetails(Entity e, byte[] out, int outCap) {
        if (outCap < 1 + ServerEventCodec.ENTITY_DETAILS_BYTES) {
            return -1;
        }
        int flags = 0;
        float health = 0.0f;
        float maxHealth = 0.0f;
        float absorption = 0.0f;
        int armor = 0;
        int age = 0;
        int noAction = 0;
        int revenge = 0;
        float moveSpeed = 0.0f;
        double attrSpeed = 0.0;
        double jumpStrength = 0.0;
        long ownerHi = 0L;
        long ownerLo = 0L;
        int collar = 0xFF;
        int itemRot = 0xFF;

        if (e instanceof Player) {
            flags |= ServerEventCodec.ED_FLAG_IS_PLAYER;
        }
        if (e.isSpectator()) {
            flags |= ServerEventCodec.ED_FLAG_SPECTATOR;
        }
        if (e.isPassenger()) {
            flags |= ServerEventCodec.ED_FLAG_IS_PASSENGER;
        }
        if (e.getPistonPushReaction() == net.minecraft.world.level.material.PushReaction.IGNORE_ENTITY) {
            flags |= ServerEventCodec.ED_FLAG_PISTON_IGNORE;
        }
        if (e.isNoGravity()) {
            flags |= ServerEventCodec.ED_FLAG_NO_GRAVITY;
        }
        if (e.isSilent()) {
            flags |= ServerEventCodec.ED_FLAG_SILENT;
        }
        if (e.isInWaterOrRain()) {
            flags |= ServerEventCodec.ED_FLAG_IN_WATER_OR_RAIN;
        }
        if (e instanceof net.minecraft.world.entity.Shearable sh && sh.readyForShearing()) {
            flags |= ServerEventCodec.ED_FLAG_SHEARABLE;
        }
        if (e instanceof net.minecraft.world.entity.animal.Animal animal) {
            flags |= ServerEventCodec.ED_FLAG_IS_ANIMAL;
            if (animal.isInLove()) {
                flags |= ServerEventCodec.ED_FLAG_IN_LOVE;
            }
        }
        if (e instanceof net.minecraft.world.entity.vehicle.minecart.AbstractMinecart) {
            flags |= ServerEventCodec.ED_FLAG_IS_MINECART;
        }
        if (e instanceof Leashable leashable && leashable.isLeashed()) {
            flags |= ServerEventCodec.ED_FLAG_LEASHED;
        }
        if (e instanceof LivingEntity le) {
            if (le.isUsingItem() && le.getUseItemRemainingTicks() > 0) {
                flags |= ServerEventCodec.ED_FLAG_USING_ITEM;
            }
            flags |= ServerEventCodec.ED_FLAG_LIVING;
            health = safeF32(le.getHealth());
            maxHealth = safeF32(le.getMaxHealth());
            absorption = safeF32(le.getAbsorptionAmount());
            armor = Math.max(0, le.getArmorValue());
            noAction = le.getNoActionTime();
            revenge = le.getLastHurtByMobTimestamp();
            moveSpeed = safeF32(le.getSpeed());
            if (le.isBaby()) {
                flags |= ServerEventCodec.ED_FLAG_BABY;
            }
            AttributeInstance spd = le.getAttribute(Attributes.MOVEMENT_SPEED);
            if (spd != null) {
                attrSpeed = safeF64(spd.getValue());
            }
            AttributeInstance jmp = le.getAttribute(Attributes.JUMP_STRENGTH);
            if (jmp != null) {
                jumpStrength = safeF64(jmp.getValue());
            }
        }
        if (e instanceof Mob mob) {
            flags |= ServerEventCodec.ED_FLAG_MOB;
            if (mob.isNoAi()) {
                flags |= ServerEventCodec.ED_FLAG_NO_AI;
            }
        }
        if (e instanceof AgeableMob am) {
            flags |= ServerEventCodec.ED_FLAG_AGEABLE;
            age = am.getAge();
            if (am.isAgeLocked()) {
                flags |= ServerEventCodec.ED_FLAG_AGE_LOCKED;
            }
        } else if (e instanceof Tadpole tp) {
            // Negative ticks left until adulthood matches AgeableMob's baby-age convention;
            // ED_FLAG_AGEABLE stays clear because Tadpole extends AbstractFish, not AgeableMob.
            if (tp instanceof MarrowTadpoleAccess acc) {
                int ticksLeft = acc.marrow$getTicksLeftUntilAdult();
                age = ticksLeft > 0 ? -ticksLeft : 0;
            }
            if (tp.isAgeLocked()) {
                flags |= ServerEventCodec.ED_FLAG_AGE_LOCKED;
            }
        }
        if (e instanceof TamableAnimal ta) {
            flags |= ServerEventCodec.ED_FLAG_TAMABLE;
            // Server-only upcall: orderedToSit is the authoritative saved Sitting state
            // (not synced to clients, unlike isInSittingPose()).
            if (ta.isOrderedToSit()) {
                flags |= ServerEventCodec.ED_FLAG_SITTING;
            }
        } else if (e instanceof AbstractHorse) {
            flags |= ServerEventCodec.ED_FLAG_TAMABLE;
        }
        if (isEntityTamed(e)) {
            flags |= ServerEventCodec.ED_FLAG_TAMED;
        }
        if (e instanceof AbstractHorse) {
            flags |= ServerEventCodec.ED_FLAG_HAS_HORSE_STATS;
        }
        if (e instanceof OwnableEntity oe) {
            EntityReference<LivingEntity> ref = oe.getOwnerReference();
            if (ref != null) {
                UUID u = ref.getUUID();
                if (u != null) {
                    flags |= ServerEventCodec.ED_FLAG_HAS_OWNER;
                    ownerHi = u.getMostSignificantBits();
                    ownerLo = u.getLeastSignificantBits();
                }
            }
        }
        if (e instanceof Wolf wolf && wolf.isTame()) {
            DyeColor dc = wolf.getCollarColor();
            if (dc != null) {
                flags |= ServerEventCodec.ED_FLAG_HAS_COLLAR;
                collar = dc.ordinal() & 0xFF;
            }
        } else if (e instanceof Cat cat && cat.isTame()) {
            DyeColor dc = cat.getCollarColor();
            if (dc != null) {
                flags |= ServerEventCodec.ED_FLAG_HAS_COLLAR;
                collar = dc.ordinal() & 0xFF;
            }
        }
        if (e instanceof ItemFrame frame) {
            flags |= ServerEventCodec.ED_FLAG_IS_ITEM_FRAME;
            itemRot = frame.getRotation() & 0xFF;
        }
        if (e instanceof ItemEntity ie) {
            // Exact server-side ItemEntity.getAge(); ED_FLAG_AGEABLE stays clear (AgeableMob only).
            age = ie.getAge();
            if (ie.hasPickUpDelay()) {
                flags |= ServerEventCodec.ED_FLAG_PICKUP_DELAY;
            }
            UUID throwerUuid = resolveItemThrowerUuid(ie);
            if (throwerUuid != null) {
                flags |= ServerEventCodec.ED_FLAG_HAS_OWNER;
                ownerHi = throwerUuid.getMostSignificantBits();
                ownerLo = throwerUuid.getLeastSignificantBits();
            }
        }

        out[0] = 1;
        int o = 1;
        PlayerOpsCodec.putLe32(out, o, flags);
        PlayerOpsCodec.putLe32(out, o + 4, Float.floatToRawIntBits(maxHealth));
        PlayerOpsCodec.putLe32(out, o + 8, Float.floatToRawIntBits(absorption));
        PlayerOpsCodec.putLe32(out, o + 12, armor);
        PlayerOpsCodec.putLe32(out, o + 16, age);
        PlayerOpsCodec.putLe32(out, o + 20, noAction);
        PlayerOpsCodec.putLe32(out, o + 24, revenge);
        PlayerOpsCodec.putLe32(out, o + 28, Float.floatToRawIntBits(moveSpeed));
        PlayerOpsCodec.putLe64(out, o + 32, Double.doubleToRawLongBits(attrSpeed));
        PlayerOpsCodec.putLe64(out, o + 40, Double.doubleToRawLongBits(jumpStrength));
        PlayerOpsCodec.putLe64(out, o + 48, ownerHi);
        PlayerOpsCodec.putLe64(out, o + 56, ownerLo);
        out[o + 64] = (byte) collar;
        int cubeSize = (e instanceof net.minecraft.world.entity.monster.cubemob.AbstractCubeMob cm)
            ? Math.clamp(cm.getSize(), 0, 127) : 0;
        out[o + 65] = (byte) itemRot;
        out[o + 66] = (byte) cubeSize;
        out[o + 67] = 0;
        PlayerOpsCodec.putLe32(out, o + 68, Float.floatToRawIntBits(health));
        if (outCap >= 1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES) {
            Identifier tk = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
            long typeHash = tk != null ? Xxh64.hash(tk.toString()) : 0L;
            double ex = Double.isFinite(e.getX()) ? e.getX() : 0.0;
            double ey = Double.isFinite(e.getY()) ? e.getY() : 0.0;
            double ez = Double.isFinite(e.getZ()) ? e.getZ() : 0.0;
            PlayerOpsCodec.putLe64(out, o + 72, typeHash);
            PlayerOpsCodec.putLe64(out, o + 80, Double.doubleToRawLongBits(ex));
            PlayerOpsCodec.putLe64(out, o + 88, Double.doubleToRawLongBits(ey));
            PlayerOpsCodec.putLe64(out, o + 96, Double.doubleToRawLongBits(ez));
            return 1 + ServerEventCodec.ENTITY_DETAILS_V2_BYTES;
        }
        return 1 + ServerEventCodec.ENTITY_DETAILS_BYTES;
    }

    private static final VarHandle ITEM_ENTITY_THROWER = initItemEntityThrower();

    private static VarHandle initItemEntityThrower() {
        try {
            MethodHandles.Lookup lookup = MethodHandles.privateLookupIn(ItemEntity.class, MethodHandles.lookup());
            return lookup.findVarHandle(ItemEntity.class, "thrower", EntityReference.class);
        } catch (ReflectiveOperationException ex) {
            return null;
        }
    }

    static UUID resolveItemThrowerUuid(ItemEntity ie) {
        if (ie == null) return null;
        if (ITEM_ENTITY_THROWER != null) {
            Object raw = ITEM_ENTITY_THROWER.get(ie);
            if (raw instanceof EntityReference<?> ref) {
                return ref.getUUID();
            }
            return null;
        }
        Entity owner = ie.getOwner();
        return owner != null ? owner.getUUID() : null;
    }

    /**
     * Hook called from {@code LivingEntity.onEffectAdded} and the replacement branch of
     * {@code LivingEntity.forceAddEffect}. Stamps both monotonic application and update times on
     * server-side {@link MobEffectInstance} objects without touching client-side entities or
     * effects loaded via {@code LivingEntity.readAdditionalSaveData}.
     */
    public static void onLivingEffectApplied(LivingEntity entity, MobEffectInstance inst) {
        if (entity == null || entity.level() == null || entity.level().isClientSide()) {
            return;
        }
        stampEffectApplied(inst, System.nanoTime());
    }

    /**
     * Hook called from {@code LivingEntity.onEffectUpdated}. Bumps only the monotonic update stamp
     * when {@code doRefreshAttributes} is {@code true} (accepted {@code MobEffectInstance.update}
     * or downgrade to a hidden effect), ignoring vanilla's periodic 600-tick sync
     * ({@code doRefreshAttributes == false}) and leaving {@code appliedNanos} unchanged (including
     * {@code 0L} for effects originally loaded from save data).
     */
    public static void onLivingEffectUpdated(
        LivingEntity entity,
        MobEffectInstance inst,
        boolean doRefreshAttributes
    ) {
        if (!doRefreshAttributes || entity == null || entity.level() == null || entity.level().isClientSide()) {
            return;
        }
        stampEffectUpdated(inst, System.nanoTime());
    }

    /** Maps a raw {@link System#nanoTime()} value so {@code 0L} stays reserved as the unknown sentinel. */
    static long nonZeroNanoTime(long rawNanos) {
        return rawNanos == 0L ? 1L : rawNanos;
    }

    /**
     * Computes monotonic elapsed milliseconds from {@code stampNanos} to {@code nowNanos}, clamping
     * negative deltas to {@code 0L} and returning {@link ServerEventCodec#ENTITY_EFFECT_ELAPSED_UNKNOWN}
     * when {@code stampNanos == 0L}.
     */
    static long elapsedMillis(long nowNanos, long stampNanos) {
        if (stampNanos == 0L) {
            return ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN;
        }
        long delta = nowNanos - stampNanos;
        return delta <= 0L ? 0L : delta / 1_000_000L;
    }

    static void stampEffectApplied(Object inst, long rawNowNanos) {
        if (inst instanceof MarrowMobEffectInstanceAccess acc) {
            long stamp = nonZeroNanoTime(rawNowNanos);
            acc.marrow$setAppliedNanos(stamp);
            acc.marrow$setUpdatedNanos(stamp);
        }
    }

    static void stampEffectUpdated(Object inst, long rawNowNanos) {
        if (inst instanceof MarrowMobEffectInstanceAccess acc) {
            acc.marrow$setUpdatedNanos(nonZeroNanoTime(rawNowNanos));
        }
    }

    /** Maps a {@link MobEffectCategory} to {@link HostQueryCodec} {@code EFFECT_CAT_*} ({@code 0..2}). */
    static byte effectCategoryCode(MobEffectCategory category) {
        if (category == null) {
            return HostQueryCodec.EFFECT_CAT_NEUTRAL;
        }
        return switch (category) {
            case BENEFICIAL -> HostQueryCodec.EFFECT_CAT_BENEFICIAL;
            case HARMFUL -> HostQueryCodec.EFFECT_CAT_HARMFUL;
            case NEUTRAL -> HostQueryCodec.EFFECT_CAT_NEUTRAL;
        };
    }

    /** Computes the shared {@code ENTITY_EFFECT_FLAG_*} category and visibility bits (bits {@code 0..5}). */
    static int effectBaseFlags(MobEffect effect, MobEffectInstance inst) {
        byte cat = effectCategoryCode(effect != null ? effect.getCategory() : null);
        return effectBaseFlags(cat, inst);
    }

    static int effectBaseFlags(byte category, MobEffectInstance inst) {
        int flags = ServerEventCodec.entityEffectCategoryFlag(category & 0xFF);
        if (flags == 0) {
            flags = ServerEventCodec.ENTITY_EFFECT_FLAG_NEUTRAL;
        }
        if (inst != null) {
            if (inst.isAmbient()) {
                flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_AMBIENT;
            }
            if (inst.isVisible()) {
                flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_VISIBLE;
            }
            if (inst.showIcon()) {
                flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_SHOW_ICON;
            }
        }
        return flags;
    }

    private int syncEntityEffects(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 12 || outCap < 4) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        int reqMax = PlayerOpsCodec.le32(in, 8);
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (!(e instanceof LivingEntity le) || reqMax <= 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        int cap = Math.min(Math.min(reqMax, ServerEventCodec.ENTITY_MAX_EFFECTS),
            (outCap - 4) / ServerEventCodec.ENTITY_EFFECT_BYTES);
        Collection<MobEffectInstance> active = le.getActiveEffects();
        int written = 0;
        for (MobEffectInstance inst : active) {
            if (written >= cap) {
                break;
            }
            if (inst == null) {
                continue;
            }
            Holder<MobEffect> holder = inst.getEffect();
            if (holder == null || !holder.isBound()) {
                continue;
            }
            MobEffect effect = holder.value();
            if (effect == null) {
                continue;
            }
            long hash = holderIdHash(holder, BuiltInRegistries.MOB_EFFECT);
            int flags = effectBaseFlags(effect, inst);
            int at = 4 + written * ServerEventCodec.ENTITY_EFFECT_BYTES;
            PlayerOpsCodec.putLe64(out, at, hash);
            PlayerOpsCodec.putLe32(out, at + 8, inst.getAmplifier());
            PlayerOpsCodec.putLe32(out, at + 12, inst.getDuration());
            PlayerOpsCodec.putLe32(out, at + 16, flags);
            written++;
        }
        PlayerOpsCodec.putLe32(out, 0, written);
        return 4 + written * ServerEventCodec.ENTITY_EFFECT_BYTES;
    }

    /**
     * Strictly read-only, server-thread handler for {@link PlayerOpsCodec#SYNC_OP_ENTITY_EFFECTS_EX}
     * ({@code WorldRead.entity_effects_ex}). Never loads chunks, reads NBT, or uses wall-clock time.
     * Returns {@code -1} on malformed buffers, or {@code 4 + count * 40} (with {@code count == 0}
     * when absent, removed, non-{@link LivingEntity}, invalid handle, off-thread, or stopping/stopped).
     */
    static int syncEntityEffectsEx(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.ENTITY_EFFECTS_EX_REQ_BYTES
            || in.length < PlayerOpsCodec.ENTITY_EFFECTS_EX_REQ_BYTES
            || out == null || outCap < 4 || out.length < outCap) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null || adapter.isServerStoppingOrStopped()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        int reqMax = PlayerOpsCodec.le32(in, 8);
        long gen = rawId >>> 32;
        int lowId = (int) rawId;
        if (rawId == 0L || gen == 0L || lowId == 0
            || (gen != 1L && gen != EntityAliasCodec.TRANSIENT_ENTITY_GEN)
            || reqMax <= 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, lowId);
        return encodeEntityEffectsEx(e, reqMax, System.nanoTime(), out, outCap);
    }

    /**
     * Encodes up to {@code min(reqMax, ENTITY_MAX_EFFECTS, (outCap - 4) / 40)} active effects of a
     * live server-side {@link LivingEntity} into {@code out[0..outCap)} relative to a single
     * monotonic {@code nowNanos} instant. Unpatched or NBT-loaded {@link MobEffectInstance} entries
     * report {@link ServerEventCodec#ENTITY_EFFECT_ELAPSED_UNKNOWN} with {@code HAS_*_TIME} clear.
     */
    static int encodeEntityEffectsEx(Entity e, int reqMax, long nowNanos, byte[] out, int outCap) {
        if (out == null || outCap < 4 || out.length < outCap) {
            return -1;
        }
        if (e == null || e.isRemoved() || !(e instanceof LivingEntity le)
            || !(le.level() instanceof ServerLevel) || reqMax <= 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        int cap = Math.min(Math.min(reqMax, ServerEventCodec.ENTITY_MAX_EFFECTS),
            (outCap - 4) / ServerEventCodec.ENTITY_EFFECT_EX_BYTES);
        if (cap <= 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Collection<MobEffectInstance> active = le.getActiveEffects();
        int written = 0;
        for (MobEffectInstance inst : active) {
            if (written >= cap) {
                break;
            }
            if (inst == null) {
                continue;
            }
            Holder<MobEffect> holder = inst.getEffect();
            if (holder == null || !holder.isBound()) {
                continue;
            }
            MobEffect effect = holder.value();
            if (effect == null) {
                continue;
            }
            long hash = holderIdHash(holder, BuiltInRegistries.MOB_EFFECT);
            byte category = effectCategoryCode(effect.getCategory());
            int flags = effectBaseFlags(category, inst);
            long appliedNanos = 0L;
            long updatedNanos = 0L;
            if (inst instanceof MarrowMobEffectInstanceAccess acc) {
                appliedNanos = acc.marrow$getAppliedNanos();
                updatedNanos = acc.marrow$getUpdatedNanos();
            }
            long appliedMs = elapsedMillis(nowNanos, appliedNanos);
            long updatedMs = elapsedMillis(nowNanos, updatedNanos);
            if (appliedMs != ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN) {
                flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_APPLIED_TIME;
            }
            if (updatedMs != ServerEventCodec.ENTITY_EFFECT_ELAPSED_UNKNOWN) {
                flags |= ServerEventCodec.ENTITY_EFFECT_FLAG_HAS_UPDATED_TIME;
            }
            int at = 4 + written * ServerEventCodec.ENTITY_EFFECT_EX_BYTES;
            int n = ServerEventCodec.encodeEntityEffectEx(
                out, at, outCap - at,
                hash, inst.getAmplifier(), inst.getDuration(),
                flags, category, appliedMs, updatedMs);
            if (n == ServerEventCodec.ENTITY_EFFECT_EX_BYTES) {
                written++;
            }
        }
        PlayerOpsCodec.putLe32(out, 0, written);
        return 4 + written * ServerEventCodec.ENTITY_EFFECT_EX_BYTES;
    }

    private static int writeUtf8I64Reply(String text, int maxTotal, byte[] out, int outCap) {
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        int total = Math.min(raw.length, maxTotal);
        // Back off to a valid UTF-8 boundary if truncated at maxTotal.
        while (total > 0 && total < raw.length && (raw[total] & 0xC0) == 0x80) {
            total--;
        }
        int copied = Math.min(total, outCap - 12);
        PlayerOpsCodec.putLe64(out, 0, total);
        PlayerOpsCodec.putLe32(out, 8, copied);
        if (copied > 0) {
            System.arraycopy(raw, 0, out, 12, copied);
        }
        return 12 + copied;
    }

    private int syncEntityDisplayName(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 12) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e == null) {
            PlayerOpsCodec.putLe64(out, 0, -1L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        Component name = e.getName();
        String s = name != null ? name.getString() : "";
        return writeUtf8I64Reply(s, ServerEventCodec.ENTITY_DISPLAY_NAME_MAX_BYTES, out, outCap);
    }

    private int syncUsernameForUuid(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16 || outCap < 12) {
            return -1;
        }
        long hi = PlayerOpsCodec.le64(in, 0);
        long lo = PlayerOpsCodec.le64(in, 8);
        if (hi == 0L && lo == 0L) {
            PlayerOpsCodec.putLe64(out, 0, -1L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        UUID uuid = new UUID(hi, lo);
        String resolved = null;
        ServerPlayer online = srv.getPlayerList().getPlayer(uuid);
        if (online != null) {
            resolved = online.getScoreboardName();
        } else if (srv.services() != null && srv.services().nameToIdCache() != null) {
            Optional<NameAndId> cached = srv.services().nameToIdCache().get(uuid);
            if (cached.isPresent()) {
                resolved = cached.get().name();
            }
        }
        if (resolved == null || resolved.isEmpty()) {
            PlayerOpsCodec.putLe64(out, 0, -1L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        return writeUtf8I64Reply(resolved, ServerEventCodec.USERNAME_MAX_BYTES, out, outCap);
    }

    private static long soundHolderHash(Optional<Holder<SoundEvent>> opt) {
        if (opt == null || opt.isEmpty()) {
            return 0L;
        }
        Holder<SoundEvent> h = opt.get();
        Optional<ResourceKey<SoundEvent>> key = h.unwrapKey();
        if (key.isPresent()) {
            return Xxh64.hash(key.get().identifier().toString());
        }
        SoundEvent ev = h.value();
        return (ev != null && ev.location() != null) ? Xxh64.hash(ev.location().toString()) : 0L;
    }

    private int syncBlockSounds(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 4 || outCap < 1 + ServerEventCodec.BLOCK_SOUNDS_BYTES) {
            return -1;
        }
        int stateId = PlayerOpsCodec.le32(in, 0);
        BlockState state = adapter.resolveBlockState(stateId, "SYNC_BLOCK_SOUNDS");
        ServerLevel lvl = srv.overworld();
        if (state == null || lvl == null) {
            out[0] = 0;
            return 1;
        }
        BlockSoundSet sounds = state.getSounds(lvl);
        if (sounds == null) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        PlayerOpsCodec.putLe64(out, 1, soundHolderHash(sounds.placeSound()));
        PlayerOpsCodec.putLe64(out, 9, soundHolderHash(sounds.breakSound()));
        PlayerOpsCodec.putLe64(out, 17, soundHolderHash(sounds.stepSound()));
        PlayerOpsCodec.putLe64(out, 25, soundHolderHash(sounds.hitSound()));
        PlayerOpsCodec.putLe64(out, 33, soundHolderHash(sounds.fallSound()));
        PlayerOpsCodec.putLe32(out, 41, Float.floatToRawIntBits(safeF32(sounds.volume())));
        PlayerOpsCodec.putLe32(out, 45, Float.floatToRawIntBits(safeF32(sounds.pitch())));
        return 1 + ServerEventCodec.BLOCK_SOUNDS_BYTES;
    }

    private int syncEntityItemTake(MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 12 || outCap < 24) {
            return -1;
        }
        long rawId = PlayerOpsCodec.le64(in, 0);
        long maxU = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 8));
        PlayerOpsCodec.putLe64(out, 0, 0L);
        PlayerOpsCodec.putLe64(out, 8, 0L);
        PlayerOpsCodec.putLe64(out, 16, 0L);
        if (maxU == 0L) {
            return 24;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (!(e instanceof ItemEntity ie) || ie.isRemoved()) {
            return 24;
        }
        ItemStack cur = ie.getItem();
        if (cur == null || cur.isEmpty()) {
            return 24;
        }
        int take = (int) Math.min(maxU, cur.getCount());
        if (take <= 0) {
            return 24;
        }
        ItemStack taken = cur.copyWithCount(take);
        long itemHash = adapter.itemHash(taken.getItem());
        int metaId = adapter.internItemStackMeta(taken);
        int rem = cur.getCount() - take;
        if (rem <= 0) {
            ie.setItem(ItemStack.EMPTY);
            ie.discard();
        } else {
            ie.setItem(cur.copyWithCount(rem));
        }
        adapter.invalidateServerEntityExtras(Mc264Adapter.liveEntityId(ie.getId()));
        PlayerOpsCodec.putLe64(out, 0, itemHash);
        PlayerOpsCodec.putLe64(out, 8, take);
        PlayerOpsCodec.putLe64(out, 16, Integer.toUnsignedLong(metaId));
        return 24;
    }

    // -----------------------------------------------------------------------
    // Server-domain CMD_PLAYER_OP sub-ops (15..19)
    // -----------------------------------------------------------------------

    private ParticleType<?> resolveParticleByHash64(long hash) {
        int size = BuiltInRegistries.PARTICLE_TYPE.size();
        Map<Long, ParticleType<?>> map = this.particleByHash64;
        if (map == null || this.particleRegistrySize != size) {
            HashMap<Long, ParticleType<?>> built = new HashMap<>(size * 2);
            for (ParticleType<?> pt : BuiltInRegistries.PARTICLE_TYPE) {
                Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(pt);
                if (key != null) {
                    built.put(Xxh64.hash(key.toString()), pt);
                }
            }
            this.particleByHash64 = built;
            this.particleRegistrySize = size;
            map = built;
        }
        return map.get(hash);
    }

    boolean handleSpawnParticle(Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != 88) {
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        long countU = Integer.toUnsignedLong(PlayerOpsCodec.le32(payload, offset + 12));
        long partHash = PlayerOpsCodec.le64(payload, offset + 16);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 24));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 32));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 40));
        double dx = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 48));
        double dy = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 56));
        double dz = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 64));
        float speed = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 72));
        int flags = PlayerOpsCodec.le32(payload, offset + 76);
        long extra = PlayerOpsCodec.le64(payload, offset + 80);
        if (countU > ServerEventCodec.PARTICLE_MAX_COUNT
            || (flags & ~ServerEventCodec.PARTICLE_FLAG_MASK) != 0
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)
            || !Float.isFinite(speed)) {
            return false;
        }
        if (Mc264PosedSpaceRegistry.SERVER.activeSpaceCount() > 0) {
            int[] outDim = new int[1];
            double[] out6 = new double[6];
            if (Mc264PosedSpaceRegistry.relayParticle(
                Mc264PosedSpaceRegistry.SERVER, dim, countU, x, y, z, dx, dy, dz, outDim, out6
            )) {
                dim = outDim[0];
                x = out6[0];
                y = out6[1];
                z = out6[2];
                dx = out6[3];
                dy = out6[4];
                dz = out6[5];
            }
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return true;
        }
        ParticleOptions opts;
        boolean wantItem = (flags & ServerEventCodec.PARTICLE_FLAG_ITEM) != 0;
        boolean wantBlock = (flags & ServerEventCodec.PARTICLE_FLAG_BLOCK) != 0;
        ParticleType<?> type = partHash != 0L ? resolveParticleByHash64(partHash) : null;
        if (wantBlock || type == ParticleTypes.BLOCK) {
            net.minecraft.world.level.block.state.BlockState bs = adapter.resolveBlockState((int) extra, "spawn_particle_block");
            if (bs == null || bs.isAir()) {
                return true;
            }
            opts = new net.minecraft.core.particles.BlockParticleOption(ParticleTypes.BLOCK, bs);
        } else if (wantItem || type == ParticleTypes.ITEM) {
            Item item = adapter.resolveItemByHash(extra);
            if (item == null || item == Items.AIR) {
                return true;
            }
            opts = new ItemParticleOption(ParticleTypes.ITEM, item);
        } else {
            if (type == null) {
                return true;
            }
            opts = Mc264Adapter.toParticleOptions(type, (int) extra, (int) (extra >>> 32));
            if (opts == null) {
                return true;
            }
        }
        boolean force = (flags & ServerEventCodec.PARTICLE_FLAG_FORCE) != 0;
        lvl.sendParticles(opts, force, force, x, y, z, (int) countU, dx, dy, dz, speed);
        return true;
    }

    /**
     * Resolves and splits one {@link PlayerOpsCodec#SUB_DROP_ITEM_EX} stack into at most
     * {@link PlayerOpsCodec#DROP_ITEM_EX_MAX_ENTITIES} {@link ItemStack}s, failing closed with an
     * empty list (never silently truncating) on invalid metadata, unknown items, or cap overflow.
     */
    List<ItemStack> resolveDropItemExStacks(Mc264Adapter adapter, long keyBits, long amount, long auxVal) {
        if (adapter == null || keyBits == 0L || amount <= 0L || amount > Integer.MAX_VALUE) {
            return List.of();
        }
        if (!PlayerOpsCodec.isValidDropItemExMeta(auxVal)) {
            runtime.diagnostics().error(
                "DROP_ITEM_EX_META_ID_INVALID",
                "DROP_ITEM_EX rejected invalid auxVal=0x" + Long.toHexString(auxVal)
            );
            return List.of();
        }
        ItemStack template = adapter.resolveStackTemplateForDrop(keyBits, (int) auxVal, "DROP_ITEM_EX_META");
        if (template == null || template.isEmpty()) {
            return List.of();
        }
        int maxStack = Math.max(1, template.getMaxStackSize());
        int needed = PlayerOpsCodec.dropItemExEntityCount(amount, maxStack);
        if (needed < 0) {
            runtime.diagnostics().error(
                "DROP_ITEM_EX_TOO_MANY",
                "DROP_ITEM_EX rejected split exceeding cap=" + PlayerOpsCodec.DROP_ITEM_EX_MAX_ENTITIES
                    + " (amount=" + amount + " maxStack=" + maxStack + ")"
            );
            return List.of();
        }
        ArrayList<ItemStack> toSpawn = new ArrayList<>(needed);
        long rem = amount;
        while (rem > 0L) {
            int n = (int) Math.min(rem, maxStack);
            toSpawn.add(template.copyWithCount(n));
            rem -= n;
        }
        return toSpawn;
    }

    boolean handleDropItemEx(Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != PlayerOpsCodec.DROP_ITEM_EX_CMD_BYTES) {
            runtime.diagnostics().error("DROP_ITEM_EX_BAD_LEN", "DROP_ITEM_EX bad length=" + length);
            return false;
        }
        int subFlags = PlayerOpsCodec.le16(payload, offset + 2);
        if (subFlags != 0) {
            runtime.diagnostics().error(
                "DROP_ITEM_EX_BAD_FLAGS",
                "DROP_ITEM_EX unknown subFlags=0x" + Integer.toHexString(subFlags)
            );
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        int pickupDelay = PlayerOpsCodec.le32(payload, offset + 12);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 16));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 24));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 32));
        double vx = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 40));
        double vy = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 48));
        double vz = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 56));
        long keyBits = PlayerOpsCodec.le64(payload, offset + 64);
        long amount = PlayerOpsCodec.le64(payload, offset + 72);
        long auxVal = PlayerOpsCodec.le64(payload, offset + 80);
        if (keyBits == 0L || amount <= 0L || amount > Integer.MAX_VALUE
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
            runtime.diagnostics().error(
                "DROP_ITEM_EX_INVALID",
                "DROP_ITEM_EX rejected key=0x" + Long.toHexString(keyBits) + " amount=" + amount
            );
            return false;
        }
        if (!PlayerOpsCodec.isValidDropItemExMeta(auxVal)) {
            runtime.diagnostics().error(
                "DROP_ITEM_EX_META_ID_INVALID",
                "DROP_ITEM_EX rejected invalid auxVal=0x" + Long.toHexString(auxVal)
            );
            return false;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            runtime.diagnostics().error("DROP_ITEM_EX_NO_DIM", "DROP_ITEM_EX unknown dim=" + dim);
            return true;
        }
        List<ItemStack> toSpawn = resolveDropItemExStacks(adapter, keyBits, amount, auxVal);
        if (toSpawn.isEmpty()) {
            return true;
        }
        for (ItemStack stack : toSpawn) {
            ItemEntity ie = new ItemEntity(lvl, x, y, z, stack, vx, vy, vz);
            if (pickupDelay < 0) {
                ie.setDefaultPickUpDelay();
            } else {
                ie.setPickUpDelay(Math.min(pickupDelay, 32767));
            }
            if (!lvl.addFreshEntity(ie)) {
                runtime.diagnostics().error(
                    "DROP_ITEM_EX_SPAWN_FAIL",
                    "DROP_ITEM_EX addFreshEntity returned false at dim=" + dim
                        + " pos=(" + x + "," + y + "," + z + ") count=" + stack.getCount()
                );
            }
        }
        return true;
    }

    boolean handleEntityHeal(MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != 20) {
            return false;
        }
        long rawId = PlayerOpsCodec.le64(payload, offset + 8);
        float amount = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 16));
        if (!Float.isFinite(amount) || amount < 0.0f) {
            return false;
        }
        if (amount == 0.0f) {
            return true;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e instanceof LivingEntity le && !le.isRemoved()) {
            if (le.getHealth() <= 0.0f) {
                // Allow non-player totem saves inside HOOK_LIVING_DEATH(TOTEM_CHECK) where vanilla heal() is a no-op at 0 HP.
                le.setHealth(Math.min(amount, le.getMaxHealth()));
            } else {
                le.heal(amount);
            }
        }
        return true;
    }

    boolean handleEntitySetFire(MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != 20) {
            return false;
        }
        long rawId = PlayerOpsCodec.le64(payload, offset + 8);
        int ticks = PlayerOpsCodec.le32(payload, offset + 16);
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e != null && !e.isRemoved()) {
            if (ticks <= 0) {
                e.clearFire();
            } else {
                e.setRemainingFireTicks(ticks);
            }
        }
        return true;
    }

    boolean handleEntityKnockback(MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (length != 36) {
            return false;
        }
        long rawId = PlayerOpsCodec.le64(payload, offset + 8);
        float strength = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 16));
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 20));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 28));
        if (!Float.isFinite(strength) || strength < 0.0f || !Double.isFinite(x) || !Double.isFinite(z)) {
            return false;
        }
        Entity e = adapter.resolveTargetEntity(srv, rawId, (int) rawId);
        if (e instanceof LivingEntity le && !le.isRemoved() && le.level() instanceof ServerLevel lvl) {
            le.knockback(strength, x, z, lvl.damageSources().generic(), 0.0f);
        }
        return true;
    }

    /** Lets {@code mob} swim at the surface and find paths across water ({@code ENT_FLOAT}). */
    static void addFloatGoal(MarrowEntity mob) {
        // The constructor of FloatGoal also turns on canFloat of the navigation.
        mob.getGoalSelector().addGoal(0, new FloatGoal(mob));
    }
}
