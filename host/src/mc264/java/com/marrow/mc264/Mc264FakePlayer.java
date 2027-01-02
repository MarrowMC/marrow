package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.PlayerInvSync;
import com.marrow.hostcore.Xxh64;
import io.netty.channel.ChannelFutureListener;
import java.lang.classfile.ClassFile;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.Connection;
import net.minecraft.network.DisconnectionDetails;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.PacketFlow;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.level.ServerPlayerGameMode;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.PositionMoveRotation;
import net.minecraft.world.entity.Relative;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.PlayerEnderChestContainer;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.item.context.UseOnContext;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.GameMasterBlock;
import net.minecraft.world.level.block.SpawnerBlock;
import net.minecraft.world.level.block.TrialSpawnerBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.piston.PistonMovingBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.portal.TeleportTransition;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Dedicated-server-safe server automation helpers (Pillar O PR 2):
 * <ul>
 *   <li>{@code HC_SYNTHETIC_PLAYER_ACT}: bounded synthetic {@link ServerPlayer} action (never added
 *       to {@code PlayerList}, never saved, advancement triggers cleared, no-op packet listener,
 *       always uses a dedicated {@code [Marrow]} UUID so real players' stats/advancements are never
 *       touched, and synthesized via JDK 25 {@link ClassFile} with zero {@code authlib} compile
 *       dependency).</li>
 *   <li>{@code HC_APPLY_DAMAGE_EX}: damage with optional offline synthetic-player attribution
 *       ({@code LAST_DAMAGE_PLAYER}, player-only loot, XP) and {@code minecraft:looting} level.</li>
 *   <li>{@code HC_PLAYER_ENDER_CHEST_TRANSFER}: atomic {@code MCP1}-preserving Ender Chest transfer.</li>
 *   <li>{@code HC_PLAYER_INVENTORY_TRANSFER} &amp; {@code HC_PLAYER_GIVE}: atomic {@code MCP1}-preserving
 *       player inventory transfer and vanilla-order give with targeted overflow drops.</li>
 *   <li>{@code HC_BLOCK_TOOL_CHECK_FOR} &amp; {@code HC_BLOCK_SPAWN_AFTER_BREAK}.</li>
 *   <li>{@code HC_ENTITY_TELEPORT}: cross-dimension non-player {@link Entity#teleport(TeleportTransition)}.</li>
 * </ul>
 */
public final class Mc264FakePlayer {
    /** Deterministic synthetic UUID for {@code [Marrow]} (never collides with a real player's UUID). */
    public static final UUID SYNTH_UUID =
        UUID.nameUUIDFromBytes("marrow:synthetic_player".getBytes(StandardCharsets.UTF_8));
    public static final String SYNTH_NAME = "[Marrow]";

    private static final double MAX_XZ = 30_000_000.0;
    private static final double MAX_Y = 20_000_000.0;
    private static final int[] ALL_ENDER_SLOTS = buildEnderSlots();
    /** Lazy holder so {@code EquipmentSlot.<clinit>} is not triggered during {@link #reset()} on compile-only classpaths. */
    private static final class EquipHolder {
        static final EquipmentSlot[] EXTRA = {
            EquipmentSlot.OFFHAND, EquipmentSlot.FEET, EquipmentSlot.LEGS, EquipmentSlot.CHEST, EquipmentSlot.HEAD
        };
    }

    private static final ThreadLocal<Boolean> IN_SYNTH = ThreadLocal.withInitial(() -> Boolean.FALSE);
    private static final ThreadLocal<ArrayDeque<LivingEntity>> SUPPRESSED_DMG_EX_DROPS = new ThreadLocal<>();
    private static final IdentityHashMap<ServerLevel, ServerPlayer> BY_LEVEL = new IdentityHashMap<>();
    private static final ItemStack[] LOOTING_SWORDS = new ItemStack[HostCallCodec.DMG_EX_MAX_LOOTING + 1];
    private static volatile MinecraftServer cachedSwordServer;
    private static volatile MethodHandle synthCtor;
    private static volatile MethodHandle cookieFactory;
    private static volatile MethodHandle setGameModeMh;

    /** Implemented by the runtime-generated {@code MarrowSyntheticPlayer} subclass. */
    public interface SynthAccess {
        void marrow$setAttackStrengthTicker(int ticks);
    }

    private Mc264FakePlayer() {}

    private static int[] buildEnderSlots() {
        int[] a = new int[27];
        for (int i = 0; i < 27; i++) a[i] = i;
        return a;
    }

    /** Clears cached synthetic players and looting swords on server stop or adapter detach. */
    public static void reset() {
        IN_SYNTH.remove();
        SUPPRESSED_DMG_EX_DROPS.remove();
        synchronized (BY_LEVEL) {
            BY_LEVEL.clear();
        }
        java.util.Arrays.fill(LOOTING_SWORDS, null);
        cachedSwordServer = null;
        DEFERRED.clear();
        deferredDrainScheduled = false;
        Mc264FluidWorldOps.reset();
    }

    /** Returns {@code true} when {@code entity} is a Marrow synthetic player. */
    public static boolean isSyntheticPlayer(Entity entity) {
        return entity instanceof SynthAccess;
    }

    /** Returns {@code true} while the current thread is executing {@code hcSyntheticPlayerAct}. */
    static boolean isInSyntheticAction() {
        return Boolean.TRUE.equals(IN_SYNTH.get());
    }

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_BLOCK_TOOL_CHECK_FOR -> hcBlockToolCheckFor(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_SYNTHETIC_PLAYER_ACT -> hcSyntheticPlayerAct(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_APPLY_DAMAGE_EX -> hcApplyDamageEx(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLAYER_ENDER_CHEST_TRANSFER -> hcEnderChestTransfer(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLAYER_INVENTORY_TRANSFER -> hcPlayerInventoryTransfer(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_PLAYER_GIVE -> hcPlayerGive(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_SPAWN_AFTER_BREAK -> hcBlockSpawnAfterBreak(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENTITY_TELEPORT -> hcEntityTeleport(ad, in, inLen, out, outCap);
            default -> Mc264FluidWorldOps.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (out == null || outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Pure validation helper for {@code SYNTH_ACT_*} and {@code SYNTH_FLAG_*}. */
    static boolean isValidSynthKindAndFlags(int kind, int flags, int face, int maxOverflow) {
        return kind >= HostCallCodec.SYNTH_ACT_USE_ON_BLOCK
            && kind <= HostCallCodec.SYNTH_ACT_ATTACK_ENTITY
            && (flags & ~HostCallCodec.SYNTH_FLAGS_MASK) == 0
            && face >= 0 && face <= 5
            && maxOverflow >= 0 && maxOverflow <= HostCallCodec.SYNTH_MAX_OVERFLOW;
    }

    /** Pure coordinate-bounds check for synthetic actions and teleports. */
    static boolean isValidWorldCoord(double x, double y, double z) {
        return Double.isFinite(x) && Double.isFinite(y) && Double.isFinite(z)
            && Math.abs(x) <= MAX_XZ && Math.abs(z) <= MAX_XZ && Math.abs(y) <= MAX_Y;
    }

    static boolean isOperatorOnlyItem(Item item) {
        if (item == null || item == Items.AIR) return false;
        if (item == Items.COMMAND_BLOCK || item == Items.REPEATING_COMMAND_BLOCK
            || item == Items.CHAIN_COMMAND_BLOCK || item == Items.STRUCTURE_BLOCK
            || item == Items.JIGSAW || item == Items.TEST_BLOCK
            || item == Items.TEST_INSTANCE_BLOCK || item == Items.COMMAND_BLOCK_MINECART
            || item == Items.DEBUG_STICK) {
            return true;
        }
        return item instanceof BlockItem bi && bi.getBlock() instanceof GameMasterBlock;
    }

    /** Returns {@code true} if {@code state}'s block type alone is operator-only (safe for prospective states not yet in world). */
    static boolean isOperatorOnlyBlockState(BlockState state) {
        if (state == null) return true;
        Block blk = state.getBlock();
        return blk instanceof GameMasterBlock
            || blk instanceof SpawnerBlock
            || blk instanceof TrialSpawnerBlock;
    }

    static boolean isOperatorOnlyBlock(ServerLevel sl, BlockPos pos, BlockState state) {
        if (isOperatorOnlyBlockState(state)) return true;
        if (state.hasBlockEntity()) {
            BlockEntity be = sl.getBlockEntity(pos);
            if (be != null) {
                if (be.getType().onlyOpCanSetNbt()) return true;
                if (be instanceof PistonMovingBlockEntity pme && isOperatorOnlyBlockState(pme.getMovedState())) {
                    return true;
                }
            }
        }
        return false;
    }

    // -----------------------------------------------------------------------
    // Runtime-generated MarrowSyntheticPlayer (zero authlib compile dep)
    // -----------------------------------------------------------------------

    private static final class NoopConnection extends Connection {
        NoopConnection() {
            super(PacketFlow.SERVERBOUND);
        }
        @Override public void send(Packet<?> packet) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener, boolean flush) {}
        @Override public void tick() {}
        @Override public void disconnect(Component reason) {}
        @Override public void disconnect(DisconnectionDetails details) {}
        @Override public void disconnectNonBlocking(DisconnectionDetails details) {}
        @Override public boolean isConnected() { return false; }
        @Override public boolean isMemoryConnection() { return true; }
        @Override public void handleDisconnection() {}
        @Override public void handleDisconnectionOnShutdown() {}
    }

    private static final class NoopPacketListener extends ServerGamePacketListenerImpl {
        NoopPacketListener(MinecraftServer srv, Connection conn, ServerPlayer player, CommonListenerCookie cookie) {
            super(srv, conn, player, cookie);
        }
        @Override public void send(Packet<?> packet) {}
        @Override public void send(Packet<?> packet, ChannelFutureListener listener) {}
        @Override public void tick() {}
        @Override public boolean isAcceptingMessages() { return false; }
        @Override public void disconnect(Component reason) {}
        @Override public void disconnect(DisconnectionDetails details) {}
        @Override public void disconnectForShutdown() {}
        @Override public void teleport(double x, double y, double z, float yaw, float pitch) {}
        @Override public void teleport(PositionMoveRotation pos, Set<Relative> relatives) {}
    }

    /** Builds the bytecode for {@code com.marrow.mc264.MarrowSyntheticPlayer extends ServerPlayer}. */
    static byte[] buildSyntheticPlayerClassBytes() {
        ClassDesc cdSelf = ClassDesc.of("com.marrow.mc264.MarrowSyntheticPlayer");
        ClassDesc cdSuper = ClassDesc.of("net.minecraft.server.level.ServerPlayer");
        ClassDesc cdLiving = ClassDesc.of("net.minecraft.world.entity.LivingEntity");
        ClassDesc cdAccess = ClassDesc.of("com.marrow.mc264.Mc264FakePlayer$SynthAccess");
        ClassDesc cdGp = ClassDesc.of("com.mojang.authlib.GameProfile");
        ClassDesc cdCookie = ClassDesc.of("net.minecraft.server.network.CommonListenerCookie");
        ClassDesc cdOptInt = ClassDesc.of("java.util.OptionalInt");
        ClassDesc cdGameType = ClassDesc.of("net.minecraft.world.level.GameType");
        int accPub = ClassFile.ACC_PUBLIC;
        return ClassFile.of().build(cdSelf, cb -> {
            cb.withFlags(ClassFile.ACC_PUBLIC | ClassFile.ACC_FINAL);
            cb.withSuperclass(cdSuper);
            cb.withInterfaceSymbols(cdAccess);

            // public MarrowSyntheticPlayer(MinecraftServer, ServerLevel, UUID, String, ClientInformation)
            cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor(
                "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/server/level/ServerLevel;"
                    + "Ljava/util/UUID;Ljava/lang/String;Lnet/minecraft/server/level/ClientInformation;)V"),
                accPub, code -> {
                    code.aload(0);
                    code.aload(1);
                    code.aload(2);
                    code.new_(cdGp);
                    code.dup();
                    code.aload(3);
                    code.aload(4);
                    code.invokespecial(cdGp, "<init>",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/UUID;Ljava/lang/String;)V"));
                    code.aload(5);
                    code.invokespecial(cdSuper, "<init>", MethodTypeDesc.ofDescriptor(
                        "(Lnet/minecraft/server/MinecraftServer;Lnet/minecraft/server/level/ServerLevel;"
                            + "Lcom/mojang/authlib/GameProfile;Lnet/minecraft/server/level/ClientInformation;)V"));
                    code.return_();
                });

            // public static CommonListenerCookie createCookie(UUID, String)
            cb.withMethodBody("createCookie", MethodTypeDesc.ofDescriptor(
                "(Ljava/util/UUID;Ljava/lang/String;)Lnet/minecraft/server/network/CommonListenerCookie;"),
                accPub | ClassFile.ACC_STATIC, code -> {
                    code.new_(cdGp);
                    code.dup();
                    code.aload(0);
                    code.aload(1);
                    code.invokespecial(cdGp, "<init>",
                        MethodTypeDesc.ofDescriptor("(Ljava/util/UUID;Ljava/lang/String;)V"));
                    code.iconst_0();
                    code.invokestatic(cdCookie, "createInitial", MethodTypeDesc.ofDescriptor(
                        "(Lcom/mojang/authlib/GameProfile;Z)Lnet/minecraft/server/network/CommonListenerCookie;"));
                    code.areturn();
                });

            // SynthAccess.marrow$setAttackStrengthTicker(int)
            cb.withMethodBody("marrow$setAttackStrengthTicker", MethodTypeDesc.ofDescriptor("(I)V"),
                accPub, code -> {
                    code.aload(0);
                    code.iload(1);
                    code.putfield(cdLiving, "attackStrengthTicker", ClassDesc.ofDescriptor("I"));
                    code.return_();
                });

            // Always survival, never creative/spectator/gamemaster.
            cb.withMethodBody("gameMode", MethodTypeDesc.ofDescriptor("()Lnet/minecraft/world/level/GameType;"),
                accPub, code -> { code.getstatic(cdGameType, "SURVIVAL", cdGameType); code.areturn(); });
            cb.withMethodBody("isSpectator", MethodTypeDesc.ofDescriptor("()Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });
            cb.withMethodBody("isCreative", MethodTypeDesc.ofDescriptor("()Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });
            cb.withMethodBody("canUseGameMasterBlocks", MethodTypeDesc.ofDescriptor("()Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });

            // Never open menus/GUIs, sleep, take damage, die, tick, award stats, or send chat.
            cb.withMethodBody("openMenu", MethodTypeDesc.ofDescriptor(
                "(Lnet/minecraft/world/MenuProvider;)Ljava/util/OptionalInt;"),
                accPub, code -> {
                    code.invokestatic(cdOptInt, "empty", MethodTypeDesc.ofDescriptor("()Ljava/util/OptionalInt;"));
                    code.areturn();
                });
            cb.withMethodBody("hurtServer", MethodTypeDesc.ofDescriptor(
                "(Lnet/minecraft/server/level/ServerLevel;Lnet/minecraft/world/damagesource/DamageSource;F)Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });
            cb.withMethodBody("startSleeping", MethodTypeDesc.ofDescriptor("(Lnet/minecraft/core/BlockPos;)Z"),
                accPub, code -> { code.iconst_0(); code.ireturn(); });
            String[][] voidNoops = {
                { "tick", "()V" },
                { "doTick", "()V" },
                { "die", "(Lnet/minecraft/world/damagesource/DamageSource;)V" },
                { "awardStat", "(Lnet/minecraft/stats/Stat;I)V" },
                { "onUpdateAbilities", "()V" },
                { "sendSystemMessage", "(Lnet/minecraft/network/chat/Component;)V" },
                { "sendSystemMessage", "(Lnet/minecraft/network/chat/Component;Z)V" },
                { "sendChatMessage", "(Lnet/minecraft/network/chat/OutgoingChatMessage;ZLnet/minecraft/network/chat/ChatType$Bound;)V" },
                { "openTextEdit", "(Lnet/minecraft/world/level/block/entity/SignBlockEntity;Lnet/minecraft/world/level/block/entity/SignTextSlot;)V" },
                { "openItemGui", "(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;)V" },
                { "openHorseInventory", "(Lnet/minecraft/world/entity/animal/equine/AbstractHorse;Lnet/minecraft/world/Container;)V" },
                { "sendMerchantOffers", "(ILnet/minecraft/world/item/trading/MerchantOffers;IIZZ)V" },
            };
            for (String[] m : voidNoops) {
                cb.withMethodBody(m[0], MethodTypeDesc.ofDescriptor(m[1]), accPub, code -> code.return_());
            }
        });
    }

    private static synchronized void ensureSynthHandles() throws Throwable {
        if (synthCtor != null && cookieFactory != null) return;
        MethodHandles.Lookup lookup = MethodHandles.lookup();
        Class<?> cls;
        try {
            cls = Class.forName("com.marrow.mc264.MarrowSyntheticPlayer", false, Mc264FakePlayer.class.getClassLoader());
        } catch (ClassNotFoundException e) {
            cls = lookup.defineClass(buildSyntheticPlayerClassBytes());
        }
        synthCtor = lookup.findConstructor(cls, MethodType.methodType(
            void.class, MinecraftServer.class, ServerLevel.class, UUID.class, String.class, ClientInformation.class));
        cookieFactory = lookup.findStatic(cls, "createCookie", MethodType.methodType(
            CommonListenerCookie.class, UUID.class, String.class));
        try {
            MethodHandles.Lookup gmLookup = MethodHandles.privateLookupIn(ServerPlayerGameMode.class, lookup);
            setGameModeMh = gmLookup.findVirtual(ServerPlayerGameMode.class, "setGameModeForPlayer",
                MethodType.methodType(void.class, GameType.class, GameType.class));
        } catch (Throwable ignored) {
            setGameModeMh = null;
        }
    }

    /** Returns the cached per-{@link ServerLevel} synthetic {@link ServerPlayer} (server thread only). */
    static ServerPlayer getOrCreate(MinecraftServer srv, ServerLevel level) {
        synchronized (BY_LEVEL) {
            ServerPlayer existing = BY_LEVEL.get(level);
            if (existing != null && !existing.isRemoved()) {
                if (existing.getAdvancements() != null) {
                    existing.getAdvancements().clearTriggers();
                }
                return existing;
            }
        }
        try {
            ensureSynthHandles();
            ClientInformation info = ClientInformation.createDefault();
            ServerPlayer sp = (ServerPlayer) synthCtor.invoke(srv, level, SYNTH_UUID, SYNTH_NAME, info);
            CommonListenerCookie cookie = (CommonListenerCookie) cookieFactory.invoke(SYNTH_UUID, SYNTH_NAME);
            sp.connection = new NoopPacketListener(srv, new NoopConnection(), sp, cookie);
            if (setGameModeMh != null) {
                setGameModeMh.invoke(sp.gameMode, GameType.SURVIVAL, (GameType) null);
            } else {
                GameType.SURVIVAL.updatePlayerAbilities(sp.getAbilities());
            }
            if (sp.getAdvancements() != null) {
                sp.getAdvancements().clearTriggers();
            }
            sp.setServerLevel(level);
            synchronized (BY_LEVEL) {
                BY_LEVEL.put(level, sp);
            }
            return sp;
        } catch (Throwable t) {
            throw new IllegalStateException("Failed creating MarrowSyntheticPlayer", t);
        }
    }

    private static void clearSynthInventory(ServerPlayer sp) {
        sp.getInventory().clearContent();
        for (EquipmentSlot es : EquipHolder.EXTRA) {
            sp.setItemSlot(es, ItemStack.EMPTY);
        }
        sp.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
        sp.getInventory().setSelectedSlot(0);
        sp.stopUsingItem();
        if (sp.isPassenger()) {
            sp.stopRiding();
        }
    }

    private static boolean mayActAt(MinecraftServer srv, ServerLevel sl, ServerPlayer synth, ServerPlayer owner, BlockPos pos) {
        if (!sl.isInValidBounds(pos) || !sl.hasChunk(pos.getX() >> 4, pos.getZ() >> 4)) return false;
        if (!sl.getWorldBorder().isWithinBounds(pos)) return false;
        ServerPlayer checker = owner != null ? owner : synth;
        if (srv.isUnderSpawnProtection(sl, pos, checker)) return false;
        return checker.mayInteract(sl, pos);
    }

    private static void writeStack16(Mc264Adapter ad, byte[] out, int off, ItemStack stack) {
        if (stack == null || stack.isEmpty()) {
            HostCallCodec.putLe64(out, off, 0L);
            HostCallCodec.putLe32(out, off + 8, 0);
            HostCallCodec.putLe32(out, off + 12, 0);
            return;
        }
        Identifier id = BuiltInRegistries.ITEM.getKey(stack.getItem());
        long h = id != null ? Xxh64.hash(id.toString()) : 0L;
        int meta = stack.getComponentsPatch().isEmpty()
            ? ComponentInternBridge.META_ID_EMPTY
            : ad.internItemStackMeta(stack);
        HostCallCodec.putLe64(out, off, h);
        HostCallCodec.putLe32(out, off + 8, Math.min(99, stack.getCount()));
        HostCallCodec.putLe32(out, off + 12, meta);
    }

    private static int writeSynthReply(
        Mc264Adapter ad, byte[] out, int outCap, int status, int placedSid,
        long fallbackHash, int fallbackCount, int fallbackMeta
    ) {
        if (outCap < 28) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) status;
        out[1] = 0; out[2] = 0; out[3] = 0;
        HostCallCodec.putLe32(out, 4, 0);
        HostCallCodec.putLe32(out, 8, placedSid);
        HostCallCodec.putLe64(out, 12, fallbackHash);
        HostCallCodec.putLe32(out, 20, fallbackCount);
        HostCallCodec.putLe32(out, 24, fallbackMeta);
        return 28;
    }

    private static int hcSyntheticPlayerAct(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.SYNTH_ACT_REQ_BYTES) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 28) return HostCallCodec.HC_ERR_TOO_SMALL;
        int kind = in[0] & 0xFF;
        int face = in[1] & 0xFF;
        int maxOverflow = HostCallCodec.getLe16(in, 2);
        int flags = HostCallCodec.getLe32(in, 4);
        int dim = HostCallCodec.getLe32(in, 8);
        int hitX = HostCallCodec.getLe32(in, 12);
        int hitY = HostCallCodec.getLe32(in, 16);
        int hitZ = HostCallCodec.getLe32(in, 20);
        long ownerHi = HostCallCodec.getLe64(in, 24);
        long ownerLo = HostCallCodec.getLe64(in, 32);
        double ax = Double.longBitsToDouble(HostCallCodec.getLe64(in, 40));
        double ay = Double.longBitsToDouble(HostCallCodec.getLe64(in, 48));
        double az = Double.longBitsToDouble(HostCallCodec.getLe64(in, 56));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 64));
        float pitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 68));
        double hx = Double.longBitsToDouble(HostCallCodec.getLe64(in, 72));
        double hy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 80));
        double hz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 88));
        long heldHash = HostCallCodec.getLe64(in, 96);
        int heldCount = HostCallCodec.getLe32(in, 104);
        int heldMeta = HostCallCodec.getLe32(in, 108);
        long targetBits = HostCallCodec.getLe64(in, 112);
        long rsv = HostCallCodec.getLe64(in, 120);

        if (rsv != 0L || !isValidSynthKindAndFlags(kind, flags, face, maxOverflow)
            || !isValidWorldCoord(ax, ay, az) || !isValidWorldCoord(hx, hy, hz)
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)
            || heldCount < 0 || heldCount > 99
            || (heldHash != 0L && heldCount > 0 && heldMeta == ComponentInternBridge.META_ID_INVALID)) {
            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || isInSyntheticAction()) {
            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
        }
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null) {
            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
        }
        BlockPos actorBp = BlockPos.containing(ax, ay, az);
        if (!sl.hasChunk(actorBp.getX() >> 4, actorBp.getZ() >> 4) || !sl.getWorldBorder().isWithinBounds(ax, az)) {
            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
        }

        ItemStack held = ItemStack.EMPTY;
        if (heldHash != 0L && heldCount > 0) {
            Item item = ad.resolveItemByHash(heldHash);
            if (item == null || item == Items.AIR) {
                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
            }
            if (isOperatorOnlyItem(item)) {
                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
            }
            ItemStack built = ad.buildItemStack(item, heldHash, heldCount, heldMeta, "SYNTH_ACT_HELD");
            if (built == null || built.isEmpty()) {
                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
            }
            held = built.copy();
        }

        ServerPlayer owner = (ownerHi != 0L || ownerLo != 0L)
            ? srv.getPlayerList().getPlayer(new UUID(ownerHi, ownerLo))
            : null;
        ServerPlayer synth = getOrCreate(srv, sl);
        int maxFit = Math.min(maxOverflow, (outCap - 28) / 16);

        ArrayList<Map.Entry<Holder<Attribute>, AttributeModifier>> appliedMods = null;
        int status = HostCallCodec.SYNTH_STATUS_PASS;
        int placedSid = 0;
        try {
            IN_SYNTH.set(Boolean.TRUE);
            try {
                clearSynthInventory(synth);
                synth.setServerLevel(sl);
                float clampedPitch = Math.clamp(pitch, -90.0f, 90.0f);
                synth.setPos(ax, ay, az);
                synth.setYRot(yaw);
                synth.setYHeadRot(yaw);
                synth.setYBodyRot(yaw);
                synth.setXRot(clampedPitch);
                synth.setOldPosAndRot();
                synth.setDeltaMovement(Vec3.ZERO);
                synth.setOnGround(true);
                synth.resetFallDistance();
                synth.setShiftKeyDown((flags & HostCallCodec.SYNTH_FLAG_SNEAKING) != 0);
                synth.setSprinting(false);
                synth.getInventory().setSelectedSlot(0);
                synth.getInventory().setItem(0, held);

                switch (kind) {
                    case HostCallCodec.SYNTH_ACT_USE_ON_BLOCK -> {
                        BlockPos hitBp = new BlockPos(hitX, hitY, hitZ);
                        if (!mayActAt(srv, sl, synth, owner, hitBp)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        BlockState targetState = sl.getBlockState(hitBp);
                        if (isOperatorOnlyBlock(sl, hitBp, targetState)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        Direction dir = Direction.from3DDataValue(face);
                        Vec3 hitVec = new Vec3(hx, hy, hz);
                        boolean miss = (flags & HostCallCodec.SYNTH_FLAG_HIT_MISS) != 0;
                        boolean inside = (flags & HostCallCodec.SYNTH_FLAG_HIT_INSIDE) != 0;
                        BlockHitResult bhr = miss
                            ? BlockHitResult.miss(hitVec, dir, hitBp)
                            : new BlockHitResult(hitVec, dir, hitBp, inside);
                        if ((flags & HostCallCodec.SYNTH_FLAG_BLOCK_ITEM_ONLY) != 0) {
                            if (!(held.getItem() instanceof BlockItem bi)) {
                                status = HostCallCodec.SYNTH_STATUS_PASS;
                            } else {
                                UseOnContext uoc = new UseOnContext(synth, InteractionHand.MAIN_HAND, bhr);
                                BlockPlaceContext bpc = new BlockPlaceContext(uoc);
                                BlockPos placePos = bpc.getClickedPos();
                                if (!mayActAt(srv, sl, synth, owner, placePos)) {
                                    return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                                }
                                if (sl.getBlockState(placePos).canBeReplaced(bpc)) {
                                    InteractionResult ir = bi.useOn(uoc);
                                    if (ir != null && ir.consumesAction()) {
                                        status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                                        placedSid = Block.getId(sl.getBlockState(placePos));
                                    }
                                }
                            }
                        } else {
                            BlockPos adj = hitBp.relative(dir);
                            if (held.getItem() instanceof BlockItem && !targetState.canBeReplaced()
                                && !mayActAt(srv, sl, synth, owner, adj)) {
                                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                            }
                            InteractionResult ir = miss ? InteractionResult.PASS
                                : synth.gameMode.useItemOn(synth, sl, synth.getMainHandItem(), InteractionHand.MAIN_HAND, bhr);
                            if (ir != null && ir.consumesAction()) {
                                status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                                placedSid = Block.getId(sl.getBlockState(hitBp));
                            } else if ((flags & HostCallCodec.SYNTH_FLAG_FALLBACK_USE_ITEM) != 0) {
                                ItemStack cur = synth.getMainHandItem();
                                if (!cur.isEmpty()) {
                                    InteractionResult ir2 = synth.gameMode.useItem(synth, sl, cur, InteractionHand.MAIN_HAND);
                                    if (ir2 != null && ir2.consumesAction()) {
                                        status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                                    }
                                }
                            }
                        }
                    }
                    case HostCallCodec.SYNTH_ACT_USE_ITEM -> {
                        if (sl.isInValidBounds(actorBp) && !mayActAt(srv, sl, synth, owner, actorBp)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        ItemStack cur = synth.getMainHandItem();
                        if (!cur.isEmpty()) {
                            InteractionResult ir = synth.gameMode.useItem(synth, sl, cur, InteractionHand.MAIN_HAND);
                            if (ir != null && ir.consumesAction()) {
                                status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                            }
                        }
                    }
                    case HostCallCodec.SYNTH_ACT_INTERACT_ENTITY -> {
                        Entity target = ad.resolveTargetEntity(srv, targetBits, (int) targetBits);
                        if (target == null || target.isRemoved() || target == synth || target.level() != sl) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_PASS, 0, heldHash, heldCount, heldMeta);
                        }
                        BlockPos tbp = target.blockPosition();
                        if (!mayActAt(srv, sl, synth, owner, tbp)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        InteractionResult ir = synth.interactOn(target, InteractionHand.MAIN_HAND, new Vec3(hx, hy, hz));
                        if (ir != null && ir.consumesAction()) {
                            status = HostCallCodec.SYNTH_STATUS_CONSUMED;
                        }
                    }
                    case HostCallCodec.SYNTH_ACT_ATTACK_ENTITY -> {
                        Entity target = ad.resolveTargetEntity(srv, targetBits, (int) targetBits);
                        if (target == null || target.isRemoved() || target == synth || target.level() != sl
                            || !target.isAttackable() || target.isSpectator()) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_PASS, 0, heldHash, heldCount, heldMeta);
                        }
                        BlockPos tbp = target.blockPosition();
                        if (!sl.getWorldBorder().isWithinBounds(tbp) || !sl.hasChunk(tbp.getX() >> 4, tbp.getZ() >> 4)) {
                            return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_DENIED, 0, heldHash, heldCount, heldMeta);
                        }
                        if (!held.isEmpty()) {
                            final ArrayList<Map.Entry<Holder<Attribute>, AttributeModifier>> mods = new ArrayList<>();
                            appliedMods = mods;
                            held.forEachModifier(EquipmentSlot.MAINHAND, (attr, mod) -> {
                                AttributeInstance inst = synth.getAttributes().getInstance(attr);
                                if (inst != null) {
                                    inst.addOrUpdateTransientModifier(mod);
                                    mods.add(Map.entry(attr, mod));
                                }
                            });
                        }
                        if ((flags & HostCallCodec.SYNTH_FLAG_FULL_COOLDOWN) != 0 && synth instanceof SynthAccess acc) {
                            acc.marrow$setAttackStrengthTicker(1000);
                        }
                        float prevHp = target instanceof LivingEntity le ? le.getHealth() : -1.0f;
                        int prevHurt = target instanceof LivingEntity le ? le.hurtTime : -1;
                        synth.attack(target);
                        boolean hit = !(target instanceof LivingEntity le)
                            || le.getHealth() < prevHp || le.hurtTime != prevHurt || le.isDeadOrDying();
                        status = hit ? HostCallCodec.SYNTH_STATUS_CONSUMED : HostCallCodec.SYNTH_STATUS_PASS;
                    }
                    default -> {
                        return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
                    }
                }
            } catch (RuntimeException ex) {
                if (ad.runtime() != null && ad.runtime().diagnostics() != null) {
                    ad.runtime().diagnostics().warn("SYNTH_ACT_THREW",
                        "synthetic_player_act kind=" + kind + " threw " + ex.getClass().getSimpleName() + ": " + ex.getMessage());
                }
                return writeSynthReply(ad, out, outCap, HostCallCodec.SYNTH_STATUS_THREW, 0, heldHash, heldCount, heldMeta);
            } finally {
                if (appliedMods != null) {
                    for (Map.Entry<Holder<Attribute>, AttributeModifier> e : appliedMods) {
                        AttributeInstance inst = synth.getAttributes().getInstance(e.getKey());
                        if (inst != null) inst.removeModifier(e.getValue().id());
                    }
                }
            }

            // Collect updated main hand (slot 0) and any overflow stacks (slots 1..35 + offhand + armor).
            Inventory inv = synth.getInventory();
            ItemStack mainAfter = inv.getItem(0).copy();
            ArrayList<ItemStack> overflow = new ArrayList<>();
            int nonEq = inv.getNonEquipmentItems().size();
            for (int i = 1; i < nonEq; i++) {
                ItemStack s = inv.getItem(i);
                if (!s.isEmpty()) overflow.add(s.copy());
            }
            for (EquipmentSlot es : EquipHolder.EXTRA) {
                ItemStack s = synth.getItemBySlot(es);
                if (!s.isEmpty()) overflow.add(s.copy());
            }
            int writeN = Math.min(overflow.size(), maxFit);
            out[0] = (byte) status;
            out[1] = 0; out[2] = 0; out[3] = 0;
            HostCallCodec.putLe32(out, 4, writeN);
            HostCallCodec.putLe32(out, 8, placedSid);
            writeStack16(ad, out, 12, mainAfter);
            for (int i = 0; i < writeN; i++) {
                writeStack16(ad, out, 28 + i * 16, overflow.get(i));
            }
            // Never void overflow stacks beyond the caller's slice.
            for (int i = writeN; i < overflow.size(); i++) {
                ItemEntity ie = new ItemEntity(sl, ax, ay + 0.25, az, overflow.get(i));
                ie.setDefaultPickUpDelay();
                sl.addFreshEntity(ie);
            }
            return 28 + writeN * 16;
        } finally {
            try {
                clearSynthInventory(synth);
            } finally {
                IN_SYNTH.remove();
            }
        }
    }

    // -----------------------------------------------------------------------
    // SYNC_OP_SYNTH_ACT_LATER / SYNC_OP_SYNTH_ACT_TAKE (deferred post-dispatch)
    // -----------------------------------------------------------------------

    record DeferredSynthEntry(long ticket, byte[] req, int depth) {}

    private record CompletedSynthEntry(byte[] reply, long completedTick) {}

    /**
     * Bounded, pure-Java FIFO queue and once-only result store for deferred synthetic actions.
     * Triggers zero Minecraft class initializers so it runs cleanly on compile-only classpaths.
     */
    static final class DeferredSynthQueue {
        private final ArrayDeque<DeferredSynthEntry> pending = new ArrayDeque<>();
        private final java.util.LinkedHashMap<Long, CompletedSynthEntry> completed = new java.util.LinkedHashMap<>();
        private long nextTicket = 1L;
        private long epoch = 1L;
        private boolean draining;

        synchronized long epoch() {
            return epoch;
        }

        synchronized boolean isDraining() {
            return draining;
        }

        synchronized void setDraining(boolean v) {
            draining = v;
        }

        synchronized boolean isEmpty() {
            return pending.isEmpty();
        }

        synchronized int pendingSize() {
            return pending.size();
        }

        synchronized int completedSize() {
            return completed.size();
        }

        /**
         * Enqueues a 128-byte {@code SyntheticActReq}. Returns a positive ticket ID on success, or
         * {@code -SYNTH_STATUS_DENIED} / {@code -SYNTH_STATUS_QUEUE_FULL} / {@code -SYNTH_STATUS_INVALID}.
         */
        synchronized long enqueue(byte[] req128, int parentDepth, long nowTick) {
            pruneExpiredLocked(nowTick);
            if (req128 == null || req128.length < HostCallCodec.SYNTH_ACT_REQ_BYTES || parentDepth < 0) {
                return -HostCallCodec.SYNTH_STATUS_INVALID;
            }
            if (parentDepth >= HostCallCodec.SYNTH_ACT_MAX_DEPTH) {
                return -HostCallCodec.SYNTH_STATUS_DENIED;
            }
            if (pending.size() >= HostCallCodec.SYNTH_ACT_MAX_PENDING) {
                return -HostCallCodec.SYNTH_STATUS_QUEUE_FULL;
            }
            long ticket = nextTicket;
            nextTicket = (ticket == Long.MAX_VALUE) ? 1L : (ticket + 1L);
            byte[] copy = java.util.Arrays.copyOf(req128, HostCallCodec.SYNTH_ACT_REQ_BYTES);
            pending.addLast(new DeferredSynthEntry(ticket, copy, parentDepth + 1));
            return ticket;
        }

        synchronized DeferredSynthEntry poll() {
            return pending.pollFirst();
        }

        synchronized void complete(long ticket, byte[] reply, int replyLen, long nowTick) {
            pruneExpiredLocked(nowTick);
            if (reply == null || replyLen < 28 || replyLen > reply.length) {
                return;
            }
            while (completed.size() >= HostCallCodec.SYNTH_ACT_MAX_COMPLETED) {
                java.util.Iterator<Long> it = completed.keySet().iterator();
                if (!it.hasNext()) break;
                it.next();
                it.remove();
            }
            completed.put(Long.valueOf(ticket), new CompletedSynthEntry(java.util.Arrays.copyOf(reply, replyLen), nowTick));
        }

        synchronized int cancelAllPending(long nowTick) {
            int n = 0;
            byte[] buf = new byte[28];
            while (!pending.isEmpty()) {
                DeferredSynthEntry e = pending.pollFirst();
                long heldHash = HostCallCodec.getLe64(e.req, 96);
                int heldCount = HostCallCodec.getLe32(e.req, 104);
                int heldMeta = HostCallCodec.getLe32(e.req, 108);
                writeSynthReply(null, buf, 28, HostCallCodec.SYNTH_STATUS_CANCELLED, 0, heldHash, heldCount, heldMeta);
                complete(e.ticket, buf, 28, nowTick);
                n++;
            }
            return n;
        }

        synchronized int take(long ticket, byte[] out, int outCap, long nowTick) {
            if (out == null || outCap < 28 || out.length < outCap) {
                return HostCallCodec.HC_ERR_TOO_SMALL;
            }
            pruneExpiredLocked(nowTick);
            if (ticket <= 0L) {
                return writeSynthReply(null, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, 0L, 0, 0);
            }
            for (DeferredSynthEntry e : pending) {
                if (e.ticket == ticket) {
                    long heldHash = HostCallCodec.getLe64(e.req, 96);
                    int heldCount = HostCallCodec.getLe32(e.req, 104);
                    int heldMeta = HostCallCodec.getLe32(e.req, 108);
                    return writeSynthReply(null, out, outCap, HostCallCodec.SYNTH_STATUS_PENDING, 0, heldHash, heldCount, heldMeta);
                }
            }
            CompletedSynthEntry done = completed.remove(Long.valueOf(ticket));
            if (done == null) {
                return writeSynthReply(null, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, 0L, 0, 0);
            }
            int ovCnt = HostCallCodec.getLe32(done.reply, 4);
            int maxFit = Math.min(ovCnt, (outCap - 28) / 16);
            int copyLen = 28 + maxFit * 16;
            System.arraycopy(done.reply, 0, out, 0, copyLen);
            HostCallCodec.putLe32(out, 4, maxFit);
            return copyLen;
        }

        synchronized void clear() {
            pending.clear();
            completed.clear();
            draining = false;
            epoch++;
        }

        private void pruneExpiredLocked(long nowTick) {
            if (completed.isEmpty()) return;
            java.util.Iterator<Map.Entry<Long, CompletedSynthEntry>> it = completed.entrySet().iterator();
            while (it.hasNext()) {
                CompletedSynthEntry e = it.next().getValue();
                if (nowTick - e.completedTick > HostCallCodec.SYNTH_ACT_RESULT_TTL_TICKS) {
                    it.remove();
                } else {
                    break;
                }
            }
        }
    }

    private static final DeferredSynthQueue DEFERRED = new DeferredSynthQueue();
    private static volatile boolean deferredDrainScheduled;

    /** Pure validation of a 128-byte {@code SyntheticActReq} without triggering MC {@code <clinit>}. */
    static boolean isValidSynthReqBytes(byte[] in) {
        if (in == null || in.length < HostCallCodec.SYNTH_ACT_REQ_BYTES) return false;
        int kind = in[0] & 0xFF;
        int face = in[1] & 0xFF;
        int maxOverflow = HostCallCodec.getLe16(in, 2);
        int flags = HostCallCodec.getLe32(in, 4);
        double ax = Double.longBitsToDouble(HostCallCodec.getLe64(in, 40));
        double ay = Double.longBitsToDouble(HostCallCodec.getLe64(in, 48));
        double az = Double.longBitsToDouble(HostCallCodec.getLe64(in, 56));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 64));
        float pitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 68));
        double hx = Double.longBitsToDouble(HostCallCodec.getLe64(in, 72));
        double hy = Double.longBitsToDouble(HostCallCodec.getLe64(in, 80));
        double hz = Double.longBitsToDouble(HostCallCodec.getLe64(in, 88));
        long heldHash = HostCallCodec.getLe64(in, 96);
        int heldCount = HostCallCodec.getLe32(in, 104);
        int heldMeta = HostCallCodec.getLe32(in, 108);
        long targetBits = HostCallCodec.getLe64(in, 112);
        long rsv = HostCallCodec.getLe64(in, 120);
        if (rsv != 0L || !isValidSynthKindAndFlags(kind, flags, face, maxOverflow)
            || !isValidWorldCoord(ax, ay, az) || !isValidWorldCoord(hx, hy, hz)
            || !Float.isFinite(yaw) || !Float.isFinite(pitch)
            || heldCount < 0 || heldCount > 99
            || (heldHash != 0L && heldCount > 0 && heldMeta == ComponentInternBridge.META_ID_INVALID)) {
            return false;
        }
        return !((kind == HostCallCodec.SYNTH_ACT_INTERACT_ENTITY || kind == HostCallCodec.SYNTH_ACT_ATTACK_ENTITY)
            && targetBits == 0L);
    }

    private static int writeSynthSubmit(byte[] out, long ticket, int status) {
        HostCallCodec.putLe64(out, 0, ticket);
        HostCallCodec.putLe64(out, 8, 0L);
        out[8] = (byte) status;
        return HostCallCodec.SYNTH_ACT_LATER_RESP_BYTES;
    }

    /** Server-only, mutating handler for {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_SYNTH_ACT_LATER}. */
    static int hcSyntheticPlayerActLater(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.SYNTH_ACT_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < HostCallCodec.SYNTH_ACT_LATER_RESP_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        if (!isValidSynthReqBytes(in)) {
            return writeSynthSubmit(out, 0L, HostCallCodec.SYNTH_STATUS_INVALID);
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        com.marrow.hostcore.HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (srv == null || !srv.isSameThread() || ad.isServerStoppingOrStopped() || (rt != null && rt.isShutdown())) {
            return writeSynthSubmit(out, 0L, HostCallCodec.SYNTH_STATUS_INVALID);
        }
        if (Mc264StagedChunkGen.isInChunkGen(ad)) {
            return writeSynthSubmit(out, 0L, HostCallCodec.SYNTH_STATUS_DENIED);
        }
        int parentDepth = rt != null ? rt.syntheticActionDepth() : 0;
        long nowTick = Integer.toUnsignedLong(srv.getTickCount());
        long res = DEFERRED.enqueue(in, parentDepth, nowTick);
        if (res <= 0L) {
            return writeSynthSubmit(out, 0L, (int) (-res));
        }
        if (rt != null && !DEFERRED.isDraining() && !deferredDrainScheduled) {
            deferredDrainScheduled = true;
            final long scheduledEpoch = DEFERRED.epoch();
            rt.deferPostDispatch(() -> {
                if (DEFERRED.epoch() == scheduledEpoch) {
                    drainDeferredSyntheticActs(srv, ad);
                }
            });
        }
        return writeSynthSubmit(out, res, HostCallCodec.SYNTH_STATUS_PENDING);
    }

    /** Server-only, mutating handler for {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_SYNTH_ACT_TAKE}. */
    static int hcSyntheticPlayerActTake(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.SYNTH_ACT_TAKE_REQ_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 28 || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) {
            return writeSynthReply(null, out, outCap, HostCallCodec.SYNTH_STATUS_INVALID, 0, 0L, 0, 0);
        }
        long ticket = HostCallCodec.getLe64(in, 0);
        return DEFERRED.take(ticket, out, outCap, Integer.toUnsignedLong(srv.getTickCount()));
    }

    /**
     * Iteratively drains up to {@link HostCallCodec#SYNTH_ACT_MAX_PER_DRAIN} queued
     * {@code WorldWrite.synthetic_player_act_later} entries on the server thread outside native
     * dispatch and host calls, so {@code HOOK_ITEM_ACTION} fires with {@code EV_FLAG_SYNTHETIC}
     * and zero native re-entrancy.
     */
    static int drainDeferredSyntheticActs(MinecraftServer srv, Mc264Adapter ad) {
        long nowTick = srv != null ? Integer.toUnsignedLong(srv.getTickCount()) : 0L;
        if (ad != null && ad.isServerStoppingOrStopped()) {
            DEFERRED.cancelAllPending(nowTick);
            deferredDrainScheduled = false;
            return 0;
        }
        if (srv == null || !srv.isSameThread() || ad == null || Mc264StagedChunkGen.isInChunkGen(ad)) {
            return 0;
        }
        MinecraftServer boundSrv = ad.server();
        if (boundSrv != null && boundSrv != srv) {
            return 0;
        }
        com.marrow.hostcore.HostCoreRuntime rt = ad.runtime();
        if (rt != null && rt.isShutdown()) {
            DEFERRED.clear();
            deferredDrainScheduled = false;
            return 0;
        }
        if (rt != null && (rt.isInHostCall() || rt.isInNativeDispatch())) {
            return 0;
        }
        if (isInSyntheticAction() || DEFERRED.isDraining()) {
            return 0;
        }
        deferredDrainScheduled = false;
        if (DEFERRED.isEmpty()) {
            return 0;
        }
        final long startEpoch = DEFERRED.epoch();
        DEFERRED.setDraining(true);
        int processed = 0;
        byte[] replyBuf = new byte[28 + HostCallCodec.SYNTH_MAX_OVERFLOW * 16];
        try {
            while (processed < HostCallCodec.SYNTH_ACT_MAX_PER_DRAIN) {
                if (DEFERRED.epoch() != startEpoch) {
                    break;
                }
                if (ad.isServerStoppingOrStopped()) {
                    DEFERRED.cancelAllPending(Integer.toUnsignedLong(srv.getTickCount()));
                    break;
                }
                if (rt != null && rt.isShutdown()) {
                    DEFERRED.clear();
                    break;
                }
                DeferredSynthEntry entry = DEFERRED.poll();
                if (entry == null) {
                    break;
                }
                processed++;
                int rc;
                if (rt != null) {
                    rc = rt.runAtSyntheticActionDepth(
                        entry.depth,
                        () -> hcSyntheticPlayerAct(ad, entry.req, HostCallCodec.SYNTH_ACT_REQ_BYTES, replyBuf, replyBuf.length)
                    );
                } else {
                    rc = hcSyntheticPlayerAct(ad, entry.req, HostCallCodec.SYNTH_ACT_REQ_BYTES, replyBuf, replyBuf.length);
                }
                if (rc < 28) {
                    long heldHash = HostCallCodec.getLe64(entry.req, 96);
                    int heldCount = HostCallCodec.getLe32(entry.req, 104);
                    int heldMeta = HostCallCodec.getLe32(entry.req, 108);
                    rc = writeSynthReply(null, replyBuf, replyBuf.length, HostCallCodec.SYNTH_STATUS_INVALID, 0, heldHash, heldCount, heldMeta);
                }
                if (DEFERRED.epoch() == startEpoch) {
                    DEFERRED.complete(entry.ticket, replyBuf, rc, Integer.toUnsignedLong(srv.getTickCount()));
                }
            }
        } finally {
            if (DEFERRED.epoch() == startEpoch) {
                DEFERRED.setDraining(false);
            }
        }
        return processed;
    }

    // -----------------------------------------------------------------------
    // HC_APPLY_DAMAGE_EX (offline player credit + Looting)
    // -----------------------------------------------------------------------

    private static ItemStack getLootingSword(MinecraftServer srv, int level) {
        if (level <= 0) return ItemStack.EMPTY;
        int lvl = Math.min(level, HostCallCodec.DMG_EX_MAX_LOOTING);
        if (cachedSwordServer != srv) {
            java.util.Arrays.fill(LOOTING_SWORDS, null);
            cachedSwordServer = srv;
        }
        ItemStack cached = LOOTING_SWORDS[lvl];
        if (cached != null) return cached;
        ItemStack sword = new ItemStack(Items.DIAMOND_SWORD);
        Optional<Holder.Reference<Enchantment>> loot = srv.registryAccess()
            .lookup(Registries.ENCHANTMENT)
            .flatMap(r -> r.get(Enchantments.LOOTING));
        loot.ifPresent(h -> sword.enchant(h, lvl));
        LOOTING_SWORDS[lvl] = sword;
        return sword;
    }

    private static Holder<DamageType> resolveDamageType(MinecraftServer srv, long hash) {
        if (hash == 0L) return null;
        var regOpt = srv.registryAccess().lookup(Registries.DAMAGE_TYPE);
        if (regOpt.isEmpty()) return null;
        var reg = regOpt.get();
        for (Holder.Reference<DamageType> ref : reg.listElements().toList()) {
            if (Xxh64.hash(ref.key().identifier().toString()) == hash) {
                return ref;
            }
        }
        return null;
    }

    static boolean isValidDamageExArgs(long targetBits, float amount, int flags) {
        return targetBits != 0L && Float.isFinite(amount) && amount >= 0.0f
            && (flags & ~HostCallCodec.DMG_EX_FLAGS_MASK) == 0;
    }

    /**
     * Scopes vanilla death-loot suppression ({@link HostCallCodec#DMG_EX_SUPPRESS_DROPS}) to a
     * non-player {@code target} for the duration of one synchronous {@code hurtServer} call on this
     * thread. Uses identity comparison and stack discipline so nested calls for the same entity stay
     * suppressed until the outermost call exits, and unrelated entities are unaffected.
     */
    static boolean pushSuppressDeathLoot(LivingEntity target) {
        if (target == null || target instanceof Player) {
            return false;
        }
        ArrayDeque<LivingEntity> q = SUPPRESSED_DMG_EX_DROPS.get();
        if (q == null) {
            q = new ArrayDeque<>(2);
            SUPPRESSED_DMG_EX_DROPS.set(q);
        }
        q.addLast(target);
        return true;
    }

    /** Pops one matching {@link #pushSuppressDeathLoot(LivingEntity)} entry by object identity. */
    static void popSuppressDeathLoot(LivingEntity target) {
        if (target == null) {
            return;
        }
        ArrayDeque<LivingEntity> q = SUPPRESSED_DMG_EX_DROPS.get();
        if (q == null || q.isEmpty()) {
            return;
        }
        if (q.peekLast() == target) {
            q.removeLast();
        } else {
            var it = q.descendingIterator();
            while (it.hasNext()) {
                if (it.next() == target) {
                    it.remove();
                    break;
                }
            }
        }
        if (q.isEmpty()) {
            SUPPRESSED_DMG_EX_DROPS.remove();
        }
    }

    /**
     * Returns {@code true} when {@code entity} is a non-player {@link LivingEntity} currently inside
     * a synchronous {@code HC_APPLY_DAMAGE_EX} hit with {@link HostCallCodec#DMG_EX_SUPPRESS_DROPS}.
     */
    static boolean isDeathLootSuppressed(LivingEntity entity) {
        if (entity == null || entity instanceof Player) {
            return false;
        }
        ArrayDeque<LivingEntity> q = SUPPRESSED_DMG_EX_DROPS.get();
        if (q == null || q.isEmpty()) {
            return false;
        }
        for (LivingEntity e : q) {
            if (e == entity) {
                return true;
            }
        }
        return false;
    }

    /**
     * Builds a {@link DamageSource} for {@code HC_APPLY_DAMAGE_EX}. When {@code indirect} is
     * {@code true} and {@code attacker != null}, sets {@code directEntity = null} and
     * {@code causingEntity = attacker} ({@code isDirect() == false},
     * {@code getSourcePosition() == null}). Without an attacker, {@code indirect} is a no-op.
     */
    static DamageSource makeDamageSource(Holder<DamageType> type, Entity attacker, boolean indirect) {
        if (attacker == null) {
            return new DamageSource(type);
        }
        return indirect ? new DamageSource(type, null, attacker) : new DamageSource(type, attacker);
    }

    private static int hcApplyDamageEx(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 36) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        long targetBits = HostCallCodec.getLe64(in, 0);
        long dtHash = HostCallCodec.getLe64(in, 8);
        long attackerBits = HostCallCodec.getLe64(in, 16);
        float amount = Float.intBitsToFloat(HostCallCodec.getLe32(in, 24));
        int flags = HostCallCodec.getLe32(in, 28);
        int looting = Math.min(in[32] & 0xFF, HostCallCodec.DMG_EX_MAX_LOOTING);
        if (!isValidDamageExArgs(targetBits, amount, flags)) {
            return replyBool(out, outCap, false);
        }
        Entity target = ad.resolveTargetEntity(srv, targetBits, (int) targetBits);
        if (target == null || target.isRemoved() || !(target.level() instanceof ServerLevel sl)) {
            return replyBool(out, outCap, false);
        }
        Entity attacker = attackerBits != 0L ? ad.resolveTargetEntity(srv, attackerBits, (int) attackerBits) : null;
        boolean asPlayer = (flags & HostCallCodec.DMG_EX_AS_PLAYER) != 0;
        boolean suppressDrops = (flags & HostCallCodec.DMG_EX_SUPPRESS_DROPS) != 0;
        boolean indirect = (flags & HostCallCodec.DMG_EX_INDIRECT) != 0;
        ServerPlayer synth = null;
        if (attacker == null && asPlayer) {
            synth = getOrCreate(srv, sl);
            synth.setServerLevel(sl);
            synth.setPos(target.getX(), target.getY(), target.getZ());
            synth.setOldPosAndRot();
            attacker = synth;
        }
        Holder<DamageType> dt = resolveDamageType(srv, dtHash);
        DamageSource src;
        if (dt != null) {
            src = makeDamageSource(dt, attacker, indirect);
        } else if (attacker instanceof Player p) {
            DamageSource pa = sl.damageSources().playerAttack(p);
            src = indirect ? new DamageSource(pa.typeHolder(), null, p) : pa;
        } else if (attacker != null) {
            Holder<DamageType> gen = srv.registryAccess().lookup(Registries.DAMAGE_TYPE)
                .flatMap(r -> r.get(DamageTypes.GENERIC)).orElse(null);
            src = gen != null ? makeDamageSource(gen, attacker, indirect) : sl.damageSources().generic();
        } else {
            src = sl.damageSources().generic();
        }

        int prevTempLoot = 0;
        boolean setTempLoot = false;
        LivingEntity suppressedTarget = null;
        try {
            if (synth != null && looting > 0) {
                synth.getInventory().setSelectedSlot(0);
                synth.getInventory().setItem(0, getLootingSword(srv, looting).copy());
            } else if (attacker instanceof LivingEntity && looting > 0) {
                prevTempLoot = Mc264Attributes.pushTempLootingFloor(looting);
                setTempLoot = true;
            }
            if (asPlayer && target instanceof LivingEntity le && attacker instanceof Player p) {
                le.setLastHurtByPlayer(p, 100);
            }
            if (suppressDrops && target instanceof LivingEntity le && pushSuppressDeathLoot(le)) {
                suppressedTarget = le;
            }
            boolean hurt = target.hurtServer(sl, src, amount);
            return replyBool(out, outCap, hurt);
        } finally {
            if (suppressedTarget != null) {
                popSuppressDeathLoot(suppressedTarget);
            }
            if (synth != null) {
                clearSynthInventory(synth);
            }
            if (setTempLoot) {
                Mc264Attributes.restoreTempLootingFloor(prevTempLoot);
            }
        }
    }

    // -----------------------------------------------------------------------
    // HC_PLAYER_ENDER_CHEST_TRANSFER
    // -----------------------------------------------------------------------

    private static int hcEnderChestTransfer(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 32) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe64(out, 0, 0L);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 8;
        int playerId = HostCallCodec.getLe32(in, 0);
        int reqSlot = HostCallCodec.getLe16(in, 4);
        int keepPerSlot = HostCallCodec.getLe16(in, 6);
        long itemHash = HostCallCodec.getLe64(in, 8);
        int metaId = HostCallCodec.getLe32(in, 16);
        boolean simulate = in[20] != 0;
        long delta = HostCallCodec.getLe64(in, 24);
        if (playerId == 0 || delta == 0L || itemHash == 0L || metaId == ComponentInternBridge.META_ID_INVALID) {
            return 8;
        }
        if (reqSlot != HostCallCodec.STORAGE_SLOT_ANY && (reqSlot < 0 || reqSlot >= 27)) {
            return 8;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (sp == null || sp.isRemoved() || !sp.isAlive() || sp.isSpectator() || isSyntheticPlayer(sp)) {
            return 8;
        }
        PlayerEnderChestContainer ec = sp.getEnderChestInventory();
        if (ec == null || ec.getContainerSize() < 27) return 8;
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return 8;
        ItemStack template = ad.buildItemStack(item, itemHash, 1, metaId, "ENDER_CHEST_TRANSFER_META");
        if (template == null || template.isEmpty()) return 8;
        int[] slots = reqSlot == HostCallCodec.STORAGE_SLOT_ANY ? ALL_ENDER_SLOTS : new int[] { reqSlot };
        long moved = Mc264PortBeOps.applyContainerDelta(ec, null, slots, template, delta, keepPerSlot, simulate);
        HostCallCodec.putLe64(out, 0, moved);
        return 8;
    }

    // -----------------------------------------------------------------------
    // HC_PLAYER_INVENTORY_TRANSFER & HC_PLAYER_GIVE
    // -----------------------------------------------------------------------

    /**
     * Returns {@code true} when {@code sp} is a live, connected, non-removed, non-spectator,
     * non-synthetic {@link ServerPlayer}.
     */
    static boolean isEligibleInventoryPlayer(ServerPlayer sp) {
        return sp != null
            && !sp.isRemoved()
            && !sp.hasDisconnected()
            && sp.isAlive()
            && !sp.isSpectator()
            && !isSyntheticPlayer(sp);
    }

    private static int effectiveMaxStack(Inventory inv, ItemStack ref) {
        int cap = Math.min(inv.getMaxStackSize(ref), ref.getMaxStackSize());
        cap = Math.min(cap, HostCallCodec.PLAYER_INV_MAX_STACK_SIZE);
        if (!ref.isStackable() && cap > 1) {
            cap = 1;
        }
        return Math.max(0, cap);
    }

    private static int mergeIntoPlayerSlot(
        Inventory inv, int slot, ItemStack template, long remaining, boolean simulate
    ) {
        if (remaining <= 0L) return 0;
        ItemStack cur = inv.getItem(slot);
        if (cur.isEmpty()
            || !ItemStack.isSameItemSameComponents(cur, template)
            || !cur.isStackable()
            || !inv.canPlaceItem(slot, template)) {
            return 0;
        }
        int cap = effectiveMaxStack(inv, cur);
        int room = cap - cur.getCount();
        if (room <= 0) return 0;
        int take = (int) Math.min(remaining, room);
        if (!simulate) {
            cur.grow(take);
            inv.setItem(slot, cur);
        }
        return take;
    }

    private static int fillEmptyPlayerSlot(
        Inventory inv, int slot, ItemStack template, long remaining, boolean simulate
    ) {
        if (remaining <= 0L) return 0;
        ItemStack cur = inv.getItem(slot);
        if (!cur.isEmpty() || !inv.canPlaceItem(slot, template)) {
            return 0;
        }
        int cap = effectiveMaxStack(inv, template);
        if (cap <= 0) return 0;
        int take = (int) Math.min(remaining, cap);
        if (!simulate) {
            inv.setItem(slot, template.copyWithCount(take));
        }
        return take;
    }

    private static int extractFromPlayerSlot(
        Inventory inv, int slot, ItemStack template, long remaining, int keep, boolean simulate
    ) {
        if (remaining <= 0L) return 0;
        ItemStack cur = inv.getItem(slot);
        if (cur.isEmpty() || !ItemStack.isSameItemSameComponents(cur, template)) {
            return 0;
        }
        int have = cur.getCount() - keep;
        if (have <= 0) return 0;
        int take = (int) Math.min(remaining, have);
        if (simulate) {
            return take;
        }
        int removed = inv.removeItem(slot, take).getCount();
        if (removed > 0 && inv.getItem(slot).isEmpty()) {
            inv.setItem(slot, ItemStack.EMPTY);
        }
        return Math.max(0, removed);
    }

    /**
     * Inserts ({@code signedDelta > 0}) or extracts ({@code signedDelta < 0}) {@code template} in
     * {@code inv} without calling {@code Inventory.add} (so creative mode never silently voids
     * overflow). Calls {@link Inventory#setChanged()} only when {@code !simulate && moved != 0}.
     */
    static long applyPlayerInventoryDelta(
        Inventory inv,
        int reqSlot,
        ItemStack template,
        long signedDelta,
        int keepPerSlot,
        boolean simulate
    ) {
        if (inv == null
            || inv.getContainerSize() <= HostCallCodec.PLAYER_INV_SLOT_OFFHAND
            || template == null
            || template.isEmpty()
            || signedDelta == 0L
            || reqSlot == PlayerInvSync.PLAYER_CARRIED_SLOT
            || !HostCallCodec.isValidPlayerInvTransferSlot(reqSlot)) {
            return 0L;
        }
        final int mainSlots = HostCallCodec.PLAYER_INV_MAIN_SLOTS;
        final int offhand = HostCallCodec.PLAYER_INV_SLOT_OFFHAND;
        if (signedDelta > 0L) {
            long want = signedDelta;
            long moved = 0L;
            if (reqSlot == HostCallCodec.STORAGE_SLOT_ANY) {
                // Pass 1: vanilla Inventory.getSlotWithRemainingSpace order (selected -> 40 -> 0..35).
                int sel = inv.getSelectedSlot();
                if (sel >= 0 && sel < mainSlots) {
                    moved += mergeIntoPlayerSlot(inv, sel, template, want - moved, simulate);
                }
                if (moved < want) {
                    moved += mergeIntoPlayerSlot(inv, offhand, template, want - moved, simulate);
                }
                for (int s = 0; s < mainSlots && moved < want; s++) {
                    if (s == sel) continue;
                    moved += mergeIntoPlayerSlot(inv, s, template, want - moved, simulate);
                }
                // Pass 2: vanilla Inventory.getFreeSlot order (empty 0..35 only; never armor or empty offhand).
                for (int s = 0; s < mainSlots && moved < want; s++) {
                    moved += fillEmptyPlayerSlot(inv, s, template, want - moved, simulate);
                }
            } else if (inv.getItem(reqSlot).isEmpty()) {
                moved = fillEmptyPlayerSlot(inv, reqSlot, template, want, simulate);
            } else {
                moved = mergeIntoPlayerSlot(inv, reqSlot, template, want, simulate);
            }
            if (!simulate && moved > 0L) {
                inv.setChanged();
            }
            return moved;
        }
        long want = signedDelta == Long.MIN_VALUE ? Long.MAX_VALUE : -signedDelta;
        int keep = Math.max(0, keepPerSlot);
        long moved = 0L;
        if (reqSlot == HostCallCodec.STORAGE_SLOT_ANY) {
            for (int s = 0; s < mainSlots && moved < want; s++) {
                moved += extractFromPlayerSlot(inv, s, template, want - moved, keep, simulate);
            }
            if (moved < want) {
                moved += extractFromPlayerSlot(inv, offhand, template, want - moved, keep, simulate);
            }
        } else {
            moved = extractFromPlayerSlot(inv, reqSlot, template, want, keep, simulate);
        }
        if (!simulate && moved > 0L) {
            inv.setChanged();
        }
        return -moved;
    }

    /**
     * Inserts ({@code signedDelta > 0}) or extracts ({@code signedDelta < 0}) {@code template} in
     * {@code menu}'s carried cursor stack (slot {@link PlayerInvSync#PLAYER_CARRIED_SLOT}).
     * Never replaces a different item or component patch, and handles {@link Long#MIN_VALUE}
     * without overflow.
     */
    static long applyCarriedDelta(
        AbstractContainerMenu menu,
        Inventory inv,
        ItemStack template,
        long signedDelta,
        int keepPerSlot,
        boolean simulate
    ) {
        if (menu == null || inv == null || template == null || template.isEmpty() || signedDelta == 0L) {
            return 0L;
        }
        ItemStack cur = menu.getCarried();
        if (cur == null) {
            cur = ItemStack.EMPTY;
        }
        if (!cur.isEmpty() && !ItemStack.isSameItemSameComponents(cur, template)) {
            return 0L;
        }
        int have = cur.isEmpty() ? 0 : cur.getCount();
        long moved;
        if (signedDelta > 0L) {
            if (!cur.isEmpty() && !cur.isStackable()) {
                return 0L;
            }
            int room = Math.max(0, effectiveMaxStack(inv, template) - have);
            moved = Math.min(signedDelta, room);
        } else {
            // Avoid negating signedDelta because Long.MIN_VALUE overflows.
            int avail = Math.max(0, have - Math.max(0, keepPerSlot));
            moved = Math.max(signedDelta, -(long) avail);
        }
        if (!simulate && moved != 0L) {
            int left = (int) (have + moved);
            menu.setCarried(left <= 0 ? ItemStack.EMPTY : template.copyWithCount(left));
        }
        return moved;
    }

    static void broadcastPlayerInventory(ServerPlayer sp) {
        AbstractContainerMenu activeMenu = sp.containerMenu;
        if (activeMenu != null) {
            activeMenu.broadcastChanges();
        }
        AbstractContainerMenu invMenu = sp.inventoryMenu;
        if (invMenu != null && invMenu != activeMenu) {
            invMenu.broadcastChanges();
        }
    }

    /**
     * Inserts {@code count} of {@code template} into {@code sp}'s inventory in vanilla order and
     * drops any remainder at {@code sp} in chunks of at most {@code maxStack} with
     * {@code setNoPickUpDelay()} and {@code setTarget(sp.getUUID())}.
     */
    static boolean giveToPlayer(ServerPlayer sp, ItemStack template, long count) {
        if (!isEligibleInventoryPlayer(sp) || sp.level() == null || template == null || template.isEmpty()) {
            return false;
        }
        Inventory inv = sp.getInventory();
        if (inv == null || inv.getContainerSize() <= HostCallCodec.PLAYER_INV_SLOT_OFFHAND) {
            return false;
        }
        int maxStack = effectiveMaxStack(inv, template);
        if (!HostCallCodec.isValidPlayerGiveCount(count, maxStack)) {
            return false;
        }
        long inserted = applyPlayerInventoryDelta(
            inv, HostCallCodec.STORAGE_SLOT_ANY, template, count, 0, false);
        if (inserted > 0L) {
            broadcastPlayerInventory(sp);
        }
        long remaining = count - inserted;
        boolean allDropped = true;
        while (remaining > 0L) {
            int chunk = (int) Math.min(remaining, maxStack);
            remaining -= chunk;
            ItemEntity drop = sp.createItemStackToDrop(template.copyWithCount(chunk), false, false);
            if (drop != null && drop.level() != null) {
                drop.setNoPickUpDelay();
                drop.setTarget(sp.getUUID());
                if (!drop.level().addFreshEntity(drop)) {
                    allDropped = false;
                }
            } else {
                allDropped = false;
            }
        }
        return allDropped;
    }

    private static int hcPlayerInventoryTransfer(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.PLAYER_INV_TRANSFER_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if ((in[20] & 0xFF) > 1 || in[21] != 0 || in[22] != 0 || in[23] != 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < HostCallCodec.PLAYER_INV_TRANSFER_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        HostCallCodec.putLe64(out, 0, 0L);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return HostCallCodec.PLAYER_INV_TRANSFER_RESP_WIRE_BYTES;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        int reqSlot = HostCallCodec.getLe16(in, 4);
        int keepPerSlot = HostCallCodec.getLe16(in, 6);
        long itemHash = HostCallCodec.getLe64(in, 8);
        int metaId = HostCallCodec.getLe32(in, 16);
        boolean simulate = in[20] == 1;
        long delta = HostCallCodec.getLe64(in, 24);
        if (playerId == 0 || delta == 0L || itemHash == 0L
            || HostCallCodec.isClientRenderStackKey(itemHash)
            || metaId == ComponentInternBridge.META_ID_INVALID
            || !HostCallCodec.isValidPlayerInvTransferSlot(reqSlot)) {
            return HostCallCodec.PLAYER_INV_TRANSFER_RESP_WIRE_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleInventoryPlayer(sp)) {
            return HostCallCodec.PLAYER_INV_TRANSFER_RESP_WIRE_BYTES;
        }
        Inventory inv = sp.getInventory();
        if (inv == null || inv.getContainerSize() <= HostCallCodec.PLAYER_INV_SLOT_OFFHAND) {
            return HostCallCodec.PLAYER_INV_TRANSFER_RESP_WIRE_BYTES;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return HostCallCodec.PLAYER_INV_TRANSFER_RESP_WIRE_BYTES;
        }
        ItemStack template = ad.buildItemStack(item, itemHash, 1, metaId, "PLAYER_INV_TRANSFER_META");
        if (template == null || template.isEmpty()) {
            return HostCallCodec.PLAYER_INV_TRANSFER_RESP_WIRE_BYTES;
        }
        long moved = reqSlot == PlayerInvSync.PLAYER_CARRIED_SLOT
            ? applyCarriedDelta(sp.containerMenu, inv, template, delta, keepPerSlot, simulate)
            : applyPlayerInventoryDelta(inv, reqSlot, template, delta, keepPerSlot, simulate);
        if (!simulate && moved != 0L) {
            broadcastPlayerInventory(sp);
            ad.forceRepublishServerPlayerInventory(sp, Mc264Adapter.liveEntityId(sp.getId()));
        }
        HostCallCodec.putLe64(out, 0, moved);
        return HostCallCodec.PLAYER_INV_TRANSFER_RESP_WIRE_BYTES;
    }

    private static int hcPlayerGive(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != HostCallCodec.PLAYER_GIVE_REQ_WIRE_BYTES || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < HostCallCodec.PLAYER_GIVE_RESP_WIRE_BYTES || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return HostCallCodec.PLAYER_GIVE_RESP_WIRE_BYTES;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        long count = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 4));
        long itemHash = HostCallCodec.getLe64(in, 8);
        int metaId = HostCallCodec.getLe32(in, 16);
        if (playerId == 0 || count == 0L || count > HostCallCodec.PLAYER_GIVE_MAX_COUNT
            || itemHash == 0L || HostCallCodec.isClientRenderStackKey(itemHash)
            || metaId == ComponentInternBridge.META_ID_INVALID) {
            return HostCallCodec.PLAYER_GIVE_RESP_WIRE_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleInventoryPlayer(sp) || sp.level() == null) {
            return HostCallCodec.PLAYER_GIVE_RESP_WIRE_BYTES;
        }
        Inventory inv = sp.getInventory();
        if (inv == null || inv.getContainerSize() <= HostCallCodec.PLAYER_INV_SLOT_OFFHAND) {
            return HostCallCodec.PLAYER_GIVE_RESP_WIRE_BYTES;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return HostCallCodec.PLAYER_GIVE_RESP_WIRE_BYTES;
        }
        ItemStack template = ad.buildItemStack(item, itemHash, 1, metaId, "PLAYER_GIVE_META");
        if (template == null || template.isEmpty()) {
            return HostCallCodec.PLAYER_GIVE_RESP_WIRE_BYTES;
        }
        int beforeChanges = inv.getTimesChanged();
        boolean ok = giveToPlayer(sp, template, count);
        if (inv.getTimesChanged() != beforeChanges) {
            ad.forceRepublishServerPlayerInventory(sp, Mc264Adapter.liveEntityId(sp.getId()));
        }
        out[0] = (byte) (ok ? 1 : 0);
        return HostCallCodec.PLAYER_GIVE_RESP_WIRE_BYTES;
    }

    /**
     * Tosses a single validated stack from {@code sp} using vanilla's non-random-direction player
     * drop path ({@code createItemStackToDrop(stack, false, true)}: {@code eyeY - 0.3}, 40-tick
     * pickup delay, thrower attribution, look-directed velocity) without mutating any inventory
     * slot. Returns {@code true} only when {@code Level.addFreshEntity} accepts the drop.
     */
    static boolean tossFromPlayer(ServerPlayer sp, ItemStack template, int count) {
        if (!isEligibleInventoryPlayer(sp) || sp.level() == null || sp.level().isClientSide()
            || template == null || template.isEmpty()) {
            return false;
        }
        int maxStack = Math.min(template.getMaxStackSize(),
            com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_MAX_COUNT);
        if (!template.isStackable() && maxStack > 1) {
            maxStack = 1;
        }
        if (count < 1 || count > maxStack) {
            return false;
        }
        ItemStack toDrop = template.copyWithCount(count);
        ItemEntity drop = sp.createItemStackToDrop(toDrop, false, true);
        if (drop == null || drop.level() == null || !drop.level().addFreshEntity(drop)) {
            return false;
        }
        ServerLevel sl = sp.level();
        if (sl.getChunkSource() != null && sp.connection != null) {
            sp.swing(InteractionHand.MAIN_HAND,
                net.minecraft.world.item.component.SwingAnimation.DEFAULT, true);
        }
        ItemStack dropped = drop.getItem();
        if (!dropped.isEmpty() && sp.getStats() != null && sl.getScoreboard() != null) {
            sp.awardStat(net.minecraft.stats.Stats.ITEM_DROPPED.get(dropped.getItem()), count);
            sp.awardStat(net.minecraft.stats.Stats.DROP);
        }
        return true;
    }

    /** Server-only, mutating handler for {@link com.marrow.hostcore.ServerPolicyCodec#SYNC_OP_PLAYER_TOSS}. */
    static int hcPlayerToss(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_REQ_BYTES
            || in.length < inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_RESP_BYTES
            || out.length < outCap) {
            return HostCallCodec.HC_ERR_TOO_SMALL;
        }
        out[0] = 0;
        MinecraftServer srv = ad != null && !ad.isServerStoppingOrStopped() ? ad.server() : null;
        if (srv == null || !srv.isSameThread() || srv.getPlayerList() == null) {
            return com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_RESP_BYTES;
        }
        int playerId = HostCallCodec.getLe32(in, 0);
        long count = Integer.toUnsignedLong(HostCallCodec.getLe32(in, 4));
        long itemHash = HostCallCodec.getLe64(in, 8);
        int metaId = HostCallCodec.getLe32(in, 16);
        if (playerId == 0 || count == 0L || count > com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_MAX_COUNT
            || itemHash == 0L || HostCallCodec.isClientRenderStackKey(itemHash)
            || metaId == ComponentInternBridge.META_ID_INVALID) {
            return com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_RESP_BYTES;
        }
        ServerPlayer sp = Mc264BlockOps.findServerPlayer(srv, playerId);
        if (!isEligibleInventoryPlayer(sp) || sp.level() == null || sp.level().isClientSide()) {
            return com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_RESP_BYTES;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) {
            return com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_RESP_BYTES;
        }
        ItemStack template = ad.buildItemStack(item, itemHash, 1, metaId, "PLAYER_TOSS_META");
        if (template == null || template.isEmpty()) {
            return com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_RESP_BYTES;
        }
        out[0] = (byte) (tossFromPlayer(sp, template, (int) count) ? 1 : 0);
        return com.marrow.hostcore.ServerPolicyCodec.PLAYER_TOSS_RESP_BYTES;
    }

    // -----------------------------------------------------------------------
    // HC_BLOCK_TOOL_CHECK_FOR & HC_BLOCK_SPAWN_AFTER_BREAK
    // -----------------------------------------------------------------------

    private static int hcBlockToolCheckFor(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 16) return HostCallCodec.HC_ERR_BAD_ARG;
        if (out == null || outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, 0);
        if (ad == null) return 4;
        long itemHash = HostCallCodec.getLe64(in, 0);
        int metaId = HostCallCodec.getLe32(in, 8);
        int stateId = HostCallCodec.getLe32(in, 12);
        if (metaId == ComponentInternBridge.META_ID_INVALID) return 4;
        BlockState state = ad.resolveBlockState(stateId, "block_tool_check_for");
        if (state == null) return 4;
        ItemStack stack = ItemStack.EMPTY;
        if (itemHash != 0L) {
            Item item = ad.resolveItemByHash(itemHash);
            if (item == null || item == Items.AIR) return 4;
            ItemStack built = ad.buildItemStack(item, itemHash, 1, metaId, "BLOCK_TOOL_CHECK_FOR_META");
            if (built == null) return 4;
            stack = built;
        }
        HostCallCodec.putLe32(out, 0, Mc264BlockOps.computeToolCheckMask(stack, state));
        return 4;
    }

    private static int hcBlockSpawnAfterBreak(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != 36) return HostCallCodec.HC_ERR_BAD_ARG;
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        int toolMeta = HostCallCodec.getLe32(in, 20);
        long toolHash = HostCallCodec.getLe64(in, 24);
        boolean dropXp = in[32] != 0;
        if (stateId == 0 || toolMeta == ComponentInternBridge.META_ID_INVALID) {
            return replyBool(out, outCap, false);
        }
        ServerLevel sl = ad.levelForDim(dim);
        if (sl == null) return replyBool(out, outCap, false);
        BlockPos pos = new BlockPos(x, y, z);
        if (!sl.isInValidBounds(pos) || !sl.hasChunk(x >> 4, z >> 4)) {
            return replyBool(out, outCap, false);
        }
        BlockState state = ad.resolveBlockState(stateId, "block_spawn_after_break");
        if (state == null || state.isAir()) return replyBool(out, outCap, false);
        ItemStack tool = ItemStack.EMPTY;
        if (toolHash != 0L) {
            Item item = ad.resolveItemByHash(toolHash);
            if (item != null && item != Items.AIR) {
                ItemStack built = ad.buildItemStack(item, toolHash, 1, toolMeta, "SPAWN_AFTER_BREAK_TOOL");
                if (built == null) return replyBool(out, outCap, false);
                tool = built;
            }
        }
        state.spawnAfterBreak(sl, pos, tool, dropXp, null);
        return replyBool(out, outCap, true);
    }

    // -----------------------------------------------------------------------
    // HC_ENTITY_TELEPORT (cross-dimension non-player TeleportTransition)
    // -----------------------------------------------------------------------

    /**
     * Resolves the target {@link Vec3} velocity for {@code HC_ENTITY_TELEPORT}.
     * For 72-byte explicit-velocity payloads, rejects non-zero flags or non-finite components
     * (returning {@code null}) and clamps each axis to {@code [-ENTITY_TP_MAX_VEL, ENTITY_TP_MAX_VEL]}.
     * For 48-byte legacy payloads, preserves {@code currentVel} when {@code ENTITY_TP_KEEP_VELOCITY}
     * is set, otherwise returns {@link Vec3#ZERO}.
     */
    static Vec3 resolveTeleportVelocity(
        boolean hasExplicitVel, int flags, Vec3 currentVel, double vx, double vy, double vz
    ) {
        if (hasExplicitVel) {
            if (flags != 0 || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
                return null;
            }
            double max = HostCallCodec.ENTITY_TP_MAX_VEL;
            return new Vec3(Math.clamp(vx, -max, max), Math.clamp(vy, -max, max), Math.clamp(vz, -max, max));
        }
        if ((flags & ~HostCallCodec.ENTITY_TP_FLAGS_MASK) != 0) {
            return null;
        }
        if ((flags & HostCallCodec.ENTITY_TP_KEEP_VELOCITY) != 0) {
            return currentVel != null ? currentVel : Vec3.ZERO;
        }
        return Vec3.ZERO;
    }

    /**
     * Post-teleport finalization: resets fall distance, marks explicit velocity for sync, and
     * immediately upserts {@code result} into Marrow's live entity mirror when active so same-tick
     * {@code WorldRead.entity_get} and {@code WorldWrite.entity_set_velocity} see the new entity ID.
     */
    static void finishEntityTeleport(Mc264Adapter ad, Entity result, boolean hasExplicitVel) {
        result.resetFallDistance();
        if (hasExplicitVel) {
            result.needsSync = true;
            result.syncVelocity = true;
        }
        com.marrow.hostcore.HostCoreRuntime rt = ad != null ? ad.runtime() : null;
        if (rt != null && rt.isEntityMirrorActive()) {
            ad.streamSingleEntity(result);
        }
    }

    private static int hcEntityTeleport(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null
            || (inLen != HostCallCodec.ENTITY_TP_REQ_BYTES && inLen != HostCallCodec.ENTITY_TP_VEL_REQ_BYTES)) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        if (out == null || outCap < 8) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe64(out, 0, 0L);
        MinecraftServer srv = ad != null ? ad.server() : null;
        if (srv == null || !srv.isSameThread()) return 8;
        long entityBits = HostCallCodec.getLe64(in, 0);
        int dim = HostCallCodec.getLe32(in, 8);
        int flags = HostCallCodec.getLe32(in, 12);
        double x = Double.longBitsToDouble(HostCallCodec.getLe64(in, 16));
        double y = Double.longBitsToDouble(HostCallCodec.getLe64(in, 24));
        double z = Double.longBitsToDouble(HostCallCodec.getLe64(in, 32));
        float yaw = Float.intBitsToFloat(HostCallCodec.getLe32(in, 40));
        float pitch = Float.intBitsToFloat(HostCallCodec.getLe32(in, 44));
        boolean hasExplicitVel = (inLen == HostCallCodec.ENTITY_TP_VEL_REQ_BYTES);
        double vx = hasExplicitVel ? Double.longBitsToDouble(HostCallCodec.getLe64(in, 48)) : 0.0;
        double vy = hasExplicitVel ? Double.longBitsToDouble(HostCallCodec.getLe64(in, 56)) : 0.0;
        double vz = hasExplicitVel ? Double.longBitsToDouble(HostCallCodec.getLe64(in, 64)) : 0.0;
        if (entityBits == 0L
            || !isValidWorldCoord(x, y, z) || !Float.isFinite(yaw) || !Float.isFinite(pitch)) {
            return 8;
        }
        if (hasExplicitVel) {
            if (flags != 0 || !Double.isFinite(vx) || !Double.isFinite(vy) || !Double.isFinite(vz)) {
                return 8;
            }
        } else if ((flags & ~HostCallCodec.ENTITY_TP_FLAGS_MASK) != 0) {
            return 8;
        }
        Entity entity = ad.resolveTargetEntity(srv, entityBits, (int) entityBits);
        if (entity == null || entity.isRemoved() || entity instanceof Player
            || !(entity.level() instanceof ServerLevel src)) {
            return 8;
        }
        ServerLevel dst = ad.levelForDim(dim);
        if (dst == null || !dst.getWorldBorder().isWithinBounds(x, z)) return 8;
        if (!entity.canTeleport(src, dst)) return 8;
        if (Mc264PlayerOps.shouldCancelEntityTeleport(
            entity, com.marrow.hostcore.HostCoreRuntime.TELEPORT_CAUSE_MOD, x, y, z)) {
            return 8;
        }
        Vec3 vel = resolveTeleportVelocity(hasExplicitVel, flags, entity.getDeltaMovement(), vx, vy, vz);
        if (vel == null) return 8;
        float clampedPitch = Math.clamp(pitch, -90.0f, 90.0f);
        TeleportTransition transition = new TeleportTransition(
            dst, new Vec3(x, y, z), vel, yaw, clampedPitch, TeleportTransition.DO_NOTHING);
        Entity result = entity.teleport(transition);
        if (result == null || result.isRemoved()) return 8;
        finishEntityTeleport(ad, result, hasExplicitVel);
        HostCallCodec.putLe64(out, 0, Mc264Adapter.liveEntityId(result.getId()));
        return 8;
    }
}
