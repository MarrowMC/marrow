package com.marrow.mc264;

import com.google.common.collect.MapMaker;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.BiFunction;
import net.minecraft.util.thread.ParallelMapTransform;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.VirtualPackV2;
import com.mojang.datafixers.util.Either;
import com.mojang.serialization.Codec;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.Decoder;
import com.mojang.serialization.Dynamic;
import com.mojang.serialization.DynamicOps;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.Reader;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import net.minecraft.advancements.Advancement;
import net.minecraft.advancements.AdvancementRequirements;
import net.minecraft.advancements.AdvancementRewards;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.advancements.triggers.Criterion;
import net.minecraft.advancements.triggers.ImpossibleTrigger;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderGetter;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.tags.TagFile;
import net.minecraft.tags.TagKey;
import net.minecraft.tags.TagLoader;
import net.minecraft.util.StrictJsonParser;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;

/**
 * Dedicated-server-safe evaluator for standalone {@code marrow:conditions} on Minecraft
 * {@code 26.4.1} data files: recipes, loot tables, advancements, and tags.
 *
 * <p>Supported condition types (1..64 entries, AND semantics):
 * <ul>
 *   <li>{@code marrow:tag_not_empty}: requires an item tag to exist and contain at least one item
 *       (recipes, loot tables, and advancements only; rejected on tag JSONs because tags are not
 *       resolved yet during {@link TagLoader#load}).</li>
 *   <li>{@code marrow:config}: compares an unprefixed key in the owning server mod's
 *       {@code <serverDir>/config/<mod_id>.bcfg} against {@code value} (with optional
 *       {@code default} when the key or file is absent, and optional {@code mod} required on
 *       shared {@code minecraft} and {@code c} namespaces). Re-read on every {@code /reload}.</li>
 * </ul>
 *
 * <p>In {@code 26.4.1}, {@code ReloadableServerRegistries.reload} decodes {@link Registries#RECIPE},
 * {@link Registries#LOOT_TABLE}, and {@link Registries#ADVANCEMENT} via
 * {@code ResourceManagerRegistryLoadTask} while static-registry {@link HolderSet.Named} tags
 * created by {@link TagLoader} are still unbound (until {@code PendingTags.apply()} runs later).
 * {@link #prepareTagReloadAndRecord} captures the already-resolved set of non-empty
 * {@link Registries#ITEM} tag IDs from {@link TagLoader.LoadResult} in a {@link WeakHashMap} keyed
 * by the exact {@link Registry.PendingTags#lookup()} instance passed into {@link RegistryOps}.
 *
 * <p>When every listed condition holds, {@code marrow:conditions} is stripped from a shallow copy
 * and the element decodes through its normal codec (zero wrapper, zero FFM). When a condition is
 * {@code false} (or malformed in {@link #loadRegistryResource} / {@link #parseTagFile}, which
 * logs a warning and fails closed without crashing {@code /reload}):
 * <ul>
 *   <li>{@link #loadRegistryResource} walks lower-priority packs in
 *       {@link ResourceManager#getResourceStack(Identifier)} so disabled overrides (for example
 *       {@code data/minecraft/recipe/oak_stairs.json}) fall back cleanly to vanilla or an earlier
 *       layer.</li>
 *   <li>If no lower pack applies, a fresh inactive placeholder is returned so
 *       {@code MappedRegistry}'s identity-keyed {@code byValue} map never collides and registry
 *       references ({@code HolderSet<Recipe<?>>}, {@code Holder<LootTable>}, advancement parents)
 *       stay bound: {@link MarrowCustomRecipe#disabled(Identifier)} for recipes, an empty
 *       {@link LootTable} for loot tables, and a display-less {@code minecraft:impossible}
 *       {@link Advancement} for advancements.</li>
 *   <li>{@link #parseTagFile} returns an empty non-replacing {@link TagFile} so other mods'
 *       entries in the same tag remain intact.</li>
 * </ul>
 */
public final class MarrowRecipeConditions {
    static final String DISABLED_ADV_CRITERION = "marrow_disabled";
    static final String WARN_CODE_INVALID = "DATA_COND_INVALID";
    static final String WARN_CODE_REFUSED = "DATA_COND_REFUSED";
    static final String WARN_CODE_UNKNOWN_TRADE_ITEM = "VILLAGER_TRADE_UNKNOWN_ITEM";

    /** Stackless singleton sentinel returned by {@link #loadRegistryResource} to omit a skipped non-placeholder registry entry. */
    static final Exception SKIPPED_REGISTRY_ENTRY = new SkippedRegistryEntryException();
    private static final ThreadLocal<Boolean> LAST_LOAD_SKIPPED = new ThreadLocal<>();

    private static final class SkippedRegistryEntryException extends Exception {
        private static final long serialVersionUID = 1L;

        SkippedRegistryEntryException() {
            super("skipped by marrow:conditions", null, false, false);
        }
    }

    private static final Map<HolderGetter<?>, Set<Identifier>> PENDING_NON_EMPTY_ITEM_TAGS =
        new WeakHashMap<>();

    /**
     * Identity-keyed weak-key cache scoping parsed {@code .bcfg} files and {@code .clot} ownership
     * to a single {@link RegistryOps} (one per registry per {@code /reload}) or {@link TagLoader}
     * instance. Uses reference identity because {@link RegistryOps} overrides {@code equals}.
     */
    private static final ConcurrentMap<Object, ConfigSnapshot> RELOAD_CONFIG_CACHE =
        new MapMaker().weakKeys().makeMap();

    private static volatile ConfigContext testConfigContext;

    /** Explicit server-config lookup context used by unit tests (null in live runs). */
    record ConfigContext(
        Path serverDir,
        Mc264PackSync.ServerConfigOwnership ownership,
        HostDiagRing diag,
        Set<String> activeModIds
    ) {
        ConfigContext {
            ownership = ownership != null ? ownership : Mc264PackSync.ServerConfigOwnership.EMPTY;
            activeModIds = activeModIds != null ? Set.copyOf(activeModIds) : ownership.serverModIds();
        }

        ConfigContext(Path serverDir, Mc264PackSync.ServerConfigOwnership ownership, HostDiagRing diag) {
            this(serverDir, ownership, diag, null);
        }
    }

    sealed interface Condition permits TagNotEmpty, ConfigEquals, ModLoaded {}

    record TagNotEmpty(Identifier tag) implements Condition {}

    record ConfigEquals(String key, String value, String defaultValue, String explicitMod) implements Condition {}

    record ModLoaded(String modId) implements Condition {}

    private enum EvalKind { PASS, SKIP, ERROR }

    private record EvalOutcome(EvalKind kind, String code, String message) {
        static final EvalOutcome PASS = new EvalOutcome(EvalKind.PASS, null, null);
        static final EvalOutcome SKIP = new EvalOutcome(EvalKind.SKIP, null, null);

        static EvalOutcome error(String code, String message) {
            return new EvalOutcome(EvalKind.ERROR, code, message);
        }
    }

    private record ModConfigFile(Map<String, String> entries, String error) {
        static final ModConfigFile MISSING = new ModConfigFile(Map.of(), null);
    }

    private static final class ConfigSnapshot {
        final Path serverDir;
        final Mc264PackSync.ServerConfigOwnership ownership;
        final HostDiagRing diag;
        final Set<String> activeModIds;
        final ConcurrentHashMap<String, ModConfigFile> files = new ConcurrentHashMap<>();

        ConfigSnapshot(
            Path serverDir,
            Mc264PackSync.ServerConfigOwnership ownership,
            HostDiagRing diag,
            Set<String> activeModIds
        ) {
            this.serverDir = serverDir;
            this.ownership = ownership != null ? ownership : Mc264PackSync.ServerConfigOwnership.EMPTY;
            this.diag = diag;
            this.activeModIds = activeModIds != null ? activeModIds : this.ownership.serverModIds();
        }

        ModConfigFile loadMod(String modId) {
            return files.computeIfAbsent(modId, id -> readModConfigFile(serverDir, id));
        }
    }

    private MarrowRecipeConditions() {}

    /** Installs or clears a test-only {@link ConfigContext} and drops cached reload snapshots. */
    static void setConfigContextForTest(ConfigContext ctx) {
        testConfigContext = ctx;
        RELOAD_CONFIG_CACHE.clear();
    }

    /** Clears cached per-reload config snapshots (for tests). */
    static void clearConfigCacheForTest() {
        RELOAD_CONFIG_CACHE.clear();
    }

    /**
     * Redirect target for {@link Registry#prepareTagReload(TagLoader.LoadResult)} inside
     * {@code TagLoader.loadPendingTags}. Records non-empty {@link Registries#ITEM} tags keyed by
     * the returned {@link Registry.PendingTags#lookup()}.
     */
    public static <T> Registry.PendingTags<T> prepareTagReloadAndRecord(
        Registry<T> registry,
        TagLoader.LoadResult<T> loadResult
    ) {
        Registry.PendingTags<T> pending = registry.prepareTagReload(loadResult);
        recordPendingTags(pending, loadResult);
        return pending;
    }

    /**
     * Records the non-empty item tag IDs from {@code loadResult} against {@code pending.lookup()}.
     * Non-item registries are ignored.
     */
    static <T> void recordPendingTags(
        Registry.PendingTags<T> pending,
        TagLoader.LoadResult<T> loadResult
    ) {
        if (pending == null || loadResult == null || !Registries.ITEM.equals(loadResult.key())) {
            return;
        }
        HolderGetter<?> lookup = pending.lookup();
        if (lookup == null) {
            return;
        }
        Map<TagKey<T>, List<Holder<T>>> tags = loadResult.tags();
        Set<Identifier> nonEmpty;
        if (tags == null || tags.isEmpty()) {
            nonEmpty = Set.of();
        } else {
            HashSet<Identifier> set = new HashSet<>();
            for (Map.Entry<TagKey<T>, List<Holder<T>>> e : tags.entrySet()) {
                TagKey<T> tk = e.getKey();
                List<Holder<T>> members = e.getValue();
                if (tk != null && members != null && !members.isEmpty()) {
                    set.add(tk.location());
                }
            }
            nonEmpty = set.isEmpty() ? Set.of() : Set.copyOf(set);
        }
        synchronized (PENDING_NON_EMPTY_ITEM_TAGS) {
            PENDING_NON_EMPTY_ITEM_TAGS.put(lookup, nonEmpty);
        }
    }

    private static Set<Identifier> lookupPendingNonEmptyItemTags(HolderGetter<?> itemGetter) {
        synchronized (PENDING_NON_EMPTY_ITEM_TAGS) {
            return PENDING_NON_EMPTY_ITEM_TAGS.get(itemGetter);
        }
    }

    /** Returns {@code true} when {@code key} belongs to a registry supporting {@code marrow:conditions}. */
    public static boolean isSupportedRegistryKey(ResourceKey<?> key) {
        return key != null && (key.isFor(Registries.RECIPE)
            || key.isFor(Registries.LOOT_TABLE)
            || key.isFor(Registries.ADVANCEMENT));
    }

    /**
     * Redirect target for {@code RegistryLoadTask$PendingRegistration.loadFromResource} inside
     * {@code ResourceManagerRegistryLoadTask.lambda$load$2}.
     *
     * <p>Evaluates {@code marrow:conditions} on {@link Registries#RECIPE},
     * {@link Registries#LOOT_TABLE}, and {@link Registries#ADVANCEMENT} resources. When a gated
     * resource evaluates to {@code false} or fails validation, logs a warning (for errors only),
     * falls back through lower-priority packs in {@link ResourceManager#getResourceStack(Identifier)}
     * (preserving vanilla entries behind disabled overrides), and otherwise returns a fresh
     * inactive placeholder so {@code /reload} never crashes and malformed files are never enabled.
     */
    @SuppressWarnings("unchecked")
    public static <A> Either<A, Exception> loadRegistryResource(
        Decoder<A> decoder,
        RegistryOps<JsonElement> ops,
        ResourceKey<A> key,
        Resource resource,
        ResourceManager resourceManager,
        Identifier fileId
    ) {
        boolean placeholderRegistry = isSupportedRegistryKey(key);
        Either<A, Exception> top = tryLoadConditionalResource(decoder, ops, key, resource, fileId, placeholderRegistry);
        if (top != null) {
            return top;
        }
        if (resourceManager != null && fileId != null) {
            List<Resource> stack = resourceManager.getResourceStack(fileId);
            // FallbackResourceManager returns lowest-priority first; index size - 1 is the top
            // resource already evaluated above.
            for (int i = stack.size() - 2; i >= 0; i--) {
                Resource lower = stack.get(i);
                if (lower == null) {
                    continue;
                }
                Either<A, Exception> res = tryLoadConditionalResource(decoder, ops, key, lower, fileId, placeholderRegistry);
                if (res != null) {
                    return res;
                }
            }
        }
        if (placeholderRegistry) {
            return Either.left((A) disabledPlaceholder(key));
        }
        LAST_LOAD_SKIPPED.set(Boolean.TRUE);
        return Either.right(SKIPPED_REGISTRY_ENTRY);
    }

    /** Returns {@code true} when {@code res} is the sentinel marking an omitted registry entry. */
    static boolean isSkippedRegistryResult(Either<?, Exception> res) {
        return res != null && res.right().orElse(null) == SKIPPED_REGISTRY_ENTRY;
    }

    /**
     * Redirect target for {@link ParallelMapTransform#schedule} inside
     * {@code ResourceManagerRegistryLoadTask.lambda$load$1}: converts non-placeholder registry
     * entries skipped by {@link #loadRegistryResource} into {@code null} so
     * {@code ParallelMapTransform$Container.copyOut} omits them cleanly without recording a
     * loading error or referencing the {@code protected} {@code PendingRegistration} type.
     */
    public static <K, U, V> CompletableFuture<Map<K, V>> scheduleRegistryLoad(
        Map<K, U> input,
        BiFunction<K, U, V> operation,
        Executor executor
    ) {
        return ParallelMapTransform.schedule(input, (k, u) -> {
            LAST_LOAD_SKIPPED.remove();
            boolean skipped = false;
            V value;
            try {
                value = operation.apply(k, u);
                skipped = Boolean.TRUE.equals(LAST_LOAD_SKIPPED.get());
            } finally {
                LAST_LOAD_SKIPPED.remove();
            }
            return skipped ? null : value;
        }, executor);
    }

    /**
     * Reads and decodes one candidate registry resource (matching
     * {@code RegistryLoadTask$PendingRegistration.loadFromResource} verbatim when
     * {@code checkConditions} is {@code false}). Returns {@code null} when
     * {@code checkConditions} is {@code true} and a root {@code marrow:conditions} array skipped
     * or rejected the file (after logging a warning on rejection).
     */
    private static String safeSourcePackId(Resource resource) {
        if (resource == null || resource.source() == null) {
            return "<unknown>";
        }
        return resource.sourcePackId();
    }

    private static void warnUnknownVillagerTradeItems(
        JsonObject tradeObj,
        RegistryOps<JsonElement> ops,
        ResourceKey<?> key,
        Identifier fileId,
        Resource resource
    ) {
        if (ops == null) {
            return;
        }
        Optional<? extends HolderGetter<Item>> getterOpt = ops.getter(Registries.ITEM);
        if (getterOpt.isEmpty()) {
            return;
        }
        HolderGetter<Item> items = getterOpt.get();
        String[] fields = { "wants", "additional_wants", "gives" };
        for (String field : fields) {
            JsonElement el = tradeObj.get(field);
            if (el == null) {
                continue;
            }
            String idStr = null;
            String label = field;
            if (el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
                idStr = el.getAsString();
            } else if (el instanceof JsonObject sub) {
                idStr = strictString(sub.get("id"));
                label = field + ".id";
            }
            if (idStr == null || idStr.isEmpty()) {
                continue;
            }
            Identifier itemId = Identifier.tryParse(idStr);
            if (itemId == null || items.get(ResourceKey.create(Registries.ITEM, itemId)).isEmpty()) {
                String fileLabel = fileId != null ? fileId.toString() : key.identifier().toString();
                warn(WARN_CODE_UNKNOWN_TRADE_ITEM,
                    "villager_trade " + key.identifier() + " (file " + fileLabel
                        + ", mod '" + key.identifier().getNamespace() + "', pack '"
                        + safeSourcePackId(resource) + "'): " + label
                        + " references unknown item '" + idStr + "'");
            }
        }
    }

    /**
     * Parses a UTF-8 JSON {@link Resource} without the redundant 16 KiB {@code BufferedReader}
     * allocated by {@link Resource#openAsReader()} ({@code InputStreamReader}'s decoder and
     * Gson's {@code JsonReader} already buffer bytes and chars internally).
     */
    static JsonElement parseResourceJson(Resource resource) throws IOException {
        try (Reader reader = new InputStreamReader(resource.open(), StandardCharsets.UTF_8)) {
            return StrictJsonParser.parse(reader);
        }
    }

    private static <A> Either<A, Exception> tryLoadConditionalResource(
        Decoder<A> decoder,
        RegistryOps<JsonElement> ops,
        ResourceKey<A> key,
        Resource resource,
        Identifier fileId,
        boolean allowTagNotEmpty
    ) {
        try {
            JsonElement json = parseResourceJson(resource);
            if (json instanceof JsonObject obj && obj.has(VirtualPackV2.KEY_MARROW_CONDITIONS)) {
                EvalOutcome outcome = evaluateRootConditions(
                    obj.get(VirtualPackV2.KEY_MARROW_CONDITIONS), key.identifier(), ops, ops, allowTagNotEmpty
                );
                if (outcome.kind() == EvalKind.SKIP) {
                    return null;
                }
                if (outcome.kind() == EvalKind.ERROR) {
                    String fileSuffix = fileId != null ? " (file " + fileId + ")" : "";
                    warn(outcome.code(), "Skipping " + key.registry() + " " + key.identifier() + fileSuffix
                        + " from pack " + safeSourcePackId(resource) + ": " + outcome.message());
                    return null;
                }
                json = stripConditions(obj);
            }
            if (key != null && key.isFor(Registries.VILLAGER_TRADE) && json instanceof JsonObject tradeObj) {
                warnUnknownVillagerTradeItems(tradeObj, ops, key, fileId, resource);
            }
            if (!allowTagNotEmpty && Mc264StructureSpacing.hasAny()) {
                return Either.left(Mc264StructureSpacing.parseStructureSet(decoder, ops, json, key).getOrThrow());
            }
            return Either.left(decoder.parse(ops, json).getOrThrow());
        } catch (Exception e) {
            return Either.right(new IllegalStateException(
                String.format(Locale.ROOT, "Failed to parse %s from pack %s",
                    key.identifier(), safeSourcePackId(resource)),
                e
            ));
        }
    }

    /**
     * Redirect target for {@link Decoder#parse(DynamicOps, Object)} inside
     * {@code RegistryLoadTask$PendingRegistration.loadFromResource}.
     *
     * <p>Unsupported registries and JSONs without a root {@code marrow:conditions} key pass
     * straight through to {@code decoder.parse(ops, input)} with zero allocation. Malformed or
     * refused conditions log a warning and return {@link DataResult#error}.
     */
    @SuppressWarnings("unchecked")
    public static <A, T> DataResult<A> parseRegistryElement(
        Decoder<A> decoder,
        DynamicOps<T> ops,
        T input,
        ResourceKey<?> key
    ) {
        if (!isSupportedRegistryKey(key)) {
            if (Mc264StructureSpacing.hasAny()
                && Mc264StructureSpacing.isStructureSetKey(key)
                && input instanceof JsonElement json) {
                return Mc264StructureSpacing.parseStructureSet(decoder, (DynamicOps<JsonElement>) ops, json, key);
            }
            return decoder.parse(ops, input);
        }
        if (!(input instanceof JsonObject obj) || !obj.has(VirtualPackV2.KEY_MARROW_CONDITIONS)) {
            return decoder.parse(ops, input);
        }
        Object cacheScope = ops instanceof RegistryOps<?> ? ops : null;
        EvalOutcome outcome = evaluateRootConditions(
            obj.get(VirtualPackV2.KEY_MARROW_CONDITIONS), key.identifier(), ops, cacheScope, true
        );
        if (outcome.kind() == EvalKind.ERROR) {
            String msg = outcome.message();
            warn(outcome.code(), "Rejected " + key.registry() + " " + key.identifier() + ": " + msg);
            return DataResult.error(() -> msg);
        }
        if (outcome.kind() == EvalKind.SKIP) {
            return DataResult.success((A) disabledPlaceholder(key));
        }
        return decoder.parse(ops, (T) stripConditions(obj));
    }

    /**
     * Redirect target for {@link Codec#parse(Dynamic)} inside {@link TagLoader#load}.
     *
     * <p>Tag JSONs without a root {@code marrow:conditions} key pass straight through with zero
     * allocation. When a tag file's {@code marrow:config} condition is {@code false} or malformed,
     * returns an empty non-replacing {@link TagFile} (logging a warning on errors) so other mods'
     * entries in the same tag stay intact and {@code /reload} never crashes.
     */
    @SuppressWarnings("unchecked")
    public static <T> DataResult<TagFile> parseTagFile(
        Codec<TagFile> codec,
        Dynamic<T> dynamic,
        Identifier fileId,
        Object loaderScope
    ) {
        if (dynamic == null || !(dynamic.getValue() instanceof JsonObject obj)
            || !obj.has(VirtualPackV2.KEY_MARROW_CONDITIONS)) {
            return codec.parse(dynamic);
        }
        EvalOutcome outcome = evaluateRootConditions(
            obj.get(VirtualPackV2.KEY_MARROW_CONDITIONS), fileId, dynamic.getOps(), loaderScope, false
        );
        if (outcome.kind() == EvalKind.ERROR) {
            warn(outcome.code(), "Skipping tag file " + fileId + ": " + outcome.message());
            return DataResult.success(new TagFile(List.of(), false));
        }
        if (outcome.kind() == EvalKind.SKIP) {
            return DataResult.success(new TagFile(List.of(), false));
        }
        return codec.parse(new Dynamic<>(dynamic.getOps(), (T) stripConditions(obj)));
    }

    /**
     * Returns a fresh inactive placeholder value for a skipped {@link Registries#RECIPE},
     * {@link Registries#LOOT_TABLE}, or {@link Registries#ADVANCEMENT} entry. Always allocates a
     * new instance because {@code MappedRegistry.byValue} is an {@code IdentityHashMap} that
     * rejects duplicate object references.
     */
    static Object disabledPlaceholder(ResourceKey<?> key) {
        if (key.isFor(Registries.RECIPE)) {
            return MarrowCustomRecipe.disabled(key.identifier());
        }
        if (key.isFor(Registries.LOOT_TABLE)) {
            return LootTable.lootTable().setParamSet(LootContextParamSets.EMPTY).build();
        }
        if (key.isFor(Registries.ADVANCEMENT)) {
            return new Advancement(
                Optional.empty(),
                Optional.empty(),
                AdvancementRewards.EMPTY,
                Map.of(DISABLED_ADV_CRITERION,
                    new Criterion<>(CriteriaTriggers.IMPOSSIBLE, new ImpossibleTrigger.TriggerInstance())),
                AdvancementRequirements.allOf(List.of(DISABLED_ADV_CRITERION)),
                false
            );
        }
        throw new IllegalArgumentException("Unsupported conditional registry: " + key.registry());
    }

    /** Returns {@code true} when {@code adv} matches the disabled placeholder created by {@link #disabledPlaceholder}. */
    static boolean isDisabledAdvancement(Advancement adv) {
        if (adv == null || adv.parent().isPresent() || adv.display().isPresent()
            || adv.sendsTelemetryEvent() || !AdvancementRewards.EMPTY.equals(adv.rewards())
            || adv.criteria().size() != 1) {
            return false;
        }
        Criterion<?> c = adv.criteria().get(DISABLED_ADV_CRITERION);
        return c != null && c.trigger() == CriteriaTriggers.IMPOSSIBLE;
    }

    private static JsonObject stripConditions(JsonObject obj) {
        JsonObject stripped = new JsonObject();
        for (Map.Entry<String, JsonElement> e : obj.entrySet()) {
            if (!VirtualPackV2.KEY_MARROW_CONDITIONS.equals(e.getKey())) {
                stripped.add(e.getKey(), e.getValue());
            }
        }
        return stripped;
    }

    private static EvalOutcome evaluateRootConditions(
        JsonElement raw,
        Identifier fileOrElementId,
        DynamicOps<?> ops,
        Object cacheScope,
        boolean allowTagNotEmpty
    ) {
        DataResult<List<Condition>> parsed = parseConditions(raw, allowTagNotEmpty);
        if (parsed.isError()) {
            String msg = parsed.error().map(DataResult.Error::message).orElse("invalid marrow:conditions");
            return EvalOutcome.error(WARN_CODE_INVALID, msg);
        }
        List<Condition> conds = parsed.getOrThrow();
        HolderGetter<Item> itemGetter = null;
        Set<Identifier> pendingNonEmpty = null;
        boolean loadedItemGetter = false;
        ConfigSnapshot cfgSnap = null;
        boolean allMatched = true;

        for (int i = 0; i < conds.size(); i++) {
            Condition c = conds.get(i);
            if (c instanceof TagNotEmpty tne) {
                if (!loadedItemGetter) {
                    if (!(ops instanceof RegistryOps<?> regOps)) {
                        return EvalOutcome.error(WARN_CODE_INVALID, "'" + VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "' requires RegistryOps with minecraft:item lookup");
                    }
                    Optional<? extends HolderGetter<Item>> getterOpt = regOps.getter(Registries.ITEM);
                    if (getterOpt.isEmpty()) {
                        return EvalOutcome.error(WARN_CODE_INVALID, "'" + VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "' requires minecraft:item lookup in RegistryOps");
                    }
                    itemGetter = getterOpt.get();
                    pendingNonEmpty = lookupPendingNonEmptyItemTags(itemGetter);
                    loadedItemGetter = true;
                }
                if (allMatched && !isItemTagNonEmpty(itemGetter, pendingNonEmpty, tne.tag())) {
                    allMatched = false;
                }
            } else if (c instanceof ConfigEquals ce) {
                if (cfgSnap == null) {
                    cfgSnap = obtainConfigSnapshot(cacheScope);
                }
                EvalOutcome co = evaluateConfigCondition(ce, fileOrElementId, cfgSnap);
                if (co.kind() == EvalKind.ERROR) {
                    return co;
                }
                if (co.kind() == EvalKind.SKIP) {
                    allMatched = false;
                }
            } else if (c instanceof ModLoaded ml) {
                if (cfgSnap == null) {
                    cfgSnap = obtainConfigSnapshot(cacheScope);
                }
                if (allMatched && !cfgSnap.activeModIds.contains(ml.modId())) {
                    allMatched = false;
                }
            }
        }
        return allMatched ? EvalOutcome.PASS : EvalOutcome.SKIP;
    }

    private static EvalOutcome evaluateConfigCondition(
        ConfigEquals cond,
        Identifier fileOrElementId,
        ConfigSnapshot snap
    ) {
        if (fileOrElementId == null) {
            return EvalOutcome.error(WARN_CODE_REFUSED, "marrow:config has no resource identifier to resolve owner mod");
        }
        String ns = fileOrElementId.getNamespace();
        String modId;
        if (VirtualPackV2.isSharedConditionNamespace(ns)) {
            if (cond.explicitMod() == null) {
                return EvalOutcome.error(WARN_CODE_INVALID,
                    "marrow:config on shared namespace '" + ns + "' requires 'mod'");
            }
            modId = cond.explicitMod();
            if (!snap.ownership.serverModIds().contains(modId)) {
                return EvalOutcome.error(WARN_CODE_REFUSED,
                    "marrow:config mod '" + modId + "' is not a mounted server mod");
            }
        } else {
            if ("marrow".equals(ns) || "realms".equals(ns) || VirtualPackV2.isLoaderNamespace(ns)) {
                return EvalOutcome.error(WARN_CODE_REFUSED,
                    "marrow:config is not allowed on reserved namespace '" + ns + "'");
            }
            Set<String> owners = snap.ownership.namespaceOwners().get(ns);
            if (owners == null || owners.isEmpty()) {
                if (snap.ownership.serverModIds().contains(ns)) {
                    owners = Set.of(ns);
                } else {
                    return EvalOutcome.error(WARN_CODE_REFUSED,
                        "marrow:config cannot resolve owning server mod for namespace '" + ns + "'");
                }
            }
            if (cond.explicitMod() != null) {
                if (!owners.contains(cond.explicitMod())) {
                    return EvalOutcome.error(WARN_CODE_REFUSED,
                        "marrow:config in namespace '" + ns + "' cannot read config of mod '"
                            + cond.explicitMod() + "'");
                }
                modId = cond.explicitMod();
            } else if (owners.size() == 1) {
                modId = owners.iterator().next();
            } else {
                return EvalOutcome.error(WARN_CODE_REFUSED,
                    "marrow:config namespace '" + ns + "' is declared by multiple mods; specify 'mod'");
            }
        }
        if (!VirtualPackV2.isValidConditionConfigScoped(modId, cond.key())
            || MarrowServerConfigSync.isDeniedOverlayModId(modId)) {
            return EvalOutcome.error(WARN_CODE_REFUSED,
                "marrow:config refuses restricted config key '" + modId + "." + cond.key() + "'");
        }
        if (MarrowServerConfigSync.isSecretSubkey(cond.key())) {
            return EvalOutcome.error(WARN_CODE_REFUSED,
                "marrow:config refuses secret-like config key '" + modId + "." + cond.key() + "'");
        }
        String scoped = modId + "." + cond.key();
        if (snap.ownership.clientConfigKeys().contains(scoped)) {
            return EvalOutcome.error(WARN_CODE_REFUSED,
                "marrow:config refuses client_config key '" + scoped + "'");
        }
        ModConfigFile file = snap.loadMod(modId);
        if (file.error() != null) {
            return EvalOutcome.error(WARN_CODE_REFUSED, file.error());
        }
        String actual = file.entries().get(cond.key());
        if (actual == null) {
            if (cond.defaultValue() == null) {
                return EvalOutcome.SKIP;
            }
            actual = cond.defaultValue();
        }
        return actual.equals(cond.value()) ? EvalOutcome.PASS : EvalOutcome.SKIP;
    }

    private static ConfigSnapshot obtainConfigSnapshot(Object cacheScope) {
        if (cacheScope == null) {
            return buildConfigSnapshot();
        }
        ConfigSnapshot existing = RELOAD_CONFIG_CACHE.get(cacheScope);
        if (existing != null) {
            return existing;
        }
        ConfigSnapshot created = buildConfigSnapshot();
        ConfigSnapshot prev = RELOAD_CONFIG_CACHE.putIfAbsent(cacheScope, created);
        return prev != null ? prev : created;
    }

    private static ConfigSnapshot buildConfigSnapshot() {
        ConfigContext override = testConfigContext;
        if (override != null) {
            return new ConfigSnapshot(override.serverDir(), override.ownership(), override.diag(), override.activeModIds());
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return new ConfigSnapshot(null, Mc264PackSync.ServerConfigOwnership.EMPTY, null, Set.of());
        }
        HostCoreRuntime rt = ad.runtime();
        MinecraftServer srv = ad.server();
        Path serverDir = (srv != null && srv.getServerDirectory() != null)
            ? srv.getServerDirectory()
            : (rt != null ? rt.gameDir() : null);
        Mc264PackSync.ServerConfigOwnership ownership = rt != null
            ? Mc264PackSync.collectServerConfigOwnership(rt.mountedClotPaths())
            : Mc264PackSync.ServerConfigOwnership.EMPTY;
        byte[] modListRaw = (rt != null && rt.isInitialized() && !rt.isShutdown())
            ? rt.queryBytes(HostAbi.QUERY_MOD_LIST_JSON, 0L)
            : null;
        Set<String> activeMods = parseActiveModIds(modListRaw, ownership.serverModIds());
        HostDiagRing diag = rt != null ? rt.diagnostics() : null;
        return new ConfigSnapshot(serverDir, ownership, diag, activeMods);
    }

    /**
     * Computes the active, enabled, non-quarantined server mod IDs from a
     * {@link HostAbi#QUERY_MOD_LIST_JSON} payload and the mounted server-side mod IDs
     * ({@code side != .Client}). Preserves {@code data_only} server mods that have no runtime
     * slot entry while excluding any mod reported as disabled or quarantined (and excluding
     * client-only mods when {@code mountedServerModIds} is non-empty).
     */
    static Set<String> parseActiveModIds(byte[] raw, Set<String> mountedServerModIds) {
        Set<String> base = mountedServerModIds != null ? mountedServerModIds : Set.of();
        if (raw == null || raw.length == 0) {
            return base.isEmpty() ? Set.of() : Set.copyOf(base);
        }
        try {
            JsonElement root = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8));
            if (!root.isJsonArray()) {
                return base.isEmpty() ? Set.of() : Set.copyOf(base);
            }
            HashSet<String> active = new HashSet<>();
            HashSet<String> inactive = new HashSet<>();
            for (JsonElement item : root.getAsJsonArray()) {
                if (!item.isJsonObject()) {
                    continue;
                }
                JsonObject obj = item.getAsJsonObject();
                String id = strictString(obj.get("id"));
                if (id == null || id.isEmpty()) {
                    continue;
                }
                JsonElement enEl = obj.get("enabled");
                JsonElement qEl = obj.get("quarantined");
                boolean enabled = enEl != null && enEl.isJsonPrimitive()
                    && enEl.getAsJsonPrimitive().isBoolean() && enEl.getAsBoolean();
                boolean quarantined = qEl == null || !qEl.isJsonPrimitive()
                    || !qEl.getAsJsonPrimitive().isBoolean() || qEl.getAsBoolean();
                if (enabled && !quarantined) {
                    active.add(id);
                } else {
                    inactive.add(id);
                }
            }
            active.removeAll(inactive);
            if (base.isEmpty()) {
                return active.isEmpty() ? Set.of() : Set.copyOf(active);
            }
            HashSet<String> out = new HashSet<>(base);
            out.removeAll(inactive);
            return out.isEmpty() ? Set.of() : Set.copyOf(out);
        } catch (RuntimeException ex) {
            return base.isEmpty() ? Set.of() : Set.copyOf(base);
        }
    }

    private static ModConfigFile readModConfigFile(Path serverDir, String modId) {
        if (serverDir == null || !VirtualPackV2.isValidConditionModId(modId)) {
            return ModConfigFile.MISSING;
        }
        Path cfgDir = serverDir.toAbsolutePath().normalize().resolve("config");
        if (!Files.exists(cfgDir, LinkOption.NOFOLLOW_LINKS)) {
            return ModConfigFile.MISSING;
        }
        if (!Files.isDirectory(cfgDir, LinkOption.NOFOLLOW_LINKS)) {
            return new ModConfigFile(Map.of(), "server config path is not a regular directory");
        }
        Path modFile = cfgDir.resolve(modId + ".bcfg").normalize();
        if (!modFile.startsWith(cfgDir)) {
            return new ModConfigFile(Map.of(), "config path escapes server config directory");
        }
        if (!Files.exists(modFile, LinkOption.NOFOLLOW_LINKS)) {
            return ModConfigFile.MISSING;
        }
        String raw = MarrowServerConfigSync.readRegularUtf8Bounded(
            modFile, MarrowServerConfigSync.MAX_BCFG_FILE_BYTES
        );
        if (raw == null) {
            return new ModConfigFile(
                Map.of(),
                "unreadable, symlinked, invalid UTF-8, or oversized config/" + modId + ".bcfg"
            );
        }
        Map<String, String> parsed = MarrowServerConfigSync.parseBcfg(
            raw, MarrowServerConfigSync.MAX_ENTRIES_PER_MOD
        );
        return new ModConfigFile(parsed, null);
    }

    /**
     * Strictly validates a {@code marrow:conditions} JSON value into typed {@link Condition}
     * entries ({@code marrow:tag_not_empty} and {@code marrow:config}).
     */
    static DataResult<List<Condition>> parseConditions(JsonElement raw, boolean allowTagNotEmpty) {
        if (raw == null || !raw.isJsonArray()) {
            return DataResult.error(() -> "'" + VirtualPackV2.KEY_MARROW_CONDITIONS
                + "' must be an array of 1.." + VirtualPackV2.MAX_MARROW_CONDITIONS + " condition objects");
        }
        JsonArray arr = raw.getAsJsonArray();
        int n = arr.size();
        if (n == 0 || n > VirtualPackV2.MAX_MARROW_CONDITIONS) {
            return DataResult.error(() -> "'" + VirtualPackV2.KEY_MARROW_CONDITIONS
                + "' must contain 1.." + VirtualPackV2.MAX_MARROW_CONDITIONS + " entries (got " + n + ")");
        }
        ArrayList<Condition> out = new ArrayList<>(n);
        for (int i = 0; i < n; i++) {
            final int idx = i;
            JsonElement elem = arr.get(i);
            if (elem == null || !elem.isJsonObject()) {
                return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                    + "[" + idx + "]: expected a JSON object");
            }
            JsonObject cond = elem.getAsJsonObject();
            String type = strictString(cond.get("type"));
            if (type == null) {
                return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                    + "[" + idx + "]: missing string 'type'");
            }
            if (VirtualPackV2.MARROW_TAG_NOT_EMPTY_TYPE.equals(type)) {
                if (!allowTagNotEmpty) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: '" + VirtualPackV2.MARROW_TAG_NOT_EMPTY_TYPE
                        + "' is not supported on tag or registry JSONs (tags are not bound yet)");
                }
                for (String field : cond.keySet()) {
                    if (!"type".equals(field) && !"tag".equals(field)) {
                        return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "[" + idx + "]: unknown field '" + field + "'");
                    }
                }
                String rawTag = strictString(cond.get("tag"));
                if (rawTag == null) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: missing string 'tag'");
                }
                String norm = VirtualPackV2.normalizeConditionTagId(rawTag);
                Identifier id = norm != null ? Identifier.tryParse(norm) : null;
                if (id == null) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: invalid or loader-namespaced tag '" + rawTag + "'");
                }
                out.add(new TagNotEmpty(id));
            } else if (VirtualPackV2.MARROW_CONFIG_TYPE.equals(type)) {
                for (String field : cond.keySet()) {
                    if (!"type".equals(field) && !"key".equals(field) && !"value".equals(field)
                        && !"default".equals(field) && !"mod".equals(field)) {
                        return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "[" + idx + "]: unknown field '" + field + "'");
                    }
                }
                String cfgKey = strictString(cond.get("key"));
                if (cfgKey == null) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: missing string 'key'");
                }
                if (!VirtualPackV2.isValidConditionConfigKey(cfgKey)) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: invalid or restricted config key '" + cfgKey + "'");
                }
                if (MarrowServerConfigSync.isSecretSubkey(cfgKey)) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: refuses secret-like config key '" + cfgKey + "'");
                }
                String value = cond.has("value") ? normalizeScalar(cond.get("value")) : null;
                if (value == null) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: 'value' must be a string, boolean, or finite number");
                }
                String defaultVal = null;
                if (cond.has("default")) {
                    defaultVal = normalizeScalar(cond.get("default"));
                    if (defaultVal == null) {
                        return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "[" + idx + "]: 'default' must be a string, boolean, or finite number");
                    }
                }
                String explicitMod = null;
                if (cond.has("mod")) {
                    explicitMod = strictString(cond.get("mod"));
                    if (explicitMod == null) {
                        return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "[" + idx + "]: 'mod' must be a string");
                    }
                    final String modRef = explicitMod;
                    if (!VirtualPackV2.isValidConditionModId(modRef)
                        || MarrowServerConfigSync.isDeniedOverlayModId(modRef)) {
                        return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "[" + idx + "]: invalid or restricted mod id '" + modRef + "'");
                    }
                    if (!VirtualPackV2.isValidConditionConfigScoped(modRef, cfgKey)) {
                        return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "[" + idx + "]: restricted config key '" + modRef + "." + cfgKey + "'");
                    }
                }
                out.add(new ConfigEquals(cfgKey, value, defaultVal, explicitMod));
            } else if (VirtualPackV2.MARROW_MOD_LOADED_TYPE.equals(type)) {
                for (String field : cond.keySet()) {
                    if (!"type".equals(field) && !"mod".equals(field)) {
                        return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                            + "[" + idx + "]: unknown field '" + field + "'");
                    }
                }
                String modId = strictString(cond.get("mod"));
                if (modId == null) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: missing string 'mod'");
                }
                if (!VirtualPackV2.isValidConditionModId(modId)) {
                    return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                        + "[" + idx + "]: invalid or restricted mod id '" + modId + "'");
                }
                out.add(new ModLoaded(modId));
            } else {
                return DataResult.error(() -> VirtualPackV2.KEY_MARROW_CONDITIONS
                    + "[" + idx + "]: unsupported condition type '" + type + "'");
            }
        }
        return DataResult.success(List.copyOf(out));
    }

    private static String normalizeScalar(JsonElement el) {
        if (el == null || !el.isJsonPrimitive()) {
            return null;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (p.isString()) {
            String s = p.getAsString();
            return VirtualPackV2.isValidConditionConfigValue(s) ? s : null;
        }
        if (p.isBoolean()) {
            return p.getAsBoolean() ? "true" : "false";
        }
        if (p.isNumber()) {
            Number num = p.getAsNumber();
            if ((num instanceof Double d && !Double.isFinite(d))
                || (num instanceof Float f && !Float.isFinite(f))) {
                return null;
            }
            String raw = p.getAsString();
            return VirtualPackV2.isFiniteJsonNumber(raw) ? raw : null;
        }
        return null;
    }

    private static void warn(String code, String message) {
        ConfigContext override = testConfigContext;
        HostDiagRing diag = override != null ? override.diag() : null;
        if (diag == null && override == null) {
            Mc264Adapter ad = Mc264Adapter.active();
            if (ad != null && ad.runtime() != null) {
                diag = ad.runtime().diagnostics();
            }
        }
        if (diag != null) {
            diag.warn(code != null ? code : WARN_CODE_INVALID, message);
        } else if (override == null) {
            PrintStream out = System.out;
            if (out != null) {
                out.println("[Marrow] [WARN] " + message);
            }
        }
    }

    /**
     * Returns {@code true} iff {@code tagId} is known to be present and non-empty. Uses the
     * recorded {@code pendingNonEmpty} snapshot when available; otherwise inspects
     * {@code itemGetter} only when the resolved {@link HolderSet.Named} is already bound, failing
     * closed ({@code false}) on missing or unrecorded unbound tags.
     */
    static boolean isItemTagNonEmpty(
        HolderGetter<Item> itemGetter,
        Set<Identifier> pendingNonEmpty,
        Identifier tagId
    ) {
        if (pendingNonEmpty != null) {
            return pendingNonEmpty.contains(tagId);
        }
        if (itemGetter == null || tagId == null) {
            return false;
        }
        Optional<HolderSet.Named<Item>> opt = itemGetter.get(TagKey.create(Registries.ITEM, tagId));
        if (opt.isEmpty()) {
            return false;
        }
        HolderSet.Named<Item> named = opt.get();
        if (!named.isBound()) {
            return false;
        }
        return named.size() > 0;
    }

    private static String strictString(JsonElement el) {
        if (el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString()) {
            return el.getAsString();
        }
        return null;
    }
}
