package com.marrow.mc264;

import com.marrow.hostcore.CombatEntityCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.google.gson.JsonElement;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.HudBridgeCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import com.mojang.serialization.DynamicOps;
import com.mojang.serialization.JsonOps;
import com.marrow.hostcore.WearablesCodec;
import com.marrow.hostcore.WorldEventGate;
import java.lang.ref.WeakReference;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;

import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.NonNullList;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.Containers;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.PathfinderMob;
import net.minecraft.world.entity.ai.Brain;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.GoalSelector;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.item.enchantment.EnchantmentHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.entity.boss.wither.WitherBoss;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.minecart.MinecartCommandBlock;
import net.minecraft.world.entity.vehicle.minecart.MinecartSpawner;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.AbstractFurnaceBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityTicker;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;

/**
 * Dedicated-server-safe handlers and zero-tax hook callbacks for entity SNBT snapshots,
 * {@link BlockEntityTicker} acceleration, per-slot entity control flags ({@code NO_AI},
 * {@code NO_GRAVITY}, {@code SILENT}, {@code HIDE_BOSS_BAR}, {@code INVISIBLE}), general {@link Mob#setTarget}
 * control/veto, air supply, per-player per-position break-speed multipliers,
 * {@code MITX_FLAG_DYNAMIC_FUEL}, and {@code MITX_FLAG_ITEM_ENTITY_FLUID_EVENT}.
 *
 * <p>All hot-path hooks gate on a single volatile count/boolean check. Retained per-slot state
 * is cleared via {@link Mc264Attributes#clearSlot}, {@link Mc264Attributes#reset},
 * {@link Mc264Attributes#onServerEntityTrackingEnd}, and {@link Mc264EntityTraits#resetRemoteClient}.
 */
public final class Mc264EntityControl {
    private static final int FURNACE_SLOT_FUEL = 1;
    private static final int ITEM_FLUID_TICK_PERIOD = 5;
    private static final int MAX_TRACKED_FLAG_ENTITIES = 16_384;
    private static final int MAX_TRACKED_BREAK_PLAYERS = 4_096;

    // --- Dynamic fuel & ItemEntity fluid-event item registries (populated on item registration) ---
    private static final Set<Item> DYNAMIC_FUEL_ITEMS = ConcurrentHashMap.newKeySet();
    private static volatile boolean hasAnyDynamicFuel;
    private static final Set<Item> FLUID_EVENT_ITEMS = ConcurrentHashMap.newKeySet();
    private static volatile boolean hasAnyFluidEventItem;

    // --- WitherBoss.bossEvent map populated by WitherBoss.<init> tail hook (zero reflection).
    // Uses identity-keyed weak map (Guava MapMaker) because MC 26.4.1 Entity.hashCode() calls
    // getId(), which throws before ID assignment during <init>. ---
    private static final Map<WitherBoss, ServerBossEvent> WITHER_BOSS_EVENTS =
        new com.google.common.collect.MapMaker().weakKeys().makeMap();

    // --- BlockEntityTicker acceleration re-entrancy guard & per-server-tick budget ---
    private static final ThreadLocal<Boolean> IN_EXTRA_TICK = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static int extraTickBudgetTick = Integer.MIN_VALUE;
    private static int extraTickBudgetUsed;

    // --- Per-entity, per-mod-slot ENT_CTRL_* flags with baseline restoration ---
    private static final class EntityFlagState {
        final HashMap<Integer, Integer> byMod = new HashMap<>();
        int baselineKnown;
        int baselineBits;
        int merged;

        void rebuild() {
            int m = 0;
            for (Integer v : byMod.values()) {
                m |= v.intValue();
            }
            this.merged = m;
        }
    }

    private static final ConcurrentHashMap<Integer, EntityFlagState> ENTITY_FLAGS = new ConcurrentHashMap<>();
    private static volatile int activeFlagEntityCount;

    // --- Per-mob setTarget ignore entries (STUPEFY) ---
    record IgnoreRule(int modSlot, int ignoredEntityId, long expireTick) {}

    private static final ConcurrentHashMap<Integer, List<IgnoreRule>> TARGET_IGNORES = new ConcurrentHashMap<>();
    private static volatile int activeIgnoreCount;
    private static final ThreadLocal<Boolean> IN_EXPLICIT_SET_TARGET = ThreadLocal.withInitial(() -> Boolean.FALSE);

    // --- Per-player, per-position break-speed multiplier overrides (server + remote client) ---
    record BreakPosEntry(int dim, int x, int y, int z, float mult) {}

    private static final class PlayerBreakPosState {
        final HashMap<Integer, BreakPosEntry> byMod = new HashMap<>();
        volatile BreakPosEntry[] snapshot = new BreakPosEntry[0];

        void rebuild() {
            this.snapshot = byMod.values().toArray(new BreakPosEntry[0]);
        }
    }

    private static final ConcurrentHashMap<Integer, PlayerBreakPosState> BREAK_POS_SERVER = new ConcurrentHashMap<>();
    private static volatile int activeBreakPosCount;
    // Remote client stores (playerId -> (modSlot -> BreakPosEntry)) replicated over MTR1_FLAG_BREAK_POS.
    private static final ConcurrentHashMap<Integer, PlayerBreakPosState> BREAK_POS_REMOTE = new ConcurrentHashMap<>();
    private static volatile int activeRemoteBreakPosCount;

    private Mc264EntityControl() {}

    // -----------------------------------------------------------------------
    // Registration & lifecycle cleanup
    // -----------------------------------------------------------------------

    /** Registers an item flagged with {@code MITX_FLAG_DYNAMIC_FUEL}. */
    static void registerDynamicFuelItem(Item item) {
        if (item == null) return;
        DYNAMIC_FUEL_ITEMS.add(item);
        hasAnyDynamicFuel = true;
    }

    /** Returns {@code true} when {@code stack}'s item carries {@code MITX_FLAG_DYNAMIC_FUEL}. */
    static boolean isDynamicFuel(ItemStack stack) {
        return hasAnyDynamicFuel && stack != null && !stack.isEmpty() && DYNAMIC_FUEL_ITEMS.contains(stack.getItem());
    }

    /** Registers an item flagged with {@code MITX_FLAG_ITEM_ENTITY_FLUID_EVENT}. */
    static void registerFluidEventItem(Item item) {
        if (item == null) return;
        FLUID_EVENT_ITEMS.add(item);
        hasAnyFluidEventItem = true;
    }

    /** Clears all server-side retained entity-control state (shutdown / server stop). */
    static void resetServer() {
        WITHER_BOSS_EVENTS.clear();
        ENTITY_FLAGS.clear();
        activeFlagEntityCount = 0;
        TARGET_IGNORES.clear();
        activeIgnoreCount = 0;
        BREAK_POS_SERVER.clear();
        activeBreakPosCount = 0;
        clearAllMeleeGoals(null);
        extraTickBudgetTick = Integer.MIN_VALUE;
        extraTickBudgetUsed = 0;
    }

    /** Clears remote-client replicated per-position break-speed overrides (disconnect / world swap). */
    static void resetRemoteClient() {
        BREAK_POS_REMOTE.clear();
        activeRemoteBreakPosCount = 0;
    }

    /** Evicts retained overrides for a removed server entity. */
    static void removeEntity(int entityId) {
        Integer key = Integer.valueOf(entityId);
        if (activeFlagEntityCount != 0 && ENTITY_FLAGS.remove(key) != null) {
            activeFlagEntityCount = ENTITY_FLAGS.size();
        }
        if (activeIgnoreCount != 0 && TARGET_IGNORES.remove(key) != null) {
            activeIgnoreCount = TARGET_IGNORES.size();
        }
        if (activeBreakPosCount != 0 && BREAK_POS_SERVER.remove(key) != null) {
            activeBreakPosCount = BREAK_POS_SERVER.size();
        }
        removeMeleeGoalsForEntity(entityId);
    }

    /**
     * Clears and restores all entity control flags, {@code setTarget} ignore rules, and
     * per-position break-speed multipliers owned by {@code modSlot}.
     */
    static void clearSlot(MinecraftServer srv, Mc264Adapter adapter, int modSlot) {
        clearMeleeGoalsForSlot(srv, modSlot);
        Integer mKey = Integer.valueOf(modSlot);
        if (activeFlagEntityCount != 0) {
            for (Map.Entry<Integer, EntityFlagState> entry : ENTITY_FLAGS.entrySet()) {
                int eid = entry.getKey().intValue();
                EntityFlagState st = entry.getValue();
                int released;
                int restoreBits;
                synchronized (st) {
                    if (st.byMod.remove(mKey) == null) continue;
                    int prev = st.merged;
                    st.rebuild();
                    released = prev & ~st.merged;
                    restoreBits = st.baselineBits & released;
                    st.baselineKnown &= ~released;
                    st.baselineBits &= ~released;
                    if (st.byMod.isEmpty()) {
                        ENTITY_FLAGS.remove(entry.getKey(), st);
                    }
                }
                if (released != 0 && srv != null && adapter != null) {
                    Entity e = adapter.resolveTargetEntity(srv, Mc264Adapter.liveEntityId(eid), eid);
                    if (e != null && !e.isRemoved()) {
                        applyFlagBits(e, released, restoreBits);
                    }
                }
            }
            activeFlagEntityCount = ENTITY_FLAGS.size();
        }
        if (activeIgnoreCount != 0) {
            for (Map.Entry<Integer, List<IgnoreRule>> entry : TARGET_IGNORES.entrySet()) {
                List<IgnoreRule> list = entry.getValue();
                synchronized (list) {
                    list.removeIf(r -> r.modSlot() == modSlot);
                    if (list.isEmpty()) {
                        TARGET_IGNORES.remove(entry.getKey(), list);
                    }
                }
            }
            activeIgnoreCount = TARGET_IGNORES.size();
        }
        if (activeBreakPosCount != 0) {
            for (Map.Entry<Integer, PlayerBreakPosState> entry : BREAK_POS_SERVER.entrySet()) {
                int pid = entry.getKey().intValue();
                PlayerBreakPosState st = entry.getValue();
                boolean removed;
                synchronized (st) {
                    removed = st.byMod.remove(mKey) != null;
                    if (removed) {
                        st.rebuild();
                        if (st.byMod.isEmpty()) {
                            BREAK_POS_SERVER.remove(entry.getKey(), st);
                        }
                    }
                }
                if (removed && srv != null && adapter != null) {
                    Entity e = adapter.resolveTargetEntity(srv, Mc264Adapter.liveEntityId(pid), pid);
                    if (e instanceof ServerPlayer sp) {
                        sendBreakPosToRemote(srv, adapter, sp, modSlot, 0, 0, 0, 0, 1.0f);
                    }
                }
            }
            activeBreakPosCount = BREAK_POS_SERVER.size();
        }
    }

    // -----------------------------------------------------------------------
    // Sync-call dispatch (CombatEntityCodec 511..516)
    // -----------------------------------------------------------------------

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
            case CombatEntityCodec.SYNC_OP_ENTITY_SAVE_NBT -> syncEntitySaveNbt(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_TICK_BLOCK_ENTITY -> syncTickBlockEntity(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SET_FLAGS -> syncEntitySetFlags(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SET_TARGET -> syncEntitySetTarget(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SET_AIR_SUPPLY -> syncEntitySetAirSupply(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SET_CUSTOM_NAME -> syncEntitySetCustomName(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_MERGE_NBT -> syncEntityMergeNbt(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_ENTITY_SET_MELEE -> syncEntitySetMelee(srv, adapter, in, inLen, out, outCap);
            case CombatEntityCodec.SYNC_OP_PLAYER_SET_BREAK_SPEED_MULT -> syncPlayerSetBreakSpeedMult(srv, adapter, in, inLen, out, outCap);
            default -> -3;
        };
    }

    private static final double ENTITY_MERGE_MAX_HORIZ_POS = 29_999_984.0;
    private static final double ENTITY_MERGE_MIN_Y_POS = -20_000_000.0;
    private static final double ENTITY_MERGE_MAX_Y_POS = 20_000_000.0;
    private static final double ENTITY_MERGE_MAX_MOTION = 10.0;
    private static final double ENTITY_MERGE_MAX_YAW = 3_600_000.0;
    private static final double ENTITY_MERGE_MAX_PITCH = 90.0;
    private static final int ENTITY_MERGE_MAX_MERGED_NODES = PlayerOpsCodec.ENTITY_SPAWN_SNBT_MAX_NODES * 2;
    private static final int ENTITY_MERGE_MAX_MERGED_BYTES = 2_097_152;
    private static final Set<String> FORBIDDEN_MERGE_NBT_KEYS = Set.of(
        "Command",
        "SpawnData",
        "SpawnPotentials",
        "TileEntityData"
    );

    // --- 534: WorldWrite.entity_merge_nbt (12 + len B: entity:u64, snbt_len:u32, utf8 -> 1 B bool) ---
    static int syncEntityMergeNbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null
            || inLen < CombatEntityCodec.ENTITY_MERGE_NBT_HDR_BYTES
            || inLen > CombatEntityCodec.ENTITY_MERGE_NBT_MAX_REQ_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int snbtLen = PlayerOpsCodec.le32(in, 8);
        if (snbtLen < 0
            || snbtLen > CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES
            || CombatEntityCodec.ENTITY_MERGE_NBT_HDR_BYTES + snbtLen != inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (entityBits == 0L
            || snbtLen == 0
            || srv == null
            || adapter == null
            || adapter.isServerStoppingOrStopped()
            || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved() || !(e.level() instanceof ServerLevel sl)) {
            return replyBool(out, false);
        }
        if (!sl.hasChunk(e.getBlockX() >> 4, e.getBlockZ() >> 4)) {
            return replyBool(out, false);
        }
        boolean ok = applyEntityMergeNbt(
            e, sl, sl.registryAccess(), in, CombatEntityCodec.ENTITY_MERGE_NBT_HDR_BYTES, snbtLen
        );
        if (ok && !Mc264ExplosionAnimalOps.isActiveBreedBaby(e)) {
            adapter.refreshServerEntityExtras(e, srv.getTickCount());
            HostCoreRuntime rt = adapter.runtime();
            if (rt != null && rt.isEntityMirrorActive()) {
                adapter.streamSingleEntity(e);
            }
        }
        return replyBool(out, ok);
    }

    /**
     * Applies {@code /data merge entity} semantics to a live non-player, non-operator entity.
     * Package-private for direct unit testing against bootstrapped Minecraft {@code 26.4.1} entities.
     */
    static boolean applyEntityMergeNbt(
        Entity e,
        ServerLevel sl,
        HolderLookup.Provider registries,
        byte[] buf,
        int off,
        int len
    ) {
        if (e == null
            || e.isRemoved()
            || registries == null
            || buf == null
            || off < 0
            || len <= 0
            || len > CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES
            || off > buf.length - len) {
            return false;
        }
        if (e instanceof Player
            || e instanceof MinecartCommandBlock
            || e instanceof MinecartSpawner) {
            return false;
        }
        EntityType<?> type = e.getType();
        if (type == null || !type.canSerialize() || type.onlyOpCanSetNbt()) {
            return false;
        }
        Identifier typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(type);
        if (typeKey == null || Mc264WorldOps.isForbiddenEntityId(typeKey.toString())) {
            return false;
        }
        String raw = Mc264WorldOps.decodeStrictUtf8(buf, off, len);
        if (raw == null || raw.indexOf('\0') >= 0 || raw.trim().isEmpty()) {
            return false;
        }
        CompoundTag patch = Mc264WorldOps.parseBoundedEntitySnbt(buf, off, len);
        if (patch == null || !validateEntityMergePatch(patch, sl)) {
            return false;
        }
        patch.remove("UUID");
        patch.remove("id");

        UUID origUuid = e.getUUID();
        if (origUuid == null) {
            return false;
        }
        CompoundTag before;
        try {
            TagValueOutput tagOut = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, registries);
            e.saveWithoutId(tagOut);
            before = tagOut.buildResult();
        } catch (RuntimeException ex) {
            return false;
        }
        if (before == null) {
            return false;
        }
        CompoundTag merged = before.copy().merge(patch);
        merged.remove("id");
        Tag origUuidTag = before.get("UUID");
        if (origUuidTag != null) {
            merged.put("UUID", origUuidTag.copy());
        } else {
            merged.remove("UUID");
        }
        if (merged.equals(before)) {
            return true;
        }
        if (!Mc264WorldOps.checkTagBudget(
            merged,
            PlayerOpsCodec.SNBT_MAX_DEPTH,
            ENTITY_MERGE_MAX_MERGED_NODES,
            ENTITY_MERGE_MAX_MERGED_BYTES
        )) {
            return false;
        }
        try {
            e.load(TagValueInput.create(ProblemReporter.DISCARDING, registries, merged));
        } catch (RuntimeException ex) {
            return false;
        } finally {
            e.setUUID(origUuid);
        }
        if (e.isRemoved() || !origUuid.equals(e.getUUID())) {
            return false;
        }
        if (!Double.isFinite(e.getX()) || !Double.isFinite(e.getY()) || !Double.isFinite(e.getZ())
            || !Float.isFinite(e.getYRot()) || !Float.isFinite(e.getXRot())) {
            return false;
        }
        try {
            e.postDataManipulated();
        } catch (RuntimeException ex) {
            return false;
        }
        return !e.isRemoved() && origUuid.equals(e.getUUID());
    }

    /**
     * Validates an entity-merge SNBT patch against operator-only escalation keys, forbidden nested
     * component/passenger payloads, and non-finite or out-of-bounds {@code Pos}, {@code Motion},
     * and {@code Rotation}.
     */
    static boolean validateEntityMergePatch(CompoundTag patch, ServerLevel sl) {
        if (patch == null) {
            return false;
        }
        if (patch.contains("Pos")) {
            double[] pos = readFiniteNumericList(patch.get("Pos"), 3);
            if (pos == null
                || Math.abs(pos[0]) > ENTITY_MERGE_MAX_HORIZ_POS
                || Math.abs(pos[2]) > ENTITY_MERGE_MAX_HORIZ_POS
                || pos[1] < ENTITY_MERGE_MIN_Y_POS
                || pos[1] >= ENTITY_MERGE_MAX_Y_POS) {
                return false;
            }
            if (sl != null) {
                BlockPos bp = BlockPos.containing(pos[0], pos[1], pos[2]);
                if (!sl.isInValidBounds(bp)) {
                    return false;
                }
            }
        }
        if (patch.contains("Motion")) {
            double[] mot = readFiniteNumericList(patch.get("Motion"), 3);
            if (mot == null
                || Math.abs(mot[0]) > ENTITY_MERGE_MAX_MOTION
                || Math.abs(mot[1]) > ENTITY_MERGE_MAX_MOTION
                || Math.abs(mot[2]) > ENTITY_MERGE_MAX_MOTION) {
                return false;
            }
        }
        if (patch.contains("Rotation")) {
            double[] rot = readFiniteNumericList(patch.get("Rotation"), 2);
            if (rot == null
                || !Float.isFinite((float) rot[0])
                || !Float.isFinite((float) rot[1])
                || Math.abs(rot[0]) > ENTITY_MERGE_MAX_YAW
                || Math.abs(rot[1]) > ENTITY_MERGE_MAX_PITCH) {
                return false;
            }
        }
        int passengerTotal = 1;
        ArrayDeque<Tag> stack = new ArrayDeque<>();
        stack.push(patch);
        while (!stack.isEmpty()) {
            Tag cur = stack.pop();
            if (cur instanceof CompoundTag ct) {
                if (!Mc264WorldOps.validateComponentPatchTag(ct)) {
                    return false;
                }
                for (String k : ct.keySet()) {
                    if (FORBIDDEN_MERGE_NBT_KEYS.contains(k)) {
                        return false;
                    }
                    Tag child = ct.get(k);
                    if ("Passengers".equals(k)) {
                        if (!(child instanceof ListTag plist)) {
                            return false;
                        }
                        for (int i = 0; i < plist.size(); i++) {
                            Tag elem = plist.get(i);
                            if (!(elem instanceof CompoundTag ptag)) {
                                return false;
                            }
                            passengerTotal++;
                            if (passengerTotal > PlayerOpsCodec.SNBT_MAX_PASSENGERS_TOTAL) {
                                return false;
                            }
                            String pid = ptag.getStringOr("id", "");
                            if (Mc264WorldOps.isForbiddenEntityId(pid)) {
                                return false;
                            }
                            Identifier pKey = Identifier.tryParse(pid);
                            if (pKey == null || !BuiltInRegistries.ENTITY_TYPE.containsKey(pKey)) {
                                return false;
                            }
                            EntityType<?> pType = BuiltInRegistries.ENTITY_TYPE.getValue(pKey);
                            if (pType == null || !pType.canSummon() || pType.onlyOpCanSetNbt()) {
                                return false;
                            }
                        }
                    }
                    if (child instanceof CompoundTag || child instanceof ListTag) {
                        stack.push(child);
                    }
                }
            } else if (cur instanceof ListTag lt) {
                for (int i = 0; i < lt.size(); i++) {
                    Tag elem = lt.get(i);
                    if (elem instanceof CompoundTag || elem instanceof ListTag) {
                        stack.push(elem);
                    }
                }
            }
        }
        return true;
    }

    private static double[] readFiniteNumericList(Tag raw, int expectedLen) {
        if (!(raw instanceof ListTag list) || list.size() != expectedLen) {
            return null;
        }
        double[] out = new double[expectedLen];
        for (int i = 0; i < expectedLen; i++) {
            Tag elem = list.get(i);
            if (!(elem instanceof NumericTag nt)) {
                return null;
            }
            double v = nt.doubleValue();
            if (!Double.isFinite(v)) {
                return null;
            }
            out[i] = v;
        }
        return out;
    }

    // --- 511: WorldRead.entity_save_nbt (16 B: entity:u64, flags:u32, want:u32 -> 8 B total:i64 + bytes) ---
    static int syncEntitySaveNbt(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 16 || in.length < 16 || outCap < 8 || out.length < 8) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int flags = PlayerOpsCodec.le32(in, 8);
        int want = PlayerOpsCodec.le32(in, 12);
        if (entityBits == 0L || (flags & ~CombatEntityCodec.ENTITY_SAVE_FLAGS_MASK) != 0 || want < 0) {
            return replyI64(out, -1L);
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyI64(out, -1L);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved() || e instanceof Player || !(e.level() instanceof ServerLevel sl)) {
            return replyI64(out, -1L);
        }
        if (!e.getType().canSerialize()) {
            return replyI64(out, -1L);
        }
        Identifier typeKey = BuiltInRegistries.ENTITY_TYPE.getKey(e.getType());
        if (typeKey == null || Mc264WorldOps.isForbiddenEntityId(typeKey.toString())) {
            return replyI64(out, -1L);
        }
        CompoundTag tag;
        try {
            TagValueOutput tagOut = TagValueOutput.createWithContext(ProblemReporter.DISCARDING, sl.registryAccess());
            if (!e.saveAsPassenger(tagOut)) {
                return replyI64(out, -1L);
            }
            tag = tagOut.buildResult();
        } catch (RuntimeException ex) {
            return replyI64(out, -1L);
        }
        if (tag == null) {
            return replyI64(out, -1L);
        }
        stripEntitySaveTag(tag, flags);
        byte[] utf8 = tag.toString().getBytes(StandardCharsets.UTF_8);
        if (utf8.length > CombatEntityCodec.ENTITY_SAVE_SNBT_MAX_BYTES) {
            return replyI64(out, -1L);
        }
        HostCallCodec.putLe64(out, 0, utf8.length);
        int cap = Math.min(want, Math.min(outCap, out.length) - 8);
        int copy = Math.min(utf8.length, Math.max(0, cap));
        if (copy > 0) {
            System.arraycopy(utf8, 0, out, 8, copy);
        }
        return 8 + copy;
    }

    /** Applies {@code ENTITY_SAVE_STRIP_*} flags to {@code tag} in place (package-private for tests). */
    static void stripEntitySaveTag(CompoundTag tag, int flags) {
        if (tag == null || flags == 0) return;
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_UUID) != 0) {
            tag.remove("UUID");
        }
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_POS) != 0) {
            tag.remove("Pos");
            tag.remove("Motion");
            tag.remove("Rotation");
            tag.remove("fall_distance");
            tag.remove("PortalCooldown");
        }
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_PASSENGERS) != 0) {
            tag.remove("Passengers");
        }
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_INVENTORY) != 0) {
            tag.remove("Inventory");
            tag.remove("Items");
            tag.remove("equipment");
            tag.remove("HandItems");
            tag.remove("ArmorItems");
        }
        if ((flags & CombatEntityCodec.ENTITY_SAVE_STRIP_EFFECTS) != 0) {
            tag.remove("active_effects");
            tag.remove("ActiveEffects");
        }
    }

    // --- 512: WorldWrite.tick_block_entity (20 B: dim,x,y,z:i32, extra:u16, pad:u16 -> 2 B executed:u16) ---
    @SuppressWarnings({"rawtypes", "unchecked"})
    static int syncTickBlockEntity(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 20 || in.length < 20 || outCap < 2 || out.length < 2) {
            return -2;
        }
        int dim = PlayerOpsCodec.le32(in, 0);
        int x = PlayerOpsCodec.le32(in, 4);
        int y = PlayerOpsCodec.le32(in, 8);
        int z = PlayerOpsCodec.le32(in, 12);
        int reqTicks = WearablesCodec.le16u(in, 16);
        int pad = WearablesCodec.le16u(in, 18);
        if (pad != 0) return -2;
        if (reqTicks <= 0 || srv == null || adapter == null || !srv.isSameThread() || IN_EXTRA_TICK.get()) {
            return replyU16(out, 0);
        }
        int curTick = srv.getTickCount();
        if (curTick != extraTickBudgetTick) {
            extraTickBudgetTick = curTick;
            extraTickBudgetUsed = 0;
        }
        int remBudget = CombatEntityCodec.TICK_BE_MAX_PER_SERVER_TICK - extraTickBudgetUsed;
        int limit = Math.min(Math.min(reqTicks, CombatEntityCodec.TICK_BE_MAX_PER_CALL), remBudget);
        if (limit <= 0) {
            return replyU16(out, 0);
        }
        ServerLevel sl = adapter.levelForDim(dim);
        if (sl == null) return replyU16(out, 0);
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInWorldBounds(pos)) return replyU16(out, 0);
        LevelChunk chunk = sl.getChunkSource().getChunkNow(x >> 4, z >> 4);
        if (chunk == null || chunk.isEmpty()) return replyU16(out, 0);
        BlockEntity be = chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK);
        if (be == null || be.isRemoved()) return replyU16(out, 0);
        BlockEntityType type = be.getType();
        Identifier typeKey = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(type);
        if (typeKey != null && Mc264WorldOps.isForbiddenBlockEntityId(typeKey.toString())) {
            return replyU16(out, 0);
        }
        // Avoid invoking AbstractFurnaceBlockEntity.consumeFuel for a MITX_FLAG_DYNAMIC_FUEL item
        // while inside native dispatch (where .CraftEval cannot re-enter), preventing canister loss.
        if (hasAnyDynamicFuel && be instanceof AbstractFurnaceBlockEntity fn
            && isDynamicFuel(fn.getItem(FURNACE_SLOT_FUEL))) {
            int litRem = fn.saveCustomOnly(sl.registryAccess()).getIntOr("lit_time_remaining", 0);
            limit = Math.min(limit, Math.max(0, litRem - 1));
            if (limit <= 0) return replyU16(out, 0);
        }
        int executed = 0;
        IN_EXTRA_TICK.set(Boolean.TRUE);
        try {
            for (int i = 0; i < limit; i++) {
                if (be.isRemoved() || chunk.getBlockEntity(pos, LevelChunk.EntityCreationType.CHECK) != be) {
                    break;
                }
                BlockState state = be.getBlockState();
                BlockEntityTicker ticker = state.getTicker(sl, type);
                if (ticker == null) {
                    break;
                }
                try {
                    ticker.tick(sl, pos, state, be);
                } catch (RuntimeException ex) {
                    break;
                }
                executed++;
            }
        } finally {
            IN_EXTRA_TICK.set(Boolean.FALSE);
        }
        extraTickBudgetUsed += executed;
        return replyU16(out, executed);
    }

    /** Returns {@code true} when {@code be} has a non-null server {@link BlockEntityTicker}. */
    @SuppressWarnings({"rawtypes", "unchecked"})
    static boolean hasServerTicker(ServerLevel sl, BlockEntity be) {
        if (sl == null || be == null || be.isRemoved()) return false;
        BlockEntityType type = be.getType();
        return be.getBlockState().getTicker(sl, type) != null;
    }


    // --- 566: WorldWrite.entity_animate (12 B: entity:u64, action:u32 -> 1 B bool) ---
    static int syncEntityAnimate(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || inLen != CombatEntityCodec.ENTITY_ANIMATE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int action = PlayerOpsCodec.le32(in, 8);
        if (entityBits == 0L || !CombatEntityCodec.isValidEntityAnimAction(action)) {
            return replyBool(out, false);
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        return replyBool(out, applyEntityAnimate(e, action));
    }

    /**
     * Plays a vanilla swing ({@code 256}/{@code 257}) or broadcasts a raw {@code EntityEvent}
     * ({@code 0..=255}) on a live non-player entity (#2280). Strictly rejects {@link Player}
     * because player entity events (such as {@code 22..23} and {@code 24..28}) modify client debug
     * and permission-level state.
     */
    static boolean applyEntityAnimate(Entity e, int action) {
        if (e == null || e.isRemoved() || e instanceof Player
            || !CombatEntityCodec.isValidEntityAnimAction(action)) {
            return false;
        }
        if (action == CombatEntityCodec.ENTITY_ANIM_SWING_MAIN_HAND
            || action == CombatEntityCodec.ENTITY_ANIM_SWING_OFF_HAND) {
            if (!(e instanceof LivingEntity living)) {
                return false;
            }
            InteractionHand hand = action == CombatEntityCodec.ENTITY_ANIM_SWING_MAIN_HAND
                ? InteractionHand.MAIN_HAND
                : InteractionHand.OFF_HAND;
            return living.swing(hand, living.getItemInHand(hand).getAttackAnimation(), true);
        }
        if (!(e.level() instanceof ServerLevel sl)) {
            return false;
        }
        sl.broadcastEntityEvent(e, (byte) action);
        return true;
    }
    // --- 513: WorldWrite.entity_set_flags (20 B: slot:u32, entity:u64, set:u32, clear:u32 -> 1 B bool) ---
    static int syncEntitySetFlags(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 20 || in.length < 20 || outCap < 1 || out.length < 1) {
            return -2;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long entityBits = PlayerOpsCodec.le64(in, 4);
        int setMask = PlayerOpsCodec.le32(in, 12);
        int clearMask = PlayerOpsCodec.le32(in, 16);
        if (entityBits == 0L
            || (setMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (clearMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (setMask & clearMask) != 0) {
            return replyBool(out, false);
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        return replyBool(out, applyEntityFlags(modSlot, e, setMask, clearMask));
    }

    /** Applies validated per-slot {@code ENT_CTRL_*} masks to a live non-player entity. */
    static boolean applyEntityFlags(int modSlot, Entity e, int setMask, int clearMask) {
        if ((setMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (clearMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (setMask & clearMask) != 0) {
            return false;
        }
        if (e == null || e.isRemoved() || e instanceof Player) {
            return false;
        }
        if (setMask == 0 && clearMask == 0) {
            return true;
        }
        int eid = e.getId();
        Integer eKey = Integer.valueOf(eid);
        Integer mKey = Integer.valueOf(modSlot);
        int currentLive = readFlagBits(e);
        int applyMask;
        int applyValues;
        if (setMask == 0 && !ENTITY_FLAGS.containsKey(eKey)) {
            // Explicit clear on an untracked entity (e.g. NoAI:1b or a reloaded Invisible:1b frame).
            applyFlagBits(e, clearMask, 0);
            return true;
        }
        if (!ENTITY_FLAGS.containsKey(eKey) && ENTITY_FLAGS.size() >= MAX_TRACKED_FLAG_ENTITIES) {
            return false;
        }
        EntityFlagState st = ENTITY_FLAGS.computeIfAbsent(eKey, k -> new EntityFlagState());
        synchronized (st) {
            int prevMerged = st.merged;
            int newlyClaimed = setMask & ~st.baselineKnown;
            if (newlyClaimed != 0) {
                st.baselineKnown |= newlyClaimed;
                st.baselineBits = (st.baselineBits & ~newlyClaimed) | (currentLive & newlyClaimed);
            }
            int prevMod = st.byMod.getOrDefault(mKey, 0);
            int nextMod = (prevMod & ~clearMask) | setMask;
            if (nextMod == 0) {
                st.byMod.remove(mKey);
            } else {
                st.byMod.put(mKey, Integer.valueOf(nextMod));
            }
            st.rebuild();
            int released = (prevMerged & ~st.merged) | (clearMask & ~st.merged);
            // Explicitly cleared bits that are no longer claimed by any mod go to false;
            // bits claimed by at least one mod stay true.
            applyMask = setMask | released;
            applyValues = st.merged & applyMask;
            int unowned = prevMerged & ~st.merged;
            st.baselineKnown &= ~unowned;
            st.baselineBits &= ~unowned;
            if (st.byMod.isEmpty()) {
                ENTITY_FLAGS.remove(eKey, st);
            }
        }
        activeFlagEntityCount = ENTITY_FLAGS.size();
        applyFlagBits(e, applyMask, applyValues);
        return true;
    }

    /** Pure per-slot merge helper for unit tests (without live MC entities). */
    static int setFlagsForTest(int modSlot, int entityId, int setMask, int clearMask, int liveBaseline) {
        if ((setMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (clearMask & ~CombatEntityCodec.ENT_CTRL_FLAGS_MASK) != 0
            || (setMask & clearMask) != 0) {
            return -1;
        }
        Integer eKey = Integer.valueOf(entityId);
        Integer mKey = Integer.valueOf(modSlot);
        EntityFlagState st = ENTITY_FLAGS.computeIfAbsent(eKey, k -> new EntityFlagState());
        int merged;
        synchronized (st) {
            int newlyClaimed = setMask & ~st.baselineKnown;
            st.baselineKnown |= newlyClaimed;
            st.baselineBits = (st.baselineBits & ~newlyClaimed) | (liveBaseline & newlyClaimed);
            int next = (st.byMod.getOrDefault(mKey, 0) & ~clearMask) | setMask;
            if (next == 0) st.byMod.remove(mKey);
            else st.byMod.put(mKey, Integer.valueOf(next));
            st.rebuild();
            merged = st.merged;
            if (st.byMod.isEmpty()) ENTITY_FLAGS.remove(eKey, st);
        }
        activeFlagEntityCount = ENTITY_FLAGS.size();
        return merged;
    }

    static int mergedFlagsForTest(int entityId) {
        EntityFlagState st = ENTITY_FLAGS.get(Integer.valueOf(entityId));
        return st != null ? st.merged : 0;
    }

    static int baselineBitsForTest(int entityId) {
        EntityFlagState st = ENTITY_FLAGS.get(Integer.valueOf(entityId));
        return st != null ? st.baselineBits : 0;
    }

    static int readFlagBits(Entity e) {
        int bits = 0;
        if (e instanceof Mob mob && mob.isNoAi()) bits |= CombatEntityCodec.ENT_CTRL_NO_AI;
        if (e.isNoGravity()) bits |= CombatEntityCodec.ENT_CTRL_NO_GRAVITY;
        if (e.isSilent()) bits |= CombatEntityCodec.ENT_CTRL_SILENT;
        if (e instanceof WitherBoss wb) {
            ServerBossEvent ev = WITHER_BOSS_EVENTS.get(wb);
            if (ev != null && !ev.isVisible()) bits |= CombatEntityCodec.ENT_CTRL_HIDE_BOSS_BAR;
        }
        if (e.isInvisible()) bits |= CombatEntityCodec.ENT_CTRL_INVISIBLE;
        if (e instanceof Mob mob && mob.isAggressive()) bits |= CombatEntityCodec.ENT_CTRL_AGGRESSIVE;
        return bits;
    }

    static void applyFlagBits(Entity e, int mask, int values) {
        if ((mask & CombatEntityCodec.ENT_CTRL_NO_AI) != 0 && e instanceof Mob mob) {
            mob.setNoAi((values & CombatEntityCodec.ENT_CTRL_NO_AI) != 0);
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_NO_GRAVITY) != 0) {
            e.setNoGravity((values & CombatEntityCodec.ENT_CTRL_NO_GRAVITY) != 0);
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_SILENT) != 0) {
            e.setSilent((values & CombatEntityCodec.ENT_CTRL_SILENT) != 0);
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_HIDE_BOSS_BAR) != 0 && e instanceof WitherBoss wb) {
            ServerBossEvent ev = WITHER_BOSS_EVENTS.get(wb);
            if (ev != null) {
                ev.setVisible((values & CombatEntityCodec.ENT_CTRL_HIDE_BOSS_BAR) == 0);
            }
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_INVISIBLE) != 0) {
            e.setInvisible((values & CombatEntityCodec.ENT_CTRL_INVISIBLE) != 0);
        }
        if ((mask & CombatEntityCodec.ENT_CTRL_AGGRESSIVE) != 0 && e instanceof Mob mob) {
            mob.setAggressive((values & CombatEntityCodec.ENT_CTRL_AGGRESSIVE) != 0);
        }
    }

    // --- 540: WorldWrite.entity_set_melee (24 B: slot:u32, mob:u64, damage:f32, speed:f32, priority:u8, pad:u8[3] -> 1 B) ---

    private static final int MAX_MOD_SLOTS = 1_024;

    /**
     * Weakly retains both the {@link PathfinderMob} and its installed {@link MarrowMeleeAttackGoal}.
     * {@code MeleeAttackGoal} strongly references {@code mob}, so keeping the goal weak as well lets
     * unloaded mobs be garbage-collected while {@code mob.getGoalSelector()} keeps live goals alive.
     */
    private static final class MeleeEntry {
        final WeakReference<PathfinderMob> mobRef;
        final WeakReference<MarrowMeleeAttackGoal> goalRef;

        MeleeEntry(PathfinderMob mob, MarrowMeleeAttackGoal goal) {
            this.mobRef = new WeakReference<>(mob);
            this.goalRef = new WeakReference<>(goal);
        }
    }

    private static final Object MELEE_LOCK = new Object();
    private static final HashMap<Integer, HashMap<Integer, MeleeEntry>> MELEE_BY_SLOT = new HashMap<>();
    private static volatile int activeMeleeCount;

    /**
     * {@link MeleeAttackGoal} subclass that delegates to vanilla {@code Mob.doHurtTarget} when the
     * mob has {@link Attributes#ATTACK_DAMAGE}, and otherwise applies a mod-supplied fallback damage
     * value without throwing on the missing attribute. Uses {@code followingTargetEvenIfNotSeen = true},
     * matching {@code Wolf}'s {@code MeleeAttackGoal} in 26.4.1.
     */
    static final class MarrowMeleeAttackGoal extends MeleeAttackGoal {
        final float fallbackDamage;

        MarrowMeleeAttackGoal(PathfinderMob mob, double speedModifier, float fallbackDamage) {
            super(mob, speedModifier, true);
            this.fallbackDamage = fallbackDamage;
        }

        @Override
        protected void checkAndPerformAttack(LivingEntity target) {
            if (this.mob.getAttribute(Attributes.ATTACK_DAMAGE) != null) {
                super.checkAndPerformAttack(target);
                return;
            }
            if (!this.canPerformAttack(target)) {
                return;
            }
            this.resetAttackCooldown();
            this.mob.swingForAttack(InteractionHand.MAIN_HAND);
            if (this.mob.level() instanceof ServerLevel sl) {
                performFallbackMeleeHit(sl, this.mob, target, this.fallbackDamage);
            }
        }
    }

    /**
     * Mirrors 26.4.1 {@code Mob.doHurtTarget} using {@code fallbackDamage} when the attacker lacks
     * {@link Attributes#ATTACK_DAMAGE}.
     */
    static boolean performFallbackMeleeHit(
        ServerLevel sl, PathfinderMob attacker, LivingEntity target, float fallbackDamage
    ) {
        ItemStack weapon = attacker.getWeaponItem();
        DamageSource source = weapon.isEmpty()
            ? attacker.damageSources().mobAttack(attacker)
            : weapon.getDamageSource(attacker);
        float amount = EnchantmentHelper.modifyDamage(sl, weapon, target, source, fallbackDamage);
        amount += weapon.getItem().getAttackDamageBonus(target, amount, source);
        Vec3 prevDelta = target.getDeltaMovement();
        boolean hurt = target.hurtServer(sl, source, amount);
        if (hurt) {
            AttributeInstance kbAttr = attacker.getAttribute(Attributes.ATTACK_KNOCKBACK);
            float baseKb = kbAttr != null ? (float) kbAttr.getValue() : 0.0f;
            float kb = EnchantmentHelper.modifyKnockback(sl, weapon, target, source, baseKb) * 0.5f;
            attacker.causeExtraKnockback(target, kb, prevDelta, source, amount, true);
            weapon.hurtEnemy(target, attacker);
            EnchantmentHelper.doPostAttackEffects(sl, target, source);
            attacker.setLastHurtMob(target);
        }
        attacker.postPiercingAttack();
        return hurt;
    }

    /**
     * Returns {@code true} when {@code mob} uses vanilla {@link GoalSelector} AI rather than a
     * {@link Brain}. In 26.4.1, goal-driven mobs (such as {@code Cow}, {@code Pig}, {@code Sheep},
     * {@code Chicken}, {@code Rabbit}, and {@code Wolf}) inherit an empty {@code Brain}
     * ({@link Brain#isBrainDead()} is {@code true}) and populate {@code getGoalSelector()}, while
     * brain-driven mobs (such as {@code Villager}, {@code Goat}, {@code Piglin}, and {@code Camel})
     * have {@code !isBrainDead()} and an empty {@code GoalSelector}.
     */
    static boolean isGoalDrivenPathfinder(PathfinderMob mob) {
        if (mob == null) return false;
        Brain<?> brain = mob.getBrain();
        if (brain != null && !brain.isBrainDead()) return false;
        GoalSelector gs = mob.getGoalSelector();
        return gs != null && !gs.getAvailableGoals().isEmpty();
    }

    static boolean isValidMeleeArgs(long entityBits, float damage, float speed) {
        if (entityBits == 0L || !Float.isFinite(damage) || !Float.isFinite(speed)) {
            return false;
        }
        if (damage > 0.0f) {
            return damage <= CombatEntityCodec.ENTITY_MELEE_MAX_DAMAGE
                && speed > 0.0f
                && speed <= CombatEntityCodec.ENTITY_MELEE_MAX_SPEED;
        }
        return true;
    }

    static int activeMeleeGoalCount() {
        return activeMeleeCount;
    }

    private static void pruneMeleeLocked() {
        int total = 0;
        Iterator<Map.Entry<Integer, HashMap<Integer, MeleeEntry>>> sit = MELEE_BY_SLOT.entrySet().iterator();
        while (sit.hasNext()) {
            HashMap<Integer, MeleeEntry> byMob = sit.next().getValue();
            Iterator<Map.Entry<Integer, MeleeEntry>> mit = byMob.entrySet().iterator();
            while (mit.hasNext()) {
                MeleeEntry me = mit.next().getValue();
                PathfinderMob m = me.mobRef.get();
                MarrowMeleeAttackGoal g = me.goalRef.get();
                if (m == null || g == null || m.isRemoved() || !m.isAlive()) {
                    mit.remove();
                }
            }
            if (byMob.isEmpty()) {
                sit.remove();
            } else {
                total += byMob.size();
            }
        }
        activeMeleeCount = total;
    }

    private static void detachMeleeEntry(MeleeEntry entry) {
        if (entry == null) return;
        PathfinderMob m = entry.mobRef.get();
        MarrowMeleeAttackGoal g = entry.goalRef.get();
        if (m != null && g != null) {
            GoalSelector gs = m.getGoalSelector();
            if (gs != null) {
                gs.removeGoal(g);
            }
        }
    }

    private static void detachMeleeEntries(MinecraftServer srv, List<MeleeEntry> detached) {
        if (detached == null || detached.isEmpty()) return;
        if (srv == null || srv.isSameThread()) {
            for (MeleeEntry me : detached) {
                detachMeleeEntry(me);
            }
        } else if (srv.isRunning() && !srv.isStopped()) {
            srv.execute(() -> {
                for (MeleeEntry me : detached) {
                    detachMeleeEntry(me);
                }
            });
        }
    }

    /** Removes all melee goals installed by {@code modSlot} (thread-safe; detaches on server thread). */
    static void clearMeleeGoalsForSlot(MinecraftServer srv, int modSlot) {
        if (activeMeleeCount == 0 || modSlot < 0) return;
        List<MeleeEntry> detached = null;
        synchronized (MELEE_LOCK) {
            HashMap<Integer, MeleeEntry> byMob = MELEE_BY_SLOT.remove(Integer.valueOf(modSlot));
            if (byMob != null && !byMob.isEmpty()) {
                detached = new ArrayList<>(byMob.values());
                int total = 0;
                for (HashMap<Integer, MeleeEntry> m : MELEE_BY_SLOT.values()) {
                    total += m.size();
                }
                activeMeleeCount = total;
            }
        }
        detachMeleeEntries(srv, detached);
    }

    /** Removes all installed melee goals across every mod slot (world load, server stop, uninstall). */
    static void clearAllMeleeGoals(MinecraftServer srv) {
        if (activeMeleeCount == 0) return;
        List<MeleeEntry> detached = null;
        synchronized (MELEE_LOCK) {
            if (!MELEE_BY_SLOT.isEmpty()) {
                detached = new ArrayList<>(activeMeleeCount);
                for (HashMap<Integer, MeleeEntry> byMob : MELEE_BY_SLOT.values()) {
                    detached.addAll(byMob.values());
                }
                MELEE_BY_SLOT.clear();
            }
            activeMeleeCount = 0;
        }
        detachMeleeEntries(srv, detached);
    }

    private static void removeMeleeGoalsForEntity(int entityId) {
        if (activeMeleeCount == 0) return;
        Integer eKey = Integer.valueOf(entityId);
        List<MeleeEntry> detached = null;
        synchronized (MELEE_LOCK) {
            int total = 0;
            Iterator<Map.Entry<Integer, HashMap<Integer, MeleeEntry>>> sit = MELEE_BY_SLOT.entrySet().iterator();
            while (sit.hasNext()) {
                HashMap<Integer, MeleeEntry> byMob = sit.next().getValue();
                MeleeEntry prev = byMob.remove(eKey);
                if (prev != null) {
                    if (detached == null) detached = new ArrayList<>(2);
                    detached.add(prev);
                }
                if (byMob.isEmpty()) {
                    sit.remove();
                } else {
                    total += byMob.size();
                }
            }
            activeMeleeCount = total;
        }
        if (detached != null) {
            for (MeleeEntry me : detached) {
                detachMeleeEntry(me);
            }
        }
    }

    /**
     * Installs, replaces, or removes ({@code damage <= 0.0f}) {@code modSlot}'s melee goal on
     * {@code entity}. Caller must be on the owning server thread (or an isolated unit test thread).
     */
    static boolean applyEntityMelee(int modSlot, Entity entity, float damage, float speed, int priority) {
        if (modSlot < 0 || modSlot >= MAX_MOD_SLOTS || priority < 0 || priority > 255) {
            return false;
        }
        if (!isValidMeleeArgs(1L, damage, speed)) {
            return false;
        }
        if (!(entity instanceof PathfinderMob mob) || mob.isRemoved() || !mob.isAlive()) {
            return false;
        }
        if (!isGoalDrivenPathfinder(mob)) {
            return false;
        }
        Integer sKey = Integer.valueOf(modSlot);
        Integer eKey = Integer.valueOf(mob.getId());
        if (damage <= 0.0f) {
            MeleeEntry prev = null;
            synchronized (MELEE_LOCK) {
                HashMap<Integer, MeleeEntry> byMob = MELEE_BY_SLOT.get(sKey);
                if (byMob != null) {
                    MeleeEntry cur = byMob.get(eKey);
                    if (cur != null && cur.mobRef.get() == mob) {
                        prev = byMob.remove(eKey);
                        if (byMob.isEmpty()) {
                            MELEE_BY_SLOT.remove(sKey);
                        }
                        activeMeleeCount = Math.max(0, activeMeleeCount - 1);
                    }
                }
            }
            if (prev == null) {
                return false;
            }
            MarrowMeleeAttackGoal g = prev.goalRef.get();
            if (g == null) {
                return false;
            }
            mob.getGoalSelector().removeGoal(g);
            return true;
        }
        MeleeEntry prev = null;
        MarrowMeleeAttackGoal next = new MarrowMeleeAttackGoal(mob, speed, damage);
        synchronized (MELEE_LOCK) {
            pruneMeleeLocked();
            HashMap<Integer, MeleeEntry> byMob = MELEE_BY_SLOT.get(sKey);
            MeleeEntry existing = byMob != null ? byMob.get(eKey) : null;
            if (existing == null) {
                int slotCount = byMob != null ? byMob.size() : 0;
                if (slotCount >= CombatEntityCodec.ENTITY_MELEE_MAX_PER_SLOT
                    || activeMeleeCount >= CombatEntityCodec.ENTITY_MELEE_MAX_TOTAL) {
                    return false;
                }
                if (byMob == null) {
                    byMob = new HashMap<>();
                    MELEE_BY_SLOT.put(sKey, byMob);
                }
                byMob.put(eKey, new MeleeEntry(mob, next));
                activeMeleeCount++;
            } else {
                prev = existing;
                byMob.put(eKey, new MeleeEntry(mob, next));
            }
        }
        if (prev != null) {
            detachMeleeEntry(prev);
        }
        mob.getGoalSelector().addGoal(priority, next);
        return true;
    }

    static int syncEntitySetMelee(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null
            || inLen != CombatEntityCodec.ENTITY_SET_MELEE_SYNC_REQ_BYTES
            || in.length < CombatEntityCodec.ENTITY_SET_MELEE_SYNC_REQ_BYTES) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (in[21] != 0 || in[22] != 0 || in[23] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        if (modSlot < 0 || modSlot >= MAX_MOD_SLOTS) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        long entityBits = PlayerOpsCodec.le64(in, 4);
        float damage = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 12));
        float speed = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 16));
        int priority = in[20] & 0xFF;
        if (!isValidMeleeArgs(entityBits, damage, speed)) {
            return replyBool(out, false);
        }
        if (srv == null || adapter == null || !srv.isSameThread()
            || adapter.isServerStoppingOrStopped() || !srv.isRunning() || srv.isStopped()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || !(e.level() instanceof ServerLevel)) {
            return replyBool(out, false);
        }
        return replyBool(out, applyEntityMelee(modSlot, e, damage, speed, priority));
    }

    // --- 514: WorldWrite.entity_set_target (32 B: slot:u32, mob:u64, target:u64, ignore:u64, ticks:u32 -> 1 B) ---
    static int syncEntitySetTarget(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 32 || in.length < 32 || outCap < 1 || out.length < 1) {
            return -2;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long mobBits = PlayerOpsCodec.le64(in, 4);
        long targetBits = PlayerOpsCodec.le64(in, 12);
        long ignoreBits = PlayerOpsCodec.le64(in, 20);
        long rawTicks = Integer.toUnsignedLong(PlayerOpsCodec.le32(in, 28));
        if (mobBits == 0L || srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity me = adapter.resolveTargetEntity(srv, mobBits, (int) mobBits);
        if (!(me instanceof Mob mob) || mob.isRemoved() || !(mob.level() instanceof ServerLevel sl)) {
            return replyBool(out, false);
        }
        LivingEntity resolvedTarget = null;
        if (targetBits != 0L) {
            Entity te = adapter.resolveTargetEntity(srv, targetBits, (int) targetBits);
            if (!(te instanceof LivingEntity le) || le.isRemoved() || le == mob || le.level() != sl) {
                return replyBool(out, false);
            }
            resolvedTarget = le;
        }
        int ignoredId = 0;
        if (ignoreBits != 0L) {
            Entity ie = adapter.resolveTargetEntity(srv, ignoreBits, (int) ignoreBits);
            ignoredId = ie != null ? ie.getId() : (int) ignoreBits;
        }
        long clampedTicks = Math.min(rawTicks, CombatEntityCodec.ENTITY_TARGET_IGNORE_MAX_TICKS);
        if (clampedTicks > 0L) {
            long expire = Integer.toUnsignedLong(srv.getTickCount()) + clampedTicks;
            if (!putIgnoreRule(modSlot, mob.getId(), ignoredId, expire)) {
                return replyBool(out, false);
            }
        } else if (ignoreBits != 0L) {
            removeIgnoreRule(modSlot, mob.getId(), ignoredId);
        }
        return replyBool(out, applyExplicitMobTarget(mob, resolvedTarget));
    }

    /** Calls {@code mob.setTarget(resolvedTarget)} and returns whether a non-null target was kept. */
    static boolean applyExplicitMobTarget(Mob mob, LivingEntity resolvedTarget) {
        IN_EXPLICIT_SET_TARGET.set(Boolean.TRUE);
        try {
            mob.setTarget(resolvedTarget);
        } finally {
            IN_EXPLICIT_SET_TARGET.set(Boolean.FALSE);
        }
        return resolvedTarget == null || mob.getTarget() == resolvedTarget;
    }

    static boolean putIgnoreRule(int modSlot, int mobId, int ignoredId, long expireTick) {
        Integer key = Integer.valueOf(mobId);
        if (!TARGET_IGNORES.containsKey(key) && TARGET_IGNORES.size() >= CombatEntityCodec.ENTITY_TARGET_IGNORE_MAX_ENTRIES) {
            return false;
        }
        List<IgnoreRule> list = TARGET_IGNORES.computeIfAbsent(key, k -> new ArrayList<>(2));
        synchronized (list) {
            list.removeIf(r -> r.modSlot() == modSlot && r.ignoredEntityId() == ignoredId);
            if (list.size() >= 32) {
                list.remove(0);
            }
            list.add(new IgnoreRule(modSlot, ignoredId, expireTick));
        }
        activeIgnoreCount = TARGET_IGNORES.size();
        return true;
    }

    static void removeIgnoreRule(int modSlot, int mobId, int ignoredId) {
        if (activeIgnoreCount == 0) return;
        Integer key = Integer.valueOf(mobId);
        List<IgnoreRule> list = TARGET_IGNORES.get(key);
        if (list == null) return;
        synchronized (list) {
            list.removeIf(r -> r.modSlot() == modSlot && r.ignoredEntityId() == ignoredId);
            if (list.isEmpty()) TARGET_IGNORES.remove(key, list);
        }
        activeIgnoreCount = TARGET_IGNORES.size();
    }

    static boolean isTargetIgnored(int mobId, int targetId, long nowTick) {
        if (activeIgnoreCount == 0) return false;
        Integer key = Integer.valueOf(mobId);
        List<IgnoreRule> list = TARGET_IGNORES.get(key);
        if (list == null) return false;
        boolean ignored = false;
        synchronized (list) {
            Iterator<IgnoreRule> it = list.iterator();
            while (it.hasNext()) {
                IgnoreRule r = it.next();
                if (nowTick >= r.expireTick()) {
                    it.remove();
                    continue;
                }
                if (r.ignoredEntityId() == 0 || r.ignoredEntityId() == targetId) {
                    ignored = true;
                }
            }
            if (list.isEmpty()) {
                TARGET_IGNORES.remove(key, list);
            }
        }
        activeIgnoreCount = TARGET_IGNORES.size();
        return ignored;
    }

    /** Pure distance check for {@code TRAIT_STAT_MOB_DETECT_RANGE_MULT} (package-private for tests). */
    static boolean isBeyondDetectRange(double distSqr, double followRange, float mult) {
        if (mult >= 1.0f || !Float.isFinite(mult)) return false;
        if (mult <= 0.0f) return true;
        double eff = Math.max(0.0, followRange) * (double) mult;
        return distSqr > eff * eff;
    }

    // --- 515: WorldWrite.entity_set_air_supply (12 B: entity:u64, air:i32 -> 1 B bool) ---
    static int syncEntitySetAirSupply(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 12 || in.length < 12 || outCap < 1 || out.length < 1) {
            return -2;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int airTicks = PlayerOpsCodec.le32(in, 8);
        if (entityBits == 0L || srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved()) {
            return replyBool(out, false);
        }
        int maxAir = Math.max(0, e.getMaxAirSupply());
        e.setAirSupply(Math.clamp(airTicks, 0, maxAir));
        return replyBool(out, true);
    }

    // --- 528: WorldWrite.entity_set_custom_name (16 + len B: entity:u64, flags:u32, name_len:u32, utf8 -> 1 B bool) ---
    static int syncEntitySetCustomName(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (out == null || outCap < 1 || out.length < 1) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (in == null
            || inLen < CombatEntityCodec.ENTITY_SET_CUSTOM_NAME_HDR_BYTES
            || inLen > CombatEntityCodec.ENTITY_SET_CUSTOM_NAME_MAX_REQ_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        long entityBits = PlayerOpsCodec.le64(in, 0);
        int flags = PlayerOpsCodec.le32(in, 8);
        int nameLen = PlayerOpsCodec.le32(in, 12);
        if ((flags & ~CombatEntityCodec.ENTITY_NAME_FLAGS_MASK) != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        boolean isJson = (flags & CombatEntityCodec.ENTITY_NAME_FLAG_JSON) != 0;
        int maxBytes = isJson
            ? CombatEntityCodec.ENTITY_NAME_JSON_MAX_BYTES
            : CombatEntityCodec.ENTITY_NAME_MAX_BYTES;
        if (nameLen < 0 || nameLen > maxBytes || CombatEntityCodec.ENTITY_SET_CUSTOM_NAME_HDR_BYTES + nameLen != inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (entityBits == 0L
            || srv == null
            || adapter == null
            || adapter.isServerStoppingOrStopped()
            || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (e == null || e.isRemoved() || e instanceof Player || !(e.level() instanceof ServerLevel sl)) {
            return replyBool(out, false);
        }
        if (!sl.hasChunk(e.getBlockX() >> 4, e.getBlockZ() >> 4)) {
            return replyBool(out, false);
        }
        HostCoreRuntime rt = adapter.runtime();
        HostDiagRing diag = rt != null ? rt.diagnostics() : null;
        DynamicOps<JsonElement> ops = isJson && nameLen > 0 && srv.registryAccess() != null
            ? srv.registryAccess().createSerializationContext(JsonOps.INSTANCE)
            : JsonOps.INSTANCE;
        boolean ok = applyEntityCustomName(
            e, in, CombatEntityCodec.ENTITY_SET_CUSTOM_NAME_HDR_BYTES, nameLen, flags, ops, diag
        );
        if (ok) {
            adapter.refreshServerEntityExtras(e, srv.getTickCount());
        }
        return replyBool(out, ok);
    }

    /**
     * Validates and applies a plain or strict-JSON custom name (or clears it when {@code nameLen == 0})
     * on a live, non-player {@link Entity} without modifying {@link Mob#isPersistenceRequired()}.
     * Leaves {@code e}'s existing custom name untouched on any rejection.
     */
    static boolean applyEntityCustomName(
        Entity e,
        byte[] buf,
        int off,
        int nameLen,
        int flags,
        DynamicOps<JsonElement> jsonOps,
        HostDiagRing diag
    ) {
        if (e == null || e.isRemoved() || e instanceof Player) {
            return false;
        }
        if ((flags & ~CombatEntityCodec.ENTITY_NAME_FLAGS_MASK) != 0) {
            return false;
        }
        boolean isJson = (flags & CombatEntityCodec.ENTITY_NAME_FLAG_JSON) != 0;
        int maxBytes = isJson
            ? CombatEntityCodec.ENTITY_NAME_JSON_MAX_BYTES
            : CombatEntityCodec.ENTITY_NAME_MAX_BYTES;
        if (nameLen < 0 || nameLen > maxBytes) {
            return false;
        }
        if (nameLen == 0) {
            e.setCustomName(null);
            return true;
        }
        if (buf == null || off < 0 || off > buf.length - nameLen) {
            return false;
        }
        for (int i = 0; i < nameLen; i++) {
            if (buf[off + i] == 0) {
                return false;
            }
        }
        String text = HudBridgeCodec.decodeStrictUtf8(buf, off, nameLen);
        if (text == null || text.indexOf('\0') >= 0) {
            return false;
        }
        final Component comp;
        if (isJson) {
            comp = Mc264PlayerOps.parseEntityNameJsonComponent(jsonOps, text, diag);
            if (comp == null) {
                return false;
            }
        } else {
            comp = Component.literal(text);
        }
        e.setCustomName(comp);
        return true;
    }

    // --- 516: WorldWrite.player_set_break_speed_mult (32 B: slot:u32, player:u64, dim,x,y,z:i32, mult:f32 -> 1 B) ---
    static int syncPlayerSetBreakSpeedMult(
        MinecraftServer srv, Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap
    ) {
        if (in == null || out == null || inLen != 32 || in.length < 32 || outCap < 1 || out.length < 1) {
            return -2;
        }
        int modSlot = PlayerOpsCodec.le32(in, 0);
        long playerBits = PlayerOpsCodec.le64(in, 4);
        int dim = PlayerOpsCodec.le32(in, 12);
        int x = PlayerOpsCodec.le32(in, 16);
        int y = PlayerOpsCodec.le32(in, 20);
        int z = PlayerOpsCodec.le32(in, 24);
        float rawMult = Float.intBitsToFloat(PlayerOpsCodec.le32(in, 28));
        if (playerBits == 0L || !Float.isFinite(rawMult) || rawMult < 0.0f) {
            return replyBool(out, false);
        }
        if (srv == null || adapter == null || !srv.isSameThread()) {
            return replyBool(out, false);
        }
        Entity e = adapter.resolveTargetEntity(srv, playerBits, (int) playerBits);
        if (!(e instanceof ServerPlayer sp) || sp.isRemoved()) {
            return replyBool(out, false);
        }
        float mult = Math.min(rawMult, CombatEntityCodec.BREAK_SPEED_MULT_MAX);
        if (!setBreakPos(BREAK_POS_SERVER, true, modSlot, sp.getId(), dim, x, y, z, mult)) {
            return replyBool(out, false);
        }
        sendBreakPosToRemote(srv, adapter, sp, modSlot, dim, x, y, z, mult);
        return replyBool(out, true);
    }

    static boolean setBreakPosForTest(int modSlot, int playerId, int dim, int x, int y, int z, float mult) {
        if (!Float.isFinite(mult) || mult < 0.0f) return false;
        return setBreakPos(BREAK_POS_SERVER, true, modSlot, playerId, dim, x, y, z,
            Math.min(mult, CombatEntityCodec.BREAK_SPEED_MULT_MAX));
    }

    private static boolean setBreakPos(
        ConcurrentHashMap<Integer, PlayerBreakPosState> map,
        boolean isServer,
        int modSlot,
        int playerId,
        int dim,
        int x,
        int y,
        int z,
        float mult
    ) {
        Integer pKey = Integer.valueOf(playerId);
        Integer mKey = Integer.valueOf(modSlot);
        boolean clear = mult == 1.0f;
        PlayerBreakPosState st = clear ? map.get(pKey) : null;
        if (!clear) {
            if (!map.containsKey(pKey) && map.size() >= MAX_TRACKED_BREAK_PLAYERS) {
                return false;
            }
            st = map.computeIfAbsent(pKey, k -> new PlayerBreakPosState());
        }
        if (st != null) {
            synchronized (st) {
                if (clear) {
                    st.byMod.remove(mKey);
                } else {
                    if (!st.byMod.containsKey(mKey) && st.byMod.size() >= 64) {
                        return false;
                    }
                    st.byMod.put(mKey, new BreakPosEntry(dim, x, y, z, mult));
                }
                st.rebuild();
                if (st.byMod.isEmpty()) {
                    map.remove(pKey, st);
                }
            }
        }
        if (isServer) {
            activeBreakPosCount = map.size();
        } else {
            activeRemoteBreakPosCount = map.size();
        }
        return true;
    }

    static float lookupBreakPosMult(int playerId, boolean isClient, int dim, int x, int y, int z) {
        PlayerBreakPosState st = activeBreakPosCount != 0 ? BREAK_POS_SERVER.get(Integer.valueOf(playerId)) : null;
        if (st == null && isClient && activeRemoteBreakPosCount != 0) {
            st = BREAK_POS_REMOTE.get(Integer.valueOf(playerId));
        }
        if (st == null) return 1.0f;
        BreakPosEntry[] snap = st.snapshot;
        float prod = 1.0f;
        for (int i = 0; i < snap.length; i++) {
            BreakPosEntry be = snap[i];
            if (be.dim() == dim && be.x() == x && be.y() == y && be.z() == z) {
                prod *= be.mult();
            }
        }
        return Float.isFinite(prod) ? Math.clamp(prod, 0.0f, CombatEntityCodec.BREAK_SPEED_MULT_MAX) : CombatEntityCodec.BREAK_SPEED_MULT_MAX;
    }

    /** Encodes a 36-byte {@code MTR1_FLAG_BREAK_POS} S2C frame on {@code marrow:traits}. */
    static byte[] encodeBreakPosMtr1(int playerId, int modSlot, int dim, int x, int y, int z, float mult) {
        byte[] b = new byte[WearablesCodec.MTR1_BREAK_POS_BYTES];
        WearablesCodec.putLe32(b, 0, WearablesCodec.MTR1_MAGIC);
        b[4] = (byte) WearablesCodec.MTR1_VERSION;
        b[6] = (byte) WearablesCodec.MTR1_FLAG_BREAK_POS;
        WearablesCodec.putLe32(b, 8, playerId);
        WearablesCodec.putLe32(b, 12, modSlot);
        WearablesCodec.putLe32(b, 16, dim);
        WearablesCodec.putLe32(b, 20, x);
        WearablesCodec.putLe32(b, 24, y);
        WearablesCodec.putLe32(b, 28, z);
        WearablesCodec.putLe32(b, 32, Float.floatToRawIntBits(mult));
        return b;
    }

    /** Applies an inbound {@code MTR1_FLAG_BREAK_POS} S2C frame on a remote client. */
    static boolean onClientBreakPosPayload(byte[] data) {
        if (data == null || data.length != WearablesCodec.MTR1_BREAK_POS_BYTES) return false;
        int playerId = WearablesCodec.le32(data, 8);
        int modSlot = WearablesCodec.le32(data, 12);
        int dim = WearablesCodec.le32(data, 16);
        int x = WearablesCodec.le32(data, 20);
        int y = WearablesCodec.le32(data, 24);
        int z = WearablesCodec.le32(data, 28);
        float mult = Float.intBitsToFloat(WearablesCodec.le32(data, 32));
        if (playerId == 0 || modSlot < 0 || !Float.isFinite(mult) || mult < 0.0f) return false;
        return setBreakPos(BREAK_POS_REMOTE, false, modSlot, playerId, dim, x, y, z,
            Math.min(mult, CombatEntityCodec.BREAK_SPEED_MULT_MAX));
    }

    private static void sendBreakPosToRemote(
        MinecraftServer srv, Mc264Adapter adapter, ServerPlayer sp,
        int modSlot, int dim, int x, int y, int z, float mult
    ) {
        if (sp.connection == null) return;
        if (!adapter.runtime().isDedicatedServer() && srv.isSingleplayerOwner(sp.nameAndId())) {
            return;
        }
        byte[] payload = encodeBreakPosMtr1(sp.getId(), modSlot, dim, x, y, z, mult);
        sp.connection.send(new ClientboundCustomPayloadPacket(
            new MarrowPayload(MarrowPayload.typeFor(WearablesCodec.CHANNEL_TRAITS), payload)));
    }

    // -----------------------------------------------------------------------
    // Zero-tax ClassFileHooker callbacks (common: server + client)
    // -----------------------------------------------------------------------

    /** {@code WitherBoss.<init>} tail hook capturing {@code bossEvent} without reflection. */
    public static void onWitherBossInit(WitherBoss wither, ServerBossEvent bossEvent) {
        if (wither != null && bossEvent != null && wither.level() instanceof ServerLevel) {
            WITHER_BOSS_EVENTS.put(wither, bossEvent);
        }
    }

    /** {@code Mob.setTarget(LivingEntity)} HEAD veto hook (returns {@code true} to suppress). */
    public static boolean shouldVetoMobSetTarget(Mob mob, LivingEntity target) {
        if (target == null || mob == null) return false;
        if (activeIgnoreCount == 0 && Mc264EntityTraits.activeScalarCount() == 0) return false;
        if (IN_EXPLICIT_SET_TARGET.get()) return false;
        if (!(mob.level() instanceof ServerLevel sl)) return false;
        MinecraftServer srv = sl.getServer();
        long nowTick = srv != null ? Integer.toUnsignedLong(srv.getTickCount()) : 0L;
        if (activeIgnoreCount != 0 && isTargetIgnored(mob.getId(), target.getId(), nowTick)) {
            return true;
        }
        if (Mc264EntityTraits.activeScalarCount() != 0) {
            Mc264EntityTraits.MergedScalars sc = Mc264EntityTraits.serverScalarsOf(target.getId());
            float mult = sc.mobDetectRangeMult();
            if (mult < 1.0f) {
                double follow = mob.getAttributeValue(Attributes.FOLLOW_RANGE);
                if (isBeyondDetectRange(mob.distanceToSqr(target), follow, mult)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** {@code BlockStateBase.getDestroyProgress(Player, BlockGetter, BlockPos)} tailFilterReturn. */
    public static float filterDestroyProgress(float orig, Player player, BlockGetter getter, BlockPos pos) {
        if (orig <= 0.0f || (activeBreakPosCount == 0 && activeRemoteBreakPosCount == 0)
            || player == null || pos == null) {
            return orig;
        }
        Level lvl = player.level();
        if (lvl == null) return orig;
        int dim = Mc264Adapter.dimensionId(lvl);
        float mult = lookupBreakPosMult(player.getId(), lvl.isClientSide(), dim, pos.getX(), pos.getY(), pos.getZ());
        if (mult == 1.0f) return orig;
        float scaled = orig * mult;
        return Float.isFinite(scaled) ? Math.max(0.0f, scaled) : CombatEntityCodec.BREAK_SPEED_MULT_MAX;
    }

    /**
     * {@code AbstractFurnaceBlockEntity.consumeFuel(ServerLevel, BlockPos, NonNullList, ItemStack)}
     * HEAD veto hook for {@code MITX_FLAG_DYNAMIC_FUEL}. Dispatches {@code .CraftEval} with
     * {@link HostCallCodec#CRAFT_KIND_FUEL_CONSUME} ({@code 1x1}, {@code [fuel]},
     * {@code recipe_hash = item_hash}). When a mod supplies a non-empty remainder via
     * {@code WorldWrite.set_craft_output}, writes it into slot {@code 1} (or shrinks and drops if
     * {@code fuel.getCount() > 1}) and vetoes vanilla consumption.
     */
    public static boolean onFurnaceConsumeFuel(
        ServerLevel level, BlockPos pos, NonNullList<ItemStack> items, ItemStack fuel
    ) {
        if (!hasAnyDynamicFuel || level == null || items == null || fuel == null || fuel.isEmpty()
            || items.size() <= FURNACE_SLOT_FUEL || !DYNAMIC_FUEL_ITEMS.contains(fuel.getItem())) {
            return false;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return false;
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return false;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return false;
        }
        long itemHash = Mc264PortBeOps.itemHashOf(fuel.getItem());
        int metaId = fuel.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(fuel);
        if (itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
            return false;
        }
        HostCallCodec.CraftStack[] slots = new HostCallCodec.CraftStack[] {
            new HostCallCodec.CraftStack(itemHash, fuel.getCount(), metaId),
        };
        HostCallCodec.CraftEvalResult res = rt.invokeCraftEval(
            itemHash, 1, 1, slots, HostCallCodec.CRAFT_KIND_FUEL_CONSUME, 0);
        if (!res.matched() || res.result().isEmpty()) {
            return false;
        }
        ItemStack remainder = MarrowCustomRecipe.buildCraftStack(ad, res.result(), "FUEL_CONSUME_OUT_META");
        if (remainder == null || remainder.isEmpty()) {
            return false;
        }
        if (fuel.getCount() <= 1) {
            items.set(FURNACE_SLOT_FUEL, remainder);
        } else {
            fuel.shrink(1);
            items.set(FURNACE_SLOT_FUEL, fuel);
            if (pos != null) {
                Containers.dropItemStack(level, pos.getX(), pos.getY(), pos.getZ(), remainder);
            }
        }
        return true;
    }

    /**
     * {@code ItemEntity.tick()} tail hook for {@code MITX_FLAG_ITEM_ENTITY_FLUID_EVENT}.
     * Server-only, throttled to every 5 ticks, zero cost when no flagged item is registered.
     */
    public static void onItemEntityTick(ItemEntity entity) {
        if (!hasAnyFluidEventItem || entity == null || entity.isRemoved()
            || (entity.tickCount % ITEM_FLUID_TICK_PERIOD) != 0) {
            return;
        }
        if (!(entity.level() instanceof ServerLevel sl)) return;
        ItemStack stack = entity.getItem();
        if (stack == null || stack.isEmpty() || !FLUID_EVENT_ITEMS.contains(stack.getItem())) {
            return;
        }
        boolean inWater = entity.isInWater();
        boolean inLava = entity.isInLava();
        if (!inWater && !inLava) return;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return;
        HostCoreRuntime rt = ad.runtime();
        if (rt == null || !rt.hasActiveExtHooks() || rt.isInNativeDispatch() || rt.isInHostCall()) {
            return;
        }
        BlockPos pos = entity.blockPosition();
        int fluidFlags = (inWater ? HostCoreRuntime.ITEM_FLUID_FLAG_WATER : 0)
            | (inLava ? HostCoreRuntime.ITEM_FLUID_FLAG_LAVA : 0);
        if (sl.getFluidState(pos).isSource()) {
            fluidFlags |= HostCoreRuntime.ITEM_FLUID_FLAG_SOURCE;
        }
        if (rt.isEntityMirrorActive()) {
            ad.streamSingleEntity(entity);
        }
        long itemHash = Mc264PortBeOps.itemHashOf(stack.getItem());
        rt.dispatchEntityEvent(
            HostCoreRuntime.ENTITY_EVENT_ITEM_IN_FLUID,
            Mc264Adapter.liveEntityId(entity.getId()),
            fluidFlags,
            Mc264Adapter.dimensionId(sl),
            WorldEventGate.packBlockPos(pos.getX(), pos.getY(), pos.getZ()),
            0L,
            0,
            itemHash,
            0.0f,
            0
        );
    }

    private static int replyBool(byte[] out, boolean ok) {
        out[0] = ok ? (byte) 1 : (byte) 0;
        return 1;
    }

    private static int replyU16(byte[] out, int val) {
        HostCallCodec.putLe16(out, 0, val & 0xFFFF);
        return 2;
    }

    private static int replyI64(byte[] out, long val) {
        HostCallCodec.putLe64(out, 0, val);
        return 8;
    }
}