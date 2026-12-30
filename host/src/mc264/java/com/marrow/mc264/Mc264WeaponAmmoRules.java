package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.ServerPolicyCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.Unit;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.ProjectileWeaponItem;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/**
 * Dedicated-server-safe, per-mod-slot runtime weapon ammunition rules for
 * {@code WorldWrite.weapon_ammo_rule} ({@link ServerPolicyCodec#SYNC_OP_WEAPON_AMMO_RULE}),
 * with bounded, coalesced S2C synchronization over {@link HostCallCodec#CHANNEL_BLOCK_SYNC}
 * ({@link HostCallCodec#MBS1_WEAPON_AMMO_RULES_SET}).
 *
 * <p>Server-owned and remote-client-mirrored tables are kept strictly separate so inbound
 * packets can never overwrite integrated-server state in singleplayer. Reads use a single
 * {@code volatile boolean} fast path when idle and lock-free immutable snapshots when active.
 * Imports zero {@code net.minecraft.client.*} classes, uses zero reflection, and triggers zero
 * Minecraft {@code <clinit>} during static initialization, {@link #reset()}, or codec calls.
 */
public final class Mc264WeaponAmmoRules {
    /** Maximum valid mod slot index (exclusive), matching runtime {@code MAX_MOD_SLOTS}. */
    static final int MAX_MOD_SLOTS = ServerPolicyCodec.MAX_MOD_SLOTS;
    private static final int MAX_ITEM_HASH_CACHE = 65_536;
    private static final long[] EMPTY_LONGS = new long[0];

    /** Merged {@code (weapon, ammo)} rule key. */
    record RuleKey(long weaponHash, long ammoHash) {}
    private record SlotRuleKey(int slot, long weaponHash, long ammoHash) {}

    private static final class FlagCounts {
        int prefer;
        int infinity;
        int infNoAmmo;

        void add(int flags, int delta) {
            if ((flags & ServerPolicyCodec.AMMO_RULE_PREFER) != 0) prefer += delta;
            if ((flags & ServerPolicyCodec.AMMO_RULE_INFINITY) != 0) infinity += delta;
            if ((flags & ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO) != 0) infNoAmmo += delta;
        }

        int flags() {
            return (prefer > 0 ? ServerPolicyCodec.AMMO_RULE_PREFER : 0)
                | (infinity > 0 ? ServerPolicyCodec.AMMO_RULE_INFINITY : 0)
                | (infNoAmmo > 0 ? ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO : 0);
        }
    }

    private static final class WeaponRules {
        final Long2IntOpenHashMap flagsByAmmo;
        /** Unsigned-sorted ammo hashes carrying {@code AMMO_RULE_INFINITY_WITHOUT_AMMO}. */
        final long[] infNoAmmoSorted;

        WeaponRules(Long2IntOpenHashMap flagsByAmmo, long[] infNoAmmoSorted) {
            this.flagsByAmmo = flagsByAmmo;
            this.infNoAmmoSorted = infNoAmmoSorted;
        }
    }

    private static final class Snapshot {
        final Long2ObjectOpenHashMap<WeaponRules> byWeapon;
        final boolean hasAny;
        final boolean hasAnyInfinity;

        Snapshot(Long2ObjectOpenHashMap<WeaponRules> byWeapon, boolean hasAny, boolean hasAnyInfinity) {
            this.byWeapon = byWeapon;
            this.hasAny = hasAny;
            this.hasAnyInfinity = hasAnyInfinity;
        }
    }

    private static final Snapshot EMPTY = new Snapshot(new Long2ObjectOpenHashMap<>(0), false, false);

    private static final Object LOCK = new Object();
    private static final HashMap<SlotRuleKey, Integer> SERVER_BY_SLOT = new HashMap<>();
    private static final int[] SERVER_SLOT_COUNTS = new int[MAX_MOD_SLOTS];
    private static final HashMap<RuleKey, FlagCounts> SERVER_MERGED = new HashMap<>();
    private static final LinkedHashSet<RuleKey> DIRTY = new LinkedHashSet<>();
    private static boolean dirtyFull;
    private static volatile boolean syncDirty;

    private static final HashMap<RuleKey, Integer> REMOTE_MERGED = new HashMap<>();

    private static volatile Snapshot serverSnap = EMPTY;
    private static volatile Snapshot remoteSnap = EMPTY;
    private static volatile boolean hasAnyRules;
    private static volatile boolean hasAnyInfinityRules;

    private static final ConcurrentHashMap<Item, Long> ITEM_HASH_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Long, Item> HASH_ITEM_CACHE = new ConcurrentHashMap<>();

    private Mc264WeaponAmmoRules() {}

    /** Returns {@code true} when any server or remote-client weapon ammo rule is active. */
    public static boolean hasAnyRules() {
        return hasAnyRules;
    }

    /** Clears both server-owned and remote-client-mirrored rules and cached item hashes. */
    public static void reset() {
        synchronized (LOCK) {
            SERVER_BY_SLOT.clear();
            Arrays.fill(SERVER_SLOT_COUNTS, 0);
            SERVER_MERGED.clear();
            DIRTY.clear();
            dirtyFull = false;
            syncDirty = false;
            REMOTE_MERGED.clear();
            serverSnap = EMPTY;
            remoteSnap = EMPTY;
            hasAnyRules = false;
            hasAnyInfinityRules = false;
        }
        ITEM_HASH_CACHE.clear();
        HASH_ITEM_CACHE.clear();
    }

    /** Clears only server-owned rules (e.g. on server stop). */
    public static void resetServer() {
        synchronized (LOCK) {
            SERVER_BY_SLOT.clear();
            Arrays.fill(SERVER_SLOT_COUNTS, 0);
            SERVER_MERGED.clear();
            DIRTY.clear();
            dirtyFull = false;
            syncDirty = false;
            serverSnap = EMPTY;
            refreshFlagsLocked();
        }
    }

    /** Clears only remote-client S2C-mirrored rules and cached item hashes on disconnect. */
    public static void resetRemoteClient() {
        synchronized (LOCK) {
            REMOTE_MERGED.clear();
            remoteSnap = EMPTY;
            refreshFlagsLocked();
        }
        ITEM_HASH_CACHE.clear();
        HASH_ITEM_CACHE.clear();
    }

    /** Removes all server-owned rules registered by {@code slot} and marks merged deltas dirty. */
    public static void clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) return;
        synchronized (LOCK) {
            if (SERVER_SLOT_COUNTS[slot] <= 0) return;
            boolean changed = false;
            Iterator<Map.Entry<SlotRuleKey, Integer>> it = SERVER_BY_SLOT.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<SlotRuleKey, Integer> e = it.next();
                SlotRuleKey sk = e.getKey();
                if (sk.slot() != slot) continue;
                int oldFlags = e.getValue();
                it.remove();
                RuleKey rk = new RuleKey(sk.weaponHash(), sk.ammoHash());
                FlagCounts fc = SERVER_MERGED.get(rk);
                if (fc != null) {
                    int before = fc.flags();
                    fc.add(oldFlags, -1);
                    int after = fc.flags();
                    if (after == 0) {
                        SERVER_MERGED.remove(rk);
                    }
                    if (after != before) {
                        markDirtyLocked(rk);
                        changed = true;
                    }
                }
            }
            SERVER_SLOT_COUNTS[slot] = 0;
            if (changed) {
                serverSnap = buildServerSnapshotLocked();
                refreshFlagsLocked();
            }
        }
    }

    /** Server-only, mutating handler for {@link ServerPolicyCodec#SYNC_OP_WEAPON_AMMO_RULE}. */
    static int hcWeaponAmmoRule(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ServerPolicyCodec.WEAPON_AMMO_RULE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        int ownerSlot = HostCallCodec.getLe32(in, 0);
        int flags = HostCallCodec.getLe32(in, 4);
        long weaponHash = HostCallCodec.getLe64(in, 8);
        long ammoHash = HostCallCodec.getLe64(in, 16);
        if (!isValidRuleArgs(ownerSlot, weaponHash, ammoHash, flags)) {
            return 1;
        }
        if (ad == null || ad.isServerStoppingOrStopped() || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 1;
        }
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread() || !srv.isRunning() || srv.isStopped()) {
            return 1;
        }
        if (flags != 0) {
            if (HostCallCodec.isClientRenderStackKey(weaponHash)
                || HostCallCodec.isClientRenderStackKey(ammoHash)) {
                return 1;
            }
            Item weaponItem = ad.resolveItemByHash(weaponHash);
            Item ammoItem = ad.resolveItemByHash(ammoHash);
            if (!(weaponItem instanceof ProjectileWeaponItem)
                || ammoItem == null || ammoItem == Items.AIR) {
                return 1;
            }
            if (HASH_ITEM_CACHE.size() < MAX_ITEM_HASH_CACHE) {
                HASH_ITEM_CACHE.putIfAbsent(ammoHash, ammoItem);
            }
        }
        out[0] = (byte) (setServerRule(ownerSlot, weaponHash, ammoHash, flags) ? 1 : 0);
        return 1;
    }

    /** Pure argument validation (zero MC {@code <clinit>}). */
    static boolean isValidRuleArgs(int slot, long weaponHash, long ammoHash, int flags) {
        return slot >= 0 && slot < MAX_MOD_SLOTS
            && weaponHash != 0L && ammoHash != 0L
            && (flags & ~ServerPolicyCodec.AMMO_RULE_FLAGS_MASK) == 0;
    }

    /** Pure server-table mutation (package-private for unit tests without a live server). */
    static boolean setServerRule(int slot, long weaponHash, long ammoHash, int flags) {
        if (!isValidRuleArgs(slot, weaponHash, ammoHash, flags)) {
            return false;
        }
        synchronized (LOCK) {
            SlotRuleKey sk = new SlotRuleKey(slot, weaponHash, ammoHash);
            RuleKey rk = new RuleKey(weaponHash, ammoHash);
            Integer prevObj = SERVER_BY_SLOT.get(sk);
            int prev = prevObj != null ? prevObj : 0;
            if (prev == flags) {
                return true;
            }
            if (flags == 0) {
                SERVER_BY_SLOT.remove(sk);
                SERVER_SLOT_COUNTS[slot]--;
                FlagCounts fc = SERVER_MERGED.get(rk);
                if (fc != null) {
                    int before = fc.flags();
                    fc.add(prev, -1);
                    int after = fc.flags();
                    if (after == 0) SERVER_MERGED.remove(rk);
                    if (after != before) {
                        markDirtyLocked(rk);
                        serverSnap = buildServerSnapshotLocked();
                        refreshFlagsLocked();
                    }
                }
                return true;
            }
            if (prevObj == null) {
                if (SERVER_SLOT_COUNTS[slot] >= ServerPolicyCodec.WEAPON_AMMO_RULE_MAX_PER_SLOT
                    || SERVER_BY_SLOT.size() >= ServerPolicyCodec.WEAPON_AMMO_RULE_MAX_TOTAL) {
                    return false;
                }
                SERVER_SLOT_COUNTS[slot]++;
            }
            SERVER_BY_SLOT.put(sk, flags);
            FlagCounts fc = SERVER_MERGED.computeIfAbsent(rk, k -> new FlagCounts());
            int before = fc.flags();
            if (prev != 0) fc.add(prev, -1);
            fc.add(flags, 1);
            int after = fc.flags();
            if (after != before) {
                markDirtyLocked(rk);
                serverSnap = buildServerSnapshotLocked();
                refreshFlagsLocked();
            }
            return true;
        }
    }

    /** Returns merged flags for {@code (weaponHash, ammoHash)} in the server or remote table (for tests). */
    static int mergedFlagsForTest(boolean remote, long weaponHash, long ammoHash) {
        return flagsFor(remote ? remoteSnap : serverSnap, weaponHash, ammoHash);
    }

    /** Returns a copy of the unsigned-sorted {@code INFINITY_WITHOUT_AMMO} hashes for {@code weaponHash}. */
    static long[] infNoAmmoOrderForTest(boolean remote, long weaponHash) {
        Snapshot snap = remote ? remoteSnap : serverSnap;
        WeaponRules wr = snap.byWeapon.get(weaponHash);
        return wr == null ? EMPTY_LONGS : wr.infNoAmmoSorted.clone();
    }

    /** Pure decision helper for {@link #filterProcessAmmoUse} (zero MC {@code <clinit>}). */
    static int computeFilteredAmmoUse(int orig, long weaponHash, long ammoHash, boolean weaponHasInfinity) {
        if (orig <= 0 || !weaponHasInfinity) return orig;
        int flags = flagsFor(serverSnap, weaponHash, ammoHash);
        int mask = ServerPolicyCodec.AMMO_RULE_INFINITY | ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO;
        return (flags & mask) != 0 ? 0 : orig;
    }

    /**
     * {@code headOverrideRef} on {@code Player.getProjectile(ItemStack)ItemStack} (client and server).
     * Returns {@code null} to keep vanilla behavior, or the chosen/synthesized projectile stack.
     */
    public static ItemStack overrideGetProjectile(Player player, ItemStack weapon) {
        if (!hasAnyRules || player == null || weapon == null || weapon.isEmpty()) {
            return null;
        }
        Item wItem = weapon.getItem();
        if (!(wItem instanceof ProjectileWeaponItem pwi)) {
            return null;
        }
        boolean clientSide = player.level() != null && player.level().isClientSide();
        Snapshot snap = activeSnapshot(clientSide);
        if (!snap.hasAny) {
            return null;
        }
        WeaponRules wr = snap.byWeapon.get(itemHash(wItem));
        if (wr == null) {
            return null;
        }
        // Ammunition held in offhand/mainhand always wins, matching vanilla.
        ItemStack held = ProjectileWeaponItem.getHeldProjectile(player, pwi.getSupportedHeldProjectiles());
        if (!held.isEmpty()) {
            return null;
        }
        Predicate<ItemStack> supported = pwi.getAllSupportedProjectiles();
        Inventory inv = player.getInventory();
        ItemStack firstVanilla = null;
        int size = inv.getContainerSize();
        for (int i = 0; i < size; i++) {
            ItemStack st = inv.getItem(i);
            if (st.isEmpty() || !supported.test(st)) {
                continue;
            }
            int flags = wr.flagsByAmmo.get(itemHash(st.getItem()));
            if ((flags & ServerPolicyCodec.AMMO_RULE_PREFER) != 0) {
                return st;
            }
            if (firstVanilla == null) {
                firstVanilla = st;
            }
        }
        if (firstVanilla != null) {
            return firstVanilla;
        }
        if (player.hasInfiniteMaterials() || wr.infNoAmmoSorted.length == 0 || !hasInfinity(weapon)) {
            return null;
        }
        for (long ammoHash : wr.infNoAmmoSorted) {
            Item ammoItem = resolveItem(ammoHash);
            if (ammoItem == null || ammoItem == Items.AIR) {
                continue;
            }
            ItemStack synth = new ItemStack(ammoItem);
            if (!supported.test(synth)) {
                continue;
            }
            // Tag synthesized ammo intangible so it can never be picked up as a duplicate arrow.
            synth.set(DataComponents.INTANGIBLE_PROJECTILE, Unit.INSTANCE);
            return synth;
        }
        return null;
    }

    /**
     * {@code tailFilterReturn} on {@code EnchantmentHelper.processAmmoUse(ServerLevel, ItemStack, ItemStack, int)I}.
     * Returns {@code 0} when {@code weapon} carries {@code minecraft:infinity} and a rule enables
     * {@code AMMO_RULE_INFINITY} or {@code AMMO_RULE_INFINITY_WITHOUT_AMMO} for {@code (weapon, ammo)}.
     */
    public static int filterProcessAmmoUse(int orig, ItemStack weapon, ItemStack ammo) {
        if (orig <= 0 || !hasAnyInfinityRules || weapon == null || ammo == null
            || weapon.isEmpty() || ammo.isEmpty()) {
            return orig;
        }
        int flags = flagsFor(serverSnap, itemHash(weapon.getItem()), itemHash(ammo.getItem()));
        int mask = ServerPolicyCodec.AMMO_RULE_INFINITY | ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO;
        if ((flags & mask) == 0) {
            return orig;
        }
        return hasInfinity(weapon) ? 0 : orig;
    }

    private static boolean hasInfinity(ItemStack weapon) {
        ItemEnchantments enchants = weapon.getOrDefault(DataComponents.ENCHANTMENTS, ItemEnchantments.EMPTY);
        if (enchants.isEmpty()) {
            return false;
        }
        for (Object2IntMap.Entry<Holder<Enchantment>> e : enchants.entrySet()) {
            if (e.getIntValue() > 0 && e.getKey().is(Enchantments.INFINITY)) {
                return true;
            }
        }
        return false;
    }

    private static Snapshot activeSnapshot(boolean clientSide) {
        if (!clientSide) {
            return serverSnap;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad != null && ad.server() != null) {
            return serverSnap;
        }
        return remoteSnap;
    }

    private static int flagsFor(Snapshot snap, long weaponHash, long ammoHash) {
        if (!snap.hasAny || weaponHash == 0L || ammoHash == 0L) return 0;
        WeaponRules wr = snap.byWeapon.get(weaponHash);
        return wr == null ? 0 : wr.flagsByAmmo.get(ammoHash);
    }

    private static long itemHash(Item item) {
        if (item == null || item == Items.AIR) return 0L;
        Long cached = ITEM_HASH_CACHE.get(item);
        if (cached != null) return cached;
        Identifier id = BuiltInRegistries.ITEM.getKey(item);
        if (id == null) return 0L;
        long h = Xxh64.hash(id.toString());
        if (ITEM_HASH_CACHE.size() < MAX_ITEM_HASH_CACHE) {
            ITEM_HASH_CACHE.putIfAbsent(item, h);
        }
        return h;
    }

    private static Item resolveItem(long hash) {
        if (hash == 0L) return null;
        Item cached = HASH_ITEM_CACHE.get(hash);
        if (cached != null) return cached;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        Item found = ad != null ? ad.resolveItemByHash(hash) : null;
        if (found == null) {
            for (Item it : BuiltInRegistries.ITEM) {
                if (itemHash(it) == hash) {
                    found = it;
                    break;
                }
            }
        }
        if (found != null && found != Items.AIR && HASH_ITEM_CACHE.size() < MAX_ITEM_HASH_CACHE) {
            HASH_ITEM_CACHE.putIfAbsent(hash, found);
        }
        return found;
    }

    private static void markDirtyLocked(RuleKey rk) {
        if (!dirtyFull) {
            DIRTY.add(rk);
            if (DIRTY.size() > ServerPolicyCodec.WEAPON_AMMO_RULE_MAX_TOTAL) {
                DIRTY.clear();
                dirtyFull = true;
            }
        }
        syncDirty = true;
    }

    private static void refreshFlagsLocked() {
        hasAnyRules = serverSnap.hasAny || remoteSnap.hasAny;
        hasAnyInfinityRules = serverSnap.hasAnyInfinity;
    }

    private static Snapshot buildServerSnapshotLocked() {
        if (SERVER_MERGED.isEmpty()) return EMPTY;
        Long2ObjectOpenHashMap<Long2IntOpenHashMap> tmp = new Long2ObjectOpenHashMap<>();
        boolean anyInf = false;
        int infMask = ServerPolicyCodec.AMMO_RULE_INFINITY | ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO;
        for (Map.Entry<RuleKey, FlagCounts> e : SERVER_MERGED.entrySet()) {
            int f = e.getValue().flags();
            if (f == 0) continue;
            if ((f & infMask) != 0) anyInf = true;
            RuleKey rk = e.getKey();
            Long2IntOpenHashMap m = tmp.get(rk.weaponHash());
            if (m == null) {
                m = new Long2IntOpenHashMap();
                tmp.put(rk.weaponHash(), m);
            }
            m.put(rk.ammoHash(), f);
        }
        return finalizeSnapshot(tmp, anyInf);
    }

    private static Snapshot buildRemoteSnapshotLocked() {
        if (REMOTE_MERGED.isEmpty()) return EMPTY;
        Long2ObjectOpenHashMap<Long2IntOpenHashMap> tmp = new Long2ObjectOpenHashMap<>();
        boolean anyInf = false;
        int infMask = ServerPolicyCodec.AMMO_RULE_INFINITY | ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO;
        for (Map.Entry<RuleKey, Integer> e : REMOTE_MERGED.entrySet()) {
            int f = e.getValue();
            if (f == 0) continue;
            if ((f & infMask) != 0) anyInf = true;
            RuleKey rk = e.getKey();
            Long2IntOpenHashMap m = tmp.get(rk.weaponHash());
            if (m == null) {
                m = new Long2IntOpenHashMap();
                tmp.put(rk.weaponHash(), m);
            }
            m.put(rk.ammoHash(), f);
        }
        return finalizeSnapshot(tmp, anyInf);
    }

    private static Snapshot finalizeSnapshot(Long2ObjectOpenHashMap<Long2IntOpenHashMap> tmp, boolean anyInf) {
        if (tmp.isEmpty()) return EMPTY;
        Long2ObjectOpenHashMap<WeaponRules> byWeapon = new Long2ObjectOpenHashMap<>(tmp.size());
        for (var e : tmp.long2ObjectEntrySet()) {
            Long2IntOpenHashMap m = e.getValue();
            int noAmmoCount = 0;
            for (var ae : m.long2IntEntrySet()) {
                if ((ae.getIntValue() & ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO) != 0) {
                    noAmmoCount++;
                }
            }
            long[] sorted;
            if (noAmmoCount == 0) {
                sorted = EMPTY_LONGS;
            } else {
                sorted = new long[noAmmoCount];
                int idx = 0;
                for (var ae : m.long2IntEntrySet()) {
                    if ((ae.getIntValue() & ServerPolicyCodec.AMMO_RULE_INFINITY_WITHOUT_AMMO) != 0) {
                        // Flip sign bit so signed Arrays.sort produces exact unsigned order.
                        sorted[idx++] = ae.getLongKey() ^ Long.MIN_VALUE;
                    }
                }
                Arrays.sort(sorted);
                for (int i = 0; i < sorted.length; i++) {
                    sorted[i] ^= Long.MIN_VALUE;
                }
            }
            byWeapon.put(e.getLongKey(), new WeaponRules(m, sorted));
        }
        return new Snapshot(byWeapon, true, anyInf);
    }

    // -------------------------------------------------------------------------
    // S2C synchronization over marrow:block_sync (MBS1)
    // -------------------------------------------------------------------------

    /** Flushes coalesced weapon-ammo-rule deltas to connected remote players once per server tick. */
    static void onServerTickAfter(Mc264Adapter ad, MinecraftServer srv) {
        if (!syncDirty) return;
        if (ad == null || srv == null || !srv.isSameThread()) return;
        if (!Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            synchronized (LOCK) {
                DIRTY.clear();
                dirtyFull = false;
                syncDirty = false;
            }
            return;
        }
        List<byte[]> frames = drainPendingSyncFrames();
        for (int i = 0; i < frames.size(); i++) {
            Mc264CollisionPolicy.broadcastToRemote(ad, srv, frames.get(i));
        }
    }

    /** Sends all active merged weapon-ammo rules to a newly joined remote {@code player}. */
    static void syncAllToPlayer(ServerPlayer player) {
        if (player == null || player.connection == null) return;
        if (!serverSnap.hasAny) return;
        List<byte[]> frames = encodeFullSnapshotFrames();
        for (int i = 0; i < frames.size(); i++) {
            Mc264CollisionPolicy.sendOne(player, frames.get(i));
        }
    }

    /** Encodes all active server merged rules into chunked {@code MBS1} frames (empty when none active). */
    static List<byte[]> encodeFullSnapshotFrames() {
        synchronized (LOCK) {
            if (SERVER_MERGED.isEmpty()) return List.of();
            ArrayList<RuleKey> keys = new ArrayList<>(SERVER_MERGED.keySet());
            return encodeFramesLocked(keys, true);
        }
    }

    /** Drains and encodes coalesced dirty server changes into bounded {@code MBS1} frames. */
    static List<byte[]> drainPendingSyncFrames() {
        synchronized (LOCK) {
            if (!syncDirty) return List.of();
            boolean full = dirtyFull;
            ArrayList<RuleKey> keys = full
                ? new ArrayList<>(SERVER_MERGED.keySet())
                : new ArrayList<>(DIRTY);
            DIRTY.clear();
            dirtyFull = false;
            syncDirty = false;
            if (keys.isEmpty() && !full) return List.of();
            return encodeFramesLocked(keys, full);
        }
    }

    private static List<byte[]> encodeFramesLocked(List<RuleKey> keys, boolean resetFirst) {
        int chunk = HostCallCodec.MBS1_WEAPON_AMMO_SYNC_CHUNK;
        int hdr = HostCallCodec.MBS1_WEAPON_AMMO_HDR_BYTES;
        int rec = HostCallCodec.MBS1_WEAPON_AMMO_REC_BYTES;
        if (keys.isEmpty()) {
            byte[] frame = new byte[hdr];
            writeHeader(frame, 0, resetFirst ? HostCallCodec.MBS1_ENCHANT_FRAME_RESET_FIRST : 0);
            return List.of(frame);
        }
        ArrayList<byte[]> out = new ArrayList<>((keys.size() + chunk - 1) / chunk);
        for (int off = 0; off < keys.size(); off += chunk) {
            int n = Math.min(chunk, keys.size() - off);
            byte[] frame = new byte[hdr + n * rec];
            int ff = (resetFirst && off == 0) ? HostCallCodec.MBS1_ENCHANT_FRAME_RESET_FIRST : 0;
            writeHeader(frame, n, ff);
            for (int i = 0; i < n; i++) {
                RuleKey rk = keys.get(off + i);
                FlagCounts fc = SERVER_MERGED.get(rk);
                int f = fc != null ? fc.flags() : 0;
                int at = hdr + i * rec;
                HostCallCodec.putLe64(frame, at, rk.weaponHash());
                HostCallCodec.putLe64(frame, at + 8, rk.ammoHash());
                HostCallCodec.putLe32(frame, at + 16, f);
            }
            out.add(frame);
        }
        return out;
    }

    private static void writeHeader(byte[] frame, int count, int frameFlags) {
        HostCallCodec.putLe32(frame, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(frame, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(frame, 6, HostCallCodec.MBS1_WEAPON_AMMO_RULES_SET);
        HostCallCodec.putLe16(frame, 8, count);
        HostCallCodec.putLe16(frame, 10, frameFlags);
    }

    /** Atomically validates and applies an inbound {@link HostCallCodec#MBS1_WEAPON_AMMO_RULES_SET} frame. */
    static boolean applyRemoteFrame(Mc264Adapter ad, byte[] data) {
        if (ad != null && ad.server() != null) return false;
        int hdr = HostCallCodec.MBS1_WEAPON_AMMO_HDR_BYTES;
        int rec = HostCallCodec.MBS1_WEAPON_AMMO_REC_BYTES;
        if (data == null || data.length < hdr) return false;
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_WEAPON_AMMO_RULES_SET) {
            return false;
        }
        int count = HostCallCodec.getLe16(data, 8);
        int frameFlags = HostCallCodec.getLe16(data, 10);
        if ((frameFlags & ~HostCallCodec.MBS1_ENCHANT_FRAME_FLAGS_MASK) != 0) return false;
        boolean resetFirst = (frameFlags & HostCallCodec.MBS1_ENCHANT_FRAME_RESET_FIRST) != 0;
        if (count > HostCallCodec.MBS1_WEAPON_AMMO_SYNC_CHUNK
            || (count == 0 && !resetFirst)
            || data.length != hdr + count * rec) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            int at = hdr + i * rec;
            long w = HostCallCodec.getLe64(data, at);
            long a = HostCallCodec.getLe64(data, at + 8);
            int f = HostCallCodec.getLe32(data, at + 16);
            if (w == 0L || a == 0L || (f & ~ServerPolicyCodec.AMMO_RULE_FLAGS_MASK) != 0) {
                return false;
            }
        }
        synchronized (LOCK) {
            HashMap<RuleKey, Integer> next = resetFirst ? new HashMap<>() : new HashMap<>(REMOTE_MERGED);
            for (int i = 0; i < count; i++) {
                int at = hdr + i * rec;
                RuleKey rk = new RuleKey(HostCallCodec.getLe64(data, at), HostCallCodec.getLe64(data, at + 8));
                int f = HostCallCodec.getLe32(data, at + 16);
                if (f == 0) {
                    next.remove(rk);
                } else {
                    if (!next.containsKey(rk) && next.size() >= ServerPolicyCodec.WEAPON_AMMO_RULE_MAX_TOTAL) {
                        return false;
                    }
                    next.put(rk, f);
                }
            }
            REMOTE_MERGED.clear();
            REMOTE_MERGED.putAll(next);
            remoteSnap = buildRemoteSnapshotLocked();
            refreshFlagsLocked();
            return true;
        }
    }
}
