package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.ServerPolicyCodec;
import com.mojang.serialization.Lifecycle;
import java.io.IOException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderSet;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.RegistrationInfo;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.valueproviders.ConstantInt;
import net.minecraft.world.Difficulty;
import net.minecraft.world.attribute.EnvironmentAttributeMap;
import net.minecraft.world.level.CardinalLighting;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.HangingSignBlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.level.dimension.DimensionType;

/**
 * Unit tests for posed-space native vanilla menu reach checks
 * ({@code Container.stillValidBlockEntity}, {@code AbstractContainerMenu.stillValid},
 * {@code ItemCombinerMenu.stillValid}) and native sign editing
 * ({@code MBS1_POSED_SPACE_SIGN_OPEN}, server sign edit sessions, spoof rejection,
 * disconnect cleanup, and {@code Mc264BlockScene.buildPosedSpaceEditSign}).
 */
public final class Mc264PosedSpaceMenuAndSignTest {
    private static int checks;

    private Mc264PosedSpaceMenuAndSignTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) throws IOException {
        try {
            testMenuReachChecks();
            testSignWireAndSessions();
            testHookTargetsBothSides();

            ClassLoader cl = Mc264PosedSpaceMenuAndSignTest.class.getClassLoader();
            if (cl.getResource("org/slf4j/Logger.class") == null
                || cl.getResource("com/mojang/logging/LogUtils.class") == null
                || cl.getResource("com/mojang/util/UndashedUuid.class") == null) {
                System.out.println("[Mc264PosedSpaceMenuAndSignTest] PASS (" + checks
                    + " pure checks; runtime sign BE checks skipped on compile-only MARROW_MC264_CP)");
                return;
            }
            RuntimeSignSceneChecks.run();
        } finally {
            Mc264BlockScene.reset();
            Mc264PosedSpaceRegistry.clearAll();
        }
        System.out.println("[Mc264PosedSpaceMenuAndSignTest] PASS (" + checks + " checks)");
    }

    private static void testMenuReachChecks() {
        Mc264PosedSpaceRegistry.clearAll();
        Mc264PosedSpaceRegistry.Registry reg = Mc264PosedSpaceRegistry.SERVER;

        // Cross-dim posed space: srcDim=99 [0..15, 60..75, 0..15] -> worldDim=0 at (100, 70, 200), identity.
        int sid = reg.upsert(
            1, 0, ServerPolicyCodec.POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH, 99, 0,
            0, 60, 0, 15, 75, 15,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 11
        );
        check(sid != 0, "register cross-dim posed space");

        // Block (2, 62, 3) in srcDim=99 maps to world center (102.5, 72.5, 203.5), AABB [102..103, 72..73, 203..204].
        // Vanilla player blockInteractionRange=4.5, buffer=4.0 -> maxRange=8.5.
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 62, 3,
            102.5, 72.5, 203.5, 4.5, 4.0
        ) == 1, "in-reach at block center");

        // Just inside maxRange (distance from AABB edge x=103 to eyeX=111.49 is 8.49 < 8.5).
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 62, 3,
            111.49, 72.5, 203.5, 4.5, 4.0
        ) == 1, "just inside vanilla interaction range");

        // Exactly at maxRange (distance 8.5 is not < 8.5) -> out of reach.
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 62, 3,
            111.5, 72.5, 203.5, 4.5, 4.0
        ) == 0, "at exact maxRange boundary -> false");

        // Far away in worldDim -> out of reach.
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 62, 3,
            500.0, 72.5, 203.5, 4.5, 4.0
        ) == 0, "far away -> false");

        // Player changed dimension (playerDim=1 != worldDim=0) -> false even at worldOrigin!
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 1, 2, 62, 3,
            102.5, 72.5, 203.5, 4.5, 4.0
        ) == 0, "wrong player dimension -> false");

        // Block outside posed space bounds in srcDim=99 -> false (cross-dim without space).
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 20, 62, 3,
            120.5, 72.5, 203.5, 4.5, 4.0
        ) == 0, "block outside posed space bounds -> false");

        // Non-finite inputs -> false.
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 62, 3,
            Double.NaN, 72.5, 203.5, 4.5, 4.0
        ) == 0, "NaN eyeX -> false");
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 62, 3,
            102.5, 72.5, 203.5, Double.POSITIVE_INFINITY, 4.0
        ) == 0, "Inf range -> false");
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 62, 3,
            102.5, 72.5, 203.5, -5.0, 4.0
        ) == 0, "non-positive maxRange -> false");

        // 90-degree Y rotation + scale 2.0: src (2.5, 60.5, 0.5) relative to pivot (0, 60, 0) is (2.5, 0.5, 0.5).
        // q = (0, sin(45), 0, cos(45)) rotates +X to -Z and +Z to +X:
        // world = (100, 70, 200) + 2 * (0.5, 0.5, -2.5) = (101.0, 71.0, 195.0).
        float s45 = (float) Math.sin(Math.PI / 4.0);
        float c45 = (float) Math.cos(Math.PI / 4.0);
        check(reg.updatePose(1, sid, 0, 100.0, 70.0, 200.0, 0.0f, s45, 0.0f, c45, 2.0f) != null,
            "update pose to 90 deg Y + 2x scale");
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 60, 0,
            101.0, 71.0, 195.0, 4.5, 4.0
        ) == 1, "rotated + scaled posed block in reach");
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 60, 0,
            120.0, 71.0, 195.0, 4.5, 4.0
        ) == 0, "rotated + scaled posed block out of reach");

        // Space freed -> cross-dim reach immediately returns 0 (false).
        check(reg.free(1, sid) != null, "free posed space");
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 60, 0,
            101.0, 71.0, 195.0, 4.5, 4.0
        ) == 0, "freed space -> false");

        // Space without POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH -> cross-dim returns 0 (false).
        int sidNoFlag = reg.upsert(
            1, 0, ServerPolicyCodec.POSED_SPACE_FLAG_RAYCAST, 99, 0,
            0, 60, 0, 15, 75, 15,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 11
        );
        check(sidNoFlag != 0, "register space without menu reach flag");
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 99, 0, 2, 62, 3,
            102.5, 72.5, 203.5, 4.5, 4.0
        ) == 0, "missing POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH -> false");

        // Same-dim posed space (srcDim=0 at x=10000 -> worldDim=0 at x=10):
        int sidSameDim = reg.upsert(
            2, 0, ServerPolicyCodec.POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH, 0, 0,
            10000, 60, 0, 10015, 75, 15,
            10000.0, 60.0, 0.0, 10.0, 64.0, 10.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 12
        );
        check(sidSameDim != 0, "register same-dim posed space");
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 0, 0, 10002, 62, 3,
            12.5, 66.5, 13.5, 4.5, 4.0
        ) == 1, "same-dim posed space in reach near worldOrigin");
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 0, 0, 10002, 62, 3,
            10002.5, 62.5, 3.5, 4.5, 4.0
        ) == 0, "same-dim posed space rejects standing near raw srcPos");

        // Normal same-dim block outside any posed space -> returns -1 (fall through to vanilla).
        check(Mc264PosedSpaceRegistry.evalMenuReachInRegistry(
            reg, 0, 0, 5, 64, 5,
            5.5, 65.5, 5.5, 4.5, 4.0
        ) == -1, "normal same-dim block falls through to vanilla");
    }

    private static void testSignWireAndSessions() {
        Mc264PosedSpaceRegistry.clearAll();
        check(HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN == 29, "MBS1_POSED_SPACE_SIGN_OPEN == 29");
        check(HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN_BYTES == 32, "MBS1_POSED_SPACE_SIGN_OPEN_BYTES == 32");

        // Wire round-trip (front and back).
        byte[] frontFrame = Mc264PosedSpaceRegistry.encodeMbs1SignOpen(3, 17, -12, 64, 512, true);
        check(frontFrame.length == HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN_BYTES, "front frame length");
        check(HostCallCodec.getLe32(frontFrame, 0) == HostCallCodec.MBS1_MAGIC, "MBS1 magic");
        check(HostCallCodec.getLe16(frontFrame, 4) == HostCallCodec.MBS1_VERSION, "MBS1 version");
        check(HostCallCodec.getLe16(frontFrame, 6) == HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN, "MBS1 kind");
        int[] dec = new int[6];
        check(Mc264PosedSpaceRegistry.decodeMbs1SignOpen(frontFrame, dec), "decode front frame");
        check(dec[0] == 3 && dec[1] == 17 && dec[2] == -12 && dec[3] == 64 && dec[4] == 512
            && dec[5] == HostCallCodec.MBS1_POSED_SPACE_SIGN_OPEN_FLAG_FRONT, "front fields match");

        byte[] backFrame = Mc264PosedSpaceRegistry.encodeMbs1SignOpen(0, 1, 10, -20, 30, false);
        check(Mc264PosedSpaceRegistry.decodeMbs1SignOpen(backFrame, dec), "decode back frame");
        check(dec[0] == 0 && dec[1] == 1 && dec[2] == 10 && dec[3] == -20 && dec[4] == 30 && dec[5] == 0,
            "back fields match");

        // Reject malformed MBS1_POSED_SPACE_SIGN_OPEN frames.
        check(!Mc264PosedSpaceRegistry.decodeMbs1SignOpen(new byte[31], dec), "short frame rejected");
        check(!Mc264PosedSpaceRegistry.decodeMbs1SignOpen(
            Mc264PosedSpaceRegistry.encodeMbs1SignOpen(-1, 1, 0, 0, 0, true), dec), "negative slot rejected");
        check(!Mc264PosedSpaceRegistry.decodeMbs1SignOpen(
            Mc264PosedSpaceRegistry.encodeMbs1SignOpen(1, 0, 0, 0, 0, true), dec), "zero spaceId rejected");
        byte[] badFlags = Mc264PosedSpaceRegistry.encodeMbs1SignOpen(1, 2, 0, 0, 0, true);
        HostCallCodec.putLe32(badFlags, 28, 0x3);
        check(!Mc264PosedSpaceRegistry.decodeMbs1SignOpen(badFlags, dec), "reserved flag bit rejected");

        // Server sign session lifecycle and validation.
        Mc264PosedSpaceRegistry.Registry reg = Mc264PosedSpaceRegistry.SERVER;
        int sid = reg.upsert(
            1, 0, ServerPolicyCodec.POSED_SPACE_FLAG_ALIAS_OPEN_MENU_REACH, 99, 0,
            0, 60, 0, 15, 75, 15,
            0.0, 60.0, 0.0, 100.0, 70.0, 200.0,
            0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 21
        );
        check(sid != 0, "register sign test space");

        UUID p1 = UUID.randomUUID();
        UUID p2 = UUID.randomUUID();
        Mc264PosedSpaceRegistry.PosedSignEditSession s1 =
            new Mc264PosedSpaceRegistry.PosedSignEditSession(1, sid, 99, 4, 65, 6, true);
        Mc264PosedSpaceRegistry.recordServerSignSession(p1, s1);
        check(s1.equals(Mc264PosedSpaceRegistry.peekServerSignSession(p1)), "session recorded for p1");

        // Valid sign update passes.
        check(Mc264PosedSpaceRegistry.validateServerSignUpdate(
            reg, s1, 4, 65, 6, true, 0, 104.5, 75.5, 206.5, 4.5
        ), "valid sign update passes");

        // Spoofed pos rejected.
        check(!Mc264PosedSpaceRegistry.validateServerSignUpdate(
            reg, s1, 5, 65, 6, true, 0, 104.5, 75.5, 206.5, 4.5
        ), "spoofed X rejected");
        check(!Mc264PosedSpaceRegistry.validateServerSignUpdate(
            reg, s1, 4, 66, 6, true, 0, 104.5, 75.5, 206.5, 4.5
        ), "spoofed Y rejected");
        check(!Mc264PosedSpaceRegistry.validateServerSignUpdate(
            reg, s1, 4, 65, 7, true, 0, 104.5, 75.5, 206.5, 4.5
        ), "spoofed Z rejected");

        // Spoofed side rejected.
        check(!Mc264PosedSpaceRegistry.validateServerSignUpdate(
            reg, s1, 4, 65, 6, false, 0, 104.5, 75.5, 206.5, 4.5
        ), "spoofed side rejected");

        // Wrong dim rejected.
        check(!Mc264PosedSpaceRegistry.validateServerSignUpdate(
            reg, s1, 4, 65, 6, true, 1, 104.5, 75.5, 206.5, 4.5
        ), "wrong player dim rejected");

        // Out of reach rejected.
        check(!Mc264PosedSpaceRegistry.validateServerSignUpdate(
            reg, s1, 4, 65, 6, true, 0, 130.0, 75.5, 206.5, 4.5
        ), "out of reach rejected");

        // Disconnect clears session.
        Mc264PosedSpaceRegistry.onPlayerLeave(p1);
        check(Mc264PosedSpaceRegistry.peekServerSignSession(p1) == null, "onPlayerLeave clears session");

        // Space free clears sessions for that space and fails validation.
        Mc264PosedSpaceRegistry.recordServerSignSession(p1, s1);
        Mc264PosedSpaceRegistry.PosedSignEditSession s2 =
            new Mc264PosedSpaceRegistry.PosedSignEditSession(2, 999, 99, 1, 61, 1, false);
        Mc264PosedSpaceRegistry.recordServerSignSession(p2, s2);
        Mc264PosedSpaceRegistry.clearServerSignSessionsForSpace(1, sid);
        check(Mc264PosedSpaceRegistry.peekServerSignSession(p1) == null, "space free clears matching session");
        check(s2.equals(Mc264PosedSpaceRegistry.peekServerSignSession(p2)), "other slot session preserved");
        check(reg.free(1, sid) != null, "free sign test space");
        check(!Mc264PosedSpaceRegistry.validateServerSignUpdate(
            reg, s1, 4, 65, 6, true, 0, 104.5, 75.5, 206.5, 4.5
        ), "freed space fails sign update validation");

        // clearSlot clears only matching ownerSlot sessions.
        Mc264PosedSpaceRegistry.clearSlot(2);
        check(Mc264PosedSpaceRegistry.peekServerSignSession(p2) == null, "clearSlot clears slot 2 session");
    }

    private static void testHookTargetsBothSides() {
        String[] targets = {
            Mc264Hooks.CLS_CONTAINER,
            Mc264Hooks.CLS_ABSTRACT_CONTAINER_MENU,
            Mc264Hooks.CLS_ITEM_COMBINER_MENU,
            Mc264Hooks.CLS_SIGN_BLOCK_ENTITY,
            Mc264Hooks.CLS_SERVER_PLAYER,
            Mc264Hooks.CLS_SERVER_GAME_NET
        };
        for (String cls : targets) {
            check(Mc264Hooks.isTargetClass(cls, false), "client targets " + cls);
            check(Mc264Hooks.isTargetClass(cls, true), "dedicated server targets " + cls);
        }
    }

    private static final class RuntimeSignSceneChecks {
        private static boolean upsertBlocks(int slot, int sceneId, int[][] blocks) {
            byte[] in = new byte[ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES
                + blocks.length * ClientVfxCodec.SCENE_BLOCK_BYTES];
            HostCallCodec.putLe32(in, 0, slot);
            HostCallCodec.putLe32(in, 4, sceneId);
            HostCallCodec.putLe32(in, 8, 0);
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

        private static void run() throws IOException {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            RegistryAccess regs = fullTestRegistries();
            Holder<DimensionType> dimType = Holder.direct(new DimensionType(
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
            ));
            Mc264SceneLevel sceneLevel = Mc264SceneLevel.createForTest(
                regs, dimType, new net.minecraft.client.multiplayer.ClientLevel.ClientLevelData(Difficulty.NORMAL, false, false));

            int oakSignSid = Block.getId(Blocks.OAK_SIGN.defaultBlockState());
            int hangingSignSid = Block.getId(Blocks.OAK_HANGING_SIGN.defaultBlockState());
            int stoneSid = Block.getId(Blocks.STONE.defaultBlockState());
            check(upsertBlocks(1, 55, new int[][] {
                { 1, 2, 3, oakSignSid },
                { 2, 2, 3, hangingSignSid },
                { 3, 2, 3, stoneSid }
            }), "upsert sign test scene");

            // Attach NBT to both signs via Mc264BlockScene.setBlockEntityNbtForTest? Or via sync op.
            // Even without NBT, buildPosedSpaceEditSign must create SignBlockEntity / HangingSignBlockEntity
            // at exact src coordinates and reject non-sign blocks.
            SignBlockEntity standing = Mc264BlockScene.buildPosedSpaceEditSign(
                sceneLevel, regs, 1, 55, 1, 2, 3, 101, 62, 203);
            check(standing != null && !(standing instanceof HangingSignBlockEntity),
                "standing sign builds SignBlockEntity");
            check(new BlockPos(101, 62, 203).equals(standing.getBlockPos()),
                "standing sign has exact srcPos");
            check(standing.getLevel() == sceneLevel, "standing sign bound to sceneLevel");

            SignBlockEntity hanging = Mc264BlockScene.buildPosedSpaceEditSign(
                sceneLevel, regs, 1, 55, 2, 2, 3, 102, 62, 203);
            check(hanging instanceof HangingSignBlockEntity,
                "hanging sign builds HangingSignBlockEntity");
            check(new BlockPos(102, 62, 203).equals(hanging.getBlockPos()),
                "hanging sign has exact srcPos");
            check(hanging.getLevel() == sceneLevel, "hanging sign bound to sceneLevel");

            check(Mc264BlockScene.buildPosedSpaceEditSign(
                sceneLevel, regs, 1, 55, 3, 2, 3, 103, 62, 203) == null,
                "non-sign block returns null");
            check(Mc264BlockScene.buildPosedSpaceEditSign(
                sceneLevel, regs, 1, 55, 9, 9, 9, 109, 69, 209) == null,
                "empty pos returns null");

            // Also verify SignTextSlot.FRONT / BACK default text exists on built sign.
            check(standing.getText(SignTextSlot.FRONT) != null && standing.getText(SignTextSlot.BACK) != null,
                "built sign has front and back SignText");
        }
    }
}
