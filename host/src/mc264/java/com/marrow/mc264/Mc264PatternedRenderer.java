package com.marrow.mc264;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.datafixers.util.Either;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.EnumSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.SpecialModelWrapper;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.renderer.texture.ExternalTextureProvider;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.client.renderer.texture.TextureResources;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.cuboid.MissingCuboidModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.CommonColors;
import net.minecraft.util.Unit;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/**
 * Client-only declarative {@code marrow:patterned} {@link SpecialModelRenderer} that draws a
 * baked JSON item model and composites {@code minecraft:base_color} and
 * {@code minecraft:banner_patterns} (up to {@value #MAX_PATTERNS} layers) onto the named faces,
 * optionally clipped by a PNG {@code mask} texture's alpha channel.
 *
 * <p>Registered in {@code SpecialModelRenderers.bootstrap} via
 * {@link Mc264EntityItemRenderer#onSpecialModelRenderersBootstrap} for use inside
 * {@code minecraft:special} in {@code assets/<ns>/items/<name>.json}. A tail hook on
 * {@code SpecialModelWrapper.Unbaked.resolveDependencies} forwards dependency discovery to
 * {@link Unbaked#resolveDependencies} so {@code model} is discovered even when it differs from
 * {@code base}.
 *
 * <p>Composited textures are uploaded through Renderpearl ({@link TextureResources#from2dImage}
 * and {@link ExternalTextureProvider}) into a bounded, fixed-ID LRU slot pool
 * ({@code marrow:dynamic/patterned_0}..{@code marrow:dynamic/patterned_127}) so neither GPU
 * memory nor {@code RenderTypes.bannerPattern}'s memoized map can grow unboundedly. Zero OpenGL,
 * zero reflection, and zero retained {@link NativeImage} allocations.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}. Avoids eager Minecraft
 * class initialization in {@code <clinit>} so pure helpers and {@link #reset()} work on the
 * compile-only classpath.
 */
public final class Mc264PatternedRenderer {
    /** Vanilla banner/shield pattern layer cap (matches {@code BannerRenderer.MAX_PATTERNS}). */
    public static final int MAX_PATTERNS = 16;

    /** Maximum distinct composited GPU textures kept in the LRU slot pool. */
    public static final int MAX_CACHED_TEXTURES = 128;

    /** Maximum total RGBA8 byte size of composited GPU textures in the LRU slot pool (16 MiB). */
    public static final long MAX_CACHE_BYTES = 16L * 1024L * 1024L;

    /** Maximum cached decoded mask/pattern source images kept in CPU memory per reload. */
    public static final int MAX_SOURCE_IMAGES = 128;

    /** Maximum total byte size of cached decoded mask/pattern source images (8 MiB). */
    public static final long MAX_SOURCE_BYTES = 8L * 1024L * 1024L;

    /** Maximum remembered failed source or composite keys per reload (prevents log spam and I/O churn). */
    public static final int MAX_FAILED_KEYS = 128;

    /** Maximum accepted width or height of a {@code mask} PNG texture. */
    public static final int MAX_MASK_DIM = 512;

    /** Maximum accepted width or height of a raw {@code 64x64}-layout pattern PNG texture. */
    public static final int MAX_PATTERN_DIM = 1024;

    /** Maximum width or height of a composited overlay texture. */
    public static final int MAX_COMPOSITE_DIM = 512;

    /** Maximum integer upscale factor applied to a small mask to preserve pattern detail. */
    public static final int MAX_MASK_UPSCALE = 4;

    /** Outward offset (in block units) along each overlay quad's geometric normal to avoid z-fighting. */
    public static final float OVERLAY_NORMAL_OFFSET = 0.001f;

    /** Canonical vanilla {@code 64x64} reference size for shield and banner pattern PNGs. */
    static final int PATTERN_SHEET_REF = 64;

    private static final float SPAN_EPS = 1.0e-6f;
    private static final float NORMAL_EPS_SQ = 1.0e-12f;

    private static final Object CACHE_LOCK = new Object();
    private static final AtomicLong CACHE_EPOCH = new AtomicLong(1L);
    private static final TextureSlotCache<CompositeKey> GPU_CACHE =
        new TextureSlotCache<>(MAX_CACHED_TEXTURES, MAX_CACHE_BYTES);
    private static final ByteBoundedLru<String, MaskImage> MASK_CACHE =
        new ByteBoundedLru<>(MAX_SOURCE_IMAGES, MAX_SOURCE_BYTES / 2L);
    private static final ByteBoundedLru<String, ArgbImage> PATTERN_CACHE =
        new ByteBoundedLru<>(MAX_SOURCE_IMAGES, MAX_SOURCE_BYTES / 2L);
    private static final Map<String, Boolean> FAILED_SOURCES = newBoundedLru(MAX_FAILED_KEYS);
    private static final Map<CompositeKey, Boolean> FAILED_COMPOSITES = newBoundedLru(MAX_FAILED_KEYS);
    private static final Map<String, Boolean> WARNED_KEYS = newBoundedLru(MAX_FAILED_KEYS);
    private static final List<CloseableHandle> PENDING_CLOSE = new ArrayList<>();
    private static final Identifier[] SLOT_IDS = new Identifier[MAX_CACHED_TEXTURES];

    private Mc264PatternedRenderer() {}

    /** Source pattern texture set used when compositing banner layers. */
    public enum PatternAtlas {
        /** Vanilla {@code textures/entity/shield/<pattern>.png} ({@code 10x20} canvas at {@code (2, 2)} in {@code 64x64}). */
        SHIELD("shield", "entity/shield", 2, 2, 10, 20),
        /** Vanilla {@code textures/entity/banner/<pattern>.png} ({@code 20x40} front canvas at {@code (1, 1)} in {@code 64x64}). */
        BANNER("banner", "entity/banner", 1, 1, 20, 40);

        /** Codec accepting {@code "shield"} or {@code "banner"}. */
        public static final Codec<PatternAtlas> CODEC = Codec.STRING.comapFlatMap(
            PatternAtlas::parse,
            PatternAtlas::serializedName
        );

        private final String serializedName;
        private final String texturePrefix;
        final int rectX;
        final int rectY;
        final int rectW;
        final int rectH;

        PatternAtlas(String serializedName, String texturePrefix, int rectX, int rectY, int rectW, int rectH) {
            this.serializedName = serializedName;
            this.texturePrefix = texturePrefix;
            this.rectX = rectX;
            this.rectY = rectY;
            this.rectW = rectW;
            this.rectH = rectH;
        }

        /** Returns the JSON name ({@code "shield"} or {@code "banner"}). */
        public String serializedName() {
            return this.serializedName;
        }

        /** Returns the directory prefix under {@code textures/} (for example {@code "entity/shield"}). */
        public String texturePrefix() {
            return this.texturePrefix;
        }

        /** Parses {@code "shield"} or {@code "banner"}, returning a codec error otherwise. */
        public static DataResult<PatternAtlas> parse(String raw) {
            if ("shield".equals(raw)) {
                return DataResult.success(SHIELD);
            }
            if ("banner".equals(raw)) {
                return DataResult.success(BANNER);
            }
            return DataResult.error(() -> "invalid atlas '" + raw + "' (expected 'shield' or 'banner')");
        }

        /** Returns the full {@code textures/<prefix>/<path>.png} resource location for a pattern asset ID. */
        Identifier patternResource(Identifier assetId) {
            return Identifier.fromNamespaceAndPath(
                assetId.getNamespace(),
                "textures/" + this.texturePrefix + "/" + assetId.getPath() + ".png"
            );
        }

        /** Returns the full resource location for the atlas's {@code minecraft:base} pattern texture. */
        Identifier baseResource() {
            return Identifier.withDefaultNamespace("textures/" + this.texturePrefix + "/base.png");
        }
    }

    /** Declarative configuration for {@code marrow:patterned}. */
    public record Config(
        Identifier model,
        List<Direction> faces,
        Optional<Identifier> mask,
        PatternAtlas atlas
    ) {
        /** Default face list when {@code face} is omitted ({@code ["north"]}). */
        public static final List<Direction> DEFAULT_FACES = List.of(Direction.NORTH);

        /** Codec accepting either a single direction string or a non-empty list of direction strings. */
        public static final Codec<List<Direction>> FACE_CODEC =
            Codec.either(Direction.CODEC, Direction.CODEC.listOf()).comapFlatMap(
                either -> either.map(
                    dir -> DataResult.success(List.of(dir)),
                    Config::validateFaces
                ),
                list -> list.size() == 1 ? Either.left(list.get(0)) : Either.right(list)
            );

        /** MapCodec for {@code model}, optional {@code face}, optional {@code mask}, and optional {@code atlas}. */
        public static final MapCodec<Config> MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
            Identifier.CODEC.fieldOf("model").forGetter(Config::model),
            FACE_CODEC.optionalFieldOf("face", DEFAULT_FACES).forGetter(Config::faces),
            Identifier.CODEC.optionalFieldOf("mask").forGetter(Config::mask),
            PatternAtlas.CODEC.optionalFieldOf("atlas", PatternAtlas.SHIELD).forGetter(Config::atlas)
        ).apply(inst, Config::new));

        public Config {
            if (model == null) {
                throw new IllegalArgumentException("model must not be null");
            }
            faces = normalizeFaces(faces);
            mask = mask == null ? Optional.empty() : mask;
            atlas = atlas == null ? PatternAtlas.SHIELD : atlas;
        }

        private static DataResult<List<Direction>> validateFaces(List<Direction> raw) {
            if (raw == null || raw.isEmpty()) {
                return DataResult.error(() -> "face list must not be empty");
            }
            for (Direction d : raw) {
                if (d == null) {
                    return DataResult.error(() -> "face list must not contain null");
                }
            }
            return DataResult.success(normalizeFaces(raw));
        }

        private static List<Direction> normalizeFaces(List<Direction> raw) {
            if (raw == null || raw.isEmpty()) {
                throw new IllegalArgumentException("faces must not be empty");
            }
            EnumSet<Direction> seen = EnumSet.noneOf(Direction.class);
            List<Direction> out = new ArrayList<>(Math.min(6, raw.size()));
            for (Direction d : raw) {
                if (d == null) {
                    throw new IllegalArgumentException("faces must not contain null");
                }
                if (seen.add(d)) {
                    out.add(d);
                }
            }
            return List.copyOf(out);
        }
    }

    /** Immutable key for one resolved banner pattern layer. */
    public record PatternLayerKey(Identifier assetId, DyeColor color) {
        public PatternLayerKey {
            if (assetId == null || color == null) {
                throw new IllegalArgumentException("pattern assetId and color must not be null");
            }
        }
    }

    /**
     * Extracted per-stack render argument for {@link Renderer}. Includes {@code epoch} so
     * Minecraft's GUI item atlas invalidates cached icons after resource reloads or resets.
     */
    public record RenderArg(DyeColor baseColor, List<PatternLayerKey> layers, long epoch) {
        public RenderArg {
            if (baseColor == null) {
                throw new IllegalArgumentException("baseColor must not be null");
            }
            layers = layers == null ? List.of() : List.copyOf(layers);
        }
    }

    /** Cache key for one composited overlay GPU texture. */
    record CompositeKey(
        Identifier mask,
        PatternAtlas atlas,
        DyeColor baseColor,
        List<PatternLayerKey> layers
    ) {}

    /** Straight-alpha {@code 0xAARRGGBB} CPU pixel buffer (never retains a {@link NativeImage}). */
    static final class ArgbImage {
        final int width;
        final int height;
        final int[] pixels;

        ArgbImage(int width, int height, int[] pixels) {
            if (width <= 0 || height <= 0 || pixels == null || pixels.length != width * height) {
                throw new IllegalArgumentException("invalid ArgbImage dimensions");
            }
            this.width = width;
            this.height = height;
            this.pixels = pixels;
        }

        long byteSize() {
            return (long) this.pixels.length * 4L;
        }

        int pixel(int x, int y) {
            return this.pixels[y * this.width + x];
        }
    }

    /** Decoded 8-bit alpha mask with its precomputed non-zero-alpha bounding box. */
    static final class MaskImage {
        static final MaskImage EMPTY = new MaskImage(0, 0, new byte[0], 0, 0, -1, -1);

        final int width;
        final int height;
        final byte[] alpha;
        final int minX;
        final int minY;
        final int maxX;
        final int maxY;

        private MaskImage(int width, int height, byte[] alpha, int minX, int minY, int maxX, int maxY) {
            this.width = width;
            this.height = height;
            this.alpha = alpha;
            this.minX = minX;
            this.minY = minY;
            this.maxX = maxX;
            this.maxY = maxY;
        }

        static MaskImage fromArgb(ArgbImage img) {
            if (img == null) {
                return null;
            }
            int w = img.width;
            int h = img.height;
            byte[] alpha = new byte[w * h];
            int minX = w;
            int minY = h;
            int maxX = -1;
            int maxY = -1;
            int[] px = img.pixels;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    int a = px[row + x] >>> 24;
                    alpha[row + x] = (byte) a;
                    if (a > 0) {
                        if (x < minX) minX = x;
                        if (x > maxX) maxX = x;
                        if (y < minY) minY = y;
                        if (y > maxY) maxY = y;
                    }
                }
            }
            if (maxX < 0) {
                return EMPTY;
            }
            return new MaskImage(w, h, alpha, minX, minY, maxX, maxY);
        }

        boolean isEmpty() {
            return this.maxX < 0;
        }

        long byteSize() {
            return this.alpha.length;
        }
    }

    /** One cropped pattern canvas paired with its {@code 0xAARRGGBB} dye tint. */
    record TintedLayer(ArgbImage image, int tintArgb) {}

    /** Precomputed overlay quad with offset positions, projected {@code [0, 1]} UVs, and shading normal. */
    static final class OverlayQuad {
        final Vector3fc p0;
        final Vector3fc p1;
        final Vector3fc p2;
        final Vector3fc p3;
        final float u0;
        final float v0;
        final float u1;
        final float v1;
        final float u2;
        final float v2;
        final float u3;
        final float v3;
        final Vector3fc shadeNormal;
        final int lightEmission;

        OverlayQuad(
            Vector3fc p0, Vector3fc p1, Vector3fc p2, Vector3fc p3,
            float u0, float v0, float u1, float v1,
            float u2, float v2, float u3, float v3,
            Vector3fc shadeNormal, int lightEmission
        ) {
            this.p0 = p0;
            this.p1 = p1;
            this.p2 = p2;
            this.p3 = p3;
            this.u0 = u0;
            this.v0 = v0;
            this.u1 = u1;
            this.v1 = v1;
            this.u2 = u2;
            this.v2 = v2;
            this.u3 = u3;
            this.v3 = v3;
            this.shadeNormal = shadeNormal;
            this.lightEmission = Math.max(0, Math.min(15, lightEmission));
        }
    }

    /** Closeable resource stored in a {@link TextureSlotCache} slot. */
    interface CloseableHandle {
        /** Returns {@code true} if {@link #close()} must run on the render thread. */
        boolean requiresRenderThread();

        /** Releases the underlying GPU and {@link TextureManager} resources (idempotent). */
        void close();
    }

    /** Live Renderpearl texture handle bound to a pooled {@code marrow:dynamic/patterned_<slot>} ID. */
    private static final class GpuTextureHandle implements CloseableHandle {
        private final TextureManager textureManager;
        private final Identifier id;
        private final TextureResources resources;
        private boolean closed;

        GpuTextureHandle(TextureManager textureManager, Identifier id, TextureResources resources) {
            this.textureManager = textureManager;
            this.id = id;
            this.resources = resources;
        }

        @Override
        public boolean requiresRenderThread() {
            return true;
        }

        @Override
        public void close() {
            if (this.closed) {
                return;
            }
            this.closed = true;
            RuntimeException first = null;
            try {
                if (this.textureManager != null && this.id != null) {
                    this.textureManager.release(this.id);
                }
            } catch (RuntimeException ex) {
                first = ex;
            }
            try {
                if (this.resources != null) {
                    this.resources.close();
                }
            } catch (RuntimeException ex) {
                if (first == null) {
                    first = ex;
                } else {
                    first.addSuppressed(ex);
                }
            }
            if (first != null) {
                throw first;
            }
        }
    }

    /**
     * Bounded, access-order LRU cache that assigns each live entry a reused integer slot in
     * {@code [0, maxEntries)} and enforces both an entry cap and a byte-size cap. Evicted handles
     * are always returned (and closed by the caller) before a slot is reused.
     */
    static final class TextureSlotCache<K> {
        static final class SlotEntry {
            final int slot;
            final long byteSize;
            final CloseableHandle handle;

            SlotEntry(int slot, long byteSize, CloseableHandle handle) {
                this.slot = slot;
                this.byteSize = byteSize;
                this.handle = handle;
            }
        }

        private final int maxEntries;
        private final long maxBytes;
        private final LinkedHashMap<K, SlotEntry> map;
        private final boolean[] slotUsed;
        private long totalBytes;

        TextureSlotCache(int maxEntries, long maxBytes) {
            this.maxEntries = Math.max(1, maxEntries);
            this.maxBytes = Math.max(1L, maxBytes);
            this.map = new LinkedHashMap<>(Math.min(32, this.maxEntries), 0.75f, true);
            this.slotUsed = new boolean[this.maxEntries];
        }

        SlotEntry get(K key) {
            return this.map.get(key);
        }

        int size() {
            return this.map.size();
        }

        long totalBytes() {
            return this.totalBytes;
        }

        int usedSlotCount() {
            int n = 0;
            for (boolean used : this.slotUsed) {
                if (used) n++;
            }
            return n;
        }

        /**
         * Inserts {@code key} with {@code byteSize}, evicting and closing LRU entries via
         * {@code closer} before invoking {@code factory} with the chosen slot index. Returns the
         * new entry, or {@code null} if {@code byteSize > maxBytes} or {@code factory} returns
         * {@code null}.
         */
        SlotEntry put(
            K key,
            long byteSize,
            IntFunction<CloseableHandle> factory,
            Consumer<CloseableHandle> closer
        ) {
            if (key == null || byteSize < 0L || byteSize > this.maxBytes || factory == null) {
                return null;
            }
            List<CloseableHandle> evicted = new ArrayList<>(2);
            SlotEntry prev = this.map.remove(key);
            if (prev != null) {
                this.slotUsed[prev.slot] = false;
                this.totalBytes -= prev.byteSize;
                evicted.add(prev.handle);
            }
            Iterator<Map.Entry<K, SlotEntry>> it = this.map.entrySet().iterator();
            while (it.hasNext() && (this.map.size() >= this.maxEntries || this.totalBytes + byteSize > this.maxBytes)) {
                SlotEntry eldest = it.next().getValue();
                it.remove();
                this.slotUsed[eldest.slot] = false;
                this.totalBytes -= eldest.byteSize;
                evicted.add(eldest.handle);
            }
            for (CloseableHandle h : evicted) {
                if (h != null && closer != null) {
                    closer.accept(h);
                }
            }
            int slot = allocateSlot();
            if (slot < 0) {
                return null;
            }
            this.slotUsed[slot] = true;
            CloseableHandle handle;
            try {
                handle = factory.apply(slot);
            } catch (RuntimeException | Error ex) {
                this.slotUsed[slot] = false;
                throw ex;
            }
            if (handle == null) {
                this.slotUsed[slot] = false;
                return null;
            }
            SlotEntry entry = new SlotEntry(slot, byteSize, handle);
            this.map.put(key, entry);
            this.totalBytes += byteSize;
            return entry;
        }

        List<CloseableHandle> drainAll() {
            if (this.map.isEmpty()) {
                return List.of();
            }
            List<CloseableHandle> out = new ArrayList<>(this.map.size());
            for (SlotEntry entry : this.map.values()) {
                if (entry.handle != null) {
                    out.add(entry.handle);
                }
            }
            this.map.clear();
            Arrays.fill(this.slotUsed, false);
            this.totalBytes = 0L;
            return out;
        }

        private int allocateSlot() {
            for (int i = 0; i < this.slotUsed.length; i++) {
                if (!this.slotUsed[i]) {
                    return i;
                }
            }
            return -1;
        }
    }

    /** Bounded access-order LRU cache for pure-heap CPU source images with an entry and byte cap. */
    static final class ByteBoundedLru<K, V> {
        private record Sized<V>(V value, long bytes) {}

        private final int maxEntries;
        private final long maxBytes;
        private final LinkedHashMap<K, Sized<V>> map;
        private long totalBytes;

        ByteBoundedLru(int maxEntries, long maxBytes) {
            this.maxEntries = Math.max(1, maxEntries);
            this.maxBytes = Math.max(1L, maxBytes);
            this.map = new LinkedHashMap<>(Math.min(32, this.maxEntries), 0.75f, true);
        }

        V get(K key) {
            Sized<V> s = this.map.get(key);
            return s != null ? s.value() : null;
        }

        void put(K key, V value, long bytes) {
            if (key == null || value == null || bytes < 0L || bytes > this.maxBytes) {
                return;
            }
            Sized<V> prev = this.map.remove(key);
            if (prev != null) {
                this.totalBytes -= prev.bytes();
            }
            Iterator<Map.Entry<K, Sized<V>>> it = this.map.entrySet().iterator();
            while (it.hasNext() && (this.map.size() >= this.maxEntries || this.totalBytes + bytes > this.maxBytes)) {
                Sized<V> eldest = it.next().getValue();
                it.remove();
                this.totalBytes -= eldest.bytes();
            }
            this.map.put(key, new Sized<>(value, bytes));
            this.totalBytes += bytes;
        }

        int size() {
            return this.map.size();
        }

        void clear() {
            this.map.clear();
            this.totalBytes = 0L;
        }
    }

    /** Creates an access-order LRU map capped at {@code maxEntries}. */
    static <K, V> Map<K, V> newBoundedLru(int maxEntries) {
        int cap = Math.max(1, maxEntries);
        return new LinkedHashMap<>(Math.min(32, cap), 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
                return size() > cap;
            }
        };
    }

    // ---- Registration & lifecycle hooks ----

    /** Registers {@code marrow:patterned} in {@code SpecialModelRenderers.bootstrap}. */
    public static void register(
        WritableRegistry<MapCodec<? extends SpecialModelRenderer.Unbaked<?>>> registry
    ) {
        if (registry == null) {
            return;
        }
        Registry.register(
            registry,
            Identifier.fromNamespaceAndPath("marrow", "patterned"),
            Unbaked.MAP_CODEC
        );
    }

    /**
     * Tail hook on {@code SpecialModelWrapper.Unbaked.resolveDependencies}: forwards model
     * dependency discovery when the wrapped {@link SpecialModelRenderer.Unbaked} implements
     * {@link ResolvableModel} (such as {@link Unbaked}).
     */
    public static void onSpecialModelResolveDependencies(
        SpecialModelWrapper.Unbaked wrapper,
        ResolvableModel.Resolver resolver
    ) {
        if (wrapper == null || resolver == null) {
            return;
        }
        if (wrapper.specialModel() instanceof ResolvableModel resolvable) {
            resolvable.resolveDependencies(resolver);
        }
    }

    /** Clears all cached source images, failure marks, and composited GPU textures on resource reload. */
    public static void onModelsReloaded() {
        clearCaches();
    }

    /** Clears and closes all cached textures on disconnect, registry swap, client close, or uninstall. */
    public static void reset() {
        clearCaches();
    }

    private static void clearCaches() {
        List<CloseableHandle> toClose;
        synchronized (CACHE_LOCK) {
            List<CloseableHandle> drained = GPU_CACHE.drainAll();
            if (PENDING_CLOSE.isEmpty()) {
                toClose = drained;
            } else {
                toClose = new ArrayList<>(PENDING_CLOSE.size() + drained.size());
                toClose.addAll(PENDING_CLOSE);
                toClose.addAll(drained);
                PENDING_CLOSE.clear();
            }
            MASK_CACHE.clear();
            PATTERN_CACHE.clear();
            FAILED_SOURCES.clear();
            FAILED_COMPOSITES.clear();
            WARNED_KEYS.clear();
            CACHE_EPOCH.incrementAndGet();
        }
        if (!toClose.isEmpty()) {
            closeOrDefer(toClose);
        }
    }

    private static void closeOrDefer(List<CloseableHandle> handles) {
        if (handles.isEmpty()) {
            return;
        }
        List<CloseableHandle> deferred = null;
        Boolean onRenderThread = null;
        for (CloseableHandle h : handles) {
            if (h == null) {
                continue;
            }
            if (!h.requiresRenderThread()) {
                safeCloseHandle(h);
                continue;
            }
            if (onRenderThread == null) {
                onRenderThread = Boolean.valueOf(RenderSystem.isOnRenderThread());
            }
            if (onRenderThread.booleanValue()) {
                safeCloseHandle(h);
            } else if (RenderSystem.tryGetDevice() != null) {
                if (deferred == null) {
                    deferred = new ArrayList<>();
                }
                deferred.add(h);
            }
        }
        if (deferred != null) {
            synchronized (CACHE_LOCK) {
                PENDING_CLOSE.addAll(deferred);
            }
        }
    }

    private static void drainPendingCloseOnRenderThread() {
        List<CloseableHandle> pending;
        synchronized (CACHE_LOCK) {
            if (PENDING_CLOSE.isEmpty()) {
                return;
            }
            pending = new ArrayList<>(PENDING_CLOSE);
            PENDING_CLOSE.clear();
        }
        for (CloseableHandle h : pending) {
            safeCloseHandle(h);
        }
    }

    private static void safeCloseHandle(CloseableHandle handle) {
        if (handle == null) {
            return;
        }
        try {
            handle.close();
        } catch (RuntimeException ex) {
            warnOnce("PATTERNED_TEX_CLOSE_FAIL", "texture", ex.getClass().getSimpleName() + ": " + ex.getMessage());
        }
    }

    static long cacheEpoch() {
        return CACHE_EPOCH.get();
    }

    static int gpuCacheSize() {
        synchronized (CACHE_LOCK) {
            return GPU_CACHE.size();
        }
    }

    static int failedSourceCount() {
        synchronized (CACHE_LOCK) {
            return FAILED_SOURCES.size();
        }
    }

    static int maskCacheSize() {
        synchronized (CACHE_LOCK) {
            return MASK_CACHE.size();
        }
    }

    static int patternCacheSize() {
        synchronized (CACHE_LOCK) {
            return PATTERN_CACHE.size();
        }
    }

    static void markFailedSourceForTest(String key) {
        if (key == null) {
            return;
        }
        synchronized (CACHE_LOCK) {
            FAILED_SOURCES.put(key, Boolean.TRUE);
        }
    }

    static void putTestHandle(CompositeKey key, long bytes, CloseableHandle handle) {
        synchronized (CACHE_LOCK) {
            GPU_CACHE.put(key, bytes, slot -> handle, Mc264PatternedRenderer::safeCloseHandle);
        }
    }

    private static Identifier slotId(int slot) {
        Identifier id = SLOT_IDS[slot];
        if (id == null) {
            id = Identifier.fromNamespaceAndPath("marrow", "dynamic/patterned_" + slot);
            SLOT_IDS[slot] = id;
        }
        return id;
    }

    /** Maps a texture ID ({@code <ns>:<path>}) to its resource path ({@code <ns>:textures/<path>.png}). */
    static Identifier maskResourceLocation(Identifier maskId) {
        return Identifier.fromNamespaceAndPath(maskId.getNamespace(), "textures/" + maskId.getPath() + ".png");
    }

    // ---- Unbaked & baked SpecialModelRenderer ----

    /** Unbaked {@link SpecialModelRenderer} registered under {@code marrow:patterned}. */
    public record Unbaked(Config config) implements SpecialModelRenderer.Unbaked<RenderArg>, ResolvableModel {
        /** MapCodec registered in {@code SpecialModelRenderers}. */
        public static final MapCodec<Unbaked> MAP_CODEC =
            Config.MAP_CODEC.xmap(Unbaked::new, Unbaked::config);

        public Unbaked {
            if (config == null) {
                throw new IllegalArgumentException("config must not be null");
            }
        }

        @Override
        public void resolveDependencies(ResolvableModel.Resolver resolver) {
            if (resolver != null) {
                resolver.markDependency(this.config.model());
            }
        }

        @Override
        public SpecialModelRenderer<RenderArg> bake(SpecialModelRenderer.BakingContext ctx) {
            if (!(ctx instanceof ItemModel.BakingContext itemCtx) || itemCtx.blockModelBaker() == null) {
                warnOnce(
                    "PATTERNED_NO_BAKER",
                    this.config.model().toString(),
                    "marrow:patterned requires an item model baking context with a ModelBaker"
                );
                return null;
            }
            try {
                ModelBaker baker = itemCtx.blockModelBaker();
                ResolvedModel resolved = baker.getModel(this.config.model());
                if (resolved == null) {
                    warnOnce("PATTERNED_MODEL_MISSING", this.config.model().toString(), "model resolved to null");
                    return null;
                }
                if (MissingCuboidModel.LOCATION.toString().equals(resolved.debugName())
                    && !MissingCuboidModel.LOCATION.equals(this.config.model())) {
                    warnOnce(
                        "PATTERNED_MODEL_MISSING",
                        this.config.model().toString(),
                        "model was not found; falling back to missing item model"
                    );
                    return null;
                }
                TextureSlots texSlots = resolved.getTopTextureSlots();
                QuadCollection qc = resolved.bakeTopGeometry(texSlots, baker, BlockModelRotation.IDENTITY);
                List<BakedQuad> all = qc != null ? qc.getAll() : List.of();
                if (all.isEmpty()) {
                    warnOnce(
                        "PATTERNED_MODEL_EMPTY",
                        this.config.model().toString(),
                        "model baked to zero quads; falling back to missing item model"
                    );
                    return null;
                }
                OverlayQuad[] overlayQuads = buildOverlayQuads(all, this.config.faces());
                if (overlayQuads.length == 0) {
                    warnOnce(
                        "PATTERNED_FACE_EMPTY",
                        this.config.model() + ":" + this.config.faces(),
                        "model has no non-degenerate quads facing " + this.config.faces()
                            + "; rendering base model without banner overlay"
                    );
                }
                return new Renderer(this.config, all, overlayQuads);
            } catch (RuntimeException ex) {
                warnOnce(
                    "PATTERNED_BAKE_FAIL",
                    this.config.model().toString(),
                    ex.getClass().getSimpleName() + ": " + ex.getMessage()
                );
                return null;
            }
        }

        @Override
        public MapCodec<Unbaked> type() {
            return MAP_CODEC;
        }
    }

    /** Baked {@link SpecialModelRenderer} for {@code marrow:patterned}. */
    public static final class Renderer implements SpecialModelRenderer<RenderArg> {
        private final Config config;
        private final Identifier maskId;
        private final PatternAtlas atlas;
        private final ItemQuads baseQuads;
        private final ItemQuads solidOnlyQuads;
        private final ItemQuads translucentOnlyQuads;
        private final Vector3fc[] extents;
        private final int overlayQuadCount;
        private final Model.Simple overlayModel;
        private final Model.Simple glintModel;

        Renderer(Config config, List<BakedQuad> allQuads, OverlayQuad[] overlayQuads) {
            if (config == null) {
                throw new IllegalArgumentException("config must not be null");
            }
            this.config = config;
            this.maskId = config.mask().orElse(null);
            this.atlas = config.atlas();
            List<BakedQuad> safeAll = allQuads != null ? allQuads : List.of();
            this.baseQuads = safeAll.isEmpty() ? ItemQuads.EMPTY : ItemQuads.split(safeAll);
            if (!this.baseQuads.solid().isEmpty() && !this.baseQuads.translucent().isEmpty()) {
                this.solidOnlyQuads = new ItemQuads(this.baseQuads.solid(), this.baseQuads.solid(), List.of());
                this.translucentOnlyQuads =
                    new ItemQuads(this.baseQuads.translucent(), List.of(), this.baseQuads.translucent());
            } else {
                this.solidOnlyQuads = null;
                this.translucentOnlyQuads = null;
            }
            this.extents = safeAll.isEmpty() ? new Vector3fc[0] : CuboidItemModelWrapper.computeExtents(safeAll);
            OverlayQuad[] safeOverlay = overlayQuads != null ? overlayQuads : new OverlayQuad[0];
            this.overlayQuadCount = safeOverlay.length;
            if (safeOverlay.length > 0) {
                ModelPart overlayRoot = new ModelPart(List.of(new OverlayQuadCube(safeOverlay)), Map.of());
                this.overlayModel = new Model.Simple(overlayRoot, id -> RenderTypes.bannerPattern(id));
            } else {
                this.overlayModel = null;
            }
            List<BakedQuad> solid = this.baseQuads.solid();
            if (!solid.isEmpty() && safeOverlay.length > 0) {
                ModelPart glintRoot = new ModelPart(List.of(new GlintQuadCube(solid)), Map.of());
                this.glintModel = new Model.Simple(glintRoot, id -> RenderTypes.patternedShieldGlint());
            } else {
                this.glintModel = null;
            }
        }

        Config config() {
            return this.config;
        }

        int overlayQuadCount() {
            return this.overlayQuadCount;
        }

        @Override
        public RenderArg extractArgument(ItemStack stack) {
            return extractFromStack(stack);
        }

        @Override
        public void submit(
            RenderArg arg,
            PoseStack poseStack,
            SubmitNodeCollector collector,
            int lightCoords,
            int overlayCoords,
            boolean hasFoil,
            int outlineColor
        ) {
            if (poseStack == null || collector == null || this.baseQuads.isEmpty()) {
                return;
            }
            Identifier overlayTex = null;
            if (arg != null && this.overlayModel != null) {
                overlayTex = resolveOverlayTexture(this.maskId, this.atlas, arg);
            }
            if (overlayTex == null) {
                ItemStackRenderState.FoilType foil = hasFoil
                    ? ItemStackRenderState.FoilType.STANDARD
                    : ItemStackRenderState.FoilType.NONE;
                collector.submitItem(
                    poseStack,
                    ItemDisplayContext.NONE,
                    lightCoords,
                    overlayCoords,
                    outlineColor,
                    ItemStackRenderState.LayerRenderState.EMPTY_TINTS,
                    this.baseQuads,
                    foil
                );
                return;
            }

            // Submit solid base quads without inline glint at order 0, the masked banner composite
            // at order 1 (depthWrite = false, GREATER_THAN_OR_EQUAL), and patternedShieldGlint
            // (CompareOp.EQUAL against the solid base depth) at order 2 so enchantment glint draws
            // cleanly over both the shield and its painted banner without bleeding into cutouts.
            if (hasFoil && this.solidOnlyQuads != null && this.translucentOnlyQuads != null) {
                collector.submitItem(
                    poseStack,
                    ItemDisplayContext.NONE,
                    lightCoords,
                    overlayCoords,
                    outlineColor,
                    ItemStackRenderState.LayerRenderState.EMPTY_TINTS,
                    this.solidOnlyQuads,
                    ItemStackRenderState.FoilType.NONE
                );
                collector.submitItem(
                    poseStack,
                    ItemDisplayContext.NONE,
                    lightCoords,
                    overlayCoords,
                    outlineColor,
                    ItemStackRenderState.LayerRenderState.EMPTY_TINTS,
                    this.translucentOnlyQuads,
                    ItemStackRenderState.FoilType.STANDARD
                );
            } else {
                ItemStackRenderState.FoilType baseFoil = (hasFoil && this.glintModel == null)
                    ? ItemStackRenderState.FoilType.STANDARD
                    : ItemStackRenderState.FoilType.NONE;
                collector.submitItem(
                    poseStack,
                    ItemDisplayContext.NONE,
                    lightCoords,
                    overlayCoords,
                    outlineColor,
                    ItemStackRenderState.LayerRenderState.EMPTY_TINTS,
                    this.baseQuads,
                    baseFoil
                );
            }

            collector.order(1).submitModel(
                this.overlayModel,
                Unit.INSTANCE,
                poseStack,
                RenderTypes.bannerPattern(overlayTex),
                lightCoords,
                overlayCoords,
                -1,
                null,
                0
            );

            if (hasFoil && this.glintModel != null) {
                collector.order(2).submitModel(
                    this.glintModel,
                    Unit.INSTANCE,
                    poseStack,
                    RenderTypes.patternedShieldGlint(),
                    lightCoords,
                    overlayCoords,
                    -1,
                    null,
                    0
                );
            }
        }

        @Override
        public void getExtents(Consumer<Vector3fc> out) {
            if (out == null) {
                return;
            }
            for (Vector3fc v : this.extents) {
                out.accept(v);
            }
        }
    }

    /** Extracts {@code BASE_COLOR} and up to {@value #MAX_PATTERNS} bound {@code BANNER_PATTERNS} layers. */
    static RenderArg extractFromStack(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        DyeColor baseColor = stack.get(DataComponents.BASE_COLOR);
        BannerPatternLayers patterns = stack.get(DataComponents.BANNER_PATTERNS);
        List<BannerPatternLayers.Layer> rawLayers =
            patterns != null && patterns.layers() != null ? patterns.layers() : List.of();
        if (baseColor == null && rawLayers.isEmpty()) {
            return null;
        }
        List<PatternLayerKey> copied = Collections.emptyList();
        if (!rawLayers.isEmpty()) {
            int limit = Math.min(MAX_PATTERNS, rawLayers.size());
            List<PatternLayerKey> buf = new ArrayList<>(limit);
            for (int i = 0; i < rawLayers.size() && buf.size() < MAX_PATTERNS; i++) {
                BannerPatternLayers.Layer layer = rawLayers.get(i);
                if (layer == null || layer.color() == null) {
                    continue;
                }
                Holder<BannerPattern> holder = layer.pattern();
                if (holder == null || !holder.isBound()) {
                    continue;
                }
                BannerPattern value = holder.value();
                if (value == null || value.assetId() == null) {
                    continue;
                }
                buf.add(new PatternLayerKey(value.assetId(), layer.color()));
            }
            if (!buf.isEmpty()) {
                copied = List.copyOf(buf);
            }
        }
        if (baseColor == null && copied.isEmpty()) {
            return null;
        }
        DyeColor effectiveBase = baseColor != null ? baseColor : DyeColor.WHITE;
        return new RenderArg(effectiveBase, copied, CACHE_EPOCH.get());
    }

    // ---- Overlay geometry & planar UV projection ----

    /**
     * Projects all quads whose {@link BakedQuad#direction()} is in {@code faces} onto each face's
     * viewer-oriented {@code [0, 1] x [0, 1]} planar bounding box and offsets vertices outward by
     * {@value #OVERLAY_NORMAL_OFFSET} along each quad's geometric normal.
     */
    static OverlayQuad[] buildOverlayQuads(List<BakedQuad> allQuads, List<Direction> faces) {
        if (allQuads == null || allQuads.isEmpty() || faces == null || faces.isEmpty()) {
            return new OverlayQuad[0];
        }
        List<OverlayQuad> out = new ArrayList<>();
        for (Direction dir : faces) {
            if (dir == null) {
                continue;
            }
            float minR = Float.POSITIVE_INFINITY;
            float maxR = Float.NEGATIVE_INFINITY;
            float minD = Float.POSITIVE_INFINITY;
            float maxD = Float.NEGATIVE_INFINITY;
            int matched = 0;
            for (BakedQuad q : allQuads) {
                if (q == null || q.direction() != dir) {
                    continue;
                }
                matched++;
                for (int v = 0; v < BakedQuad.VERTEX_COUNT; v++) {
                    Vector3fc p = q.position(v);
                    float r = projectRight(dir, p.x(), p.y(), p.z());
                    float d = projectDown(dir, p.x(), p.y(), p.z());
                    if (r < minR) minR = r;
                    if (r > maxR) maxR = r;
                    if (d < minD) minD = d;
                    if (d > maxD) maxD = d;
                }
            }
            float spanR = maxR - minR;
            float spanD = maxD - minD;
            if (matched == 0 || !Float.isFinite(spanR) || !Float.isFinite(spanD)
                || spanR <= SPAN_EPS || spanD <= SPAN_EPS) {
                continue;
            }
            float invR = 1.0f / spanR;
            float invD = 1.0f / spanD;
            Vector3fc shadeNormal = dir.getUnitVec3f();
            for (BakedQuad q : allQuads) {
                if (q == null || q.direction() != dir) {
                    continue;
                }
                Vector3fc q0 = q.position0();
                Vector3fc q1 = q.position1();
                Vector3fc q2 = q.position2();
                Vector3fc q3 = q.position3();
                Vector3f gn = computeOutwardNormal(q0, q1, q2, q3, shadeNormal);
                float ox = gn.x() * OVERLAY_NORMAL_OFFSET;
                float oy = gn.y() * OVERLAY_NORMAL_OFFSET;
                float oz = gn.z() * OVERLAY_NORMAL_OFFSET;
                Vector3f p0 = new Vector3f(q0.x() + ox, q0.y() + oy, q0.z() + oz);
                Vector3f p1 = new Vector3f(q1.x() + ox, q1.y() + oy, q1.z() + oz);
                Vector3f p2 = new Vector3f(q2.x() + ox, q2.y() + oy, q2.z() + oz);
                Vector3f p3 = new Vector3f(q3.x() + ox, q3.y() + oy, q3.z() + oz);
                float u0 = clamp01((projectRight(dir, q0.x(), q0.y(), q0.z()) - minR) * invR);
                float v0 = clamp01((projectDown(dir, q0.x(), q0.y(), q0.z()) - minD) * invD);
                float u1 = clamp01((projectRight(dir, q1.x(), q1.y(), q1.z()) - minR) * invR);
                float v1 = clamp01((projectDown(dir, q1.x(), q1.y(), q1.z()) - minD) * invD);
                float u2 = clamp01((projectRight(dir, q2.x(), q2.y(), q2.z()) - minR) * invR);
                float v2 = clamp01((projectDown(dir, q2.x(), q2.y(), q2.z()) - minD) * invD);
                float u3 = clamp01((projectRight(dir, q3.x(), q3.y(), q3.z()) - minR) * invR);
                float v3 = clamp01((projectDown(dir, q3.x(), q3.y(), q3.z()) - minD) * invD);
                int emission = q.materialInfo() != null ? q.materialInfo().lightEmission() : 0;
                out.add(new OverlayQuad(p0, p1, p2, p3, u0, v0, u1, v1, u2, v2, u3, v3, shadeNormal, emission));
            }
        }
        return out.toArray(new OverlayQuad[0]);
    }

    /** Viewer-right coordinate when facing {@code dir} from outside the model (matches vanilla face UVs). */
    static float projectRight(Direction dir, float x, float y, float z) {
        return switch (dir) {
            case NORTH -> -x;
            case SOUTH, UP, DOWN -> x;
            case EAST -> -z;
            case WEST -> z;
        };
    }

    /** Viewer-down coordinate when facing {@code dir} from outside the model (matches vanilla face UVs). */
    static float projectDown(Direction dir, float x, float y, float z) {
        return switch (dir) {
            case NORTH, SOUTH, EAST, WEST -> -y;
            case UP -> z;
            case DOWN -> -z;
        };
    }

    /** Computes the unit geometric normal of a quad aligned with {@code fallbackDir}. */
    static Vector3f computeOutwardNormal(
        Vector3fc p0, Vector3fc p1, Vector3fc p2, Vector3fc p3, Vector3fc fallbackDir
    ) {
        float d0x = p2.x() - p0.x();
        float d0y = p2.y() - p0.y();
        float d0z = p2.z() - p0.z();
        float d1x = p3.x() - p1.x();
        float d1y = p3.y() - p1.y();
        float d1z = p3.z() - p1.z();
        float nx = d0y * d1z - d0z * d1y;
        float ny = d0z * d1x - d0x * d1z;
        float nz = d0x * d1y - d0y * d1x;
        float lenSq = nx * nx + ny * ny + nz * nz;
        if (!Float.isFinite(lenSq) || lenSq <= NORMAL_EPS_SQ) {
            return new Vector3f(fallbackDir);
        }
        float invLen = 1.0f / (float) Math.sqrt(lenSq);
        nx *= invLen;
        ny *= invLen;
        nz *= invLen;
        if (nx * fallbackDir.x() + ny * fallbackDir.y() + nz * fallbackDir.z() < 0.0f) {
            nx = -nx;
            ny = -ny;
            nz = -nz;
        }
        return new Vector3f(nx, ny, nz);
    }

    private static float clamp01(float v) {
        if (v <= 0.0f) return 0.0f;
        if (v >= 1.0f) return 1.0f;
        return v;
    }

    static int applyLightEmission(int packedLight, int emission) {
        if (emission <= 0) {
            return packedLight;
        }
        int em = Math.min(15, emission);
        int block = (packedLight >>> 4) & 0xF;
        if (em <= block) {
            return packedLight;
        }
        return (packedLight & ~0xF0) | (em << 4);
    }

    /** {@link ModelPart.Cube} emitting the pre-projected, normal-offset banner overlay quads. */
    static final class OverlayQuadCube extends ModelPart.Cube {
        private final OverlayQuad[] quads;

        OverlayQuadCube(OverlayQuad[] quads) {
            super(0, 0, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, 1.0f, 1.0f, Set.of());
            this.quads = quads;
        }

        @Override
        public void compile(
            PoseStack.Pose pose,
            VertexConsumer consumer,
            int lightCoords,
            int overlayCoords,
            int color
        ) {
            Matrix4f pm = pose.pose();
            Vector3f pos = new Vector3f();
            Vector3f norm = new Vector3f();
            for (OverlayQuad q : this.quads) {
                pose.transformNormal(q.shadeNormal, norm);
                int light = applyLightEmission(lightCoords, q.lightEmission);
                float nx = norm.x();
                float ny = norm.y();
                float nz = norm.z();
                pm.transformPosition(q.p0, pos);
                consumer.addVertex(pos.x(), pos.y(), pos.z(), color, q.u0, q.v0, overlayCoords, light, nx, ny, nz);
                pm.transformPosition(q.p1, pos);
                consumer.addVertex(pos.x(), pos.y(), pos.z(), color, q.u1, q.v1, overlayCoords, light, nx, ny, nz);
                pm.transformPosition(q.p2, pos);
                consumer.addVertex(pos.x(), pos.y(), pos.z(), color, q.u2, q.v2, overlayCoords, light, nx, ny, nz);
                pm.transformPosition(q.p3, pos);
                consumer.addVertex(pos.x(), pos.y(), pos.z(), color, q.u3, q.v3, overlayCoords, light, nx, ny, nz);
            }
        }
    }

    /**
     * {@link ModelPart.Cube} emitting the exact un-offset solid base quads via
     * {@link Matrix4f#transformPosition(Vector3fc, Vector3f)} (matching
     * {@link VertexConsumer#putBakedQuad}) so {@code RenderTypes.patternedShieldGlint()}'s
     * {@code CompareOp.EQUAL} depth test hits the base shield cleanly.
     */
    static final class GlintQuadCube extends ModelPart.Cube {
        private final BakedQuad[] quads;

        GlintQuadCube(List<BakedQuad> solidQuads) {
            super(0, 0, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.0f, false, 1.0f, 1.0f, Set.of());
            this.quads = solidQuads.toArray(new BakedQuad[0]);
        }

        @Override
        public void compile(
            PoseStack.Pose pose,
            VertexConsumer consumer,
            int lightCoords,
            int overlayCoords,
            int color
        ) {
            Matrix4f pm = pose.pose();
            Vector3f pos = new Vector3f();
            Vector3f norm = new Vector3f();
            for (BakedQuad q : this.quads) {
                pose.transformNormal(q.direction().getUnitVec3f(), norm);
                float nx = norm.x();
                float ny = norm.y();
                float nz = norm.z();
                for (int v = 0; v < BakedQuad.VERTEX_COUNT; v++) {
                    pm.transformPosition(q.position(v), pos);
                    long uv = q.packedUV(v);
                    consumer.addVertex(
                        pos.x(), pos.y(), pos.z(),
                        color,
                        UVPair.unpackU(uv), UVPair.unpackV(uv),
                        overlayCoords, lightCoords,
                        nx, ny, nz
                    );
                }
            }
        }
    }

    // ---- Texture loading, compositing, and Renderpearl upload ----

    private static Identifier resolveOverlayTexture(Identifier maskId, PatternAtlas atlas, RenderArg arg) {
        if (!RenderSystem.isOnRenderThread() || RenderSystem.tryGetDevice() == null) {
            return null;
        }
        drainPendingCloseOnRenderThread();
        Minecraft mc = Minecraft.getInstance();
        if (mc == null) {
            return null;
        }
        TextureManager tm = mc.getTextureManager();
        ResourceProvider resources = mc.getResourceManager();
        if (tm == null || resources == null) {
            return null;
        }
        CompositeKey key = new CompositeKey(maskId, atlas, arg.baseColor(), arg.layers());
        long startEpoch;
        synchronized (CACHE_LOCK) {
            startEpoch = CACHE_EPOCH.get();
            TextureSlotCache.SlotEntry hit = GPU_CACHE.get(key);
            if (hit != null) {
                return slotId(hit.slot);
            }
            if (FAILED_COMPOSITES.containsKey(key)) {
                return null;
            }
        }

        ArgbImage composited = buildComposite(
            resources,
            maskId,
            atlas,
            arg.baseColor(),
            arg.layers(),
            Mc264PatternedRenderer::readPngWithNativeImage
        );
        if (composited == null) {
            synchronized (CACHE_LOCK) {
                if (CACHE_EPOCH.get() == startEpoch) {
                    FAILED_COMPOSITES.put(key, Boolean.TRUE);
                }
            }
            return null;
        }

        long bytes = composited.byteSize();
        try {
            TextureSlotCache.SlotEntry stored;
            synchronized (CACHE_LOCK) {
                if (CACHE_EPOCH.get() != startEpoch) {
                    return null;
                }
                TextureSlotCache.SlotEntry race = GPU_CACHE.get(key);
                if (race != null) {
                    return slotId(race.slot);
                }
                stored = GPU_CACHE.put(
                    key,
                    bytes,
                    slot -> uploadToSlot(tm, slotId(slot), composited),
                    Mc264PatternedRenderer::safeCloseHandle
                );
                if (stored == null) {
                    FAILED_COMPOSITES.put(key, Boolean.TRUE);
                    return null;
                }
            }
            return slotId(stored.slot);
        } catch (RuntimeException ex) {
            warnOnce(
                "PATTERNED_UPLOAD_FAIL",
                String.valueOf(maskId) + ":" + atlas.serializedName(),
                ex.getClass().getSimpleName() + ": " + ex.getMessage()
            );
            synchronized (CACHE_LOCK) {
                FAILED_COMPOSITES.put(key, Boolean.TRUE);
            }
            return null;
        }
    }

    private static CloseableHandle uploadToSlot(TextureManager tm, Identifier id, ArgbImage image) {
        GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
        TextureResources res;
        try (NativeImage nativeImg = new NativeImage(NativeImage.Format.RGBA, image.width, image.height, false)) {
            int w = image.width;
            int h = image.height;
            int[] px = image.pixels;
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    nativeImg.setPixel(x, y, px[row + x]);
                }
            }
            res = TextureResources.from2dImage(id::toString, nativeImg, sampler);
        }
        try {
            tm.registerProvider(id, new ExternalTextureProvider(res));
        } catch (RuntimeException | Error ex) {
            try {
                res.close();
            } catch (RuntimeException suppressed) {
                ex.addSuppressed(suppressed);
            }
            throw ex;
        }
        return new GpuTextureHandle(tm, id, res);
    }

    /** Decodes a PNG resource stream into an {@link ArgbImage}, returning {@code null} on failure. */
    @FunctionalInterface
    interface PngDecoder {
        ArgbImage decode(InputStream in, int maxDim) throws IOException;
    }

    /**
     * Validates the 24-byte PNG signature and {@code IHDR} dimensions before invoking
     * {@link NativeImage#read(InputStream)} so oversized PNGs fail closed without allocating.
     */
    static void checkPngHeader(byte[] header, int len, int maxDim) throws IOException {
        if (header == null || len < 24) {
            throw new IOException("truncated PNG header");
        }
        if ((header[0] & 0xFF) != 0x89 || header[1] != 'P' || header[2] != 'N' || header[3] != 'G'
            || header[4] != 0x0D || header[5] != 0x0A || header[6] != 0x1A || header[7] != 0x0A) {
            throw new IOException("invalid PNG signature");
        }
        if (header[12] != 'I' || header[13] != 'H' || header[14] != 'D' || header[15] != 'R') {
            throw new IOException("missing PNG IHDR chunk");
        }
        int w = ((header[16] & 0xFF) << 24) | ((header[17] & 0xFF) << 16)
            | ((header[18] & 0xFF) << 8) | (header[19] & 0xFF);
        int h = ((header[20] & 0xFF) << 24) | ((header[21] & 0xFF) << 16)
            | ((header[22] & 0xFF) << 8) | (header[23] & 0xFF);
        if (w <= 0 || h <= 0 || w > maxDim || h > maxDim) {
            throw new IOException("PNG dimensions " + w + "x" + h + " exceed limit " + maxDim);
        }
    }

    static ArgbImage readPngWithNativeImage(InputStream in, int maxDim) throws IOException {
        BufferedInputStream bis = in instanceof BufferedInputStream b ? b : new BufferedInputStream(in);
        bis.mark(24);
        byte[] header = new byte[24];
        int read = 0;
        while (read < header.length) {
            int n = bis.read(header, read, header.length - read);
            if (n < 0) {
                break;
            }
            read += n;
        }
        checkPngHeader(header, read, maxDim);
        bis.reset();
        try (NativeImage img = NativeImage.read(bis)) {
            if (img.format() != NativeImage.Format.RGBA) {
                throw new IOException("expected RGBA image, got " + img.format());
            }
            int w = img.getWidth();
            int h = img.getHeight();
            if (w <= 0 || h <= 0 || w > maxDim || h > maxDim) {
                throw new IOException("image dimensions " + w + "x" + h + " exceed limit " + maxDim);
            }
            int[] px = new int[w * h];
            for (int y = 0; y < h; y++) {
                int row = y * w;
                for (int x = 0; x < w; x++) {
                    px[row + x] = img.getPixel(x, y);
                }
            }
            return new ArgbImage(w, h, px);
        }
    }

    /**
     * Loads the optional mask, base pattern, and up to {@value #MAX_PATTERNS} pattern layers from
     * {@code resources} (with bounded CPU caching) and composites them into a straight-alpha
     * {@link ArgbImage}. Returns {@code null} when a configured mask is missing/invalid/empty or
     * when the base pattern texture is missing/invalid.
     */
    static ArgbImage buildComposite(
        ResourceProvider resources,
        Identifier maskId,
        PatternAtlas atlas,
        DyeColor baseColor,
        List<PatternLayerKey> layers,
        PngDecoder decoder
    ) {
        return buildCompositeWithTint(
            resources,
            maskId,
            atlas,
            baseColor,
            layers,
            decoder,
            color -> CommonColors.TEXTURE_TINT_COLORS.pick(color).intValue()
        );
    }

    static ArgbImage buildCompositeWithTint(
        ResourceProvider resources,
        Identifier maskId,
        PatternAtlas atlas,
        DyeColor baseColor,
        List<PatternLayerKey> layers,
        PngDecoder decoder,
        Function<DyeColor, Integer> tintLookup
    ) {
        if (resources == null || atlas == null || baseColor == null || decoder == null || tintLookup == null) {
            return null;
        }
        MaskImage mask = null;
        if (maskId != null) {
            mask = loadMask(resources, maskId, decoder);
            if (mask == null || mask.isEmpty()) {
                return null;
            }
        }
        ArgbImage baseImg = loadPattern(resources, atlas.baseResource(), atlas, decoder, "PATTERNED_BASE_MISSING");
        if (baseImg == null) {
            return null;
        }
        int baseTint = tintLookup.apply(baseColor).intValue();
        List<TintedLayer> tinted = Collections.emptyList();
        if (layers != null && !layers.isEmpty()) {
            int limit = Math.min(MAX_PATTERNS, layers.size());
            List<TintedLayer> buf = new ArrayList<>(limit);
            for (int i = 0; i < limit; i++) {
                PatternLayerKey lk = layers.get(i);
                if (lk == null) {
                    continue;
                }
                ArgbImage layerImg = loadPattern(
                    resources,
                    atlas.patternResource(lk.assetId()),
                    atlas,
                    decoder,
                    "PATTERNED_LAYER_MISSING"
                );
                if (layerImg != null) {
                    buf.add(new TintedLayer(layerImg, tintLookup.apply(lk.color()).intValue()));
                }
            }
            tinted = buf;
        }
        return composite(mask, baseImg, baseTint, tinted);
    }

    static MaskImage loadMask(ResourceProvider resources, Identifier maskId, PngDecoder decoder) {
        Identifier loc = maskResourceLocation(maskId);
        String cacheKey = "mask:" + loc;
        synchronized (CACHE_LOCK) {
            MaskImage hit = MASK_CACHE.get(cacheKey);
            if (hit != null) {
                return hit;
            }
            if (FAILED_SOURCES.containsKey(cacheKey)) {
                return null;
            }
        }
        ArgbImage raw = openAndDecode(resources, loc, MAX_MASK_DIM, decoder, "PATTERNED_MASK_MISSING", cacheKey);
        if (raw == null) {
            return null;
        }
        MaskImage mask = MaskImage.fromArgb(raw);
        synchronized (CACHE_LOCK) {
            MASK_CACHE.put(cacheKey, mask, mask.byteSize());
        }
        return mask;
    }

    static ArgbImage loadPattern(
        ResourceProvider resources,
        Identifier loc,
        PatternAtlas atlas,
        PngDecoder decoder,
        String warnCode
    ) {
        String cacheKey = "pat:" + atlas.serializedName() + ":" + loc;
        synchronized (CACHE_LOCK) {
            ArgbImage hit = PATTERN_CACHE.get(cacheKey);
            if (hit != null) {
                return hit;
            }
            if (FAILED_SOURCES.containsKey(cacheKey)) {
                return null;
            }
        }
        ArgbImage raw = openAndDecode(resources, loc, MAX_PATTERN_DIM, decoder, warnCode, cacheKey);
        if (raw == null) {
            return null;
        }
        ArgbImage cropped = cropPatternCanvas(raw, atlas);
        if (cropped == null) {
            synchronized (CACHE_LOCK) {
                FAILED_SOURCES.put(cacheKey, Boolean.TRUE);
            }
            warnOnce(warnCode, loc.toString(), "pattern texture " + raw.width + "x" + raw.height + " is too small");
            return null;
        }
        synchronized (CACHE_LOCK) {
            PATTERN_CACHE.put(cacheKey, cropped, cropped.byteSize());
        }
        return cropped;
    }

    private static ArgbImage openAndDecode(
        ResourceProvider resources,
        Identifier loc,
        int maxDim,
        PngDecoder decoder,
        String warnCode,
        String cacheKey
    ) {
        try {
            Optional<Resource> opt = resources.getResource(loc);
            if (opt == null || opt.isEmpty()) {
                synchronized (CACHE_LOCK) {
                    FAILED_SOURCES.put(cacheKey, Boolean.TRUE);
                }
                warnOnce(warnCode, loc.toString(), "texture resource not found");
                return null;
            }
            try (InputStream in = opt.get().open()) {
                ArgbImage img = decoder.decode(in, maxDim);
                if (img == null || img.width <= 0 || img.height <= 0 || img.width > maxDim || img.height > maxDim) {
                    synchronized (CACHE_LOCK) {
                        FAILED_SOURCES.put(cacheKey, Boolean.TRUE);
                    }
                    warnOnce(warnCode, loc.toString(), "decoded image is empty or exceeds " + maxDim + "px");
                    return null;
                }
                return img;
            }
        } catch (IOException | RuntimeException ex) {
            synchronized (CACHE_LOCK) {
                FAILED_SOURCES.put(cacheKey, Boolean.TRUE);
            }
            warnOnce(warnCode, loc.toString(), ex.getClass().getSimpleName() + ": " + ex.getMessage());
            return null;
        }
    }

    /**
     * Crops the pattern canvas from a {@code 64x64}-layout shield or banner pattern texture,
     * scaling the sub-rectangle proportionally for HD or reduced-resolution resource packs.
     */
    static ArgbImage cropPatternCanvas(ArgbImage full, PatternAtlas atlas) {
        if (full == null || atlas == null) {
            return null;
        }
        int fw = full.width;
        int fh = full.height;
        int x0 = (atlas.rectX * fw) / PATTERN_SHEET_REF;
        int y0 = (atlas.rectY * fh) / PATTERN_SHEET_REF;
        int x1 = ((atlas.rectX + atlas.rectW) * fw + PATTERN_SHEET_REF - 1) / PATTERN_SHEET_REF;
        int y1 = ((atlas.rectY + atlas.rectH) * fh + PATTERN_SHEET_REF - 1) / PATTERN_SHEET_REF;
        x0 = Math.max(0, Math.min(fw, x0));
        y0 = Math.max(0, Math.min(fh, y0));
        x1 = Math.max(0, Math.min(fw, x1));
        y1 = Math.max(0, Math.min(fh, y1));
        int cw = x1 - x0;
        int ch = y1 - y0;
        if (cw <= 0 || ch <= 0) {
            return null;
        }
        int[] out = new int[cw * ch];
        for (int y = 0; y < ch; y++) {
            System.arraycopy(full.pixels, (y0 + y) * fw + x0, out, y * cw, cw);
        }
        return new ArgbImage(cw, ch, out);
    }

    /**
     * Composites the tinted base pattern and up to {@value #MAX_PATTERNS} tinted pattern layers
     * using straight-alpha Porter-Duff {@code SRC_OVER}, mapped onto the mask's non-zero-alpha
     * bounding box (or the full output when {@code mask == null}) and multiplied by mask alpha.
     */
    static ArgbImage composite(
        MaskImage mask,
        ArgbImage basePattern,
        int baseTintArgb,
        List<TintedLayer> layers
    ) {
        if (basePattern == null) {
            return null;
        }
        if (mask != null && mask.isEmpty()) {
            return null;
        }
        int layerCount = layers == null ? 0 : Math.min(MAX_PATTERNS, layers.size());
        int maxPatW = basePattern.width;
        int maxPatH = basePattern.height;
        for (int i = 0; i < layerCount; i++) {
            TintedLayer layer = layers.get(i);
            if (layer != null && layer.image() != null) {
                if (layer.image().width > maxPatW) maxPatW = layer.image().width;
                if (layer.image().height > maxPatH) maxPatH = layer.image().height;
            }
        }

        int outW;
        int outH;
        int boxX;
        int boxY;
        int boxW;
        int boxH;
        int scale;
        if (mask == null) {
            outW = Math.min(maxPatW, MAX_COMPOSITE_DIM);
            outH = Math.min(maxPatH, MAX_COMPOSITE_DIM);
            boxX = 0;
            boxY = 0;
            boxW = outW;
            boxH = outH;
            scale = 1;
        } else {
            if (mask.width > MAX_COMPOSITE_DIM || mask.height > MAX_COMPOSITE_DIM) {
                return null;
            }
            int bboxW = mask.maxX - mask.minX + 1;
            int bboxH = mask.maxY - mask.minY + 1;
            int needX = (maxPatW + bboxW - 1) / bboxW;
            int needY = (maxPatH + bboxH - 1) / bboxH;
            int maxScaleByDim = Math.max(1, Math.min(MAX_COMPOSITE_DIM / mask.width, MAX_COMPOSITE_DIM / mask.height));
            scale = Math.min(maxScaleByDim, Math.min(MAX_MASK_UPSCALE, Math.max(1, Math.max(needX, needY))));
            outW = mask.width * scale;
            outH = mask.height * scale;
            boxX = mask.minX * scale;
            boxY = mask.minY * scale;
            boxW = bboxW * scale;
            boxH = bboxH * scale;
        }

        int[] out = new int[outW * outH];
        int baseW = basePattern.width;
        int baseH = basePattern.height;
        int[] basePx = basePattern.pixels;
        for (int by = 0; by < boxH; by++) {
            int oy = boxY + by;
            int outRow = oy * outW;
            int maskRow = mask != null ? (oy / scale) * mask.width : 0;
            int baseSy = sampleIndex(by, boxH, baseH) * baseW;
            for (int bx = 0; bx < boxW; bx++) {
                int ox = boxX + bx;
                int maskA = mask != null ? (mask.alpha[maskRow + (ox / scale)] & 0xFF) : 255;
                if (maskA == 0) {
                    continue;
                }
                int dst = tintArgb(basePx[baseSy + sampleIndex(bx, boxW, baseW)], baseTintArgb);
                for (int i = 0; i < layerCount; i++) {
                    TintedLayer layer = layers.get(i);
                    if (layer == null || layer.image() == null) {
                        continue;
                    }
                    ArgbImage li = layer.image();
                    int sx = sampleIndex(bx, boxW, li.width);
                    int sy = sampleIndex(by, boxH, li.height);
                    int src = tintArgb(li.pixels[sy * li.width + sx], layer.tintArgb());
                    dst = blendSrcOver(src, dst);
                }
                int finalA = mulDiv255(dst >>> 24, maskA);
                out[outRow + ox] = finalA == 0 ? 0 : ((finalA << 24) | (dst & 0x00FF_FFFF));
            }
        }
        return new ArgbImage(outW, outH, out);
    }

    /** Pixel-center nearest-neighbor index mapping preserving left-right symmetry. */
    static int sampleIndex(int dstCoord, int dstSize, int srcSize) {
        long num = (2L * dstCoord + 1L) * srcSize;
        int idx = (int) (num / (2L * dstSize));
        if (idx < 0) return 0;
        if (idx >= srcSize) return srcSize - 1;
        return idx;
    }

    /** Exact {@code round(a * b / 255.0)} for {@code a, b} in {@code [0, 255]}. */
    static int mulDiv255(int a, int b) {
        int t = a * b + 128;
        return (t + (t >> 8)) >> 8;
    }

    /** Component-wise {@code 0xAARRGGBB} multiply. */
    static int tintArgb(int texel, int tint) {
        int a = mulDiv255(texel >>> 24, tint >>> 24);
        if (a == 0) {
            return 0;
        }
        int r = mulDiv255((texel >>> 16) & 0xFF, (tint >>> 16) & 0xFF);
        int g = mulDiv255((texel >>> 8) & 0xFF, (tint >>> 8) & 0xFF);
        int b = mulDiv255(texel & 0xFF, tint & 0xFF);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    /** Straight-alpha Porter-Duff {@code SRC_OVER} matching {@code BlendFunction.TRANSLUCENT}. */
    static int blendSrcOver(int src, int dst) {
        int sa = src >>> 24;
        if (sa == 0) {
            return dst;
        }
        if (sa == 255) {
            return src;
        }
        int da = dst >>> 24;
        if (da == 0) {
            return src;
        }
        int sr = (src >>> 16) & 0xFF;
        int sg = (src >>> 8) & 0xFF;
        int sb = src & 0xFF;
        int dr = (dst >>> 16) & 0xFF;
        int dg = (dst >>> 8) & 0xFF;
        int db = dst & 0xFF;
        int invSa = 255 - sa;
        if (da == 255) {
            int r = (sr * sa + dr * invSa + 127) / 255;
            int g = (sg * sa + dg * invSa + 127) / 255;
            int b = (sb * sa + db * invSa + 127) / 255;
            return 0xFF00_0000 | (r << 16) | (g << 8) | b;
        }
        int daInv = da * invSa;
        int outA255 = sa * 255 + daInv;
        if (outA255 <= 0) {
            return 0;
        }
        int half = outA255 >> 1;
        int r = (sr * sa * 255 + dr * daInv + half) / outA255;
        int g = (sg * sa * 255 + dg * daInv + half) / outA255;
        int b = (sb * sa * 255 + db * daInv + half) / outA255;
        int outA = (outA255 + 127) / 255;
        return outA == 0 ? 0 : ((outA << 24) | (r << 16) | (g << 8) | b);
    }

    private static void warnOnce(String code, String target, String detail) {
        String key = code + "|" + target;
        synchronized (CACHE_LOCK) {
            if (WARNED_KEYS.put(key, Boolean.TRUE) != null) {
                return;
            }
        }
        System.err.println("[marrow] " + code + " (" + target + "): " + detail);
    }
}
