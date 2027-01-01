package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Xxh64;
import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.MapLike;
import com.mojang.serialization.RecordBuilder;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import net.minecraft.core.HolderSet;
import net.minecraft.core.NonNullList;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingBookCategory;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.CustomRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.ShapedRecipePattern;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.level.Level;

/**
 * Reusable server-safe {@link CustomRecipe} backing {@code {"type":"marrow:custom_crafting","id":"<ns>:<path>"}}.
 *
 * <p>Optionally accepts {@code pattern}, {@code key}, and {@code result} (plus optional {@code category},
 * {@code group}, {@code show_notification}, {@code display_key}, and {@code require_non_empty_tags}) to expose
 * a {@link ShapedCraftingRecipeDisplay} and {@link PlacementInfo} to the vanilla recipe book while still
 * evaluating {@code matches}, {@code assemble}, and {@code getRemainingItems} via
 * {@link HostCoreRuntime#invokeCraftEval} ({@code .CraftEval}, {@code CRF1} v1) on the server thread.
 *
 * <p>{@code display_key} maps single-character symbols from {@code key} to a single
 * {@link ItemStackTemplate} or a bounded list ({@code 1..64}) of {@link ItemStackTemplate}s so
 * component-bearing ingredients (tinted variants, tiered parts, dyed items) render accurately in the
 * recipe book and ghost slots while {@code key} stays a vanilla {@link ShapedRecipePattern} for
 * {@link PlacementInfo}. When {@code require_non_empty_tags} is {@code true}, a recipe referencing an
 * empty or missing {@code #ns:path} item tag decodes cleanly as an inactive special recipe (no recipe-book
 * entry and no parse error) until a pack populates that tag.
 *
 * <p>Uses a bounded per-thread, same-tick LRU cache ({@link #MAX_EVAL_CACHE_ENTRIES}) cleared on tick
 * advance, data reload, pack swap, component-bridge reset, or {@link #invalidateEvalCache()} so
 * {@code RecipeManager.getRecipeFor} scans and shift-click crafting loops do not thrash a single slot.
 * Note: {@code shapedDisplay} is intentionally not used to pre-filter {@code matches} because mods may
 * supply a sample display ingredient while accepting a broader set of items in {@code on_craft_eval}.
 * Fails closed to {@code false} / {@link ItemStack#EMPTY} /
 * {@link CraftingRecipe#defaultCraftingReminder} on unmatched, invalid, client-side, or re-entrant calls.
 */
public final class MarrowCustomRecipe extends CustomRecipe {
    public static final Identifier SERIALIZER_ID = Identifier.fromNamespaceAndPath("marrow", "custom_crafting");

    /** Maximum {@link ItemStackTemplate} alternatives allowed per {@code display_key} symbol. */
    public static final int MAX_DISPLAY_KEY_ALTERNATIVES = 64;

    /** Optional shaped recipe-book display metadata attached to a {@code marrow:custom_crafting} recipe. */
    public record ShapedDisplay(
        CraftingBookCategory category,
        String group,
        boolean showNotification,
        ShapedRecipePattern pattern,
        ItemStackTemplate result,
        Map<Character, List<ItemStackTemplate>> displayKey,
        List<List<ItemStackTemplate>> slotDisplays,
        boolean requireNonEmptyTags
    ) {
        public ShapedDisplay {
            displayKey = displayKey == null || displayKey.isEmpty()
                ? Map.of()
                : java.util.Collections.unmodifiableMap(new LinkedHashMap<>(displayKey));
            slotDisplays = slotDisplays == null || slotDisplays.isEmpty()
                ? List.of()
                : List.copyOf(slotDisplays);
        }

        /** Source-compatible 5-argument constructor with no {@code display_key} overrides. */
        public ShapedDisplay(
            CraftingBookCategory category,
            String group,
            boolean showNotification,
            ShapedRecipePattern pattern,
            ItemStackTemplate result
        ) {
            this(category, group, showNotification, pattern, result, Map.of(), List.of(), false);
        }
    }

    private record DecodedPattern(
        ShapedRecipePattern pattern,
        ShapedRecipePattern.Data data,
        boolean skippedEmptyTag
    ) {
        static final DecodedPattern SKIPPED = new DecodedPattern(null, null, true);
    }

    private record RawSpec(
        Identifier id,
        CraftingBookCategory category,
        String group,
        boolean showNotification,
        boolean requireNonEmptyTags,
        Optional<DecodedPattern> pattern,
        Optional<ItemStackTemplate> result,
        Map<Character, List<ItemStackTemplate>> displayKey
    ) {}

    private static final Codec<Character> SYMBOL_CODEC = Codec.STRING.comapFlatMap(
        s -> {
            if (s.length() != 1) {
                return DataResult.error(() -> "Invalid display_key symbol: '" + s + "' must be a single character");
            }
            char c = s.charAt(0);
            if (c == ShapedRecipePattern.EMPTY_SLOT) {
                return DataResult.error(() -> "Invalid display_key symbol: ' ' is reserved for empty slots");
            }
            return DataResult.success(c);
        },
        String::valueOf
    );

    private static final Codec<List<ItemStackTemplate>> DISPLAY_ENTRY_CODEC = Codec.either(
        ItemStackTemplate.CODEC,
        ItemStackTemplate.CODEC.listOf(1, MAX_DISPLAY_KEY_ALTERNATIVES)
    ).xmap(
        either -> either.map(List::of, List::copyOf),
        list -> list.size() == 1 ? Either.left(list.getFirst()) : Either.right(list)
    );

    private static final Codec<Map<Character, List<ItemStackTemplate>>> DISPLAY_KEY_CODEC =
        Codec.unboundedMap(SYMBOL_CODEC, DISPLAY_ENTRY_CODEC);

    private static final MapCodec<Optional<DecodedPattern>> OPTIONAL_PATTERN_CODEC = new MapCodec<>() {
        @Override
        public <T> Stream<T> keys(DynamicOps<T> ops) {
            return ShapedRecipePattern.MAP_CODEC.keys(ops);
        }

        @Override
        public <T> DataResult<Optional<DecodedPattern>> decode(DynamicOps<T> ops, MapLike<T> input) {
            T patElem = input.get("pattern");
            T keyElem = input.get("key");
            if (patElem == null && keyElem == null) {
                return DataResult.success(Optional.empty());
            }
            boolean reqNonEmpty = false;
            T reqElem = input.get("require_non_empty_tags");
            if (reqElem != null) {
                reqNonEmpty = ops.getBooleanValue(reqElem).result().orElse(false);
            }
            if (reqNonEmpty && patElem != null && keyElem != null && hasMissingTag(ops, keyElem)) {
                return DataResult.success(Optional.of(DecodedPattern.SKIPPED));
            }
            DataResult<ShapedRecipePattern.Data> dataRes = ShapedRecipePattern.Data.MAP_CODEC.decode(ops, input);
            DataResult<ShapedRecipePattern> patRes = ShapedRecipePattern.MAP_CODEC.decode(ops, input);
            return patRes.map(pat -> Optional.of(new DecodedPattern(pat, dataRes.result().orElse(null), false)));
        }

        @Override
        public <T> RecordBuilder<T> encode(
            Optional<DecodedPattern> input, DynamicOps<T> ops, RecordBuilder<T> prefix
        ) {
            if (input.isEmpty() || input.get().pattern() == null) {
                return prefix;
            }
            return ShapedRecipePattern.MAP_CODEC.encode(input.get().pattern(), ops, prefix);
        }
    };

    private static <T> boolean hasMissingTag(DynamicOps<T> ops, T keyElem) {
        Optional<MapLike<T>> mapOpt = ops.getMap(keyElem).result();
        if (mapOpt.isEmpty()) {
            return false;
        }
        boolean missing = false;
        var entries = mapOpt.get().entries().toList();
        for (var pair : entries) {
            T val = pair.getSecond();
            Optional<String> strOpt = ops.getStringValue(val).result();
            if (strOpt.isEmpty()) {
                continue;
            }
            String raw = strOpt.get();
            if (!raw.startsWith("#")) {
                continue;
            }
            // Keep malformed tag identifiers failing loudly instead of silently skipping,
            // regardless of key order relative to any missing tag.
            if (Identifier.tryParse(raw.substring(1)) == null) {
                return false;
            }
            DataResult<HolderSet<Item>> hsRes = Ingredient.NON_AIR_HOLDER_SET_CODEC.parse(ops, val);
            if (hsRes.isError()) {
                missing = true;
                continue;
            }
            HolderSet<Item> hs = hsRes.result().orElse(null);
            // Keep ShapedDisplay for any resolved HolderSet.Named, even if isBound() && size() == 0:
            // during ReloadableServerRegistries.reload, PendingTags.apply() has not run yet, so a
            // Named tag is either unbound or (when reused from frozenTags) still holds stale
            // pre-apply contents. isDisabledByEmptyTag() checks bound Named tags dynamically.
            if (hs == null || (!(hs instanceof HolderSet.Named<?>) && hs.size() == 0)) {
                missing = true;
            }
        }
        return missing;
    }

    /** Shrinks leading/trailing blank rows and columns to match {@code ShapedRecipePattern.shrink}. */
    static String[] shrinkPattern(List<String> rows) {
        int firstCol = Integer.MAX_VALUE;
        int lastCol = 0;
        int leadingBlank = 0;
        int trailingBlank = 0;
        for (int r = 0; r < rows.size(); r++) {
            String line = rows.get(r);
            int first = firstNonSpace(line);
            firstCol = Math.min(firstCol, first);
            int last = lastNonSpace(line);
            lastCol = Math.max(lastCol, last);
            if (last < 0) {
                if (leadingBlank == r) {
                    leadingBlank++;
                }
                trailingBlank++;
            } else {
                trailingBlank = 0;
            }
        }
        if (rows.size() == trailingBlank) {
            return new String[0];
        }
        int outH = rows.size() - trailingBlank - leadingBlank;
        String[] out = new String[outH];
        for (int r = 0; r < outH; r++) {
            out[r] = rows.get(r + leadingBlank).substring(firstCol, lastCol + 1);
        }
        return out;
    }

    private static int firstNonSpace(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == ShapedRecipePattern.EMPTY_SLOT) {
            i++;
        }
        return i;
    }

    private static int lastNonSpace(String s) {
        int i = s.length() - 1;
        while (i >= 0 && s.charAt(i) == ShapedRecipePattern.EMPTY_SLOT) {
            i--;
        }
        return i;
    }

    private static DataResult<List<List<ItemStackTemplate>>> buildSlotDisplays(
        ShapedRecipePattern pat,
        ShapedRecipePattern.Data data,
        Map<Character, List<ItemStackTemplate>> displayKey
    ) {
        if (displayKey == null || displayKey.isEmpty()) {
            return DataResult.success(List.of());
        }
        if (data == null) {
            return DataResult.error(() -> "marrow:custom_crafting display_key requires pattern data");
        }
        for (Character sym : displayKey.keySet()) {
            if (!data.key().containsKey(sym)) {
                return DataResult.error(
                    () -> "marrow:custom_crafting display_key symbol '" + sym + "' is not defined in 'key'"
                );
            }
        }
        String[] shrunk = shrinkPattern(data.pattern());
        int w = pat.width();
        int h = pat.height();
        if (shrunk.length != h || (h > 0 && shrunk[0].length() != w)) {
            return DataResult.error(() -> "marrow:custom_crafting display_key pattern dimensions mismatch");
        }
        ArrayList<List<ItemStackTemplate>> slots = new ArrayList<>(w * h);
        for (int r = 0; r < h; r++) {
            String row = shrunk[r];
            for (int c = 0; c < w; c++) {
                char ch = row.charAt(c);
                List<ItemStackTemplate> override = ch == ShapedRecipePattern.EMPTY_SLOT ? null : displayKey.get(ch);
                slots.add(override != null ? List.copyOf(override) : List.of());
            }
        }
        return DataResult.success(List.copyOf(slots));
    }

    private static final MapCodec<RawSpec> RAW_MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
        Identifier.CODEC.fieldOf("id").forGetter(RawSpec::id),
        CraftingBookCategory.CODEC.optionalFieldOf("category", CraftingBookCategory.MISC).forGetter(RawSpec::category),
        Codec.STRING.optionalFieldOf("group", "").forGetter(RawSpec::group),
        Codec.BOOL.optionalFieldOf("show_notification", true).forGetter(RawSpec::showNotification),
        Codec.BOOL.optionalFieldOf("require_non_empty_tags", false).forGetter(RawSpec::requireNonEmptyTags),
        OPTIONAL_PATTERN_CODEC.forGetter(RawSpec::pattern),
        ItemStackTemplate.CODEC.optionalFieldOf("result").forGetter(RawSpec::result),
        DISPLAY_KEY_CODEC.optionalFieldOf("display_key", Map.of()).forGetter(RawSpec::displayKey)
    ).apply(inst, RawSpec::new));

    public static final MapCodec<MarrowCustomRecipe> MAP_CODEC = RAW_MAP_CODEC.flatXmap(
        raw -> {
            if (raw.pattern().isPresent() != raw.result().isPresent()) {
                return DataResult.error(
                    () -> "marrow:custom_crafting shaped display requires pattern, key, and result together"
                );
            }
            if (raw.pattern().isEmpty()) {
                if (!raw.displayKey().isEmpty()) {
                    return DataResult.error(
                        () -> "marrow:custom_crafting display_key requires pattern, key, and result"
                    );
                }
                return DataResult.success(new MarrowCustomRecipe(raw.id(), null, false));
            }
            DecodedPattern dp = raw.pattern().get();
            if (dp.skippedEmptyTag()) {
                return DataResult.success(new MarrowCustomRecipe(raw.id(), null, true));
            }
            return buildSlotDisplays(dp.pattern(), dp.data(), raw.displayKey()).map(slotDisplays ->
                new MarrowCustomRecipe(
                    raw.id(),
                    new ShapedDisplay(
                        raw.category(),
                        raw.group(),
                        raw.showNotification(),
                        dp.pattern(),
                        raw.result().get(),
                        raw.displayKey(),
                        slotDisplays,
                        raw.requireNonEmptyTags()
                    ),
                    false
                )
            );
        },
        rec -> {
            ShapedDisplay d = rec.shapedDisplay;
            if (d == null) {
                return DataResult.success(new RawSpec(
                    rec.recipeId, CraftingBookCategory.MISC, "", true, rec.disabled,
                    Optional.empty(), Optional.empty(), Map.of()
                ));
            }
            return DataResult.success(new RawSpec(
                rec.recipeId, d.category(), d.group(), d.showNotification(), d.requireNonEmptyTags(),
                Optional.of(new DecodedPattern(d.pattern(), null, false)),
                Optional.of(d.result()),
                d.displayKey()
            ));
        }
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, MarrowCustomRecipe> STREAM_CODEC =
        StreamCodec.of(
            (buf, rec) -> {
                Identifier.STREAM_CODEC.encode(buf, rec.recipeId);
                // Collapse bound-empty require_non_empty_tags recipes to disabled/no-display so
                // Ingredient.OPTIONAL_CONTENTS_STREAM_CODEC cannot turn a size-0 tag into an empty
                // slot and silently re-enable the recipe on decode.
                boolean disabledNow = rec.isDisabledByEmptyTag();
                buf.writeBoolean(disabledNow);
                ShapedDisplay d = disabledNow ? null : rec.shapedDisplay;
                buf.writeBoolean(d != null);
                if (d != null) {
                    CraftingBookCategory.STREAM_CODEC.encode(buf, d.category());
                    ByteBufCodecs.STRING_UTF8.encode(buf, d.group());
                    buf.writeBoolean(d.showNotification());
                    buf.writeBoolean(d.requireNonEmptyTags());
                    ShapedRecipePattern.STREAM_CODEC.encode(buf, d.pattern());
                    ItemStackTemplate.STREAM_CODEC.encode(buf, d.result());
                    List<List<ItemStackTemplate>> slots = d.slotDisplays();
                    buf.writeVarInt(slots.size());
                    for (List<ItemStackTemplate> alts : slots) {
                        buf.writeVarInt(alts.size());
                        for (ItemStackTemplate tpl : alts) {
                            ItemStackTemplate.STREAM_CODEC.encode(buf, tpl);
                        }
                    }
                }
            },
            buf -> {
                Identifier id = Identifier.STREAM_CODEC.decode(buf);
                boolean disabled = buf.readBoolean();
                if (!buf.readBoolean()) {
                    return new MarrowCustomRecipe(id, null, disabled);
                }
                CraftingBookCategory cat = CraftingBookCategory.STREAM_CODEC.decode(buf);
                String grp = ByteBufCodecs.STRING_UTF8.decode(buf);
                boolean notif = buf.readBoolean();
                boolean reqNonEmpty = buf.readBoolean();
                ShapedRecipePattern pat = ShapedRecipePattern.STREAM_CODEC.decode(buf);
                ItemStackTemplate res = ItemStackTemplate.STREAM_CODEC.decode(buf);
                int slotCount = buf.readVarInt();
                int expected = pat.width() * pat.height();
                if (slotCount != 0 && slotCount != expected) {
                    throw new IllegalArgumentException(
                        "Invalid MarrowCustomRecipe slotDisplays count " + slotCount + " (expected 0 or " + expected + ")"
                    );
                }
                List<List<ItemStackTemplate>> slots;
                if (slotCount == 0) {
                    slots = List.of();
                } else {
                    ArrayList<List<ItemStackTemplate>> list = new ArrayList<>(slotCount);
                    for (int i = 0; i < slotCount; i++) {
                        int altCount = buf.readVarInt();
                        if (altCount < 0 || altCount > MAX_DISPLAY_KEY_ALTERNATIVES) {
                            throw new IllegalArgumentException("Invalid display_key alternative count: " + altCount);
                        }
                        if (altCount == 0) {
                            list.add(List.of());
                        } else {
                            ArrayList<ItemStackTemplate> alts = new ArrayList<>(altCount);
                            for (int j = 0; j < altCount; j++) {
                                alts.add(ItemStackTemplate.STREAM_CODEC.decode(buf));
                            }
                            list.add(List.copyOf(alts));
                        }
                    }
                    slots = List.copyOf(list);
                }
                return new MarrowCustomRecipe(
                    id, new ShapedDisplay(cat, grp, notif, pat, res, Map.of(), slots, reqNonEmpty), disabled
                );
            }
        );

    public static final RecipeSerializer<MarrowCustomRecipe> SERIALIZER =
        new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

    /** Maximum entries retained per thread in each of the same-tick hit and miss LRU caches. */
    static final int MAX_EVAL_CACHE_ENTRIES = 1024;
    private static final ItemStack[] NO_REMAINDERS = new ItemStack[0];

    record CachedEval(
        ItemStack result,
        boolean hasRemainders,
        ItemStack[] remainders
    ) {
        static CachedEval miss() {
            return new CachedEval(ItemStack.EMPTY, false, NO_REMAINDERS);
        }
    }

    /** Exact-count cache key for positive {@code .CraftEval} matches (preserves {@code count} for stateful handlers). */
    static final class EvalKey {
        private final long recipeHash;
        private final int width;
        private final int height;
        private final HostCallCodec.CraftStack[] inputs;
        private final int hash;

        EvalKey(long recipeHash, int width, int height, HostCallCodec.CraftStack[] inputs) {
            this.recipeHash = recipeHash;
            this.width = width;
            this.height = height;
            this.inputs = inputs;
            int h = Long.hashCode(recipeHash);
            h = 31 * h + width;
            h = 31 * h + height;
            h = 31 * h + Arrays.hashCode(inputs);
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof EvalKey other)) return false;
            return this.recipeHash == other.recipeHash
                && this.width == other.width
                && this.height == other.height
                && Arrays.equals(this.inputs, other.inputs);
        }
    }

    /**
     * Item-and-component key for negative {@code NO_MATCH} verdicts. Paired with the slot counts
     * seen on the miss so shift-click decrements ({@code 64 -> 63 -> ... -> 1}) reuse the miss while
     * increasing a slot's count in the same tick re-evaluates.
     */
    static final class MissKey {
        private final long recipeHash;
        private final int width;
        private final int height;
        private final long[] itemHashes;
        private final int[] metaIds;
        private final int hash;

        MissKey(long recipeHash, int width, int height, HostCallCodec.CraftStack[] inputs) {
            this.recipeHash = recipeHash;
            this.width = width;
            this.height = height;
            int n = inputs.length;
            this.itemHashes = new long[n];
            this.metaIds = new int[n];
            int h = Long.hashCode(recipeHash);
            h = 31 * h + width;
            h = 31 * h + height;
            for (int i = 0; i < n; i++) {
                HostCallCodec.CraftStack cs = inputs[i];
                if (cs != null && !cs.isEmpty()) {
                    this.itemHashes[i] = cs.itemHash();
                    this.metaIds[i] = cs.metaId();
                    h = 31 * h + Long.hashCode(cs.itemHash());
                    h = 31 * h + cs.metaId();
                } else {
                    h = 31 * h;
                }
            }
            this.hash = h;
        }

        @Override
        public int hashCode() {
            return hash;
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof MissKey other)) return false;
            return this.recipeHash == other.recipeHash
                && this.width == other.width
                && this.height == other.height
                && Arrays.equals(this.itemHashes, other.itemHashes)
                && Arrays.equals(this.metaIds, other.metaIds);
        }
    }

    private static final class BoundedLru<K, V> extends LinkedHashMap<K, V> {
        private static final long serialVersionUID = 1L;
        private final int maxEntries;

        BoundedLru(int maxEntries) {
            super(64, 0.75f, true);
            this.maxEntries = maxEntries;
        }

        @Override
        protected boolean removeEldestEntry(Map.Entry<K, V> eldest) {
            return size() > maxEntries;
        }
    }

    /**
     * Per-thread, same-tick bounded LRU cache for {@link MarrowCustomRecipe} evaluations.
     * Holds the epoch and {@link ThreadLocal} directly so callers such as {@link Mc264Adapter}
     * can invalidate without triggering {@code MarrowCustomRecipe} / {@code Recipe.<clinit>}.
     */
    static final class EvalCache {
        private static final AtomicLong EPOCH = new AtomicLong(0L);
        private static final ThreadLocal<EvalCache> LOCAL = ThreadLocal.withInitial(EvalCache::new);

        static EvalCache local() {
            return LOCAL.get();
        }

        static long currentEpoch() {
            return EPOCH.get();
        }

        static void invalidate() {
            EPOCH.incrementAndGet();
            LOCAL.remove();
        }

        private final BoundedLru<EvalKey, CachedEval> hits;
        private final BoundedLru<MissKey, int[]> misses;
        private boolean initialized;
        private int tick;
        private int serverId;
        private long cacheEpoch;
        private long packEpoch;
        private long dataRevision;
        private long componentEpoch;

        EvalCache() {
            this(MAX_EVAL_CACHE_ENTRIES);
        }

        EvalCache(int maxEntries) {
            this.hits = new BoundedLru<>(maxEntries);
            this.misses = new BoundedLru<>(maxEntries);
        }

        void syncEpoch(int tick, int serverId, long cacheEpoch, long packEpoch, long dataRevision, long componentEpoch) {
            if (!this.initialized
                || this.tick != tick
                || this.serverId != serverId
                || this.cacheEpoch != cacheEpoch
                || this.packEpoch != packEpoch
                || this.dataRevision != dataRevision
                || this.componentEpoch != componentEpoch) {
                this.hits.clear();
                this.misses.clear();
                this.initialized = true;
                this.tick = tick;
                this.serverId = serverId;
                this.cacheEpoch = cacheEpoch;
                this.packEpoch = packEpoch;
                this.dataRevision = dataRevision;
                this.componentEpoch = componentEpoch;
            }
        }

        CachedEval getHit(EvalKey key) {
            return hits.get(key);
        }

        void putHit(EvalKey key, CachedEval val) {
            hits.put(key, val);
        }

        boolean isCachedMiss(MissKey key, HostCallCodec.CraftStack[] inputs) {
            int[] seen = misses.get(key);
            if (seen == null || seen.length != inputs.length) {
                return false;
            }
            for (int i = 0; i < inputs.length; i++) {
                HostCallCodec.CraftStack cs = inputs[i];
                int c = (cs != null && !cs.isEmpty()) ? cs.count() : 0;
                if (c > seen[i]) {
                    return false;
                }
            }
            return true;
        }

        void putMiss(MissKey key, HostCallCodec.CraftStack[] inputs) {
            int[] counts = new int[inputs.length];
            for (int i = 0; i < inputs.length; i++) {
                HostCallCodec.CraftStack cs = inputs[i];
                counts[i] = (cs != null && !cs.isEmpty()) ? cs.count() : 0;
            }
            misses.put(key, counts);
        }

        void clear() {
            hits.clear();
            misses.clear();
            initialized = false;
        }

        int hitCount() {
            return hits.size();
        }

        int missCount() {
            return misses.size();
        }
    }

    private static final HolderSet<?>[] NO_TAG_SETS = new HolderSet<?>[0];

    /**
     * Invalidates all per-thread {@link MarrowCustomRecipe} evaluation caches (called on datapack
     * {@code /reload}, registry/pack swap, and server stop/reset) and clears the calling thread's
     * cached {@link ItemStack} references immediately.
     */
    public static void invalidateEvalCache() {
        EvalCache.invalidate();
    }

    private final Identifier recipeId;
    private final long recipeHash;
    private final long namespaceHash;
    private final ShapedDisplay shapedDisplay;
    private final boolean disabled;
    private final HolderSet<?>[] patternTagSets;
    private volatile PlacementInfo cachedPlacement;

    public MarrowCustomRecipe(Identifier recipeId) {
        this(recipeId, null, false);
    }

    public MarrowCustomRecipe(Identifier recipeId, ShapedDisplay shapedDisplay) {
        this(recipeId, shapedDisplay, false);
    }

    /** Returns an inactive, zero-FFM special recipe placeholder for a skipped conditional recipe. */
    static MarrowCustomRecipe disabled(Identifier recipeId) {
        return new MarrowCustomRecipe(recipeId, null, true);
    }

    private MarrowCustomRecipe(Identifier recipeId, ShapedDisplay shapedDisplay, boolean disabled) {
        super();
        this.recipeId = recipeId;
        this.recipeHash = Xxh64.hash(recipeId.toString());
        this.namespaceHash = Xxh64.hash(recipeId.getNamespace());
        this.shapedDisplay = shapedDisplay;
        this.disabled = disabled;
        this.patternTagSets = collectPatternTagSets(shapedDisplay);
    }

    /**
     * Returns the backing {@link HolderSet} of a 26.4.1 {@link Ingredient} without reading tag
     * contents or using reflection. {@link Ingredient#display()} directly wraps the backing set in
     * {@link SlotDisplay.TagSlotDisplay}.
     */
    static HolderSet<Item> ingredientHolderSet(Ingredient ingredient) {
        if (ingredient != null && ingredient.display() instanceof SlotDisplay.TagSlotDisplay tsd) {
            return tsd.tag();
        }
        return null;
    }

    /**
     * Returns {@code true} only when {@code hs} is bound (or not a {@link HolderSet.Named}) and
     * empty. Unbound {@link HolderSet.Named} tags return {@code false} so callers running before
     * {@code PendingTags.apply()} (such as {@code RecipeManager.<init>}) do not throw.
     */
    static boolean isHolderSetBoundAndEmpty(HolderSet<?> hs) {
        if (hs == null) {
            return false;
        }
        if (hs instanceof HolderSet.Named<?> named && !named.isBound()) {
            return false;
        }
        return hs.size() == 0;
    }

    private static HolderSet<?>[] collectPatternTagSets(ShapedDisplay display) {
        if (display == null) {
            return NO_TAG_SETS;
        }
        ArrayList<HolderSet<?>> found = null;
        for (Optional<Ingredient> opt : display.pattern().ingredients()) {
            if (opt.isEmpty()) {
                continue;
            }
            HolderSet<Item> hs = ingredientHolderSet(opt.get());
            if (hs == null || (hs instanceof HolderSet.Direct<?> && hs.size() > 0)) {
                continue;
            }
            if (found == null) {
                found = new ArrayList<>(4);
            }
            boolean dup = false;
            for (int i = 0; i < found.size(); i++) {
                if (found.get(i) == hs) {
                    dup = true;
                    break;
                }
            }
            if (!dup) {
                found.add(hs);
            }
        }
        return found == null ? NO_TAG_SETS : found.toArray(NO_TAG_SETS);
    }

    private boolean hasUnboundTag() {
        for (HolderSet<?> hs : patternTagSets) {
            if (hs instanceof HolderSet.Named<?> named && !named.isBound()) {
                return true;
            }
        }
        return false;
    }

    /**
     * Returns {@code true} when crafting evaluation must fail closed: either the recipe is disabled
     * by a missing/empty required tag, or it requires non-empty tags that are not bound yet.
     */
    boolean isInactiveForCrafting() {
        if (isDisabledByEmptyTag()) {
            return true;
        }
        return shapedDisplay != null && shapedDisplay.requireNonEmptyTags() && hasUnboundTag();
    }

    /** Registers {@code marrow:custom_crafting} into {@link BuiltInRegistries#RECIPE_SERIALIZER} once before freeze. */
    public static void registerSerializer() {
        if (!BuiltInRegistries.RECIPE_SERIALIZER.containsKey(SERIALIZER_ID)) {
            ResourceKey<RecipeSerializer<?>> key = ResourceKey.create(Registries.RECIPE_SERIALIZER, SERIALIZER_ID);
            Registry.register(BuiltInRegistries.RECIPE_SERIALIZER, key, SERIALIZER);
        }
    }

    public Identifier recipeId() {
        return recipeId;
    }

    public long recipeHash() {
        return recipeHash;
    }

    /**
     * Returns {@code true} when this recipe is disabled due to {@code require_non_empty_tags}.
     *
     * <p>Unbound {@link HolderSet.Named} tags are treated as not yet empty so callers running
     * before {@code ReloadableServerResources.updateComponentsAndStaticRegistryTags()} (such as
     * {@code RecipeManager.<init>}) do not throw and keep the recipe eligible for
     * {@code learnableRecipes}. Nothing is cached, so once tags bind this reflects the live bound
     * contents (including during {@code RecipeManager.finalizeRecipeLoading} and
     * {@code ServerRecipeBook.addRecipes}).
     */
    public boolean isDisabledByEmptyTag() {
        if (disabled) {
            return true;
        }
        if (shapedDisplay != null && shapedDisplay.requireNonEmptyTags()) {
            for (HolderSet<?> hs : patternTagSets) {
                if (isHolderSetBoundAndEmpty(hs)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Returns {@code true} when active optional shaped recipe-book display metadata is present. */
    public boolean hasShapedDisplay() {
        return shapedDisplay != null && !isDisabledByEmptyTag();
    }

    /** Returns the optional shaped display pattern width, or {@code 0} when absent. */
    public int displayWidth() {
        return hasShapedDisplay() ? shapedDisplay.pattern().width() : 0;
    }

    /** Returns the optional shaped display pattern height, or {@code 0} when absent. */
    public int displayHeight() {
        return hasShapedDisplay() ? shapedDisplay.pattern().height() : 0;
    }

    @Override
    public boolean isSpecial() {
        return !hasShapedDisplay();
    }

    @Override
    public boolean showNotification() {
        return hasShapedDisplay() && shapedDisplay.showNotification();
    }

    @Override
    public String group() {
        return shapedDisplay != null ? shapedDisplay.group() : "";
    }

    @Override
    public CraftingBookCategory category() {
        return shapedDisplay != null ? shapedDisplay.category() : CraftingBookCategory.MISC;
    }

    @Override
    public PlacementInfo placementInfo() {
        if (!hasShapedDisplay() || hasUnboundTag()) {
            return PlacementInfo.NOT_PLACEABLE;
        }
        PlacementInfo pi = this.cachedPlacement;
        if (pi == null) {
            pi = PlacementInfo.createFromOptionals(shapedDisplay.pattern().ingredients());
            if (!pi.isImpossibleToPlace()) {
                this.cachedPlacement = pi;
            }
        }
        return pi;
    }

    @Override
    public List<RecipeDisplay> display() {
        if (!hasShapedDisplay()) {
            return List.of();
        }
        ShapedRecipePattern pat = shapedDisplay.pattern();
        List<Optional<Ingredient>> ings = pat.ingredients();
        List<List<ItemStackTemplate>> overrides = shapedDisplay.slotDisplays();
        List<SlotDisplay> rendered;
        if (overrides.isEmpty() || overrides.size() != ings.size()) {
            rendered = ings.stream().map(Ingredient::optionalIngredientToDisplay).toList();
        } else {
            ArrayList<SlotDisplay> list = new ArrayList<>(ings.size());
            for (int i = 0; i < ings.size(); i++) {
                List<ItemStackTemplate> alts = overrides.get(i);
                if (alts.isEmpty()) {
                    list.add(Ingredient.optionalIngredientToDisplay(ings.get(i)));
                } else if (alts.size() == 1) {
                    list.add(new SlotDisplay.ItemStackSlotDisplay(alts.getFirst()));
                } else {
                    ArrayList<SlotDisplay> comp = new ArrayList<>(alts.size());
                    for (ItemStackTemplate tpl : alts) {
                        comp.add(new SlotDisplay.ItemStackSlotDisplay(tpl));
                    }
                    list.add(new SlotDisplay.Composite(List.copyOf(comp)));
                }
            }
            rendered = List.copyOf(list);
        }
        return List.of(new ShapedCraftingRecipeDisplay(
            pat.width(),
            pat.height(),
            rendered,
            new SlotDisplay.ItemStackSlotDisplay(shapedDisplay.result()),
            new SlotDisplay.ItemSlotDisplay(Items.CRAFTING_TABLE)
        ));
    }

    @Override
    public RecipeSerializer<? extends CustomRecipe> getSerializer() {
        return SERIALIZER;
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        if (level == null || level.isClientSide() || input == null || input.isEmpty() || isInactiveForCrafting()) {
            return false;
        }
        CachedEval ev = evaluate(input);
        return ev != null && !ev.result().isEmpty();
    }

    @Override
    public ItemStack assemble(CraftingInput input) {
        if (input == null || input.isEmpty() || isInactiveForCrafting()) {
            return ItemStack.EMPTY;
        }
        CachedEval ev = evaluate(input);
        return (ev != null && !ev.result().isEmpty()) ? ev.result().copy() : ItemStack.EMPTY;
    }

    @Override
    public NonNullList<ItemStack> getRemainingItems(CraftingInput input) {
        if (input == null || input.isEmpty()) {
            return NonNullList.create();
        }
        if (isInactiveForCrafting()) {
            return CraftingRecipe.defaultCraftingReminder(input);
        }
        CachedEval ev = evaluate(input);
        if (ev == null || !ev.hasRemainders() || ev.remainders().length != input.size()) {
            return CraftingRecipe.defaultCraftingReminder(input);
        }
        NonNullList<ItemStack> out = NonNullList.withSize(input.size(), ItemStack.EMPTY);
        for (int i = 0; i < input.size(); i++) {
            ItemStack r = ev.remainders()[i];
            if (r != null && !r.isEmpty()) {
                out.set(i, r.copy());
            }
        }
        return out;
    }

    private CachedEval evaluate(CraftingInput input) {
        int w = input.width();
        int h = input.height();
        if (w <= 0 || h <= 0 || w > 3 || h > 3) {
            return null;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return null;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) {
            return null;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_CRAFT_EVAL)
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return null;
        }
        int n = w * h;
        HostCallCodec.CraftStack[] slots = new HostCallCodec.CraftStack[n];
        for (int i = 0; i < n; i++) {
            ItemStack st = input.getItem(i);
            if (st == null || st.isEmpty()) {
                slots[i] = HostCallCodec.CraftStack.EMPTY;
            } else {
                long ih = Mc264PortBeOps.itemHashOf(st.getItem());
                int meta = st.getComponentsPatch().isEmpty()
                    ? ComponentInternBridge.META_ID_EMPTY
                    : ad.internItemStackMeta(st);
                if (ih == 0L || meta == ComponentInternBridge.META_ID_INVALID) {
                    return null;
                }
                slots[i] = new HostCallCodec.CraftStack(ih, st.getCount(), meta);
            }
        }
        EvalCache cache = EvalCache.local();
        cache.syncEpoch(
            srv.getTickCount(),
            System.identityHashCode(srv),
            EvalCache.currentEpoch(),
            rt.packEpoch(),
            rt.lastDataRevision(),
            rt.componentBridgeEpoch()
        );
        EvalKey hitKey = new EvalKey(recipeHash, w, h, slots);
        CachedEval prev = cache.getHit(hitKey);
        if (prev != null) {
            return prev;
        }
        MissKey missKey = new MissKey(recipeHash, w, h, slots);
        if (cache.isCachedMiss(missKey, slots)) {
            return CachedEval.miss();
        }
        HostCallCodec.CraftEvalResult res = rt.invokeCraftEval(
            recipeHash, w, h, slots, HostCallCodec.CRAFT_KIND_CRAFTING, 0, namespaceHash);
        if (!res.matched() || res.result().isEmpty()) {
            cache.putMiss(missKey, slots);
            return CachedEval.miss();
        }
        ItemStack outStack = buildCraftStack(ad, res.result(), "CRAFT_EVAL_OUT_META");
        if (outStack.isEmpty()) {
            return null;
        }
        ItemStack[] rems = NO_REMAINDERS;
        boolean hasRem = res.hasRemainders() && res.remainders().length == n;
        if (hasRem) {
            rems = new ItemStack[n];
            for (int i = 0; i < n; i++) {
                HostCallCodec.CraftStack rs = res.remainders()[i];
                if (rs == null || rs.isEmpty()) {
                    rems[i] = ItemStack.EMPTY;
                } else {
                    ItemStack built = buildCraftStack(ad, rs, "CRAFT_EVAL_REM_META");
                    if (built.isEmpty()) {
                        return null;
                    }
                    rems[i] = built;
                }
            }
        }
        CachedEval hit = new CachedEval(outStack, hasRem, rems);
        cache.putHit(hitKey, hit);
        return hit;
    }

    static ItemStack buildCraftStack(Mc264Adapter ad, HostCallCodec.CraftStack cs, String diag) {
        if (cs == null || cs.isEmpty() || cs.metaId() == ComponentInternBridge.META_ID_INVALID) {
            return ItemStack.EMPTY;
        }
        Item item = ad.resolveItemByHash(cs.itemHash());
        if (item == null) {
            return ItemStack.EMPTY;
        }
        ItemStack st = ad.buildItemStack(item, cs.itemHash(), 1, cs.metaId(), diag);
        if (st == null || st.isEmpty()) {
            return ItemStack.EMPTY;
        }
        int cnt = Math.min(cs.count(), Math.max(1, st.getMaxStackSize()));
        st.setCount(cnt);
        return st;
    }
}
