package com.marrow.mc264;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonPrimitive;
import com.marrow.bridge.MarrowFoodDataAccess;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HudBridgeCodec;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PackSyncCodec;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.ScreenMetaCodec;
import com.marrow.hostcore.ScreenMetaCodec.ScreenFrame;
import com.marrow.hostcore.VersionPolicy;
import com.marrow.hostcore.WorldEventGate;
import com.marrow.hostcore.WorldMetaCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import it.unimi.dsi.fastutil.ints.Int2LongOpenHashMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BooleanSupplier;
import java.util.function.Predicate;
import net.minecraft.advancements.AdvancementHolder;
import net.minecraft.advancements.AdvancementProgress;
import net.minecraft.advancements.triggers.CriteriaTriggers;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.ChatType;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.PlayerChatMessage;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentContents;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.contents.KeybindContents;
import net.minecraft.network.chat.contents.PlainTextContents;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.util.StrictJsonParser;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.dedicated.DedicatedServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.permissions.PermissionSet;
import net.minecraft.server.permissions.Permissions;
import net.minecraft.server.players.PlayerList;
import net.minecraft.stats.Stat;
import net.minecraft.stats.StatFormatter;
import net.minecraft.stats.Stats;
import net.minecraft.world.Container;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodData;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.SolidBucketItem;
import net.minecraft.world.item.ScaffoldingBlockItem;
import net.minecraft.world.item.PlaceOnFluidBlockItem;
import net.minecraft.world.item.DoubleHighBlockItem;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.component.SwingAnimation;
import net.minecraft.world.item.component.TooltipDisplay;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.AbstractBedBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.Portal;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.pattern.BlockInWorld;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.gamerules.GameRule;
import net.minecraft.world.level.gamerules.GameRuleTypeVisitor;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.LevelData;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Common (dedicated-server-safe) Minecraft {@code 26.4.1} bridge for extended player vitals,
 * {@code GameRules}, world-border/spawn-protection bounds, Ender Chest revision/slot reads,
 * custom statistics, {@code EFF_FLAG_ALLOW_ALWAYS_EAT}, and {@link HostAbi#CMD_PLAYER_OP}.
 *
 * <p>Contains zero client-only references so {@code DedicatedServerTest} passes cleanly.
 */
public final class Mc264PlayerOps {
    private static final int MEM1_MAGIC = 0x314D_454D;
    private static final int MEM1_HEADER_BYTES = 16;
    private static final int MEM1_PLAYER_EXT_HEADER_BYTES = 4;
    private static final int MEM1_TARGET_BATCH_BYTES = 61440;

    private static volatile Set<Identifier> alwaysEatEffects = Collections.emptySet();
    private static volatile Set<Identifier> preventTeleportEffects = Collections.emptySet();
    private static final ThreadLocal<int[]> LOCAL_USE_BLOCK_DEPTH = ThreadLocal.withInitial(() -> new int[1]);

    private final HostCoreRuntime runtime;
    private final Mc264Adapter adapter;
    private final Int2LongOpenHashMap gameRuleHashes = new Int2LongOpenHashMap();
    private final Int2LongOpenHashMap dimBoundsHashes = new Int2LongOpenHashMap();
    private final IntOpenHashSet seenDims = new IntOpenHashSet();
    private final IdentityHashMap<PlayerEnderChestContainer, Long> enderChestOwners = new IdentityHashMap<>();
    private final Long2LongOpenHashMap enderChestRevs = new Long2LongOpenHashMap();
    private final Long2LongOpenHashMap publishedEnderChestRevs = new Long2LongOpenHashMap();
    private final Int2ObjectOpenHashMap<OpenMenuEntry> openMenus = new Int2ObjectOpenHashMap<>();
    private final ConcurrentHashMap<UUID, Long> screenPeers = new ConcurrentHashMap<>();
    private final PlayerSaveQueue playerSaves = new PlayerSaveQueue(
        PlayerOpsCodec.PLAYER_SAVE_COOLDOWN_NS,
        PlayerOpsCodec.PLAYER_SAVE_MAX_PER_TICK,
        PlayerOpsCodec.PLAYER_SAVE_MAX_PENDING,
        PlayerOpsCodec.PLAYER_SAVE_MAX_TRACKED
    );
    private final DeferredUseBlockQueue deferredUses =
        new DeferredUseBlockQueue(PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PENDING);
    private boolean deferredUseDrainScheduled;
    private static final ThreadLocal<int[]> QUEUED_BREAK_DEPTH = ThreadLocal.withInitial(() -> new int[1]);
    private final DeferredBreakBlockQueue deferredBreaks =
        new DeferredBreakBlockQueue(ServerPolicyCodec.PLAYER_BREAK_BLOCK_MAX_PENDING);
    private boolean deferredBreakDrainScheduled;
    private int lastScreenToken;
    private boolean pendingUseValid;
    private int pendingUsePlayerId;
    private int pendingUseDim;
    private int pendingUseX;
    private int pendingUseY;
    private int pendingUseZ;
    private final Long2ObjectOpenHashMap<Block> blocksByHash = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<Identifier> customStatsByHash = new Long2ObjectOpenHashMap<>();
    private final Int2ObjectOpenHashMap<CachedGameRules> gameRuleCaches = new Int2ObjectOpenHashMap<>();
    private int gameRuleRegGen;
    private byte[] metaScratch;
    private int cachedBlockRegSize = -1;
    private int cachedCustomStatRegSize = -1;

    /**
     * Cached ordered descriptor table for one {@link GameRules} instance. In Minecraft 26.4.1 a
     * {@code GameRules} instance's key set is fixed at construction ({@code set}/{@code setAll}
     * ignore absent keys), so identifiers, hashes, and kinds can be reused while reading live
     * values on every tick without allocating.
     */
    static final class CachedGameRules {
        final GameRules source;
        final int registrySize;
        final int registryGen;
        final GameRule<?>[] rules;
        final long[] hashes;
        final byte[] kinds;
        final int[] values;

        CachedGameRules(
            GameRules source,
            int registrySize,
            int registryGen,
            GameRule<?>[] rules,
            long[] hashes,
            byte[] kinds
        ) {
            this.source = source;
            this.registrySize = registrySize;
            this.registryGen = registryGen;
            this.rules = rules;
            this.hashes = hashes;
            this.kinds = kinds;
            this.values = new int[rules.length];
        }

        boolean matches(GameRules candidate, int curRegSize, int curRegGen) {
            return source == candidate && registrySize == curRegSize && registryGen == curRegGen;
        }

        long sampleAndDigest(GameRules live) {
            int n = rules.length;
            for (int i = 0; i < n; i++) {
                Object raw = live.get(rules[i]);
                if (kinds[i] == WorldMetaCodec.GAME_RULE_KIND_BOOL) {
                    values[i] = Boolean.TRUE.equals(raw) ? 1 : 0;
                } else {
                    values[i] = raw instanceof Integer iv ? iv.intValue() : 0;
                }
            }
            return computeGameRulesDigest(hashes, kinds, values, n);
        }
    }

    @FunctionalInterface
    interface MetaRecordSink {
        boolean publish(byte[] buf, int off, int len);
    }

    static long computeGameRulesDigest(long[] hashes, byte[] kinds, int[] values, int count) {
        long digest = 0x9E37_79B9_7F4A_7C15L ^ count;
        for (int i = 0; i < count; i++) {
            long mix = hashes[i]
                ^ (Integer.toUnsignedLong(values[i]) * 0xBF58_476D_1CE4_E5B9L)
                ^ ((long) kinds[i] << 56);
            digest = Long.rotateLeft(digest ^ mix, 27) * 0x94D0_49BB_1331_11EBL + 0x52DCE729L;
        }
        return digest;
    }

    static CachedGameRules describeGameRules(GameRules rules, int regSize, int regGen) {
        ArrayList<GameRule<?>> foundRules = new ArrayList<>(64);
        ArrayList<Long> foundHashes = new ArrayList<>(64);
        ArrayList<Byte> foundKinds = new ArrayList<>(64);
        rules.visitGameRuleTypes(new GameRuleTypeVisitor() {
            @Override
            public void visitBoolean(GameRule<Boolean> rule) {
                Identifier id = rule.getIdentifier();
                if (id == null) {
                    return;
                }
                foundRules.add(rule);
                foundHashes.add(Long.valueOf(Xxh64.hash(id.toString())));
                foundKinds.add(Byte.valueOf((byte) WorldMetaCodec.GAME_RULE_KIND_BOOL));
            }

            @Override
            public void visitInteger(GameRule<Integer> rule) {
                Identifier id = rule.getIdentifier();
                if (id == null) {
                    return;
                }
                foundRules.add(rule);
                foundHashes.add(Long.valueOf(Xxh64.hash(id.toString())));
                foundKinds.add(Byte.valueOf((byte) WorldMetaCodec.GAME_RULE_KIND_INT));
            }
        });
        int n = foundRules.size();
        GameRule<?>[] ruleArr = foundRules.toArray(new GameRule<?>[0]);
        long[] hashArr = new long[n];
        byte[] kindArr = new byte[n];
        for (int i = 0; i < n; i++) {
            hashArr[i] = foundHashes.get(i).longValue();
            kindArr[i] = foundKinds.get(i).byteValue();
        }
        return new CachedGameRules(rules, regSize, regGen, ruleArr, hashArr, kindArr);
    }

    int cachedGameRuleDimCountForTest() {
        return gameRuleCaches.size();
    }

    Mc264PlayerOps(HostCoreRuntime runtime) {
        this(runtime, null);
    }

    Mc264PlayerOps(HostCoreRuntime runtime, Mc264Adapter adapter) {
        this.runtime = runtime;
        this.adapter = adapter;
    }

    private byte[] ensureMetaScratch() {
        if (metaScratch == null) {
            metaScratch = new byte[WorldMetaCodec.MAX_RECORD_BYTES];
        }
        return metaScratch;
    }

    /** Registers loaded {@code MCST} custom statistics into {@code BuiltInRegistries.CUSTOM_STAT} before freeze. */
    int registerCustomStats(McntDefs.CustomStatDef[] defs) {
        if (defs == null || defs.length == 0) {
            return 0;
        }
        int count = 0;
        for (McntDefs.CustomStatDef sd : defs) {
            Identifier parsed = Identifier.tryParse(sd.id());
            if (parsed == null) {
                runtime.diagnostics().warn("MCNT_STAT_ID", "Skipping invalid custom stat ID: " + sd.id());
                continue;
            }
            StatFormatter fmt = switch (sd.formatter()) {
                case McntDefs.STAT_FMT_DIVIDE_BY_TEN -> StatFormatter.DIVIDE_BY_TEN;
                case McntDefs.STAT_FMT_DISTANCE -> StatFormatter.DISTANCE;
                case McntDefs.STAT_FMT_TIME -> StatFormatter.TIME;
                default -> StatFormatter.DEFAULT;
            };
            if (!BuiltInRegistries.CUSTOM_STAT.containsKey(parsed)) {
                Registry.register(BuiltInRegistries.CUSTOM_STAT, parsed, parsed);
                count++;
            }
            Stats.CUSTOM.get(parsed, fmt);
        }
        if (count > 0) {
            cachedCustomStatRegSize = -1;
        }
        return count;
    }

    /** Registers loaded {@code MGRL} custom game rules into {@code BuiltInRegistries.GAME_RULE} before freeze. */
    int registerGameRules(McntDefs.GameRuleDef[] defs) {
        if (defs == null || defs.length == 0) {
            return 0;
        }
        int count = 0;
        for (McntDefs.GameRuleDef rd : defs) {
            Identifier parsed = Identifier.tryParse(rd.id());
            if (parsed == null) {
                runtime.diagnostics().warn("MCNT_GAMERULE_ID", "Skipping invalid custom game rule ID: " + rd.id());
                continue;
            }
            if (BuiltInRegistries.GAME_RULE.containsKey(parsed)) {
                continue;
            }
            net.minecraft.world.level.gamerules.GameRuleCategory cat = switch (rd.category()) {
                case McntDefs.GAME_RULE_CAT_PLAYER -> net.minecraft.world.level.gamerules.GameRuleCategory.PLAYER;
                case McntDefs.GAME_RULE_CAT_MOBS -> net.minecraft.world.level.gamerules.GameRuleCategory.MOBS;
                case McntDefs.GAME_RULE_CAT_SPAWNING -> net.minecraft.world.level.gamerules.GameRuleCategory.SPAWNING;
                case McntDefs.GAME_RULE_CAT_DROPS -> net.minecraft.world.level.gamerules.GameRuleCategory.DROPS;
                case McntDefs.GAME_RULE_CAT_UPDATES -> net.minecraft.world.level.gamerules.GameRuleCategory.UPDATES;
                case McntDefs.GAME_RULE_CAT_CHAT -> net.minecraft.world.level.gamerules.GameRuleCategory.CHAT;
                default -> net.minecraft.world.level.gamerules.GameRuleCategory.MISC;
            };
            if (rd.kind() == McntDefs.GAME_RULE_KIND_BOOL) {
                GameRule<Boolean> rule = new GameRule<>(
                    cat,
                    net.minecraft.world.level.gamerules.GameRuleType.BOOL,
                    net.minecraft.commands.arguments.BooleanArgument.INSTANCE,
                    GameRuleTypeVisitor::visitBoolean,
                    com.mojang.serialization.Codec.BOOL,
                    b -> Boolean.TRUE.equals(b) ? 1 : 0,
                    Boolean.valueOf(rd.defaultValue() != 0),
                    net.minecraft.world.flag.FeatureFlagSet.of()
                );
                Registry.register(BuiltInRegistries.GAME_RULE, parsed, rule);
                count++;
            } else if (rd.kind() == McntDefs.GAME_RULE_KIND_INT) {
                net.minecraft.advancements.predicates.MinMaxBounds.Bounds<Integer> bounds =
                    net.minecraft.advancements.predicates.MinMaxBounds.Bounds.between(
                        Integer.valueOf(rd.minValue()),
                        Integer.valueOf(rd.maxValue())
                    );
                GameRule<Integer> rule = new GameRule<>(
                    cat,
                    net.minecraft.world.level.gamerules.GameRuleType.INT,
                    new net.minecraft.commands.arguments.IntegerArgument(bounds),
                    GameRuleTypeVisitor::visitInteger,
                    net.minecraft.util.ExtraCodecs.inRange(com.mojang.serialization.Codec.INT, bounds.asRange()),
                    Integer::intValue,
                    Integer.valueOf(rd.defaultValue()),
                    net.minecraft.world.flag.FeatureFlagSet.of()
                );
                Registry.register(BuiltInRegistries.GAME_RULE, parsed, rule);
                count++;
            }
        }
        if (count > 0) {
            gameRuleRegGen++;
            gameRuleCaches.clear();
        }
        return count;
    }

    /** Rebuilds the zero-tax set of {@code EffectDef} IDs carrying {@link McntDefs#EFF_FLAG_ALLOW_ALWAYS_EAT}. */
    void refreshAlwaysEatEffects(McntDefs.EffectDef[] defs) {
        if (defs == null || defs.length == 0) {
            alwaysEatEffects = Collections.emptySet();
            preventTeleportEffects = Collections.emptySet();
            return;
        }
        Set<Identifier> next = null;
        Set<Identifier> nextNoTp = null;
        for (McntDefs.EffectDef ed : defs) {
            if (ed == null) continue;
            if ((ed.flags & McntDefs.EFF_FLAG_ALLOW_ALWAYS_EAT) != 0) {
                Identifier id = Identifier.tryParse(ed.id);
                if (id != null) {
                    if (next == null) next = new HashSet<>();
                    next.add(id);
                }
            }
            if ((ed.flags & McntDefs.EFF_FLAG_PREVENT_TELEPORT) != 0) {
                Identifier id = Identifier.tryParse(ed.id);
                if (id != null) {
                    if (nextNoTp == null) nextNoTp = new HashSet<>();
                    nextNoTp.add(id);
                }
            }
        }
        alwaysEatEffects = next != null ? Set.copyOf(next) : Collections.emptySet();
        preventTeleportEffects = nextNoTp != null ? Set.copyOf(nextNoTp) : Collections.emptySet();
    }

    boolean hasPreventTeleportEffect(Identifier id) {
        return id != null && preventTeleportEffects.contains(id);
    }

    /**
     * Zero-FFM head-veto hook for {@code Enderman.teleport(DDD)Z}, {@code Shulker.teleportSomewhere()Z},
     * and {@code TeleportRandomlyConsumeEffect.apply}. Returns {@code true} to cancel the teleport.
     */
    public static boolean shouldPreventTeleport(net.minecraft.world.entity.LivingEntity entity) {
        Set<Identifier> blocked = preventTeleportEffects;
        if (blocked.isEmpty() || entity == null) {
            return false;
        }
        for (MobEffectInstance inst : entity.getActiveEffects()) {
            Optional<ResourceKey<MobEffect>> key = inst.getEffect().unwrapKey();
            if (key.isPresent() && blocked.contains(key.get().identifier())) {
                return true;
            }
        }
        return false;
    }

    /** Returns {@code true} when at least one active mod subscribes to {@code .EntityTeleport}. */
    static boolean hasActiveEntityTeleportHook() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        return rt != null && rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ENTITY_TELEPORT);
    }

    /**
     * Dispatches server-only cancellable {@code .EntityTeleport} for {@code entity} moving to
     * {@code (toX, toY, toZ)}. Single {@code hasActiveExtHook} fast path when unsubscribed.
     */
    static boolean shouldCancelEntityTeleport(
        net.minecraft.world.entity.Entity entity, int cause, double toX, double toY, double toZ
    ) {
        if (entity == null || entity.isRemoved() || !(entity.level() instanceof ServerLevel sl)) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return false;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_ENTITY_TELEPORT)) {
            return false;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread()) {
            return false;
        }
        return rt.dispatchEntityTeleport(
            Mc264Adapter.liveEntityId(entity.getId()),
            Mc264Adapter.dimensionId(sl),
            cause,
            entity.getX(), entity.getY(), entity.getZ(),
            toX, toY, toZ
        );
    }

    /** Head-veto hook for {@code Enderman.teleport(DDD)Z}: checks {@code EFF_FLAG_PREVENT_TELEPORT} then {@code .EntityTeleport}. */
    public static boolean shouldPreventEndermanTeleport(
        net.minecraft.world.entity.LivingEntity entity, double toX, double toY, double toZ
    ) {
        if (shouldPreventTeleport(entity)) {
            return true;
        }
        return shouldCancelEntityTeleport(entity, HostCoreRuntime.TELEPORT_CAUSE_ENDERMAN, toX, toY, toZ);
    }

    /**
     * {@code redirectInvoke} on {@code BlockState.is(SHULKER_DOES_NOT_TELEPORT_TO)} in
     * {@code Shulker.teleportSomewhere()Z}. Returns {@code true} to reject the candidate target.
     */
    public static boolean onShulkerTargetBlocked(
        net.minecraft.world.level.block.state.BlockState state,
        net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> tag,
        net.minecraft.world.entity.LivingEntity shulker,
        net.minecraft.core.BlockPos target
    ) {
        if (state.is(tag)) {
            return true;
        }
        if (target == null) {
            return false;
        }
        return shouldCancelEntityTeleport(
            shulker, HostCoreRuntime.TELEPORT_CAUSE_SHULKER,
            target.getX() + 0.5, target.getY(), target.getZ() + 0.5
        );
    }

    /**
     * {@code redirectInvoke} on {@code LivingEntity.randomTeleport} inside
     * {@code TeleportRandomlyConsumeEffect.apply}. Returns {@code false} when cancelled by {@code .EntityTeleport}.
     */
    public static boolean onChorusRandomTeleport(
        net.minecraft.world.entity.LivingEntity entity,
        double toX, double toY, double toZ,
        boolean broadcast,
        net.minecraft.tags.TagKey<net.minecraft.world.level.block.Block> excluded
    ) {
        if (shouldCancelEntityTeleport(entity, HostCoreRuntime.TELEPORT_CAUSE_CHORUS, toX, toY, toZ)) {
            return false;
        }
        return entity.randomTeleport(toX, toY, toZ, broadcast, excluded);
    }

    /**
     * Head-veto hook for {@code ThrownEnderpearl.onHit(HitResult)}. Discards the pearl
     * server-side without teleporting, dealing fall damage, or spawning an endermite when its owner
     * carries an active {@link McntDefs#EFF_FLAG_PREVENT_TELEPORT} effect or {@code .EntityTeleport} cancels it.
     */
    public static boolean shouldPreventEnderPearlHit(
        net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownEnderpearl pearl
    ) {
        if (pearl == null || pearl.level().isClientSide()) {
            return false;
        }
        if (preventTeleportEffects.isEmpty() && !hasActiveEntityTeleportHook()) {
            return false;
        }
        net.minecraft.world.entity.Entity owner = pearl.getOwner();
        if (owner == null) {
            return false;
        }
        if (owner instanceof net.minecraft.world.entity.LivingEntity le && shouldPreventTeleport(le)) {
            pearl.discard();
            return true;
        }
        if (shouldCancelEntityTeleport(
            owner, HostCoreRuntime.TELEPORT_CAUSE_ENDER_PEARL,
            pearl.getX(), pearl.getY(), pearl.getZ())) {
            pearl.discard();
            return true;
        }
        return false;
    }

    boolean hasAlwaysEatEffect(Identifier id) {
        return id != null && alwaysEatEffects.contains(id);
    }

    /**
     * Head-veto hook on {@code Player.canEat(boolean)}. Returns {@code true} (forcing {@code canEat}
     * to return {@code true}) when the player has any active effect with {@code EFF_FLAG_ALLOW_ALWAYS_EAT}.
     */
    public static boolean shouldAllowAlwaysEat(Player player) {
        Set<Identifier> allowed = alwaysEatEffects;
        if (allowed.isEmpty() || player == null) {
            return false;
        }
        for (MobEffectInstance inst : player.getActiveEffects()) {
            Optional<ResourceKey<MobEffect>> key = inst.getEffect().unwrapKey();
            if (key.isPresent() && allowed.contains(key.get().identifier())) {
                return true;
            }
        }
        return false;
    }

    /**
     * Tail hook on {@code SimpleContainer.setChanged()} and {@code SimpleContainer.removeItemNoUpdate(int)}.
     * Fast-exits on non-Ender-Chest containers and bumps the owning player's monotonic revision.
     */
    public static void onSimpleContainerChanged(SimpleContainer container) {
        if (!(container instanceof PlayerEnderChestContainer ec)) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        MinecraftServer srv = ad.currentServer();
        if (srv == null || !srv.isSameThread()) {
            return;
        }
        ad.playerOps().bumpEnderChest(ec);
    }

    private void bumpEnderChest(PlayerEnderChestContainer ec) {
        Long eidObj = enderChestOwners.get(ec);
        if (eidObj == null) {
            return;
        }
        long eid = eidObj.longValue();
        long prev = enderChestRevs.get(eid);
        long next = prev <= 0L ? 1L : prev + 1L;
        enderChestRevs.put(eid, next);
    }

    /** Reads {@code FoodData.exhaustionLevel} via the injected {@link MarrowFoodDataAccess} interface. */
    public static float readExhaustion(FoodData foodData) {
        if (foodData instanceof MarrowFoodDataAccess acc) {
            float v = acc.marrow$getExhaustion();
            return Float.isFinite(v) && v >= 0.0f ? v : 0.0f;
        }
        return 0.0f;
    }

    /** Writes {@code FoodData.exhaustionLevel} via the injected {@link MarrowFoodDataAccess} interface. */
    public static boolean writeExhaustion(FoodData foodData, float value) {
        if (!(foodData instanceof MarrowFoodDataAccess acc) || !Float.isFinite(value)) {
            return false;
        }
        float clamped = Math.max(0.0f, Math.min(40.0f, value));
        acc.marrow$setExhaustion(clamped);
        return true;
    }

    /** Maps a {@link PermissionSet} to vanilla's {@code 0..=4} command permission level. */
    public static int permissionLevel(PermissionSet permissions) {
        if (permissions == null) {
            return 0;
        }
        return permissions.hasPermission(Permissions.COMMANDS_OWNER) ? 4
            : permissions.hasPermission(Permissions.COMMANDS_ADMIN) ? 3
            : permissions.hasPermission(Permissions.COMMANDS_GAMEMASTER) ? 2
            : permissions.hasPermission(Permissions.COMMANDS_MODERATOR) ? 1
            : 0;
    }

    /** Publishes {@code MEM1_FLAG_HAS_PLAYER_EXT} records for {@code players}. */
    void publishPlayerExt(
        List<? extends Player> players,
        byte[] buf,
        int tick,
        int sourceFlags,
        MinecraftServer srv
    ) {
        int pCount = Math.min(players.size(), PlayerInvSync.MAX_PLAYERS);
        if (pCount <= 0) {
            return;
        }
        int maxPerBatch = (MEM1_TARGET_BATCH_BYTES - MEM1_HEADER_BYTES - MEM1_PLAYER_EXT_HEADER_BYTES)
            / PlayerInvSync.PLAYER_EXT_RECORD_BYTES;
        if (maxPerBatch <= 0) {
            return;
        }
        PlayerList playerList = srv != null ? srv.getPlayerList() : null;
        int idx = 0;
        while (idx < pCount) {
            int n = Math.min(maxPerBatch, pCount - idx);
            int pos = MEM1_HEADER_BYTES + MEM1_PLAYER_EXT_HEADER_BYTES;
            int written = 0;
            for (int i = 0; i < n; i++) {
                Player p = players.get(idx + i);
                if (p == null) {
                    continue;
                }
                long eid = Mc264Adapter.liveEntityId(p.getId());
                FoodData fd = p.getFoodData();
                boolean hasExh = fd instanceof MarrowFoodDataAccess;
                float exh = hasExh ? readExhaustion(fd) : 0.0f;
                float eye = p.getEyeHeight();
                int perm = permissionLevel(p.permissions());
                int extFlags = 0;
                if (hasExh) {
                    extFlags |= PlayerInvSync.PLAYER_EXT_FLAG_HAS_EXHAUSTION;
                }
                if (playerList != null && p instanceof ServerPlayer sp && playerList.isOp(sp.nameAndId())) {
                    extFlags |= PlayerInvSync.PLAYER_EXT_FLAG_IS_OP;
                }
                if (shouldAllowAlwaysEat(p)) {
                    extFlags |= PlayerInvSync.PLAYER_EXT_FLAG_CAN_ALWAYS_EAT;
                }
                float fall = Double.isFinite(p.fallDistance) && p.fallDistance > 0.0
                    ? (float) Math.min(p.fallDistance, Float.MAX_VALUE)
                    : 0.0f;
                int w = PlayerInvSync.encodePlayerExtRecord(buf, pos, eid, exh, eye, perm, extFlags, fall);
                if (w > 0) {
                    pos += w;
                    written++;
                }
            }
            if (written > 0) {
                PlayerOpsCodec.putLe32(buf, 0, MEM1_MAGIC);
                PlayerOpsCodec.putLe16(buf, 4, sourceFlags | PlayerInvSync.MEM1_FLAG_HAS_PLAYER_EXT);
                PlayerOpsCodec.putLe16(buf, 6, 0);
                PlayerOpsCodec.putLe32(buf, 8, 0);
                PlayerOpsCodec.putLe32(buf, 12, tick);
                PlayerOpsCodec.putLe16(buf, MEM1_HEADER_BYTES, written);
                PlayerOpsCodec.putLe16(buf, MEM1_HEADER_BYTES + 2, 0);
                runtime.publishEntityMirrorBatch(buf, 0, pos);
            }
            idx += n;
        }
    }

    /** Tracks a joining player's Ender Chest and publishes its initial revision ({@code >= 1}). */
    void onPlayerJoin(ServerPlayer player) {
        if (player == null) {
            return;
        }
        screenPeers.putIfAbsent(player.getUUID(), serverTick(player) + VersionPolicy.handshakeTimeoutTicks());
        long eid = Mc264Adapter.liveEntityId(player.getId());
        PlayerEnderChestContainer ec = player.getEnderChestInventory();
        if (ec != null) {
            enderChestOwners.put(ec, Long.valueOf(eid));
            if (enderChestRevs.get(eid) <= 0L) {
                enderChestRevs.put(eid, 1L);
            }
            if (runtime.isWorldReadActive()) {
                publishEnderChestRevIfDirty(eid);
            }
        }
    }

    /** Untracks a leaving player's Ender Chest and clears its mirrored revision. */
    void onPlayerLeave(ServerPlayer player) {
        if (player == null) {
            return;
        }
        settleReturnCarried(player, false);
        int pid = player.getId();
        openMenus.remove(pid);
        UUID uuid = player.getUUID();
        screenPeers.remove(uuid);
        deferredUses.removeForPlayer(uuid);
        deferredBreaks.removeForPlayer(uuid);
        Mc264ProxiedBlockActs.removeForPlayer(uuid, serverTick(player));
        Mc264PosedSpaceRegistry.onPlayerLeave(uuid);
        // PlayerList.remove calls save(player) right after onPlayerLeave returns, so drop the
        // queued save and flush dirty mod blobs now to keep both writes back-to-back.
        if (playerSaves.removePending(uuid) && !Mc264WorldBackup.isSavePaused()) {
            flushDirtySaveBlobs();
        }
        if (pendingUseValid && pendingUsePlayerId == pid) {
            endUseItemOn();
        }
        long eid = Mc264Adapter.liveEntityId(pid);
        PlayerEnderChestContainer ec = player.getEnderChestInventory();
        if (ec != null) {
            enderChestOwners.remove(ec);
        }
        enderChestRevs.remove(eid);
        if (publishedEnderChestRevs.remove(eid) != 0L && runtime.isWorldReadActive()) {
            byte[] buf = ensureMetaScratch();
            int len = WorldMetaCodec.encodeEnderChestRev(buf, 0, eid, 0L);
            if (len > 0) {
                runtime.publishWorldMetaRecord(buf, 0, len);
            }
        }
    }

    /** Resets change-tracking hashes when {@code WorldRead} deactivates or world meta is cleared. */
    void resetPublishedMeta() {
        gameRuleHashes.clear();
        gameRuleCaches.clear();
        dimBoundsHashes.clear();
        seenDims.clear();
        publishedEnderChestRevs.clear();
    }

    /** Reusable per-player server-side vanilla container menu state (server thread only). */
    private static final class OpenMenuEntry {
        boolean vanillaOpen;
        boolean hasPos;
        boolean returnCarried;
        boolean returnCarriedLocal;
        int containerId;
        int vanillaGen;
        int menuSeq;
        int screenToken;
        int pendingRemoteToken;
        int pendingPrearmedOpens;
        long screenOwnerHash;
        int dim;
        int x;
        int y;
        int z;
    }

    private static int nextMenuSeq(int cur) {
        int next = cur + 1;
        return next == 0 ? 1 : next;
    }

    private static int nextVanillaGen(int cur) {
        return (cur <= 0 || cur >= 0x7FFF_FFFF) ? 1 : cur + 1;
    }

    private OpenMenuEntry getOrCreateOpenMenu(int playerId) {
        OpenMenuEntry e = openMenus.get(playerId);
        if (e == null) {
            e = new OpenMenuEntry();
            openMenus.put(playerId, e);
        }
        return e;
    }

    /** Captures one open-menu entry actually moved by {@link #relocateOpenMenus} for exact rollback. */
    static final class RelocatedMenuRestore {
        final OpenMenuEntry entry;
        final int prevDim;
        final int prevX;
        final int prevY;
        final int prevZ;

        RelocatedMenuRestore(OpenMenuEntry entry, int prevDim, int prevX, int prevY, int prevZ) {
            this.entry = entry;
            this.prevDim = prevDim;
            this.prevX = prevX;
            this.prevY = prevY;
            this.prevZ = prevZ;
        }
    }

    /**
     * Atomically re-keys every active tracked open-menu target position {@code (dim, x, y, z)}
     * matching any source coordinate in {@code moves} to its destination coordinate so open player
     * screens survive batch block relocation without cascading cyclic moves. Returns the exact
     * moved entries for rollback (or {@code null} when no open menu matched).
     */
    List<RelocatedMenuRestore> relocateOpenMenus(List<Mc264BlockData.Move> moves) {
        if (openMenus.isEmpty() || moves == null || moves.isEmpty()) {
            return null;
        }
        ArrayList<RelocatedMenuRestore> moved = null;
        for (OpenMenuEntry e : openMenus.values()) {
            if (e == null || !e.hasPos) {
                continue;
            }
            for (int i = 0, n = moves.size(); i < n; i++) {
                Mc264BlockData.Move m = moves.get(i);
                if (e.dim == m.srcDim && e.x == m.srcX && e.y == m.srcY && e.z == m.srcZ) {
                    if (moved == null) {
                        moved = new ArrayList<>(4);
                    }
                    moved.add(new RelocatedMenuRestore(e, e.dim, e.x, e.y, e.z));
                    e.dim = m.dstDim;
                    e.x = m.dstX;
                    e.y = m.dstY;
                    e.z = m.dstZ;
                    break;
                }
            }
        }
        return moved;
    }

    /** Restores only the exact open-menu entries previously moved by {@link #relocateOpenMenus}. */
    void rollbackRelocatedOpenMenus(List<RelocatedMenuRestore> moved) {
        if (moved == null || moved.isEmpty()) {
            return;
        }
        for (int i = 0, n = moved.size(); i < n; i++) {
            RelocatedMenuRestore r = moved.get(i);
            r.entry.dim = r.prevDim;
            r.entry.x = r.prevX;
            r.entry.y = r.prevY;
            r.entry.z = r.prevZ;
        }
    }

    /** Scopes the clicked block position across a single vanilla {@code ServerPlayerGameMode.useItemOn}. */
    void beginUseItemOn(int playerId, int dim, int x, int y, int z) {
        pendingUseValid = true;
        pendingUsePlayerId = playerId;
        pendingUseDim = dim;
        pendingUseX = x;
        pendingUseY = y;
        pendingUseZ = z;
    }

    /** Clears any scoped {@code useItemOn} block position when {@code useItemOn} exits. */
    void endUseItemOn() {
        pendingUseValid = false;
        pendingUsePlayerId = 0;
    }

    /** Returns {@code true} when the scoped {@code useItemOn} hint matches the given tuple. */
    boolean hasPendingUseItemOn(int playerId, int dim, int x, int y, int z) {
        return pendingUseValid
            && pendingUsePlayerId == playerId
            && pendingUseDim == dim
            && pendingUseX == x
            && pendingUseY == y
            && pendingUseZ == z;
    }

    /** Returns {@code true} when a scoped {@code useItemOn} hint is currently active. */
    boolean isPendingUseItemOnValid() {
        return pendingUseValid;
    }

    /** Records a newly initialized non-inventory vanilla {@code AbstractContainerMenu} for {@code player}. */
    void onInitMenu(ServerPlayer player, AbstractContainerMenu menu) {
        if (player == null || menu == null || menu == player.inventoryMenu) {
            return;
        }
        int pid = player.getId();
        boolean hasPos = false;
        int dim = player.level() != null ? Mc264Adapter.dimensionId(player.level()) : 0;
        int x = 0;
        int y = 0;
        int z = 0;
        Inventory inv = player.getInventory();
        Container ender = player.getEnderChestInventory();
        Container lastSeen = null;
        for (int i = 0, n = menu.slots.size(); i < n; i++) {
            Slot slot = menu.slots.get(i);
            if (slot == null) {
                continue;
            }
            Container sc = slot.container;
            if (sc == null || sc == lastSeen || sc == inv || sc == ender) {
                continue;
            }
            lastSeen = sc;
            if (sc instanceof BlockEntity be && !be.isRemoved() && be.getLevel() instanceof ServerLevel sl) {
                BlockPos bp = be.getBlockPos();
                if (bp != null) {
                    hasPos = true;
                    dim = Mc264Adapter.dimensionId(sl);
                    x = bp.getX();
                    y = bp.getY();
                    z = bp.getZ();
                    break;
                }
            }
        }
        if (!hasPos && pendingUseValid && pendingUsePlayerId == pid) {
            hasPos = true;
            dim = pendingUseDim;
            x = pendingUseX;
            y = pendingUseY;
            z = pendingUseZ;
        }
        // Vanilla ServerPlayer.openMenu skips closeContainer() when containerMenu == inventoryMenu,
        // and player.containerMenu is already the new menu here; settle player.inventoryMenu explicitly.
        settleReturnCarried(player, true);
        recordVanillaMenuOpen(pid, menu.containerId, hasPos, dim, x, y, z);
    }

    /** Package-private core of {@link #onInitMenu} for direct unit testing without a live server. */
    void recordVanillaMenuOpen(int playerId, int containerId, boolean hasPos, int dim, int x, int y, int z) {
        OpenMenuEntry e = getOrCreateOpenMenu(playerId);
        disarmReturnCarried(e);
        e.screenToken = 0;
        e.vanillaOpen = true;
        e.hasPos = hasPos;
        e.containerId = containerId & 0xFFFF;
        e.vanillaGen = nextVanillaGen(e.vanillaGen);
        e.menuSeq = nextMenuSeq(e.menuSeq);
        e.dim = dim;
        e.x = hasPos ? x : 0;
        e.y = hasPos ? y : 0;
        e.z = hasPos ? z : 0;
    }

    /** Clears a player's active vanilla container menu and bumps their invalidation sequence. */
    void onCloseContainer(ServerPlayer player) {
        if (player == null) {
            return;
        }
        settleReturnCarried(player, true);
        recordMenuClosed(player.getId());
    }

    /** Package-private core of {@link #onCloseContainer} and {@link #onPlayerDie}. */
    void recordMenuClosed(int playerId) {
        OpenMenuEntry e = getOrCreateOpenMenu(playerId);
        disarmReturnCarried(e);
        e.vanillaOpen = false;
        e.hasPos = false;
        e.containerId = 0;
        e.dim = 0;
        e.x = 0;
        e.y = 0;
        e.z = 0;
        e.screenToken = 0;
        e.menuSeq = nextMenuSeq(e.menuSeq);
    }

    /** Invalidates any tracked open menu when {@code player} dies. */
    void onPlayerDie(ServerPlayer player) {
        if (player == null) {
            return;
        }
        settleReturnCarried(player, true);
        recordMenuClosed(player.getId());
    }

    /** Clears the old player's tracked menu and invalidates the respawned player's menu state. */
    void onPlayerRespawn(ServerPlayer newPlayer, ServerPlayer oldPlayer) {
        if (oldPlayer != null) {
            settleReturnCarried(oldPlayer, false);
        }
        if (oldPlayer != null && (newPlayer == null || oldPlayer.getId() != newPlayer.getId())) {
            int oldId = oldPlayer.getId();
            openMenus.remove(oldId);
            if (pendingUseValid && pendingUsePlayerId == oldId) {
                endUseItemOn();
            }
        }
        if (newPlayer != null) {
            settleReturnCarried(newPlayer, true);
            recordMenuClosed(newPlayer.getId());
        }
    }

    private static long serverTick(ServerPlayer player) {
        MinecraftServer srv = player.level() != null ? player.level().getServer() : null;
        return srv != null ? Integer.toUnsignedLong(srv.getTickCount()) : 0L;
    }

    /** Remembers that the game of {@code player} can show mod screens. It may say so while they still join. */
    void onScreenClient(ServerPlayer player) {
        screenPeers.put(player.getUUID(), Long.MAX_VALUE);
    }

    /** Returns {@code true} only after {@code player}'s client explicitly confirmed Marrow screen support (excludes the post-join grace window). */
    boolean isConfirmedScreenClient(ServerPlayer player) {
        if (player == null) {
            return false;
        }
        return Long.valueOf(Long.MAX_VALUE).equals(screenPeers.get(player.getUUID()));
    }

    /** Whether the game of {@code player} can show mod screens, or joined so recently that it may still say so. */
    private boolean canShowScreens(ServerPlayer player) {
        Long until = screenPeers.get(player.getUUID());
        return until != null && !VersionPolicy.isHandshakeExpired(serverTick(player), until);
    }

    /** Strictly decodes one 32-byte {@link PlayerOpsCodec#SUB_SCREEN} command payload, or {@code null}. */
    static ScreenFrame decodeScreenCommand(int subFlags, byte[] payload, int offset, int length, int token) {
        int validMask = PlayerOpsCodec.SCREEN_SUBFLAG_OPEN | PlayerOpsCodec.SCREEN_SUBFLAG_PREARMED;
        boolean open = (subFlags & PlayerOpsCodec.SCREEN_SUBFLAG_OPEN) != 0;
        boolean prearmed = (subFlags & PlayerOpsCodec.SCREEN_SUBFLAG_PREARMED) != 0;
        if (payload == null || offset < 0 || length != PlayerOpsCodec.SCREEN_CMD_BYTES
            || offset > payload.length - length || (subFlags & ~validMask) != 0
            || (prearmed && !open)
            || PlayerOpsCodec.le16(payload, offset + 10) != 0) {
            return null;
        }
        int screenId = PlayerOpsCodec.le16(payload, offset + 8);
        int dim = PlayerOpsCodec.le32(payload, offset + 12);
        long pos64 = PlayerOpsCodec.le64(payload, offset + 16);
        long ownerModHash = PlayerOpsCodec.le64(payload, offset + 24);
        if (open ? screenId >= ScreenMetaCodec.BUILTIN_SCREEN_MIN
            : (screenId != 0 || dim != 0 || pos64 != 0L || ownerModHash != 0L)) {
            return null;
        }
        return new ScreenFrame(open, open ? token : 0, screenId, dim, pos64, ownerModHash);
    }

    /**
     * Consumes one queued pre-armed remote {@code SUB_SCREEN} open for {@code playerId}.
     * Returns the non-zero pre-armed token to send, or {@code 0} when superseded or already settled.
     */
    int consumePrearmedRemoteOpen(int playerId) {
        OpenMenuEntry e = openMenus.get(playerId);
        if (e == null) {
            return 0;
        }
        if (e.pendingPrearmedOpens > 0) {
            e.pendingPrearmedOpens--;
        }
        if (e.pendingPrearmedOpens > 0) {
            // A newer pre-armed open was queued later in the same hook; skip this superseded open.
            return 0;
        }
        int token = e.pendingRemoteToken;
        e.pendingRemoteToken = 0;
        return token;
    }

    /** Returns {@code true} when a newer pre-armed remote open is still waiting in {@code serverCmd}. */
    boolean hasPendingPrearmedOpen(int playerId) {
        OpenMenuEntry e = openMenus.get(playerId);
        return e != null && e.pendingPrearmedOpens > 0;
    }

    private boolean handleScreen(ServerPlayer sp, int subFlags, byte[] payload, int offset, int length) {
        ScreenFrame parsed = decodeScreenCommand(subFlags, payload, offset, length, 0);
        if (parsed == null) {
            return false;
        }
        int pid = sp.getId();
        boolean prearmed = (subFlags & PlayerOpsCodec.SCREEN_SUBFLAG_PREARMED) != 0;
        if (prearmed) {
            int token = consumePrearmedRemoteOpen(pid);
            if (token == 0) {
                return true;
            }
            if (sp.connection == null || !canShowScreens(sp)) {
                settleReturnCarried(sp, true);
                return true;
            }
            ScreenFrame frame = new ScreenFrame(
                true, token, parsed.screenId(), parsed.dim(), parsed.pos64(), parsed.ownerModHash()
            );
            sp.connection.send(new ClientboundCustomPayloadPacket(
                new MarrowPayload(MarrowPayload.typeFor(PackSyncCodec.CHANNEL_SCREEN), frame.encode())
            ));
            return true;
        }
        if (hasPendingPrearmedOpen(pid)) {
            // A later open_screen_ex(RETURN_CARRIED) in the same hook already superseded this command.
            return true;
        }
        settleReturnCarried(sp, true);
        if (sp.connection == null || !canShowScreens(sp)) {
            return true;
        }
        int token = parsed.open() ? recordScreenOpened(pid) : 0;
        if (!parsed.open()) {
            OpenMenuEntry e = openMenus.get(pid);
            if (e != null) {
                e.screenToken = 0;
            }
        }
        ScreenFrame frame = parsed.open()
            ? new ScreenFrame(true, token, parsed.screenId(), parsed.dim(), parsed.pos64(), parsed.ownerModHash())
            : parsed;
        sp.connection.send(new ClientboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(PackSyncCodec.CHANNEL_SCREEN), frame.encode())
        ));
        return true;
    }

    /** Remembers a plain (non-opted-in) mod screen sent to {@code playerId} and returns its non-zero token. */
    int recordScreenOpened(int playerId) {
        OpenMenuEntry e = getOrCreateOpenMenu(playerId);
        disarmReturnCarried(e);
        lastScreenToken = nextMenuSeq(lastScreenToken);
        e.screenToken = lastScreenToken;
        return lastScreenToken;
    }

    /**
     * Arms a settle-once return-carried virtual screen session for {@code playerId} and returns its
     * fresh non-zero token. Callers must settle any prior session and validate player state first.
     */
    int armReturnCarriedScreen(int playerId, boolean local, long ownerModHash) {
        OpenMenuEntry e = getOrCreateOpenMenu(playerId);
        disarmReturnCarried(e);
        lastScreenToken = nextMenuSeq(lastScreenToken);
        int token = lastScreenToken;
        e.screenToken = token;
        e.returnCarried = true;
        e.returnCarriedLocal = local;
        e.screenOwnerHash = ownerModHash;
        if (local) {
            e.pendingRemoteToken = 0;
            if (adapter != null) {
                adapter.armLocalServerScreen(playerId, token);
            }
        } else {
            e.pendingRemoteToken = token;
            e.pendingPrearmedOpens++;
        }
        return token;
    }

    /** Aborts a pre-armed remote session whose {@code SUB_SCREEN} push failed. */
    boolean abortPrearmedRemoteScreen(int playerId) {
        OpenMenuEntry e = openMenus.get(playerId);
        if (e == null) {
            return false;
        }
        if (e.pendingPrearmedOpens > 0) {
            e.pendingPrearmedOpens--;
        }
        return disarmReturnCarried(e);
    }

    /** Returns {@code true} when {@code playerId} currently has an armed return-carried virtual screen. */
    boolean isReturnCarriedArmed(int playerId) {
        OpenMenuEntry e = openMenus.get(playerId);
        return e != null && e.returnCarried;
    }

    /**
     * Clears {@code returnCarried} and {@code screenToken} (when armed) before any item return or drop.
     * Returns {@code true} iff a return-carried session was armed and should now be settled once.
     */
    private boolean disarmReturnCarried(OpenMenuEntry e) {
        if (e == null) {
            return false;
        }
        boolean was = e.returnCarried;
        boolean wasLocal = e.returnCarriedLocal;
        int tok = e.screenToken;
        e.returnCarried = false;
        e.returnCarriedLocal = false;
        e.screenOwnerHash = 0L;
        e.pendingRemoteToken = 0;
        if (was) {
            e.screenToken = 0;
        }
        if (wasLocal && tok != 0 && adapter != null) {
            adapter.clearLocalServerScreen(tok);
        }
        return was;
    }

    /**
     * Disarms {@code playerId}'s return-carried session if {@code ownerFilter == 0} or matches the
     * recorded owner hash. Returns {@code true} iff a session was disarmed.
     */
    boolean disarmReturnCarriedForOwner(int playerId, long ownerFilter) {
        OpenMenuEntry e = openMenus.get(playerId);
        if (e == null || !e.returnCarried) {
            return false;
        }
        if (ownerFilter != 0L && e.screenOwnerHash != ownerFilter) {
            return false;
        }
        return disarmReturnCarried(e);
    }

    /** Settles and disarms {@code player}'s opted-in virtual screen carried stack at most once. */
    void settleReturnCarried(ServerPlayer player, boolean sendPacket) {
        settleReturnCarried(player, 0L, sendPacket);
    }

    /** Settles and disarms {@code player}'s opted-in virtual screen when {@code ownerFilter} matches (or is 0). */
    void settleReturnCarried(ServerPlayer player, long ownerFilter, boolean sendPacket) {
        if (player == null) {
            return;
        }
        if (disarmReturnCarriedForOwner(player.getId(), ownerFilter) && adapter != null) {
            adapter.settleInventoryMenuCarried(player, sendPacket);
        }
    }

    /** Settles and disarms all opted-in virtual screens on {@code srv} (filtered by {@code ownerFilter} when non-zero). */
    void settleAllReturnCarried(MinecraftServer srv, long ownerFilter, boolean sendPacket) {
        if (openMenus.isEmpty()) {
            return;
        }
        if (srv != null && srv.getPlayerList() != null) {
            for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
                if (sp != null) {
                    settleReturnCarried(sp, ownerFilter, sendPacket);
                }
            }
        }
        for (OpenMenuEntry e : openMenus.values()) {
            if (e != null && e.returnCarried && (ownerFilter == 0L || e.screenOwnerHash == ownerFilter)) {
                disarmReturnCarried(e);
            }
        }
    }

    /**
     * Invalidates the mod screen of {@code playerId} once their game has closed it. A late answer about an
     * older screen changes nothing. Returns {@code true} when an opted-in return-carried session was disarmed.
     */
    boolean consumeScreenClosed(int playerId, int token) {
        OpenMenuEntry e = openMenus.get(playerId);
        if (e != null && token != 0 && e.screenToken == token) {
            boolean settle = disarmReturnCarried(e);
            e.screenToken = 0;
            e.menuSeq = nextMenuSeq(e.menuSeq);
            return settle;
        }
        return false;
    }

    /**
     * Invalidates the mod screen of {@code playerId} once their game has closed it. A late answer about an
     * older screen changes nothing.
     */
    void onScreenClosed(int playerId, int token) {
        consumeScreenClosed(playerId, token);
    }

    /** Invalidates {@code player}'s matching mod screen and settles its carried stack when opted in. */
    void onScreenClosed(ServerPlayer player, int token) {
        if (player == null) {
            return;
        }
        if (consumeScreenClosed(player.getId(), token) && adapter != null) {
            adapter.settleInventoryMenuCarried(player, true);
        }
    }

    /** Resolves {@code playerId} on {@code srv} (server thread) and closes/settles its matching mod screen. */
    void onScreenClosed(MinecraftServer srv, int playerId, int token) {
        ServerPlayer sp = findPlayerByMcId(srv, playerId);
        if (sp != null) {
            onScreenClosed(sp, token);
        } else {
            consumeScreenClosed(playerId, token);
        }
    }

    /**
     * Mirrors vanilla {@code 26.4.1} {@code AbstractContainerMenu.dropOrPlaceInInventory}: drops when
     * the player is removed for any reason other than {@code CHANGED_DIMENSION}, or has disconnected.
     */
    static boolean shouldDropCarriedOnClose(boolean isRemoved, boolean isChangedDimension, boolean hasDisconnected) {
        return (isRemoved && !isChangedDimension) || hasDisconnected;
    }

    /**
     * Pure request validator for {@link ServerPolicyCodec#SYNC_OP_SCREEN_RETURN_CARRIED}
     * ({@code action:u32, player_id:u32, owner_mod_hash:u64}).
     */
    static boolean isValidScreenReturnCarriedReq(int action, int playerId, long ownerModHash) {
        return switch (action) {
            case ServerPolicyCodec.SCREEN_RC_ACTION_SETTLE_PLAYER,
                 ServerPolicyCodec.SCREEN_RC_ACTION_ARM_LOCAL,
                 ServerPolicyCodec.SCREEN_RC_ACTION_ARM_REMOTE -> playerId != 0;
            case ServerPolicyCodec.SCREEN_RC_ACTION_ABORT_REMOTE -> playerId != 0 && ownerModHash == 0L;
            case ServerPolicyCodec.SCREEN_RC_ACTION_SETTLE_ALL -> playerId == 0;
            default -> false;
        };
    }

    /**
     * Synchronous handler for {@link ServerPolicyCodec#SYNC_OP_SCREEN_RETURN_CARRIED} (982).
     * {@code ARM_*} and {@code ABORT_REMOTE} require the server thread and fail closed otherwise;
     * {@code SETTLE_*} executes inline on the server thread or dispatches onto {@code srv.execute}
     * when triggered by an off-thread mod unload or pack swap.
     */
    static int hcScreenReturnCarried(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.SCREEN_RETURN_CARRIED_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int action = HostCallCodec.getLe32(in, 0);
        int playerId = HostCallCodec.getLe32(in, 4);
        long ownerModHash = HostCallCodec.getLe64(in, 8);
        if (!isValidScreenReturnCarriedReq(action, playerId, ownerModHash)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        if (ad == null || ad.isServerStoppingOrStopped()) {
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        MinecraftServer srv = ad.server();
        Mc264PlayerOps ops = ad.playerOps();
        if (srv == null || ops == null || srv.getPlayerList() == null) {
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        boolean isSettle = action == ServerPolicyCodec.SCREEN_RC_ACTION_SETTLE_PLAYER
            || action == ServerPolicyCodec.SCREEN_RC_ACTION_SETTLE_ALL;
        if (!srv.isSameThread()) {
            if (isSettle && srv.isRunning() && !srv.isStopped()) {
                srv.execute(() -> {
                    if (srv.isStopped()) {
                        return;
                    }
                    if (action == ServerPolicyCodec.SCREEN_RC_ACTION_SETTLE_ALL) {
                        ops.settleAllReturnCarried(srv, ownerModHash, true);
                    } else {
                        ServerPlayer sp = findPlayerByMcId(srv, playerId);
                        if (sp != null) {
                            ops.settleReturnCarried(sp, ownerModHash, true);
                        } else {
                            ops.disarmReturnCarriedForOwner(playerId, ownerModHash);
                        }
                    }
                });
                out[0] = 1;
            }
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        if (action == ServerPolicyCodec.SCREEN_RC_ACTION_SETTLE_ALL) {
            ops.settleAllReturnCarried(srv, ownerModHash, true);
            out[0] = 1;
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, playerId);
        if (action == ServerPolicyCodec.SCREEN_RC_ACTION_SETTLE_PLAYER) {
            if (sp != null) {
                ops.settleReturnCarried(sp, ownerModHash, true);
            } else {
                ops.disarmReturnCarriedForOwner(playerId, ownerModHash);
            }
            out[0] = 1;
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        if (action == ServerPolicyCodec.SCREEN_RC_ACTION_ABORT_REMOTE) {
            boolean was = ops.abortPrearmedRemoteScreen(playerId);
            if (was && sp != null) {
                ad.settleInventoryMenuCarried(sp, true);
            }
            out[0] = 1;
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        // ARM_LOCAL or ARM_REMOTE: settle any prior opted-in session first, then require an alive,
        // connected player backed by an empty inventoryMenu cursor before arming the new session.
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.hasDisconnected() || sp.connection == null) {
            if (sp != null) {
                ops.settleReturnCarried(sp, true);
            } else {
                ops.disarmReturnCarriedForOwner(playerId, 0L);
            }
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        boolean local = action == ServerPolicyCodec.SCREEN_RC_ACTION_ARM_LOCAL;
        ops.settleReturnCarried(sp, true);
        if (!local && !ops.canShowScreens(sp)) {
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        AbstractContainerMenu invMenu = sp.inventoryMenu;
        if (invMenu == null || sp.containerMenu != invMenu) {
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        ItemStack carried = invMenu.getCarried();
        if (carried != null && !carried.isEmpty()) {
            return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
        }
        ops.armReturnCarriedScreen(sp.getId(), local, ownerModHash);
        out[0] = 1;
        return ServerPolicyCodec.SCREEN_RETURN_CARRIED_RESP_BYTES;
    }

    /** Clears all tracked per-player open-menu entries across a world load. */
    void onWorldLoad() {
        gameRuleCaches.clear();
        openMenus.clear();
        playerSaves.clear();
        clearDeferredUseBlocks();
        clearDeferredBreakBlocks();
        endUseItemOn();
    }

    /** Strictly read-only, zero-allocation handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_OPEN_MENU}. */
    private int syncPlayerOpenMenu(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != PlayerOpsCodec.PLAYER_OPEN_MENU_REQ_BYTES
            || outCap < PlayerOpsCodec.PLAYER_OPEN_MENU_RESP_BYTES) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null || sp.isRemoved()) {
            return 0;
        }
        AbstractContainerMenu menu = sp.containerMenu;
        boolean liveVanilla = menu != null && menu != sp.inventoryMenu;
        int liveCid = liveVanilla ? (menu.containerId & 0xFFFF) : 0;
        int fallbackDim = (liveVanilla && sp.level() != null) ? Mc264Adapter.dimensionId(sp.level()) : 0;
        boolean screens = canShowScreens(sp);
        int n = encodeTrackedOpenMenu(sp.getId(), liveVanilla, liveCid, fallbackDim, !screens, out, outCap);
        if (n > 0 && screens) {
            out[0] |= (byte) PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_SCREENS;
        }
        return n;
    }

    /** Package-private read-only encoder shared with {@link #syncPlayerOpenMenu}. */
    int encodeTrackedOpenMenu(
        int playerId,
        boolean liveVanilla,
        int liveContainerId,
        int fallbackDim,
        byte[] out,
        int outCap
    ) {
        return encodeTrackedOpenMenu(playerId, liveVanilla, liveContainerId, fallbackDim, false, out, outCap);
    }

    /**
     * Package-private strictly read-only encoder. When {@code expireScreen} is {@code true} and a remote
     * mod-screen token is still recorded, reports the next sequence without mutating {@link OpenMenuEntry}
     * so {@link PlayerOpsCodec#SYNC_OP_PLAYER_OPEN_MENU} stays side-effect-free during Forecast/Coalesce.
     */
    int encodeTrackedOpenMenu(
        int playerId,
        boolean liveVanilla,
        int liveContainerId,
        int fallbackDim,
        boolean expireScreen,
        byte[] out,
        int outCap
    ) {
        OpenMenuEntry e = openMenus.get(playerId);
        int menuSeq = e != null ? e.menuSeq : 0;
        if (expireScreen && e != null && e.screenToken != 0) {
            menuSeq = nextMenuSeq(menuSeq);
        }
        if (!liveVanilla) {
            return PlayerOpsCodec.encodePlayerOpenMenu(out, 0, outCap, 0, 0, 0, menuSeq, 0, 0, 0, 0);
        }
        int cid = liveContainerId & 0xFFFF;
        if (e != null && e.vanillaOpen && e.containerId == cid) {
            int flags = PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN
                | (e.hasPos ? PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_HAS_POS : 0);
            return PlayerOpsCodec.encodePlayerOpenMenu(
                out, 0, outCap, flags, e.containerId, e.vanillaGen, menuSeq, e.dim, e.x, e.y, e.z
            );
        }
        return PlayerOpsCodec.encodePlayerOpenMenu(
            out, 0, outCap, PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN,
            cid, 1, menuSeq, fallbackDim, 0, 0, 0
        );
    }

    /** Clears all server-scoped state on server stop. */
    void onServerStop() {
        resetPublishedMeta();
        enderChestOwners.clear();
        enderChestRevs.clear();
        openMenus.clear();
        screenPeers.clear();
        playerSaves.clear();
        clearDeferredUseBlocks();
        clearDeferredBreakBlocks();
        endUseItemOn();
    }

    /** Clears static hooks when the adapter detaches. */
    void onDetach() {
        onServerStop();
        alwaysEatEffects = Collections.emptySet();
        preventTeleportEffects = Collections.emptySet();
    }

    /** Synchronizes change-tracked per-dimension {@code GameRules}, bounds, and Ender Chest revisions. */
    void syncServerMeta(MinecraftServer srv) {
        if (srv == null || !runtime.isWorldReadActive()) {
            return;
        }
        byte[] buf = ensureMetaScratch();
        seenDims.clear();
        DedicatedServer ded = srv instanceof DedicatedServer d ? d : null;
        boolean dedHasOps = ded != null && !ded.getPlayerList().getOps().isEmpty();
        int dedRadius = ded != null ? Math.max(0, ded.spawnProtectionRadius()) : 0;

        for (ServerLevel level : srv.getAllLevels()) {
            int dim = Mc264Adapter.dimensionId(level);
            seenDims.add(dim);
            syncDimGameRules(level, dim, buf);
            syncDimBounds(level, dim, dedHasOps, dedRadius, buf);
        }
        // Prune unloaded dimensions from local hash caches (WorldInfo remove already clears native side).
        gameRuleHashes.keySet().removeIf(d -> !seenDims.contains(d));
        gameRuleCaches.keySet().removeIf((int d) -> !seenDims.contains(d));
        dimBoundsHashes.keySet().removeIf(d -> !seenDims.contains(d));
        seenDims.clear();

        // Bind any newly respawned/joined ServerPlayer Ender Chest and publish dirty revisions.
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            long eid = Mc264Adapter.liveEntityId(sp.getId());
            PlayerEnderChestContainer ec = sp.getEnderChestInventory();
            if (ec == null) {
                continue;
            }
            Long prevOwner = enderChestOwners.get(ec);
            if (prevOwner == null || prevOwner.longValue() != eid) {
                enderChestOwners.put(ec, Long.valueOf(eid));
                long prevRev = enderChestRevs.get(eid);
                enderChestRevs.put(eid, prevRev <= 0L ? 1L : prevRev + 1L);
            }
            publishEnderChestRevIfDirty(eid);
        }
    }

    private void publishEnderChestRevIfDirty(long eid) {
        long rev = enderChestRevs.get(eid);
        if (rev <= 0L || publishedEnderChestRevs.get(eid) == rev) {
            return;
        }
        byte[] buf = ensureMetaScratch();
        int len = WorldMetaCodec.encodeEnderChestRev(buf, 0, eid, rev);
        if (len > 0 && runtime.publishWorldMetaRecord(buf, 0, len)) {
            publishedEnderChestRevs.put(eid, rev);
        }
    }

    private void syncDimGameRules(ServerLevel level, int dim, byte[] buf) {
        GameRules rules = level.getGameRules();
        if (rules == null) {
            return;
        }
        syncGameRules(rules, dim, buf, BuiltInRegistries.GAME_RULE.size(), null);
    }

    /**
     * Checks {@code rules} for {@code dim} using cached ordered rule descriptors, publishing
     * {@code WorldMetaCodec} batches only when the digest changes (or after a prior failed batch).
     * When {@code sink} is {@code null}, records go directly to {@link HostCoreRuntime#publishWorldMetaRecord}.
     */
    void syncGameRules(GameRules rules, int dim, byte[] buf, int regSize, MetaRecordSink sink) {
        CachedGameRules cached = gameRuleCaches.get(dim);
        if (cached == null || !cached.matches(rules, regSize, gameRuleRegGen)) {
            cached = describeGameRules(rules, regSize, gameRuleRegGen);
            gameRuleCaches.put(dim, cached);
        }
        long digest = cached.sampleAndDigest(rules);
        if (gameRuleHashes.containsKey(dim) && gameRuleHashes.get(dim) == digest) {
            return;
        }
        int total = cached.rules.length;
        int idx = 0;
        boolean first = true;
        boolean allOk = true;
        do {
            int n = Math.min(WorldMetaCodec.GAME_RULES_MAX_BATCH, total - idx);
            int flags = first ? WorldMetaCodec.GAME_RULES_FLAG_REPLACE : 0;
            WorldMetaCodec.encodeGameRulesHeader(buf, 0, dim, n, flags);
            for (int i = 0; i < n; i++) {
                int k = idx + i;
                WorldMetaCodec.encodeGameRuleEntry(
                    buf,
                    WorldMetaCodec.GAME_RULES_SET_HEADER_BYTES + i * WorldMetaCodec.GAME_RULE_ENTRY_BYTES,
                    cached.hashes[k],
                    cached.values[k],
                    cached.kinds[k]
                );
            }
            int len = WorldMetaCodec.GAME_RULES_SET_HEADER_BYTES + n * WorldMetaCodec.GAME_RULE_ENTRY_BYTES;
            boolean ok = sink != null
                ? sink.publish(buf, 0, len)
                : runtime.publishWorldMetaRecord(buf, 0, len);
            if (!ok) {
                allOk = false;
                break;
            }
            first = false;
            idx += n;
        } while (idx < total);
        if (allOk) {
            gameRuleHashes.put(dim, digest);
        }
    }

    private void syncDimBounds(ServerLevel level, int dim, boolean dedHasOps, int dedRadius, byte[] buf) {
        WorldBorder wb = level.getWorldBorder();
        if (wb == null) {
            return;
        }
        int flags = 0;
        int sx = 0;
        int sz = 0;
        int radius = 0;
        if (dedHasOps && dedRadius > 0) {
            LevelData.RespawnData rd = level.getRespawnData();
            if (rd != null && level.dimension() == rd.dimension()) {
                BlockPos sp = rd.pos();
                if (sp != null) {
                    flags = WorldMetaCodec.DIM_BOUNDS_FLAG_SPAWN_PROT_ACTIVE;
                    sx = sp.getX();
                    sz = sp.getZ();
                    radius = dedRadius;
                }
            }
        }
        int len = WorldMetaCodec.encodeDimBoundsSet(
            buf, 0, dim, flags,
            wb.getMinX(), wb.getMinZ(), wb.getMaxX(), wb.getMaxZ(),
            level.getMinY(), level.getHeight(),
            sx, sz, radius
        );
        if (len <= 0) {
            return;
        }
        long h = Xxh64.hash(buf, 0, len, 0L);
        if (dimBoundsHashes.containsKey(dim) && dimBoundsHashes.get(dim) == h) {
            return;
        }
        if (runtime.publishWorldMetaRecord(buf, 0, len)) {
            dimBoundsHashes.put(dim, h);
        }
    }

    private static ServerPlayer findPlayerByMcId(MinecraftServer srv, int mcId) {
        if (srv == null || mcId == 0) {
            return null;
        }
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp.getId() == mcId) {
                return sp;
            }
        }
        return null;
    }

    /** Executes one {@link HostAbi#CMD_PLAYER_OP} record on the server thread. */
    boolean handlePlayerOp(MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length) {
        if (srv == null || length < HostAbi.CMD_PLAYER_OP_MIN_BYTES) {
            return false;
        }
        int subOp = PlayerOpsCodec.le16(payload, offset);
        int subFlags = PlayerOpsCodec.le16(payload, offset + 2);
        int mcId = PlayerOpsCodec.le32(payload, offset + 4);
        if (subOp == PlayerOpsCodec.SUB_MESSAGE) {
            return handleMessage(srv, mcId, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SPAWN_XP_ORB) {
            return adapter.xpOrbBridge().handleSpawnXpOrb(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SPAWN_PARTICLE) {
            return adapter.entityInspect().handleSpawnParticle(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_DROP_ITEM_EX) {
            return adapter.entityInspect().handleDropItemEx(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_HEAL) {
            return adapter.entityInspect().handleEntityHeal(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_SET_FIRE) {
            return adapter.entityInspect().handleEntitySetFire(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_KNOCKBACK) {
            return adapter.entityInspect().handleEntityKnockback(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SPAWN_PROJECTILE) {
            return Mc264ThrownItem.handleSpawnProjectile(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_JIGSAW_POOL_ADD) {
            return Mc264WorldgenAdditions.handleJigsawPoolAdd(srv, payload, offset, length, Mc264Adapter.activeDiagnostics());
        }
        if (subOp == PlayerOpsCodec.SUB_SPAWN_ENTITY_NBT) {
            return Mc264WorldOps.handleSpawnEntityNbt(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SET_CONTAINER_LOOT_TABLE) {
            return Mc264EntityCombat.handleSetContainerLootTable(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SET_SPAWNER_ENTITY) {
            return Mc264SpawnerOps.handleSetSpawnerEntity(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_SET_SIGN_TEXT) {
            return Mc264SignOps.handleSetSignText(adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_EMIT_GAME_EVENT) {
            return Mc264EntityCombat.handleEmitGameEvent(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_SET_AABB) {
            return Mc264EntityCombat.handleEntitySetAabb(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_SET_PICK_ITEM) {
            return Mc264EntityCombat.handleEntitySetPickItem(srv, adapter, payload, offset, length);
        }
        if (subOp == PlayerOpsCodec.SUB_ENTITY_SET_INVULN_TIME) {
            return Mc264Projectiles.handleSetInvulnTime(srv, adapter, payload, offset, length);
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null) {
            // Player disconnected between hook emission and drain; treat as consumed.
            return true;
        }
        return switch (subOp) {
            case PlayerOpsCodec.SUB_SCREEN -> handleScreen(sp, subFlags, payload, offset, length);
            case PlayerOpsCodec.SUB_SET_ITEM_COOLDOWN ->
                Mc264WorldOps.handleSetItemCooldown(adapter, sp, payload, offset, length);
            case PlayerOpsCodec.SUB_PLAYER_RESET_ATTACK_STRENGTH -> {
                if (length != 8) yield false;
                sp.resetAttackStrengthTicker();
                yield true;
            }
            case PlayerOpsCodec.SUB_ADD_EXHAUSTION -> {
                if (length != 12) {
                    yield false;
                }
                float delta = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 8));
                if (Float.isFinite(delta) && delta > 0.0f) {
                    sp.causeFoodExhaustion(delta);
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_SET_FOOD -> {
                if (length != 20) {
                    yield false;
                }
                int mask = subFlags;
                if ((mask & ~PlayerOpsCodec.FOOD_MASK_ALL) != 0 || (mask & PlayerOpsCodec.FOOD_MASK_FIELDS) == 0) {
                    yield false;
                }
                int food = PlayerOpsCodec.le32(payload, offset + 8);
                float sat = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 12));
                float exh = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 16));
                boolean isAdd = (mask & PlayerOpsCodec.FOOD_MASK_ADD) != 0;
                FoodData fd = sp.getFoodData();
                int foodMax = Mc264ServerPolicy.effectiveFoodMax(sp);
                if ((mask & PlayerOpsCodec.FOOD_MASK_FOOD) != 0) {
                    long nf = isAdd ? ((long) fd.getFoodLevel() + food) : food;
                    if (isAdd || food >= 0) {
                        fd.setFoodLevel((int) Math.max(0L, Math.min((long) foodMax, nf)));
                    }
                }
                if ((mask & PlayerOpsCodec.FOOD_MASK_SATURATION) != 0 && Float.isFinite(sat)) {
                    if (isAdd) {
                        float cap = fd.getFoodLevel();
                        fd.setSaturation(Math.max(0.0f, Math.min(cap, fd.getSaturationLevel() + sat)));
                    } else if (sat >= 0.0f) {
                        fd.setSaturation(Math.min((float) foodMax, sat));
                    }
                }
                if ((mask & PlayerOpsCodec.FOOD_MASK_EXHAUSTION) != 0 && Float.isFinite(exh)) {
                    float next = isAdd ? (readExhaustion(fd) + exh) : exh;
                    if (isAdd || exh >= 0.0f) {
                        writeExhaustion(fd, next);
                    }
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_HEAL -> {
                if (length != 12) {
                    yield false;
                }
                float amount = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 8));
                if (Float.isFinite(amount) && amount > 0.0f) {
                    sp.heal(Math.min(amount, sp.getMaxHealth()));
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_SET_HEALTH -> {
                if (length != 12) {
                    yield false;
                }
                float health = Float.intBitsToFloat(PlayerOpsCodec.le32(payload, offset + 8));
                if (Float.isFinite(health) && health >= 0.0f) {
                    sp.setHealth(Math.min(health, sp.getMaxHealth()));
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_CLEAR_EFFECTS -> {
                if (length != 8) {
                    yield false;
                }
                sp.removeAllEffects();
                yield true;
            }
            case PlayerOpsCodec.SUB_CLEAR_FIRE -> {
                if (length != 8) {
                    yield false;
                }
                sp.clearFire();
                yield true;
            }
            case PlayerOpsCodec.SUB_SWING -> {
                if (length != 12) {
                    yield false;
                }
                int handCode = payload[offset + 8] & 0xFF;
                if (handCode > PlayerOpsCodec.HAND_OFF) {
                    yield false;
                }
                InteractionHand hand = handCode == PlayerOpsCodec.HAND_OFF
                    ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                ItemStack held = sp.getItemInHand(hand);
                SwingAnimation anim = held != null ? held.getInteractAnimation() : null;
                sp.swing(hand, anim != null ? anim : SwingAnimation.DEFAULT, true);
                yield true;
            }
            case PlayerOpsCodec.SUB_AWARD_STAT -> {
                if (length != 24) {
                    yield false;
                }
                int statType = payload[offset + 8] & 0xFF;
                int amount = PlayerOpsCodec.le32(payload, offset + 12);
                long targetHash = PlayerOpsCodec.le64(payload, offset + 16);
                if (amount > 0 && targetHash != 0L) {
                    awardStat(sp, adapter, statType, targetHash, amount);
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_GRANT_ADVANCEMENT -> {
                if (length < 12) {
                    yield false;
                }
                int advLen = PlayerOpsCodec.le16(payload, offset + 8);
                int critLen = PlayerOpsCodec.le16(payload, offset + 10);
                if (advLen == 0
                    || advLen > PlayerOpsCodec.ADVANCEMENT_STR_MAX_BYTES
                    || critLen > PlayerOpsCodec.ADVANCEMENT_STR_MAX_BYTES
                    || 12 + advLen + critLen != length) {
                    yield false;
                }
                String advId = new String(payload, offset + 12, advLen, StandardCharsets.UTF_8);
                String crit = critLen > 0
                    ? new String(payload, offset + 12 + advLen, critLen, StandardCharsets.UTF_8)
                    : "";
                Identifier ident = Identifier.tryParse(advId);
                if (ident == null) {
                    yield true;
                }
                AdvancementHolder holder = srv.getAdvancements().get(ident);
                if (holder == null) {
                    yield true;
                }
                if (crit.isEmpty()) {
                    AdvancementProgress prog = sp.getAdvancements().getOrStartProgress(holder);
                    if (!prog.isDone()) {
                        List<String> rem = new ArrayList<>();
                        for (String c : prog.getRemainingCriteria()) {
                            rem.add(c);
                        }
                        for (String c : rem) {
                            sp.getAdvancements().award(holder, c);
                        }
                    }
                } else {
                    sp.getAdvancements().award(holder, crit);
                }
                yield true;
            }
            case PlayerOpsCodec.SUB_TAKE_ENTITY ->
                adapter.xpOrbBridge().handleTakeEntity(srv, adapter, sp, payload, offset, length);
            case PlayerOpsCodec.SUB_SET_XP_DELAY ->
                adapter.xpOrbBridge().handleSetXpDelay(sp, payload, offset, length);
            case PlayerOpsCodec.SUB_ABSORB_XP_BATCH ->
                adapter.xpOrbBridge().handleAbsorbXpBatch(sp, adapter, payload, offset, length);
            default -> false;
        };
    }

    private boolean handleMessage(MinecraftServer srv, int mcId, byte[] payload, int offset, int length) {
        if (length < 12) {
            return false;
        }
        int kind = payload[offset + 8] & 0xFF;
        int fmt = payload[offset + 9] & 0xFF;
        int textLen = PlayerOpsCodec.le16(payload, offset + 10);
        if (textLen > PlayerOpsCodec.MSG_MAX_BYTES || 12 + textLen != length) {
            return false;
        }
        if (kind != HudBridgeCodec.MSG_KIND_SYSTEM && kind != HudBridgeCodec.MSG_KIND_ACTIONBAR) {
            return false;
        }
        String text = new String(payload, offset + 12, textLen, StandardCharsets.UTF_8);
        Component comp = buildComponent(srv, fmt, text);
        if (comp == null) {
            return true;
        }
        if (mcId == 0) {
            if (kind == HudBridgeCodec.MSG_KIND_SYSTEM) {
                srv.sendSystemMessage(comp);
            }
            return true;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null) {
            return true;
        }
        boolean overlay = kind == HudBridgeCodec.MSG_KIND_ACTIONBAR;
        sp.sendSystemMessage(comp, overlay);
        return true;
    }

    private Component buildComponent(MinecraftServer srv, int fmt, String text) {
        return switch (fmt) {
            case PlayerOpsCodec.MSG_FMT_LITERAL -> Component.literal(text);
            case PlayerOpsCodec.MSG_FMT_TRANSLATABLE -> Component.translatable(text);
            case PlayerOpsCodec.MSG_FMT_JSON -> parseServerMessageJsonComponent(
                srv.registryAccess().createSerializationContext(JsonOps.INSTANCE),
                text,
                runtime != null ? runtime.diagnostics() : null
            );
            default -> null;
        };
    }

    /** Maximum character length (including leading {@code '/'}) for server-message {@code run_command} click events. */
    static final int RUN_COMMAND_MAX_CHARS = 256;

    /**
     * Parses and validates a JSON text component for {@code WorldWrite.send_player_message} (and
     * {@code Net.send_system_message}, which shares {@link PlayerOpsCodec#SUB_MESSAGE}) with
     * {@code MSG_FLAG_JSON}. Allows the client click-event allowlist ({@code copy_to_clipboard},
     * {@code suggest_command}, {@code change_page}, and {@code http}/{@code https}
     * {@code open_url}) plus {@code run_command} (validated by {@link #isSafeRunCommand(String)}).
     * Rejects {@code open_file}, {@code custom}, {@code show_dialog}, and legacy
     * {@code clickEvent}. Never resolves {@code nbt}, {@code selector}, or {@code score} contents.
     *
     * <p>All other server JSON callers (entity custom names, chat rewrites, etc.) stay on
     * {@link #isSafeJsonComponent(JsonElement, int)} and reject every click event.
     */
    static Component parseServerMessageJsonComponent(DynamicOps<JsonElement> ops, String text, HostDiagRing diag) {
        final String rejectCode = "PLAYER_MSG_JSON_REJECTED";
        final String badCode = "PLAYER_MSG_JSON_BAD";
        if (text == null || text.isEmpty()) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: empty input");
            }
            return null;
        }
        if (!withinJsonNestingDepth(text, PlayerOpsCodec.JSON_COMPONENT_MAX_DEPTH)) {
            if (diag != null) {
                diag.warn(rejectCode, "Rejected JSON message exceeding depth limit");
            }
            return null;
        }
        final JsonElement elem;
        try {
            elem = StrictJsonParser.parse(text);
        } catch (JsonParseException e) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: " + e.getMessage());
            }
            return null;
        }
        if (elem == null || elem.isJsonNull()) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: null root");
            }
            return null;
        }
        if (!isSafeServerMessageJsonComponent(elem, 0, new int[1])) {
            if (diag != null) {
                diag.warn(rejectCode, "Rejected JSON player message with disallowed click_event or exceeding depth/node limit");
            }
            return null;
        }
        DynamicOps<JsonElement> effectiveOps = ops != null ? ops : JsonOps.INSTANCE;
        DataResult<Component> res = ComponentSerialization.CODEC.parse(effectiveOps, elem);
        Component comp = res.result().orElse(null);
        if (comp == null) {
            if (diag != null) {
                String reason = res.error().map(DataResult.Error::message).orElse("invalid component");
                diag.warn(badCode, "Malformed JSON message: " + reason);
            }
            return null;
        }
        if (!hasOnlySafeServerClickEvents(comp, 0, new int[1])) {
            if (diag != null) {
                diag.warn(rejectCode, "Rejected decoded JSON player message with disallowed click_event");
            }
            return null;
        }
        return comp;
    }

    /** Pre-codec validator for {@link #parseServerMessageJsonComponent}. */
    static boolean isSafeServerMessageJsonComponent(JsonElement elem) {
        return isSafeServerMessageJsonComponent(elem, 0, new int[1]);
    }

    private static boolean isSafeServerMessageJsonComponent(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes)) {
            return false;
        }
        if (elem == null || elem.isJsonNull() || elem.isJsonPrimitive()) {
            return true;
        }
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                if (!isSafeServerMessageJsonComponent(arr.get(i), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        if (elem.isJsonObject()) {
            JsonObject obj = elem.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                String k = entry.getKey();
                if ("clickEvent".equals(k)) {
                    return false;
                }
                if ("click_event".equals(k)) {
                    if (!isSafeServerClickEventJson(entry.getValue(), depth + 1, nodes)) {
                        return false;
                    }
                    continue;
                }
                if (!isSafeServerMessageJsonComponent(entry.getValue(), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean isSafeServerClickEventJson(JsonElement elem, int depth, int[] nodes) {
        if (elem != null && elem.isJsonObject()) {
            JsonObject obj = elem.getAsJsonObject();
            JsonElement actEl = obj.get("action");
            if (obj.size() == 2 && isJsonString(actEl) && "run_command".equals(actEl.getAsString())) {
                if (!enterJsonNode(depth, nodes) || !enterJsonNode(depth + 1, nodes) || !enterJsonNode(depth + 1, nodes)) {
                    return false;
                }
                JsonElement cmd = obj.get("command");
                return isJsonString(cmd) && isSafeRunCommand(cmd.getAsString());
            }
        }
        return isSafeClientClickEventJson(elem, depth, nodes);
    }

    /**
     * Validates a {@code run_command} string for server-sent player messages: requires a leading
     * {@code '/'}, at least one non-space character after {@code '/'}, length at most
     * {@link #RUN_COMMAND_MAX_CHARS}, and rejects NUL, C0/C1 controls, newlines, DEL, and
     * {@code '\u00a7'}. In Minecraft {@code 26.4.1}, {@code Screen.clickCommandAction} trims the
     * leading {@code '/'} and {@code ClientPacketListener.sendUnattendedCommand} prompts the
     * clicking player before sending any command with parse errors, signed arguments, or
     * {@code FLAG_RESTRICTED} permissions (anything disallowed under
     * {@code PermissionSet.NO_PERMISSIONS}).
     */
    static boolean isSafeRunCommand(String s) {
        if (s == null || s.length() < 2 || s.length() > RUN_COMMAND_MAX_CHARS) {
            return false;
        }
        if (s.charAt(0) != '/' || s.charAt(1) == ' ') {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u00a7' || c < ' ' || (c >= 0x7F && c <= 0x9F)) {
                return false;
            }
        }
        return true;
    }

    /** Post-codec defense-in-depth check for {@link #parseServerMessageJsonComponent}. */
    static boolean hasOnlySafeServerClickEvents(Component comp) {
        return hasOnlySafeServerClickEvents(comp, 0, new int[1]);
    }

    private static boolean hasOnlySafeServerClickEvents(Component comp, int depth, int[] nodes) {
        if (comp == null || !enterJsonNode(depth, nodes)) {
            return false;
        }
        Style style = comp.getStyle();
        if (style != null) {
            ClickEvent ce = style.getClickEvent();
            if (ce != null && !isSafeServerClickEvent(ce)) {
                return false;
            }
            HoverEvent he = style.getHoverEvent();
            if (he instanceof HoverEvent.ShowText st && !hasOnlySafeServerClickEvents(st.value(), depth + 1, nodes)) {
                return false;
            }
            if (he instanceof HoverEvent.ShowEntity se && se.entity() != null && se.entity().name.isPresent()
                && !hasOnlySafeServerClickEvents(se.entity().name.get(), depth + 1, nodes)) {
                return false;
            }
        }
        if (comp.getContents() instanceof TranslatableContents tc) {
            for (Object arg : tc.getArgs()) {
                if (arg instanceof Component c && !hasOnlySafeServerClickEvents(c, depth + 1, nodes)) {
                    return false;
                }
            }
        }
        for (Component sib : comp.getSiblings()) {
            if (!hasOnlySafeServerClickEvents(sib, depth + 1, nodes)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeServerClickEvent(ClickEvent ce) {
        if (ce instanceof ClickEvent.RunCommand rc) {
            return isSafeRunCommand(rc.command());
        }
        return isSafeClientClickEvent(ce);
    }
    /**
     * Parses and validates a strictly local client-only JSON text component for
     * {@code Ui.add_client_message(..., kind | MSG_FLAG_JSON)}. Never resolves
     * {@code nbt}, {@code selector}, or {@code score} contents.
     */
    static Component parseClientJsonComponent(DynamicOps<JsonElement> ops, String text, HostDiagRing diag) {
        return parseJsonComponent(ops, text, true, diag, "CMD_LOCAL_MSG_JSON_REJECTED", "CMD_LOCAL_MSG_JSON_BAD");
    }

    /**
     * Parses and validates a strict RFC 8259 JSON text component for
     * {@code WorldWrite.entity_set_custom_name(..., ENTITY_NAME_FLAG_JSON)}.
     *
     * <p>Combines the server {@code MSG_FLAG_JSON} rule (rejects all {@code click_event} and
     * {@code clickEvent} entries anywhere in the tree) with the strict content allowlist
     * ({@code text}, {@code translatable}, and {@code keybind} only; {@code nbt}, {@code selector},
     * {@code score}, {@code object}, and legacy {@code hoverEvent} rejected), rejects raw and
     * escaped {@code U+0000} NUL characters, never resolves contents, and enforces
     * {@link PlayerOpsCodec#JSON_COMPONENT_MAX_DEPTH}, {@link PlayerOpsCodec#JSON_COMPONENT_MAX_NODES},
     * and {@link com.marrow.hostcore.CombatEntityCodec#ENTITY_NAME_MAX_BYTES} on rendered plain text.
     */
    static Component parseEntityNameJsonComponent(DynamicOps<JsonElement> ops, String text, HostDiagRing diag) {
        if (text == null || text.isEmpty() || text.indexOf('\0') >= 0) {
            if (diag != null) {
                diag.warn("ENTITY_NAME_JSON_BAD", "Malformed entity custom name JSON: empty or contains NUL");
            }
            return null;
        }
        if (!withinJsonNestingDepth(text, PlayerOpsCodec.JSON_COMPONENT_MAX_DEPTH)) {
            if (diag != null) {
                diag.warn("ENTITY_NAME_JSON_REJECTED", "Rejected entity custom name JSON exceeding depth limit");
            }
            return null;
        }
        final JsonElement elem;
        try {
            elem = StrictJsonParser.parse(text);
        } catch (JsonParseException e) {
            if (diag != null) {
                diag.warn("ENTITY_NAME_JSON_BAD", "Malformed entity custom name JSON: " + e.getMessage());
            }
            return null;
        }
        if (elem == null || elem.isJsonNull() || !isSafeJsonComponent(elem, 0, new int[1]) || hasJsonNul(elem)) {
            if (diag != null) {
                diag.warn(
                    "ENTITY_NAME_JSON_REJECTED",
                    "Rejected entity custom name JSON with click_event, NUL, or exceeding depth/node limit"
                );
            }
            return null;
        }
        Component comp = parseJsonComponent(
            ops, text, true, diag, "ENTITY_NAME_JSON_REJECTED", "ENTITY_NAME_JSON_BAD"
        );
        if (comp == null || hasClickEvent(comp, 0, new int[1])) {
            if (comp != null && diag != null) {
                diag.warn("ENTITY_NAME_JSON_REJECTED", "Rejected decoded entity custom name JSON with click_event");
            }
            return null;
        }
        int maxPlain = com.marrow.hostcore.CombatEntityCodec.ENTITY_NAME_MAX_BYTES;
        String plain = comp.getString(maxPlain + 1);
        if (plain != null && (plain.indexOf('\0') >= 0
            || plain.length() > maxPlain
            || plain.getBytes(StandardCharsets.UTF_8).length > maxPlain)) {
            if (diag != null) {
                diag.warn("ENTITY_NAME_JSON_REJECTED", "Rejected entity custom name JSON exceeding plain-text bound or containing NUL");
            }
            return null;
        }
        return comp;
    }

    private static boolean hasJsonNul(JsonElement elem) {
        if (elem == null || elem.isJsonNull()) {
            return false;
        }
        if (elem.isJsonPrimitive()) {
            JsonPrimitive p = elem.getAsJsonPrimitive();
            return p.isString() && p.getAsString().indexOf('\0') >= 0;
        }
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                if (hasJsonNul(arr.get(i))) {
                    return true;
                }
            }
            return false;
        }
        if (elem.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : elem.getAsJsonObject().entrySet()) {
                if (entry.getKey().indexOf('\0') >= 0 || hasJsonNul(entry.getValue())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean hasClickEvent(Component comp, int depth, int[] nodes) {
        if (comp == null) {
            return false;
        }
        if (!enterJsonNode(depth, nodes)) {
            return true;
        }
        Style style = comp.getStyle();
        if (style != null) {
            if (style.getClickEvent() != null) {
                return true;
            }
            HoverEvent he = style.getHoverEvent();
            if (he instanceof HoverEvent.ShowText st && hasClickEvent(st.value(), depth + 1, nodes)) {
                return true;
            }
            if (he instanceof HoverEvent.ShowEntity se && se.entity() != null
                && se.entity().name.isPresent()
                && hasClickEvent(se.entity().name.get(), depth + 1, nodes)) {
                return true;
            }
        }
        if (comp.getContents() instanceof TranslatableContents tc) {
            for (Object arg : tc.getArgs()) {
                if (arg instanceof Component c && hasClickEvent(c, depth + 1, nodes)) {
                    return true;
                }
            }
        }
        for (Component sib : comp.getSiblings()) {
            if (hasClickEvent(sib, depth + 1, nodes)) {
                return true;
            }
        }
        return false;
    }

    /**
     * Shared strict RFC 8259 JSON text component parser for server {@code MSG_FLAG_JSON}
     * ({@code allowClientClicks == false}, all click events rejected) and local client
     * {@code Ui.add_client_message} ({@code allowClientClicks == true}, allowlisted click events
     * and {@code text}/{@code translatable}/{@code keybind} contents only).
     */
    static Component parseJsonComponent(
        DynamicOps<JsonElement> ops,
        String text,
        boolean allowClientClicks,
        HostDiagRing diag,
        String rejectCode,
        String badCode
    ) {
        if (text == null || text.isEmpty()) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: empty input");
            }
            return null;
        }
        if (!withinJsonNestingDepth(text, PlayerOpsCodec.JSON_COMPONENT_MAX_DEPTH)) {
            if (diag != null) {
                diag.warn(rejectCode, "Rejected JSON message exceeding depth limit");
            }
            return null;
        }
        final JsonElement elem;
        try {
            elem = StrictJsonParser.parse(text);
        } catch (JsonParseException e) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: " + e.getMessage());
            }
            return null;
        }
        if (elem == null || elem.isJsonNull()) {
            if (diag != null) {
                diag.warn(badCode, "Malformed JSON message: null root");
            }
            return null;
        }
        int[] nodes = new int[1];
        boolean safe = allowClientClicks
            ? isSafeClientJsonComponent(elem, 0, nodes)
            : isSafeJsonComponent(elem, 0, nodes);
        if (!safe) {
            if (diag != null) {
                diag.warn(
                    rejectCode,
                    allowClientClicks
                        ? "Rejected local JSON client message with disallowed click_event/content or exceeding limits"
                        : "Rejected JSON player message containing click_event or exceeding depth/node limit"
                );
            }
            return null;
        }
        DynamicOps<JsonElement> effectiveOps = ops != null ? ops : JsonOps.INSTANCE;
        DataResult<Component> res = ComponentSerialization.CODEC.parse(effectiveOps, elem);
        Component comp = res.result().orElse(null);
        if (comp == null) {
            if (diag != null) {
                String reason = res.error().map(DataResult.Error::message).orElse("invalid component");
                diag.warn(badCode, "Malformed JSON message: " + reason);
            }
            return null;
        }
        if (allowClientClicks && !isSafeClientComponent(comp, 0, new int[1])) {
            if (diag != null) {
                diag.warn(rejectCode, "Rejected decoded local JSON client message with disallowed click_event/content");
            }
            return null;
        }
        return comp;
    }

    /**
     * Linear, zero-allocation bracket-depth pre-scan preventing {@link StackOverflowError} inside
     * Gson on deeply nested input. Allows {@code maxDepth + 1} open containers because the root
     * container sits at depth {@code 0}; exact depth is enforced on the parsed tree.
     */
    static boolean withinJsonNestingDepth(String text, int maxDepth) {
        if (text == null || maxDepth < 0) {
            return false;
        }
        int limit = maxDepth + 1;
        int open = 0;
        boolean inString = false;
        boolean escaped = false;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char c = text.charAt(i);
            if (inString) {
                if (escaped) {
                    escaped = false;
                } else if (c == '\\') {
                    escaped = true;
                } else if (c == '"') {
                    inString = false;
                }
                continue;
            }
            if (c == '"') {
                inString = true;
            } else if (c == '{' || c == '[') {
                open++;
                if (open > limit) {
                    return false;
                }
            } else if ((c == '}' || c == ']') && open > 0) {
                open--;
            }
        }
        return true;
    }

    private static boolean enterJsonNode(int depth, int[] nodes) {
        if (depth > PlayerOpsCodec.JSON_COMPONENT_MAX_DEPTH || nodes[0] >= PlayerOpsCodec.JSON_COMPONENT_MAX_NODES) {
            return false;
        }
        nodes[0]++;
        return true;
    }

    /** Rejects server JSON components with {@code click_event}/{@code clickEvent} or excessive depth/node count. */
    static boolean isSafeJsonComponent(JsonElement elem, int depth) {
        return isSafeJsonComponent(elem, depth, new int[1]);
    }

    private static boolean isSafeJsonComponent(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes)) {
            return false;
        }
        if (elem == null || elem.isJsonNull() || elem.isJsonPrimitive()) {
            return true;
        }
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                if (!isSafeJsonComponent(arr.get(i), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        if (elem.isJsonObject()) {
            JsonObject obj = elem.getAsJsonObject();
            for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
                String k = entry.getKey();
                if ("click_event".equals(k) || "clickEvent".equals(k)) {
                    return false;
                }
                if (!isSafeJsonComponent(entry.getValue(), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    /**
     * Pre-codec validator for local client JSON text components. Enforces depth/node bounds,
     * restricts component contents to {@code text}/{@code translatable}/{@code keybind} (before
     * {@code ComponentSerialization.CODEC} can compile {@code nbt}/{@code selector}/{@code score}),
     * and enforces the recursive {@code click_event} allowlist across the entire JSON tree.
     */
    static boolean isSafeClientJsonComponent(JsonElement elem) {
        return isSafeClientJsonComponent(elem, 0, new int[1]);
    }

    private static boolean isSafeClientJsonComponent(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes) || elem == null || elem.isJsonNull()) {
            return false;
        }
        if (elem.isJsonPrimitive()) {
            return elem.getAsJsonPrimitive().isString();
        }
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            if (arr.isEmpty()) {
                return false;
            }
            for (int i = 0; i < arr.size(); i++) {
                if (!isSafeClientJsonComponent(arr.get(i), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        if (!elem.isJsonObject()) {
            return false;
        }
        JsonObject obj = elem.getAsJsonObject();
        String explicitType = null;
        boolean hasText = false;
        boolean hasTranslate = false;
        boolean hasKeybind = false;
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            String k = entry.getKey();
            JsonElement v = entry.getValue();
            switch (k) {
                case "clickEvent", "hoverEvent", "nbt", "selector", "score", "object" -> {
                    return false;
                }
                case "type" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    explicitType = v.getAsString();
                    if (!"text".equals(explicitType)
                        && !"translatable".equals(explicitType)
                        && !"keybind".equals(explicitType)) {
                        return false;
                    }
                }
                case "text" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    hasText = true;
                }
                case "translate" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    hasTranslate = true;
                }
                case "keybind" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    hasKeybind = true;
                }
                case "fallback", "insertion" -> {
                    if (!isJsonString(v) || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                }
                case "with" -> {
                    if (v == null || !v.isJsonArray() || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    JsonArray arr = v.getAsJsonArray();
                    for (int i = 0; i < arr.size(); i++) {
                        JsonElement el = arr.get(i);
                        if (el == null || el.isJsonNull()) {
                            return false;
                        }
                        if (el.isJsonPrimitive()) {
                            if (!enterJsonNode(depth + 2, nodes)) {
                                return false;
                            }
                        } else if (!isSafeClientJsonComponent(el, depth + 2, nodes)) {
                            return false;
                        }
                    }
                }
                case "extra" -> {
                    if (v == null || !v.isJsonArray() || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    JsonArray arr = v.getAsJsonArray();
                    if (arr.isEmpty()) {
                        return false;
                    }
                    for (int i = 0; i < arr.size(); i++) {
                        if (!isSafeClientJsonComponent(arr.get(i), depth + 2, nodes)) {
                            return false;
                        }
                    }
                }
                case "click_event" -> {
                    if (!isSafeClientClickEventJson(v, depth + 1, nodes)) {
                        return false;
                    }
                }
                case "hover_event" -> {
                    if (!isSafeClientHoverEventJson(v, depth + 1, nodes)) {
                        return false;
                    }
                }
                default -> {
                    if (!isSafeClientJsonAny(v, depth + 1, nodes)) {
                        return false;
                    }
                }
            }
        }
        if (explicitType != null) {
            return switch (explicitType) {
                case "text" -> hasText;
                case "translatable" -> hasTranslate;
                case "keybind" -> hasKeybind;
                default -> false;
            };
        }
        return hasText || hasTranslate || hasKeybind;
    }

    private static boolean isSafeClientJsonAny(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes)) {
            return false;
        }
        if (elem == null || elem.isJsonNull() || elem.isJsonPrimitive()) {
            return true;
        }
        if (elem.isJsonArray()) {
            JsonArray arr = elem.getAsJsonArray();
            for (int i = 0; i < arr.size(); i++) {
                if (!isSafeClientJsonAny(arr.get(i), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        if (elem.isJsonObject()) {
            for (Map.Entry<String, JsonElement> entry : elem.getAsJsonObject().entrySet()) {
                String k = entry.getKey();
                if ("clickEvent".equals(k)) {
                    return false;
                }
                if ("click_event".equals(k)) {
                    if (!isSafeClientClickEventJson(entry.getValue(), depth + 1, nodes)) {
                        return false;
                    }
                } else if (!isSafeClientJsonAny(entry.getValue(), depth + 1, nodes)) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    private static boolean isSafeClientClickEventJson(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes) || elem == null || !elem.isJsonObject()) {
            return false;
        }
        JsonObject obj = elem.getAsJsonObject();
        if (obj.size() != 2) {
            return false;
        }
        JsonElement actEl = obj.get("action");
        if (!isJsonString(actEl) || !enterJsonNode(depth + 1, nodes) || !enterJsonNode(depth + 1, nodes)) {
            return false;
        }
        return switch (actEl.getAsString()) {
            case "copy_to_clipboard" -> isJsonString(obj.get("value"));
            case "suggest_command" -> {
                JsonElement cmd = obj.get("command");
                yield isJsonString(cmd) && isAllowedChatString(cmd.getAsString());
            }
            case "open_url" -> {
                JsonElement url = obj.get("url");
                yield isJsonString(url) && isSafeClientHttpUrl(url.getAsString());
            }
            case "change_page" -> isPositiveJsonInt(obj.get("page"));
            default -> false;
        };
    }

    private static boolean isSafeClientHoverEventJson(JsonElement elem, int depth, int[] nodes) {
        if (!enterJsonNode(depth, nodes) || elem == null || !elem.isJsonObject()) {
            return false;
        }
        JsonObject obj = elem.getAsJsonObject();
        JsonElement actEl = obj.get("action");
        if (!isJsonString(actEl)) {
            return false;
        }
        String action = actEl.getAsString();
        boolean hasValue = false;
        boolean hasId = false;
        boolean hasUuid = false;
        boolean hasName = false;
        boolean hasCount = false;
        boolean hasComponents = false;
        for (Map.Entry<String, JsonElement> entry : obj.entrySet()) {
            String k = entry.getKey();
            JsonElement v = entry.getValue();
            switch (k) {
                case "action" -> {
                    if (!enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                }
                case "value" -> {
                    if (!isSafeClientJsonComponent(v, depth + 1, nodes)) {
                        return false;
                    }
                    hasValue = true;
                }
                case "name" -> {
                    if (!isSafeClientJsonComponent(v, depth + 1, nodes)) {
                        return false;
                    }
                    hasName = true;
                }
                case "id" -> {
                    if (!isJsonString(v) || v.getAsString().isEmpty() || !enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    hasId = true;
                }
                case "uuid" -> {
                    if (!enterJsonNode(depth + 1, nodes)) {
                        return false;
                    }
                    if (isJsonString(v)) {
                        if (v.getAsString().isEmpty()) {
                            return false;
                        }
                    } else if (v != null && v.isJsonArray()) {
                        JsonArray arr = v.getAsJsonArray();
                        if (arr.size() != 4) {
                            return false;
                        }
                        for (int i = 0; i < 4; i++) {
                            if (!enterJsonNode(depth + 2, nodes) || !isJsonInt32(arr.get(i))) {
                                return false;
                            }
                        }
                    } else {
                        return false;
                    }
                    hasUuid = true;
                }
                case "count" -> {
                    if (!enterJsonNode(depth + 1, nodes) || !isPositiveJsonInt(v)) {
                        return false;
                    }
                    hasCount = true;
                }
                case "components" -> {
                    if (v == null || !v.isJsonObject() || !isSafeClientJsonAny(v, depth + 1, nodes)) {
                        return false;
                    }
                    hasComponents = true;
                }
                default -> {
                    return false;
                }
            }
        }
        return switch (action) {
            case "show_text" -> hasValue && !hasId && !hasUuid && !hasName && !hasCount && !hasComponents;
            case "show_entity" -> hasId && hasUuid && !hasValue && !hasCount && !hasComponents;
            case "show_item" -> hasId && !hasValue && !hasUuid && !hasName;
            default -> false;
        };
    }

    /**
     * Post-codec validator for a decoded local client {@link Component} tree (defense in depth).
     * Allows only {@link PlainTextContents}, {@link TranslatableContents}, and
     * {@link KeybindContents}, and only {@link ClickEvent.CopyToClipboard},
     * {@link ClickEvent.SuggestCommand}, {@link ClickEvent.ChangePage}, and {@code http}/{@code https}
     * {@link ClickEvent.OpenUrl}.
     */
    static boolean isSafeClientComponent(Component comp) {
        return isSafeClientComponent(comp, 0, new int[1]);
    }

    private static boolean isSafeClientComponent(Component comp, int depth, int[] nodes) {
        if (comp == null || !enterJsonNode(depth, nodes)) {
            return false;
        }
        Style style = comp.getStyle();
        if (style != null) {
            ClickEvent ce = style.getClickEvent();
            if (ce != null && !isSafeClientClickEvent(ce)) {
                return false;
            }
            HoverEvent he = style.getHoverEvent();
            if (he != null) {
                boolean hoverOk = switch (he) {
                    case HoverEvent.ShowText st -> isSafeClientComponent(st.value(), depth + 1, nodes);
                    case HoverEvent.ShowEntity se -> se.entity() != null
                        && (se.entity().name.isEmpty()
                            || isSafeClientComponent(se.entity().name.get(), depth + 1, nodes));
                    case HoverEvent.ShowItem _ -> true;
                    default -> false;
                };
                if (!hoverOk) {
                    return false;
                }
            }
        }
        ComponentContents contents = comp.getContents();
        if (contents instanceof PlainTextContents || contents instanceof KeybindContents) {
            // Safe, local-only contents.
        } else if (contents instanceof TranslatableContents tc) {
            for (Object arg : tc.getArgs()) {
                if (arg instanceof Component c) {
                    if (!isSafeClientComponent(c, depth + 1, nodes)) {
                        return false;
                    }
                } else if (!enterJsonNode(depth + 1, nodes)) {
                    return false;
                }
            }
        } else {
            return false;
        }
        for (Component sib : comp.getSiblings()) {
            if (!isSafeClientComponent(sib, depth + 1, nodes)) {
                return false;
            }
        }
        return true;
    }

    private static boolean isSafeClientClickEvent(ClickEvent ce) {
        return switch (ce) {
            case ClickEvent.CopyToClipboard c -> c.value() != null;
            case ClickEvent.SuggestCommand sc -> sc.command() != null && isAllowedChatString(sc.command());
            case ClickEvent.ChangePage cp -> cp.page() > 0;
            case ClickEvent.OpenUrl ou -> ou.uri() != null && isSafeClientHttpUrl(ou.uri().toString());
            default -> false;
        };
    }

    static boolean isSafeClientHttpUrl(String raw) {
        URI uri = ScreenMetaCodec.parseSafeConfirmUri(raw);
        if (uri == null || uri.getScheme() == null) {
            return false;
        }
        String scheme = uri.getScheme().toLowerCase(Locale.ROOT);
        return "http".equals(scheme) || "https".equals(scheme);
    }

    private static boolean isJsonString(JsonElement el) {
        return el != null && el.isJsonPrimitive() && el.getAsJsonPrimitive().isString();
    }

    private static boolean isAllowedChatString(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '\u00a7' || c < ' ' || c == 127) {
                return false;
            }
        }
        return true;
    }

    private static boolean isPositiveJsonInt(JsonElement el) {
        if (el == null || !el.isJsonPrimitive()) {
            return false;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isNumber()) {
            return false;
        }
        String raw = p.getAsString();
        if (raw.isEmpty() || raw.length() > 10 || raw.charAt(0) == '0') {
            return false;
        }
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        long v = Long.parseLong(raw);
        return v >= 1L && v <= Integer.MAX_VALUE;
    }

    private static boolean isJsonInt32(JsonElement el) {
        if (el == null || !el.isJsonPrimitive()) {
            return false;
        }
        JsonPrimitive p = el.getAsJsonPrimitive();
        if (!p.isNumber()) {
            return false;
        }
        String raw = p.getAsString();
        int i = (!raw.isEmpty() && raw.charAt(0) == '-') ? 1 : 0;
        if (i >= raw.length() || raw.length() - i > 10) {
            return false;
        }
        for (int j = i; j < raw.length(); j++) {
            char c = raw.charAt(j);
            if (c < '0' || c > '9') {
                return false;
            }
        }
        long v = Long.parseLong(raw);
        return v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE;
    }

    Stat<?> resolveStat(Mc264Adapter adapter, int statType, long targetHash) {
        if (targetHash == 0L) {
            return null;
        }
        return switch (statType) {
            case PlayerOpsCodec.STAT_BLOCK_MINED -> {
                Block b = resolveBlockByHash(targetHash);
                yield (b != null && b != Blocks.AIR) ? Stats.BLOCK_MINED.get(b) : null;
            }
            case PlayerOpsCodec.STAT_ITEM_USED,
                 PlayerOpsCodec.STAT_ITEM_CRAFTED,
                 PlayerOpsCodec.STAT_ITEM_BROKEN,
                 PlayerOpsCodec.STAT_ITEM_PICKED_UP,
                 PlayerOpsCodec.STAT_ITEM_DROPPED -> {
                if (adapter == null) {
                    yield null;
                }
                Item item = adapter.resolveItemByHash(targetHash);
                if (item == null || item == Items.AIR) {
                    yield null;
                }
                yield switch (statType) {
                    case PlayerOpsCodec.STAT_ITEM_USED -> Stats.ITEM_USED.get(item);
                    case PlayerOpsCodec.STAT_ITEM_CRAFTED -> Stats.ITEM_CRAFTED.get(item);
                    case PlayerOpsCodec.STAT_ITEM_BROKEN -> Stats.ITEM_BROKEN.get(item);
                    case PlayerOpsCodec.STAT_ITEM_PICKED_UP -> Stats.ITEM_PICKED_UP.get(item);
                    case PlayerOpsCodec.STAT_ITEM_DROPPED -> Stats.ITEM_DROPPED.get(item);
                    default -> null;
                };
            }
            case PlayerOpsCodec.STAT_CUSTOM -> {
                Identifier id = resolveCustomStatByHash(targetHash);
                yield id != null ? Stats.CUSTOM.get(id) : null;
            }
            case PlayerOpsCodec.STAT_ENTITY_KILLED,
                 PlayerOpsCodec.STAT_ENTITY_KILLED_BY -> {
                net.minecraft.world.entity.EntityType<?> type = Mc264SpawnHooks.resolveEntityTypeByHash(targetHash);
                if (type == null) {
                    yield null;
                }
                yield statType == PlayerOpsCodec.STAT_ENTITY_KILLED
                    ? Stats.ENTITY_KILLED.get(type)
                    : Stats.ENTITY_KILLED_BY.get(type);
            }
            default -> null;
        };
    }

    /** Reads a server player's statistic value, returning {@code 0} when unknown or invalid. */
    int readStat(ServerPlayer sp, Mc264Adapter adapter, int statType, long targetHash) {
        if (sp == null || sp.getStats() == null) {
            return 0;
        }
        Stat<?> stat = resolveStat(adapter, statType, targetHash);
        return stat != null ? sp.getStats().getValue(stat) : 0;
    }

    private void awardStat(ServerPlayer sp, Mc264Adapter adapter, int statType, long targetHash, int amount) {
        Stat<?> stat = resolveStat(adapter, statType, targetHash);
        if (stat != null) {
            sp.awardStat(stat, amount);
        }
    }

    private Block resolveBlockByHash(long hash) {
        int size = BuiltInRegistries.BLOCK.size();
        if (size != cachedBlockRegSize) {
            blocksByHash.clear();
            for (Identifier key : BuiltInRegistries.BLOCK.keySet()) {
                blocksByHash.put(Xxh64.hash(key.toString()), BuiltInRegistries.BLOCK.getValue(key));
            }
            cachedBlockRegSize = size;
        }
        return blocksByHash.get(hash);
    }

    private Identifier resolveCustomStatByHash(long hash) {
        int size = BuiltInRegistries.CUSTOM_STAT.size();
        if (size != cachedCustomStatRegSize) {
            customStatsByHash.clear();
            for (Identifier key : BuiltInRegistries.CUSTOM_STAT.keySet()) {
                Identifier val = BuiltInRegistries.CUSTOM_STAT.getValue(key);
                if (val != null) {
                    customStatsByHash.put(Xxh64.hash(key.toString()), val);
                }
            }
            cachedCustomStatRegSize = size;
        }
        return customStatsByHash.get(hash);
    }

    /** Dispatches a synchronous host upcall from native code (server thread, plus client-safe reads). */
    int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (op == PlayerOpsCodec.SYNC_OP_PLAYER_TEAM) {
            return Mc264Teams.handleSyncCall(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_ENTITY_EYE_HEIGHT) {
            return Mc264EntityInspect.syncEntityEyeHeight(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_ENTITY_BLOCK_STATE) {
            return Mc264EntityInspect.syncEntityBlockState(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_VILLAGER_INFO) {
            return Mc264EntityInspect.syncVillagerInfo(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERTING) {
            return Mc264EntityInspect.syncZombieVillagerConverting(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_ENTITY_POSE_INFO) {
            return Mc264EntityInspect.syncEntityPoseInfo(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_WEATHER_STATE) {
            return Mc264EntityInspect.syncCopperGolemWeatherState(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_MANNEQUIN_DESCRIPTION) {
            return Mc264EntityInspect.syncMannequinDescription(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_WORLD_BORDER) {
            return Mc264WorldOps.syncWorldBorder(srv, adapter, in, inLen, out, outCap);
        }
        if (op == PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN) {
            return Mc264WorldOps.syncPlayerItemCooldown(srv, adapter, in, inLen, out, outCap);
        }
        if (srv == null || !srv.isSameThread()) {
            return -1;
        }
        return switch (op) {
            case PlayerOpsCodec.SYNC_OP_DAMAGE_PLAYER_ITEM ->
                syncDamagePlayerItem(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENDER_CHEST_SLOTS ->
                syncEnderChestSlots(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_OPEN_MENU ->
                syncPlayerOpenMenu(srv, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE ->
                syncPlayerSetGameMode(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK ->
                syncPlayerUseBlock(srv, adapter, this, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_SAVE ->
                syncPlayerSave(srv, adapter, this, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_PLACE_FROM_SLOT ->
                syncPlayerPlaceFromSlot(srv, adapter, this, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN ->
                syncPlayerRespawn(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_VILLAGER_RESTOCK ->
                Mc264EntityInspect.syncVillagerRestock(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ZOMBIE_VILLAGER_CONVERSION_TICKS ->
                Mc264EntityInspect.syncZombieVillagerConversionTicks(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_COPPER_GOLEM_IS_WAXED ->
                Mc264EntityInspect.syncCopperGolemIsWaxed(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS_EX ->
                Mc264EntityInspect.syncEntityEffectsEx(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_DROP_TIMER ->
                Mc264EntityInspect.syncEntityDropTimer(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_XP_ORB_GET,
                 PlayerOpsCodec.SYNC_OP_XP_ORB_SET,
                 PlayerOpsCodec.SYNC_OP_ENTITY_DATA_GET,
                 PlayerOpsCodec.SYNC_OP_ENTITY_DATA_SET ->
                adapter.xpOrbBridge().handleSyncCall(srv, adapter, op, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ENTITY_DETAILS,
                 PlayerOpsCodec.SYNC_OP_ENTITY_EFFECTS,
                 PlayerOpsCodec.SYNC_OP_ENTITY_DISPLAY_NAME,
                 PlayerOpsCodec.SYNC_OP_USERNAME_FOR_UUID,
                 PlayerOpsCodec.SYNC_OP_BLOCK_SOUNDS,
                 PlayerOpsCodec.SYNC_OP_ENTITY_ITEM_TAKE,
                 PlayerOpsCodec.SYNC_OP_BEEHIVE_INFO,
                 PlayerOpsCodec.SYNC_OP_ENTITY_ANGER,
                 PlayerOpsCodec.SYNC_OP_BEE_INFO,
                 PlayerOpsCodec.SYNC_OP_ENTITY_MOVE_TO,
                 PlayerOpsCodec.SYNC_OP_ENTITY_STOP_NAV,
                 PlayerOpsCodec.SYNC_OP_ENTITY_LOOK_AT,
                 PlayerOpsCodec.SYNC_OP_ENTITY_SET_ANGER ->
                adapter.entityInspect().handleSyncCall(srv, adapter, op, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_DEATH_EVENT_TEXT,
                 PlayerOpsCodec.SYNC_OP_COMPONENT_INTERN_SNBT,
                 PlayerOpsCodec.SYNC_OP_ITEM_SET_RUNTIME_PROPS,
                 PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META,
                 PlayerOpsCodec.SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS,
                 PlayerOpsCodec.SYNC_OP_BLOCK_SET_SHAPE_OVERRIDE,
                 PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU,
                 PlayerOpsCodec.SYNC_OP_COMPONENT_SET_CONTAINER,
                 PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT ->
                Mc264WorldOps.handleSyncCall(srv, adapter, op, in, inLen, out, outCap);
            default -> -1;
        };
    }

    /** Maps a {@code GAME_MODE_*} wire code ({@code 0..3}) to {@link GameType}, or {@code null} if invalid. */
    static GameType gameTypeForCode(int mode) {
        return switch (mode) {
            case PlayerInvSync.GAME_MODE_SURVIVAL -> GameType.SURVIVAL;
            case PlayerInvSync.GAME_MODE_CREATIVE -> GameType.CREATIVE;
            case PlayerInvSync.GAME_MODE_ADVENTURE -> GameType.ADVENTURE;
            case PlayerInvSync.GAME_MODE_SPECTATOR -> GameType.SPECTATOR;
            default -> null;
        };
    }

    /**
     * Applies {@code target} to a live, connected {@link ServerPlayer}. Returns {@code true}
     * idempotently when the player is already in {@code target} without sending duplicate packets,
     * and {@code false} for null, removed, synthetic, or disconnected players.
     */
    static boolean applyPlayerSetGameMode(ServerPlayer sp, GameType target) {
        if (sp == null || target == null || sp.isRemoved() || sp.gameMode == null
            || sp.connection == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return false;
        }
        if (sp.gameMode.getGameModeForPlayer() == target) {
            return true;
        }
        return sp.setGameMode(target);
    }

    /** Synchronous server-thread handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_SET_GAME_MODE}. */
    static int syncPlayerSetGameMode(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.PLAYER_SET_GAME_MODE_REQ_BYTES || in.length < inLen
            || out == null || outCap < PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            out[0] = 0;
            return PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int rawMode = in[4] & 0xFF;
        GameType target = gameTypeForCode(rawMode);
        if (target == null || srv.getPlayerList() == null) {
            out[0] = 0;
            return PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        GameType before = (sp != null && sp.gameMode != null) ? sp.gameMode.getGameModeForPlayer() : null;
        boolean ok = applyPlayerSetGameMode(sp, target);
        if (ok && before != target) {
            adapter.publishServerPlayerVitals(sp);
        }
        out[0] = (byte) (ok ? 1 : 0);
        return PlayerOpsCodec.PLAYER_SET_GAME_MODE_RESP_BYTES;
    }

    /** Maps a {@code FACE_*} wire code ({@code 0..5}) to {@link Direction}, or {@code null} if invalid. */
    static Direction directionForFace(int face) {
        return switch (face) {
            case 0 -> Direction.DOWN;
            case 1 -> Direction.UP;
            case 2 -> Direction.NORTH;
            case 3 -> Direction.SOUTH;
            case 4 -> Direction.WEST;
            case 5 -> Direction.EAST;
            default -> null;
        };
    }

    /** Builds a {@link BlockHitResult} at the exact center of {@code dir} on {@code pos}. */
    static BlockHitResult faceCenterHit(BlockPos pos, Direction dir) {
        Vec3 loc = new Vec3(
            pos.getX() + 0.5d + dir.getStepX() * 0.5d,
            pos.getY() + 0.5d + dir.getStepY() * 0.5d,
            pos.getZ() + 0.5d + dir.getStepZ() * 0.5d
        );
        return new BlockHitResult(loc, dir, pos, false);
    }

    /** Returns the active fallback {@code player_use_block} depth when no {@link HostCoreRuntime} is attached. */
    static int localUseBlockDepth() {
        return LOCAL_USE_BLOCK_DEPTH.get()[0];
    }

    /**
     * Runs {@code action} inside the bounded {@link PlayerOpsCodec#PLAYER_USE_BLOCK_MAX_DEPTH}
     * re-entrancy guard while saving and restoring any outer scoped {@code useItemOn} menu-position
     * hint on {@code ops}. Returns {@code false} without invoking {@code action} on depth overflow.
     */
    static boolean runGuardedPlayerUseBlock(HostCoreRuntime rt, Mc264PlayerOps ops, BooleanSupplier action) {
        if (action == null) {
            return false;
        }
        if (rt != null) {
            if (!rt.tryEnterPlayerUseBlock()) {
                return false;
            }
        } else {
            int[] slot = LOCAL_USE_BLOCK_DEPTH.get();
            if (slot[0] >= PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH) {
                return false;
            }
            slot[0]++;
        }
        boolean prevValid = false;
        int prevPid = 0;
        int prevDim = 0;
        int prevX = 0;
        int prevY = 0;
        int prevZ = 0;
        if (ops != null) {
            prevValid = ops.pendingUseValid;
            prevPid = ops.pendingUsePlayerId;
            prevDim = ops.pendingUseDim;
            prevX = ops.pendingUseX;
            prevY = ops.pendingUseY;
            prevZ = ops.pendingUseZ;
        }
        try {
            return action.getAsBoolean();
        } finally {
            if (ops != null) {
                ops.pendingUseValid = prevValid;
                ops.pendingUsePlayerId = prevPid;
                ops.pendingUseDim = prevDim;
                ops.pendingUseX = prevX;
                ops.pendingUseY = prevY;
                ops.pendingUseZ = prevZ;
            }
            if (rt != null) {
                rt.exitPlayerUseBlock();
            } else {
                int[] slot = LOCAL_USE_BLOCK_DEPTH.get();
                if (slot[0] > 0) {
                    slot[0]--;
                }
            }
        }
    }

    /**
     * Uses the loaded block at {@code pos} on {@code dir} for {@code sp} via
     * {@code ServerPlayerGameMode.useItemOn} with {@link ItemStack#EMPTY} and
     * {@link InteractionHand#MAIN_HAND}.
     *
     * <p>Passing {@link ItemStack#EMPTY} prevents {@code ItemStack.useOn} (no held block placement
     * or tool use), while vanilla {@code useItemOn} still reads the player's real hands for
     * {@code isSecondaryUseActive()}, {@code BlockState.useItemOn}, and container locks
     * ({@code LockCode.canUnlock}). Spectators may open {@code MenuProvider}s without modifying
     * blocks, matching vanilla, while spectator {@link Portal} right-click teleportation is refused
     * so a synchronous host call never triggers a cross-dimension chunk load.
     */
    static boolean applyPlayerUseBlock(
        HostCoreRuntime rt,
        Mc264PlayerOps ops,
        ServerPlayer sp,
        ServerLevel sl,
        BlockPos pos,
        Direction dir
    ) {
        if (sp == null || sl == null || pos == null || dir == null
            || sp.isRemoved() || !sp.isAlive() || sp.gameMode == null
            || sp.connection == null || sp.hasDisconnected()
            || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return false;
        }
        if (sp.level() != sl) {
            return false;
        }
        if (!sl.isInWorldBounds(pos)
            || !sl.getWorldBorder().isWithinBounds(pos)
            || !sl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        if (!sl.mayInteract(sp, pos)) {
            return false;
        }
        if (!sp.isWithinBlockInteractionRange(pos, ServerPlayer.BLOCK_INTERACTION_DISTANCE_VERIFICATION_BUFFER)) {
            return false;
        }
        if (sp.isSpectator()) {
            BlockState state = sl.getBlockState(pos);
            if (state.getBlock() instanceof Portal && state.getMenuProvider(sl, pos) == null) {
                return false;
            }
        }
        return runGuardedPlayerUseBlock(rt, ops, () -> {
            BlockHitResult hit = faceCenterHit(pos, dir);
            InteractionResult res = sp.gameMode.useItemOn(sp, sl, ItemStack.EMPTY, InteractionHand.MAIN_HAND, hit);
            return res != null && res.consumesAction();
        });
    }

    /**
     * Bounded, server-thread-only coalescing and rate-limiting queue for
     * {@link PlayerOpsCodec#SYNC_OP_PLAYER_SAVE}.
     *
     * <p>Multiple requests for the same player UUID within one tick or within the per-player
     * cooldown window collapse into one pending entry in FIFO order. At most {@code maxPerTick}
     * players are written per {@link #drain} call, and each player is written at most once per
     * {@code cooldownNs} using wrap-safe {@link System#nanoTime()} subtraction.
     */
    static final class PlayerSaveQueue {
        private final long cooldownNs;
        private final int maxPerTick;
        private final int maxPending;
        private final int maxTracked;
        private final LinkedHashSet<UUID> pending = new LinkedHashSet<>();
        private final LinkedHashMap<UUID, Long> lastSavedNanos = new LinkedHashMap<>(16, 0.75f, true);
        private boolean flushing;

        PlayerSaveQueue(long cooldownNs, int maxPerTick, int maxPending, int maxTracked) {
            this.cooldownNs = cooldownNs;
            this.maxPerTick = maxPerTick;
            this.maxPending = maxPending;
            this.maxTracked = maxTracked;
        }

        boolean enqueue(UUID uuid) {
            if (uuid == null || flushing) {
                return false;
            }
            if (pending.contains(uuid)) {
                return true;
            }
            if (pending.size() >= maxPending) {
                return false;
            }
            pending.add(uuid);
            return true;
        }

        boolean removePending(UUID uuid) {
            if (uuid == null || flushing) {
                return false;
            }
            return pending.remove(uuid);
        }

        boolean isEmpty() {
            return pending.isEmpty();
        }

        boolean isFlushing() {
            return flushing;
        }

        int pendingCount() {
            return pending.size();
        }

        int trackedCount() {
            return lastSavedNanos.size();
        }

        void recordSaved(UUID uuid, long nowNanos) {
            if (uuid == null) {
                return;
            }
            lastSavedNanos.put(uuid, Long.valueOf(nowNanos));
            while (lastSavedNanos.size() > maxTracked) {
                Iterator<UUID> eldest = lastSavedNanos.keySet().iterator();
                if (!eldest.hasNext()) {
                    break;
                }
                eldest.next();
                eldest.remove();
            }
        }

        int drain(long nowNanos, Predicate<UUID> saver, Runnable afterAnySaved) {
            if (flushing || pending.isEmpty() || saver == null) {
                return 0;
            }
            flushing = true;
            int saved = 0;
            try {
                Iterator<UUID> it = pending.iterator();
                while (it.hasNext() && saved < maxPerTick) {
                    UUID uuid = it.next();
                    Long last = lastSavedNanos.get(uuid);
                    if (last != null && (nowNanos - last.longValue()) < cooldownNs) {
                        continue;
                    }
                    it.remove();
                    if (saver.test(uuid)) {
                        recordSaved(uuid, nowNanos);
                        saved++;
                    }
                }
                if (saved > 0 && afterAnySaved != null) {
                    afterAnySaved.run();
                }
            } finally {
                flushing = false;
            }
            return saved;
        }

        void clear() {
            if (!flushing) {
                pending.clear();
            }
            lastSavedNanos.clear();
        }
    }

    /**
     * Returns {@code true} when {@code sp} is a connected, non-removed, non-synthetic
     * {@link ServerPlayer} eligible for {@link PlayerOpsCodec#SYNC_OP_PLAYER_SAVE}.
     * Dead players who are not yet removed (for example during {@code ServerPlayer.die}) stay
     * eligible so death-storage mods can save the emptied inventory alongside their blob.
     */
    static boolean isSaveablePlayer(ServerPlayer sp) {
        return sp != null
            && !sp.isRemoved()
            && sp.connection != null
            && !sp.hasDisconnected()
            && !Mc264FakePlayer.isSyntheticPlayer(sp)
            && sp.getUUID() != null;
    }

    /**
     * Synchronous server-thread handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_SAVE}.
     * Validates the server and target player and queues a coalesced save for the end of the server
     * tick so queued {@code serverCmd} inventory edits apply first and no native lock is held
     * while {@code PlayerList.save} and the dirty mod-blob flush run.
     */
    static int syncPlayerSave(
        MinecraftServer srv,
        Mc264Adapter adapter,
        Mc264PlayerOps ops,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.PLAYER_SAVE_REQ_BYTES || in.length < inLen
            || out == null || outCap < PlayerOpsCodec.PLAYER_SAVE_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_SAVE_RESP_BYTES) {
            return -1;
        }
        out[0] = 0;
        if (srv == null || !srv.isSameThread() || adapter == null || ops == null
            || adapter.isServerStoppingOrStopped() || srv.isStopped() || !srv.isRunning()
            || srv.isCurrentlySaving() || ops.playerSaves.isFlushing()
            || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            return PlayerOpsCodec.PLAYER_SAVE_RESP_BYTES;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        PlayerList pl = srv.getPlayerList();
        if (mcId == 0 || !(pl instanceof PlayerListAccess)) {
            return PlayerOpsCodec.PLAYER_SAVE_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (!isSaveablePlayer(sp)) {
            return PlayerOpsCodec.PLAYER_SAVE_RESP_BYTES;
        }
        out[0] = (byte) (ops.playerSaves.enqueue(sp.getUUID()) ? 1 : 0);
        return PlayerOpsCodec.PLAYER_SAVE_RESP_BYTES;
    }

    /**
     * Flushes eligible queued {@link PlayerOpsCodec#SYNC_OP_PLAYER_SAVE} players at the end of a
     * server tick, immediately followed by {@link HostCoreRuntime#flushDirtySaveBlobs()} when at
     * least one player was saved. Returns the number of players written.
     */
    int flushPendingPlayerSaves(MinecraftServer srv, Mc264Adapter adapter) {
        if (playerSaves.isEmpty()) {
            return 0;
        }
        return flushPendingPlayerSaves(srv, adapter, System.nanoTime(), this::flushDirtySaveBlobs);
    }

    /** Package-private overload with injectable monotonic clock and blob-flush callback for tests. */
    int flushPendingPlayerSaves(MinecraftServer srv, Mc264Adapter adapter, long nowNanos, Runnable afterAnySaved) {
        if (playerSaves.isEmpty() || playerSaves.isFlushing()
            || srv == null || !srv.isSameThread()
            || (adapter != null && adapter.isServerStoppingOrStopped())
            || srv.isStopped() || !srv.isRunning() || srv.isCurrentlySaving()
            || Mc264WorldBackup.isSavePaused()) {
            return 0;
        }
        if (runtime != null && (runtime.isInNativeDispatch() || runtime.isInHostCall())) {
            return 0;
        }
        PlayerList pl = srv.getPlayerList();
        if (!(pl instanceof PlayerListAccess acc)) {
            playerSaves.clear();
            return 0;
        }
        return playerSaves.drain(nowNanos, uuid -> {
            ServerPlayer sp = pl.getPlayer(uuid);
            if (!isSaveablePlayer(sp)) {
                return false;
            }
            try {
                acc.marrow$save(sp);
                return true;
            } catch (RuntimeException e) {
                playerSaves.recordSaved(uuid, nowNanos);
                if (runtime != null) {
                    runtime.diagnostics().warn(
                        "PLAYER_SAVE_FAIL",
                        "Failed to save player " + uuid + ": " + e.getMessage()
                    );
                }
                return false;
            }
        }, afterAnySaved);
    }

    private void flushDirtySaveBlobs() {
        if (runtime != null) {
            runtime.flushDirtySaveBlobs();
        }
    }

    /** Returns the number of distinct players currently queued for {@code WorldWrite.player_save}. */
    int pendingPlayerSaveCount() {
        return playerSaves.pendingCount();
    }

    /** Package-private enqueue hook for lifecycle tests without a full {@link MinecraftServer}. */
    boolean enqueuePlayerSaveForTest(UUID uuid) {
        return playerSaves.enqueue(uuid);
    }

    /** UUID-keyed pending entry for {@code WorldWrite.player_use_block_later} and {@code player_use_item_on_later}. */
    record DeferredUseBlock(
        UUID playerUuid, int dim, int x, int y, int z, int face, int parentDepth, boolean itemOnly, int hand
    ) {}

    /**
     * Bounded, server-thread-only FIFO queue for deferred {@code WorldWrite.player_use_block_later}
     * requests. Entries are keyed by player {@link UUID} so disconnect and respawn never retain a
     * stale {@link ServerPlayer} or {@link ServerLevel} reference.
     */
    static final class DeferredUseBlockQueue {
        private final int maxPending;
        private final ArrayDeque<DeferredUseBlock> pending = new ArrayDeque<>();
        private boolean draining;

        DeferredUseBlockQueue(int maxPending) {
            this.maxPending = Math.max(1, maxPending);
        }

        boolean enqueue(UUID playerUuid, int dim, int x, int y, int z, int face, int parentDepth) {
            return enqueue(playerUuid, dim, x, y, z, face, parentDepth, false, PlayerOpsCodec.HAND_MAIN);
        }

        boolean enqueue(
            UUID playerUuid, int dim, int x, int y, int z, int face, int parentDepth, boolean itemOnly, int hand
        ) {
            if (playerUuid == null
                || !PlayerOpsCodec.isValidBlockFace(face)
                || (hand != PlayerOpsCodec.HAND_MAIN && hand != PlayerOpsCodec.HAND_OFF)
                || (!itemOnly && hand != PlayerOpsCodec.HAND_MAIN)
                || parentDepth < 0
                || parentDepth >= PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH
                || pending.size() >= maxPending) {
                return false;
            }
            pending.addLast(new DeferredUseBlock(playerUuid, dim, x, y, z, face, parentDepth, itemOnly, hand));
            return true;
        }

        DeferredUseBlock poll() {
            return pending.pollFirst();
        }

        int removeForPlayer(UUID playerUuid) {
            if (playerUuid == null || pending.isEmpty()) {
                return 0;
            }
            int removed = 0;
            Iterator<DeferredUseBlock> it = pending.iterator();
            while (it.hasNext()) {
                if (playerUuid.equals(it.next().playerUuid())) {
                    it.remove();
                    removed++;
                }
            }
            return removed;
        }

        void clear() {
            pending.clear();
        }

        int pendingCount() {
            return pending.size();
        }

        boolean isEmpty() {
            return pending.isEmpty();
        }

        boolean isDraining() {
            return draining;
        }

        void setDraining(boolean draining) {
            this.draining = draining;
        }
    }

    /** Returns the calling thread's active {@code player_use_block} chain depth. */
    static int currentUseBlockDepth(HostCoreRuntime rt) {
        return rt != null ? rt.playerUseBlockDepth() : LOCAL_USE_BLOCK_DEPTH.get()[0];
    }

    /**
     * Runs {@code action} with the calling thread's {@code player_use_block} depth temporarily set
     * to {@code parentDepth} ({@code 0..PLAYER_USE_BLOCK_MAX_DEPTH - 1}), restoring the previous
     * depth in {@code finally}.
     */
    static boolean runAtParentUseBlockDepth(HostCoreRuntime rt, int parentDepth, BooleanSupplier action) {
        if (action == null || parentDepth < 0 || parentDepth >= PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH) {
            return false;
        }
        if (rt != null) {
            return rt.runAtPlayerUseBlockParentDepth(parentDepth, action);
        }
        int[] slot = LOCAL_USE_BLOCK_DEPTH.get();
        int prev = slot[0];
        slot[0] = parentDepth;
        try {
            return action.getAsBoolean();
        } finally {
            slot[0] = prev;
        }
    }

    /**
     * Validates player, dimension, non-spectator game mode, world bounds/build height, world border,
     * loaded chunk ({@link ServerChunkCache#getChunkNow}, never loading chunks), spawn protection,
     * and reach for {@code WorldWrite.player_use_block_later}. Called at both enqueue and drain.
     */
    static boolean canUseBlockDeferred(ServerPlayer sp, ServerLevel sl, BlockPos pos, Direction dir) {
        if (sp == null || sl == null || pos == null || dir == null
            || sp.getUUID() == null
            || sp.isRemoved() || !sp.isAlive() || sp.gameMode == null
            || sp.connection == null || sp.hasDisconnected()
            || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return false;
        }
        GameType gt = sp.gameMode.getGameModeForPlayer();
        if (sp.isSpectator() || gt == null || gt == GameType.SPECTATOR) {
            return false;
        }
        if (sp.level() != sl) {
            return false;
        }
        ServerChunkCache cs = sl.getChunkSource();
        if (cs == null
            || !sl.isInWorldBounds(pos)
            || !sl.getWorldBorder().isWithinBounds(pos)
            || cs.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
            return false;
        }
        if (!sl.mayInteract(sp, pos)) {
            return false;
        }
        return sp.isWithinBlockInteractionRange(pos, ServerPlayer.BLOCK_INTERACTION_DISTANCE_VERIFICATION_BUFFER);
    }

    /** Returns the number of queued {@code WorldWrite.player_use_block_later} requests. */
    int pendingDeferredUseBlockCount() {
        return deferredUses.pendingCount();
    }

    /** Clears all queued {@code WorldWrite.player_use_block_later} requests. */
    void clearDeferredUseBlocks() {
        deferredUses.clear();
        deferredUseDrainScheduled = false;
    }

    /** Returns {@code true} when {@code sp}'s held stack in {@code hand} is non-empty and not on cooldown. */
    static boolean isHeldItemReadyForUseOn(ServerPlayer sp, InteractionHand hand) {
        if (sp == null || hand == null) {
            return false;
        }
        ItemStack stack = sp.getItemInHand(hand);
        if (stack == null || stack.isEmpty()) {
            return false;
        }
        return sp.getCooldowns() == null || !sp.getCooldowns().isOnCooldown(stack);
    }

    /**
     * Uses the item held in {@code sp}'s {@code hand} on {@code pos} ({@code dir}) while skipping
     * {@code BlockState.useItemOn} and {@code BlockState.useWithoutItem}. Fires {@code .BlockInteract}
     * first so claim/protection mods can veto, then mirrors the item-use tail of vanilla
     * {@code ServerPlayerGameMode.useItemOn} (including creative-mode stack-count preservation,
     * {@code heldItemTransformedTo}, {@code CriteriaTriggers.ITEM_USED_ON_BLOCK}, and inventory/menu
     * sync). {@code ItemStack.useOn} enforces adventure-mode {@code canPlaceOnBlockInAdventureMode}
     * and naturally fires {@code .BlockPlace} for {@code BlockItem}.
     */
    static boolean applyPlayerUseItemOn(
        HostCoreRuntime rt,
        Mc264PlayerOps ops,
        ServerPlayer sp,
        ServerLevel sl,
        BlockPos pos,
        Direction dir,
        InteractionHand hand
    ) {
        if (hand == null || !canUseBlockDeferred(sp, sl, pos, dir)) {
            return false;
        }
        BlockState state = sl.getBlockState(pos);
        if (state == null || !state.getBlock().isEnabled(sl.enabledFeatures())) {
            return false;
        }
        if (!isHeldItemReadyForUseOn(sp, hand)) {
            return false;
        }
        return runGuardedPlayerUseBlock(rt, ops, () -> {
            ItemStack initial = sp.getItemInHand(hand);
            if (initial == null || initial.isEmpty()
                || (sp.getCooldowns() != null && sp.getCooldowns().isOnCooldown(initial))) {
                return false;
            }
            BlockHitResult hit = faceCenterHit(pos, dir);
            GameType gt = sp.gameMode.getGameModeForPlayer();
            InteractionResult pre = Mc264Adapter.onBeforeUseItemOnForItemOnly(sp, sl, initial, hand, hit, gt);
            if (pre != null) {
                return false;
            }
            try {
                if (!canUseBlockDeferred(sp, sl, pos, dir)) {
                    return false;
                }
                ItemStack cur = sp.getItemInHand(hand);
                if (cur == null || cur.isEmpty()
                    || (sp.getCooldowns() != null && sp.getCooldowns().isOnCooldown(cur))) {
                    return false;
                }
                BlockState curState = sl.getBlockState(pos);
                if (curState == null || !curState.getBlock().isEnabled(sl.enabledFeatures())) {
                    return false;
                }
                ItemStack beforeCopy = cur.copy();
                UseOnContext ctx = new UseOnContext(sp, hand, hit);
                InteractionResult res;
                if (sp.hasInfiniteMaterials()) {
                    int prevCount = cur.getCount();
                    res = cur.useOn(ctx);
                    cur.setCount(prevCount);
                } else {
                    res = cur.useOn(ctx);
                    if (res instanceof InteractionResult.Success success) {
                        ItemStack transformed = success.heldItemTransformedTo();
                        if (transformed == null) {
                            transformed = sp.getItemInHand(hand);
                        }
                        if (transformed != cur) {
                            sp.setItemInHand(hand, transformed);
                        }
                    }
                }
                if (res != null && res.consumesAction()) {
                    CriteriaTriggers.ITEM_USED_ON_BLOCK.trigger(sp, pos, beforeCopy);
                    if (sp.getInventory() != null) {
                        sp.getInventory().setChanged();
                    }
                    if (sp.inventoryMenu != null) {
                        sp.inventoryMenu.broadcastChanges();
                    }
                    if (sp.containerMenu != null && sp.containerMenu != sp.inventoryMenu) {
                        sp.containerMenu.broadcastChanges();
                    }
                    return true;
                }
                return false;
            } finally {
                Mc264Adapter.onAfterUseItemOn();
            }
        });
    }

    boolean enqueuePlayerUseBlock(
        MinecraftServer srv,
        Mc264Adapter adapter,
        ServerPlayer sp,
        ServerLevel sl,
        int dim,
        BlockPos pos,
        Direction dir,
        boolean itemOnly,
        int handCode
    ) {
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            return false;
        }
        if (handCode != PlayerOpsCodec.HAND_MAIN && handCode != PlayerOpsCodec.HAND_OFF) {
            return false;
        }
        if (!itemOnly && handCode != PlayerOpsCodec.HAND_MAIN) {
            return false;
        }
        HostCoreRuntime rt = adapter.runtime();
        if (rt != null && rt.isShutdown()) {
            return false;
        }
        int parentDepth = currentUseBlockDepth(rt);
        if (parentDepth >= PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH
            || deferredUses.pendingCount() >= PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PENDING) {
            return false;
        }
        if (!canUseBlockDeferred(sp, sl, pos, dir)) {
            return false;
        }
        if (itemOnly) {
            InteractionHand hand = handCode == PlayerOpsCodec.HAND_OFF
                ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
            if (!isHeldItemReadyForUseOn(sp, hand)) {
                return false;
            }
        }
        if (!deferredUses.enqueue(
            sp.getUUID(), dim, pos.getX(), pos.getY(), pos.getZ(), dir.get3DDataValue(), parentDepth, itemOnly, handCode
        )) {
            return false;
        }
        if (rt != null && !deferredUses.isDraining() && !deferredUseDrainScheduled) {
            deferredUseDrainScheduled = true;
            rt.deferPostDispatch(() -> drainDeferredUseBlocks(srv, adapter));
        }
        return true;
    }

    boolean enqueuePlayerUseBlock(
        MinecraftServer srv,
        Mc264Adapter adapter,
        ServerPlayer sp,
        ServerLevel sl,
        int dim,
        BlockPos pos,
        Direction dir
    ) {
        return enqueuePlayerUseBlock(srv, adapter, sp, sl, dim, pos, dir, false, PlayerOpsCodec.HAND_MAIN);
    }

    /**
     * Iteratively drains up to {@link PlayerOpsCodec#PLAYER_USE_BLOCK_MAX_PER_DRAIN} queued
     * {@code WorldWrite.player_use_block_later} entries on the server thread outside native
     * dispatch and host calls, so {@code .BlockInteract} fires synchronously before vanilla
     * {@code ServerPlayerGameMode.useItemOn} and protection mods can veto it.
     *
     * <p>Returns the number of entries that passed drain-time re-validation and were dispatched.
     */
    int drainDeferredUseBlocks(MinecraftServer srv, Mc264Adapter adapter) {
        if (adapter != null && adapter.isServerStoppingOrStopped()) {
            clearDeferredUseBlocks();
            return 0;
        }
        if (srv == null || !srv.isSameThread() || adapter == null
            || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            return 0;
        }
        MinecraftServer boundSrv = adapter.server();
        if (boundSrv != null && boundSrv != srv) {
            return 0;
        }
        HostCoreRuntime rt = adapter.runtime();
        if (rt != null && rt.isShutdown()) {
            clearDeferredUseBlocks();
            return 0;
        }
        if (rt != null && (rt.isInHostCall() || rt.isInNativeDispatch())) {
            return 0;
        }
        if (deferredUses.isDraining()) {
            return 0;
        }
        deferredUseDrainScheduled = false;
        if (deferredUses.isEmpty()) {
            return 0;
        }
        deferredUses.setDraining(true);
        int processed = 0;
        int executed = 0;
        try {
            while (processed < PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PER_DRAIN) {
                if (adapter.isServerStoppingOrStopped() || (rt != null && rt.isShutdown())) {
                    clearDeferredUseBlocks();
                    break;
                }
                DeferredUseBlock entry = deferredUses.poll();
                if (entry == null) {
                    break;
                }
                processed++;
                PlayerList pl = srv.getPlayerList();
                if (pl == null) {
                    continue;
                }
                ServerPlayer sp = pl.getPlayer(entry.playerUuid());
                ServerLevel sl = adapter.levelForDim(entry.dim());
                Direction dir = directionForFace(entry.face());
                BlockPos pos = new BlockPos(entry.x(), entry.y(), entry.z());
                if (!canUseBlockDeferred(sp, sl, pos, dir)) {
                    continue;
                }
                InteractionHand hand = (entry.itemOnly() && entry.hand() == PlayerOpsCodec.HAND_OFF)
                    ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
                if (entry.itemOnly() && !isHeldItemReadyForUseOn(sp, hand)) {
                    continue;
                }
                try {
                    if (rt != null) {
                        rt.releaseBlockInteractDedup(
                            sp.getId(),
                            entry.dim(),
                            WorldEventGate.packBlockPos(entry.x(), entry.y(), entry.z()),
                            hand.ordinal()
                        );
                    }
                    if (entry.itemOnly()) {
                        runAtParentUseBlockDepth(rt, entry.parentDepth(),
                            () -> applyPlayerUseItemOn(rt, this, sp, sl, pos, dir, hand));
                    } else {
                        runAtParentUseBlockDepth(rt, entry.parentDepth(),
                            () -> applyPlayerUseBlock(rt, this, sp, sl, pos, dir));
                    }
                    executed++;
                } catch (RuntimeException ex) {
                    if (rt != null) {
                        rt.diagnostics().warn(
                            "DEFERRED_USE_BLOCK_FAIL",
                            "Deferred player_use_block_later threw " + ex.getClass().getSimpleName() + ": " + ex.getMessage()
                        );
                    }
                }
            }
        } finally {
            deferredUses.setDraining(false);
        }
        return executed;
    }

    /** UUID-keyed pending entry for {@code WorldWrite.player_break_block_later}. */
    record DeferredBreakBlock(
        UUID playerUuid,
        int dim,
        int x,
        int y,
        int z,
        int parentDepth,
        int selectedSlot,
        boolean hadTool,
        Item expectedItem,
        ItemStack expectedStack
    ) {}

    /** Bounded, server-thread-only FIFO queue for {@code WorldWrite.player_break_block_later}. */
    static final class DeferredBreakBlockQueue {
        private final int maxPending;
        private final ArrayDeque<DeferredBreakBlock> pending = new ArrayDeque<>();
        private boolean draining;

        DeferredBreakBlockQueue(int maxPending) {
            this.maxPending = Math.max(1, maxPending);
        }

        boolean enqueue(
            UUID playerUuid,
            int dim,
            int x,
            int y,
            int z,
            int parentDepth,
            int selectedSlot,
            boolean hadTool,
            Item expectedItem,
            ItemStack expectedStack
        ) {
            if (playerUuid == null
                || parentDepth < 0
                || parentDepth >= ServerPolicyCodec.PLAYER_BREAK_BLOCK_MAX_DEPTH
                || selectedSlot < 0
                || selectedSlot > 8
                || pending.size() >= maxPending) {
                return false;
            }
            pending.addLast(new DeferredBreakBlock(
                playerUuid, dim, x, y, z, parentDepth, selectedSlot, hadTool, expectedItem, expectedStack
            ));
            return true;
        }

        DeferredBreakBlock poll() {
            return pending.pollFirst();
        }

        int removeForPlayer(UUID playerUuid) {
            if (playerUuid == null || pending.isEmpty()) {
                return 0;
            }
            int removed = 0;
            Iterator<DeferredBreakBlock> it = pending.iterator();
            while (it.hasNext()) {
                if (playerUuid.equals(it.next().playerUuid())) {
                    it.remove();
                    removed++;
                }
            }
            return removed;
        }

        void clear() {
            pending.clear();
        }

        int pendingCount() {
            return pending.size();
        }

        boolean isEmpty() {
            return pending.isEmpty();
        }

        boolean isDraining() {
            return draining;
        }

        void setDraining(boolean draining) {
            this.draining = draining;
        }
    }

    /** Returns {@code true} while the calling thread is executing a queued {@code player_break_block_later}. */
    static boolean isInQueuedBlockBreak() {
        return QUEUED_BREAK_DEPTH.get()[0] > 0;
    }

    /** Returns the number of queued {@code WorldWrite.player_break_block_later} requests. */
    int pendingDeferredBreakBlockCount() {
        return deferredBreaks.pendingCount();
    }

    /** Clears all queued {@code WorldWrite.player_break_block_later} requests. */
    void clearDeferredBreakBlocks() {
        deferredBreaks.clear();
        deferredBreakDrainScheduled = false;
    }

    /**
     * Validates player, dimension, non-spectator game mode, world bounds/build height, world border,
     * loaded chunk ({@link ServerChunkCache#getChunkNow}), spawn protection ({@code mayInteract}),
     * non-air state, and breakability ({@code getDestroySpeed >= 0} unless {@code hasInfiniteMaterials()}).
     * Intentionally omits a reach check so tree tops and veins work.
     */
    static boolean canBreakBlockDeferred(ServerPlayer sp, ServerLevel sl, BlockPos pos) {
        if (sp == null || sl == null || pos == null
            || sp.getUUID() == null
            || sp.isRemoved() || !sp.isAlive() || sp.gameMode == null
            || sp.getInventory() == null
            || sp.connection == null || sp.hasDisconnected()
            || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return false;
        }
        GameType gt = sp.gameMode.getGameModeForPlayer();
        if (sp.isSpectator() || gt == null || gt == GameType.SPECTATOR) {
            return false;
        }
        if (sp.level() != sl) {
            return false;
        }
        ServerChunkCache cs = sl.getChunkSource();
        if (cs == null
            || !sl.isInWorldBounds(pos)
            || !sl.getWorldBorder().isWithinBounds(pos)
            || cs.getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
            return false;
        }
        if (!sl.mayInteract(sp, pos)) {
            return false;
        }
        BlockState state = sl.getBlockState(pos);
        if (state == null || state.isAir()) {
            return false;
        }
        return sp.hasInfiniteMaterials() || state.getDestroySpeed(sl, pos) >= 0.0f;
    }

    /** Returns {@code true} when {@code sp} still holds the same selected slot and main-hand tool as at enqueue. */
    static boolean matchesQueuedBreakTool(ServerPlayer sp, DeferredBreakBlock entry) {
        if (sp == null || entry == null || sp.getInventory() == null) {
            return false;
        }
        if (sp.getInventory().getSelectedSlot() != entry.selectedSlot()) {
            return false;
        }
        ItemStack cur = sp.getMainHandItem();
        boolean curEmpty = cur == null || cur.isEmpty();
        if (!entry.hadTool()) {
            return curEmpty;
        }
        return !curEmpty && cur.getItem() == entry.expectedItem() && cur == entry.expectedStack();
    }

    /** Enqueues a validated {@code WorldWrite.player_break_block_later} request and schedules post-dispatch drain. */
    boolean enqueuePlayerBreakBlock(
        MinecraftServer srv,
        Mc264Adapter adapter,
        ServerPlayer sp,
        ServerLevel sl,
        int dim,
        BlockPos pos
    ) {
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            return false;
        }
        HostCoreRuntime rt = adapter.runtime();
        if (rt != null && rt.isShutdown()) {
            return false;
        }
        int parentDepth = currentUseBlockDepth(rt);
        if (parentDepth >= ServerPolicyCodec.PLAYER_BREAK_BLOCK_MAX_DEPTH
            || deferredBreaks.pendingCount() >= ServerPolicyCodec.PLAYER_BREAK_BLOCK_MAX_PENDING) {
            return false;
        }
        if (!canBreakBlockDeferred(sp, sl, pos)) {
            return false;
        }
        int sel = sp.getInventory().getSelectedSlot();
        ItemStack held = sp.getMainHandItem();
        boolean hadTool = held != null && !held.isEmpty();
        Item expectedItem = hadTool ? held.getItem() : null;
        ItemStack expectedStack = hadTool ? held : null;
        if (!deferredBreaks.enqueue(
            sp.getUUID(), dim, pos.getX(), pos.getY(), pos.getZ(),
            parentDepth, sel, hadTool, expectedItem, expectedStack
        )) {
            return false;
        }
        if (rt != null && !deferredBreaks.isDraining() && !deferredBreakDrainScheduled) {
            deferredBreakDrainScheduled = true;
            rt.deferPostDispatch(() -> drainDeferredBreakBlocks(srv, adapter));
        }
        return true;
    }

    /**
     * Drains up to {@link ServerPolicyCodec#PLAYER_BREAK_BLOCK_MAX_PER_DRAIN} queued
     * {@code WorldWrite.player_break_block_later} entries on the server thread outside native
     * dispatch and host calls. Drops the rest of a player's queued breaks if their selected slot
     * or main-hand item changed or broke.
     */
    int drainDeferredBreakBlocks(MinecraftServer srv, Mc264Adapter adapter) {
        if (adapter != null && adapter.isServerStoppingOrStopped()) {
            clearDeferredBreakBlocks();
            return 0;
        }
        if (srv == null || !srv.isSameThread() || adapter == null
            || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            return 0;
        }
        MinecraftServer boundSrv = adapter.server();
        if (boundSrv != null && boundSrv != srv) {
            return 0;
        }
        HostCoreRuntime rt = adapter.runtime();
        if (rt != null && rt.isShutdown()) {
            clearDeferredBreakBlocks();
            return 0;
        }
        if (rt != null && (rt.isInHostCall() || rt.isInNativeDispatch())) {
            return 0;
        }
        if (deferredBreaks.isDraining()) {
            return 0;
        }
        deferredBreakDrainScheduled = false;
        if (deferredBreaks.isEmpty()) {
            return 0;
        }
        deferredBreaks.setDraining(true);
        int processed = 0;
        int executed = 0;
        try {
            while (processed < ServerPolicyCodec.PLAYER_BREAK_BLOCK_MAX_PER_DRAIN) {
                if (adapter.isServerStoppingOrStopped() || (rt != null && rt.isShutdown())) {
                    clearDeferredBreakBlocks();
                    break;
                }
                DeferredBreakBlock entry = deferredBreaks.poll();
                if (entry == null) {
                    break;
                }
                processed++;
                PlayerList pl = srv.getPlayerList();
                if (pl == null) {
                    continue;
                }
                ServerPlayer sp = pl.getPlayer(entry.playerUuid());
                if (sp == null || sp.isRemoved() || sp.hasDisconnected()) {
                    deferredBreaks.removeForPlayer(entry.playerUuid());
                    continue;
                }
                if (!matchesQueuedBreakTool(sp, entry)) {
                    deferredBreaks.removeForPlayer(entry.playerUuid());
                    continue;
                }
                ServerLevel sl = adapter.levelForDim(entry.dim());
                BlockPos pos = new BlockPos(entry.x(), entry.y(), entry.z());
                if (!canBreakBlockDeferred(sp, sl, pos)) {
                    continue;
                }
                try {
                    if (rt != null) {
                        rt.releaseBlockBreakDedup(
                            sp.getId(),
                            entry.dim(),
                            WorldEventGate.packBlockPos(entry.x(), entry.y(), entry.z())
                        );
                    }
                    runAtParentUseBlockDepth(rt, entry.parentDepth(),
                        () -> runGuardedPlayerUseBlock(rt, this, () -> {
                            int[] qd = QUEUED_BREAK_DEPTH.get();
                            qd[0]++;
                            try {
                                return sp.gameMode.destroyBlock(pos);
                            } finally {
                                if (qd[0] > 0) {
                                    qd[0]--;
                                }
                            }
                        }));
                    executed++;
                } catch (RuntimeException ex) {
                    if (rt != null) {
                        rt.diagnostics().warn(
                            "DEFERRED_BREAK_BLOCK_FAIL",
                            "Deferred player_break_block_later threw " + ex.getClass().getSimpleName() + ": " + ex.getMessage()
                        );
                    }
                }
            }
        } finally {
            deferredBreaks.setDraining(false);
        }
        return executed;
    }

    /** Synchronous server-thread handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_BREAK_BLOCK_LATER}. */
    static int syncPlayerBreakBlockLater(
        MinecraftServer srv,
        Mc264Adapter adapter,
        Mc264PlayerOps ops,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != ServerPolicyCodec.PLAYER_BREAK_BLOCK_REQ_BYTES || in.length < inLen
            || out == null || outCap < ServerPolicyCodec.PLAYER_BREAK_BLOCK_RESP_BYTES
            || out.length < ServerPolicyCodec.PLAYER_BREAK_BLOCK_RESP_BYTES) {
            return -1;
        }
        out[0] = 0;
        if (srv == null || !srv.isSameThread() || adapter == null || ops == null
            || adapter.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(adapter)
            || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_BREAK_BLOCK_RESP_BYTES;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int dim = PlayerOpsCodec.le32(in, 4);
        int x = PlayerOpsCodec.le32(in, 8);
        int y = PlayerOpsCodec.le32(in, 12);
        int z = PlayerOpsCodec.le32(in, 16);
        if (mcId == 0) {
            return ServerPolicyCodec.PLAYER_BREAK_BLOCK_RESP_BYTES;
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) {
            return ServerPolicyCodec.PLAYER_BREAK_BLOCK_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        boolean ok = ops.enqueuePlayerBreakBlock(srv, adapter, sp, sl, dim, new BlockPos(x, y, z));
        out[0] = (byte) (ok ? 1 : 0);
        return ServerPolicyCodec.PLAYER_BREAK_BLOCK_RESP_BYTES;
    }

    /** Synchronous server-thread handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_USE_BLOCK}. */
    static int syncPlayerUseBlock(
        MinecraftServer srv,
        Mc264Adapter adapter,
        Mc264PlayerOps ops,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null
            || (inLen != PlayerOpsCodec.PLAYER_USE_BLOCK_REQ_BYTES
                && inLen != PlayerOpsCodec.PLAYER_USE_BLOCK_EX_REQ_BYTES)
            || in.length < inLen
            || out == null || outCap < PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES) {
            return -1;
        }
        int flags = (inLen == PlayerOpsCodec.PLAYER_USE_BLOCK_EX_REQ_BYTES) ? (in[21] & 0xFF) : 0;
        if (!PlayerOpsCodec.isValidPlayerUseBlockFlags(flags)) {
            return -1;
        }
        boolean deferred = (flags & PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED) != 0;
        boolean itemOnly = (flags & PlayerOpsCodec.PLAYER_USE_FLAG_ITEM_ON) != 0;
        int handCode = (flags & PlayerOpsCodec.PLAYER_USE_FLAG_OFF_HAND) != 0
            ? PlayerOpsCodec.HAND_OFF : PlayerOpsCodec.HAND_MAIN;
        out[0] = 0;
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(adapter)) {
            return PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int dim = PlayerOpsCodec.le32(in, 4);
        int x = PlayerOpsCodec.le32(in, 8);
        int y = PlayerOpsCodec.le32(in, 12);
        int z = PlayerOpsCodec.le32(in, 16);
        int rawFace = in[20] & 0xFF;
        Direction dir = directionForFace(rawFace);
        if (dir == null || srv.getPlayerList() == null || (deferred && (mcId == 0 || ops == null))) {
            return PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES;
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) {
            return PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        BlockPos pos = new BlockPos(x, y, z);
        boolean ok = deferred
            ? ops.enqueuePlayerUseBlock(srv, adapter, sp, sl, dim, pos, dir, itemOnly, handCode)
            : applyPlayerUseBlock(adapter.runtime(), ops, sp, sl, pos, dir);
        out[0] = (byte) (ok ? 1 : 0);
        return PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES;
    }
    /**
     * Returns the placeable {@link BlockItem} for {@code stack}, or {@code null} when empty, not a
     * {@link BlockItem}, a {@link SolidBucketItem} (powder snow bucket, whose {@code useOn} replaces
     * the held hand with an empty bucket), or a {@link PlaceOnFluidBlockItem} (lily pad/frogspawn,
     * whose {@code useOn} returns {@code PASS}).
     */
    static BlockItem resolvePlaceableBlockItem(ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            return null;
        }
        Item item = stack.getItem();
        if (!(item instanceof BlockItem bi)
            || item instanceof SolidBucketItem
            || item instanceof PlaceOnFluidBlockItem) {
            return null;
        }
        return bi;
    }

    /** Maps a validated {@code player_place_from_slot} slot to its {@link InteractionHand}. */
    static InteractionHand handForPlaceSlot(int slot) {
        return slot == Inventory.SLOT_OFFHAND ? InteractionHand.OFF_HAND : InteractionHand.MAIN_HAND;
    }

    /**
     * Returns {@code true} when {@code pos} is within vanilla
     * {@code isWithinBlockInteractionRange(pos, 1.0)} and strictly under the hard
     * {@link PlayerOpsCodec#PLAYER_PLACE_MAX_REACH} ({@code 64.0} blocks) cap.
     */
    static boolean isWithinPlaceReach(ServerPlayer sp, BlockPos pos) {
        if (sp == null || pos == null) {
            return false;
        }
        double cap = PlayerOpsCodec.PLAYER_PLACE_MAX_REACH;
        return sp.isWithinBlockInteractionRange(pos, ServerPlayer.BLOCK_INTERACTION_DISTANCE_VERIFICATION_BUFFER)
            && new AABB(pos).distanceToSqr(sp.getEyePosition()) < cap * cap;
    }

    /**
     * Commits the post-placement stack state into {@code inv} at {@code slot} without ever touching
     * the player's currently held hand slot (unless {@code slot} is that slot).
     */
    static void commitPlacedSlotStack(
        Inventory inv,
        int slot,
        ItemStack current,
        ItemStack transformed,
        boolean infinite,
        int prevCount
    ) {
        if (infinite) {
            current.setCount(prevCount);
            return;
        }
        if (transformed != null && transformed != current) {
            inv.setItem(slot, transformed.isEmpty() ? ItemStack.EMPTY : transformed);
        } else if (current.isEmpty()) {
            inv.setItem(slot, ItemStack.EMPTY);
        }
    }

    private static boolean isLoadedAndInteractable(
        ServerLevel sl,
        ServerChunkCache cs,
        ServerPlayer sp,
        BlockPos target
    ) {
        return target != null
            && sl.isInWorldBounds(target)
            && sl.getWorldBorder().isWithinBounds(target)
            && cs.getChunkNow(target.getX() >> 4, target.getZ() >> 4) != null
            && sl.mayInteract(sp, target);
    }

    private static boolean areHorizontalNeighborChunksLoaded(ServerChunkCache cs, BlockPos pos) {
        int x = pos.getX();
        int z = pos.getZ();
        int cx = x >> 4;
        int cz = z >> 4;
        int lx = x & 15;
        int lz = z & 15;
        if (lx == 0 && cs.getChunkNow(cx - 1, cz) == null) {
            return false;
        }
        if (lx == 15 && cs.getChunkNow(cx + 1, cz) == null) {
            return false;
        }
        if (lz == 0 && cs.getChunkNow(cx, cz - 1) == null) {
            return false;
        }
        return lz != 15 || cs.getChunkNow(cx, cz + 1) != null;
    }

    /**
     * Places the {@link BlockItem} in {@code sp}'s inventory {@code slot} ({@code 0..35} or
     * {@code 40}) against {@code pos} on {@code dir} at world-space {@code hitLoc} using
     * {@link BlockItem#place(BlockPlaceContext)} with the real {@link ServerPlayer} and the slot's
     * {@link ItemStack} directly (never overwriting the player's held item).
     *
     * <p>Calls {@code BlockItem.place} instead of {@code BlockItem.useOn} so failed placements
     * cannot fall through to {@code BLOCK_TRANSFORMER} or {@code CONSUMABLE} eating on the held
     * hand. Shares the bounded {@link PlayerOpsCodec#PLAYER_USE_BLOCK_MAX_DEPTH} guard with
     * {@link #applyPlayerUseBlock} so direct nesting and deferred {@code onBlockEvent} chains
     * cannot recurse past depth 4.
     */
    static boolean applyPlayerPlaceFromSlot(
        HostCoreRuntime rt,
        Mc264PlayerOps ops,
        ServerPlayer sp,
        ServerLevel sl,
        int slot,
        BlockPos pos,
        Direction dir,
        Vec3 hitLoc
    ) {
        if (sp == null || sl == null || pos == null || dir == null || hitLoc == null
            || !PlayerOpsCodec.isValidPlayerPlaceSlot(slot)
            || !PlayerOpsCodec.isValidBlockHit(pos.getX(), pos.getY(), pos.getZ(), hitLoc.x, hitLoc.y, hitLoc.z)
            || sp.isRemoved() || !sp.isAlive() || sp.gameMode == null
            || sp.connection == null || sp.hasDisconnected()
            || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return false;
        }
        GameType gt = sp.gameMode.getGameModeForPlayer();
        if (sp.isSpectator() || gt == null || gt == GameType.SPECTATOR) {
            return false;
        }
        if (sp.level() != sl) {
            return false;
        }
        ServerChunkCache cs = sl.getChunkSource();
        if (cs == null || !isLoadedAndInteractable(sl, cs, sp, pos)) {
            return false;
        }
        BlockPos rel = pos.relative(dir);
        if (cs.getChunkNow(rel.getX() >> 4, rel.getZ() >> 4) == null) {
            return false;
        }
        if (!isWithinPlaceReach(sp, pos)) {
            return false;
        }
        BlockState clickedState = sl.getBlockState(pos);
        if (!clickedState.getBlock().isEnabled(sl.enabledFeatures())) {
            return false;
        }
        Inventory inv = sp.getInventory();
        if (inv == null) {
            return false;
        }
        ItemStack slotStack = inv.getItem(slot);
        BlockItem blockItem = resolvePlaceableBlockItem(slotStack);
        if (blockItem == null || !slotStack.isItemEnabled(sl.enabledFeatures())) {
            return false;
        }
        if (sp.getCooldowns() != null && sp.getCooldowns().isOnCooldown(slotStack)) {
            return false;
        }
        if (!sp.mayBuild()
            && !slotStack.canPlaceOnBlockInAdventureMode(new BlockInWorld(sl, pos, false))) {
            return false;
        }
        InteractionHand hand = handForPlaceSlot(slot);
        BlockHitResult hit = new BlockHitResult(hitLoc, dir, pos, false);
        BlockPlaceContext placeCtx = new BlockPlaceContext(sp, hand, slotStack, hit);
        BlockPos placePos = placeCtx.getClickedPos();
        if (!isLoadedAndInteractable(sl, cs, sp, placePos) || !placeCtx.canPlace()) {
            return false;
        }
        if (blockItem instanceof ScaffoldingBlockItem) {
            BlockState atPlace = sl.getBlockState(placePos);
            if (atPlace.is(blockItem.getBlock())) {
                Direction stepDir;
                if (placeCtx.isSecondaryUseActive()) {
                    stepDir = placeCtx.isInside()
                        ? placeCtx.getClickedFace().getOpposite()
                        : placeCtx.getClickedFace();
                } else {
                    stepDir = placeCtx.getClickedFace() == Direction.UP
                        ? placeCtx.getHorizontalDirection()
                        : Direction.UP;
                }
                if (stepDir.getAxis().isHorizontal()) {
                    BlockPos far = placePos.relative(stepDir, 7);
                    if (cs.getChunkNow(far.getX() >> 4, far.getZ() >> 4) == null) {
                        return false;
                    }
                }
            } else if (!areHorizontalNeighborChunksLoaded(cs, placePos)) {
                return false;
            }
            BlockPlaceContext updated = blockItem.updatePlacementContext(placeCtx);
            if (updated == null) {
                return false;
            }
            BlockPos updatedPos = updated.getClickedPos();
            if (!isLoadedAndInteractable(sl, cs, sp, updatedPos)
                || !areHorizontalNeighborChunksLoaded(cs, updatedPos)) {
                return false;
            }
        } else if (blockItem.getBlock() instanceof AbstractBedBlock) {
            BlockPos headPos = placePos.relative(placeCtx.getHorizontalDirection());
            if (!isLoadedAndInteractable(sl, cs, sp, headPos)) {
                return false;
            }
        } else if (blockItem instanceof DoubleHighBlockItem
            || blockItem instanceof Mc264ItemProps.DoubleHighMarrowBlockItem) {
            BlockPos abovePos = placePos.above();
            if (!sl.isInWorldBounds(abovePos) || !sl.mayInteract(sp, abovePos)) {
                return false;
            }
        }
        return runGuardedPlayerUseBlock(rt, ops, () -> {
            ItemStack current = inv.getItem(slot);
            if (current != slotStack || current.isEmpty()) {
                return false;
            }
            boolean infinite = sp.hasInfiniteMaterials();
            int prevCount = current.getCount();
            ItemStack beforeCopy = current.copy();
            InteractionResult res = blockItem.place(placeCtx);
            if (infinite) {
                current.setCount(prevCount);
            }
            if (res == null || !res.consumesAction()) {
                return false;
            }
            ItemStack transformed = null;
            if (res instanceof InteractionResult.Success success && success.wasItemInteraction()) {
                sp.awardStat(Stats.ITEM_USED.get(blockItem));
                InteractionResult.Success after =
                    current.transformAfterSuccessfulInteraction(success, sp, beforeCopy);
                transformed = after.heldItemTransformedTo();
            }
            commitPlacedSlotStack(inv, slot, current, transformed, infinite, prevCount);
            CriteriaTriggers.ITEM_USED_ON_BLOCK.trigger(sp, pos, beforeCopy);
            inv.setChanged();
            if (sp.inventoryMenu != null) {
                sp.inventoryMenu.broadcastChanges();
            }
            if (sp.containerMenu != null && sp.containerMenu != sp.inventoryMenu) {
                sp.containerMenu.broadcastChanges();
            }
            return true;
        });
    }

    /** Synchronous server-thread handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_PLACE_FROM_SLOT}. */
    static int syncPlayerPlaceFromSlot(
        MinecraftServer srv,
        Mc264Adapter adapter,
        Mc264PlayerOps ops,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_REQ_BYTES || in.length < inLen
            || out == null || outCap < PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES) {
            return -1;
        }
        PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(out, 0, false, 0L, 0, 0, 0);
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(adapter)
            || srv.getPlayerList() == null) {
            return PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int slot = PlayerOpsCodec.le16(in, 4);
        int rawFace = in[6] & 0xFF;
        int pad = in[7] & 0xFF;
        int dim = PlayerOpsCodec.le32(in, 8);
        int x = PlayerOpsCodec.le32(in, 12);
        int y = PlayerOpsCodec.le32(in, 16);
        int z = PlayerOpsCodec.le32(in, 20);
        double hx = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        double hy = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 32));
        double hz = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 40));
        Direction dir = directionForFace(rawFace);
        if (mcId == 0 || pad != 0 || dir == null
            || !PlayerOpsCodec.isValidPlayerPlaceSlot(slot)
            || !PlayerOpsCodec.isValidBlockHit(x, y, z, hx, hy, hz)) {
            return PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES;
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) {
            return PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (!applyPlayerPlaceFromSlot(adapter.runtime(), ops, sp, sl, slot, new BlockPos(x, y, z), dir, new Vec3(hx, hy, hz))) {
            return PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES;
        }
        adapter.forceRepublishServerPlayerInventory(sp, Mc264Adapter.liveEntityId(sp.getId()));
        ItemStack after = sp.getInventory().getItem(slot);
        if (after == null || after.isEmpty()) {
            return PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(out, 0, true, 0L, 0, 0, 0);
        }
        return PlayerOpsCodec.encodePlayerPlaceFromSlotResponse(
            out, 0, true,
            adapter.itemHash(after.getItem()),
            after.getCount(),
            after.getMaxStackSize(),
            adapter.internItemStackMeta(after)
        );
    }


    /**
     * Strictly read-only, server-thread handler for {@link PlayerOpsCodec#SYNC_OP_PLAYER_RESPAWN}.
     * Reads {@link ServerPlayer#getRespawnConfig()} without loading chunks (checking dimension
     * registration via {@link MinecraftServer#getLevel}, a pure map lookup). Returns
     * {@link PlayerOpsCodec#PLAYER_RESPAWN_RESP_BYTES} when present, {@code 0} when absent or
     * refused (unknown/removed/synthetic player, unknown/unmapped dimension, off-thread, or
     * stopping/stopped server), or {@code -1} for invalid request/response buffers.
     */
    static int syncPlayerRespawn(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != PlayerOpsCodec.PLAYER_RESPAWN_REQ_BYTES || in.length < inLen
            || out == null || outCap < PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES) {
            return -1;
        }
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || srv.getPlayerList() == null) {
            return 0;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null || sp.isRemoved() || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return 0;
        }
        ServerPlayer.RespawnConfig cfg = sp.getRespawnConfig();
        if (cfg == null) {
            return 0;
        }
        LevelData.RespawnData rd = cfg.respawnData();
        if (rd == null || rd.globalPos() == null) {
            return 0;
        }
        ResourceKey<Level> dimKey = rd.dimension();
        if (dimKey == null || dimKey.identifier() == null || srv.getLevel(dimKey) == null) {
            return 0;
        }
        return encodePlayerRespawnConfig(cfg, out, outCap);
    }

    /**
     * Synchronous server-thread handler for {@link ServerPolicyCodec#SYNC_OP_PLAYER_SET_RESPAWN}.
     * Request is either 5 B ({@code mc_id:u32@0, present:u8@4 == 0}) to clear the player's respawn
     * point, or 30 B ({@code mc_id:u32@0, present:u8@4 == 1, dim:i32@5, x:i32@9, y:i32@13, z:i32@17,
     * yaw:f32@21, pitch:f32@25, forced:u8@29}) to set it quietly ({@code sendMessage = false})
     * without loading chunks. Response is 1 B ({@code ok:u8@0}).
     */
    static int syncPlayerSetRespawn(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (out == null || outCap < ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES
            || out.length < ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null || in.length < inLen
            || (inLen != ServerPolicyCodec.PLAYER_SET_RESPAWN_CLEAR_REQ_BYTES
                && inLen != ServerPolicyCodec.PLAYER_SET_RESPAWN_SET_REQ_BYTES)) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        int present = in[4] & 0xFF;
        if (present == 0) {
            if (inLen != ServerPolicyCodec.PLAYER_SET_RESPAWN_CLEAR_REQ_BYTES) {
                return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
            }
        } else if (present == 1) {
            if (inLen != ServerPolicyCodec.PLAYER_SET_RESPAWN_SET_REQ_BYTES) {
                return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
            }
        } else {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        int dim = 0;
        int x = 0;
        int y = 0;
        int z = 0;
        float yaw = 0.0f;
        float pitch = 0.0f;
        boolean forced = false;
        if (present == 1) {
            dim = PlayerOpsCodec.le32(in, 5);
            x = PlayerOpsCodec.le32(in, 9);
            y = PlayerOpsCodec.le32(in, 13);
            z = PlayerOpsCodec.le32(in, 17);
            yaw = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 21));
            pitch = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 25));
            int forcedRaw = in[29] & 0xFF;
            if (forcedRaw > 1 || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
                return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
            }
            forced = forcedRaw == 1;
        }
        out[0] = 0;
        if (srv == null || !srv.isSameThread() || adapter == null
            || adapter.isServerStoppingOrStopped() || srv.getPlayerList() == null) {
            return ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        if (mcId == 0) {
            return ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES;
        }
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (!Mc264ServerPolicy.isEligibleMovementCheckPlayer(sp)) {
            return ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES;
        }
        if (present == 0) {
            sp.setRespawnPosition(null, false);
            out[0] = 1;
            return ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES;
        }
        ServerLevel lvl = adapter.levelForDim(dim);
        if (lvl == null) {
            return ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) {
            return ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES;
        }
        LevelData.RespawnData rd = LevelData.RespawnData.of(lvl.dimension(), pos, yaw, pitch);
        sp.setRespawnPosition(new ServerPlayer.RespawnConfig(rd, forced), false);
        out[0] = 1;
        return ServerPolicyCodec.PLAYER_SET_RESPAWN_RESP_BYTES;
    }

    /**
     * Encodes an already dimension-verified {@link ServerPlayer.RespawnConfig} into {@code out}.
     * Returns {@link PlayerOpsCodec#PLAYER_RESPAWN_RESP_BYTES} on success, or {@code 0} when any
     * required field is null, {@code out} is too small, or {@code yaw}/{@code pitch} is non-finite.
     */
    static int encodePlayerRespawnConfig(ServerPlayer.RespawnConfig cfg, byte[] out, int outCap) {
        if (cfg == null || out == null || outCap < PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES
            || out.length < PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES) {
            return 0;
        }
        LevelData.RespawnData rd = cfg.respawnData();
        if (rd == null || rd.globalPos() == null) {
            return 0;
        }
        ResourceKey<Level> dimKey = rd.dimension();
        BlockPos pos = rd.pos();
        if (dimKey == null || dimKey.identifier() == null || pos == null) {
            return 0;
        }
        float yaw = rd.yaw();
        float pitch = rd.pitch();
        if (!Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return 0;
        }
        int dim = Mc264WorldIdentity.dimensionId(dimKey);
        int n = PlayerOpsCodec.encodePlayerRespawn(
            out, 0, Math.min(outCap, out.length),
            dim, pos.getX(), pos.getY(), pos.getZ(), yaw, pitch, cfg.forced()
        );
        return n > 0 ? n : 0;
    }

    private int syncDamagePlayerItem(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (inLen != PlayerOpsCodec.SYNC_DAMAGE_REQ_BYTES || outCap < PlayerOpsCodec.SYNC_DAMAGE_RESP_BYTES) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int rawSlot = PlayerOpsCodec.le16(in, 4);
        long amountU = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 8));
        if (amountU == 0L) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, 0, 0, 0, 0L, 0, 0, 0);
        }
        int amount = (int) Math.min(amountU, Integer.MAX_VALUE);
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, 0, 0, 0, 0L, 0, 0, 0);
        }
        Inventory inv = sp.getInventory();
        int selected = inv.getSelectedSlot();
        int slot;
        if (rawSlot == PlayerOpsCodec.SLOT_MAIN_HAND) {
            slot = selected;
        } else if (rawSlot == PlayerOpsCodec.SLOT_OFF_HAND) {
            slot = Inventory.SLOT_OFFHAND;
        } else if (rawSlot >= 0 && rawSlot < PlayerInvSync.PLAYER_INV_SLOTS) {
            slot = rawSlot;
        } else {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, 0, 0, 0, 0L, 0, 0, 0);
        }
        ItemStack stack = inv.getItem(slot);
        if (stack == null || stack.isEmpty() || !stack.isDamageableItem()) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, slot, 0, 0, 0L, 0, 0, 0);
        }
        int maxDmg = Math.max(0, stack.getMaxDamage());
        if (maxDmg == 0) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, false, false, slot, 0, 0, 0L, 0, 0, 0);
        }
        if (sp.hasInfiniteMaterials()) {
            int rem = Math.max(0, maxDmg - stack.getDamageValue());
            return PlayerOpsCodec.encodeDamageResponse(
                out, 0, false, false, slot, rem, maxDmg,
                adapter.itemHash(stack.getItem()), stack.getCount(), stack.getMaxStackSize(),
                adapter.internItemStackMeta(stack)
            );
        }
        EquipmentSlot eq = null;
        if (slot == selected) {
            eq = EquipmentSlot.MAINHAND;
        } else if (slot == Inventory.SLOT_OFFHAND) {
            eq = EquipmentSlot.OFFHAND;
        } else {
            eq = Inventory.EQUIPMENT_SLOT_MAPPING.get(slot);
        }
        ItemStack preDamage = adapter.runtime().hasPendingServerCommands() ? stack.copy() : null;
        if (eq != null) {
            stack.hurtAndBreak(amount, sp, eq);
        } else {
            stack.hurtAndBreak(amount, sp.level(), sp, broken -> {
                if (broken != null && !broken.isEmpty()) {
                    sp.awardStat(Stats.ITEM_BROKEN.get(broken.getItem()));
                }
            });
        }
        ItemStack after = inv.getItem(slot);
        boolean broke = after == null || after.isEmpty();
        if (preDamage != null && (broke
            || after.getDamageValue() != preDamage.getDamageValue()
            || after.getCount() != preDamage.getCount())) {
            adapter.runtime().recordPreDamageSlotSnapshot(sp.getId(), slot, preDamage);
        }
        if (broke) {
            inv.setItem(slot, ItemStack.EMPTY);
        } else {
            inv.setChanged();
        }
        adapter.forceRepublishServerPlayerInventory(sp, Mc264Adapter.liveEntityId(sp.getId()));
        if (broke) {
            return PlayerOpsCodec.encodeDamageResponse(out, 0, true, true, slot, 0, maxDmg, 0L, 0, 0, 0);
        }
        int afterMax = Math.max(0, after.getMaxDamage());
        int rem = Math.max(0, afterMax - after.getDamageValue());
        return PlayerOpsCodec.encodeDamageResponse(
            out, 0, true, false, slot, rem, afterMax,
            adapter.itemHash(after.getItem()), after.getCount(), after.getMaxStackSize(),
            adapter.internItemStackMeta(after)
        );
    }

    private int syncEnderChestSlots(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (inLen != PlayerOpsCodec.SYNC_ENDER_REQ_BYTES || outCap < 8) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int reqMax = PlayerOpsCodec.le32(in, 4);
        ServerPlayer sp = findPlayerByMcId(srv, mcId);
        if (sp == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            PlayerOpsCodec.putLe32(out, 4, 0);
            return 8;
        }
        PlayerEnderChestContainer ec = sp.getEnderChestInventory();
        if (ec == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            PlayerOpsCodec.putLe32(out, 4, 0);
            return 8;
        }
        int total = Math.min(PlayerOpsCodec.ENDER_CHEST_SLOTS, ec.getContainerSize());
        int want = Math.max(0, Math.min(total, reqMax));
        int fit = (outCap - 8) / PlayerOpsCodec.CONTAINER_SLOT_BYTES;
        int written = Math.min(want, fit);
        PlayerOpsCodec.putLe32(out, 0, total);
        PlayerOpsCodec.putLe32(out, 4, written);
        for (int i = 0; i < written; i++) {
            ItemStack st = ec.getItem(i);
            int at = 8 + i * PlayerOpsCodec.CONTAINER_SLOT_BYTES;
            if (st == null || st.isEmpty()) {
                PlayerOpsCodec.encodeContainerSlot(out, at, i, 0, 0, 0L, 0, 0, 0);
                continue;
            }
            int flags = 0;
            if (st.hasFoil()) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_GLINT;
            }
            if (st.has(DataComponents.UNBREAKABLE)) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_UNBREAKABLE;
            }
            if (st.has(DataComponents.CONTAINER)) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_HAS_CONTAINER;
            }
            if (st.has(DataComponents.BUNDLE_CONTENTS)) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_HAS_BUNDLE;
            }
            if (st.has(DataComponents.CONTAINER_LOOT)) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_HAS_LOOT_TABLE;
            }
            TooltipDisplay td = st.get(DataComponents.TOOLTIP_DISPLAY);
            if (td != null && td.hideTooltip()) {
                flags |= PlayerOpsCodec.CONTAINER_SLOT_FLAG_HIDE_TOOLTIP;
            }
            int maxDmg = st.getMaxDamage();
            int dmg = maxDmg > 0 ? st.getDamageValue() : 0;
            int metaId = adapter.internItemStackMeta(st);
            PlayerOpsCodec.encodeContainerSlot(
                out, at, i, flags, st.getCount(), adapter.itemHash(st.getItem()), metaId, dmg, maxDmg
            );
        }
        return 8 + written * PlayerOpsCodec.CONTAINER_SLOT_BYTES;
    }

    // -----------------------------------------------------------------------
    // .ChatMessage (EXT_HOOK_ID_CHAT_MESSAGE, MCM1, 24 B)
    // -----------------------------------------------------------------------

    /**
     * Parses and strictly validates a JSON text component for {@code WorldWrite.chat_message_set}.
     *
     * <p>Combines the server {@code MSG_FLAG_JSON} rule (rejects all {@code click_event} and
     * {@code clickEvent} entries anywhere in the tree, including inside {@code hover_event}) with
     * the strict content allowlist ({@code text}, {@code translatable}, and {@code keybind} only;
     * {@code hover_event} allows {@code show_text}, {@code show_item} with optional {@code count}
     * and {@code components}, and {@code show_entity}; rejects {@code nbt}, {@code selector},
     * {@code score}, {@code object}, and legacy {@code hoverEvent}), rejects raw and
     * escaped {@code U+0000} NUL characters, never resolves contents, and enforces
     * {@link PlayerOpsCodec#JSON_COMPONENT_MAX_DEPTH}, {@link PlayerOpsCodec#JSON_COMPONENT_MAX_NODES},
     * and {@link CombatEntityCodec#CHAT_MESSAGE_JSON_MAX_BYTES}.
     */
    static Component parseChatMessageJsonComponent(DynamicOps<JsonElement> ops, String text, HostDiagRing diag) {
        if (text == null || text.isEmpty() || text.indexOf('\0') >= 0) {
            if (diag != null) {
                diag.warn("CHAT_MSG_JSON_BAD", "Malformed chat message JSON: empty or contains NUL");
            }
            return null;
        }
        if (text.length() > CombatEntityCodec.CHAT_MESSAGE_JSON_MAX_BYTES
            || text.getBytes(StandardCharsets.UTF_8).length > CombatEntityCodec.CHAT_MESSAGE_JSON_MAX_BYTES) {
            if (diag != null) {
                diag.warn("CHAT_MSG_JSON_REJECTED", "Rejected chat message JSON exceeding byte limit");
            }
            return null;
        }
        if (!withinJsonNestingDepth(text, PlayerOpsCodec.JSON_COMPONENT_MAX_DEPTH)) {
            if (diag != null) {
                diag.warn("CHAT_MSG_JSON_REJECTED", "Rejected chat message JSON exceeding depth limit");
            }
            return null;
        }
        final JsonElement elem;
        try {
            elem = StrictJsonParser.parse(text);
        } catch (JsonParseException e) {
            if (diag != null) {
                diag.warn("CHAT_MSG_JSON_BAD", "Malformed chat message JSON: " + e.getMessage());
            }
            return null;
        }
        if (elem == null || elem.isJsonNull() || !isSafeJsonComponent(elem, 0, new int[1]) || hasJsonNul(elem)) {
            if (diag != null) {
                diag.warn(
                    "CHAT_MSG_JSON_REJECTED",
                    "Rejected chat message JSON with click_event, NUL, or exceeding depth/node limit"
                );
            }
            return null;
        }
        Component comp = parseJsonComponent(
            ops, text, true, diag, "CHAT_MSG_JSON_REJECTED", "CHAT_MSG_JSON_BAD"
        );
        if (comp == null || hasClickEvent(comp, 0, new int[1])) {
            if (comp != null && diag != null) {
                diag.warn("CHAT_MSG_JSON_REJECTED", "Rejected decoded chat message JSON with click_event");
            }
            return null;
        }
        return comp;
    }

    private static int utf8TruncateLen(byte[] buf, int maxLen) {
        if (buf == null || maxLen <= 0) {
            return 0;
        }
        if (maxLen >= buf.length) {
            return buf.length;
        }
        int n = maxLen;
        while (n > 0 && (buf[n] & 0xC0) == 0x80) {
            n--;
        }
        return n;
    }

    private static void putIntLe(byte[] out, int off, int v) {
        out[off] = (byte) v;
        out[off + 1] = (byte) (v >>> 8);
        out[off + 2] = (byte) (v >>> 16);
        out[off + 3] = (byte) (v >>> 24);
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_CHAT_MESSAGE_TEXT} (server-only, read-only). */
    static int syncChatMessageText(MinecraftServer srv, int inLen, byte[] out, int outCap) {
        if (inLen != 0 || out == null || outCap < CombatEntityCodec.CHAT_MESSAGE_TEXT_REPLY_HDR_BYTES
            || out.length < outCap) {
            return -1;
        }
        if (srv != null && !srv.isSameThread()) {
            putIntLe(out, 0, -1);
            return 4;
        }
        byte[] txt = HostCoreRuntime.activeChatMessageText();
        if (txt == null) {
            putIntLe(out, 0, -1);
            return 4;
        }
        int total = utf8TruncateLen(txt, CombatEntityCodec.CHAT_MESSAGE_TEXT_MAX_BYTES);
        int avail = Math.min(total, outCap - CombatEntityCodec.CHAT_MESSAGE_TEXT_REPLY_HDR_BYTES);
        int copied = utf8TruncateLen(txt, avail);
        putIntLe(out, 0, total);
        if (copied > 0) {
            System.arraycopy(txt, 0, out, 4, copied);
        }
        return 4 + copied;
    }

    /** Handles {@link CombatEntityCodec#SYNC_OP_CHAT_MESSAGE_SET} (server-only, mutating). */
    static int syncChatMessageSet(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (out == null || outCap < 1 || out.length < 1 || in == null || inLen < 1 || in.length < inLen) {
            return -1;
        }
        if (srv != null && !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int mode = in[0] & 0xFF;
        if (mode == CombatEntityCodec.CHAT_MSG_SET_COMMIT) {
            if (inLen != 1) {
                return -1;
            }
            out[0] = (byte) (HostCoreRuntime.commitActiveChatMessageOverride() ? 1 : 0);
            return 1;
        }
        if (mode == CombatEntityCodec.CHAT_MSG_SET_ROLLBACK) {
            if (inLen != 1) {
                return -1;
            }
            out[0] = (byte) (HostCoreRuntime.rollbackActiveChatMessageOverride() ? 1 : 0);
            return 1;
        }
        if (mode != CombatEntityCodec.CHAT_MSG_SET_STAGE) {
            return -1;
        }
        int jsonLen = inLen - 1;
        if (jsonLen < 1 || jsonLen > CombatEntityCodec.CHAT_MESSAGE_JSON_MAX_BYTES
            || !HostCoreRuntime.hasActiveChatMessageScope()) {
            out[0] = 0;
            return 1;
        }
        String text = HudBridgeCodec.decodeStrictUtf8(in, 1, jsonLen);
        if (text == null) {
            out[0] = 0;
            return 1;
        }
        DynamicOps<JsonElement> ops = srv != null
            ? srv.registryAccess().createSerializationContext(JsonOps.INSTANCE)
            : JsonOps.INSTANCE;
        HostDiagRing diag = (adapter != null && adapter.runtime() != null) ? adapter.runtime().diagnostics() : null;
        Component comp = parseChatMessageJsonComponent(ops, text, diag);
        out[0] = (byte) (comp != null && HostCoreRuntime.stageActiveChatMessageOverride(comp) ? 1 : 0);
        return 1;
    }

    /**
     * Redirects {@code PlayerList.broadcastChatMessage(PlayerChatMessage, ServerPlayer, ChatType.Bound)}
     * inside {@code ServerGamePacketListenerImpl.broadcastChatMessage(PlayerChatMessage)} (runs on
     * the server thread via {@code chatMessageChain = new FutureChain(server)}; excludes {@code /say}
     * and {@code /me}). Applies any committed {@code WorldWrite.chat_message_set} component via
     * {@link PlayerChatMessage#withUnsignedContent(Component)} so the original signed message stays
     * intact, or drops the broadcast when cancelled.
     */
    public static void onBroadcastChatMessage(
        PlayerList playerList, PlayerChatMessage message, ServerPlayer sender, ChatType.Bound bound
    ) {
        if (playerList == null) {
            return;
        }
        if (message == null || sender == null || sender.isRemoved()) {
            playerList.broadcastChatMessage(message, sender, bound);
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_CHAT_MESSAGE)
            || rt.isInNativeDispatch() || rt.isInHostCall()) {
            playerList.broadcastChatMessage(message, sender, bound);
            return;
        }
        if (!(sender.level() instanceof ServerLevel sl)) {
            playerList.broadcastChatMessage(message, sender, bound);
            return;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread()) {
            playerList.broadcastChatMessage(message, sender, bound);
            return;
        }
        String signed = message.signedContent();
        byte[] raw = (signed != null ? signed : "").getBytes(StandardCharsets.UTF_8);
        if (raw.length > CombatEntityCodec.CHAT_MESSAGE_TEXT_MAX_BYTES) {
            int keep = utf8TruncateLen(raw, CombatEntityCodec.CHAT_MESSAGE_TEXT_MAX_BYTES);
            raw = java.util.Arrays.copyOf(raw, keep);
        }
        Mc264Adapter.refreshActingPlayer(sender);
        HostCoreRuntime.ChatMessageOutcome outcome = rt.dispatchChatMessage(
            Mc264Adapter.dimensionId(sl), sender.getId(), raw
        );
        if (outcome != null && outcome.cancelled()) {
            return;
        }
        PlayerChatMessage effective = (outcome != null && outcome.overrideComponent() instanceof Component comp)
            ? message.withUnsignedContent(comp)
            : message;
        playerList.broadcastChatMessage(effective, sender, bound);
    }
}
