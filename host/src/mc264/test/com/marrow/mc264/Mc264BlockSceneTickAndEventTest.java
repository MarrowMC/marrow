package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.mojang.serialization.Lifecycle;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.Difficulty;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.block.BellBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BellBlockEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.ChestBlockEntity;
import net.minecraft.world.level.block.entity.ConduitBlockEntity;
import net.minecraft.world.level.block.entity.DecoratedPotBlockEntity;
import net.minecraft.world.level.block.entity.EnderChestBlockEntity;
import net.minecraft.world.level.block.entity.ShulkerBoxBlockEntity;
import net.minecraft.world.level.block.entity.TheEndGatewayBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Tests for posed-scene client {@code BlockEntityTicker} ticking, {@link Mc264SceneLevel},
 * {@code SYNC_OP_BLOCK_SCENE_BLOCK_EVENT} ({@code 465}), and automatic
 * {@code MBS1_POSED_SPACE_BLOCK_EVENT} ({@code 28}) relay.
 */
public final class Mc264BlockSceneTickAndEventTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkNear(double expected, double actual, double eps, String msg) {
        checks++;
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static boolean upsertBlocks(int slot, int sceneId, int flags, int[][] blocks) {
        byte[] in = new byte[ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES
            + blocks.length * ClientVfxCodec.SCENE_BLOCK_BYTES];
        HostCallCodec.putLe32(in, 0, slot);
        HostCallCodec.putLe32(in, 4, sceneId);
        HostCallCodec.putLe32(in, 8, flags);
        HostCallCodec.putLe32(in, 12, blocks.length);
        HostCallCodec.putLe32(in, 16, 0);
        HostCallCodec.putLe32(in, 20, blocks.length);
        for (int i = 0; i < blocks.length; i++) {
            int o = ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES + i * ClientVfxCodec.SCENE_BLOCK_BYTES;
            int x = blocks[i][0], y = blocks[i][1], z = blocks[i][2], sid = blocks[i][3];
            in[o] = (byte) x; in[o + 1] = (byte) (x >>> 8);
            in[o + 2] = (byte) y; in[o + 3] = (byte) (y >>> 8);
            in[o + 4] = (byte) z; in[o + 5] = (byte) (z >>> 8);
            HostCallCodec.putLe32(in, o + 8, sid);
            HostCallCodec.putLe32(in, o + 12, 0xFFFFFFFF);
        }
        byte[] out = new byte[1];
        return Mc264BlockScene.handleSyncCallUncheckedThread(
            ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT, in, in.length, out, 1) == 1 && out[0] == 1;
    }

    private static byte[] encodeEventReq(int slot, int sceneId, int x, int y, int z, int b0, int b1) {
        byte[] in = new byte[ClientVfxCodec.BLOCK_SCENE_BE_EVENT_SYNC_BYTES];
        HostCallCodec.putLe32(in, 0, slot);
        HostCallCodec.putLe32(in, 4, sceneId);
        HostCallCodec.putLe32(in, 8, x);
        HostCallCodec.putLe32(in, 12, y);
        HostCallCodec.putLe32(in, 16, z);
        HostCallCodec.putLe32(in, 20, b0);
        HostCallCodec.putLe32(in, 24, b1);
        return in;
    }

    public static void main(String[] args) throws IOException {
        try {
            testPureWireAndValidation();

            ClassLoader cl = Mc264BlockSceneTickAndEventTest.class.getClassLoader();
            if (cl.getResource("org/slf4j/Logger.class") == null
                || cl.getResource("com/mojang/logging/LogUtils.class") == null
                || cl.getResource("com/mojang/util/UndashedUuid.class") == null) {
                System.out.println("[Mc264BlockSceneTickAndEventTest] PASS (" + checks
                    + " pure checks; runtime BE checks skipped on compile-only MARROW_MC264_CP)");
                return;
            }
            RuntimeBeTickChecks.run();
        } finally {
            Mc264BlockScene.reset();
            Mc264PosedSpaceRegistry.clearAll();
        }
        System.out.println("[Mc264BlockSceneTickAndEventTest] PASS (" + checks + " checks)");
    }

    private static void testPureWireAndValidation() {
        check(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT == 465, "SYNC_OP_BLOCK_SCENE_BLOCK_EVENT == 465");
        check(ClientVfxCodec.BLOCK_SCENE_BE_EVENT_SYNC_BYTES == 28, "BLOCK_SCENE_BE_EVENT_SYNC_BYTES == 28");
        check(ClientVfxCodec.BLOCK_SCENE_BE_MAX_TICKS_PER_TICK == 4096, "BLOCK_SCENE_BE_MAX_TICKS_PER_TICK == 4096");
        check(ClientVfxCodec.isClientSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT), "client sync op");
        check(!ClientVfxCodec.isCommonSyncOp(ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT), "not common sync op");

        check(HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT == 28, "MBS1_POSED_SPACE_BLOCK_EVENT == 28");
        check(HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT_BYTES == 40, "MBS1_POSED_SPACE_BLOCK_EVENT_BYTES == 40");
        check(HostCallCodec.MBS1_POSED_SPACE_BE_DATA == 29, "MBS1_POSED_SPACE_BE_DATA == 29");
        check(HostCallCodec.MBS1_POSED_SPACE_BE_DATA_HDR_BYTES == 36, "MBS1_POSED_SPACE_BE_DATA_HDR_BYTES == 36");
        check(HostCallCodec.MBS1_POSED_SPACE_BE_DATA_MAX_PER_TICK == 256, "MBS1_POSED_SPACE_BE_DATA_MAX_PER_TICK == 256");
        check(HostCallCodec.MBS1_POSED_SPACE_BE_DATA_MAX_BYTES_PER_TICK == 1024 * 1024,
            "MBS1_POSED_SPACE_BE_DATA_MAX_BYTES_PER_TICK == 1 MiB");

        byte[] sampleNbt = new byte[] { 10, 0, 0, 0 };
        byte[] beFrame = Mc264PosedSpaceRegistry.encodeMbs1BeData(3, 19, -42, 65, 1024, 7, sampleNbt);
        check(beFrame != null && beFrame.length == HostCallCodec.MBS1_POSED_SPACE_BE_DATA_HDR_BYTES + sampleNbt.length,
            "MBS1 BE data frame length");
        check(HostCallCodec.getLe32(beFrame, 0) == HostCallCodec.MBS1_MAGIC, "MBS1 BE data magic");
        check(HostCallCodec.getLe16(beFrame, 4) == HostCallCodec.MBS1_VERSION, "MBS1 BE data version");
        check(HostCallCodec.getLe16(beFrame, 6) == HostCallCodec.MBS1_POSED_SPACE_BE_DATA, "MBS1 BE data kind");
        int[] beDec = new int[6];
        byte[] decNbt = Mc264PosedSpaceRegistry.decodeMbs1BeData(beFrame, beDec);
        check(decNbt != null && java.util.Arrays.equals(decNbt, sampleNbt), "decodeMbs1BeData payload round-trip");
        check(beDec[0] == 3 && beDec[1] == 19, "decodeMbs1BeData slot/spaceId");
        check(beDec[2] == -42 && beDec[3] == 65 && beDec[4] == 1024 && beDec[5] == 7,
            "decodeMbs1BeData src pos and beTypeId");

        // Reject invalid MBS1 BE data encode/decode inputs.
        check(Mc264PosedSpaceRegistry.encodeMbs1BeData(-1, 19, 0, 0, 0, 1, sampleNbt) == null,
            "encodeMbs1BeData rejects negative slot");
        check(Mc264PosedSpaceRegistry.encodeMbs1BeData(1, 0, 0, 0, 0, 1, sampleNbt) == null,
            "encodeMbs1BeData rejects zero spaceId");
        check(Mc264PosedSpaceRegistry.encodeMbs1BeData(1, 19, 0, 0, 0, -1, sampleNbt) == null,
            "encodeMbs1BeData rejects negative beTypeId");
        check(Mc264PosedSpaceRegistry.encodeMbs1BeData(1, 19, 0, 0, 0, 1, new byte[0]) == null,
            "encodeMbs1BeData rejects empty nbt");
        check(Mc264PosedSpaceRegistry.encodeMbs1BeData(
            1, 19, 0, 0, 0, 1, new byte[ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES + 1]) == null,
            "encodeMbs1BeData rejects oversized nbt");
        check(Mc264PosedSpaceRegistry.decodeMbs1BeData(new byte[35], beDec) == null,
            "decodeMbs1BeData rejects short frame");
        byte[] truncatedBe = java.util.Arrays.copyOf(beFrame, beFrame.length - 1);
        check(Mc264PosedSpaceRegistry.decodeMbs1BeData(truncatedBe, beDec) == null,
            "decodeMbs1BeData rejects truncated payload");
        byte[] trailingBe = java.util.Arrays.copyOf(beFrame, beFrame.length + 1);
        check(Mc264PosedSpaceRegistry.decodeMbs1BeData(trailingBe, beDec) == null,
            "decodeMbs1BeData rejects trailing bytes");
        byte[] zeroNbtLen = java.util.Arrays.copyOf(beFrame, HostCallCodec.MBS1_POSED_SPACE_BE_DATA_HDR_BYTES);
        HostCallCodec.putLe32(zeroNbtLen, 32, 0);
        check(Mc264PosedSpaceRegistry.decodeMbs1BeData(zeroNbtLen, beDec) == null,
            "decodeMbs1BeData rejects nbtLen == 0");

        // Per-tick BE-data budgets enforce both frame-count and total-byte caps and reset cleanly.
        Mc264PosedSpaceRegistry.clearAll();
        check(!Mc264PosedSpaceRegistry.tryConsumeServerBeDataBudget(200, 0), "server BE budget rejects 0 bytes");
        check(!Mc264PosedSpaceRegistry.tryConsumeServerBeDataBudget(200, ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES + 1),
            "server BE budget rejects oversize bytes");
        check(!Mc264PosedSpaceRegistry.tryConsumeClientBeDataBudget(0), "client BE budget rejects 0 bytes");
        check(!Mc264PosedSpaceRegistry.tryConsumeClientBeDataBudget(ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES + 1),
            "client BE budget rejects oversize bytes");
        int beCap = HostCallCodec.MBS1_POSED_SPACE_BE_DATA_MAX_PER_TICK;
        for (int i = 0; i < beCap; i++) {
            check(Mc264PosedSpaceRegistry.tryConsumeServerBeDataBudget(200, 16), "server BE frame slot " + i);
            check(Mc264PosedSpaceRegistry.tryConsumeClientBeDataBudget(16), "client BE frame slot " + i);
        }
        check(!Mc264PosedSpaceRegistry.tryConsumeServerBeDataBudget(200, 16), "server BE frame cap exhausted");
        check(Mc264PosedSpaceRegistry.tryConsumeServerBeDataBudget(201, 16), "server BE frame cap resets next tick");
        check(!Mc264PosedSpaceRegistry.tryConsumeClientBeDataBudget(16), "client BE frame cap exhausted");
        Mc264PosedSpaceRegistry.beginClientBeDataTick();
        check(Mc264PosedSpaceRegistry.tryConsumeClientBeDataBudget(16), "client BE frame cap resets on tick");

        // Total byte budget cap (1 MiB/tick = 16 * 65536 B) and clearRemoteClient reset.
        Mc264PosedSpaceRegistry.clearAll();
        int maxSingle = ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES;
        int fullChunks = HostCallCodec.MBS1_POSED_SPACE_BE_DATA_MAX_BYTES_PER_TICK / maxSingle;
        for (int i = 0; i < fullChunks; i++) {
            check(Mc264PosedSpaceRegistry.tryConsumeServerBeDataBudget(300, maxSingle), "server BE byte chunk " + i);
            check(Mc264PosedSpaceRegistry.tryConsumeClientBeDataBudget(maxSingle), "client BE byte chunk " + i);
        }
        check(!Mc264PosedSpaceRegistry.tryConsumeServerBeDataBudget(300, 1), "server BE byte cap exhausted");
        check(!Mc264PosedSpaceRegistry.tryConsumeClientBeDataBudget(1), "client BE byte cap exhausted");
        Mc264PosedSpaceRegistry.clearRemoteClient();
        check(Mc264PosedSpaceRegistry.tryConsumeClientBeDataBudget(1), "clearRemoteClient resets client BE budget");

        // Server pending BE-data queue filters by srcDim/AABB/sceneId, deduplicates, and clears on reset/rewind.
        Mc264PosedSpaceRegistry.clearAll();
        int srvLinked = Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 50, 0, 2, 0,
            10, 64, 20, 15, 69, 25,
            10.0d, 64.0d, 20.0d, 0.0d, 70.0d, 0.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 10);
        int srvUnlinked = Mc264PosedSpaceRegistry.SERVER.upsert(
            1, 51, 0, 2, 0,
            30, 64, 20, 35, 69, 25,
            30.0d, 64.0d, 20.0d, 0.0d, 70.0d, 0.0d,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0);
        check(srvLinked == 50 && srvUnlinked == 51, "server posed spaces upserted");
        check(!Mc264PosedSpaceRegistry.noteServerBlockEntityPosForDim(0, 12, 65, 22, 1L),
            "wrong srcDim not queued");
        check(!Mc264PosedSpaceRegistry.noteServerBlockEntityPosForDim(2, 9, 65, 22, 2L),
            "out-of-AABB pos not queued");
        check(!Mc264PosedSpaceRegistry.noteServerBlockEntityPosForDim(2, 32, 65, 22, 3L),
            "sceneId == 0 space not queued");
        check(Mc264PosedSpaceRegistry.noteServerBlockEntityPosForDim(2, 12, 65, 22, 4L),
            "in-AABB scene-linked pos queued");
        check(!Mc264PosedSpaceRegistry.noteServerBlockEntityPosForDim(2, 12, 65, 22, 4L),
            "duplicate packed pos coalesced");
        check(Mc264PosedSpaceRegistry.pendingBeDataCountForTest() == 1, "pending count == 1 after dedup");
        Mc264PosedSpaceRegistry.RewindBackup rb = Mc264PosedSpaceRegistry.beginTimelineRewind();
        check(Mc264PosedSpaceRegistry.pendingBeDataCountForTest() == 0, "beginTimelineRewind clears pending BE queue");
        Mc264PosedSpaceRegistry.rollbackTimelineRewind(rb);
        Mc264PosedSpaceRegistry.clearAll();

        byte[] frame = Mc264PosedSpaceRegistry.encodeMbs1BlockEvent(3, 19, -42, 65, 1024, 512, 1, 4);
        check(frame.length == HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT_BYTES, "MBS1 frame length");
        check(HostCallCodec.getLe32(frame, 0) == HostCallCodec.MBS1_MAGIC, "MBS1 magic");
        check(HostCallCodec.getLe16(frame, 4) == HostCallCodec.MBS1_VERSION, "MBS1 version");
        check(HostCallCodec.getLe16(frame, 6) == HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT, "MBS1 kind");

        int[] decoded = new int[8];
        check(Mc264PosedSpaceRegistry.decodeMbs1BlockEvent(frame, decoded), "decodeMbs1BlockEvent ok");
        check(decoded[0] == 3 && decoded[1] == 19, "decoded slot/spaceId");
        check(decoded[2] == -42 && decoded[3] == 65 && decoded[4] == 1024, "decoded src pos");
        check(decoded[5] == 512 && decoded[6] == 1 && decoded[7] == 4, "decoded blockId/b0/b1");

        // Reject invalid MBS1 frames (short, negative slot, zero spaceId, negative blockId).
        check(!Mc264PosedSpaceRegistry.decodeMbs1BlockEvent(new byte[39], decoded), "short MBS1 rejected");
        byte[] badSlot = Mc264PosedSpaceRegistry.encodeMbs1BlockEvent(-1, 19, 0, 0, 0, 1, 1, 0);
        check(!Mc264PosedSpaceRegistry.decodeMbs1BlockEvent(badSlot, decoded), "negative slot rejected");
        byte[] zeroSpace = Mc264PosedSpaceRegistry.encodeMbs1BlockEvent(1, 0, 0, 0, 0, 1, 1, 0);
        check(!Mc264PosedSpaceRegistry.decodeMbs1BlockEvent(zeroSpace, decoded), "zero spaceId rejected");
        byte[] negBlock = Mc264PosedSpaceRegistry.encodeMbs1BlockEvent(1, 19, 0, 0, 0, -1, 1, 0);
        check(!Mc264PosedSpaceRegistry.decodeMbs1BlockEvent(negBlock, decoded), "negative blockId rejected");

        // Per-tick relay and client-apply budgets cap bursts cleanly and reset on next tick.
        Mc264PosedSpaceRegistry.clearAll();
        int cap = HostCallCodec.MBS1_POSED_SPACE_BLOCK_EVENT_MAX_PER_TICK;
        for (int i = 0; i < cap; i++) {
            check(Mc264PosedSpaceRegistry.tryConsumeServerBlockEventBudget(100), "server budget slot " + i);
            check(Mc264PosedSpaceRegistry.tryConsumeClientBlockEventBudget(), "client budget slot " + i);
        }
        check(!Mc264PosedSpaceRegistry.tryConsumeServerBlockEventBudget(100), "server budget exhausted on tick 100");
        check(Mc264PosedSpaceRegistry.tryConsumeServerBlockEventBudget(101), "server budget resets on tick 101");
        check(!Mc264PosedSpaceRegistry.tryConsumeClientBlockEventBudget(), "client budget exhausted");
        Mc264PosedSpaceRegistry.beginClientBlockEventTick();
        check(Mc264PosedSpaceRegistry.tryConsumeClientBlockEventBudget(), "client budget resets on next tick");
        Mc264PosedSpaceRegistry.clearAll();

        // SYNC_OP_BLOCK_SCENE_BLOCK_EVENT rejects malformed lengths and unknown scenes cleanly.
        byte[] out = new byte[1];
        check(Mc264BlockScene.handleSyncCallUncheckedThread(
            ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT, new byte[20], 20, out, 1) == -1,
            "bad length returns -1");
        byte[] req = encodeEventReq(1, 0, 0, 0, 0, 1, 0);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(
            ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT, req, req.length, out, 1) == 1 && out[0] == 0,
            "sceneId == 0 returns false");
        byte[] reqMissing = encodeEventReq(1, 77, 0, 0, 0, 1, 0);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(
            ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT, reqMissing, reqMissing.length, out, 1) == 1 && out[0] == 0,
            "unknown scene returns false");
        byte[] reqOob = encodeEventReq(1, 77, 40_000, 0, 0, 1, 0);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(
            ClientVfxCodec.SYNC_OP_BLOCK_SCENE_BLOCK_EVENT, reqOob, reqOob.length, out, 1) == 1 && out[0] == 0,
            "out-of-short-range coord returns false");
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code Block.<clinit>}. */
    private static final class RuntimeBeTickChecks {
        private RuntimeBeTickChecks() {}

        private static Holder<DimensionType> testDimensionType() {
            DimensionType dt = new DimensionType(
                false,
                true,
                false,
                false,
                1.0d,
                -64,
                384,
                384,
                HolderSet.empty(),
                0.0f,
                new DimensionType.MonsterSettings(ConstantInt.of(0), 0),
                DimensionType.Skybox.OVERWORLD,
                CardinalLighting.Type.DEFAULT,
                EnvironmentAttributeMap.EMPTY,
                HolderSet.empty(),
                Optional.empty()
            );
            return Holder.direct(dt);
        }

        private static byte[] encodeBeNbt(int slot, int sceneId, int x, int y, int z, CompoundTag tag) throws IOException {
            ByteArrayOutputStream raw = new ByteArrayOutputStream();
            if (tag != null) {
                try (DataOutputStream dos = new DataOutputStream(raw)) {
                    NbtIo.write(tag, dos);
                }
            }
            byte[] nbt = raw.toByteArray();
            byte[] in = new byte[ClientVfxCodec.BLOCK_SCENE_BE_SYNC_HEADER_BYTES + nbt.length];
            HostCallCodec.putLe32(in, 0, slot);
            HostCallCodec.putLe32(in, 4, sceneId);
            HostCallCodec.putLe32(in, 8, x);
            HostCallCodec.putLe32(in, 12, y);
            HostCallCodec.putLe32(in, 16, z);
            System.arraycopy(nbt, 0, in, ClientVfxCodec.BLOCK_SCENE_BE_SYNC_HEADER_BYTES, nbt.length);
            return in;
        }

        @SuppressWarnings("unchecked")
        private static <E> Registry<E> copyLookupRegistry(HolderLookup.RegistryLookup<E> src) {
            ResourceKey<Registry<E>> rk = (ResourceKey<Registry<E>>) (ResourceKey<?>) src.key();
            MappedRegistry<E> reg = new MappedRegistry<>(rk, Lifecycle.stable());
            src.listElements().forEach(h -> reg.register(h.key(), h.value(), RegistrationInfo.BUILT_IN));
            return reg;
        }

        private static RegistryAccess fullTestRegistries() {
            HolderLookup.Provider lookup = VanillaRegistries.createWorldLookup();
            RegistryAccess base = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
            Map<ResourceKey<?>, Registry<?>> cache = new HashMap<>();
            return new RegistryAccess() {
                @Override
                @SuppressWarnings("unchecked")
                public <E> Optional<Registry<E>> lookup(ResourceKey<? extends Registry<? extends E>> key) {
                    Optional<Registry<E>> b = base.lookup(key);
                    if (b.isPresent()) {
                        return b;
                    }
                    Registry<?> hit = cache.get(key);
                    if (hit != null) {
                        return Optional.of((Registry<E>) hit);
                    }
                    return lookup.lookup(key).map(rl -> {
                        Registry<E> built = copyLookupRegistry(rl);
                        cache.put(key, built);
                        return built;
                    });
                }

                @Override
                public Stream<RegistryEntry<?>> registries() {
                    return base.registries();
                }
            };
        }

        static void run() throws IOException {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            RegistryAccess regs = fullTestRegistries();
            ClientLevel.ClientLevelData levelData = new ClientLevel.ClientLevelData(Difficulty.NORMAL, false, false);
            levelData.setGameTime(120L);
            Mc264SceneLevel sceneLevel = Mc264SceneLevel.createForTest(regs, testDimensionType(), levelData);

            int bellId = Block.getId(Blocks.BELL.defaultBlockState());
            int bellEastId = Block.getId(Blocks.BELL.defaultBlockState().setValue(BellBlock.FACING, Direction.EAST));
            int chestId = Block.getId(Blocks.CHEST.defaultBlockState());
            int enderChestId = Block.getId(Blocks.ENDER_CHEST.defaultBlockState());
            int shulkerId = Block.getId(Blocks.SHULKER_BOX.defaultBlockState());
            int potId = Block.getId(Blocks.DECORATED_POT.defaultBlockState());
            int gatewayId = Block.getId(Blocks.END_GATEWAY.defaultBlockState());
            int campfireId = Block.getId(Blocks.CAMPFIRE.defaultBlockState());
            int stoneId = Block.getId(Blocks.STONE.defaultBlockState());

            // Scene 1: Bell + Chest + EnderChest + ShulkerBox + DecoratedPot + EndGateway + Stone
            check(upsertBlocks(1, 10, 0, new int[][] {
                { 0, 0, 0, bellId },
                { 2, 0, 0, chestId },
                { 4, 0, 0, enderChestId },
                { 6, 0, 0, shulkerId },
                { 8, 0, 0, potId },
                { 10, 0, 0, gatewayId },
                { 12, 0, 0, stoneId },
            }), "upsert multi-BE scene");

            // Non-BE stone rejects triggerEvent.
            check(!Mc264BlockScene.triggerSceneBlockEvent(
                sceneLevel, regs, 1, 10, 12, 0, 0, -1, 1, 0, null),
                "stone block rejects triggerSceneBlockEvent");

            // 1. BellBlockEntity: triggerEvent(1, dir) starts shaking without NPE, 50 ticks finishes.
            check(Mc264BlockScene.triggerSceneBlockEvent(
                sceneLevel, regs, 1, 10, 0, 0, 0, -1, 1, Direction.NORTH.get3DDataValue(), null),
                "bell triggerEvent(1, NORTH) succeeds");
            BlockEntity bellRaw = Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0);
            check(bellRaw instanceof BellBlockEntity, "bell BE cached");
            BellBlockEntity bell = (BellBlockEntity) bellRaw;
            check(bell.shaking && bell.ticks == 0, "bell starts shaking at tick 0");
            check(bell.getLevel() == sceneLevel, "bell attached to Mc264SceneLevel");

            for (int t = 0; t < 10; t++) {
                levelData.setGameTime(121L + t);
                Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 10, null);
            }
            check(bell.shaking && bell.ticks == 10, "bell advances to tick 10");

            // In-place preservation across same-type SCENE_PATCH and NBT sync!
            check(upsertBlocks(1, 10, ClientVfxCodec.SCENE_PATCH, new int[][] {
                { 0, 0, 0, bellEastId }
            }), "SCENE_PATCH bell facing");
            BlockEntity bellAfterPatch = Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0);
            check(bellAfterPatch == bell && bell.shaking && bell.ticks == 10,
                "same-type SCENE_PATCH preserves live BellBlockEntity animation");

            byte[] nbtOut = new byte[1];
            byte[] nbtIn = encodeBeNbt(1, 10, 0, 0, 0, new CompoundTag());
            check(Mc264BlockScene.syncBlockSceneBlockEntity(regs, nbtIn, nbtIn.length, nbtOut, 1) == 1 && nbtOut[0] == 1,
                "valid NBT sync succeeds");
            BlockEntity bellAfterNbt = Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0);
            check(bellAfterNbt == bell && bell.shaking && bell.ticks == 10,
                "in-place NBT update preserves live BellBlockEntity animation");

            // Remaining 40 ticks complete the 50-tick bell swing.
            for (int t = 0; t < 40; t++) {
                levelData.setGameTime(131L + t);
                Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 10, null);
            }
            check(!bell.shaking && bell.ticks == 0, "bell finishes shaking after 50 ticks");

            // Empty NBT reset replaces cached BE cleanly.
            check(Mc264BlockScene.triggerSceneBlockEvent(
                sceneLevel, regs, 1, 10, 0, 0, 0, -1, 1, Direction.SOUTH.get3DDataValue(), null),
                "re-ring bell before reset");
            check(bell.shaking, "bell shaking before reset");
            byte[] resetIn = encodeBeNbt(1, 10, 0, 0, 0, null);
            check(Mc264BlockScene.syncBlockSceneBlockEntity(regs, resetIn, resetIn.length, nbtOut, 1) == 1 && nbtOut[0] == 1,
                "empty NBT reset succeeds");
            BellBlockEntity bellReset = (BellBlockEntity) Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0);
            check(bellReset != null && bellReset != bell && !bellReset.shaking, "empty NBT reset replaces with fresh BE");

            // 2. ChestBlockEntity & EnderChestBlockEntity: open -> 1.0, close -> 0.0.
            check(Mc264BlockScene.triggerSceneBlockEvent(sceneLevel, regs, 1, 10, 2, 0, 0, -1, 1, 1, null),
                "chest open event");
            check(Mc264BlockScene.triggerSceneBlockEvent(sceneLevel, regs, 1, 10, 4, 0, 0, -1, 1, 1, null),
                "ender chest open event");
            ChestBlockEntity chest = (ChestBlockEntity) Mc264BlockScene.sceneBlockEntityAt(1, 10, 2, 0, 0);
            EnderChestBlockEntity enderChest = (EnderChestBlockEntity) Mc264BlockScene.sceneBlockEntityAt(1, 10, 4, 0, 0);
            for (int t = 0; t < 12; t++) {
                levelData.setGameTime(180L + t);
                Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 10, null);
            }
            checkNear(1.0, chest.getOpenNess(1.0f), 1.0e-4, "chest lid fully opened");
            checkNear(1.0, enderChest.getOpenNess(1.0f), 1.0e-4, "ender chest lid fully opened");

            check(Mc264BlockScene.triggerSceneBlockEvent(sceneLevel, regs, 1, 10, 2, 0, 0, -1, 1, 0, null),
                "chest close event");
            check(Mc264BlockScene.triggerSceneBlockEvent(sceneLevel, regs, 1, 10, 4, 0, 0, -1, 1, 0, null),
                "ender chest close event");
            for (int t = 0; t < 12; t++) {
                levelData.setGameTime(200L + t);
                Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 10, null);
            }
            checkNear(0.0, chest.getOpenNess(1.0f), 1.0e-4, "chest lid closed back to 0");
            checkNear(0.0, enderChest.getOpenNess(1.0f), 1.0e-4, "ender chest lid closed back to 0");

            // 3. ShulkerBoxBlockEntity: opens to 1.0 safely without world mutation or entity pushing.
            check(Mc264BlockScene.triggerSceneBlockEvent(sceneLevel, regs, 1, 10, 6, 0, 0, -1, 1, 1, null),
                "shulker open event");
            ShulkerBoxBlockEntity shulker = (ShulkerBoxBlockEntity) Mc264BlockScene.sceneBlockEntityAt(1, 10, 6, 0, 0);
            for (int t = 0; t < 12; t++) {
                levelData.setGameTime(220L + t);
                Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 10, null);
            }
            checkNear(1.0, shulker.getProgress(1.0f), 1.0e-4, "shulker box opened safely to 1.0");

            // 4. DecoratedPotBlockEntity: wobble stamps live gameTime.
            levelData.setGameTime(555L);
            check(Mc264BlockScene.triggerSceneBlockEvent(sceneLevel, regs, 1, 10, 8, 0, 0, -1, 1, 0, null),
                "decorated pot wobble event");
            DecoratedPotBlockEntity pot = (DecoratedPotBlockEntity) Mc264BlockScene.sceneBlockEntityAt(1, 10, 8, 0, 0);
            check(pot.wobbleStartedAtTick == 555L, "decorated pot stamped live gameTime");

            // 5. TheEndGatewayBlockEntity: cooldown triggered and ticked down with non-null level.
            check(Mc264BlockScene.triggerSceneBlockEvent(sceneLevel, regs, 1, 10, 10, 0, 0, -1, 1, 0, null),
                "end gateway triggerEvent(1, 0)");
            TheEndGatewayBlockEntity gateway = (TheEndGatewayBlockEntity) Mc264BlockScene.sceneBlockEntityAt(1, 10, 10, 0, 0);
            check(gateway.isCoolingDown() && gateway.getLevel() == sceneLevel, "end gateway cooling down with non-null level");
            for (int t = 0; t < 40; t++) {
                levelData.setGameTime(560L + t);
                Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 10, null);
            }
            check(!gateway.isCoolingDown(), "end gateway cooldown finishes after 40 ticks");

            // 6. ConduitBlockEntity ticks cleanly & Mc264SceneLevel reads scene-local blocks/fluids/BEs.
            int conduitId = Block.getId(Blocks.CONDUIT.defaultBlockState());
            int waterId = Block.getId(Blocks.WATER.defaultBlockState());
            int prismarineId = Block.getId(Blocks.PRISMARINE.defaultBlockState());
            check(upsertBlocks(1, 20, 0, new int[][] {
                { 0, 0, 0, conduitId },
                { 1, 0, 0, waterId },
                { 2, 0, 0, prismarineId },
            }), "upsert conduit scene");
            levelData.setGameTime(40L);
            Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 20, null);
            ConduitBlockEntity conduit = (ConduitBlockEntity) Mc264BlockScene.sceneBlockEntityAt(1, 20, 0, 0, 0);
            check(conduit != null && conduit.tickCount == 1 && conduit.getLevel() == sceneLevel,
                "conduit clientTick incremented tickCount with Mc264SceneLevel");
            Mc264BlockScene.SceneBeSnapshot conduitSnap = Mc264BlockScene.snapshotBlockEntities(1, 20, regs);
            check(conduitSnap != null, "conduit snapshot present");
            sceneLevel.bind(conduitSnap.frozenSections(), conduitSnap.beMap(), conduitSnap.hasBounds(), conduitSnap.maxY(), null);
            try {
                check(sceneLevel.getBlockState(new net.minecraft.core.BlockPos(2, 0, 0)).is(Blocks.PRISMARINE),
                    "Mc264SceneLevel.getBlockState reads scene prismarine");
                check(!sceneLevel.getFluidState(new net.minecraft.core.BlockPos(1, 0, 0)).isEmpty(),
                    "Mc264SceneLevel.getFluidState reads scene water");
                check(sceneLevel.getBlockEntity(new net.minecraft.core.BlockPos(0, 0, 0)) == conduit,
                    "Mc264SceneLevel.getBlockEntity reads scene conduit");
                check(sceneLevel.getBlockState(new net.minecraft.core.BlockPos(99, 0, 0)).isAir(),
                    "Mc264SceneLevel.getBlockState returns air for empty cells");
            } finally {
                sceneLevel.clearBinding();
            }

            // 7. CampfireBlockEntity emits particles at pose-transformed world coordinates (not (0,0,0)).
            check(upsertBlocks(1, 30, 0, new int[][] { { 0, 0, 0, campfireId } }), "upsert campfire scene");
            List<double[]> particles = new ArrayList<>();
            sceneLevel.testParticleSink = (opts, wx, wy, wz, wvx, wvy, wvz) ->
                particles.add(new double[] { wx, wy, wz });
            Mc264PosedBlockScene.ResolvedPose posed = new Mc264PosedBlockScene.ResolvedPose(
                1, 30, 0,
                100.0d, 70.0d, 200.0d,
                0.0f, 0.0f, 0.0f,
                0.0d, 0.0d, 0.0d, 1.0d,
                1.0f, 0xFFFFFFFF, 0
            );
            for (int t = 0; t < 120 && particles.isEmpty(); t++) {
                levelData.setGameTime(300L + t);
                Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 30, posed);
            }
            sceneLevel.testParticleSink = null;
            check(!particles.isEmpty(), "campfire emitted client smoke particles");
            double[] p0 = particles.get(0);
            check(Math.abs(p0[0] - 100.5d) < 1.0d && Math.abs(p0[1] - 70.5d) < 1.5d && Math.abs(p0[2] - 200.5d) < 1.0d,
                "campfire smoke particle spawned at posed world coordinates (100.5, 70.5, 200.5)");

            // 8. Expected blockId validation rejects mismatched block events.
            int bellBlockId = BuiltInRegistries.BLOCK.getId(Blocks.BELL);
            int chestBlockId = BuiltInRegistries.BLOCK.getId(Blocks.CHEST);
            check(!Mc264BlockScene.triggerSceneBlockEvent(
                sceneLevel, regs, 1, 10, 0, 0, 0, chestBlockId, 1, 0, null),
                "mismatched blockId rejected on bell cell");
            check(Mc264BlockScene.triggerSceneBlockEvent(
                sceneLevel, regs, 1, 10, 0, 0, 0, bellBlockId, 1, Direction.WEST.get3DDataValue(), null),
                "matching blockId accepted on bell cell");

            // 9. onPosedSpaceBlockEvent rejects negative blockId and out-of-AABB source coords.
            int spaceId = Mc264PosedSpaceRegistry.CLIENT.upsert(
                1, 42, 0, 0, 0,
                100, 64, 200, 105, 69, 205,
                100.0d, 64.0d, 200.0d,
                0.0d, 70.0d, 0.0d,
                0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 10);
            check(spaceId == 42, "client posed space upserted");
            check(!Mc264BlockScene.onPosedSpaceBlockEvent(null, 1, 42, 100, 64, 200, -1, 1, 0),
                "onPosedSpaceBlockEvent rejects negative blockId");
            check(!Mc264BlockScene.onPosedSpaceBlockEvent(null, 1, 42, 99, 64, 200, bellBlockId, 1, 0),
                "onPosedSpaceBlockEvent rejects out-of-AABB srcX");

            // 10. Mc264SceneLevel safety: setChanged/blockEntityChanged, getLightEngine, and non-finite poses.
            check(sceneLevel.getLightEngine() == net.minecraft.world.level.lighting.LevelLightEngine.EMPTY,
                "getLightEngine returns EMPTY when delegate == null");
            bell.setChanged(); // invokes Level.blockEntityChanged without NPE or touching real chunks
            sceneLevel.addBlockEntityTicker(null);
            Mc264PosedBlockScene.ResolvedPose nanPivot = new Mc264PosedBlockScene.ResolvedPose(
                1, 30, 0, 0.0d, 0.0d, 0.0d, Float.NaN, 0.0f, 0.0f, 0.0d, 0.0d, 0.0d, 1.0d, 1.0f, 0xFFFFFFFF, 0);
            sceneLevel.bind(null, null, false, 0, nanPivot);
            check(!sceneLevel.hasActivePose(), "NaN pivot disables active pose");
            sceneLevel.clearBinding();

            // 11. World-swap cache clear drops cachedBe instances while preserving stored custom NBT.
            CompoundTag customTag = new CompoundTag();
            customTag.putString("CustomName", "\"ShipBell\"");
            byte[] customIn = encodeBeNbt(1, 10, 0, 0, 0, customTag);
            check(Mc264BlockScene.syncBlockSceneBlockEntity(regs, customIn, customIn.length, nbtOut, 1) == 1 && nbtOut[0] == 1,
                "store custom NBT before world-swap clear");
            check(Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0) != null, "cachedBe present before world-swap clear");
            Mc264BlockScene.dropCachedBlockEntitiesPreserveNbt();
            check(Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0) == null,
                "world-swap clear drops cachedBe to avoid ClientLevel retention");
            check(Mc264BlockScene.sceneHasCustomBeNbt(1, 10, 0, 0, 0),
                "world-swap clear preserves stored NBT for lazy rematerialization");
            check(Mc264BlockScene.snapshotBlockEntities(1, 10, regs) != null
                && Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0) != null,
                "snapshot rematerializes BE cleanly after world-swap clear");

            // 12. Posed-space BE-data relay: encodeBeDataNbt oversize guard, client apply on Sign,
            //     bounds/type/malformed rejection, animation-state preservation on Bell, and world-swap retention.
            CompoundTag oversizeTag = new CompoundTag();
            oversizeTag.putByteArray("blob", new byte[ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES + 128]);
            check(Mc264PosedSpaceRegistry.encodeBeDataNbt(oversizeTag) == null,
                "encodeBeDataNbt rejects NBT exceeding 65536 bytes");

            // Upsert an oak sign at local (0, 0, 0) in scene 40 linked to posed space 43 at src (200, 64, 300).
            int signStateId = Block.getId(Blocks.OAK_SIGN.defaultBlockState());
            check(upsertBlocks(1, 40, 0, new int[][] { { 0, 0, 0, signStateId } }), "upsert sign scene");
            int signSpaceId = Mc264PosedSpaceRegistry.CLIENT.upsert(
                1, 43, 0, 0, 0,
                200, 64, 300, 205, 69, 305,
                200.0d, 64.0d, 300.0d,
                0.0d, 70.0d, 0.0d,
                0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 40);
            check(signSpaceId == 43, "sign posed space upserted");

            // Build real SignBlockEntity update NBT with custom front text.
            net.minecraft.world.level.block.entity.SignBlockEntity srcSign =
                new net.minecraft.world.level.block.entity.SignBlockEntity(
                    new net.minecraft.core.BlockPos(200, 64, 300), Blocks.OAK_SIGN.defaultBlockState());
            srcSign.setLevel(sceneLevel);
            List<net.minecraft.network.chat.Component> signLines = List.of(
                net.minecraft.network.chat.Component.literal("Ship Ahoy"),
                net.minecraft.network.chat.Component.empty(),
                net.minecraft.network.chat.Component.empty(),
                net.minecraft.network.chat.Component.empty());
            srcSign.setText(
                new net.minecraft.world.level.block.entity.SignText(
                    signLines, signLines, net.minecraft.world.item.DyeColor.BLACK, false),
                net.minecraft.world.level.block.entity.SignTextSlot.FRONT);
            int signBeTypeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(srcSign.getType());
            int bellBeTypeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(bell.getType());
            int chestBeTypeId = BuiltInRegistries.BLOCK_ENTITY_TYPE.getId(
                new ChestBlockEntity(new net.minecraft.core.BlockPos(0, 0, 0), Blocks.CHEST.defaultBlockState()).getType());
            CompoundTag signTag = srcSign.getUpdateTag(regs);
            byte[] signNbtBytes = Mc264PosedSpaceRegistry.encodeBeDataNbt(signTag);
            check(signNbtBytes != null && signNbtBytes.length > 0, "encodeBeDataNbt serialized sign tag");

            // Rejection checks: bad owner, bad spaceId, out-of-AABB, type mismatch, malformed NBT, oversized NBT.
            check(!Mc264BlockScene.applyPosedSpaceBeData(regs, -1, 43, 200, 64, 300, signBeTypeId, signNbtBytes),
                "applyPosedSpaceBeData rejects negative ownerSlot");
            check(!Mc264BlockScene.applyPosedSpaceBeData(regs, 2, 43, 200, 64, 300, signBeTypeId, signNbtBytes),
                "applyPosedSpaceBeData rejects mismatched ownerSlot");
            check(!Mc264BlockScene.applyPosedSpaceBeData(regs, 1, 0, 200, 64, 300, signBeTypeId, signNbtBytes),
                "applyPosedSpaceBeData rejects spaceId == 0");
            check(!Mc264BlockScene.applyPosedSpaceBeData(regs, 1, 43, 199, 64, 300, signBeTypeId, signNbtBytes),
                "applyPosedSpaceBeData rejects out-of-AABB srcX");
            check(!Mc264BlockScene.applyPosedSpaceBeData(regs, 1, 43, 200, 64, 300, chestBeTypeId, signNbtBytes),
                "applyPosedSpaceBeData rejects mismatched beTypeId");
            check(!Mc264BlockScene.applyPosedSpaceBeData(regs, 1, 43, 200, 64, 300, signBeTypeId, new byte[] { 1, 2, 3 }),
                "applyPosedSpaceBeData rejects malformed NBT");
            check(!Mc264BlockScene.applyPosedSpaceBeData(
                regs, 1, 43, 200, 64, 300, signBeTypeId, new byte[ClientVfxCodec.BLOCK_SCENE_BE_NBT_MAX_BYTES + 1]),
                "applyPosedSpaceBeData rejects oversized NBT");

            // Valid apply updates the SignBlockEntity's front text in scene 40.
            check(Mc264BlockScene.applyPosedSpaceBeData(regs, 1, 43, 200, 64, 300, signBeTypeId, signNbtBytes),
                "applyPosedSpaceBeData applies Sign NBT");
            BlockEntity sceneSignBe = Mc264BlockScene.sceneBlockEntityAt(1, 40, 0, 0, 0);
            check(sceneSignBe instanceof net.minecraft.world.level.block.entity.SignBlockEntity,
                "scene sign BE materialized");
            check("Ship Ahoy".equals(
                ((net.minecraft.world.level.block.entity.SignBlockEntity) sceneSignBe)
                    .getText(net.minecraft.world.level.block.entity.SignTextSlot.FRONT)
                    .getMessages(false).get(0).getString()),
                "scene sign front line 0 updated to 'Ship Ahoy'");

            // Same-type applyPosedSpaceBeData preserves live cached BlockEntity instance and animation state.
            BlockEntity liveBellBe = Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0);
            check(liveBellBe instanceof BellBlockEntity, "bell BE present in scene 10");
            BellBlockEntity liveBell = (BellBlockEntity) liveBellBe;
            check(Mc264BlockScene.triggerSceneBlockEvent(
                sceneLevel, regs, 1, 10, 0, 0, 0, bellBlockId, 1, Direction.EAST.get3DDataValue(), null),
                "ring bell before BE data relay");
            levelData.setGameTime(400L);
            Mc264BlockScene.tickSceneBlockEntitiesForTest(sceneLevel, regs, 1, 10, null);
            int bellTicksBefore = liveBell.ticks;
            check(liveBell.shaking && bellTicksBefore > 0, "bell is shaking before BE data relay");
            byte[] bellUpdateBytes = Mc264PosedSpaceRegistry.encodeBeDataNbt(new CompoundTag());
            check(bellUpdateBytes != null, "empty bell update NBT encoded");
            check(Mc264BlockScene.applyPosedSpaceBeData(regs, 1, 42, 100, 64, 200, bellBeTypeId, bellUpdateBytes),
                "applyPosedSpaceBeData on ringing bell succeeds");
            check(Mc264BlockScene.sceneBlockEntityAt(1, 10, 0, 0, 0) == liveBell,
                "same-type BE data relay preserves live BlockEntity instance");
            check(liveBell.shaking && liveBell.ticks == bellTicksBefore,
                "same-type BE data relay preserves bell animation state");

            // World-swap cleanup drops cached sign BE and rematerializes relayed sign text cleanly.
            Mc264BlockScene.dropCachedBlockEntitiesPreserveNbt();
            check(Mc264BlockScene.sceneBlockEntityAt(1, 40, 0, 0, 0) == null,
                "world-swap clear drops cached sign BE");
            check(Mc264BlockScene.snapshotBlockEntities(1, 40, regs) != null,
                "snapshot rematerializes sign BE after world-swap");
            BlockEntity rematSign = Mc264BlockScene.sceneBlockEntityAt(1, 40, 0, 0, 0);
            check(rematSign instanceof net.minecraft.world.level.block.entity.SignBlockEntity
                && "Ship Ahoy".equals(
                    ((net.minecraft.world.level.block.entity.SignBlockEntity) rematSign)
                        .getText(net.minecraft.world.level.block.entity.SignTextSlot.FRONT)
                        .getMessages(false).get(0).getString()),
                "relayed sign text survives world-swap rematerialization");
        }
    }
}
