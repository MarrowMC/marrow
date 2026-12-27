package com.marrow.mc264;

import com.google.common.collect.ImmutableSet;
import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.PlayerOpsCodec;
import it.unimi.dsi.fastutil.ints.Int2ObjectMap;
import it.unimi.dsi.fastutil.ints.Int2ObjectMaps;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import com.mojang.serialization.DataResult;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.RegistryOps;
import net.minecraft.resources.ResourceKey;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.memory.MemoryModuleType;
import net.minecraft.world.entity.ai.village.poi.PoiType;
import net.minecraft.world.entity.ai.village.poi.PoiTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.npc.villager.AbstractVillager;
import net.minecraft.world.entity.npc.villager.Villager;
import net.minecraft.world.entity.npc.villager.VillagerData;
import net.minecraft.world.entity.npc.villager.VillagerProfession;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.util.Unit;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.trading.MerchantOffer;
import net.minecraft.world.item.trading.MerchantOffers;
import net.minecraft.world.inventory.MerchantMenu;
import net.minecraft.world.item.trading.TradeSet;
import net.minecraft.world.item.trading.VillagerTrade;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.storage.loot.LootContext;
import net.minecraft.world.level.storage.loot.LootParams;
import net.minecraft.world.level.storage.loot.LootTable;
import net.minecraft.world.level.storage.loot.parameters.LootContextParamSets;
import net.minecraft.world.level.storage.loot.parameters.LootContextParams;

/**
 * Dedicated-server-safe pre-freeze registration for {@code MEXT}/{@code MPOI} ({@link PoiType})
 * and {@code MEXT}/{@code MVPR} ({@link VillagerProfession}), plus zero-reflection
 * {@link PoiTypes#forState}, {@link PoiTypes#hasPoi}, and {@code GiveGiftToHero.getLootTableToThrow}
 * tail filters.
 */
public final class Mc264VillagerPoi {
    private static final ConcurrentHashMap<BlockState, Holder<PoiType>> CUSTOM_POI_BY_STATE =
        new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<ResourceKey<VillagerProfession>, ResourceKey<LootTable>>
        CUSTOM_HERO_GIFTS = new ConcurrentHashMap<>();
    private static volatile boolean hasCustomPoi;
    private static volatile boolean hasCustomGifts;

    private Mc264VillagerPoi() {}

    /** {@code tailFilterReturn} on {@code PoiTypes.forState(BlockState)}. */
    public static Optional<Holder<PoiType>> filterPoiForState(Optional<Holder<PoiType>> orig, BlockState state) {
        if (!hasCustomPoi || state == null || (orig != null && orig.isPresent())) {
            return orig;
        }
        Holder<PoiType> h = CUSTOM_POI_BY_STATE.get(state);
        return h != null ? Optional.of(h) : orig;
    }

    /** {@code tailFilterReturn} on {@code PoiTypes.hasPoi(BlockState)}. */
    public static boolean filterHasPoi(boolean orig, BlockState state) {
        if (orig || !hasCustomPoi || state == null) {
            return orig;
        }
        return CUSTOM_POI_BY_STATE.containsKey(state);
    }

    /** {@code tailFilterReturn} on {@code GiveGiftToHero.getLootTableToThrow(Villager)}. */
    public static ResourceKey<LootTable> filterHeroGiftLootTable(
        ResourceKey<LootTable> orig, Villager villager
    ) {
        if (!hasCustomGifts || villager == null || villager.isBaby()) {
            return orig;
        }
        VillagerData data = villager.getVillagerData();
        if (data == null || data.profession() == null) {
            return orig;
        }
        Optional<ResourceKey<VillagerProfession>> profKey = data.profession().unwrapKey();
        if (profKey.isEmpty()) {
            return orig;
        }
        return resolveHeroGiftLootTable(orig, false, profKey.get());
    }

    /** Resolves a registered custom Hero of the Village gift loot table for an adult villager profession. */
    static ResourceKey<LootTable> resolveHeroGiftLootTable(
        ResourceKey<LootTable> orig, boolean baby, ResourceKey<VillagerProfession> profKey
    ) {
        if (!hasCustomGifts || baby || profKey == null) {
            return orig;
        }
        ResourceKey<LootTable> custom = CUSTOM_HERO_GIFTS.get(profKey);
        return custom != null ? custom : orig;
    }

    /** Validates and records an optional {@code MVPR} v2 Hero of the Village gift loot table ID. */
    static boolean registerHeroGift(
        ResourceKey<VillagerProfession> profKey, String profId, String lootTableId, HostDiagRing diag
    ) {
        if (lootTableId == null || lootTableId.isEmpty()) {
            return false;
        }
        int colon = lootTableId.indexOf(':');
        if (colon <= 0 || colon >= lootTableId.length() - 1 || lootTableId.indexOf(':', colon + 1) >= 0) {
            if (diag != null) {
                diag.warn("MVPR_GIFT", "Profession " + profId + " has invalid hero_gift_loot_table: " + lootTableId);
            }
            return false;
        }
        Identifier giftId = Identifier.tryParse(lootTableId);
        if (giftId == null) {
            if (diag != null) {
                diag.warn("MVPR_GIFT", "Profession " + profId + " has invalid hero_gift_loot_table: " + lootTableId);
            }
            return false;
        }
        if (profKey == null) {
            return false;
        }
        CUSTOM_HERO_GIFTS.put(profKey, ResourceKey.create(Registries.LOOT_TABLE, giftId));
        hasCustomGifts = true;
        return true;
    }

    static boolean hasCustomHeroGifts() {
        return hasCustomGifts;
    }

    static void resetHeroGiftsForTest() {
        hasCustomGifts = false;
        CUSTOM_HERO_GIFTS.clear();
    }

    /** Registers {@code MEXT}/{@code MPOI} {@link PoiType} entries before {@code BuiltInRegistries} freeze. */
    static int registerPoiTypes(McntExtDir.PoiTypeDef[] defs, HostDiagRing diag) {
        if (defs == null || defs.length == 0) return 0;
        int count = 0;
        for (McntExtDir.PoiTypeDef def : defs) {
            if (def == null) continue;
            Identifier id = Identifier.tryParse(def.id());
            if (id == null) {
                if (diag != null) diag.warn("MPOI_ID", "Skipping invalid POI type ID: " + def.id());
                continue;
            }
            if (BuiltInRegistries.POINT_OF_INTEREST_TYPE.containsKey(id)) {
                continue;
            }
            Set<BlockState> states = new LinkedHashSet<>();
            boolean bad = false;
            for (String raw : def.blocksCsv().split(",")) {
                String token = raw.trim();
                if (token.isEmpty()) continue;
                Identifier bid = Identifier.tryParse(token);
                if (bid == null || !BuiltInRegistries.BLOCK.containsKey(bid)) {
                    if (diag != null) diag.warn("MPOI_BLOCK", "POI " + def.id() + " references unknown block " + token);
                    bad = true;
                    break;
                }
                Block blk = BuiltInRegistries.BLOCK.getValue(bid);
                if (blk == null || blk == Blocks.AIR) {
                    if (diag != null) diag.warn("MPOI_BLOCK", "POI " + def.id() + " cannot bind air block " + token);
                    bad = true;
                    break;
                }
                for (BlockState st : blk.getStateDefinition().getPossibleStates()) {
                    if (PoiTypes.hasPoi(st) || CUSTOM_POI_BY_STATE.containsKey(st)) {
                        if (diag != null) {
                            diag.warn("MPOI_CONFLICT", "POI " + def.id() + " conflicts on block state " + st);
                        }
                        bad = true;
                        break;
                    }
                    states.add(st);
                }
                if (bad) break;
            }
            if (bad || states.isEmpty()) {
                if (!bad && diag != null) diag.warn("MPOI_EMPTY", "POI " + def.id() + " resolved to 0 block states");
                continue;
            }
            ResourceKey<PoiType> key = ResourceKey.create(Registries.POINT_OF_INTEREST_TYPE, id);
            ImmutableSet<BlockState> frozen = ImmutableSet.copyOf(states);
            Holder.Reference<PoiType> holder = Registry.registerForHolder(
                BuiltInRegistries.POINT_OF_INTEREST_TYPE,
                key,
                new PoiType(frozen, def.maxTickets(), def.validRange()));
            for (BlockState st : frozen) {
                CUSTOM_POI_BY_STATE.put(st, holder);
            }
            hasCustomPoi = true;
            count++;
        }
        return count;
    }

    /** Registers {@code MEXT}/{@code MVPR} {@link VillagerProfession} entries before {@code BuiltInRegistries} freeze. */
    static int registerVillagerProfessions(McntExtDir.VillagerProfDef[] defs, HostDiagRing diag) {
        if (defs == null || defs.length == 0) return 0;
        int count = 0;
        for (McntExtDir.VillagerProfDef def : defs) {
            if (def == null) continue;
            Identifier id = Identifier.tryParse(def.id());
            Identifier poiId = Identifier.tryParse(def.poiId());
            if (id == null || poiId == null) {
                if (diag != null) diag.warn("MVPR_ID", "Skipping invalid villager profession " + def.id() + " (poi=" + def.poiId() + ")");
                continue;
            }
            if (BuiltInRegistries.VILLAGER_PROFESSION.containsKey(id)) {
                continue;
            }
            if (!BuiltInRegistries.POINT_OF_INTEREST_TYPE.containsKey(poiId)) {
                if (diag != null) diag.warn("MVPR_POI", "Profession " + def.id() + " references unknown POI " + def.poiId());
                continue;
            }
            SoundEvent workSound = null;
            if (!def.workSoundId().isEmpty()) {
                Identifier sid = Identifier.tryParse(def.workSoundId());
                if (sid != null && BuiltInRegistries.SOUND_EVENT.containsKey(sid)) {
                    // SOUND_EVENT uses standalone holders that bind during freeze(); avoid getValue() on unbound refs.
                    Optional<Holder.Reference<SoundEvent>> sref = BuiltInRegistries.SOUND_EVENT.get(sid);
                    workSound = (sref.isPresent() && sref.get().isBound())
                        ? sref.get().value()
                        : SoundEvent.createVariableRangeEvent(sid);
                } else if (diag != null) {
                    diag.warn("MVPR_SOUND", "Profession " + def.id() + " references unknown work_sound " + def.workSoundId());
                }
            }
            String nameKey = def.nameKey().isEmpty()
                ? "entity.minecraft.villager." + id.getNamespace() + "." + id.getPath().replace('/', '.')
                : def.nameKey();
            Int2ObjectMap<ResourceKey<TradeSet>> trades = parseTradeSets(def.id(), def.tradeSetsCsv(), diag);
            ResourceKey<PoiType> poiKey = ResourceKey.create(Registries.POINT_OF_INTEREST_TYPE, poiId);
            Predicate<Holder<PoiType>> poiPred = h -> h != null && h.is(poiKey);
            ResourceKey<VillagerProfession> key = ResourceKey.create(Registries.VILLAGER_PROFESSION, id);
            Registry.register(
                BuiltInRegistries.VILLAGER_PROFESSION,
                key,
                new VillagerProfession(
                    Component.translatable(nameKey),
                    poiPred,
                    poiPred,
                    ImmutableSet.of(),
                    ImmutableSet.of(),
                    workSound,
                    trades));
            registerHeroGift(key, def.id(), def.heroGiftLootTable(), diag);
            count++;
        }
        return count;
    }

    /** Parses {@code "1=ns:a,2=ns:b"} (levels {@code 1..=5}) into an unmodifiable {@link Int2ObjectMap}. */
    private static Int2ObjectMap<ResourceKey<TradeSet>> parseTradeSets(String profId, String csv, HostDiagRing diag) {
        if (csv == null || csv.isEmpty()) return Int2ObjectMaps.emptyMap();
        Int2ObjectOpenHashMap<ResourceKey<TradeSet>> map = new Int2ObjectOpenHashMap<>();
        for (String raw : csv.split(",")) {
            String token = raw.trim();
            if (token.isEmpty()) continue;
            int eq = token.indexOf('=');
            if (eq <= 0 || eq >= token.length() - 1) {
                if (diag != null) diag.warn("MVPR_TRADE", "Profession " + profId + " has invalid trade_set entry: " + token);
                continue;
            }
            int lvl;
            try {
                lvl = Integer.parseInt(token.substring(0, eq).trim());
            } catch (NumberFormatException ex) {
                if (diag != null) diag.warn("MVPR_TRADE", "Profession " + profId + " has invalid trade level: " + token);
                continue;
            }
            Identifier tsId = Identifier.tryParse(token.substring(eq + 1).trim());
            if (lvl < 1 || lvl > 5 || tsId == null) {
                if (diag != null) diag.warn("MVPR_TRADE", "Profession " + profId + " has out-of-range/invalid trade_set: " + token);
                continue;
            }
            map.put(lvl, ResourceKey.create(Registries.TRADE_SET, tsId));
        }
        return map.isEmpty() ? Int2ObjectMaps.emptyMap() : Int2ObjectMaps.unmodifiable(map);
    }

    private static final ThreadLocal<MerchantOffers> ACTIVE_TRADE_OFFERS = new ThreadLocal<>();

    /**
     * {@code beforeInvoke} on {@code Villager.getTradingPlayer()} inside
     * {@code Villager.updateSpecialPrices(Player)} (right after the vanilla reputation and Hero of
     * the Village loop, and right before {@code MerchantMenu.updateSellItem()} /
     * {@code Player.sendMerchantOffers(...)}). Zero-allocation fast path when unsubscribed.
     */
    public static void onUpdateSpecialPrices(Villager villager, Player player) {
        handleUpdateSpecialPrices(Mc264Adapter.activeAdapter(), villager, player);
    }

    static void handleUpdateSpecialPrices(Mc264Adapter ad, Villager villager, Player player) {
        if (ad == null || villager == null || !(player instanceof ServerPlayer sp)) {
            return;
        }
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHook(HostCoreRuntime.EXT_HOOK_ID_TRADE_PRICES)
            || rt.isInHostCall() || rt.isInNativeDispatch()) {
            return;
        }
        if (ACTIVE_TRADE_OFFERS.get() != null) {
            return;
        }
        if (villager.isRemoved() || !villager.isAlive()
            || sp.isRemoved() || !sp.isAlive() || Mc264FakePlayer.isSyntheticPlayer(sp)) {
            return;
        }
        if (!(villager.level() instanceof ServerLevel sl)) {
            return;
        }
        MinecraftServer srv = sl.getServer();
        if (srv == null || !srv.isSameThread() || ad.isServerStoppingOrStopped()) {
            return;
        }
        MerchantOffers offers = villager.getOffers();
        if (offers == null) {
            return;
        }
        int rep = Mc264EntityTraits.getVillagerReputation(villager, sp);
        MobEffectInstance hero = sp.getEffect(MobEffects.HERO_OF_THE_VILLAGE);
        int heroLevel = hero == null ? 0 : Math.clamp(hero.getAmplifier() + 1, 1, 255);
        int playerId = sp.getId();
        long playerActorId = Mc264Adapter.liveEntityId(playerId);
        long villagerId = Mc264Adapter.liveEntityId(villager.getId());
        int dim = Mc264Adapter.dimensionId(sl);
        Mc264Adapter.refreshActingPlayer(sp);
        ACTIVE_TRADE_OFFERS.set(offers);
        try {
            rt.dispatchTradePrices(playerId, playerActorId, dim, villagerId, rep, heroLevel, offers.size());
        } finally {
            ACTIVE_TRADE_OFFERS.remove();
        }
    }

    /** Mirrors {@code MerchantOffer.getModifiedCostCount}'s demand surcharge on Minecraft {@code 26.4.1}. */
    static int computeDemandDiff(MerchantOffer offer) {
        if (offer == null) return 0;
        int base = offer.getBaseCostA().getCount();
        return Math.max(0, Mth.floor((float) (base * offer.getDemand()) * offer.getPriceMultiplier()));
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_TRADE_PRICE_OFFERS} ({@code 4 B -> 4 + 32*N B},
     * {@code N <= 64}). Returns {@code 0} offers outside an active {@code .TradePrices} dispatch.
     */
    static int syncTradePriceOffers(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.TRADE_PRICE_OFFERS_REQ_BYTES
            || in.length < CombatEntityCodec.TRADE_PRICE_OFFERS_REQ_BYTES || outCap < 4) {
            return -2;
        }
        int reqMaxRaw = PlayerOpsCodec.le32(in, 0);
        int want = reqMaxRaw < 0
            ? CombatEntityCodec.TRADE_PRICE_MAX_OFFERS
            : Math.min(reqMaxRaw, CombatEntityCodec.TRADE_PRICE_MAX_OFFERS);
        int minCap = 4 + want * CombatEntityCodec.TRADE_PRICE_OFFER_BYTES;
        if (outCap < minCap || out.length < minCap) {
            return -2;
        }
        MerchantOffers offers = ACTIVE_TRADE_OFFERS.get();
        if (offers == null || want == 0) {
            PlayerOpsCodec.putLe32(out, 0, 0);
            return 4;
        }
        int written = Math.min(offers.size(), want);
        PlayerOpsCodec.putLe32(out, 0, written);
        for (int i = 0; i < written; i++) {
            MerchantOffer offer = offers.get(i);
            int at = 4 + i * CombatEntityCodec.TRADE_PRICE_OFFER_BYTES;
            if (offer == null) {
                PlayerOpsCodec.putLe64(out, at, 0L);
                PlayerOpsCodec.putLe64(out, at + 8, 0L);
                PlayerOpsCodec.putLe32(out, at + 16, 0);
                PlayerOpsCodec.putLe32(out, at + 20, 0);
                PlayerOpsCodec.putLe32(out, at + 24, 0);
                PlayerOpsCodec.putLe32(out, at + 28, 0);
                continue;
            }
            ItemStack base = offer.getBaseCostA();
            ItemStack res = offer.getResult();
            long costHash = (base == null || base.isEmpty()) ? 0L : Mc264PortBeOps.itemHashOf(base.getItem());
            long resHash = (res == null || res.isEmpty()) ? 0L : Mc264PortBeOps.itemHashOf(res.getItem());
            int baseCount = base == null ? 0 : Math.clamp(base.getCount(), 0, 0xFFFF);
            int maxStack = base == null ? 1 : Math.clamp(base.getMaxStackSize(), 1, 0xFFFF);
            PlayerOpsCodec.putLe64(out, at, costHash);
            PlayerOpsCodec.putLe64(out, at + 8, resHash);
            PlayerOpsCodec.putLe32(out, at + 16, computeDemandDiff(offer));
            PlayerOpsCodec.putLe32(out, at + 20, offer.getSpecialPriceDiff());
            out[at + 24] = (byte) baseCount;
            out[at + 25] = (byte) (baseCount >>> 8);
            out[at + 26] = (byte) maxStack;
            out[at + 27] = (byte) (maxStack >>> 8);
            PlayerOpsCodec.putLe32(out, at + 28, 0);
        }
        return 4 + written * CombatEntityCodec.TRADE_PRICE_OFFER_BYTES;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_TRADE_SET_PRICE_DIFF} ({@code 8 B -> 1 B bool}).
     * Valid only during an active {@code .TradePrices} dispatch on the calling thread.
     */
    static int syncTradeSetPriceDiff(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || out == null || inLen != CombatEntityCodec.TRADE_SET_PRICE_DIFF_REQ_BYTES
            || in.length < CombatEntityCodec.TRADE_SET_PRICE_DIFF_REQ_BYTES || outCap < 1 || out.length < 1) {
            return -2;
        }
        MerchantOffers offers = ACTIVE_TRADE_OFFERS.get();
        if (offers == null) {
            out[0] = 0;
            return 1;
        }
        int index = PlayerOpsCodec.le32(in, 0);
        int diff = PlayerOpsCodec.le32(in, 4);
        if (Integer.compareUnsigned(index, offers.size()) >= 0) {
            out[0] = 0;
            return 1;
        }
        MerchantOffer offer = offers.get(index);
        if (offer == null) {
            out[0] = 0;
            return 1;
        }
        ItemStack base = offer.getBaseCostA();
        int baseCount = base == null ? 1 : base.getCount();
        int maxStack = base == null ? 1 : base.getMaxStackSize();
        int clamped = CombatEntityCodec.clampTradePriceDiff(baseCount, computeDemandDiff(offer), maxStack, diff);
        offer.setSpecialPriceDiff(clamped);
        out[0] = 1;
        return 1;
    }

    private static int replyRollI64(byte[] out, long value) {
        PlayerOpsCodec.putLe64(out, 0, value);
        return 8;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_VILLAGER_ROLL_OFFERS}
     * ({@code 16 B: entity:u64, level:u8, pad:[u8;3], want:u32 -> 8 B total:i64 + UTF-8 SNBT}).
     * Rolls the villager's profession {@link TradeSet} for {@code level} ({@code 1..=5}) into a
     * scratch {@link MerchantOffers} using a fresh {@link RandomSource} and {@link Optional#empty()}
     * random sequence so neither the villager's offers nor its RNG / world random sequence changes.
     */
    static int syncVillagerRollOffers(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != CombatEntityCodec.VILLAGER_ROLL_OFFERS_REQ_BYTES
            || in.length < CombatEntityCodec.VILLAGER_ROLL_OFFERS_REQ_BYTES
            || outCap < 8 || out.length < 8) {
            return -2;
        }
        if (in[9] != 0 || in[10] != 0 || in[11] != 0) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int level = in[8] & 0xFF;
        int want = PlayerOpsCodec.le32(in, 12);
        if (entityBits == 0L
            || level < CombatEntityCodec.VILLAGER_LEVEL_MIN
            || level > CombatEntityCodec.VILLAGER_LEVEL_MAX
            || want < 0) {
            return replyRollI64(out, -1L);
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyRollI64(out, -1L);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof Villager villager) || !villager.isAlive() || villager.isRemoved()
            || !(villager.level() instanceof ServerLevel sl)) {
            return replyRollI64(out, -1L);
        }
        byte[] utf8 = rollVillagerOffersSnbt(sl, villager, level);
        if (utf8 == null) {
            return replyRollI64(out, -1L);
        }
        PlayerOpsCodec.putLe64(out, 0, utf8.length);
        int cap = Math.min(want, Math.min(outCap, out.length) - 8);
        int copy = Math.min(utf8.length, Math.max(0, cap));
        if (copy > 0) {
            System.arraycopy(utf8, 0, out, 8, copy);
        }
        return 8 + copy;
    }

    /**
     * Rolls a {@link Villager}'s profession trades at {@code level} ({@code 1..=5}) without
     * mutating the villager or any world random sequence, returning encoded UTF-8 SNBT or
     * {@code null} on error/missing trade set/oversized output.
     */
    static byte[] rollVillagerOffersSnbt(ServerLevel sl, Villager villager, int level) {
        if (sl == null || villager == null
            || level < CombatEntityCodec.VILLAGER_LEVEL_MIN
            || level > CombatEntityCodec.VILLAGER_LEVEL_MAX) {
            return null;
        }
        try {
            VillagerData data = villager.getVillagerData();
            if (data == null || data.profession() == null) {
                return null;
            }
            VillagerProfession prof = data.profession().value();
            if (prof == null) {
                return null;
            }
            MerchantOffers scratch = new MerchantOffers();
            ResourceKey<TradeSet> key = prof.getTrades(level);
            if (key != null) {
                Optional<Registry<TradeSet>> regOpt = sl.registryAccess().lookup(Registries.TRADE_SET);
                if (regOpt.isEmpty()) {
                    return null;
                }
                Optional<TradeSet> tsOpt = regOpt.get().getOptional(key);
                if (tsOpt.isEmpty()) {
                    return null;
                }
                LootParams params = new LootParams.Builder(sl)
                    .withParameter(LootContextParams.ORIGIN, villager.position())
                    .withParameter(LootContextParams.THIS_ENTITY, villager)
                    .withParameter(LootContextParams.ADDITIONAL_COST_COMPONENT_ALLOWED, Unit.INSTANCE)
                    .create(LootContextParamSets.VILLAGER_TRADE);
                LootContext ctx = new LootContext.Builder(params)
                    .withOptionalRandomSource(RandomSource.create())
                    .create(Optional.empty());
                if (!rollOffersFromTradeSet(tsOpt.get(), ctx, scratch)) {
                    return null;
                }
            }
            return encodeOffersSnbt(sl.registryAccess(), scratch);
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Mirrors {@code AbstractVillager.addOffersFromItemListings*} into {@code scratch} using
     * {@code ctx.getRandom()}. Returns {@code false} when the trade set requests more than
     * {@link CombatEntityCodec#VILLAGER_OFFERS_MAX_COUNT} offers.
     */
    static boolean rollOffersFromTradeSet(TradeSet tradeSet, LootContext ctx, MerchantOffers scratch) {
        if (tradeSet == null || ctx == null || scratch == null) {
            return false;
        }
        int count = tradeSet.calculateNumberOfTrades(ctx);
        if (count <= 0) {
            return true;
        }
        if (count > CombatEntityCodec.VILLAGER_OFFERS_MAX_COUNT) {
            return false;
        }
        HolderSet<VillagerTrade> trades = tradeSet.trades();
        if (trades == null || trades.size() == 0) {
            return true;
        }
        ArrayList<Holder<VillagerTrade>> pool = new ArrayList<>(trades.size());
        for (Holder<VillagerTrade> h : trades) {
            pool.add(h);
        }
        boolean allowDup = tradeSet.allowDuplicates();
        RandomSource rng = ctx.getRandom();
        int added = 0;
        while (added < count && !pool.isEmpty()) {
            int idx = rng.nextInt(pool.size());
            Holder<VillagerTrade> holder = allowDup ? pool.get(idx) : pool.remove(idx);
            MerchantOffer offer = holder == null ? null : holder.value().getOffer(ctx);
            if (offer == null) {
                if (allowDup) {
                    pool.remove(idx);
                }
                continue;
            }
            scratch.add(offer);
            added++;
        }
        return true;
    }

    /**
     * Encodes {@code offers} with {@link MerchantOffers#CODEC} and {@link RegistryOps} to UTF-8
     * SNBT, returning {@code null} on codec error or when the result exceeds
     * {@link CombatEntityCodec#VILLAGER_OFFERS_SNBT_MAX_BYTES}.
     */
    static byte[] encodeOffersSnbt(HolderLookup.Provider registries, MerchantOffers offers) {
        if (registries == null || offers == null
            || offers.size() > CombatEntityCodec.VILLAGER_OFFERS_MAX_COUNT) {
            return null;
        }
        try {
            RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, registries);
            DataResult<Tag> res = MerchantOffers.CODEC.encodeStart(ops, offers);
            if (res.isError()) {
                return null;
            }
            Optional<Tag> tagOpt = res.result();
            if (tagOpt.isEmpty()) {
                return null;
            }
            byte[] utf8 = tagOpt.get().toString().getBytes(StandardCharsets.UTF_8);
            if (utf8.length > CombatEntityCodec.VILLAGER_OFFERS_SNBT_MAX_BYTES) {
                return null;
            }
            return utf8;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Strictly parses and decodes a non-empty, NUL-free, bounded compound SNBT ({@code {}} or
     * {@code {Recipes:[...]}}) into {@link MerchantOffers} using {@link Mc264WorldOps#parseBoundedEntitySnbt}
     * and {@link MerchantOffers#CODEC}. Rejects unknown top-level keys, partial/error codec
     * results, and lists with more than {@link CombatEntityCodec#VILLAGER_OFFERS_MAX_COUNT} offers.
     */
    static MerchantOffers decodeOffersSnbt(
        HolderLookup.Provider registries, byte[] buf, int off, int len
    ) {
        if (registries == null || buf == null || off < 0
            || len < 1 || len > CombatEntityCodec.VILLAGER_OFFERS_SNBT_MAX_BYTES
            || off > buf.length - len) {
            return null;
        }
        boolean hasNonWs = false;
        for (int i = 0; i < len; i++) {
            byte b = buf[off + i];
            if (b == 0) {
                return null;
            }
            if (b != ' ' && b != '\t' && b != '\r' && b != '\n') {
                hasNonWs = true;
            }
        }
        if (!hasNonWs) {
            return null;
        }
        CompoundTag tag = Mc264WorldOps.parseBoundedEntitySnbt(buf, off, len);
        if (tag == null) {
            return null;
        }
        for (String key : tag.keySet()) {
            if (!"Recipes".equals(key)) {
                return null;
            }
        }
        Tag recipes = tag.get("Recipes");
        if (recipes != null) {
            if (!(recipes instanceof ListTag list)
                || list.size() > CombatEntityCodec.VILLAGER_OFFERS_MAX_COUNT) {
                return null;
            }
        }
        try {
            RegistryOps<Tag> ops = RegistryOps.create(NbtOps.INSTANCE, registries);
            DataResult<MerchantOffers> res = MerchantOffers.CODEC.parse(ops, tag);
            if (res.isError()) {
                return null;
            }
            MerchantOffers decoded = res.result().orElse(null);
            if (decoded == null || decoded.size() > CombatEntityCodec.VILLAGER_OFFERS_MAX_COUNT) {
                return null;
            }
            return decoded;
        } catch (RuntimeException ex) {
            return null;
        }
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_VILLAGER_SET_OFFERS}
     * ({@code 12 + len B: entity:u64, snbt_len:u32, snbt -> 1 B bool}).
     * Applies synchronously on the server thread via {@link AbstractVillagerOffersAccess#marrow$setRawOffers}
     * (covering both {@link Villager} and {@code WanderingTrader} without triggering lazy
     * {@code getOffers()}), and refreshes an already-open {@link MerchantMenu} if a
     * {@link ServerPlayer} is currently trading with the merchant.
     */
    static int syncVillagerSetOffers(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null
            || inLen < CombatEntityCodec.VILLAGER_SET_OFFERS_HDR_BYTES
            || inLen > CombatEntityCodec.VILLAGER_SET_OFFERS_MAX_REQ_BYTES
            || in.length < inLen || outCap < 1 || out.length < 1) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int snbtLen = PlayerOpsCodec.le32(in, 8);
        if (snbtLen < 0 || snbtLen > CombatEntityCodec.VILLAGER_OFFERS_SNBT_MAX_BYTES
            || CombatEntityCodec.VILLAGER_SET_OFFERS_HDR_BYTES + snbtLen != inLen) {
            return -2;
        }
        if (entityBits == 0L || snbtLen == 0 || srv == null || adapter == null || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof AbstractVillager av) || !av.isAlive() || av.isRemoved()
            || !(av.level() instanceof ServerLevel sl)
            || !(av instanceof AbstractVillagerOffersAccess)) {
            out[0] = 0;
            return 1;
        }
        MerchantOffers decoded = decodeOffersSnbt(
            sl.registryAccess(), in, CombatEntityCodec.VILLAGER_SET_OFFERS_HDR_BYTES, snbtLen);
        if (decoded == null) {
            out[0] = 0;
            return 1;
        }
        out[0] = applyVillagerOffers(av, decoded) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Replaces {@code av}'s raw {@code offers} field without invoking {@code getOffers()}, and
     * syncs an already-open {@link MerchantMenu} when a live {@link ServerPlayer} is trading with
     * {@code av}. Package-private for tests.
     */
    static boolean applyVillagerOffers(AbstractVillager av, MerchantOffers offers) {
        if (av == null || offers == null || !(av instanceof AbstractVillagerOffersAccess oAcc)) {
            return false;
        }
        oAcc.marrow$setRawOffers(offers);
        if (av.getTradingPlayer() instanceof ServerPlayer sp
            && !sp.isRemoved()
            && sp.containerMenu instanceof MerchantMenu mm) {
            mm.updateSellItem();
            int level = (av instanceof Villager v && v.getVillagerData() != null)
                ? v.getVillagerData().level()
                : 1;
            sp.sendMerchantOffers(
                mm.containerId,
                offers,
                level,
                av.getVillagerXp(),
                av.showProgressBar(),
                av.canRestock()
            );
        }
        return true;
    }

    /**
     * Handles {@link CombatEntityCodec#SYNC_OP_VILLAGER_RELEASE_POIS}
     * ({@code 8 B: entity:u64 -> 1 B bool}). Releases {@code HOME}, {@code JOB_SITE},
     * {@code POTENTIAL_JOB_SITE}, and {@code MEETING_POINT} POI claims (matching
     * {@code Villager.releaseAllPois()}) and erases all four brain memories on a loaded,
     * non-removed {@link Villager}.
     */
    static int syncVillagerReleasePois(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null
            || inLen != CombatEntityCodec.VILLAGER_RELEASE_POIS_REQ_BYTES
            || in.length < CombatEntityCodec.VILLAGER_RELEASE_POIS_REQ_BYTES
            || outCap < 1 || out.length < 1) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        if (entityBits == 0L || srv == null || adapter == null
            || adapter.isServerStoppingOrStopped() || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (!(e instanceof Villager villager) || villager.isRemoved()
            || !(villager.level() instanceof ServerLevel sl)
            || !sl.hasChunk(villager.getBlockX() >> 4, villager.getBlockZ() >> 4)) {
            out[0] = 0;
            return 1;
        }
        out[0] = applyVillagerReleasePois(villager) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Releases all four villager POI memories ({@code HOME}, {@code JOB_SITE},
     * {@code POTENTIAL_JOB_SITE}, {@code MEETING_POINT}) and erases them from the villager's
     * {@link Brain}. Package-private for tests.
     */
    static boolean applyVillagerReleasePois(Villager villager) {
        if (villager == null || villager.isRemoved()) {
            return false;
        }
        villager.releasePoi(MemoryModuleType.HOME);
        villager.releasePoi(MemoryModuleType.JOB_SITE);
        villager.releasePoi(MemoryModuleType.POTENTIAL_JOB_SITE);
        villager.releasePoi(MemoryModuleType.MEETING_POINT);
        Brain<Villager> brain = villager.getBrain();
        if (brain != null) {
            brain.eraseMemory(MemoryModuleType.HOME);
            brain.eraseMemory(MemoryModuleType.JOB_SITE);
            brain.eraseMemory(MemoryModuleType.POTENTIAL_JOB_SITE);
            brain.eraseMemory(MemoryModuleType.MEETING_POINT);
        }
        return true;
    }
}