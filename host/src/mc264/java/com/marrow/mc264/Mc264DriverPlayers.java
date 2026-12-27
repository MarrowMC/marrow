package com.marrow.mc264;

import com.marrow.hostcore.HostCoreRuntime;
import io.netty.channel.ChannelFutureListener;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.PacketListener;
import net.minecraft.network.ProtocolInfo;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket;
import net.minecraft.network.protocol.common.ServerboundKeepAlivePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.server.players.NameAndId;
import net.minecraft.server.players.PlayerList;

/**
 * Server-side stand-in players for authenticated {@code mc-driver} / agent scenarios (#1954).
 *
 * <p>Driver-only: never exposed through a mod API, capability, or SDK opcode. References zero
 * client-only classes and zero {@code com.mojang.authlib} compile-time types (a tiny runtime
 * {@link ClassFile} factory instantiates a real {@link ServerPlayer} and
 * {@link CommonListenerCookie} with an offline {@code GameProfile}, mirroring
 * {@link Mc264FakePlayer}). Unlike {@link Mc264FakePlayer}, stand-in players are plain
 * {@link ServerPlayer} instances placed via {@link PlayerList#placeNewPlayer} so join/leave hooks,
 * {@code @a}, commands, menus, damage, death, riding, and playerdata saving run normally.
 */
final class Mc264DriverPlayers {

    /** Maximum number of concurrently active driver-spawned stand-in players. */
    static final int MAX_DRIVER_PLAYERS = 8;

    private static final int MAX_POLL_PER_TICK = 8;
    private static final SocketAddress LOOPBACK_ADDR =
        new InetSocketAddress(InetAddress.getLoopbackAddress(), 0);
    private static final String FACTORY_CLASS_NAME = "com.marrow.mc264.MarrowDriverPlayerFactory";

    private static final Object LOCK = new Object();
    /** Lowercase ASCII username -> tracked stand-in entry (mutated on server thread or reset). */
    private static final Map<String, Entry> TRACKED = new LinkedHashMap<>();
    /** Lock-free UUID set for fast {@link #isDriverPlayer(ServerPlayer)} checks. */
    private static final Set<UUID> TRACKED_UUIDS = ConcurrentHashMap.newKeySet();

    private static MethodHandle playerFactory;
    private static MethodHandle cookieFactory;

    private Mc264DriverPlayers() {}

    /** Outcome of one {@code player_join} or {@code player_leave} request. */
    record Outcome(boolean ok, int status, String name, String uuid, String error, String message) {
        static Outcome success(String name, String uuid) {
            return new Outcome(true, 200, name, uuid, "", "");
        }

        static Outcome failure(int status, String error, String message) {
            return new Outcome(false, status, "", "", error, message);
        }

        /** Encodes this outcome as a compact JSON object for {@code agent.driver_player_result}. */
        String toResultJson(long seq) {
            StringBuilder sb = new StringBuilder(128);
            sb.append("{\"seq\":").append(Long.toUnsignedString(seq));
            sb.append(",\"ok\":").append(ok);
            sb.append(",\"status\":").append(status);
            if (ok) {
                sb.append(",\"name\":");
                HostCoreRuntime.appendJsonString(sb, name);
                sb.append(",\"uuid\":");
                HostCoreRuntime.appendJsonString(sb, uuid);
            } else {
                sb.append(",\"error\":");
                HostCoreRuntime.appendJsonString(sb, error);
                sb.append(",\"message\":");
                HostCoreRuntime.appendJsonString(sb, message);
            }
            sb.append('}');
            return sb.toString();
        }
    }

    private static final class Entry {
        final String name;
        final UUID uuid;
        final DriverConnection conn;
        ServerPlayer player;

        Entry(String name, UUID uuid, ServerPlayer player, DriverConnection conn) {
            this.name = name;
            this.uuid = uuid;
            this.player = player;
            this.conn = conn;
        }
    }

    /**
     * Drop-all serverbound {@link Connection} that never touches Netty's {@code channel}.
     *
     * <p>Records outgoing keep-alive challenges and teleport IDs so the server-thread tick can
     * acknowledge them immediately, preventing the 15-second keep-alive timeout kick and clearing
     * {@code awaitingPositionFromClient} after {@code placeNewPlayer} or {@code /tp}.
     */
    static final class DriverConnection extends Connection {
        private volatile PacketListener listener;
        private volatile boolean disconnected;
        private volatile boolean hasPendingKeepAlive;
        private volatile long pendingKeepAliveId;
        private volatile boolean hasPendingTeleport;
        private volatile int pendingTeleportId;

        DriverConnection() {
            super(PacketFlow.SERVERBOUND);
        }

        private void observeOutbound(Packet<?> packet) {
            if (packet instanceof ClientboundKeepAlivePacket ka) {
                pendingKeepAliveId = ka.getId();
                hasPendingKeepAlive = true;
            } else if (packet instanceof ClientboundPlayerPositionPacket pp) {
                pendingTeleportId = pp.id();
                hasPendingTeleport = true;
            }
        }

        boolean hasPendingKeepAlive() {
            return hasPendingKeepAlive;
        }

        long consumePendingKeepAlive() {
            long id = pendingKeepAliveId;
            hasPendingKeepAlive = false;
            return id;
        }

        boolean hasPendingTeleport() {
            return hasPendingTeleport;
        }

        int consumePendingTeleport() {
            int id = pendingTeleportId;
            hasPendingTeleport = false;
            return id;
        }

        void markDisconnected() {
            disconnected = true;
        }

        @Override
        public void send(Packet<?> packet) {
            observeOutbound(packet);
        }

        @Override
        public void send(Packet<?> packet, ChannelFutureListener listener) {
            observeOutbound(packet);
        }

        @Override
        public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {
            observeOutbound(packet);
        }

        @Override
        public void flushChannel() {}

        @Override
        public void tick() {}

        @Override
        public <T extends PacketListener> void setupInboundProtocol(ProtocolInfo<T> protocol, T packetListener) {
            this.listener = packetListener;
        }

        @Override
        public void setupOutboundProtocol(ProtocolInfo<?> protocol) {}

        @Override
        public void setListenerForServerboundHandshake(PacketListener packetListener) {
            this.listener = packetListener;
        }

        @Override
        public PacketListener getPacketListener() {
            return listener;
        }

        @Override
        public void setReadOnly() {}

        @Override
        public boolean isConnected() {
            return !disconnected;
        }

        @Override
        public boolean isMemoryConnection() {
            return true;
        }

        @Override
        public SocketAddress getRemoteAddress() {
            return LOOPBACK_ADDR;
        }

        @Override
        public String getLoggableAddress(boolean logIps) {
            return "local";
        }

        @Override
        public void disconnect(Component reason) {
            disconnected = true;
        }

        @Override
        public void disconnect(DisconnectionDetails details) {
            disconnected = true;
        }

        @Override
        public void disconnectNonBlocking(DisconnectionDetails details) {
            disconnected = true;
        }

        @Override
        public void handleDisconnection() {}

        @Override
        public void handleDisconnectionOnShutdown() {}
    }

    /** Returns {@code true} when {@code name} is a valid Minecraft username ({@code 1..=16} ASCII {@code [A-Za-z0-9_]}). */
    static boolean isValidPlayerName(String name) {
        return HostCoreRuntime.isValidDriverPlayerName(name);
    }

    /** Computes the deterministic vanilla offline-mode UUID ({@code "OfflinePlayer:" + name}). */
    static UUID offlineUuid(String name) {
        return UUID.nameUUIDFromBytes(("OfflinePlayer:" + name).getBytes(StandardCharsets.UTF_8));
    }

    /** Returns {@code true} when {@code player} is currently tracked as a driver-spawned stand-in. */
    static boolean isDriverPlayer(ServerPlayer player) {
        return player != null && TRACKED_UUIDS.contains(player.getUUID());
    }

    /** Returns {@code true} when {@code uuid} is currently tracked as a driver-spawned stand-in. */
    static boolean isDriverPlayerUuid(UUID uuid) {
        return uuid != null && TRACKED_UUIDS.contains(uuid);
    }

    /** Returns the current number of tracked driver-spawned stand-in players. */
    static int trackedCount() {
        synchronized (LOCK) {
            return TRACKED.size();
        }
    }

    /**
     * Builds bytecode for {@code com.marrow.mc264.MarrowDriverPlayerFactory} with zero compile-time
     * dependency on {@code com.mojang.authlib}.
     */
    static byte[] buildFactoryClassBytes() {
        ClassDesc cdSelf = ClassDesc.of(FACTORY_CLASS_NAME);
        ClassDesc cdObj = ClassDesc.of("java.lang.Object");
        ClassDesc cdSp = ClassDesc.of("net.minecraft.server.level.ServerPlayer");
        ClassDesc cdGp = ClassDesc.of("com.mojang.authlib.GameProfile");
        ClassDesc cdCookie = ClassDesc.of("net.minecraft.server.network.CommonListenerCookie");
        int accPubStatic = ClassFile.ACC_PUBLIC | ClassFile.ACC_STATIC;
        return ClassFile.of().build(cdSelf, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withSuperclass(cdObj);

            // public static ServerPlayer createPlayer(MinecraftServer, ServerLevel, UUID, String, ClientInformation)
            cb.withMethodBody("createPlayer", MethodTypeDesc.ofDescriptor(
                "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/server/level/ServerLevel;"
                    + "Ljava/util/UUID;Ljava/lang/String;Lnet/minecraft/server/level/ClientInformation;)"
                    + "Lnet/minecraft/server/level/ServerPlayer;"),
                accPubStatic, code -> {
                    code.new_(cdSp);
                    code.dup();
                    code.aload(0);
                    code.aload(1);
                    code.new_(cdGp);
                    code.dup();
                    code.aload(2);
                    code.aload(3);
                    code.invokespecial(cdGp, "<init>",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/UUID;Ljava/lang/String;)V"));
                    code.aload(4);
                    code.invokespecial(cdSp, "<init>", MethodTypeDesc.ofDescriptor(
                        "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/server/level/ServerLevel;"
                            + "Lcom/mojang/authlib/GameProfile;Lnet/minecraft/server/level/ClientInformation;)V"));
                    code.areturn();
                });

            // public static CommonListenerCookie createCookie(UUID, String)
            cb.withMethodBody("createCookie", MethodTypeDesc.ofDescriptor(
                "(Ljava/util/UUID;Ljava/lang/String;)Lnet/minecraft/server/network/CommonListenerCookie;"),
                accPubStatic, code -> {
                    code.new_(cdGp);
                    code.dup();
                    code.aload(0);
                    code.aload(1);
                    code.invokespecial(cdGp, "<init>",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/UUID;Ljava/lang/String;)V"));
                    code.iconst_0();
                    code.invokestatic(cdCookie, "createInitial", MethodTypeDesc.ofDescriptor(
                        "(Lcom/mojang/authlib/GameProfile;Z)Lnet/minecraft/server/network/CommonListenerCookie;"));
                    code.areturn();
                });
        });
    }

    private static synchronized void ensureFactoryHandles() throws Throwable {
        if (playerFactory != null && cookieFactory != null) {
            return;
        }
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        Class<?> cls;
        try {
            cls = Class.forName(FACTORY_CLASS_NAME, false, Mc264DriverPlayers.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            cls = lookup.defineClass(buildFactoryClassBytes());
        }
        playerFactory = lookup.findStatic(cls, "createPlayer", MethodType.methodType(
            ServerPlayer.class, MinecraftServer.class, ServerLevel.class, UUID.class, String.class, ClientInformation.class));
        cookieFactory = lookup.findStatic(cls, "createCookie", MethodType.methodType(
            CommonListenerCookie.class, UUID.class, String.class));
    }

    /**
     * Pure validation check for {@code player_join} preconditions (name, cap, duplicate, owner).
     * Returns {@code null} when allowed, or a failure {@link Outcome}.
     */
    static Outcome validateJoin(
        String name,
        int currentTrackedCount,
        boolean alreadyTracked,
        boolean isSingleplayerOwner,
        boolean onlineCollision
    ) {
        if (!isValidPlayerName(name)) {
            return Outcome.failure(400, "invalid_name",
                "player name must be 1..16 ASCII characters matching [A-Za-z0-9_]");
        }
        if (alreadyTracked || isSingleplayerOwner || onlineCollision) {
            return Outcome.failure(409, "duplicate_player",
                "player '" + name + "' is already online or matches the local player");
        }
        if (currentTrackedCount >= MAX_DRIVER_PLAYERS) {
            return Outcome.failure(409, "max_driver_players",
                "driver stand-in player limit reached (" + MAX_DRIVER_PLAYERS + ")");
        }
        return null;
    }

    /**
     * Pure validation check for {@code player_leave} preconditions.
     * Returns {@code null} when allowed, or a failure {@link Outcome}.
     */
    static Outcome validateLeave(String name, boolean isTracked, boolean isOnlineRealPlayer) {
        if (!isValidPlayerName(name)) {
            return Outcome.failure(400, "invalid_name",
                "player name must be 1..16 ASCII characters matching [A-Za-z0-9_]");
        }
        if (!isTracked) {
            if (isOnlineRealPlayer) {
                return Outcome.failure(403, "not_driver_player",
                    "refusing to remove real player '" + name + "'");
            }
            return Outcome.failure(404, "player_not_found",
                "driver stand-in player '" + name + "' is not online");
        }
        return null;
    }

    /**
     * Places a new server-side stand-in {@link ServerPlayer} through
     * {@link PlayerList#placeNewPlayer}. Must run on the server thread.
     */
    static Outcome join(MinecraftServer srv, String name) {
        if (!isValidPlayerName(name)) {
            return validateJoin(name, 0, false, false, false);
        }
        if (srv == null || !srv.isRunning() || srv.isStopped()) {
            return Outcome.failure(409, "no_server", "server is not running");
        }
        if (!srv.isSameThread()) {
            return Outcome.failure(409, "wrong_thread", "player_join must run on the server thread");
        }
        PlayerList playerList = srv.getPlayerList();
        ServerLevel overworld = srv.overworld();
        if (playerList == null || overworld == null) {
            return Outcome.failure(409, "no_server", "server world is not ready");
        }
        pruneStale(playerList);

        String key = name.toLowerCase(Locale.ROOT);
        UUID uuid = offlineUuid(name);
        boolean alreadyTracked;
        int count;
        synchronized (LOCK) {
            alreadyTracked = TRACKED.containsKey(key);
            count = TRACKED.size();
        }
        boolean isOwner = srv.isSingleplayerOwner(new NameAndId(uuid, name));
        boolean onlineCollision = false;
        for (ServerPlayer existing : playerList.getPlayers()) {
            if (existing.getUUID().equals(uuid) || existing.getPlainTextName().equalsIgnoreCase(name)) {
                onlineCollision = true;
                break;
            }
        }
        Outcome err = validateJoin(name, count, alreadyTracked, isOwner, onlineCollision);
        if (err != null) {
            return err;
        }

        final ServerPlayer player;
        final CommonListenerCookie cookie;
        try {
            ensureFactoryHandles();
            player = (ServerPlayer) playerFactory.invokeExact(
                srv, overworld, uuid, name, ClientInformation.createDefault());
            cookie = (CommonListenerCookie) cookieFactory.invokeExact(uuid, name);
        } catch (Throwable t) {
            return Outcome.failure(500, "spawn_failed",
                "failed to construct stand-in player: " + t.getClass().getSimpleName());
        }

        DriverConnection conn = new DriverConnection();
        Entry entry = new Entry(name, uuid, player, conn);
        // Track before placeNewPlayer so the onPlayerJoin Mc264ServerState.publish sees driver_player=true.
        synchronized (LOCK) {
            TRACKED.put(key, entry);
        }
        TRACKED_UUIDS.add(uuid);
        try {
            playerList.placeNewPlayer(conn, player, cookie);
            ServerGamePacketListenerImpl listener = player.connection;
            if (listener != null) {
                listener.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
                flushDriverAcks(player, conn);
            }
        } catch (Throwable t) {
            synchronized (LOCK) {
                TRACKED.remove(key, entry);
            }
            TRACKED_UUIDS.remove(uuid);
            if (playerList.getPlayer(uuid) == player) {
                try {
                    playerList.remove(player);
                } catch (Throwable cleanupErr) {
                    t.addSuppressed(cleanupErr);
                }
            }
            return Outcome.failure(500, "spawn_failed",
                "placeNewPlayer failed: " + t.getClass().getSimpleName());
        }
        return Outcome.success(name, uuid.toString());
    }

    /**
     * Removes a driver-spawned stand-in player on the normal disconnect path so
     * {@code .PlayerLeave} and playerdata saving run once. Never removes a real player.
     */
    static Outcome leave(MinecraftServer srv, String name) {
        if (!isValidPlayerName(name)) {
            return validateLeave(name, false, false);
        }
        if (srv == null || srv.getPlayerList() == null) {
            return Outcome.failure(409, "no_server", "server is not running");
        }
        if (!srv.isSameThread()) {
            return Outcome.failure(409, "wrong_thread", "player_leave must run on the server thread");
        }
        PlayerList playerList = srv.getPlayerList();
        pruneStale(playerList);

        String key = name.toLowerCase(Locale.ROOT);
        Entry entry;
        synchronized (LOCK) {
            entry = TRACKED.remove(key);
        }
        if (entry == null) {
            boolean onlineReal = false;
            for (ServerPlayer existing : playerList.getPlayers()) {
                if (existing.getPlainTextName().equalsIgnoreCase(name)) {
                    onlineReal = true;
                    break;
                }
            }
            return validateLeave(name, false, onlineReal);
        }
        TRACKED_UUIDS.remove(entry.uuid);
        disconnectEntry(playerList, entry, "Disconnected by mc-driver");
        return Outcome.success(entry.name, entry.uuid.toString());
    }

    /**
     * Polls queued {@code player_join}/{@code player_leave} requests from the native agent and
     * ticks active stand-in players (acknowledging keep-alives and teleports).
     *
     * <p>Results are enqueued into {@code runtime} without flushing yet so the caller can publish
     * the updated {@link Mc264ServerState} first and then call
     * {@link HostCoreRuntime#flushPendingAgentDriverPlayerResults()}, avoiding any 1-tick race on
     * a subsequent {@code GET /state?player=<name>}.
     */
    static void onServerTick(MinecraftServer srv, HostCoreRuntime runtime) {
        if (srv == null || runtime == null || !runtime.isAgentEnabled() || !runtime.isInitialized()) {
            return;
        }
        for (int i = 0; i < MAX_POLL_PER_TICK; i++) {
            HostCoreRuntime.DriverPlayerRequest req = runtime.pollAgentDriverPlayer();
            if (req == null) {
                break;
            }
            Outcome out;
            if (req.op() == HostCoreRuntime.DRIVER_PLAYER_OP_JOIN) {
                out = join(srv, req.name());
            } else if (req.op() == HostCoreRuntime.DRIVER_PLAYER_OP_LEAVE) {
                out = leave(srv, req.name());
            } else {
                out = Outcome.failure(400, "bad_action", "unknown driver player op " + req.op());
            }
            runtime.enqueueAgentDriverPlayerResult(out.toResultJson(req.seq()));
        }

        if (TRACKED_UUIDS.isEmpty()) {
            return;
        }
        PlayerList playerList = srv.getPlayerList();
        if (playerList == null) {
            return;
        }
        List<Entry> snapshot;
        synchronized (LOCK) {
            if (TRACKED.isEmpty()) {
                return;
            }
            snapshot = new ArrayList<>(TRACKED.values());
        }
        for (Entry entry : snapshot) {
            ServerPlayer sp = playerList.getPlayer(entry.uuid);
            if (sp == null) {
                synchronized (LOCK) {
                    TRACKED.remove(entry.name.toLowerCase(Locale.ROOT), entry);
                }
                TRACKED_UUIDS.remove(entry.uuid);
                continue;
            }
            entry.player = sp;
            ServerGamePacketListenerImpl listener = sp.connection;
            if (listener == null) {
                continue;
            }
            flushDriverAcks(sp, entry.conn);
            if (!entry.conn.isConnected()) {
                continue;
            }
            listener.tick();
            flushDriverAcks(sp, entry.conn);
        }
    }

    /** Clears tracking if a stand-in player leaves via {@code /kick} or vanilla shutdown. */
    static void onPlayerLeave(ServerPlayer player) {
        if (player == null) {
            return;
        }
        UUID uuid = player.getUUID();
        if (!TRACKED_UUIDS.remove(uuid)) {
            return;
        }
        String key = player.getPlainTextName().toLowerCase(Locale.ROOT);
        synchronized (LOCK) {
            Entry cur = TRACKED.get(key);
            if (cur != null && cur.uuid.equals(uuid)) {
                TRACKED.remove(key);
            }
        }
    }

    /** Disconnects any still-online stand-in players and clears tracking (called on server stop). */
    static void removeAll(MinecraftServer srv) {
        List<Entry> snapshot;
        synchronized (LOCK) {
            if (TRACKED.isEmpty()) {
                TRACKED_UUIDS.clear();
                return;
            }
            snapshot = new ArrayList<>(TRACKED.values());
            TRACKED.clear();
        }
        TRACKED_UUIDS.clear();
        if (srv == null || srv.getPlayerList() == null || !srv.isSameThread()) {
            return;
        }
        PlayerList playerList = srv.getPlayerList();
        for (Entry entry : snapshot) {
            try {
                disconnectEntry(playerList, entry, "Server stopping");
            } catch (RuntimeException ex) {
                entry.conn.markDisconnected();
            }
        }
    }

    /** Clears all tracked stand-in player entries without touching a server. */
    static void reset() {
        synchronized (LOCK) {
            TRACKED.clear();
        }
        TRACKED_UUIDS.clear();
    }

    private static void pruneStale(PlayerList playerList) {
        if (TRACKED_UUIDS.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            TRACKED.entrySet().removeIf(e -> {
                Entry entry = e.getValue();
                if (playerList.getPlayer(entry.uuid) == null) {
                    TRACKED_UUIDS.remove(entry.uuid);
                    return true;
                }
                return false;
            });
        }
    }

    private static void disconnectEntry(PlayerList playerList, Entry entry, String reason) {
        entry.conn.markDisconnected();
        ServerPlayer sp = playerList.getPlayer(entry.uuid);
        if (sp == null) {
            return;
        }
        ServerGamePacketListenerImpl listener = sp.connection;
        if (listener != null) {
            listener.onDisconnect(new DisconnectionDetails(Component.literal(reason)));
        } else {
            playerList.remove(sp);
        }
    }

    private static void flushDriverAcks(ServerPlayer sp, DriverConnection conn) {
        ServerGamePacketListenerImpl listener = sp.connection;
        if (listener == null || !conn.isConnected()) {
            return;
        }
        if (conn.hasPendingTeleport()) {
            int tpId = conn.consumePendingTeleport();
            listener.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(
                tpId, sp.getX(), sp.getY(), sp.getZ(), sp.getYRot(), sp.getXRot()));
        }
        if (conn.hasPendingKeepAlive()) {
            long kaId = conn.consumePendingKeepAlive();
            listener.handleKeepAlive(new ServerboundKeepAlivePacket(kaId));
        }
    }
}