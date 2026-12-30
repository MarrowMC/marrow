package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import java.lang.invoke.VarHandle;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.function.LongFunction;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.WorldMetaCodec;
import com.marrow.hostcore.Xxh64;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentPatch;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.nbt.TagParser;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.ComponentSerialization;
import net.minecraft.recipebook.PlaceRecipeHelper;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.Difficulty;
import net.minecraft.world.SimpleMenuProvider;
import net.minecraft.world.clock.ClockTimeMarker;
import net.minecraft.world.clock.ClockTimeMarkers;
import net.minecraft.world.clock.ServerClockManager;
import net.minecraft.world.clock.WorldClock;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.component.DamageResistant;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemCooldowns;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.border.WorldBorder;
import net.minecraft.world.level.storage.WorldData;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;

/**
 * Server-side Minecraft {@code 26.4.1} handlers for death-event text, world border queries,
 * bounded SNBT entity spawning and item component interning, {@link ItemCooldowns}, runtime
 * {@link MarrowItem}/{@link MarrowBlockItem} properties and {@code onCraftedBy}, reversible
 * default {@link DataComponentMap} overrides, runtime {@link MarrowBlock} shape overrides,
 * and spawn-protection / End-platform block guards.
 */
public final class Mc264WorldOps {
    private static final int MAX_PARSED_NBT_BYTES = 262_144;
    private static final int MAX_PARSED_ENTITY_NBT_BYTES = 1_048_576;
    private static final float SHAPE_COORD_MIN = -1.0f;
    private static final float SHAPE_COORD_MAX = 2.0f;

    private static final Set<String> FORBIDDEN_ENTITY_IDS = Set.of(
        "minecraft:player",
        "minecraft:command_block_minecart",
        "minecraft:spawner_minecart"
    );

    private static final Set<String> FORBIDDEN_BLOCK_ENTITY_IDS = Set.of(
        "minecraft:command_block",
        "minecraft:repeating_command_block",
        "minecraft:chain_command_block",
        "minecraft:structure_block",
        "minecraft:jigsaw",
        "minecraft:test_block",
        "minecraft:test_instance_block"
    );

    /** Active death-event context latched around {@code .PlayerDeath} and {@code HOOK_LIVING_DEATH}. */
    static final class DeathContext {
        final LivingEntity entity;
        final DamageSource source;
        final boolean isPlayerDeath;
        boolean hasOverride;
        boolean hidden;
        Component overrideComponent;

        DeathContext(LivingEntity entity, DamageSource source, boolean isPlayerDeath) {
            this.entity = entity;
            this.source = source;
            this.isPlayerDeath = isPlayerDeath;
        }
    }

    private record StagedDeathMessage(ServerPlayer player, boolean active, boolean hidden, Component component) {}

    private static final class CraftContext {
        final ItemStack stack;
        DataComponentPatch stagedPatch;

        CraftContext(ItemStack stack) {
            this.stack = stack;
        }
    }

    private static final ThreadLocal<DeathContext> ACTIVE_DEATH = new ThreadLocal<>();
    private static final ThreadLocal<java.util.ArrayDeque<StagedDeathMessage>> STAGED_DEATH_MSG = new ThreadLocal<>();
    private static volatile boolean hasAnyStagedDeathMsg;
    private static final ThreadLocal<CraftContext> ACTIVE_CRAFT = new ThreadLocal<>();
    private static final ThreadLocal<Boolean> SUPPRESS_MARROW_CRAFT_DISPATCH = new ThreadLocal<>();

    /** Merged {@code WorldWrite.item_set_default_components} state for one item (synced via {@code MBS1_ITEM_DEFAULTS_SET}). */
    record ItemDefaultOverride(
        long itemHash,
        int mask,
        int maxStack,
        int nutrition,
        float saturation,
        boolean canAlwaysEat
    ) {
        ItemDefaultOverride {
            if (saturation == 0.0f) saturation = 0.0f;
        }

        /** Merges a validated delta onto {@code prev}, returning {@code null} when all overrides are cleared. */
        static ItemDefaultOverride merge(
            ItemDefaultOverride prev,
            long itemHash,
            int mask,
            int maxStack,
            int nutrition,
            float saturation,
            boolean canAlwaysEat
        ) {
            if (mask == 0) {
                return null;
            }
            int nextMask = prev != null ? prev.mask : 0;
            int nextStack = prev != null ? prev.maxStack : 0;
            int nextNutr = prev != null ? prev.nutrition : 0;
            float nextSat = prev != null ? prev.saturation : 0.0f;
            boolean nextAlways = prev != null && prev.canAlwaysEat;
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE) != 0) {
                nextMask = (nextMask & ~PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE)
                    | PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE;
            } else if ((mask & PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE) != 0) {
                nextMask &= ~(PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE
                    | PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE);
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) != 0) {
                nextMask = (nextMask & ~PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE)
                    | PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE;
            } else if ((mask & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE) != 0) {
                nextMask = (nextMask & ~PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE)
                    | PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE;
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0) {
                nextMask |= PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK;
                nextStack = maxStack;
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0) {
                nextMask |= PlayerOpsCodec.ITEM_DEFAULT_FOOD;
                nextNutr = nutrition;
                nextSat = saturation == 0.0f ? 0.0f : saturation;
                nextAlways = canAlwaysEat;
            }
            if (nextMask == 0) {
                return null;
            }
            if ((nextMask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) == 0) nextStack = 0;
            if ((nextMask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) == 0) {
                nextNutr = 0;
                nextSat = 0.0f;
                nextAlways = false;
            }
            return new ItemDefaultOverride(itemHash, nextMask, nextStack, nextNutr, nextSat, nextAlways);
        }
    }

    private static final Object OVERRIDE_LOCK = new Object();
    // Server-owned item default-component snapshots and merged S2C sync state (guarded by OVERRIDE_LOCK).
    private static final Map<Item, DataComponentMap> ORIGINAL_ITEM_COMPONENTS = new IdentityHashMap<>();
    private record SnbtOverrideKey(int modSlot, Item item) {}
    private static final Map<Integer, Set<Item>> SNBT_ITEMS_BY_SLOT = new java.util.HashMap<>();
    private static final LinkedHashMap<SnbtOverrideKey, CompoundTag> SERVER_SNBT_DEFAULTS = new LinkedHashMap<>();
    private static final Set<String> WARNED_SNBT_RELOAD = ConcurrentHashMap.newKeySet();
    private static final LinkedHashMap<Long, ItemDefaultOverride> SERVER_ITEM_DEFAULTS = new LinkedHashMap<>();
    private static final LinkedHashSet<Long> DIRTY_ITEM_DEFAULTS = new LinkedHashSet<>();
    private static boolean dirtyItemDefaultsFull;
    private static volatile boolean itemDefaultsSyncDirty;
    private static volatile boolean hasServerItemDefaults;
    private static volatile boolean hasServerSnbtDefaults;
    // Strictly separate remote-client S2C-mirrored overrides so disconnect/inbound packets never
    // touch an integrated server's shared BuiltInRegistries.ITEM overrides.
    private static final Map<Item, DataComponentMap> REMOTE_ORIGINAL_ITEM_COMPONENTS = new IdentityHashMap<>();
    private static final HashMap<Long, ItemDefaultOverride> REMOTE_ITEM_DEFAULTS = new HashMap<>();
    private static volatile boolean pendingRemoteFireTag;
    private static final Set<Item> MODIFIED_RUNTIME_ITEMS = ConcurrentHashMap.newKeySet();
    private static final Set<MarrowBlock> MODIFIED_SHAPE_BLOCKS = ConcurrentHashMap.newKeySet();

    private Mc264WorldOps() {}

    // ---- Death-event text context ----

    static DeathContext pushDeathContext(LivingEntity entity, DamageSource source) {
        DeathContext prev = ACTIVE_DEATH.get();
        ACTIVE_DEATH.set(entity != null ? new DeathContext(entity, source, false) : null);
        return prev;
    }

    static DeathContext pushPlayerDeathContext(ServerPlayer player, DamageSource source) {
        DeathContext prev = ACTIVE_DEATH.get();
        ACTIVE_DEATH.set(new DeathContext(player, source, true));
        return prev;
    }

    static void popDeathContext(DeathContext prev) {
        if (prev != null) {
            ACTIVE_DEATH.set(prev);
        } else {
            ACTIVE_DEATH.remove();
        }
    }

    static void popPlayerDeathContext(DeathContext prev) {
        DeathContext cur = ACTIVE_DEATH.get();
        popDeathContext(prev);
        if (cur == null || !cur.isPlayerDeath) {
            return;
        }
        ServerPlayer player = cur.entity instanceof ServerPlayer sp ? sp : null;
        if (cur.hasOverride) {
            java.util.ArrayDeque<StagedDeathMessage> q = STAGED_DEATH_MSG.get();
            if (q == null) {
                q = new java.util.ArrayDeque<>(2);
                STAGED_DEATH_MSG.set(q);
            }
            q.addLast(new StagedDeathMessage(player, true, cur.hidden, cur.overrideComponent));
            hasAnyStagedDeathMsg = true;
        } else if (hasAnyStagedDeathMsg) {
            // Isolate a nested ServerPlayer.die with no override from an outer player's staged message.
            java.util.ArrayDeque<StagedDeathMessage> q = STAGED_DEATH_MSG.get();
            if (q != null && !q.isEmpty()) {
                q.addLast(new StagedDeathMessage(player, false, false, null));
            }
        }
    }

    /** Clears any staged {@code WorldWrite.death_event_set_text} override when {@code ServerPlayer.die} exits. */
    static void clearStagedDeathMessage(ServerPlayer player) {
        if (!hasAnyStagedDeathMsg) {
            return;
        }
        java.util.ArrayDeque<StagedDeathMessage> q = STAGED_DEATH_MSG.get();
        if (q == null || q.isEmpty()) {
            return;
        }
        java.util.Iterator<StagedDeathMessage> it = q.descendingIterator();
        while (it.hasNext()) {
            if (it.next().player() == player) {
                it.remove();
                break;
            }
        }
        if (q.isEmpty()) {
            STAGED_DEATH_MSG.remove();
            hasAnyStagedDeathMsg = false;
        }
    }

    private static StagedDeathMessage peekStagedDeathMessage() {
        java.util.ArrayDeque<StagedDeathMessage> q = STAGED_DEATH_MSG.get();
        return q != null ? q.peekLast() : null;
    }

    static boolean hasAnyStagedDeathMessage() {
        return hasAnyStagedDeathMsg;
    }

    /**
     * {@code redirectInvoke} on the first {@code GameRules.get} in {@code ServerPlayer.die}
     * ({@code GameRules.SHOW_DEATH_MESSAGES}). Returns {@link Boolean#FALSE} when the active
     * {@code .PlayerDeath} override hid the message, so vanilla skips all chat broadcasts while
     * still sending {@code ClientboundPlayerCombatKillPacket(id, CommonComponents.EMPTY)}.
     */
    public static Object getShowDeathMessagesRule(
        net.minecraft.world.level.gamerules.GameRules rules,
        net.minecraft.world.level.gamerules.GameRule<?> rule
    ) {
        if (hasAnyStagedDeathMsg
            && rule == net.minecraft.world.level.gamerules.GameRules.SHOW_DEATH_MESSAGES) {
            StagedDeathMessage s = peekStagedDeathMessage();
            if (s != null && s.active() && s.hidden()) {
                return Boolean.FALSE;
            }
        }
        return rules.get(rule);
    }

    /**
     * {@code redirectInvoke} on {@code CombatTracker.getDeathMessage()} in {@code ServerPlayer.die}.
     * Replaces the {@link Component} for both the death screen and the team-scoped broadcast when
     * a mod called {@code WorldWrite.death_event_set_text} during {@code .PlayerDeath}.
     */
    public static Component resolvePlayerDeathMessage(
        net.minecraft.world.damagesource.CombatTracker tracker
    ) {
        if (hasAnyStagedDeathMsg) {
            StagedDeathMessage s = peekStagedDeathMessage();
            if (s != null && s.active()) {
                if (s.hidden()) {
                    return Component.empty();
                }
                if (s.component() != null) {
                    return s.component();
                }
            }
        }
        return tracker.getDeathMessage();
    }

    /**
     * Handles {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_DEATH_EVENT_SET_TEXT}
     * ({@code kind:u8@0, pad:u8=0@1, len:u16@2, utf8[len]@4 -> ok:u8}).
     */
    static int hcDeathEventSetText(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < com.marrow.hostcore.ServerPolicyCodec.DEATH_TEXT_SET_HDR_BYTES || in.length < inLen) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int kind = in[0] & 0xFF;
        int pad = in[1] & 0xFF;
        int len = (in[2] & 0xFF) | ((in[3] & 0xFF) << 8);
        if (pad != 0 || inLen != com.marrow.hostcore.ServerPolicyCodec.DEATH_TEXT_SET_HDR_BYTES + len) {
            return com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
        }
        out[0] = 0;
        MinecraftServer srv = ad != null && !ad.isServerStoppingOrStopped() ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            return 1;
        }
        com.marrow.hostcore.HostDiagRing diag = null;
        out[0] = applyDeathEventSetText(srv, diag, kind, in, com.marrow.hostcore.ServerPolicyCodec.DEATH_TEXT_SET_HDR_BYTES, len)
            ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Validates and applies a {@code WorldWrite.death_event_set_text} override to the active
     * {@code .PlayerDeath} context. Returns {@code false} without touching any prior override on
     * invalid input or when called outside {@code .PlayerDeath}.
     */
    static boolean applyDeathEventSetText(
        MinecraftServer srv,
        com.marrow.hostcore.HostDiagRing diag,
        int kind,
        byte[] raw,
        int off,
        int len
    ) {
        if (kind != PlayerOpsCodec.DEATH_TEXT_PLAIN && kind != PlayerOpsCodec.DEATH_TEXT_JSON) {
            return false;
        }
        int maxBytes = kind == PlayerOpsCodec.DEATH_TEXT_PLAIN
            ? com.marrow.hostcore.ServerPolicyCodec.DEATH_TEXT_PLAIN_MAX_BYTES
            : com.marrow.hostcore.ServerPolicyCodec.DEATH_TEXT_JSON_MAX_BYTES;
        if (len < 0 || len > maxBytes || (len > 0 && (raw == null || off < 0 || raw.length - off < len))) {
            return false;
        }
        DeathContext ctx = ACTIVE_DEATH.get();
        if (ctx == null || !ctx.isPlayerDeath) {
            return false;
        }
        if (len == 0) {
            ctx.hasOverride = true;
            ctx.hidden = true;
            ctx.overrideComponent = null;
            return true;
        }
        String text = com.marrow.hostcore.HudBridgeCodec.decodeStrictUtf8(raw, off, len);
        if (text == null || text.indexOf('\0') >= 0) {
            return false;
        }
        final Component comp;
        if (kind == PlayerOpsCodec.DEATH_TEXT_PLAIN) {
            if (!com.marrow.hostcore.ServerPolicyCodec.isValidPlainDeathText(text)) {
                return false;
            }
            comp = Component.literal(text);
        } else {
            com.mojang.serialization.DynamicOps<JsonElement> ops = srv != null
                ? RegistryOps.create(JsonOps.INSTANCE, srv.registryAccess())
                : JsonOps.INSTANCE;
            comp = Mc264PlayerOps.parseJsonComponent(
                ops, text, false, diag, "DEATH_TEXT_JSON_REJECTED", "DEATH_TEXT_JSON_BAD"
            );
            if (comp == null) {
                return false;
            }
            String plain = comp.getString(PlayerOpsCodec.DEATH_TEXT_MAX_BYTES + 1);
            if (plain != null && plain.indexOf('\0') >= 0) {
                return false;
            }
        }
        ctx.hasOverride = true;
        ctx.hidden = false;
        ctx.overrideComponent = comp;
        return true;
    }

    // ---- Block guard hooks (BLK_BYPASS_SPAWN_PROTECTION, BLK_PROTECT_FROM_END_PLATFORM) ----

    /**
     * Head-veto hook on {@code DedicatedServer.isUnderSpawnProtection(ServerLevel, BlockPos, Player)}.
     * Returning {@code true} makes {@code isUnderSpawnProtection} return {@code false}.
     */
    public static boolean shouldBypassSpawnProtection(ServerLevel level, BlockPos pos) {
        if (level == null || pos == null || !level.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) {
            return false;
        }
        Block block = level.getBlockState(pos).getBlock();
        return block instanceof MarrowBlock mb && mb.bypassesSpawnProtection();
    }

    /**
     * Redirect hook on {@code BlockState.is(Object)} inside
     * {@code EndPlatformFeature.createEndPlatform(ServerLevelAccessor, BlockPos, boolean)}.
     * Returning {@code true} skips both {@code destroyBlock} and {@code setBlockAndUpdate}.
     */
    public static boolean shouldSkipEndPlatformReplace(BlockState existing, Object targetBlock) {
        if (existing == null) {
            return false;
        }
        if (targetBlock instanceof Block b && existing.is(b)) {
            return true;
        }
        return existing.getBlock() instanceof MarrowBlock mb && mb.isProtectedFromEndPlatform();
    }

    // ---- onCraftedBy dispatch (EV_FLAG_ITEM_CRAFTED) ----

    /** Returns {@code true} for Marrow item subclasses that override {@code Item.onCraftedBy}. */
    static boolean isMarrowCraftedItem(Item item) {
        return item instanceof MarrowItem
            || item instanceof MarrowBlockItem
            || item instanceof MarrowRangedItems.HashedMarrowItem;
    }

    /** Returns the cached registry hash for a Marrow item subclass, or {@code 0L} for other items. */
    static long marrowItemHash(Item item) {
        if (item instanceof MarrowItem mi) {
            return mi.itemHash();
        }
        if (item instanceof MarrowBlockItem mbi) {
            return mbi.itemHash();
        }
        if (item instanceof MarrowRangedItems.HashedMarrowItem hmi) {
            return hmi.marrowItemHash();
        }
        return 0L;
    }

    static boolean isMarrowCraftDispatchSuppressed() {
        return Boolean.TRUE.equals(SUPPRESS_MARROW_CRAFT_DISPATCH.get());
    }

    /**
     * Called from {@link MarrowItem}, {@link MarrowBlockItem}, and {@link MarrowRangedItems}
     * {@code onCraftedBy} overrides. Suppressed when entered through
     * {@link #onItemStackCraftedBy} or {@link #onCraftingMenuQuickCraft} so each craft fires once
     * with the exact crafted amount while direct pre-move calls (such as
     * {@code CraftingMenu.quickMoveStack}) can still patch the live stack via
     * {@code item_crafted_set_meta}.
     */
    static void onItemCraftedBy(HostCoreRuntime runtime, ItemStack stack, Player player, long itemHash) {
        if (runtime == null || stack == null || stack.isEmpty() || itemHash == 0L
            || !(player instanceof ServerPlayer sp)) {
            return;
        }
        if (sp.level().isClientSide() || runtime.isInNativeDispatch()
            || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L
            || isMarrowCraftDispatchSuppressed()) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        dispatchItemCrafted(ad, runtime, stack, sp, itemHash, stack.getCount(), true);
    }

    /**
     * {@code redirectInvoke} hook replacing {@code Item.onCraftedBy(ItemStack, Player)} inside
     * {@code ItemStack.onCraftedBy(Player, int)}. Runs {@code item.onCraftedBy} first so
     * {@code onCraftedPostProcess} (for example {@code MapItem}) completes before {@code meta_id}
     * is interned, then dispatches {@link HostCoreRuntime#EV_FLAG_ITEM_CRAFTED} once with the exact
     * {@code amount} for both vanilla and Marrow items (skipping {@code amount <= 0}, such as
     * {@code FurnaceResultSlot}/{@code MerchantResultSlot} post-quick-move {@code onTake}).
     * {@code item_crafted_set_meta} remains restricted to Marrow item subclasses.
     */
    public static void onItemStackCraftedBy(Item item, ItemStack stack, Player player, int amount) {
        if (item == null) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        HostCoreRuntime runtime = ad != null ? ad.runtime() : null;
        if (runtime == null || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L
            || stack == null || stack.isEmpty() || !(player instanceof ServerPlayer sp)
            || sp.level().isClientSide()) {
            item.onCraftedBy(stack, player);
            return;
        }
        if (isMarrowCraftedItem(item)) {
            boolean alreadySuppressed = isMarrowCraftDispatchSuppressed();
            if (!alreadySuppressed) {
                SUPPRESS_MARROW_CRAFT_DISPATCH.set(Boolean.TRUE);
            }
            try {
                item.onCraftedBy(stack, player);
            } finally {
                if (!alreadySuppressed) {
                    SUPPRESS_MARROW_CRAFT_DISPATCH.remove();
                }
            }
            if (alreadySuppressed || amount <= 0 || stack.isEmpty() || runtime.isInNativeDispatch()) {
                return;
            }
            long itemHash = marrowItemHash(item);
            if (itemHash == 0L) {
                return;
            }
            dispatchItemCrafted(ad, runtime, stack, sp, itemHash, amount, true);
            return;
        }
        item.onCraftedBy(stack, player);
        if (amount <= 0 || stack.isEmpty() || runtime.isInNativeDispatch()) {
            return;
        }
        long itemHash = Mc264PortBeOps.itemHashOf(item);
        if (itemHash == 0L) {
            return;
        }
        dispatchItemCrafted(ad, runtime, stack, sp, itemHash, amount, false);
    }

    /**
     * {@code redirectInvoke} hook replacing {@code Slot.onQuickCraft(ItemStack, ItemStack)} inside
     * {@code CraftingMenu.quickMoveStack}. Suppresses the duplicate Marrow-item
     * {@link HostCoreRuntime#EV_FLAG_ITEM_CRAFTED} dispatch on the pre-move copy because
     * {@code CraftingMenu.quickMoveStack} already invoked {@code Item.onCraftedBy} on the live
     * stack before {@code moveItemStackTo}; vanilla items and {@code Stats.ITEM_CRAFTED} still run
     * normally.
     */
    public static void onCraftingMenuQuickCraft(Slot slot, ItemStack remaining, ItemStack original) {
        if (slot == null) {
            return;
        }
        if (original == null || original.isEmpty() || !isMarrowCraftedItem(original.getItem())) {
            slot.onQuickCraft(remaining, original);
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        onCraftingMenuQuickCraft(ad != null ? ad.runtime() : null, slot, remaining, original);
    }

    static void onCraftingMenuQuickCraft(
        HostCoreRuntime runtime,
        Slot slot,
        ItemStack remaining,
        ItemStack original
    ) {
        if (slot == null) {
            return;
        }
        if (runtime == null || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L
            || original == null || original.isEmpty() || !isMarrowCraftedItem(original.getItem())) {
            slot.onQuickCraft(remaining, original);
            return;
        }
        boolean alreadySuppressed = isMarrowCraftDispatchSuppressed();
        if (!alreadySuppressed) {
            SUPPRESS_MARROW_CRAFT_DISPATCH.set(Boolean.TRUE);
        }
        try {
            slot.onQuickCraft(remaining, original);
        } finally {
            if (!alreadySuppressed) {
                SUPPRESS_MARROW_CRAFT_DISPATCH.remove();
            }
        }
    }

    private static void dispatchItemCrafted(
        Mc264Adapter ad,
        HostCoreRuntime runtime,
        ItemStack stack,
        ServerPlayer sp,
        long itemHash,
        int count,
        boolean allowSetMeta
    ) {
        if (count <= 0 || itemHash == 0L || runtime.isInNativeDispatch()) {
            return;
        }
        int metaId = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        BlockPos pos = sp.blockPosition();
        Mc264Adapter.refreshActingPlayer(sp);
        dispatchItemCraftedRaw(
            runtime,
            stack,
            sp.getId(),
            Mc264Adapter.dimensionId(sp.level()),
            pos.getX(), pos.getY(), pos.getZ(),
            sp.isShiftKeyDown(),
            sp.isCreative(),
            itemHash,
            count,
            metaId,
            allowSetMeta
        );
    }

    static boolean dispatchItemCraftedRaw(
        HostCoreRuntime runtime,
        ItemStack stack,
        long playerEntityId,
        int dimId,
        int x,
        int y,
        int z,
        boolean sneaking,
        boolean creative,
        long itemHash,
        int count,
        int metaId,
        boolean allowSetMeta
    ) {
        if (runtime == null || itemHash == 0L || count <= 0 || runtime.isInNativeDispatch()
            || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return false;
        }
        CraftContext prev = ACTIVE_CRAFT.get();
        CraftContext ctx = (allowSetMeta && stack != null) ? new CraftContext(stack) : null;
        if (ctx != null) {
            ACTIVE_CRAFT.set(ctx);
        } else if (prev != null) {
            ACTIVE_CRAFT.remove();
        }
        try {
            runtime.dispatchItemUseLifecycle(
                playerEntityId,
                dimId,
                x, y, z,
                0,
                sneaking,
                creative,
                itemHash,
                count,
                metaId,
                HostCoreRuntime.EV_FLAG_ITEM_CRAFTED,
                count
            );
            if (ctx != null && ctx.stagedPatch != null) {
                stack.applyComponents(ctx.stagedPatch);
            }
            return true;
        } finally {
            if (prev != null) {
                ACTIVE_CRAFT.set(prev);
            } else if (ctx != null) {
                ACTIVE_CRAFT.remove();
            }
        }
    }

    /**
     * {@code afterInvoke} hook inside {@code ItemStack.applyDamage} right after {@code Consumer.accept(copy)}.
     * Dispatches {@link HostCoreRuntime#EV_FLAG_ITEM_BROKEN} on {@code HOOK_ITEM_ACTION} for Marrow items
     * with the pre-shrink copy's interned {@code meta_id}.
     */
    private static final ThreadLocal<net.minecraft.world.entity.EquipmentSlot> ACTIVE_BREAK_SLOT = new ThreadLocal<>();

    /**
     * Redirects the 4-arg {@code ItemStack.hurtAndBreak} call inside
     * {@code ItemStack.hurtAndBreak(int, LivingEntity, EquipmentSlot)} so {@link #onItemBroken}
     * knows the canonical player inventory slot when a {@link ServerPlayer}'s item breaks.
     */
    public static void onHurtAndBreakWithSlot(
        ItemStack stack,
        int amount,
        ServerLevel level,
        ServerPlayer sp,
        java.util.function.Consumer<ItemStack> onBreak,
        net.minecraft.world.entity.EquipmentSlot slot
    ) {
        if (sp == null || slot == null) {
            stack.hurtAndBreak(amount, level, sp, onBreak);
            return;
        }
        net.minecraft.world.entity.EquipmentSlot prev = ACTIVE_BREAK_SLOT.get();
        ACTIVE_BREAK_SLOT.set(slot);
        try {
            stack.hurtAndBreak(amount, level, sp, onBreak);
        } finally {
            if (prev == null) {
                ACTIVE_BREAK_SLOT.remove();
            } else {
                ACTIVE_BREAK_SLOT.set(prev);
            }
        }
    }

    static int encodeBrokenSlot(ServerPlayer sp, net.minecraft.world.entity.EquipmentSlot slot) {
        if (slot == null) return 0;
        return switch (slot) {
            case MAINHAND -> (sp != null && sp.getInventory() != null) ? sp.getInventory().getSelectedSlot() + 1 : 0;
            case FEET -> 37;
            case LEGS -> 38;
            case CHEST -> 39;
            case HEAD -> 40;
            case OFFHAND -> 41;
            default -> 0;
        };
    }

    public static void onItemBroken(ItemStack brokenCopy, ServerPlayer sp) {
        if (sp == null || brokenCopy == null || brokenCopy.isEmpty() || sp.level().isClientSide()) {
            return;
        }
        Item item = brokenCopy.getItem();
        long itemHash = marrowItemHash(item);
        if (itemHash == 0L) {
            if (!Mc264ItemBreaks.isActive() || !Mc264ItemBreaks.matches(item)) {
                return;
            }
            itemHash = Mc264PortBeOps.itemHashOf(item);
            if (itemHash == 0L) {
                return;
            }
        }
        Mc264Adapter ad = Mc264Adapter.active();
        if (ad == null) {
            return;
        }
        HostCoreRuntime runtime = ad.runtime();
        if (runtime == null || runtime.isInNativeDispatch()
            || (runtime.activeHooksMask() & HostAbi.HOOK_ITEM_ACTION) == 0L) {
            return;
        }
        int metaId = ComponentInternBridge.META_ID_EMPTY;
        if (!brokenCopy.getComponentsPatch().isEmpty()) {
            // ItemStack.applyDamage sets damage >= maxDamage before copying; clamp a scratch copy to
            // maxDamage - 1 so ItemStack component validation preserves custom_data / MCP1 / enchants.
            ItemStack toIntern = brokenCopy;
            int maxDmg = brokenCopy.getMaxDamage();
            if (brokenCopy.isDamageableItem() && maxDmg > 0 && brokenCopy.getDamageValue() >= maxDmg) {
                toIntern = brokenCopy.copy();
                toIntern.setDamageValue(maxDmg - 1);
            }
            if (!toIntern.getComponentsPatch().isEmpty()) {
                metaId = ad.internItemStackMeta(toIntern);
            }
        }
        BlockPos pos = sp.blockPosition();
        Mc264Adapter.refreshActingPlayer(sp);
        runtime.dispatchItemUseLifecycle(
            sp.getId(),
            Mc264Adapter.dimensionId(sp.level()),
            pos.getX(), pos.getY(), pos.getZ(),
            ACTIVE_BREAK_SLOT.get() == net.minecraft.world.entity.EquipmentSlot.OFFHAND ? 1 : 0,
            sp.isShiftKeyDown(),
            sp.isCreative(),
            itemHash,
            brokenCopy.getCount(),
            metaId,
            HostCoreRuntime.EV_FLAG_ITEM_BROKEN,
            encodeBrokenSlot(sp, ACTIVE_BREAK_SLOT.get())
        );
    }

    // ---- Cleanup / reversible restore ----

    /** Restores all runtime item default-component overrides, item runtime props, and block shape overrides. */
    static void resetAll() {
        ACTIVE_DEATH.remove();
        STAGED_DEATH_MSG.remove();
        hasAnyStagedDeathMsg = false;
        Mc264CropQueryOps.reset();
        synchronized (OVERRIDE_LOCK) {
            restoreRemoteItemDefaultsLocked();
            boolean restored = false;
            for (Map.Entry<Item, DataComponentMap> e : ORIGINAL_ITEM_COMPONENTS.entrySet()) {
                try {
                    Holder.Reference<Item> ref = itemHolder(e.getKey());
                    if (ref != null && ref.isBound()) {
                        ref.bindComponents(e.getValue());
                        restored = true;
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort restore during shutdown/unload.
                }
            }
            ORIGINAL_ITEM_COMPONENTS.clear();
            SNBT_ITEMS_BY_SLOT.clear();
            SERVER_SNBT_DEFAULTS.clear();
            WARNED_SNBT_RELOAD.clear();
            SERVER_ITEM_DEFAULTS.clear();
            DIRTY_ITEM_DEFAULTS.clear();
            dirtyItemDefaultsFull = false;
            itemDefaultsSyncDirty = false;
            hasServerItemDefaults = false;
            hasServerSnbtDefaults = false;
            if (restored) {
                VarHandle.fullFence();
            }
        }
        for (Item item : MODIFIED_RUNTIME_ITEMS) {
            if (item instanceof MarrowItem mi) {
                mi.resetRuntimeProps();
            } else if (item instanceof MarrowBlockItem mbi) {
                mbi.resetRuntimeProps();
            }
        }
        MODIFIED_RUNTIME_ITEMS.clear();
        for (MarrowBlock mb : MODIFIED_SHAPE_BLOCKS) {
            mb.clearShapeOverride();
        }
        MODIFIED_SHAPE_BLOCKS.clear();
    }

    // ---- Sync-op dispatcher (PlayerOpsCodec 20..29, 32; server thread, plus client-thread cooldown read) ----

    static int handleSyncCall(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int op,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        return switch (op) {
            case PlayerOpsCodec.SYNC_OP_DEATH_EVENT_TEXT ->
                syncDeathEventText(srv, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_WORLD_BORDER ->
                syncWorldBorder(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_PLAYER_ITEM_COOLDOWN ->
                syncPlayerItemCooldown(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_COMPONENT_INTERN_SNBT ->
                syncComponentInternSnbt(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ITEM_SET_RUNTIME_PROPS ->
                syncItemSetRuntimeProps(adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ITEM_CRAFTED_SET_META ->
                syncItemCraftedSetMeta(adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS ->
                syncItemSetDefaultComponents(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_BLOCK_SET_SHAPE_OVERRIDE ->
                syncBlockSetShapeOverride(in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_OPEN_VANILLA_MENU ->
                syncOpenVanillaMenu(srv, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_COMPONENT_SET_CONTAINER ->
                syncComponentSetContainer(srv, adapter, in, inLen, out, outCap);
            case PlayerOpsCodec.SYNC_OP_SPAWN_ENTITY_NBT ->
                syncSpawnEntityNbt(srv, adapter, in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static int syncDeathEventText(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 4 || outCap < 12) {
            return -1;
        }
        int kind = in[0] & 0xFF;
        if (in[1] != 0 || in[2] != 0 || in[3] != 0 || kind > PlayerOpsCodec.DEATH_TEXT_MSG_ID) {
            PlayerOpsCodec.putLe64(out, 0, -2L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        DeathContext ctx = ACTIVE_DEATH.get();
        if (ctx == null || (ctx.entity == null && !ctx.hasOverride)) {
            PlayerOpsCodec.putLe64(out, 0, -1L);
            PlayerOpsCodec.putLe32(out, 8, 0);
            return 12;
        }
        String text;
        if (kind == PlayerOpsCodec.DEATH_TEXT_MSG_ID) {
            if (ctx.source == null) {
                PlayerOpsCodec.putLe64(out, 0, -1L);
                PlayerOpsCodec.putLe32(out, 8, 0);
                return 12;
            }
            text = ctx.source.getMsgId();
        } else if (ctx.hasOverride && ctx.hidden) {
            text = "";
        } else {
            Component comp = ctx.hasOverride
                ? ctx.overrideComponent
                : (ctx.source != null
                    ? ctx.source.getLocalizedDeathMessage(ctx.entity)
                    : ctx.entity.getCombatTracker().getDeathMessage());
            if (comp == null) {
                PlayerOpsCodec.putLe64(out, 0, -1L);
                PlayerOpsCodec.putLe32(out, 8, 0);
                return 12;
            }
            if (kind == PlayerOpsCodec.DEATH_TEXT_PLAIN) {
                text = comp.getString();
            } else {
                com.mojang.serialization.DynamicOps<JsonElement> ops = srv != null
                    ? RegistryOps.create(JsonOps.INSTANCE, srv.registryAccess())
                    : JsonOps.INSTANCE;
                DataResult<JsonElement> enc = ComponentSerialization.CODEC.encodeStart(ops, comp);
                JsonElement el = enc.result().orElse(null);
                if (el == null) {
                    PlayerOpsCodec.putLe64(out, 0, -1L);
                    PlayerOpsCodec.putLe32(out, 8, 0);
                    return 12;
                }
                text = el.toString();
            }
        }
        if (text == null) {
            text = "";
        }
        byte[] raw = text.getBytes(StandardCharsets.UTF_8);
        int total = truncateUtf8(raw, Math.min(raw.length, PlayerOpsCodec.DEATH_TEXT_MAX_BYTES));
        int copied = Math.min(total, outCap - 12);
        PlayerOpsCodec.putLe64(out, 0, total);
        PlayerOpsCodec.putLe32(out, 8, copied);
        if (copied > 0) {
            System.arraycopy(raw, 0, out, 12, copied);
        }
        return 12 + copied;
    }

    static int truncateUtf8(byte[] utf8, int maxLen) {
        if (utf8 == null || maxLen <= 0) {
            return 0;
        }
        if (maxLen >= utf8.length) {
            return utf8.length;
        }
        int end = maxLen;
        while (end > 0 && (utf8[end] & 0xC0) == 0x80) {
            end--;
        }
        return end;
    }

    /**
     * Handles {@link PlayerOpsCodec#SYNC_OP_WORLD_BORDER} on both server and client threads.
     * On the server thread, resolves {@code adapter.levelForDim(dim)}. On the client thread (even
     * in singleplayer, so the read stays side-local and never races the server thread), reads
     * {@code ClientLevel} via {@link Mc264BlockOps#clientLookup()} when {@code dim} matches its
     * dimension ID, keeping zero {@code net.minecraft.client.*} references in this class.
     */
    static int syncWorldBorder(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        int needOut = 1 + PlayerOpsCodec.WORLD_BORDER_WIRE_BYTES;
        if (in == null || out == null || inLen != 4 || in.length < 4 || outCap < needOut || out.length < needOut) {
            return -1;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        boolean onServerThread = srv != null && srv.isSameThread();
        Level lvl;
        if (onServerThread) {
            lvl = adapter != null ? adapter.levelForDim(dim) : null;
        } else {
            if (adapter == null) {
                return -1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            Mc264BlockOps.ClientLookup cl = Mc264BlockOps.clientLookup();
            if (rt == null || rt.isDedicatedServer() || cl == null || !cl.isClientThread()) {
                return -1;
            }
            lvl = matchClientWorldBorderLevel(cl.clientLevel(), dim);
        }
        return encodeWorldBorderReply(lvl != null ? lvl.getWorldBorder() : null, out);
    }

    /** Returns {@code clientLevel} iff non-null and its dimension ID equals {@code dim}. */
    static Level matchClientWorldBorderLevel(Level clientLevel, int dim) {
        if (clientLevel == null) {
            return null;
        }
        return Mc264Adapter.dimensionId(clientLevel) == dim ? clientLevel : null;
    }

    /** Encodes a {@code SYNC_OP_WORLD_BORDER} reply ({@code 1 B} absent, {@code 81 B} present). */
    static int encodeWorldBorderReply(WorldBorder wb, byte[] out) {
        if (wb == null) {
            out[0] = 0;
            return 1;
        }
        out[0] = 1;
        encodeWorldBorder(
            out, 1,
            wb.getCenterX(), wb.getCenterZ(), wb.getSize(),
            wb.getMinX(), wb.getMinZ(), wb.getMaxX(), wb.getMaxZ(),
            wb.getDamagePerBlock(), wb.getSafeZone(),
            wb.getWarningBlocks(), wb.getWarningTime()
        );
        return 1 + PlayerOpsCodec.WORLD_BORDER_WIRE_BYTES;
    }

    static void encodeWorldBorder(
        byte[] dst, int off,
        double cx, double cz, double size,
        double minX, double minZ, double maxX, double maxZ,
        double dmgPerBlock, double safeZone,
        int warnBlocks, int warnTime
    ) {
        PlayerOpsCodec.putLe64(dst, off, Double.doubleToRawLongBits(safeF64(cx)));
        PlayerOpsCodec.putLe64(dst, off + 8, Double.doubleToRawLongBits(safeF64(cz)));
        PlayerOpsCodec.putLe64(dst, off + 16, Double.doubleToRawLongBits(safeF64(size)));
        PlayerOpsCodec.putLe64(dst, off + 24, Double.doubleToRawLongBits(safeF64(minX)));
        PlayerOpsCodec.putLe64(dst, off + 32, Double.doubleToRawLongBits(safeF64(minZ)));
        PlayerOpsCodec.putLe64(dst, off + 40, Double.doubleToRawLongBits(safeF64(maxX)));
        PlayerOpsCodec.putLe64(dst, off + 48, Double.doubleToRawLongBits(safeF64(maxZ)));
        PlayerOpsCodec.putLe64(dst, off + 56, Double.doubleToRawLongBits(safeF64(dmgPerBlock)));
        PlayerOpsCodec.putLe64(dst, off + 64, Double.doubleToRawLongBits(safeF64(safeZone)));
        PlayerOpsCodec.putLe32(dst, off + 72, warnBlocks);
        PlayerOpsCodec.putLe32(dst, off + 76, warnTime);
    }

    private static double safeF64(double v) {
        return Double.isFinite(v) ? v : 0.0;
    }

    static int syncPlayerItemCooldown(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 16 || in.length < 16 || outCap < 4 || out.length < 4) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int pad = PlayerOpsCodec.le32(in, 4);
        long itemHash = PlayerOpsCodec.le64(in, 8);
        boolean onServerThread = srv != null && srv.isSameThread();
        if (!onServerThread) {
            if (adapter == null) {
                return -1;
            }
            HostCoreRuntime rt = adapter.hostRuntime();
            if (rt == null || rt.isDedicatedServer() || !Mc264BlockOps.isClientThread()) {
                return -1;
            }
        }
        if (pad != 0 || itemHash == 0L || adapter == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Player player;
        if (onServerThread) {
            player = (mcId != 0 && srv.getPlayerList() != null) ? findPlayer(srv, mcId) : null;
        } else {
            player = Mc264BlockOps.resolveClientLocalPlayer(mcId);
        }
        if (player == null) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        ItemCooldowns cds = player.getCooldowns();
        float pct = cds != null ? cds.getCooldownPercent(new ItemStack(item), 0.0f) : 0.0f;
        if (!Float.isFinite(pct) || pct <= 0.0f) {
            pct = 0.0f;
        } else if (pct > 1.0f) {
            pct = 1.0f;
        }
        PlayerOpsCodec.putLe32(out, 0, Float.floatToRawIntBits(pct));
        return 4;
    }

    private static int syncComponentInternSnbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (inLen < 12 || outCap < 4) {
            return -1;
        }
        int baseMetaId = PlayerOpsCodec.le32(in, 0);
        int kind = in[4] & 0xFF;
        int snbtLen = PlayerOpsCodec.le32(in, 8);
        if (in[5] != 0 || in[6] != 0 || in[7] != 0
            || baseMetaId == ComponentInternBridge.META_ID_INVALID
            || (kind != PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA && kind != PlayerOpsCodec.SNBT_ITEM_COMPONENTS)
            || snbtLen < 0 || snbtLen > PlayerOpsCodec.componentInternSnbtMaxBytes(kind)
            || 12 + snbtLen != inLen) {
            PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
            return 4;
        }
        int result = internSnbt(srv, adapter, baseMetaId, kind, in, 12, snbtLen);
        PlayerOpsCodec.putLe32(out, 0, result);
        return 4;
    }

    /**
     * Parses and validates a bounded SNBT compound as either {@code minecraft:custom_data} or a
     * {@link DataComponentPatch} against {@code registries}. Returns {@link DataComponentPatch#EMPTY}
     * for {@code {}}, or {@code null} on malformed or forbidden input.
     */
    static DataComponentPatch parseComponentPatchSnbt(
        net.minecraft.core.HolderLookup.Provider registries, int kind, byte[] buf, int off, int len
    ) {
        return parseComponentPatchSnbt(registries, kind, buf, off, len, true);
    }

    /**
     * Parses and validates a bounded SNBT compound, enabling 64 KiB / 8,192-node entity SNBT bounds
     * for {@link PlayerOpsCodec#SNBT_ITEM_COMPONENTS} only when {@code allowEntityBounds} is
     * {@code true} (server {@code WorldWrite.component_intern_snbt}).
     */
    static DataComponentPatch parseComponentPatchSnbt(
        net.minecraft.core.HolderLookup.Provider registries,
        int kind,
        byte[] buf,
        int off,
        int len,
        boolean allowEntityBounds
    ) {
        if (registries == null) {
            return null;
        }
        CompoundTag parsed = (allowEntityBounds && kind == PlayerOpsCodec.SNBT_ITEM_COMPONENTS)
            ? parseBoundedEntitySnbt(buf, off, len)
            : parseBoundedSnbt(buf, off, len);
        if (parsed == null) {
            return null;
        }
        if (parsed.isEmpty()) {
            return DataComponentPatch.EMPTY;
        }
        if (kind == PlayerOpsCodec.SNBT_ITEM_CUSTOM_DATA) {
            if (containsMarrowWrapperKey(parsed)) {
                return null;
            }
            return DataComponentPatch.builder()
                .set(DataComponents.CUSTOM_DATA, CustomData.of(parsed))
                .build();
        }
        if (kind != PlayerOpsCodec.SNBT_ITEM_COMPONENTS || !validateComponentPatchTag(parsed)) {
            return null;
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, registries);
        DataResult<DataComponentPatch> dec = DataComponentPatch.CODEC.parse(ops, parsed);
        DataComponentPatch patch = dec.result().orElse(null);
        if (patch == null) {
            return null;
        }
        CustomData cd = patch.split().added().get(DataComponents.CUSTOM_DATA);
        if (cd != null && containsMarrowWrapperKey(cd.copyTag())) {
            return null;
        }
        return patch;
    }

    private static int internSnbt(
        MinecraftServer srv, Mc264Adapter adapter, int baseMetaId, int kind, byte[] buf, int off, int len
    ) {
        DataComponentPatch patch = parseComponentPatchSnbt(srv.registryAccess(), kind, buf, off, len);
        if (patch == null) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        if (patch.isEmpty()) {
            return baseMetaId;
        }
        byte[] overlay;
        try {
            overlay = adapter.stackSerializer().encodePatch(patch);
        } catch (RuntimeException e) {
            return ComponentInternBridge.META_ID_INVALID;
        }
        return adapter.itemComponents().mergeAndIntern(baseMetaId, overlay);
    }

    private static int syncItemSetRuntimeProps(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 16 || outCap < 1) {
            return -1;
        }
        long itemHash = PlayerOpsCodec.le64(in, 0);
        int useTicks = PlayerOpsCodec.le32(in, 8);
        int mask = in[12] & 0xFF;
        int enabledByte = in[13] & 0xFF;
        int pad = PlayerOpsCodec.le16(in, 14);
        int nestBits = mask & PlayerOpsCodec.ITEM_RT_CONTAINER_NEST_MASK;
        int indBoth = PlayerOpsCodec.ITEM_RT_INDESTRUCTIBLE_ON | PlayerOpsCodec.ITEM_RT_INDESTRUCTIBLE_OFF;
        if (pad != 0 || itemHash == 0L || (mask & ~PlayerOpsCodec.ITEM_RT_MASK) != 0 || enabledByte > 1
            || (nestBits != 0 && (nestBits & (nestBits - 1)) != 0)
            || (mask & indBoth) == indBoth) {
            out[0] = 0;
            return 1;
        }
        if ((mask & PlayerOpsCodec.ITEM_RT_USE_DURATION) != 0
            && (useTicks < -1 || useTicks > PlayerOpsCodec.ITEM_USE_DURATION_MAX_TICKS)) {
            out[0] = 0;
            return 1;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        boolean ok = false;
        if (item instanceof MarrowItem mi) {
            if (mask == 0) {
                mi.resetRuntimeProps();
                MODIFIED_RUNTIME_ITEMS.remove(mi);
            } else {
                mi.setRuntimeProps(mask, useTicks, enabledByte != 0);
                MODIFIED_RUNTIME_ITEMS.add(mi);
            }
            ok = true;
        } else if (item instanceof MarrowBlockItem mbi) {
            if (mask == 0) {
                mbi.resetRuntimeProps();
                MODIFIED_RUNTIME_ITEMS.remove(mbi);
            } else {
                mbi.setRuntimeProps(mask, useTicks, enabledByte != 0);
                MODIFIED_RUNTIME_ITEMS.add(mbi);
            }
            ok = true;
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static int syncItemCraftedSetMeta(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 4 || outCap < 1) {
            return -1;
        }
        int metaId = PlayerOpsCodec.le32(in, 0);
        CraftContext ctx = ACTIVE_CRAFT.get();
        if (ctx == null || ctx.stack == null || ctx.stack.isEmpty()
            || metaId == ComponentInternBridge.META_ID_INVALID) {
            out[0] = 0;
            return 1;
        }
        if (metaId == ComponentInternBridge.META_ID_EMPTY) {
            ctx.stagedPatch = DataComponentPatch.EMPTY;
            out[0] = 1;
            return 1;
        }
        if (adapter == null || adapter.runtime() == null || adapter.stackSerializer() == null) {
            out[0] = 0;
            return 1;
        }
        byte[] raw = adapter.runtime().componentBridge().lookupBytes(metaId);
        if (raw == null) {
            out[0] = 0;
            return 1;
        }
        DataComponentPatch patch = adapter.stackSerializer().decodePatch(raw);
        if (patch == null) {
            out[0] = 0;
            return 1;
        }
        ItemStack probe = ctx.stack.copyWithCount(1);
        try {
            probe.applyComponents(patch);
        } catch (RuntimeException e) {
            out[0] = 0;
            return 1;
        }
        if (ItemStack.validateStrict(probe).error().isPresent()) {
            out[0] = 0;
            return 1;
        }
        ctx.stagedPatch = patch;
        out[0] = 1;
        return 1;
    }

    static boolean isValidItemDefaultMask(int mask) {
        if ((mask & ~PlayerOpsCodec.ITEM_DEFAULT_MASK) != 0) {
            return false;
        }
        int eqBoth = PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE | PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE;
        if ((mask & eqBoth) == eqBoth) {
            return false;
        }
        int fireBoth = PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE | PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE;
        return (mask & fireBoth) != fireBoth;
    }

    private static int syncItemSetDefaultComponents(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (inLen != 20 || outCap < 1) {
            return -1;
        }
        long itemHash = PlayerOpsCodec.le64(in, 0);
        int nutrition = PlayerOpsCodec.le32(in, 8);
        float saturation = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 12));
        int mask = in[16] & 0xFF;
        int maxStack = in[17] & 0xFF;
        int alwaysEat = in[18] & 0xFF;
        int pad = in[19] & 0xFF;
        if (pad != 0 || itemHash == 0L || !isValidItemDefaultMask(mask) || alwaysEat > 1) {
            out[0] = 0;
            return 1;
        }
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0
            && (maxStack < 1 || maxStack > PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK_CAP)) {
            out[0] = 0;
            return 1;
        }
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0
            && (nutrition < 0 || nutrition > PlayerOpsCodec.ITEM_DEFAULT_MAX_NUTRITION
                || !Float.isFinite(saturation) || saturation < 0.0f
                || saturation > PlayerOpsCodec.ITEM_DEFAULT_MAX_SATURATION)) {
            out[0] = 0;
            return 1;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            out[0] = 0;
            return 1;
        }
        if (mask != 0) {
            synchronized (OVERRIDE_LOCK) {
                if (!SERVER_ITEM_DEFAULTS.containsKey(Long.valueOf(itemHash))
                    && SERVER_ITEM_DEFAULTS.size() >= HostCallCodec.MBS1_ITEM_DEFAULTS_MAX_ITEMS) {
                    out[0] = 0;
                    return 1;
                }
            }
        }
        HolderLookup.Provider regs = srv != null ? srv.registryAccess() : null;
        boolean ok = applyItemDefaultComponents(item, mask, maxStack, nutrition, saturation, alwaysEat != 0, regs);
        if (ok) {
            recordServerItemDefault(itemHash, mask, maxStack, nutrition, saturation, alwaysEat != 0);
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    static boolean applyItemDefaultComponents(
        Item item, int mask, int maxStack, int nutrition, float saturation, boolean canAlwaysEat
    ) {
        return applyItemDefaultComponents(item, mask, maxStack, nutrition, saturation, canAlwaysEat, null);
    }

    static boolean applyItemDefaultComponents(
        Item item,
        int mask,
        int maxStack,
        int nutrition,
        float saturation,
        boolean canAlwaysEat,
        HolderLookup.Provider registries
    ) {
        if (item == null || item == Items.AIR || !isValidItemDefaultMask(mask)) {
            return false;
        }
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            return false;
        }
        DamageResistant fireRes = null;
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) != 0) {
            if (registries == null) {
                return false;
            }
            Optional<? extends HolderLookup.RegistryLookup<DamageType>> dtLookup = registries.lookup(Registries.DAMAGE_TYPE);
            if (dtLookup.isEmpty()) {
                return false;
            }
            Optional<HolderSet.Named<DamageType>> fireTag = dtLookup.get().get(DamageTypeTags.IS_FIRE);
            if (fireTag.isEmpty()) {
                return false;
            }
            fireRes = new DamageResistant(fireTag.get());
        }
        synchronized (OVERRIDE_LOCK) {
            if (mask == 0) {
                DataComponentMap orig = ORIGINAL_ITEM_COMPONENTS.remove(item);
                if (orig != null) {
                    ref.bindComponents(orig);
                }
                if (!SERVER_SNBT_DEFAULTS.isEmpty()) {
                    SERVER_SNBT_DEFAULTS.keySet().removeIf(k -> k.item() == item);
                    hasServerSnbtDefaults = !SERVER_SNBT_DEFAULTS.isEmpty();
                }
                return true;
            }
            DataComponentMap current = ref.components();
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0
                && maxStack > 1 && current.has(DataComponents.MAX_DAMAGE)) {
                return false;
            }
            DataComponentMap orig = ORIGINAL_ITEM_COMPONENTS.putIfAbsent(item, current);
            if (orig == null) {
                orig = current;
            }
            DataComponentMap.Builder b = DataComponentMap.builder().addAll(current);
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0) {
                b.set(DataComponents.MAX_STACK_SIZE, Integer.valueOf(maxStack));
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0) {
                b.set(DataComponents.FOOD, new FoodProperties(nutrition, saturation, canAlwaysEat));
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE) != 0) {
                b.set(DataComponents.EQUIPPABLE, null);
            } else if ((mask & PlayerOpsCodec.ITEM_DEFAULT_RESTORE_EQUIPPABLE) != 0) {
                b.set(DataComponents.EQUIPPABLE, orig.get(DataComponents.EQUIPPABLE));
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) != 0) {
                b.set(DataComponents.DAMAGE_RESISTANT, fireRes);
            } else if ((mask & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE) != 0) {
                b.set(DataComponents.DAMAGE_RESISTANT, null);
            }
            ref.bindComponents(b.build());
            return true;
        }
    }

    /** Restores default {@link DataComponentMap} overrides applied via SNBT by {@code modSlot}. */
    static void clearDefaultComponentOverridesForSlot(int modSlot) {
        synchronized (OVERRIDE_LOCK) {
            Set<Item> items = SNBT_ITEMS_BY_SLOT.remove(Integer.valueOf(modSlot));
            if (!SERVER_SNBT_DEFAULTS.isEmpty()) {
                SERVER_SNBT_DEFAULTS.keySet().removeIf(k -> k.modSlot() == modSlot || (items != null && items.contains(k.item())));
                hasServerSnbtDefaults = !SERVER_SNBT_DEFAULTS.isEmpty();
            }
            if (items == null || items.isEmpty()) return;
            for (Item item : items) {
                DataComponentMap orig = ORIGINAL_ITEM_COMPONENTS.remove(item);
                if (orig != null) {
                    try {
                        Holder.Reference<Item> ref = itemHolder(item);
                        if (ref != null && ref.isBound()) {
                            ref.bindComponents(orig);
                        }
                    } catch (RuntimeException ignored) {
                        // Best-effort restore on mod unload/quarantine.
                    }
                    clearServerItemDefaultForItemLocked(item);
                }
            }
        }
    }

    // ---- S2C sync for item_set_default_components (MBS1_ITEM_DEFAULTS_SET) ----

    private static void clearServerItemDefaultForItemLocked(Item item) {
        if (SERVER_ITEM_DEFAULTS.isEmpty() || item == null) return;
        Identifier key = BuiltInRegistries.ITEM.getKey(item);
        if (key == null) return;
        long h = Xxh64.hash(key.toString());
        if (h != 0L && SERVER_ITEM_DEFAULTS.remove(Long.valueOf(h)) != null) {
            hasServerItemDefaults = !SERVER_ITEM_DEFAULTS.isEmpty();
            markItemDefaultDirtyLocked(h);
        }
    }

    private static void markItemDefaultDirtyLocked(long itemHash) {
        if (!dirtyItemDefaultsFull) {
            if (DIRTY_ITEM_DEFAULTS.size() >= HostCallCodec.MBS1_ITEM_DEFAULTS_MAX_ITEMS) {
                DIRTY_ITEM_DEFAULTS.clear();
                dirtyItemDefaultsFull = true;
            } else {
                DIRTY_ITEM_DEFAULTS.add(Long.valueOf(itemHash));
            }
        }
        itemDefaultsSyncDirty = true;
    }

    /** Records a merged server-side override and queues it for coalesced end-of-tick S2C broadcast. */
    static void recordServerItemDefault(
        long itemHash, int mask, int maxStack, int nutrition, float saturation, boolean canAlwaysEat
    ) {
        if (itemHash == 0L || !isValidItemDefaultMask(mask)) return;
        Long key = Long.valueOf(itemHash);
        synchronized (OVERRIDE_LOCK) {
            ItemDefaultOverride prev = SERVER_ITEM_DEFAULTS.get(key);
            ItemDefaultOverride next = ItemDefaultOverride.merge(
                prev, itemHash, mask, maxStack, nutrition, saturation, canAlwaysEat);
            if (java.util.Objects.equals(prev, next)) {
                return;
            }
            if (next == null) {
                SERVER_ITEM_DEFAULTS.remove(key);
            } else if (prev != null || SERVER_ITEM_DEFAULTS.size() < HostCallCodec.MBS1_ITEM_DEFAULTS_MAX_ITEMS) {
                SERVER_ITEM_DEFAULTS.put(key, next);
            } else {
                return;
            }
            hasServerItemDefaults = !SERVER_ITEM_DEFAULTS.isEmpty();
            markItemDefaultDirtyLocked(itemHash);
        }
    }

    static int serverItemDefaultCount() {
        synchronized (OVERRIDE_LOCK) { return SERVER_ITEM_DEFAULTS.size(); }
    }

    static int remoteItemDefaultCount() {
        synchronized (OVERRIDE_LOCK) { return REMOTE_ITEM_DEFAULTS.size(); }
    }

    static int remoteModifiedItemCount() {
        synchronized (OVERRIDE_LOCK) { return REMOTE_ORIGINAL_ITEM_COMPONENTS.size(); }
    }

    static boolean hasPendingRemoteFireTag() {
        return pendingRemoteFireTag;
    }

    /** Flushes coalesced {@code item_set_default_components} deltas to remote players once per server tick. */
    static void onServerTickAfter(Mc264Adapter ad, MinecraftServer srv) {
        if (!itemDefaultsSyncDirty) return;
        if (ad == null || srv == null || !srv.isSameThread()) return;
        if (!Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            synchronized (OVERRIDE_LOCK) {
                DIRTY_ITEM_DEFAULTS.clear();
                dirtyItemDefaultsFull = false;
                itemDefaultsSyncDirty = false;
            }
            return;
        }
        List<byte[]> frames = drainPendingItemDefaultFrames();
        if (frames.isEmpty()) return;
        for (int i = 0; i < frames.size(); i++) {
            Mc264CollisionPolicy.broadcastToRemote(ad, srv, frames.get(i));
        }
        // Re-send open/inventory menu contents so existing client ItemStacks pick up the new prototype.
        boolean dedicated = ad.runtime().isDedicatedServer();
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp == null || sp.connection == null) continue;
            if (!dedicated && srv.isSingleplayerOwner(sp.nameAndId())) continue;
            if (sp.inventoryMenu != null) {
                sp.inventoryMenu.sendAllDataToRemote();
            }
            if (sp.containerMenu != null && sp.containerMenu != sp.inventoryMenu) {
                sp.containerMenu.sendAllDataToRemote();
            }
        }
    }

    /** Sends all active {@code item_set_default_components} overrides to a newly joined remote {@code player}. */
    static void syncItemDefaultsToPlayer(ServerPlayer player) {
        if (player == null || player.connection == null || !hasServerItemDefaults) return;
        List<byte[]> frames = encodeItemDefaultsSnapshotFrames();
        if (frames.isEmpty()) return;
        for (int i = 0; i < frames.size(); i++) {
            Mc264CollisionPolicy.sendOne(player, frames.get(i));
        }
        // PlayerList.placeNewPlayer sends initial inventory contents before the tail onPlayerJoin hook;
        // resend after MBS1_ITEM_DEFAULTS_SET so already-held stacks are decoded with the updated prototype.
        if (player.inventoryMenu != null) {
            player.inventoryMenu.sendAllDataToRemote();
        }
    }

    /** Encodes all active server overrides into chunked {@link HostCallCodec#MBS1_ITEM_DEFAULTS_SET} frames. */
    static List<byte[]> encodeItemDefaultsSnapshotFrames() {
        synchronized (OVERRIDE_LOCK) {
            if (SERVER_ITEM_DEFAULTS.isEmpty()) {
                return List.of();
            }
            ArrayList<byte[]> out = new ArrayList<>();
            appendItemDefaultSnapshotLocked(out, true);
            return out;
        }
    }

    /** Drains and encodes coalesced dirty server overrides into bounded {@code MBS1} frames. */
    static List<byte[]> drainPendingItemDefaultFrames() {
        synchronized (OVERRIDE_LOCK) {
            if (!itemDefaultsSyncDirty) return List.of();
            ArrayList<byte[]> out = new ArrayList<>();
            if (dirtyItemDefaultsFull) {
                appendItemDefaultSnapshotLocked(out, true);
            } else if (!DIRTY_ITEM_DEFAULTS.isEmpty()) {
                ItemDefaultOverride[] recs = new ItemDefaultOverride[DIRTY_ITEM_DEFAULTS.size()];
                int i = 0;
                for (Long h : DIRTY_ITEM_DEFAULTS) {
                    ItemDefaultOverride cur = SERVER_ITEM_DEFAULTS.get(h);
                    recs[i++] = cur != null ? cur : new ItemDefaultOverride(h.longValue(), 0, 0, 0, 0.0f, false);
                }
                appendItemDefaultChunks(out, recs, false);
            }
            DIRTY_ITEM_DEFAULTS.clear();
            dirtyItemDefaultsFull = false;
            itemDefaultsSyncDirty = false;
            return out;
        }
    }

    private static void appendItemDefaultSnapshotLocked(ArrayList<byte[]> out, boolean resetFirst) {
        int n = SERVER_ITEM_DEFAULTS.size();
        if (n == 0) {
            if (resetFirst) {
                out.add(encodeItemDefaultsFrame(new ItemDefaultOverride[0], 0, 0, true));
            }
            return;
        }
        ItemDefaultOverride[] recs = SERVER_ITEM_DEFAULTS.values().toArray(new ItemDefaultOverride[0]);
        appendItemDefaultChunks(out, recs, resetFirst);
    }

    private static void appendItemDefaultChunks(ArrayList<byte[]> out, ItemDefaultOverride[] recs, boolean resetFirst) {
        int chunk = HostCallCodec.MBS1_ITEM_DEFAULTS_SYNC_CHUNK;
        for (int off = 0; off < recs.length; off += chunk) {
            int len = Math.min(chunk, recs.length - off);
            out.add(encodeItemDefaultsFrame(recs, off, len, resetFirst && off == 0));
        }
    }

    static byte[] encodeItemDefaultsFrame(ItemDefaultOverride[] recs, int off, int len, boolean resetFirst) {
        int hdr = HostCallCodec.MBS1_ITEM_DEFAULTS_HDR_BYTES;
        int stride = HostCallCodec.MBS1_ITEM_DEFAULTS_REC_BYTES;
        byte[] b = new byte[hdr + len * stride];
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(b, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(b, 6, HostCallCodec.MBS1_ITEM_DEFAULTS_SET);
        HostCallCodec.putLe16(b, 8, len);
        HostCallCodec.putLe16(b, 10, resetFirst ? HostCallCodec.MBS1_ITEM_DEFAULTS_FLAG_RESET_FIRST : 0);
        for (int i = 0; i < len; i++) {
            ItemDefaultOverride r = recs[off + i];
            int at = hdr + i * stride;
            boolean hasStack = (r.mask() & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0;
            boolean hasFood = (r.mask() & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0;
            HostCallCodec.putLe64(b, at, r.itemHash());
            HostCallCodec.putLe32(b, at + 8, hasFood ? r.nutrition() : 0);
            HostCallCodec.putLe32(b, at + 12, hasFood ? Float.floatToRawIntBits(r.saturation() == 0.0f ? 0.0f : r.saturation()) : 0);
            b[at + 16] = (byte) r.mask();
            b[at + 17] = (byte) (hasStack ? r.maxStack() : 0);
            b[at + 18] = (byte) (hasFood && r.canAlwaysEat() ? 1 : 0);
            b[at + 19] = 0;
        }
        return b;
    }

    /** Strictly validates an {@link HostCallCodec#MBS1_ITEM_DEFAULTS_SET} frame without touching Minecraft registries. */
    static boolean isValidItemDefaultsFrame(byte[] data) {
        int hdr = HostCallCodec.MBS1_ITEM_DEFAULTS_HDR_BYTES;
        int stride = HostCallCodec.MBS1_ITEM_DEFAULTS_REC_BYTES;
        if (data == null || data.length < hdr) return false;
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_ITEM_DEFAULTS_SET) {
            return false;
        }
        int count = HostCallCodec.getLe16(data, 8);
        int frameFlags = HostCallCodec.getLe16(data, 10);
        if ((frameFlags & ~HostCallCodec.MBS1_ITEM_DEFAULTS_FLAGS_MASK) != 0) return false;
        boolean resetFirst = (frameFlags & HostCallCodec.MBS1_ITEM_DEFAULTS_FLAG_RESET_FIRST) != 0;
        if (count > HostCallCodec.MBS1_ITEM_DEFAULTS_SYNC_CHUNK
            || (count == 0 && !resetFirst)
            || data.length != hdr + count * stride) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            int at = hdr + i * stride;
            long itemHash = HostCallCodec.getLe64(data, at);
            int nutrition = HostCallCodec.getLe32(data, at + 8);
            int satBits = HostCallCodec.getLe32(data, at + 12);
            int mask = data[at + 16] & 0xFF;
            int maxStack = data[at + 17] & 0xFF;
            int alwaysEat = data[at + 18] & 0xFF;
            int pad = data[at + 19] & 0xFF;
            if (itemHash == 0L || pad != 0 || !isValidItemDefaultMask(mask) || alwaysEat > 1) {
                return false;
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0) {
                if (maxStack < 1 || maxStack > PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK_CAP) return false;
            } else if (maxStack != 0) {
                return false;
            }
            if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0) {
                float sat = Float.intBitsToFloat(satBits);
                if (nutrition < 0 || nutrition > PlayerOpsCodec.ITEM_DEFAULT_MAX_NUTRITION
                    || !Float.isFinite(sat) || sat < 0.0f || sat > PlayerOpsCodec.ITEM_DEFAULT_MAX_SATURATION) {
                    return false;
                }
            } else if (nutrition != 0 || satBits != 0 || alwaysEat != 0) {
                return false;
            }
        }
        return true;
    }

    /** Atomically validates and applies an inbound {@link HostCallCodec#MBS1_ITEM_DEFAULTS_SET} frame on a remote client. */
    static boolean applyRemoteItemDefaultsFrame(Mc264Adapter ad, byte[] data, HolderLookup.Provider registries) {
        if (ad != null && (ad.server() != null || ad.runtime().isDedicatedServer())) {
            return false;
        }
        HolderLookup.Provider regs = registries != null
            ? registries
            : (ad != null ? ad.resolveLiveRegistryAccess() : null);
        return applyRemoteItemDefaultsFrame(data, ad != null ? ad::resolveItemByHash : null, regs);
    }

    static boolean applyRemoteItemDefaultsFrame(
        byte[] data, LongFunction<Item> itemResolver, HolderLookup.Provider registries
    ) {
        if (!isValidItemDefaultsFrame(data)) {
            return false;
        }
        int hdr = HostCallCodec.MBS1_ITEM_DEFAULTS_HDR_BYTES;
        int stride = HostCallCodec.MBS1_ITEM_DEFAULTS_REC_BYTES;
        int count = HostCallCodec.getLe16(data, 8);
        boolean resetFirst = (HostCallCodec.getLe16(data, 10) & HostCallCodec.MBS1_ITEM_DEFAULTS_FLAG_RESET_FIRST) != 0;
        synchronized (OVERRIDE_LOCK) {
            if (!resetFirst && REMOTE_ITEM_DEFAULTS.size() + count > HostCallCodec.MBS1_ITEM_DEFAULTS_MAX_ITEMS) {
                HashMap<Long, Boolean> staged = new HashMap<>(REMOTE_ITEM_DEFAULTS.size() + count);
                for (Long k : REMOTE_ITEM_DEFAULTS.keySet()) staged.put(k, Boolean.TRUE);
                for (int i = 0; i < count; i++) {
                    int at = hdr + i * stride;
                    Long k = Long.valueOf(HostCallCodec.getLe64(data, at));
                    int mask = data[at + 16] & 0xFF;
                    if (mask == 0) staged.remove(k);
                    else staged.put(k, Boolean.TRUE);
                }
                if (staged.size() > HostCallCodec.MBS1_ITEM_DEFAULTS_MAX_ITEMS) {
                    return false;
                }
            }
            if (resetFirst) {
                restoreRemoteItemDefaultsLocked();
            }
            boolean mutated = false;
            DamageResistant cachedFireRes = null;
            boolean fireResChecked = false;
            for (int i = 0; i < count; i++) {
                int at = hdr + i * stride;
                long itemHash = HostCallCodec.getLe64(data, at);
                int nutrition = HostCallCodec.getLe32(data, at + 8);
                float saturation = Float.intBitsToFloat(HostCallCodec.getLe32(data, at + 12));
                int mask = data[at + 16] & 0xFF;
                int maxStack = data[at + 17] & 0xFF;
                boolean alwaysEat = (data[at + 18] & 0xFF) != 0;
                Long key = Long.valueOf(itemHash);
                Item item = itemResolver != null ? itemResolver.apply(itemHash) : null;
                if (mask == 0) {
                    REMOTE_ITEM_DEFAULTS.remove(key);
                    if (item != null && restoreSingleRemoteItemLocked(item)) {
                        mutated = true;
                    }
                    continue;
                }
                ItemDefaultOverride ov = new ItemDefaultOverride(itemHash, mask, maxStack, nutrition, saturation, alwaysEat);
                REMOTE_ITEM_DEFAULTS.put(key, ov);
                if (item == null || item == Items.AIR) {
                    continue;
                }
                if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) != 0 && !fireResChecked) {
                    cachedFireRes = resolveFireResistant(registries);
                    fireResChecked = true;
                }
                if (bindRemoteItemDefaultLocked(item, ov, cachedFireRes)) {
                    mutated = true;
                }
            }
            if (mutated) {
                VarHandle.fullFence();
            }
            return true;
        }
    }

    private static DamageResistant resolveFireResistant(HolderLookup.Provider registries) {
        if (registries == null) return null;
        Optional<? extends HolderLookup.RegistryLookup<DamageType>> dtLookup = registries.lookup(Registries.DAMAGE_TYPE);
        if (dtLookup.isEmpty()) return null;
        Optional<HolderSet.Named<DamageType>> fireTag = dtLookup.get().get(DamageTypeTags.IS_FIRE);
        return fireTag.isPresent() ? new DamageResistant(fireTag.get()) : null;
    }

    private static boolean bindRemoteItemDefaultLocked(Item item, ItemDefaultOverride ov, DamageResistant fireRes) {
        // Never overwrite an integrated server's own override on the shared JVM registry.
        if (ORIGINAL_ITEM_COMPONENTS.containsKey(item)) {
            return false;
        }
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            return false;
        }
        DataComponentMap orig = REMOTE_ORIGINAL_ITEM_COMPONENTS.get(item);
        DataComponentMap base = orig != null ? orig : ref.components();
        int mask = ov.mask();
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0
            && ov.maxStack() > 1 && base.has(DataComponents.MAX_DAMAGE)) {
            return false;
        }
        DataComponentMap.Builder b = DataComponentMap.builder().addAll(base);
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_MAX_STACK) != 0) {
            b.set(DataComponents.MAX_STACK_SIZE, Integer.valueOf(ov.maxStack()));
        }
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FOOD) != 0) {
            b.set(DataComponents.FOOD, new FoodProperties(ov.nutrition(), ov.saturation(), ov.canAlwaysEat()));
        }
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_EQUIPPABLE) != 0) {
            b.set(DataComponents.EQUIPPABLE, null);
        }
        if ((mask & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) != 0) {
            if (fireRes != null) {
                b.set(DataComponents.DAMAGE_RESISTANT, fireRes);
            } else {
                pendingRemoteFireTag = true;
            }
        } else if ((mask & PlayerOpsCodec.ITEM_DEFAULT_CLEAR_FIRE_IMMUNE) != 0) {
            b.set(DataComponents.DAMAGE_RESISTANT, null);
        }
        if (orig == null) {
            REMOTE_ORIGINAL_ITEM_COMPONENTS.put(item, base);
        }
        ref.bindComponents(b.build());
        return true;
    }

    private static boolean restoreSingleRemoteItemLocked(Item item) {
        DataComponentMap orig = REMOTE_ORIGINAL_ITEM_COMPONENTS.remove(item);
        if (orig == null) return false;
        try {
            Holder.Reference<Item> ref = itemHolder(item);
            if (ref != null && ref.isBound()) {
                ref.bindComponents(orig);
                return true;
            }
        } catch (RuntimeException ignored) {
            // Best-effort restore on remote delta/disconnect.
        }
        return false;
    }

    /** Re-applies deferred remote {@code ITEM_DEFAULT_FIRE_IMMUNE} overrides once client tags are bound. */
    static void reapplyPendingRemoteItemDefaults(Mc264Adapter ad) {
        if (!pendingRemoteFireTag || ad == null || ad.server() != null || ad.runtime().isDedicatedServer()) {
            return;
        }
        reapplyPendingRemoteItemDefaults(ad::resolveItemByHash, ad.resolveLiveRegistryAccess());
    }

    static void reapplyPendingRemoteItemDefaults(LongFunction<Item> itemResolver, HolderLookup.Provider registries) {
        if (!pendingRemoteFireTag || itemResolver == null) return;
        DamageResistant fireRes = resolveFireResistant(registries);
        if (fireRes == null) return;
        synchronized (OVERRIDE_LOCK) {
            boolean mutated = false;
            pendingRemoteFireTag = false;
            for (ItemDefaultOverride ov : REMOTE_ITEM_DEFAULTS.values()) {
                if ((ov.mask() & PlayerOpsCodec.ITEM_DEFAULT_FIRE_IMMUNE) == 0) continue;
                Item item = itemResolver.apply(ov.itemHash());
                if (item != null && item != Items.AIR && bindRemoteItemDefaultLocked(item, ov, fireRes)) {
                    mutated = true;
                }
            }
            if (mutated) {
                VarHandle.fullFence();
            }
        }
    }

    /** Restores only remote-client S2C-mirrored item default components (disconnect, world leave, rollback). */
    public static void resetRemoteItemDefaults() {
        synchronized (OVERRIDE_LOCK) {
            restoreRemoteItemDefaultsLocked();
        }
    }

    private static void restoreRemoteItemDefaultsLocked() {
        boolean restored = false;
        if (!REMOTE_ORIGINAL_ITEM_COMPONENTS.isEmpty()) {
            for (Map.Entry<Item, DataComponentMap> e : REMOTE_ORIGINAL_ITEM_COMPONENTS.entrySet()) {
                try {
                    Holder.Reference<Item> ref = itemHolder(e.getKey());
                    if (ref != null && ref.isBound()) {
                        ref.bindComponents(e.getValue());
                        restored = true;
                    }
                } catch (RuntimeException ignored) {
                    // Best-effort restore on disconnect/rollback/shutdown.
                }
            }
            REMOTE_ORIGINAL_ITEM_COMPONENTS.clear();
        }
        REMOTE_ITEM_DEFAULTS.clear();
        pendingRemoteFireTag = false;
        if (restored) {
            VarHandle.fullFence();
        }
    }

    /**
     * Handles {@link com.marrow.hostcore.CombatEntityCodec#SYNC_OP_ITEM_SET_DEFAULT_COMPONENTS_SNBT}:
     * merges a bounded SNBT {@link DataComponentPatch} onto an item's default {@link DataComponentMap}
     * (or restores original defaults when {@code snbt} is empty).
     */
    static int syncItemSetDefaultComponentsSnbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen < 16 || outCap < 1) {
            return -2;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long itemHash = PlayerOpsCodec.le64(in, 4);
        int snbtLen = PlayerOpsCodec.le32(in, 12);
        if (srv == null || !srv.isSameThread() || adapter == null || itemHash == 0L
            || snbtLen < 0 || snbtLen > PlayerOpsCodec.SNBT_MAX_BYTES || 16 + snbtLen != inLen) {
            out[0] = 0;
            return 1;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            out[0] = 0;
            return 1;
        }
        boolean ok = applyItemDefaultComponentsSnbt(modSlot, item, in, 16, snbtLen, srv.registryAccess());
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /**
     * Tail hook on {@code ReloadableServerResources.updateComponentsAndStaticRegistryTags()}.
     * Refreshes {@link #ORIGINAL_ITEM_COMPONENTS} from the newly reloaded data-pack baselines,
     * re-applies all active {@code item_set_default_components} and
     * {@code item_set_default_components_snbt} overrides in deterministic apply order, and
     * re-syncs {@link HostCallCodec#MBS1_ITEM_DEFAULTS_SET} (plus {@code sendAllDataToRemote()})
     * to remote clients.
     */
    public static void onAfterServerComponentsReload() {
        Mc264CollisionPolicy.onTagsUpdated();
        if (!hasServerItemDefaults && !hasServerSnbtDefaults) {
            synchronized (OVERRIDE_LOCK) {
                ORIGINAL_ITEM_COMPONENTS.clear();
            }
            return;
        }
        Mc264Adapter ad = Mc264Adapter.active();
        MinecraftServer srv = ad != null ? ad.server() : null;
        HolderLookup.Provider regs = srv != null
            ? srv.registryAccess()
            : (ad != null ? ad.resolveLiveRegistryAccess() : null);
        reapplyServerItemDefaultsAfterReload(ad != null ? ad::resolveItemByHash : null, regs);
        if (ad != null && srv != null && srv.isSameThread()) {
            onServerTickAfter(ad, srv);
        }
    }

    /**
     * Drops stale pre-reload {@link #ORIGINAL_ITEM_COMPONENTS} baselines and re-applies all active
     * server-side typed and SNBT item default-component overrides on top of the currently bound
     * (newly reloaded) {@link DataComponentMap}s. Marks {@code MBS1_ITEM_DEFAULTS_SET} dirty for a
     * full {@code RESET_FIRST} re-sync when typed overrides are active.
     */
    static void reapplyServerItemDefaultsAfterReload(
        LongFunction<Item> itemResolver, HolderLookup.Provider registries
    ) {
        synchronized (OVERRIDE_LOCK) {
            ORIGINAL_ITEM_COMPONENTS.clear();
            if (!SERVER_ITEM_DEFAULTS.isEmpty()) {
                ItemDefaultOverride[] typed = SERVER_ITEM_DEFAULTS.values().toArray(new ItemDefaultOverride[0]);
                for (ItemDefaultOverride ov : typed) {
                    Item item = itemResolver != null
                        ? itemResolver.apply(ov.itemHash())
                        : resolveItemByHashFallback(ov.itemHash());
                    if (item != null && item != Items.AIR) {
                        applyItemDefaultComponents(
                            item, ov.mask(), ov.maxStack(), ov.nutrition(),
                            ov.saturation(), ov.canAlwaysEat(), registries);
                    }
                }
                DIRTY_ITEM_DEFAULTS.clear();
                dirtyItemDefaultsFull = true;
                itemDefaultsSyncDirty = true;
            }
            if (!SERVER_SNBT_DEFAULTS.isEmpty()) {
                ArrayList<Map.Entry<SnbtOverrideKey, CompoundTag>> snbts =
                    new ArrayList<>(SERVER_SNBT_DEFAULTS.entrySet());
                for (Map.Entry<SnbtOverrideKey, CompoundTag> e : snbts) {
                    SnbtOverrideKey k = e.getKey();
                    boolean ok = false;
                    try {
                        ok = registries != null
                            && applyParsedSnbtDefaultLocked(k.modSlot(), k.item(), e.getValue(), registries, false);
                    } catch (RuntimeException ex) {
                        ok = false;
                    }
                    if (!ok) {
                        String key = k.modSlot() + ":" + BuiltInRegistries.ITEM.getKey(k.item());
                        if (WARNED_SNBT_RELOAD.add(key)) {
                            System.err.println("[Marrow WARN] ITEM_DEFAULT_SNBT_RELOAD: Failed to re-apply SNBT "
                                + "default-component override for slot " + k.modSlot()
                                + " on item '" + BuiltInRegistries.ITEM.getKey(k.item())
                                + "' after /reload; leaving reloaded baseline.");
                        }
                    }
                }
            }
            VarHandle.fullFence();
        }
    }

    private static Item resolveItemByHashFallback(long itemHash) {
        if (itemHash == 0L) return null;
        for (Item it : BuiltInRegistries.ITEM) {
            Identifier id = BuiltInRegistries.ITEM.getKey(it);
            if (id != null && Xxh64.hash(id.toString()) == itemHash) {
                return it;
            }
        }
        return null;
    }

    private static void mergeSnbtPatchTag(CompoundTag dst, CompoundTag src) {
        for (String key : src.keySet()) {
            if (key.startsWith("!")) {
                dst.remove(key.substring(1));
            } else {
                dst.remove("!" + key);
            }
            Tag val = src.get(key);
            if (val != null) {
                dst.put(key, val.copy());
            }
        }
    }

    private static boolean applyParsedSnbtDefaultLocked(
        int modSlot, Item item, CompoundTag parsed, HolderLookup.Provider registries, boolean record
    ) {
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            return false;
        }
        RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, registries);
        DataComponentPatch patch = DataComponentPatch.CODEC.parse(ops, parsed).result().orElse(null);
        if (patch == null) {
            return false;
        }
        CustomData cd = patch.split().added().get(DataComponents.CUSTOM_DATA);
        if (cd != null && containsMarrowWrapperKey(cd.copyTag())) {
            return false;
        }
        DataComponentMap current = ref.components();
        net.minecraft.core.component.PatchedDataComponentMap patched =
            net.minecraft.core.component.PatchedDataComponentMap.fromPatch(current, patch);
        DataComponentMap.Builder b = DataComponentMap.builder().addAll(patched);
        Integer maxDmg = patched.get(DataComponents.MAX_DAMAGE);
        Integer maxStack = patched.get(DataComponents.MAX_STACK_SIZE);
        if (maxDmg != null) {
            if (maxDmg.intValue() <= 0 || (maxStack != null && maxStack.intValue() > 1)) {
                return false;
            }
            if (!patched.has(DataComponents.DAMAGE)) {
                b.set(DataComponents.DAMAGE, Integer.valueOf(0));
            }
        }
        DataComponentMap next = b.build();
        boolean hadOrig = ORIGINAL_ITEM_COMPONENTS.containsKey(item);
        if (!hadOrig) {
            ORIGINAL_ITEM_COMPONENTS.put(item, current);
        }
        ref.bindComponents(next);
        try {
            if (ItemStack.validateStrict(new ItemStack(ref, 1)).error().isPresent()) {
                ref.bindComponents(current);
                if (!hadOrig) ORIGINAL_ITEM_COMPONENTS.remove(item);
                return false;
            }
        } catch (RuntimeException ex) {
            ref.bindComponents(current);
            if (!hadOrig) ORIGINAL_ITEM_COMPONENTS.remove(item);
            return false;
        }
        if (record) {
            SNBT_ITEMS_BY_SLOT
                .computeIfAbsent(Integer.valueOf(modSlot), k -> java.util.Collections.newSetFromMap(new IdentityHashMap<>()))
                .add(item);
            SnbtOverrideKey sk = new SnbtOverrideKey(modSlot, item);
            CompoundTag merged = SERVER_SNBT_DEFAULTS.get(sk);
            if (merged == null) {
                merged = parsed.copy();
                SERVER_SNBT_DEFAULTS.put(sk, merged);
            } else {
                mergeSnbtPatchTag(merged, parsed);
            }
            hasServerSnbtDefaults = true;
        }
        return true;
    }

    static boolean applyItemDefaultComponentsSnbt(
        int modSlot, Item item, byte[] buf, int off, int len, HolderLookup.Provider registries
    ) {
        if (item == null || item == Items.AIR || registries == null) {
            return false;
        }
        Holder.Reference<Item> ref = itemHolder(item);
        if (ref == null || !ref.isBound() || !ref.areComponentsBound()) {
            return false;
        }
        if (len == 0) {
            synchronized (OVERRIDE_LOCK) {
                DataComponentMap orig = ORIGINAL_ITEM_COMPONENTS.remove(item);
                if (orig != null) {
                    ref.bindComponents(orig);
                    clearServerItemDefaultForItemLocked(item);
                }
                Set<Item> owned = SNBT_ITEMS_BY_SLOT.get(Integer.valueOf(modSlot));
                if (owned != null) {
                    owned.remove(item);
                    if (owned.isEmpty()) SNBT_ITEMS_BY_SLOT.remove(Integer.valueOf(modSlot));
                }
                if (!SERVER_SNBT_DEFAULTS.isEmpty()) {
                    SERVER_SNBT_DEFAULTS.keySet().removeIf(k -> k.item() == item);
                    hasServerSnbtDefaults = !SERVER_SNBT_DEFAULTS.isEmpty();
                }
            }
            return true;
        }
        CompoundTag parsed = parseBoundedSnbt(buf, off, len);
        if (parsed == null || !validateComponentPatchTag(parsed)) {
            return false;
        }
        if (parsed.isEmpty()) {
            return true;
        }
        synchronized (OVERRIDE_LOCK) {
            return applyParsedSnbtDefaultLocked(modSlot, item, parsed, registries, true);
        }
    }

    /** Vanilla {@code AbstractContainerMenu.stillValid} block-interaction reach buffer in blocks. */
    static final double VANILLA_MENU_REACH_BUFFER = 4.0;

    /**
     * Returns {@code true} while {@code viewer} is the owning live, non-removed, non-spectator
     * player in {@code level}, the chunk at {@code pos} is still loaded (never loading chunks),
     * the block at {@code pos} still matches {@code expectedBlock}, and
     * {@link Player#isWithinBlockInteractionRange(BlockPos, double)} holds with buffer {@code 4.0}
     * (matching vanilla {@code AbstractContainerMenu.stillValid}).
     */
    static boolean isBlockMenuStillValid(
        Player viewer,
        ServerPlayer owner,
        ServerLevel level,
        BlockPos pos,
        Block expectedBlock
    ) {
        if (viewer == null || viewer != owner || owner.isRemoved() || !owner.isAlive() || owner.isSpectator()
            || level == null || pos == null || expectedBlock == null || owner.level() != level) {
            return false;
        }
        if (level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) {
            return false;
        }
        return level.getBlockState(pos).is(expectedBlock)
            && owner.isWithinBlockInteractionRange(pos, VANILLA_MENU_REACH_BUFFER);
    }

    /**
     * Synchronous server-thread handler for
     * {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_OPEN_VANILLA_MENU_AT}
     * ({@code WorldWrite.open_vanilla_menu_at}). Opens {@code VANILLA_MENU_CRAFTING} or
     * {@code VANILLA_MENU_ENDER_CHEST} bound to the non-air block currently at
     * {@code (dim, x, y, z)} via {@code ContainerLevelAccess.create(level, pos)}.
     */
    static int syncOpenVanillaMenuAt(
        MinecraftServer srv,
        Mc264Adapter adapter,
        byte[] in,
        int inLen,
        byte[] out,
        int outCap
    ) {
        if (in == null || inLen != com.marrow.hostcore.ServerPolicyCodec.OPEN_VANILLA_MENU_AT_REQ_BYTES
            || in.length < com.marrow.hostcore.ServerPolicyCodec.OPEN_VANILLA_MENU_AT_REQ_BYTES
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int kind = in[4] & 0xFF;
        if (in[5] != 0 || in[6] != 0 || in[7] != 0
            || mcId == 0
            || srv == null || !srv.isSameThread()
            || adapter == null || adapter.isServerStoppingOrStopped()
            || (kind != PlayerOpsCodec.VANILLA_MENU_ENDER_CHEST && kind != PlayerOpsCodec.VANILLA_MENU_CRAFTING)) {
            out[0] = 0;
            return 1;
        }
        int dim = PlayerOpsCodec.le32(in, 8);
        int x = PlayerOpsCodec.le32(in, 12);
        int y = PlayerOpsCodec.le32(in, 16);
        int z = PlayerOpsCodec.le32(in, 20);
        ServerPlayer sp = findPlayer(srv, mcId);
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.isSpectator()
            || sp.connection == null || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            out[0] = 0;
            return 1;
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null || sp.level() != sl) {
            out[0] = 0;
            return 1;
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos) || sl.isOutsideBuildHeight(pos)
            || sl.getChunkSource().getChunkNow(x >> 4, z >> 4) == null) {
            out[0] = 0;
            return 1;
        }
        BlockState state = sl.getBlockState(pos);
        if (state.isAir() || !sp.isWithinBlockInteractionRange(pos, VANILLA_MENU_REACH_BUFFER)) {
            out[0] = 0;
            return 1;
        }
        Block expectedBlock = state.getBlock();
        net.minecraft.world.inventory.ContainerLevelAccess access =
            net.minecraft.world.inventory.ContainerLevelAccess.create(sl, pos);
        OptionalInt cid;
        if (kind == PlayerOpsCodec.VANILLA_MENU_CRAFTING) {
            cid = sp.openMenu(new SimpleMenuProvider(
                (syncId, inv, p) -> {
                    if (p != sp) return null;
                    return new net.minecraft.world.inventory.CraftingMenu(syncId, inv, access) {
                        @Override
                        public boolean stillValid(Player viewer) {
                            return isBlockMenuStillValid(viewer, sp, sl, pos, expectedBlock);
                        }
                    };
                },
                Component.translatable("container.crafting")
            ));
        } else {
            PlayerEnderChestContainer ec = sp.getEnderChestInventory();
            cid = sp.openMenu(new SimpleMenuProvider(
                (syncId, inv, p) -> {
                    if (p != sp) return null;
                    ec.setActiveChest(null);
                    return new ChestMenu(net.minecraft.world.inventory.MenuType.GENERIC_9x3, syncId, inv, ec, 3) {
                        @Override
                        public boolean stillValid(Player viewer) {
                            return isBlockMenuStillValid(viewer, sp, sl, pos, expectedBlock) && ec.stillValid(viewer);
                        }
                    };
                },
                Component.translatable("container.enderchest")
            ));
        }
        out[0] = (byte) (cid.isPresent() ? 1 : 0);
        return 1;
    }

    private static int syncOpenVanillaMenu(MinecraftServer srv, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8 || outCap < 1) {
            return -1;
        }
        int mcId = PlayerOpsCodec.le32(in, 0);
        int kind = in[4] & 0xFF;
        if (in[5] != 0 || in[6] != 0 || in[7] != 0
            || srv == null || !srv.isSameThread()
            || (kind != PlayerOpsCodec.VANILLA_MENU_ENDER_CHEST && kind != PlayerOpsCodec.VANILLA_MENU_CRAFTING)) {
            out[0] = 0;
            return 1;
        }
        ServerPlayer sp = findPlayer(srv, mcId);
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.isSpectator()) {
            out[0] = 0;
            return 1;
        }
        if (kind == PlayerOpsCodec.VANILLA_MENU_CRAFTING) {
            OptionalInt cid = sp.openMenu(new SimpleMenuProvider(
                (syncId, inv, p) -> {
                    if (p != sp) return null;
                    return new net.minecraft.world.inventory.CraftingMenu(
                        syncId, inv,
                        net.minecraft.world.inventory.ContainerLevelAccess.create(sp.level(), sp.blockPosition())
                    ) {
                        @Override
                        public boolean stillValid(Player viewer) {
                            return viewer == sp && !sp.isRemoved() && sp.isAlive() && !sp.isSpectator();
                        }
                    };
                },
                Component.translatable("container.crafting")
            ));
            out[0] = (byte) (cid.isPresent() ? 1 : 0);
            return 1;
        }
        // Owner-only: always bind sp's own PlayerEnderChestContainer. Clear activeChest inside
        // createMenu (after ServerPlayer.openMenu closes any prior container so an open Ender
        // Chest block still decrements its viewer count) so a stale block cannot close the menu.
        PlayerEnderChestContainer ec = sp.getEnderChestInventory();
        OptionalInt id = sp.openMenu(new SimpleMenuProvider(
            (syncId, inv, p) -> {
                if (p != sp) {
                    return null;
                }
                ec.setActiveChest(null);
                return ChestMenu.threeRows(syncId, inv, ec);
            },
            Component.translatable("container.enderchest")
        ));
        out[0] = (byte) (id.isPresent() ? 1 : 0);
        return 1;
    }

    private static int syncComponentSetContainer(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (inLen < 8 || outCap < 4) {
            return -1;
        }
        int baseMetaId = PlayerOpsCodec.le32(in, 0);
        int count = PlayerOpsCodec.le32(in, 4);
        if (srv == null || !srv.isSameThread() || adapter == null
            || baseMetaId == ComponentInternBridge.META_ID_INVALID
            || count < 0 || count > PlayerOpsCodec.CONTAINER_SET_MAX_SLOTS
            || 8 + count * PlayerOpsCodec.CONTAINER_SLOT_BYTES != inLen) {
            PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
            return 4;
        }
        if (count == 0) {
            int cleared = adapter.itemComponents().setContainerAndIntern(baseMetaId, null);
            PlayerOpsCodec.putLe32(out, 0, cleared);
            return 4;
        }
        long[] seen = new long[4];
        int[] slotIdx = new int[count];
        ItemStack[] stacks = new ItemStack[count];
        int maxSlot = 0;
        for (int i = 0; i < count; i++) {
            int off = 8 + i * PlayerOpsCodec.CONTAINER_SLOT_BYTES;
            int slot = (in[off] & 0xFF) | ((in[off + 1] & 0xFF) << 8);
            int cnt = PlayerOpsCodec.le32(in, off + 4);
            long itemHash = PlayerOpsCodec.le64(in, off + 8);
            int metaId = PlayerOpsCodec.le32(in, off + 16);
            int pad0 = PlayerOpsCodec.le32(in, off + 28);
            if (pad0 != 0 || slot >= PlayerOpsCodec.CONTAINER_SET_MAX_SLOTS
                || cnt < 1 || cnt > PlayerOpsCodec.CONTAINER_SET_MAX_COUNT
                || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
                PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
                return 4;
            }
            int word = slot >>> 6;
            long bit = 1L << (slot & 63);
            if ((seen[word] & bit) != 0L) {
                PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
                return 4;
            }
            seen[word] |= bit;
            Item item = adapter.resolveItemByHash(itemHash);
            if (item == null || item == Items.AIR) {
                PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
                return 4;
            }
            ItemStack st = adapter.buildItemStack(item, itemHash, cnt, metaId, "COMP_SET_CONTAINER_META");
            if (st == null || st.isEmpty() || cnt > st.getMaxStackSize()) {
                PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
                return 4;
            }
            slotIdx[i] = slot;
            stacks[i] = st;
            if (slot > maxSlot) {
                maxSlot = slot;
            }
        }
        List<ItemStack> items = new ArrayList<>(maxSlot + 1);
        for (int i = 0; i <= maxSlot; i++) {
            items.add(ItemStack.EMPTY);
        }
        for (int i = 0; i < count; i++) {
            items.set(slotIdx[i], stacks[i]);
        }
        ItemContainerContents contents;
        try {
            contents = ItemContainerContents.fromItems(items);
        } catch (RuntimeException e) {
            PlayerOpsCodec.putLe32(out, 0, ComponentInternBridge.META_ID_INVALID);
            return 4;
        }
        int res = adapter.itemComponents().setContainerAndIntern(baseMetaId, contents);
        PlayerOpsCodec.putLe32(out, 0, res);
        return 4;
    }

    /**
     * Redirect target for {@code FirstPersonHandsAndItems.shouldInstantlyReplaceVisibleItem}:
     * suppresses the held-item re-equip bob when components update on the same
     * {@code MITX_FLAG_NO_REEQUIP_ANIM} Marrow item (never imports client classes).
     */
    public static boolean matchesIgnoringReequip(
        ItemStack oldStack, ItemStack newStack, Predicate<DataComponentType<?>> ignored
    ) {
        if (ItemStack.matchesIgnoringComponents(oldStack, newStack, ignored)) {
            return true;
        }
        if (oldStack == null || newStack == null || oldStack.isEmpty() || newStack.isEmpty()) {
            return false;
        }
        Item item = oldStack.getItem();
        if (item != newStack.getItem()) {
            return false;
        }
        if (item instanceof MarrowItem mi) {
            return mi.isNoReequipAnim();
        }
        if (item instanceof MarrowBlockItem mbi) {
            return mbi.isNoReequipAnim();
        }
        return false;
    }

    static final int KEEP_BREAK_MAX_SLOTS = 1024;
    private static final Object KEEP_BREAK_LOCK = new Object();
    private static final long[] KEEP_BREAK_SLOTS = new long[KEEP_BREAK_MAX_SLOTS / 64];
    private static volatile boolean keepBreakProgressActive;

    /** Sets or clears {@code slot}'s {@code InputWrite.keep_break_progress} flag (OR across active local slots). */
    static boolean setKeepBreakProgress(int slot, boolean enabled) {
        if (slot < 0 || slot >= KEEP_BREAK_MAX_SLOTS) {
            return false;
        }
        int w = slot >>> 6;
        long bit = 1L << (slot & 63);
        synchronized (KEEP_BREAK_LOCK) {
            if (enabled) {
                KEEP_BREAK_SLOTS[w] |= bit;
                keepBreakProgressActive = true;
            } else {
                KEEP_BREAK_SLOTS[w] &= ~bit;
                boolean any = false;
                for (long word : KEEP_BREAK_SLOTS) {
                    if (word != 0L) {
                        any = true;
                        break;
                    }
                }
                keepBreakProgressActive = any;
            }
        }
        return true;
    }

    /** Clears {@code slot}'s {@code InputWrite.keep_break_progress} flag. */
    static void clearKeepBreakProgressForSlot(int slot) {
        if (!keepBreakProgressActive || slot < 0 || slot >= KEEP_BREAK_MAX_SLOTS) {
            return;
        }
        setKeepBreakProgress(slot, false);
    }

    /** Clears all slots' {@code InputWrite.keep_break_progress} flags (world leave/change, disconnect, close, uninstall). */
    static void clearAllKeepBreakProgress() {
        if (!keepBreakProgressActive) {
            return;
        }
        synchronized (KEEP_BREAK_LOCK) {
            java.util.Arrays.fill(KEEP_BREAK_SLOTS, 0L);
            keepBreakProgressActive = false;
        }
    }

    /** Returns {@code true} when at least one active local mod slot enabled {@code InputWrite.keep_break_progress}. */
    static boolean isKeepBreakProgressActive() {
        return keepBreakProgressActive;
    }

    /**
     * Redirect target for {@code MultiPlayerGameMode.sameDestroyTarget}: preserves block-breaking
     * progress when {@code InputWrite.keep_break_progress} is active for any local mod slot, or
     * when components update on the same {@code MITX_FLAG_NO_BREAK_RESET} Marrow item
     * (never imports client classes).
     */
    public static boolean isSameItemForDestroy(ItemStack current, ItemStack destroying) {
        if (keepBreakProgressActive) {
            return true;
        }
        if (ItemStack.isSameItemSameComponents(current, destroying)) {
            return true;
        }
        if (current == null || destroying == null || current.isEmpty() || destroying.isEmpty()) {
            return false;
        }
        Item item = current.getItem();
        if (item != destroying.getItem()) {
            return false;
        }
        if (item instanceof MarrowItem mi) {
            return mi.isNoBreakReset();
        }
        if (item instanceof MarrowBlockItem mbi) {
            return mbi.isNoBreakReset();
        }
        return false;
    }

    /**
     * Redirect target for {@code ServerPlaceRecipe.placeRecipe}: preserves shaped width and height
     * for {@link MarrowCustomRecipe} instances that declare optional shaped display metadata.
     */
    public static <T> void placeRecipeInGrid(
        int gridWidth,
        int gridHeight,
        Recipe<?> recipe,
        Iterable<T> ingredients,
        PlaceRecipeHelper.Output<T> output
    ) {
        if (recipe instanceof MarrowExactShapedRecipe exact) {
            exact.placeInGrid(gridWidth, gridHeight, ingredients, output);
            return;
        }
        if (recipe instanceof MarrowCustomRecipe mcr && mcr.hasShapedDisplay()) {
            PlaceRecipeHelper.placeRecipe(
                gridWidth, gridHeight, mcr.displayWidth(), mcr.displayHeight(), ingredients, output
            );
            return;
        }
        PlaceRecipeHelper.placeRecipe(gridWidth, gridHeight, recipe, ingredients, output);
    }

    /**
     * Parses a non-negative integer {@code /time set} argument (with optional {@code t}, {@code s},
     * or {@code d} suffix), returning {@code -1L} when {@code arg} is not a plain integer tick value.
     */
    static long parseTimeSetTicks(String arg) {
        if (arg == null || arg.isEmpty()) {
            return -1L;
        }
        int end = arg.length();
        long mult = 1L;
        char last = arg.charAt(end - 1);
        if (last == 't' || last == 's' || last == 'd') {
            mult = last == 't' ? 1L : (last == 's' ? 20L : 24_000L);
            end--;
        }
        if (end <= 0 || end > 10) {
            return -1L;
        }
        long acc = 0L;
        for (int i = 0; i < end; i++) {
            char c = arg.charAt(i);
            if (c < '0' || c > '9') {
                return -1L;
            }
            acc = acc * 10L + (c - '0');
            if (acc > Integer.MAX_VALUE) {
                return -1L;
            }
        }
        long total = acc * mult;
        return total <= Integer.MAX_VALUE ? total : -1L;
    }

    /**
     * Makes {@code CMD_EXEC} {@code /time set <ticks|marker>} idempotent on Minecraft {@code 26.4.1},
     * where {@code TimeCommand.setTotalTicks} throws {@code ERROR_ALREADY_AT_TIME} (and
     * {@code setTimeToTimeMarker} fails on {@code NOT_MOVED}) when the default clock is already at
     * the requested time (for example {@code world.time: 6000} on a paused flatworld initialized at
     * {@code 6000}). Returns {@code true} only when handled cleanly; returns {@code false} so vanilla
     * {@code TimeCommand} executes and reports any real change or error.
     */
    static boolean tryHandleIdempotentTimeSet(MinecraftServer srv, String cmd) {
        if (srv == null || cmd == null) {
            return false;
        }
        String bare = cmd.trim();
        if (bare.startsWith("/")) {
            bare = bare.substring(1).trim();
        }
        if (!bare.startsWith("time set ")) {
            return false;
        }
        String arg = bare.substring("time set ".length()).trim();
        if (arg.isEmpty() || arg.indexOf(' ') >= 0 || arg.indexOf('	') >= 0) {
            return false;
        }
        ServerLevel lvl = srv.createCommandSourceStack().getLevel();
        if (lvl == null) {
            return false;
        }
        Optional<Holder<WorldClock>> clkOpt = lvl.dimensionType().defaultClock();
        if (clkOpt.isEmpty()) {
            return false;
        }
        Holder<WorldClock> clock = clkOpt.get();
        ServerClockManager mgr = srv.clockManager();
        long ticks = parseTimeSetTicks(arg);
        if (ticks >= 0L) {
            return mgr.getInstance(clock).totalTicks() == ticks;
        }
        char first = arg.charAt(0);
        if (first >= '0' && first <= '9' || first == '-' || first == '+') {
            return false;
        }
        Identifier id = Identifier.tryParse(arg);
        if (id == null) {
            return false;
        }
        ResourceKey<ClockTimeMarker> markerKey = ResourceKey.create(ClockTimeMarkers.ROOT_ID, id);
        ServerClockManager.MoveResult res = mgr.moveToTimeMarker(clock, markerKey);
        return res == ServerClockManager.MoveResult.NOT_MOVED
            || res == ServerClockManager.MoveResult.MOVED;
    }

    /**
     * Parses a canonical {@code [/]difficulty <peaceful|easy|normal|hard>} command into its
     * vanilla {@link Difficulty#getId()} ({@code 0..3}, matching {@link WorldMetaCodec}).
     * Mirrors {@code Commands.trimOptionalPrefix} (strips at most one leading {@code '/'} without
     * trimming whitespace) and returns {@code -1} for bare {@code /difficulty} queries, unknown or
     * uppercase literals, extra whitespace, or trailing tokens so vanilla {@code DifficultyCommand}
     * handles them and reports any real syntax error.
     */
    static int parseDifficultySetId(String cmd) {
        if (cmd == null) {
            return -1;
        }
        String bare = cmd.startsWith("/") ? cmd.substring(1) : cmd;
        if (!bare.startsWith("difficulty ")) {
            return -1;
        }
        String arg = bare.substring("difficulty ".length());
        return switch (arg) {
            case "peaceful" -> WorldMetaCodec.DIFFICULTY_PEACEFUL;
            case "easy" -> WorldMetaCodec.DIFFICULTY_EASY;
            case "normal" -> WorldMetaCodec.DIFFICULTY_NORMAL;
            case "hard" -> WorldMetaCodec.DIFFICULTY_HARD;
            default -> -1;
        };
    }

    /**
     * Returns {@code true} when {@code cmd} is a canonical {@code /difficulty <level>} command
     * whose target ID matches {@code currentId} ({@code 0..3}).
     */
    static boolean isIdempotentDifficulty(int currentId, String cmd) {
        int targetId = parseDifficultySetId(cmd);
        return targetId >= 0 && targetId == currentId;
    }

    /**
     * Makes {@code CMD_EXEC} {@code /difficulty <peaceful|easy|normal|hard>} idempotent on
     * Minecraft {@code 26.4.1}, where {@code DifficultyCommand.setDifficulty} throws
     * {@code ERROR_ALREADY_SAME_DIFFICULTY} (result {@code 0}) when the world is already at the
     * requested difficulty (for example {@code world.difficulty: normal} on a staged world, an
     * existing {@code --world} save, or a repeated scenario in a shared JVM). Returns {@code true}
     * only when the current world difficulty already matches; returns {@code false} so vanilla
     * {@code DifficultyCommand} executes and reports any real change, query, or error.
     */
    static boolean tryHandleIdempotentDifficulty(MinecraftServer srv, String cmd) {
        if (srv == null || cmd == null) {
            return false;
        }
        int targetId = parseDifficultySetId(cmd);
        if (targetId < 0) {
            return false;
        }
        WorldData data = srv.getWorldData();
        if (data == null) {
            return false;
        }
        Difficulty current = data.getDifficulty();
        return current != null && current.getId() == targetId;
    }

    private static int syncBlockSetShapeOverride(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 12 || outCap < 1) {
            return -1;
        }
        long blockHash = PlayerOpsCodec.le64(in, 0);
        int count = PlayerOpsCodec.le32(in, 8);
        if (blockHash == 0L || count < 0 || count > PlayerOpsCodec.BLOCK_SHAPE_MAX_BOXES
            || 12 + count * PlayerOpsCodec.BLOCK_SHAPE_BOX_BYTES != inLen) {
            out[0] = 0;
            return 1;
        }
        Block block = resolveBlockByHash(blockHash);
        if (!(block instanceof MarrowBlock mb)) {
            out[0] = 0;
            return 1;
        }
        if (count == 0) {
            mb.clearShapeOverride();
            MODIFIED_SHAPE_BLOCKS.remove(mb);
            out[0] = 1;
            return 1;
        }
        float[] coords = new float[count * 6];
        for (int i = 0; i < count; i++) {
            int base = 12 + i * PlayerOpsCodec.BLOCK_SHAPE_BOX_BYTES;
            float x0 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base));
            float y0 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 4));
            float z0 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 8));
            float x1 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 12));
            float y1 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 16));
            float z1 = Float.intBitsToFloat(PlayerOpsCodec.le32(in, base + 20));
            if (!isValidShapeBox(x0, y0, z0, x1, y1, z1)) {
                out[0] = 0;
                return 1;
            }
            int ci = i * 6;
            coords[ci] = x0;
            coords[ci + 1] = y0;
            coords[ci + 2] = z0;
            coords[ci + 3] = x1;
            coords[ci + 4] = y1;
            coords[ci + 5] = z1;
        }
        VoxelShape[] rotated = buildRotatedShapes(coords, count);
        mb.setShapeOverride(rotated);
        MODIFIED_SHAPE_BLOCKS.add(mb);
        out[0] = 1;
        return 1;
    }

    static boolean isValidShapeBox(float x0, float y0, float z0, float x1, float y1, float z1) {
        return Float.isFinite(x0) && Float.isFinite(y0) && Float.isFinite(z0)
            && Float.isFinite(x1) && Float.isFinite(y1) && Float.isFinite(z1)
            && x0 >= SHAPE_COORD_MIN && y0 >= SHAPE_COORD_MIN && z0 >= SHAPE_COORD_MIN
            && x1 <= SHAPE_COORD_MAX && y1 <= SHAPE_COORD_MAX && z1 <= SHAPE_COORD_MAX
            && x0 < x1 && y0 < y1 && z0 < z1;
    }

    /**
     * Rotates a north-facing box array clockwise around Y into {@code [NORTH, EAST, SOUTH, WEST]}
     * (matching {@code Direction.get2DDataValue()} order: 0=S, 1=W, 2=N, 3=E).
     */
    static float[] rotateBoxHorizontal(float x0, float y0, float z0, float x1, float y1, float z1, int cwSteps) {
        return switch (cwSteps & 3) {
            case 0 -> new float[] { x0, y0, z0, x1, y1, z1 }; // NORTH
            case 1 -> new float[] { 1.0f - z1, y0, x0, 1.0f - z0, y1, x1 }; // EAST
            case 2 -> new float[] { 1.0f - x1, y0, 1.0f - z1, 1.0f - x0, y1, 1.0f - z0 }; // SOUTH
            default -> new float[] { z0, y0, 1.0f - x1, z1, y1, 1.0f - x0 }; // WEST
        };
    }

    private static VoxelShape[] buildRotatedShapes(float[] coords, int count) {
        // Indexed by Direction.get2DDataValue(): 0=SOUTH(2), 1=WEST(3), 2=NORTH(0), 3=EAST(1).
        int[] stepsFor2d = { 2, 3, 0, 1 };
        VoxelShape[] out = new VoxelShape[4];
        for (int d = 0; d < 4; d++) {
            VoxelShape acc = Shapes.empty();
            for (int i = 0; i < count; i++) {
                int ci = i * 6;
                float[] r = rotateBoxHorizontal(
                    coords[ci], coords[ci + 1], coords[ci + 2],
                    coords[ci + 3], coords[ci + 4], coords[ci + 5],
                    stepsFor2d[d]
                );
                acc = Shapes.or(acc, Shapes.box(r[0], r[1], r[2], r[3], r[4], r[5]));
            }
            out[d] = acc.optimize();
        }
        return out;
    }

    // ---- Queued CMD_PLAYER_OP handlers (SUB_SPAWN_ENTITY_NBT, SUB_SET_ITEM_COOLDOWN) ----

    static boolean handleSetItemCooldown(
        Mc264Adapter adapter, ServerPlayer sp, byte[] payload, int offset, int length
    ) {
        if (adapter == null || sp == null || length != PlayerOpsCodec.SET_ITEM_COOLDOWN_CMD_BYTES) {
            return false;
        }
        long itemHash = PlayerOpsCodec.le64(payload, offset + 8);
        int ticks = PlayerOpsCodec.le32(payload, offset + 16);
        if (itemHash == 0L || ticks > PlayerOpsCodec.ITEM_COOLDOWN_MAX_TICKS) {
            return false;
        }
        Item item = adapter.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return false;
        }
        ItemStack probe = new ItemStack(item);
        ItemCooldowns cds = sp.getCooldowns();
        if (ticks <= 0) {
            cds.removeCooldown(cds.getCooldownGroup(probe));
        } else {
            cds.addCooldown(probe, ticks);
        }
        return true;
    }

    static int syncSpawnEntityNbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null
            || inLen < PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES || inLen > in.length
            || outCap < PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES
            || out.length < PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES) {
            return -1;
        }
        int snbtLen = PlayerOpsCodec.le32(in, 4);
        if (snbtLen < 0 || snbtLen > CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES
            || PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES + snbtLen != inLen) {
            return -1;
        }
        PlayerOpsCodec.putLe64(out, 0, 0L);
        if (!PlayerOpsCodec.isValidSyncSpawnEntityNbtRequest(in, inLen)
            || srv == null || adapter == null || !srv.isSameThread()
            || adapter.isRemoteServerSession() || adapter.isServerStoppingOrStopped()) {
            return PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 8));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 16));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(in, 24));
        long typeHash = PlayerOpsCodec.le64(in, 32);
        Entity ent = spawnEntityNbt(
            srv, adapter, dim, x, y, z, typeHash,
            in, PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_HDR_BYTES, snbtLen,
            CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES
        );
        if (ent == null || ent.isRemoved()) {
            return PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES;
        }
        HostCoreRuntime rt = adapter.runtime();
        if (rt != null && rt.isEntityMirrorActive()) {
            adapter.streamSingleEntity(ent);
        }
        PlayerOpsCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(ent.getId()));
        return PlayerOpsCodec.SYNC_SPAWN_ENTITY_NBT_RESP_BYTES;
    }

    static boolean handleSpawnEntityNbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] payload, int offset, int length
    ) {
        if (srv == null || adapter == null || payload == null || offset < 0
            || length < PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES
            || offset > payload.length - length) {
            return false;
        }
        int dim = PlayerOpsCodec.le32(payload, offset + 8);
        int snbtLen = PlayerOpsCodec.le32(payload, offset + 12);
        double x = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 16));
        double y = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 24));
        double z = Double.longBitsToDouble(PlayerOpsCodec.le64(payload, offset + 32));
        long typeHash = PlayerOpsCodec.le64(payload, offset + 40);
        long transientId = PlayerOpsCodec.le64(payload, offset + 48);
        if (snbtLen < 0 || snbtLen > PlayerOpsCodec.SNBT_MAX_BYTES
            || PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES + snbtLen != length) {
            return false;
        }
        boolean[] handledNoOp = { false };
        Entity ent = spawnEntityNbt(
            srv, adapter, dim, x, y, z, typeHash,
            payload, offset + PlayerOpsCodec.SPAWN_ENTITY_NBT_HDR_BYTES, snbtLen,
            PlayerOpsCodec.SNBT_MAX_BYTES, handledNoOp
        );
        if (ent == null) {
            return handledNoOp[0];
        }
        if (transientId != 0L) {
            adapter.bindTransientEntity(srv, transientId, ent.getId());
        }
        return true;
    }

    private static Entity spawnEntityNbt(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int dim,
        double x,
        double y,
        double z,
        long typeHash,
        byte[] buf,
        int snbtOff,
        int snbtLen,
        int maxSnbtBytes
    ) {
        return spawnEntityNbt(srv, adapter, dim, x, y, z, typeHash, buf, snbtOff, snbtLen, maxSnbtBytes, null);
    }

    private static Entity spawnEntityNbt(
        MinecraftServer srv,
        Mc264Adapter adapter,
        int dim,
        double x,
        double y,
        double z,
        long typeHash,
        byte[] buf,
        int snbtOff,
        int snbtLen,
        int maxSnbtBytes,
        boolean[] outHandledNoOp
    ) {
        if (srv == null || adapter == null || buf == null || snbtOff < 0
            || snbtLen < 0 || snbtLen > maxSnbtBytes || snbtOff > buf.length - snbtLen
            || typeHash == 0L
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        return spawnEntityNbtInLevel(
            adapter.levelForDim(dim), x, y, z, typeHash, buf, snbtOff, snbtLen, maxSnbtBytes, outHandledNoOp
        );
    }

    /**
     * Validates entity type and bounded SNBT before checking runtime world availability so
     * malformed or forbidden queued spawns still fail closed ({@code outHandledNoOp[0] == false}),
     * while valid spawns into an absent dimension, unloaded chunk, peaceful-blocked mob, or
     * vetoed/rejected {@code addFreshEntity} are treated as consumed no-ops (matching #828).
     */
    static Entity spawnEntityNbtInLevel(
        ServerLevel lvl,
        double x,
        double y,
        double z,
        long typeHash,
        byte[] buf,
        int snbtOff,
        int snbtLen,
        int maxSnbtBytes,
        boolean[] outHandledNoOp
    ) {
        if (buf == null || snbtOff < 0 || snbtLen < 0 || snbtLen > maxSnbtBytes
            || snbtOff > buf.length - snbtLen || typeHash == 0L
            || !Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        EntityType<?> type = resolveEntityTypeByHash(typeHash);
        if (!isAllowedSpawnEntityType(type)) {
            return null;
        }
        Identifier typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        if (typeKey == null || isForbiddenEntityId(typeKey.toString())) {
            return null;
        }
        CompoundTag tag = parseBoundedSnbt(
            buf, snbtOff, snbtLen, maxSnbtBytes,
            PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES, MAX_PARSED_ENTITY_NBT_BYTES
        );
        if (tag == null) {
            return null;
        }
        boolean wasEmpty = tag.isEmpty();
        int[] entityCount = { 1 };
        if (!sanitizeEntityTag(tag, typeKey.toString(), entityCount, 0)) {
            return null;
        }
        if (lvl == null) {
            if (outHandledNoOp != null) outHandledNoOp[0] = true;
            return null;
        }
        BlockPos bp = BlockPos.containing(x, y, z);
        if (!lvl.isInWorldBounds(bp)) {
            return null;
        }
        if (!lvl.hasChunk(bp.getX() >> 4, bp.getZ() >> 4)) {
            if (outHandledNoOp != null) outHandledNoOp[0] = true;
            return null;
        }
        Entity ent;
        try {
            ent = EntityType.loadEntityRecursive(type, tag, lvl, EntitySpawnReason.TRIGGERED, e -> {
                e.setUUID(UUID.randomUUID());
                e.snapTo(x, y, z, e.getYRot(), e.getXRot());
                return e;
            });
        } catch (RuntimeException e) {
            return null;
        }
        if (ent == null) {
            return null;
        }
        if (lvl.getDifficulty() == net.minecraft.world.Difficulty.PEACEFUL
            && ent instanceof Mob && !ent.getType().isAllowedInPeaceful()) {
            if (outHandledNoOp != null) outHandledNoOp[0] = true;
            return null;
        }
        if (wasEmpty && ent instanceof Mob mob) {
            mob.finalizeSpawn(lvl, lvl.getCurrentDifficultyAt(bp), EntitySpawnReason.TRIGGERED, null);
        }
        // Call addFreshEntity directly so a veto on the root entity returns false (vanilla
        // tryAddFreshEntityWithPassengers ignores addFreshEntity's boolean return) and does not
        // strand passengers in the world.
        if (!lvl.addFreshEntity(ent) || ent.isRemoved() || lvl.getEntity(ent.getId()) != ent) {
            if (outHandledNoOp != null) outHandledNoOp[0] = true;
            return null;
        }
        if (ent.isVehicle()) {
            java.util.List<Entity> passengers = ent.getSelfAndPassengers().skip(1L).toList();
            for (Entity passenger : passengers) {
                if (!lvl.addFreshEntity(passenger) || passenger.isRemoved()) {
                    passenger.stopRiding();
                }
            }
        }
        return ent;
    }

    // ---- Bounded SNBT parsing & safety validators ----

    static String decodeStrictUtf8(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || off > buf.length - len) {
            return null;
        }
        if (len == 0) {
            return "";
        }
        try {
            return StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buf, off, len))
                .toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    static CompoundTag parseBoundedSnbt(byte[] buf, int off, int len) {
        return parseBoundedSnbt(
            buf, off, len,
            PlayerOpsCodec.SNBT_MAX_BYTES,
            PlayerOpsCodec.SNBT_MAX_NODES,
            MAX_PARSED_NBT_BYTES
        );
    }

    static CompoundTag parseBoundedEntitySnbt(byte[] buf, int off, int len) {
        return parseBoundedSnbt(
            buf, off, len,
            CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES,
            PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES,
            MAX_PARSED_ENTITY_NBT_BYTES
        );
    }

    private static CompoundTag parseBoundedSnbt(
        byte[] buf, int off, int len, int maxBytes, int maxNodes, int maxParsedBytes
    ) {
        if (len < 0 || len > maxBytes) {
            return null;
        }
        String s = decodeStrictUtf8(buf, off, len);
        if (s == null) {
            return null;
        }
        String trimmed = s.trim();
        if (trimmed.isEmpty()) {
            return new CompoundTag();
        }
        if (!PlayerOpsCodec.checkSnbtLexicalBounds(trimmed, PlayerOpsCodec.SNBT_MAX_DEPTH)) {
            return null;
        }
        CompoundTag tag;
        try {
            tag = TagParser.parseCompoundFully(trimmed);
        } catch (CommandSyntaxException | RuntimeException e) {
            return null;
        }
        if (tag == null || !checkTagBudget(tag, PlayerOpsCodec.SNBT_MAX_DEPTH, maxNodes, maxParsedBytes)) {
            return null;
        }
        return tag;
    }

    private static volatile TagParser<Tag> nbtTagParser;

    /**
     * Parses a strict, non-empty, NUL-free SNBT {@link ListTag} ({@code [...]}) with lexical depth
     * pre-scan and iterative {@link #checkTagBudget} enforcement. Returns {@code null} on any error.
     */
    static ListTag parseBoundedSnbtList(
        byte[] buf, int off, int len, int maxBytes, int maxDepth, int maxNodes, int maxParsedBytes
    ) {
        if (buf == null || off < 0 || len < 1 || len > maxBytes || off > buf.length - len) {
            return null;
        }
        for (int i = 0; i < len; i++) {
            if (buf[off + i] == 0) {
                return null;
            }
        }
        String s = decodeStrictUtf8(buf, off, len);
        if (s == null || s.indexOf('\0') >= 0) {
            return null;
        }
        String trimmed = s.trim();
        if (trimmed.isEmpty() || !PlayerOpsCodec.checkSnbtListLexicalBounds(trimmed, maxDepth)) {
            return null;
        }
        TagParser<Tag> parser = nbtTagParser;
        if (parser == null) {
            parser = TagParser.create(NbtOps.INSTANCE);
            nbtTagParser = parser;
        }
        final Tag tag;
        try {
            tag = parser.parseFully(trimmed);
        } catch (CommandSyntaxException | RuntimeException e) {
            return null;
        }
        if (!(tag instanceof ListTag list) || !checkTagBudget(list, maxDepth, maxNodes, maxParsedBytes)) {
            return null;
        }
        return list;
    }

    /** Iterative depth, node-count, and byte-size audit on a parsed NBT {@link Tag}. */
    static boolean checkTagBudget(Tag root, int maxDepth, int maxNodes, int maxBytes) {
        if (root == null || root instanceof EndTag) {
            return false;
        }
        ArrayDeque<Tag> stack = new ArrayDeque<>();
        ArrayDeque<Integer> depths = new ArrayDeque<>();
        stack.push(root);
        depths.push(Integer.valueOf(1));
        int nodes = 0;
        long bytes = 0L;
        while (!stack.isEmpty()) {
            Tag cur = stack.pop();
            int depth = depths.pop().intValue();
            if (cur == null || cur instanceof EndTag || depth > maxDepth) {
                return false;
            }
            nodes++;
            if (nodes > maxNodes) {
                return false;
            }
            if (cur instanceof CompoundTag ct) {
                bytes += 48L;
                for (String k : ct.keySet()) {
                    bytes += 28L + 2L * k.length();
                    if (bytes > maxBytes) {
                        return false;
                    }
                    Tag child = ct.get(k);
                    if (child == null || child instanceof EndTag) {
                        return false;
                    }
                    stack.push(child);
                    depths.push(Integer.valueOf(depth + 1));
                }
            } else if (cur instanceof ListTag lt) {
                bytes += 36L;
                int sz = lt.size();
                if (nodes + sz > maxNodes) {
                    return false;
                }
                for (int i = 0; i < sz; i++) {
                    Tag child = lt.get(i);
                    if (child == null || child instanceof EndTag) {
                        return false;
                    }
                    stack.push(child);
                    depths.push(Integer.valueOf(depth + 1));
                }
            } else {
                bytes += Math.max(0, cur.sizeInBytes());
            }
            if (bytes > maxBytes) {
                return false;
            }
        }
        return true;
    }

    static boolean isForbiddenEntityId(String rawId) {
        if (rawId == null || rawId.isEmpty()) {
            return true;
        }
        String norm = rawId.indexOf(':') >= 0 ? rawId : "minecraft:" + rawId;
        return FORBIDDEN_ENTITY_IDS.contains(norm);
    }

    static boolean isForbiddenBlockEntityId(String rawId) {
        if (rawId == null || rawId.isEmpty()) {
            return false;
        }
        String norm = rawId.indexOf(':') >= 0 ? rawId : "minecraft:" + rawId;
        return FORBIDDEN_BLOCK_ENTITY_IDS.contains(norm);
    }

    private static boolean isAllowedSpawnEntityType(EntityType<?> type) {
        if (type == null || !type.canSummon()) {
            return false;
        }
        return type != EntityTypes.PLAYER
            && type != EntityTypes.COMMAND_BLOCK_MINECART
            && type != EntityTypes.SPAWNER_MINECART;
    }

    static boolean sanitizeEntityTag(CompoundTag tag, String forcedId, int[] totalEntities, int depth) {
        if (depth > PlayerOpsCodec.SNBT_MAX_PASSENGERS_TOTAL) {
            return false;
        }
        tag.putString("id", forcedId);
        tag.remove("UUID");
        tag.remove("Pos");
        if (tag.contains("Passengers")) {
            Tag rawPass = tag.get("Passengers");
            if (!(rawPass instanceof ListTag list)) {
                return false;
            }
            for (int i = 0; i < list.size(); i++) {
                Tag elem = list.get(i);
                if (!(elem instanceof CompoundTag ptag)) {
                    return false;
                }
                totalEntities[0]++;
                if (totalEntities[0] > PlayerOpsCodec.SNBT_MAX_PASSENGERS_TOTAL) {
                    return false;
                }
                String pid = ptag.getStringOr("id", "");
                if (isForbiddenEntityId(pid)) {
                    return false;
                }
                Identifier pKey = Identifier.tryParse(pid);
                if (pKey == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(pKey)) {
                    return false;
                }
                EntityType<?> pType = BuiltInRegistries.ENTITY_TYPE.getValue(pKey);
                if (!isAllowedSpawnEntityType(pType)) {
                    return false;
                }
                if (!sanitizeEntityTag(ptag, pKey.toString(), totalEntities, depth + 1)) {
                    return false;
                }
            }
        }
        return true;
    }

    static boolean containsMarrowWrapperKey(CompoundTag tag) {
        if (tag == null) {
            return false;
        }
        for (String k : tag.keySet()) {
            if (Mc264ItemDetails.isMarrowDataKey(k)) {
                return true;
            }
        }
        return false;
    }

    static boolean validateComponentPatchTag(CompoundTag patchTag) {
        for (String k : patchTag.keySet()) {
            String norm = k.startsWith("!") ? k.substring(1) : k;
            if (norm.indexOf(':') < 0) {
                norm = "minecraft:" + norm;
            }
            Tag val = patchTag.get(k);
            if ("minecraft:custom_data".equals(norm) && val instanceof CompoundTag cd) {
                if (containsMarrowWrapperKey(cd)) {
                    return false;
                }
            } else if ("minecraft:block_entity_data".equals(norm) && val instanceof CompoundTag bed) {
                if (isForbiddenBlockEntityId(bed.getStringOr("id", ""))) {
                    return false;
                }
            } else if ("minecraft:entity_data".equals(norm) && val instanceof CompoundTag ed) {
                String eid = ed.getStringOr("id", "");
                if (!eid.isEmpty() && isForbiddenEntityId(eid)) {
                    return false;
                }
            }
        }
        return true;
    }

    @SuppressWarnings("deprecation")
    private static Holder.Reference<Item> itemHolder(Item item) {
        return item.builtInRegistryHolder();
    }

    private static ServerPlayer findPlayer(MinecraftServer srv, int mcId) {
        for (ServerPlayer sp : srv.getPlayerList().getPlayers()) {
            if (sp.getId() == mcId) {
                return sp;
            }
        }
        return null;
    }

    private static EntityType<?> resolveEntityTypeByHash(long hash) {
        for (EntityType<?> type : BuiltInRegistries.ENTITY_TYPE) {
            if (Mc264SpawnHooks.entityTypeHash(type) == hash) {
                return type;
            }
        }
        return null;
    }

    private static Block resolveBlockByHash(long hash) {
        for (Block block : BuiltInRegistries.BLOCK) {
            Identifier key = BuiltInRegistries.BLOCK.getKey(block);
            if (key != null && Xxh64.hash(key.toString()) == hash) {
                return block;
            }
        }
        return null;
    }
}
