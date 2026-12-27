package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ServerPolicyCodec;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;

/**
 * Dedicated-server-safe, per-mod-slot-owned server runtime policies ({@link ServerPolicyCodec},
 * {@code 900..999}). Cleared on slot disable/quarantine/unload via
 * {@link Mc264CollisionPolicy#clearSlot}, player leave, world load, server stop, and
 * {@link Mc264Adapter#uninstall()}.
 */
public final class Mc264ServerPolicy {
    /** Diagnostic code emitted (deduped and rate-limited) when a mod disables movement checks for a player. */
    public static final String DIAG_MOVEMENT_CHECK_DISABLED = "PLAYER_MOVEMENT_CHECK_DISABLED";

    /** Minimum interval between repeat audit logs for the same {@code (slot, player)} after rapid toggling. */
    static final long AUDIT_COOLDOWN_NANOS = 5_000_000_000L;
    private static final int MAX_AUDIT_ENTRIES = 4096;

    private record AuditKey(UUID playerUuid, int ownerSlot) {}

    private static final Object MOVE_LOCK = new Object();
    private static final Map<UUID, BitSet> MOVE_DISABLED_BY_PLAYER = new HashMap<>();
    private static final Map<AuditKey, Long> MOVE_AUDIT_LAST_NS = new HashMap<>();
    private static volatile Set<UUID> moveDisabledSnapshot = Set.of();
    private static volatile boolean hasAnyMovementCheckDisabled;

    private Mc264ServerPolicy() {}

    /** Dispatches {@link ServerPolicyCodec} ({@code 900..999}) synchronous host calls. */
    static int handleSyncCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case ServerPolicyCodec.SYNC_OP_PLAYER_SET_MOVEMENT_CHECK ->
                hcPlayerSetMovementCheck(ad, in, inLen, out, outCap);
            default -> HostCallCodec.HC_ERR_BAD_ARG;
        };
    }

    /**
     * Zero-allocation fast-path check called from patched {@link ServerGamePacketListenerImpl}
     * for the four "moved too quickly" / "moved wrongly" checks (player and controlled vehicle).
     * Never bypasses {@code containsInvalidValues}, coordinate clamping, world border,
     * {@code isRemoved}, or collision checks.
     */
    public static boolean shouldSkipMovementCheck(ServerGamePacketListenerImpl listener) {
        if (!hasAnyMovementCheckDisabled || listener == null) {
            return false;
        }
        ServerPlayer sp = listener.player;
        if (sp == null || sp.isRemoved()) {
            return false;
        }
        UUID uuid = sp.getUUID();
        return uuid != null && moveDisabledSnapshot.contains(uuid);
    }

    /** Returns {@code true} when at least one player currently has movement checks disabled. */
    static boolean hasAnyMovementCheckDisabled() {
        return hasAnyMovementCheckDisabled;
    }

    /** Returns {@code true} when {@code uuid} currently has movement checks disabled by any slot. */
    static boolean isMovementCheckDisabled(UUID uuid) {
        return hasAnyMovementCheckDisabled && uuid != null && moveDisabledSnapshot.contains(uuid);
    }

    /** Returns {@code true} when {@code sp} is eligible for {@code player_set_movement_check}. */
    static boolean isEligibleMovementCheckPlayer(ServerPlayer sp) {
        return sp != null
            && !sp.isRemoved()
            && !sp.hasDisconnected()
            && !Mc264FakePlayer.isSyntheticPlayer(sp)
            && sp.getUUID() != null;
    }

    private static int hcPlayerSetMovementCheck(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null
            || inLen < ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_HC_HDR_BYTES
            || inLen > ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_HC_MAX_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        int enabledByte = in[8] & 0xFF;
        int modIdLen = in[9] & 0xFF;
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || enabledByte > 1
            || modIdLen > ServerPolicyCodec.MAX_MOD_ID_BYTES
            || inLen != ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_HC_HDR_BYTES + modIdLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_RESP_BYTES;
        }
        if (playerId == 0) {
            return ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_RESP_BYTES;
        }
        String rawModId = modIdLen > 0
            ? new String(in, ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_HC_HDR_BYTES, modIdLen, StandardCharsets.UTF_8)
            : "";
        HostCoreRuntime rt = ad.runtime();
        HostDiagRing diag = rt != null ? rt.diagnostics() : null;
        String playerName = safePlayerName(sp);
        setMovementCheck(sp.getUUID(), playerName, ownerSlot, rawModId, enabledByte == 1, diag, System.nanoTime());
        out[0] = 1;
        return ServerPolicyCodec.PLAYER_MOVEMENT_CHECK_RESP_BYTES;
    }

    /**
     * Updates {@code ownerSlot}'s movement-check state for {@code uuid}. Returns {@code true} when
     * an audit log line was emitted.
     */
    static boolean setMovementCheck(
        UUID uuid,
        String playerName,
        int ownerSlot,
        String rawModId,
        boolean enabled,
        HostDiagRing diag,
        long nowNanos
    ) {
        if (uuid == null || ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return false;
        }
        boolean shouldLog = false;
        synchronized (MOVE_LOCK) {
            if (!enabled) {
                BitSet owners = MOVE_DISABLED_BY_PLAYER.get(uuid);
                boolean newlyAddedPlayer = owners == null;
                if (owners == null) {
                    owners = new BitSet();
                    MOVE_DISABLED_BY_PLAYER.put(uuid, owners);
                }
                if (!owners.get(ownerSlot)) {
                    owners.set(ownerSlot);
                    if (newlyAddedPlayer) {
                        publishMoveSnapshotLocked();
                    }
                    AuditKey key = new AuditKey(uuid, ownerSlot);
                    Long last = MOVE_AUDIT_LAST_NS.get(key);
                    if (last == null || (nowNanos - last.longValue()) >= AUDIT_COOLDOWN_NANOS) {
                        if (last == null && MOVE_AUDIT_LAST_NS.size() >= MAX_AUDIT_ENTRIES) {
                            MOVE_AUDIT_LAST_NS.clear();
                        }
                        MOVE_AUDIT_LAST_NS.put(key, Long.valueOf(nowNanos));
                        shouldLog = true;
                    }
                }
            } else {
                BitSet owners = MOVE_DISABLED_BY_PLAYER.get(uuid);
                if (owners != null && owners.get(ownerSlot)) {
                    owners.clear(ownerSlot);
                    if (owners.isEmpty()) {
                        MOVE_DISABLED_BY_PLAYER.remove(uuid);
                        publishMoveSnapshotLocked();
                    }
                }
            }
        }
        if (shouldLog && diag != null) {
            String modLabel = sanitizeLabel(rawModId, "slot:" + ownerSlot);
            String who = sanitizeLabel(playerName, uuid.toString());
            diag.warn(
                DIAG_MOVEMENT_CHECK_DISABLED,
                "Mod '" + modLabel + "' (slot " + ownerSlot
                    + ") disabled movement checks for player " + who + " (" + uuid + ")"
            );
            return true;
        }
        return false;
    }

    /** Thread-safely clears all server runtime policies owned by {@code slot}. */
    public static void clearSlot(int slot) {
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return;
        }
        synchronized (MOVE_LOCK) {
            boolean snapshotDirty = false;
            Iterator<Map.Entry<UUID, BitSet>> it = MOVE_DISABLED_BY_PLAYER.entrySet().iterator();
            while (it.hasNext()) {
                BitSet owners = it.next().getValue();
                if (owners.get(slot)) {
                    owners.clear(slot);
                    if (owners.isEmpty()) {
                        it.remove();
                        snapshotDirty = true;
                    }
                }
            }
            MOVE_AUDIT_LAST_NS.keySet().removeIf(k -> k.ownerSlot() == slot);
            if (snapshotDirty) {
                publishMoveSnapshotLocked();
            }
        }
    }

    /** Clears per-player movement-check overrides when {@code player} leaves the server. */
    public static void onPlayerLeave(ServerPlayer player) {
        if (player == null) {
            return;
        }
        onPlayerLeave(player.getUUID());
    }

    static void onPlayerLeave(UUID uuid) {
        if (uuid == null) {
            return;
        }
        synchronized (MOVE_LOCK) {
            boolean removed = MOVE_DISABLED_BY_PLAYER.remove(uuid) != null;
            MOVE_AUDIT_LAST_NS.keySet().removeIf(k -> uuid.equals(k.playerUuid()));
            if (removed) {
                publishMoveSnapshotLocked();
            }
        }
    }

    /** Clears all server runtime policies (world load, server stop, uninstall). */
    public static void reset() {
        synchronized (MOVE_LOCK) {
            MOVE_DISABLED_BY_PLAYER.clear();
            MOVE_AUDIT_LAST_NS.clear();
            hasAnyMovementCheckDisabled = false;
            moveDisabledSnapshot = Set.of();
        }
    }

    private static void publishMoveSnapshotLocked() {
        if (MOVE_DISABLED_BY_PLAYER.isEmpty()) {
            hasAnyMovementCheckDisabled = false;
            moveDisabledSnapshot = Set.of();
        } else {
            moveDisabledSnapshot = Set.copyOf(MOVE_DISABLED_BY_PLAYER.keySet());
            hasAnyMovementCheckDisabled = true;
        }
    }

    private static String safePlayerName(ServerPlayer sp) {
        try {
            String name = sp.getScoreboardName();
            return (name != null && !name.isEmpty()) ? name : sp.getUUID().toString();
        } catch (RuntimeException ignored) {
            return sp.getUUID().toString();
        }
    }

    private static String sanitizeLabel(String raw, String fallback) {
        if (raw == null || raw.isEmpty()) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder(Math.min(raw.length(), ServerPolicyCodec.MAX_MOD_ID_BYTES));
        for (int i = 0; i < raw.length() && sb.length() < ServerPolicyCodec.MAX_MOD_ID_BYTES; i++) {
            char c = raw.charAt(i);
            if (c >= 0x20 && c < 0x7F && c != '\'') {
                sb.append(c);
            }
        }
        return sb.isEmpty() ? fallback : sb.toString();
    }
}
