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
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.CollisionContext;
import net.minecraft.world.phys.shapes.VoxelShape;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import java.util.function.Predicate;
import net.minecraft.tags.TagKey;
import net.minecraft.util.RandomSource;
import net.minecraft.world.Difficulty;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.animal.golem.SnowGolem;
import net.minecraft.world.entity.ai.goal.BreakDoorGoal;
import net.minecraft.world.entity.monster.Enderman;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LevelReader;
import net.minecraft.core.component.DataComponents;
import com.marrow.hostcore.ComponentInternBridge;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.MapItem;
import net.minecraft.world.level.material.MapColor;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.dimension.DimensionType;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.ServerTickRateManager;
import net.minecraft.world.TickRateManager;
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

    // --- #1485: per-(UUID, ownerSlot) food_max and hunger-rules-off overrides ---
    private static final Object FOOD_LOCK = new Object();
    private static final Map<UUID, Map<Integer, Integer>> FOOD_MAX_BY_PLAYER = new HashMap<>();
    private static final Map<UUID, Map<Integer, Integer>> HUNGER_RULES_BY_PLAYER = new HashMap<>();
    private static final Map<UUID, Map<Integer, Float>> EXHAUSTION_SCALE_BY_PLAYER = new HashMap<>();
    private static final java.util.WeakHashMap<net.minecraft.world.food.FoodData, Integer> FOOD_DATA_MAX =
        new java.util.WeakHashMap<>();
    private static volatile Map<UUID, Integer> foodMaxSnapshot = Map.of();
    private static volatile Map<UUID, Integer> hungerRulesSnapshot = Map.of();
    private static volatile boolean hasAnyFoodMax;
    private static volatile boolean hasAnyHungerRulesOff;
    private static volatile Map<UUID, Float> exhaustionScaleSnapshot = Map.of();
    private static volatile boolean hasAnyExhaustionScale;
    private static volatile int clientFoodMax = ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
    private static volatile java.lang.ref.WeakReference<net.minecraft.world.food.FoodData> clientLocalFoodData;
    /** Combined single-read fast-path flag for {@code FoodData.add}, {@code needsFood}, {@code Player.canEat}, and {@code Hud.extractFood}. */
    private static volatile boolean hasAnyFoodMaxOrClient;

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

    private record MapScanForKey(int ownerSlot, int mapId) {}
    private record MapScanForSnapshot(int[] mapIds, int[] ys) {}
    private static final MapScanForSnapshot EMPTY_MAP_SCAN_FOR = new MapScanForSnapshot(new int[0], new int[0]);
    private static final Map<MapScanForKey, MapScanEntry> MAP_SCAN_FOR_ENTRIES = new HashMap<>();
    private static final int[] MAP_SCAN_FOR_SLOT_COUNTS = new int[ServerPolicyCodec.MAX_MOD_SLOTS];
    private static long mapScanForSeq;
    private static volatile MapScanForSnapshot mapScanForSnapshot = EMPTY_MAP_SCAN_FOR;
    private static volatile boolean hasAnyMapScanFor;
    private static volatile boolean hasAnyMapScanRule;
    private static final ThreadLocal<long[]> ACTIVE_MAP_SCAN_OVERRIDE = ThreadLocal.withInitial(() -> new long[1]);

    /**
     * {@code redirectInvoke} hook wrapping {@code MapItem.update} inside {@code MapItem.inventoryTick}.
     * Binds the active per-map {@code WorldWrite.set_map_scan_for} override (if any) for the held
     * stack's {@code minecraft:map_id} across the call and restores the prior value in {@code finally}.
     */
    public static void mapInventoryTickUpdate(
        MapItem self, Level level, net.minecraft.world.entity.Entity entity, MapItemSavedData data, ItemStack stack
    ) {
        if (!hasAnyMapScanFor || stack == null || level == null || level.isClientSide()) {
            self.update(level, entity, data);
            return;
        }
        MapId id = stack.get(DataComponents.MAP_ID);
        long hit = id != null ? lookupMapScanFor(id.id()) : 0L;
        if (hit == 0L) {
            self.update(level, entity, data);
            return;
        }
        long[] cell = ACTIVE_MAP_SCAN_OVERRIDE.get();
        long prev = cell[0];
        cell[0] = hit;
        try {
            self.update(level, entity, data);
        } finally {
            cell[0] = prev;
        }
    }

    /** Returns {@code true} when at least one per-map scan-height override is active. */
    static boolean hasAnyMapScanFor() {
        return hasAnyMapScanFor;
    }

    /** Returns the number of active {@code (ownerSlot, mapId)} per-map scan-height entries. */
    static int mapScanForEntryCount() {
        synchronized (MAP_SCAN_LOCK) {
            return MAP_SCAN_FOR_ENTRIES.size();
        }
    }

    /** Runs {@code body} with {@code mapId}'s active per-map override bound on the current thread (for tests). */
    static void withActiveMapScanFor(int mapId, Runnable body) {
        long hit = lookupMapScanFor(mapId);
        long[] cell = ACTIVE_MAP_SCAN_OVERRIDE.get();
        long prev = cell[0];
        cell[0] = hit;
        try {
            body.run();
        } finally {
            cell[0] = prev;
        }
    }

    /** Returns {@code (1L << 32) | (y & 0xFFFF_FFFFL)} when {@code mapId} has an active override, else {@code 0L}. */
    static long lookupMapScanFor(int mapId) {
        if (!hasAnyMapScanFor || mapId < 0) {
            return 0L;
        }
        MapScanForSnapshot snap = mapScanForSnapshot;
        int idx = Arrays.binarySearch(snap.mapIds, mapId);
        if (idx < 0) {
            return 0L;
        }
        return (1L << 32) | (snap.ys[idx] & 0xFFFF_FFFFL);
    }

    private static long effectiveMapScan(Level level) {
        if (hasAnyMapScanFor) {
            long perMap = ACTIVE_MAP_SCAN_OVERRIDE.get()[0];
            if (perMap != 0L) {
                return perMap;
            }
        }
        return lookupMapScan(fastDimId(level));
    }

    private static int hcSetMapScanFor(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.MAP_SCAN_FOR_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.MAP_SCAN_FOR_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int mapId = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || mapId < 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.MAP_SCAN_FOR_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.MAP_SCAN_FOR_RESP_BYTES;
        }
        boolean ok = setMapScanFor(ownerSlot, mapId, y);
        out[0] = (byte) (ok ? 1 : 0);
        return ServerPolicyCodec.MAP_SCAN_FOR_RESP_BYTES;
    }

    /**
     * Sets or clears (when {@code y} is outside {@code [-2048, 2031]}) {@code ownerSlot}'s per-map
     * scan-height override for {@code mapId}. Bounded to {@code 1024}/slot and {@code 4096} global;
     * last writer wins.
     */
    static boolean setMapScanFor(int ownerSlot, int mapId, int y) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || mapId < 0) {
            return false;
        }
        MapScanForKey key = new MapScanForKey(ownerSlot, mapId);
        boolean clear = y < ServerPolicyCodec.MAP_SCAN_FOR_MIN_Y || y > ServerPolicyCodec.MAP_SCAN_FOR_MAX_Y;
        synchronized (MAP_SCAN_LOCK) {
            if (clear) {
                if (MAP_SCAN_FOR_ENTRIES.remove(key) != null) {
                    MAP_SCAN_FOR_SLOT_COUNTS[ownerSlot]--;
                    publishMapScanForSnapshotLocked();
                }
                return true;
            }
            boolean exists = MAP_SCAN_FOR_ENTRIES.containsKey(key);
            if (!exists && (MAP_SCAN_FOR_SLOT_COUNTS[ownerSlot] >= ServerPolicyCodec.MAP_SCAN_FOR_MAX_PER_SLOT
                || MAP_SCAN_FOR_ENTRIES.size() >= ServerPolicyCodec.MAP_SCAN_FOR_MAX_ENTRIES)) {
                return false;
            }
            MAP_SCAN_FOR_ENTRIES.put(key, new MapScanEntry(y, ++mapScanForSeq));
            if (!exists) {
                MAP_SCAN_FOR_SLOT_COUNTS[ownerSlot]++;
            }
            publishMapScanForSnapshotLocked();
            return true;
        }
    }

    private static void publishMapScanForSnapshotLocked() {
        if (MAP_SCAN_FOR_ENTRIES.isEmpty()) {
            hasAnyMapScanFor = false;
            hasAnyMapScanRule = hasAnyMapScan;
            mapScanForSnapshot = EMPTY_MAP_SCAN_FOR;
            return;
        }
        HashMap<Integer, MapScanEntry> best = new HashMap<>();
        for (Map.Entry<MapScanForKey, MapScanEntry> e : MAP_SCAN_FOR_ENTRIES.entrySet()) {
            Integer mk = Integer.valueOf(e.getKey().mapId());
            MapScanEntry cur = e.getValue();
            MapScanEntry prev = best.get(mk);
            if (prev == null || cur.seq() > prev.seq()) {
                best.put(mk, cur);
            }
        }
        int n = best.size();
        int[] ids = new int[n];
        int i = 0;
        for (Integer mk : best.keySet()) {
            ids[i++] = mk.intValue();
        }
        Arrays.sort(ids);
        int[] ys = new int[n];
        for (int j = 0; j < n; j++) {
            ys[j] = best.get(Integer.valueOf(ids[j])).y();
        }
        mapScanForSnapshot = new MapScanForSnapshot(ids, ys);
        hasAnyMapScanFor = true;
        hasAnyMapScanRule = true;
    }

    /** Computes {@code DIM_FLAG_*} bitmask for a loaded {@link Level} (or {@code 0} when {@code null}). */
    static int dimensionFlagsOf(Level lvl) {
        if (lvl == null) {
            return 0;
        }
        int flags = ServerPolicyCodec.DIM_FLAG_LOADED;
        DimensionType dt = lvl.dimensionType();
        if (dt != null) {
            if (dt.hasCeiling()) flags |= ServerPolicyCodec.DIM_FLAG_HAS_CEILING;
            if (dt.hasSkyLight()) flags |= ServerPolicyCodec.DIM_FLAG_HAS_SKY_LIGHT;
            if (dt.hasFixedTime()) flags |= ServerPolicyCodec.DIM_FLAG_HAS_FIXED_TIME;
        }
        return flags;
    }

    private static int hcDimensionFlags(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.DIMENSION_FLAGS_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.DIMENSION_FLAGS_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        MinecraftServer srv = ad != null && !ad.isServerStoppingOrStopped() ? ad.server() : null;
        Level lvl = Mc264BiomeClimate.resolveLevelForDim(srv, ad, dim);
        HostCallCodec.putLe32(out, 0, dimensionFlagsOf(lvl));
        return ServerPolicyCodec.DIMENSION_FLAGS_RESP_BYTES;
    }

    /** Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_DIMENSION_IS_DAY}. */
    static int hcDimensionIsDay(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.DIMENSION_IS_DAY_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.DIMENSION_IS_DAY_RESP_BYTES
            || out.length < ServerPolicyCodec.DIMENSION_IS_DAY_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.DIMENSION_IS_DAY_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return ServerPolicyCodec.DIMENSION_IS_DAY_RESP_BYTES;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return ServerPolicyCodec.DIMENSION_IS_DAY_RESP_BYTES;
        }
        out[0] = (byte) (lvl.isBrightOutside() ? 2 : 1);
        return ServerPolicyCodec.DIMENSION_IS_DAY_RESP_BYTES;
    }

    /** Pure encoder for {@link ServerPolicyCodec#SYNC_OP_MAP_INFO} (16 B, zero MC {@code <clinit>}). */
    static int encodeMapInfo(byte[] out, int centerX, int centerZ, int dim, int scale, boolean locked) {
        java.util.Arrays.fill(out, 0, ServerPolicyCodec.MAP_INFO_RESP_BYTES, (byte) 0);
        if (scale < 0 || scale > ServerPolicyCodec.MAP_INFO_MAX_SCALE) {
            return ServerPolicyCodec.MAP_INFO_RESP_BYTES;
        }
        out[0] = 1;
        out[1] = (byte) scale;
        out[2] = (byte) (locked ? 1 : 0);
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, centerX);
        HostCallCodec.putLe32(out, 8, centerZ);
        HostCallCodec.putLe32(out, 12, dim);
        return ServerPolicyCodec.MAP_INFO_RESP_BYTES;
    }

    /** Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_MAP_INFO}. */
    static int hcMapInfo(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.MAP_INFO_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.MAP_INFO_RESP_BYTES
            || out.length < ServerPolicyCodec.MAP_INFO_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        java.util.Arrays.fill(out, 0, ServerPolicyCodec.MAP_INFO_RESP_BYTES, (byte) 0);
        int mapId = HostCallCodec.getLe32(in, 0);
        if (mapId < 0 || ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.MAP_INFO_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return ServerPolicyCodec.MAP_INFO_RESP_BYTES;
        }
        ServerLevel ow = srv.overworld();
        if (ow == null) {
            return ServerPolicyCodec.MAP_INFO_RESP_BYTES;
        }
        MapItemSavedData data = ow.getMapData(new MapId(mapId));
        if (data == null || data.dimension == null) {
            return ServerPolicyCodec.MAP_INFO_RESP_BYTES;
        }
        ServerLevel mapLvl = srv.getLevel(data.dimension);
        if (mapLvl == null) {
            return ServerPolicyCodec.MAP_INFO_RESP_BYTES;
        }
        return encodeMapInfo(out, data.centerX, data.centerZ, Mc264Adapter.dimensionId(mapLvl), data.scale, data.locked);
    }

    record PoiHit(long distSq, int x, int y, int z, int freeTickets, long typeHash) {}

    @SuppressWarnings("deprecation") // Mojang marks PoiRecord.getFreeTickets() @Deprecated/@VisibleForDebug; avoids allocating PoiRecord.Packed.
    private static int poiFreeTickets(net.minecraft.world.entity.ai.village.poi.PoiRecord rec) {
        return rec.getFreeTickets();
    }

    /** Pure sorter/encoder for {@link ServerPolicyCodec#SYNC_OP_POI_FIND} (zero MC {@code <clinit>}). */
    static int encodePoiHits(java.util.List<PoiHit> hits, int maxOut, byte[] out, int outCap) {
        if (out == null || outCap < ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int fit = (outCap - ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES) / ServerPolicyCodec.POI_INFO_BYTES;
        int cap = Math.min(Math.min(Math.max(0, maxOut), ServerPolicyCodec.POI_FIND_MAX_RESULTS), fit);
        if (hits == null || hits.isEmpty() || cap == 0) {
            HostCallCodec.putLe32(out, 0, 0);
            return ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES;
        }
        hits.sort((a, b) -> {
            int c = Long.compare(a.distSq, b.distSq);
            if (c != 0) return c;
            c = Integer.compare(a.x, b.x);
            if (c != 0) return c;
            c = Integer.compare(a.y, b.y);
            if (c != 0) return c;
            c = Integer.compare(a.z, b.z);
            if (c != 0) return c;
            return Long.compareUnsigned(a.typeHash, b.typeHash);
        });
        int n = Math.min(hits.size(), cap);
        HostCallCodec.putLe32(out, 0, n);
        for (int i = 0; i < n; i++) {
            PoiHit h = hits.get(i);
            int at = ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES + i * ServerPolicyCodec.POI_INFO_BYTES;
            HostCallCodec.putLe32(out, at, h.x);
            HostCallCodec.putLe32(out, at + 4, h.y);
            HostCallCodec.putLe32(out, at + 8, h.z);
            HostCallCodec.putLe32(out, at + 12, Math.max(0, h.freeTickets));
            HostCallCodec.putLe64(out, at + 16, h.typeHash);
        }
        return ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES + n * ServerPolicyCodec.POI_INFO_BYTES;
    }

    private static java.util.function.Predicate<net.minecraft.core.Holder<net.minecraft.world.entity.ai.village.poi.PoiType>>
        resolvePoiTarget(long targetHash) {
        if (targetHash == 0L) return null;
        var reg = net.minecraft.core.registries.BuiltInRegistries.POINT_OF_INTEREST_TYPE;
        for (net.minecraft.resources.Identifier id : reg.keySet()) {
            if (com.marrow.hostcore.Xxh64.hash(id.toString()) == targetHash) {
                var opt = reg.get(id);
                if (opt.isPresent()) {
                    var target = opt.get();
                    return h -> h != null && h.equals(target);
                }
                return null;
            }
        }
        try (var stream = reg.getTags()) {
            var it = stream.iterator();
            while (it.hasNext()) {
                var named = it.next();
                if (named == null || !named.isBound()) continue;
                String loc = named.key().location().toString();
                if (com.marrow.hostcore.Xxh64.hash("#" + loc) == targetHash
                    || com.marrow.hostcore.Xxh64.hash(loc) == targetHash) {
                    return named::contains;
                }
            }
        } catch (IllegalStateException unbound) {
            return null;
        }
        return null;
    }

    /** Server-only, read-only, loaded-chunks-only handler for {@link ServerPolicyCodec#SYNC_OP_POI_FIND}. */
    static int hcPoiFind(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.POI_FIND_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        HostCallCodec.putLe32(out, 0, 0);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int radius = HostCallCodec.getLe32(in, 16);
        int maxOut = HostCallCodec.getLe32(in, 20);
        long targetHash = HostCallCodec.getLe64(in, 24);
        if (radius < 0 || radius > ServerPolicyCodec.POI_FIND_MAX_RADIUS || maxOut <= 0 || targetHash == 0L
            || ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES;
        }
        var pred = resolvePoiTarget(targetHash);
        if (pred == null) {
            return ServerPolicyCodec.POI_FIND_RESP_HDR_BYTES;
        }
        long r = radius;
        long r2 = r * r;
        int minCx = (int) Math.floorDiv((long) x - r, 16L);
        int maxCx = (int) Math.floorDiv((long) x + r, 16L);
        int minCz = (int) Math.floorDiv((long) z - r, 16L);
        int maxCz = (int) Math.floorDiv((long) z + r, 16L);
        var cs = lvl.getChunkSource();
        var poiMgr = lvl.getPoiManager();
        var reg = net.minecraft.core.registries.BuiltInRegistries.POINT_OF_INTEREST_TYPE;
        java.util.ArrayList<PoiHit> hits = new java.util.ArrayList<>();
        for (int cz = minCz; cz <= maxCz; cz++) {
            for (int cx = minCx; cx <= maxCx; cx++) {
                // Strictly loaded chunks only: never trigger SectionStorage disk reads on unloaded chunks.
                if (cs.getChunkNow(cx, cz) == null) {
                    continue;
                }
                var cp = new net.minecraft.world.level.ChunkPos(cx, cz);
                try (var stream = poiMgr.getInChunk(
                    pred, cp, net.minecraft.world.entity.ai.village.poi.PoiManager.Occupancy.ANY)) {
                    var it = stream.iterator();
                    while (it.hasNext()) {
                        var rec = it.next();
                        var p = rec.getPos();
                        long dx = (long) p.getX() - x;
                        long dy = (long) p.getY() - y;
                        long dz = (long) p.getZ() - z;
                        if (dx < -r || dx > r || dy < -r || dy > r || dz < -r || dz > r) continue;
                        long d2 = dx * dx + dy * dy + dz * dz;
                        if (d2 > r2) continue;
                        var holder = rec.getPoiType();
                        var rk = holder.unwrapKey();
                        net.minecraft.resources.Identifier tid = rk.isPresent()
                            ? rk.get().identifier()
                            : (holder.isBound() ? reg.getKey(holder.value()) : null);
                        if (tid == null) continue;
                        long th = com.marrow.hostcore.Xxh64.hash(tid.toString());
                        hits.add(new PoiHit(d2, p.getX(), p.getY(), p.getZ(), poiFreeTickets(rec), th));
                    }
                }
            }
        }
        return encodePoiHits(hits, maxOut, out, outCap);
    }

    /** Server-only, read-only, zero-load handler for {@link ServerPolicyCodec#SYNC_OP_SHOULD_TICK_BLOCKS_AT}. */
    static int hcShouldTickBlocksAt(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.SHOULD_TICK_BLOCKS_AT_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int cx = HostCallCodec.getLe32(in, 4);
        int cz = HostCallCodec.getLe32(in, 8);
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return 1;
        }
        var cs = lvl.getChunkSource();
        if (cs.getChunkNow(cx, cz) == null) {
            return 1;
        }
        long key = net.minecraft.world.level.ChunkPos.pack(cx, cz);
        out[0] = (byte) (cs.isPositionTicking(key) ? 1 : 0);
        return 1;
    }

    /** Pure encoder for {@link ServerPolicyCodec#SYNC_OP_DIMENSION_SUN_ANGLE} (8 B, wraps into {@code [0, 360)}). */
    static int encodeSunAngleResp(byte[] out, boolean present, float rawDeg) {
        HostCallCodec.putLe64(out, 0, 0L);
        if (present && Float.isFinite(rawDeg)) {
            double d = rawDeg;
            float w = (float) (d - Math.floor(d / 360.0d) * 360.0d);
            if (w <= 0.0f || w >= 360.0f) w = 0.0f;
            out[0] = 1;
            HostCallCodec.putLe32(out, 4, Float.floatToRawIntBits(w));
        }
        return ServerPolicyCodec.DIMENSION_SUN_ANGLE_RESP_BYTES;
    }

    /** Server-only, read-only, zero-load handler for {@link ServerPolicyCodec#SYNC_OP_DIMENSION_SUN_ANGLE}. */
    static int hcDimensionSunAngle(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.DIMENSION_SUN_ANGLE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.DIMENSION_SUN_ANGLE_RESP_BYTES
            || out.length < ServerPolicyCodec.DIMENSION_SUN_ANGLE_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return encodeSunAngleResp(out, false, 0.0f);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return encodeSunAngleResp(out, false, 0.0f);
        }
        int dim = HostCallCodec.getLe32(in, 0);
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return encodeSunAngleResp(out, false, 0.0f);
        }
        var dt = lvl.dimensionType();
        var sunAttr = net.minecraft.world.attribute.EnvironmentAttributes.SUN_ANGLE;
        if (!dt.hasSkyLight() && (dt.attributes() == null || !dt.attributes().contains(sunAttr))) {
            return encodeSunAngleResp(out, false, 0.0f);
        }
        var env = lvl.environmentAttributes();
        if (env == null) {
            return encodeSunAngleResp(out, false, 0.0f);
        }
        Float val;
        try {
            val = env.getDimensionValue(sunAttr);
        } catch (IllegalStateException idePositional) {
            return encodeSunAngleResp(out, false, 0.0f);
        }
        if (val == null || !Float.isFinite(val.floatValue())) {
            return encodeSunAngleResp(out, false, 0.0f);
        }
        return encodeSunAngleResp(out, true, val.floatValue());
    }

    private static int writeDropContainerResp(byte[] out, int status, long accepted) {
        HostCallCodec.putLe32(out, 0, status);
        HostCallCodec.putLe64(out, 4, accepted);
        return ServerPolicyCodec.DROP_CONTAINER_STACK_RESP_BYTES;
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_DROP_CONTAINER_STACK}. */
    static int hcDropContainerStack(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.DROP_CONTAINER_STACK_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.DROP_CONTAINER_STACK_RESP_BYTES
            || out.length < ServerPolicyCodec.DROP_CONTAINER_STACK_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return writeDropContainerResp(out, ServerPolicyCodec.DROP_ERR_DENIED, 0L);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return writeDropContainerResp(out, ServerPolicyCodec.DROP_ERR_DENIED, 0L);
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        long keyBits = HostCallCodec.getLe64(in, 16);
        long amount = HostCallCodec.getLe64(in, 24);
        long auxVal = HostCallCodec.getLe64(in, 32);
        if (keyBits == 0L || amount <= 0L || amount > Integer.MAX_VALUE
            || !com.marrow.hostcore.PlayerOpsCodec.isValidDropItemExMeta(auxVal)) {
            return writeDropContainerResp(out, ServerPolicyCodec.DROP_ERR_INVALID, 0L);
        }
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(x, y, z);
        if (!Level.isInSpawnableBounds(pos)) {
            return writeDropContainerResp(out, ServerPolicyCodec.DROP_ERR_INVALID, 0L);
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null || lvl.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
            return writeDropContainerResp(out, ServerPolicyCodec.DROP_ERR_UNLOADED, 0L);
        }
        net.minecraft.world.item.ItemStack template =
            ad.resolveStackTemplateForDrop(keyBits, (int) auxVal, "DROP_CONTAINER_META");
        if (template == null || template.isEmpty()) {
            return writeDropContainerResp(out, ServerPolicyCodec.DROP_ERR_INVALID, 0L);
        }
        int maxStack = Math.max(1, template.getMaxStackSize());
        if (ServerPolicyCodec.dropContainerWorstCaseEntities(amount, maxStack) < 0) {
            return writeDropContainerResp(out, ServerPolicyCodec.DROP_ERR_OVERFLOW, 0L);
        }
        long rem = amount;
        while (rem > 0L) {
            int n = (int) Math.min(rem, maxStack);
            net.minecraft.world.Containers.dropItemStack(lvl, x, y, z, template.copyWithCount(n));
            rem -= n;
        }
        return writeDropContainerResp(out, ServerPolicyCodec.DROP_OK, amount);
    }

    /** Returns {@code true} when {@code delay} (unsigned 32-bit wire value) is in {@code 1..=SCHEDULE_BLOCK_TICK_MAX_DELAY}. */
    static boolean isValidScheduleBlockTickDelay(int delay) {
        return delay >= 1 && delay <= ServerPolicyCodec.SCHEDULE_BLOCK_TICK_MAX_DELAY;
    }

    /**
     * Returns {@code true} for mod blocks that emit {@link HostCallCodec#BEV_SCHEDULED_TICK} from
     * {@code Block.tick}: {@link MarrowBlock} (including its sealed variants) and
     * {@link Mc264Fluids.MarrowLiquidBlock}. Excludes vanilla blocks and {@code add_block_with_base}
     * subclasses whose vanilla superclass owns {@code Block.tick}.
     */
    static boolean isSchedulableModBlock(net.minecraft.world.level.block.Block block) {
        return block instanceof MarrowBlock || block instanceof Mc264Fluids.MarrowLiquidBlock;
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_SCHEDULE_BLOCK_TICK}. */
    static int hcScheduleBlockTick(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.SCHEDULE_BLOCK_TICK_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int delay = HostCallCodec.getLe32(in, 16);
        if (!isValidScheduleBlockTickDelay(delay)) {
            return 1;
        }
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return 1;
        }
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) {
            return 1;
        }
        net.minecraft.world.level.chunk.LevelChunk chunk = lvl.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) {
            return 1;
        }
        net.minecraft.world.level.block.Block block = chunk.getBlockState(pos).getBlock();
        if (!isSchedulableModBlock(block)) {
            return 1;
        }
        if (lvl.getBlockTicks().hasScheduledTick(pos, block)) {
            return 1;
        }
        lvl.scheduleTick(pos, block, delay);
        out[0] = 1;
        return 1;
    }

    private static volatile net.minecraft.world.item.crafting.RecipeManager cachedRecipeKeyMgr;
    private static volatile it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<
        ResourceKey<net.minecraft.world.item.crafting.Recipe<?>>> cachedRecipeKeys;

    private static ResourceKey<net.minecraft.world.item.crafting.Recipe<?>> resolveRecipeKeyByHash(
        net.minecraft.world.item.crafting.RecipeManager rm,
        long recipeHash
    ) {
        if (rm == null || recipeHash == 0L) return null;
        var map = cachedRecipeKeys;
        if (cachedRecipeKeyMgr != rm || map == null) {
            var recipes = rm.getRecipes();
            var built = new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<
                ResourceKey<net.minecraft.world.item.crafting.Recipe<?>>>(Math.max(16, recipes.size()));
            for (var holder : recipes) {
                if (holder == null || holder.id() == null) continue;
                long h = com.marrow.hostcore.Xxh64.hash(holder.id().identifier().toString());
                if (h != 0L) {
                    built.putIfAbsent(h, holder.id());
                }
            }
            cachedRecipeKeys = built;
            cachedRecipeKeyMgr = rm;
            map = built;
        }
        return map.get(recipeHash);
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_RECIPE_CRAFTED}. */
    static int hcPlayerRecipeCrafted(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ServerPolicyCodec.RECIPE_CRAFTED_REQ_HDR_BYTES
            || inLen > ServerPolicyCodec.RECIPE_CRAFTED_REQ_MAX_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        long recipeHash = HostCallCodec.getLe64(in, 8);
        if (count < 0 || count > ServerPolicyCodec.RECIPE_CRAFTED_MAX_INGREDIENTS
            || inLen != ServerPolicyCodec.RECIPE_CRAFTED_REQ_HDR_BYTES + count * 8) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (playerId == 0 || recipeHash == 0L || ad == null || ad.isServerStoppingOrStopped()
            || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()
            || srv.getPlayerList() == null || srv.getRecipeManager() == null) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || sp.connection == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return 1;
        }
        var recipeKey = resolveRecipeKeyByHash(srv.getRecipeManager(), recipeHash);
        if (recipeKey == null) {
            return 1;
        }
        java.util.ArrayList<ItemStack> stacks = new java.util.ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            long ih = HostCallCodec.getLe64(in, ServerPolicyCodec.RECIPE_CRAFTED_REQ_HDR_BYTES + i * 8);
            if (ih == 0L) return 1;
            net.minecraft.world.item.Item item = ad.resolveItemByHash(ih);
            if (item == null || item == net.minecraft.world.item.Items.AIR) {
                return 1;
            }
            stacks.add(new ItemStack(item, 1));
        }
        net.minecraft.advancements.triggers.CriteriaTriggers.RECIPE_CRAFTED.trigger(sp, recipeKey, stacks);
        out[0] = 1;
        return 1;
    }

    private static final java.util.Map<
        net.minecraft.world.inventory.MerchantMenu,
        net.minecraft.world.entity.npc.villager.AbstractVillager> REMOTE_MERCHANT_MENUS =
            java.util.Collections.synchronizedMap(new java.util.WeakHashMap<>());
    private static volatile boolean hasRemoteMerchantMenus;

    /**
     * {@code redirectInvoke} hook for {@code Merchant.stillValid(Player)} inside
     * {@code MerchantMenu.stillValid(Player)}. Lifts only the interaction-range check for menus
     * opened via {@code WorldWrite.open_merchant_menu}; still closes when the trader dies, is
     * removed, leaves a loaded chunk, changes dimension, or stops trading with {@code player}.
     */
    public static boolean isMerchantMenuStillValid(
        net.minecraft.world.item.trading.Merchant trader,
        net.minecraft.world.entity.player.Player player,
        net.minecraft.world.inventory.MerchantMenu menu
    ) {
        if (hasRemoteMerchantMenus && menu != null
            && trader instanceof net.minecraft.world.entity.npc.villager.AbstractVillager av) {
            var bound = REMOTE_MERCHANT_MENUS.get(menu);
            if (bound == av) {
                boolean ok = player != null
                    && player.isAlive()
                    && !player.isRemoved()
                    && !player.isSpectator()
                    && av.getTradingPlayer() == player
                    && av.isAlive()
                    && !av.isRemoved()
                    && av.level() == player.level()
                    && av.level() instanceof ServerLevel sl
                    && sl.getChunkSource().getChunkNow(
                        av.blockPosition().getX() >> 4, av.blockPosition().getZ() >> 4) != null;
                if (!ok) {
                    REMOTE_MERCHANT_MENUS.remove(menu, av);
                    if (REMOTE_MERCHANT_MENUS.isEmpty()) {
                        hasRemoteMerchantMenus = false;
                    }
                }
                return ok;
            }
        }
        return trader != null && trader.stillValid(player);
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_OPEN_MERCHANT_MENU}. */
    static int hcOpenMerchantMenu(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.OPEN_MERCHANT_MENU_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (HostCallCodec.getLe32(in, 4) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        int playerId = HostCallCodec.getLe32(in, 0);
        long entityBits = HostCallCodec.getLe64(in, 8);
        if (playerId == 0 || entityBits == 0L || ad == null || ad.isServerStoppingOrStopped()
            || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()
            || srv.getPlayerList() == null) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.isSpectator()
            || sp.connection == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return 1;
        }
        net.minecraft.world.entity.Entity e = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof net.minecraft.world.entity.npc.villager.Villager)
            && !(e instanceof net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader)) {
            return 1;
        }
        var av = (net.minecraft.world.entity.npc.villager.AbstractVillager) e;
        if (!av.isAlive() || av.isRemoved() || av.level() != sp.level()
            || !(sp.level() instanceof ServerLevel sl)) {
            return 1;
        }
        var bp = av.blockPosition();
        if (sl.getChunkSource().getChunkNow(bp.getX() >> 4, bp.getZ() >> 4) == null) {
            return 1;
        }
        if (av.isBaby() || av.isSleeping() || av.isTrading()) {
            return 1;
        }
        var offers = av.getOffers();
        if (offers == null || offers.isEmpty()) {
            return 1;
        }
        var prevMenu = sp.containerMenu;
        if (av instanceof net.minecraft.world.entity.npc.villager.Villager v) {
            v.mobInteract(sp, net.minecraft.world.InteractionHand.MAIN_HAND);
        } else if (av instanceof net.minecraft.world.entity.npc.wanderingtrader.WanderingTrader wt) {
            wt.mobInteract(sp, net.minecraft.world.InteractionHand.MAIN_HAND);
        }
        if (sp.containerMenu != prevMenu
            && sp.containerMenu instanceof net.minecraft.world.inventory.MerchantMenu mm
            && av.getTradingPlayer() == sp) {
            REMOTE_MERCHANT_MENUS.put(mm, av);
            hasRemoteMerchantMenus = true;
            out[0] = 1;
        }
        return 1;
    }

    /** Pure helper applying {@code WorldWrite.fishing_set_bite} to a {@link com.marrow.bridge.MarrowFishingHookAccess}. */
    static boolean applyFishingSetBite(com.marrow.bridge.MarrowFishingHookAccess acc, int ticks) {
        if (acc == null || ticks < ServerPolicyCodec.FISHING_BITE_NEVER) {
            return false;
        }
        if (acc.marrow$getNibble() > 0) {
            return false;
        }
        acc.marrow$setTimeUntilHooked(0);
        if (ticks == ServerPolicyCodec.FISHING_BITE_NEVER) {
            acc.marrow$setTimeUntilLured(Integer.MAX_VALUE);
        } else {
            acc.marrow$setTimeUntilLured(ticks);
        }
        return true;
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_FISHING_SET_BITE}. */
    static int hcFishingSetBite(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.FISHING_SET_BITE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        long bobberBits = HostCallCodec.getLe64(in, 0);
        int ticks = HostCallCodec.getLe32(in, 8);
        if (bobberBits == 0L || ticks < ServerPolicyCodec.FISHING_BITE_NEVER
            || ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        net.minecraft.world.entity.Entity e = ad.resolveTargetEntity(srv, bobberBits, (int) bobberBits);
        if (!(e instanceof net.minecraft.world.entity.projectile.FishingHook fh)
            || fh.isRemoved()
            || !(e instanceof com.marrow.bridge.MarrowFishingHookAccess acc)) {
            return 1;
        }
        out[0] = (byte) (applyFishingSetBite(acc, ticks) ? 1 : 0);
        return 1;
    }

    /**
     * Unplaced {@link net.minecraft.world.level.block.entity.DispenserBlockEntity} used by
     * {@link #hcDispenseItem} so {@code BlockSource.blockEntity()} is never {@code null} and
     * {@code DispenseBehavior.addToInventoryOrDispense} drops remainder stacks in front of the
     * machine instead of storing them in a phantom inventory.
     */
    private static final class VirtualDispenserBlockEntity
        extends net.minecraft.world.level.block.entity.DispenserBlockEntity {
        VirtualDispenserBlockEntity(
            net.minecraft.core.BlockPos pos,
            net.minecraft.world.level.block.state.BlockState state
        ) {
            super(pos, state);
        }

        @Override
        public ItemStack insertItem(ItemStack stack) {
            return stack;
        }
    }

    /** Pure encoder for {@link ServerPolicyCodec#SYNC_OP_DISPENSE_ITEM} (20 B, zero MC {@code <clinit>}). */
    static int encodeDispenseItemResp(byte[] out, boolean present, long itemHash, int count, int metaId) {
        java.util.Arrays.fill(out, 0, ServerPolicyCodec.DISPENSE_ITEM_RESP_BYTES, (byte) 0);
        if (present) {
            out[0] = 1;
            if (itemHash != 0L && count > 0) {
                HostCallCodec.putLe64(out, 4, itemHash);
                HostCallCodec.putLe32(out, 12, Math.min(ServerPolicyCodec.DISPENSE_ITEM_MAX_COUNT, count));
                HostCallCodec.putLe32(out, 16, metaId);
            }
        }
        return ServerPolicyCodec.DISPENSE_ITEM_RESP_BYTES;
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_DISPENSE_ITEM}. */
    static int hcDispenseItem(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.DISPENSE_ITEM_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.DISPENSE_ITEM_RESP_BYTES
            || out.length < ServerPolicyCodec.DISPENSE_ITEM_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int facing = HostCallCodec.getLe32(in, 16);
        int rsv2 = HostCallCodec.getLe32(in, 36);
        if (facing < 0 || facing > 5 || rsv2 != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int count = HostCallCodec.getLe32(in, 20);
        long keyBits = HostCallCodec.getLe64(in, 24);
        int metaId = HostCallCodec.getLe32(in, 32);
        if (keyBits == 0L || count <= 0 || count > ServerPolicyCodec.DISPENSE_ITEM_MAX_COUNT
            || metaId == com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID
            || ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return encodeDispenseItemResp(out, false, 0L, 0, 0);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return encodeDispenseItemResp(out, false, 0L, 0, 0);
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return encodeDispenseItemResp(out, false, 0L, 0, 0);
        }
        net.minecraft.core.Direction dir = net.minecraft.core.Direction.from3DDataValue(facing);
        net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(x, y, z);
        net.minecraft.core.BlockPos front = pos.relative(dir);
        if (!lvl.isInValidBounds(pos) || !Level.isInSpawnableBounds(front)) {
            return encodeDispenseItemResp(out, false, 0L, 0, 0);
        }
        var cs = lvl.getChunkSource();
        if (cs.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null
            || cs.getChunkNow(front.getX() >> 4, front.getZ() >> 4) == null) {
            return encodeDispenseItemResp(out, false, 0L, 0, 0);
        }
        net.minecraft.world.item.Item item = ad.resolveItemByHash(keyBits);
        if (item == null || item == net.minecraft.world.item.Items.AIR || Mc264FakePlayer.isOperatorOnlyItem(item)) {
            return encodeDispenseItemResp(out, false, 0L, 0, 0);
        }
        ItemStack built = ad.buildItemStack(item, keyBits, count, metaId, "DISPENSE_ITEM");
        if (built == null || built.isEmpty()) {
            return encodeDispenseItemResp(out, false, 0L, 0, 0);
        }
        ItemStack input = built.copy();
        java.util.List<net.minecraft.core.dispenser.DispenseBehavior> behaviors;
        if (!input.isItemEnabled(lvl.enabledFeatures())) {
            behaviors = java.util.List.of(net.minecraft.core.dispenser.DropItemDispenseBehavior.INSTANCE);
        } else {
            var holder = input.get(DataComponents.DISPENSE_BEHAVIOR);
            behaviors = holder != null ? holder.value() : java.util.List.of();
        }
        var fakeState = net.minecraft.world.level.block.Blocks.DISPENSER.defaultBlockState()
            .setValue(net.minecraft.world.level.block.DispenserBlock.FACING, dir);
        var fakeBe = new VirtualDispenserBlockEntity(pos, fakeState);
        var source = new net.minecraft.core.dispenser.BlockSource(lvl, pos, fakeState, fakeBe);
        // Calls DispenseBehavior.dispense directly (not DispenserBlock.dispenseFrom), so BEV_DISPENSE
        // is not fired and native hooks are never re-entered.
        ItemStack rem = net.minecraft.core.dispenser.DispenseBehavior.dispense(behaviors, source, input);
        int sz = fakeBe.getContainerSize();
        for (int i = 0; i < sz; i++) {
            ItemStack extra = fakeBe.getItem(i);
            if (extra != null && !extra.isEmpty()) {
                net.minecraft.core.dispenser.DropItemDispenseBehavior.spawnItem(source, extra.copy());
                fakeBe.setItem(i, ItemStack.EMPTY);
            }
        }
        if (rem == null || rem.isEmpty()) {
            return encodeDispenseItemResp(out, true, 0L, 0, 0);
        }
        net.minecraft.resources.Identifier rid = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(rem.getItem());
        long rh = rid != null ? com.marrow.hostcore.Xxh64.hash(rid.toString()) : 0L;
        int rmeta = rem.getComponentsPatch().isEmpty()
            ? com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(rem);
        return encodeDispenseItemResp(out, true, rh, rem.getCount(), rmeta);
    }

    /** Pure encoder for {@link ServerPolicyCodec#SYNC_OP_DAMAGE_STACK} (20 B, zero MC {@code <clinit>}). */
    static int encodeDamageStackResp(byte[] out, int status, long itemHash, int count, int metaId) {
        java.util.Arrays.fill(out, 0, ServerPolicyCodec.DAMAGE_STACK_RESP_BYTES, (byte) 0);
        out[0] = (byte) status;
        if (status != ServerPolicyCodec.STACK_DAMAGE_BROKEN && itemHash != 0L && count > 0) {
            HostCallCodec.putLe64(out, 4, itemHash);
            HostCallCodec.putLe32(out, 12, count);
            HostCallCodec.putLe32(out, 16, metaId);
        }
        return ServerPolicyCodec.DAMAGE_STACK_RESP_BYTES;
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_DAMAGE_STACK}. */
    static int hcDamageStack(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.DAMAGE_STACK_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.DAMAGE_STACK_RESP_BYTES
            || out.length < ServerPolicyCodec.DAMAGE_STACK_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (HostCallCodec.getLe32(in, 24) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int amount = HostCallCodec.getLe32(in, 4);
        long keyBits = HostCallCodec.getLe64(in, 8);
        int count = HostCallCodec.getLe32(in, 16);
        int metaId = HostCallCodec.getLe32(in, 20);
        if (amount < 1 || amount > ServerPolicyCodec.STACK_DAMAGE_MAX_AMOUNT
            || keyBits == 0L || count != 1
            || metaId == com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID
            || ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_REFUSED, keyBits, count, metaId);
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_REFUSED, keyBits, count, metaId);
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_REFUSED, keyBits, count, metaId);
        }
        net.minecraft.world.item.Item item = ad.resolveItemByHash(keyBits);
        if (item == null || item == net.minecraft.world.item.Items.AIR) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_REFUSED, keyBits, count, metaId);
        }
        ItemStack built = ad.buildItemStack(item, keyBits, 1, metaId, "DAMAGE_STACK");
        if (built == null || built.isEmpty()) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_REFUSED, keyBits, count, metaId);
        }
        ItemStack copy = built.copy();
        if (!copy.isDamageableItem()) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_UNCHANGED, keyBits, 1, metaId);
        }
        int prevDmg = copy.getDamageValue();
        int safeAmt = (int) Math.min((long) amount, (long) Integer.MAX_VALUE - Math.max(0, prevDmg));
        final boolean[] broke = { false };
        copy.hurtAndBreak(safeAmt, lvl, null, broken -> broke[0] = true);
        if (broke[0] || copy.isEmpty()) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_BROKEN, 0L, 0, 0);
        }
        if (copy.getDamageValue() == prevDmg) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_UNCHANGED, keyBits, 1, metaId);
        }
        int rmeta = copy.getComponentsPatch().isEmpty()
            ? com.marrow.hostcore.ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(copy);
        if (rmeta == com.marrow.hostcore.ComponentInternBridge.META_ID_INVALID) {
            return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_REFUSED, keyBits, 1, metaId);
        }
        return encodeDamageStackResp(out, ServerPolicyCodec.STACK_DAMAGE_DAMAGED, keyBits, 1, rmeta);
    }

    // -------------------------------------------------------------------------
    // WorldWrite.player_sleep_at (#4029)
    // -------------------------------------------------------------------------

    /** Tracked non-bed sleeper started by {@code WorldWrite.player_sleep_at}. */
    record CustomSleep(
        net.minecraft.resources.ResourceKey<Level> dim,
        int x,
        int y,
        int z,
        float height,
        int ownerSlot
    ) {}

    /** Vanilla {@code LivingEntity.setPosToBed(double, BlockPos)} vertical clearance above the surface. */
    static final double CUSTOM_SLEEP_Y_OFFSET = 0.125;

    private static final java.util.concurrent.ConcurrentHashMap<UUID, CustomSleep> CUSTOM_SLEEPERS =
        new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile boolean hasAnyCustomSleeper;

    /** Pure validation for {@code WorldWrite.player_sleep_at} surface height (zero MC {@code <clinit>}). */
    static boolean isValidSleepHeight(float height) {
        return Float.isFinite(height) && height >= 0.0f && height <= ServerPolicyCodec.PLAYER_SLEEP_AT_MAX_HEIGHT;
    }

    /** Computes the exact sleeping Y coordinate matching {@code LivingEntity.setPosToBed(double, BlockPos)}. */
    static double customSleepPosY(int y, float height) {
        return (double) y + (double) height + CUSTOM_SLEEP_Y_OFFSET;
    }

    /** Package-private test hook inserting a tracked custom sleeper without a live {@link MinecraftServer}. */
    static void putCustomSleeperForTest(UUID uuid, CustomSleep entry) {
        if (uuid == null || entry == null) return;
        CUSTOM_SLEEPERS.put(uuid, entry);
        hasAnyCustomSleeper = true;
    }

    /** Package-private test hook checking whether {@code uuid} is currently tracked as a custom sleeper. */
    static boolean hasCustomSleeperForTest(UUID uuid) {
        return uuid != null && CUSTOM_SLEEPERS.containsKey(uuid);
    }

    /** Clears any tracked custom-sleep entry for {@code uuid}. */
    static void clearCustomSleepForPlayer(UUID uuid) {
        if (!hasAnyCustomSleeper || uuid == null) {
            return;
        }
        if (CUSTOM_SLEEPERS.remove(uuid) != null && CUSTOM_SLEEPERS.isEmpty()) {
            hasAnyCustomSleeper = false;
        }
    }

    /** Clears all tracked custom-sleep entries owned by {@code slot} so the next tick wakes them cleanly. */
    static void clearCustomSleepForSlot(int slot) {
        if (!hasAnyCustomSleeper) {
            return;
        }
        CUSTOM_SLEEPERS.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot);
        if (CUSTOM_SLEEPERS.isEmpty()) {
            hasAnyCustomSleeper = false;
        }
    }

    /** Clears all tracked custom-sleep entries (server stop / reset). */
    static void clearAllCustomSleepers() {
        CUSTOM_SLEEPERS.clear();
        hasAnyCustomSleeper = false;
    }

    /**
     * {@code tailFilterReturn} on {@code LivingEntity.checkBedExists()Z} (server-only inside
     * {@code LivingEntity.tick}). Keeps a player put to sleep by {@code WorldWrite.player_sleep_at}
     * asleep while they remain in the same dimension and at the same {@code sleepingPos}.
     */
    public static boolean filterCheckBedExists(boolean orig, net.minecraft.world.entity.LivingEntity entity) {
        if (orig || !hasAnyCustomSleeper || !(entity instanceof ServerPlayer sp)) {
            return orig;
        }
        UUID uuid = sp.getUUID();
        CustomSleep cs = CUSTOM_SLEEPERS.get(uuid);
        if (cs == null) {
            return false;
        }
        ServerLevel sl = sp.level();
        java.util.Optional<BlockPos> opt = sp.getSleepingPos();
        if (sl == null || !sl.dimension().equals(cs.dim()) || opt.isEmpty()) {
            clearCustomSleepForPlayer(uuid);
            return false;
        }
        BlockPos cur = opt.get();
        if (cur.getX() != cs.x() || cur.getY() != cs.y() || cur.getZ() != cs.z()) {
            clearCustomSleepForPlayer(uuid);
            return false;
        }
        return true;
    }

    /**
     * Mirrors {@code Player.tick}'s {@code BedRule.canSleep} wake check for non-bed sleepers
     * (since vanilla only checks it when {@code getInBlockState()} is an {@code AbstractBedBlock}).
     */
    private static void tickCustomSleepers(MinecraftServer srv) {
        if (!hasAnyCustomSleeper || srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return;
        }
        for (Map.Entry<UUID, CustomSleep> entry : CUSTOM_SLEEPERS.entrySet()) {
            UUID uuid = entry.getKey();
            CustomSleep cs = entry.getValue();
            ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
            if (sp == null || sp.isRemoved() || !sp.isAlive() || !sp.isSleeping()) {
                CUSTOM_SLEEPERS.remove(uuid, cs);
                continue;
            }
            ServerLevel sl = sp.level();
            if (sl == null || !sl.dimension().equals(cs.dim())) {
                CUSTOM_SLEEPERS.remove(uuid, cs);
                continue;
            }
            BlockPos pos = new BlockPos(cs.x(), cs.y(), cs.z());
            if (sl.getChunkSource().getChunkNow(cs.x() >> 4, cs.z() >> 4) == null) {
                CUSTOM_SLEEPERS.remove(uuid, cs);
                sp.stopSleepInBed(false, true);
                continue;
            }
            net.minecraft.world.attribute.BedRule rule = sl.environmentAttributes()
                .getValue(net.minecraft.world.attribute.EnvironmentAttributes.BED_RULE, pos);
            if (rule == null || !rule.canSleep(sl)) {
                CUSTOM_SLEEPERS.remove(uuid, cs);
                sp.stopSleepInBed(false, true);
            }
        }
        if (CUSTOM_SLEEPERS.isEmpty()) {
            hasAnyCustomSleeper = false;
        }
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_SLEEP_AT}. */
    static int hcPlayerSleepAt(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_SLEEP_AT_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = (byte) HostCoreRuntime.SLEEP_RESULT_OTHER;
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        float height = Float.intBitsToFloat(HostCallCodec.getLe32(in, 20));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || playerId == 0 || !isValidSleepHeight(height)) {
            return 1;
        }
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.isSpectator() || sp.isSleeping()
            || sp.connection == null || Mc264FakePlayer.isSyntheticPlayer(sp)
            || !(sp instanceof com.marrow.bridge.MarrowPlayerSleepAccess sleepAcc)) {
            return 1;
        }
        ServerLevel sl = sp.level();
        if (sl == null || sl.isOutsideBuildHeight(y)
            || sl.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!Mc264BlockLifecycle.isBedInRange(sp.getX(), sp.getY(), sp.getZ(), pos, null)) {
            out[0] = (byte) HostCoreRuntime.SLEEP_RESULT_TOO_FAR_AWAY;
            return 1;
        }
        BlockPos above = pos.above();
        if (!sl.isOutsideBuildHeight(above.getY()) && sl.getBlockState(above).isSuffocating(sl, above)) {
            out[0] = (byte) HostCoreRuntime.SLEEP_RESULT_OBSTRUCTED;
            return 1;
        }
        net.minecraft.world.attribute.BedRule rule = sl.environmentAttributes()
            .getValue(net.minecraft.world.attribute.EnvironmentAttributes.BED_RULE, pos);
        if (rule == null) {
            return 1;
        }
        if (!rule.canSleep(sl)) {
            out[0] = (byte) Mc264BlockLifecycle.classifySleepResult(
                com.mojang.datafixers.util.Either.left(rule.asProblem()), rule);
            return 1;
        }
        if (!sp.isCreative()) {
            Vec3 c = Vec3.atBottomCenterOf(pos);
            AABB box = new AABB(
                c.x() - 8.0, c.y() - 5.0, c.z() - 8.0,
                c.x() + 8.0, c.y() + 5.0, c.z() + 8.0
            );
            if (!sl.getEntitiesOfClass(
                net.minecraft.world.entity.monster.Monster.class,
                box,
                m -> m.isPreventingPlayerRest(sl, sp)
            ).isEmpty()) {
                out[0] = (byte) HostCoreRuntime.SLEEP_RESULT_NOT_SAFE;
                return 1;
            }
        }
        if (sp.isPassenger()) {
            sp.stopRiding();
        }
        sp.setPos((double) x + 0.5, customSleepPosY(y, height), (double) z + 0.5);
        sp.setPose(net.minecraft.world.entity.Pose.SLEEPING);
        sp.setSleepingPos(pos);
        sp.setDeltaMovement(Vec3.ZERO);
        sp.needsSync = true;
        sleepAcc.marrow$setSleepCounter(0);
        sp.resetStat(net.minecraft.stats.Stats.CUSTOM.get(net.minecraft.stats.Stats.TIME_SINCE_REST));
        sp.awardStat(net.minecraft.stats.Stats.SLEEP_IN_BED);
        sp.connection.teleport(sp.getX(), sp.getY(), sp.getZ(), sp.getYRot(), sp.getXRot());
        CUSTOM_SLEEPERS.put(sp.getUUID(), new CustomSleep(sl.dimension(), x, y, z, height, ownerSlot));
        hasAnyCustomSleeper = true;
        if (!sl.canSleepThroughNights()) {
            sp.sendOverlayMessage(net.minecraft.network.chat.Component.translatable("sleep.not_possible"));
        }
        sl.updateSleepingPlayerList();
        out[0] = (byte) HostCoreRuntime.SLEEP_RESULT_OK;
        return 1;
    }
    private static final Object MAP_CREATE_LOCK = new Object();
    private static int mapCreateTick = Integer.MIN_VALUE;
    private static int mapCreateCountInTick;

    /**
     * Normalizes one packed Minecraft map color byte ({@code (baseId << 2) | brightness}).
     * {@code MapColor.MATERIAL_COLORS} has 64 entries ({@code 0..63}), so {@code (b & 0xFF) >>> 2}
     * is always in range; unassigned slots where {@code baseId != 0} resolves to
     * {@link MapColor#NONE} are clamped to {@code 0} (transparent).
     */
    static byte sanitizeMapColorByte(byte raw) {
        int u = raw & 0xFF;
        int baseId = u >>> 2;
        if (baseId != 0 && MapColor.byId(baseId) == MapColor.NONE) {
            return 0;
        }
        return raw;
    }

    /** Consumes one slot from the per-tick {@code map_create_image} budget ({@code 64}/tick). */
    static boolean tryConsumeMapCreateQuota(int tick) {
        synchronized (MAP_CREATE_LOCK) {
            if (tick != mapCreateTick) {
                mapCreateTick = tick;
                mapCreateCountInTick = 0;
            }
            if (mapCreateCountInTick >= ServerPolicyCodec.MAP_CREATE_IMAGE_MAX_PER_TICK) {
                return false;
            }
            mapCreateCountInTick++;
            return true;
        }
    }

    /** Builds a locked, dirty {@code 128x128} {@link MapItemSavedData} from {@code src[off..off+16384)}. */
    static MapItemSavedData buildLockedMapImage(ResourceKey<Level> dimKey, byte[] src, int off) {
        MapItemSavedData fresh = MapItemSavedData.createFresh(0.0, 0.0, (byte) 0, false, false, dimKey);
        for (int z = 0; z < ServerPolicyCodec.MAP_IMAGE_SIDE; z++) {
            int row = off + z * ServerPolicyCodec.MAP_IMAGE_SIDE;
            for (int x = 0; x < ServerPolicyCodec.MAP_IMAGE_SIDE; x++) {
                fresh.setColor(x, z, sanitizeMapColorByte(src[row + x]));
            }
        }
        MapItemSavedData locked = fresh.locked();
        locked.setDirty();
        return locked;
    }

    /** Creates, locks, and stores a new {@code 128x128} map image in {@code lvl}, returning its ID or {@code -1}. */
    static int createMapImage(ServerLevel lvl, byte[] src, int off, int tick) {
        if (lvl == null || src == null || off < 0 || src.length - off < ServerPolicyCodec.MAP_IMAGE_BYTES) {
            return -1;
        }
        if (!tryConsumeMapCreateQuota(tick)) {
            return -1;
        }
        MapId mapId = lvl.getFreeMapId();
        if (mapId == null || mapId.id() < 0) {
            return -1;
        }
        MapItemSavedData locked = buildLockedMapImage(lvl.dimension(), src, off);
        lvl.setMapData(mapId, locked);
        return mapId.id();
    }

    private static int hcMapCreateImage(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.MAP_CREATE_IMAGE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.MAP_CREATE_IMAGE_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        HostCallCodec.putLe32(out, 0, -1);
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.MAP_CREATE_IMAGE_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.MAP_CREATE_IMAGE_RESP_BYTES;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return ServerPolicyCodec.MAP_CREATE_IMAGE_RESP_BYTES;
        }
        int id = createMapImage(lvl, in, 4, srv.getTickCount());
        HostCallCodec.putLe32(out, 0, id);
        return ServerPolicyCodec.MAP_CREATE_IMAGE_RESP_BYTES;
    }

    private static final Object MAP_OFF_MAP_LOCK = new Object();
    private static final long[] MAP_OFF_MAP_SLOTS = new long[ServerPolicyCodec.MAX_MOD_SLOTS >>> 6];
    private static volatile boolean hasAnyMapOffMapMarker;

    /**
     * {@code redirectInvoke} hook replacing {@code MapItemSavedData.isInsideMap(float, float)}
     * inside {@code MapItemSavedData.playerDecorationTypeAndRotation}. When any mod slot holds
     * {@code WorldWrite.set_map_off_map_marker(true)} on a server level, returns {@code true} so
     * vanilla keeps the normal {@code PLAYER} marker (clamped to the map edge by the caller) and
     * computes its exact rotation via {@code calculateRotation}.
     */
    public static boolean mapPlayerIsInside(float deltaX, float deltaZ, LevelAccessor level) {
        if (hasAnyMapOffMapMarker && level != null && !level.isClientSide()) {
            return true;
        }
        return deltaX >= -63.0f && deltaZ >= -63.0f && deltaX <= 63.0f && deltaZ <= 63.0f;
    }

    /** Returns {@code true} when at least one mod slot holds {@code set_map_off_map_marker(true)}. */
    static boolean hasAnyMapOffMapMarker() {
        return hasAnyMapOffMapMarker;
    }

    private static int hcSetMapOffMapMarker(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.MAP_OFF_MAP_MARKER_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.MAP_OFF_MAP_MARKER_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int keepByte = in[4] & 0xFF;
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || keepByte > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.MAP_OFF_MAP_MARKER_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.MAP_OFF_MAP_MARKER_RESP_BYTES;
        }
        boolean ok = setMapOffMapMarker(ownerSlot, keepByte == 1);
        out[0] = (byte) (ok ? 1 : 0);
        return ServerPolicyCodec.MAP_OFF_MAP_MARKER_RESP_BYTES;
    }

    /** Sets or clears {@code ownerSlot}'s per-slot OR vote for {@code set_map_off_map_marker}. */
    static boolean setMapOffMapMarker(int ownerSlot, boolean keepPlayer) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return false;
        }
        int word = ownerSlot >>> 6;
        long bit = 1L << (ownerSlot & 63);
        synchronized (MAP_OFF_MAP_LOCK) {
            if (keepPlayer) {
                MAP_OFF_MAP_SLOTS[word] |= bit;
                hasAnyMapOffMapMarker = true;
            } else {
                MAP_OFF_MAP_SLOTS[word] &= ~bit;
                hasAnyMapOffMapMarker = anyMapOffMapSlotLocked();
            }
            return true;
        }
    }

    private static boolean anyMapOffMapSlotLocked() {
        for (long w : MAP_OFF_MAP_SLOTS) {
            if (w != 0L) {
                return true;
            }
        }
        return false;
    }

    /**
     * {@code redirectInvoke} hook replacing {@code DimensionType.hasCeiling()} inside
     * {@code MapItem.update}. Returns {@code false} on server levels when {@code level}'s dimension
     * has an active {@code WorldWrite.set_map_scan} override.
     */
    public static boolean mapHasCeiling(DimensionType dimType, Level level) {
        if (!hasAnyMapScanRule || level == null || level.isClientSide()) {
            return dimType.hasCeiling();
        }
        if (effectiveMapScan(level) != 0L) {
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
        if (!hasAnyMapScanRule || level == null || level.isClientSide()) {
            return chunk.getHeight(type, x, z);
        }
        long hit = effectiveMapScan(level);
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
            hasAnyMapScanRule = hasAnyMapScanFor;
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
        hasAnyMapScanRule = true;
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
            case ServerPolicyCodec.SYNC_OP_SET_MAP_SCAN_FOR ->
                hcSetMapScanFor(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_DIMENSION_FLAGS ->
                hcDimensionFlags(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_DIMENSION_IS_DAY ->
                hcDimensionIsDay(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_MAP_INFO ->
                hcMapInfo(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_POI_FIND ->
                hcPoiFind(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SHOULD_TICK_BLOCKS_AT ->
                hcShouldTickBlocksAt(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_DIMENSION_SUN_ANGLE ->
                hcDimensionSunAngle(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_PICK_ITEM ->
                hcBlockPickItem(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_MAP_CREATE_IMAGE ->
                hcMapCreateImage(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_MAP_OFF_MAP_MARKER ->
                hcSetMapOffMapMarker(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_BLOCK_TYPE_INSIDE_EFFECT ->
                Mc264CollisionPolicy.hcSetBlockTypeInsideEffect(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_ITEM_MERGE_RULE ->
                hcSetItemMergeRule(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_RECIPE_FILTER ->
                Mc264RecipeFilter.hcRecipeFilter(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_MENU_SLOT_GET ->
                Mc264ServerMenu.hcPlayerMenuSlotGet(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_USE_STATE ->
                Mc264EntityTraits.syncPlayerUseState(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_SET_RESPAWN ->
                Mc264PlayerOps.syncPlayerSetRespawn(ad != null ? ad.server() : null, ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_OPEN_VANILLA_MENU_AT ->
                Mc264WorldOps.syncOpenVanillaMenuAt(ad != null ? ad.server() : null, ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_BREAK_BLOCK_LATER ->
                Mc264PlayerOps.syncPlayerBreakBlockLater(
                    ad != null ? ad.server() : null, ad, ad != null ? ad.playerOps() : null, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_CHUNK_TICKET_TICKING ->
                Mc264ChunkTickets.hcChunkTicketTicking(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_GAME_EVENT_LISTEN ->
                hcGameEventListen(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_GAME_EVENTS ->
                hcGameEvents(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BOSS_BAR_SET ->
                hcBossBarSet(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BOSS_BAR_SET_PLAYER ->
                hcBossBarSetPlayer(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BOSS_BAR_REMOVE ->
                hcBossBarRemove(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_SET_FOOD_MAX ->
                hcPlayerSetFoodMax(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_SET_HUNGER_RULES_OFF ->
                hcPlayerSetHungerRulesOff(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_SET_EXHAUSTION_SCALE ->
                hcPlayerSetExhaustionScale(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_SET_SPRINT_BLOCKED ->
                hcPlayerSetSprintBlocked(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAY_SOUND_TO_PLAYER ->
                hcPlaySoundToPlayer(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_ANVIL_ADJUST_WEAR ->
                Mc264PickupAnvil.syncAnvilAdjustWear(in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_ANVIL_SET_CONSUME ->
                Mc264PickupAnvil.syncAnvilSetConsume(in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_CONSUME_STACK ->
                Mc264ItemComponents.syncPlayerConsumeStack(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_WAYPOINT_SET ->
                hcWaypointSet(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_WAYPOINT_REMOVE ->
                hcWaypointRemove(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_CONTAINER_UNPACK_LOOT ->
                Mc264PortBeOps.syncContainerUnpackLoot(ad != null ? ad.server() : null, ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_DROP_CONTAINER_STACK ->
                hcDropContainerStack(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_COMMAND_SEND_SUCCESS ->
                Mc264Brigadier.hcCommandSendSuccess(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SYNTH_ACT_LATER ->
                Mc264FakePlayer.hcSyntheticPlayerActLater(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SYNTH_ACT_TAKE ->
                Mc264FakePlayer.hcSyntheticPlayerActTake(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SCHEDULE_BLOCK_TICK ->
                hcScheduleBlockTick(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_RECIPE_CRAFTED ->
                hcPlayerRecipeCrafted(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_OPEN_MERCHANT_MENU ->
                hcOpenMerchantMenu(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_FISHING_SET_BITE ->
                hcFishingSetBite(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_DISPENSE_ITEM ->
                hcDispenseItem(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_DAMAGE_STACK ->
                hcDamageStack(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_TOSS ->
                Mc264FakePlayer.hcPlayerToss(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SCREEN_RETURN_CARRIED ->
                Mc264PlayerOps.hcScreenReturnCarried(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_POSED_SPACE_UPSERT ->
                Mc264PosedSpaceRegistry.hcUpsert(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_POSED_SPACE_UPDATE_POSE ->
                Mc264PosedSpaceRegistry.hcUpdatePose(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_POSED_SPACE_FREE ->
                Mc264PosedSpaceRegistry.hcFree(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_ACT_BLOCK_PROXIED ->
                Mc264ProxiedBlockActs.hcActBlockProxied(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_ACT_BLOCK_PROXIED_TAKE ->
                Mc264ProxiedBlockActs.hcActBlockProxiedTake(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_RELOCATE_BLOCKS_LATER ->
                Mc264BlockRelocate.hcRelocateBlocksLater(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_BLOCK_DATA ->
                Mc264BlockData.hcSetBlockData(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_DATA_GET ->
                Mc264BlockData.hcGetBlockData(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_DATA_REV ->
                Mc264BlockData.hcGetBlockDataRev(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_SLEEP_AT ->
                hcPlayerSleepAt(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_WEAPON_AMMO_RULE ->
                Mc264WeaponAmmoRules.hcWeaponAmmoRule(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_REGION_CLONE ->
                Mc264WorldRegions.hcRegionClone(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_REGION_FILL ->
                Mc264WorldRegions.hcRegionFill(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_REGION_DIFF ->
                Mc264WorldRegions.hcRegionDiff(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_REGION_FIRST_BLOCK ->
                Mc264WorldRegions.hcRegionFirstBlock(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_TICK_HOLD ->
                Mc264WorldRegions.hcTickHold(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_WORLD_SAVE ->
                Mc264WorldRegions.hcWorldSave(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_WORLD_SAVE_STATE ->
                Mc264WorldRegions.hcWorldSaveState(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_REGION_LOADED ->
                Mc264WorldRegions.hcRegionLoaded(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_WORLD_BACKUP_START ->
                Mc264WorldBackup.hcWorldBackupStart(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_WORLD_BACKUP_STATUS ->
                Mc264WorldBackup.hcWorldBackupStatus(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY_PAIR ->
                Mc264EnchantRules.hcEnchantmentDenyPair(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_ENCHANTMENT_DENY ->
                Mc264EnchantRules.hcEnchantmentDeny(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_HAS_ADVANCEMENT ->
                hcPlayerHasAdvancement(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_DRAGON_KILLED_BEFORE ->
                hcDragonKilledBefore(ad, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_SET_PICK_ITEM ->
                hcBlockSetPickItem(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_COMMAND_ARG_ENTITIES ->
                Mc264Brigadier.hcCommandArgEntities(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_SET_WEAR_SCALE ->
                hcPlayerSetWearScale(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_BOAT_FRICTION ->
                hcSetBoatFriction(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_WORLD_WEATHER ->
                hcSetWeather(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_WEATHER_TIMERS ->
                hcWeatherTimers(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_STAT ->
                hcPlayerStat(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SERVER_TICK_STATE ->
                hcServerTickState(ad, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_CHANGE_STATUS ->
                hcBlockChangeStatus(ad, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_STATE_PROP_VALUES ->
                Mc264WorldTelemetry.hcBlockStatePropValues(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SWEEP_PLAYER ->
                hcSweepPlayer(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_KNOWN_MOVEMENT ->
                hcPlayerKnownMovement(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_MOVEMENT_SAMPLE ->
                hcPlayerMovementSample(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_PLAYER_TRACKS_CHUNK ->
                hcPlayerTracksChunk(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_RAYCAST_BLOCK_COLLIDERS ->
                Mc264BlockCollider.hcRaycast(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_BLOCK_COLLIDER_COMPRESSIONS ->
                Mc264BlockCollider.hcCompressions(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_DEATH_EVENT_SET_TEXT ->
                Mc264WorldOps.hcDeathEventSetText(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_PLAYER_DISPLAY_NAME ->
                hcSetPlayerDisplayName(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_RAID_WAVES ->
                Mc264EntityBases.hcSetRaidWaves(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_SET_RANDOM_TICK_RATE ->
                hcSetRandomTickRate(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_RANDOM_TICK_WATCH ->
                hcRandomTickWatch(ad, in, inLen, out, outCap);
            case ServerPolicyCodec.SYNC_OP_MOB_GRIEF_WATCH ->
                hcMobGriefWatch(ad, in, inLen, out, outCap);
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
     * Resolves {@code durationTicks} for {@link ServerPolicyCodec#SYNC_OP_SET_WORLD_WEATHER}, sampling
     * vanilla's {@code WeatherCommand} {@code IntProvider} when {@code durationTicks == 0}.
     */
    static int resolveWeatherDuration(int kind, int durationTicks, net.minecraft.util.RandomSource rng) {
        if (durationTicks > 0) {
            return durationTicks;
        }
        return switch (kind) {
            case ServerPolicyCodec.WEATHER_CLEAR -> ServerLevel.RAIN_DELAY.sample(rng);
            case ServerPolicyCodec.WEATHER_RAIN -> ServerLevel.RAIN_DURATION.sample(rng);
            case ServerPolicyCodec.WEATHER_THUNDER -> ServerLevel.THUNDER_DURATION.sample(rng);
            default -> 0;
        };
    }

    /** Handles {@link ServerPolicyCodec#SYNC_OP_SET_WORLD_WEATHER} (server-thread only, {@code .WorldWrite}). */
    static int hcSetWeather(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.SET_WEATHER_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int kind = in[4] & 0xFF;
        if (in[5] != 0 || in[6] != 0 || in[7] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int durationTicks = HostCallCodec.getLe32(in, 8);
        if (!ServerPolicyCodec.isValidSetWeather(kind, durationTicks)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null || !lvl.canHaveWeather()) {
            return 1;
        }
        int dur = resolveWeatherDuration(kind, durationTicks, lvl.getRandom());
        switch (kind) {
            case ServerPolicyCodec.WEATHER_CLEAR -> srv.setWeatherParameters(dur, 0, false, false);
            case ServerPolicyCodec.WEATHER_RAIN -> srv.setWeatherParameters(0, dur, true, false);
            case ServerPolicyCodec.WEATHER_THUNDER -> srv.setWeatherParameters(0, dur, true, true);
            default -> {
                return 1;
            }
        }
        out[0] = 1;
        return 1;
    }

    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_WEATHER_TIMERS}
     * ({@code dim:i32 -> 1 B absent (0) or 16 B present}). Reads
     * {@link MinecraftServer#getWeatherData()} when {@code dim} is a loaded dimension with
     * {@link ServerLevel#canHaveWeather()}, clamping negative Java {@code int} timers to {@code 0}.
     */
    static int hcWeatherTimers(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.WEATHER_TIMERS_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.WEATHER_TIMERS_RESP_BYTES
            || out.length < ServerPolicyCodec.WEATHER_TIMERS_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null || !lvl.canHaveWeather()) {
            return 1;
        }
        return encodeWeatherTimers(srv.getWeatherData(), out);
    }

    /** Encodes a {@link net.minecraft.world.level.saveddata.WeatherData} snapshot into {@code out}. */
    static int encodeWeatherTimers(net.minecraft.world.level.saveddata.WeatherData wd, byte[] out) {
        if (wd == null) {
            out[0] = 0;
            return 1;
        }
        return encodeWeatherTimersRaw(
            wd.getClearWeatherTime(),
            wd.getRainTime(),
            wd.getThunderTime(),
            wd.isRaining(),
            wd.isThundering(),
            out
        );
    }

    /** Encodes raw weather timer fields into {@code out[0..16)}, clamping negative timers to {@code 0}. */
    static int encodeWeatherTimersRaw(
        int clearTicks, int rainTicks, int thunderTicks, boolean raining, boolean thundering, byte[] out
    ) {
        out[0] = 1;
        out[1] = raining ? (byte) 1 : (byte) 0;
        out[2] = thundering ? (byte) 1 : (byte) 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, Math.max(0, clearTicks));
        HostCallCodec.putLe32(out, 8, Math.max(0, rainTicks));
        HostCallCodec.putLe32(out, 12, Math.max(0, thunderTicks));
        return ServerPolicyCodec.WEATHER_TIMERS_RESP_BYTES;
    }

    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_SERVER_TICK_STATE}
     * ({@code 0 B -> 1 B absent (0) or 8 B present}). Reads
     * {@link MinecraftServer#tickRateManager()} on the server thread while running.
     */
    static int hcServerTickState(Mc264Adapter ad, int inLen, byte[] out, int outCap) {
        if (inLen != ServerPolicyCodec.SERVER_TICK_STATE_REQ_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.SERVER_TICK_STATE_RESP_BYTES
            || out.length < ServerPolicyCodec.SERVER_TICK_STATE_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        return encodeServerTickState(srv.tickRateManager(), out);
    }

    /** Encodes a {@link ServerTickRateManager} snapshot into {@code out}. */
    static int encodeServerTickState(ServerTickRateManager trm, byte[] out) {
        if (trm == null) {
            out[0] = 0;
            return 1;
        }
        return encodeTickRateManager(trm, trm.isSprinting(), out);
    }

    /**
     * Encodes a {@link TickRateManager} snapshot plus {@code sprinting} into {@code out}.
     * Marks {@code stepping} when {@code isSteppingForward() || (frozen && runsNormally)} because
     * {@code TickRateManager.tick()} decrements {@code frozenTicksToRun} to {@code 0} before
     * {@code tickChildren} and {@code on_server_tick} on the final tick of {@code /tick step}.
     */
    static int encodeTickRateManager(TickRateManager trm, boolean sprinting, byte[] out) {
        if (trm == null) {
            out[0] = 0;
            return 1;
        }
        boolean runsNormally = trm.runsNormally();
        boolean frozen = trm.isFrozen();
        boolean stepping = trm.isSteppingForward() || (frozen && runsNormally);
        return encodeServerTickStateRaw(runsNormally, frozen, stepping, sprinting, trm.tickrate(), out);
    }

    /** Encodes raw server tick-state fields into {@code out[0..8)}, or {@code 1 B (0)} for invalid rate. */
    static int encodeServerTickStateRaw(
        boolean runsNormally, boolean frozen, boolean stepping, boolean sprinting, float tickRate, byte[] out
    ) {
        if (!Float.isFinite(tickRate) || tickRate <= 0.0f) {
            out[0] = 0;
            return 1;
        }
        int flags = 0;
        if (runsNormally) flags |= ServerPolicyCodec.SERVER_TICK_FLAG_RUNS_NORMALLY;
        if (frozen) flags |= ServerPolicyCodec.SERVER_TICK_FLAG_FROZEN;
        if (stepping) flags |= ServerPolicyCodec.SERVER_TICK_FLAG_STEPPING;
        if (sprinting) flags |= ServerPolicyCodec.SERVER_TICK_FLAG_SPRINTING;
        out[0] = 1;
        out[1] = (byte) flags;
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, Float.floatToRawIntBits(tickRate));
        return ServerPolicyCodec.SERVER_TICK_STATE_RESP_BYTES;
    }

    /**
     * Common, read-only handler for {@link ServerPolicyCodec#SYNC_OP_BLOCK_CHANGE_STATUS}
     * ({@code 0 B -> 24 B}: {@code latest_seq:u64@0, dropped:u64@8, reset_epoch:u64@16} LE).
     * Reads the atomic producer snapshot from {@link HostCoreRuntime} outside the bounded
     * {@code marrow.block_change_ring} on both client and server sides.
     */
    static int hcBlockChangeStatus(Mc264Adapter ad, int inLen, byte[] out, int outCap) {
        if (inLen != ServerPolicyCodec.BLOCK_CHANGE_STATUS_REQ_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.BLOCK_CHANGE_STATUS_RESP_BYTES
            || out.length < ServerPolicyCodec.BLOCK_CHANGE_STATUS_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        com.marrow.hostcore.HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null) {
            HostCallCodec.putLe64(out, 0, 0L);
            HostCallCodec.putLe64(out, 8, 0L);
            HostCallCodec.putLe64(out, 16, 0L);
            return ServerPolicyCodec.BLOCK_CHANGE_STATUS_RESP_BYTES;
        }
        rt.writeBlockChangeStatus(out, 0);
        return ServerPolicyCodec.BLOCK_CHANGE_STATUS_RESP_BYTES;
    }

    /** Non-loading chunk-presence predicate used by {@link #hasUnloadedSweepChunk}. */
    @FunctionalInterface
    interface ChunkLoadedProbe {
        boolean isLoaded(int cx, int cz);
    }

    /** Returns {@code true} when every component of {@code (dx, dy, dz)} is finite and within {@link ServerPolicyCodec#PLAYER_SWEEP_MAX_DIST}. */
    static boolean isValidSweepDelta(double dx, double dy, double dz) {
        return Double.isFinite(dx) && Double.isFinite(dy) && Double.isFinite(dz)
            && Math.abs(dx) <= ServerPolicyCodec.PLAYER_SWEEP_MAX_DIST
            && Math.abs(dy) <= ServerPolicyCodec.PLAYER_SWEEP_MAX_DIST
            && Math.abs(dz) <= ServerPolicyCodec.PLAYER_SWEEP_MAX_DIST;
    }

    /**
     * Checks every chunk column overlapping {@code expanded} plus vanilla's 1-block
     * {@code BlockCollisions} margin ({@code floor(min - 1e-7) - 1 .. floor(max + 1e-7) + 1}).
     */
    static boolean hasUnloadedSweepChunk(AABB expanded, ChunkLoadedProbe probe) {
        int minCx = ((int) Math.floor(expanded.minX - 1.0E-7) - 1) >> 4;
        int maxCx = ((int) Math.floor(expanded.maxX + 1.0E-7) + 1) >> 4;
        int minCz = ((int) Math.floor(expanded.minZ - 1.0E-7) - 1) >> 4;
        int maxCz = ((int) Math.floor(expanded.maxZ + 1.0E-7) + 1) >> 4;
        for (int cx = minCx; cx <= maxCx; cx++) {
            for (int cz = minCz; cz <= maxCz; cz++) {
                if (!probe.isLoaded(cx, cz)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Computes {@link ServerPolicyCodec} {@code PLAYER_SWEEP_*} flags from requested and clipped deltas. */
    static int computeSweepFlags(
        double reqX, double reqY, double reqZ,
        double gotX, double gotY, double gotZ,
        boolean unloaded, boolean hitBorder
    ) {
        int flags = 0;
        if (gotX != reqX) {
            flags |= reqX > 0.0 ? ServerPolicyCodec.PLAYER_SWEEP_HIT_X_POS : ServerPolicyCodec.PLAYER_SWEEP_HIT_X_NEG;
        }
        if (gotY != reqY) {
            flags |= reqY > 0.0 ? ServerPolicyCodec.PLAYER_SWEEP_HIT_Y_POS : ServerPolicyCodec.PLAYER_SWEEP_HIT_Y_NEG;
        }
        if (gotZ != reqZ) {
            flags |= reqZ > 0.0 ? ServerPolicyCodec.PLAYER_SWEEP_HIT_Z_POS : ServerPolicyCodec.PLAYER_SWEEP_HIT_Z_NEG;
        }
        if (unloaded) {
            flags |= ServerPolicyCodec.PLAYER_SWEEP_FLAG_UNLOADED;
        }
        if (hitBorder) {
            flags |= ServerPolicyCodec.PLAYER_SWEEP_HIT_BORDER;
        }
        return flags;
    }

    /** Encodes a present {@code PlayerSweep} response into {@code out[0..32)}, or {@code 1 B (0)} when non-finite. */
    static int encodePlayerSweep(double dx, double dy, double dz, int flags, byte[] out) {
        if (!Double.isFinite(dx) || !Double.isFinite(dy) || !Double.isFinite(dz)
            || (flags & ~ServerPolicyCodec.PLAYER_SWEEP_FLAG_MASK) != 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        out[1] = 0;
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, flags);
        HostCallCodec.putLe64(out, 8, Double.doubleToRawLongBits(dx));
        HostCallCodec.putLe64(out, 16, Double.doubleToRawLongBits(dy));
        HostCallCodec.putLe64(out, 24, Double.doubleToRawLongBits(dz));
        return ServerPolicyCodec.PLAYER_SWEEP_RESP_BYTES;
    }

    /**
     * Sweeps {@code box} by {@code delta} using vanilla {@link Entity#collideBoundingBox} (no step-up,
     * no entity mutation, no chunk loading). Sets {@link ServerPolicyCodec#PLAYER_SWEEP_FLAG_UNLOADED}
     * if any chunk overlapping the expanded box plus vanilla's 1-block {@code BlockCollisions} margin
     * is absent; unloaded chunks are skipped by {@code Level.getChunkForCollisions} so clipping uses
     * only loaded chunks, hard-colliding entities, and the world border.
     */
    static int sweepPlayerBox(Player player, Level level, AABB box, Vec3 delta, byte[] out) {
        out[0] = 0;
        if (player == null || level == null || box == null || delta == null
            || !Double.isFinite(box.minX) || !Double.isFinite(box.minY) || !Double.isFinite(box.minZ)
            || !Double.isFinite(box.maxX) || !Double.isFinite(box.maxY) || !Double.isFinite(box.maxZ)) {
            return 1;
        }
        AABB expanded = box.expandTowards(delta);
        boolean unloaded = hasUnloadedSweepChunk(
            expanded,
            (cx, cz) -> level.hasChunk(cx, cz) && level.getChunkForCollisions(cx, cz) != null
        );
        if (delta.x == 0.0 && delta.y == 0.0 && delta.z == 0.0) {
            return encodePlayerSweep(0.0, 0.0, 0.0, unloaded ? ServerPolicyCodec.PLAYER_SWEEP_FLAG_UNLOADED : 0, out);
        }
        List<VoxelShape> entityColliders = level.getEntityCollisions(player, expanded);
        Vec3 clipped = Entity.collideBoundingBox(player, delta, box, level, entityColliders);
        boolean hitBorder = false;
        if (clipped.x != delta.x || clipped.z != delta.z) {
            WorldBorder wb = level.getWorldBorder();
            if (wb != null && wb.isInsideCloseToBorder(player, expanded)) {
                Vec3 noBorder = Entity.collideBoundingBox(
                    CollisionContext.of(player), delta, box, level, entityColliders
                );
                hitBorder = noBorder.x != clipped.x || noBorder.z != clipped.z;
            }
        }
        int flags = computeSweepFlags(delta.x, delta.y, delta.z, clipped.x, clipped.y, clipped.z, unloaded, hitBorder);
        return encodePlayerSweep(clipped.x, clipped.y, clipped.z, flags, out);
    }

    /**
     * Common, read-only handler for {@link ServerPolicyCodec#SYNC_OP_SWEEP_PLAYER}
     * ({@code 32 B -> 1 B absent (0) or 32 B present}). Scoped to active {@link ServerPlayer}s in
     * {@code PlayerList} on the server thread, or visible {@link Player}s in {@code ClientLevel} on
     * the client thread.
     */
    static int hcSweepPlayer(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_SWEEP_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_SWEEP_RESP_BYTES
            || out.length < ServerPolicyCodec.PLAYER_SWEEP_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (HostCallCodec.getLe32(in, 4) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        int playerId = HostCallCodec.getLe32(in, 0);
        double dx = Double.longBitsToDouble(HostCallCodec.getLe64(in, 8));
        double dy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double dz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        if (ad == null || playerId == 0 || !isValidSweepDelta(dx, dy, dz)) {
            return 1;
        }
        Player target = null;
        MinecraftServer srv = ad.server();
        if (srv != null && srv.isSameThread()) {
            if (ad.isServerStoppingOrStopped() || !srv.isRunning() || srv.isStopped() || srv.getPlayerList() == null) {
                return 1;
            }
            ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
            if (sp == null || sp.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(sp)) {
                return 1;
            }
            target = sp;
        } else {
            HostCoreRuntime rt = ad.runtime();
            if (rt == null || rt.isDedicatedServer()) {
                return 1;
            }
            target = ad.findClientPlayerOnThread(playerId);
        }
        if (target == null || target.isRemoved()) {
            return 1;
        }
        return sweepPlayerBox(target, target.level(), target.getBoundingBox(), new Vec3(dx, dy, dz), out);
    }

    /** Encodes a {@link ServerPlayer#getKnownMovement()} snapshot into {@code out[0..32)}, or {@code 1 B (0)} when null or non-finite. */
    static int encodePlayerKnownMovement(Vec3 mv, byte[] out) {
        if (mv == null || !Double.isFinite(mv.x) || !Double.isFinite(mv.y) || !Double.isFinite(mv.z)) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        Arrays.fill(out, 1, 8, (byte) 0);
        HostCallCodec.putLe64(out, 8, Double.doubleToRawLongBits(mv.x));
        HostCallCodec.putLe64(out, 16, Double.doubleToRawLongBits(mv.y));
        HostCallCodec.putLe64(out, 24, Double.doubleToRawLongBits(mv.z));
        return ServerPolicyCodec.PLAYER_KNOWN_MOVEMENT_RESP_BYTES;
    }

    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_KNOWN_MOVEMENT}
     * ({@code 4 B -> 1 B absent (0) or 32 B present}). Reads {@link ServerPlayer#getKnownMovement()}
     * in blocks per tick on the server thread for active, non-synthetic players in {@code PlayerList}.
     */
    static int hcPlayerKnownMovement(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_KNOWN_MOVEMENT_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_KNOWN_MOVEMENT_RESP_BYTES
            || out.length < ServerPolicyCodec.PLAYER_KNOWN_MOVEMENT_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        int playerId = HostCallCodec.getLe32(in, 0);
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped() || srv.getPlayerList() == null) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return 1;
        }
        return encodePlayerKnownMovement(sp.getKnownMovement(), out);
    }

    /**
     * Per-player monotonic movement discontinuity counter keyed by player {@link UUID} (never
     * retains {@link ServerPlayer} references). Incremented by {@link #onPlayerTeleport} on every
     * {@code ServerGamePacketListenerImpl.teleport(PositionMoveRotation, Set)} call, which covers
     * same- and cross-dimension teleports, {@code PlayerList.respawn}, server movement corrections
     * (rubber-bands), bed wake-up, and vehicle dismounts. Wraps modulo {@code 2^64}; cleared on
     * {@link #onPlayerLeave(UUID)} and {@link #reset()}.
     */
    private static final ConcurrentHashMap<UUID, java.util.concurrent.atomic.AtomicLong> MOVE_DISCONTINUITIES =
        new ConcurrentHashMap<>();

    /** Increments and returns the unsigned-wrapping discontinuity counter for {@code uuid}. */
    static long recordPlayerMoveDiscontinuity(UUID uuid) {
        if (uuid == null) {
            return 0L;
        }
        java.util.concurrent.atomic.AtomicLong counter = MOVE_DISCONTINUITIES.get(uuid);
        if (counter == null) {
            java.util.concurrent.atomic.AtomicLong created = new java.util.concurrent.atomic.AtomicLong(1L);
            java.util.concurrent.atomic.AtomicLong prev = MOVE_DISCONTINUITIES.putIfAbsent(uuid, created);
            return prev == null ? 1L : prev.incrementAndGet();
        }
        return counter.incrementAndGet();
    }

    /** Returns the current movement discontinuity counter for {@code uuid}, or {@code 0} when unseen. */
    static long playerMoveDiscontinuities(UUID uuid) {
        if (uuid == null) {
            return 0L;
        }
        java.util.concurrent.atomic.AtomicLong counter = MOVE_DISCONTINUITIES.get(uuid);
        return counter == null ? 0L : counter.get();
    }

    /**
     * {@code HEAD} hook on {@code ServerGamePacketListenerImpl.teleport(PositionMoveRotation, Set)}.
     * Zero-allocation after a player's first teleport in a session; ignores synthetic/fake players.
     */
    public static void onPlayerTeleport(ServerGamePacketListenerImpl listener) {
        if (listener == null) {
            return;
        }
        ServerPlayer sp = listener.player;
        if (sp == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return;
        }
        recordPlayerMoveDiscontinuity(sp.getUUID());
        Mc264PosedSpaceRegistry.syncDimensionToPlayerIfActive(sp);
    }

    /**
     * Encodes a {@code PlayerMovementSample} into {@code out[0..48)}, or {@code 1 B (0)} when any
     * pose component is non-finite.
     */
    static int encodePlayerMovementSample(
        int dim, double x, double y, double z, float yaw, float pitch, long discontinuities, byte[] out
    ) {
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        out[1] = 0;
        out[2] = 0;
        out[3] = 0;
        HostCallCodec.putLe32(out, 4, dim);
        HostCallCodec.putLe64(out, 8, Double.doubleToRawLongBits(x));
        HostCallCodec.putLe64(out, 16, Double.doubleToRawLongBits(y));
        HostCallCodec.putLe64(out, 24, Double.doubleToRawLongBits(z));
        HostCallCodec.putLe32(out, 32, Float.floatToRawIntBits(yaw));
        HostCallCodec.putLe32(out, 36, Float.floatToRawIntBits(pitch));
        HostCallCodec.putLe64(out, 40, discontinuities);
        return ServerPolicyCodec.PLAYER_MOVEMENT_SAMPLE_RESP_BYTES;
    }

    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_MOVEMENT_SAMPLE}
     * ({@code 4 B -> 1 B absent (0) or 48 B present}). Reads {@code dim}, live {@link ServerPlayer}
     * pose, and the player's monotonic discontinuity counter in one server-thread snapshot.
     */
    static int hcPlayerMovementSample(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_MOVEMENT_SAMPLE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_MOVEMENT_SAMPLE_RESP_BYTES
            || out.length < ServerPolicyCodec.PLAYER_MOVEMENT_SAMPLE_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        int playerId = HostCallCodec.getLe32(in, 0);
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped() || srv.getPlayerList() == null) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || sp.level() == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return 1;
        }
        int dim = Mc264Adapter.dimensionId(sp.level());
        long disc = playerMoveDiscontinuities(sp.getUUID());
        return encodePlayerMovementSample(dim, sp.getX(), sp.getY(), sp.getZ(), sp.getYRot(), sp.getXRot(), disc, out);
    }

    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_TRACKS_CHUNK}
     * ({@code 16 B -> 1 B bool}). Matches {@code Net.send_tracking} and the integrated-server owner
     * check via {@link Mc264Adapter#isPlayerTrackingChunk} without loading chunks, allocating a
     * recipient list, or sending packets.
     */
    static int hcPlayerTracksChunk(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_TRACKS_CHUNK_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_TRACKS_CHUNK_RESP_BYTES
            || out.length < ServerPolicyCodec.PLAYER_TRACKS_CHUNK_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        int playerId = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int cx = HostCallCodec.getLe32(in, 8);
        int cz = HostCallCodec.getLe32(in, 12);
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped() || srv.getPlayerList() == null) {
            return 1;
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (Mc264Adapter.isPlayerTrackingChunk(lvl, sp, cx, cz)) {
            out[0] = 1;
        }
        return 1;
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
        wearTagMembersCache = null;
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

    // =========================================================================
    // #1485: player_set_food_max & player_set_hunger_rules_off
    // =========================================================================

    /** Returns the effective server-side maximum food level for {@code sp} ({@code 20} when unset). */
    public static int effectiveFoodMax(ServerPlayer sp) {
        if (!hasAnyFoodMax || sp == null) {
            return ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
        return effectiveFoodMax(sp.getUUID());
    }

    /** Returns the effective server-side maximum food level for {@code uuid} ({@code 20} when unset). */
    static int effectiveFoodMax(UUID uuid) {
        if (!hasAnyFoodMax || uuid == null) {
            return ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
        Integer v = foodMaxSnapshot.get(uuid);
        return v != null ? v.intValue() : ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
    }

    /** Returns the OR-combined disabled {@code HUNGER_RULE_*} mask for {@code uuid} ({@code 0} when unset). */
    static int effectiveHungerRulesOff(UUID uuid) {
        if (!hasAnyHungerRulesOff || uuid == null) {
            return 0;
        }
        Integer v = hungerRulesSnapshot.get(uuid);
        return v != null ? v.intValue() : 0;
    }

    /** Returns the current client-side synced {@code food_max} ({@code 20} when unset). */
    static int clientFoodMax() {
        return clientFoodMax;
    }

    /** Returns {@code true} when any server-side or client-side {@code food_max} override is active. */
    static boolean hasAnyFoodMaxOrClient() {
        return hasAnyFoodMaxOrClient;
    }

    /** Returns {@code true} when any server-side {@code hunger_rules_off} override is active. */
    static boolean hasAnyHungerRulesOff() {
        return hasAnyHungerRulesOff;
    }

    /** Resolves the effective {@code food_max} for {@code fd} (single volatile read when idle). */
    static int foodMaxFor(net.minecraft.world.food.FoodData fd) {
        if (!hasAnyFoodMaxOrClient || fd == null) {
            return ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
        if (hasAnyFoodMax) {
            synchronized (FOOD_LOCK) {
                Integer v = FOOD_DATA_MAX.get(fd);
                if (v != null) {
                    return v.intValue();
                }
            }
        }
        int cm = clientFoodMax;
        if (cm != ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT) {
            if (!hasAnyFoodMax) {
                // Pure remote client: no server-side players share this JVM.
                return cm;
            }
            java.lang.ref.WeakReference<net.minecraft.world.food.FoodData> ref = clientLocalFoodData;
            if (ref != null && ref.get() == fd) {
                return cm;
            }
        }
        return ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
    }

    private static int foodMaxForPlayer(
        net.minecraft.world.entity.player.Player player,
        net.minecraft.world.food.FoodData fd
    ) {
        if (player instanceof ServerPlayer sp) {
            int max = effectiveFoodMax(sp.getUUID());
            bindServerFoodData(fd, max);
            return max;
        }
        if (player != null && player.level() != null && player.level().isClientSide() && player.isLocalPlayer()) {
            if (fd != null) {
                java.lang.ref.WeakReference<net.minecraft.world.food.FoodData> ref = clientLocalFoodData;
                if (ref == null || ref.get() != fd) {
                    clientLocalFoodData = new java.lang.ref.WeakReference<>(fd);
                }
            }
            return clientFoodMax;
        }
        return foodMaxFor(fd);
    }

    private static void bindServerFoodData(net.minecraft.world.food.FoodData fd, int effMax) {
        if (fd == null) {
            return;
        }
        synchronized (FOOD_LOCK) {
            if (effMax == ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT) {
                FOOD_DATA_MAX.remove(fd);
            } else {
                Integer cur = FOOD_DATA_MAX.get(fd);
                if (cur == null || cur.intValue() != effMax) {
                    FOOD_DATA_MAX.put(fd, Integer.valueOf(effMax));
                }
            }
        }
    }

    /** {@code redirectInvoke} on {@code Math.clamp(JII)I} inside {@code FoodData.add(int, float)}. */
    public static int clampFoodAdd(long value, int min, int defMax, net.minecraft.world.food.FoodData self) {
        if (!hasAnyFoodMaxOrClient) {
            return Math.clamp(value, min, defMax);
        }
        return Math.clamp(value, min, foodMaxFor(self));
    }

    /** {@code tailFilterReturn} on {@code FoodData.needsFood()Z}. */
    public static boolean filterNeedsFood(boolean vanilla, net.minecraft.world.food.FoodData self) {
        if (!hasAnyFoodMaxOrClient || self == null) {
            return vanilla;
        }
        return self.getFoodLevel() < foodMaxFor(self);
    }

    /** {@code redirectInvoke} on {@code FoodData.needsFood()Z} inside {@code Player.canEat(boolean)}. */
    public static boolean playerNeedsFood(
        net.minecraft.world.food.FoodData fd,
        net.minecraft.world.entity.player.Player player
    ) {
        if (!hasAnyFoodMaxOrClient || fd == null) {
            return fd != null && fd.needsFood();
        }
        return fd.getFoodLevel() < foodMaxForPlayer(player, fd);
    }

    /**
     * {@code redirectInvoke} on {@code FoodData.getFoodLevel()I} inside {@code Hud.extractFood}.
     * Scales {@code foodLevel / max} onto the 10 vanilla hunger icons ({@code 0..20}) so {@code 0}
     * is empty, {@code >= max} is full ({@code 20}), and {@code 1..max-1} stays in {@code 1..19}.
     */
    public static int hudFoodLevel(
        net.minecraft.world.food.FoodData fd,
        net.minecraft.world.entity.player.Player player
    ) {
        int raw = fd.getFoodLevel();
        if (!hasAnyFoodMaxOrClient) {
            return raw;
        }
        return scaleFoodForHud(raw, foodMaxForPlayer(player, fd));
    }

    /** Scales {@code foodLevel} out of {@code foodMax} to vanilla's {@code 0..20} 10-icon range. */
    static int scaleFoodForHud(int foodLevel, int foodMax) {
        if (foodMax == ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT || foodMax <= 0) {
            return foodLevel;
        }
        if (foodLevel <= 0) {
            return 0;
        }
        if (foodLevel >= foodMax) {
            return ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
        long scaled = ((long) foodLevel * 20L + (foodMax / 2L)) / foodMax;
        if (scaled < 1L) return 1;
        if (scaled > 19L) return 19;
        return (int) scaled;
    }

    /** {@code HEAD} hook on {@code FoodData.tick(ServerPlayer)} to keep respawned {@code FoodData} instances bound. */
    public static void onFoodDataTick(net.minecraft.world.food.FoodData self, ServerPlayer sp) {
        if (!hasAnyFoodMax || self == null || sp == null) {
            return;
        }
        int max = effectiveFoodMax(sp.getUUID());
        if (max != ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT) {
            bindServerFoodData(self, max);
        }
    }

    /** Returns {@code true} when {@link ServerPolicyCodec#HUNGER_RULE_DRAIN} is disabled for {@code sp}. */
    public static boolean isHungerDrainOff(ServerPlayer sp) {
        return hasAnyHungerRulesOff && sp != null
            && (effectiveHungerRulesOff(sp.getUUID()) & ServerPolicyCodec.HUNGER_RULE_DRAIN) != 0;
    }

    /** {@code redirectInvoke} on {@code Boolean.booleanValue()Z} (natural regen gamerule) inside {@code FoodData.tick}. */
    public static boolean allowNaturalHungerHeal(Boolean ruleValue, ServerPlayer sp) {
        if (ruleValue == null || !ruleValue.booleanValue()) {
            return false;
        }
        if (!hasAnyHungerRulesOff || sp == null) {
            return true;
        }
        return (effectiveHungerRulesOff(sp.getUUID()) & ServerPolicyCodec.HUNGER_RULE_HEAL) == 0;
    }

    /** Returns {@code true} when {@link ServerPolicyCodec#HUNGER_RULE_STARVE} is disabled for {@code sp}. */
    public static boolean isHungerStarveOff(ServerPlayer sp) {
        return hasAnyHungerRulesOff && sp != null
            && (effectiveHungerRulesOff(sp.getUUID()) & ServerPolicyCodec.HUNGER_RULE_STARVE) != 0;
    }

    /** {@code headVeto} on {@code ServerPlayer.tickRegeneration()V}: skips Peaceful healing and food/saturation refill when {@link ServerPolicyCodec#HUNGER_RULE_PEACEFUL} is set (#1862). */
    public static boolean isHungerPeacefulOff(ServerPlayer sp) {
        return hasAnyHungerRulesOff && sp != null
            && (effectiveHungerRulesOff(sp.getUUID()) & ServerPolicyCodec.HUNGER_RULE_PEACEFUL) != 0;
    }

    /** Encodes a 12-byte {@link HostCallCodec#MBS1_PLAYER_FOOD_MAX} S2C frame. */
    static byte[] encodeFoodMaxFrame(int foodMax) {
        byte[] b = new byte[HostCallCodec.MBS1_PLAYER_FOOD_MAX_BYTES];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        b[4] = (byte) HostCallCodec.MBS1_VERSION;
        b[5] = (byte) (HostCallCodec.MBS1_VERSION >>> 8);
        b[6] = (byte) HostCallCodec.MBS1_PLAYER_FOOD_MAX;
        b[7] = (byte) (HostCallCodec.MBS1_PLAYER_FOOD_MAX >>> 8);
        HostCallCodec.putLe32(b, 8, foodMax);
        return b;
    }

    /** Validates and applies an inbound {@link HostCallCodec#MBS1_PLAYER_FOOD_MAX} S2C frame on the client. */
    public static boolean onClientFoodMaxFrame(byte[] data) {
        if (data == null || data.length != HostCallCodec.MBS1_PLAYER_FOOD_MAX_BYTES) {
            return false;
        }
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_PLAYER_FOOD_MAX) {
            return false;
        }
        int max = HostCallCodec.getLe32(data, 8);
        if (!ServerPolicyCodec.isValidPlayerFoodMax(max)) {
            return false;
        }
        setClientFoodMax(max);
        return true;
    }

    static void setClientFoodMax(int max) {
        synchronized (FOOD_LOCK) {
            clientFoodMax = max;
            if (max == ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT) {
                clientLocalFoodData = null;
            }
            hasAnyFoodMaxOrClient = hasAnyFoodMax || clientFoodMax != ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
    }

    /** Resets client-side synced {@code food_max} back to {@code 20} (disconnect, world leave, rollback, uninstall). */
    public static void resetRemoteClient() {
        setClientFoodMax(ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT);
        clientSprintBlocked = false;
        clearRemoteBoatFriction();
        clearRemoteBlockPickItems();
    }

    /** Sends {@code player}'s active {@code food_max} when syncing initial {@code MBS1} state (no-op at {@code 20}). */
    static void syncFoodMaxToPlayer(ServerPlayer player) {
        if (!hasAnyFoodMax || player == null) {
            return;
        }
        int max = effectiveFoodMax(player.getUUID());
        if (max != ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT) {
            syncFoodMaxToClient(player, max);
        }
    }

    private static void syncFoodMaxToClient(ServerPlayer sp, int effMax) {
        if (sp == null) {
            return;
        }
        MinecraftServer srv = sp.level() != null ? sp.level().getServer() : null;
        if (srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
            setClientFoodMax(effMax);
            return;
        }
        if (sp.connection != null && Mc264Adapter.isConfirmedMarrowScreenClient(sp)) {
            Mc264CollisionPolicy.sendOne(sp, encodeFoodMaxFrame(effMax));
        }
    }

    /** Clamps {@code sp}'s food and saturation down to {@code newMax}, updates binding, and syncs to client. */
    static void applyFoodMaxToPlayer(ServerPlayer sp, int newMax, boolean syncMax) {
        if (sp == null || sp.isRemoved()) {
            return;
        }
        net.minecraft.world.food.FoodData fd = sp.getFoodData();
        boolean clamped = false;
        if (fd != null) {
            bindServerFoodData(fd, newMax);
            if (fd.getFoodLevel() > newMax) {
                fd.setFoodLevel(newMax);
                clamped = true;
            }
            if (fd.getSaturationLevel() > (float) newMax) {
                fd.setSaturation((float) newMax);
                clamped = true;
            }
        }
        if (syncMax) {
            syncFoodMaxToClient(sp, newMax);
        }
        if (clamped && sp.connection != null) {
            sp.connection.send(new net.minecraft.network.protocol.game.ClientboundSetHealthPacket(
                sp.getHealth(), fd.getFoodLevel(), fd.getSaturationLevel()));
        }
    }

    private static void applyFoodMaxChanges(MinecraftServer srv, Map<UUID, Integer> changed) {
        if (srv == null || changed == null || changed.isEmpty() || srv.getPlayerList() == null) {
            return;
        }
        for (Map.Entry<UUID, Integer> e : changed.entrySet()) {
            ServerPlayer sp = srv.getPlayerList().getPlayer(e.getKey());
            if (sp != null && !sp.isRemoved()) {
                int curEff = effectiveFoodMax(e.getKey());
                applyFoodMaxToPlayer(sp, curEff, true);
            }
        }
    }

    private static int hcPlayerSetFoodMax(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_FOOD_MAX_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        int max = HostCallCodec.getLe32(in, 8);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidPlayerFoodMax(max)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        int prevEff = effectiveFoodMax(sp.getUUID());
        int newEff = setPlayerFoodMax(sp.getUUID(), ownerSlot, max);
        applyFoodMaxToPlayer(sp, newEff, newEff != prevEff);
        out[0] = 1;
        return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
    }

    private static int hcPlayerSetHungerRulesOff(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_HUNGER_RULES_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        int mask = HostCallCodec.getLe32(in, 8);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || (mask & ~ServerPolicyCodec.HUNGER_RULES_MASK) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        setPlayerHungerRulesOff(sp.getUUID(), ownerSlot, mask);
        out[0] = 1;
        return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
    }

    /**
     * Updates {@code ownerSlot}'s {@code food_max} override for {@code uuid} ({@code 20} removes it)
     * and returns the new effective max (highest active slot override, or {@code 20} when none).
     */
    static int setPlayerFoodMax(UUID uuid, int ownerSlot, int max) {
        if (uuid == null || ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidPlayerFoodMax(max)) {
            return ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
        synchronized (FOOD_LOCK) {
            Map<Integer, Integer> bySlot = FOOD_MAX_BY_PLAYER.get(uuid);
            Integer slotKey = Integer.valueOf(ownerSlot);
            boolean dirty = false;
            if (max == ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT) {
                if (bySlot != null && bySlot.remove(slotKey) != null) {
                    if (bySlot.isEmpty()) {
                        FOOD_MAX_BY_PLAYER.remove(uuid);
                    }
                    dirty = true;
                }
            } else {
                if (bySlot == null) {
                    bySlot = new HashMap<>(2);
                    FOOD_MAX_BY_PLAYER.put(uuid, bySlot);
                }
                Integer prev = bySlot.put(slotKey, Integer.valueOf(max));
                dirty = prev == null || prev.intValue() != max;
            }
            if (dirty) {
                publishFoodMaxSnapshotLocked();
            }
            Integer eff = foodMaxSnapshot.get(uuid);
            return eff != null ? eff.intValue() : ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
    }

    /**
     * Updates {@code ownerSlot}'s disabled {@code HUNGER_RULE_*} mask for {@code uuid} ({@code 0}
     * removes it) and returns the new OR-combined effective mask.
     */
    static int setPlayerHungerRulesOff(UUID uuid, int ownerSlot, int mask) {
        if (uuid == null || ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || (mask & ~ServerPolicyCodec.HUNGER_RULES_MASK) != 0) {
            return 0;
        }
        synchronized (FOOD_LOCK) {
            Map<Integer, Integer> bySlot = HUNGER_RULES_BY_PLAYER.get(uuid);
            Integer slotKey = Integer.valueOf(ownerSlot);
            boolean dirty = false;
            if (mask == 0) {
                if (bySlot != null && bySlot.remove(slotKey) != null) {
                    if (bySlot.isEmpty()) {
                        HUNGER_RULES_BY_PLAYER.remove(uuid);
                    }
                    dirty = true;
                }
            } else {
                if (bySlot == null) {
                    bySlot = new HashMap<>(2);
                    HUNGER_RULES_BY_PLAYER.put(uuid, bySlot);
                }
                Integer prev = bySlot.put(slotKey, Integer.valueOf(mask));
                dirty = prev == null || prev.intValue() != mask;
            }
            if (dirty) {
                publishHungerRulesSnapshotLocked();
            }
            Integer eff = hungerRulesSnapshot.get(uuid);
            return eff != null ? eff.intValue() : 0;
        }
    }

    private static int resolveHighestFoodMax(Map<Integer, Integer> bySlot) {
        if (bySlot == null || bySlot.isEmpty()) {
            return ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
        int best = Integer.MIN_VALUE;
        for (Integer v : bySlot.values()) {
            if (v.intValue() > best) {
                best = v.intValue();
            }
        }
        return best;
    }

    private static void publishFoodMaxSnapshotLocked() {
        if (FOOD_MAX_BY_PLAYER.isEmpty()) {
            foodMaxSnapshot = Map.of();
            FOOD_DATA_MAX.clear();
            hasAnyFoodMax = false;
            hasAnyFoodMaxOrClient = clientFoodMax != ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
            return;
        }
        Map<UUID, Integer> next = new HashMap<>(FOOD_MAX_BY_PLAYER.size() * 2);
        for (Map.Entry<UUID, Map<Integer, Integer>> e : FOOD_MAX_BY_PLAYER.entrySet()) {
            next.put(e.getKey(), Integer.valueOf(resolveHighestFoodMax(e.getValue())));
        }
        foodMaxSnapshot = Map.copyOf(next);
        hasAnyFoodMax = true;
        hasAnyFoodMaxOrClient = true;
    }

    private static void publishHungerRulesSnapshotLocked() {
        if (HUNGER_RULES_BY_PLAYER.isEmpty()) {
            hungerRulesSnapshot = Map.of();
            hasAnyHungerRulesOff = false;
            return;
        }
        Map<UUID, Integer> next = new HashMap<>(HUNGER_RULES_BY_PLAYER.size() * 2);
        for (Map.Entry<UUID, Map<Integer, Integer>> e : HUNGER_RULES_BY_PLAYER.entrySet()) {
            int orMask = 0;
            for (Integer v : e.getValue().values()) {
                orMask |= v.intValue();
            }
            if (orMask != 0) {
                next.put(e.getKey(), Integer.valueOf(orMask));
            }
        }
        hungerRulesSnapshot = next.isEmpty() ? Map.of() : Map.copyOf(next);
        hasAnyHungerRulesOff = !next.isEmpty();
    }

    private static int hcPlayerSetExhaustionScale(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_EXHAUSTION_SCALE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        float scale = Float.intBitsToFloat(HostCallCodec.getLe32(in, 8));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidExhaustionScale(scale)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        setPlayerExhaustionScale(sp.getUUID(), ownerSlot, scale);
        out[0] = 1;
        return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
    }

    /**
     * Updates {@code ownerSlot}'s exhaustion scale for {@code uuid} ({@code 1.0f} removes it)
     * and returns the new multiplied effective scale clamped to {@code 0.0..=10000.0}.
     */
    static float setPlayerExhaustionScale(UUID uuid, int ownerSlot, float scale) {
        if (uuid == null || ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidExhaustionScale(scale)) {
            return 1.0f;
        }
        float norm = scale == 0.0f ? 0.0f : scale;
        synchronized (FOOD_LOCK) {
            Map<Integer, Float> bySlot = EXHAUSTION_SCALE_BY_PLAYER.get(uuid);
            Integer slotKey = Integer.valueOf(ownerSlot);
            boolean dirty = false;
            if (norm == 1.0f) {
                if (bySlot != null && bySlot.remove(slotKey) != null) {
                    if (bySlot.isEmpty()) {
                        EXHAUSTION_SCALE_BY_PLAYER.remove(uuid);
                    }
                    dirty = true;
                }
            } else {
                if (bySlot == null) {
                    bySlot = new HashMap<>(2);
                    EXHAUSTION_SCALE_BY_PLAYER.put(uuid, bySlot);
                }
                Float prev = bySlot.put(slotKey, Float.valueOf(norm));
                dirty = prev == null || Float.floatToRawIntBits(prev.floatValue()) != Float.floatToRawIntBits(norm);
            }
            if (dirty) {
                publishExhaustionScaleSnapshotLocked();
            }
            Float eff = exhaustionScaleSnapshot.get(uuid);
            return eff != null ? eff.floatValue() : 1.0f;
        }
    }

    /** Returns the effective multiplied exhaustion scale for {@code uuid} ({@code 1.0f} when unset). */
    static float effectiveExhaustionScale(UUID uuid) {
        if (!hasAnyExhaustionScale || uuid == null) {
            return 1.0f;
        }
        Float eff = exhaustionScaleSnapshot.get(uuid);
        return eff != null ? eff.floatValue() : 1.0f;
    }

    /** Scales {@code amount} by {@code uuid}'s effective exhaustion scale, guarding overflow. */
    static float scaleExhaustionFor(UUID uuid, float amount) {
        if (!hasAnyExhaustionScale || uuid == null || !Float.isFinite(amount) || amount == 0.0f) {
            return amount;
        }
        Float eff = exhaustionScaleSnapshot.get(uuid);
        if (eff == null) {
            return amount;
        }
        double prod = (double) amount * (double) eff.floatValue();
        if (prod == 0.0) {
            return 0.0f;
        }
        if (prod >= Float.MAX_VALUE) {
            return Float.MAX_VALUE;
        }
        if (prod <= -Float.MAX_VALUE) {
            return -Float.MAX_VALUE;
        }
        return (float) prod;
    }

    /**
     * {@code Player.causeFoodExhaustion(float)} redirect for {@code FoodData.addExhaustion(float)}.
     * Server-only; single {@code volatile boolean} read with zero allocation when idle.
     */
    public static void addScaledExhaustion(
        net.minecraft.world.food.FoodData foodData,
        float amount,
        net.minecraft.world.entity.player.Player player
    ) {
        if (foodData == null) {
            return;
        }
        if (!hasAnyExhaustionScale || !(player instanceof ServerPlayer sp) || amount == 0.0f) {
            foodData.addExhaustion(amount);
            return;
        }
        float scaled = scaleExhaustionFor(sp.getUUID(), amount);
        if (scaled != 0.0f) {
            foodData.addExhaustion(scaled);
        }
    }

    private static void publishExhaustionScaleSnapshotLocked() {
        if (EXHAUSTION_SCALE_BY_PLAYER.isEmpty()) {
            exhaustionScaleSnapshot = Map.of();
            hasAnyExhaustionScale = false;
            return;
        }
        Map<UUID, Float> next = new HashMap<>(EXHAUSTION_SCALE_BY_PLAYER.size() * 2);
        for (Map.Entry<UUID, Map<Integer, Float>> e : EXHAUSTION_SCALE_BY_PLAYER.entrySet()) {
            double prod = 1.0;
            for (Float v : e.getValue().values()) {
                float fv = v.floatValue();
                if (fv == 0.0f) {
                    prod = 0.0;
                    break;
                }
                prod *= (double) fv;
                if (prod > ServerPolicyCodec.PLAYER_EXHAUSTION_SCALE_MAX_EFFECTIVE) {
                    // Keep multiplying in case a later slot sets 0.0f or < 1.0f, but cap against Infinity.
                    prod = Math.min(prod, 1.0e300);
                }
            }
            if (prod < 0.0 || Double.isNaN(prod)) {
                prod = 0.0;
            } else if (prod > ServerPolicyCodec.PLAYER_EXHAUSTION_SCALE_MAX_EFFECTIVE) {
                prod = ServerPolicyCodec.PLAYER_EXHAUSTION_SCALE_MAX_EFFECTIVE;
            }
            float eff = (float) prod;
            if (eff != 1.0f) {
                next.put(e.getKey(), Float.valueOf(eff));
            }
        }
        exhaustionScaleSnapshot = next.isEmpty() ? Map.of() : Map.copyOf(next);
        hasAnyExhaustionScale = !next.isEmpty();
    }

    // =========================================================================
    // #1631: per-(UUID, ownerSlot, items) item durability wear-scale rules
    // =========================================================================

    private static final Object WEAR_LOCK = new Object();
    private static final int MAX_WEAR_ITEM_HASH_CACHE = 16_384;
    private static final Map<UUID, Map<Integer, Map<Long, Float>>> WEAR_RULES_BY_PLAYER = new HashMap<>();
    private static int wearRuleCountGlobal;
    private static volatile Map<UUID, WearSlotRules[]> wearSnapshot = Map.of();
    private static volatile boolean hasAnyWearScale;
    private static volatile Map<Long, long[]> wearTagMembersCache;
    private static final java.util.concurrent.ConcurrentHashMap<net.minecraft.world.item.Item, Long> WEAR_ITEM_HASH_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();

    private record WearSlotRules(long[] keys, float[] scales, boolean hasWildcard, float wildcardScale) {}

    /** Clears all wear-scale rules and cached tag memberships. */
    private static void clearAllWearScales() {
        synchronized (WEAR_LOCK) {
            WEAR_RULES_BY_PLAYER.clear();
            wearRuleCountGlobal = 0;
            wearSnapshot = Map.of();
            hasAnyWearScale = false;
        }
        wearTagMembersCache = null;
        WEAR_ITEM_HASH_CACHE.clear();
    }

    private static int hcPlayerSetWearScale(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_WEAR_SCALE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        long items = HostCallCodec.getLe64(in, 8);
        float scale = Float.intBitsToFloat(HostCallCodec.getLe32(in, 16));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidWearScale(scale)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        out[0] = setPlayerWearScale(sp.getUUID(), ownerSlot, items, scale) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
    }

    /**
     * Sets or removes ({@code scale == 1.0f}) {@code ownerSlot}'s wear-scale rule for {@code (uuid, items)}.
     * Returns {@code false} when the per-{@code (slot, player)} ({@code 16}) or global ({@code 2048}) cap is full.
     */
    static boolean setPlayerWearScale(UUID uuid, int ownerSlot, long items, float scale) {
        if (uuid == null || ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidWearScale(scale)) {
            return false;
        }
        float norm = scale == 0.0f ? 0.0f : scale;
        synchronized (WEAR_LOCK) {
            Integer slotKey = Integer.valueOf(ownerSlot);
            Long itemKey = Long.valueOf(items);
            Map<Integer, Map<Long, Float>> bySlot = WEAR_RULES_BY_PLAYER.get(uuid);
            Map<Long, Float> rules = bySlot != null ? bySlot.get(slotKey) : null;
            if (norm == 1.0f) {
                if (rules != null && rules.remove(itemKey) != null) {
                    wearRuleCountGlobal--;
                    if (rules.isEmpty()) {
                        bySlot.remove(slotKey);
                        if (bySlot.isEmpty()) {
                            WEAR_RULES_BY_PLAYER.remove(uuid);
                        }
                    }
                    publishWearSnapshotLocked();
                }
                return true;
            }
            boolean exists = rules != null && rules.containsKey(itemKey);
            if (!exists) {
                if ((rules != null && rules.size() >= ServerPolicyCodec.PLAYER_WEAR_SCALE_MAX_PER_SLOT_PLAYER)
                    || wearRuleCountGlobal >= ServerPolicyCodec.PLAYER_WEAR_SCALE_MAX_GLOBAL) {
                    return false;
                }
                if (bySlot == null) {
                    bySlot = new HashMap<>(2);
                    WEAR_RULES_BY_PLAYER.put(uuid, bySlot);
                }
                if (rules == null) {
                    rules = new HashMap<>(4);
                    bySlot.put(slotKey, rules);
                }
                rules.put(itemKey, Float.valueOf(norm));
                wearRuleCountGlobal++;
                publishWearSnapshotLocked();
                return true;
            }
            Float prev = rules.put(itemKey, Float.valueOf(norm));
            if (prev == null || Float.floatToRawIntBits(prev.floatValue()) != Float.floatToRawIntBits(norm)) {
                publishWearSnapshotLocked();
            }
            return true;
        }
    }

    static int wearRuleCount() {
        synchronized (WEAR_LOCK) {
            return wearRuleCountGlobal;
        }
    }

    private static void publishWearSnapshotLocked() {
        if (WEAR_RULES_BY_PLAYER.isEmpty()) {
            wearSnapshot = Map.of();
            hasAnyWearScale = false;
            return;
        }
        Map<UUID, WearSlotRules[]> next = new HashMap<>(WEAR_RULES_BY_PLAYER.size() * 2);
        for (Map.Entry<UUID, Map<Integer, Map<Long, Float>>> pe : WEAR_RULES_BY_PLAYER.entrySet()) {
            Map<Integer, Map<Long, Float>> bySlot = pe.getValue();
            WearSlotRules[] arr = new WearSlotRules[bySlot.size()];
            int si = 0;
            for (Map<Long, Float> rules : bySlot.values()) {
                boolean hasWild = false;
                float wild = 1.0f;
                int nonZero = 0;
                for (Map.Entry<Long, Float> re : rules.entrySet()) {
                    if (re.getKey().longValue() == 0L) {
                        hasWild = true;
                        wild = re.getValue().floatValue();
                    } else {
                        nonZero++;
                    }
                }
                long[] keys = new long[nonZero];
                float[] scales = new float[nonZero];
                int ki = 0;
                for (Map.Entry<Long, Float> re : rules.entrySet()) {
                    long k = re.getKey().longValue();
                    if (k != 0L) {
                        keys[ki] = k;
                        scales[ki] = re.getValue().floatValue();
                        ki++;
                    }
                }
                arr[si++] = new WearSlotRules(keys, scales, hasWild, wild);
            }
            next.put(pe.getKey(), arr);
        }
        wearSnapshot = Map.copyOf(next);
        hasAnyWearScale = true;
    }

    private static Map<Long, long[]> currentWearTagMembers() {
        Map<Long, long[]> cached = wearTagMembersCache;
        if (cached != null) {
            return cached;
        }
        Map<Long, long[]> raw = Mc264BlockOps.collectRegistryTags(BuiltInRegistries.ITEM, null);
        if (raw == null) {
            return Map.of();
        }
        if (raw.isEmpty()) {
            wearTagMembersCache = Map.of();
            return Map.of();
        }
        Map<Long, long[]> sorted = new HashMap<>(raw.size() * 2);
        for (Map.Entry<Long, long[]> e : raw.entrySet()) {
            long[] m = e.getValue();
            if (m != null && m.length > 0) {
                long[] copy = m.clone();
                Arrays.sort(copy);
                sorted.put(e.getKey(), copy);
            }
        }
        Map<Long, long[]> pub = sorted.isEmpty() ? Map.of() : Map.copyOf(sorted);
        wearTagMembersCache = pub;
        return pub;
    }

    private static long wearItemHash(net.minecraft.world.item.Item item) {
        if (item == null) {
            return 0L;
        }
        Long cached = WEAR_ITEM_HASH_CACHE.get(item);
        if (cached != null) {
            return cached.longValue();
        }
        Identifier key = BuiltInRegistries.ITEM.getKey(item);
        if (key == null) {
            return 0L;
        }
        long h = Xxh64.hash(key.toString());
        if (h != 0L && WEAR_ITEM_HASH_CACHE.size() < MAX_WEAR_ITEM_HASH_CACHE) {
            WEAR_ITEM_HASH_CACHE.putIfAbsent(item, Long.valueOf(h));
        }
        return h;
    }

    /**
     * Computes the effective wear scale for {@code (uuid, itemHash)} using {@code sortedTagMembers}
     * (when {@code null}, lazily reads {@link #currentWearTagMembers()} only if a non-wildcard,
     * non-exact-item rule is present). Within each slot: specific item beats tag (minimum across
     * multiple matching tags in the same slot) beats wildcard {@code 0}. Multiplied across slots
     * and clamped to {@code 0.0..=10000.0}.
     */
    static float effectiveWearScaleFor(UUID uuid, long itemHash, Map<Long, long[]> sortedTagMembers) {
        if (!hasAnyWearScale || uuid == null) {
            return 1.0f;
        }
        WearSlotRules[] slots = wearSnapshot.get(uuid);
        if (slots == null) {
            return 1.0f;
        }
        Map<Long, long[]> tags = sortedTagMembers;
        double prod = 1.0;
        for (int si = 0; si < slots.length; si++) {
            WearSlotRules sr = slots[si];
            long[] keys = sr.keys();
            float[] scales = sr.scales();
            boolean matchedExact = false;
            float slotScale = 1.0f;
            if (itemHash != 0L && keys.length > 0) {
                for (int ki = 0; ki < keys.length; ki++) {
                    if (keys[ki] == itemHash) {
                        slotScale = scales[ki];
                        matchedExact = true;
                        break;
                    }
                }
                if (!matchedExact) {
                    if (tags == null) {
                        tags = currentWearTagMembers();
                    }
                    if (!tags.isEmpty()) {
                        boolean matchedTag = false;
                        float minTag = Float.POSITIVE_INFINITY;
                        for (int ki = 0; ki < keys.length; ki++) {
                            long[] members = tags.get(Long.valueOf(keys[ki]));
                            if (members != null && Arrays.binarySearch(members, itemHash) >= 0) {
                                matchedTag = true;
                                if (scales[ki] < minTag) {
                                    minTag = scales[ki];
                                }
                            }
                        }
                        if (matchedTag) {
                            slotScale = minTag;
                            matchedExact = true;
                        }
                    }
                }
            }
            if (!matchedExact && sr.hasWildcard()) {
                slotScale = sr.wildcardScale();
            }
            if (slotScale == 0.0f) {
                return 0.0f;
            }
            if (slotScale != 1.0f) {
                prod *= (double) slotScale;
                if (prod > 1.0e300) {
                    prod = 1.0e300;
                }
            }
        }
        if (prod < 0.0 || Double.isNaN(prod)) {
            return 0.0f;
        }
        if (prod > ServerPolicyCodec.PLAYER_WEAR_SCALE_MAX_EFFECTIVE) {
            return ServerPolicyCodec.PLAYER_WEAR_SCALE_MAX_EFFECTIVE;
        }
        return (float) prod;
    }

    /** Stochastically rounds {@code amount * scale} as {@code floor(d) + (rand01 < frac ? 1 : 0)}. */
    static int roundScaledWear(int amount, float scale, double rand01) {
        if (amount <= 0 || scale == 1.0f) {
            return amount;
        }
        if (scale <= 0.0f || !Float.isFinite(scale)) {
            return 0;
        }
        double d = (double) amount * (double) scale;
        if (d <= 0.0) {
            return 0;
        }
        if (d >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        double fl = Math.floor(d);
        double frac = d - fl;
        long res = (long) fl + (frac > 0.0 && rand01 < frac ? 1L : 0L);
        return res >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) res;
    }

    /**
     * Scales positive durability wear on {@code stack} for {@code player} in
     * {@code ItemStack.processDurabilityChange}. Single {@code volatile boolean} read when idle.
     */
    public static int scaleItemWear(int amount, net.minecraft.world.item.ItemStack stack, ServerPlayer player) {
        if (!hasAnyWearScale || amount <= 0 || player == null || stack == null || stack.isEmpty()) {
            return amount;
        }
        UUID uuid = player.getUUID();
        if (!wearSnapshot.containsKey(uuid)) {
            return amount;
        }
        long itemHash = wearItemHash(stack.getItem());
        float scale = effectiveWearScaleFor(uuid, itemHash, null);
        if (scale == 1.0f) {
            return amount;
        }
        if (scale <= 0.0f) {
            return 0;
        }
        double d = (double) amount * (double) scale;
        if (d >= Integer.MAX_VALUE) {
            return Integer.MAX_VALUE;
        }
        double fl = Math.floor(d);
        double frac = d - fl;
        if (frac <= 0.0) {
            return (int) fl;
        }
        double r = player.getRandom().nextDouble();
        long res = (long) fl + (r < frac ? 1L : 0L);
        return res >= Integer.MAX_VALUE ? Integer.MAX_VALUE : (int) res;
    }

    // =========================================================================
    // #1637: per-(ownerSlot, blockHash) boat ground-friction overrides + MBS1 sync
    // =========================================================================

    private static final Object BOAT_LOCK = new Object();
    private static final int MAX_BOAT_BLOCK_HASH_CACHE = 16_384;
    private record BoatFrictionKey(int ownerSlot, long blockHash) {}
    private static final Map<BoatFrictionKey, Float> BOAT_FRICTION_ENTRIES = new HashMap<>();
    private static final Map<Integer, Integer> BOAT_FRICTION_SLOT_COUNTS = new HashMap<>();
    private static volatile Map<Long, Float> boatFrictionServerSnapshot = Map.of();
    private static volatile Map<Long, Float> boatFrictionRemoteSnapshot = Map.of();
    private static volatile boolean hasRemoteBoatFriction;
    private static volatile boolean hasAnyBoatFriction;
    private static volatile boolean boatFrictionSyncDirty;
    private static final java.util.concurrent.ConcurrentHashMap<Block, Long> BOAT_BLOCK_HASH_CACHE =
        new java.util.concurrent.ConcurrentHashMap<>();

    /** Single-read fast-path flag for {@code AbstractBoat.getGroundFriction()} via {@code Mc264BlockExtras.getBlockFrictionAt}. */
    static boolean hasAnyBoatFriction() {
        return hasAnyBoatFriction;
    }

    private static void refreshBoatFrictionFlagLocked() {
        hasAnyBoatFriction = !boatFrictionServerSnapshot.isEmpty() || !boatFrictionRemoteSnapshot.isEmpty();
    }

    private static void clearServerBoatFriction() {
        synchronized (BOAT_LOCK) {
            BOAT_FRICTION_ENTRIES.clear();
            BOAT_FRICTION_SLOT_COUNTS.clear();
            boatFrictionServerSnapshot = Map.of();
            boatFrictionSyncDirty = false;
            refreshBoatFrictionFlagLocked();
        }
        BOAT_BLOCK_HASH_CACHE.clear();
    }

    private static void clearRemoteBoatFriction() {
        synchronized (BOAT_LOCK) {
            boatFrictionRemoteSnapshot = Map.of();
            hasRemoteBoatFriction = false;
            refreshBoatFrictionFlagLocked();
        }
    }

    private static int hcSetBoatFriction(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.BOAT_FRICTION_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long blockHash = HostCallCodec.getLe64(in, 4);
        float friction = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidBoatFrictionArgs(blockHash, friction)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        out[0] = setBoatFriction(ownerSlot, blockHash, friction) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
    }

    /**
     * Sets ({@code 0.0..=1.0}) or removes (finite {@code < 0.0}) {@code ownerSlot}'s boat-friction
     * override for {@code blockHash}. Highest active {@code ownerSlot} wins per block.
     */
    static boolean setBoatFriction(int ownerSlot, long blockHash, float friction) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidBoatFrictionArgs(blockHash, friction)) {
            return false;
        }
        BoatFrictionKey key = new BoatFrictionKey(ownerSlot, blockHash);
        Integer slotKey = Integer.valueOf(ownerSlot);
        synchronized (BOAT_LOCK) {
            if (friction < 0.0f) {
                if (BOAT_FRICTION_ENTRIES.remove(key) != null) {
                    Integer cnt = BOAT_FRICTION_SLOT_COUNTS.get(slotKey);
                    if (cnt == null || cnt.intValue() <= 1) {
                        BOAT_FRICTION_SLOT_COUNTS.remove(slotKey);
                    } else {
                        BOAT_FRICTION_SLOT_COUNTS.put(slotKey, Integer.valueOf(cnt.intValue() - 1));
                    }
                    publishBoatFrictionSnapshotLocked();
                }
                return true;
            }
            float norm = friction == 0.0f ? 0.0f : friction;
            Float prev = BOAT_FRICTION_ENTRIES.get(key);
            if (prev == null) {
                int slotCnt = BOAT_FRICTION_SLOT_COUNTS.getOrDefault(slotKey, Integer.valueOf(0)).intValue();
                if (slotCnt >= ServerPolicyCodec.BOAT_FRICTION_MAX_PER_SLOT
                    || BOAT_FRICTION_ENTRIES.size() >= ServerPolicyCodec.BOAT_FRICTION_MAX_GLOBAL) {
                    return false;
                }
                BOAT_FRICTION_ENTRIES.put(key, Float.valueOf(norm));
                BOAT_FRICTION_SLOT_COUNTS.put(slotKey, Integer.valueOf(slotCnt + 1));
                publishBoatFrictionSnapshotLocked();
                return true;
            }
            if (Float.floatToRawIntBits(prev.floatValue()) != Float.floatToRawIntBits(norm)) {
                BOAT_FRICTION_ENTRIES.put(key, Float.valueOf(norm));
                publishBoatFrictionSnapshotLocked();
            }
            return true;
        }
    }

    private static void publishBoatFrictionSnapshotLocked() {
        Map<Long, Float> prev = boatFrictionServerSnapshot;
        Map<Long, Float> next;
        if (BOAT_FRICTION_ENTRIES.isEmpty()) {
            next = Map.of();
        } else {
            Map<Long, Integer> bestSlot = new HashMap<>(BOAT_FRICTION_ENTRIES.size() * 2);
            Map<Long, Float> bestVal = new HashMap<>(BOAT_FRICTION_ENTRIES.size() * 2);
            for (Map.Entry<BoatFrictionKey, Float> e : BOAT_FRICTION_ENTRIES.entrySet()) {
                Long bh = Long.valueOf(e.getKey().blockHash());
                int slot = e.getKey().ownerSlot();
                Integer cur = bestSlot.get(bh);
                if (cur == null || slot > cur.intValue()) {
                    bestSlot.put(bh, Integer.valueOf(slot));
                    bestVal.put(bh, e.getValue());
                }
            }
            next = Map.copyOf(bestVal);
        }
        boatFrictionServerSnapshot = next;
        refreshBoatFrictionFlagLocked();
        if (!next.equals(prev)) {
            boatFrictionSyncDirty = true;
        }
    }

    static int boatFrictionEntryCount() {
        synchronized (BOAT_LOCK) {
            return BOAT_FRICTION_ENTRIES.size();
        }
    }

    static boolean isBoatFrictionSyncDirty() {
        return boatFrictionSyncDirty;
    }

    /** Resolves boat friction for {@code blockHash} on server ({@code clientSide == false}) or client. */
    static float resolveBoatFrictionHash(long blockHash, boolean clientSide, float fallback) {
        if (!hasAnyBoatFriction || blockHash == 0L) {
            return fallback;
        }
        Map<Long, Float> map = (clientSide && hasRemoteBoatFriction)
            ? boatFrictionRemoteSnapshot
            : boatFrictionServerSnapshot;
        Float ov = map.get(Long.valueOf(blockHash));
        return ov != null ? ov.floatValue() : fallback;
    }

    private static long boatBlockHash(Block block) {
        Long cached = BOAT_BLOCK_HASH_CACHE.get(block);
        if (cached != null) {
            return cached.longValue();
        }
        long h = registryBlockHash(block);
        if (h != 0L && BOAT_BLOCK_HASH_CACHE.size() < MAX_BOAT_BLOCK_HASH_CACHE) {
            BOAT_BLOCK_HASH_CACHE.putIfAbsent(block, Long.valueOf(h));
        }
        return h;
    }

    /** Applies any active {@code set_boat_friction} override for {@code block} inside {@code AbstractBoat.getGroundFriction()}. */
    static float resolveBoatFriction(Block block, net.minecraft.world.entity.Entity entity, float fallback) {
        if (!hasAnyBoatFriction || block == null) {
            return fallback;
        }
        boolean clientSide = entity != null && entity.level() != null && entity.level().isClientSide();
        return resolveBoatFrictionHash(boatBlockHash(block), clientSide, fallback);
    }

    /** Encodes a full-snapshot {@link HostCallCodec#MBS1_BOAT_FRICTION} S2C frame. */
    static byte[] encodeBoatFrictionFrame(Map<Long, Float> snapshot) {
        int count = snapshot == null ? 0 : snapshot.size();
        if (count > ServerPolicyCodec.BOAT_FRICTION_MAX_GLOBAL) {
            throw new IllegalArgumentException("boat friction snapshot exceeds max: " + count);
        }
        byte[] b = new byte[HostCallCodec.MBS1_BOAT_FRICTION_HDR_BYTES + count * HostCallCodec.MBS1_BOAT_FRICTION_REC_BYTES];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        b[4] = (byte) HostCallCodec.MBS1_VERSION;
        b[5] = (byte) (HostCallCodec.MBS1_VERSION >>> 8);
        b[6] = (byte) HostCallCodec.MBS1_BOAT_FRICTION;
        b[7] = (byte) (HostCallCodec.MBS1_BOAT_FRICTION >>> 8);
        HostCallCodec.putLe32(b, 8, count);
        if (count > 0) {
            int off = HostCallCodec.MBS1_BOAT_FRICTION_HDR_BYTES;
            for (Map.Entry<Long, Float> e : snapshot.entrySet()) {
                HostCallCodec.putLe64(b, off, e.getKey().longValue());
                HostCallCodec.putLe32(b, off + 8, Float.floatToRawIntBits(e.getValue().floatValue()));
                off += HostCallCodec.MBS1_BOAT_FRICTION_REC_BYTES;
            }
        }
        return b;
    }

    /** Validates and applies an inbound {@link HostCallCodec#MBS1_BOAT_FRICTION} S2C frame on a remote client. */
    public static boolean onClientBoatFrictionFrame(byte[] data) {
        if (data == null || data.length < HostCallCodec.MBS1_BOAT_FRICTION_HDR_BYTES) {
            return false;
        }
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_BOAT_FRICTION) {
            return false;
        }
        int count = HostCallCodec.getLe32(data, 8);
        if (count < 0 || count > ServerPolicyCodec.BOAT_FRICTION_MAX_GLOBAL) {
            return false;
        }
        int expected = HostCallCodec.MBS1_BOAT_FRICTION_HDR_BYTES + count * HostCallCodec.MBS1_BOAT_FRICTION_REC_BYTES;
        if (data.length != expected) {
            return false;
        }
        Map<Long, Float> next;
        if (count == 0) {
            next = Map.of();
        } else {
            Map<Long, Float> staged = new HashMap<>(count * 2);
            int off = HostCallCodec.MBS1_BOAT_FRICTION_HDR_BYTES;
            for (int i = 0; i < count; i++) {
                long bh = HostCallCodec.getLe64(data, off);
                float fr = Float.intBitsToFloat(HostCallCodec.getLe32(data, off + 8));
                if (bh == 0L || !Float.isFinite(fr) || fr < 0.0f || fr > ServerPolicyCodec.BOAT_FRICTION_MAX) {
                    return false;
                }
                staged.put(Long.valueOf(bh), Float.valueOf(fr == 0.0f ? 0.0f : fr));
                off += HostCallCodec.MBS1_BOAT_FRICTION_REC_BYTES;
            }
            next = Map.copyOf(staged);
        }
        synchronized (BOAT_LOCK) {
            boatFrictionRemoteSnapshot = next;
            hasRemoteBoatFriction = !next.isEmpty();
            refreshBoatFrictionFlagLocked();
        }
        return true;
    }

    /** Sends the current effective boat-friction map to a newly joined confirmed remote Marrow client. */
    static void syncBoatFrictionToPlayer(ServerPlayer player) {
        Map<Long, Float> snap = boatFrictionServerSnapshot;
        if (snap.isEmpty() || player == null || player.connection == null) {
            return;
        }
        MinecraftServer srv = player.level() != null ? player.level().getServer() : null;
        if (srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(player.nameAndId())) {
            return;
        }
        if (Mc264Adapter.isConfirmedMarrowScreenClient(player)) {
            Mc264CollisionPolicy.sendOne(player, encodeBoatFrictionFrame(snap));
        }
    }

    /** Flushes coalesced boat-friction changes to confirmed remote Marrow clients once per server tick. */
    static void onServerTickAfter(Mc264Adapter ad, MinecraftServer srv) {
        Mc264ItemComponents.drainDeferredConsumeFinish(ad);
        Mc264PortBeOps.drainPendingUnpackLoot(ad, srv);
        if (hasAnyCustomSleeper) {
            tickCustomSleepers(srv);
        }
        if (hasAnyWaypoint) {
            pruneWaypointsOnTick(srv);
        }
        if (!boatFrictionSyncDirty) {
            return;
        }
        if (ad == null || srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return;
        }
        Map<Long, Float> snap;
        synchronized (BOAT_LOCK) {
            if (!boatFrictionSyncDirty) {
                return;
            }
            boatFrictionSyncDirty = false;
            snap = boatFrictionServerSnapshot;
        }
        if (!Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            return;
        }
        boolean dedicated = ad.runtime().isDedicatedServer();
        byte[] frame = null;
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp == null || sp.connection == null) continue;
            if (!dedicated && srv.isSingleplayerOwner(sp.nameAndId())) continue;
            if (!Mc264Adapter.isConfirmedMarrowScreenClient(sp)) continue;
            if (frame == null) {
                frame = encodeBoatFrictionFrame(snap);
            }
            Mc264CollisionPolicy.sendOne(sp, frame);
        }
    }

    // =========================================================================
    // #1701: per-(UUID, ownerSlot) sprint-block overrides + MBS1 S2C sync
    // =========================================================================

    private static final Object SPRINT_LOCK = new Object();
    private static final Map<UUID, Set<Integer>> SPRINT_BLOCKED_BY_PLAYER = new HashMap<>();
    private static volatile Set<UUID> sprintBlockedSnapshot = Set.of();
    private static volatile boolean hasAnySprintBlocked;
    private static volatile boolean clientSprintBlocked;

    private static boolean isSprintBlockExempt(net.minecraft.world.entity.player.Player player) {
        return player.isCreative() || player.isSpectator();
    }

    /**
     * {@code LivingEntity.setSprinting(boolean)} headVeto hook. Refuses {@code setSprinting(true)}
     * for non-Creative, non-Spectator {@link ServerPlayer}s with an active sprint block.
     * Single {@code volatile boolean} read with zero allocation when idle.
     */
    public static boolean shouldBlockSetSprinting(net.minecraft.world.entity.LivingEntity entity, boolean sprinting) {
        if (!sprinting || !hasAnySprintBlocked || !(entity instanceof ServerPlayer sp)) {
            return false;
        }
        if (isSprintBlockExempt(sp)) {
            return false;
        }
        return sprintBlockedSnapshot.contains(sp.getUUID());
    }

    /**
     * Client-only {@code LocalPlayer.isSprintingPossible(boolean)} tailFilterReturn hook (typed as
     * {@code Player} so {@code Mc264ServerPolicy} stays dedicated-server safe). Prevents starting
     * a sprint and stops an active run/swim sprint without FOV or particle flicker.
     */
    public static boolean filterClientSprintingPossible(boolean orig, net.minecraft.world.entity.player.Player player) {
        if (!orig || !clientSprintBlocked || player == null) {
            return orig;
        }
        if (isSprintBlockExempt(player)) {
            return orig;
        }
        return false;
    }

    static boolean isClientSprintBlocked() {
        return clientSprintBlocked;
    }

    static boolean isPlayerSprintBlocked(UUID uuid) {
        return hasAnySprintBlocked && uuid != null && sprintBlockedSnapshot.contains(uuid);
    }

    /** Encodes a 9-byte {@link HostCallCodec#MBS1_PLAYER_SPRINT_BLOCKED} S2C frame. */
    static byte[] encodeSprintBlockedFrame(boolean blocked) {
        byte[] b = new byte[HostCallCodec.MBS1_PLAYER_SPRINT_BLOCKED_BYTES];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        b[4] = (byte) HostCallCodec.MBS1_VERSION;
        b[5] = (byte) (HostCallCodec.MBS1_VERSION >>> 8);
        b[6] = (byte) HostCallCodec.MBS1_PLAYER_SPRINT_BLOCKED;
        b[7] = (byte) (HostCallCodec.MBS1_PLAYER_SPRINT_BLOCKED >>> 8);
        b[8] = blocked ? (byte) 1 : (byte) 0;
        return b;
    }

    /** Validates and applies an inbound {@link HostCallCodec#MBS1_PLAYER_SPRINT_BLOCKED} S2C frame on the client. */
    public static boolean onClientSprintBlockedFrame(byte[] data) {
        if (data == null || data.length != HostCallCodec.MBS1_PLAYER_SPRINT_BLOCKED_BYTES) {
            return false;
        }
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_PLAYER_SPRINT_BLOCKED) {
            return false;
        }
        int flag = data[8] & 0xFF;
        if (flag > 1) {
            return false;
        }
        clientSprintBlocked = flag == 1;
        return true;
    }

    /** Sends {@code player}'s active sprint block when syncing initial {@code MBS1} state (no-op when unblocked). */
    static void syncSprintBlockedToPlayer(ServerPlayer player) {
        if (!hasAnySprintBlocked || player == null) {
            return;
        }
        if (sprintBlockedSnapshot.contains(player.getUUID())) {
            syncSprintBlockedToClient(player, true);
        }
    }

    private static void syncSprintBlockedToClient(ServerPlayer sp, boolean blocked) {
        if (sp == null) {
            return;
        }
        MinecraftServer srv = sp.level() != null ? sp.level().getServer() : null;
        if (srv != null && !srv.isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
            clientSprintBlocked = blocked;
            return;
        }
        if (sp.connection != null && Mc264Adapter.isConfirmedMarrowScreenClient(sp)) {
            Mc264CollisionPolicy.sendOne(sp, encodeSprintBlockedFrame(blocked));
        }
    }

    private static void applySprintUnblocked(MinecraftServer srv, java.util.List<UUID> unblocked) {
        if (srv == null || srv.getPlayerList() == null || unblocked == null) {
            return;
        }
        for (int i = 0; i < unblocked.size(); i++) {
            UUID uuid = unblocked.get(i);
            if (isPlayerSprintBlocked(uuid)) {
                continue;
            }
            ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
            if (sp != null && !sp.isRemoved()) {
                syncSprintBlockedToClient(sp, false);
            }
        }
    }

    private static int hcPlayerSetSprintBlocked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_SPRINT_BLOCKED_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        int flag = in[8] & 0xFF;
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || flag > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        UUID uuid = sp.getUUID();
        boolean wasBlocked = isPlayerSprintBlocked(uuid);
        boolean nowBlocked = setPlayerSprintBlocked(uuid, ownerSlot, flag == 1);
        if (nowBlocked && !isSprintBlockExempt(sp) && sp.isSprinting()) {
            sp.setSprinting(false);
        }
        if (nowBlocked != wasBlocked) {
            syncSprintBlockedToClient(sp, nowBlocked);
        }
        out[0] = 1;
        return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
    }

    /**
     * Updates {@code ownerSlot}'s sprint-block flag for {@code uuid} ({@code false} removes it)
     * and returns the new OR-combined effective state.
     */
    static boolean setPlayerSprintBlocked(UUID uuid, int ownerSlot, boolean blocked) {
        if (uuid == null || ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return false;
        }
        Integer slotKey = Integer.valueOf(ownerSlot);
        synchronized (SPRINT_LOCK) {
            Set<Integer> slots = SPRINT_BLOCKED_BY_PLAYER.get(uuid);
            boolean dirty = false;
            if (!blocked) {
                if (slots != null && slots.remove(slotKey) && slots.isEmpty()) {
                    SPRINT_BLOCKED_BY_PLAYER.remove(uuid);
                    dirty = true;
                }
            } else {
                if (slots == null) {
                    slots = new java.util.HashSet<>(2);
                    SPRINT_BLOCKED_BY_PLAYER.put(uuid, slots);
                    dirty = true;
                }
                slots.add(slotKey);
            }
            if (dirty) {
                publishSprintBlockedSnapshotLocked();
            }
            return sprintBlockedSnapshot.contains(uuid);
        }
    }

    private static void publishSprintBlockedSnapshotLocked() {
        if (SPRINT_BLOCKED_BY_PLAYER.isEmpty()) {
            sprintBlockedSnapshot = Set.of();
            hasAnySprintBlocked = false;
        } else {
            sprintBlockedSnapshot = Set.copyOf(SPRINT_BLOCKED_BY_PLAYER.keySet());
            hasAnySprintBlocked = true;
        }
    }

    // =========================================================================
    // #1740: server-only one-shot WorldWrite.play_sound_to_player (vanilla-safe)
    // =========================================================================

    private static final Object PLAYER_SOUND_LOCK = new Object();
    private static java.lang.ref.WeakReference<MinecraftServer> lastPlayerSoundServerRef;
    private static int lastPlayerSoundTick = Integer.MIN_VALUE;
    private static int playerSoundsThisTick;

    /** Consumes one slot from the per-server-tick {@code play_sound_to_player} budget ({@code 128}/tick). */
    static boolean tryConsumePlayerSoundSlot(MinecraftServer srv, int tick) {
        synchronized (PLAYER_SOUND_LOCK) {
            MinecraftServer prev = lastPlayerSoundServerRef != null ? lastPlayerSoundServerRef.get() : null;
            if (prev != srv || lastPlayerSoundTick != tick) {
                lastPlayerSoundServerRef = srv != null ? new java.lang.ref.WeakReference<>(srv) : null;
                lastPlayerSoundTick = tick;
                playerSoundsThisTick = 0;
            }
            if (playerSoundsThisTick >= ServerPolicyCodec.PLAY_SOUND_TO_PLAYER_MAX_PER_TICK) {
                return false;
            }
            playerSoundsThisTick++;
            return true;
        }
    }

    private static void resetPlayerSoundBudget() {
        synchronized (PLAYER_SOUND_LOCK) {
            lastPlayerSoundServerRef = null;
            lastPlayerSoundTick = Integer.MIN_VALUE;
            playerSoundsThisTick = 0;
        }
    }

    /**
     * {@code BEFORE_INVOKE} hook on {@code Advancement.display()} inside
     * {@code PlayerAdvancements.award} (strictly after {@code !wasDone && progress.isDone()} and
     * {@code AdvancementRewards.grant(player)}). Dispatches server-only {@code .Advancement} (#1788).
     */
    public static void onAdvancementCompleted(
        ServerPlayer player,
        net.minecraft.advancements.AdvancementHolder holder
    ) {
        if (player == null || holder == null || holder.id() == null || holder.value() == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ADVANCEMENT)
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
        int flags = 0;
        java.util.Optional<net.minecraft.advancements.DisplayInfo> disp = holder.value().display();
        if (disp != null && disp.isPresent()) {
            flags |= HostCoreRuntime.ADV_FLAG_HAS_DISPLAY;
            if (disp.get().announceToChat()) {
                flags |= HostCoreRuntime.ADV_FLAG_ANNOUNCE_CHAT;
            }
        }
        long advHash = com.marrow.hostcore.ComponentInternBridge.xxh64(holder.id().toString());
        Mc264Adapter.refreshActingPlayer(player);
        rt.dispatchAdvancement(player.getId(), advHash, flags);
    }

    // #1896: per-position WorldWrite.block_set_pick_item overrides (server-only, in-memory).
    private record BlockPickKey(int dim, long posLong) {}
    private record BlockPickEntry(int ownerSlot, ItemStack stack) {}

    private static final Object BLOCK_PICK_LOCK = new Object();
    private static final HashMap<BlockPickKey, BlockPickEntry> BLOCK_PICK_ITEMS = new HashMap<>();
    private static final int[] BLOCK_PICK_SLOT_COUNTS = new int[ServerPolicyCodec.MAX_MOD_SLOTS];
    private static volatile boolean hasAnyBlockPickItem;

    // #4133: remote-client replicated item hashes for block_set_pick_item (MBS1_BLOCK_PICK_ITEM_SET; no NBT).
    private record RemoteBlockPickEntry(int ownerSlot, long itemHash) {}
    private static final Object REMOTE_BLOCK_PICK_LOCK = new Object();
    private static final HashMap<BlockPickKey, RemoteBlockPickEntry> REMOTE_BLOCK_PICK_ITEMS = new HashMap<>();
    private static volatile boolean hasAnyRemoteBlockPickItem;

    /** Returns {@code true} when at least one per-position {@code block_set_pick_item} override is active. */
    static boolean hasAnyBlockPickItem() {
        return hasAnyBlockPickItem;
    }

    /** Returns a fresh copy of the server-side per-position pick-block override, or {@code null} when unset. */
    static ItemStack resolveBlockPickItem(LevelReader level, BlockPos pos) {
        if (!hasAnyBlockPickItem || !(level instanceof ServerLevel sl) || pos == null) {
            return null;
        }
        return lookupBlockPickItem(Mc264Adapter.dimensionId(sl), pos.asLong());
    }

    static ItemStack lookupBlockPickItem(int dim, long posLong) {
        if (!hasAnyBlockPickItem) {
            return null;
        }
        synchronized (BLOCK_PICK_LOCK) {
            BlockPickEntry e = BLOCK_PICK_ITEMS.get(new BlockPickKey(dim, posLong));
            return e != null ? e.stack().copy() : null;
        }
    }

    static boolean putBlockPickItem(int ownerSlot, int dim, long posLong, ItemStack stack) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || stack == null || stack.isEmpty()) {
            return false;
        }
        ItemStack copy = stack.copyWithCount(1);
        BlockPickKey key = new BlockPickKey(dim, posLong);
        synchronized (BLOCK_PICK_LOCK) {
            BlockPickEntry prev = BLOCK_PICK_ITEMS.get(key);
            if (prev == null) {
                if (BLOCK_PICK_ITEMS.size() >= ServerPolicyCodec.BLOCK_PICK_ITEM_MAX_GLOBAL
                    || BLOCK_PICK_SLOT_COUNTS[ownerSlot] >= ServerPolicyCodec.BLOCK_PICK_ITEM_MAX_PER_SLOT) {
                    return false;
                }
                BLOCK_PICK_ITEMS.put(key, new BlockPickEntry(ownerSlot, copy));
                BLOCK_PICK_SLOT_COUNTS[ownerSlot]++;
                hasAnyBlockPickItem = true;
                return true;
            }
            if (prev.ownerSlot() != ownerSlot) {
                if (BLOCK_PICK_SLOT_COUNTS[ownerSlot] >= ServerPolicyCodec.BLOCK_PICK_ITEM_MAX_PER_SLOT) {
                    return false;
                }
                BLOCK_PICK_SLOT_COUNTS[prev.ownerSlot()]--;
                BLOCK_PICK_SLOT_COUNTS[ownerSlot]++;
            }
            BLOCK_PICK_ITEMS.put(key, new BlockPickEntry(ownerSlot, copy));
            hasAnyBlockPickItem = true;
            return true;
        }
    }

    static boolean clearBlockPickItem(int dim, long posLong) {
        if (!hasAnyBlockPickItem) {
            return false;
        }
        synchronized (BLOCK_PICK_LOCK) {
            BlockPickEntry prev = BLOCK_PICK_ITEMS.remove(new BlockPickKey(dim, posLong));
            if (prev != null) {
                if (BLOCK_PICK_SLOT_COUNTS[prev.ownerSlot()] > 0) {
                    BLOCK_PICK_SLOT_COUNTS[prev.ownerSlot()]--;
                }
                hasAnyBlockPickItem = !BLOCK_PICK_ITEMS.isEmpty();
                return true;
            }
            return false;
        }
    }

    static void clearBlockPickItemAndSync(Mc264Adapter ad, MinecraftServer srv, int dim, long posLong) {
        if (clearBlockPickItem(dim, posLong) && ad != null && srv != null
            && Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            Mc264CollisionPolicy.broadcastToRemote(ad, srv, encodeBlockPickItemFrame(0, dim, posLong, 0L));
        }
    }

    static boolean clearBlockPickItemsForSlot(int slot) {
        if (!hasAnyBlockPickItem || slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return false;
        }
        synchronized (BLOCK_PICK_LOCK) {
            if (BLOCK_PICK_SLOT_COUNTS[slot] == 0) {
                return false;
            }
            BLOCK_PICK_ITEMS.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot);
            BLOCK_PICK_SLOT_COUNTS[slot] = 0;
            hasAnyBlockPickItem = !BLOCK_PICK_ITEMS.isEmpty();
            return true;
        }
    }

    static byte[] encodeBlockPickItemFrame(int ownerSlot, int dim, long posLong, long itemHash) {
        byte[] b = new byte[HostCallCodec.MBS1_BLOCK_PICK_ITEM_SET_BYTES];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(b, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(b, 6, HostCallCodec.MBS1_BLOCK_PICK_ITEM_SET);
        HostCallCodec.putLe32(b, 8, ownerSlot);
        HostCallCodec.putLe32(b, 12, dim);
        HostCallCodec.putLe64(b, 16, posLong);
        HostCallCodec.putLe64(b, 24, itemHash);
        return b;
    }

    static boolean onClientBlockPickItemFrame(byte[] data) {
        if (data == null || data.length != HostCallCodec.MBS1_BLOCK_PICK_ITEM_SET_BYTES) {
            return false;
        }
        int slot = HostCallCodec.getLe32(data, 8);
        int dim = HostCallCodec.getLe32(data, 12);
        long posLong = HostCallCodec.getLe64(data, 16);
        long itemHash = HostCallCodec.getLe64(data, 24);
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return false;
        }
        if (itemHash != 0L && HostCallCodec.isClientRenderStackKey(itemHash)) {
            return false;
        }
        BlockPickKey key = new BlockPickKey(dim, posLong);
        synchronized (REMOTE_BLOCK_PICK_LOCK) {
            if (itemHash == 0L) {
                REMOTE_BLOCK_PICK_ITEMS.remove(key);
            } else {
                if (!REMOTE_BLOCK_PICK_ITEMS.containsKey(key)
                    && REMOTE_BLOCK_PICK_ITEMS.size() >= ServerPolicyCodec.BLOCK_PICK_ITEM_MAX_GLOBAL) {
                    return false;
                }
                REMOTE_BLOCK_PICK_ITEMS.put(key, new RemoteBlockPickEntry(slot, itemHash));
            }
            hasAnyRemoteBlockPickItem = !REMOTE_BLOCK_PICK_ITEMS.isEmpty();
        }
        return true;
    }

    static long lookupRemoteBlockPickItemHash(int dim, long posLong) {
        if (!hasAnyRemoteBlockPickItem) {
            return 0L;
        }
        synchronized (REMOTE_BLOCK_PICK_LOCK) {
            RemoteBlockPickEntry e = REMOTE_BLOCK_PICK_ITEMS.get(new BlockPickKey(dim, posLong));
            return e != null ? e.itemHash() : 0L;
        }
    }

    static void clearRemoteBlockPickItemsForSlot(int slot) {
        if (!hasAnyRemoteBlockPickItem) {
            return;
        }
        synchronized (REMOTE_BLOCK_PICK_LOCK) {
            REMOTE_BLOCK_PICK_ITEMS.entrySet().removeIf(e -> e.getValue().ownerSlot() == slot);
            hasAnyRemoteBlockPickItem = !REMOTE_BLOCK_PICK_ITEMS.isEmpty();
        }
    }

    private static void clearRemoteBlockPickItems() {
        if (!hasAnyRemoteBlockPickItem) {
            return;
        }
        synchronized (REMOTE_BLOCK_PICK_LOCK) {
            REMOTE_BLOCK_PICK_ITEMS.clear();
            hasAnyRemoteBlockPickItem = false;
        }
    }

    static void syncBlockPickItemsToPlayer(ServerPlayer player) {
        if (!hasAnyBlockPickItem || player == null) {
            return;
        }
        java.util.ArrayList<byte[]> frames;
        synchronized (BLOCK_PICK_LOCK) {
            if (BLOCK_PICK_ITEMS.isEmpty()) {
                return;
            }
            frames = new java.util.ArrayList<>(BLOCK_PICK_ITEMS.size());
            for (Map.Entry<BlockPickKey, BlockPickEntry> e : BLOCK_PICK_ITEMS.entrySet()) {
                long ih = Mc264EnchantRules.resolveItemHash(e.getValue().stack());
                if (ih != 0L) {
                    frames.add(encodeBlockPickItemFrame(
                        e.getValue().ownerSlot(), e.getKey().dim(), e.getKey().posLong(), ih));
                }
            }
        }
        for (byte[] frame : frames) {
            Mc264CollisionPolicy.sendOne(player, frame);
        }
    }

    private static void clearAllBlockPickItems() {
        if (!hasAnyBlockPickItem) {
            return;
        }
        synchronized (BLOCK_PICK_LOCK) {
            BLOCK_PICK_ITEMS.clear();
            java.util.Arrays.fill(BLOCK_PICK_SLOT_COUNTS, 0);
            hasAnyBlockPickItem = false;
        }
    }

    private static int hcBlockSetPickItem(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.BLOCK_SET_PICK_ITEM_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int dim = HostCallCodec.getLe32(in, 4);
        int x = HostCallCodec.getLe32(in, 8);
        int y = HostCallCodec.getLe32(in, 12);
        int z = HostCallCodec.getLe32(in, 16);
        long itemHash = HostCallCodec.getLe64(in, 20);
        int metaId = HostCallCodec.getLe32(in, 28);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        long posLong = BlockPos.asLong(x, y, z);
        if (itemHash == 0L) {
            clearBlockPickItemAndSync(ad, srv, dim, posLong);
            out[0] = 1;
            return 1;
        }
        if (metaId == ComponentInternBridge.META_ID_INVALID) {
            return 1;
        }
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null || sl.isOutsideBuildHeight(y)) {
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInValidBounds(pos)) {
            return 1;
        }
        LevelChunk chunk = sl.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null) {
            return 1;
        }
        Block blk = chunk.getBlockState(pos).getBlock();
        if (!(blk instanceof MarrowBlock) && !(blk instanceof MarrowBlockBases.MarrowBlockRef)) {
            return 1;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return 1;
        }
        ItemStack stack = metaId != ComponentInternBridge.META_ID_EMPTY
            ? ad.buildItemStack(item, itemHash, 1, metaId, "BLOCK_PICK_ITEM_META")
            : new ItemStack(item, 1);
        if (stack == null || stack.isEmpty()) {
            return 1;
        }
        boolean ok = putBlockPickItem(ownerSlot, dim, posLong, stack);
        if (ok && Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            Mc264CollisionPolicy.broadcastToRemote(
                ad, srv, encodeBlockPickItemFrame(ownerSlot, dim, posLong, itemHash));
        }
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Pure encoder for {@link ServerPolicyCodec#SYNC_OP_BLOCK_PICK_ITEM} (16 B, zero MC {@code <clinit>}). */
    static int encodeBlockPickItemResp(byte[] out, long itemHash, int metaId) {
        HostCallCodec.putLe64(out, 0, 0L);
        HostCallCodec.putLe64(out, 8, 0L);
        if (itemHash != 0L && metaId != ComponentInternBridge.META_ID_INVALID) {
            out[0] = 1;
            HostCallCodec.putLe32(out, 4, metaId);
            HostCallCodec.putLe64(out, 8, itemHash);
        }
        return ServerPolicyCodec.BLOCK_PICK_ITEM_RESP_BYTES;
    }

    private static int peekPickItemMetaId(Mc264Adapter ad, ItemStack stack) {
        if (ad == null || stack == null || stack.isEmpty() || stack.getComponentsPatch().isEmpty()) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        long m = ad.lookupItemStackMeta(stack);
        if (m <= 0L || m >= Integer.toUnsignedLong(ComponentInternBridge.META_ID_INVALID)) {
            return ComponentInternBridge.META_ID_EMPTY;
        }
        return (int) m;
    }

    /**
     * Resolves and encodes the effective pick-block {@code (item_hash, meta_id)} for an already-loaded
     * {@link BlockState} at {@code pos} in {@code lvl} with {@code includeData = false} and
     * non-inserting {@code meta_id} lookup (never loads chunks, never grows the intern table).
     */
    static int resolveAndEncodeBlockPickItem(
        Mc264Adapter ad, Level lvl, int dim, BlockPos pos, BlockState state, byte[] out
    ) {
        return resolveAndEncodeBlockPickItem(ad, lvl, dim, pos, state, true, out);
    }

    static int resolveAndEncodeBlockPickItem(
        Mc264Adapter ad, Level lvl, int dim, BlockPos pos, BlockState state, boolean levelMatchesPos, byte[] out
    ) {
        if (lvl == null || pos == null || state == null || state.isAir()) {
            return encodeBlockPickItemResp(out, 0L, 0);
        }
        Block blk = state.getBlock();
        boolean isMarrow = blk instanceof MarrowBlock || blk instanceof MarrowBlockBases.MarrowBlockRef;
        if (isMarrow) {
            long posLong = pos.asLong();
            if (lvl.isClientSide() && hasAnyRemoteBlockPickItem) {
                long rh = lookupRemoteBlockPickItemHash(dim, posLong);
                if (rh != 0L) {
                    return encodeBlockPickItemResp(out, rh, ComponentInternBridge.META_ID_EMPTY);
                }
            }
            if (hasAnyBlockPickItem) {
                ItemStack posPick = lookupBlockPickItem(dim, posLong);
                if (posPick != null && !posPick.isEmpty()) {
                    long ih = Mc264EnchantRules.resolveItemHash(posPick);
                    if (ih != 0L) {
                        return encodeBlockPickItemResp(out, ih, peekPickItemMetaId(ad, posPick));
                    }
                }
            }
        }
        ItemStack clone = null;
        try {
            if (levelMatchesPos) {
                clone = Mc264CraftBlockOps.overrideBaseCloneItemStack(state, lvl, pos);
                if (clone == null || clone.isEmpty()) {
                    clone = state.getCloneItemStack(lvl, pos, false);
                }
            } else {
                clone = new ItemStack(blk);
            }
        } catch (RuntimeException ex) {
            return encodeBlockPickItemResp(out, 0L, 0);
        }
        long ih = Mc264EnchantRules.resolveItemHash(clone);
        if (ih == 0L) {
            return encodeBlockPickItemResp(out, 0L, 0);
        }
        return encodeBlockPickItemResp(out, ih, peekPickItemMetaId(ad, clone));
    }

    /** Common, read-only, zero-load handler for {@link ServerPolicyCodec#SYNC_OP_BLOCK_PICK_ITEM}. */
    static int hcBlockPickItem(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.BLOCK_PICK_ITEM_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.BLOCK_PICK_ITEM_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        MinecraftServer srv = ad != null && !ad.isServerStoppingOrStopped() ? ad.server() : null;
        Level lvl = Mc264BiomeClimate.resolveLevelForDim(srv, ad, dim);
        if (lvl == null || lvl.isOutsideBuildHeight(y)) {
            return encodeBlockPickItemResp(out, 0L, 0);
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) {
            return encodeBlockPickItemResp(out, 0L, 0);
        }
        net.minecraft.world.level.chunk.ChunkSource cs = lvl.getChunkSource();
        if (cs == null) {
            return encodeBlockPickItemResp(out, 0L, 0);
        }
        LevelChunk chunk = cs.getChunkNow(x >> 4, z >> 4);
        if (chunk == null || chunk.isEmpty()) {
            return encodeBlockPickItemResp(out, 0L, 0);
        }
        BlockState bs = chunk.getBlockState(pos);
        if ((bs == null || bs.isAir()) && lvl.isClientSide() && Mc264PosedSpaceRegistry.CLIENT.aliasCount() > 0) {
            Mc264PosedSpaceRegistry.ReadAlias al = Mc264PosedSpaceRegistry.CLIENT.lookupAlias(
                lvl.getGameTime(), dim, x, y, z
            );
            if (al != null) {
                BlockState aliasedState = null;
                BlockPos aliasedPos = new BlockPos(al.sx, al.sy, al.sz);
                if (al.srcDim == dim && !lvl.isOutsideBuildHeight(al.sy) && lvl.isInValidBounds(aliasedPos)) {
                    LevelChunk srcCh = cs.getChunkNow(al.sx >> 4, al.sz >> 4);
                    if (srcCh != null && !srcCh.isEmpty()) {
                        aliasedState = srcCh.getBlockState(aliasedPos);
                    }
                }
                if (aliasedState == null) {
                    Mc264PosedSpaceRegistry.PosedSpace sp = Mc264PosedSpaceRegistry.CLIENT.findById(al.spaceId);
                    Mc264PosedSpaceRegistry.ClientSceneVoxelLookup lookup = Mc264PosedSpaceRegistry.clientSceneVoxelLookup();
                    if (sp != null && sp.sceneId != 0 && lookup != null) {
                        Mc264PosedSpaceRegistry.IntBlockQuery q = lookup.createQuery(sp.ownerSlot, sp.sceneId, sp);
                        if (q != null) {
                            int sid = q.getStateId(al.sx, al.sy, al.sz);
                            if (sid != 0) {
                                aliasedState = net.minecraft.world.level.block.Block.stateById(sid);
                            }
                        }
                    }
                }
                if (aliasedState != null && !aliasedState.isAir()) {
                    return resolveAndEncodeBlockPickItem(ad, lvl, al.srcDim, aliasedPos, aliasedState, al.srcDim == dim, out);
                }
            }
        }
        return resolveAndEncodeBlockPickItem(ad, lvl, dim, pos, bs, true, out);
    }
    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_DRAGON_KILLED_BEFORE}
     * ({@code 0 B -> 1 B}: {@code 0 = None}, {@code 1 = false}, {@code 2 = true}). Pure in-memory
     * read of {@code MinecraftServer.getLevel(Level.END).getDragonFight().hasPreviouslyKilledDragon()}
     * with zero chunk loading.
     */
    private static int hcDragonKilledBefore(Mc264Adapter ad, int inLen, byte[] out, int outCap) {
        if (inLen != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.DRAGON_KILLED_BEFORE_RESP_BYTES || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.DRAGON_KILLED_BEFORE_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return ServerPolicyCodec.DRAGON_KILLED_BEFORE_RESP_BYTES;
        }
        ServerLevel endLevel = srv.getLevel(net.minecraft.world.level.Level.END);
        out[0] = encodeDragonKilledBefore(endLevel != null ? endLevel.getDragonFight() : null);
        return ServerPolicyCodec.DRAGON_KILLED_BEFORE_RESP_BYTES;
    }

    /** Encodes {@code EnderDragonFight.hasPreviouslyKilledDragon()} as {@code 0=None, 1=false, 2=true}. */
    static byte encodeDragonKilledBefore(net.minecraft.world.level.dimension.end.EnderDragonFight fight) {
        if (fight == null) {
            return 0;
        }
        return fight.hasPreviouslyKilledDragon() ? (byte) 2 : (byte) 1;
    }

    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_STAT}
     * ({@code player_id:u32@0, stat_type:u8@4, pad:u8[3]=0@5, target_hash:u64@8 -> value:i32@0}).
     */
    private static int hcPlayerStat(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_STAT_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_STAT_RESP_BYTES
            || out.length < ServerPolicyCodec.PLAYER_STAT_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in[5] != 0 || in[6] != 0 || in[7] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int statType = in[4] & 0xFF;
        long targetHash = HostCallCodec.getLe64(in, 8);
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0
            || statType > com.marrow.hostcore.PlayerOpsCodec.STAT_TYPE_MAX || targetHash == 0L) {
            return ServerPolicyCodec.PLAYER_STAT_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_STAT_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_STAT_RESP_BYTES;
        }
        Mc264PlayerOps ops = ad.playerOps();
        int val = ops != null ? ops.readStat(sp, ad, statType, targetHash) : 0;
        HostCallCodec.putLe32(out, 0, val);
        return ServerPolicyCodec.PLAYER_STAT_RESP_BYTES;
    }

    /**
     * Server-only, read-only handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_HAS_ADVANCEMENT}.
     * Reads {@code PlayerAdvancements.progress} directly via {@link PlayerAdvancementsAccess} so
     * querying never calls {@code getOrStartProgress} or mutates the progress map.
     */
    private static int hcPlayerHasAdvancement(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ServerPolicyCodec.PLAYER_HAS_ADV_REQ_HDR_BYTES
            || inLen > ServerPolicyCodec.PLAYER_HAS_ADV_REQ_MAX_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_HAS_ADV_RESP_BYTES || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int advLen = HostCallCodec.getLe16(in, 4);
        if (ServerPolicyCodec.PLAYER_HAS_ADV_REQ_HDR_BYTES + advLen != inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0
            || !ServerPolicyCodec.isValidAdvancementIdBytes(in, 6, advLen)) {
            return ServerPolicyCodec.PLAYER_HAS_ADV_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null || srv.getAdvancements() == null) {
            return ServerPolicyCodec.PLAYER_HAS_ADV_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_HAS_ADV_RESP_BYTES;
        }
        String advId = new String(in, 6, advLen, java.nio.charset.StandardCharsets.US_ASCII);
        net.minecraft.resources.Identifier ident = net.minecraft.resources.Identifier.tryParse(advId);
        if (ident == null) {
            return ServerPolicyCodec.PLAYER_HAS_ADV_RESP_BYTES;
        }
        net.minecraft.advancements.AdvancementHolder holder = srv.getAdvancements().get(ident);
        if (holder == null) {
            return ServerPolicyCodec.PLAYER_HAS_ADV_RESP_BYTES;
        }
        net.minecraft.server.PlayerAdvancements pa = sp.getAdvancements();
        if (!(pa instanceof PlayerAdvancementsAccess acc)) {
            return ServerPolicyCodec.PLAYER_HAS_ADV_RESP_BYTES;
        }
        java.util.Map<net.minecraft.advancements.AdvancementHolder, net.minecraft.advancements.AdvancementProgress> map =
            acc.marrow$getProgress();
        net.minecraft.advancements.AdvancementProgress prog = map != null ? map.get(holder) : null;
        out[0] = (byte) (prog != null && prog.isDone() ? 2 : 1);
        return ServerPolicyCodec.PLAYER_HAS_ADV_RESP_BYTES;
    }

    private static int hcPlaySoundToPlayer(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.PLAY_SOUND_TO_PLAYER_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        long soundHash = HostCallCodec.getLe64(in, 4);
        double x = Double.longBitsToDouble(HostCallCodec.getLe64(in, 12));
        double y = Double.longBitsToDouble(HostCallCodec.getLe64(in, 20));
        double z = Double.longBitsToDouble(HostCallCodec.getLe64(in, 28));
        float volume = Float.intBitsToFloat(HostCallCodec.getLe32(in, 36));
        float pitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        int flags = HostCallCodec.getLe16(in, 44);
        int pad = HostCallCodec.getLe16(in, 46);
        if (pad != 0 || !ServerPolicyCodec.isValidPlaySoundToPlayerArgs(x, y, z, volume, pitch, flags)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0 || soundHash == 0L) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp) || sp.connection == null) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        net.minecraft.sounds.SoundEvent event = ad.resolveSoundByHash(soundHash);
        if (event == null) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        int srcOrd = com.marrow.hostcore.HudPhaseCodec.decodeSoundSourceOrdinal(flags);
        net.minecraft.sounds.SoundSource[] allSources = net.minecraft.sounds.SoundSource.values();
        if (srcOrd < 0 || srcOrd >= allSources.length) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (!tryConsumePlayerSoundSlot(srv, srv.getTickCount())) {
            return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
        }
        net.minecraft.core.Holder<net.minecraft.sounds.SoundEvent> holder = net.minecraft.core.Holder.direct(event);
        net.minecraft.sounds.SoundSource source = allSources[srcOrd];
        float normVol = volume == 0.0f ? 0.0f : volume;
        float normPitch = pitch == 0.0f ? 0.0f : pitch;
        long seed = sp.level() != null ? sp.level().getRandom().nextLong() : sp.getRandom().nextLong();
        boolean relative = (flags & com.marrow.hostcore.HostAbi.SOUND_UI_2D) != 0;
        if (relative) {
            sp.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundEntityPacket(
                holder, source, sp, normVol, normPitch, seed));
        } else {
            sp.connection.send(new net.minecraft.network.protocol.game.ClientboundSoundPacket(
                holder, source, x, y, z, normVol, normPitch, seed));
        }
        out[0] = 1;
        return ServerPolicyCodec.PLAYER_FOOD_POLICY_RESP_BYTES;
    }

    // =========================================================================
    // #1789: per-(MinecartBehavior, ownerSlot) minecart max-speed overrides
    // =========================================================================

    private static final Object MINECART_LOCK = new Object();
    private static final class MinecartSpeedEntry {
        final java.lang.ref.WeakReference<net.minecraft.world.entity.vehicle.minecart.AbstractMinecart> cartRef;
        final HashMap<Integer, Float> bySlot = new HashMap<>(2);
        float minSpeed;

        MinecartSpeedEntry(net.minecraft.world.entity.vehicle.minecart.AbstractMinecart cart) {
            this.cartRef = cart != null ? new java.lang.ref.WeakReference<>(cart) : null;
        }

        void recomputeMin() {
            float best = Float.POSITIVE_INFINITY;
            for (Float v : bySlot.values()) {
                float fv = v.floatValue();
                if (fv < best) best = fv;
            }
            this.minSpeed = best;
        }
    }
    /** Keyed by {@code AbstractMinecart.getBehavior()} (1:1 with cart; weak key + weak cartRef prevents retention). */
    private static final java.util.WeakHashMap<Object, MinecartSpeedEntry> MINECART_SPEEDS =
        new java.util.WeakHashMap<>();
    private static volatile boolean hasAnyMinecartMaxSpeed;

    static boolean hasAnyMinecartMaxSpeed() {
        return hasAnyMinecartMaxSpeed;
    }

    private static void clearAllMinecartMaxSpeeds() {
        if (!hasAnyMinecartMaxSpeed) {
            return;
        }
        synchronized (MINECART_LOCK) {
            MINECART_SPEEDS.clear();
            hasAnyMinecartMaxSpeed = false;
        }
    }

    /** Handles {@link com.marrow.hostcore.CombatEntityCodec#SYNC_OP_SET_MINECART_MAX_SPEED} (16 B -> 1 B bool). */
    static int hcSetMinecartMaxSpeed(
        MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != com.marrow.hostcore.CombatEntityCodec.MINECART_MAX_SPEED_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long entityBits = HostCallCodec.getLe64(in, 4);
        float speed = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (entityBits == 0L || !com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(speed)) {
            return 1;
        }
        if (srv == null || ad == null || !srv.isSameThread()
            || ad.isServerStoppingOrStopped() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        net.minecraft.world.entity.Entity e = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof net.minecraft.world.entity.vehicle.minecart.AbstractMinecart cart)
            || cart.isRemoved()
            || !(cart.level() instanceof ServerLevel)) {
            return 1;
        }
        net.minecraft.world.entity.vehicle.minecart.MinecartBehavior behavior = cart.getBehavior();
        if (behavior == null) {
            return 1;
        }
        out[0] = setMinecartMaxSpeedForKey(behavior, cart, ownerSlot, speed) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Sets ({@code 0.0..=4.0}) or clears (finite {@code < 0.0}) {@code ownerSlot}'s max-speed
     * override on {@code key} (the cart's {@code MinecartBehavior}). Lowest active slot wins.
     */
    static boolean setMinecartMaxSpeedForKey(
        Object key,
        net.minecraft.world.entity.vehicle.minecart.AbstractMinecart cart,
        int ownerSlot,
        float speed
    ) {
        if (key == null || ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !com.marrow.hostcore.CombatEntityCodec.isValidMinecartMaxSpeed(speed)) {
            return false;
        }
        Integer slotKey = Integer.valueOf(ownerSlot);
        synchronized (MINECART_LOCK) {
            MinecartSpeedEntry entry = MINECART_SPEEDS.get(key);
            if (speed < 0.0f) {
                if (entry != null && entry.bySlot.remove(slotKey) != null) {
                    if (entry.bySlot.isEmpty()) {
                        MINECART_SPEEDS.remove(key);
                        hasAnyMinecartMaxSpeed = !MINECART_SPEEDS.isEmpty();
                    } else {
                        entry.recomputeMin();
                    }
                }
                return true;
            }
            float norm = speed == 0.0f ? 0.0f : speed;
            boolean alreadyHasSlot = entry != null && entry.bySlot.containsKey(slotKey);
            if (!alreadyHasSlot && MINECART_SPEEDS.size() >= com.marrow.hostcore.CombatEntityCodec.MINECART_MAX_SPEED_MAX_PER_SLOT) {
                int slotCount = 0;
                Iterator<Map.Entry<Object, MinecartSpeedEntry>> it = MINECART_SPEEDS.entrySet().iterator();
                while (it.hasNext()) {
                    MinecartSpeedEntry cur = it.next().getValue();
                    if (cur.cartRef != null) {
                        net.minecraft.world.entity.vehicle.minecart.AbstractMinecart c = cur.cartRef.get();
                        if (c == null || c.isRemoved()) {
                            it.remove();
                            continue;
                        }
                    }
                    if (cur.bySlot.containsKey(slotKey)) {
                        slotCount++;
                    }
                }
                if (slotCount >= com.marrow.hostcore.CombatEntityCodec.MINECART_MAX_SPEED_MAX_PER_SLOT) {
                    hasAnyMinecartMaxSpeed = !MINECART_SPEEDS.isEmpty();
                    return false;
                }
            }
            if (entry == null) {
                entry = new MinecartSpeedEntry(cart);
                MINECART_SPEEDS.put(key, entry);
            }
            entry.bySlot.put(slotKey, Float.valueOf(norm));
            entry.recomputeMin();
            hasAnyMinecartMaxSpeed = true;
            return true;
        }
    }

    static double resolveMinecartMaxSpeedForKey(double orig, Object key, boolean inWater) {
        if (!hasAnyMinecartMaxSpeed || key == null) {
            return orig;
        }
        float min;
        synchronized (MINECART_LOCK) {
            MinecartSpeedEntry e = MINECART_SPEEDS.get(key);
            if (e == null) {
                return orig;
            }
            min = e.minSpeed;
        }
        double s = (double) min;
        return inWater ? s * 0.5 : s;
    }

    /**
     * {@code tailFilterReturn} on {@code OldMinecartBehavior.getMaxSpeed(ServerLevel)} and
     * {@code NewMinecartBehavior.getMaxSpeed(ServerLevel)}. Single {@code volatile boolean} read
     * with zero allocation when no override is active.
     */
    public static double filterMinecartMaxSpeed(
        double orig, net.minecraft.world.entity.vehicle.minecart.MinecartBehavior behavior
    ) {
        if (!hasAnyMinecartMaxSpeed || behavior == null) {
            return orig;
        }
        float min;
        net.minecraft.world.entity.vehicle.minecart.AbstractMinecart cart;
        synchronized (MINECART_LOCK) {
            MinecartSpeedEntry e = MINECART_SPEEDS.get(behavior);
            if (e == null) {
                return orig;
            }
            cart = e.cartRef != null ? e.cartRef.get() : null;
            if (cart == null || cart.isRemoved()) {
                MINECART_SPEEDS.remove(behavior);
                hasAnyMinecartMaxSpeed = !MINECART_SPEEDS.isEmpty();
                return orig;
            }
            min = e.minSpeed;
        }
        double s = (double) min;
        return cart.isInWater() ? s * 0.5 : s;
    }

    /**
     * {@code tailFilterReturn} on {@code MinecartFurnace.getMaxSpeed(ServerLevel)} so an explicit
     * per-cart override is not scaled down a second time by {@code MinecartFurnace}'s factor.
     */
    public static double filterMinecartEntityMaxSpeed(
        double orig, net.minecraft.world.entity.vehicle.minecart.AbstractMinecart cart
    ) {
        if (!hasAnyMinecartMaxSpeed || cart == null) {
            return orig;
        }
        return filterMinecartMaxSpeed(orig, cart.getBehavior());
    }

    static double clampOldMinecartHorizontalSpeedForKey(
        double vanillaCap, double horizontalDist, Object key, boolean inWater, boolean ridden
    ) {
        if (!hasAnyMinecartMaxSpeed || key == null) {
            return Math.min(vanillaCap, horizontalDist);
        }
        float min;
        synchronized (MINECART_LOCK) {
            MinecartSpeedEntry e = MINECART_SPEEDS.get(key);
            if (e == null) {
                return Math.min(vanillaCap, horizontalDist);
            }
            min = e.minSpeed;
        }
        double effective = inWater ? ((double) min) * 0.5 : (double) min;
        double needed = ridden ? effective / 0.75 : effective;
        return Math.min(Math.max(vanillaCap, needed), horizontalDist);
    }

    /**
     * {@code redirectInvoke} on the {@code Math.min(2.0, delta.horizontalDistance())} cap inside
     * {@code OldMinecartBehavior.moveAlongTrack(ServerLevel)}. Raises the {@code 2.0} cap only for
     * carts with an active {@code set_minecart_max_speed} override (accounting for the subsequent
     * {@code 0.75} rider multiplier when {@code isVehicle()} is true and water halving). Carts
     * without an override execute vanilla's exact {@code Math.min(vanillaCap, horizontalDist)}
     * behind a single {@code volatile boolean} read.
     */
    public static double clampOldMinecartHorizontalSpeed(
        double vanillaCap,
        double horizontalDist,
        net.minecraft.world.entity.vehicle.minecart.MinecartBehavior behavior
    ) {
        if (!hasAnyMinecartMaxSpeed || behavior == null) {
            return Math.min(vanillaCap, horizontalDist);
        }
        float min;
        net.minecraft.world.entity.vehicle.minecart.AbstractMinecart cart;
        synchronized (MINECART_LOCK) {
            MinecartSpeedEntry e = MINECART_SPEEDS.get(behavior);
            if (e == null) {
                return Math.min(vanillaCap, horizontalDist);
            }
            cart = e.cartRef != null ? e.cartRef.get() : null;
            if (cart == null || cart.isRemoved()) {
                MINECART_SPEEDS.remove(behavior);
                hasAnyMinecartMaxSpeed = !MINECART_SPEEDS.isEmpty();
                return Math.min(vanillaCap, horizontalDist);
            }
            min = e.minSpeed;
        }
        double effective = cart.isInWater() ? ((double) min) * 0.5 : (double) min;
        double needed = cart.isVehicle() ? effective / 0.75 : effective;
        return Math.min(Math.max(vanillaCap, needed), horizontalDist);
    }

    // =========================================================================
    // #1821: per-(player UUID, ownerSlot) server display-name overrides
    // =========================================================================

    private static final Object DISPLAY_NAME_LOCK = new Object();
    private static final HashMap<UUID, java.util.TreeMap<Integer, net.minecraft.network.chat.Component>> DISPLAY_NAMES_BY_PLAYER =
        new HashMap<>();
    private static int displayNameEntryCount;
    private static volatile Map<UUID, net.minecraft.network.chat.Component> displayNameSnapshot = Map.of();
    private static volatile boolean hasAnyPlayerDisplayName;

    static boolean hasAnyPlayerDisplayName() {
        return hasAnyPlayerDisplayName;
    }

    static net.minecraft.network.chat.Component getPlayerDisplayNameOverride(UUID uuid) {
        if (!hasAnyPlayerDisplayName || uuid == null) {
            return null;
        }
        return displayNameSnapshot.get(uuid);
    }

    private static void publishDisplayNameSnapshotLocked() {
        if (DISPLAY_NAMES_BY_PLAYER.isEmpty()) {
            displayNameSnapshot = Map.of();
            hasAnyPlayerDisplayName = false;
            return;
        }
        HashMap<UUID, net.minecraft.network.chat.Component> next = new HashMap<>(DISPLAY_NAMES_BY_PLAYER.size() * 2);
        for (var e : DISPLAY_NAMES_BY_PLAYER.entrySet()) {
            var last = e.getValue().lastEntry();
            if (last != null) {
                next.put(e.getKey(), last.getValue());
            }
        }
        displayNameSnapshot = next.isEmpty() ? Map.of() : Map.copyOf(next);
        hasAnyPlayerDisplayName = !displayNameSnapshot.isEmpty();
    }

    private static void broadcastDisplayNameUpdate(MinecraftServer srv, ServerPlayer sp) {
        if (srv == null || sp == null || sp.isRemoved() || sp.hasDisconnected()) {
            return;
        }
        net.minecraft.server.players.PlayerList pl = srv.getPlayerList();
        if (pl == null) {
            return;
        }
        pl.broadcastAll(new net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket(
            net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket.Action.UPDATE_DISPLAY_NAME, sp));
    }

    private static void broadcastDisplayNameUpdates(Mc264Adapter ad, java.util.Collection<UUID> uuids) {
        if (uuids == null || uuids.isEmpty() || ad == null || ad.isServerStoppingOrStopped()) {
            return;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isRunning() || srv.isStopped() || srv.getPlayerList() == null) {
            return;
        }
        Runnable task = () -> {
            if (ad.isServerStoppingOrStopped() || !srv.isRunning() || srv.isStopped()) {
                return;
            }
            net.minecraft.server.players.PlayerList pl = srv.getPlayerList();
            if (pl == null) {
                return;
            }
            for (UUID uuid : uuids) {
                ServerPlayer sp = pl.getPlayer(uuid);
                if (isEligibleMovementCheckPlayer(sp)) {
                    broadcastDisplayNameUpdate(srv, sp);
                }
            }
        };
        if (srv.isSameThread()) {
            task.run();
        } else {
            srv.execute(task);
        }
    }

    /**
     * Handles {@link ServerPolicyCodec#SYNC_OP_SET_PLAYER_DISPLAY_NAME}
     * ({@code slot:u32@0, player_id:u32@4, len:u16@8, pad:u16=0@10, utf8[len]@12 -> ok:u8}).
     */
    private static int hcSetPlayerDisplayName(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < ServerPolicyCodec.PLAYER_DISPLAY_NAME_HC_HDR_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        int len = (in[8] & 0xFF) | ((in[9] & 0xFF) << 8);
        int pad = (in[10] & 0xFF) | ((in[11] & 0xFF) << 8);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || pad != 0
            || inLen != ServerPolicyCodec.PLAYER_DISPLAY_NAME_HC_HDR_BYTES + len) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (playerId == 0 || len > ServerPolicyCodec.PLAYER_DISPLAY_NAME_JSON_MAX_BYTES
            || ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped() || srv.getPlayerList() == null) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleMovementCheckPlayer(sp)) {
            return 1;
        }
        final net.minecraft.network.chat.Component comp;
        if (len == 0) {
            comp = null;
        } else {
            com.marrow.hostcore.HostDiagRing diag = ad.runtime() != null ? ad.runtime().diagnostics() : null;
            comp = parsePlayerDisplayNameJson(srv, diag, in, ServerPolicyCodec.PLAYER_DISPLAY_NAME_HC_HDR_BYTES, len);
            if (comp == null) {
                return 1;
            }
        }
        UUID uuid = sp.getUUID();
        net.minecraft.network.chat.Component prevEff = getPlayerDisplayNameOverride(uuid);
        if (!setPlayerDisplayNameForUuid(uuid, ownerSlot, comp)) {
            return 1;
        }
        net.minecraft.network.chat.Component nextEff = getPlayerDisplayNameOverride(uuid);
        if (!java.util.Objects.equals(prevEff, nextEff)) {
            broadcastDisplayNameUpdate(srv, sp);
        }
        out[0] = 1;
        return 1;
    }

    /**
     * Strictly decodes and validates a non-empty JSON display name component ({@code <= 2048} B,
     * no NUL, no {@code click_event}, rendered plain text {@code <= 512} B).
     */
    static net.minecraft.network.chat.Component parsePlayerDisplayNameJson(
        MinecraftServer srv,
        com.marrow.hostcore.HostDiagRing diag,
        byte[] raw,
        int off,
        int len
    ) {
        if (len <= 0 || len > ServerPolicyCodec.PLAYER_DISPLAY_NAME_JSON_MAX_BYTES
            || raw == null || off < 0 || raw.length - off < len) {
            return null;
        }
        String text = com.marrow.hostcore.HudBridgeCodec.decodeStrictUtf8(raw, off, len);
        if (text == null || text.isEmpty() || text.indexOf('\0') >= 0) {
            return null;
        }
        com.mojang.serialization.DynamicOps<com.google.gson.JsonElement> ops = srv != null
            ? net.minecraft.resources.RegistryOps.create(com.mojang.serialization.JsonOps.INSTANCE, srv.registryAccess())
            : com.mojang.serialization.JsonOps.INSTANCE;
        net.minecraft.network.chat.Component comp = Mc264PlayerOps.parseJsonComponent(
            ops, text, false, diag, "PLAYER_DISPLAY_NAME_JSON_REJECTED", "PLAYER_DISPLAY_NAME_JSON_BAD"
        );
        if (comp == null) {
            return null;
        }
        int maxPlain = com.marrow.hostcore.CombatEntityCodec.ENTITY_NAME_MAX_BYTES;
        String plain = comp.getString(maxPlain + 1);
        if (plain != null && (plain.indexOf('\0') >= 0
            || plain.length() > maxPlain
            || plain.getBytes(java.nio.charset.StandardCharsets.UTF_8).length > maxPlain)) {
            return null;
        }
        return comp;
    }

    /**
     * Sets ({@code comp != null}) or clears ({@code comp == null}) {@code ownerSlot}'s display-name
     * override for {@code uuid}. Highest active slot wins.
     */
    static boolean setPlayerDisplayNameForUuid(
        UUID uuid, int ownerSlot, net.minecraft.network.chat.Component comp
    ) {
        if (uuid == null || ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return false;
        }
        Integer slotKey = Integer.valueOf(ownerSlot);
        synchronized (DISPLAY_NAME_LOCK) {
            java.util.TreeMap<Integer, net.minecraft.network.chat.Component> slots = DISPLAY_NAMES_BY_PLAYER.get(uuid);
            if (comp == null) {
                if (slots != null && slots.remove(slotKey) != null) {
                    displayNameEntryCount--;
                    if (slots.isEmpty()) {
                        DISPLAY_NAMES_BY_PLAYER.remove(uuid);
                    }
                    publishDisplayNameSnapshotLocked();
                }
                return true;
            }
            boolean exists = slots != null && slots.containsKey(slotKey);
            if (!exists && displayNameEntryCount >= ServerPolicyCodec.PLAYER_DISPLAY_NAME_MAX_RULES) {
                return false;
            }
            if (slots == null) {
                slots = new java.util.TreeMap<>();
                DISPLAY_NAMES_BY_PLAYER.put(uuid, slots);
            }
            slots.put(slotKey, comp);
            if (!exists) {
                displayNameEntryCount++;
            }
            publishDisplayNameSnapshotLocked();
            return true;
        }
    }

    private static java.util.List<UUID> clearPlayerDisplayNamesForSlot(int slot) {
        if (!hasAnyPlayerDisplayName) {
            return java.util.List.of();
        }
        Integer slotKey = Integer.valueOf(slot);
        java.util.ArrayList<UUID> changed = null;
        synchronized (DISPLAY_NAME_LOCK) {
            boolean dirty = false;
            var it = DISPLAY_NAMES_BY_PLAYER.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                var slots = e.getValue();
                if (!slots.containsKey(slotKey)) {
                    continue;
                }
                var prevLast = slots.lastEntry();
                net.minecraft.network.chat.Component prevEff = prevLast != null ? prevLast.getValue() : null;
                slots.remove(slotKey);
                displayNameEntryCount--;
                dirty = true;
                net.minecraft.network.chat.Component nextEff;
                if (slots.isEmpty()) {
                    it.remove();
                    nextEff = null;
                } else {
                    nextEff = slots.lastEntry().getValue();
                }
                if (!java.util.Objects.equals(prevEff, nextEff)) {
                    if (changed == null) changed = new java.util.ArrayList<>();
                    changed.add(e.getKey());
                }
            }
            if (dirty) {
                publishDisplayNameSnapshotLocked();
            }
        }
        return changed != null ? changed : java.util.List.of();
    }

    private static Set<UUID> clearAllPlayerDisplayNames() {
        if (!hasAnyPlayerDisplayName) {
            return Set.of();
        }
        synchronized (DISPLAY_NAME_LOCK) {
            Set<UUID> had = displayNameSnapshot.keySet();
            DISPLAY_NAMES_BY_PLAYER.clear();
            displayNameEntryCount = 0;
            displayNameSnapshot = Map.of();
            hasAnyPlayerDisplayName = false;
            return had;
        }
    }

    /**
     * {@code tailFilterReturn} on {@code Player.getDisplayName()}. Applies only to server-side
     * {@link ServerPlayer} instances; single {@code volatile boolean} read when idle.
     */
    public static net.minecraft.network.chat.Component filterPlayerDisplayName(
        net.minecraft.network.chat.Component orig, net.minecraft.world.entity.player.Player player
    ) {
        if (!hasAnyPlayerDisplayName || !(player instanceof ServerPlayer sp)) {
            return orig;
        }
        net.minecraft.network.chat.Component ov = displayNameSnapshot.get(sp.getUUID());
        return ov != null ? ov.copy() : orig;
    }

    /**
     * {@code tailFilterReturn} on {@code ServerPlayer.getTabListDisplayName()}. Single
     * {@code volatile boolean} read when idle.
     */
    public static net.minecraft.network.chat.Component filterTabListDisplayName(
        net.minecraft.network.chat.Component orig, ServerPlayer player
    ) {
        if (!hasAnyPlayerDisplayName || player == null) {
            return orig;
        }
        net.minecraft.network.chat.Component ov = displayNameSnapshot.get(player.getUUID());
        return ov != null ? ov.copy() : orig;
    }

    // =========================================================================
    // #1871: per-(mobType, targetType, ownerSlot) mob target rules (deny wins)
    // =========================================================================

    private static final Object MOB_TARGET_LOCK = new Object();
    private record MobTargetPair(long mobType, long targetType) {}
    private record SlotMobTargetKey(int slot, long mobType, long targetType) {}
    private static final HashMap<SlotMobTargetKey, Integer> MOB_TARGET_BY_SLOT = new HashMap<>();
    private static final int[] MOB_TARGET_SLOT_COUNTS = new int[ServerPolicyCodec.MAX_MOD_SLOTS];
    private static volatile Map<MobTargetPair, Integer> mobTargetSnapshot = Map.of();
    private static volatile boolean hasAnyMobTargetRule;

    static boolean hasAnyMobTargetRule() {
        return hasAnyMobTargetRule;
    }

    private static void publishMobTargetSnapshotLocked() {
        if (MOB_TARGET_BY_SLOT.isEmpty()) {
            mobTargetSnapshot = Map.of();
            hasAnyMobTargetRule = false;
            return;
        }
        HashMap<MobTargetPair, Integer> merged = new HashMap<>(MOB_TARGET_BY_SLOT.size() * 2);
        for (var e : MOB_TARGET_BY_SLOT.entrySet()) {
            MobTargetPair p = new MobTargetPair(e.getKey().mobType(), e.getKey().targetType());
            int v = e.getValue().intValue();
            Integer cur = merged.get(p);
            if (cur == null || v < cur.intValue()) {
                // DENY (-1) always wins over ALLOW (+1).
                merged.put(p, Integer.valueOf(v));
            }
        }
        mobTargetSnapshot = merged.isEmpty() ? Map.of() : Map.copyOf(merged);
        hasAnyMobTargetRule = !mobTargetSnapshot.isEmpty();
    }

    private static void clearAllMobTargetRules() {
        if (!hasAnyMobTargetRule) {
            return;
        }
        synchronized (MOB_TARGET_LOCK) {
            MOB_TARGET_BY_SLOT.clear();
            Arrays.fill(MOB_TARGET_SLOT_COUNTS, 0);
            mobTargetSnapshot = Map.of();
            hasAnyMobTargetRule = false;
        }
    }

    /** Handles {@link com.marrow.hostcore.CombatEntityCodec#SYNC_OP_MOB_TARGET_RULE} (24 B -> 1 B bool). */
    static int hcMobTargetRule(
        MinecraftServer srv, Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != com.marrow.hostcore.CombatEntityCodec.MOB_TARGET_RULE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long mobType = HostCallCodec.getLe64(in, 4);
        long targetType = HostCallCodec.getLe64(in, 12);
        int rule = HostCallCodec.getLe32(in, 20);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (mobType == 0L || targetType == 0L) {
            return 1;
        }
        if (srv == null || ad == null || !srv.isSameThread()
            || ad.isServerStoppingOrStopped() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        out[0] = setMobTargetRule(ownerSlot, mobType, targetType, rule) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /** Sets ({@code < 0} deny, {@code > 0} allow) or clears ({@code 0}) {@code ownerSlot}'s rule for {@code (mobType, targetType)}. */
    static boolean setMobTargetRule(int ownerSlot, long mobType, long targetType, int rawRule) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || mobType == 0L || targetType == 0L) {
            return false;
        }
        int rule = com.marrow.hostcore.CombatEntityCodec.normalizeMobTargetRule(rawRule);
        SlotMobTargetKey key = new SlotMobTargetKey(ownerSlot, mobType, targetType);
        synchronized (MOB_TARGET_LOCK) {
            Integer prev = MOB_TARGET_BY_SLOT.get(key);
            if (rule == com.marrow.hostcore.CombatEntityCodec.MOB_TARGET_DEFAULT) {
                if (prev != null) {
                    MOB_TARGET_BY_SLOT.remove(key);
                    MOB_TARGET_SLOT_COUNTS[ownerSlot]--;
                    publishMobTargetSnapshotLocked();
                }
                return true;
            }
            if (prev != null && prev.intValue() == rule) {
                return true;
            }
            if (prev == null) {
                if (MOB_TARGET_BY_SLOT.size() >= com.marrow.hostcore.CombatEntityCodec.MOB_TARGET_RULE_MAX_TOTAL
                    || MOB_TARGET_SLOT_COUNTS[ownerSlot] >= com.marrow.hostcore.CombatEntityCodec.MOB_TARGET_RULE_MAX_PER_SLOT) {
                    return false;
                }
                MOB_TARGET_SLOT_COUNTS[ownerSlot]++;
            }
            MOB_TARGET_BY_SLOT.put(key, Integer.valueOf(rule));
            publishMobTargetSnapshotLocked();
            return true;
        }
    }

    /** Returns the merged rule ({@code -1} deny, {@code 0} default, {@code 1} allow) for {@code (mobType, targetType)}. */
    static int resolveMobTargetRule(long mobType, long targetType) {
        if (!hasAnyMobTargetRule || mobType == 0L || targetType == 0L) {
            return 0;
        }
        Integer r = mobTargetSnapshot.get(new MobTargetPair(mobType, targetType));
        return r != null ? r.intValue() : 0;
    }

    /**
     * {@code tailFilterReturn} on {@code canAttack(LivingEntity)} for {@code Mob} and all 7
     * {@code 26.4.1} subclasses that override it ({@code TamableAnimal}, {@code EnderDragon},
     * {@code IronGolem}, {@code Dolphin}, {@code Breeze}, {@code AbstractIllager}, {@code Warden}).
     * Server-side only; single {@code volatile boolean} read when idle. {@code ALLOW} never
     * overrides self, removed/dead, invulnerable, or creative/spectator targets.
     */
    public static boolean filterMobCanAttack(
        boolean orig,
        net.minecraft.world.entity.Mob mob,
        net.minecraft.world.entity.LivingEntity target
    ) {
        if (!hasAnyMobTargetRule || mob == null || target == null || !(mob.level() instanceof ServerLevel)) {
            return orig;
        }
        long mh = Mc264SpawnHooks.entityTypeHash(mob.getType());
        long th = Mc264SpawnHooks.entityTypeHash(target.getType());
        int rule = resolveMobTargetRule(mh, th);
        if (rule == 0) {
            return orig;
        }
        if (rule < 0) {
            return false;
        }
        if (mob == target || target.isRemoved() || target.isDeadOrDying() || !target.canBeSeenAsEnemy()) {
            return false;
        }
        if (target instanceof net.minecraft.world.entity.player.Player p && (p.isCreative() || p.isSpectator())) {
            return false;
        }
        return true;
    }

    /**
     * {@code redirectInvoke} on {@code TargetingConditions$Selector.test(LivingEntity, ServerLevel)}
     * inside {@code TargetingConditions.test(ServerLevel, LivingEntity, LivingEntity)}.
     *
     * <p>Single {@code volatile boolean} idle fast path when no {@code mob_target_rule} is set.
     * Only consults rules when {@code isCombat} is {@code true} and {@code attacker} is a
     * server-side {@code Mob} (non-combat selectors such as breeding, tempt, panic, and gossip are
     * untouched). Delegates to {@link #filterMobCanAttack} so {@code ALLOW} accepts a rejected
     * selector (with the same untouchable-target guards) and {@code DENY} rejects an accepted one,
     * while all other {@code TargetingConditions.test} checks (self, {@code canBeSeenByAnyone},
     * {@code canAttack}, {@code isAlliedTo}, range/invisibility, and line of sight) stay intact.
     */
    public static boolean onTargetingSelectorTest(
        net.minecraft.world.entity.ai.targeting.TargetingConditions.Selector selector,
        net.minecraft.world.entity.LivingEntity target,
        ServerLevel level,
        boolean isCombat,
        net.minecraft.world.entity.LivingEntity attacker
    ) {
        boolean orig = selector == null || selector.test(target, level);
        if (!hasAnyMobTargetRule || !isCombat || level == null || target == null
            || !(attacker instanceof net.minecraft.world.entity.Mob mob)) {
            return orig;
        }
        return filterMobCanAttack(orig, mob, target);
    }

    // =========================================================================
    // #1585: server-side per-(ownerSlot, key) boss bars (ServerBossEvent)
    // =========================================================================

    record BossBarKey(int ownerSlot, long key) {}

    private static final Object BOSS_BAR_LOCK = new Object();
    private static final Map<BossBarKey, net.minecraft.server.level.ServerBossEvent> BOSS_BARS = new HashMap<>();
    private static final Map<Integer, Integer> BOSS_BAR_SLOT_COUNTS = new HashMap<>();
    private static volatile boolean hasAnyBossBar;

    static boolean hasAnyBossBar() {
        return hasAnyBossBar;
    }

    static int bossBarCount() {
        synchronized (BOSS_BAR_LOCK) {
            return BOSS_BARS.size();
        }
    }

    static int bossBarCountForSlot(int slot) {
        synchronized (BOSS_BAR_LOCK) {
            return BOSS_BAR_SLOT_COUNTS.getOrDefault(Integer.valueOf(slot), 0);
        }
    }

    static net.minecraft.server.level.ServerBossEvent getBossBar(int slot, long key) {
        synchronized (BOSS_BAR_LOCK) {
            return BOSS_BARS.get(new BossBarKey(slot, key));
        }
    }

    static net.minecraft.world.BossEvent.BossBarColor bossBarColor(int code) {
        return switch (code) {
            case 0 -> net.minecraft.world.BossEvent.BossBarColor.PINK;
            case 1 -> net.minecraft.world.BossEvent.BossBarColor.BLUE;
            case 2 -> net.minecraft.world.BossEvent.BossBarColor.RED;
            case 3 -> net.minecraft.world.BossEvent.BossBarColor.GREEN;
            case 4 -> net.minecraft.world.BossEvent.BossBarColor.YELLOW;
            case 5 -> net.minecraft.world.BossEvent.BossBarColor.PURPLE;
            case 6 -> net.minecraft.world.BossEvent.BossBarColor.WHITE;
            default -> null;
        };
    }

    static net.minecraft.world.BossEvent.BossBarOverlay bossBarOverlay(int code) {
        return switch (code) {
            case 0 -> net.minecraft.world.BossEvent.BossBarOverlay.PROGRESS;
            case 1 -> net.minecraft.world.BossEvent.BossBarOverlay.NOTCHED_6;
            case 2 -> net.minecraft.world.BossEvent.BossBarOverlay.NOTCHED_10;
            case 3 -> net.minecraft.world.BossEvent.BossBarOverlay.NOTCHED_12;
            case 4 -> net.minecraft.world.BossEvent.BossBarOverlay.NOTCHED_20;
            default -> null;
        };
    }

    private static int hcBossBarSet(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < ServerPolicyCodec.BOSS_BAR_RESP_BYTES || out.length < ServerPolicyCodec.BOSS_BAR_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen < ServerPolicyCodec.BOSS_BAR_SET_HC_HDR_BYTES
            || inLen > ServerPolicyCodec.BOSS_BAR_SET_HC_MAX_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long key = HostCallCodec.getLe64(in, 4);
        float progress = Float.intBitsToFloat(HostCallCodec.getLe32(in, 12));
        int colorCode = in[16] & 0xFF;
        int overlayCode = in[17] & 0xFF;
        int nameLen = HostCallCodec.getLe16(in, 18);
        int flags = HostCallCodec.getLe32(in, 20);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || (flags & ~ServerPolicyCodec.BOSS_BAR_FLAGS_MASK) != 0
            || colorCode >= ServerPolicyCodec.BOSS_BAR_COLOR_COUNT
            || overlayCode >= ServerPolicyCodec.BOSS_BAR_OVERLAY_COUNT
            || !Float.isFinite(progress) || progress < 0.0f || progress > 1.0f
            || inLen != ServerPolicyCodec.BOSS_BAR_SET_HC_HDR_BYTES + nameLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean isJson = (flags & ServerPolicyCodec.BOSS_BAR_FLAG_JSON) != 0;
        int maxName = isJson ? ServerPolicyCodec.BOSS_BAR_NAME_JSON_MAX_BYTES : ServerPolicyCodec.BOSS_BAR_NAME_MAX_BYTES;
        if (nameLen > maxName) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int off = ServerPolicyCodec.BOSS_BAR_SET_HC_HDR_BYTES;
        for (int i = 0; i < nameLen; i++) {
            if (in[off + i] == 0) {
                return HostCallCodec.HC_ERR_BAD_ARG;
            }
        }
        String text = nameLen == 0 ? "" : com.marrow.hostcore.HudBridgeCodec.decodeStrictUtf8(in, off, nameLen);
        if (text == null || text.indexOf('\0') >= 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
        }
        final net.minecraft.network.chat.Component comp;
        if (isJson) {
            if (nameLen == 0) {
                return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
            }
            HostCoreRuntime rt = ad.runtime();
            HostDiagRing diag = rt != null ? rt.diagnostics() : null;
            com.mojang.serialization.DynamicOps<com.google.gson.JsonElement> ops = srv.registryAccess() != null
                ? srv.registryAccess().createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE)
                : com.mojang.serialization.JsonOps.INSTANCE;
            comp = Mc264PlayerOps.parseEntityNameJsonComponent(ops, text, diag);
            if (comp == null) {
                return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
            }
        } else {
            comp = nameLen == 0
                ? net.minecraft.network.chat.Component.empty()
                : net.minecraft.network.chat.Component.literal(text);
        }
        out[0] = setBossBar(ownerSlot, key, comp, progress, colorCode, overlayCode, flags) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
    }

    static boolean setBossBar(
        int ownerSlot,
        long key,
        net.minecraft.network.chat.Component name,
        float progress,
        int colorCode,
        int overlayCode,
        int flags
    ) {
        net.minecraft.world.BossEvent.BossBarColor color = bossBarColor(colorCode);
        net.minecraft.world.BossEvent.BossBarOverlay overlay = bossBarOverlay(overlayCode);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || name == null || color == null || overlay == null
            || (flags & ~ServerPolicyCodec.BOSS_BAR_FLAGS_MASK) != 0
            || !Float.isFinite(progress) || progress < 0.0f || progress > 1.0f) {
            return false;
        }
        float normP = progress == 0.0f ? 0.0f : progress;
        boolean darken = (flags & ServerPolicyCodec.BOSS_BAR_FLAG_DARKEN_SKY) != 0;
        boolean music = (flags & ServerPolicyCodec.BOSS_BAR_FLAG_PLAY_MUSIC) != 0;
        boolean fog = (flags & ServerPolicyCodec.BOSS_BAR_FLAG_CREATE_FOG) != 0;
        BossBarKey bk = new BossBarKey(ownerSlot, key);
        net.minecraft.server.level.ServerBossEvent bar;
        boolean created = false;
        synchronized (BOSS_BAR_LOCK) {
            bar = BOSS_BARS.get(bk);
            if (bar == null) {
                Integer slotKey = Integer.valueOf(ownerSlot);
                int slotCnt = BOSS_BAR_SLOT_COUNTS.getOrDefault(slotKey, 0);
                if (slotCnt >= ServerPolicyCodec.BOSS_BAR_MAX_PER_SLOT
                    || BOSS_BARS.size() >= ServerPolicyCodec.BOSS_BAR_MAX_GLOBAL) {
                    return false;
                }
                bar = new net.minecraft.server.level.ServerBossEvent(UUID.randomUUID(), name, color, overlay);
                BOSS_BARS.put(bk, bar);
                BOSS_BAR_SLOT_COUNTS.put(slotKey, Integer.valueOf(slotCnt + 1));
                hasAnyBossBar = true;
                created = true;
            }
        }
        if (!created) {
            bar.setName(name);
            bar.setColor(color);
            bar.setOverlay(overlay);
        }
        bar.setProgress(normP);
        bar.setDarkenScreen(darken);
        bar.setPlayBossMusic(music);
        bar.setCreateWorldFog(fog);
        return true;
    }

    private static int hcBossBarSetPlayer(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < ServerPolicyCodec.BOSS_BAR_RESP_BYTES || out.length < ServerPolicyCodec.BOSS_BAR_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.BOSS_BAR_SET_PLAYER_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long key = HostCallCodec.getLe64(in, 4);
        int playerId = HostCallCodec.getLe32(in, 12);
        int visByte = in[16] & 0xFF;
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || visByte > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
        }
        net.minecraft.server.level.ServerBossEvent bar = getBossBar(ownerSlot, key);
        if (bar == null) {
            return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (visByte == 1) {
            if (!isEligibleMovementCheckPlayer(sp)) {
                return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
            }
            bar.addPlayer(sp);
            out[0] = 1;
            return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
        }
        if (sp != null) {
            safeRemoveBossBarPlayer(bar, sp);
        } else {
            ServerPlayer match = null;
            for (ServerPlayer p : bar.getPlayers()) {
                if (p.getId() == playerId) {
                    match = p;
                    break;
                }
            }
            if (match != null) {
                safeRemoveBossBarPlayer(bar, match);
            }
        }
        out[0] = 1;
        return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
    }

    private static int hcBossBarRemove(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < ServerPolicyCodec.BOSS_BAR_RESP_BYTES || out.length < ServerPolicyCodec.BOSS_BAR_RESP_BYTES) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.BOSS_BAR_REMOVE_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long key = HostCallCodec.getLe64(in, 4);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
        }
        out[0] = removeBossBar(ownerSlot, key) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.BOSS_BAR_RESP_BYTES;
    }

    static boolean removeBossBar(int ownerSlot, long key) {
        net.minecraft.server.level.ServerBossEvent removed;
        synchronized (BOSS_BAR_LOCK) {
            removed = BOSS_BARS.remove(new BossBarKey(ownerSlot, key));
            if (removed == null) {
                return false;
            }
            Integer slotKey = Integer.valueOf(ownerSlot);
            int next = BOSS_BAR_SLOT_COUNTS.getOrDefault(slotKey, 1) - 1;
            if (next <= 0) BOSS_BAR_SLOT_COUNTS.remove(slotKey);
            else BOSS_BAR_SLOT_COUNTS.put(slotKey, Integer.valueOf(next));
            hasAnyBossBar = !BOSS_BARS.isEmpty();
        }
        safeRemoveAllBossBarPlayers(removed);
        return true;
    }

    private static void safeRemoveBossBarPlayer(net.minecraft.server.level.ServerBossEvent bar, ServerPlayer sp) {
        if (bar != null && sp != null && sp.connection != null) {
            bar.removePlayer(sp);
        }
    }

    private static void safeRemoveAllBossBarPlayers(net.minecraft.server.level.ServerBossEvent bar) {
        if (bar != null && !bar.getPlayers().isEmpty()) {
            bar.removeAllPlayers();
        }
    }

    // -----------------------------------------------------------------------
    // #1969: WorldWrite.waypoint_set / waypoint_remove (locator bar)
    // -----------------------------------------------------------------------

    private record WaypointKey(int ownerSlot, UUID playerUuid, long key) {}
    private record WaypointOwnerPlayer(int ownerSlot, UUID playerUuid) {}
    record WaypointEntry(
        UUID waypointUuid,
        ResourceKey<Level> dimension,
        int x,
        int y,
        int z,
        int color,
        ResourceKey<net.minecraft.world.waypoints.WaypointStyleAsset> style
    ) {}

    private static final long WAYPOINT_STYLE_DEFAULT_HASH = Xxh64.hash("minecraft:default");
    private static final long WAYPOINT_STYLE_BOWTIE_HASH = Xxh64.hash("minecraft:bowtie");
    private static final Object WAYPOINT_LOCK = new Object();
    private static final Map<WaypointKey, WaypointEntry> WAYPOINTS = new HashMap<>();
    private static final Map<WaypointOwnerPlayer, Integer> WAYPOINT_OWNER_PLAYER_COUNTS = new HashMap<>();
    private static volatile boolean hasAnyWaypoint;

    static boolean hasAnyWaypoint() {
        return hasAnyWaypoint;
    }

    static int waypointCountForTest() {
        synchronized (WAYPOINT_LOCK) {
            return WAYPOINTS.size();
        }
    }

    /** Computes a deterministic, domain-separated RFC 4122 v3 UUID scoped to {@code (ownerSlot, key)}. */
    static UUID waypointUuid(int ownerSlot, long key) {
        byte[] raw = ("marrow:waypoint:v1:" + ownerSlot + ":" + Long.toUnsignedString(key))
            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
        return UUID.nameUUIDFromBytes(raw);
    }

    /** Resolves {@code styleHash} to a {@code WaypointStyleAsset} key, or {@code null} when unknown. */
    static ResourceKey<net.minecraft.world.waypoints.WaypointStyleAsset> resolveWaypointStyle(
        Mc264Adapter ad,
        long styleHash
    ) {
        if (styleHash == 0L || styleHash == WAYPOINT_STYLE_DEFAULT_HASH) {
            return net.minecraft.world.waypoints.WaypointStyleAssets.DEFAULT;
        }
        if (styleHash == WAYPOINT_STYLE_BOWTIE_HASH) {
            return net.minecraft.world.waypoints.WaypointStyleAssets.BOWTIE;
        }
        com.marrow.hostcore.VirtualPackV2 vp = null;
        if (ad != null && ad.runtime() != null) {
            vp = ad.runtime().getVirtualPack();
        }
        if (vp == null) {
            return null;
        }
        final Identifier[] found = { null };
        for (String ns : vp.getNamespaces(false)) {
            if (ns == null || ns.isEmpty()) continue;
            final String assetPrefix = "assets/" + ns + "/";
            vp.listResources(ns, "waypoint_style", (path, bytes) -> {
                if (found[0] != null || path == null || !path.endsWith(".json")) return;
                String rel = path.startsWith(assetPrefix) ? path.substring(assetPrefix.length()) : path;
                if (!rel.startsWith("waypoint_style/")) return;
                String name = rel.substring("waypoint_style/".length(), rel.length() - ".json".length());
                if (name.isEmpty()) return;
                String idStr = ns + ":" + name;
                if (Xxh64.hash(idStr) == styleHash) {
                    found[0] = Identifier.tryParse(idStr);
                }
            });
            if (found[0] != null) {
                return ResourceKey.create(net.minecraft.world.waypoints.WaypointStyleAssets.ROOT_ID, found[0]);
            }
        }
        return null;
    }

    private static net.minecraft.world.waypoints.Waypoint.Icon buildWaypointIcon(
        int color,
        ResourceKey<net.minecraft.world.waypoints.WaypointStyleAsset> style
    ) {
        net.minecraft.world.waypoints.Waypoint.Icon icon = new net.minecraft.world.waypoints.Waypoint.Icon();
        icon.style = style;
        icon.color = color == ServerPolicyCodec.WAYPOINT_COLOR_DEFAULT
            ? java.util.Optional.empty()
            : java.util.Optional.of(Integer.valueOf(color & 0x00FF_FFFF));
        return icon;
    }

    private static void decWaypointCountLocked(int ownerSlot, UUID playerUuid) {
        WaypointOwnerPlayer op = new WaypointOwnerPlayer(ownerSlot, playerUuid);
        Integer cur = WAYPOINT_OWNER_PLAYER_COUNTS.get(op);
        if (cur == null || cur.intValue() <= 1) {
            WAYPOINT_OWNER_PLAYER_COUNTS.remove(op);
        } else {
            WAYPOINT_OWNER_PLAYER_COUNTS.put(op, Integer.valueOf(cur.intValue() - 1));
        }
    }

    /**
     * Upserts a waypoint for {@code (ownerSlot, playerUuid, key)} and emits the matching
     * {@link net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket}s into {@code sink}.
     * Returns {@code 0} when rejected (cap), {@code 1} on add, {@code 2} on position-only update,
     * {@code 3} on icon-change replace (remove + add), or {@code 4} on identical no-op.
     */
    static int upsertWaypoint(
        int ownerSlot,
        UUID playerUuid,
        long key,
        ResourceKey<Level> dim,
        int x,
        int y,
        int z,
        int color,
        ResourceKey<net.minecraft.world.waypoints.WaypointStyleAsset> style,
        java.util.function.Consumer<net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket> sink
    ) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || playerUuid == null || dim == null || style == null
            || !ServerPolicyCodec.isValidWaypointArgs(x, y, z, color)) {
            return 0;
        }
        // Prune any stale-dimension waypoints for this player first.
        java.util.List<UUID> stale = drainWaypointsForPlayerDimMismatch(playerUuid, dim);
        if (sink != null && !stale.isEmpty()) {
            for (UUID u : stale) {
                sink.accept(net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket.removeWaypoint(u));
            }
        }
        WaypointKey wk = new WaypointKey(ownerSlot, playerUuid, key);
        WaypointOwnerPlayer op = new WaypointOwnerPlayer(ownerSlot, playerUuid);
        UUID wpUuid = waypointUuid(ownerSlot, key);
        WaypointEntry next = new WaypointEntry(wpUuid, dim, x, y, z, color, style);
        int action;
        synchronized (WAYPOINT_LOCK) {
            WaypointEntry prev = WAYPOINTS.get(wk);
            if (prev == null) {
                int cur = WAYPOINT_OWNER_PLAYER_COUNTS.getOrDefault(op, Integer.valueOf(0)).intValue();
                if (cur >= ServerPolicyCodec.WAYPOINT_MAX_PER_MOD_PLAYER
                    || WAYPOINTS.size() >= ServerPolicyCodec.WAYPOINT_MAX_GLOBAL) {
                    return 0;
                }
                WAYPOINTS.put(wk, next);
                WAYPOINT_OWNER_PLAYER_COUNTS.put(op, Integer.valueOf(cur + 1));
                hasAnyWaypoint = true;
                action = 1;
            } else if (prev.color() != color || !prev.style().equals(style)) {
                WAYPOINTS.put(wk, next);
                action = 3;
            } else if (prev.x() != x || prev.y() != y || prev.z() != z) {
                WAYPOINTS.put(wk, next);
                action = 2;
            } else {
                action = 4;
            }
        }
        if (sink != null && action != 4) {
            net.minecraft.world.waypoints.Waypoint.Icon icon = buildWaypointIcon(color, style);
            net.minecraft.core.Vec3i vec = new net.minecraft.core.Vec3i(x, y, z);
            if (action == 1) {
                sink.accept(net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket.addWaypointPosition(wpUuid, icon, vec));
            } else if (action == 2) {
                sink.accept(net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket.updateWaypointPosition(wpUuid, icon, vec));
            } else {
                // 26.4.1 TrackedWaypoint.Vec3iWaypoint.update only replaces vector, not icon.
                sink.accept(net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket.removeWaypoint(wpUuid));
                sink.accept(net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket.addWaypointPosition(wpUuid, icon, vec));
            }
        }
        return action;
    }

    static boolean removeWaypointEntry(
        int ownerSlot,
        UUID playerUuid,
        long key,
        java.util.function.Consumer<net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket> sink
    ) {
        if (!hasAnyWaypoint || playerUuid == null) {
            return false;
        }
        WaypointEntry removed;
        synchronized (WAYPOINT_LOCK) {
            removed = WAYPOINTS.remove(new WaypointKey(ownerSlot, playerUuid, key));
            if (removed == null) {
                return false;
            }
            decWaypointCountLocked(ownerSlot, playerUuid);
            hasAnyWaypoint = !WAYPOINTS.isEmpty();
        }
        if (sink != null) {
            sink.accept(net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket.removeWaypoint(removed.waypointUuid()));
        }
        return true;
    }

    private static java.util.List<UUID> drainWaypointsForPlayerDimMismatch(UUID playerUuid, ResourceKey<Level> curDim) {
        if (!hasAnyWaypoint || playerUuid == null || curDim == null) {
            return java.util.List.of();
        }
        java.util.List<UUID> removed = null;
        synchronized (WAYPOINT_LOCK) {
            if (WAYPOINTS.isEmpty()) return java.util.List.of();
            Iterator<Map.Entry<WaypointKey, WaypointEntry>> it = WAYPOINTS.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (playerUuid.equals(e.getKey().playerUuid()) && !curDim.equals(e.getValue().dimension())) {
                    if (removed == null) removed = new java.util.ArrayList<>();
                    removed.add(e.getValue().waypointUuid());
                    decWaypointCountLocked(e.getKey().ownerSlot(), playerUuid);
                    it.remove();
                }
            }
            hasAnyWaypoint = !WAYPOINTS.isEmpty();
        }
        return removed != null ? removed : java.util.List.of();
    }

    /** Clears and untracks any waypoints belonging to {@code player} whose dimension no longer matches. */
    static void onPlayerDimensionCheck(ServerPlayer player) {
        if (player == null || player.level() == null) {
            return;
        }
        if (hasAnyCustomSleeper) {
            CustomSleep cs = CUSTOM_SLEEPERS.get(player.getUUID());
            if (cs != null && !player.level().dimension().equals(cs.dim())) {
                clearCustomSleepForPlayer(player.getUUID());
            }
        }
        if (!hasAnyWaypoint) {
            return;
        }
        java.util.List<UUID> stale = drainWaypointsForPlayerDimMismatch(player.getUUID(), player.level().dimension());
        if (!stale.isEmpty() && !player.isRemoved() && player.connection != null) {
            for (UUID u : stale) {
                player.connection.send(net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket.removeWaypoint(u));
            }
        }
    }

    private static void pruneWaypointsOnTick(MinecraftServer srv) {
        if (!hasAnyWaypoint || srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return;
        }
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp != null && !sp.isRemoved()) {
                onPlayerDimensionCheck(sp);
            }
        }
    }

    private static void clearWaypointsForPlayer(UUID playerUuid) {
        if (!hasAnyWaypoint || playerUuid == null) {
            return;
        }
        synchronized (WAYPOINT_LOCK) {
            if (WAYPOINTS.isEmpty()) return;
            Iterator<Map.Entry<WaypointKey, WaypointEntry>> it = WAYPOINTS.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (playerUuid.equals(e.getKey().playerUuid())) {
                    decWaypointCountLocked(e.getKey().ownerSlot(), playerUuid);
                    it.remove();
                }
            }
            hasAnyWaypoint = !WAYPOINTS.isEmpty();
        }
    }

    private static void clearWaypointsForSlot(Mc264Adapter ad, int slot) {
        if (!hasAnyWaypoint) {
            return;
        }
        java.util.List<Map.Entry<UUID, UUID>> removed = null;
        synchronized (WAYPOINT_LOCK) {
            if (WAYPOINTS.isEmpty()) return;
            Iterator<Map.Entry<WaypointKey, WaypointEntry>> it = WAYPOINTS.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                if (e.getKey().ownerSlot() == slot) {
                    if (removed == null) removed = new java.util.ArrayList<>();
                    removed.add(Map.entry(e.getKey().playerUuid(), e.getValue().waypointUuid()));
                    decWaypointCountLocked(slot, e.getKey().playerUuid());
                    it.remove();
                }
            }
            hasAnyWaypoint = !WAYPOINTS.isEmpty();
        }
        if (removed != null && ad != null && !ad.isServerStoppingOrStopped()) {
            MinecraftServer srv = ad.server();
            if (srv != null) {
                final var list = removed;
                Runnable send = () -> sendWaypointRemovals(srv, list);
                if (srv.isSameThread()) send.run(); else srv.execute(send);
            }
        }
    }

    private static void sendWaypointRemovals(MinecraftServer srv, java.util.List<Map.Entry<UUID, UUID>> list) {
        if (srv == null || srv.getPlayerList() == null || list == null || list.isEmpty()) {
            return;
        }
        for (var pair : list) {
            ServerPlayer sp = srv.getPlayerList().getPlayer(pair.getKey());
            if (sp != null && !sp.isRemoved() && sp.connection != null) {
                sp.connection.send(net.minecraft.network.protocol.game.ClientboundTrackedWaypointPacket.removeWaypoint(pair.getValue()));
            }
        }
    }

    private static void clearWaypointsOnStop(MinecraftServer srv) {
        if (!hasAnyWaypoint) {
            return;
        }
        java.util.List<Map.Entry<UUID, UUID>> drained;
        synchronized (WAYPOINT_LOCK) {
            if (WAYPOINTS.isEmpty()) {
                drained = java.util.List.of();
            } else {
                drained = new java.util.ArrayList<>(WAYPOINTS.size());
                for (var e : WAYPOINTS.entrySet()) {
                    drained.add(Map.entry(e.getKey().playerUuid(), e.getValue().waypointUuid()));
                }
            }
            WAYPOINTS.clear();
            WAYPOINT_OWNER_PLAYER_COUNTS.clear();
            hasAnyWaypoint = false;
        }
        if (!drained.isEmpty() && srv != null && srv.isSameThread()) {
            sendWaypointRemovals(srv, drained);
        }
    }

    private static void clearAllWaypoints() {
        synchronized (WAYPOINT_LOCK) {
            WAYPOINTS.clear();
            WAYPOINT_OWNER_PLAYER_COUNTS.clear();
            hasAnyWaypoint = false;
        }
    }

    private static int hcWaypointSet(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.WAYPOINT_SET_SYNC_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        long key = HostCallCodec.getLe64(in, 8);
        int x = HostCallCodec.getLe32(in, 16);
        int y = HostCallCodec.getLe32(in, 20);
        int z = HostCallCodec.getLe32(in, 24);
        int color = HostCallCodec.getLe32(in, 28);
        long styleHash = HostCallCodec.getLe64(in, 32);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidWaypointArgs(x, y, z, color)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped() || srv.getPlayerList() == null) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || sp.connection == null || sp.level() == null
            || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return 1;
        }
        ResourceKey<net.minecraft.world.waypoints.WaypointStyleAsset> style = resolveWaypointStyle(ad, styleHash);
        if (style == null) {
            return 1;
        }
        int act = upsertWaypoint(
            ownerSlot, sp.getUUID(), key, sp.level().dimension(),
            x, y, z, color, style, sp.connection::send
        );
        out[0] = act != 0 ? (byte) 1 : (byte) 0;
        return 1;
    }

    private static int hcWaypointRemove(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.WAYPOINT_REMOVE_SYNC_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        long key = HostCallCodec.getLe64(in, 8);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped() || playerId == 0 || !hasAnyWaypoint) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped() || srv.getPlayerList() == null) {
            return 1;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return 1;
        }
        boolean ok = removeWaypointEntry(
            ownerSlot, sp.getUUID(), key,
            sp.connection != null ? sp.connection::send : null
        );
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    private static void clearBossBarsOnStop(MinecraftServer srv) {
        if (!hasAnyBossBar) {
            return;
        }
        java.util.List<net.minecraft.server.level.ServerBossEvent> drained;
        synchronized (BOSS_BAR_LOCK) {
            drained = BOSS_BARS.isEmpty() ? java.util.List.of() : new java.util.ArrayList<>(BOSS_BARS.values());
            BOSS_BARS.clear();
            BOSS_BAR_SLOT_COUNTS.clear();
            hasAnyBossBar = false;
        }
        if (srv != null && srv.isSameThread()) {
            for (net.minecraft.server.level.ServerBossEvent bar : drained) {
                safeRemoveAllBossBarPlayers(bar);
            }
        }
    }

    // =========================================================================
    // #1588: server-side per-slot game-event listeners and bounded rings
    // =========================================================================

    record GameEventListenerKey(int ownerSlot, long key) {}

    record GameEventListenerEntry(
        int ownerSlot, long key, int dim, double x, double y, double z, double radiusSq, int flags
    ) {}

    /** Fixed-capacity circular buffer of {@link ServerPolicyCodec#GAME_EVENT_RING_CAP} 64-byte game events for one slot. */
    static final class GameEventRing {
        private static final int CAP = ServerPolicyCodec.GAME_EVENT_RING_CAP;
        private final long[] seq = new long[CAP];
        private final long[] listenerKey = new long[CAP];
        private final long[] eventHash = new long[CAP];
        private final int[] dim = new int[CAP];
        private final int[] blockState = new int[CAP];
        private final double[] x = new double[CAP];
        private final double[] y = new double[CAP];
        private final double[] z = new double[CAP];
        private final long[] sourceEntity = new long[CAP];
        private int head;
        private int size;
        private long nextSeq = 1L;

        synchronized long push(
            long lKey, long evHash, int d, double px, double py, double pz, long srcEnt, int bState
        ) {
            int idx = (head + size) % CAP;
            if (size == CAP) {
                head = (head + 1) % CAP;
            } else {
                size++;
            }
            long s = nextSeq++;
            seq[idx] = s;
            listenerKey[idx] = lKey;
            eventHash[idx] = evHash;
            dim[idx] = d;
            blockState[idx] = bState;
            x[idx] = px;
            y[idx] = py;
            z[idx] = pz;
            sourceEntity[idx] = srcEnt;
            return s;
        }

        synchronized int encodeAfter(long afterSeq, int maxCount, byte[] out, int outOff) {
            int written = 0;
            int at = outOff;
            for (int i = 0; i < size && written < maxCount; i++) {
                int idx = (head + i) % CAP;
                if (Long.compareUnsigned(seq[idx], afterSeq) <= 0) {
                    continue;
                }
                HostCallCodec.putLe64(out, at, seq[idx]);
                HostCallCodec.putLe64(out, at + 8, listenerKey[idx]);
                HostCallCodec.putLe64(out, at + 16, eventHash[idx]);
                HostCallCodec.putLe32(out, at + 24, dim[idx]);
                HostCallCodec.putLe32(out, at + 28, blockState[idx]);
                HostCallCodec.putLe64(out, at + 32, Double.doubleToRawLongBits(x[idx]));
                HostCallCodec.putLe64(out, at + 40, Double.doubleToRawLongBits(y[idx]));
                HostCallCodec.putLe64(out, at + 48, Double.doubleToRawLongBits(z[idx]));
                HostCallCodec.putLe64(out, at + 56, sourceEntity[idx]);
                at += ServerPolicyCodec.GAME_EVENT_INFO_WIRE_BYTES;
                written++;
            }
            return written;
        }
    }

    private static final Object GE_LOCK = new Object();
    private static final Map<GameEventListenerKey, GameEventListenerEntry> GE_LISTENERS = new HashMap<>();
    private static final Map<Integer, Integer> GE_SLOT_COUNTS = new HashMap<>();
    private static final ConcurrentHashMap<Integer, GameEventRing> GE_RINGS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ResourceKey<net.minecraft.world.level.gameevent.GameEvent>, Long> GE_HASH_CACHE =
        new ConcurrentHashMap<>();
    private static final GameEventListenerEntry[] EMPTY_GE_LISTENERS = new GameEventListenerEntry[0];
    private static volatile GameEventListenerEntry[] geListenersSnapshot = EMPTY_GE_LISTENERS;
    private static volatile boolean hasAnyGameEventListener;

    static boolean hasAnyGameEventListener() {
        return hasAnyGameEventListener;
    }

    static int gameEventListenerCount() {
        synchronized (GE_LOCK) {
            return GE_LISTENERS.size();
        }
    }

    /**
     * {@code redirectInvoke} on {@code PlayerList.broadcast} inside {@code ServerLevel.runBlockEvents}.
     * Always executes vanilla's broadcast, then relays {@code ClientboundBlockEventPacket} to
     * posed-scene clients when the source block lies inside a registered posed space with a linked
     * {@code sceneId != 0}. Single volatile read when no posed spaces exist.
     */
    public static void onServerBlockEventBroadcast(
        net.minecraft.server.players.PlayerList playerList,
        net.minecraft.world.entity.player.Player except,
        double x, double y, double z, double radius,
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey,
        net.minecraft.network.protocol.Packet<?> packet
    ) {
        if (playerList != null) {
            playerList.broadcast(except, x, y, z, radius, dimKey, packet);
        }
        if (Mc264PosedSpaceRegistry.SERVER.activeSpaceCount() == 0
            || playerList == null
            || dimKey == null
            || !(packet instanceof net.minecraft.network.protocol.game.ClientboundBlockEventPacket pkt)) {
            return;
        }
        Mc264PosedSpaceRegistry.relayBlockEvent(playerList, dimKey, radius, pkt);
    }

    /**
     * {@code redirectInvoke} on {@code PlayerList.broadcast} inside {@code ServerLevel.levelEvent}.
     * Always executes vanilla's broadcast, then relays non-global {@code ClientboundLevelEventPacket}
     * to {@code world_dim} when the source block lies inside a registered posed space with
     * {@code POSED_SPACE_FLAG_AUDIO_PARTICLES} enabled. Single volatile read when no posed spaces exist.
     */
    public static void onServerLevelEventBroadcast(
        net.minecraft.server.players.PlayerList playerList,
        net.minecraft.world.entity.player.Player except,
        double x, double y, double z, double radius,
        net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level> dimKey,
        net.minecraft.network.protocol.Packet<?> packet
    ) {
        if (playerList != null) {
            playerList.broadcast(except, x, y, z, radius, dimKey, packet);
        }
        if (Mc264PosedSpaceRegistry.SERVER.activeSpaceCount() == 0
            || playerList == null
            || dimKey == null
            || !(packet instanceof net.minecraft.network.protocol.game.ClientboundLevelEventPacket pkt)
            || pkt.isGlobalEvent()) {
            return;
        }
        Mc264PosedSpaceRegistry.relayLevelEvent(playerList, except, dimKey, radius, pkt);
    }

    /**
     * {@code HEAD} hook on {@code ServerLevel.gameEvent(Holder, Vec3, GameEvent$Context)}.
     * Single volatile read and zero allocation when no mod has registered a listener.
     */
    public static void onServerGameEvent(
        ServerLevel level,
        net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> event,
        net.minecraft.world.phys.Vec3 pos,
        net.minecraft.world.level.gameevent.GameEvent.Context ctx
    ) {
        if (!hasAnyGameEventListener || level == null || event == null || pos == null) {
            return;
        }
        if (!Double.isFinite(pos.x) || !Double.isFinite(pos.y) || !Double.isFinite(pos.z)) {
            return;
        }
        GameEventListenerEntry[] snap = geListenersSnapshot;
        if (snap.length == 0) {
            return;
        }
        int dim = fastDimId(level);
        int lastMatchedSlot = -1;
        boolean resolved = false;
        long evHash = 0L;
        long srcEnt = 0L;
        int bState = 0;
        for (int i = 0; i < snap.length; i++) {
            GameEventListenerEntry l = snap[i];
            if (l.ownerSlot() == lastMatchedSlot || l.dim() != dim) {
                continue;
            }
            double dx = pos.x - l.x();
            double dy = pos.y - l.y();
            double dz = pos.z - l.z();
            if (dx * dx + dy * dy + dz * dz > l.radiusSq()) {
                continue;
            }
            if ((l.flags() & ServerPolicyCodec.GAME_EVENT_LISTEN_CHECK_OCCLUSION) != 0
                && isVibrationOccluded(level, pos, l.x(), l.y(), l.z())) {
                continue;
            }
            if (!resolved) {
                evHash = resolveGameEventHash(event);
                if (evHash == 0L) {
                    return;
                }
                if (ctx != null) {
                    net.minecraft.world.entity.Entity se = ctx.sourceEntity();
                    if (se != null) {
                        int rawId = se.getId();
                        if (rawId > 0) {
                            srcEnt = Mc264Adapter.liveEntityId(rawId);
                        }
                    }
                    net.minecraft.world.level.block.state.BlockState as = ctx.affectedState();
                    if (as != null) {
                        bState = net.minecraft.world.level.block.Block.getId(as);
                    }
                }
                resolved = true;
            }
            GameEventRing ring = GE_RINGS.computeIfAbsent(Integer.valueOf(l.ownerSlot()), k -> new GameEventRing());
            ring.push(l.key(), evHash, dim, pos.x, pos.y, pos.z, srcEnt, bState);
            lastMatchedSlot = l.ownerSlot();
        }
    }

    /** Records a pre-resolved game event against active listeners (for 18-JAR unit tests without a live {@code ServerLevel}). */
    static int recordGameEventForTest(
        long evHash, int dim, double px, double py, double pz, long srcEnt, int bState, boolean occluded
    ) {
        if (!hasAnyGameEventListener || evHash == 0L) {
            return 0;
        }
        GameEventListenerEntry[] snap = geListenersSnapshot;
        int lastMatchedSlot = -1;
        int hits = 0;
        for (GameEventListenerEntry l : snap) {
            if (l.ownerSlot() == lastMatchedSlot || l.dim() != dim) continue;
            double dx = px - l.x(), dy = py - l.y(), dz = pz - l.z();
            if (dx * dx + dy * dy + dz * dz > l.radiusSq()) continue;
            if ((l.flags() & ServerPolicyCodec.GAME_EVENT_LISTEN_CHECK_OCCLUSION) != 0 && occluded) continue;
            GE_RINGS.computeIfAbsent(Integer.valueOf(l.ownerSlot()), k -> new GameEventRing())
                .push(l.key(), evHash, dim, px, py, pz, srcEnt, bState);
            lastMatchedSlot = l.ownerSlot();
            hits++;
        }
        return hits;
    }

    /**
     * Exact equivalent of {@code 26.4.1}'s {@code private static VibrationSystem.Listener.isOccluded}
     * using public vanilla APIs (zero reflection, no extra hook target class).
     */
    static boolean isVibrationOccluded(Level level, net.minecraft.world.phys.Vec3 origin, double lx, double ly, double lz) {
        net.minecraft.world.phys.Vec3 from = new net.minecraft.world.phys.Vec3(
            net.minecraft.util.Mth.floor(origin.x) + 0.5d,
            net.minecraft.util.Mth.floor(origin.y) + 0.5d,
            net.minecraft.util.Mth.floor(origin.z) + 0.5d);
        net.minecraft.world.phys.Vec3 to = new net.minecraft.world.phys.Vec3(
            net.minecraft.util.Mth.floor(lx) + 0.5d,
            net.minecraft.util.Mth.floor(ly) + 0.5d,
            net.minecraft.util.Mth.floor(lz) + 0.5d);
        for (net.minecraft.core.Direction dir : net.minecraft.core.Direction.values()) {
            net.minecraft.world.phys.Vec3 shifted = from.relative(dir, 1.0E-5F);
            net.minecraft.world.level.ClipBlockStateContext clip =
                new net.minecraft.world.level.ClipBlockStateContext(
                    shifted, to, s -> s.is(net.minecraft.tags.BlockTags.OCCLUDES_VIBRATION_SIGNALS));
            if (level.isBlockInLine(clip).getType() != net.minecraft.world.phys.HitResult.Type.BLOCK) {
                return false;
            }
        }
        return true;
    }

    private static long resolveGameEventHash(
        net.minecraft.core.Holder<net.minecraft.world.level.gameevent.GameEvent> holder
    ) {
        var keyOpt = holder.unwrapKey();
        if (keyOpt.isPresent()) {
            var rk = keyOpt.get();
            Long cached = GE_HASH_CACHE.get(rk);
            if (cached != null) {
                return cached.longValue();
            }
            long h = com.marrow.hostcore.Xxh64.hash(rk.identifier().toString());
            GE_HASH_CACHE.putIfAbsent(rk, Long.valueOf(h));
            return h;
        }
        if (holder.isBound()) {
            var id = net.minecraft.core.registries.BuiltInRegistries.GAME_EVENT.getKey(holder.value());
            if (id != null) {
                return com.marrow.hostcore.Xxh64.hash(id.toString());
            }
        }
        return 0L;
    }

    private static int hcGameEventListen(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.GAME_EVENT_LISTEN_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long key = HostCallCodec.getLe64(in, 4);
        int dim = HostCallCodec.getLe32(in, 12);
        double x = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double y = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        double z = Double.longBitsToDouble(HostCallCodec.getLe64(in, 32));
        float radius = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        int flags = HostCallCodec.getLe32(in, 44);
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidGameEventListenArgs(x, y, z, radius, flags)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        out[0] = setGameEventListener(ownerSlot, key, dim, x, y, z, radius, flags) ? (byte) 1 : (byte) 0;
        return 1;
    }

    static boolean setGameEventListener(
        int ownerSlot, long key, int dim, double x, double y, double z, float radius, int flags
    ) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS
            || !ServerPolicyCodec.isValidGameEventListenArgs(x, y, z, radius, flags)) {
            return false;
        }
        GameEventListenerKey lk = new GameEventListenerKey(ownerSlot, key);
        Integer slotKey = Integer.valueOf(ownerSlot);
        synchronized (GE_LOCK) {
            if (radius <= 0.0f) {
                if (GE_LISTENERS.remove(lk) != null) {
                    int next = GE_SLOT_COUNTS.getOrDefault(slotKey, 1) - 1;
                    if (next <= 0) GE_SLOT_COUNTS.remove(slotKey);
                    else GE_SLOT_COUNTS.put(slotKey, Integer.valueOf(next));
                    publishGameEventListenersLocked();
                }
                return true;
            }
            boolean exists = GE_LISTENERS.containsKey(lk);
            if (!exists) {
                int cnt = GE_SLOT_COUNTS.getOrDefault(slotKey, 0);
                if (cnt >= ServerPolicyCodec.GAME_EVENT_LISTEN_MAX_PER_SLOT
                    || GE_LISTENERS.size() >= ServerPolicyCodec.GAME_EVENT_LISTEN_MAX_GLOBAL) {
                    return false;
                }
                GE_SLOT_COUNTS.put(slotKey, Integer.valueOf(cnt + 1));
            }
            double rd = radius;
            GE_LISTENERS.put(lk, new GameEventListenerEntry(ownerSlot, key, dim, x, y, z, rd * rd, flags));
            publishGameEventListenersLocked();
            return true;
        }
    }

    private static int hcGameEvents(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 4 || out.length < 4) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || inLen != ServerPolicyCodec.GAME_EVENTS_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long afterSeq = HostCallCodec.getLe64(in, 4);
        long reqMax = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 12));
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return 4;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return 4;
        }
        return pollGameEvents(ownerSlot, afterSeq, (int) Math.min(reqMax, ServerPolicyCodec.GAME_EVENT_POLL_MAX), out, Math.min(outCap, out.length));
    }

    static int pollGameEvents(int ownerSlot, long afterSeq, int maxCount, byte[] out, int outCap) {
        int fit = (outCap - 4) / ServerPolicyCodec.GAME_EVENT_INFO_WIRE_BYTES;
        int want = Math.min(Math.max(0, maxCount), Math.min(fit, ServerPolicyCodec.GAME_EVENT_POLL_MAX));
        GameEventRing ring = want > 0 ? GE_RINGS.get(Integer.valueOf(ownerSlot)) : null;
        int n = ring != null ? ring.encodeAfter(afterSeq, want, out, 4) : 0;
        HostCallCodec.putLe32(out, 0, n);
        return 4 + n * ServerPolicyCodec.GAME_EVENT_INFO_WIRE_BYTES;
    }

    private static void publishGameEventListenersLocked() {
        if (GE_LISTENERS.isEmpty()) {
            hasAnyGameEventListener = false;
            geListenersSnapshot = EMPTY_GE_LISTENERS;
            return;
        }
        GameEventListenerEntry[] arr = GE_LISTENERS.values().toArray(new GameEventListenerEntry[0]);
        java.util.Arrays.sort(arr, (a, b) -> {
            int c = Integer.compare(a.ownerSlot(), b.ownerSlot());
            return c != 0 ? c : Long.compareUnsigned(a.key(), b.key());
        });
        geListenersSnapshot = arr;
        hasAnyGameEventListener = true;
    }

    private static void clearAllGameEvents() {
        synchronized (GE_LOCK) {
            GE_LISTENERS.clear();
            GE_SLOT_COUNTS.clear();
            hasAnyGameEventListener = false;
            geListenersSnapshot = EMPTY_GE_LISTENERS;
        }
        GE_RINGS.clear();
    }

    /** Clamps online players back to vanilla {@code 20} and clears food/hunger overrides before server stop saves. */
    static void onBeforeServerStop(Mc264Adapter ad, MinecraftServer srv) {
        clearAllGameEvents();
        clearAllWearScales();
        clearServerBoatFriction();
        clearAllMinecartMaxSpeeds();
        clearAllMobTargetRules();
        clearAllBlockPickItems();
        clearAllCustomSleepers();
        Mc264WeaponAmmoRules.resetServer();
        clearAllWaypoints();
        clearAllPlayerDisplayNames();
        Set<UUID> hadSprintBlocked;
        synchronized (SPRINT_LOCK) {
            hadSprintBlocked = sprintBlockedSnapshot;
            SPRINT_BLOCKED_BY_PLAYER.clear();
            sprintBlockedSnapshot = Set.of();
            hasAnySprintBlocked = false;
        }
        if (ad != null && srv != null && srv.isSameThread() && !hadSprintBlocked.isEmpty() && srv.getPlayerList() != null) {
            for (UUID uuid : hadSprintBlocked) {
                ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
                if (sp != null && !sp.isRemoved()) {
                    syncSprintBlockedToClient(sp, false);
                }
            }
        }
        clearBossBarsOnStop(srv);
        clearWaypointsOnStop(srv);
        Map<UUID, Integer> hadFoodMax;
        synchronized (FOOD_LOCK) {
            hadFoodMax = foodMaxSnapshot;
            FOOD_MAX_BY_PLAYER.clear();
            HUNGER_RULES_BY_PLAYER.clear();
            EXHAUSTION_SCALE_BY_PLAYER.clear();
            exhaustionScaleSnapshot = Map.of();
            hasAnyExhaustionScale = false;
            FOOD_DATA_MAX.clear();
            foodMaxSnapshot = Map.of();
            hungerRulesSnapshot = Map.of();
            hasAnyFoodMax = false;
            hasAnyHungerRulesOff = false;
            hasAnyFoodMaxOrClient = clientFoodMax != ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
        }
        if (ad != null && srv != null && srv.isSameThread() && !hadFoodMax.isEmpty() && srv.getPlayerList() != null) {
            for (UUID uuid : hadFoodMax.keySet()) {
                ServerPlayer sp = srv.getPlayerList().getPlayer(uuid);
                if (sp != null && !sp.isRemoved()) {
                    applyFoodMaxToPlayer(sp, ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT, true);
                }
            }
        }
    }

    /** Thread-safely clears all server runtime policies owned by {@code slot}. */
    public static void clearSlot(int slot) {
        clearSlot(null, slot);
    }

    /**
     * Thread-safely clears all server runtime policies owned by {@code slot}. When {@code ad} has
     * a live server, clamps and re-syncs any online player whose effective {@code food_max} changed
     * (immediately on the server thread, or via {@code srv.execute} when called off-thread).
     */
    public static void clearSlot(Mc264Adapter ad, int slot) {
        if (slot < 0 || slot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return;
        }
        Mc264BlockCollider.clearServerSlot(slot);
        Mc264EntityBases.clearRaidWavesForSlot(slot);
        clearBlockPickItemsForSlot(slot);
        clearCustomSleepForSlot(slot);
        clearWaypointsForSlot(ad, slot);
        synchronized (MG_LOCK) {
            if (MG_WATCH_SLOT_COUNTS[slot] > 0) {
                MG_WATCHES.removeIf(k -> k.ownerSlot() == slot);
                MG_WATCH_SLOT_COUNTS[slot] = 0;
                bumpMobGriefLocked();
            }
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
        synchronized (MAP_SCAN_LOCK) {
            if (!MAP_SCAN_ENTRIES.isEmpty()
                && MAP_SCAN_ENTRIES.keySet().removeIf(k -> k.ownerSlot() == slot)) {
                publishMapScanSnapshotLocked();
            }
            if (slot >= 0 && slot < ServerPolicyCodec.MAX_MOD_SLOTS && MAP_SCAN_FOR_SLOT_COUNTS[slot] > 0) {
                MAP_SCAN_FOR_ENTRIES.keySet().removeIf(k -> k.ownerSlot() == slot);
                MAP_SCAN_FOR_SLOT_COUNTS[slot] = 0;
                publishMapScanForSnapshotLocked();
            }
        }
        if (slot >= 0 && slot < ServerPolicyCodec.MAX_MOD_SLOTS) {
            synchronized (MAP_OFF_MAP_LOCK) {
                int w = slot >>> 6;
                long bit = 1L << (slot & 63);
                if ((MAP_OFF_MAP_SLOTS[w] & bit) != 0L) {
                    MAP_OFF_MAP_SLOTS[w] &= ~bit;
                    hasAnyMapOffMapMarker = anyMapOffMapSlotLocked();
                }
            }
        }
        synchronized (MERGE_LOCK) {
            if (ITEM_MERGE_RULES.keySet().removeIf(k -> k.ownerSlot() == slot)) {
                publishMergeSnapshotLocked();
            }
        }
        synchronized (GE_LOCK) {
            if (GE_SLOT_COUNTS.remove(Integer.valueOf(slot)) != null) {
                GE_LISTENERS.keySet().removeIf(k -> k.ownerSlot() == slot);
                publishGameEventListenersLocked();
            }
        }
        GE_RINGS.remove(Integer.valueOf(slot));
        if (hasAnyMobTargetRule) {
            synchronized (MOB_TARGET_LOCK) {
                if (MOB_TARGET_SLOT_COUNTS[slot] > 0) {
                    MOB_TARGET_BY_SLOT.keySet().removeIf(k -> k.slot() == slot);
                    MOB_TARGET_SLOT_COUNTS[slot] = 0;
                    publishMobTargetSnapshotLocked();
                }
            }
        }
        java.util.List<UUID> dnChanged = clearPlayerDisplayNamesForSlot(slot);
        if (!dnChanged.isEmpty()) {
            broadcastDisplayNameUpdates(ad, dnChanged);
        }
        if (hasAnyMinecartMaxSpeed) {
            Integer mcSlot = Integer.valueOf(slot);
            synchronized (MINECART_LOCK) {
                Iterator<Map.Entry<Object, MinecartSpeedEntry>> it = MINECART_SPEEDS.entrySet().iterator();
                while (it.hasNext()) {
                    MinecartSpeedEntry e = it.next().getValue();
                    if (e.bySlot.remove(mcSlot) != null) {
                        if (e.bySlot.isEmpty()) it.remove();
                        else e.recomputeMin();
                    }
                }
                hasAnyMinecartMaxSpeed = !MINECART_SPEEDS.isEmpty();
            }
        }
        synchronized (BOAT_LOCK) {
            if (BOAT_FRICTION_SLOT_COUNTS.remove(Integer.valueOf(slot)) != null) {
                BOAT_FRICTION_ENTRIES.keySet().removeIf(k -> k.ownerSlot() == slot);
                publishBoatFrictionSnapshotLocked();
            }
        }
        synchronized (WEAR_LOCK) {
            if (!WEAR_RULES_BY_PLAYER.isEmpty()) {
                Integer wSlot = Integer.valueOf(slot);
                boolean dirty = false;
                Iterator<Map.Entry<UUID, Map<Integer, Map<Long, Float>>>> it = WEAR_RULES_BY_PLAYER.entrySet().iterator();
                while (it.hasNext()) {
                    Map<Integer, Map<Long, Float>> bySlot = it.next().getValue();
                    Map<Long, Float> removed = bySlot.remove(wSlot);
                    if (removed != null) {
                        wearRuleCountGlobal -= removed.size();
                        dirty = true;
                        if (bySlot.isEmpty()) it.remove();
                    }
                }
                if (dirty) publishWearSnapshotLocked();
            }
        }
        java.util.List<net.minecraft.server.level.ServerBossEvent> removedBars = null;
        if (hasAnyBossBar) {
            synchronized (BOSS_BAR_LOCK) {
                if (BOSS_BAR_SLOT_COUNTS.remove(Integer.valueOf(slot)) != null) {
                    Iterator<Map.Entry<BossBarKey, net.minecraft.server.level.ServerBossEvent>> bit = BOSS_BARS.entrySet().iterator();
                    while (bit.hasNext()) {
                        var be = bit.next();
                        if (be.getKey().ownerSlot() == slot) {
                            if (removedBars == null) removedBars = new java.util.ArrayList<>();
                            removedBars.add(be.getValue());
                            bit.remove();
                        }
                    }
                    hasAnyBossBar = !BOSS_BARS.isEmpty();
                }
            }
        }
        if (removedBars != null && ad != null && !ad.isServerStoppingOrStopped()) {
            MinecraftServer srv = ad.server();
            if (srv != null) {
                final var rb = removedBars;
                Runnable drop = () -> { for (var bar : rb) safeRemoveAllBossBarPlayers(bar); };
                if (srv.isSameThread()) drop.run(); else srv.execute(drop);
            }
        }
        Map<UUID, Integer> foodChanged = null;
        synchronized (FOOD_LOCK) {
            Integer slotKey = Integer.valueOf(slot);
            if (!FOOD_MAX_BY_PLAYER.isEmpty()) {
                boolean dirty = false;
                Iterator<Map.Entry<UUID, Map<Integer, Integer>>> it = FOOD_MAX_BY_PLAYER.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<UUID, Map<Integer, Integer>> e = it.next();
                    Map<Integer, Integer> bySlot = e.getValue();
                    int before = resolveHighestFoodMax(bySlot);
                    if (bySlot.remove(slotKey) != null) {
                        dirty = true;
                        int after = resolveHighestFoodMax(bySlot);
                        if (bySlot.isEmpty()) {
                            it.remove();
                        }
                        if (after != before) {
                            if (foodChanged == null) foodChanged = new HashMap<>();
                            foodChanged.put(e.getKey(), Integer.valueOf(after));
                        }
                    }
                }
                if (dirty) {
                    publishFoodMaxSnapshotLocked();
                }
            }
            if (!HUNGER_RULES_BY_PLAYER.isEmpty()) {
                boolean dirty = false;
                Iterator<Map.Entry<UUID, Map<Integer, Integer>>> it = HUNGER_RULES_BY_PLAYER.entrySet().iterator();
                while (it.hasNext()) {
                    Map<Integer, Integer> bySlot = it.next().getValue();
                    if (bySlot.remove(slotKey) != null) {
                        dirty = true;
                        if (bySlot.isEmpty()) it.remove();
                    }
                }
                if (dirty) {
                    publishHungerRulesSnapshotLocked();
                }
            }
            if (!EXHAUSTION_SCALE_BY_PLAYER.isEmpty()) {
                boolean dirty = false;
                Iterator<Map.Entry<UUID, Map<Integer, Float>>> it = EXHAUSTION_SCALE_BY_PLAYER.entrySet().iterator();
                while (it.hasNext()) {
                    Map<Integer, Float> bySlot = it.next().getValue();
                    if (bySlot.remove(slotKey) != null) {
                        dirty = true;
                        if (bySlot.isEmpty()) it.remove();
                    }
                }
                if (dirty) {
                    publishExhaustionScaleSnapshotLocked();
                }
            }
        }
        java.util.List<UUID> sprintUnblocked = null;
        synchronized (SPRINT_LOCK) {
            if (!SPRINT_BLOCKED_BY_PLAYER.isEmpty()) {
                Integer sKey = Integer.valueOf(slot);
                Iterator<Map.Entry<UUID, Set<Integer>>> it = SPRINT_BLOCKED_BY_PLAYER.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<UUID, Set<Integer>> e = it.next();
                    if (e.getValue().remove(sKey) && e.getValue().isEmpty()) {
                        if (sprintUnblocked == null) sprintUnblocked = new java.util.ArrayList<>(2);
                        sprintUnblocked.add(e.getKey());
                        it.remove();
                    }
                }
                if (sprintUnblocked != null) {
                    publishSprintBlockedSnapshotLocked();
                }
            }
        }
        if (sprintUnblocked != null && ad != null && !ad.isServerStoppingOrStopped()) {
            MinecraftServer srv = ad.server();
            if (srv != null) {
                final java.util.List<UUID> su = sprintUnblocked;
                if (srv.isSameThread()) {
                    applySprintUnblocked(srv, su);
                } else {
                    srv.execute(() -> applySprintUnblocked(srv, su));
                }
            }
        }
        if (foodChanged != null && ad != null && !ad.isServerStoppingOrStopped()) {
            MinecraftServer srv = ad.server();
            if (srv != null) {
                final Map<UUID, Integer> fc = foodChanged;
                if (srv.isSameThread()) {
                    applyFoodMaxChanges(srv, fc);
                } else {
                    srv.execute(() -> applyFoodMaxChanges(srv, fc));
                }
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
        net.minecraft.world.food.FoodData fd = player.getFoodData();
        if (fd != null && hasAnyFoodMax) {
            synchronized (FOOD_LOCK) { FOOD_DATA_MAX.remove(fd); }
        }
        if (hasAnyBossBar) {
            java.util.List<net.minecraft.server.level.ServerBossEvent> snap;
            synchronized (BOSS_BAR_LOCK) {
                snap = BOSS_BARS.isEmpty() ? java.util.List.of() : new java.util.ArrayList<>(BOSS_BARS.values());
            }
            for (var bar : snap) safeRemoveBossBarPlayer(bar, player);
        }
        onPlayerLeave(player.getUUID());
    }

    static void onPlayerLeave(UUID uuid) {
        if (uuid == null) {
            return;
        }
        MOVE_DISCONTINUITIES.remove(uuid);
        clearCustomSleepForPlayer(uuid);
        clearWaypointsForPlayer(uuid);
        if (hasAnyPlayerDisplayName) {
            synchronized (DISPLAY_NAME_LOCK) {
                var removedDn = DISPLAY_NAMES_BY_PLAYER.remove(uuid);
                if (removedDn != null) {
                    displayNameEntryCount -= removedDn.size();
                    publishDisplayNameSnapshotLocked();
                }
            }
        }
        synchronized (MOVE_LOCK) {
            boolean removed = MOVE_DISABLED_BY_PLAYER.remove(uuid) != null;
            MOVE_AUDIT_LAST_NS.keySet().removeIf(k -> uuid.equals(k.playerUuid()));
            if (removed) {
                publishMoveSnapshotLocked();
            }
        }
        synchronized (FOOD_LOCK) {
            if (FOOD_MAX_BY_PLAYER.remove(uuid) != null) { publishFoodMaxSnapshotLocked(); }
            if (HUNGER_RULES_BY_PLAYER.remove(uuid) != null) { publishHungerRulesSnapshotLocked(); }
            if (EXHAUSTION_SCALE_BY_PLAYER.remove(uuid) != null) { publishExhaustionScaleSnapshotLocked(); }
        }
        synchronized (SPRINT_LOCK) {
            if (SPRINT_BLOCKED_BY_PLAYER.remove(uuid) != null) { publishSprintBlockedSnapshotLocked(); }
        }
        synchronized (WEAR_LOCK) {
            Map<Integer, Map<Long, Float>> removed = WEAR_RULES_BY_PLAYER.remove(uuid);
            if (removed != null) {
                for (Map<Long, Float> r : removed.values()) {
                    wearRuleCountGlobal -= r.size();
                }
                publishWearSnapshotLocked();
            }
        }
    }

    /** Clears all server runtime policies (world load, server stop, uninstall). */
    public static void reset() {
        MOVE_DISCONTINUITIES.clear();
        cachedRecipeKeyMgr = null;
        cachedRecipeKeys = null;
        clearAllCustomSleepers();
        REMOTE_MERCHANT_MENUS.clear();
        hasRemoteMerchantMenus = false;
        Mc264Brigadier.clearActiveServerContexts();
        Mc264BlockCollider.resetServer();
        Mc264EntityBases.clearAllRaidWaves();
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
        synchronized (MAP_SCAN_LOCK) {
            MAP_SCAN_FOR_ENTRIES.clear();
            Arrays.fill(MAP_SCAN_FOR_SLOT_COUNTS, 0);
            mapScanForSeq = 0L;
            hasAnyMapScanFor = false;
            hasAnyMapScanRule = false;
            mapScanForSnapshot = EMPTY_MAP_SCAN_FOR;
        }
        synchronized (MAP_CREATE_LOCK) {
            mapCreateTick = Integer.MIN_VALUE;
            mapCreateCountInTick = 0;
        }
        synchronized (MAP_OFF_MAP_LOCK) {
            Arrays.fill(MAP_OFF_MAP_SLOTS, 0L);
            hasAnyMapOffMapMarker = false;
        }
        synchronized (MERGE_LOCK) {
            ITEM_MERGE_RULES.clear();
            hasAnyItemMergeRule = false;
            itemMergeSnapshot = MergeSnapshot.EMPTY;
        }
        synchronized (BOSS_BAR_LOCK) {
            BOSS_BARS.clear();
            BOSS_BAR_SLOT_COUNTS.clear();
            hasAnyBossBar = false;
        }
        clearAllGameEvents();
        clearAllWearScales();
        clearServerBoatFriction();
        clearRemoteBoatFriction();
        clearAllMinecartMaxSpeeds();
        clearAllMobTargetRules();
        clearAllBlockPickItems();
        Set<UUID> hadDisplayNames = clearAllPlayerDisplayNames();
        if (!hadDisplayNames.isEmpty()) {
            broadcastDisplayNameUpdates(Mc264Adapter.activeAdapter(), hadDisplayNames);
        }
        resetPlayerSoundBudget();
        Mc264ItemComponents.resetConsumeState();
        Mc264PortBeOps.resetPendingUnpackLoot();
        synchronized (SPRINT_LOCK) {
            SPRINT_BLOCKED_BY_PLAYER.clear();
            sprintBlockedSnapshot = Set.of();
            hasAnySprintBlocked = false;
            clientSprintBlocked = false;
        }
        synchronized (FOOD_LOCK) {
            FOOD_MAX_BY_PLAYER.clear();
            HUNGER_RULES_BY_PLAYER.clear();
            EXHAUSTION_SCALE_BY_PLAYER.clear();
            FOOD_DATA_MAX.clear();
            foodMaxSnapshot = Map.of();
            hungerRulesSnapshot = Map.of();
            exhaustionScaleSnapshot = Map.of();
            hasAnyFoodMax = false;
            hasAnyHungerRulesOff = false;
            hasAnyExhaustionScale = false;
            clientFoodMax = ServerPolicyCodec.PLAYER_FOOD_MAX_DEFAULT;
            clientLocalFoodData = null;
            hasAnyFoodMaxOrClient = false;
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
        synchronized (MG_LOCK) {
            MG_WATCHES.clear();
            Arrays.fill(MG_WATCH_SLOT_COUNTS, 0);
            hasAnyMobGriefWatch = false;
            mgRuleSeq++;
            mgSnapshot = MobGriefSnapshot.EMPTY;
        }
        lastRemoveBlockCancelled = false;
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

    /** Classifies a {@link net.minecraft.world.entity.PortalProcessor}'s portal block without reflection (#1915). */
    static int classifyPortalKind(net.minecraft.world.entity.PortalProcessor proc) {
        if (proc == null) {
            return HostCoreRuntime.PORTAL_KIND_OTHER;
        }
        if (Blocks.NETHER_PORTAL instanceof net.minecraft.world.level.block.Portal np && proc.isSamePortal(np)) {
            return HostCoreRuntime.PORTAL_KIND_NETHER;
        }
        if (Blocks.END_PORTAL instanceof net.minecraft.world.level.block.Portal ep && proc.isSamePortal(ep)) {
            return HostCoreRuntime.PORTAL_KIND_END;
        }
        if (Blocks.END_GATEWAY instanceof net.minecraft.world.level.block.Portal eg && proc.isSamePortal(eg)) {
            return HostCoreRuntime.PORTAL_KIND_END_GATEWAY;
        }
        return HostCoreRuntime.PORTAL_KIND_OTHER;
    }

    /**
     * Infers the destination dimension ID for {@code .PortalTravel} without calling
     * {@code Portal.getPortalDestination} (avoiding chunk loads and portal/End-platform creation).
     */
    static int resolvePortalTargetDim(
        net.minecraft.resources.ResourceKey<Level> fromKey,
        net.minecraft.resources.ResourceKey<Level> respawnKey,
        int kind,
        int fromDim
    ) {
        if (kind == HostCoreRuntime.PORTAL_KIND_NETHER) {
            return Level.NETHER.equals(fromKey)
                ? Mc264WorldIdentity.dimensionId(Level.OVERWORLD)
                : Mc264WorldIdentity.dimensionId(Level.NETHER);
        }
        if (kind == HostCoreRuntime.PORTAL_KIND_END) {
            if (Level.END.equals(fromKey)) {
                return Mc264WorldIdentity.dimensionId(respawnKey != null ? respawnKey : Level.OVERWORLD);
            }
            return Mc264WorldIdentity.dimensionId(Level.END);
        }
        return fromDim;
    }

    /**
     * Redirect target for {@code PortalProcessor.getPortalDestination} inside {@code Entity.handlePortal} (#1915).
     * Dispatches cancellable {@code .PortalTravel} before destination resolution; when cancelled, sets
     * portal cooldown, clears {@code entity.portalProcess}, and returns {@code null}.
     */
    public static net.minecraft.world.level.portal.TeleportTransition onPortalGetDestination(
        net.minecraft.world.entity.PortalProcessor proc,
        ServerLevel level,
        net.minecraft.world.entity.Entity entity
    ) {
        if (proc == null || level == null || entity == null) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_PORTAL_TRAVEL)) {
            return proc.getPortalDestination(level, entity);
        }
        if (entity.isRemoved() || rt.isInHostCall() || rt.isInNativeDispatch()) {
            return proc.getPortalDestination(level, entity);
        }
        if (entity instanceof ServerPlayer sp && Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return proc.getPortalDestination(level, entity);
        }
        MinecraftServer srv = level.getServer();
        if (srv == null || !srv.isSameThread()) {
            return proc.getPortalDestination(level, entity);
        }
        int fromDim = Mc264Adapter.dimensionId(level);
        int kind = classifyPortalKind(proc);
        net.minecraft.resources.ResourceKey<Level> respawnKey =
            (kind == HostCoreRuntime.PORTAL_KIND_END && Level.END.equals(level.dimension()))
                ? level.getRespawnData().dimension()
                : null;
        int toDim = resolvePortalTargetDim(level.dimension(), respawnKey, kind, fromDim);
        BlockPos entry = proc.getEntryPosition();
        int px = entry != null ? entry.getX() : entity.getBlockX();
        int py = entry != null ? entry.getY() : entity.getBlockY();
        int pz = entry != null ? entry.getZ() : entity.getBlockZ();
        if (entity instanceof ServerPlayer sp) {
            Mc264Adapter.refreshActingPlayer(sp);
        }
        if (rt.dispatchPortalTravel(
            Mc264Adapter.liveEntityId(entity.getId()),
            fromDim, toDim, kind,
            entity.getX(), entity.getY(), entity.getZ(),
            px, py, pz
        )) {
            entity.setPortalCooldown();
            entity.portalProcess = null;
            return null;
        }
        return proc.getPortalDestination(level, entity);
    }
    /** {@code TAIL} hook on {@code ContainerOpenersCounter.incrementOpeners} (#1927). */
    public static void onContainerIncrementOpeners(
        net.minecraft.world.level.block.entity.ContainerOpenersCounter counter,
        net.minecraft.world.entity.LivingEntity opener,
        Level level,
        BlockPos pos,
        BlockState state
    ) {
        if (counter == null) {
            return;
        }
        emitContainerOpen(level, pos, state, opener, counter.getOpenerCount(), true);
    }

    /** {@code TAIL} hook on {@code ContainerOpenersCounter.decrementOpeners} (#1927). */
    public static void onContainerDecrementOpeners(
        net.minecraft.world.level.block.entity.ContainerOpenersCounter counter,
        net.minecraft.world.entity.LivingEntity opener,
        Level level,
        BlockPos pos,
        BlockState state
    ) {
        if (counter == null) {
            return;
        }
        emitContainerOpen(level, pos, state, opener, counter.getOpenerCount(), false);
    }

    /** {@code AFTER_INVOKE} hook on {@code ContainerOpenersCounter.recheckOpeners} (#1927). */
    public static void onContainerRecheckOpeners(
        Level level,
        BlockPos pos,
        BlockState state,
        int oldCount,
        int newCount
    ) {
        if (newCount < oldCount) {
            emitContainerOpen(level, pos, state, null, newCount, false);
        }
    }

    /** {@code TAIL} hook on {@code ShulkerBoxBlockEntity.startOpen} (#1927). */
    public static void onShulkerBoxStartOpen(
        net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity be,
        net.minecraft.world.entity.ContainerUser user,
        int openCount
    ) {
        onShulkerBoxOpenChanged(be, user, openCount, true);
    }

    /** {@code TAIL} hook on {@code ShulkerBoxBlockEntity.stopOpen} (#1927). */
    public static void onShulkerBoxStopOpen(
        net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity be,
        net.minecraft.world.entity.ContainerUser user,
        int openCount
    ) {
        onShulkerBoxOpenChanged(be, user, openCount, false);
    }

    private static void onShulkerBoxOpenChanged(
        net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity be,
        net.minecraft.world.entity.ContainerUser user,
        int openCount,
        boolean opened
    ) {
        if (be == null || be.isRemoved() || user == null) {
            return;
        }
        net.minecraft.world.entity.LivingEntity le = user.getLivingEntity();
        if (le == null || le.isSpectator()) {
            return;
        }
        emitContainerOpen(be.getLevel(), be.getBlockPos(), be.getBlockState(), le, openCount, opened);
    }

    private static void emitContainerOpen(
        Level level,
        BlockPos pos,
        BlockState state,
        net.minecraft.world.entity.LivingEntity opener,
        int openCount,
        boolean opened
    ) {
        if (!(level instanceof ServerLevel sl) || pos == null || state == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_CONTAINER_OPEN)) {
            return;
        }
        if (rt.isInHostCall() || rt.isInNativeDispatch() || ad.isServerStoppingOrStopped()) {
            return;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return;
        }
        long entityBits = (opener != null && opener.getId() > 0)
            ? Mc264Adapter.liveEntityId(opener.getId())
            : 0L;
        if (opener instanceof ServerPlayer sp && !Mc264FakePlayer.isSyntheticPlayer(sp)) {
            Mc264Adapter.refreshActingPlayer(sp);
        }
        rt.dispatchContainerOpen(
            Mc264Adapter.dimensionId(sl),
            pos.getX(), pos.getY(), pos.getZ(),
            Block.getId(state),
            entityBits,
            Math.max(0, openCount),
            opened
        );
    }

    /**
     * Returns the registered {@code ns:path} dimension type ID from {@code holder}, or {@code null}
     * when {@code holder} is {@code null}, unbound, or an inline/direct holder without a
     * {@link net.minecraft.resources.ResourceKey}.
     */
    static String resolveDimensionTypeId(net.minecraft.core.Holder<?> holder) {
        if (holder == null || !holder.isBound()) {
            return null;
        }
        var keyOpt = holder.unwrapKey();
        if (keyOpt == null || keyOpt.isEmpty()) {
            return null;
        }
        var id = keyOpt.get().identifier();
        return id != null ? id.toString() : null;
    }

    /**
     * Head hook on {@code ServerLevel.tick(BooleanSupplier)} for {@code .ServerLevelPreTick}
     * ({@link HostCoreRuntime#EXT_HOOK_ID_SERVER_LEVEL_PRE_TICK}). Runs on the owning server thread
     * before {@code tickTime()} and {@code tickBlockEntities()}; zero allocation and zero level or
     * chunk loads when unsubscribed.
     */
    public static void onServerLevelPreTick(ServerLevel sl) {
        if (sl == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_SERVER_LEVEL_PRE_TICK)) {
            return;
        }
        if (rt.isInHostCall() || rt.isInNativeDispatch() || ad.isServerStoppingOrStopped()) {
            return;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return;
        }
        String dimTypeId = resolveDimensionTypeId(sl.dimensionTypeRegistration());
        boolean runsNormally = sl.tickRateManager().runsNormally();
        rt.dispatchServerLevelPreTick(
            Mc264Adapter.dimensionId(sl),
            sl.getGameTime(),
            dimTypeId,
            runsNormally
        );
    }

    private static boolean isPrecipPlaceSubscribed() {
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.runtime();
        return rt != null && rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_PRECIPITATION_PLACE);
    }

    /**
     * Classifies a candidate {@code ServerLevel.tickPrecipitation} block state as
     * {@code (layers << 8) | kind}, or {@code -1} when neither {@code Blocks.ICE} nor {@code Blocks.SNOW}.
     */
    static int classifyPrecipPlace(BlockState state) {
        if (state == null) {
            return -1;
        }
        if (state.is(Blocks.ICE)) {
            return HostCoreRuntime.PRECIP_PLACE_ICE;
        }
        if (state.is(Blocks.SNOW)) {
            int layers = state.hasProperty(SnowLayerBlock.LAYERS)
                ? state.getValue(SnowLayerBlock.LAYERS).intValue()
                : 1;
            return (layers << 8) | HostCoreRuntime.PRECIP_PLACE_SNOW;
        }
        return -1;
    }

    /**
     * Redirect target for {@code Block.pushEntitiesUp} inside {@code ServerLevel.tickPrecipitation} (#1873).
     * When {@code .PrecipitationPlace} is subscribed, defers pushing entities to
     * {@link #onPrecipSetBlockAndUpdate} so a cancelled snow stack never nudges entities upward.
     */
    public static BlockState onPrecipPushEntitiesUp(
        BlockState oldState, BlockState newState, LevelAccessor level, BlockPos pos
    ) {
        if (isPrecipPlaceSubscribed()) {
            return newState;
        }
        return Block.pushEntitiesUp(oldState, newState, level, pos);
    }

    /**
     * Redirect target for {@code ServerLevel.setBlockAndUpdate} inside {@code ServerLevel.tickPrecipitation} (#1873).
     * Dispatches cancellable {@code .PrecipitationPlace} for {@code Blocks.ICE} and {@code Blocks.SNOW}.
     */
    public static boolean onPrecipSetBlockAndUpdate(ServerLevel level, BlockPos pos, BlockState state) {
        if (level == null || pos == null || state == null) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_PRECIPITATION_PLACE)) {
            return level.setBlockAndUpdate(pos, state);
        }
        int packed = classifyPrecipPlace(state);
        if (packed < 0) {
            return level.setBlockAndUpdate(pos, state);
        }
        int kind = packed & 0xFF;
        int layers = packed >>> 8;
        MinecraftServer srv = level.getServer();
        if (srv != null && srv.isSameThread() && !rt.isInHostCall() && !rt.isInNativeDispatch()) {
            int dim = Mc264Adapter.dimensionId(level);
            if (rt.dispatchPrecipitationPlace(dim, pos.getX(), pos.getY(), pos.getZ(), kind, layers)) {
                return false;
            }
        }
        if (kind == HostCoreRuntime.PRECIP_PLACE_SNOW && layers > 1) {
            Block.pushEntitiesUp(level.getBlockState(pos), state, level, pos);
        }
        return level.setBlockAndUpdate(pos, state);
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

    // --- #1642: per-slot WorldWrite.mob_grief_watch & .MobGrief ---
    private record MobGriefKey(int ownerSlot, long typeHash) {}

    private static final class MobGriefSnapshot {
        static final MobGriefSnapshot EMPTY = new MobGriefSnapshot(
            -1L, -1L, -1, false, new ReferenceOpenHashSet<>(), new Reference2LongOpenHashMap<>());
        final long ruleSeq;
        final long packEpoch;
        final int regSize;
        final boolean watchAll;
        final ReferenceOpenHashSet<EntityType<?>> watched;
        final Reference2LongOpenHashMap<EntityType<?>> watchedHashes;

        MobGriefSnapshot(
            long ruleSeq, long packEpoch, int regSize, boolean watchAll,
            ReferenceOpenHashSet<EntityType<?>> watched,
            Reference2LongOpenHashMap<EntityType<?>> watchedHashes
        ) {
            this.ruleSeq = ruleSeq;
            this.packEpoch = packEpoch;
            this.regSize = regSize;
            this.watchAll = watchAll;
            this.watched = watched;
            this.watchedHashes = watchedHashes;
        }
    }

    private static final Object MG_LOCK = new Object();
    private static final Set<MobGriefKey> MG_WATCHES = new HashSet<>();
    private static final int[] MG_WATCH_SLOT_COUNTS = new int[ServerPolicyCodec.MAX_MOD_SLOTS];
    private static volatile boolean hasAnyMobGriefWatch;
    private static volatile long mgRuleSeq;
    private static volatile MobGriefSnapshot mgSnapshot = MobGriefSnapshot.EMPTY;
    /** Server-thread-only flag linking {@link #onRemoveBlockGoalRemove} to the immediately following {@link #onRemoveBlockGoalSkipEffects}. */
    private static boolean lastRemoveBlockCancelled;

    static boolean hasAnyMobGriefWatch() {
        return hasAnyMobGriefWatch;
    }

    private static void bumpMobGriefLocked() {
        mgRuleSeq++;
        if (MG_WATCHES.isEmpty()) {
            hasAnyMobGriefWatch = false;
            mgSnapshot = MobGriefSnapshot.EMPTY;
        } else {
            hasAnyMobGriefWatch = true;
        }
    }

    private static int hcMobGriefWatch(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.MOB_GRIEF_WATCH_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.MOB_GRIEF_WATCH_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        long typeHash = HostCallCodec.getLe64(in, 4);
        int watchByte = in[12] & 0xFF;
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS || watchByte > 1) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean watch = watchByte == 1;
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.MOB_GRIEF_WATCH_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return ServerPolicyCodec.MOB_GRIEF_WATCH_RESP_BYTES;
        }
        if (watch && typeHash != 0L && Mc264SpawnHooks.resolveEntityTypeByHash(typeHash) == null) {
            return ServerPolicyCodec.MOB_GRIEF_WATCH_RESP_BYTES;
        }
        out[0] = setMobGriefWatch(ownerSlot, typeHash, watch) ? (byte) 1 : (byte) 0;
        return ServerPolicyCodec.MOB_GRIEF_WATCH_RESP_BYTES;
    }

    /** Inserts or removes {@code ownerSlot}'s {@code .MobGrief} watch for {@code typeHash} ({@code 0} = all mobs). */
    static boolean setMobGriefWatch(int ownerSlot, long typeHash, boolean watch) {
        if (ownerSlot < 0 || ownerSlot >= ServerPolicyCodec.MAX_MOD_SLOTS) {
            return false;
        }
        MobGriefKey key = new MobGriefKey(ownerSlot, typeHash);
        synchronized (MG_LOCK) {
            if (!watch) {
                if (MG_WATCHES.remove(key)) {
                    MG_WATCH_SLOT_COUNTS[ownerSlot]--;
                    bumpMobGriefLocked();
                }
                return true;
            }
            if (MG_WATCHES.contains(key)) {
                return true;
            }
            if (MG_WATCH_SLOT_COUNTS[ownerSlot] >= ServerPolicyCodec.MOB_GRIEF_WATCH_MAX_PER_SLOT
                || MG_WATCHES.size() >= ServerPolicyCodec.MOB_GRIEF_WATCH_MAX_GLOBAL) {
                return false;
            }
            MG_WATCHES.add(key);
            MG_WATCH_SLOT_COUNTS[ownerSlot]++;
            bumpMobGriefLocked();
            return true;
        }
    }

    /** Returns {@code true} when any slot watches {@code typeHash} (directly or via wildcard {@code 0}). */
    static boolean isMobGriefWatched(long typeHash) {
        if (!hasAnyMobGriefWatch) {
            return false;
        }
        synchronized (MG_LOCK) {
            for (MobGriefKey k : MG_WATCHES) {
                if (k.typeHash() == 0L || k.typeHash() == typeHash) {
                    return true;
                }
            }
            return false;
        }
    }

    private static MobGriefSnapshot currentMobGriefSnapshot(long packEpoch) {
        long seq = mgRuleSeq;
        int regSize = BuiltInRegistries.ENTITY_TYPE.size();
        MobGriefSnapshot snap = mgSnapshot;
        if (snap.ruleSeq == seq && snap.packEpoch == packEpoch && snap.regSize == regSize) {
            return snap;
        }
        long[] hashes;
        long capturedSeq;
        synchronized (MG_LOCK) {
            capturedSeq = mgRuleSeq;
            hashes = new long[MG_WATCHES.size()];
            int idx = 0;
            for (MobGriefKey k : MG_WATCHES) {
                hashes[idx++] = k.typeHash();
            }
        }
        boolean watchAll = false;
        ReferenceOpenHashSet<EntityType<?>> watched = new ReferenceOpenHashSet<>();
        Reference2LongOpenHashMap<EntityType<?>> watchedHashes = new Reference2LongOpenHashMap<>();
        for (long h : hashes) {
            if (h == 0L) {
                watchAll = true;
            } else {
                EntityType<?> t = Mc264SpawnHooks.resolveEntityTypeByHash(h);
                if (t != null) {
                    watched.add(t);
                    watchedHashes.put(t, h);
                }
            }
        }
        MobGriefSnapshot built = new MobGriefSnapshot(capturedSeq, packEpoch, regSize, watchAll, watched, watchedHashes);
        mgSnapshot = built;
        return built;
    }

    /**
     * Dispatches {@code .MobGrief} when {@code mob}'s type is watched (directly or via wildcard
     * {@code 0}) and at least one active slot subscribes. Single {@code volatile boolean} fast path
     * when no watches exist. Returns {@code true} if a watching mod cancelled the block change.
     */
    public static boolean isMobGriefCancelled(
        Entity mob, Level level, BlockPos pos, BlockState stateOrNull, int kind
    ) {
        if (!hasAnyMobGriefWatch || mob == null || pos == null || !(level instanceof ServerLevel sl)) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null
            || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_MOB_GRIEF)
            || rt.isInHostCall()
            || rt.isInNativeDispatch()) {
            return false;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread()) {
            return false;
        }
        MobGriefSnapshot snap = currentMobGriefSnapshot(rt.packEpoch());
        EntityType<?> type = mob.getType();
        if (type == null) {
            return false;
        }
        long typeHash;
        if (snap.watched.contains(type)) {
            typeHash = snap.watchedHashes.getLong(type);
        } else if (snap.watchAll) {
            Identifier key = BuiltInRegistries.ENTITY_TYPE.getKey(type);
            typeHash = key != null ? Xxh64.hash(key.toString()) : 0L;
        } else {
            return false;
        }
        if (typeHash == 0L) {
            return false;
        }
        BlockState st = stateOrNull != null ? stateOrNull : sl.getBlockState(pos);
        if (st == null) {
            return false;
        }
        Identifier blkKey = BuiltInRegistries.BLOCK.getKey(st.getBlock());
        long blockHash = blkKey != null ? Xxh64.hash(blkKey.toString()) : 0L;
        int stateId = Block.getId(st);
        long mobBits = Mc264Adapter.liveEntityId(mob.getId());
        int dim = Mc264Adapter.dimensionId(sl);
        return rt.dispatchMobGrief(
            mobBits, typeHash, dim, pos.getX(), pos.getY(), pos.getZ(), blockHash, stateId, kind);
    }

    /** {@code redirectInvoke} on {@code BlockState.is(TagKey)} in {@code Enderman$EndermanTakeBlockGoal.tick}. */
    public static boolean onEndermanCanTakeBlock(
        BlockState state, TagKey<Block> tag, boolean hitMatches,
        Enderman enderman, Level level, BlockPos pos
    ) {
        if (state == null || !state.is(tag) || !hitMatches) {
            return false;
        }
        return !isMobGriefCancelled(enderman, level, pos, state, ServerPolicyCodec.MOB_GRIEF_TAKE);
    }

    /** {@code tailFilterReturn} on {@code Enderman$EndermanLeaveBlockGoal.canPlaceBlock}. */
    public static boolean onEndermanCanPlaceBlock(
        boolean allowed, Enderman enderman, Level level, BlockPos pos, BlockState carriedState
    ) {
        if (!allowed) {
            return false;
        }
        return !isMobGriefCancelled(enderman, level, pos, carriedState, ServerPolicyCodec.MOB_GRIEF_PLACE);
    }

    /**
     * {@code redirectInvoke} on {@code BlockState.canSurvive} in {@code SnowGolem.aiStep}.
     * Fires {@code .MobGrief} with {@link ServerPolicyCodec#MOB_GRIEF_PLACE} only after vanilla's
     * {@code MOB_GRIEFING}, {@code isAir()}, and {@code canSurvive()} checks pass. Returning
     * {@code false} skips both {@code Level.setBlockAndUpdate} and the {@code GameEvent.BLOCK_PLACE}
     * emission immediately after it.
     */
    public static boolean onSnowGolemCanPlaceSnow(
        BlockState snowState, LevelReader level, BlockPos pos, SnowGolem golem
    ) {
        if (snowState == null || level == null || pos == null || !snowState.canSurvive(level, pos)) {
            return false;
        }
        if (!hasAnyMobGriefWatch || !(level instanceof Level lvl)) {
            return true;
        }
        return !isMobGriefCancelled(golem, lvl, pos, snowState, ServerPolicyCodec.MOB_GRIEF_PLACE);
    }

    /** {@code redirectInvoke} on {@code BreakDoorGoal.isValidDifficulty} in {@code BreakDoorGoal.tick}. */
    public static boolean onBreakDoorCanBreak(
        BreakDoorGoal goal, Difficulty difficulty, Predicate<Difficulty> validDifficulties,
        Mob mob, BlockPos doorPos
    ) {
        if (validDifficulties == null || !validDifficulties.test(difficulty)) {
            return false;
        }
        if (mob == null) {
            return true;
        }
        return !isMobGriefCancelled(mob, mob.level(), doorPos, null, ServerPolicyCodec.MOB_GRIEF_BREAK_DOOR);
    }

    /** {@code redirectInvoke} on {@code Level.removeBlock} in {@code RemoveBlockGoal.tick}. */
    public static boolean onRemoveBlockGoalRemove(Level level, BlockPos pos, boolean movedByPiston, Mob mob) {
        if (level == null || pos == null) {
            return false;
        }
        if (isMobGriefCancelled(mob, level, pos, null, ServerPolicyCodec.MOB_GRIEF_REMOVE_BLOCK)) {
            lastRemoveBlockCancelled = true;
            return false;
        }
        return level.removeBlock(pos, movedByPiston);
    }

    /** {@code redirectInvoke} on {@code Level.isClientSide} immediately after {@code removeBlock} in {@code RemoveBlockGoal.tick}. */
    public static boolean onRemoveBlockGoalSkipEffects(Level level) {
        if (level == null || level.isClientSide()) {
            return true;
        }
        if (lastRemoveBlockCancelled) {
            lastRemoveBlockCancelled = false;
            return true;
        }
        return false;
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
