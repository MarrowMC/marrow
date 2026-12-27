package com.marrow.mc264;

import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.lang.ref.WeakReference;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.item.properties.conditional.ConditionalItemModelProperty;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TypedEntityData;

/**
 * Client-only declarative {@code marrow:component_nbt} {@link ConditionalItemModelProperty} for
 * {@code minecraft:condition} item definitions in {@code assets/<ns>/items/<name>.json}.
 *
 * <p>Tests whether a finite {@link NumericTag} exists at a dot-separated {@link CompoundTag} key
 * {@code path} inside a {@link CustomData} or {@link TypedEntityData} item data component (such as
 * {@code minecraft:bucket_entity_data}, {@code minecraft:entity_data},
 * {@code minecraft:block_entity_data}, or {@code minecraft:custom_data}), and whether its value
 * falls within the optional inclusive {@code [min, max]} bounds.
 *
 * <p>Reads are strictly non-mutating: {@link TypedEntityData} is inspected zero-copy via its
 * read-only backing tag, and {@link CustomData} (which exposes no zero-copy getter in Minecraft
 * 26.4.1 and is immutable) is cached in a bounded, weak-referenced direct-mapped slot table so
 * {@link CustomData#copyTag()} runs only on cache misses. Zero reflection, zero OpenGL, and zero
 * {@link ItemStack} or NBT mutation.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}. Avoids eager Minecraft
 * class initialization in {@code <clinit>} so pure helpers and {@link #reset()} work on the
 * compile-only classpath.
 */
public final class Mc264ComponentNbtProperty {
    /** Maximum allowed character length of {@code path}. */
    public static final int MAX_PATH_LENGTH = 256;

    /** Maximum allowed number of dot-separated segments in {@code path}. */
    public static final int MAX_PATH_DEPTH = 8;

    /** Maximum deduplicated warning keys remembered between reloads/resets. */
    public static final int MAX_WARNED_KEYS = 128;

    /** Direct-mapped weak-reference cache slots for immutable {@link CustomData} lookups. */
    static final int CUSTOM_CACHE_SLOTS = 256;
    private static final int CUSTOM_CACHE_MASK = CUSTOM_CACHE_SLOTS - 1;

    private record CachedCustomSlot(WeakReference<CustomData> ref, String path, double value) {}

    private static final Object WARN_LOCK = new Object();
    private static final AtomicLong CACHE_EPOCH = new AtomicLong(1L);
    private static final AtomicReferenceArray<CachedCustomSlot> CUSTOM_CACHE =
        new AtomicReferenceArray<>(CUSTOM_CACHE_SLOTS);
    private static final Map<String, Boolean> WARNED_KEYS =
        new LinkedHashMap<>(32, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<String, Boolean> eldest) {
                return size() > MAX_WARNED_KEYS;
            }
        };

    /** Codec for a finite {@code double} bound (rejects {@code NaN} and infinities). */
    public static final Codec<Double> FINITE_DOUBLE_CODEC = Codec.DOUBLE.validate(value -> {
        if (value == null || !Double.isFinite(value.doubleValue())) {
            return DataResult.error(() -> "bound must be a finite number, got " + value);
        }
        return DataResult.success(value);
    });

    /** Codec for a validated dot-separated {@link CompoundTag} key path. */
    public static final Codec<String> PATH_CODEC = Codec.STRING.validate(
        raw -> parsePath(raw).map(ignored -> raw)
    );

    private Mc264ComponentNbtProperty() {}

    /**
     * Tail hook on {@code ConditionalItemModelProperties.bootstrap}: registers
     * {@code marrow:component_nbt}.
     */
    public static void onConditionalItemModelPropertiesBootstrap(
        WritableRegistry<MapCodec<? extends ConditionalItemModelProperty>> registry
    ) {
        if (registry == null) {
            return;
        }
        Registry.register(
            registry,
            Identifier.fromNamespaceAndPath("marrow", "component_nbt"),
            Property.MAP_CODEC
        );
    }

    /** Clears cached {@link CustomData} lookups, resolved component types, and warning keys on reload. */
    public static void onModelsReloaded() {
        clearCaches();
    }

    /** Clears cached {@link CustomData} lookups, resolved component types, and warning keys on reset. */
    public static void reset() {
        clearCaches();
    }

    private static void clearCaches() {
        for (int i = 0; i < CUSTOM_CACHE_SLOTS; i++) {
            CUSTOM_CACHE.set(i, null);
        }
        synchronized (WARN_LOCK) {
            WARNED_KEYS.clear();
        }
        CACHE_EPOCH.incrementAndGet();
    }

    static long cacheEpoch() {
        return CACHE_EPOCH.get();
    }

    static int warnedKeyCount() {
        synchronized (WARN_LOCK) {
            return WARNED_KEYS.size();
        }
    }

    static int customCacheOccupiedCount() {
        int n = 0;
        for (int i = 0; i < CUSTOM_CACHE_SLOTS; i++) {
            CachedCustomSlot slot = CUSTOM_CACHE.get(i);
            if (slot != null && slot.ref().get() != null) {
                n++;
            }
        }
        return n;
    }

    /**
     * Validates and splits a dot-separated {@link CompoundTag} key path into segments.
     * Rejects null/empty strings, lengths over {@value #MAX_PATH_LENGTH}, control characters,
     * empty segments (leading, trailing, or consecutive dots), and depths over
     * {@value #MAX_PATH_DEPTH}.
     */
    static DataResult<String[]> parsePath(String raw) {
        if (raw == null || raw.isEmpty()) {
            return DataResult.error(() -> "path must not be empty");
        }
        int len = raw.length();
        if (len > MAX_PATH_LENGTH) {
            return DataResult.error(() -> "path exceeds max length " + MAX_PATH_LENGTH + " (got " + len + ")");
        }
        int dots = 0;
        for (int i = 0; i < len; i++) {
            char c = raw.charAt(i);
            if (c < 0x20 || c == 0x7F) {
                return DataResult.error(() -> "path must not contain control characters");
            }
            if (c == '.') {
                dots++;
            }
        }
        int count = dots + 1;
        if (count > MAX_PATH_DEPTH) {
            return DataResult.error(() -> "path exceeds max depth " + MAX_PATH_DEPTH + " (got " + count + ")");
        }
        String[] segments = new String[count];
        int start = 0;
        int idx = 0;
        for (int i = 0; i < len; i++) {
            if (raw.charAt(i) == '.') {
                if (i == start) {
                    return DataResult.error(() -> "path must not contain empty segments: '" + raw + "'");
                }
                segments[idx++] = raw.substring(start, i);
                start = i + 1;
            }
        }
        if (start >= len) {
            return DataResult.error(() -> "path must not contain empty segments: '" + raw + "'");
        }
        segments[idx] = raw.substring(start, len);
        return DataResult.success(segments);
    }

    /** Validates optional inclusive {@code [min, max]} bounds (both finite and {@code min <= max}). */
    static DataResult<Boolean> validateBounds(Optional<Double> min, Optional<Double> max) {
        if (min != null && min.isPresent()) {
            double lo = min.get().doubleValue();
            if (!Double.isFinite(lo)) {
                return DataResult.error(() -> "min must be finite, got " + lo);
            }
        }
        if (max != null && max.isPresent()) {
            double hi = max.get().doubleValue();
            if (!Double.isFinite(hi)) {
                return DataResult.error(() -> "max must be finite, got " + hi);
            }
        }
        if (min != null && max != null && min.isPresent() && max.isPresent()) {
            double lo = min.get().doubleValue();
            double hi = max.get().doubleValue();
            if (lo > hi) {
                return DataResult.error(() -> "min (" + lo + ") must not be greater than max (" + hi + ")");
            }
        }
        return DataResult.success(Boolean.TRUE);
    }

    /** Returns {@code true} iff {@code value} is finite and inside the optional inclusive bounds. */
    static boolean matchesBounds(double value, boolean hasMin, double min, boolean hasMax, double max) {
        if (!Double.isFinite(value)) {
            return false;
        }
        if (hasMin && value < min) {
            return false;
        }
        if (hasMax && value > max) {
            return false;
        }
        return true;
    }

    /**
     * Walks {@code segments} strictly read-only from {@code root} and returns the leaf
     * {@link NumericTag}'s finite {@code double} value, or {@link Double#NaN} when missing,
     * blocked by a non-compound intermediate, non-numeric, or non-finite.
     */
    static double readFiniteDouble(CompoundTag root, String[] segments) {
        if (root == null || segments == null || segments.length == 0) {
            return Double.NaN;
        }
        CompoundTag cur = root;
        int last = segments.length - 1;
        for (int i = 0; i < last; i++) {
            Tag next = cur.get(segments[i]);
            if (!(next instanceof CompoundTag sub)) {
                return Double.NaN;
            }
            cur = sub;
        }
        Tag leaf = cur.get(segments[last]);
        if (!(leaf instanceof NumericTag num)) {
            return Double.NaN;
        }
        double val = num.doubleValue();
        return Double.isFinite(val) ? val : Double.NaN;
    }

    private static double lookupCustomData(CustomData cd, String path, int pathHash, String[] segments) {
        if (cd.isEmpty()) {
            return Double.NaN;
        }
        int slotIdx = (System.identityHashCode(cd) ^ pathHash) & CUSTOM_CACHE_MASK;
        CachedCustomSlot hit = CUSTOM_CACHE.get(slotIdx);
        if (hit != null && hit.ref().get() == cd && hit.path().equals(path)) {
            return hit.value();
        }
        // CustomData has no zero-copy getter in 26.4.1; copyTag() runs once per cache miss.
        double val = readFiniteDouble(cd.copyTag(), segments);
        CUSTOM_CACHE.set(slotIdx, new CachedCustomSlot(new WeakReference<>(cd), path, val));
        return val;
    }

    @SuppressWarnings("deprecation") // Mojang marks getUnsafe() deprecated to forbid mutation; caller is read-only.
    private static CompoundTag readOnlyTag(TypedEntityData<?> ted) {
        return ted.getUnsafe();
    }

    private static void warnOnce(String code, String target, String detail) {
        String key = code + "|" + target;
        synchronized (WARN_LOCK) {
            if (WARNED_KEYS.put(key, Boolean.TRUE) != null) {
                return;
            }
        }
        System.err.println("[marrow] " + code + " (" + target + "): " + detail);
    }

    /** Decoded {@code marrow:component_nbt} {@link ConditionalItemModelProperty}. */
    public static final class Property implements ConditionalItemModelProperty {
        private record Raw(
            Identifier component,
            String path,
            Optional<Double> min,
            Optional<Double> max
        ) {}

        private static final MapCodec<Raw> RAW_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
            Identifier.CODEC.fieldOf("component").forGetter(Raw::component),
            PATH_CODEC.fieldOf("path").forGetter(Raw::path),
            FINITE_DOUBLE_CODEC.optionalFieldOf("min").forGetter(Raw::min),
            FINITE_DOUBLE_CODEC.optionalFieldOf("max").forGetter(Raw::max)
        ).apply(inst, Raw::new));

        /** MapCodec registered under {@code marrow:component_nbt}. */
        public static final MapCodec<Property> MAP_CODEC = RAW_CODEC.flatXmap(
            Property::fromRaw,
            prop -> DataResult.success(prop.toRaw())
        );

        private final Identifier component;
        private final String path;
        private final int pathHash;
        private final String[] segments;
        private final Optional<Double> min;
        private final Optional<Double> max;
        private final boolean hasMin;
        private final double minVal;
        private final boolean hasMax;
        private final double maxVal;

        private volatile long resolvedEpoch;
        private volatile DataComponentType<?> resolvedType;

        /** Creates a validated {@code marrow:component_nbt} property. */
        public Property(Identifier component, String path, Optional<Double> min, Optional<Double> max) {
            this(component, path, requireValidPath(path), min, max);
        }

        private Property(
            Identifier component,
            String path,
            String[] segments,
            Optional<Double> min,
            Optional<Double> max
        ) {
            if (component == null) {
                throw new IllegalArgumentException("component must not be null");
            }
            Optional<Double> safeMin = min == null ? Optional.empty() : min;
            Optional<Double> safeMax = max == null ? Optional.empty() : max;
            DataResult<Boolean> bounds = validateBounds(safeMin, safeMax);
            if (bounds.isError()) {
                throw new IllegalArgumentException(bounds.error().map(DataResult.Error::message).orElse("invalid bounds"));
            }
            this.component = component;
            this.path = path;
            this.pathHash = path.hashCode();
            this.segments = segments;
            this.min = safeMin;
            this.max = safeMax;
            this.hasMin = safeMin.isPresent();
            this.minVal = this.hasMin ? safeMin.get().doubleValue() : 0.0;
            this.hasMax = safeMax.isPresent();
            this.maxVal = this.hasMax ? safeMax.get().doubleValue() : 0.0;
        }

        private static String[] requireValidPath(String path) {
            DataResult<String[]> parsed = parsePath(path);
            if (parsed.isError()) {
                throw new IllegalArgumentException(parsed.error().map(DataResult.Error::message).orElse("invalid path"));
            }
            return parsed.getOrThrow();
        }

        private static DataResult<Property> fromRaw(Raw raw) {
            if (raw == null || raw.component() == null) {
                return DataResult.error(() -> "component must not be null");
            }
            DataResult<String[]> parsed = parsePath(raw.path());
            if (parsed.isError()) {
                return DataResult.error(() -> parsed.error().map(DataResult.Error::message).orElse("invalid path"));
            }
            DataResult<Boolean> bounds = validateBounds(raw.min(), raw.max());
            if (bounds.isError()) {
                return DataResult.error(() -> bounds.error().map(DataResult.Error::message).orElse("invalid bounds"));
            }
            return DataResult.success(new Property(
                raw.component(), raw.path(), parsed.getOrThrow(), raw.min(), raw.max()
            ));
        }

        private Raw toRaw() {
            return new Raw(this.component, this.path, this.min, this.max);
        }

        /** Returns the configured data component identifier. */
        public Identifier component() {
            return this.component;
        }

        /** Returns the configured dot-separated NBT key path. */
        public String path() {
            return this.path;
        }

        /** Returns the optional inclusive minimum bound. */
        public Optional<Double> min() {
            return this.min;
        }

        /** Returns the optional inclusive maximum bound. */
        public Optional<Double> max() {
            return this.max;
        }

        int segmentCount() {
            return this.segments.length;
        }

        private DataComponentType<?> resolveComponentType() {
            long epoch = CACHE_EPOCH.get();
            if (this.resolvedEpoch == epoch) {
                return this.resolvedType;
            }
            DataComponentType<?> type = BuiltInRegistries.DATA_COMPONENT_TYPE.getValue(this.component);
            this.resolvedType = type;
            this.resolvedEpoch = epoch;
            if (type == null) {
                warnOnce(
                    "COMPONENT_NBT_UNKNOWN_COMPONENT",
                    this.component.toString(),
                    "unknown data component type; evaluating marrow:component_nbt as false"
                );
            }
            return type;
        }

        /** Evaluates this property against a raw component value (package-private for tests). */
        boolean testComponentValue(Object value) {
            if (value == null) {
                return false;
            }
            double num;
            if (value instanceof CustomData cd) {
                num = lookupCustomData(cd, this.path, this.pathHash, this.segments);
            } else if (value instanceof TypedEntityData<?> ted) {
                if (!ted.contains(this.segments[0])) {
                    return false;
                }
                num = readFiniteDouble(readOnlyTag(ted), this.segments);
            } else {
                warnOnce(
                    "COMPONENT_NBT_UNSUPPORTED_COMPONENT",
                    this.component.toString(),
                    "expected CustomData or TypedEntityData, got " + value.getClass().getSimpleName()
                        + "; evaluating marrow:component_nbt as false"
                );
                return false;
            }
            return matchesBounds(num, this.hasMin, this.minVal, this.hasMax, this.maxVal);
        }

        @Override
        public boolean get(
            ItemStack stack,
            ClientLevel level,
            LivingEntity entity,
            int seed,
            ItemDisplayContext displayContext
        ) {
            if (stack == null || stack.isEmpty()) {
                return false;
            }
            DataComponentType<?> type = resolveComponentType();
            if (type == null) {
                return false;
            }
            return testComponentValue(stack.get(type));
        }

        @Override
        public MapCodec<Property> type() {
            return MAP_CODEC;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) {
                return true;
            }
            if (!(obj instanceof Property other)) {
                return false;
            }
            return this.component.equals(other.component)
                && this.path.equals(other.path)
                && this.min.equals(other.min)
                && this.max.equals(other.max);
        }

        @Override
        public int hashCode() {
            return Objects.hash(this.component, this.path, this.min, this.max);
        }

        @Override
        public String toString() {
            return "Mc264ComponentNbtProperty.Property[component=" + this.component
                + ", path=" + this.path + ", min=" + this.min + ", max=" + this.max + "]";
        }
    }
}
