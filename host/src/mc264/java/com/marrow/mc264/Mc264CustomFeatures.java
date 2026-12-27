package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.WorldGenLevel;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkGenerator;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.feature.Feature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementFilter;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;

/**
 * Custom Blood-driven {@code marrow:feature} ({@link BuiltInRegistries#FEATURE_TYPE}),
 * zero-upcall placement filters {@code marrow:noise_slope} and {@code marrow:config_condition}
 * ({@link BuiltInRegistries#PLACEMENT_MODIFIER_TYPE}), and the bounded, thread-safe
 * {@link WorldGenLevel} bridge backing {@code .FeaturePlace} and {@code WorldWrite.place_feature}.
 *
 * <p>During {@code .FeaturePlace}, {@code WorldRead.get_block}, {@code WorldWrite.set_block},
 * {@code WorldWrite.fill_box}, and {@code WorldWrite.set_block_flags} route strictly to the
 * calling thread's active {@link WorldGenLevel} (checking {@link WorldGenRegion#isWithinWriteZone}
 * and {@link WorldGenLevel#hasChunk}), never calling {@code ServerLevel.getChunk} so
 * {@code ChunkStatus.FEATURES} worker threads cannot deadlock.
 */
public final class Mc264CustomFeatures {
    /** Registry ID for {@code marrow:feature} in {@link BuiltInRegistries#FEATURE_TYPE}. */
    public static final Identifier FEATURE_TYPE_ID = Identifier.fromNamespaceAndPath("marrow", "feature");
    /** Registry ID for {@code marrow:noise_slope} in {@link BuiltInRegistries#PLACEMENT_MODIFIER_TYPE}. */
    public static final Identifier NOISE_SLOPE_ID = Identifier.fromNamespaceAndPath("marrow", "noise_slope");
    /** Registry ID for {@code marrow:config_condition} in {@link BuiltInRegistries#PLACEMENT_MODIFIER_TYPE}. */
    public static final Identifier CONFIG_CONDITION_ID = Identifier.fromNamespaceAndPath("marrow", "config_condition");
    /** Maximum blocks one {@code .FeaturePlace} invocation may write. */
    public static final int MAX_WRITES_PER_FEATURE = 32_768;
    /** Maximum nested {@code WorldWrite.place_feature} depth. */
    public static final int MAX_PLACE_DEPTH = 4;
    /** {@code MFP1} flag bit 0: active level is a {@link WorldGenRegion} (not a live {@link ServerLevel}). */
    public static final int FLAG_WORLDGEN_REGION = 1 << 0;

    private static final int WORLDGEN_SET_FLAGS = 2 | 16; // UPDATE_CLIENTS | UPDATE_KNOWN_SHAPE
    private static final int LIVE_SET_FLAGS = 3;          // UPDATE_NEIGHBORS | UPDATE_CLIENTS

    private static final class FeaturePlaceScope {
        final WorldGenLevel level;
        final ChunkGenerator generator;
        final RandomSource random;
        final int dim;
        final int minY;
        final int maxY;
        final boolean isRegion;
        final int depth;
        int writes;

        FeaturePlaceScope(
            WorldGenLevel level,
            ChunkGenerator generator,
            RandomSource random,
            int dim,
            int minY,
            int maxY,
            boolean isRegion,
            int depth
        ) {
            this.level = level;
            this.generator = generator;
            this.random = random;
            this.dim = dim;
            this.minY = minY;
            this.maxY = maxY;
            this.isRegion = isRegion;
            this.depth = depth;
        }
    }

    private static final ThreadLocal<FeaturePlaceScope> ACTIVE_SCOPE = new ThreadLocal<>();
    private static volatile Mc264WorldgenConfig activeConfig = Mc264WorldgenConfig.EMPTY;
    private static volatile WeakReference<RegistryAccess> cachedFeatureAccess = new WeakReference<>(null);
    private static volatile Map<Long, Holder.Reference<Feature>> cachedFeaturesByHash = Map.of();

    private Mc264CustomFeatures() {}

    /** Registers {@code marrow:feature}, {@code marrow:noise_slope}, and {@code marrow:config_condition} before freeze. */
    public static void registerTypes() {
        if (!BuiltInRegistries.FEATURE_TYPE.containsKey(FEATURE_TYPE_ID)) {
            ResourceKey<MapCodec<? extends Feature>> key =
                ResourceKey.create(Registries.FEATURE_TYPE, FEATURE_TYPE_ID);
            Registry.register(BuiltInRegistries.FEATURE_TYPE, key, MarrowFeature.MAP_CODEC);
        }
        if (!BuiltInRegistries.PLACEMENT_MODIFIER_TYPE.containsKey(NOISE_SLOPE_ID)) {
            ResourceKey<MapCodec<? extends PlacementModifier>> key =
                ResourceKey.create(Registries.PLACEMENT_MODIFIER_TYPE, NOISE_SLOPE_ID);
            Registry.register(BuiltInRegistries.PLACEMENT_MODIFIER_TYPE, key, NoiseSlopeFilter.MAP_CODEC);
        }
        if (!BuiltInRegistries.PLACEMENT_MODIFIER_TYPE.containsKey(CONFIG_CONDITION_ID)) {
            ResourceKey<MapCodec<? extends PlacementModifier>> key =
                ResourceKey.create(Registries.PLACEMENT_MODIFIER_TYPE, CONFIG_CONDITION_ID);
            Registry.register(BuiltInRegistries.PLACEMENT_MODIFIER_TYPE, key, ConfigConditionFilter.MAP_CODEC);
        }
    }

    /** Updates the active {@link Mc264WorldgenConfig} read by {@code marrow:config_condition} and {@code marrow:biome_block_swap}. */
    public static void setActiveConfig(Mc264WorldgenConfig cfg) {
        activeConfig = cfg != null ? cfg : Mc264WorldgenConfig.EMPTY;
    }

    /** Returns the active {@link Mc264WorldgenConfig} (never {@code null}). */
    public static Mc264WorldgenConfig activeConfig() {
        return activeConfig;
    }

    /** Clears cached feature lookups and active config on server stop. */
    public static void reset() {
        activeConfig = Mc264WorldgenConfig.EMPTY;
        cachedFeatureAccess = new WeakReference<>(null);
        cachedFeaturesByHash = Map.of();
        ACTIVE_SCOPE.remove();
    }

    /** Returns {@code true} when the calling thread is inside an active {@code .FeaturePlace} dispatch. */
    public static boolean hasActiveScope() {
        return ACTIVE_SCOPE.get() != null;
    }

    /** Blood-dispatched {@link Feature} ({@code marrow:feature}). */
    public static final class MarrowFeature implements Feature {
        private static final Codec<String> PARAMS_CODEC = Codec.PASSTHROUGH.xmap(
            dyn -> {
                JsonElement el = dyn.convert(JsonOps.INSTANCE).getValue();
                if (el == null || el.isJsonNull()) return "";
                if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) return el.getAsString();
                return el.toString();
            },
            s -> new Dynamic<>(JsonOps.INSTANCE, new JsonPrimitive(s != null ? s : ""))
        );

        /** Registered {@link MapCodec} for {@code marrow:feature}. */
        public static final MapCodec<MarrowFeature> MAP_CODEC = RecordCodecBuilder.mapCodec(
            inst -> inst.group(
                Identifier.CODEC.fieldOf("id").forGetter(f -> f.id),
                Codec.INT.optionalFieldOf("variant", 0).forGetter(f -> f.variant),
                PARAMS_CODEC.optionalFieldOf("params", "").forGetter(f -> f.params)
            ).apply(inst, MarrowFeature::new)
        );

        private final Identifier id;
        private final long idHash;
        private final int variant;
        private final String params;
        private final byte[] paramsBytes;
        private final long paramsHash;

        public MarrowFeature(Identifier id, int variant, String params) {
            this.id = id;
            this.idHash = Xxh64.hash(id.toString());
            this.variant = variant;
            this.params = params != null ? params : "";
            this.paramsBytes = this.params.isEmpty() ? new byte[0] : this.params.getBytes(StandardCharsets.UTF_8);
            this.paramsHash = this.paramsBytes.length == 0 ? 0L : Xxh64.hash(this.paramsBytes, 0, this.paramsBytes.length, 0L);
        }

        public Identifier id() { return id; }
        public long idHash() { return idHash; }
        public int variant() { return variant; }
        public String params() { return params; }

        @Override
        public MapCodec<? extends Feature> codec() {
            return MAP_CODEC;
        }

        @Override
        public boolean place(WorldGenLevel level, ChunkGenerator generator, RandomSource random, BlockPos origin) {
            if (level == null || origin == null) return false;
            // Skip native mod feature callbacks during ephemeral DETAIL_FEATURES previews so
            // preview workers never mutate mod state or contend on the live event mailbox.
            if (Mc264WorldQuery.markSkippedCustomFeature(level)) return false;
            Mc264Adapter ad = Mc264Adapter.activeAdapter();
            if (ad == null) return false;
            HostCoreRuntime rt = ad.runtime();
            if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
                return false;
            }
            ServerLevel srvLevel = level.getLevel();
            int dim = srvLevel != null ? Mc264Adapter.dimensionId(srvLevel) : 0;
            int minY = level.getMinY();
            int maxY = level.getMaxY();
            long seed = random != null ? random.nextLong() : level.getSeed();
            boolean isRegion = level instanceof WorldGenRegion;
            FeaturePlaceScope prev = ACTIVE_SCOPE.get();
            int depth = prev != null ? prev.depth + 1 : 1;
            if (depth > MAX_PLACE_DEPTH) return false;
            FeaturePlaceScope scope = new FeaturePlaceScope(level, generator, random, dim, minY, maxY, isRegion, depth);
            ACTIVE_SCOPE.set(scope);
            try {
                rt.dispatchFeaturePlace(
                    idHash, dim,
                    origin.getX(), origin.getY(), origin.getZ(),
                    seed, minY, maxY, variant,
                    isRegion ? FLAG_WORLDGEN_REGION : 0,
                    paramsHash, paramsBytes
                );
            } finally {
                if (prev != null) ACTIVE_SCOPE.set(prev);
                else ACTIVE_SCOPE.remove();
            }
            return scope.writes > 0;
        }
    }

    /** Zero-upcall heightmap slope {@link PlacementFilter} ({@code marrow:noise_slope}). */
    public record NoiseSlopeFilter(
        Heightmap.Types heightmap,
        int minSlope,
        int maxSlope,
        int offset
    ) implements PlacementFilter {
        /** Registered {@link MapCodec} for {@code marrow:noise_slope}. */
        public static final MapCodec<NoiseSlopeFilter> MAP_CODEC = RecordCodecBuilder.<NoiseSlopeFilter>mapCodec(
            inst -> inst.group(
                Heightmap.Types.CODEC.optionalFieldOf("heightmap", Heightmap.Types.MOTION_BLOCKING_NO_LEAVES).forGetter(NoiseSlopeFilter::heightmap),
                Codec.intRange(0, 4096).optionalFieldOf("min_slope", 0).forGetter(NoiseSlopeFilter::minSlope),
                Codec.intRange(0, 4096).optionalFieldOf("max_slope", 4096).forGetter(NoiseSlopeFilter::maxSlope),
                Codec.intRange(1, 16).optionalFieldOf("offset", 1).forGetter(NoiseSlopeFilter::offset)
            ).apply(inst, NoiseSlopeFilter::new)
        ).validate(f -> f.minSlope <= f.maxSlope
            ? DataResult.success(f)
            : DataResult.error(() -> "marrow:noise_slope: min_slope must be <= max_slope"));

        @Override
        public boolean shouldPlace(PlacementContext ctx, RandomSource random, BlockPos pos) {
            if (ctx == null || pos == null) return false;
            WorldGenLevel level = ctx.level();
            int x = pos.getX();
            int z = pos.getZ();
            int o = offset;
            if (!level.hasChunk((x - o) >> 4, z >> 4)
                || !level.hasChunk((x + o) >> 4, z >> 4)
                || !level.hasChunk(x >> 4, (z - o) >> 4)
                || !level.hasChunk(x >> 4, (z + o) >> 4)) {
                return false;
            }
            int hc = ctx.getHeight(heightmap, x, z);
            int hw = ctx.getHeight(heightmap, x - o, z);
            int he = ctx.getHeight(heightmap, x + o, z);
            int hn = ctx.getHeight(heightmap, x, z - o);
            int hs = ctx.getHeight(heightmap, x, z + o);
            int minH = Math.min(hc, Math.min(Math.min(hw, he), Math.min(hn, hs)));
            int maxH = Math.max(hc, Math.max(Math.max(hw, he), Math.max(hn, hs)));
            int slope = maxH - minH;
            return slope >= minSlope && slope <= maxSlope;
        }

        @Override
        public MapCodec<? extends PlacementFilter> codec() {
            return MAP_CODEC;
        }
    }

    /** Zero-upcall {@code .bcfg} config-gated {@link PlacementFilter} ({@code marrow:config_condition}). */
    public record ConfigConditionFilter(
        String configKey,
        boolean configDefault,
        boolean invert
    ) implements PlacementFilter {
        /** Registered {@link MapCodec} for {@code marrow:config_condition}. */
        public static final MapCodec<ConfigConditionFilter> MAP_CODEC = RecordCodecBuilder.mapCodec(
            inst -> inst.group(
                Codec.STRING.fieldOf("config_key").forGetter(ConfigConditionFilter::configKey),
                Codec.BOOL.optionalFieldOf("config_default", true).forGetter(ConfigConditionFilter::configDefault),
                Codec.BOOL.optionalFieldOf("invert", false).forGetter(ConfigConditionFilter::invert)
            ).apply(inst, ConfigConditionFilter::new)
        );

        @Override
        public boolean shouldPlace(PlacementContext ctx, RandomSource random, BlockPos pos) {
            boolean val = activeConfig.getBoolean(configKey, null, configDefault);
            return invert ? !val : val;
        }

        @Override
        public MapCodec<? extends PlacementFilter> codec() {
            return MAP_CODEC;
        }
    }

    /** Handles {@link HostCallCodec#HC_FEATURE_GET_BLOCK} (16 B -> 4 B {@code state_id}). */
    static int hcFeatureGetBlock(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        FeaturePlaceScope scope = ACTIVE_SCOPE.get();
        int sid = 0;
        if (scope != null && dim == scope.dim && y >= scope.minY && y <= scope.maxY
            && scope.level.hasChunk(x >> 4, z >> 4)) {
            sid = Block.getId(scope.level.getBlockState(new BlockPos(x, y, z)));
        }
        HostCallCodec.putLe32(out, 0, sid);
        return 4;
    }

    /** Handles {@link com.marrow.hostcore.WorldGenCodec#SYNC_OP_FEATURE_GET_BLOCKS} (28 B box -> 4 B {@code state_id} per cell). */
    static int hcFeatureGetBlocks(byte[] in, int inLen, byte[] out, int outCap) {
        FeaturePlaceScope scope = ACTIVE_SCOPE.get();
        return readFeatureBlocks(scope == null ? null : scope.level, scope == null ? 0 : scope.dim, in, inLen, out, outCap);
    }

    /**
     * Copies a box ({@code x} fastest, then {@code z}, then {@code y}) out of {@code level} without loading a chunk.
     * During generation that covers the chunk and its direct neighbors: farther ones can still get their terrain from
     * another worker, although {@link WorldGenRegion#hasChunk} already knows them. Those cells, cells outside the build
     * height, and every cell of a request for another dimension are {@code BLOCK_UNLOADED}.
     */
    static int readFeatureBlocks(WorldGenLevel level, int dim, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 28 || in == null || in.length < inLen || out == null) return HostCallCodec.HC_ERR_BAD_ARG;
        int sx = HostCallCodec.getLe32(in, 16);
        int sy = HostCallCodec.getLe32(in, 20);
        int sz = HostCallCodec.getLe32(in, 24);
        if (sx == 0 || sy == 0 || sz == 0) return 0;
        if (sx < 0 || sy < 0 || sz < 0) return HostCallCodec.HC_ERR_BAD_ARG;
        if ((long) sx * sz > Math.min(outCap, out.length) / 4 / sy) return HostCallCodec.HC_ERR_TOO_SMALL;
        int bytes = sx * sz * sy * 4;
        Arrays.fill(out, 0, bytes, (byte) 0xff);
        if (level == null || HostCallCodec.getLe32(in, 0) != dim) return bytes;
        int x0 = HostCallCodec.getLe32(in, 4);
        int y0 = HostCallCodec.getLe32(in, 8);
        int z0 = HostCallCodec.getLe32(in, 12);
        int minY = Math.max(y0, level.getMinY());
        int maxY = (int) Math.min((long) y0 + sy - 1, level.getMaxY());
        if (minY > maxY) return bytes;
        int maxX = (int) Math.min((long) x0 + sx - 1, Integer.MAX_VALUE);
        int maxZ = (int) Math.min((long) z0 + sz - 1, Integer.MAX_VALUE);
        for (int cz = z0 >> 4; cz <= maxZ >> 4; cz++) {
            for (int cx = x0 >> 4; cx <= maxX >> 4; cx++) {
                ChunkAccess chunk;
                if (level instanceof WorldGenRegion region) {
                    if (!region.isWithinWriteZone(new BlockPos(cx << 4, minY, cz << 4)) || !region.hasChunk(cx, cz)) continue;
                    chunk = region.getChunk(cx, cz);
                } else {
                    ServerLevel live = level.getLevel();
                    chunk = live == null ? null : live.getChunkSource().getChunkNow(cx, cz);
                }
                if (chunk == null) continue;
                int startX = Math.max(x0, cx << 4);
                int startZ = Math.max(z0, cz << 4);
                int width = Math.min(maxX, (cx << 4) + 15) - startX + 1;
                int depth = Math.min(maxZ, (cz << 4) + 15) - startZ + 1;
                LevelChunkSection[] sections = chunk.getSections();
                for (int cy = minY >> 4; cy <= maxY >> 4; cy++) {
                    int index = chunk.getSectionIndexFromSectionY(cy);
                    LevelChunkSection section = index >= 0 && index < sections.length ? sections[index] : null;
                    if (section == null) continue;
                    boolean air = section.hasOnlyAir();
                    int endY = Math.min(maxY, (cy << 4) + 15);
                    for (int y = Math.max(minY, cy << 4); y <= endY; y++) {
                        for (int dz = 0; dz < depth; dz++) {
                            int z = startZ + dz;
                            int at = (((y - y0) * sz + (z - z0)) * sx + (startX - x0)) * 4;
                            if (air) {
                                Arrays.fill(out, at, at + width * 4, (byte) 0);
                            } else {
                                for (int dx = 0; dx < width; dx++) {
                                    int id = Block.getId(section.getBlockState((startX + dx) & 15, y & 15, z & 15));
                                    HostCallCodec.putLe32(out, at + dx * 4, id);
                                }
                            }
                        }
                    }
                }
            }
        }
        return bytes;
    }

    /** Handles {@link HostCallCodec#HC_FEATURE_SET_BLOCK} (20 B -> 1 B {@code bool}). */
    static int hcFeatureSetBlock(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        FeaturePlaceScope scope = ACTIVE_SCOPE.get();
        int flags = (scope != null && scope.isRegion) ? WORLDGEN_SET_FLAGS : LIVE_SET_FLAGS;
        boolean ok = setBlockInActiveScope(ad, dim, x, y, z, stateId, flags);
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Writes one block into the calling thread's active {@link FeaturePlaceScope}, bounded and write-zone-checked. */
    static boolean setBlockInActiveScope(Mc264Adapter ad, int dim, int x, int y, int z, int stateId, int flags) {
        FeaturePlaceScope scope = ACTIVE_SCOPE.get();
        if (ad == null || scope == null || dim != scope.dim) return false;
        if (y < scope.minY || y > scope.maxY || scope.writes >= MAX_WRITES_PER_FEATURE) return false;
        BlockPos pos = new BlockPos(x, y, z);
        if (scope.level instanceof WorldGenRegion wgr) {
            if (!wgr.isWithinWriteZone(pos)) return false;
        } else if (!scope.level.hasChunk(x >> 4, z >> 4)) {
            return false;
        }
        BlockState state = ad.resolveBlockState(stateId, "feature_place");
        if (state == null) return false;
        int effFlags = scope.isRegion ? (flags | 16) : flags;
        boolean ok = scope.level.setBlock(pos, state, effFlags, 512);
        if (ok) {
            scope.writes++;
        }
        return ok;
    }

    /**
     * Handles {@link HostCallCodec#HC_PLACE_FEATURE} (24 B {@code (dim, x, y, z, feature_hash)} -> 1 B {@code bool}).
     *
     * <p>Vanilla features execute synchronously (on the active {@link WorldGenLevel} during
     * {@code .FeaturePlace}, or on the loaded {@link ServerLevel} from the server thread).
     * Features backed by {@code marrow:feature} invoked while already inside a native server hook
     * are queued onto {@link HostCoreRuntime#enqueueServerDrainAction} so {@code .FeaturePlace}
     * runs immediately after the outer hook returns without re-entering native dispatch.
     */
    static int hcPlaceFeature(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 24) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        long featureHash = HostCallCodec.getLe64(in, 16);
        boolean ok = placeFeature(ad, dim, x, y, z, featureHash);
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static boolean placeFeature(Mc264Adapter ad, int dim, int x, int y, int z, long featureHash) {
        if (ad == null || featureHash == 0L) return false;
        FeaturePlaceScope scope = ACTIVE_SCOPE.get();
        if (scope != null) {
            if (dim != scope.dim || scope.depth >= MAX_PLACE_DEPTH || y < scope.minY || y > scope.maxY) {
                return false;
            }
            if (!scope.level.hasChunk(x >> 4, z >> 4)) return false;
            Holder.Reference<Feature> ref = lookupFeature(scope.level.registryAccess(), featureHash);
            if (ref == null || !ref.isBound() || containsMarrowFeature(ref.value())) {
                return false;
            }
            RandomSource rng = scope.random != null ? scope.random : scope.level.getRandom();
            boolean placed = ref.value().place(scope.level, scope.generator, rng, new BlockPos(x, y, z));
            if (placed) scope.writes++;
            return placed;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return false;
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return false;
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos) || !lvl.hasChunk(x >> 4, z >> 4)) return false;
        Holder.Reference<Feature> ref = lookupFeature(srv.registryAccess(), featureHash);
        if (ref == null || !ref.isBound()) return false;
        Feature feat = ref.value();
        HostCoreRuntime rt = ad.runtime();
        if (rt != null && rt.isInNativeDispatch() && containsMarrowFeature(feat)) {
            return rt.enqueueServerDrainAction(() -> {
                if (lvl.isInValidBounds(pos) && lvl.hasChunk(x >> 4, z >> 4)) {
                    feat.place(lvl, lvl.getChunkSource().getGenerator(), lvl.getRandom(), pos);
                }
            });
        }
        return feat.place(lvl, lvl.getChunkSource().getGenerator(), lvl.getRandom(), pos);
    }

    private static boolean containsMarrowFeature(Feature feat) {
        if (feat instanceof MarrowFeature) return true;
        return feat.getSubFeatures().anyMatch(h -> h != null && h.isBound() && h.value() instanceof MarrowFeature);
    }

    private static Holder.Reference<Feature> lookupFeature(RegistryAccess access, long hash) {
        if (access == null) return null;
        if (cachedFeatureAccess.get() != access) {
            Optional<Registry<Feature>> regOpt = access.lookup(Registries.FEATURE);
            if (regOpt.isEmpty()) return null;
            HashMap<Long, Holder.Reference<Feature>> map = new HashMap<>();
            regOpt.get().listElements().forEach(ref ->
                map.put(Long.valueOf(Xxh64.hash(ref.key().identifier().toString())), ref));
            cachedFeaturesByHash = Collections.unmodifiableMap(map);
            cachedFeatureAccess = new WeakReference<>(access);
        }
        return cachedFeaturesByHash.get(Long.valueOf(hash));
    }
}