package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import java.lang.ref.WeakReference;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Client-only Minecraft {@code 26.4.1} hooks for {@code MultiPlayerGameMode}:
 * Creative instant-break prediction deferral for {@code HOOK_BLOCK_ATTACK} blocks
 * and active mining-progress mirroring ({@code WorldRead.break_progress}).
 */
public final class Mc264BlockOpsClient {
    private static boolean lastActive;
    private static int lastX;
    private static int lastY;
    private static int lastZ;
    private static int lastProgressBits;
    // Weakly tracked so old ClientLevel / EntityHitResult graphs are never pinned across swaps.
    private static WeakReference<ClientLevel> trackedPickLevel;
    private static WeakReference<HitResult> lastObservedHitResult;
    private static WeakReference<HitResult> staleHitResult;

    private Mc264BlockOpsClient() {}

    /**
     * Marks the current {@code Minecraft.hitResult} as stale across a {@code ClientLevel} change or
     * disconnect. Vanilla {@code Minecraft.setLevel} / {@code updateLevelInEngines} does not clear
     * {@code Minecraft.hitResult}, so suppressing that carried-over instance prevents reporting a
     * previous world's hit before {@code Minecraft.pick} runs on the new level.
     */
    static void onClientLevelChanged(Minecraft mc, ClientLevel newLevel) {
        invalidatePickHitResult(newLevel, mc != null ? mc.hitResult : null);
    }

    static void invalidatePickHitResult(ClientLevel newLevel, HitResult currentHit) {
        HitResult prevObserved = lastObservedHitResult != null ? lastObservedHitResult.get() : null;
        HitResult prevStale = staleHitResult != null ? staleHitResult.get() : null;
        HitResult toSuppress = currentHit != null ? currentHit : (prevObserved != null ? prevObserved : prevStale);
        staleHitResult = toSuppress != null ? new WeakReference<>(toSuppress) : null;
        lastObservedHitResult = null;
        trackedPickLevel = newLevel != null ? new WeakReference<>(newLevel) : null;
    }

    static void resetPickState() {
        trackedPickLevel = null;
        lastObservedHitResult = null;
        staleHitResult = null;
    }

    static HitResult filterHitResultForLevel(ClientLevel level, HitResult hr) {
        if (level == null) {
            invalidatePickHitResult(null, hr);
            return null;
        }
        ClientLevel prevLevel = trackedPickLevel != null ? trackedPickLevel.get() : null;
        if (prevLevel != level) {
            if (trackedPickLevel != null) {
                HitResult prevHit = lastObservedHitResult != null ? lastObservedHitResult.get() : null;
                if (prevHit != null && hr == prevHit) {
                    staleHitResult = new WeakReference<>(prevHit);
                }
            }
            trackedPickLevel = new WeakReference<>(level);
            lastObservedHitResult = null;
        }
        if (hr == null) {
            staleHitResult = null;
            lastObservedHitResult = null;
            return null;
        }
        HitResult stale = staleHitResult != null ? staleHitResult.get() : null;
        if (stale != null && hr == stale) {
            return null;
        }
        staleHitResult = null;
        if (hr instanceof EntityHitResult ehr) {
            Entity hitEnt = ehr.getEntity();
            if (hitEnt != null && hitEnt.level() != level) {
                return null;
            }
        }
        lastObservedHitResult = new WeakReference<>(hr);
        return hr;
    }

    static void installLookup() {
        resetPickState();
        Mc264PosedSpaceRegistry.setClientSceneVoxelLookup(Mc264BlockScene::createPosedVoxelQuery);
        Mc264BlockOps.setClientLookup(new Mc264BlockOps.ClientLookup() {
            @Override
            public Level levelForDim(int dim) {
                Minecraft mc = Minecraft.getInstance();
                ClientLevel lvl = mc != null ? mc.level : null;
                if (lvl == null || Mc264Adapter.dimensionId(lvl) != dim) {
                    return null;
                }
                return lvl;
            }

            @Override
            public Player localPlayer() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null ? mc.player : null;
            }

            @Override
            public boolean isClientThread() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null && mc.isSameThread();
            }

            @Override
            public GameType localPlayerGameMode() {
                Minecraft mc = Minecraft.getInstance();
                MultiPlayerGameMode gm = mc != null ? mc.gameMode : null;
                return gm != null ? gm.getPlayerMode() : null;
            }

            @Override
            public Level clientLevel() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null ? mc.level : null;
            }

            @Override
            public Entity cameraEntity() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null ? mc.getCameraEntity() : null;
            }

            @Override
            public HitResult clientHitResult() {
                Minecraft mc = Minecraft.getInstance();
                return mc != null ? filterHitResultForLevel(mc.level, mc.hitResult) : null;
            }

            @Override
            public RegistryAccess connectionRegistryAccess() {
                Minecraft mc = Minecraft.getInstance();
                if (mc == null || !mc.isSameThread() || mc.level == null) {
                    return null;
                }
                ClientPacketListener conn = mc.getConnection();
                return conn != null ? conn.registryAccess() : null;
            }

            @Override
            public float clientPartialTick() {
                Minecraft mc = Minecraft.getInstance();
                DeltaTracker dt = mc != null ? mc.getDeltaTracker() : null;
                return dt != null ? dt.getGameTimeDeltaPartialTick(true) : Float.NaN;
            }

            @Override
            public void scheduleLightCheck(int dim, long posLong, boolean afterQueuedLight) {
                Minecraft mc = Minecraft.getInstance();
                if (mc == null) return;
                if (afterQueuedLight) {
                    // Defer past handleLevelChunkWithLight's applyLightData so checkBlock runs after queueSectionData.
                    mc.execute(() -> {
                        ClientLevel lvl = mc.level;
                        if (lvl != null && Mc264Adapter.dimensionId(lvl) == dim) {
                            lvl.queueLightUpdate(() -> Mc264BlockExtras.checkLevelLightAt(lvl, posLong));
                        }
                    });
                } else if (mc.isSameThread()) {
                    runClientLightCheck(mc, dim, posLong);
                } else {
                    mc.execute(() -> runClientLightCheck(mc, dim, posLong));
                }
            }
        });
    }

    private static void runClientLightCheck(Minecraft mc, int dim, long posLong) {
        ClientLevel lvl = mc.level;
        if (lvl == null || Mc264Adapter.dimensionId(lvl) != dim) return;
        Mc264BlockExtras.checkLevelLightAt(lvl, posLong);
    }

    /** Filters {@code Abilities.instabuild} in {@code MultiPlayerGameMode.{startDestroyBlock,continueDestroyBlock}}. */
    public static boolean filterCreativeInstabuild(boolean original, Minecraft mc, BlockPos pos, net.minecraft.core.Direction dir) {
        if (!original || mc == null || mc.level == null || pos == null || dir == null) return original;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return true;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasCreativeMiningOverrides()) return true;
        BlockState state = mc.level.getBlockState(pos);
        int mode = Mc264CraftBlockOps.creativeBreakMode(rt, state, dir);
        if (mode != HostCoreRuntime.CREATIVE_BREAK) {
            Mc264CraftBlockOps.setActiveMineFace(pos, dir);
            return false;
        }
        return true;
    }

    /**
     * Head-veto hook on {@code MultiPlayerGameMode.destroyBlock(BlockPos)}.
     * When a Creative player left-clicks a {@code MarrowBlockRef} while {@link HostAbi#HOOK_BLOCK_ATTACK}
     * is active (or a block declares {@code BLK_ATTACK_INTERACT}), skips local client-side break
     * prediction so the block never flicker-breaks; {@code startDestroyBlock} still transmits
     * {@code START_DESTROY_BLOCK} to the server, which either cancels or confirms the break.
     */
    public static boolean shouldDeferClientDestroyBlock(Minecraft mc, BlockPos pos) {
        if (mc == null || pos == null) {
            return false;
        }
        LocalPlayer player = mc.player;
        ClientLevel level = mc.level;
        if (player == null || level == null) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        BlockState state = level.getBlockState(pos);
        Block block = state.getBlock();
        boolean creative = player.getAbilities().instabuild;
        if (ad.runtime().hasActiveExtHooks() && !state.isAir()) {
            net.minecraft.resources.Identifier bid = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(block);
            long bHash = bid != null ? com.marrow.hostcore.Xxh64.hash(bid.toString()) : 0L;
            net.minecraft.world.item.ItemStack held = player.getMainHandItem();
            long iHash = 0L;
            if (held != null && !held.isEmpty()) {
                net.minecraft.resources.Identifier iid = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(held.getItem());
                if (iid != null) iHash = com.marrow.hostcore.Xxh64.hash(iid.toString());
            }
            int fl = (player.isShiftKeyDown() ? com.marrow.hostcore.HostCoreRuntime.CLIENT_BLOCK_BREAK_FLAG_SNEAKING : 0)
                | (creative ? com.marrow.hostcore.HostCoreRuntime.CLIENT_BLOCK_BREAK_FLAG_CREATIVE : 0);
            int rc = ad.runtime().dispatchClientBlockBreak(
                Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
                Block.getId(state), bHash, iHash, fl
            );
            if ((rc & HostAbi.OUT_CANCEL_EVENT) != 0) {
                return true;
            }
        }
        boolean defer = creative
            && (block instanceof MarrowBlockBases.MarrowBlockRef)
            && (ad.isAttackInteractBlock(block)
                || (ad.runtime().activeHooksMask() & HostAbi.HOOK_BLOCK_ATTACK) != 0L);
        if (!defer && !state.isAir() && !player.isSpectator() && ad.runtime().isWorldReadActive()) {
            int bfl = (creative ? com.marrow.hostcore.ClientVfxCodec.CLIENT_BLK_FLAG_CREATIVE : 0)
                | (player.isShiftKeyDown() ? com.marrow.hostcore.ClientVfxCodec.CLIENT_BLK_FLAG_SNEAKING : 0);
            Mc264BiomeClimate.pushBlockEvent(
                Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
                Block.getId(state), com.marrow.hostcore.ClientVfxCodec.CLIENT_BLK_EV_DESTROY_LOCAL, 255, bfl
            );
        }
        return defer;
    }

    /**
     * Records {@code CLIENT_BLK_EV_PLACE_LOCAL} after the local player's {@code BlockItem.place}
     * prediction ran {@code Block.setPlacedBy}. Reads the state back from the {@code ClientLevel},
     * so slab merges, waterlogging, and item block-state components are included.
     */
    static void onClientBlockPlaced(Level level, BlockPos pos, LivingEntity placer) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || pos == null || !(placer instanceof LocalPlayer player)
            || player != mc.player || level != mc.level) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !ad.runtime().isWorldReadActive()) {
            return;
        }
        BlockState state = level.getBlockState(pos);
        if (state.isAir()) {
            return;
        }
        int flags = (player.getAbilities().instabuild ? ClientVfxCodec.CLIENT_BLK_FLAG_CREATIVE : 0)
            | (player.isShiftKeyDown() ? ClientVfxCodec.CLIENT_BLK_FLAG_SNEAKING : 0);
        Mc264BiomeClimate.pushBlockEvent(
            Mc264Adapter.dimensionId(level), pos.getX(), pos.getY(), pos.getZ(),
            Block.getId(state), ClientVfxCodec.CLIENT_BLK_EV_PLACE_LOCAL, 255, flags
        );
    }

    /**
     * Tail hook on {@code MultiPlayerGameMode.{tick,startDestroyBlock,continueDestroyBlock,stopDestroyBlock}}.
     * Publishes {@code MWM1_OP_BREAK_PROGRESS_SET} only when the tuple changes.
     */
    public static void onClientDestroyProgress(boolean isDestroying, BlockPos pos, float progress) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        boolean active = isDestroying && pos != null && Float.isFinite(progress) && progress > 0.0f;
        int x = active ? pos.getX() : 0;
        int y = active ? pos.getY() : 0;
        int z = active ? pos.getZ() : 0;
        float clamped = active ? Math.clamp(progress, 0.0f, 1.0f) : 0.0f;
        int bits = active ? Float.floatToRawIntBits(clamped) : 0;
        if (active == lastActive && x == lastX && y == lastY && z == lastZ && bits == lastProgressBits) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt.publishBreakProgress(active, x, y, z, clamped)) {
            lastActive = active;
            lastX = x;
            lastY = y;
            lastZ = z;
            lastProgressBits = bits;
        }
    }

    static void resetBreakProgress(HostCoreRuntime rt) {
        if (lastActive && rt != null && !rt.isShutdown()) {
            rt.clearBreakProgressMirror();
        }
        lastActive = false;
        lastX = 0;
        lastY = 0;
        lastZ = 0;
        lastProgressBits = 0;
    }
}