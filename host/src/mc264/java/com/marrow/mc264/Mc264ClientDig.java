package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.PlayerOpsCodec;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.level.block.state.BlockState;

/** One deferred mining step per client tick. Vanilla owns progress, tool changes and prediction. */
public final class Mc264ClientDig {
    private Mc264ClientDig() {}

    record Step(int slot, int x, int y, int z, int face, int action) {
        boolean sameTarget(Step other) {
            return other != null && slot == other.slot && x == other.x && y == other.y && z == other.z;
        }

        boolean owns(MultiPlayerGameMode mode) {
            if (!(mode instanceof ClientDigAccess access) || !mode.isDestroying()) return false;
            BlockPos pos = access.marrow$getDestroyBlockPos();
            return pos != null && x == pos.getX() && y == pos.getY() && z == pos.getZ();
        }
    }

    // A scheduled drain and the post-dispatch drain race for the same object, never its successor.
    private static volatile Step pending;
    private static volatile Step owner;
    private static volatile boolean usedThisTick;

    static synchronized void reset() {
        pending = null;
        owner = null;
        usedThisTick = false;
    }

    static synchronized void clearSlot(int slot) {
        if (pending != null && pending.slot == slot) pending = null;
        if (owner != null && owner.slot == slot) owner = null;
    }

    static synchronized void beginTick(boolean hasLevel) {
        if (!hasLevel) reset();
        usedThisTick = pending != null;
    }

    static synchronized boolean enqueue(Step step) {
        if (usedThisTick || pending != null) return false;
        if (step.action == ClientMediaCodec.DIG_START ? owner != null : !step.sameTarget(owner)) return false;
        usedThisTick = true;
        pending = step;
        return true;
    }

    static synchronized boolean finish(Step step, boolean keep) {
        if (pending != step) return false;
        pending = null;
        owner = keep ? step : null;
        return true;
    }

    /** Only the automatic release in Minecraft.continueAttack is deferred, not the player's clicks. */
    public static void onAttackRelease(MultiPlayerGameMode mode) {
        Step active = owner;
        if (active == null || !active.owns(mode)) mode.stopDestroyBlock();
    }

    static void endTick(Mc264Adapter ad, Minecraft mc) {
        Step step = pending;
        if (step != null) drain(ad, mc, step);
        Step active = owner;
        if (active != null && !usedThisTick) {
            owner = null;
            stopIfOwned(mc, active);
        }
    }

    private static void stopIfOwned(Minecraft mc, Step step) {
        if (mc.options != null && !mc.options.keyAttack.isDown() && mc.player != null && mc.level != null
            && step.owns(mc.gameMode)) {
            mc.gameMode.stopDestroyBlock();
        }
    }

    static boolean canDigBlockState(int action, boolean connected, boolean clientLoaded, boolean attackHeld,
            boolean useHeld, boolean usingItem, boolean air, boolean blockRestricted, boolean itemCanDestroy,
            boolean piercingWeapon, boolean attackCharging) {
        if (!connected || !clientLoaded || attackHeld || useHeld || usingItem) return false;
        return switch (action) {
            case ClientMediaCodec.DIG_START ->
                !air && !blockRestricted && itemCanDestroy && !piercingWeapon && !attackCharging;
            case ClientMediaCodec.DIG_CONTINUE -> !air && !blockRestricted && itemCanDestroy && !piercingWeapon;
            case ClientMediaCodec.DIG_ABORT -> true;
            default -> false;
        };
    }

    private static boolean isDigBlockAllowedNow(Mc264Adapter ad, Minecraft mc, Step step) {
        if (mc == null || mc.options == null || !(mc.gameMode instanceof ClientDigAccess)
            || Mc264DetachedCamera.shouldBlockAttack()) return false;
        boolean start = step.action == ClientMediaCodec.DIG_START;
        if (!Mc264ClientVoices.isUseBlockAllowedNow(ad, mc, step.x, step.y, step.z, step.face, 0, !start)) return false;
        if (start ? owner != null : !step.sameTarget(owner)) return false;
        if (mc.gameMode.isDestroying() && !step.owns(mc.gameMode)) return false;
        LocalPlayer player = mc.player;
        ClientPacketListener connection = mc.getConnection();
        BlockPos pos = new BlockPos(step.x, step.y, step.z);
        BlockState block = mc.level.getBlockState(pos);
        ItemStack stack = player.getMainHandItem();
        return canDigBlockState(step.action, connection.getConnection().isConnected(), connection.hasClientLoaded(),
            mc.options.keyAttack.isDown(), mc.options.keyUse.isDown(), player.isUsingItem(), block.isAir(),
            player.blockActionRestricted(mc.level, pos, mc.gameMode.getPlayerMode()),
            stack.canDestroyBlock(block, mc.level, pos, player), stack.has(DataComponents.PIERCING_WEAPON),
            player.cannotAttackWithItem(stack, 0));
    }

    static int sync(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientMediaCodec.DIG_BLOCK_REQ_BYTES || in.length < inLen
            || out == null || outCap < 1 || out.length < 1) return -1;
        int slot = PlayerOpsCodec.le32(in, 0);
        int face = in[16] & 0xFF;
        int action = in[17] & 0xFF;
        if (slot < 0 || slot >= ClientMediaCodec.MAX_MOD_SLOTS || face > ClientMediaCodec.DIG_BLOCK_MAX_FACE
            || action > ClientMediaCodec.DIG_ABORT) return -1;
        out[0] = 0;
        if (usedThisTick) return 1;
        Step step = new Step(slot, PlayerOpsCodec.le32(in, 4), PlayerOpsCodec.le32(in, 8),
            PlayerOpsCodec.le32(in, 12), face, action);
        if (isDigBlockAllowedNow(ad, mc, step) && enqueue(step)) {
            mc.schedule(() -> drain(ad, mc, step));
            out[0] = 1;
        }
        return 1;
    }

    private static void drain(Mc264Adapter ad, Minecraft mc, Step step) {
        if (pending != step || ad == null || mc == null) return;
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || rt.isDedicatedServer()) return;
        if (rt.isShutdown()) {
            finish(step, false);
            return;
        }
        if (!mc.isSameThread() || rt.isInNativeDispatch() || rt.isInHostCall()) return;
        boolean keep = false;
        try {
            if (!isDigBlockAllowedNow(ad, mc, step)) {
                if (step.sameTarget(owner)) stopIfOwned(mc, step);
                return;
            }
            keep = execute(mc.gameMode, mc.player, step);
        } finally {
            finish(step, keep);
        }
    }

    /** Returns whether this slot still owns a held attack. A cooldown tick is not a fresh press. */
    private static boolean execute(MultiPlayerGameMode mode, LocalPlayer player, Step step) {
        if (step.action == ClientMediaCodec.DIG_ABORT) {
            mode.stopDestroyBlock();
            return false;
        }
        ClientDigAccess access = (ClientDigAccess) mode;
        boolean cooling = access.marrow$getDestroyDelay() > 0;
        BlockPos pos = new BlockPos(step.x, step.y, step.z);
        Direction face = Direction.from3DDataValue(step.face);
        SwingAnimation animation = player.getMainHandItem().getAttackAnimation();
        boolean swing;
        if (cooling || mode.isDestroying()) {
            swing = mode.continueDestroyBlock(pos, face);
        } else {
            access.marrow$ensureHasSentCarriedItem();
            swing = mode.startDestroyBlock(pos, face);
        }
        if (swing) player.swing(InteractionHand.MAIN_HAND, animation, false);
        return cooling || mode.isDestroying();
    }
}
