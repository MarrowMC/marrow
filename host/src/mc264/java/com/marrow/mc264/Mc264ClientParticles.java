package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.objects.Reference2ObjectOpenHashMap;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.entity.ClientMannequin;
import net.minecraft.client.multiplayer.ClientExplosionTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.BiomeColors;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.particles.BlockParticleOption;
import net.minecraft.core.particles.ColorParticleOption;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.particles.SimpleParticleType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundEntityEventPacket;
import net.minecraft.network.protocol.game.ClientboundExplodePacket;
import net.minecraft.world.phys.Vec3;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.FireworkExplosion;
import net.minecraft.world.level.Level;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;

/**
 * Client-only Minecraft {@code 26.4.1} handler for {@code Gpu.spawn_client_particle},
 * zero-tax per-mod {@code Gpu.set_particle_filter} / {@code poll_intercepted_particles},
 * {@code WorldRead.block_tint_at}, and client block/damage event ring reads.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so dedicated servers never
 * load {@code net.minecraft.client.*} classes.
 */
public final class Mc264ClientParticles {
    private static final int MAX_MOD_SLOTS = 1024;

    private static final class SlotFilter {
        final int slot;
        final int mode;
        final int scopeFlags;
        final long sourceTypeHash;
        final long[] sortedHashes;
        final ArrayDeque<byte[]> queue = new ArrayDeque<>();

        SlotFilter(int slot, int mode, int scopeFlags, long sourceTypeHash, long[] sortedHashes) {
            this.slot = slot;
            this.mode = mode;
            this.scopeFlags = scopeFlags;
            this.sourceTypeHash = sourceTypeHash;
            this.sortedHashes = sortedHashes;
        }

        boolean matchesHash(long h) {
            return Arrays.binarySearch(sortedHashes, h) >= 0;
        }

        boolean matchesContext(
            boolean inAnimateTick, boolean inEntityTick, boolean inExplosion, long curSourceTypeHash
        ) {
            if (scopeFlags != ClientVfxCodec.FILTER_SCOPE_ALL) {
                boolean ok = false;
                if ((scopeFlags & ClientVfxCodec.FILTER_SCOPE_ANIMATE_TICK) != 0 && inAnimateTick) {
                    ok = true;
                }
                if ((scopeFlags & ClientVfxCodec.FILTER_SCOPE_ENTITY_TICK) != 0 && inEntityTick) {
                    ok = true;
                }
                if ((scopeFlags & ClientVfxCodec.FILTER_SCOPE_EXPLOSION) != 0 && inExplosion) {
                    ok = true;
                }
                if (!ok) {
                    return false;
                }
            }
            return sourceTypeHash == 0L || (inEntityTick && curSourceTypeHash == sourceTypeHash);
        }
    }

    private static final Object FILTER_LOCK = new Object();
    private static final HashMap<Integer, SlotFilter> FILTERS = new HashMap<>();
    private static volatile SlotFilter[] filterSnapshot = new SlotFilter[0];
    private static volatile boolean hasAnyFilter;
    private static long interceptNextSeq = 1L;

    // Client-thread-only tracking state (guarded by hasAnyFilter for zero tax when unused).
    private static boolean spawningFromMod;
    private static int animateTickDepth;
    private static int explosionDepth;
    private static Entity tickingEntity;
    private static final ArrayDeque<Entity> TICKING_STACK = new ArrayDeque<>();
    private static int tickingDepth;
    private static int spawnedThisTick;
    private static final AtomicInteger FIREWORK_BURSTS_THIS_TICK = new AtomicInteger();

    // Cached particle registry hash maps (invalidated when registry size changes).
    private static final ConcurrentHashMap<ParticleType<?>, Long> HASH_BY_TYPE = new ConcurrentHashMap<>();
    private static Map<Long, ParticleType<?>> typeByHash;
    private static int cachedRegistrySize = -1;
    private static long cachedPackEpoch = -1L;

    // ---- Per-slot watched animated blocks (Gpu.watch_animated_blocks / Gpu.animated_blocks) ----
    private static final class SlotAnimWatch {
        final boolean remote;
        final long[] hashes;
        final int[] flags;
        final int[] buf = new int[ClientVfxCodec.ANIMATED_BLOCK_MAX_PER_TICK * 4];
        int count;

        SlotAnimWatch(boolean remote, long[] hashes, int[] flags) {
            this.remote = remote;
            this.hashes = hashes;
            this.flags = flags;
        }
    }

    private static final class AnimWatchSnapshot {
        final long rulesGen;
        final long tagGen;
        final int blockRegSize;
        final SlotAnimWatch[] slots;
        final Reference2ObjectOpenHashMap<Block, int[]> byBlock;

        AnimWatchSnapshot(
            long rulesGen,
            long tagGen,
            int blockRegSize,
            SlotAnimWatch[] slots,
            Reference2ObjectOpenHashMap<Block, int[]> byBlock
        ) {
            this.rulesGen = rulesGen;
            this.tagGen = tagGen;
            this.blockRegSize = blockRegSize;
            this.slots = slots;
            this.byBlock = byBlock;
        }
    }

    private static final SlotAnimWatch[] NO_ANIM_SLOTS = new SlotAnimWatch[0];
    private static final AnimWatchSnapshot EMPTY_ANIM_SNAPSHOT =
        new AnimWatchSnapshot(-1L, -1L, -1, NO_ANIM_SLOTS, new Reference2ObjectOpenHashMap<>(0));
    private static final Object ANIM_WATCH_LOCK = new Object();
    private static final HashMap<Integer, SlotAnimWatch> ANIM_WATCHES = new HashMap<>();
    private static int animWatchTotal;
    private static volatile long animWatchRulesGen;
    private static volatile boolean animWatchDirty;
    private static volatile boolean hasAnyWatchRule;
    private static volatile boolean hasAnyWatchedBlock;
    private static volatile boolean hasAnyWatchedAir;
    private static volatile AnimWatchSnapshot animWatchSnapshot = EMPTY_ANIM_SNAPSHOT;
    private static volatile long animWatchPackEpoch = -1L;

    private Mc264ClientParticles() {}

    /** Installs the client-side {@link Mc264BiomeClimate.ClientLookup} bridge on non-dedicated hosts. */
    static void install() {
        Mc264BiomeClimate.setClientLookup(new Mc264BiomeClimate.ClientLookup() {
            @Override
            public boolean isClientThread() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null && mc.isSameThread();
            }

            @Override
            public Level clientLevelForDim(int dim) {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel lvl = mc != null ? mc.level : null;
                if (lvl == null || Mc264Adapter.dimensionId(lvl) != dim) {
                    return null;
                }
                return lvl;
            }

            @Override
            public Entity clientEntityById(int mcId) {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel lvl = mc != null ? mc.level : null;
                return lvl != null ? lvl.getEntity(mcId) : null;
            }

            @Override
            public Optional<Component> clientMannequinDescription(Entity entity) {
                return readClientMannequinDescription(entity);
            }

            @Override
            public int[] sampleBlendedBiomeColors(int dim, BlockPos pos) {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel lvl = mc != null ? mc.level : null;
                if (lvl == null || Mc264Adapter.dimensionId(lvl) != dim) {
                    return null;
                }
                return new int[] {
                    BiomeColors.getAverageWaterColor(lvl, pos),
                    BiomeColors.getAverageFoliageColor(lvl, pos),
                    BiomeColors.getAverageGrassColor(lvl, pos),
                    BiomeColors.getAverageDryFoliageColor(lvl, pos)
                };
            }

            @Override
            public boolean isNearLocalPlayer(int dim, int x, int y, int z, double maxDistSq) {
                Minecraft mc = Minecraft.getInstance();
                if (mc == null) {
                    return false;
                }
                ClientLevel lvl = mc.level;
                LocalPlayer p = mc.player;
                if (lvl == null || p == null || Mc264Adapter.dimensionId(lvl) != dim) {
                    return false;
                }
                double dx = (x + 0.5) - p.getX();
                double dy = (y + 0.5) - p.getY();
                double dz = (z + 0.5) - p.getZ();
                return dx * dx + dy * dy + dz * dz <= maxDistSq;
            }
        });
    }

    /**
     * Reads {@link ClientMannequin#belowNameDisplay()} (which in Minecraft 26.4.1 returns
     * {@code Mannequin.getDescription()} directly) without reflection or bytecode patching.
     * Returns {@code null} when {@code entity} is not a live {@link ClientMannequin}, or
     * {@code Optional.ofNullable(desc)} to distinguish an absent/hidden description from an
     * unavailable entity.
     */
    static Optional<Component> readClientMannequinDescription(Entity entity) {
        if (!(entity instanceof ClientMannequin cm) || cm.isRemoved() || cm.level() instanceof ServerLevel) {
            return null;
        }
        return Optional.ofNullable(cm.belowNameDisplay());
    }

    /** Resets the per-tick {@code Gpu.spawn_client_particle} budget and steps wind-coupled particles. */
    static void onClientTick() {
        spawnedThisTick = 0;
        FIREWORK_BURSTS_THIS_TICK.set(0);
        Mc264BiomeClimate.tickClientEventRings();
        Mc264WeatherControl.onClientTick();
    }

    /** Clears transient client event rings and queued intercepts on dimension swap, keeping active filters. */
    static void onWorldSwap() {
        spawnedThisTick = 0;
        FIREWORK_BURSTS_THIS_TICK.set(0);
        animateTickDepth = 0;
        explosionDepth = 0;
        tickingEntity = null;
        TICKING_STACK.clear();
        tickingDepth = 0;
        synchronized (FILTER_LOCK) {
            for (SlotFilter sf : FILTERS.values()) {
                sf.queue.clear();
            }
        }
        clearAnimatedBlockBuffers();
        Mc264BiomeClimate.clearRings();
        Mc264WeatherControl.onWorldSwap();
        Mc264PosedBlockScene.onWorldSwap();
        Mc264ClientBlockCollider.reset();
        Mc264WorldItemText.clearEntityPreviews();
        Mc264EntityGlow.reset();
        Mc264HiddenBlocks.onWorldSwap();
        Mc264BreakingRedirect.onWorldSwap();
        Mc264EntityTextures.reset();
        Mc264CameraOps.resetHurtTilt();
    }

    /** Clears all per-mod particle filters, queued intercepts, and client event rings (disconnect/shutdown). */
    static void reset() {
        synchronized (FILTER_LOCK) {
            FILTERS.clear();
            filterSnapshot = new SlotFilter[0];
            hasAnyFilter = false;
        }
        spawningFromMod = false;
        animateTickDepth = 0;
        explosionDepth = 0;
        tickingEntity = null;
        TICKING_STACK.clear();
        tickingDepth = 0;
        spawnedThisTick = 0;
        FIREWORK_BURSTS_THIS_TICK.set(0);
        HASH_BY_TYPE.clear();
        Mc264EntityGlow.reset();
        Mc264HiddenBlocks.reset();
        Mc264BreakingRedirect.reset();
        Mc264EntityTextures.reset();
        typeByHash = null;
        cachedRegistrySize = -1;
        cachedPackEpoch = -1L;
        clearAnimatedBlockBuffers();
        Mc264BiomeClimate.clearRings();
        Mc264BiomeClimate.disarmClientEventRings();
        Mc264WeatherControl.reset();
        Mc264CameraOps.resetHurtTilt();
        Mc264CameraOps.resetFireOverlay();
        Mc264CameraOps.resetViewBobbing();
        Mc264DetachedCamera.resetLightmapNightVision();
        Mc264EntityGlow.resetEntityHitboxes();
        Mc264EntityGlow.resetOwnNameTag();
        Mc264EntityGlow.resetNameTagStyle();
        Mc264TooltipBridge.OffsetState.reset();
        Mc264TooltipBridge.MaxWidthState.reset();
        Mc264TooltipBridge.PositionState.reset();
        Mc264TooltipBridge.ColorState.reset();
        Mc264ScreenOffset.reset();
        Mc264PosedBlockScene.reset();
        Mc264ClientBlockCollider.reset();
        Mc264WorldItemText.clearEntityPreviews();
    }

    private static void clearFilterOnly(int slot) {
        synchronized (FILTER_LOCK) {
            if (FILTERS.remove(Integer.valueOf(slot)) != null) {
                rebuildSnapshotLocked();
            }
        }
    }

    /** Thread-safely removes one mod slot's particle filter, queued intercepts, and weather/tint/wind state. */
    static void clearSlot(int slot) {
        clearFilterOnly(slot);
        clearAnimatedBlockWatchSlot(slot);
        Mc264WeatherControl.clearSlot(slot);
        Mc264BlockScene.clearSlot(slot);
        Mc264MimicModels.clearTintsBySlot(slot);
        Mc264MimicModels.clearQuadsBySlot(slot);
        Mc264WorldItemText.clearWorldEntitiesBySlot(slot);
        Mc264EntityGlow.clearSlot(slot);
        Mc264HiddenBlocks.clearSlot(slot);
        Mc264BreakingRedirect.clearSlot(slot);
        Mc264EntityTextures.clearSlot(slot);
        Mc264HeldItemTint.clearTextureSlot(slot);
        Mc264HeldItemTint.clearFirstPersonOffsetSlot(slot);
        Mc264CameraOps.clearHurtTiltSlot(slot);
        Mc264CameraOps.clearFireOverlaySlot(slot);
        Mc264CameraOps.clearViewBobbingSlot(slot);
        Mc264DetachedCamera.clearLightmapNightVisionSlot(slot);
        Mc264TooltipBridge.OffsetState.clearSlot(slot);
        Mc264TooltipBridge.MaxWidthState.clearSlot(slot);
        Mc264TooltipBridge.PositionState.clearSlot(slot);
        Mc264TooltipBridge.ColorState.clearSlot(slot);
        Mc264ScreenOffset.clearSlot(slot);
        Mc264HudPhases.clearHeartBlinkSlot(slot);
    }

    static boolean hasAnyFilter() {
        return hasAnyFilter;
    }

    private static void rebuildSnapshotLocked() {
        if (FILTERS.isEmpty()) {
            filterSnapshot = new SlotFilter[0];
            hasAnyFilter = false;
        } else {
            filterSnapshot = FILTERS.values().toArray(new SlotFilter[0]);
            hasAnyFilter = true;
        }
    }

    static boolean setFilter(int slot, int mode, int scopeFlags, long sourceTypeHash, long[] hashes) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return false;
        }
        if (mode < ClientVfxCodec.FILTER_MODE_OFF || mode > ClientVfxCodec.FILTER_MODE_INTERCEPT) {
            return false;
        }
        if ((scopeFlags & ~ClientVfxCodec.FILTER_SCOPE_MASK) != 0) {
            return false;
        }
        if (mode == ClientVfxCodec.FILTER_MODE_OFF || hashes == null || hashes.length == 0) {
            clearFilterOnly(slot);
            return true;
        }
        if (hashes.length > ClientVfxCodec.FILTER_MAX_HASHES) {
            return false;
        }
        long[] copy = new long[hashes.length];
        for (int i = 0; i < hashes.length; i++) {
            if (hashes[i] == 0L) {
                return false;
            }
            copy[i] = hashes[i];
        }
        Arrays.sort(copy);
        synchronized (FILTER_LOCK) {
            FILTERS.put(Integer.valueOf(slot), new SlotFilter(slot, mode, scopeFlags, sourceTypeHash, copy));
            rebuildSnapshotLocked();
        }
        return true;
    }

    // ---- Bytecode hooks (CLIENT_HOOKS only) ----

    /** Head hook on {@code ClientLevel.animateTick(int, int, int)}. */
    public static void onEnterAnimateTick() {
        boolean outer = animateTickDepth == 0;
        if (hasAnyFilter || hasAnyWatchRule || animateTickDepth > 0) {
            animateTickDepth++;
        }
        if (outer && hasAnyWatchRule) {
            beginAnimatedBlockTick();
        }
    }

    /**
     * Redirect hook for {@code Block.animateTick} inside {@code ClientLevel.doAnimateTick}.
     * Reduces to a single {@code volatile boolean} read when no mod watches any resolved block.
     */
    public static void onBlockAnimateTick(
        Block block, BlockState state, Level level, BlockPos pos, RandomSource random
    ) {
        if (hasAnyWatchedBlock && block != null && state != null && pos != null) {
            recordAnimatedBlock(block, state, pos.getX(), pos.getY(), pos.getZ());
        }
        block.animateTick(state, level, pos, random);
    }

    /** Fast-path callback invoked by {@link AnimatedSpriteAccel#doAnimateTick} when {@code fast_animate_tick} runs. */
    static void onAnimatedBlockSample(Block block, BlockState state, int x, int y, int z) {
        if (hasAnyWatchedBlock && block != null && state != null) {
            recordAnimatedBlock(block, state, x, y, z);
        }
    }

    /** Returns {@code true} when at least one resolved watch matches an air block (for air-skip fast paths). */
    static boolean hasAnyWatchedAir() {
        return hasAnyWatchedAir;
    }

    /** Returns {@code true} when at least one resolved block is currently watched (for tests). */
    static boolean hasAnyWatchedBlock() {
        return hasAnyWatchedBlock;
    }

    /** Marks the compiled animated-block watch snapshot dirty after a client tag reload. */
    static void onTagsUpdated() {
        if (hasAnyWatchRule) {
            animWatchDirty = true;
        }
    }

    /** Marks the compiled animated-block watch snapshot dirty when the active pack epoch changes. */
    static void onPackEpoch(long epoch) {
        if (epoch < 0L || epoch == animWatchPackEpoch) {
            return;
        }
        animWatchPackEpoch = epoch;
        if (hasAnyWatchRule) {
            animWatchDirty = true;
        }
    }

    /** Clears buffered {@code AnimatedBlock} samples across all slots while preserving watch rules. */
    static void clearAnimatedBlockBuffers() {
        if (!hasAnyWatchRule) {
            return;
        }
        synchronized (ANIM_WATCH_LOCK) {
            for (SlotAnimWatch sw : ANIM_WATCHES.values()) {
                synchronized (sw) {
                    sw.count = 0;
                }
            }
        }
    }

    /** Removes one mod slot's animated-block watch rules and buffered samples. */
    static void clearAnimatedBlockWatchSlot(int slot) {
        synchronized (ANIM_WATCH_LOCK) {
            SlotAnimWatch prev = ANIM_WATCHES.remove(Integer.valueOf(slot));
            if (prev == null) {
                return;
            }
            synchronized (prev) {
                prev.count = 0;
            }
            animWatchTotal = Math.max(0, animWatchTotal - prev.hashes.length);
            animWatchRulesGen++;
            if (ANIM_WATCHES.isEmpty()) {
                animWatchTotal = 0;
                hasAnyWatchRule = false;
                hasAnyWatchedBlock = false;
                hasAnyWatchedAir = false;
                animWatchSnapshot = EMPTY_ANIM_SNAPSHOT;
                animWatchDirty = false;
            } else {
                animWatchDirty = true;
            }
        }
    }

    /** Clears animated-block watch rules owned by remote server-pushed mods (disconnect). */
    static void clearRemoteAnimatedBlockWatches() {
        if (!hasAnyWatchRule) {
            return;
        }
        synchronized (ANIM_WATCH_LOCK) {
            boolean removed = false;
            var it = ANIM_WATCHES.entrySet().iterator();
            while (it.hasNext()) {
                SlotAnimWatch sw = it.next().getValue();
                if (sw.remote) {
                    synchronized (sw) {
                        sw.count = 0;
                    }
                    animWatchTotal = Math.max(0, animWatchTotal - sw.hashes.length);
                    it.remove();
                    removed = true;
                }
            }
            if (!removed) {
                return;
            }
            animWatchRulesGen++;
            if (ANIM_WATCHES.isEmpty()) {
                animWatchTotal = 0;
                hasAnyWatchRule = false;
                hasAnyWatchedBlock = false;
                hasAnyWatchedAir = false;
                animWatchSnapshot = EMPTY_ANIM_SNAPSHOT;
                animWatchDirty = false;
            } else {
                animWatchDirty = true;
            }
        }
    }

    /** Clears all animated-block watch rules and buffered samples (pack swap, client close, {@code uninstall()}). */
    static void clearAllAnimatedBlockWatches() {
        synchronized (ANIM_WATCH_LOCK) {
            clearAllAnimatedBlockWatchesLocked();
            animWatchPackEpoch = -1L;
        }
    }

    private static void clearAllAnimatedBlockWatchesLocked() {
        for (SlotAnimWatch sw : ANIM_WATCHES.values()) {
            synchronized (sw) {
                sw.count = 0;
            }
        }
        ANIM_WATCHES.clear();
        animWatchTotal = 0;
        animWatchRulesGen++;
        hasAnyWatchRule = false;
        hasAnyWatchedBlock = false;
        hasAnyWatchedAir = false;
        animWatchSnapshot = EMPTY_ANIM_SNAPSHOT;
        animWatchDirty = false;
    }

    /** Replaces or clears one mod slot's animated-block watch rules ({@code .Init}-safe, thread-safe). */
    static boolean setAnimatedBlockWatch(int slot, boolean remote, long[] hashes, int[] flags) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) {
            return false;
        }
        int count = hashes == null ? 0 : hashes.length;
        if (count == 0) {
            clearAnimatedBlockWatchSlot(slot);
            return true;
        }
        if (flags == null || flags.length != count || count > ClientVfxCodec.ANIMATED_BLOCK_WATCH_MAX_PER_SLOT) {
            return false;
        }
        long[] hCopy = new long[count];
        int[] fCopy = new int[count];
        for (int i = 0; i < count; i++) {
            if (hashes[i] == 0L || (flags[i] & ~ClientVfxCodec.ANIMATED_BLOCK_WATCH_FLAGS_MASK) != 0) {
                return false;
            }
            hCopy[i] = hashes[i];
            fCopy[i] = flags[i];
        }
        synchronized (ANIM_WATCH_LOCK) {
            SlotAnimWatch prev = ANIM_WATCHES.get(Integer.valueOf(slot));
            int prevLen = prev == null ? 0 : prev.hashes.length;
            int otherTotal = Math.max(0, animWatchTotal - prevLen);
            if (otherTotal + count > ClientVfxCodec.ANIMATED_BLOCK_WATCH_MAX_GLOBAL) {
                return false;
            }
            if (prev != null) {
                synchronized (prev) {
                    prev.count = 0;
                }
            }
            ANIM_WATCHES.put(Integer.valueOf(slot), new SlotAnimWatch(remote, hCopy, fCopy));
            animWatchTotal = otherTotal + count;
            animWatchRulesGen++;
            hasAnyWatchRule = true;
            animWatchDirty = true;
        }
        return true;
    }

    private static void beginAnimatedBlockTick() {
        ensureAnimatedWatchSnapshot();
        SlotAnimWatch[] slots = animWatchSnapshot.slots;
        for (int i = 0; i < slots.length; i++) {
            SlotAnimWatch sw = slots[i];
            synchronized (sw) {
                sw.count = 0;
            }
        }
    }

    private static void ensureAnimatedWatchSnapshot() {
        long rg = animWatchRulesGen;
        long tg = Mc264CollisionPolicy.tagGeneration();
        int bs = BuiltInRegistries.BLOCK.size();
        AnimWatchSnapshot cur = animWatchSnapshot;
        if (!animWatchDirty && cur.rulesGen == rg && cur.tagGen == tg && cur.blockRegSize == bs) {
            return;
        }
        SlotAnimWatch[] slots;
        synchronized (ANIM_WATCH_LOCK) {
            rg = animWatchRulesGen;
            if (ANIM_WATCHES.isEmpty()) {
                animWatchSnapshot = EMPTY_ANIM_SNAPSHOT;
                hasAnyWatchedAir = false;
                hasAnyWatchedBlock = false;
                hasAnyWatchRule = false;
                animWatchDirty = false;
                return;
            }
            slots = ANIM_WATCHES.values().toArray(NO_ANIM_SLOTS);
        }
        boolean needIds = false;
        boolean needTags = false;
        for (SlotAnimWatch sw : slots) {
            for (int f : sw.flags) {
                if ((f & ClientVfxCodec.ANIMATED_BLOCK_WATCH_FLAG_TAG) != 0) {
                    needTags = true;
                } else {
                    needIds = true;
                }
            }
        }
        HashMap<Long, Block> blockByHash = null;
        if (needIds) {
            blockByHash = new HashMap<>(Math.max(16, (bs * 4) / 3 + 1));
            for (Map.Entry<ResourceKey<Block>, Block> e : BuiltInRegistries.BLOCK.entrySet()) {
                Identifier id = e.getKey().identifier();
                if (id != null && e.getValue() != null) {
                    blockByHash.put(Long.valueOf(Xxh64.hash(id.toString())), e.getValue());
                }
            }
        }
        HashMap<Long, HolderSet.Named<Block>> tagByHash = null;
        if (needTags) {
            tagByHash = new HashMap<>();
            try (Stream<HolderSet.Named<Block>> stream = BuiltInRegistries.BLOCK.getTags()) {
                final HashMap<Long, HolderSet.Named<Block>> dst = tagByHash;
                stream.forEach(named -> {
                    Identifier id = named.key().location();
                    if (id != null) {
                        dst.put(Long.valueOf(Xxh64.hash(id.toString())), named);
                    }
                });
            } catch (IllegalStateException ignored) {
                // Tags not yet bound; onClientTagsUpdated() marks dirty once PendingTags.apply() runs.
            }
        }
        Reference2ObjectOpenHashMap<Block, IntArrayList> acc = new Reference2ObjectOpenHashMap<>();
        for (int si = 0; si < slots.length; si++) {
            SlotAnimWatch sw = slots[si];
            for (int ei = 0; ei < sw.hashes.length; ei++) {
                Long key = Long.valueOf(sw.hashes[ei]);
                if ((sw.flags[ei] & ClientVfxCodec.ANIMATED_BLOCK_WATCH_FLAG_TAG) == 0) {
                    Block b = blockByHash != null ? blockByHash.get(key) : null;
                    if (b != null) {
                        addSlotIndex(acc, b, si);
                    }
                } else {
                    HolderSet.Named<Block> named = tagByHash != null ? tagByHash.get(key) : null;
                    if (named != null) {
                        for (Holder<Block> h : named) {
                            Block b = h.value();
                            if (b != null) {
                                addSlotIndex(acc, b, si);
                            }
                        }
                    }
                }
            }
        }
        Reference2ObjectOpenHashMap<Block, int[]> map = new Reference2ObjectOpenHashMap<>(acc.size());
        for (var e : acc.reference2ObjectEntrySet()) {
            map.put(e.getKey(), e.getValue().toIntArray());
        }
        boolean anyAir = map.containsKey(Blocks.AIR)
            || map.containsKey(Blocks.CAVE_AIR)
            || map.containsKey(Blocks.VOID_AIR);
        AnimWatchSnapshot next = new AnimWatchSnapshot(rg, tg, bs, slots, map);
        synchronized (ANIM_WATCH_LOCK) {
            if (animWatchRulesGen == rg) {
                animWatchSnapshot = next;
                hasAnyWatchedAir = anyAir;
                hasAnyWatchedBlock = !map.isEmpty();
                animWatchDirty = false;
            }
        }
    }

    private static void addSlotIndex(Reference2ObjectOpenHashMap<Block, IntArrayList> acc, Block block, int slotIdx) {
        IntArrayList list = acc.get(block);
        if (list == null) {
            list = new IntArrayList(2);
            acc.put(block, list);
            list.add(slotIdx);
        } else if (list.getInt(list.size() - 1) != slotIdx) {
            list.add(slotIdx);
        }
    }

    private static void recordAnimatedBlock(Block block, BlockState state, int x, int y, int z) {
        AnimWatchSnapshot snap = animWatchSnapshot;
        int[] targets = snap.byBlock.get(block);
        if (targets == null) {
            return;
        }
        int stateId = Block.getId(state);
        SlotAnimWatch[] slots = snap.slots;
        for (int i = 0; i < targets.length; i++) {
            SlotAnimWatch sw = slots[targets[i]];
            synchronized (sw) {
                int c = sw.count;
                if (c < ClientVfxCodec.ANIMATED_BLOCK_MAX_PER_TICK) {
                    int o = c << 2;
                    sw.buf[o] = x;
                    sw.buf[o + 1] = y;
                    sw.buf[o + 2] = z;
                    sw.buf[o + 3] = stateId;
                    sw.count = c + 1;
                }
            }
        }
    }

    /** Encodes up to {@code maxCount} buffered {@code AnimatedBlock} samples for {@code slot} into {@code out}. */
    static int readAnimatedBlocks(int slot, int maxCount, byte[] out, int outCap) {
        if (out == null || outCap < 4) {
            return -1;
        }
        if (slot < 0 || slot >= MAX_MOD_SLOTS || maxCount <= 0 || !hasAnyWatchRule) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        SlotAnimWatch sw;
        synchronized (ANIM_WATCH_LOCK) {
            sw = ANIM_WATCHES.get(Integer.valueOf(slot));
        }
        if (sw == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        int fit = (outCap - 4) / ClientVfxCodec.ANIMATED_BLOCK_BYTES;
        int cap = Math.min(Math.min(maxCount, ClientVfxCodec.ANIMATED_BLOCK_MAX_PER_TICK), fit);
        synchronized (sw) {
            int n = Math.min(sw.count, cap);
            PlayerOpsCodec.putLe32(out, 0, n);
            for (int i = 0; i < n; i++) {
                int so = i << 2;
                int doff = 4 + i * ClientVfxCodec.ANIMATED_BLOCK_BYTES;
                PlayerOpsCodec.putLe32(out, doff, sw.buf[so]);
                PlayerOpsCodec.putLe32(out, doff + 4, sw.buf[so + 1]);
                PlayerOpsCodec.putLe32(out, doff + 8, sw.buf[so + 2]);
                PlayerOpsCodec.putLe32(out, doff + 12, sw.buf[so + 3]);
            }
            return 4 + n * ClientVfxCodec.ANIMATED_BLOCK_BYTES;
        }
    }

    private static int syncWatchAnimatedBlocks(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ClientVfxCodec.ANIMATED_BLOCK_WATCH_HDR_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int count = PlayerOpsCodec.le32(in, 4);
        int reqFlags = PlayerOpsCodec.le32(in, 8);
        int reserved = PlayerOpsCodec.le32(in, 12);
        if (reserved != 0
            || (reqFlags & ~ClientVfxCodec.ANIMATED_BLOCK_WATCH_REQ_FLAGS_MASK) != 0
            || count < 0
            || count > ClientVfxCodec.ANIMATED_BLOCK_WATCH_MAX_PER_SLOT
            || ClientVfxCodec.ANIMATED_BLOCK_WATCH_HDR_BYTES + count * ClientVfxCodec.ANIMATED_BLOCK_WATCH_ENTRY_BYTES != inLen) {
            out[0] = 0;
            return 1;
        }
        long[] hashes = new long[count];
        int[] flags = new int[count];
        for (int i = 0; i < count; i++) {
            int off = ClientVfxCodec.ANIMATED_BLOCK_WATCH_HDR_BYTES + i * ClientVfxCodec.ANIMATED_BLOCK_WATCH_ENTRY_BYTES;
            hashes[i] = PlayerOpsCodec.le64(in, off);
            flags[i] = PlayerOpsCodec.le32(in, off + 8);
            if (PlayerOpsCodec.le32(in, off + 12) != 0) {
                out[0] = 0;
                return 1;
            }
        }
        if (ad != null && ad.hostRuntime() != null) {
            onPackEpoch(ad.hostRuntime().packEpoch());
        }
        boolean remote = (reqFlags & ClientVfxCodec.ANIMATED_BLOCK_WATCH_REQ_FLAG_REMOTE) != 0;
        out[0] = (byte) (setAnimatedBlockWatch(slot, remote, hashes, flags) ? 1 : 0);
        return 1;
    }

    private static int syncReadAnimatedBlocks(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.ANIMATED_BLOCK_READ_REQ_BYTES || out == null || outCap < 4) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 4);
        return readAnimatedBlocks(slot, maxCount, out, outCap);
    }

    /** Exit/finally hook on {@code ClientLevel.animateTick(int, int, int)}. */
    public static void onExitAnimateTick() {
        if (animateTickDepth > 0) {
            animateTickDepth--;
        }
    }

    /** Head hook on {@code ClientLevel.tickNonPassenger(Entity)}. */
    public static void onEnterEntityTick(Entity entity) {
        if (!hasAnyFilter && tickingDepth == 0) {
            return;
        }
        if (tickingDepth > 0 && tickingEntity != null) {
            TICKING_STACK.push(tickingEntity);
        }
        tickingEntity = entity;
        tickingDepth++;
    }

    /** Exit/finally hook on {@code ClientLevel.tickNonPassenger(Entity)}. */
    public static void onExitEntityTick() {
        if (tickingDepth <= 0) {
            return;
        }
        tickingDepth--;
        if (tickingDepth == 0) {
            tickingEntity = null;
            TICKING_STACK.clear();
        } else {
            tickingEntity = TICKING_STACK.isEmpty() ? null : TICKING_STACK.pop();
        }
    }

    /**
     * Head-veto hook on {@code ClientLevel.doAddParticle}. Zero-tax single volatile read when no
     * mod has registered a particle filter.
     */
    public static boolean onDoAddParticle(
        ParticleOptions opts, boolean overrideLimiter, boolean alwaysShow,
        double x, double y, double z, double xd, double yd, double zd
    ) {
        if (!hasAnyFilter || spawningFromMod || opts == null) {
            return false;
        }
        ParticleType<?> type = opts.getType();
        if (type == null) {
            return false;
        }
        long pHash = hashOfParticleType(type);
        if (pHash == 0L) {
            return false;
        }
        boolean inAnim = animateTickDepth > 0;
        Entity src = tickingDepth > 0 ? tickingEntity : null;
        boolean inEnt = src != null;
        long srcId = 0L;
        long srcTypeHash = 0L;
        int srcSize = 0;
        if (inEnt) {
            srcId = Mc264Adapter.liveEntityId(src.getId());
            Mc264Adapter ad = Mc264Adapter.activeAdapter();
            if (ad != null) {
                srcTypeHash = ad.entityTypeHash(src.getType());
            } else {
                Identifier eid = BuiltInRegistries.ENTITY_TYPE.getKey(src.getType());
                srcTypeHash = eid != null ? Xxh64.hash(eid.toString()) : 0L;
            }
            srcSize = Mc264BiomeClimate.entityVisualSize(src);
        }
        int blockStateId = opts instanceof BlockParticleOption bpo ? Block.getId(bpo.getState()) : 0;
        int tintRgba = 0;
        if (opts instanceof ColorParticleOption cpo) {
            int r = Math.clamp(Math.round(cpo.getRed() * 255.0f), 0, 255);
            int g = Math.clamp(Math.round(cpo.getGreen() * 255.0f), 0, 255);
            int b = Math.clamp(Math.round(cpo.getBlue() * 255.0f), 0, 255);
            int a = Math.clamp(Math.round(cpo.getAlpha() * 255.0f), 0, 255);
            tintRgba = (r << 24) | (g << 16) | (b << 8) | a;
        }
        int flags = (overrideLimiter ? ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER : 0)
            | (alwaysShow ? ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW : 0);
        return evaluateFilter(
            pHash, inAnim, inEnt, explosionDepth > 0,
            srcId, srcTypeHash, srcSize, blockStateId, tintRgba, flags, x, y, z, xd, yd, zd
        );
    }

    static boolean evaluateFilter(
        long pHash,
        boolean inAnim,
        boolean inEnt,
        long srcId,
        long srcTypeHash,
        int srcSize,
        int blockStateId,
        int tintRgba,
        int flags,
        double x,
        double y,
        double z,
        double xd,
        double yd,
        double zd
    ) {
        return evaluateFilter(
            pHash, inAnim, inEnt, false,
            srcId, srcTypeHash, srcSize, blockStateId, tintRgba, flags, x, y, z, xd, yd, zd
        );
    }

    static boolean evaluateFilter(
        long pHash,
        boolean inAnim,
        boolean inEnt,
        boolean inExplosion,
        long srcId,
        long srcTypeHash,
        int srcSize,
        int blockStateId,
        int tintRgba,
        int flags,
        double x,
        double y,
        double z,
        double xd,
        double yd,
        double zd
    ) {
        if (!hasAnyFilter || spawningFromMod) {
            return false;
        }
        SlotFilter[] snap = filterSnapshot;
        boolean suppress = false;
        int srcKind = inAnim
            ? ClientVfxCodec.PARTICLE_SRC_ANIMATE_TICK
            : (inEnt ? ClientVfxCodec.PARTICLE_SRC_ENTITY_TICK : ClientVfxCodec.PARTICLE_SRC_OTHER);
        for (SlotFilter sf : snap) {
            if (!sf.matchesHash(pHash) || !sf.matchesContext(inAnim, inEnt, inExplosion, srcTypeHash)) {
                continue;
            }
            suppress = true;
            if (sf.mode == ClientVfxCodec.FILTER_MODE_INTERCEPT) {
                byte[] rec = new byte[ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES];
                PlayerOpsCodec.putLe64(rec, 8, pHash);
                PlayerOpsCodec.putLe64(rec, 16, srcId);
                PlayerOpsCodec.putLe64(rec, 24, srcTypeHash);
                PlayerOpsCodec.putLe32(rec, 32, srcSize);
                PlayerOpsCodec.putLe32(rec, 36, blockStateId);
                PlayerOpsCodec.putLe32(rec, 40, tintRgba);
                rec[44] = (byte) srcKind;
                rec[45] = (byte) (flags & ClientVfxCodec.INTERCEPTED_PARTICLE_FLAG_MASK);
                PlayerOpsCodec.putLe64(rec, 48, Double.doubleToRawLongBits(Double.isFinite(x) ? x : 0.0));
                PlayerOpsCodec.putLe64(rec, 56, Double.doubleToRawLongBits(Double.isFinite(y) ? y : 0.0));
                PlayerOpsCodec.putLe64(rec, 64, Double.doubleToRawLongBits(Double.isFinite(z) ? z : 0.0));
                PlayerOpsCodec.putLe64(rec, 72, Double.doubleToRawLongBits(Double.isFinite(xd) ? xd : 0.0));
                PlayerOpsCodec.putLe64(rec, 80, Double.doubleToRawLongBits(Double.isFinite(yd) ? yd : 0.0));
                PlayerOpsCodec.putLe64(rec, 88, Double.doubleToRawLongBits(Double.isFinite(zd) ? zd : 0.0));
                synchronized (FILTER_LOCK) {
                    if (FILTERS.get(Integer.valueOf(sf.slot)) == sf) {
                        PlayerOpsCodec.putLe64(rec, 0, interceptNextSeq++);
                        while (sf.queue.size() >= ClientVfxCodec.INTERCEPT_RING_CAP) {
                            sf.queue.pollFirst();
                        }
                        sf.queue.addLast(rec);
                    }
                }
            }
        }
        return suppress;
    }

    static int pollIntercepted(int slot, int maxCount, byte[] out, int outCap) {
        if (out == null || outCap < 4) {
            return -1;
        }
        int cap = Math.min(Math.max(0, maxCount), ClientVfxCodec.INTERCEPT_POLL_MAX);
        cap = Math.min(cap, (outCap - 4) / ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES);
        int copied = 0;
        synchronized (FILTER_LOCK) {
            SlotFilter sf = FILTERS.get(Integer.valueOf(slot));
            if (sf != null) {
                while (copied < cap && !sf.queue.isEmpty()) {
                    byte[] rec = sf.queue.pollFirst();
                    System.arraycopy(rec, 0, out, 4 + copied * ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES,
                        ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES);
                    copied++;
                }
            }
        }
        PlayerOpsCodec.putLe32(out, 0, copied);
        return 4 + copied * ClientVfxCodec.INTERCEPTED_PARTICLE_BYTES;
    }

    /** Head hook on {@code MultiPlayerGameMode.startDestroyBlock(BlockPos, Direction)}. */
    public static void onStartDestroyBlock(Minecraft mc, BlockPos pos, Direction face) {
        if (mc == null || pos == null) {
            return;
        }
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null || player.isSpectator()) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.isWorldReadActive()) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state == null || state.isAir()) {
            return;
        }
        int flags = (player.getAbilities().instabuild ? ClientVfxCodec.CLIENT_BLK_FLAG_CREATIVE : 0)
            | (player.isShiftKeyDown() ? ClientVfxCodec.CLIENT_BLK_FLAG_SNEAKING : 0);
        int faceOrd = face != null ? face.get3DDataValue() : 255;
        Mc264BiomeClimate.pushBlockEvent(
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            Block.getId(state), ClientVfxCodec.CLIENT_BLK_EV_ATTACK_START, faceOrd, flags
        );
    }

    /** Before-invoke hook on {@code LeavesBlock.randomTick} -> {@code ServerLevel.removeBlock} (client builds only). */
    public static void onLeafDecay(BlockState state, ServerLevel level, BlockPos pos) {
        Mc264BiomeClimate.onLeafDecayBeforeRemove(state, level, pos);
    }

    /**
     * After-invoke hook on {@code ClientPacketListener.handleTakeItemEntity(ClientboundTakeItemEntityPacket)}
     * immediately after {@code PacketUtils.ensureRunningOnSameThread}, before the client shrinks or
     * removes the {@link ItemEntity}.
     */
    public static void onClientTakeItemEntity(ClientPacketListener listener, ClientboundTakeItemEntityPacket packet) {
        if (listener == null || packet == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        ClientLevel level = listener.getLevel();
        if (level == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        LocalPlayer local = mc != null ? mc.player : null;
        dispatchClientTakeItemEntity(ad, level, local != null ? local.getId() : 0, packet);
    }

    /**
     * Dispatches {@code .ClientItemPickup} for {@code packet} when the target is a live non-empty
     * {@link ItemEntity}, the collector is a {@link Player}, and {@code packet.amount() > 0}.
     */
    static void dispatchClientTakeItemEntity(
        Mc264Adapter ad, Level level, int localPlayerId, ClientboundTakeItemEntityPacket packet
    ) {
        if (ad == null || level == null || packet == null) {
            return;
        }
        int amount = packet.amount();
        if (amount <= 0) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.hasActiveExtHooks()
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return;
        }
        Entity target = level.getEntity(packet.itemId());
        if (!(target instanceof ItemEntity itemEntity) || itemEntity.isRemoved()) {
            return;
        }
        Entity collector = level.getEntity(packet.playerId());
        if (!(collector instanceof Player player)) {
            return;
        }
        ItemStack stack = itemEntity.getItem();
        if (stack == null || stack.isEmpty()) {
            return;
        }
        long ih = Mc264PortBeOps.itemHashOf(stack.getItem());
        if (ih == 0L) {
            return;
        }
        int meta = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        if (meta == ComponentInternBridge.META_ID_INVALID) {
            return;
        }
        int remaining = Math.max(0, stack.getCount() - amount);
        int flags = (localPlayerId != 0 && player.getId() == localPlayerId)
            ? HostCoreRuntime.ITEM_PICKUP_TAKEN_FLAG_LOCAL_PLAYER
            : 0;
        rt.dispatchClientItemPickup(
            player.getId(),
            Mc264Adapter.dimensionId(level),
            Mc264Adapter.liveEntityId(itemEntity.getId()),
            ih,
            meta,
            amount,
            remaining,
            flags
        );
    }

    /**
     * After-invoke hook on {@code ClientPacketListener.handleEntityEvent(ClientboundEntityEventPacket)}
     * immediately after {@code PacketUtils.ensureRunningOnSameThread}.
     */
    public static void onClientEntityEvent(ClientPacketListener listener, ClientboundEntityEventPacket packet) {
        if (!Mc264BiomeClimate.isEntityEventsArmed() || listener == null || packet == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.isWorldReadActive()) {
            return;
        }
        ClientLevel level = listener.getLevel();
        if (level == null) {
            return;
        }
        Entity entity = packet.getEntity(level);
        if (entity == null) {
            return;
        }
        Mc264BiomeClimate.pushEntityEvent(
            Mc264Adapter.liveEntityId(entity.getId()),
            packet.getEventId() & 0xFF
        );
    }

    /**
     * After-invoke hook on {@code ClientPacketListener.handleSoundEvent(ClientboundSoundPacket)}
     * immediately after {@code PacketUtils.ensureRunningOnSameThread}.
     */
    public static void onClientSoundEvent(ClientPacketListener listener, ClientboundSoundPacket packet) {
        if (!Mc264BiomeClimate.isSoundEventsArmed() || listener == null || packet == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.isWorldReadActive()) {
            return;
        }
        if (listener.getLevel() == null) {
            return;
        }
        recordClientSound(
            packet.getSound(), packet.getSource(),
            packet.getX(), packet.getY(), packet.getZ(),
            packet.getVolume(), packet.getPitch()
        );
    }

    /**
     * After-invoke hook on {@code ClientPacketListener.handleSoundEntityEvent(ClientboundSoundEntityPacket)}
     * immediately after {@code PacketUtils.ensureRunningOnSameThread}.
     */
    public static void onClientSoundEntityEvent(ClientPacketListener listener, ClientboundSoundEntityPacket packet) {
        if (!Mc264BiomeClimate.isSoundEventsArmed() || listener == null || packet == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || !rt.isWorldReadActive()) {
            return;
        }
        ClientLevel level = listener.getLevel();
        if (level == null) {
            return;
        }
        Entity entity = level.getEntity(packet.getId());
        if (entity == null) {
            return;
        }
        recordClientSound(
            packet.getSound(), packet.getSource(),
            entity.getX(), entity.getY(), entity.getZ(),
            packet.getVolume(), packet.getPitch()
        );
    }

    /**
     * Validates and appends one server-sent sound event. Drops null/out-of-range categories,
     * unresolved sound holders, and non-finite coordinates, volume, or pitch.
     */
    static boolean recordClientSound(
        Holder<SoundEvent> sound,
        SoundSource source,
        double x,
        double y,
        double z,
        float volume,
        float pitch
    ) {
        if (source == null
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Float.isFinite(volume) || !Float.isFinite(pitch)) {
            return false;
        }
        int cat = source.ordinal();
        if (cat < 0 || cat >= HudPhaseCodec.SOUND_SOURCE_COUNT) {
            return false;
        }
        long soundHash = hashSoundHolder(sound);
        if (soundHash == 0L) {
            return false;
        }
        Mc264BiomeClimate.pushSoundEvent(soundHash, cat, x, y, z, volume, pitch);
        return true;
    }

    /**
     * Returns {@code xxh64("ns:path", 0)} for a registered or direct {@link SoundEvent} holder,
     * matching {@code Mc264EntityInspect.soundHolderHash} without triggering its static init.
     */
    static long hashSoundHolder(Holder<SoundEvent> holder) {
        if (holder == null) {
            return 0L;
        }
        Optional<ResourceKey<SoundEvent>> key = holder.unwrapKey();
        if (key.isPresent()) {
            Identifier id = key.get().identifier();
            return id != null ? Xxh64.hash(id.toString()) : 0L;
        }
        if (!holder.isBound()) {
            return 0L;
        }
        SoundEvent ev = holder.value();
        return (ev != null && ev.location() != null) ? Xxh64.hash(ev.location().toString()) : 0L;
    }

    /**
     * Redirect hook for {@code Optional.ifPresent} inside {@code ClientPacketListener.handleExplosion}
     * so the center explosion particle runs under {@link ClientVfxCodec#FILTER_SCOPE_EXPLOSION}.
     */
    public static <T> void ifPresentInExplosionScope(Optional<T> opt, Consumer<? super T> action) {
        if (opt == null || action == null) {
            return;
        }
        if (!hasAnyFilter && explosionDepth == 0) {
            opt.ifPresent(action);
            return;
        }
        explosionDepth++;
        try {
            opt.ifPresent(action);
        } finally {
            if (explosionDepth > 0) {
                explosionDepth--;
            }
        }
    }

    /**
     * Redirect hook for {@code ClientExplosionTracker.tick(ClientLevel)} inside {@code ClientLevel.tick}
     * so delayed/tracked block-break explosion particles run under {@link ClientVfxCodec#FILTER_SCOPE_EXPLOSION}.
     */
    public static void tickExplosionTracker(ClientExplosionTracker tracker, ClientLevel level) {
        if (tracker == null) {
            return;
        }
        if (!hasAnyFilter && explosionDepth == 0) {
            tracker.tick(level);
            return;
        }
        explosionDepth++;
        try {
            tracker.tick(level);
        } finally {
            if (explosionDepth > 0) {
                explosionDepth--;
            }
        }
    }

    static boolean isInExplosionScope() {
        return explosionDepth > 0;
    }

    /**
     * After-invoke hook on {@code ClientPacketListener.handleExplosion(ClientboundExplodePacket)}
     * immediately after {@code PacketUtils.ensureRunningOnSameThread}.
     */
    public static void onClientExplosion(ClientPacketListener listener, ClientboundExplodePacket packet) {
        if (listener == null || packet == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || rt.isDedicatedServer() || listener.getLevel() == null) {
            return;
        }
        recordClientExplosion(packet);
    }

    /** Validates and appends one {@link ClientboundExplodePacket} to the bounded explosion ring. */
    static boolean recordClientExplosion(ClientboundExplodePacket packet) {
        if (packet == null) {
            return false;
        }
        Vec3 c = packet.center();
        float r = packet.radius();
        if (c == null || !Double.isFinite(c.x) || !Double.isFinite(c.y) || !Double.isFinite(c.z)
            || !Float.isFinite(r)) {
            return false;
        }
        long pHash = 0L;
        Optional<ParticleOptions> opt = packet.explosionParticle();
        if (opt != null && opt.isPresent()) {
            ParticleType<?> type = opt.get().getType();
            if (type != null) {
                pHash = hashOfParticleType(type);
            }
        }
        Mc264BiomeClimate.pushExplosion(c.x, c.y, c.z, Math.max(0.0f, r), Math.max(0, packet.blockCount()), pHash);
        return true;
    }

    // ---- Client-only sync-op dispatcher (400..409, 414..437) ----

    /** Handles client-only {@link ClientVfxCodec} sync calls (no client types in signature). */
    static int handleSyncCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        if (op == ClientVfxCodec.SYNC_OP_PARTICLE_FILTER_CLEAR_SLOT) {
            if (in == null || inLen != 4 || out == null || outCap < 1) {
                return -1;
            }
            clearSlot(PlayerOpsCodec.le32(in, 0));
            out[0] = 1;
            return 1;
        }
        if (ad == null || ad.hostRuntime() == null || ad.hostRuntime().isDedicatedServer()) {
            return -1;
        }
        Minecraft mc = ad.clientInstance();
        return switch (op) {
            case ClientVfxCodec.SYNC_OP_SPAWN_CLIENT_PARTICLE -> syncSpawnClientParticle(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_PARTICLE_FILTER -> syncSetParticleFilter(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_POLL_INTERCEPTED_PARTICLES -> syncPollIntercepted(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_TINT_AT -> syncBlockTintAt(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_DAMAGE_EVENTS -> syncReadDamageEvents(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_DAMAGE_SOURCE_POS -> syncReadDamageSourcePos(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_BLOCK_EVENTS -> syncReadBlockEvents(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_ENTITY_EVENTS -> syncReadEntityEvents(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_SOUND_EVENTS -> syncReadSoundEvents(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_CLIENT_EXPLOSIONS -> syncReadExplosions(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_WATCH_ANIMATED_BLOCKS -> syncWatchAnimatedBlocks(ad, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ANIMATED_BLOCKS -> syncReadAnimatedBlocks(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_WEATHER_SUPPRESS -> Mc264WeatherControl.syncSetWeatherSuppress(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_VOID_DARKNESS_SUPPRESS -> Mc264WeatherControl.syncSetVoidDarknessSuppress(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_PARTICLE_TINT_RULE -> Mc264WeatherControl.syncSetParticleTintRule(in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_CLIENT_PARTICLE_WIND -> Mc264WeatherControl.syncSetClientParticleWind(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_CLIENT_PARTICLE_WIND_FIELD -> Mc264WeatherControl.syncSetClientParticleWindField(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_WORLD_BLOCK_DRAW,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_FREE,
                 ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE -> Mc264BlockScene.handleSyncCall(mc, op, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_UI_MAP -> Mc264HudPhases.syncUiMap(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_WEATHER_LEAN -> Mc264WeatherControl.syncSetWeatherLean(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_BLOCK_TINT_BATCH -> Mc264MimicModels.syncSetBlockTintBatch(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_BLOCK_QUADS -> Mc264MimicModels.syncSetBlockQuads(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_POSED_SPACE_RENDER_POSE -> syncPosedSpaceRenderPose(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW -> Mc264WorldItemText.syncWorldEntityDraw(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_PREVIEW_INTERN -> Mc264WorldItemText.syncEntityPreviewIntern(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW_EX -> Mc264WorldItemText.syncWorldEntityDrawEx(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_ENTITY_GLOW_OVERRIDES -> Mc264EntityGlow.syncSetEntityGlowOverrides(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES -> Mc264EntityGlow.syncSetEntityHiddenOverrides(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES -> Mc264EntityGlow.syncSetEntityInvisibleOverrides(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_USE_ITEM_SHOW -> Mc264EntityGlow.syncEntityUseItemShow(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN -> Mc264EntityGlow.syncEntityNameTagSetHidden(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_NAME_TAG_SET_SUFFIX -> Mc264EntityGlow.syncEntityNameTagSetSuffix(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_OWN_NAME_TAG -> Mc264EntityGlow.syncSetOwnNameTag(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_NAME_TAG_STYLE -> Mc264EntityGlow.syncSetNameTagStyle(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_BLOCKS_HIDDEN -> Mc264HiddenBlocks.syncSetBlocksHidden(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_RETARGET_BREAKING_OVERLAY -> Mc264BreakingRedirect.syncRetarget(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_TEXTURE_SET -> Mc264EntityTextures.syncEntityTextureSet(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_LAYERS_SET -> Mc264EntityTextures.syncEntityLayersSet(ad, mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_SKY_OVERRIDE -> Mc264WeatherControl.syncSetSkyOverride(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_HURT_TILT -> Mc264CameraOps.syncSetHurtTilt(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_FIRE_OVERLAY -> Mc264CameraOps.syncSetFireOverlay(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_VIEW_BOBBING -> Mc264CameraOps.syncSetViewBobbing(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_LIGHTMAP_NIGHT_VISION -> Mc264DetachedCamera.syncSetLightmapNightVision(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_ENTITY_HITBOXES -> Mc264EntityGlow.syncEntityHitboxes(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_TOOLTIP_SET_OFFSET -> Mc264TooltipBridge.OffsetState.syncSet(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_TOOLTIP_SET_MAX_WIDTH -> Mc264TooltipBridge.MaxWidthState.syncSet(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_TOOLTIP_SET_POSITION -> Mc264TooltipBridge.PositionState.syncSet(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_TOOLTIP_SET_COLORS -> Mc264TooltipBridge.ColorState.syncSet(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_SCREEN_BACKDROP -> Mc264ScreenOffset.handleSyncSetBackdrop(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_SET_HOTBAR_SELECTION_OFFSET -> Mc264ScreenOffset.handleSyncSetHotbarSelectionOffset(mc, in, inLen, out, outCap);
            case ClientVfxCodec.SYNC_OP_BLOCK_SCENE_DRAW_POSED,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_HOME,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_ENTITY,
                 ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT -> Mc264BlockScene.handleSyncCall(mc, op, in, inLen, out, outCap);
            default -> -1;
        };
    }

    /** Client render-thread guard for {@link ClientVfxCodec#SYNC_OP_POSED_SPACE_RENDER_POSE}. */
    private static int syncPosedSpaceRenderPose(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < outCap) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (mc == null || !mc.isSameThread() || mc.level == null) {
            return 1;
        }
        return Mc264PosedSpaceRegistry.applyClientRenderPoseUnchecked(in, inLen, out, outCap);
    }

    /** Head-veto hook on {@code ClientLevel.destroyBlockProgress(int, BlockPos, int)} for {@link Mc264BreakingRedirect}. */
    public static boolean onDestroyBlockProgress(ClientLevel level, int breakerId, BlockPos pos, int stage) {
        return Mc264BreakingRedirect.onDestroyBlockProgress(level, breakerId, pos, stage);
    }

    private static int syncSpawnClientParticle(
        Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != ClientVfxCodec.SPAWN_CLIENT_PARTICLE_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        if (mc == null || !mc.isSameThread() || mc.level == null
            || spawnedThisTick >= ClientVfxCodec.CLIENT_PARTICLE_MAX_PER_TICK) {
            out[0] = 0;
            return 1;
        }
        long partHash = PlayerOpsCodec.le64(in, 0);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 8));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        double xd = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 32));
        double yd = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 40));
        double zd = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 48));
        long extra = PlayerOpsCodec.le64(in, 56);
        int flags = PlayerOpsCodec.le32(in, 64);
        int modSlot = PlayerOpsCodec.le32(in, 68);
        if (modSlot < 0 || modSlot >= MAX_MOD_SLOTS || !ClientVfxCodec.isValidClientParticleFlags(flags)
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Double.isFinite(xd) || !Double.isFinite(yd) || !Double.isFinite(zd)) {
            out[0] = 0;
            return 1;
        }
        ParticleOptions opts = resolveParticleOptions(ad, partHash, extra, flags);
        if (opts == null) {
            out[0] = 0;
            return 1;
        }
        boolean overrideLimiter = (flags & ClientVfxCodec.PARTICLE_FLAG_OVERRIDE_LIMITER) != 0;
        boolean alwaysShow = (flags & ClientVfxCodec.PARTICLE_FLAG_ALWAYS_SHOW) != 0;
        boolean windCoupled = (flags & ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED) != 0;
        boolean prev = spawningFromMod;
        spawningFromMod = true;
        if (windCoupled) {
            Mc264WeatherControl.beginWindSpawn(modSlot, ClientVfxCodec.decodeWindScale(extra, flags));
        }
        try {
            mc.level.addParticle(opts, overrideLimiter, alwaysShow, x, y, z, xd, yd, zd);
            spawnedThisTick++;
        } finally {
            if (windCoupled) {
                Mc264WeatherControl.endWindSpawn();
            }
            spawningFromMod = prev;
        }
        out[0] = 1;
        return 1;
    }

    @SuppressWarnings("unchecked")
    private static ParticleOptions resolveParticleOptions(Mc264Adapter ad, long partHash, long extra, int flags) {
        boolean wantItem = (flags & ClientVfxCodec.PARTICLE_FLAG_ITEM) != 0;
        boolean wantBlock = (flags & ClientVfxCodec.PARTICLE_FLAG_BLOCK) != 0;
        ParticleType<?> type = partHash != 0L ? resolveTypeByHash(ad, partHash) : null;
        if (wantItem) {
            if (partHash != 0L && type != ParticleTypes.ITEM) {
                return null;
            }
            Item item = ad.resolveItemByHash(extra);
            if (item == null || item == Items.AIR) {
                return null;
            }
            return new ItemParticleOption(ParticleTypes.ITEM, item);
        }
        if (wantBlock) {
            ParticleType<BlockParticleOption> bt;
            if (partHash == 0L) {
                bt = ParticleTypes.BLOCK;
            } else if (type == ParticleTypes.BLOCK
                || type == ParticleTypes.BLOCK_MARKER
                || type == ParticleTypes.FALLING_DUST
                || type == ParticleTypes.DUST_PILLAR
                || type == ParticleTypes.BLOCK_CRUMBLE
                || type instanceof Mc264BiomeClimate.MarrowBlockParticleType) {
                bt = (ParticleType<BlockParticleOption>) type;
            } else {
                return null;
            }
            BlockState bs = ad.resolveBlockState((int) extra, "spawn_client_particle_block");
            if (bs == null || bs.isAir()) {
                return null;
            }
            return new BlockParticleOption(bt, bs);
        }
        return resolveTypedParticleOptions(type, extra, flags);
    }

    /**
     * Resolves non-item, non-block client particle options. For {@code minecraft:dust}, the high
     * 32 bits of {@code extra} hold an optional raw {@code f32} scale only when
     * {@link ClientVfxCodec#PARTICLE_FLAG_WIND_COUPLED} is clear (otherwise {@code extra} carries
     * the wind scale and dust stays at {@code 1.0f}).
     */
    static ParticleOptions resolveTypedParticleOptions(ParticleType<?> type, long extra, int flags) {
        if (type == null) {
            return null;
        }
        boolean wantTint = (flags & ClientVfxCodec.PARTICLE_FLAG_TINT) != 0;
        boolean windCoupled = (flags & ClientVfxCodec.PARTICLE_FLAG_WIND_COUPLED) != 0;
        int dustScaleBits = windCoupled ? 0 : (int) (extra >>> 32);
        if (wantTint) {
            int rgba = (int) extra;
            int argb = ClientVfxCodec.rgbaToArgb(rgba);
            if (type instanceof Mc264BiomeClimate.MarrowColorParticleType ctype) {
                return ColorParticleOption.create(ctype, argb);
            }
            if (type == ParticleTypes.TINTED_LEAVES) {
                return ColorParticleOption.create(ParticleTypes.TINTED_LEAVES, argb);
            }
            if (type == ParticleTypes.ENTITY_EFFECT) {
                return ColorParticleOption.create(ParticleTypes.ENTITY_EFFECT, argb);
            }
            if (type == ParticleTypes.FLASH) {
                return ColorParticleOption.create(ParticleTypes.FLASH, argb);
            }
            if (type == ParticleTypes.DUST) {
                return Mc264Adapter.toParticleOptions(type, rgba, dustScaleBits);
            }
            return null;
        }
        if (type instanceof SimpleParticleType simple) {
            return simple;
        }
        return Mc264Adapter.toParticleOptions(type, (int) extra, dustScaleBits);
    }

    private static int syncSetParticleFilter(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 20 || out == null || outCap < 1) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int mode = in[4] & 0xFF;
        int scope = in[5] & 0xFF;
        int count = PlayerOpsCodec.le16(in, 6);
        int pad = PlayerOpsCodec.le32(in, 8);
        long srcType = PlayerOpsCodec.le64(in, 12);
        if (pad != 0 || count > ClientVfxCodec.FILTER_MAX_HASHES || 20 + count * 8 != inLen) {
            out[0] = 0;
            return 1;
        }
        long[] hashes = new long[count];
        for (int i = 0; i < count; i++) {
            hashes[i] = PlayerOpsCodec.le64(in, 20 + i * 8);
        }
        out[0] = (byte) (setFilter(slot, mode, scope, srcType, hashes) ? 1 : 0);
        return 1;
    }

    private static int syncPollIntercepted(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 8 || out == null || outCap < 4) {
            return -1;
        }
        int slot = PlayerOpsCodec.le32(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 4);
        return pollIntercepted(slot, maxCount, out, outCap);
    }

    private static int syncBlockTintAt(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 24 || out == null || outCap < 5) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int stateId = PlayerOpsCodec.le32(in, 4);
        int x = PlayerOpsCodec.le32(in, 8);
        int y = PlayerOpsCodec.le32(in, 12);
        int z = PlayerOpsCodec.le32(in, 16);
        int tintIdx = in[20] & 0xFF;
        if (in[21] != 0 || in[22] != 0 || in[23] != 0
            || mc == null || !mc.isSameThread() || mc.level == null
            || Mc264Adapter.dimensionId(mc.level) != dim
            || !Mc264BiomeClimate.isChunkLoaded(mc.level, x >> 4, z >> 4)
            || stateId <= 0) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        BlockState state = Block.stateById(stateId);
        if (state == null || state.isAir()) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        BlockColors colors = mc.getBlockColors();
        BlockTintSource src = colors != null ? colors.getTintSource(state, tintIdx) : null;
        if (src == null) {
            out[0] = 0;
            PlayerOpsCodec.putLe32(out, 1, 0);
            return 5;
        }
        int color = src.colorInWorld(state, mc.level, new BlockPos(x, y, z));
        out[0] = 1;
        PlayerOpsCodec.putLe32(out, 1, color);
        return 5;
    }

    private static int syncReadDamageEvents(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readDamageEvents(afterSeq, maxCount, out, outCap);
    }

    private static int syncReadDamageSourcePos(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.CLIENT_DMG_SOURCE_POS_REQ_BYTES
            || in.length < ClientVfxCodec.CLIENT_DMG_SOURCE_POS_REQ_BYTES) {
            return -1;
        }
        return Mc264BiomeClimate.readDamageSourcePos(PlayerOpsCodec.le64(in, 0), out, outCap);
    }

    private static int syncReadBlockEvents(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readBlockEvents(afterSeq, maxCount, out, outCap);
    }

    private static int syncReadEntityEvents(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readEntityEvents(afterSeq, maxCount, out, outCap);
    }

    private static int syncReadSoundEvents(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readSoundEvents(afterSeq, maxCount, out, outCap);
    }

    private static int syncReadExplosions(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 12 || out == null || outCap < 4) {
            return -1;
        }
        long afterSeq = PlayerOpsCodec.le64(in, 0);
        int maxCount = PlayerOpsCodec.le32(in, 8);
        return Mc264BiomeClimate.readExplosions(afterSeq, maxCount, out, outCap);
    }

    static long hashOfParticleType(ParticleType<?> type) {
        Long cached = HASH_BY_TYPE.get(type);
        if (cached != null) {
            return cached.longValue();
        }
        Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(type);
        if (key == null) {
            return 0L;
        }
        long h = Xxh64.hash(key.toString());
        HASH_BY_TYPE.put(type, Long.valueOf(h));
        return h;
    }

    private static ParticleType<?> resolveTypeByHash(Mc264Adapter ad, long hash) {
        int size = BuiltInRegistries.PARTICLE_TYPE.size();
        long epoch = ad.runtime().packEpoch();
        Map<Long, ParticleType<?>> map = typeByHash;
        if (map == null || cachedRegistrySize != size || cachedPackEpoch != epoch) {
            HashMap<Long, ParticleType<?>> built = new HashMap<>(Math.max(64, size * 2));
            for (ParticleType<?> pt : BuiltInRegistries.PARTICLE_TYPE) {
                Identifier key = BuiltInRegistries.PARTICLE_TYPE.getKey(pt);
                if (key != null) {
                    built.putIfAbsent(Long.valueOf(Xxh64.hash(key.toString())), pt);
                }
            }
            typeByHash = built;
            cachedRegistrySize = size;
            cachedPackEpoch = epoch;
            map = built;
        }
        return map.get(Long.valueOf(hash));
    }

    /** Atomically reserves one client-side firework burst slot for the current client tick ({@code 64}/tick). */
    static boolean tryAcquireFireworkBurstSlot() {
        while (true) {
            int cur = FIREWORK_BURSTS_THIS_TICK.get();
            if (cur >= CombatEntityCodec.FIREWORK_BURST_MAX_PER_TICK) {
                return false;
            }
            if (FIREWORK_BURSTS_THIS_TICK.compareAndSet(cur, cur + 1)) {
                return true;
            }
        }
    }

    /** Schedules a strictly decoded remote {@code MBS1_FIREWORK_BURST} frame on the client thread. */
    static void scheduleFireworkBurstFrame(CombatEntityCodec.FireworkBurstFrame frame) {
        if (frame == null || !tryAcquireFireworkBurstSlot()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        if (mc.isSameThread()) {
            List<FireworkExplosion> exps = Mc264IndustryOps.toFireworkExplosions(frame.stars());
            playFireworkBurstOnLevel(mc.level, frame.dim(), frame.x(), frame.y(), frame.z(), exps);
        } else {
            mc.execute(() -> {
                List<FireworkExplosion> exps = Mc264IndustryOps.toFireworkExplosions(frame.stars());
                playFireworkBurstOnLevel(mc.level, frame.dim(), frame.x(), frame.y(), frame.z(), exps);
            });
        }
    }

    /** Schedules a singleplayer-owner {@code WorldWrite.firework_burst} on the client thread. */
    static void scheduleFireworkBurst(
        int dim, double x, double y, double z, List<FireworkExplosion> explosions
    ) {
        if (explosions == null || explosions.isEmpty() || !tryAcquireFireworkBurstSlot()) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return;
        }
        if (mc.isSameThread()) {
            playFireworkBurstOnLevel(mc.level, dim, x, y, z, explosions);
        } else {
            mc.execute(() -> playFireworkBurstOnLevel(mc.level, dim, x, y, z, explosions));
        }
    }

    /**
     * Plays a firework burst on {@code level} via {@link ClientLevel#createFireworks} (with
     * {@code playSound = true} and zero velocity) when {@code level}'s dimension matches {@code dim}.
     * Spawns zero entities and deals zero damage.
     */
    static boolean playFireworkBurstOnLevel(
        ClientLevel level, int dim, double x, double y, double z, List<FireworkExplosion> explosions
    ) {
        if (level == null
            || explosions == null
            || explosions.isEmpty()
            || explosions.size() > CombatEntityCodec.FIREWORK_BURST_MAX_EXPLOSIONS
            || !CombatEntityCodec.isValidFireworkBurstPos(x, y, z)
            || Mc264Adapter.dimensionId(level) != dim) {
            return false;
        }
        level.createFireworks(x, y, z, 0.0d, 0.0d, 0.0d, explosions, true);
        return true;
    }
}
