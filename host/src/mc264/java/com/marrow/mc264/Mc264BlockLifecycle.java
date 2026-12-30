package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.WorldEventGate;
import com.marrow.hostcore.Xxh64;
import com.mojang.datafixers.util.Either;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.Holder;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.clock.ClockTimeMarker;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.ParticleUtils;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Unit;
import net.minecraft.world.attribute.BedRule;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Explosion;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FarmlandBlock;
import net.minecraft.world.level.block.HorizontalDirectionalBlock;
import net.minecraft.world.level.block.NoteBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;
import net.minecraft.core.GlobalPos;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.level.block.state.properties.BooleanProperty;
import net.minecraft.world.level.block.state.properties.NoteBlockInstrument;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.level.pathfinder.PathType;
import java.util.HashSet;
import java.util.Iterator;
import net.minecraft.world.phys.Vec3;

/**
 * Common, dedicated-server-safe Minecraft {@code 26.4.1} block lifecycle hooks and helpers:
 * <ul>
 *   <li>{@code BEV_NOTE_BLOCK_PLAY} ({@code NoteBlock.playNote})</li>
 *   <li>{@code BEV_OPEN_CHANGED} ({@code DoorBlock}, {@code TrapDoorBlock}, and
 *       {@code FenceGateBlock} non-click {@code OPEN} transitions)</li>
 *   <li>{@code BEV_FALL_ON} fall-distance preservation across {@code Entity.checkFallDamage}</li>
 *   <li>{@code MBLX_SUSTAIN_PLANT_WHEN_FULL} ({@code VegetationBlock.mayPlaceOn})</li>
 *   <li>{@code MBLX_CLIMBABLE_PLAYER_DRY} ({@code LivingEntity.onClimbable}) + per-slot runtime
 *       flag-disable overrides synced over {@code marrow:block_sync} ({@code MBS1_BLOCK_FLAG_SET})</li>
 *   <li>{@code MEXT}/{@code MBAP} declarative {@code MarrowBlock.animateTick} ambient particles</li>
 * </ul>
 */
public final class Mc264BlockLifecycle {
    private static final long NOTE_BLOCK_HASH = Xxh64.hash("minecraft:note_block");
    // Lazily populated so loading this class before Bootstrap never touches SoundEvents.
    private static volatile long[] instrumentHashes;

    private static final Set<Block> SUSTAIN_PLANT_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Set<Block> CLIMBABLE_BLOCKS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static volatile int sustainPlantCount;
    private static volatile int climbableCount;

    record SlotBlock(int slot, long blockHash) {}
    record FlagOverrideSnapshot(int slot, long blockHash, int disabledMask) {}

    private static final Object FLAG_LOCK = new Object();
    private static final HashMap<SlotBlock, Integer> DISABLED_BY_SLOT = new HashMap<>();
    private static final ConcurrentHashMap<Long, Integer> DISABLED_MERGED = new ConcurrentHashMap<>();
    private static volatile int disabledCount;

    private static final HashMap<SlotBlock, Integer> REMOTE_DISABLED_BY_SLOT = new HashMap<>();
    private static final ConcurrentHashMap<Long, Integer> REMOTE_DISABLED_MERGED = new ConcurrentHashMap<>();
    private static volatile int remoteDisabledCount;

    // Preserves reduced entity.fallDistance across Entity.checkFallDamage's trailing resetFallDistance().
    private static volatile int pendingFallEntityId = Integer.MIN_VALUE;
    private static volatile double pendingFallDist;
    private static volatile long pendingFallTick;

    // BEV_OPEN_CHANGED (#1089): carries the triggering Explosion across DoorBlock.onExplosionHit -> setOpen.
    private static final ThreadLocal<Explosion> ACTIVE_DOOR_EXPLOSION = new ThreadLocal<>();
    // [0] = active BEV_OPEN_CHANGED dispatch depth, [1] = nested events dispatched/deferred under the root.
    private static final ThreadLocal<int[]> OPEN_CHANGED_GUARD = ThreadLocal.withInitial(() -> new int[2]);
    static final int MAX_OPEN_CHANGED_DEPTH = 4;
    static final int MAX_OPEN_CHANGED_CHAIN = 16;

    // Zero-allocation same-tick ring preventing a DoorBlock from emitting BEV_OPEN_CHANGED twice when
    // redstone neighborChanged updates both the lower and upper halves in the same tick.
    private static final int DOOR_DEDUP_CAP = 64;
    private static final byte DOOR_DEDUP_OPEN = 1;
    private static final byte DOOR_DEDUP_UPPER = 2;
    private static final Object DOOR_DEDUP_LOCK = new Object();
    private static final long[] DOOR_DEDUP_TICK = new long[DOOR_DEDUP_CAP];
    private static final long[] DOOR_DEDUP_POS = new long[DOOR_DEDUP_CAP];
    private static final int[] DOOR_DEDUP_DIM = new int[DOOR_DEDUP_CAP];
    private static final byte[] DOOR_DEDUP_META = new byte[DOOR_DEDUP_CAP];
    private static int doorDedupCursor;
    private static int doorDedupCount;

    // Cached 64-bit particle hash -> ParticleType index for MBAP animateTick (rebuilt on registry/pack change).
    private static volatile Map<Long, ParticleType<?>> particleByHash64;
    private static volatile int particleIndexSize = -1;

    // Pre-resolved MBAP v4 state_filter -> matching BlockState identity set, keyed by Block then filter string
    // so steady-state animateTick lookups allocate zero objects. Rebuilt on packEpoch/blockAnimParticleEpoch/reset.
    private static final class AnimFilterCache {
        final long packEpoch;
        final long mbapEpoch;
        final ConcurrentHashMap<Block, ConcurrentHashMap<String, it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet<BlockState>>> byBlock =
            new ConcurrentHashMap<>();
        final Set<String> warned = ConcurrentHashMap.newKeySet();

        AnimFilterCache(long packEpoch, long mbapEpoch) {
            this.packEpoch = packEpoch;
            this.mbapEpoch = mbapEpoch;
        }
    }
    private static volatile AnimFilterCache animFilterCache;
    private static volatile long particleIndexEpoch = -1L;

    private Mc264BlockLifecycle() {}

    /** Returns the cached {@code xxh64(instrument.getSerializedName(), 0)} for {@code inst}. */
    static long instrumentHash(NoteBlockInstrument inst) {
        if (inst == null) return 0L;
        long[] table = instrumentHashes;
        if (table == null) {
            NoteBlockInstrument[] vals = NoteBlockInstrument.values();
            long[] built = new long[vals.length];
            for (int i = 0; i < vals.length; i++) {
                built[i] = Xxh64.hash(vals[i].getSerializedName());
            }
            table = built;
            instrumentHashes = built;
        }
        int ord = inst.ordinal();
        return ord >= 0 && ord < table.length ? table[ord] : Xxh64.hash(inst.getSerializedName());
    }

    /** Updates fast-path block-flag sets when a {@link MarrowBlock} is registered. */
    static void registerBlockFlags(Block blk, McntDefs.BlockExtras ex) {
        if (blk == null || ex == null) return;
        if (ex.hasFlag(McntDefs.MBLX_SUSTAIN_PLANT_WHEN_FULL)) {
            SUSTAIN_PLANT_BLOCKS.add(blk);
        } else {
            SUSTAIN_PLANT_BLOCKS.remove(blk);
        }
        if (ex.hasFlag(McntDefs.MBLX_CLIMBABLE_PLAYER_DRY)) {
            CLIMBABLE_BLOCKS.add(blk);
        } else {
            CLIMBABLE_BLOCKS.remove(blk);
        }
        sustainPlantCount = SUSTAIN_PLANT_BLOCKS.size();
        climbableCount = CLIMBABLE_BLOCKS.size();
    }

    /** Clears all runtime flag overrides and transient fall-preserve state (server stop / shutdown). */
    // -------------------------------------------------------------------------
    // #1587: MBLX path_door (WalkNodeEvaluator, DoorInteractGoal, InteractWithDoor, BEV_MOB_DOOR)
    // -------------------------------------------------------------------------

    private record PathDoorEntry(int kind, BooleanProperty openProp, long blockHash) {}

    private static final ConcurrentHashMap<Block, PathDoorEntry> PATH_DOORS = new ConcurrentHashMap<>();
    private static final Set<String> WARNED_PATH_DOOR_NO_OPEN = ConcurrentHashMap.newKeySet();
    private static volatile boolean hasAnyPathDoor;
    private static volatile boolean hasAnyWoodPathDoor;

    /** Registers or removes a block's {@code MBLX} {@code path_door} metadata; warns once if no boolean {@code open} property exists. */
    static void registerPathDoor(Block blk, long blockHash, String id, McntDefs.BlockExtras ex) {
        if (blk == null) return;
        int kind = ex != null ? ex.pathDoor() : McntDefs.PATH_DOOR_NONE;
        if (kind == McntDefs.PATH_DOOR_NONE) {
            if (PATH_DOORS.remove(blk) != null) {
                refreshPathDoorFlags();
            }
            return;
        }
        Property<?> prop = blk.getStateDefinition().getProperty("open");
        if (!(prop instanceof BooleanProperty openProp)) {
            PATH_DOORS.remove(blk);
            refreshPathDoorFlags();
            String key = (id != null && !id.isEmpty()) ? id : String.valueOf(BuiltInRegistries.BLOCK.getKey(blk));
            if (WARNED_PATH_DOOR_NO_OPEN.add(key)) {
                System.err.println("[Marrow WARN] PATH_DOOR_MISSING_OPEN: Block '" + key
                    + "' sets path_door=" + kind + " without a boolean 'open' state property; skipping.");
            }
            return;
        }
        long h = blockHash != 0L ? blockHash : Xxh64.hash(String.valueOf(BuiltInRegistries.BLOCK.getKey(blk)));
        PATH_DOORS.put(blk, new PathDoorEntry(kind, openProp, h));
        hasAnyPathDoor = true;
        if (kind == McntDefs.PATH_DOOR_WOOD) {
            hasAnyWoodPathDoor = true;
        } else {
            refreshPathDoorFlags();
        }
    }

    /** Clears all registered {@code path_door} blocks (pack swap and uninstall). */
    static void clearPathDoors() {
        PATH_DOORS.clear();
        WARNED_PATH_DOOR_NO_OPEN.clear();
        hasAnyPathDoor = false;
        hasAnyWoodPathDoor = false;
    }

    private static void refreshPathDoorFlags() {
        boolean any = false;
        boolean wood = false;
        for (PathDoorEntry e : PATH_DOORS.values()) {
            any = true;
            if (e.kind == McntDefs.PATH_DOOR_WOOD) {
                wood = true;
                break;
            }
        }
        hasAnyWoodPathDoor = wood;
        hasAnyPathDoor = any;
    }

    static boolean hasAnyPathDoor() {
        return hasAnyPathDoor;
    }

    /** Returns {@code 1} if {@code state} is an open registered {@code path_door}, {@code 0} if closed, {@code -1} if not registered. */
    static int pathDoorOpenState(BlockState state) {
        if (!hasAnyPathDoor || state == null) return -1;
        PathDoorEntry e = PATH_DOORS.get(state.getBlock());
        if (e == null) return -1;
        return Boolean.TRUE.equals(state.getValue(e.openProp)) ? 1 : 0;
    }

    /**
     * {@code headOverrideRef} on {@code WalkNodeEvaluator.getPathTypeFromState(BlockGetter, BlockPos)}.
     * Returns {@code null} (single volatile read, zero allocation) when no {@code path_door} block applies.
     */
    public static PathType overridePathDoorType(BlockGetter level, BlockPos pos) {
        if (!hasAnyPathDoor || level == null || pos == null) {
            return null;
        }
        BlockState state = level.getBlockState(pos);
        if (state == null) {
            return null;
        }
        PathDoorEntry e = PATH_DOORS.get(state.getBlock());
        if (e == null) {
            return null;
        }
        if (Boolean.TRUE.equals(state.getValue(e.openProp))) {
            return PathType.DOOR_OPEN;
        }
        return e.kind == McntDefs.PATH_DOOR_WOOD ? PathType.DOOR_WOOD_CLOSED : PathType.DOOR_IRON_CLOSED;
    }

    /** {@code redirectInvoke} for {@code DoorBlock.isWoodenDoor(Level, BlockPos)} inside {@code DoorInteractGoal.canUse}. */
    public static boolean isWoodenOrPathDoor(Level level, BlockPos pos) {
        if (DoorBlock.isWoodenDoor(level, pos)) {
            return true;
        }
        if (!hasAnyWoodPathDoor || level == null || pos == null) {
            return false;
        }
        PathDoorEntry e = PATH_DOORS.get(level.getBlockState(pos).getBlock());
        return e != null && e.kind == McntDefs.PATH_DOOR_WOOD;
    }

    /** {@code headVeto(vetoReturnTrue=true)} on {@code DoorInteractGoal.isOpen}: returns {@code true} for an open {@code PATH_DOOR_WOOD}. */
    public static boolean isPathDoorGoalOpen(Mob mob, BlockPos doorPos, boolean hasDoor) {
        if (!hasAnyWoodPathDoor || !hasDoor || mob == null || doorPos == null) {
            return false;
        }
        BlockState state = mob.level().getBlockState(doorPos);
        PathDoorEntry e = PATH_DOORS.get(state.getBlock());
        return e != null && e.kind == McntDefs.PATH_DOOR_WOOD && Boolean.TRUE.equals(state.getValue(e.openProp));
    }

    /** {@code headVeto(vetoReturnTrue=false)} on {@code DoorInteractGoal.isOpen}: returns {@code true} for a closed {@code PATH_DOOR_WOOD} so vanilla does not clear {@code hasDoor}. */
    public static boolean isPathDoorGoalClosed(Mob mob, BlockPos doorPos, boolean hasDoor) {
        if (!hasAnyWoodPathDoor || !hasDoor || mob == null || doorPos == null) {
            return false;
        }
        BlockState state = mob.level().getBlockState(doorPos);
        PathDoorEntry e = PATH_DOORS.get(state.getBlock());
        return e != null && e.kind == McntDefs.PATH_DOOR_WOOD && !Boolean.TRUE.equals(state.getValue(e.openProp));
    }

    /** {@code headVeto} on {@code DoorInteractGoal.setOpen(boolean)}: dispatches {@code BEV_MOB_DOOR} for {@code PATH_DOOR_WOOD}. */
    public static boolean onDoorGoalSetOpen(Mob mob, BlockPos doorPos, boolean hasDoor, boolean wantOpen) {
        if (!hasAnyWoodPathDoor || !hasDoor || mob == null || doorPos == null) {
            return false;
        }
        Level lvl = mob.level();
        BlockState state = lvl.getBlockState(doorPos);
        PathDoorEntry e = PATH_DOORS.get(state.getBlock());
        if (e == null || e.kind != McntDefs.PATH_DOOR_WOOD) {
            return false;
        }
        if (lvl instanceof ServerLevel sl && Boolean.TRUE.equals(state.getValue(e.openProp)) != wantOpen) {
            emitMobDoorEvent(sl, doorPos, state, e, mob, wantOpen);
        }
        return true;
    }

    /** {@code beforeInvoke} in {@code InteractWithDoor.lambda$create$2}: opens and remembers {@code PATH_DOOR_WOOD} nodes. */
    public static void onInteractWithDoorOpen(ServerLevel level, LivingEntity entity, Node prev, Node next) {
        if (!hasAnyWoodPathDoor || level == null || entity == null) {
            return;
        }
        if (prev != null) {
            BlockPos p = prev.asBlockPos();
            BlockState st = level.getBlockState(p);
            PathDoorEntry e = PATH_DOORS.get(st.getBlock());
            if (e != null && e.kind == McntDefs.PATH_DOOR_WOOD) {
                if (!Boolean.TRUE.equals(st.getValue(e.openProp))) {
                    emitMobDoorEvent(level, p, st, e, entity, true);
                }
                rememberPathDoorToClose(entity, level, p);
            }
        }
        if (next != null) {
            BlockPos p = next.asBlockPos();
            BlockState st = level.getBlockState(p);
            PathDoorEntry e = PATH_DOORS.get(st.getBlock());
            if (e != null && e.kind == McntDefs.PATH_DOOR_WOOD && !Boolean.TRUE.equals(st.getValue(e.openProp))) {
                emitMobDoorEvent(level, p, st, e, entity, true);
                rememberPathDoorToClose(entity, level, p);
            }
        }
    }

    private static void rememberPathDoorToClose(LivingEntity entity, ServerLevel level, BlockPos pos) {
        Brain<?> brain = entity.getBrain();
        if (brain == null) return;
        GlobalPos gp = GlobalPos.of(level.dimension(), pos);
        Optional<Set<GlobalPos>> cur = brain.getMemory(MemoryModuleType.DOORS_TO_CLOSE);
        if (cur.isPresent()) {
            cur.get().add(gp);
        } else {
            Set<GlobalPos> set = new HashSet<>();
            set.add(gp);
            brain.setMemory(MemoryModuleType.DOORS_TO_CLOSE, set);
        }
    }

    /** {@code head} on {@code InteractWithDoor.closeDoorsThatIHaveOpenedOrPassedThrough}: closes passed {@code PATH_DOOR_WOOD} blocks via {@code BEV_MOB_DOOR}. */
    @SuppressWarnings("unchecked")
    public static void onInteractWithDoorClose(
        ServerLevel level,
        LivingEntity entity,
        Node prev,
        Node next,
        Set<GlobalPos> doorsToClose,
        Optional<?> nearestLiving
    ) {
        if (!hasAnyWoodPathDoor || level == null || entity == null || doorsToClose == null || doorsToClose.isEmpty()) {
            return;
        }
        Iterator<GlobalPos> it = doorsToClose.iterator();
        while (it.hasNext()) {
            GlobalPos gp = it.next();
            BlockPos pos = gp.pos();
            if ((prev != null && prev.asBlockPos().equals(pos)) || (next != null && next.asBlockPos().equals(pos))) {
                continue;
            }
            if (gp.dimension() != level.dimension() || !pos.closerToCenterThan(entity.position(), 3.0)) {
                continue;
            }
            BlockState st = level.getBlockState(pos);
            PathDoorEntry e = PATH_DOORS.get(st.getBlock());
            if (e == null || e.kind != McntDefs.PATH_DOOR_WOOD) {
                continue;
            }
            if (Boolean.TRUE.equals(st.getValue(e.openProp))) {
                Optional<List<LivingEntity>> others = nearestLiving != null
                    ? (Optional<List<LivingEntity>>) nearestLiving
                    : Optional.empty();
                if (!isOtherSameTypeMobComingThrough(entity, pos, others)) {
                    emitMobDoorEvent(level, pos, st, e, entity, false);
                }
            }
            it.remove();
        }
    }

    private static boolean isOtherSameTypeMobComingThrough(
        LivingEntity self, BlockPos pos, Optional<List<LivingEntity>> nearest
    ) {
        if (nearest.isEmpty()) return false;
        for (LivingEntity other : nearest.get()) {
            if (other == null || other.getType() != self.getType()) continue;
            if (!pos.closerToCenterThan(other.position(), 2.0)) continue;
            Brain<?> b = other.getBrain();
            if (b == null || !b.hasMemoryValue(MemoryModuleType.PATH)) continue;
            Optional<Path> po = b.getMemory(MemoryModuleType.PATH);
            if (po.isEmpty() || po.get().isDone()) continue;
            Node pr = po.get().getPreviousNode();
            if (pr == null) continue;
            Node nx = po.get().getNextNode();
            if (pos.equals(pr.asBlockPos()) || (nx != null && pos.equals(nx.asBlockPos()))) {
                return true;
            }
        }
        return false;
    }

    static void emitMobDoorEvent(
        ServerLevel sl, BlockPos pos, BlockState state, PathDoorEntry e, Entity actor, boolean wantOpen
    ) {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveBlockEvent() || rt.isInHostCall() || rt.isInNativeDispatch()) {
            return;
        }
        MinecraftServer srv = sl.getServer();
        if (srv != null && !srv.isSameThread()) {
            return;
        }
        int face = state.hasProperty(HorizontalDirectionalBlock.FACING)
            ? state.getValue(HorizontalDirectionalBlock.FACING).get3DDataValue()
            : (state.hasProperty(BlockStateProperties.FACING)
                ? state.getValue(BlockStateProperties.FACING).get3DDataValue()
                : 255);
        int flags = (actor != null ? Mc264CraftBlockOps.entityFlags(actor) : 0)
            | (wantOpen ? HostCallCodec.BEV_FLAG_OPEN : 0);
        long entityId = actor != null ? Mc264Adapter.liveEntityId(actor.getId()) : 0L;
        int defId = state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef ref ? ref.defId() : 0;
        int dim = Mc264Adapter.dimensionId(sl);
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        rt.invokeBlockEvent(
            HostCallCodec.BEV_MOB_DOOR, face, 0, wantOpen ? 1 : 0, flags,
            dim, x, y, z, x, y, z,
            defId, Block.getId(state), e.blockHash, entityId, 0L, 0, 0
        );
    }

    public static void reset() {
        synchronized (FLAG_LOCK) {
            DISABLED_BY_SLOT.clear();
            DISABLED_MERGED.clear();
            disabledCount = 0;
        }
        pendingFallEntityId = Integer.MIN_VALUE;
        pendingFallDist = 0.0;
        pendingFallTick = 0L;
        ACTIVE_DOOR_EXPLOSION.remove();
        clearPlayerWakeScope();
        synchronized (DOOR_DEDUP_LOCK) {
            doorDedupCursor = 0;
            doorDedupCount = 0;
        }
        animFilterCache = null;
        resetRemoteClient();
    }

    /** Clears remote-client S2C-mirrored block flag overrides and cached MBAP v4 state filters on disconnect. */
    public static void resetRemoteClient() {
        synchronized (FLAG_LOCK) {
            REMOTE_DISABLED_BY_SLOT.clear();
            REMOTE_DISABLED_MERGED.clear();
            remoteDisabledCount = 0;
        }
        animFilterCache = null;
    }

    /** Clears cached {@code MBAP} v4 pre-resolved block-state filter sets (also cleared on epoch change and {@link #reset()}). */
    static void clearAnimParticleFilterCache() {
        animFilterCache = null;
    }

    static int animFilterCacheBlockCount() {
        AnimFilterCache c = animFilterCache;
        return c != null ? c.byBlock.size() : 0;
    }

    private static boolean matchesAnimParticleState(HostCoreRuntime rt, BlockState state, String filter) {
        if (filter.isEmpty()) {
            return true;
        }
        if (state == null) {
            return false;
        }
        long pe = rt != null ? rt.packEpoch() : 0L;
        long me = rt != null ? rt.blockAnimParticleEpoch() : 0L;
        AnimFilterCache cache = animFilterCache;
        if (cache == null || cache.packEpoch != pe || cache.mbapEpoch != me) {
            cache = new AnimFilterCache(pe, me);
            animFilterCache = cache;
        }
        Block block = state.getBlock();
        ConcurrentHashMap<String, it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet<BlockState>> byFilter =
            cache.byBlock.get(block);
        if (byFilter == null) {
            var created = new ConcurrentHashMap<String, it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet<BlockState>>(2);
            var prev = cache.byBlock.putIfAbsent(block, created);
            byFilter = prev != null ? prev : created;
        }
        var allowed = byFilter.get(filter);
        if (allowed == null) {
            Identifier key = BuiltInRegistries.BLOCK.getKey(block);
            String blockId = key != null ? key.toString() : block.toString();
            var resolved = Mc264VanillaBlockLight.resolveStateFilterSet(
                block, blockId, filter, "MBAP_BAD_FILTER", "MBAP", cache.warned,
                rt != null ? rt.diagnostics() : null);
            var prev = byFilter.putIfAbsent(filter, resolved);
            allowed = prev != null ? prev : resolved;
        }
        return allowed.contains(state);
    }

    /** Returns the number of distinct blocks with an active server-side flag-disable override. */
    static int disabledBlockCount() {
        return disabledCount;
    }

    /** Returns the number of distinct blocks with an active remote-client flag-disable override. */
    static int remoteDisabledBlockCount() {
        return remoteDisabledCount;
    }

    /** Handles {@link HostCallCodec#HC_SET_BLOCK_FLAG_OVERRIDE} (20 B request -> 1 B bool). */
    static int hcSetBlockFlagOverride(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int slot = HostCallCodec.getLe32(in, 0);
        long blockHash = HostCallCodec.getLe64(in, 4);
        int flagMask = HostCallCodec.getLe32(in, 12);
        int en = in[16] & 0xFF;
        if (slot < 0 || blockHash == 0L || flagMask == 0
            || (flagMask & ~HostCallCodec.BLOCK_FLAG_OVERRIDE_MASK) != 0
            || en > 1 || in[17] != 0 || in[18] != 0 || in[19] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int newSlotMask = applyFlagOverride(slot, blockHash, flagMask, en == 1, false);
        if (newSlotMask < 0) {
            out[0] = 0;
            return 1;
        }
        Mc264CollisionPolicy.broadcastBlockFlagDelta(ad, slot, blockHash, newSlotMask);
        out[0] = 1;
        return 1;
    }

    /**
     * Applies a per-slot flag enable/disable toggle. Returns the resulting slot {@code disabledMask}
     * ({@code >= 0}), or {@code -1} when capacity is exceeded or arguments are invalid.
     */
    static int applyFlagOverride(int slot, long blockHash, int flagMask, boolean enabled, boolean remote) {
        if (slot < 0 || blockHash == 0L || flagMask == 0
            || (flagMask & ~HostCallCodec.BLOCK_FLAG_OVERRIDE_MASK) != 0) {
            return -1;
        }
        synchronized (FLAG_LOCK) {
            HashMap<SlotBlock, Integer> bySlot = remote ? REMOTE_DISABLED_BY_SLOT : DISABLED_BY_SLOT;
            ConcurrentHashMap<Long, Integer> merged = remote ? REMOTE_DISABLED_MERGED : DISABLED_MERGED;
            SlotBlock key = new SlotBlock(slot, blockHash);
            Integer prevObj = bySlot.get(key);
            int prev = prevObj != null ? prevObj.intValue() : 0;
            int next = enabled ? (prev & ~flagMask) : (prev | flagMask);
            if (next == 0) {
                if (prevObj != null) bySlot.remove(key);
            } else {
                if (prevObj == null && bySlot.size() >= HostCallCodec.BLOCK_FLAG_OVERRIDE_MAX_ENTRIES) {
                    return -1;
                }
                bySlot.put(key, Integer.valueOf(next));
            }
            recomputeDisabledLocked(bySlot, merged, blockHash);
            if (remote) {
                remoteDisabledCount = merged.size();
            } else {
                disabledCount = merged.size();
            }
            return next;
        }
    }

    /** Sets the exact remote-client {@code disabledMask} for {@code (slot, blockHash)} from {@code MBS1}. */
    static boolean applyRemoteFlagMask(int slot, long blockHash, int disabledMask) {
        if (slot < 0 || blockHash == 0L || (disabledMask & ~HostCallCodec.BLOCK_FLAG_OVERRIDE_MASK) != 0) {
            return false;
        }
        synchronized (FLAG_LOCK) {
            SlotBlock key = new SlotBlock(slot, blockHash);
            if (disabledMask == 0) {
                REMOTE_DISABLED_BY_SLOT.remove(key);
            } else {
                if (!REMOTE_DISABLED_BY_SLOT.containsKey(key)
                    && REMOTE_DISABLED_BY_SLOT.size() >= HostCallCodec.BLOCK_FLAG_OVERRIDE_MAX_ENTRIES) {
                    return false;
                }
                REMOTE_DISABLED_BY_SLOT.put(key, Integer.valueOf(disabledMask));
            }
            recomputeDisabledLocked(REMOTE_DISABLED_BY_SLOT, REMOTE_DISABLED_MERGED, blockHash);
            remoteDisabledCount = REMOTE_DISABLED_MERGED.size();
            return true;
        }
    }

    /** Clears all server-side flag-disable overrides owned by {@code slot}. */
    static boolean clearFlagOverridesBySlot(int slot) {
        return clearFlagsBySlot(slot, false);
    }

    /** Clears all remote-client flag-disable overrides owned by {@code slot}. */
    static void clearRemoteFlagOverridesBySlot(int slot) {
        clearFlagsBySlot(slot, true);
    }

    private static boolean clearFlagsBySlot(int slot, boolean remote) {
        if (slot < 0) return false;
        if ((remote ? remoteDisabledCount : disabledCount) == 0) return false;
        synchronized (FLAG_LOCK) {
            HashMap<SlotBlock, Integer> bySlot = remote ? REMOTE_DISABLED_BY_SLOT : DISABLED_BY_SLOT;
            ConcurrentHashMap<Long, Integer> merged = remote ? REMOTE_DISABLED_MERGED : DISABLED_MERGED;
            ArrayList<SlotBlock> victims = null;
            for (SlotBlock k : bySlot.keySet()) {
                if (k.slot() == slot) {
                    if (victims == null) victims = new ArrayList<>();
                    victims.add(k);
                }
            }
            if (victims == null) return false;
            for (int i = 0; i < victims.size(); i++) {
                SlotBlock k = victims.get(i);
                bySlot.remove(k);
                recomputeDisabledLocked(bySlot, merged, k.blockHash());
            }
            if (remote) {
                remoteDisabledCount = merged.size();
            } else {
                disabledCount = merged.size();
            }
            return true;
        }
    }

    static List<FlagOverrideSnapshot> snapshotFlagOverrides() {
        if (disabledCount == 0) return List.of();
        synchronized (FLAG_LOCK) {
            if (DISABLED_BY_SLOT.isEmpty()) return List.of();
            ArrayList<FlagOverrideSnapshot> out = new ArrayList<>(DISABLED_BY_SLOT.size());
            for (Map.Entry<SlotBlock, Integer> e : DISABLED_BY_SLOT.entrySet()) {
                out.add(new FlagOverrideSnapshot(e.getKey().slot(), e.getKey().blockHash(), e.getValue().intValue()));
            }
            return out;
        }
    }

    private static void recomputeDisabledLocked(
        HashMap<SlotBlock, Integer> bySlot,
        ConcurrentHashMap<Long, Integer> merged,
        long blockHash
    ) {
        int acc = 0;
        for (Map.Entry<SlotBlock, Integer> e : bySlot.entrySet()) {
            if (e.getKey().blockHash() == blockHash) {
                acc |= e.getValue().intValue();
            }
        }
        if (acc == 0) {
            merged.remove(Long.valueOf(blockHash));
        } else {
            merged.put(Long.valueOf(blockHash), Integer.valueOf(acc));
        }
    }

    /** Returns {@code true} when {@code flagBit} is currently disabled on {@code blockHash}. */
    static boolean isBlockFlagDisabled(boolean clientSide, long blockHash, int flagBit) {
        if (clientSide && remoteDisabledCount > 0) {
            Integer m = REMOTE_DISABLED_MERGED.get(Long.valueOf(blockHash));
            return m != null && (m.intValue() & flagBit) != 0;
        }
        if (disabledCount == 0) return false;
        Integer m = DISABLED_MERGED.get(Long.valueOf(blockHash));
        return m != null && (m.intValue() & flagBit) != 0;
    }

    /**
     * {@code afterInvoke} on {@code Level.blockEvent} inside {@code NoteBlock.playNote}.
     * Dispatches {@link HostCallCodec#BEV_NOTE_BLOCK_PLAY} on {@link ServerLevel} when the note
     * actually plays (not muffled by a block above).
     */
    public static void onNoteBlockPlay(Entity entity, BlockState state, Level level, BlockPos pos) {
        if (!(level instanceof ServerLevel sl) || state == null || pos == null) return;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks()) return;
        if (!state.hasProperty(NoteBlock.INSTRUMENT) || !state.hasProperty(NoteBlock.NOTE)) return;
        NoteBlockInstrument inst = state.getValue(NoteBlock.INSTRUMENT);
        int note = Math.clamp(state.getValue(NoteBlock.NOTE).intValue(), 0, 24);
        int instOrd = inst.ordinal() & 0xFF;
        long instHash = instrumentHash(inst);
        int flags = entity != null ? Mc264CraftBlockOps.entityFlags(entity) : 0;
        long entityId = entity != null ? Mc264Adapter.liveEntityId(entity.getId()) : 0L;
        int dim = Mc264Adapter.dimensionId(sl);
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        int stateId = Block.getId(state);
        if (rt.isInHostCall() || rt.isInNativeDispatch()) {
            rt.deferPostDispatch(() -> rt.invokeBlockEvent(
                HostCallCodec.BEV_NOTE_BLOCK_PLAY, 255, note, instOrd, flags,
                dim, x, y, z, x, y, z,
                0, stateId, NOTE_BLOCK_HASH, entityId, instHash, 1, 0
            ));
            return;
        }
        rt.invokeBlockEvent(
            HostCallCodec.BEV_NOTE_BLOCK_PLAY, 255, note, instOrd, flags,
            dim, x, y, z, x, y, z,
            0, stateId, NOTE_BLOCK_HASH, entityId, instHash, 1, 0
        );
    }

    private static HostCoreRuntime activeOpenChangedRuntime() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return null;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.isInitialized() || rt.isShutdown()
            || !rt.hasActiveBlockEvent() || !rt.hasActiveExtHooks()) {
            return null;
        }
        return rt;
    }

    /**
     * {@code redirectInvoke} on {@code Level.setBlock(BlockPos, BlockState, int)} inside
     * {@code DoorBlock.neighborChanged}, {@code TrapDoorBlock.neighborChanged}, and
     * {@code FenceGateBlock.neighborChanged}. Captures the live pre-write state before calling
     * {@code setBlock} (required because {@code TrapDoorBlock.neighborChanged} overwrites its
     * {@code state} parameter before calling {@code setBlock}) and emits
     * {@link HostCallCodec#BEV_OPEN_CHANGED} with {@link HostCallCodec#OPEN_CAUSE_REDSTONE} only
     * on the server when {@code .BlockEvent} is subscribed and {@code OPEN} actually flipped.
     */
    public static boolean onRedstoneOpenSetBlock(Level level, BlockPos pos, BlockState newState, int flags) {
        if (level == null) return false;
        if (!(level instanceof ServerLevel sl) || pos == null || newState == null) {
            return level.setBlock(pos, newState, flags);
        }
        HostCoreRuntime rt = activeOpenChangedRuntime();
        if (rt == null) {
            return sl.setBlock(pos, newState, flags);
        }
        BlockState oldState = sl.getBlockState(pos);
        boolean changed = sl.setBlock(pos, newState, flags);
        if (changed) {
            emitOpenChangedIfFlipped(
                rt, sl, pos, oldState, sl.getBlockState(pos), HostCallCodec.OPEN_CAUSE_REDSTONE, null
            );
        }
        return changed;
    }

    /**
     * {@code redirectInvoke} on {@code DoorBlock.setOpen} inside {@code DoorBlock.onExplosionHit}.
     * Scopes the triggering {@link Explosion} so {@link #onDoorSetOpen} reports
     * {@link HostCallCodec#OPEN_CAUSE_EXPLOSION} and the explosion's source entity without firing
     * twice.
     */
    public static void onDoorExplosionSetOpen(
        DoorBlock self,
        Entity entity,
        Level level,
        BlockState state,
        BlockPos pos,
        boolean open,
        Explosion explosion
    ) {
        if (self == null) return;
        if (!(level instanceof ServerLevel) || explosion == null || activeOpenChangedRuntime() == null) {
            self.setOpen(entity, level, state, pos, open);
            return;
        }
        Explosion prev = ACTIVE_DOOR_EXPLOSION.get();
        ACTIVE_DOOR_EXPLOSION.set(explosion);
        try {
            self.setOpen(entity, level, state, pos, open);
        } finally {
            if (prev == null) {
                ACTIVE_DOOR_EXPLOSION.remove();
            } else {
                ACTIVE_DOOR_EXPLOSION.set(prev);
            }
        }
    }

    /**
     * {@code afterInvoke} on {@code Level.gameEvent} inside {@code DoorBlock.setOpen}.
     * Emits {@link HostCallCodec#BEV_OPEN_CHANGED} with {@link HostCallCodec#OPEN_CAUSE_ENTITY}
     * (or {@link HostCallCodec#OPEN_CAUSE_EXPLOSION} when entered from
     * {@link #onDoorExplosionSetOpen}).
     */
    public static void onDoorSetOpen(Entity entity, Level level, BlockState oldState, BlockPos pos) {
        if (!(level instanceof ServerLevel sl) || oldState == null || pos == null) return;
        HostCoreRuntime rt = activeOpenChangedRuntime();
        if (rt == null) return;
        Explosion exp = entity == null ? ACTIVE_DOOR_EXPLOSION.get() : null;
        if (exp != null) {
            ACTIVE_DOOR_EXPLOSION.remove();
        }
        int cause = exp != null ? HostCallCodec.OPEN_CAUSE_EXPLOSION : HostCallCodec.OPEN_CAUSE_ENTITY;
        Entity actor = exp != null ? explosionSourceEntity(exp) : entity;
        emitOpenChangedIfFlipped(rt, sl, pos, oldState, sl.getBlockState(pos), cause, actor);
    }

    /**
     * {@code afterInvoke} on {@code TrapDoorBlock.toggle} in {@code TrapDoorBlock.onExplosionHit}
     * and on {@code ServerLevel.gameEvent} in {@code FenceGateBlock.onExplosionHit}.
     */
    public static void onExplosionOpenChanged(
        BlockState oldState,
        ServerLevel level,
        BlockPos pos,
        Explosion explosion
    ) {
        if (level == null || oldState == null || pos == null) return;
        HostCoreRuntime rt = activeOpenChangedRuntime();
        if (rt == null) return;
        emitOpenChangedIfFlipped(
            rt, level, pos, oldState, level.getBlockState(pos),
            HostCallCodec.OPEN_CAUSE_EXPLOSION, explosionSourceEntity(explosion)
        );
    }

    private static Entity explosionSourceEntity(Explosion explosion) {
        if (explosion == null) return null;
        LivingEntity indirect = explosion.getIndirectSourceEntity();
        return indirect != null ? indirect : explosion.getDirectSourceEntity();
    }

    private static boolean isDuplicateDoorRedstoneHalf(
        long tick, int dim, long lowerPos64, boolean newOpen, boolean isUpper
    ) {
        byte meta = (byte) ((newOpen ? DOOR_DEDUP_OPEN : 0) | (isUpper ? DOOR_DEDUP_UPPER : 0));
        synchronized (DOOR_DEDUP_LOCK) {
            for (int i = 0; i < doorDedupCount; i++) {
                int idx = (doorDedupCursor - 1 - i + DOOR_DEDUP_CAP) & (DOOR_DEDUP_CAP - 1);
                if (DOOR_DEDUP_TICK[idx] == tick
                    && DOOR_DEDUP_DIM[idx] == dim
                    && DOOR_DEDUP_POS[idx] == lowerPos64) {
                    byte prev = DOOR_DEDUP_META[idx];
                    boolean prevOpen = (prev & DOOR_DEDUP_OPEN) != 0;
                    boolean prevUpper = (prev & DOOR_DEDUP_UPPER) != 0;
                    if (prevOpen == newOpen && prevUpper != isUpper) {
                        return true;
                    }
                    DOOR_DEDUP_META[idx] = meta;
                    return false;
                }
            }
            int slot = doorDedupCursor;
            DOOR_DEDUP_TICK[slot] = tick;
            DOOR_DEDUP_DIM[slot] = dim;
            DOOR_DEDUP_POS[slot] = lowerPos64;
            DOOR_DEDUP_META[slot] = meta;
            doorDedupCursor = (slot + 1) & (DOOR_DEDUP_CAP - 1);
            if (doorDedupCount < DOOR_DEDUP_CAP) {
                doorDedupCount++;
            }
            return false;
        }
    }

    private static void emitOpenChangedIfFlipped(
        HostCoreRuntime rt,
        ServerLevel sl,
        BlockPos pos,
        BlockState oldState,
        BlockState newState,
        int cause,
        Entity actor
    ) {
        if (sl.isClientSide() || oldState == null || newState == null) return;
        if (!oldState.hasProperty(BlockStateProperties.OPEN) || !newState.hasProperty(BlockStateProperties.OPEN)) {
            return;
        }
        boolean oldOpen = oldState.getValue(BlockStateProperties.OPEN).booleanValue();
        boolean newOpen = newState.getValue(BlockStateProperties.OPEN).booleanValue();
        if (oldOpen == newOpen) return;

        int dim = Mc264Adapter.dimensionId(sl);
        Block blk = newState.getBlock();
        boolean isDoor = blk instanceof DoorBlock && newState.hasProperty(DoorBlock.HALF);
        BlockPos otherDoorPos = null;
        if (isDoor) {
            boolean isUpper = newState.getValue(DoorBlock.HALF) == DoubleBlockHalf.UPPER;
            otherDoorPos = isUpper ? pos.below() : pos.above();
            if (cause == HostCallCodec.OPEN_CAUSE_REDSTONE) {
                BlockPos lower = isUpper ? otherDoorPos : pos;
                long lowerPos64 = WorldEventGate.packBlockPos(lower.getX(), lower.getY(), lower.getZ());
                if (isDuplicateDoorRedstoneHalf(sl.getGameTime(), dim, lowerPos64, newOpen, isUpper)) {
                    return;
                }
            }
        }

        int[] guard = OPEN_CHANGED_GUARD.get();
        if (guard[0] > 0 && (guard[0] >= MAX_OPEN_CHANGED_DEPTH || guard[1] >= MAX_OPEN_CHANGED_CHAIN)) {
            return;
        }

        int signal = 0;
        if (cause == HostCallCodec.OPEN_CAUSE_REDSTONE) {
            signal = sl.getBestNeighborSignal(pos);
            if (otherDoorPos != null) {
                signal = Math.max(signal, sl.getBestNeighborSignal(otherDoorPos));
            }
            signal = Math.clamp(signal, 0, 15);
        }
        int face = newState.hasProperty(HorizontalDirectionalBlock.FACING)
            ? newState.getValue(HorizontalDirectionalBlock.FACING).get3DDataValue()
            : 255;
        int flags = (actor != null ? Mc264CraftBlockOps.entityFlags(actor) : 0)
            | (newOpen ? HostCallCodec.BEV_FLAG_OPEN : 0);
        long entityId = actor != null ? Mc264Adapter.liveEntityId(actor.getId()) : 0L;
        int defId = blk instanceof MarrowBlockBases.MarrowBlockRef ref ? ref.defId() : 0;
        int stateId = Block.getId(newState);
        Identifier key = BuiltInRegistries.BLOCK.getKey(blk);
        long blockHash = key != null ? Xxh64.hash(key.toString()) : 0L;
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();

        // Mark the updated section (and a door's companion half if it crosses a 16-block Y section
        // boundary) dirty before invokeBlockEvent flushes the mirror (#948 / #957).
        Mc264Adapter.markServerSectionDirty(sl, pos);
        if (otherDoorPos != null && (otherDoorPos.getY() >> 4) != (y >> 4)) {
            Mc264Adapter.markServerSectionDirty(sl, otherDoorPos);
        }

        if (rt.isInHostCall() || rt.isInNativeDispatch()) {
            boolean counted = guard[0] > 0;
            if (counted) {
                guard[1]++;
            }
            final int sig = signal;
            rt.deferPostDispatch(() -> dispatchOpenChanged(
                rt, face, sig, cause, flags, dim, x, y, z, defId, stateId, blockHash, entityId, counted
            ));
            return;
        }
        dispatchOpenChanged(
            rt, face, signal, cause, flags, dim, x, y, z, defId, stateId, blockHash, entityId, false
        );
    }

    private static void dispatchOpenChanged(
        HostCoreRuntime rt,
        int face, int signal, int cause, int flags,
        int dim, int x, int y, int z,
        int defId, int stateId, long blockHash, long entityId,
        boolean alreadyCounted
    ) {
        int[] guard = OPEN_CHANGED_GUARD.get();
        if (guard[0] >= MAX_OPEN_CHANGED_DEPTH) {
            return;
        }
        if (guard[0] > 0 && !alreadyCounted) {
            if (guard[1] >= MAX_OPEN_CHANGED_CHAIN) {
                return;
            }
            guard[1]++;
        }
        guard[0]++;
        try {
            rt.invokeBlockEvent(
                HostCallCodec.BEV_OPEN_CHANGED, face, signal, cause, flags,
                dim, x, y, z, x, y, z,
                defId, stateId, blockHash, entityId, 0L, 0, 0
            );
        } finally {
            guard[0]--;
            if (guard[0] == 0) {
                guard[1] = 0;
            }
        }
    }

    /**
     * {@code headOverrideRef} on {@code ServerPlayer.startSleepInBed}. Dispatches cancellable
     * {@link HostCallCodec#BEV_START_SLEEP} after alive, not-sleeping, and vanilla bed-range checks,
     * and before {@code setRespawnPosition} or {@code BedRule} daytime rejection. Returns
     * {@code Either.left(Player.BedSleepingProblem.OTHER_PROBLEM)} when cancelled (silent deny),
     * or {@code null} to continue vanilla execution.
     */
    public static Either<Player.BedSleepingProblem, Unit> onStartSleepInBed(
        ServerPlayer player,
        AbstractBedBlock bed,
        BlockState state,
        BedRule rule,
        BlockPos pos
    ) {
        if (player == null || state == null || pos == null) return null;
        if (player.isSleeping() || !player.isAlive()) return null;
        ServerLevel sl = player.level();
        if (sl == null) return null;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return null;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInHostCall() || rt.isInNativeDispatch()) {
            return null;
        }
        Direction facing = state.hasProperty(HorizontalDirectionalBlock.FACING)
            ? state.getValue(HorizontalDirectionalBlock.FACING)
            : null;
        if (!isBedInRange(player.getX(), player.getY(), player.getZ(), pos, facing)) {
            return null;
        }
        int dim = Mc264Adapter.dimensionId(sl);
        int x = pos.getX();
        int y = pos.getY();
        int z = pos.getZ();
        int stateId = Block.getId(state);
        Identifier key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        long blockHash = key != null ? Xxh64.hash(key.toString()) : 0L;
        int face = facing != null ? facing.get3DDataValue() : 255;
        int aux = 0;
        if (rule != null) {
            if (rule.canSleep(sl)) aux |= 1;
            if (rule.canSetSpawn(sl)) aux |= 2;
        }
        int flags = Mc264CraftBlockOps.entityFlags(player);
        long entityId = Mc264Adapter.liveEntityId(player.getId());
        HostCallCodec.BlockEventReply rep = rt.invokeBlockEvent(
            HostCallCodec.BEV_START_SLEEP, face, 0, aux, flags,
            dim, x, y, z, x, y, z,
            0, stateId, blockHash, entityId, 0L, 0, 0
        );
        if (rep != null && rep.cancelled()) {
            return Either.left(Player.BedSleepingProblem.OTHER_PROBLEM);
        }
        return null;
    }

    /**
     * {@code tailFilterReturn} on {@code ServerPlayer.startSleepInBed}. Dispatches the opt-in,
     * non-cancellable {@code .PlayerSleep} extended hook on the server thread for non-removed,
     * non-synthetic players and always returns {@code outcome} untouched.
     */
    public static Either<Player.BedSleepingProblem, Unit> onAfterStartSleepInBed(
        Either<Player.BedSleepingProblem, Unit> outcome,
        ServerPlayer player,
        BedRule rule,
        BlockPos pos
    ) {
        return handleAfterStartSleepInBed(Mc264Adapter.activeAdapter(), outcome, player, rule, pos);
    }

    static Either<Player.BedSleepingProblem, Unit> handleAfterStartSleepInBed(
        Mc264Adapter ad,
        Either<Player.BedSleepingProblem, Unit> outcome,
        ServerPlayer player,
        BedRule rule,
        BlockPos pos
    ) {
        if (outcome == null || player == null || pos == null || ad == null) {
            return outcome;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_PLAYER_SLEEP)
            || rt.isInHostCall() || rt.isInNativeDispatch()) {
            return outcome;
        }
        if (player.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(player)) {
            return outcome;
        }
        ServerLevel sl = player.level();
        if (sl == null) {
            return outcome;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread()) {
            return outcome;
        }
        int result = classifySleepResult(outcome, rule);
        int playerId = player.getId();
        long playerActorId = Mc264Adapter.liveEntityId(playerId);
        int dim = Mc264Adapter.dimensionId(sl);
        Mc264Adapter.refreshActingPlayer(player);
        rt.dispatchPlayerSleep(playerId, playerActorId, dim, pos.getX(), pos.getY(), pos.getZ(), result);
        return outcome;
    }

    private static final class PlayerWakeScope {
        boolean inNightSkip;
        long skipped;
        ServerPlayer pendingPlayer;
    }

    private static final ThreadLocal<PlayerWakeScope> PLAYER_WAKE_SCOPE =
        ThreadLocal.withInitial(PlayerWakeScope::new);
    private static volatile boolean playerWakeScopeTouched;

    private static boolean isPlayerWakeSubscribed() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.runtime();
        return rt != null && rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_PLAYER_WAKE);
    }

    /** Clears the calling thread's scoped {@code .PlayerWake} night-skip state (called on reset and uninstall). */
    public static void clearPlayerWakeScope() {
        if (playerWakeScopeTouched) {
            PLAYER_WAKE_SCOPE.remove();
        }
    }

    static void recordPendingSleepSkipped(long delta) {
        playerWakeScopeTouched = true;
        PLAYER_WAKE_SCOPE.get().skipped = delta > 0L ? delta : 0L;
    }

    static boolean isInNightSkipWake() {
        return playerWakeScopeTouched && PLAYER_WAKE_SCOPE.get().inNightSkip;
    }

    static long pendingSleepSkippedTicks() {
        return playerWakeScopeTouched ? PLAYER_WAKE_SCOPE.get().skipped : 0L;
    }

    /**
     * {@code redirectInvoke} on {@code ServerClockManager.moveToTimeMarker} inside
     * {@code ServerLevel.tick} to capture the exact clock delta skipped by sleeping (#1852).
     */
    public static ServerClockManager.MoveResult onSleepMoveToTimeMarker(
        ServerClockManager cm,
        Holder<WorldClock> clock,
        ResourceKey<ClockTimeMarker> marker
    ) {
        if (cm == null) {
            return ServerClockManager.MoveResult.NOT_MOVED;
        }
        if (!isPlayerWakeSubscribed()) {
            return cm.moveToTimeMarker(clock, marker);
        }
        ServerClockManager.ServerClockInstance beforeInst = clock != null ? cm.getInstance(clock) : null;
        long before = beforeInst != null ? beforeInst.totalTicks() : 0L;
        ServerClockManager.MoveResult res = cm.moveToTimeMarker(clock, marker);
        long delta = 0L;
        if (res == ServerClockManager.MoveResult.MOVED && clock != null) {
            ServerClockManager.ServerClockInstance afterInst = cm.getInstance(clock);
            if (afterInst != null) {
                long d = afterInst.totalTicks() - before;
                if (d > 0L) {
                    delta = d;
                }
            }
        }
        recordPendingSleepSkipped(delta);
        return res;
    }

    /** {@code HEAD} hook on {@code ServerLevel.wakeUpAllPlayers()} marking woken players as {@code WAKE_NIGHT_SKIPPED}. */
    public static void onBeginWakeUpAllPlayers() {
        if (!isPlayerWakeSubscribed() && !playerWakeScopeTouched) {
            return;
        }
        playerWakeScopeTouched = true;
        PLAYER_WAKE_SCOPE.get().inNightSkip = true;
    }

    /** {@code FINALLY} hook on {@code ServerLevel.wakeUpAllPlayers()} clearing the night-skip scope and delta. */
    public static void onEndWakeUpAllPlayers() {
        if (!playerWakeScopeTouched) {
            return;
        }
        PlayerWakeScope sc = PLAYER_WAKE_SCOPE.get();
        sc.inNightSkip = false;
        sc.skipped = 0L;
    }

    /** {@code HEAD} hook on {@code ServerPlayer.stopSleepInBed(boolean, boolean)} recording whether the player was actually sleeping. */
    public static void onBeforeStopSleepInBed(ServerPlayer player) {
        if (player == null || !isPlayerWakeSubscribed() || !player.isSleeping()) {
            return;
        }
        playerWakeScopeTouched = true;
        PLAYER_WAKE_SCOPE.get().pendingPlayer = player;
    }

    /** {@code FINALLY} hook on {@code ServerPlayer.stopSleepInBed(boolean, boolean)} firing {@code .PlayerWake} once awake. */
    public static void onAfterStopSleepInBed(ServerPlayer player) {
        if (player != null && !player.isSleeping()) {
            Mc264ServerPolicy.clearCustomSleepForPlayer(player.getUUID());
        }
        if (player == null || !playerWakeScopeTouched) {
            return;
        }
        PlayerWakeScope sc = PLAYER_WAKE_SCOPE.get();
        if (sc.pendingPlayer != player) {
            return;
        }
        sc.pendingPlayer = null;
        if (player.isSleeping()) {
            return;
        }
        int reason = sc.inNightSkip ? HostCoreRuntime.WAKE_NIGHT_SKIPPED : HostCoreRuntime.WAKE_LEFT_BED;
        long skipped = sc.inNightSkip ? sc.skipped : 0L;
        handlePlayerWake(Mc264Adapter.activeAdapter(), player, reason, skipped);
    }

    static void handlePlayerWake(Mc264Adapter ad, ServerPlayer player, int reason, long skipped) {
        if (ad == null || player == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_PLAYER_WAKE)
            || rt.isInHostCall() || rt.isInNativeDispatch()) {
            return;
        }
        if (player.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(player)) {
            return;
        }
        ServerLevel sl = player.level();
        if (sl == null) {
            return;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread()) {
            return;
        }
        int playerId = player.getId();
        if (playerId == 0) {
            return;
        }
        int dim = Mc264Adapter.dimensionId(sl);
        Mc264Adapter.refreshActingPlayer(player);
        rt.dispatchPlayerWake(playerId, dim, reason, skipped);
    }
    /**
     * {@code redirectInvoke} on {@code Monster.isPreventingPlayerRest} inside
     * {@code ServerPlayer.lambda$startSleepInBed$0}. Evaluates vanilla (preserving subclass overrides
     * such as {@code ZombifiedPiglin}), then chains {@code .MonsterPreventsRest} when subscribed.
     */
    public static boolean onMonsterPreventsRest(Monster monster, ServerLevel level, Player player) {
        return handleMonsterPreventsRest(Mc264Adapter.activeAdapter(), monster, level, player);
    }

    static boolean handleMonsterPreventsRest(Mc264Adapter ad, Monster monster, ServerLevel level, Player player) {
        if (monster == null) {
            return false;
        }
        boolean vanilla = monster.isPreventingPlayerRest(level, player);
        if (ad == null || level == null || !(player instanceof ServerPlayer sp)) {
            return vanilla;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_MONSTER_PREVENTS_REST)
            || rt.isInHostCall() || rt.isInNativeDispatch()) {
            return vanilla;
        }
        if (monster.isRemoved() || sp.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return vanilla;
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || !srv.isSameThread()) {
            return vanilla;
        }
        int playerId = sp.getId();
        return rt.dispatchMonsterPreventsRest(
            Mc264Adapter.liveEntityId(monster.getId()),
            playerId,
            Mc264Adapter.liveEntityId(playerId),
            vanilla);
    }

    /**
     * {@code redirectInvoke} on {@code FarmlandBlock.turnToBaseBlock} inside
     * {@code FarmlandBlock.fallOn} only (not {@code tick} or {@code randomTick}), after all vanilla
     * trample checks pass. Skips {@code turnToBaseBlock} when a subscribed mod cancels
     * {@code .FarmlandTrample}; {@code super.fallOn} still runs in the caller.
     */
    public static void onFarmlandTrample(
        FarmlandBlock block,
        Entity entity,
        BlockState state,
        Level level,
        BlockPos pos,
        double fallDistance
    ) {
        handleFarmlandTrample(Mc264Adapter.activeAdapter(), block, entity, state, level, pos, fallDistance);
    }

    static void handleFarmlandTrample(
        Mc264Adapter ad,
        FarmlandBlock block,
        Entity entity,
        BlockState state,
        Level level,
        BlockPos pos,
        double fallDistance
    ) {
        if (block == null) {
            return;
        }
        if (ad != null && entity != null && pos != null && level instanceof ServerLevel sl) {
            HostCoreRuntime rt = ad.runtime();
            if (rt != null
                && rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_FARMLAND_TRAMPLE)
                && !rt.isInHostCall()
                && !rt.isInNativeDispatch()) {
                MinecraftServer srv = sl.getServer();
                if (srv != null && srv.isSameThread()) {
                    long entityBits = Mc264Adapter.liveEntityId(entity.getId());
                    int dim = Mc264Adapter.dimensionId(sl);
                    if (rt.dispatchFarmlandTrample(dim, pos.getX(), pos.getY(), pos.getZ(), entityBits, fallDistance)) {
                        return;
                    }
                }
            }
        }
        block.turnToBaseBlock(entity, state, level, pos);
    }

    /**
     * Maps a Minecraft {@code 26.4.1} {@code ServerPlayer.startSleepInBed} {@code Either} outcome
     * and its {@link BedRule} to a {@code HostCoreRuntime.SLEEP_RESULT_*} code.
     *
     * <p>In {@code 26.4.1}, {@code Player.BedSleepingProblem} is a {@code record(Component message)}
     * with four static singletons ({@code TOO_FAR_AWAY}, {@code OBSTRUCTED}, {@code OTHER_PROBLEM},
     * {@code NOT_SAFE}); {@code BedRule.asProblem()} allocates a fresh instance with
     * {@code errorMessage().orElse(null)} when {@code !rule.canSleep(level)}. Checking reference
     * identity on the four singletons first distinguishes {@code OTHER_PROBLEM} from a
     * {@code BedRule} whose {@code error_message} is empty (such as {@code can_sleep = never}).
     */
    static int classifySleepResult(Either<Player.BedSleepingProblem, Unit> outcome, BedRule rule) {
        if (outcome == null) {
            return HostCoreRuntime.SLEEP_RESULT_OTHER;
        }
        if (outcome.right().isPresent()) {
            return HostCoreRuntime.SLEEP_RESULT_OK;
        }
        Optional<Player.BedSleepingProblem> left = outcome.left();
        if (left.isEmpty()) {
            return HostCoreRuntime.SLEEP_RESULT_OTHER;
        }
        Player.BedSleepingProblem problem = left.get();
        if (problem == Player.BedSleepingProblem.TOO_FAR_AWAY) {
            return HostCoreRuntime.SLEEP_RESULT_TOO_FAR_AWAY;
        }
        if (problem == Player.BedSleepingProblem.OBSTRUCTED) {
            return HostCoreRuntime.SLEEP_RESULT_OBSTRUCTED;
        }
        if (problem == Player.BedSleepingProblem.NOT_SAFE) {
            return HostCoreRuntime.SLEEP_RESULT_NOT_SAFE;
        }
        if (problem == Player.BedSleepingProblem.OTHER_PROBLEM) {
            return HostCoreRuntime.SLEEP_RESULT_OTHER;
        }
        if (rule != null && Objects.equals(problem.message(), rule.errorMessage().orElse(null))) {
            BedRule.Rule canSleep = rule.canSleep();
            if (canSleep == BedRule.Rule.NEVER) {
                return HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_HERE;
            }
            if (canSleep == BedRule.Rule.WHEN_DARK) {
                return HostCoreRuntime.SLEEP_RESULT_NOT_POSSIBLE_NOW;
            }
        }
        return HostCoreRuntime.SLEEP_RESULT_OTHER;
    }

    /** Mirrors {@code ServerPlayer.bedInRange} against {@code pos} and {@code pos.relative(facing.getOpposite())}. */
    static boolean isBedInRange(double px, double py, double pz, BlockPos pos, Direction facing) {
        if (pos == null) return false;
        if (isReachableBedBlock(px, py, pz, pos)) return true;
        return facing != null && isReachableBedBlock(px, py, pz, pos.relative(facing.getOpposite()));
    }

    private static boolean isReachableBedBlock(double px, double py, double pz, BlockPos pos) {
        Vec3 c = Vec3.atBottomCenterOf(pos);
        return Math.abs(px - c.x()) <= 3.0 && Math.abs(py - c.y()) <= 2.0 && Math.abs(pz - c.z()) <= 3.0;
    }

    /** Records a reduced {@code fallDistance} to preserve across the enclosing {@code Entity.checkFallDamage}. */
    static void preserveFallDistance(Entity entity, double newDist) {
        if (entity == null || !Double.isFinite(newDist) || newDist <= 0.0) return;
        pendingFallDist = newDist;
        pendingFallTick = entity.level() != null ? entity.level().getGameTime() : 0L;
        pendingFallEntityId = entity.getId();
    }

    /** {@code redirectInvoke} on {@code Entity.resetFallDistance()} inside {@code Entity.checkFallDamage}. */
    public static void onCheckFallReset(Entity entity) {
        if (entity == null) return;
        int pid = pendingFallEntityId;
        if (pid != Integer.MIN_VALUE) {
            Level lvl = entity.level();
            if (lvl != null && !lvl.isClientSide() && entity.getId() == pid && lvl.getGameTime() == pendingFallTick) {
                double d = pendingFallDist;
                pendingFallEntityId = Integer.MIN_VALUE;
                entity.fallDistance = d;
                return;
            }
        }
        entity.resetFallDistance();
    }

    /** {@code tailFilterReturn} on {@code VegetationBlock.mayPlaceOn(BlockState, BlockGetter, BlockPos)}. */
    public static boolean filterVegetationMayPlaceOn(boolean orig, BlockState below, BlockGetter level, BlockPos pos) {
        if (orig || sustainPlantCount == 0 || below == null) return orig;
        if (below.getBlock() instanceof MarrowBlock mb
            && mb.hasExtrasFlag(McntDefs.MBLX_SUSTAIN_PLANT_WHEN_FULL)) {
            return mb.isFullCubeState(below);
        }
        return false;
    }

    /** {@code tailFilterReturn} on {@code LivingEntity.onClimbable()}. */
    public static boolean filterOnClimbable(boolean orig, LivingEntity self) {
        if (orig || self == null || self.isSpectator()) {
            return orig;
        }
        if (climbableCount > 0 && self instanceof Player p && isMarrowBlockClimbable(p)) {
            return true;
        }
        return Mc264BlockCollider.hasAnyVolumes() && Mc264BlockCollider.isEntityOnClimbable(self);
    }

    private static boolean isMarrowBlockClimbable(Player p) {
        BlockState state = p.getInBlockState();
        if (state == null || !(state.getBlock() instanceof MarrowBlock mb)) {
            return false;
        }
        if (!mb.hasExtrasFlag(McntDefs.MBLX_CLIMBABLE_PLAYER_DRY)) {
            return false;
        }
        if (Boolean.TRUE.equals(state.getValueOrElse(BlockStateProperties.WATERLOGGED, Boolean.FALSE))) {
            return false;
        }
        if (p.isFallFlying() && state.is(BlockTags.CAN_GLIDE_THROUGH)) {
            return false;
        }
        Level lvl = p.level();
        boolean clientSide = lvl != null && lvl.isClientSide();
        return !isBlockFlagDisabled(clientSide, mb.blockHash(), McntDefs.MBLX_CLIMBABLE_PLAYER_DRY);
    }

    private static final double INV_SIXTEEN = 1.0 / 16.0;
    private static final ThreadLocal<double[]> ANIM_BOX_SCRATCH = ThreadLocal.withInitial(() -> new double[6]);

    /** Package-private emission sink for testing {@link #dispatchAnimParticles} without a full {@link Level}. */
    @FunctionalInterface
    interface AnimParticleSink {
        void addParticle(ParticleOptions opts, double x, double y, double z);
    }

    /**
     * Resolves the {@code facing} direction used to rotate {@code MBAP} v3 spawn boxes
     * ({@code FACING}, then {@code HORIZONTAL_FACING}, defaulting to {@link Direction#NORTH}).
     */
    static Direction resolveAnimParticleFacing(BlockState state) {
        if (state == null) {
            return Direction.NORTH;
        }
        if (state.hasProperty(BlockStateProperties.FACING)) {
            return state.getValue(BlockStateProperties.FACING);
        }
        if (state.hasProperty(BlockStateProperties.HORIZONTAL_FACING)) {
            return state.getValue(BlockStateProperties.HORIZONTAL_FACING);
        }
        return Direction.NORTH;
    }

    /**
     * Rotates {@code def}'s {@code NORTH}-canonical {@code 1/16}-block spawn box into normalized
     * block-space {@code [minX, minY, minZ, maxX, maxY, maxZ]} in {@code out6}, matching
     * {@link com.marrow.hostcore.Msh2ShapeReader#rotateFacing(double[], int, int)} from {@code NORTH}.
     */
    static void rotateAnimParticleBox(McntExtDir.BlockAnimParticleDef def, Direction facing, double[] out6) {
        double x0 = def.minX() * INV_SIXTEEN;
        double y0 = def.minY() * INV_SIXTEEN;
        double z0 = def.minZ() * INV_SIXTEEN;
        double x1 = def.maxX() * INV_SIXTEEN;
        double y1 = def.maxY() * INV_SIXTEEN;
        double z1 = def.maxZ() * INV_SIXTEEN;
        double rx0;
        double ry0;
        double rz0;
        double rx1;
        double ry1;
        double rz1;
        Direction dir = facing != null ? facing : Direction.NORTH;
        switch (dir) {
            case EAST -> {
                rx0 = 1.0 - z1; ry0 = y0; rz0 = x0;
                rx1 = 1.0 - z0; ry1 = y1; rz1 = x1;
            }
            case SOUTH -> {
                rx0 = 1.0 - x1; ry0 = y0; rz0 = 1.0 - z1;
                rx1 = 1.0 - x0; ry1 = y1; rz1 = 1.0 - z0;
            }
            case WEST -> {
                rx0 = z0; ry0 = y0; rz0 = 1.0 - x1;
                rx1 = z1; ry1 = y1; rz1 = 1.0 - x0;
            }
            case DOWN -> {
                rx0 = x0; ry0 = z0; rz0 = 1.0 - y1;
                rx1 = x1; ry1 = z1; rz1 = 1.0 - y0;
            }
            case UP -> {
                rx0 = x0; ry0 = 1.0 - z1; rz0 = y0;
                rx1 = x1; ry1 = 1.0 - z0; rz1 = y1;
            }
            default -> {
                rx0 = x0; ry0 = y0; rz0 = z0;
                rx1 = x1; ry1 = y1; rz1 = z1;
            }
        }
        if (rx0 > rx1) { double t = rx0; rx0 = rx1; rx1 = t; }
        if (ry0 > ry1) { double t = ry0; ry0 = ry1; ry1 = t; }
        if (rz0 > rz1) { double t = rz0; rz0 = rz1; rz1 = t; }
        out6[0] = rx0;
        out6[1] = ry0;
        out6[2] = rz0;
        out6[3] = rx1;
        out6[4] = ry1;
        out6[5] = rz1;
    }

    /**
     * Samples a block-local offset {@code [x, y, z]} in {@code out3} from {@code def}'s spawn box
     * rotated to {@code facing}. Axes with {@code min == max} return the exact point without calling
     * {@link RandomSource#nextDouble()}.
     */
    static void sampleAnimParticleOffset(
        McntExtDir.BlockAnimParticleDef def, Direction facing, RandomSource random, double[] out3
    ) {
        double[] box = ANIM_BOX_SCRATCH.get();
        rotateAnimParticleBox(def, facing, box);
        out3[0] = sampleAxis(box[0], box[3], random);
        out3[1] = sampleAxis(box[1], box[4], random);
        out3[2] = sampleAxis(box[2], box[5], random);
    }

    private static double sampleAxis(double lo, double hi, RandomSource random) {
        return lo == hi ? lo : lo + random.nextDouble() * (hi - lo);
    }

    /**
     * Evaluates declarative {@code MEXT}/{@code MBAP} ambient particles for {@link MarrowBlock#animateTick}
     * with zero FFM calls and zero client-only class references.
     */
    static void onAnimateTick(HostCoreRuntime rt, long blockHash, Level level, BlockPos pos, RandomSource random) {
        onAnimateTick(rt, blockHash, null, level, pos, random);
    }

    /**
     * Evaluates declarative {@code MEXT}/{@code MBAP} ambient particles for {@link MarrowBlock#animateTick}
     * using {@code state}'s {@code facing} property to rotate {@code MBAP} v3 spawn boxes, with zero
     * FFM calls, zero per-tick box allocations, and zero client-only class references.
     */
    static void onAnimateTick(
        HostCoreRuntime rt, long blockHash, BlockState state, Level level, BlockPos pos, RandomSource random
    ) {
        if (rt == null || !rt.hasActiveBlockAnimParticles() || level == null || !level.isClientSide()
            || pos == null || random == null) {
            return;
        }
        dispatchAnimParticles(rt, blockHash, state, level, pos, random, null);
    }

    static void dispatchAnimParticles(
        HostCoreRuntime rt,
        long blockHash,
        BlockState state,
        Level level,
        BlockPos pos,
        RandomSource random,
        AnimParticleSink sink
    ) {
        List<McntExtDir.BlockAnimParticleDef> defs = rt.activeBlockAnimParticles(blockHash);
        int defCount = defs.size();
        if (defCount == 0) return;
        BlockPos belowPos = null;
        BlockState belowState = null;
        boolean belowFullChecked = false;
        boolean belowFull = false;
        boolean rainDripChecked = false;
        Direction facing = null;
        BlockState resolvedState = state;
        boolean stateChecked = state != null;
        for (int i = 0; i < defCount; i++) {
            McntExtDir.BlockAnimParticleDef def = defs.get(i);
            String filter = def.stateFilter();
            if (!filter.isEmpty()) {
                if (!stateChecked) {
                    resolvedState = level != null ? level.getBlockState(pos) : null;
                    stateChecked = true;
                }
                if (!matchesAnimParticleState(rt, resolvedState, filter)) {
                    continue;
                }
            }
            int flags = def.flags();
            if (!rainDripChecked && level != null && (flags & McntExtDir.BLOCK_ANIM_PARTICLE_RAIN_DRIP) != 0) {
                rainDripChecked = true;
                if (level.isRainingAt(pos.above()) && random.nextInt(15) == 1) {
                    if (belowPos == null) {
                        belowPos = pos.below();
                        belowState = level.getBlockState(belowPos);
                    }
                    if (!belowState.canOcclude() || !belowState.isFaceSturdy(level, belowPos, Direction.UP)) {
                        ParticleUtils.spawnParticleBelow(level, pos, random, ParticleTypes.DRIPPING_WATER);
                    }
                }
            }
            if (random.nextFloat() >= def.chance()) {
                continue;
            }
            boolean below = (flags & McntExtDir.BLOCK_ANIM_PARTICLE_BELOW) != 0;
            if (below) {
                if (level == null) {
                    continue;
                }
                if (!belowFullChecked) {
                    if (belowPos == null) {
                        belowPos = pos.below();
                        belowState = level.getBlockState(belowPos);
                    }
                    belowFull = Block.isFaceFull(belowState.getCollisionShape(level, belowPos), Direction.UP);
                    belowFullChecked = true;
                }
                if (belowFull) {
                    continue;
                }
            }
            ParticleType<?> type = resolveParticleByHash64(rt, def.particleHash());
            if (type == null) continue;
            ParticleOptions opts;
            if ((flags & McntExtDir.BLOCK_ANIM_PARTICLE_TINT_LEAF) != 0) {
                if (level == null) continue;
                if (type == ParticleTypes.TINTED_LEAVES) {
                    opts = ColorParticleOption.create(ParticleTypes.TINTED_LEAVES, level.getClientLeafTintColor(pos));
                } else {
                    int argb = level.getClientLeafTintColor(pos);
                    int rgba = ((argb & 0x00FF_FFFF) << 8) | ((argb >>> 24) & 0xFF);
                    opts = Mc264Adapter.toParticleOptions(type, rgba, Float.floatToRawIntBits(def.scale()));
                }
            } else {
                opts = Mc264Adapter.toParticleOptions(type, def.colorRgba(), Float.floatToRawIntBits(def.scale()));
            }
            if (opts == null) continue;
            boolean fullBox = def.isFullBox();
            if (below && fullBox) {
                ParticleUtils.spawnParticleBelow(level, pos, random, opts);
                continue;
            }
            double ox;
            double oy;
            double oz;
            if (fullBox) {
                ox = random.nextDouble();
                oy = random.nextDouble();
                oz = random.nextDouble();
            } else {
                if (facing == null) {
                    if (!stateChecked) {
                        resolvedState = level != null ? level.getBlockState(pos) : null;
                        stateChecked = true;
                    }
                    facing = resolveAnimParticleFacing(resolvedState);
                }
                double[] box = ANIM_BOX_SCRATCH.get();
                rotateAnimParticleBox(def, facing, box);
                ox = sampleAxis(box[0], box[3], random);
                oy = sampleAxis(box[1], box[4], random);
                oz = sampleAxis(box[2], box[5], random);
            }
            double wx = pos.getX() + ox;
            double wy = pos.getY() + oy;
            double wz = pos.getZ() + oz;
            if (sink != null) {
                sink.addParticle(opts, wx, wy, wz);
            } else {
                level.addParticle(opts, wx, wy, wz, 0.0, 0.0, 0.0);
            }
        }
    }

    private static ParticleType<?> resolveParticleByHash64(HostCoreRuntime rt, long hash) {
        int size = BuiltInRegistries.PARTICLE_TYPE.size();
        long epoch = rt.packEpoch();
        Map<Long, ParticleType<?>> map = particleByHash64;
        if (map == null || particleIndexSize != size || particleIndexEpoch != epoch) {
            HashMap<Long, ParticleType<?>> built = new HashMap<>(Math.max(64, size * 2));
            for (ParticleType<?> type : BuiltInRegistries.PARTICLE_TYPE) {
                Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
                if (key != null) {
                    built.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), type);
                }
            }
            map = built;
            particleByHash64 = built;
            particleIndexSize = size;
            particleIndexEpoch = epoch;
        }
        return map.get(Long.valueOf(hash));
    }
}