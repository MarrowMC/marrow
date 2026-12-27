package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import java.lang.ref.WeakReference;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageSources;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.behavior.AnimalPanic;
import net.minecraft.world.entity.ai.behavior.BehaviorControl;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.PanicGoal;
import net.minecraft.world.entity.ai.goal.WrappedGoal;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.memory.MemoryStatus;
import net.minecraft.world.entity.animal.Animal;
import net.minecraft.world.entity.animal.armadillo.Armadillo;
import net.minecraft.world.entity.animal.axolotl.Axolotl;
import net.minecraft.world.entity.animal.equine.AbstractHorse;
import net.minecraft.world.entity.animal.nautilus.ZombieNautilus;
import net.minecraft.world.entity.animal.panda.Panda;
import net.minecraft.world.entity.animal.polarbear.PolarBear;
import net.minecraft.world.entity.animal.wolf.Wolf;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.ServerExplosion;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe hooks and {@link HostCallCodec} handlers ({@code 165..168}, {@code 172}, {@code 174}, {@code 176}) for:
 * <ul>
 *   <li>{@code .ExplosionDetonate} ({@link HostCoreRuntime#EXT_HOOK_ID_EXPLOSION_DETONATE})</li>
 *   <li>{@code WorldRead.animal_can_breed_with} ({@code 151})</li>
 *   <li>{@code WorldWrite.animal_set_in_love} ({@code 152})</li>
 *   <li>{@code WorldWrite.explosion_targets} ({@code 153})</li>
 *   <li>{@code WorldWrite.explosion_remove} ({@code 154})</li>
 *   <li>{@code WorldWrite.entity_set_age} ({@code 172})</li>
 *   <li>{@code WorldWrite.entity_play_ambient_sound} ({@code 174})</li>
 *   <li>{@code WorldWrite.entity_panic} ({@code 176})</li>
 * </ul>
 */
public final class Mc264ExplosionAnimalOps {
    private static final float MIN_HURT_RADIUS = 1.0E-5f;
    private static final int MAX_LOVE_TICKS = 72_000;
    // Half of LivingEntity.getLastDamageSource()'s 40-tick window so synthetic panic never drops early.
    private static final long PANIC_REFRESH_INTERVAL_TICKS = 20L;

    private static final class ActivePanic {
        final WeakReference<PathfinderMob> mobRef;
        final WeakReference<Level> levelRef;
        final WeakReference<LivingEntity> attackerRef;
        final DamageSource source;
        final long expireGameTime;
        final boolean hasBrainPanic;
        final boolean isVillagerPanic;
        long lastRefreshGameTime;

        ActivePanic(
            PathfinderMob mob,
            Level level,
            LivingEntity attacker,
            DamageSource source,
            long expireGameTime,
            long lastRefreshGameTime,
            boolean hasBrainPanic,
            boolean isVillagerPanic
        ) {
            this.mobRef = new WeakReference<>(mob);
            this.levelRef = new WeakReference<>(level);
            this.attackerRef = attacker != null ? new WeakReference<>(attacker) : null;
            this.source = source;
            this.expireGameTime = expireGameTime;
            this.lastRefreshGameTime = lastRefreshGameTime;
            this.hasBrainPanic = hasBrainPanic;
            this.isVillagerPanic = isVillagerPanic;
        }
    }

    private static final ConcurrentHashMap<Integer, ActivePanic> ACTIVE_PANICS = new ConcurrentHashMap<>();
    private static volatile int activePanicCount;

    private static final class ActiveExplosion {
        final ServerExplosion owner;
        final BlockPos[] blocks;
        final int[] entityMcIds;
        final long[] entityBits;
        final BitSet removedBlocks;
        final BitSet removedEntities;
        boolean inCallback;
        boolean cancelEntities;
        HashSet<Integer> removedEntityIdSet;

        ActiveExplosion(ServerExplosion owner, BlockPos[] blocks, int[] entityMcIds, long[] entityBits) {
            this.owner = owner;
            this.blocks = blocks;
            this.entityMcIds = entityMcIds;
            this.entityBits = entityBits;
            this.removedBlocks = new BitSet(blocks.length);
            this.removedEntities = new BitSet(entityMcIds.length);
        }
    }

    private static final ThreadLocal<ArrayDeque<ActiveExplosion>> STACK =
        ThreadLocal.withInitial(ArrayDeque::new);

    private Mc264ExplosionAnimalOps() {}

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_ANIMAL_CAN_BREED_WITH -> hcAnimalCanBreedWith(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ANIMAL_SET_IN_LOVE -> hcAnimalSetInLove(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_EXPLOSION_TARGETS -> hcExplosionTargets(in, inLen, out, outCap);
            case HostCallCodec.HC_EXPLOSION_REMOVE -> hcExplosionRemove(in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_SET_AGE -> hcEntitySetAge(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_PLAY_AMBIENT_SOUND -> hcEntityPlayAmbientSound(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_PANIC -> hcEntityPanic(ad, in, inLen, out, outCap);
            default -> HostCallCodec.HC_ERR_UNKNOWN_OP;
        };
    }

    /**
     * {@code beforeInvoke} on {@code ServerExplosion.hurtEntities()} inside {@code ServerExplosion.explode()}.
     * Always pushes a frame (paired with {@link #onExplodeExit()}) when an explosion enters {@code explode()}.
     */
    public static void onBeforeHurtEntities(ServerExplosion exp, List<BlockPos> blocks, boolean fire) {
        if (exp == null || blocks == null) return;
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch()) return;
        ServerLevel sl = exp.level();
        Vec3 c = exp.center();
        float radius = exp.radius();
        Entity src = exp.getDirectSourceEntity();
        if (sl == null || c == null || !Float.isFinite(radius) || radius < 0.0f) return;
        ArrayDeque<ActiveExplosion> st = STACK.get();

        int bCount = Math.min(blocks.size(), HostCallCodec.EXPLOSION_MAX_BLOCKS);
        BlockPos[] bSnap = new BlockPos[bCount];
        for (int i = 0; i < bCount; i++) {
            bSnap[i] = blocks.get(i);
        }

        List<Entity> cand = List.of();
        if (radius >= MIN_HURT_RADIUS) {
            float d = radius * 2.0f;
            int x0 = Mth.floor(c.x - d - 1.0d);
            int x1 = Mth.floor(c.x + d + 1.0d);
            int y0 = Mth.floor(c.y - d - 1.0d);
            int y1 = Mth.floor(c.y + d + 1.0d);
            int z0 = Mth.floor(c.z - d - 1.0d);
            int z1 = Mth.floor(c.z + d + 1.0d);
            cand = sl.getEntities(src, new AABB(x0, y0, z0, x1, y1, z1));
        }
        int eCount = Math.min(cand.size(), HostCallCodec.EXPLOSION_MAX_ENTITIES);
        int[] eIds = new int[eCount];
        long[] eBits = new long[eCount];
        for (int i = 0; i < eCount; i++) {
            int id = cand.get(i).getId();
            eIds[i] = id;
            eBits[i] = Mc264Adapter.liveEntityId(id);
        }

        ActiveExplosion ctx = new ActiveExplosion(exp, bSnap, eIds, eBits);
        ctx.inCallback = true;
        st.push(ctx);
        boolean cancelled;
        try {
            long srcBits = src != null ? Mc264Adapter.liveEntityId(src.getId()) : 0L;
            cancelled = rt.dispatchExplosionDetonate(
                Mc264Adapter.dimensionId(sl), c.x, c.y, c.z, radius, srcBits, bCount, eCount,
                blockInteractionCode(exp.getBlockInteraction()), fire);
        } finally {
            ctx.inCallback = false;
        }

        if (cancelled) {
            blocks.clear();
            ctx.cancelEntities = true;
            return;
        }
        if (!ctx.removedBlocks.isEmpty()) {
            int origSize = blocks.size();
            ArrayList<BlockPos> kept = new ArrayList<>(origSize - ctx.removedBlocks.cardinality());
            for (int i = 0; i < origSize; i++) {
                if (i >= bCount || !ctx.removedBlocks.get(i)) {
                    kept.add(blocks.get(i));
                }
            }
            blocks.clear();
            blocks.addAll(kept);
        }
        if (!ctx.removedEntities.isEmpty()) {
            HashSet<Integer> rem = new HashSet<>(ctx.removedEntities.cardinality() * 2);
            for (int i = ctx.removedEntities.nextSetBit(0); i >= 0; i = ctx.removedEntities.nextSetBit(i + 1)) {
                rem.add(Integer.valueOf(eIds[i]));
            }
            ctx.removedEntityIdSet = rem;
        }
    }

    /** Maps {@link Explosion.BlockInteraction} to {@code MEX1} {@code EXPLOSION_*} wire codes. */
    static int blockInteractionCode(Explosion.BlockInteraction bi) {
        if (bi == null) {
            return HostCallCodec.EXPLOSION_KEEP;
        }
        return switch (bi) {
            case KEEP -> HostCallCodec.EXPLOSION_KEEP;
            case DESTROY -> HostCallCodec.EXPLOSION_DESTROY;
            case DESTROY_WITH_DECAY -> HostCallCodec.EXPLOSION_DESTROY_WITH_DECAY;
            case TRIGGER_BLOCK -> HostCallCodec.EXPLOSION_TRIGGER;
        };
    }

    /** {@code redirectInvoke} on {@code ServerLevel.getEntities(Entity, AABB)} inside {@code ServerExplosion.hurtEntities()}. */
    public static List<Entity> filterHurtEntities(ServerLevel sl, Entity source, AABB box) {
        ArrayDeque<ActiveExplosion> st = STACK.get();
        ActiveExplosion ctx = st.peek();
        if (ctx != null && ctx.cancelEntities) {
            return List.of();
        }
        List<Entity> raw = sl.getEntities(source, box);
        if (ctx == null || ctx.removedEntityIdSet == null || ctx.removedEntityIdSet.isEmpty() || raw.isEmpty()) {
            return raw;
        }
        ArrayList<Entity> kept = new ArrayList<>(raw.size());
        for (Entity e : raw) {
            if (!ctx.removedEntityIdSet.contains(Integer.valueOf(e.getId()))) {
                kept.add(e);
            }
        }
        return kept;
    }

    /** {@code exit} hook on {@code ServerExplosion.explode()} popping the active explosion frame. */
    public static void onExplodeExit(ServerExplosion exp) {
        ArrayDeque<ActiveExplosion> st = STACK.get();
        if (!st.isEmpty() && st.peek().owner == exp) {
            st.pop();
        }
        if (st.isEmpty()) {
            STACK.remove();
        }
    }

    private static ActiveExplosion activeCallback() {
        ActiveExplosion ctx = STACK.get().peek();
        return (ctx != null && ctx.inCallback) ? ctx : null;
    }

    // in: kind:u8@0, pad[3], start:u32@4, max_items:u32@8 (12 B)
    // out: total:u32@0, written:u32@4, entries[written * stride]@8
    private static int hcExplosionTargets(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        int kind = in[0] & 0xFF;
        if (kind != HostCallCodec.EXPLOSION_TARGET_BLOCKS && kind != HostCallCodec.EXPLOSION_TARGET_ENTITIES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        long start = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 4));
        int reqMax = HostCallCodec.getLe32(in, 8);
        if (reqMax < 0) return HostCallCodec.HC_ERR_BAD_ARG;
        HostCallCodec.putLe32(out, 0, 0);
        HostCallCodec.putLe32(out, 4, 0);
        ActiveExplosion ctx = activeCallback();
        if (ctx == null) return 8;
        if (kind == HostCallCodec.EXPLOSION_TARGET_BLOCKS) {
            int total = ctx.blocks.length;
            int maxFit = Math.min(Math.min(reqMax, HostCallCodec.EXPLOSION_TARGETS_PAGE_MAX), (outCap - 8) / 12);
            int w = 0;
            for (long i = start; i < total && w < maxFit; i++) {
                BlockPos bp = ctx.blocks[(int) i];
                int off = 8 + w * 12;
                HostCallCodec.putLe32(out, off, bp.getX());
                HostCallCodec.putLe32(out, off + 4, bp.getY());
                HostCallCodec.putLe32(out, off + 8, bp.getZ());
                w++;
            }
            HostCallCodec.putLe32(out, 0, total);
            HostCallCodec.putLe32(out, 4, w);
            return 8 + w * 12;
        }
        int total = ctx.entityBits.length;
        int maxFit = Math.min(Math.min(reqMax, HostCallCodec.EXPLOSION_TARGETS_PAGE_MAX), (outCap - 8) / 8);
        int w = 0;
        for (long i = start; i < total && w < maxFit; i++) {
            HostCallCodec.putLe64(out, 8 + w * 8, ctx.entityBits[(int) i]);
            w++;
        }
        HostCallCodec.putLe32(out, 0, total);
        HostCallCodec.putLe32(out, 4, w);
        return 8 + w * 8;
    }

    // in: kind:u8@0, pad[3], count:u32@4, indices[count]*4@8 -> out: ok:u8 (1 B)
    private static int hcExplosionRemove(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int kind = in[0] & 0xFF;
        int count = HostCallCodec.getLe32(in, 4);
        if ((kind != HostCallCodec.EXPLOSION_TARGET_BLOCKS && kind != HostCallCodec.EXPLOSION_TARGET_ENTITIES)
            || count < 0 || count > HostCallCodec.EXPLOSION_REMOVE_BATCH_MAX
            || inLen != 8 + count * 4) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        ActiveExplosion ctx = activeCallback();
        if (ctx == null) {
            out[0] = 0;
            return 1;
        }
        BitSet bs = kind == HostCallCodec.EXPLOSION_TARGET_BLOCKS ? ctx.removedBlocks : ctx.removedEntities;
        int limit = kind == HostCallCodec.EXPLOSION_TARGET_BLOCKS ? ctx.blocks.length : ctx.entityBits.length;
        for (int i = 0; i < count; i++) {
            int idx = HostCallCodec.getLe32(in, 8 + i * 4);
            if (idx >= 0 && idx < limit) {
                bs.set(idx);
            }
        }
        out[0] = 1;
        return 1;
    }

    /**
     * Server-only, read-only handler for {@link CombatEntityCodec#SYNC_OP_EXPLOSION_TARGET_REMOVED}
     * ({@code kind:u8@0, pad:u8[3]@1, index:u32@4 -> removed:u8}). Zero side effects.
     */
    static int syncExplosionTargetRemoved(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != CombatEntityCodec.EXPLOSION_TARGET_REMOVED_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in[1] != 0 || in[2] != 0 || in[3] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        int kind = in[0] & 0xFF;
        long index = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 4));
        out[0] = isTargetRemovedInActiveCallback(kind, index) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Returns {@code true} iff an active {@code .ExplosionDetonate} callback on this thread marked {@code index} removed. */
    static boolean isTargetRemovedInActiveCallback(int kind, long index) {
        if (index < 0L) return false;
        ActiveExplosion ctx = activeCallback();
        if (ctx == null) return false;
        if (kind == HostCallCodec.EXPLOSION_TARGET_BLOCKS) {
            return index < ctx.blocks.length && ctx.removedBlocks.get((int) index);
        }
        if (kind == HostCallCodec.EXPLOSION_TARGET_ENTITIES) {
            return index < ctx.entityBits.length && ctx.removedEntities.get((int) index);
        }
        return false;
    }

    /** Package-private helper for unit tests exercising {@code hcExplosionRemove} and {@link #isTargetRemovedInActiveCallback}. */
    static void withTestExplosion(BlockPos[] blocks, long[] entityBits, Runnable body) {
        ActiveExplosion ctx = new ActiveExplosion(null, blocks, new int[entityBits.length], entityBits);
        ctx.inCallback = true;
        ArrayDeque<ActiveExplosion> st = STACK.get();
        st.push(ctx);
        try {
            body.run();
        } finally {
            ctx.inCallback = false;
            if (!st.isEmpty() && st.peek() == ctx) {
                st.pop();
            }
            if (st.isEmpty()) {
                STACK.remove();
            }
        }
    }

    // in: entity_bits:u64@0, item_hash:u64@8, meta_id:u32@16 (20 B) -> out: ok:u8 (1 B)
    private static int hcAnimalCanBreedWith(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 1;
        long entityBits = HostCallCodec.getLe64(in, 0);
        long itemHash = HostCallCodec.getLe64(in, 8);
        int metaId = HostCallCodec.getLe32(in, 16);
        if (entityBits == 0L || metaId == ComponentInternBridge.META_ID_INVALID) return 1;
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(ent instanceof Animal a) || a.isRemoved() || !a.isAlive()) return 1;
        if (a.getAge() != 0 || !a.canFallInLove() || a.isInLove()) return 1;
        if (a instanceof AbstractHorse horse && !horse.isTamed()) return 1;
        if (itemHash == 0L) {
            out[0] = 1;
            return 1;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return 1;
        ItemStack stack = metaId == ComponentInternBridge.META_ID_EMPTY
            ? new ItemStack(item, 1)
            : ad.buildItemStack(item, itemHash, 1, metaId, "ANIMAL_BREED_META");
        if (stack == null || stack.isEmpty()) return 1;
        boolean ok;
        if (a instanceof AbstractHorse) {
            ok = stack.is(Items.GOLDEN_CARROT) || stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE);
        } else {
            ok = a.isFood(stack);
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    // in: entity_bits:u64@0, player_id:u32@8, ticks:i32@12 (16 B) -> out: ok:u8 (1 B)
    private static int hcAnimalSetInLove(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        long entityBits = HostCallCodec.getLe64(in, 0);
        int playerId = HostCallCodec.getLe32(in, 8);
        int ticks = HostCallCodec.getLe32(in, 12);
        if (ticks < 0 || ticks > MAX_LOVE_TICKS) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || entityBits == 0L) return 1;
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(ent instanceof Animal a) || a.isRemoved() || !a.isAlive() || a.getAge() != 0) return 1;
        ServerPlayer sp = null;
        if (playerId != 0) {
            for (ServerPlayer p : srv.getPlayerList().getPlayers()) {
                if (p.getId() == playerId && !p.isRemoved()) {
                    sp = p;
                    break;
                }
            }
        }
        a.setInLove(sp);
        if (ticks > 0) {
            a.setInLoveTime(ticks);
        }
        out[0] = 1;
        return 1;
    }

    // in: entity_bits:u64@0, age:i32@8 (12 B) -> out: ok:u8 (1 B)
    private static int hcEntitySetAge(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || in.length < 12) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1 || out.length < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        long entityBits = HostCallCodec.getLe64(in, 0);
        int age = HostCallCodec.getLe32(in, 8);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || entityBits == 0L) return 1;
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        out[0] = (byte) (applyEntitySetAge(ent, age) ? 1 : 0);
        return 1;
    }

    static boolean applyEntitySetAge(Entity ent, int age) {
        if (!(ent instanceof AgeableMob am) || am.isRemoved() || !am.isAlive()) return false;
        if (am.level() == null || am.level().isClientSide()) return false;
        if (age < 0 && !am.canBeABaby()) return false;
        am.setAge(age);
        if (age != 0 && am instanceof Animal a) {
            a.resetLove();
        }
        return true;
    }

    // in: entity_bits:u64@0 (8 B) -> out: ok:u8 (1 B)
    private static int hcEntityPlayAmbientSound(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8 || in.length < 8) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1 || out.length < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = 0;
        long entityBits = HostCallCodec.getLe64(in, 0);
        if (entityBits == 0L || ad == null || ad.isServerStoppingOrStopped()) return 1;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null
            || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        out[0] = (byte) (applyEntityPlayAmbientSound(ent) ? 1 : 0);
        return 1;
    }

    static boolean applyEntityPlayAmbientSound(Entity ent) {
        if (!(ent instanceof Mob mob) || mob.isRemoved() || !mob.isAlive()) return false;
        if (mob.level() == null || mob.level().isClientSide()) return false;
        mob.playAmbientSound();
        return true;
    }

    // in: entity_bits:u64@0, attacker_bits:u64@8, ticks:i32@16 (20 B) -> out: ok:u8 (1 B)
    private static int hcEntityPanic(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.ENTITY_PANIC_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        long entityBits = HostCallCodec.getLe64(in, 0);
        long attackerBits = HostCallCodec.getLe64(in, 8);
        int ticks = HostCallCodec.getLe32(in, 16);
        if (entityBits == 0L || !HostCallCodec.isValidEntityPanicTicks(ticks)) {
            return 1;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        Entity ent = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        Entity att = attackerBits != 0L ? ad.resolveTargetEntity(srv, attackerBits, (int) attackerBits) : null;
        out[0] = (byte) (applyEntityPanic(ent, att, ticks) ? 1 : 0);
        return 1;
    }

    private static boolean hasPanicGoal(PathfinderMob mob) {
        GoalSelector gs = mob.getGoalSelector();
        if (gs == null) return false;
        for (WrappedGoal wg : gs.getAvailableGoals()) {
            if (wg != null && wg.getGoal() instanceof PanicGoal) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasBrainAnimalPanic(PathfinderMob mob, Brain<?> brain) {
        if (brain == null || brain.isBrainDead()) return false;
        // In 26.4.1, Axolotl and ZombieNautilus register IS_PANICKING (via AnimalMakeLove /
        // FollowTemptation) and HURT_BY (via HurtBySensor) without installing AnimalPanic.
        // Hoglin registers IS_PANICKING via AnimalMakeLove without HURT_BY or AnimalPanic.
        if (mob instanceof Axolotl || mob instanceof ZombieNautilus) return false;
        return brain.checkMemory(MemoryModuleType.IS_PANICKING, MemoryStatus.REGISTERED)
            && brain.checkMemory(MemoryModuleType.HURT_BY, MemoryStatus.REGISTERED);
    }

    private static boolean usesEnvironmentalPanicOnly(PathfinderMob mob) {
        return mob instanceof Wolf
            || mob instanceof Panda
            || mob instanceof Armadillo
            || (mob instanceof PolarBear && !mob.isBaby());
    }

    private static DamageSource createPanicDamageSource(
        DamageSources sources,
        PathfinderMob mob,
        LivingEntity attacker
    ) {
        if (attacker == null || usesEnvironmentalPanicOnly(mob)) {
            // Fresh instance so identity checks never alias a real lightning strike.
            // minecraft:lightning_bolt is in #minecraft:panic_environmental_causes (and thus
            // #minecraft:panic_causes) and is not in #minecraft:is_fire.
            return new DamageSource(sources.lightningBolt().typeHolder());
        }
        if (attacker instanceof Player player) {
            return sources.playerAttack(player);
        }
        return sources.mobAttack(attacker);
    }

    private static <U> void eraseMemoryIfSame(Brain<?> brain, MemoryModuleType<U> type, U expected) {
        if (expected == null || !brain.checkMemory(type, MemoryStatus.VALUE_PRESENT)) return;
        if (brain.getMemory(type).orElse(null) == expected) {
            brain.eraseMemory(type);
        }
    }

    @SuppressWarnings({"unchecked", "deprecation"})
    private static <E extends PathfinderMob> void stopRunningAnimalPanic(
        ServerLevel sl,
        E mob,
        Brain<?> brain,
        long gameTime
    ) {
        for (BehaviorControl<?> bc : brain.getRunningBehaviors()) {
            if (bc instanceof AnimalPanic<?> ap) {
                ((AnimalPanic<E>) ap).doStop(sl, mob, gameTime);
            }
        }
    }

    /**
     * Starts or refreshes vanilla panic AI on a live server-side {@link PathfinderMob} for
     * {@code ticks} ({@code 1..=1200}) without dealing damage, playing hurt sounds, flashing red,
     * applying knockback, firing hurt hooks, or calling {@link LivingEntity#setLastHurtByMob}.
     */
    static boolean applyEntityPanic(Entity ent, Entity rawAttacker, int ticks) {
        if (!HostCallCodec.isValidEntityPanicTicks(ticks)) return false;
        if (!(ent instanceof PathfinderMob mob) || mob.isRemoved() || !mob.isAlive() || mob.isNoAi()) {
            return false;
        }
        Level lvl = mob.level();
        if (lvl == null || lvl.isClientSide()) return false;
        DamageSources sources = lvl.damageSources();
        if (sources == null) return false;

        Brain<?> brain = mob.getBrain();
        boolean goalPanic = hasPanicGoal(mob);
        boolean brainPanic = hasBrainAnimalPanic(mob, brain);
        boolean villagerPanic = mob instanceof Villager
            && brain != null
            && !brain.isBrainDead()
            && brain.checkMemory(MemoryModuleType.HURT_BY, MemoryStatus.REGISTERED);
        if (!goalPanic && !brainPanic && !villagerPanic) {
            return false;
        }

        Integer key = Integer.valueOf(mob.getId());
        ActivePanic prev = ACTIVE_PANICS.get(key);
        if (prev == null && ACTIVE_PANICS.size() >= HostCallCodec.ENTITY_PANIC_MAX_TRACKED) {
            return false;
        }

        LivingEntity attacker = null;
        if (rawAttacker instanceof LivingEntity le
            && le != mob
            && !le.isRemoved()
            && le.isAlive()
            && le.level() == lvl) {
            attacker = le;
        }

        DamageSource source = createPanicDamageSource(sources, mob, attacker);
        long now = lvl.getGameTime();
        long expire = (Long.MAX_VALUE - now < ticks) ? Long.MAX_VALUE : now + ticks;

        // PanicGoal.shouldPanic() and HurtBySensor.doTick() both read getLastDamageSource()
        // (40-tick window). Never call setLastHurtByMob: that triggers HurtByTargetGoal on neutral
        // mobs and ReputationEventType.VILLAGER_HURT on villagers.
        mob.setLastDamageSource(source);

        if (brainPanic || villagerPanic) {
            if (brainPanic) {
                brain.setMemoryWithExpiry(MemoryModuleType.IS_PANICKING, Boolean.TRUE, ticks);
            }
            if (brain.checkMemory(MemoryModuleType.HURT_BY, MemoryStatus.REGISTERED)) {
                brain.setMemoryWithExpiry(MemoryModuleType.HURT_BY, source, ticks);
            }
            if (brain.checkMemory(MemoryModuleType.HURT_BY_ENTITY, MemoryStatus.REGISTERED)) {
                if (attacker != null) {
                    brain.setMemoryWithExpiry(MemoryModuleType.HURT_BY_ENTITY, attacker, ticks);
                } else if (prev != null && prev.attackerRef != null) {
                    eraseMemoryIfSame(brain, MemoryModuleType.HURT_BY_ENTITY, prev.attackerRef.get());
                }
            }
        }

        ACTIVE_PANICS.put(key, new ActivePanic(
            mob, lvl, attacker, source, expire, now, brainPanic, villagerPanic));
        activePanicCount = ACTIVE_PANICS.size();
        return true;
    }

    /**
     * Refreshes or expires active synthetic {@link #applyEntityPanic} entries once per server tick.
     * Single volatile read when idle; never overwrites or clears a real damage source that replaced
     * the synthetic one.
     */
    static void tickActivePanics() {
        if (activePanicCount == 0) return;
        Iterator<Map.Entry<Integer, ActivePanic>> it = ACTIVE_PANICS.entrySet().iterator();
        while (it.hasNext()) {
            ActivePanic ap = it.next().getValue();
            PathfinderMob mob = ap.mobRef.get();
            Level lvl = ap.levelRef.get();
            if (mob == null || lvl == null || mob.isRemoved() || !mob.isAlive()
                || mob.isNoAi() || mob.level() != lvl || lvl.isClientSide()) {
                it.remove();
                continue;
            }
            long now = lvl.getGameTime();
            DamageSource cur = mob.getLastDamageSource();
            if (cur != null && cur != ap.source) {
                // A real hit replaced our synthetic source; yield to vanilla combat state.
                it.remove();
                continue;
            }
            if (now >= ap.expireGameTime) {
                if (cur == ap.source) {
                    mob.setLastDamageSource(null);
                }
                if (ap.hasBrainPanic || ap.isVillagerPanic) {
                    Brain<?> brain = mob.getBrain();
                    if (brain != null && !brain.isBrainDead()) {
                        eraseMemoryIfSame(brain, MemoryModuleType.HURT_BY, ap.source);
                        if (ap.attackerRef != null) {
                            eraseMemoryIfSame(brain, MemoryModuleType.HURT_BY_ENTITY, ap.attackerRef.get());
                        }
                        if (ap.hasBrainPanic) {
                            if (lvl instanceof ServerLevel sl) {
                                stopRunningAnimalPanic(sl, mob, brain, now);
                            }
                            brain.eraseMemory(MemoryModuleType.IS_PANICKING);
                        }
                    }
                }
                it.remove();
                continue;
            }
            if (cur == null || now - ap.lastRefreshGameTime >= PANIC_REFRESH_INTERVAL_TICKS) {
                mob.setLastDamageSource(ap.source);
                ap.lastRefreshGameTime = now;
            }
            if (ap.hasBrainPanic || ap.isVillagerPanic) {
                Brain<?> brain = mob.getBrain();
                if (brain != null && !brain.isBrainDead()) {
                    long rem = ap.expireGameTime - now;
                    if (ap.hasBrainPanic
                        && brain.checkMemory(MemoryModuleType.IS_PANICKING, MemoryStatus.VALUE_ABSENT)) {
                        brain.setMemoryWithExpiry(MemoryModuleType.IS_PANICKING, Boolean.TRUE, rem);
                    }
                    if (brain.checkMemory(MemoryModuleType.HURT_BY, MemoryStatus.VALUE_ABSENT)) {
                        brain.setMemoryWithExpiry(MemoryModuleType.HURT_BY, ap.source, rem);
                    }
                    if (ap.attackerRef != null
                        && brain.checkMemory(MemoryModuleType.HURT_BY_ENTITY, MemoryStatus.VALUE_ABSENT)) {
                        LivingEntity att = ap.attackerRef.get();
                        if (att != null && !att.isRemoved() && att.isAlive() && att.level() == lvl) {
                            brain.setMemoryWithExpiry(MemoryModuleType.HURT_BY_ENTITY, att, rem);
                        }
                    }
                }
            }
        }
        activePanicCount = ACTIVE_PANICS.size();
    }

    /** Evicts any tracked synthetic panic entry when an entity stops being tracked on the server. */
    static void removeEntity(int entityId) {
        if (activePanicCount == 0) return;
        if (ACTIVE_PANICS.remove(Integer.valueOf(entityId)) != null) {
            activePanicCount = ACTIVE_PANICS.size();
        }
    }

    /** Clears all tracked synthetic panic entries (server start, stop, or adapter reset). */
    static void resetPanics() {
        if (activePanicCount == 0 && ACTIVE_PANICS.isEmpty()) return;
        ACTIVE_PANICS.clear();
        activePanicCount = 0;
    }

    /** Returns the number of currently tracked synthetic panic entries (for tests). */
    static int activePanicCount() {
        return ACTIVE_PANICS.size();
    }

    // ---- .AnimalBreed (EXT_HOOK_ID_ANIMAL_BREED = 32) ----

    /** Vanilla parent breeding cooldown in ticks (matches {@code Animal.finalizeSpawnChildFromBreeding}). */
    static final int BREED_COOLDOWN_TICKS = 6000;

    private static final ThreadLocal<Entity> ACTIVE_BREED_BABY = new ThreadLocal<>();
    private static final ThreadLocal<Entity> CANCELLED_BREED_BABY = new ThreadLocal<>();
    private static volatile int activeBreedDepth;
    private static volatile int cancelledBreedPending;

    /**
     * Returns the currently scoped, not-yet-added {@code .AnimalBreed} baby when {@code mcId}
     * matches its assigned entity ID, or {@code null} outside {@code on_animal_breed}.
     */
    static Entity findActiveBreedBaby(int mcId) {
        if (activeBreedDepth == 0 || mcId == 0) {
            return null;
        }
        Entity e = ACTIVE_BREED_BABY.get();
        if (e == null || e.isRemoved()) {
            return null;
        }
        try {
            return e.getId() == mcId ? e : null;
        } catch (IllegalStateException unassigned) {
            return null;
        }
    }

    /** Returns {@code true} when {@code e} is the active, not-yet-added {@code .AnimalBreed} baby on this thread. */
    static boolean isActiveBreedBaby(Entity e) {
        return activeBreedDepth != 0 && e != null && ACTIVE_BREED_BABY.get() == e;
    }

    /**
     * Returns {@code e.getId()}, assigning a fresh ID from {@link ServerLevel#getNextEntityId()}
     * if {@code e} has not yet been assigned one (in {@code 26.4.1}, {@code Entity.getId()} throws
     * {@link IllegalStateException} when {@code id == 0}).
     */
    static int ensureEntityId(ServerLevel level, Entity e) {
        if (e == null) {
            return 0;
        }
        try {
            return e.getId();
        } catch (IllegalStateException unassigned) {
            if (level == null) {
                return 0;
            }
            int next = level.getNextEntityId();
            if (next != 0) {
                e.setId(next);
            }
            return next;
        }
    }

    /**
     * Redirect target for {@code Animal.finalizeSpawnChildFromBreeding} inside
     * {@code Animal.spawnChildFromBreeding}.
     */
    public static void onFinalizeSpawnChildFromBreeding(
        Animal parentA, ServerLevel level, Animal parentB, AgeableMob baby
    ) {
        handleFinalizeSpawnChildFromBreeding(Mc264Adapter.activeAdapter(), parentA, level, parentB, baby);
    }

    /** Package-private entry point for {@link #onFinalizeSpawnChildFromBreeding} (testable with an explicit adapter). */
    static void handleFinalizeSpawnChildFromBreeding(
        Mc264Adapter ad, Animal parentA, ServerLevel level, Animal parentB, AgeableMob baby
    ) {
        if (parentA == null) {
            return;
        }
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ANIMAL_BREED)
            || level == null || parentB == null || baby == null || baby.isRemoved()
            || ad.isServerStoppingOrStopped()) {
            parentA.finalizeSpawnChildFromBreeding(level, parentB, baby);
            return;
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || !srv.isSameThread()) {
            parentA.finalizeSpawnChildFromBreeding(level, parentB, baby);
            return;
        }
        int idA = ensureEntityId(level, parentA);
        int idB = ensureEntityId(level, parentB);
        int idBaby = ensureEntityId(level, baby);
        if (idA == 0 || idB == 0 || idBaby == 0) {
            parentA.finalizeSpawnChildFromBreeding(level, parentB, baby);
            return;
        }
        ServerPlayer cause = parentA.getLoveCause();
        if (cause == null) {
            cause = parentB.getLoveCause();
        }
        int playerId = 0;
        if (cause != null && !cause.isRemoved() && !Mc264FakePlayer.isSyntheticPlayer(cause)) {
            playerId = ensureEntityId(level, cause);
            if (playerId != 0) {
                Mc264Adapter.refreshActingPlayer(cause);
            }
        }
        long bitsA = Mc264Adapter.liveEntityId(idA);
        long bitsB = Mc264Adapter.liveEntityId(idB);
        long bitsBaby = Mc264Adapter.liveEntityId(idBaby);
        long actorBits = playerId != 0 ? Mc264Adapter.liveEntityId(playerId) : bitsA;

        Entity prev = ACTIVE_BREED_BABY.get();
        ACTIVE_BREED_BABY.set(baby);
        activeBreedDepth++;
        boolean cancelled;
        try {
            cancelled = rt.dispatchAnimalBreed(bitsA, bitsB, bitsBaby, playerId, actorBits);
        } finally {
            activeBreedDepth--;
            if (prev != null) {
                ACTIVE_BREED_BABY.set(prev);
            } else {
                ACTIVE_BREED_BABY.remove();
            }
        }
        if (cancelled) {
            // Keep parents on cooldown and out of love so they do not retry next tick,
            // while skipping finalizeSpawnChildFromBreeding (no XP orb, hearts, stat, or advancement).
            parentA.setAge(BREED_COOLDOWN_TICKS);
            parentB.setAge(BREED_COOLDOWN_TICKS);
            parentA.resetLove();
            parentB.resetLove();
            CANCELLED_BREED_BABY.set(baby);
            cancelledBreedPending++;
            return;
        }
        parentA.finalizeSpawnChildFromBreeding(level, parentB, baby);
    }

    /**
     * Redirect target for {@code ServerLevel.addFreshEntityWithPassengers} inside
     * {@code Animal.spawnChildFromBreeding}. Skips adding {@code baby} when {@code .AnimalBreed}
     * cancelled it.
     */
    public static void onAddBredChild(ServerLevel level, Entity baby) {
        if (cancelledBreedPending != 0 && baby != null && CANCELLED_BREED_BABY.get() == baby) {
            CANCELLED_BREED_BABY.remove();
            cancelledBreedPending--;
            return;
        }
        if (level != null && baby != null) {
            Mc264SpawnHooks.addFreshEntityWithPassengersReason(
                level, baby, net.minecraft.world.entity.EntitySpawnReason.BREEDING);
        }
    }
}