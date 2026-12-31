package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.Xxh64;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.world.attribute.EnvironmentAttributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Mirror;
import net.minecraft.world.level.block.Rotation;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.ValueInput;

/**
 * Common/dedicated-server-safe handler for {@code HostCallCodec} opcodes {@code 123..129}:
 * {@code BlockEntity} binary NBT snapshot/restore (up to 2 MiB, chunked, fail-closed on
 * {@code onlyOpCanSetNbt()}), {@code block_can_survive} (with {@code WATER_EVAPORATES}),
 * {@code block_state_transform}, {@code block_update_shape}, synchronous {@code roll_block_loot},
 * and per-item {@link Enchantment} exclusion filters.
 *
 * <p>Imports zero {@code net.minecraft.client.*} classes and triggers zero Minecraft
 * {@code <clinit>} in {@link #reset()}.
 */
public final class Mc264BlockEntityNbt {
    private static final int NBT_MAX_DEPTH = 64;
    private static final int SYNC_CHUNK_MAX = 262_144;

    private record EnchantFilter(int flags, long[] sortedDenied) {
        boolean denies(long hash, int flagBit) {
            return (flags & flagBit) != 0 && Arrays.binarySearch(sortedDenied, hash) >= 0;
        }
    }

    private record EnchantIndex(Registry<Enchantment> reg, IdentityHashMap<Enchantment, Long> byInstance) {}

    private static final ConcurrentHashMap<Long, EnchantFilter> ENCHANT_FILTERS = new ConcurrentHashMap<>();
    private record ExtraEnchants(boolean primary, long[] sortedHashes) {
        boolean contains(long h) { return Arrays.binarySearch(sortedHashes, h) >= 0; }
    }
    private static final ConcurrentHashMap<Long, ExtraEnchants> EXTRA_ENCHANTS = new ConcurrentHashMap<>();
    private static volatile int extraEnchantCount;

    static void resetExtraSupportedEnchants() {
        EXTRA_ENCHANTS.clear();
        extraEnchantCount = 0;
    }

    static void registerExtraSupportedEnchants(long itemHash, String csv, boolean primary) {
        if (itemHash == 0L || csv == null || csv.isEmpty()) return;
        String[] parts = csv.split(",");
        long[] tmp = new long[parts.length];
        int n = 0;
        for (String p : parts) {
            String s = p.trim();
            if (!s.isEmpty()) {
                tmp[n++] = com.marrow.hostcore.Xxh64.hash(s);
            }
        }
        if (n == 0) return;
        long[] sorted = Arrays.copyOf(tmp, n);
        Arrays.sort(sorted);
        EXTRA_ENCHANTS.put(Long.valueOf(itemHash), new ExtraEnchants(primary, sorted));
        extraEnchantCount = EXTRA_ENCHANTS.size();
    }

    static boolean isExtraEnchantAllowedForTest(long itemHash, long enchHash, boolean requirePrimary) {
        ExtraEnchants ee = EXTRA_ENCHANTS.get(Long.valueOf(itemHash));
        return ee != null && (!requirePrimary || ee.primary()) && ee.contains(enchHash);
    }
    private static volatile int enchantFilterCount;
    private static volatile EnchantIndex cachedServerEnchantIndex;
    private static volatile EnchantIndex cachedClientEnchantIndex;
    private static final ConcurrentHashMap<ResourceKey<Enchantment>, Long> ENCHANT_KEY_HASH_CACHE =
        new ConcurrentHashMap<>();
    private static final int MAX_ENCHANT_KEY_HASH_CACHE = 16_384;

    // Server-thread-only chunked BE NBT read snapshot and write accumulator.
    private static long readSnapGen;
    private static byte[] readSnapBytes;
    private static int readSnapDim;
    private static int readSnapX;
    private static int readSnapY;
    private static int readSnapZ;
    private static int readSnapFlags;

    private static byte[] writeBuf;
    private static int writeOff;
    private static int writeTotal;
    private static int writeDim;
    private static int writeX;
    private static int writeY;
    private static int writeZ;
    private static int writeFlags;

    private Mc264BlockEntityNbt() {}

    private static final class BoundedByteArrayOutputStream extends ByteArrayOutputStream {
        private final int maxBytes;
        private boolean overflow;

        BoundedByteArrayOutputStream(int maxBytes) {
            super(256);
            this.maxBytes = maxBytes;
        }

        boolean overflowed() {
            return overflow;
        }

        @Override
        public synchronized void write(int b) {
            if (overflow || count >= maxBytes) {
                overflow = true;
                return;
            }
            super.write(b);
        }

        @Override
        public synchronized void write(byte[] b, int off, int len) {
            if (overflow || len > maxBytes - count) {
                overflow = true;
                return;
            }
            super.write(b, off, len);
        }
    }

    /** Clears cached chunked NBT buffers and per-item enchantment exclusion filters (thread-safe). */
    public static void reset() {
        ENCHANT_FILTERS.clear();
        enchantFilterCount = 0;
        cachedServerEnchantIndex = null;
        cachedClientEnchantIndex = null;
        ENCHANT_KEY_HASH_CACHE.clear();
        Mc264EnchantRules.reset();
        Mc264WeaponAmmoRules.reset();
        readSnapBytes = null;
        readSnapGen++;
        clearWriteBuf();
    }

    /** Clears cached client-side enchantment registry lookups on disconnect or world leave. */
    static void resetRemoteClient() {
        cachedClientEnchantIndex = null;
        ENCHANT_KEY_HASH_CACHE.clear();
        Mc264EnchantRules.resetRemoteClient();
        Mc264WeaponAmmoRules.resetRemoteClient();
    }

    /** Package-private test helper to seed the enchantment identity index without a live adapter. */
    static void setEnchantIndexForTest(Registry<Enchantment> reg, IdentityHashMap<Enchantment, Long> byInstance) {
        cachedServerEnchantIndex = byInstance != null ? new EnchantIndex(reg, byInstance) : null;
    }

    private static void clearWriteBuf() {
        writeBuf = null;
        writeOff = 0;
        writeTotal = 0;
    }

    /** Package-private test helper for inspecting active enchant filter count. */
    static int enchantFilterCountForTest() {
        return enchantFilterCount;
    }

    /** Package-private test helper to install a filter without a live registry. */
    static void setEnchantFilterForTest(long itemHash, int flags, long[] denied) {
        if (flags == 0 || denied == null || denied.length == 0) {
            ENCHANT_FILTERS.remove(Long.valueOf(itemHash));
        } else {
            long[] sorted = denied.clone();
            Arrays.sort(sorted);
            ENCHANT_FILTERS.put(Long.valueOf(itemHash), new EnchantFilter(flags, sorted));
        }
        enchantFilterCount = ENCHANT_FILTERS.size();
    }

    /** Package-private test helper to check whether a filter denies {@code (itemHash, enchHash, flagBit)}. */
    static boolean isEnchantDeniedForTest(long itemHash, long enchHash, int flagBit) {
        if (enchantFilterCount == 0) return false;
        EnchantFilter f = ENCHANT_FILTERS.get(Long.valueOf(itemHash));
        return f != null && f.denies(enchHash, flagBit);
    }

    static int handleHostCall(Mc264Adapter ad, int op, byte[] in, int inLen, byte[] out, int outCap) {
        return switch (op) {
            case HostCallCodec.HC_BLOCK_ENTITY_NBT_GET -> hcBeNbtGet(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_ENTITY_NBT_SET -> hcBeNbtSet(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_CAN_SURVIVE -> hcBlockCanSurvive(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_STATE_TRANSFORM -> hcBlockStateTransform(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_BLOCK_UPDATE_SHAPE -> hcBlockUpdateShape(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ROLL_BLOCK_LOOT -> hcRollBlockLoot(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ITEM_SET_ENCHANT_FILTER -> hcItemSetEnchantFilter(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENCHANTMENT_ALLOW_ITEMS -> Mc264EnchantRules.hcEnchantmentAllowItems(ad, in, inLen, out, outCap);
            case HostCallCodec.HC_ENCHANTMENT_ALLOW_PAIR -> Mc264EnchantRules.hcEnchantmentAllowPair(ad, in, inLen, out, outCap);
            default -> Mc264CollisionPolicy.handleHostCall(ad, op, in, inLen, out, outCap);
        };
    }

    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (outCap < 1) return HostCallCodec.HC_ERR_TOO_SMALL;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    private static int replyU32(byte[] out, int outCap, int val) {
        if (outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        HostCallCodec.putLe32(out, 0, val);
        return 4;
    }

    private static int replyNbtHdr(byte[] out, long totalOrErr, long gen) {
        HostCallCodec.putLe64(out, 0, totalOrErr);
        HostCallCodec.putLe64(out, 8, gen);
        return 16;
    }

    /**
     * Returns {@code be.getUpdateTag(registries)} for {@link HostCallCodec#BE_NBT_CLIENT_VIEW},
     * or {@code null} when empty or when {@code be} is a {@code CommandBlockEntity} / carries a
     * {@code Command} tag so operator-only command text is never exposed.
     */
    static CompoundTag extractClientViewTag(BlockEntity be, net.minecraft.core.HolderGetter.Provider registries) {
        if (be == null || be instanceof net.minecraft.world.level.block.entity.CommandBlockEntity) {
            return null;
        }
        CompoundTag tag = be.getUpdateTag(registries);
        if (tag == null || tag.isEmpty() || tag.contains("Command")) {
            return null;
        }
        return tag;
    }

    // in: dim:i32@0, x:i32@4, y:i32@8, z:i32@12, flags:u32@16, offset:u32@20, want:u32@24, pad:u32@28, gen:u64@32 (40 B)
    private static int hcBeNbtGet(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 40) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 16) return HostCallCodec.HC_ERR_TOO_SMALL;
        if (ad == null) return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
        MinecraftServer srv = ad.server();
        boolean inStaged = Mc264StagedChunkGen.active() != null;
        if (srv == null || (!srv.isSameThread() && !inStaged)) {
            return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
        }
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int flags = HostCallCodec.getLe32(in, 16);
        int offset = HostCallCodec.getLe32(in, 20);
        int want = HostCallCodec.getLe32(in, 24);
        long reqGen = HostCallCodec.getLe64(in, 32);
        if (!HostCallCodec.isValidBeNbtReadFlags(flags) || offset < 0 || want < 0) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        int maxCopy = Math.min(Math.min(want, SYNC_CHUNK_MAX), outCap - 16);
        if (offset == 0) {
            readSnapBytes = null;
            ServerLevel lvl = Mc264StagedChunkGen.resolveLevel(ad, dim);
            if (lvl == null) return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
            BlockPos pos = new BlockPos(x, y, z);
            if (!lvl.isInValidBounds(pos)) {
                return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
            }
            net.minecraft.world.level.chunk.ChunkAccess ca =
                Mc264StagedChunkGen.resolveReadableChunk(ad, lvl, x >> 4, z >> 4);
            if (ca == null) {
                return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
            }
            BlockEntity be = Mc264StagedChunkGen.getOrCreateBlockEntity(ca, pos);
            if (be == null) return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
            boolean clientView = flags == HostCallCodec.BE_NBT_CLIENT_VIEW;
            if (!clientView && be.getType().onlyOpCanSetNbt() && (flags & HostCallCodec.BE_NBT_ALLOW_OPERATOR) == 0) {
                return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
            }
            CompoundTag tag;
            try {
                if (clientView) {
                    tag = extractClientViewTag(be, lvl.registryAccess());
                    if (tag == null) {
                        return replyNbtHdr(out, 0L, 0L);
                    }
                } else {
                    tag = (flags & HostCallCodec.BE_NBT_INCLUDE_COMPONENTS) != 0
                        ? be.saveWithoutMetadata(lvl.registryAccess())
                        : be.saveCustomOnly(lvl.registryAccess());
                }
            } catch (RuntimeException e) {
                return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
            }
            BoundedByteArrayOutputStream baos = new BoundedByteArrayOutputStream(HostCallCodec.BE_NBT_MAX_BYTES);
            try (DataOutputStream dos = new DataOutputStream(baos)) {
                NbtIo.write(tag, dos);
            } catch (IOException | RuntimeException e) {
                return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_UNAVAILABLE, 0L);
            }
            if (baos.overflowed()) {
                return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_TOO_LARGE, 0L);
            }
            byte[] encoded = baos.toByteArray();
            long gen = ++readSnapGen;
            if (gen == 0L) gen = ++readSnapGen;
            int n = Math.min(maxCopy, encoded.length);
            if (n < encoded.length && maxCopy > 0) {
                readSnapBytes = encoded;
                readSnapDim = dim;
                readSnapX = x;
                readSnapY = y;
                readSnapZ = z;
                readSnapFlags = flags;
            }
            replyNbtHdr(out, encoded.length, gen);
            if (n > 0) {
                System.arraycopy(encoded, 0, out, 16, n);
            }
            return 16 + n;
        }
        byte[] snap = readSnapBytes;
        if (snap == null || reqGen != readSnapGen
            || dim != readSnapDim || x != readSnapX || y != readSnapY || z != readSnapZ || flags != readSnapFlags) {
            return replyNbtHdr(out, HostCallCodec.BE_NBT_ERR_CHANGED, 0L);
        }
        if (offset >= snap.length) {
            readSnapBytes = null;
            return replyNbtHdr(out, snap.length, readSnapGen);
        }
        int n = Math.min(maxCopy, snap.length - offset);
        replyNbtHdr(out, snap.length, readSnapGen);
        if (n > 0) {
            System.arraycopy(snap, offset, out, 16, n);
        }
        if (offset + n >= snap.length) {
            readSnapBytes = null;
        }
        return 16 + n;
    }

    // in: dim:i32@0, x:i32@4, y:i32@8, z:i32@12, flags:u32@16, offset:u32@20, total:u32@24, bytes... (28 + chunk B)
    private static int hcBeNbtSet(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 28) return HostCallCodec.HC_ERR_BAD_ARG;
        if (ad == null) return replyBool(out, outCap, false);
        MinecraftServer srv = ad.server();
        boolean inStaged = Mc264StagedChunkGen.active() != null;
        if (srv == null || (!srv.isSameThread() && !inStaged)) return replyBool(out, outCap, false);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int flags = HostCallCodec.getLe32(in, 16);
        int offset = HostCallCodec.getLe32(in, 20);
        int total = HostCallCodec.getLe32(in, 24);
        int chunk = inLen - 28;
        if ((flags & ~HostCallCodec.BE_NBT_FLAGS_MASK) != 0
            || total <= 0 || total > HostCallCodec.BE_NBT_MAX_BYTES
            || offset < 0 || chunk <= 0 || chunk > SYNC_CHUNK_MAX || offset > total - chunk) {
            clearWriteBuf();
            return replyBool(out, outCap, false);
        }
        byte[] payload;
        if (offset == 0 && chunk == total) {
            clearWriteBuf();
            payload = Arrays.copyOfRange(in, 28, inLen);
        } else {
            if (offset == 0) {
                writeBuf = new byte[total];
                writeOff = 0;
                writeTotal = total;
                writeDim = dim;
                writeX = x;
                writeY = y;
                writeZ = z;
                writeFlags = flags;
            } else if (writeBuf == null || offset != writeOff || total != writeTotal
                || dim != writeDim || x != writeX || y != writeY || z != writeZ || flags != writeFlags) {
                clearWriteBuf();
                return replyBool(out, outCap, false);
            }
            System.arraycopy(in, 28, writeBuf, offset, chunk);
            writeOff = offset + chunk;
            if (writeOff < total) {
                return replyBool(out, outCap, true);
            }
            payload = writeBuf;
            clearWriteBuf();
        }
        ServerLevel lvl = Mc264StagedChunkGen.resolveLevel(ad, dim);
        if (lvl == null) return replyBool(out, outCap, false);
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) {
            return replyBool(out, outCap, false);
        }
        boolean inChunkGen = Mc264StagedChunkGen.isInChunkGen(ad);
        net.minecraft.world.level.chunk.ChunkAccess ca = inStaged
            ? Mc264StagedChunkGen.resolveWritableChunk(ad, lvl, x >> 4, z >> 4)
            : Mc264StagedChunkGen.resolveReadableChunk(ad, lvl, x >> 4, z >> 4);
        if (ca == null) {
            return replyBool(out, outCap, false);
        }
        BlockEntity be = Mc264StagedChunkGen.getOrCreateBlockEntity(ca, pos);
        if (be == null) return replyBool(out, outCap, false);
        if (be.getType().onlyOpCanSetNbt() && (flags & HostCallCodec.BE_NBT_ALLOW_OPERATOR) == 0) {
            return replyBool(out, outCap, false);
        }
        CompoundTag tag;
        try (DataInputStream dis = new DataInputStream(new ByteArrayInputStream(payload))) {
            tag = NbtIo.read(dis, new NbtAccounter(HostCallCodec.BE_NBT_MAX_BYTES, NBT_MAX_DEPTH));
        } catch (IOException | RuntimeException e) {
            return replyBool(out, outCap, false);
        }
        if (tag == null) return replyBool(out, outCap, false);
        Optional<String> idOpt = tag.getString("id");
        if (idOpt.isPresent() && !idOpt.get().isEmpty()) {
            Identifier expected = BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(be.getType());
            Identifier parsed = Identifier.tryParse(idOpt.get());
            if (expected == null || parsed == null || !expected.equals(parsed)) {
                return replyBool(out, outCap, false);
            }
        }
        tag.remove("id");
        tag.remove("x");
        tag.remove("y");
        tag.remove("z");
        try {
            ValueInput vi = TagValueInput.create(ProblemReporter.DISCARDING, lvl.registryAccess(), tag);
            if ((flags & HostCallCodec.BE_NBT_INCLUDE_COMPONENTS) != 0) {
                be.loadWithComponents(vi);
            } else {
                be.loadCustomOnly(vi);
            }
            if (inChunkGen) {
                ca.markUnsaved();
                if (ca instanceof net.minecraft.world.level.chunk.LevelChunk && srv.isSameThread()) {
                    Mc264Adapter.onBlockEntityChanged(lvl, pos, be.getBlockState());
                }
            } else {
                be.setChanged();
                BlockState state = ca.getBlockState(pos);
                lvl.sendBlockUpdated(pos, state, state, Block.UPDATE_ALL);
            }
            return replyBool(out, outCap, true);
        } catch (RuntimeException e) {
            return replyBool(out, outCap, false);
        }
    }

    // in: dim:i32@0, x:i32@4, y:i32@8, z:i32@12, state_id:u32@16 (20 B)
    private static int hcBlockCanSurvive(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (ad == null) return replyU32(out, outCap, 0);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        Level level = Mc264BlockOps.resolveLevelForCurrentThread(ad, dim);
        if (level == null) return replyU32(out, outCap, 0);
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isInValidBounds(pos)) return replyU32(out, outCap, 0);
        BlockState state = resolveStateByIdStrict(stateId);
        if (state == null) return replyU32(out, outCap, 0);
        int mask = HostCallCodec.BLOCK_CHECK_IN_BOUNDS;
        try {
            if (Boolean.TRUE.equals(level.environmentAttributes().getValue(EnvironmentAttributes.WATER_EVAPORATES, pos))) {
                mask |= HostCallCodec.BLOCK_CHECK_WATER_EVAPORATES;
            }
        } catch (RuntimeException ignored) {
            // Leave WATER_EVAPORATES clear if the level has no environment attribute reader yet.
        }
        if (level.hasChunk(x >> 4, z >> 4)) {
            mask |= HostCallCodec.BLOCK_CHECK_LOADED;
            try {
                if (state.canSurvive(level, pos)) {
                    mask |= HostCallCodec.BLOCK_CHECK_CAN_SURVIVE;
                }
            } catch (RuntimeException ignored) {
                // Fail closed: leave CAN_SURVIVE clear.
            }
        }
        return replyU32(out, outCap, mask);
    }

    // in: state_id:u32@0, rotation:u8@4, mirror:u8@5, pad:u16@6 (8 B)
    private static int hcBlockStateTransform(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 8) return HostCallCodec.HC_ERR_BAD_ARG;
        int stateId = HostCallCodec.getLe32(in, 0);
        int rotIdx = in[4] & 0xFF;
        int mirIdx = in[5] & 0xFF;
        if (rotIdx > 3 || mirIdx > 2) return replyU32(out, outCap, 0);
        BlockState state = resolveStateByIdStrict(stateId);
        if (state == null) return replyU32(out, outCap, 0);
        Mirror mirror = switch (mirIdx) {
            case 1 -> Mirror.LEFT_RIGHT;
            case 2 -> Mirror.FRONT_BACK;
            default -> Mirror.NONE;
        };
        Rotation rotation = switch (rotIdx) {
            case 1 -> Rotation.CLOCKWISE_90;
            case 2 -> Rotation.CLOCKWISE_180;
            case 3 -> Rotation.COUNTERCLOCKWISE_90;
            default -> Rotation.NONE;
        };
        BlockState transformed = state.mirror(mirror).rotate(rotation);
        return replyU32(out, outCap, Block.getId(transformed));
    }

    // in: dim:i32@0, x:i32@4, y:i32@8, z:i32@12, state_id:u32@16 (20 B)
    private static int hcBlockUpdateShape(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 20) return HostCallCodec.HC_ERR_BAD_ARG;
        if (ad == null) return replyU32(out, outCap, 0);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        Level level = Mc264BlockOps.resolveLevelForCurrentThread(ad, dim);
        if (level == null) return replyU32(out, outCap, 0);
        BlockPos pos = new BlockPos(x, y, z);
        if (!level.isInValidBounds(pos) || !level.hasChunk(x >> 4, z >> 4)) {
            return replyU32(out, outCap, 0);
        }
        BlockState state = resolveStateByIdStrict(stateId);
        if (state == null) return replyU32(out, outCap, 0);
        BlockState updated = Block.updateFromNeighbourShapes(state, level, pos);
        return replyU32(out, outCap, updated != null ? Block.getId(updated) : 0);
    }

    /**
     * Reconstructs the snapshotted tool stack for {@code roll_block_loot}.
     *
     * <p>Returns {@link ItemStack#EMPTY} when no tool was supplied (or {@code toolHash} resolves to
     * nothing/air with {@link ComponentInternBridge#META_ID_EMPTY}), a synthetic netherite pickaxe
     * when {@code toolHash == 0 && forceSilk}, a fresh copy of the reconstructed stack on success,
     * or {@code null} when a non-empty component patch cannot be reconstructed (never falling back
     * to a plain unpatched tool).
     */
    static ItemStack resolveRollLootTool(Mc264Adapter ad, long toolHash, int toolMeta, boolean forceSilk) {
        if (toolHash != 0L) {
            Item toolItem = ad.resolveItemByHash(toolHash);
            if (toolItem == null || toolItem == Items.AIR) {
                return toolMeta == ComponentInternBridge.META_ID_EMPTY ? ItemStack.EMPTY : null;
            }
            ItemStack built = ad.buildItemStack(toolItem, toolHash, 1, toolMeta, "ROLL_LOOT_TOOL");
            if (built == null || built.isEmpty()) {
                return null;
            }
            return built.copy();
        }
        return forceSilk ? new ItemStack(Items.NETHERITE_PICKAXE) : ItemStack.EMPTY;
    }

    // in: dim@0, x@4, y@8, z@12, state_id@16, player_id@20, tool_hash@24, tool_meta@32, flags@36, want@40 (44 B)
    private static int hcRollBlockLoot(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 44) return HostCallCodec.HC_ERR_BAD_ARG;
        if (outCap < 4) return HostCallCodec.HC_ERR_TOO_SMALL;
        int flags = HostCallCodec.getLe32(in, 36);
        int refused = (flags & HostCallCodec.ROLL_LOOT_CHECKED) != 0 ? HostCallCodec.ROLL_LOOT_REFUSED : 0;
        if (ad == null) return replyU32(out, outCap, refused);
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return replyU32(out, outCap, refused);
        int dim = HostCallCodec.getLe32(in, 0);
        int x = HostCallCodec.getLe32(in, 4);
        int y = HostCallCodec.getLe32(in, 8);
        int z = HostCallCodec.getLe32(in, 12);
        int stateId = HostCallCodec.getLe32(in, 16);
        int playerId = HostCallCodec.getLe32(in, 20);
        long toolHash = HostCallCodec.getLe64(in, 24);
        int toolMeta = HostCallCodec.getLe32(in, 32);
        int want = HostCallCodec.getLe32(in, 40);
        if ((flags & ~HostCallCodec.ROLL_LOOT_FLAGS_MASK) != 0
            || toolMeta == ComponentInternBridge.META_ID_INVALID
            || want <= 0) {
            return replyU32(out, outCap, refused);
        }
        ServerLevel lvl = ad.levelForDim(dim);
        if (lvl == null) return replyU32(out, outCap, refused);
        if ((flags & HostCallCodec.ROLL_LOOT_IGNORE_GAMERULE) == 0
            && !Boolean.TRUE.equals(lvl.getGameRules().get(GameRules.BLOCK_DROPS))) {
            return replyU32(out, outCap, 0);
        }
        BlockPos pos = new BlockPos(x, y, z);
        if (!lvl.isInValidBounds(pos)) return replyU32(out, outCap, refused);
        boolean includeBe = (flags & HostCallCodec.ROLL_LOOT_INCLUDE_BE) != 0;
        if ((stateId == 0 || includeBe) && !lvl.hasChunk(x >> 4, z >> 4)) {
            return replyU32(out, outCap, refused);
        }
        BlockState state = stateId == 0 ? lvl.getBlockState(pos) : resolveStateByIdStrict(stateId);
        if (state == null) return replyU32(out, outCap, refused);
        if (state.isAir()) return replyU32(out, outCap, 0);

        boolean forceSilk = (flags & HostCallCodec.ROLL_LOOT_FORCE_SILK_TOUCH) != 0;
        ItemStack tool = resolveRollLootTool(ad, toolHash, toolMeta, forceSilk);
        if (tool == null) return replyU32(out, outCap, refused);
        if (forceSilk && !tool.isEmpty()) {
            Optional<Registry<Enchantment>> enchReg = lvl.registryAccess().lookup(Registries.ENCHANTMENT);
            if (enchReg.isPresent()) {
                Optional<Holder.Reference<Enchantment>> silk = enchReg.get().get(Enchantments.SILK_TOUCH);
                if (silk.isPresent()) {
                    tool.enchant(silk.get(), 1);
                }
            }
        }
        ServerPlayer player = playerId != 0 ? Mc264BlockOps.findServerPlayer(srv, playerId) : null;
        BlockEntity be = includeBe ? lvl.getBlockEntity(pos) : null;
        List<ItemStack> drops = Block.getDrops(state, lvl, pos, be, player, tool);
        int maxSlots = Math.min(Math.min(want, HostCallCodec.LOOT_MAX_STACKS), (outCap - 4) / 16);
        int written = 0;
        for (int i = 0; i < drops.size() && written < maxSlots; i++) {
            ItemStack s = drops.get(i);
            if (s == null || s.isEmpty()) continue;
            Identifier ik = BuiltInRegistries.ITEM.getKey(s.getItem());
            if (ik == null) continue;
            long ih = Xxh64.hash(ik.toString());
            int metaId = s.getComponentsPatch().isEmpty()
                ? ComponentInternBridge.META_ID_EMPTY
                : ad.internItemStackMeta(s);
            int off = 4 + written * 16;
            HostCallCodec.putLe64(out, off, ih);
            HostCallCodec.putLe32(out, off + 8, s.getCount());
            HostCallCodec.putLe32(out, off + 12, metaId);
            written++;
        }
        HostCallCodec.putLe32(out, 0, written);
        return 4 + written * 16;
    }

    // in: item_hash:u64@0, flags:u32@8, count:u32@12, hashes[count]*8@16
    private static int hcItemSetEnchantFilter(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 16 || ((inLen - 16) & 7) != 0) return HostCallCodec.HC_ERR_BAD_ARG;
        if (ad == null) return replyBool(out, outCap, false);
        MinecraftServer srv = ad.server();
        if (srv == null || !srv.isSameThread()) return replyBool(out, outCap, false);
        long itemHash = HostCallCodec.getLe64(in, 0);
        int flags = HostCallCodec.getLe32(in, 8);
        int count = HostCallCodec.getLe32(in, 12);
        if (itemHash == 0L || (flags & ~HostCallCodec.ENCH_DENY_FLAGS_MASK) != 0
            || count < 0 || count > HostCallCodec.ENCH_FILTER_MAX_HASHES
            || 16 + count * 8 != inLen) {
            return HostCallCodec.HC_ERR_BAD_ARG;
        }
        Item item = ad.resolveItemByHash(itemHash);
        if (!(item instanceof MarrowItem) && !(item instanceof MarrowBlockItem)
            && !(item instanceof MarrowRangedItems.HashedMarrowItem)) {
            return replyBool(out, outCap, false);
        }
        if (flags == 0 || count == 0) {
            ENCHANT_FILTERS.remove(Long.valueOf(itemHash));
            enchantFilterCount = ENCHANT_FILTERS.size();
            return replyBool(out, outCap, true);
        }
        long[] denied = new long[count];
        for (int i = 0; i < count; i++) {
            long h = HostCallCodec.getLe64(in, 16 + i * 8);
            if (h == 0L) return HostCallCodec.HC_ERR_BAD_ARG;
            denied[i] = h;
        }
        Arrays.sort(denied);
        ENCHANT_FILTERS.put(Long.valueOf(itemHash), new EnchantFilter(flags, denied));
        enchantFilterCount = ENCHANT_FILTERS.size();
        return replyBool(out, outCap, true);
    }

    private static BlockState resolveStateByIdStrict(int stateId) {
        if (stateId < 0 || stateId >= Block.BLOCK_STATE_REGISTRY.size()) {
            return null;
        }
        return Block.BLOCK_STATE_REGISTRY.byId(stateId);
    }

    // -------------------------------------------------------------------------
    // Enchantment hooks (1 volatile load when no filter is registered)
    // -------------------------------------------------------------------------

    /** {@code HEAD_VETO} on {@code Enchantment.isPrimaryItem(ItemStack)}. */
    public static boolean shouldDenyPrimaryEnchant(Enchantment ench, ItemStack stack) {
        return shouldDenyEnchant(ench, stack, HostCallCodec.ENCH_DENY_PRIMARY);
    }

    /** {@code HEAD_VETO} on {@code Enchantment.isSupportedItem(ItemStack)} and {@code canEnchant(ItemStack)}. */
    public static boolean shouldDenySupportedEnchant(Enchantment ench, ItemStack stack) {
        return shouldDenyEnchant(ench, stack, HostCallCodec.ENCH_DENY_SUPPORTED);
    }

    /**
     * {@code TAIL_FILTER_RETURN} on {@code Enchantment.isPrimaryItem(ItemStack)} for {@code MIT2}
     * extra enchants and runtime {@code WorldWrite.enchantment_allow_items} rules.
     * Explicit {@code item_set_enchant_filter} denies always win.
     */
    public static boolean filterAllowPrimaryEnchant(boolean orig, Enchantment ench, ItemStack stack) {
        boolean hasRuntime = Mc264EnchantRules.hasAnyItemRules();
        if (!hasRuntime && extraEnchantCount == 0) return orig;
        if (ench == null || stack == null || stack.isEmpty()) return orig;
        if (orig) {
            // Vanilla isPrimaryItem calls the hooked isSupportedItem and treats an empty
            // definition.primaryItems as equal to supportedItems (for example minecraft:looting).
            // Do not leak a runtime SUPPORTED-only rule into isPrimaryItem when vanilla did not
            // already support the stack.
            if (!hasRuntime || stack.is(ench.getSupportedItems())) {
                return true;
            }
            if (shouldDenyEnchant(ench, stack, HostCallCodec.ENCH_DENY_PRIMARY)) {
                return false;
            }
            if (extraEnchantCount != 0 && isExtraEnchantAllowed(ench, stack, true)) {
                return true;
            }
            if (Mc264EnchantRules.isItemAllowed(ench, stack, HostCallCodec.ENCHANT_ALLOW_PRIMARY)) {
                return true;
            }
            return extraEnchantCount != 0 && isExtraEnchantAllowed(ench, stack, false)
                && !Mc264EnchantRules.isItemAllowed(ench, stack, HostCallCodec.ENCHANT_ALLOW_SUPPORTED);
        }
        if (shouldDenyEnchant(ench, stack, HostCallCodec.ENCH_DENY_PRIMARY)) return false;
        return (extraEnchantCount != 0 && isExtraEnchantAllowed(ench, stack, true))
            || (hasRuntime && Mc264EnchantRules.isItemAllowed(ench, stack, HostCallCodec.ENCHANT_ALLOW_PRIMARY));
    }

    /**
     * {@code TAIL_FILTER_RETURN} on {@code Enchantment.isSupportedItem} and {@code canEnchant} for
     * {@code MIT2} extra enchants and runtime {@code WorldWrite.enchantment_allow_items} rules.
     * Explicit {@code item_set_enchant_filter} denies always win.
     */
    public static boolean filterAllowSupportedEnchant(boolean orig, Enchantment ench, ItemStack stack) {
        if (orig) return true;
        boolean hasRuntime = Mc264EnchantRules.hasAnyItemRules();
        if (!hasRuntime && extraEnchantCount == 0) return false;
        if (ench == null || stack == null || stack.isEmpty()) return false;
        if (shouldDenyEnchant(ench, stack, HostCallCodec.ENCH_DENY_SUPPORTED)) return false;
        return (extraEnchantCount != 0 && isExtraEnchantAllowed(ench, stack, false))
            || (hasRuntime && Mc264EnchantRules.isItemAllowed(ench, stack, HostCallCodec.ENCHANT_ALLOW_SUPPORTED));
    }

    /**
     * {@code TAIL_FILTER_RETURN} on {@code Enchantment.areCompatible(Holder, Holder)} for runtime
     * {@code WorldWrite.enchantment_allow_pair} and {@code WorldWrite.enchantment_deny_pair} rules.
     * Deny rules from any active mod slot win over both vanilla compatibility and allow rules.
     * Identical enchantments stay incompatible.
     */
    public static boolean filterAreCompatible(boolean orig, Holder<Enchantment> a, Holder<Enchantment> b) {
        if (!Mc264EnchantRules.hasAnyPairRules()) return orig;
        if (orig && !Mc264EnchantRules.hasAnyDenyPairRules()) return true;
        if (a == null || b == null) return orig;
        if (a.equals(b)) return false;
        long ha = resolveEnchantmentHolderHash(a);
        if (ha == 0L) return orig;
        long hb = resolveEnchantmentHolderHash(b);
        if (hb == 0L || ha == hb) return orig;
        return Mc264EnchantRules.filterPairCompatible(orig, ha, hb);
    }

    /**
     * {@code redirectInvoke} on {@code EnchantmentHelper.selectEnchantment} inside
     * {@code EnchantmentMenu.getEnchantmentList} (server-side {@code access.execute} only).
     * Filters out enchantments denied for {@code ENCHANT_SOURCE_TABLE} before the roll (including
     * {@code minecraft:book}) so offers, clues, and results agree, without affecting loot or mob
     * equipment rolls. Single {@code volatile boolean} read when inactive.
     */
    public static java.util.List<net.minecraft.world.item.enchantment.EnchantmentInstance> selectTableEnchantments(
        net.minecraft.util.RandomSource random,
        ItemStack stack,
        int cost,
        java.util.stream.Stream<Holder<Enchantment>> source
    ) {
        if (!Mc264EnchantRules.hasAnyTableDenyRules() || source == null) {
            return net.minecraft.world.item.enchantment.EnchantmentHelper.selectEnchantment(random, stack, cost, source);
        }
        java.util.stream.Stream<Holder<Enchantment>> filtered = source.filter(h -> {
            long eh = resolveEnchantmentHolderHash(h);
            return eh == 0L || !Mc264EnchantRules.isEnchantmentDenied(
                eh, com.marrow.hostcore.ServerPolicyCodec.ENCHANT_SOURCE_TABLE);
        });
        return net.minecraft.world.item.enchantment.EnchantmentHelper.selectEnchantment(random, stack, cost, filtered);
    }

    private static boolean isExtraEnchantAllowed(Enchantment ench, ItemStack stack, boolean requirePrimary) {
        if (ench == null || stack == null || stack.isEmpty()) return false;
        Item item = stack.getItem();
        long itemHash;
        if (item instanceof MarrowItem mi) itemHash = mi.itemHash();
        else if (item instanceof MarrowBlockItem mbi) itemHash = mbi.itemHash();
        else if (item instanceof MarrowRangedItems.HashedMarrowItem hm) itemHash = hm.marrowItemHash();
        else return false;
        ExtraEnchants ee = EXTRA_ENCHANTS.get(Long.valueOf(itemHash));
        if (ee == null || (requirePrimary && !ee.primary())) return false;
        long eh = resolveEnchantmentHash(ench);
        return eh != 0L && ee.contains(eh);
    }

    private static boolean shouldDenyEnchant(Enchantment ench, ItemStack stack, int flagBit) {
        if (enchantFilterCount == 0 || ench == null || stack == null || stack.isEmpty()) {
            return false;
        }
        Item item = stack.getItem();
        long itemHash;
        if (item instanceof MarrowItem mi) {
            itemHash = mi.itemHash();
        } else if (item instanceof MarrowBlockItem mbi) {
            itemHash = mbi.itemHash();
        } else if (item instanceof MarrowRangedItems.HashedMarrowItem hm) {
            itemHash = hm.marrowItemHash();
        } else {
            return false;
        }
        EnchantFilter filter = ENCHANT_FILTERS.get(Long.valueOf(itemHash));
        if (filter == null || (filter.flags() & flagBit) == 0) {
            return false;
        }
        long enchHash = resolveEnchantmentHash(ench);
        return enchHash != 0L && filter.denies(enchHash, flagBit);
    }

    static long resolveEnchantmentHolderHash(Holder<Enchantment> holder) {
        if (holder == null) return 0L;
        Optional<ResourceKey<Enchantment>> keyOpt = holder.unwrapKey();
        if (keyOpt.isPresent()) {
            ResourceKey<Enchantment> key = keyOpt.get();
            Long cached = ENCHANT_KEY_HASH_CACHE.get(key);
            if (cached != null) return cached.longValue();
            Identifier id = key.identifier();
            if (id == null) return 0L;
            long h = Xxh64.hash(id.toString());
            if (h != 0L && ENCHANT_KEY_HASH_CACHE.size() < MAX_ENCHANT_KEY_HASH_CACHE) {
                ENCHANT_KEY_HASH_CACHE.putIfAbsent(key, Long.valueOf(h));
            }
            return h;
        }
        return resolveEnchantmentHash(holder.value());
    }

    static long resolveEnchantmentHash(Enchantment ench) {
        if (ench == null) return 0L;
        EnchantIndex srvIdx = cachedServerEnchantIndex;
        if (srvIdx != null) {
            Long hit = srvIdx.byInstance().get(ench);
            if (hit != null) return hit.longValue();
        }
        EnchantIndex cliIdx = cachedClientEnchantIndex;
        if (cliIdx != null) {
            Long hit = cliIdx.byInstance().get(ench);
            if (hit != null) return hit.longValue();
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) return 0L;
        MinecraftServer srv = ad.server();
        boolean preferClient = srv == null || (!srv.isSameThread() && Mc264BlockOps.isClientThread());
        if (preferClient) {
            long h = lookupAndCacheEnchant(ench, Mc264BlockOps.clientRegistryAccess(), true);
            if (h != 0L || srv == null) return h;
            return lookupAndCacheEnchant(ench, srv.registryAccess(), false);
        }
        return lookupAndCacheEnchant(ench, srv.registryAccess(), false);
    }

    private static long lookupAndCacheEnchant(Enchantment ench, RegistryAccess ra, boolean clientSlot) {
        if (ra == null) return 0L;
        Optional<Registry<Enchantment>> regOpt = ra.lookup(Registries.ENCHANTMENT);
        if (regOpt.isEmpty()) return 0L;
        Registry<Enchantment> reg = regOpt.get();
        EnchantIndex cur = clientSlot ? cachedClientEnchantIndex : cachedServerEnchantIndex;
        if (cur != null && cur.reg() == reg) {
            return 0L;
        }
        IdentityHashMap<Enchantment, Long> map = new IdentityHashMap<>();
        reg.listElements().forEach(ref -> {
            if (ref.isBound()) {
                map.put(ref.value(), Long.valueOf(Xxh64.hash(ref.key().identifier().toString())));
            }
        });
        EnchantIndex next = new EnchantIndex(reg, map);
        if (clientSlot) {
            cachedClientEnchantIndex = next;
        } else {
            cachedServerEnchantIndex = next;
        }
        Long found = map.get(ench);
        return found != null ? found.longValue() : 0L;
    }
}