package com.marrow.mc264;

import com.marrow.hostcore.Mc264JoinAccelHooks;
import java.util.List;
import java.util.concurrent.locks.LockSupport;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.LevelLoadTracker;
import net.minecraft.network.Connection;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.network.ServerConfigurationPacketListenerImpl;
import net.minecraft.util.Util;

/**
 * Shortens the waits between opening a singleplayer world and its first view.
 *
 * <p>An integrated server without players only ticks its connections, so starting that tick early answers the joining
 * client sooner without advancing the world. On the client, sections built behind the loading screen skip their fade,
 * and a new world closes the screen under the same rule as an existing one.
 */
public final class JoinAccel {
    /** Vanilla's park while it blocks on a task inside a tick, where the next tick must not move. */
    private static final long BLOCKED_PARK_NANOS = 100_000L;
    private static final long PACKET_POLL_NANOS = 1_000_000L;
    /** Spawn preparation is polled by the connection tick, not announced by a packet. */
    private static final long SPAWN_POLL_NANOS = 5_000_000L;
    /** Longer than the longest section fade the video settings offer. */
    private static final long FADED_IN_MS = 60_000L;

    private JoinAccel() {}

    public static void parkServer(Object blocker, long nanos, MinecraftServer server) {
        if (nanos <= BLOCKED_PARK_NANOS || !NetSyncAccelState.isJoinHandshakeEnabled()
            || server.getStatus() == null || server.getPlayerCount() != 0) {
            LockSupport.parkNanos(blocker, nanos);
        } else if (isJoinWaiting(server, nanos)) {
            ((Mc264JoinAccelHooks.ServerBridge) server).marrow$setNextTickTimeNanos(Util.getNanos());
        } else {
            LockSupport.parkNanos(blocker, Math.min(nanos, PACKET_POLL_NANOS));
        }
    }

    private static boolean isJoinWaiting(MinecraftServer server, long nanosToNextTick) {
        if (!server.isReady()
            || !((Mc264JoinAccelHooks.PacketProcessorBridge) server.packetProcessor()).marrow$queuedPackets().isEmpty()) {
            return true;
        }
        if (nanosToNextTick > server.tickRateManager().nanosecondsPerTick() - SPAWN_POLL_NANOS) {
            return false;
        }
        List<Connection> connections = server.getConnection().getConnections();
        synchronized (connections) {
            return connections.stream().anyMatch(c -> c.getPacketListener() instanceof ServerConfigurationPacketListenerImpl);
        }
    }

    public static long closeDelayClock() {
        return Util.getMillis()
            + (NetSyncAccelState.isJoinScreenEnabled() ? LevelLoadTracker.LEVEL_LOAD_CLOSE_DELAY_MS : 0L);
    }

    public static long sectionUploadTime() {
        boolean hidden = NetSyncAccelState.isJoinScreenEnabled()
            && Minecraft.getInstance().gui.screen() instanceof LevelLoadingScreen;
        return Util.getMillis() - (hidden ? FADED_IN_MS : 0L);
    }
}
