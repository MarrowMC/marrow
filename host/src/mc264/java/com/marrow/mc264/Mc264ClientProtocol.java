package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientCommonPacketListenerImpl;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.core.BlockPos;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientboundSetHeldSlotPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerActionPacket;
import net.minecraft.network.protocol.game.ServerboundSetCarriedItemPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemOnPacket;
import net.minecraft.network.protocol.game.ServerboundUseItemPacket;
import net.minecraft.world.InteractionHand;

/** Observes the active play listener on the client thread. Never queues or retains packets. */
public final class Mc264ClientProtocol {
    private Mc264ClientProtocol() {}

    private static final int USE_BLOCK = 1, USE_ITEM = 2, DIG_START = 3, DIG_STOP = 4, DIG_ABORT = 5;
    private static final int BLOCK_ACK = 6, SELECT_SLOT = 7, SET_SLOT = 8;
    private static final int NONE = 255;

    private static HostCoreRuntime subscriber(ClientCommonPacketListenerImpl listener) {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null || !(listener instanceof ClientPacketListener)) return null;
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_CLIENT_PROTOCOL)) return null;
        Minecraft mc = ad.clientInstance();
        return mc != null && mc.isSameThread() && mc.level != null && mc.getConnection() == listener ? rt : null;
    }

    /** Tail of ClientCommonPacketListenerImpl.send: handed to Connection, not proof of delivery. */
    public static void onSend(ClientCommonPacketListenerImpl listener, Packet<?> packet) {
        HostCoreRuntime rt = subscriber(listener);
        if (rt == null) return;
        if (packet instanceof ServerboundUseItemOnPacket use) {
            var hit = use.hitResult();
            BlockPos pos = hit.getBlockPos();
            rt.dispatchClientProtocol(USE_BLOCK, use.sequence(), pos.getX(), pos.getY(), pos.getZ(),
                hit.getDirection().get3DDataValue(), use.hand() == InteractionHand.MAIN_HAND ? 0 : 1, NONE);
        } else if (packet instanceof ServerboundUseItemPacket use) {
            rt.dispatchClientProtocol(USE_ITEM, use.sequence(), 0, 0, 0, NONE,
                use.hand() == InteractionHand.MAIN_HAND ? 0 : 1, NONE);
        } else if (packet instanceof ServerboundPlayerActionPacket action) {
            int kind = switch (action.getAction()) {
                case START_DESTROY_BLOCK -> DIG_START;
                case STOP_DESTROY_BLOCK -> DIG_STOP;
                case ABORT_DESTROY_BLOCK -> DIG_ABORT;
                default -> 0;
            };
            if (kind == 0) return;
            BlockPos pos = action.getPos();
            rt.dispatchClientProtocol(kind, action.getSequence(), pos.getX(), pos.getY(), pos.getZ(),
                action.getDirection().get3DDataValue(), NONE, NONE);
        } else if (packet instanceof ServerboundSetCarriedItemPacket select) {
            slot(rt, SELECT_SLOT, select.getSlot());
        }
    }

    /** Tail of the vanilla held-slot handler. */
    public static void onSetHeldSlot(ClientPacketListener listener, ClientboundSetHeldSlotPacket packet) {
        HostCoreRuntime rt = subscriber(listener);
        if (rt != null) slot(rt, SET_SLOT, packet.slot());
    }

    private static void slot(HostCoreRuntime rt, int kind, int slot) {
        if (slot >= 0 && slot < 9) rt.dispatchClientProtocol(kind, 0, 0, 0, 0, NONE, NONE, slot);
    }

    static void onBlockAck(HostCoreRuntime rt, int sequence) {
        rt.dispatchClientProtocol(BLOCK_ACK, sequence, 0, 0, 0, NONE, NONE, NONE);
    }
}
