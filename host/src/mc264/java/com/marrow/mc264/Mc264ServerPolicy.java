package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.objects.Reference2FloatOpenHashMap;
import it.unimi.dsi.fastutil.objects.Reference2LongOpenHashMap;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.BitSet;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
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

    private record MapScanKey(int ownerSlot, int dim) {}
    private record MapScanEntry(int y, long seq) {}
    private record MapScanSnapshot(int[] dims, int[] ys) {}
    private static final MapScanSnapshot EMPTY_MAP_SCAN = new MapScanSnapshot(new int[0], new int[0]);
    private static final Object MAP_SCAN_LOCK = new Object();
    private static final Map<MapScanKey, MapScanEntry> MAP_SCAN_ENTRIES = new HashMap<>();
    private static final ConcurrentHashMap<ResourceKey<Level>, Integer> MAP_SCAN_CUSTOM_DIMS = new ConcurrentHashMap<>();
    private static long mapScanSeq;
    private static volatile MapScanSnapshot mapScanSnapshot = EMPTY_MAP_SCAN;
    private static volatile boolean hasAnyMapScan;

    /**
     * {@code redirectInvoke} hook replacing {@code DimensionType.hasCeiling()} inside
     * {@code MapItem.update}. Returns {@code false} on server levels when {@code level}'s dimension
     * has an active {@code WorldWrite.set_map_scan} override.
     */
    public static boolean mapHasCeiling(DimensionType dimType, Level level) {
        if (!hasAnyMapScan || level == null || level.isClientSide()) {
            return dimType.hasCeiling();
        }
        if (lookupMapScan(fastDimId(level)) != 0L) {
            return false;
        }
        return dimType.hasCeiling();
    }

    /**
     * {@code redirectInvoke} hook replacing {@code LevelChunk.getHeight(Heightmap$Types, int, int)}
     * inside {@code MapItem.update}. Returns the active {@code WorldWrite.set_map_scan} Y clamped
     * to {@code [level.getMinY(), level.getMaxY()]} on server levels; {@code MapItem.update} adds
     * {@code 1} and decrements before the first {@code getBlockState}, so scanning begins at the
     * exact returned Y and steps down cleanly to {@code minY}.
     */
    public static int mapScanHeight(LevelChunk chunk, Heightmap.Types type, int x, int z, Level level) {
        if (!hasAnyMapScan || level == null || level.isClientSide()) {
            return chunk.getHeight(type, x, z);
        }
        long hit = lookupMapScan(fastDimId(level));
        if (hit == 0L) {
            return chunk.getHeight(type, x, z);
        }
        int y = (int) hit;
        int minY = level.getMinY();
        int maxY = level.getMaxY();
        return minY <= maxY ? Math.clamp(y, minY, maxY) : minY;
    }

    /** Returns {@code true} when at least one dimension currently has a map-scan override. */
    static boolean hasAnyMapScan() {
        return hasAnyMapScan;
    }

    /** Returns the number of active {@code (ownerSlot, dim)} map-scan entries. */
    static int mapScanEntryCount() {
        synchronized (MAP_SCAN_LOCK) {
            return MAP_SCAN_ENTRIES.size();
        }
    }

    /** Returns {@code (1L << 32) | (y & 0xFFFF_FFFFL)} when {@code dim} has an active override, else {@code 0L}. */
    static long lookupMapScan(int dim) {
        if (!hasAnyMapScan) {
            return 0L;
        }
        MapScanSnapshot snap = mapScanSnapshot;
        int[] dims = snap.dims;
        for (int i = 0; i < dims.length; i++) {
            if (dims[i] == dim) {
                return (1L << 32) | (snap.ys[i] & 0xFFFF_FFFFL);
            }
        }
        return 0L;
    }

    private static int fastDimId(Level level) {
        ResourceKey<Level> key = level.dimension();
        if (key == null || Level.OVERWORLD.equals(key)) return 0;
        if (Level.NETHER.equals(key)) return -1;
        if (Level.END.equals(key)) return 1;
        Integer cached = MAP_SCAN_CUSTOM_DIMS.get(key);
        if (cached != null) return cached.intValue();
        int id = Mc264WorldIdentity.dimensionId(key);
        MAP_SCAN_CUSTOM_DIMS.putIfAbsent(key, Integer.valueOf(id));
        return id;
    }

    private static int hcSetMapScan(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.MAP_SCAN_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.MAP_SCAN_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.MAP_SCAN_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.MAP_SCAN_RESP_BYTES;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return ServerPolicyCodec.MAP_SCAN_RESP_BYTES;
        }
        boolean ok = setMapScan(ownerSlot, dim, y, lvl.getMinY(), lvl.getMaxY());
        out[0] = (byte) (ok ? 1 : 0);
        return ServerPolicyCodec.MAP_SCAN_RESP_BYTES;
    }

    /**
     * Sets or clears (when {@code y < minY || y > maxY}) {@code ownerSlot}'s map-scan start Y for
     * {@code dim}. Last writer wins when multiple slots target the same dimension.
     */
    static boolean setMapScan(int ownerSlot, int dim, int y, int minY, int maxY) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return false;
        }
        MapScanKey key = new MapScanKey(ownerSlot, dim);
        boolean clear = y < minY || y > maxY;
        synchronized (MAP_SCAN_LOCK) {
            if (clear) {
                if (MAP_SCAN_ENTRIES.remove(key) != null) {
                    publishMapScanSnapshotLocked();
                }
                return true;
            }
            if (!MAP_SCAN_ENTRIES.containsKey(key)
                && MAP_SCAN_ENTRIES.size() >= ServerPolicyCodec.MAP_SCAN_MAX_ENTRIES) {
                return false;
            }
            MAP_SCAN_ENTRIES.put(key, new MapScanEntry(y, ++mapScanSeq));
            publishMapScanSnapshotLocked();
            return true;
        }
    }

    private static void publishMapScanSnapshotLocked() {
        if (MAP_SCAN_ENTRIES.isEmpty()) {
            hasAnyMapScan = false;
            mapScanSnapshot = EMPTY_MAP_SCAN;
            return;
        }
        HashMap<Integer, MapScanEntry> best = new HashMap<>();
        for (Map.Entry<MapScanKey, MapScanEntry> e : MAP_SCAN_ENTRIES.entrySet()) {
            Integer dk = Integer.valueOf(e.getKey().dim());
            MapScanEntry cur = e.getValue();
            MapScanEntry prev = best.get(dk);
            if (prev == null || cur.seq() > prev.seq()) {
                best.put(dk, cur);
            }
        }
        int n = best.size();
        int[] dims = new int[n];
        int[] ys = new int[n];
        int i = 0;
        for (Map.Entry<Integer, MapScanEntry> e : best.entrySet()) {
            dims[i] = e.getKey().intValue();
            ys[i] = e.getValue().y();
            i++;
        }
        mapScanSnapshot = new MapScanSnapshot(dims, ys);
        hasAnyMapScan = true;
    }

    /** Key for one mod slot's item-merge rule ({@code tagHash == 0L} is the all-items rule). */
    record MergeRuleKey(int ownerSlot, long tagHash) {}

    /** Immutable item-merge rule entry. {@code radius == 0.0f} means never merge. */
    record MergeRule(int ownerSlot, long tagHash, float radius, float radiusY) {}

    /** Lock-free immutable snapshot of active item-merge rules, refreshed on mutation and {@link #onTagsUpdated()}. */
    static final class MergeSnapshot {
        static final MergeSnapshot EMPTY = new MergeSnapshot(new MergeRule[0], null, false, 0L);

        final MergeRule[] tagRules;
        final MergeRule defaultRule;
        final boolean hasZeroRadius;
        final long tagEpoch;

        MergeSnapshot(MergeRule[] tagRules, MergeRule defaultRule, boolean hasZeroRadius, long tagEpoch) {
            this.tagRules = tagRules;
            this.defaultRule = defaultRule;
            this.hasZeroRadius = hasZeroRadius;
            this.tagEpoch = tagEpoch;
        }
    }

    private static final Object MERGE_LOCK = new Object();
    private static final Map<MergeRuleKey, MergeRule> ITEM_MERGE_RULES = new HashMap<>();
    private static long mergeTagEpoch;
    private static volatile MergeSnapshot itemMergeSnapshot = MergeSnapshot.EMPTY;
    private static volatile boolean hasAnyItemMergeRule;

    private Mc264ServerPolicy() {}

    /** Dispatches {@link ServerPolicyCodec} ({@code 900..999}) synchronous host calls. */
    static int handleSyncCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case ServerPolicyCodec.SYNC_OP_PLAYER_SET_MOVEMENT_CHECK ->
                hcPlayerSetMovementCheck(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN ->
                hcSetMapScan(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_ITEM_MERGE_RULE ->
                hcSetItemMergeRule(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_RECIPE_FILTER ->
                Mc264RecipeFilter.hcRecipeFilter(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_MENU_SLOT_GET ->
                Mc264ServerMenu.hcPlayerMenuSlotGet(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_CHUNK_TICKET_TICKING ->
                Mc264ChunkTickets.hcChunkTicketTicking(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_RANDOM_TICK_RATE ->
                hcSetRandomTickRate(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_RANDOM_TICK_WATCH ->
                hcRandomTickWatch(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_GAME_RULE ->
                Mc264GameRules.hcSetGameRule(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_GAME_RULE_DEFAULT ->
                Mc264GameRules.hcSetGameRuleDefault(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_UPSERT ->
                Mc264BlockCollider.hcUpsert(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_POSE ->
                Mc264BlockCollider.hcPose(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_FREE ->
                Mc264BlockCollider.hcFree(ad, in, inLen, out, outCap);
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

    /**
     * {@code HEAD_VETO} on {@code ItemEntity.isMergable()}. Returns {@code true} (forcing
     * {@code isMergable()} to return {@code false}) when the winning server-side merge rule for
     * {@code self} sets {@code radius == 0.0f}. Because {@code ItemEntity.mergeWithNeighbours()}
     * checks {@code isMergable()} on both {@code this} and every candidate neighbour, this blocks
     * both outgoing and incoming merges.
     */
    public static boolean shouldBlockItemMerge(net.minecraft.world.entity.item.ItemEntity self) {
        if (!hasAnyItemMergeRule || self == null) {
            return false;
        }
        MergeSnapshot snap = itemMergeSnapshot;
        if (!snap.hasZeroRadius) {
            return false;
        }
        net.minecraft.world.level.Level lvl = self.level();
        if (lvl == null || lvl.isClientSide()) {
            return false;
        }
        MergeRule rule = resolveItemMergeRule(snap, self.getItem());
        return rule != null && rule.radius() == 0.0f;
    }

    /**
     * Redirects {@code AABB.inflate(0.5, 0.0, 0.5)} inside {@code ItemEntity.mergeWithNeighbours()}.
     * Uses the winning server-side rule's {@code (radius, radiusY, radius)} when present, or the
     * vanilla arguments otherwise.
     */
    public static net.minecraft.world.phys.AABB inflateItemMergeBox(
        net.minecraft.world.phys.AABB box,
        double defX,
        double defY,
        double defZ,
        net.minecraft.world.entity.item.ItemEntity self
    ) {
        if (!hasAnyItemMergeRule || self == null) {
            return box.inflate(defX, defY, defZ);
        }
        net.minecraft.world.level.Level lvl = self.level();
        if (lvl == null || lvl.isClientSide()) {
            return box.inflate(defX, defY, defZ);
        }
        MergeRule rule = resolveItemMergeRule(itemMergeSnapshot, self.getItem());
        if (rule == null) {
            return box.inflate(defX, defY, defZ);
        }
        return box.inflate(rule.radius(), rule.radiusY(), rule.radius());
    }

    /** Returns {@code true} when at least one item-merge rule is currently active. */
    static boolean hasAnyItemMergeRule() {
        return hasAnyItemMergeRule;
    }

    /** Returns the current total number of active {@code (ownerSlot, tagHash)} item-merge rules. */
    static int itemMergeRuleCount() {
        synchronized (MERGE_LOCK) {
            return ITEM_MERGE_RULES.size();
        }
    }

    /** Returns the current immutable {@link MergeSnapshot} for tests. */
    static MergeSnapshot itemMergeSnapshot() {
        return itemMergeSnapshot;
    }

    /**
     * Resolves the winning item-merge rule for {@code stack} against {@code snap}, or {@code null}
     * if vanilla defaults apply. Tag rules ({@code tagHash != 0}) always beat the all-items rule
     * ({@code tagHash == 0}); ties within a tier pick the smallest {@code radius}, then smallest
     * {@code radiusY}, then lowest {@code ownerSlot}, then lowest unsigned {@code tagHash}.
     */
    static MergeRule resolveItemMergeRule(MergeSnapshot snap, net.minecraft.world.item.ItemStack stack) {
        if (snap == null || stack == null || stack.isEmpty()) {
            return null;
        }
        MergeRule[] tags = snap.tagRules;
        if (tags.length > 0) {
            net.minecraft.core.Holder<net.minecraft.world.item.Item> holder = stack.typeHolder();
            for (int i = 0; i < tags.length; i++) {
                MergeRule r = tags[i];
                if (Mc264CollisionPolicy.matchesItemHolderTag(holder, r.tagHash())) {
                    return r;
                }
            }
        }
        return snap.defaultRule;
    }

    /** Validates {@code (radius, radiusY)} for {@code WorldWrite.set_item_merge_rule}. */
    static boolean isValidItemMergeArgs(float radius, float radiusY) {
        if (!Float.isFinite(radius) || !Float.isFinite(radiusY)) {
            return false;
        }
        if (radius < 0.0f) {
            return true;
        }
        return radius <= ServerPolicyCodec.ITEM_MERGE_MAX_RADIUS
            && radiusY >= 0.0f
            && radiusY <= ServerPolicyCodec.ITEM_MERGE_MAX_RADIUS;
    }

    private static int hcSetItemMergeRule(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.ITEM_MERGE_RULE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.ITEM_MERGE_RULE_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long tagHash = HostCallCodec.getLe64(in, 4);
        float radius = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        float radiusY = Float.intBitsToFloat(HostCallCodec.getLe32(in, 16));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !isValidItemMergeArgs(radius, radiusY)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.ITEM_MERGE_RULE_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.ITEM_MERGE_RULE_RESP_BYTES;
        }
        out[0] = setItemMergeRule(ownerSlot, tagHash, radius, radiusY) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.ITEM_MERGE_RULE_RESP_BYTES;
    }

    /** Inserts, replaces, or removes ({@code radius < 0}) {@code ownerSlot}'s rule for {@code tagHash}. */
    static boolean setItemMergeRule(int ownerSlot, long tagHash, float radius, float radiusY) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !isValidItemMergeArgs(radius, radiusY)) {
            return false;
        }
        MergeRuleKey key = new MergeRuleKey(ownerSlot, tagHash);
        synchronized (MERGE_LOCK) {
            if (radius < 0.0f) {
                if (ITEM_MERGE_RULES.remove(key) != null) {
                    publishMergeSnapshotLocked();
                }
                return true;
            }
            float normR = radius == 0.0f ? 0.0f : radius;
            float normY = radiusY == 0.0f ? 0.0f : radiusY;
            MergeRule existing = ITEM_MERGE_RULES.get(key);
            if (existing == null && ITEM_MERGE_RULES.size() >= ServerPolicyCodec.ITEM_MERGE_MAX_RULES) {
                return false;
            }
            if (existing != null
                && Float.floatToRawIntBits(existing.radius()) == Float.floatToRawIntBits(normR)
                && Float.floatToRawIntBits(existing.radiusY()) == Float.floatToRawIntBits(normY)) {
                return true;
            }
            ITEM_MERGE_RULES.put(key, new MergeRule(ownerSlot, tagHash, normR, normY));
            publishMergeSnapshotLocked();
            return true;
        }
    }

    /** Refreshes the immutable item-merge snapshot after a tag bind or reload (safe before bootstrap). */
    public static void onTagsUpdated() {
        synchronized (MERGE_LOCK) {
            mergeTagEpoch++;
            if (!ITEM_MERGE_RULES.isEmpty()) {
                publishMergeSnapshotLocked();
            }
        }
    }

    private static int compareMergeRules(MergeRule a, MergeRule b) {
        int c = Float.compare(a.radius(), b.radius());
        if (c != 0) return c;
        c = Float.compare(a.radiusY(), b.radiusY());
        if (c != 0) return c;
        c = Integer.compare(a.ownerSlot(), b.ownerSlot());
        if (c != 0) return c;
        return Long.compareUnsigned(a.tagHash(), b.tagHash());
    }

    private static void publishMergeSnapshotLocked() {
        if (ITEM_MERGE_RULES.isEmpty()) {
            hasAnyItemMergeRule = false;
            itemMergeSnapshot = MergeSnapshot.EMPTY;
            return;
        }
        int tagCount = 0;
        MergeRule bestDefault = null;
        boolean anyZero = false;
        for (MergeRule r : ITEM_MERGE_RULES.values()) {
            if (r.tagHash() == 0L) {
                if (bestDefault == null || compareMergeRules(r, bestDefault) < 0) {
                    bestDefault = r;
                }
            } else {
                tagCount++;
                if (r.radius() == 0.0f) {
                    anyZero = true;
                }
            }
        }
        if (bestDefault != null && bestDefault.radius() == 0.0f) {
            anyZero = true;
        }
        MergeRule[] tags = new MergeRule[tagCount];
        if (tagCount > 0) {
            int idx = 0;
            for (MergeRule r : ITEM_MERGE_RULES.values()) {
                if (r.tagHash() != 0L) {
                    tags[idx++] = r;
                }
            }
            java.util.Arrays.sort(tags, Mc264ServerPolicy::compareMergeRules);
        }
        itemMergeSnapshot = new MergeSnapshot(tags, bestDefault, anyZero, mergeTagEpoch);
        hasAnyItemMergeRule = true;
    }

    /** Thread-safely clears all server runtime policies owned by {@code slot}. */
    public static void clearSlot(int slot) {
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return;
        }
        Mc264BlockCollider.clearServerSlot(slot);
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
        synchronized (MAP_SCAN_LOCK) {
            if (!MAP_SCAN_ENTRIES.isEmpty()
                && MAP_SCAN_ENTRIES.keySet().removeIf(k -> k.ownerSlot() == slot)) {
                publishMapScanSnapshotLocked();
            }
        }
        synchronized (MERGE_LOCK) {
            if (ITEM_MERGE_RULES.keySet().removeIf(k -> k.ownerSlot() == slot)) {
                publishMergeSnapshotLocked();
            }
        }
        synchronized (RT_LOCK) {
            boolean changed = false;
            if (RT_RATE_SLOT_COUNTS[slot] > 0) {
                RT_RATES.keySet().removeIf(k -> k.ownerSlot() == slot);
                RT_RATE_SLOT_COUNTS[slot] = 0;
                changed = true;
            }
            if (RT_WATCH_SLOT_COUNTS[slot] > 0) {
                RT_WATCHES.removeIf(k -> k.ownerSlot() == slot);
                RT_WATCH_SLOT_COUNTS[slot] = 0;
                changed = true;
            }
            if (changed) {
                bumpRandomTickLocked();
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
        Mc264BlockCollider.resetServer();
        synchronized (MOVE_LOCK) {
            MOVE_DISABLED_BY_PLAYER.clear();
            MOVE_AUDIT_LAST_NS.clear();
            hasAnyMovementCheckDisabled = false;
            moveDisabledSnapshot = Set.of();
        }
        synchronized (MAP_SCAN_LOCK) {
            MAP_SCAN_ENTRIES.clear();
            mapScanSeq = 0L;
            hasAnyMapScan = false;
            mapScanSnapshot = EMPTY_MAP_SCAN;
        }
        MAP_SCAN_CUSTOM_DIMS.clear();
        synchronized (MERGE_LOCK) {
            ITEM_MERGE_RULES.clear();
            hasAnyItemMergeRule = false;
            itemMergeSnapshot = MergeSnapshot.EMPTY;
        }
        synchronized (RT_LOCK) {
            RT_RATES.clear();
            RT_WATCHES.clear();
            Arrays.fill(RT_RATE_SLOT_COUNTS, 0);
            Arrays.fill(RT_WATCH_SLOT_COUNTS, 0);
            hasAnyRandomTickRule = false;
            rtRuleSeq++;
            rtSnapshot = RandomTickSnapshot.EMPTY;
        }
    }

    // -------------------------------------------------------------------------
    // #1448: per-block random-tick rate multipliers & .BlockRandomTick watches
    // -------------------------------------------------------------------------

    private record RandomTickKey(int ownerSlot, long blockHash) {}

    private static final class RandomTickSnapshot {
        static final RandomTickSnapshot EMPTY = new RandomTickSnapshot(
            -1L, -1L, -1, emptyRates(), new ReferenceOpenHashSet<>(0), emptyHashes()
        );

        final long ruleSeq;
        final long packEpoch;
        final int registrySize;
        final Reference2FloatOpenHashMap<Block> rates;
        final ReferenceOpenHashSet<Block> watched;
        final Reference2LongOpenHashMap<Block> watchedHashes;

        RandomTickSnapshot(
            long ruleSeq,
            long packEpoch,
            int registrySize,
            Reference2FloatOpenHashMap<Block> rates,
            ReferenceOpenHashSet<Block> watched,
            Reference2LongOpenHashMap<Block> watchedHashes
        ) {
            this.ruleSeq = ruleSeq;
            this.packEpoch = packEpoch;
            this.registrySize = registrySize;
            this.rates = rates;
            this.watched = watched;
            this.watchedHashes = watchedHashes;
        }

        private static Reference2FloatOpenHashMap<Block> emptyRates() {
            Reference2FloatOpenHashMap<Block> m = new Reference2FloatOpenHashMap<>(0);
            m.defaultReturnValue(1.0f);
            return m;
        }

        private static Reference2LongOpenHashMap<Block> emptyHashes() {
            Reference2LongOpenHashMap<Block> m = new Reference2LongOpenHashMap<>(0);
            m.defaultReturnValue(0L);
            return m;
        }
    }

    private static final Object RT_LOCK = new Object();
    private static final Map<RandomTickKey, Float> RT_RATES = new HashMap<>();
    private static final int[] RT_RATE_SLOT_COUNTS = new int[ServerPolicyCodec.MAX_MOD_SLOTS];
    private static final Set<RandomTickKey> RT_WATCHES = new HashSet<>();
    private static final int[] RT_WATCH_SLOT_COUNTS = new int[ServerPolicyCodec.MAX_MOD_SLOTS];
    private static volatile boolean hasAnyRandomTickRule;
    private static volatile long rtRuleSeq;
    private static volatile RandomTickSnapshot rtSnapshot = RandomTickSnapshot.EMPTY;

    static boolean isValidRandomTickRate(long blockHash, float rate) {
        return blockHash != 0L && Float.isFinite(rate) && rate >= 0.0f && rate <= 1.0f;
    }

    static boolean hasAnyRandomTickRule() {
        return hasAnyRandomTickRule;
    }

    private static void bumpRandomTickLocked() {
        rtRuleSeq++;
        if (RT_RATES.isEmpty() && RT_WATCHES.isEmpty()) {
            hasAnyRandomTickRule = false;
            rtSnapshot = RandomTickSnapshot.EMPTY;
        } else {
            hasAnyRandomTickRule = true;
        }
    }

    private static int hcSetRandomTickRate(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.RANDOM_TICK_RATE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.RANDOM_TICK_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long blockHash = HostCallCodec.getLe64(in, 4);
        float rate = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !isValidRandomTickRate(blockHash, rate)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.RANDOM_TICK_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.RANDOM_TICK_RESP_BYTES;
        }
        if (rate < 1.0f && resolveBlockByHash(blockHash) == null) {
            return ServerPolicyCodec.RANDOM_TICK_RESP_BYTES;
        }
        out[0] = setRandomTickRate(ownerSlot, blockHash, rate) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.RANDOM_TICK_RESP_BYTES;
    }

    private static int hcRandomTickWatch(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.RANDOM_TICK_WATCH_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.RANDOM_TICK_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long blockHash = HostCallCodec.getLe64(in, 4);
        int watchByte = in[12] & 0xFF;
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || blockHash == 0L || watchByte > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean watch = watchByte == 1;
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.RANDOM_TICK_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.RANDOM_TICK_RESP_BYTES;
        }
        if (watch && resolveBlockByHash(blockHash) == null) {
            return ServerPolicyCodec.RANDOM_TICK_RESP_BYTES;
        }
        out[0] = setRandomTickWatch(ownerSlot, blockHash, watch) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.RANDOM_TICK_RESP_BYTES;
    }

    /** Inserts, replaces, or removes ({@code rate == 1.0f}) {@code ownerSlot}'s random-tick rate for {@code blockHash}. */
    static boolean setRandomTickRate(int ownerSlot, long blockHash, float rate) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !isValidRandomTickRate(blockHash, rate)) {
            return false;
        }
        float norm = rate == 0.0f ? 0.0f : rate;
        RandomTickKey key = new RandomTickKey(ownerSlot, blockHash);
        synchronized (RT_LOCK) {
            if (norm == 1.0f) {
                if (RT_RATES.remove(key) != null) {
                    RT_RATE_SLOT_COUNTS[ownerSlot]--;
                    bumpRandomTickLocked();
                }
                return true;
            }
            Float existing = RT_RATES.get(key);
            if (existing != null) {
                if (Float.floatToRawIntBits(existing.floatValue()) != Float.floatToRawIntBits(norm)) {
                    RT_RATES.put(key, Float.valueOf(norm));
                    bumpRandomTickLocked();
                }
                return true;
            }
            if (RT_RATE_SLOT_COUNTS[ownerSlot] >= ServerPolicyCodec.RANDOM_TICK_MAX_PER_SLOT
                || RT_RATES.size() >= ServerPolicyCodec.RANDOM_TICK_MAX_GLOBAL) {
                return false;
            }
            RT_RATES.put(key, Float.valueOf(norm));
            RT_RATE_SLOT_COUNTS[ownerSlot]++;
            bumpRandomTickLocked();
            return true;
        }
    }

    /** Adds or removes {@code ownerSlot}'s {@code .BlockRandomTick} watch for {@code blockHash}. */
    static boolean setRandomTickWatch(int ownerSlot, long blockHash, boolean watch) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || blockHash == 0L) {
            return false;
        }
        RandomTickKey key = new RandomTickKey(ownerSlot, blockHash);
        synchronized (RT_LOCK) {
            if (!watch) {
                if (RT_WATCHES.remove(key)) {
                    RT_WATCH_SLOT_COUNTS[ownerSlot]--;
                    bumpRandomTickLocked();
                }
                return true;
            }
            if (RT_WATCHES.contains(key)) {
                return true;
            }
            if (RT_WATCH_SLOT_COUNTS[ownerSlot] >= ServerPolicyCodec.RANDOM_TICK_MAX_PER_SLOT
                || RT_WATCHES.size() >= ServerPolicyCodec.RANDOM_TICK_MAX_GLOBAL) {
                return false;
            }
            RT_WATCHES.add(key);
            RT_WATCH_SLOT_COUNTS[ownerSlot]++;
            bumpRandomTickLocked();
            return true;
        }
    }

    /** Returns the multiplied effective rate for {@code blockHash} across all active slots (for tests). */
    static float effectiveRandomTickRate(long blockHash) {
        synchronized (RT_LOCK) {
            float acc = 1.0f;
            for (Map.Entry<RandomTickKey, Float> e : RT_RATES.entrySet()) {
                if (e.getKey().blockHash() == blockHash) {
                    acc *= e.getValue().floatValue();
                }
            }
            return acc;
        }
    }

    /** Returns {@code true} when any slot currently watches {@code blockHash} (for tests). */
    static boolean isRandomTickWatched(long blockHash) {
        synchronized (RT_LOCK) {
            for (RandomTickKey k : RT_WATCHES) {
                if (k.blockHash() == blockHash) {
                    return true;
                }
            }
            return false;
        }
    }

    private static long registryBlockHash(Block block) {
        if (block instanceof MarrowBlock mb) {
            long h = mb.blockHash();
            if (h != 0L) {
                return h;
            }
        }
        Identifier id = BuiltInRegistries.BLOCK.getKey(block);
        return id != null ? Xxh64.hash(id.toString()) : 0L;
    }

    private static Block resolveBlockByHash(long blockHash) {
        if (blockHash == 0L) {
            return null;
        }
        for (Block b : BuiltInRegistries.BLOCK) {
            if (registryBlockHash(b) == blockHash) {
                return b;
            }
        }
        return null;
    }

    private static RandomTickSnapshot currentRandomTickSnapshot(long packEpoch) {
        long seq = rtRuleSeq;
        int regSize = BuiltInRegistries.BLOCK.size();
        RandomTickSnapshot cur = rtSnapshot;
        if (cur.ruleSeq == seq && cur.packEpoch == packEpoch && cur.registrySize == regSize) {
            return cur;
        }
        synchronized (RT_LOCK) {
            seq = rtRuleSeq;
            regSize = BuiltInRegistries.BLOCK.size();
            cur = rtSnapshot;
            if (cur.ruleSeq == seq && cur.packEpoch == packEpoch && cur.registrySize == regSize) {
                return cur;
            }
            Map<Long, Float> byHash = new HashMap<>();
            for (Map.Entry<RandomTickKey, Float> e : RT_RATES.entrySet()) {
                Long bh = Long.valueOf(e.getKey().blockHash());
                Float prev = byHash.get(bh);
                float next = (prev != null ? prev.floatValue() : 1.0f) * e.getValue().floatValue();
                byHash.put(bh, Float.valueOf(next));
            }
            Set<Long> watchByHash = new HashSet<>();
            for (RandomTickKey k : RT_WATCHES) {
                watchByHash.add(Long.valueOf(k.blockHash()));
            }
            Reference2FloatOpenHashMap<Block> rates = new Reference2FloatOpenHashMap<>(byHash.size());
            rates.defaultReturnValue(1.0f);
            ReferenceOpenHashSet<Block> watched = new ReferenceOpenHashSet<>(watchByHash.size());
            Reference2LongOpenHashMap<Block> watchedHashes = new Reference2LongOpenHashMap<>(watchByHash.size());
            watchedHashes.defaultReturnValue(0L);
            if (!byHash.isEmpty() || !watchByHash.isEmpty()) {
                for (Block b : BuiltInRegistries.BLOCK) {
                    long h = registryBlockHash(b);
                    if (h == 0L) {
                        continue;
                    }
                    Long key = Long.valueOf(h);
                    Float r = byHash.get(key);
                    if (r != null && r.floatValue() < 1.0f) {
                        rates.put(b, r.floatValue());
                    }
                    if (watchByHash.contains(key)) {
                        watched.add(b);
                        watchedHashes.put(b, h);
                    }
                }
            }
            RandomTickSnapshot built = new RandomTickSnapshot(seq, packEpoch, regSize, rates, watched, watchedHashes);
            rtSnapshot = built;
            return built;
        }
    }

    /**
     * Redirect target for {@code BlockState.randomTick(ServerLevel, BlockPos, RandomSource)} inside
     * {@code ServerLevel.tickChunk} only. Zero-allocation single-volatile-read fast path when no
     * random-tick rate or watch rule is active.
     */
    public static void onBlockRandomTick(
        BlockState state, ServerLevel level, BlockPos pos, RandomSource random
    ) {
        if (!hasAnyRandomTickRule) {
            state.randomTick(level, pos, random);
            return;
        }
        if (state == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        long packEpoch = rt != null ? rt.packEpoch() : 0L;
        RandomTickSnapshot snap = currentRandomTickSnapshot(packEpoch);
        Block block = state.getBlock();
        float rate = snap.rates.getFloat(block);
        if (rate < 1.0f) {
            if (rate <= 0.0f || random == null || !(random.nextFloat() < rate)) {
                return;
            }
        }
        if (snap.watched.contains(block)
            && rt != null
            && level != null
            && pos != null
            && rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_BLOCK_RANDOM_TICK)
            && !rt.isInHostCall()
            && !rt.isInNativeDispatch()) {
            MinecraftServer srv = level.getServer();
            if (srv != null && srv.isSameThread()) {
                long bh = snap.watchedHashes.getLong(block);
                if (bh != 0L) {
                    int dim = Mc264Adapter.dimensionId(level);
                    int stateId = Block.getId(state);
                    if (rt.dispatchBlockRandomTick(dim, pos.getX(), pos.getY(), pos.getZ(), bh, stateId)) {
                        return;
                    }
                }
            }
        }
        state.randomTick(level, pos, random);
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
