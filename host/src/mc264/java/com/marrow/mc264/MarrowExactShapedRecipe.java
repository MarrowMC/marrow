package com.marrow.mc264;

import com.marrow.bridge.MarrowCraftingInputAccess;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.chars.CharArraySet;
import it.unimi.dsi.fastutil.chars.CharSet;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.recipebook.PlaceRecipeHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingInput;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.NormalCraftingRecipe;
import net.minecraft.world.item.crafting.PlacementInfo;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeCache;
import net.minecraft.world.item.crafting.RecipeHolder;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeMap;
import net.minecraft.world.item.crafting.RecipeSerializer;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraft.world.item.crafting.ShapedRecipePattern;
import net.minecraft.world.item.crafting.display.RecipeDisplay;
import net.minecraft.world.item.crafting.display.ShapedCraftingRecipeDisplay;
import net.minecraft.world.item.crafting.display.SlotDisplay;
import net.minecraft.world.level.Level;

/**
 * Dedicated-server-safe {@link NormalCraftingRecipe} backing {@code "type": "marrow:crafting_shaped_exact"}.
 *
 * <p>Unlike vanilla {@code minecraft:crafting_shaped}, leading and trailing empty rows and columns
 * in {@code pattern} are preserved, horizontal mirroring does not match, and the crafting grid must
 * be at least as wide and tall as the declared pattern (anchored at top-left {@code (0, 0)}).
 *
 * <p>When no {@code marrow:crafting_shaped_exact} recipe is loaded, both the
 * {@code CraftingInput.ofPositioned} hook and the {@code CrafterBlock.getPotentialResults} hook
 * exit after a single {@code volatile boolean} read.
 */
public final class MarrowExactShapedRecipe extends NormalCraftingRecipe {
    public static final Identifier SERIALIZER_ID =
        Identifier.fromNamespaceAndPath("marrow", "crafting_shaped_exact");

    private static final int GRID_POS_VALID = 0x8000_0000;
    private static final int GRID_POS_MASK = 0x7F;
    private static final int CRAFTER_CACHE_SIZE = 10;

    private static volatile boolean hasAnyExact;

    private record PosCacheEntry(
        int packedPos,
        int width,
        int height,
        ItemStack[] key,
        RecipeHolder<CraftingRecipe> value
    ) {
        boolean matches(int pos, CraftingInput input) {
            if (this.packedPos != pos || this.width != input.width() || this.height != input.height()) {
                return false;
            }
            for (int i = 0; i < key.length; i++) {
                if (!ItemStack.isSameItemSameComponents(key[i], input.getItem(i))) {
                    return false;
                }
            }
            return true;
        }
    }

    private static final Object CRAFTER_CACHE_LOCK = new Object();
    private static final PosCacheEntry[] CRAFTER_CACHE = new PosCacheEntry[CRAFTER_CACHE_SIZE];
    private static WeakReference<RecipeManager> cachedManager = new WeakReference<>(null);

    private record RawExact(
        Recipe.CommonInfo commonInfo,
        CraftingRecipe.CraftingBookInfo bookInfo,
        ShapedRecipePattern.Data data,
        ItemStackTemplate result
    ) {}

    private static final MapCodec<RawExact> RAW_MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
        Recipe.CommonInfo.MAP_CODEC.forGetter(RawExact::commonInfo),
        CraftingRecipe.CraftingBookInfo.MAP_CODEC.forGetter(RawExact::bookInfo),
        ShapedRecipePattern.Data.MAP_CODEC.forGetter(RawExact::data),
        ItemStackTemplate.CODEC.fieldOf("result").forGetter(RawExact::result)
    ).apply(inst, RawExact::new));

    public static final MapCodec<MarrowExactShapedRecipe> MAP_CODEC = RAW_MAP_CODEC.flatXmap(
        raw -> unpackExact(raw.data()).map(
            pat -> new MarrowExactShapedRecipe(raw.commonInfo(), raw.bookInfo(), pat, raw.result(), raw.data())),
        rec -> rec.sourceData != null
            ? DataResult.success(new RawExact(rec.commonInfo, rec.bookInfo, rec.sourceData, rec.result))
            : DataResult.error(() -> "Cannot encode unpacked marrow:crafting_shaped_exact recipe")
    );

    public static final StreamCodec<RegistryFriendlyByteBuf, MarrowExactShapedRecipe> STREAM_CODEC =
        StreamCodec.composite(
            Recipe.CommonInfo.STREAM_CODEC, r -> r.commonInfo,
            CraftingRecipe.CraftingBookInfo.STREAM_CODEC, r -> r.bookInfo,
            ShapedRecipePattern.STREAM_CODEC, r -> r.pattern,
            ItemStackTemplate.STREAM_CODEC, r -> r.result,
            (ci, bi, pat, res) -> new MarrowExactShapedRecipe(ci, bi, pat, res, null)
        );

    public static final RecipeSerializer<MarrowExactShapedRecipe> SERIALIZER =
        new RecipeSerializer<>(MAP_CODEC, STREAM_CODEC);

    private final ShapedRecipePattern pattern;
    private final ItemStackTemplate result;
    private final ShapedRecipePattern.Data sourceData;
    private final int width;
    private final int height;
    private final int minCol;
    private final int minRow;
    private final int trimW;
    private final int trimH;
    private final int ingredientCount;

    public MarrowExactShapedRecipe(
        Recipe.CommonInfo commonInfo,
        CraftingRecipe.CraftingBookInfo bookInfo,
        ShapedRecipePattern pattern,
        ItemStackTemplate result
    ) {
        this(commonInfo, bookInfo, pattern, result, null);
    }

    private MarrowExactShapedRecipe(
        Recipe.CommonInfo commonInfo,
        CraftingRecipe.CraftingBookInfo bookInfo,
        ShapedRecipePattern pattern,
        ItemStackTemplate result,
        ShapedRecipePattern.Data sourceData
    ) {
        super(commonInfo, bookInfo);
        this.pattern = pattern;
        this.result = result;
        this.sourceData = sourceData;
        this.width = pattern.width();
        this.height = pattern.height();
        List<Optional<Ingredient>> ings = pattern.ingredients();
        int mc = this.width;
        int mr = this.height;
        int xc = -1;
        int xr = -1;
        int cnt = 0;
        for (int r = 0; r < this.height; r++) {
            for (int c = 0; c < this.width; c++) {
                if (ings.get(r * this.width + c).isPresent()) {
                    if (c < mc) mc = c;
                    if (c > xc) xc = c;
                    if (r < mr) mr = r;
                    if (r > xr) xr = r;
                    cnt++;
                }
            }
        }
        this.ingredientCount = cnt;
        if (cnt > 0) {
            this.minCol = mc;
            this.minRow = mr;
            this.trimW = xc - mc + 1;
            this.trimH = xr - mr + 1;
        } else {
            this.minCol = 0;
            this.minRow = 0;
            this.trimW = 0;
            this.trimH = 0;
        }
        hasAnyExact = true;
    }

    /** Unpacks {@link ShapedRecipePattern.Data} without shrinking empty outer rows or columns. */
    static DataResult<ShapedRecipePattern> unpackExact(ShapedRecipePattern.Data data) {
        List<String> rows = data.pattern();
        if (rows.isEmpty()) {
            return DataResult.error(() -> "Invalid pattern: empty pattern not allowed");
        }
        int h = rows.size();
        int w = rows.get(0).length();
        if (w <= 0 || w > 3 || h > 3) {
            return DataResult.error(() -> "Invalid pattern: dimensions must be 1..3");
        }
        Map<Character, Ingredient> key = data.key();
        CharSet unused = new CharArraySet(key.keySet());
        List<Optional<Ingredient>> ings = new ArrayList<>(w * h);
        boolean any = false;
        for (String row : rows) {
            if (row.length() != w) {
                return DataResult.error(() -> "Invalid pattern: each line must be the same width");
            }
            for (int c = 0; c < w; c++) {
                char ch = row.charAt(c);
                if (ch == ShapedRecipePattern.EMPTY_SLOT) {
                    ings.add(Optional.empty());
                } else {
                    Ingredient ing = key.get(Character.valueOf(ch));
                    if (ing == null) {
                        final char bad = ch;
                        return DataResult.error(() -> "Pattern references symbol '" + bad + "' but it's not defined in the key");
                    }
                    unused.remove(ch);
                    ings.add(Optional.of(ing));
                    any = true;
                }
            }
        }
        if (!any) {
            return DataResult.error(() -> "Invalid pattern: empty pattern not allowed");
        }
        if (!unused.isEmpty()) {
            return DataResult.error(() -> "Key defines symbols that aren't used in pattern: " + unused);
        }
        return DataResult.success(new ShapedRecipePattern(w, h, List.copyOf(ings), Optional.of(data)));
    }

    /** Registers {@code marrow:crafting_shaped_exact} into {@link BuiltInRegistries#RECIPE_SERIALIZER} once before freeze. */
    public static void registerSerializer() {
        if (!BuiltInRegistries.RECIPE_SERIALIZER.containsKey(SERIALIZER_ID)) {
            ResourceKey<RecipeSerializer<?>> key = ResourceKey.create(Registries.RECIPE_SERIALIZER, SERIALIZER_ID);
            Registry.register(BuiltInRegistries.RECIPE_SERIALIZER, key, SERIALIZER);
        }
    }

    /** Refreshes the zero-tax {@code hasAnyExact} gate and clears the position-aware crafter cache on reload. */
    static void onRecipeMapBuilt(RecipeMap map) {
        boolean found = false;
        if (map != null) {
            for (RecipeHolder<CraftingRecipe> holder : map.byType(RecipeType.CRAFTING)) {
                if (holder != null && holder.value() instanceof MarrowExactShapedRecipe) {
                    found = true;
                    break;
                }
            }
        }
        hasAnyExact = found;
        synchronized (CRAFTER_CACHE_LOCK) {
            Arrays.fill(CRAFTER_CACHE, null);
            cachedManager = new WeakReference<>(null);
        }
    }

    static boolean hasAnyExact() {
        return hasAnyExact;
    }

    static int packGridPos(int gridW, int gridH, int left, int top) {
        if (gridW <= 0 || gridH <= 0 || gridW > GRID_POS_MASK || gridH > GRID_POS_MASK
            || left < 0 || top < 0 || left > GRID_POS_MASK || top > GRID_POS_MASK) {
            return 0;
        }
        return GRID_POS_VALID
            | (gridW & GRID_POS_MASK)
            | ((gridH & GRID_POS_MASK) << 7)
            | ((left & GRID_POS_MASK) << 14)
            | ((top & GRID_POS_MASK) << 21);
    }

    static int readPackedGridPos(CraftingInput input) {
        if (input instanceof MarrowCraftingInputAccess acc) {
            return acc.marrow$getGridPos();
        }
        return 0;
    }

    /**
     * {@code tailFilterReturn} hook on {@code CraftingInput.ofPositioned(int, int, List)} recording
     * the untrimmed grid dimensions and {@code (left, top)} offset onto the returned
     * {@link CraftingInput} when at least one {@code marrow:crafting_shaped_exact} recipe is loaded.
     */
    public static CraftingInput.Positioned onCraftingInputPositioned(
        CraftingInput.Positioned orig,
        int gridW,
        int gridH
    ) {
        if (!hasAnyExact || orig == null) {
            return orig;
        }
        CraftingInput in = orig.input();
        if (in != null && in != CraftingInput.EMPTY && in instanceof MarrowCraftingInputAccess acc) {
            acc.marrow$setGridPos(packGridPos(gridW, gridH, orig.left(), orig.top()));
        }
        return orig;
    }

    /**
     * Redirect target for {@code RecipeCache.get} inside {@code CrafterBlock.getPotentialResults}.
     * Delegates straight to vanilla {@link RecipeCache} when no exact-position recipe is loaded;
     * otherwise uses a 10-entry cache keyed on the untrimmed grid position as well as the trimmed
     * items so shifted patterns (and empty misses) never alias.
     */
    public static Optional<RecipeHolder<CraftingRecipe>> getCrafterRecipe(
        RecipeCache cache,
        ServerLevel level,
        CraftingInput input
    ) {
        if (!hasAnyExact) {
            return cache.get(level, input);
        }
        if (input == null || input.isEmpty() || level == null) {
            return Optional.empty();
        }
        RecipeManager mgr = level.recipeAccess();
        int pos = readPackedGridPos(input);
        synchronized (CRAFTER_CACHE_LOCK) {
            if (cachedManager.get() != mgr) {
                cachedManager = new WeakReference<>(mgr);
                Arrays.fill(CRAFTER_CACHE, null);
            } else {
                for (int i = 0; i < CRAFTER_CACHE.length; i++) {
                    PosCacheEntry e = CRAFTER_CACHE[i];
                    if (e != null && e.matches(pos, input)) {
                        if (i > 0) {
                            System.arraycopy(CRAFTER_CACHE, 0, CRAFTER_CACHE, 1, i);
                            CRAFTER_CACHE[0] = e;
                        }
                        return Optional.ofNullable(e.value());
                    }
                }
            }
        }
        Optional<RecipeHolder<CraftingRecipe>> found = mgr.getRecipeFor(RecipeType.CRAFTING, input, level);
        int sz = input.size();
        ItemStack[] key = new ItemStack[sz];
        for (int i = 0; i < sz; i++) {
            key[i] = input.getItem(i).copyWithCount(1);
        }
        PosCacheEntry entry = new PosCacheEntry(pos, input.width(), input.height(), key, found.orElse(null));
        synchronized (CRAFTER_CACHE_LOCK) {
            if (cachedManager.get() == mgr) {
                System.arraycopy(CRAFTER_CACHE, 0, CRAFTER_CACHE, 1, CRAFTER_CACHE.length - 1);
                CRAFTER_CACHE[0] = entry;
            }
        }
        return found;
    }

    /** Places recipe-book ingredients anchored at {@code (0, 0)} without vanilla centering. */
    <T> void placeInGrid(int gridWidth, int gridHeight, Iterable<T> ingredients, PlaceRecipeHelper.Output<T> output) {
        if (gridWidth < this.width || gridHeight < this.height || ingredients == null || output == null) {
            return;
        }
        Iterator<T> it = ingredients.iterator();
        for (int r = 0; r < this.height && it.hasNext(); r++) {
            for (int c = 0; c < this.width && it.hasNext(); c++) {
                output.addItemToSlot(it.next(), r * gridWidth + c, c, r);
            }
        }
    }

    public int getWidth() {
        return this.width;
    }

    public int getHeight() {
        return this.height;
    }

    public List<Optional<Ingredient>> getIngredients() {
        return this.pattern.ingredients();
    }

    @Override
    public RecipeSerializer<MarrowExactShapedRecipe> getSerializer() {
        return SERIALIZER;
    }

    @Override
    protected PlacementInfo createPlacementInfo() {
        return PlacementInfo.createFromOptionals(this.pattern.ingredients());
    }

    @Override
    public boolean matches(CraftingInput input, Level level) {
        if (input == null || input.isEmpty() || this.ingredientCount == 0) {
            return false;
        }
        int packed = readPackedGridPos(input);
        int gridW;
        int gridH;
        int left;
        int top;
        if ((packed & GRID_POS_VALID) != 0) {
            gridW = packed & GRID_POS_MASK;
            gridH = (packed >>> 7) & GRID_POS_MASK;
            left = (packed >>> 14) & GRID_POS_MASK;
            top = (packed >>> 21) & GRID_POS_MASK;
        } else {
            gridW = input.width();
            gridH = input.height();
            left = 0;
            top = 0;
        }
        return matchesAt(input, gridW, gridH, left, top);
    }

    boolean matchesAt(CraftingInput input, int gridW, int gridH, int left, int top) {
        if (input == null || this.ingredientCount == 0) {
            return false;
        }
        if (gridW < this.width || gridH < this.height) {
            return false;
        }
        if (left != this.minCol || top != this.minRow
            || input.width() != this.trimW || input.height() != this.trimH
            || input.ingredientCount() != this.ingredientCount) {
            return false;
        }
        List<Optional<Ingredient>> ings = this.pattern.ingredients();
        for (int r = 0; r < this.trimH; r++) {
            int patRow = (this.minRow + r) * this.width;
            int inRow = r * this.trimW;
            for (int c = 0; c < this.trimW; c++) {
                Optional<Ingredient> opt = ings.get(patRow + this.minCol + c);
                ItemStack stack = input.getItem(inRow + c);
                if (opt.isEmpty()) {
                    if (!stack.isEmpty()) return false;
                } else if (!opt.get().test(stack)) {
                    return false;
                }
            }
        }
        return true;
    }

    @Override
    public ItemStack assemble(CraftingInput input) {
        return this.result.create();
    }

    @Override
    public List<RecipeDisplay> display() {
        List<Optional<Ingredient>> ings = this.pattern.ingredients();
        List<SlotDisplay> slots = new ArrayList<>(ings.size());
        for (Optional<Ingredient> opt : ings) {
            slots.add(Ingredient.optionalIngredientToDisplay(opt));
        }
        return List.of(new ShapedCraftingRecipeDisplay(
            this.width,
            this.height,
            List.copyOf(slots),
            new SlotDisplay.ItemStackSlotDisplay(this.result),
            new SlotDisplay.ItemSlotDisplay(Items.CRAFTING_TABLE)
        ));
    }
}