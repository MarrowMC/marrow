package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.Xxh64;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;

/**
 * Dedicated-server-safe, per-mod-slot runtime enchantment allow rules for
 * {@code WorldWrite.enchantment_allow_items} ({@link HostCallCodec#HC_ENCHANTMENT_ALLOW_ITEMS})
 * and {@code WorldWrite.enchantment_allow_pair} ({@link HostCallCodec#HC_ENCHANTMENT_ALLOW_PAIR}),
 * with bounded, coalesced S2C synchronization over {@link HostCallCodec#CHANNEL_BLOCK_SYNC}
 * ({@link HostCallCodec#MBS1_ENCHANT_ITEMS_SET} and {@link HostCallCodec#MBS1_ENCHANT_PAIRS_SET}).
 *
 * <p>Server-owned and remote-client-mirrored rule tables are kept strictly separate so inbound
 * packets can never overwrite integrated-server state in singleplayer. Reads use a single
 * {@code volatile boolean} fast path when idle and lock-free immutable snapshots when active.
 * Imports zero {@code net.minecraft.client.*} classes, uses zero reflection, and triggers zero
 * Minecraft {@code <clinit>} during static initialization, {@link #reset()}, or codec calls.
 */
public final class Mc264EnchantRules {
    /** Maximum valid mod slot index (exclusive), matching runtime {@code MAX_MOD_SLOTS}. */
    static final int MAX_MOD_SLOTS = 1024;
    private static final int MBS1_ENCHANT_HDR_BYTES = 12;
    private static final int MBS1_ENCHANT_REC_BYTES = 20;
    private static final int MAX_ITEM_HASH_CACHE = 65_536;

    /** Merged item or item-tag allow-rule key. */
    record ItemRuleKey(long enchHash, long targetHash, boolean isTag) {}
    private record SlotItemKey(int slot, long enchHash, long targetHash, boolean isTag) {}

    /** Canonical unsigned-ordered enchantment pair key ({@code Long.compareUnsigned(lo, hi) < 0}). */
    record PairKey(long lo, long hi) {
        static PairKey of(long a, long b) {
            return Long.compareUnsigned(a, b) <= 0 ? new PairKey(a, b) : new PairKey(b, a);
        }
    }
    private record SlotPairKey(int slot, long lo, long hi) {}
    private record SlotEnchKey(int slot, long enchHash) {}

    private static final class ModeCounts {
        int supported;
        int primary;

        int mode() {
            return (supported > 0 ? HostCallCodec.ENCHANT_ALLOW_SUPPORTED : 0)
                | (primary > 0 ? HostCallCodec.ENCHANT_ALLOW_PRIMARY : 0);
        }
    }

    /** Immutable-after-publish merged targets for one enchantment hash. */
    private record EnchTargets(Long2IntOpenHashMap items, long[] tagHashes, int[] tagModes) {}

    /** Immutable-after-publish lock-free read snapshot. */
    private record Snapshot(
        Long2ObjectOpenHashMap<EnchTargets> byEnch,
        Long2ObjectOpenHashMap<long[]> pairsByLo,
        Long2ObjectOpenHashMap<long[]> denyPairsByLo,
        boolean hasItems,
        boolean hasPairs,
        boolean hasDenyPairs
    ) {
        boolean hasAny() {
            return hasItems || hasPairs || hasDenyPairs;
        }
    }

    private static final Snapshot EMPTY = new Snapshot(null, null, null, false, false, false);
    private static final Object LOCK = new Object();

    // Server-authoritative per-slot and merged tables (guarded by LOCK).
    private static final HashMap<SlotItemKey, Integer> SERVER_ITEM_BY_SLOT = new HashMap<>();
    private static final HashMap<ItemRuleKey, ModeCounts> SERVER_ITEM_MERGED = new HashMap<>();
    private static final HashSet<SlotPairKey> SERVER_PAIR_BY_SLOT = new HashSet<>();
    private static final HashMap<PairKey, Integer> SERVER_PAIR_MERGED = new HashMap<>();
    private static final HashSet<SlotPairKey> SERVER_DENY_PAIR_BY_SLOT = new HashSet<>();
    private static final HashMap<PairKey, Integer> SERVER_DENY_PAIR_MERGED = new HashMap<>();
    private static final HashMap<SlotEnchKey, Integer> SERVER_SOURCE_DENY_BY_SLOT = new HashMap<>();
    private static volatile Long2IntOpenHashMap sourceDenySnap;
    private static volatile boolean hasAnyTableDenyRules;

    // Bounded coalesced S2C dirty queues (guarded by LOCK).
    private static final LinkedHashSet<ItemRuleKey> DIRTY_ITEMS = new LinkedHashSet<>();
    private static final LinkedHashSet<PairKey> DIRTY_PAIRS = new LinkedHashSet<>();
    private static final LinkedHashSet<PairKey> DIRTY_DENY_PAIRS = new LinkedHashSet<>();
    private static boolean dirtyItemsFull;
    private static boolean dirtyPairsFull;
    private static boolean dirtyDenyPairsFull;
    private static volatile boolean syncDirty;

    // Remote-client S2C-mirrored merged tables (guarded by LOCK).
    private static final HashMap<ItemRuleKey, Integer> REMOTE_ITEM_MERGED = new HashMap<>();
    private static final HashSet<PairKey> REMOTE_PAIR_MERGED = new HashSet<>();
    private static final HashSet<PairKey> REMOTE_DENY_PAIR_MERGED = new HashSet<>();

    // Lock-free published snapshots and single-load fast-path flags.
    private static volatile Snapshot serverSnap = EMPTY;
    private static volatile Snapshot remoteSnap = EMPTY;
    private static volatile boolean hasAnyItemRules;
    private static volatile boolean hasAnyPairRules;
    private static volatile boolean hasAnyDenyPairRules;

    // 0 = auto, 1 = force server table, 2 = force remote table (consulted only when no adapter is active).
    private static volatile int testSideOverride;

    // Cached xxh64("ns:path", 0) for non-Marrow Item instances; cleared on reset and disconnect.
    private static final ConcurrentHashMap<Item, Long> ITEM_HASH_CACHE = new ConcurrentHashMap<>();

    private Mc264EnchantRules() {}

    /** Returns {@code true} when any server or remote-client item/tag allow rule is active. */
    public static boolean hasAnyItemRules() {
        return hasAnyItemRules;
    }

    /** Returns {@code true} when any server or remote-client pair compatibility rule is active. */
    public static boolean hasAnyPairRules() {
        return hasAnyPairRules;
    }

    /** Returns {@code true} when any server or remote-client pair deny rule is active. */
    public static boolean hasAnyDenyPairRules() {
        return hasAnyDenyPairRules;
    }

    /** Returns {@code true} when any server-side {@code ENCHANT_SOURCE_TABLE} deny rule is active. */
    public static boolean hasAnyTableDenyRules() {
        return hasAnyTableDenyRules;
    }

    /** Clears all server rules, remote-client rules, pending sync deltas, and cached item hashes. */
    public static void reset() {
        synchronized (LOCK) {
            SERVER_ITEM_BY_SLOT.clear();
            SERVER_ITEM_MERGED.clear();
            SERVER_PAIR_BY_SLOT.clear();
            SERVER_PAIR_MERGED.clear();
            SERVER_DENY_PAIR_BY_SLOT.clear();
            SERVER_DENY_PAIR_MERGED.clear();
            SERVER_SOURCE_DENY_BY_SLOT.clear();
            sourceDenySnap = null;
            hasAnyTableDenyRules = false;
            DIRTY_ITEMS.clear();
            DIRTY_PAIRS.clear();
            DIRTY_DENY_PAIRS.clear();
            dirtyItemsFull = false;
            dirtyPairsFull = false;
            dirtyDenyPairsFull = false;
            syncDirty = false;
            REMOTE_ITEM_MERGED.clear();
            REMOTE_PAIR_MERGED.clear();
            REMOTE_DENY_PAIR_MERGED.clear();
            serverSnap = EMPTY;
            remoteSnap = EMPTY;
            hasAnyItemRules = false;
            hasAnyPairRules = false;
            hasAnyDenyPairRules = false;
            testSideOverride = 0;
        }
        ITEM_HASH_CACHE.clear();
    }

    /** Clears only remote-client S2C-mirrored rules and cached item hashes on disconnect/world leave. */
    public static void resetRemoteClient() {
        synchronized (LOCK) {
            REMOTE_ITEM_MERGED.clear();
            REMOTE_PAIR_MERGED.clear();
            REMOTE_DENY_PAIR_MERGED.clear();
            remoteSnap = EMPTY;
            refreshActiveFlagsLocked();
        }
        ITEM_HASH_CACHE.clear();
    }

    private static void refreshActiveFlagsLocked() {
        Snapshot s = serverSnap;
        Snapshot r = remoteSnap;
        hasAnyItemRules = s.hasItems || r.hasItems;
        hasAnyDenyPairRules = s.hasDenyPairs || r.hasDenyPairs;
        hasAnyPairRules = s.hasPairs || r.hasPairs || hasAnyDenyPairRules;
    }

    // -------------------------------------------------------------------------
    // Host-call entry points (server-only, server-thread-only)
    // -------------------------------------------------------------------------

    /**
     * Handles {@link HostCallCodec#HC_ENCHANTMENT_ALLOW_ITEMS} (24 B request -> 1 B bool).
     * Layout: {@code mod_slot:u32@0, ench_hash:u64@4, target_hash:u64@12, flags:u32@20}.
     */
    static int hcEnchantmentAllowItems(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.ENCHANT_ALLOW_ITEMS_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        long enchHash = HostCallCodec.getLe64(in, 4);
        long targetHash = HostCallCodec.getLe64(in, 12);
        int flags = HostCallCodec.getLe32(in, 20);
        if (slot < 0 || slot >= MAX_MOD_SLOTS
            || !HostCallCodec.isValidEnchantAllowItemsArgs(enchHash, targetHash, flags)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        boolean ok = setItemRuleServer(slot, enchHash, targetHash, flags);
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /**
     * Handles {@link HostCallCodec#HC_ENCHANTMENT_ALLOW_PAIR} (24 B request -> 1 B bool).
     * Layout: {@code mod_slot:u32@0, ench_a:u64@4, ench_b:u64@12, allow:u8@20, pad[3]=0@21}.
     */
    static int hcEnchantmentAllowPair(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return hcEnchantmentPair(ad, in, inLen, out, outCap, false);
    }

    /**
     * Handles {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_ENCHANTMENT_DENY_PAIR} (24 B request -> 1 B bool).
     * Layout: {@code mod_slot:u32@0, ench_a:u64@4, ench_b:u64@12, deny:u8@20, pad[3]=0@21}.
     */
    static int hcEnchantmentDenyPair(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return hcEnchantmentPair(ad, in, inLen, out, outCap, true);
    }

    /**
     * Handles {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_ENCHANTMENT_DENY} (20 B request -> 1 B bool).
     * Layout: {@code mod_slot:u32@0, ench_hash:u64@4, sources:u32@12, deny:u8@16, pad[3]=0@17}.
     */
    static int hcEnchantmentDeny(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != com.marrow.hostcore.ServerPolicyCodec.ENCHANT_DENY_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        long enchHash = HostCallCodec.getLe64(in, 4);
        int sources = HostCallCodec.getLe32(in, 12);
        int denyByte = in[16] & 0xFF;
        if (slot < 0 || slot >= MAX_MOD_SLOTS
            || !com.marrow.hostcore.ServerPolicyCodec.isValidEnchantDenyArgs(enchHash, sources)
            || denyByte > 1 || in[17] != 0 || in[18] != 0 || in[19] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        MinecraftServer srv = ad != null && !ad.isServerStoppingOrStopped() ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setSourceDenyServer(slot, enchHash, sources, denyByte == 1) ? 1 : 0);
        return 1;
    }

    /** Sets or clears {@code sources} bits in {@code slot}'s deny rule for {@code enchHash} (OR across slots). */
    static boolean setSourceDenyServer(int slot, long enchHash, int sources, boolean deny) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS
            || !com.marrow.hostcore.ServerPolicyCodec.isValidEnchantDenyArgs(enchHash, sources)) {
            return false;
        }
        SlotEnchKey sk = new SlotEnchKey(slot, enchHash);
        synchronized (LOCK) {
            Integer prevObj = SERVER_SOURCE_DENY_BY_SLOT.get(sk);
            int prev = prevObj != null ? prevObj.intValue() : 0;
            int next = deny ? (prev | sources) : (prev & ~sources);
            if (next == prev) {
                return true;
            }
            if (next == 0) {
                SERVER_SOURCE_DENY_BY_SLOT.remove(sk);
            } else {
                if (prevObj == null
                    && SERVER_SOURCE_DENY_BY_SLOT.size() >= com.marrow.hostcore.ServerPolicyCodec.ENCHANT_DENY_MAX_RULES) {
                    return false;
                }
                SERVER_SOURCE_DENY_BY_SLOT.put(sk, Integer.valueOf(next));
            }
            publishSourceDenyLocked();
            return true;
        }
    }

    private static void publishSourceDenyLocked() {
        if (SERVER_SOURCE_DENY_BY_SLOT.isEmpty()) {
            sourceDenySnap = null;
            hasAnyTableDenyRules = false;
            return;
        }
        Long2IntOpenHashMap merged = new Long2IntOpenHashMap(SERVER_SOURCE_DENY_BY_SLOT.size());
        boolean anyTable = false;
        for (Map.Entry<SlotEnchKey, Integer> e : SERVER_SOURCE_DENY_BY_SLOT.entrySet()) {
            long eh = e.getKey().enchHash();
            int mask = merged.get(eh) | e.getValue().intValue();
            merged.put(eh, mask);
            if ((mask & com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE) != 0) {
                anyTable = true;
            }
        }
        sourceDenySnap = merged;
        hasAnyTableDenyRules = anyTable;
    }

    /** Returns {@code true} when any active mod slot denies {@code enchHash} for any bit in {@code sourceMask}. */
    static boolean isEnchantmentDenied(long enchHash, int sourceMask) {
        if (enchHash == 0L || sourceMask == 0) return false;
        Long2IntOpenHashMap snap = sourceDenySnap;
        return snap != null && (snap.get(enchHash) & sourceMask) != 0;
    }

    private static int hcEnchantmentPair(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap, boolean isDeny) {
        if (in == null || inLen != HostCallCodec.ENCHANT_ALLOW_PAIR_HC_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        int slot = HostCallCodec.getLe32(in, 0);
        long enchA = HostCallCodec.getLe64(in, 4);
        long enchB = HostCallCodec.getLe64(in, 12);
        int allowByte = in[20] & 0xFF;
        if (slot < 0 || slot >= MAX_MOD_SLOTS
            || !HostCallCodec.isValidEnchantAllowPairArgs(enchA, enchB)
            || allowByte > 1 || in[21] != 0 || in[22] != 0 || in[23] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        boolean ok = isDeny
            ? setDenyPairRuleServer(slot, enchA, enchB, allowByte == 1)
            : setPairRuleServer(slot, enchA, enchB, allowByte == 1);
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    // -------------------------------------------------------------------------
    // Server-side per-slot mutation
    // -------------------------------------------------------------------------

    /**
     * Sets or clears {@code slot}'s item or item-tag allow rule. Returns {@code false} when
     * arguments are invalid or {@link HostCallCodec#ENCHANT_ALLOW_MAX_ITEM_RULES} is full.
     */
    static boolean setItemRuleServer(int slot, long enchHash, long targetHash, int flags) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS
            || !HostCallCodec.isValidEnchantAllowItemsArgs(enchHash, targetHash, flags)) {
            return false;
        }
        boolean isTag = (flags & HostCallCodec.ENCHANT_ALLOW_TARGET_TAG) != 0;
        int mode = flags & HostCallCodec.ENCHANT_ALLOW_MODE_MASK;
        SlotItemKey sk = new SlotItemKey(slot, enchHash, targetHash, isTag);
        synchronized (LOCK) {
            Integer prevObj = SERVER_ITEM_BY_SLOT.get(sk);
            int prev = prevObj != null ? prevObj.intValue() : 0;
            if (prev == mode) {
                return true;
            }
            if (mode == 0) {
                SERVER_ITEM_BY_SLOT.remove(sk);
            } else {
                if (prevObj == null && SERVER_ITEM_BY_SLOT.size() >= HostCallCodec.ENCHANT_ALLOW_MAX_ITEM_RULES) {
                    return false;
                }
                SERVER_ITEM_BY_SLOT.put(sk, Integer.valueOf(mode));
            }
            ItemRuleKey mk = new ItemRuleKey(enchHash, targetHash, isTag);
            ModeCounts mc = SERVER_ITEM_MERGED.get(mk);
            int oldMerged = mc != null ? mc.mode() : 0;
            if (mc == null) {
                mc = new ModeCounts();
                SERVER_ITEM_MERGED.put(mk, mc);
            }
            if ((prev & HostCallCodec.ENCHANT_ALLOW_SUPPORTED) != 0) mc.supported--;
            if ((prev & HostCallCodec.ENCHANT_ALLOW_PRIMARY) != 0) mc.primary--;
            if ((mode & HostCallCodec.ENCHANT_ALLOW_SUPPORTED) != 0) mc.supported++;
            if ((mode & HostCallCodec.ENCHANT_ALLOW_PRIMARY) != 0) mc.primary++;
            int newMerged = mc.mode();
            if (newMerged == 0) {
                SERVER_ITEM_MERGED.remove(mk);
            }
            if (oldMerged != newMerged) {
                serverSnap = withItemRule(serverSnap, enchHash, targetHash, isTag, newMerged);
                refreshActiveFlagsLocked();
                markItemDirtyLocked(mk);
            }
            return true;
        }
    }

    /**
     * Sets or clears {@code slot}'s symmetric enchantment-pair compatibility rule. Returns
     * {@code false} when arguments are invalid or {@link HostCallCodec#ENCHANT_ALLOW_MAX_PAIR_RULES}
     * is full.
     */
    static boolean setPairRuleServer(int slot, long enchA, long enchB, boolean allow) {
        return setPairRuleServerImpl(slot, enchA, enchB, allow, false);
    }

    /**
     * Sets or clears {@code slot}'s symmetric enchantment-pair deny rule. Deny rules from any
     * active slot win over both vanilla compatibility and {@link #setPairRuleServer} allow rules.
     * Returns {@code false} when arguments are invalid or
     * {@link HostCallCodec#ENCHANT_ALLOW_MAX_PAIR_RULES} is full.
     */
    static boolean setDenyPairRuleServer(int slot, long enchA, long enchB, boolean deny) {
        return setPairRuleServerImpl(slot, enchA, enchB, deny, true);
    }

    private static boolean setPairRuleServerImpl(int slot, long enchA, long enchB, boolean enable, boolean isDeny) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS || !HostCallCodec.isValidEnchantAllowPairArgs(enchA, enchB)) {
            return false;
        }
        PairKey pk = PairKey.of(enchA, enchB);
        SlotPairKey sk = new SlotPairKey(slot, pk.lo(), pk.hi());
        synchronized (LOCK) {
            HashSet<SlotPairKey> bySlot = isDeny ? SERVER_DENY_PAIR_BY_SLOT : SERVER_PAIR_BY_SLOT;
            HashMap<PairKey, Integer> merged = isDeny ? SERVER_DENY_PAIR_MERGED : SERVER_PAIR_MERGED;
            if (enable) {
                if (bySlot.contains(sk)) {
                    return true;
                }
                if (bySlot.size() >= HostCallCodec.ENCHANT_ALLOW_MAX_PAIR_RULES) {
                    return false;
                }
                bySlot.add(sk);
                Integer cur = merged.get(pk);
                if (cur == null) {
                    merged.put(pk, Integer.valueOf(1));
                    serverSnap = withPairRule(serverSnap, pk.lo(), pk.hi(), true, isDeny);
                    refreshActiveFlagsLocked();
                    markPairDirtyLocked(pk, isDeny);
                } else {
                    merged.put(pk, Integer.valueOf(cur.intValue() + 1));
                }
            } else {
                if (!bySlot.remove(sk)) {
                    return true;
                }
                Integer cur = merged.get(pk);
                if (cur != null) {
                    int next = cur.intValue() - 1;
                    if (next <= 0) {
                        merged.remove(pk);
                        serverSnap = withPairRule(serverSnap, pk.lo(), pk.hi(), false, isDeny);
                        refreshActiveFlagsLocked();
                        markPairDirtyLocked(pk, isDeny);
                    } else {
                        merged.put(pk, Integer.valueOf(next));
                    }
                }
            }
            return true;
        }
    }

    /**
     * Thread-safely removes all server-side enchantment allow rules owned by {@code slot},
     * leaving other mod slots' rules intact and queuing merged S2C deltas for any effective change.
     */
    public static boolean clearSlot(int slot) {
        if (slot < 0 || slot >= MAX_MOD_SLOTS) return false;
        synchronized (LOCK) {
            boolean itemsChanged = false;
            boolean pairsChanged = false;
            boolean anyRemoved = false;
            if (!SERVER_ITEM_BY_SLOT.isEmpty()) {
                Iterator<Map.Entry<SlotItemKey, Integer>> it = SERVER_ITEM_BY_SLOT.entrySet().iterator();
                while (it.hasNext()) {
                    Map.Entry<SlotItemKey, Integer> e = it.next();
                    SlotItemKey sk = e.getKey();
                    if (sk.slot() != slot) continue;
                    int prev = e.getValue().intValue();
                    it.remove();
                    anyRemoved = true;
                    ItemRuleKey mk = new ItemRuleKey(sk.enchHash(), sk.targetHash(), sk.isTag());
                    ModeCounts mc = SERVER_ITEM_MERGED.get(mk);
                    if (mc == null) continue;
                    int oldMerged = mc.mode();
                    if ((prev & HostCallCodec.ENCHANT_ALLOW_SUPPORTED) != 0) mc.supported--;
                    if ((prev & HostCallCodec.ENCHANT_ALLOW_PRIMARY) != 0) mc.primary--;
                    int newMerged = mc.mode();
                    if (newMerged == 0) {
                        SERVER_ITEM_MERGED.remove(mk);
                    }
                    if (oldMerged != newMerged) {
                        itemsChanged = true;
                        markItemDirtyLocked(mk);
                    }
                }
            }
            if (!SERVER_PAIR_BY_SLOT.isEmpty()) {
                Iterator<SlotPairKey> it = SERVER_PAIR_BY_SLOT.iterator();
                while (it.hasNext()) {
                    SlotPairKey sk = it.next();
                    if (sk.slot() != slot) continue;
                    it.remove();
                    anyRemoved = true;
                    PairKey pk = new PairKey(sk.lo(), sk.hi());
                    Integer cur = SERVER_PAIR_MERGED.get(pk);
                    if (cur == null) continue;
                    int next = cur.intValue() - 1;
                    if (next <= 0) {
                        SERVER_PAIR_MERGED.remove(pk);
                        pairsChanged = true;
                        markPairDirtyLocked(pk, false);
                    } else {
                        SERVER_PAIR_MERGED.put(pk, Integer.valueOf(next));
                    }
                }
            }
            boolean denyPairsChanged = false;
            if (!SERVER_DENY_PAIR_BY_SLOT.isEmpty()) {
                Iterator<SlotPairKey> it = SERVER_DENY_PAIR_BY_SLOT.iterator();
                while (it.hasNext()) {
                    SlotPairKey sk = it.next();
                    if (sk.slot() != slot) continue;
                    it.remove();
                    anyRemoved = true;
                    PairKey pk = new PairKey(sk.lo(), sk.hi());
                    Integer cur = SERVER_DENY_PAIR_MERGED.get(pk);
                    if (cur == null) continue;
                    int next = cur.intValue() - 1;
                    if (next <= 0) {
                        SERVER_DENY_PAIR_MERGED.remove(pk);
                        denyPairsChanged = true;
                        markPairDirtyLocked(pk, true);
                    } else {
                        SERVER_DENY_PAIR_MERGED.put(pk, Integer.valueOf(next));
                    }
                }
            }
            if (!SERVER_SOURCE_DENY_BY_SLOT.isEmpty()
                && SERVER_SOURCE_DENY_BY_SLOT.keySet().removeIf(k -> k.slot() == slot)) {
                anyRemoved = true;
                publishSourceDenyLocked();
            }
            if (itemsChanged || pairsChanged || denyPairsChanged) {
                Long2ObjectOpenHashMap<EnchTargets> byEnch = itemsChanged
                    ? buildItemsIndexFromCounts(SERVER_ITEM_MERGED)
                    : serverSnap.byEnch;
                Long2ObjectOpenHashMap<long[]> pairsByLo = pairsChanged
                    ? buildPairsIndex(SERVER_PAIR_MERGED.keySet())
                    : serverSnap.pairsByLo;
                Long2ObjectOpenHashMap<long[]> denyPairsByLo = denyPairsChanged
                    ? buildPairsIndex(SERVER_DENY_PAIR_MERGED.keySet())
                    : serverSnap.denyPairsByLo;
                serverSnap = new Snapshot(
                    byEnch, pairsByLo, denyPairsByLo,
                    byEnch != null && !byEnch.isEmpty(),
                    pairsByLo != null && !pairsByLo.isEmpty(),
                    denyPairsByLo != null && !denyPairsByLo.isEmpty());
                refreshActiveFlagsLocked();
            }
            return anyRemoved;
        }
    }

    private static void markItemDirtyLocked(ItemRuleKey key) {
        if (!dirtyItemsFull) {
            if (DIRTY_ITEMS.size() >= HostCallCodec.ENCHANT_ALLOW_MAX_ITEM_RULES && !DIRTY_ITEMS.contains(key)) {
                DIRTY_ITEMS.clear();
                dirtyItemsFull = true;
            } else {
                DIRTY_ITEMS.add(key);
            }
        }
        syncDirty = true;
    }

    private static void markPairDirtyLocked(PairKey key, boolean isDeny) {
        if (isDeny) {
            if (!dirtyDenyPairsFull) {
                if (DIRTY_DENY_PAIRS.size() >= HostCallCodec.ENCHANT_ALLOW_MAX_PAIR_RULES && !DIRTY_DENY_PAIRS.contains(key)) {
                    DIRTY_DENY_PAIRS.clear();
                    dirtyDenyPairsFull = true;
                } else {
                    DIRTY_DENY_PAIRS.add(key);
                }
            }
        } else if (!dirtyPairsFull) {
            if (DIRTY_PAIRS.size() >= HostCallCodec.ENCHANT_ALLOW_MAX_PAIR_RULES && !DIRTY_PAIRS.contains(key)) {
                DIRTY_PAIRS.clear();
                dirtyPairsFull = true;
            } else {
                DIRTY_PAIRS.add(key);
            }
        }
        syncDirty = true;
    }

    // -------------------------------------------------------------------------
    // Lock-free evaluation
    // -------------------------------------------------------------------------

    private static boolean useRemoteTable() {
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad != null) {
            return ad.server() == null;
        }
        int ov = testSideOverride;
        if (ov == 1) return false;
        if (ov == 2) return true;
        return !serverSnap.hasAny() && remoteSnap.hasAny();
    }

    /**
     * Evaluates whether an active runtime rule grants {@code modeBit}
     * ({@link HostCallCodec#ENCHANT_ALLOW_SUPPORTED} or {@link HostCallCodec#ENCHANT_ALLOW_PRIMARY})
     * for {@code (ench, stack)}. Callers enforce {@code item_set_enchant_filter} deny precedence.
     */
    static boolean isItemAllowed(Enchantment ench, ItemStack stack, int modeBit) {
        if (!hasAnyItemRules || ench == null || stack == null || stack.isEmpty()) {
            return false;
        }
        Snapshot snap = useRemoteTable() ? remoteSnap : serverSnap;
        if (!snap.hasItems) return false;
        long enchHash = Mc264BlockEntityNbt.resolveEnchantmentHash(ench);
        if (enchHash == 0L) return false;
        EnchTargets targets = snap.byEnch.get(enchHash);
        if (targets == null) return false;
        if (targets.items != null) {
            long itemHash = resolveItemHash(stack);
            if (itemHash != 0L && (targets.items.get(itemHash) & modeBit) != 0) {
                return true;
            }
        }
        long[] tagHashes = targets.tagHashes;
        if (tagHashes != null) {
            int[] tagModes = targets.tagModes;
            Holder<Item> holder = stack.typeHolder();
            if (holder != null) {
                for (int i = 0; i < tagHashes.length; i++) {
                    if ((tagModes[i] & modeBit) != 0
                        && Mc264CollisionPolicy.matchesItemHolderTag(holder, tagHashes[i])) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** Evaluates whether an active runtime rule allows combining {@code enchA} and {@code enchB} (deny wins). */
    static boolean isPairAllowed(long enchA, long enchB) {
        return filterPairCompatible(false, enchA, enchB);
    }

    /** Evaluates whether an active runtime rule denies combining {@code enchA} and {@code enchB}. */
    static boolean isPairDenied(long enchA, long enchB) {
        if (!hasAnyDenyPairRules || enchA == 0L || enchB == 0L || enchA == enchB) {
            return false;
        }
        Snapshot snap = useRemoteTable() ? remoteSnap : serverSnap;
        return snap.hasDenyPairs && containsPair(snap.denyPairsByLo, enchA, enchB);
    }

    /** Applies active deny (highest precedence) and allow pair rules to vanilla {@code orig}. */
    static boolean filterPairCompatible(boolean orig, long enchA, long enchB) {
        if (!hasAnyPairRules || enchA == 0L || enchB == 0L || enchA == enchB) {
            return orig;
        }
        Snapshot snap = useRemoteTable() ? remoteSnap : serverSnap;
        if (snap.hasDenyPairs && containsPair(snap.denyPairsByLo, enchA, enchB)) {
            return false;
        }
        return orig || (snap.hasPairs && containsPair(snap.pairsByLo, enchA, enchB));
    }

    private static boolean isPairAllowedIn(Snapshot snap, long enchA, long enchB) {
        if (enchA == 0L || enchB == 0L || enchA == enchB) return false;
        if (snap.hasDenyPairs && containsPair(snap.denyPairsByLo, enchA, enchB)) return false;
        return snap.hasPairs && containsPair(snap.pairsByLo, enchA, enchB);
    }

    private static boolean containsPair(Long2ObjectOpenHashMap<long[]> byLo, long enchA, long enchB) {
        if (byLo == null) return false;
        long lo;
        long hi;
        if (Long.compareUnsigned(enchA, enchB) < 0) {
            lo = enchA;
            hi = enchB;
        } else {
            lo = enchB;
            hi = enchA;
        }
        long[] his = byLo.get(lo);
        return his != null && Arrays.binarySearch(his, hi) >= 0;
    }

    static long resolveItemHash(ItemStack stack) {
        if (stack == null || stack.isEmpty()) return 0L;
        Item item = stack.getItem();
        if (item == null || item == Items.AIR) return 0L;
        if (item instanceof MarrowItem mi) return mi.itemHash();
        if (item instanceof MarrowBlockItem mbi) return mbi.itemHash();
        if (item instanceof MarrowRangedItems.HashedMarrowItem hm) return hm.marrowItemHash();
        Long cached = ITEM_HASH_CACHE.get(item);
        if (cached != null) return cached.longValue();
        Identifier key = BuiltInRegistries.ITEM.getKey(item);
        if (key == null || key.equals(BuiltInRegistries.ITEM.getDefaultKey())) {
            return 0L;
        }
        long h = Xxh64.hash(key.toString());
        if (h != 0L && ITEM_HASH_CACHE.size() < MAX_ITEM_HASH_CACHE) {
            ITEM_HASH_CACHE.putIfAbsent(item, Long.valueOf(h));
        }
        return h;
    }

    // -------------------------------------------------------------------------
    // S2C synchronization over marrow:block_sync (MBS1)
    // -------------------------------------------------------------------------

    /** Flushes coalesced enchantment-rule deltas to connected remote players once per server tick. */
    static void onServerTickAfter(Mc264Adapter ad, MinecraftServer srv) {
        if (!syncDirty) return;
        if (ad == null || srv == null || !srv.isSameThread()) return;
        if (!Mc264CollisionPolicy.hasRemotePlayers(ad, srv)) {
            synchronized (LOCK) {
                DIRTY_ITEMS.clear();
                DIRTY_PAIRS.clear();
                DIRTY_DENY_PAIRS.clear();
                dirtyItemsFull = false;
                dirtyPairsFull = false;
                dirtyDenyPairsFull = false;
                syncDirty = false;
            }
            return;
        }
        List<byte[]> frames = drainPendingSyncFrames();
        for (int i = 0; i < frames.size(); i++) {
            Mc264CollisionPolicy.broadcastToRemote(ad, srv, frames.get(i));
        }
    }

    /** Sends all active merged enchantment rules to a newly joined remote {@code player}. */
    static void syncAllToPlayer(ServerPlayer player) {
        if (player == null || player.connection == null) return;
        if (!serverSnap.hasAny()) return;
        List<byte[]> frames = encodeFullSnapshotFrames();
        for (int i = 0; i < frames.size(); i++) {
            Mc264CollisionPolicy.sendOne(player, frames.get(i));
        }
    }

    /** Encodes all active server merged rules into chunked {@code MBS1} frames (empty when none active). */
    static List<byte[]> encodeFullSnapshotFrames() {
        synchronized (LOCK) {
            if (SERVER_ITEM_MERGED.isEmpty() && SERVER_PAIR_MERGED.isEmpty() && SERVER_DENY_PAIR_MERGED.isEmpty()) {
                return List.of();
            }
            ArrayList<byte[]> out = new ArrayList<>();
            if (!SERVER_ITEM_MERGED.isEmpty()) {
                appendItemSnapshotFramesLocked(out, true);
            }
            if (!SERVER_PAIR_MERGED.isEmpty()) {
                appendPairSnapshotFramesLocked(out, true, false);
            }
            if (!SERVER_DENY_PAIR_MERGED.isEmpty()) {
                appendPairSnapshotFramesLocked(out, true, true);
            }
            return out;
        }
    }

    /** Drains and encodes coalesced dirty server changes into bounded {@code MBS1} frames. */
    static List<byte[]> drainPendingSyncFrames() {
        synchronized (LOCK) {
            if (!syncDirty) return List.of();
            ArrayList<byte[]> out = new ArrayList<>();
            if (dirtyItemsFull) {
                appendItemSnapshotFramesLocked(out, true);
            } else if (!DIRTY_ITEMS.isEmpty()) {
                ItemRuleKey[] keys = DIRTY_ITEMS.toArray(new ItemRuleKey[0]);
                int[] flags = new int[keys.length];
                for (int i = 0; i < keys.length; i++) {
                    ModeCounts mc = SERVER_ITEM_MERGED.get(keys[i]);
                    int mode = mc != null ? mc.mode() : 0;
                    flags[i] = mode | (keys[i].isTag() ? HostCallCodec.ENCHANT_ALLOW_TARGET_TAG : 0);
                }
                appendItemChunks(out, keys, flags, false);
            }
            if (dirtyPairsFull) {
                appendPairSnapshotFramesLocked(out, true, false);
            } else if (!DIRTY_PAIRS.isEmpty()) {
                PairKey[] keys = DIRTY_PAIRS.toArray(new PairKey[0]);
                boolean[] allows = new boolean[keys.length];
                for (int i = 0; i < keys.length; i++) {
                    allows[i] = SERVER_PAIR_MERGED.containsKey(keys[i]);
                }
                appendPairChunks(out, HostCallCodec.MBS1_ENCHANT_PAIRS_SET, keys, allows, false);
            }
            if (dirtyDenyPairsFull) {
                appendPairSnapshotFramesLocked(out, true, true);
            } else if (!DIRTY_DENY_PAIRS.isEmpty()) {
                PairKey[] keys = DIRTY_DENY_PAIRS.toArray(new PairKey[0]);
                boolean[] denies = new boolean[keys.length];
                for (int i = 0; i < keys.length; i++) {
                    denies[i] = SERVER_DENY_PAIR_MERGED.containsKey(keys[i]);
                }
                appendPairChunks(out, HostCallCodec.MBS1_ENCHANT_DENY_PAIRS_SET, keys, denies, false);
            }
            DIRTY_ITEMS.clear();
            DIRTY_PAIRS.clear();
            DIRTY_DENY_PAIRS.clear();
            dirtyItemsFull = false;
            dirtyPairsFull = false;
            dirtyDenyPairsFull = false;
            syncDirty = false;
            return out;
        }
    }

    private static void appendItemSnapshotFramesLocked(ArrayList<byte[]> out, boolean resetFirst) {
        int n = SERVER_ITEM_MERGED.size();
        if (n == 0) {
            if (resetFirst) {
                out.add(encodeItemsFrame(new ItemRuleKey[0], new int[0], 0, 0, true));
            }
            return;
        }
        ItemRuleKey[] keys = new ItemRuleKey[n];
        int[] flags = new int[n];
        int i = 0;
        for (Map.Entry<ItemRuleKey, ModeCounts> e : SERVER_ITEM_MERGED.entrySet()) {
            ItemRuleKey k = e.getKey();
            keys[i] = k;
            flags[i] = e.getValue().mode() | (k.isTag() ? HostCallCodec.ENCHANT_ALLOW_TARGET_TAG : 0);
            i++;
        }
        appendItemChunks(out, keys, flags, resetFirst);
    }

    private static void appendPairSnapshotFramesLocked(ArrayList<byte[]> out, boolean resetFirst, boolean isDeny) {
        HashMap<PairKey, Integer> merged = isDeny ? SERVER_DENY_PAIR_MERGED : SERVER_PAIR_MERGED;
        int kind = isDeny ? HostCallCodec.MBS1_ENCHANT_DENY_PAIRS_SET : HostCallCodec.MBS1_ENCHANT_PAIRS_SET;
        int n = merged.size();
        if (n == 0) {
            if (resetFirst) {
                out.add(encodePairsFrameKind(kind, new PairKey[0], new boolean[0], 0, 0, true));
            }
            return;
        }
        PairKey[] keys = merged.keySet().toArray(new PairKey[0]);
        boolean[] vals = new boolean[keys.length];
        Arrays.fill(vals, true);
        appendPairChunks(out, kind, keys, vals, resetFirst);
    }

    private static void appendItemChunks(ArrayList<byte[]> out, ItemRuleKey[] keys, int[] flags, boolean resetFirst) {
        int chunk = HostCallCodec.MBS1_ENCHANT_SYNC_CHUNK;
        for (int off = 0; off < keys.length; off += chunk) {
            int len = Math.min(chunk, keys.length - off);
            out.add(encodeItemsFrame(keys, flags, off, len, resetFirst && off == 0));
        }
    }

    private static void appendPairChunks(ArrayList<byte[]> out, int kind, PairKey[] keys, boolean[] vals, boolean resetFirst) {
        int chunk = HostCallCodec.MBS1_ENCHANT_SYNC_CHUNK;
        for (int off = 0; off < keys.length; off += chunk) {
            int len = Math.min(chunk, keys.length - off);
            out.add(encodePairsFrameKind(kind, keys, vals, off, len, resetFirst && off == 0));
        }
    }

    static byte[] encodeItemsFrame(ItemRuleKey[] keys, int[] flags, int off, int len, boolean resetFirst) {
        byte[] b = new byte[MBS1_ENCHANT_HDR_BYTES + len * MBS1_ENCHANT_REC_BYTES];
        writeHeader(b, HostCallCodec.MBS1_ENCHANT_ITEMS_SET, len,
            resetFirst ? HostCallCodec.MBS1_ENCHANT_FRAME_RESET_FIRST : 0);
        for (int i = 0; i < len; i++) {
            int at = MBS1_ENCHANT_HDR_BYTES + i * MBS1_ENCHANT_REC_BYTES;
            ItemRuleKey k = keys[off + i];
            HostCallCodec.putLe64(b, at, k.enchHash());
            HostCallCodec.putLe64(b, at + 8, k.targetHash());
            HostCallCodec.putLe32(b, at + 16, flags[off + i]);
        }
        return b;
    }

    static byte[] encodePairsFrame(PairKey[] keys, boolean[] allows, int off, int len, boolean resetFirst) {
        return encodePairsFrameKind(HostCallCodec.MBS1_ENCHANT_PAIRS_SET, keys, allows, off, len, resetFirst);
    }

    static byte[] encodeDenyPairsFrame(PairKey[] keys, boolean[] denies, int off, int len, boolean resetFirst) {
        return encodePairsFrameKind(HostCallCodec.MBS1_ENCHANT_DENY_PAIRS_SET, keys, denies, off, len, resetFirst);
    }

    private static byte[] encodePairsFrameKind(int kind, PairKey[] keys, boolean[] allows, int off, int len, boolean resetFirst) {
        byte[] b = new byte[MBS1_ENCHANT_HDR_BYTES + len * MBS1_ENCHANT_REC_BYTES];
        writeHeader(b, kind, len,
            resetFirst ? HostCallCodec.MBS1_ENCHANT_FRAME_RESET_FIRST : 0);
        for (int i = 0; i < len; i++) {
            int at = MBS1_ENCHANT_HDR_BYTES + i * MBS1_ENCHANT_REC_BYTES;
            PairKey k = keys[off + i];
            HostCallCodec.putLe64(b, at, k.lo());
            HostCallCodec.putLe64(b, at + 8, k.hi());
            b[at + 16] = (byte) (allows[off + i] ? 1 : 0);
        }
        return b;
    }

    private static void writeHeader(byte[] b, int kind, int count, int frameFlags) {
        HostCallCodec.putLe32(b, 0, HostCallCodec.MBS1_MAGIC);
        HostCallCodec.putLe16(b, 4, HostCallCodec.MBS1_VERSION);
        HostCallCodec.putLe16(b, 6, kind);
        HostCallCodec.putLe16(b, 8, count);
        HostCallCodec.putLe16(b, 10, frameFlags);
    }

    /** Atomically validates and applies an inbound {@link HostCallCodec#MBS1_ENCHANT_ITEMS_SET} frame. */
    static boolean applyRemoteItemsFrame(Mc264Adapter ad, byte[] data) {
        if (ad != null && ad.server() != null) return false;
        if (data == null || data.length < MBS1_ENCHANT_HDR_BYTES) return false;
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != HostCallCodec.MBS1_ENCHANT_ITEMS_SET) {
            return false;
        }
        int count = HostCallCodec.getLe16(data, 8);
        int frameFlags = HostCallCodec.getLe16(data, 10);
        if ((frameFlags & ~HostCallCodec.MBS1_ENCHANT_FRAME_FLAGS_MASK) != 0) return false;
        boolean resetFirst = (frameFlags & HostCallCodec.MBS1_ENCHANT_FRAME_RESET_FIRST) != 0;
        if (count > HostCallCodec.MBS1_ENCHANT_SYNC_CHUNK
            || (count == 0 && !resetFirst)
            || data.length != MBS1_ENCHANT_HDR_BYTES + count * MBS1_ENCHANT_REC_BYTES) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            int at = MBS1_ENCHANT_HDR_BYTES + i * MBS1_ENCHANT_REC_BYTES;
            long ench = HostCallCodec.getLe64(data, at);
            long target = HostCallCodec.getLe64(data, at + 8);
            int flags = HostCallCodec.getLe32(data, at + 16);
            if (!HostCallCodec.isValidEnchantAllowItemsArgs(ench, target, flags)) {
                return false;
            }
        }
        synchronized (LOCK) {
            boolean needsStage = !resetFirst
                && REMOTE_ITEM_MERGED.size() + count > HostCallCodec.ENCHANT_ALLOW_MAX_ITEM_RULES;
            HashMap<ItemRuleKey, Integer> dst;
            if (resetFirst) {
                REMOTE_ITEM_MERGED.clear();
                dst = REMOTE_ITEM_MERGED;
            } else if (needsStage) {
                dst = new HashMap<>(REMOTE_ITEM_MERGED);
            } else {
                dst = REMOTE_ITEM_MERGED;
            }
            for (int i = 0; i < count; i++) {
                int at = MBS1_ENCHANT_HDR_BYTES + i * MBS1_ENCHANT_REC_BYTES;
                long ench = HostCallCodec.getLe64(data, at);
                long target = HostCallCodec.getLe64(data, at + 8);
                int flags = HostCallCodec.getLe32(data, at + 16);
                boolean isTag = (flags & HostCallCodec.ENCHANT_ALLOW_TARGET_TAG) != 0;
                int mode = flags & HostCallCodec.ENCHANT_ALLOW_MODE_MASK;
                ItemRuleKey key = new ItemRuleKey(ench, target, isTag);
                if (mode == 0) {
                    dst.remove(key);
                } else {
                    dst.put(key, Integer.valueOf(mode));
                }
            }
            if (needsStage) {
                if (dst.size() > HostCallCodec.ENCHANT_ALLOW_MAX_ITEM_RULES) {
                    return false;
                }
                REMOTE_ITEM_MERGED.clear();
                REMOTE_ITEM_MERGED.putAll(dst);
            }
            Long2ObjectOpenHashMap<EnchTargets> byEnch = buildItemsIndexFromModes(REMOTE_ITEM_MERGED);
            remoteSnap = new Snapshot(
                byEnch, remoteSnap.pairsByLo, remoteSnap.denyPairsByLo,
                byEnch != null && !byEnch.isEmpty(),
                remoteSnap.hasPairs, remoteSnap.hasDenyPairs);
            refreshActiveFlagsLocked();
            return true;
        }
    }

    /** Atomically validates and applies an inbound {@link HostCallCodec#MBS1_ENCHANT_PAIRS_SET} frame. */
    static boolean applyRemotePairsFrame(Mc264Adapter ad, byte[] data) {
        return applyRemotePairsFrameImpl(ad, data, false);
    }

    /** Atomically validates and applies an inbound {@link HostCallCodec#MBS1_ENCHANT_DENY_PAIRS_SET} frame. */
    static boolean applyRemoteDenyPairsFrame(Mc264Adapter ad, byte[] data) {
        return applyRemotePairsFrameImpl(ad, data, true);
    }

    private static boolean applyRemotePairsFrameImpl(Mc264Adapter ad, byte[] data, boolean isDeny) {
        if (ad != null && ad.server() != null) return false;
        if (data == null || data.length < MBS1_ENCHANT_HDR_BYTES) return false;
        int expectedKind = isDeny ? HostCallCodec.MBS1_ENCHANT_DENY_PAIRS_SET : HostCallCodec.MBS1_ENCHANT_PAIRS_SET;
        if (HostCallCodec.getLe32(data, 0) != HostCallCodec.MBS1_MAGIC
            || HostCallCodec.getLe16(data, 4) != HostCallCodec.MBS1_VERSION
            || HostCallCodec.getLe16(data, 6) != expectedKind) {
            return false;
        }
        int count = HostCallCodec.getLe16(data, 8);
        int frameFlags = HostCallCodec.getLe16(data, 10);
        if ((frameFlags & ~HostCallCodec.MBS1_ENCHANT_FRAME_FLAGS_MASK) != 0) return false;
        boolean resetFirst = (frameFlags & HostCallCodec.MBS1_ENCHANT_FRAME_RESET_FIRST) != 0;
        if (count > HostCallCodec.MBS1_ENCHANT_SYNC_CHUNK
            || (count == 0 && !resetFirst)
            || data.length != MBS1_ENCHANT_HDR_BYTES + count * MBS1_ENCHANT_REC_BYTES) {
            return false;
        }
        for (int i = 0; i < count; i++) {
            int at = MBS1_ENCHANT_HDR_BYTES + i * MBS1_ENCHANT_REC_BYTES;
            long a = HostCallCodec.getLe64(data, at);
            long b = HostCallCodec.getLe64(data, at + 8);
            int allow = data[at + 16] & 0xFF;
            if (!HostCallCodec.isValidEnchantAllowPairArgs(a, b)
                || allow > 1 || data[at + 17] != 0 || data[at + 18] != 0 || data[at + 19] != 0) {
                return false;
            }
        }
        synchronized (LOCK) {
            HashSet<PairKey> target = isDeny ? REMOTE_DENY_PAIR_MERGED : REMOTE_PAIR_MERGED;
            boolean needsStage = !resetFirst
                && target.size() + count > HostCallCodec.ENCHANT_ALLOW_MAX_PAIR_RULES;
            HashSet<PairKey> dst;
            if (resetFirst) {
                target.clear();
                dst = target;
            } else if (needsStage) {
                dst = new HashSet<>(target);
            } else {
                dst = target;
            }
            for (int i = 0; i < count; i++) {
                int at = MBS1_ENCHANT_HDR_BYTES + i * MBS1_ENCHANT_REC_BYTES;
                long a = HostCallCodec.getLe64(data, at);
                long b = HostCallCodec.getLe64(data, at + 8);
                PairKey pk = PairKey.of(a, b);
                if (data[at + 16] == 1) {
                    dst.add(pk);
                } else {
                    dst.remove(pk);
                }
            }
            if (needsStage) {
                if (dst.size() > HostCallCodec.ENCHANT_ALLOW_MAX_PAIR_RULES) {
                    return false;
                }
                target.clear();
                target.addAll(dst);
            }
            Long2ObjectOpenHashMap<long[]> rebuilt = buildPairsIndex(target);
            boolean nonEmpty = rebuilt != null && !rebuilt.isEmpty();
            remoteSnap = isDeny
                ? new Snapshot(remoteSnap.byEnch, remoteSnap.pairsByLo, rebuilt, remoteSnap.hasItems, remoteSnap.hasPairs, nonEmpty)
                : new Snapshot(remoteSnap.byEnch, rebuilt, remoteSnap.denyPairsByLo, remoteSnap.hasItems, nonEmpty, remoteSnap.hasDenyPairs);
            refreshActiveFlagsLocked();
            return true;
        }
    }

    // -------------------------------------------------------------------------
    // Snapshot builders (immutable after return)
    // -------------------------------------------------------------------------

    private static Snapshot withItemRule(Snapshot cur, long enchHash, long targetHash, boolean isTag, int newMode) {
        EnchTargets prev = cur.byEnch != null ? cur.byEnch.get(enchHash) : null;
        Long2IntOpenHashMap items = prev != null ? prev.items : null;
        long[] tagHashes = prev != null ? prev.tagHashes : null;
        int[] tagModes = prev != null ? prev.tagModes : null;
        if (!isTag) {
            if (newMode == 0) {
                if (items != null) {
                    Long2IntOpenHashMap cp = items.clone();
                    cp.remove(targetHash);
                    items = cp.isEmpty() ? null : cp;
                }
            } else {
                Long2IntOpenHashMap cp = items != null ? items.clone() : new Long2IntOpenHashMap();
                cp.put(targetHash, newMode);
                items = cp;
            }
        } else {
            int idx = -1;
            if (tagHashes != null) {
                for (int i = 0; i < tagHashes.length; i++) {
                    if (tagHashes[i] == targetHash) {
                        idx = i;
                        break;
                    }
                }
            }
            if (newMode == 0) {
                if (idx >= 0) {
                    if (tagHashes.length == 1) {
                        tagHashes = null;
                        tagModes = null;
                    } else {
                        long[] nh = new long[tagHashes.length - 1];
                        int[] nm = new int[tagModes.length - 1];
                        System.arraycopy(tagHashes, 0, nh, 0, idx);
                        System.arraycopy(tagModes, 0, nm, 0, idx);
                        int tail = tagHashes.length - idx - 1;
                        if (tail > 0) {
                            System.arraycopy(tagHashes, idx + 1, nh, idx, tail);
                            System.arraycopy(tagModes, idx + 1, nm, idx, tail);
                        }
                        tagHashes = nh;
                        tagModes = nm;
                    }
                }
            } else if (idx >= 0) {
                int[] nm = tagModes.clone();
                nm[idx] = newMode;
                tagModes = nm;
            } else {
                int oldLen = tagHashes != null ? tagHashes.length : 0;
                long[] nh = tagHashes != null ? Arrays.copyOf(tagHashes, oldLen + 1) : new long[1];
                int[] nm = tagModes != null ? Arrays.copyOf(tagModes, oldLen + 1) : new int[1];
                nh[oldLen] = targetHash;
                nm[oldLen] = newMode;
                tagHashes = nh;
                tagModes = nm;
            }
        }
        Long2ObjectOpenHashMap<EnchTargets> nextByEnch;
        if (items == null && tagHashes == null) {
            if (cur.byEnch == null) {
                nextByEnch = null;
            } else {
                nextByEnch = cur.byEnch.clone();
                nextByEnch.remove(enchHash);
                if (nextByEnch.isEmpty()) nextByEnch = null;
            }
        } else {
            nextByEnch = cur.byEnch != null ? cur.byEnch.clone() : new Long2ObjectOpenHashMap<>();
            nextByEnch.put(enchHash, new EnchTargets(items, tagHashes, tagModes));
        }
        return new Snapshot(nextByEnch, cur.pairsByLo, cur.denyPairsByLo, nextByEnch != null && !nextByEnch.isEmpty(), cur.hasPairs, cur.hasDenyPairs);
    }

    private static Snapshot withPairRule(Snapshot cur, long lo, long hi, boolean add, boolean isDeny) {
        Long2ObjectOpenHashMap<long[]> base = isDeny ? cur.denyPairsByLo : cur.pairsByLo;
        long[] prev = base != null ? base.get(lo) : null;
        long[] next;
        if (add) {
            if (prev == null) {
                next = new long[] { hi };
            } else {
                int pos = Arrays.binarySearch(prev, hi);
                if (pos >= 0) return cur;
                int ins = -pos - 1;
                next = new long[prev.length + 1];
                System.arraycopy(prev, 0, next, 0, ins);
                next[ins] = hi;
                System.arraycopy(prev, ins, next, ins + 1, prev.length - ins);
            }
        } else {
            if (prev == null) return cur;
            int pos = Arrays.binarySearch(prev, hi);
            if (pos < 0) return cur;
            if (prev.length == 1) {
                next = null;
            } else {
                next = new long[prev.length - 1];
                System.arraycopy(prev, 0, next, 0, pos);
                System.arraycopy(prev, pos + 1, next, pos, prev.length - pos - 1);
            }
        }
        Long2ObjectOpenHashMap<long[]> nextMap;
        if (next == null) {
            nextMap = base.clone();
            nextMap.remove(lo);
            if (nextMap.isEmpty()) nextMap = null;
        } else {
            nextMap = base != null ? base.clone() : new Long2ObjectOpenHashMap<>();
            nextMap.put(lo, next);
        }
        boolean nonEmpty = nextMap != null && !nextMap.isEmpty();
        return isDeny
            ? new Snapshot(cur.byEnch, cur.pairsByLo, nextMap, cur.hasItems, cur.hasPairs, nonEmpty)
            : new Snapshot(cur.byEnch, nextMap, cur.denyPairsByLo, cur.hasItems, nonEmpty, cur.hasDenyPairs);
    }

    private static final class TargetBuilder {
        Long2IntOpenHashMap items;
        Long2IntOpenHashMap tags;

        void add(long targetHash, boolean isTag, int mode) {
            if (mode == 0) return;
            if (isTag) {
                if (tags == null) tags = new Long2IntOpenHashMap();
                tags.put(targetHash, mode);
            } else {
                if (items == null) items = new Long2IntOpenHashMap();
                items.put(targetHash, mode);
            }
        }

        EnchTargets build() {
            long[] th = null;
            int[] tm = null;
            if (tags != null && !tags.isEmpty()) {
                int n = tags.size();
                th = new long[n];
                tm = new int[n];
                int i = 0;
                for (var e : tags.long2IntEntrySet()) {
                    th[i] = e.getLongKey();
                    tm[i] = e.getIntValue();
                    i++;
                }
            }
            Long2IntOpenHashMap im = (items != null && !items.isEmpty()) ? items : null;
            return (im == null && th == null) ? null : new EnchTargets(im, th, tm);
        }
    }

    private static Long2ObjectOpenHashMap<EnchTargets> buildItemsIndexFromCounts(Map<ItemRuleKey, ModeCounts> src) {
        if (src.isEmpty()) return null;
        Long2ObjectOpenHashMap<TargetBuilder> builders = new Long2ObjectOpenHashMap<>();
        for (Map.Entry<ItemRuleKey, ModeCounts> e : src.entrySet()) {
            ItemRuleKey k = e.getKey();
            int mode = e.getValue().mode();
            if (mode == 0) continue;
            TargetBuilder tb = builders.get(k.enchHash());
            if (tb == null) {
                tb = new TargetBuilder();
                builders.put(k.enchHash(), tb);
            }
            tb.add(k.targetHash(), k.isTag(), mode);
        }
        return finishBuilders(builders);
    }

    private static Long2ObjectOpenHashMap<EnchTargets> buildItemsIndexFromModes(Map<ItemRuleKey, Integer> src) {
        if (src.isEmpty()) return null;
        Long2ObjectOpenHashMap<TargetBuilder> builders = new Long2ObjectOpenHashMap<>();
        for (Map.Entry<ItemRuleKey, Integer> e : src.entrySet()) {
            ItemRuleKey k = e.getKey();
            int mode = e.getValue().intValue();
            if (mode == 0) continue;
            TargetBuilder tb = builders.get(k.enchHash());
            if (tb == null) {
                tb = new TargetBuilder();
                builders.put(k.enchHash(), tb);
            }
            tb.add(k.targetHash(), k.isTag(), mode);
        }
        return finishBuilders(builders);
    }

    private static Long2ObjectOpenHashMap<EnchTargets> finishBuilders(Long2ObjectOpenHashMap<TargetBuilder> builders) {
        if (builders.isEmpty()) return null;
        Long2ObjectOpenHashMap<EnchTargets> out = new Long2ObjectOpenHashMap<>(builders.size());
        for (var e : builders.long2ObjectEntrySet()) {
            EnchTargets built = e.getValue().build();
            if (built != null) {
                out.put(e.getLongKey(), built);
            }
        }
        return out.isEmpty() ? null : out;
    }

    private static Long2ObjectOpenHashMap<long[]> buildPairsIndex(Iterable<PairKey> src) {
        Long2ObjectOpenHashMap<ArrayList<Long>> grouped = new Long2ObjectOpenHashMap<>();
        for (PairKey pk : src) {
            ArrayList<Long> list = grouped.get(pk.lo());
            if (list == null) {
                list = new ArrayList<>();
                grouped.put(pk.lo(), list);
            }
            list.add(Long.valueOf(pk.hi()));
        }
        if (grouped.isEmpty()) return null;
        Long2ObjectOpenHashMap<long[]> out = new Long2ObjectOpenHashMap<>(grouped.size());
        for (var e : grouped.long2ObjectEntrySet()) {
            ArrayList<Long> list = e.getValue();
            long[] arr = new long[list.size()];
            for (int i = 0; i < arr.length; i++) {
                arr[i] = list.get(i).longValue();
            }
            Arrays.sort(arr);
            out.put(e.getLongKey(), arr);
        }
        return out;
    }

    // -------------------------------------------------------------------------
    // Package-private test helpers (no Minecraft <clinit>)
    // -------------------------------------------------------------------------

    static void setTestSideOverride(int mode) {
        testSideOverride = mode;
    }

    static int serverItemRuleCount() {
        synchronized (LOCK) { return SERVER_ITEM_BY_SLOT.size(); }
    }

    static int serverMergedItemRuleCount() {
        synchronized (LOCK) { return SERVER_ITEM_MERGED.size(); }
    }

    static int serverPairRuleCount() {
        synchronized (LOCK) { return SERVER_PAIR_BY_SLOT.size(); }
    }

    static int serverMergedPairRuleCount() {
        synchronized (LOCK) { return SERVER_PAIR_MERGED.size(); }
    }

    static int remoteItemRuleCount() {
        synchronized (LOCK) { return REMOTE_ITEM_MERGED.size(); }
    }

    static int remotePairRuleCount() {
        synchronized (LOCK) { return REMOTE_PAIR_MERGED.size(); }
    }

    static boolean isSyncDirtyForTest() {
        return syncDirty;
    }

    static int mergedItemModeForTest(long enchHash, long targetHash, boolean isTag, boolean remote) {
        Snapshot snap = remote ? remoteSnap : serverSnap;
        if (!snap.hasItems) return 0;
        EnchTargets t = snap.byEnch.get(enchHash);
        if (t == null) return 0;
        if (!isTag) {
            return t.items != null ? t.items.get(targetHash) : 0;
        }
        if (t.tagHashes == null) return 0;
        for (int i = 0; i < t.tagHashes.length; i++) {
            if (t.tagHashes[i] == targetHash) return t.tagModes[i];
        }
        return 0;
    }

    static boolean isPairAllowedForTest(long enchA, long enchB, boolean remote) {
        return isPairAllowedIn(remote ? remoteSnap : serverSnap, enchA, enchB);
    }
}
