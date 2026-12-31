package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.blockentity.BlockEntityRenderer;
import net.minecraft.client.renderer.blockentity.state.BlockEntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignTextSlot;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector3f;

/**
 * Regression tests for #4129: opting into retained block-entity rendering in
 * {@code Ui.block_scene_camera} / {@code Ui.block_scene} previews via {@code UI_SCENE_BLOCK_ENTITIES}.
 */
public final class Mc264BlockSceneUiBeTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkNear(double expected, double actual, double eps, String msg) {
        checks++;
        if (Math.abs(expected - actual) > eps) {
            throw new AssertionError("FAIL: " + msg + " expected=" + expected + " actual=" + actual);
        }
    }

    private static boolean upsertSingle(int slot, int sceneId, int x, int y, int z, int stateId) {
        byte[] in = new byte[ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES + ClientVfxCodec.SCENE_BLOCK_BYTES];
        HostCallCodec.putLe32(in, 0, slot);
        HostCallCodec.putLe32(in, 4, sceneId);
        HostCallCodec.putLe32(in, 8, 0);
        HostCallCodec.putLe32(in, 12, 1);
        HostCallCodec.putLe32(in, 16, 0);
        HostCallCodec.putLe32(in, 20, 1);
        int o = ClientVfxCodec.BLOCK_SCENE_UPSERT_SYNC_HDR_BYTES;
        in[o] = (byte) x; in[o + 1] = (byte) (x >>> 8);
        in[o + 2] = (byte) y; in[o + 3] = (byte) (y >>> 8);
        in[o + 4] = (byte) z; in[o + 5] = (byte) (z >>> 8);
        HostCallCodec.putLe32(in, o + 8, stateId);
        HostCallCodec.putLe32(in, o + 12, 0xFFFFFFFF);
        byte[] out = new byte[1];
        return Mc264BlockScene.handleSyncCallUncheckedThread(
            ClientVfxCodec.SYNC_OP_BLOCK_SCENE_UPSERT, in, in.length, out, 1) == 1 && out[0] == 1;
    }

    private static boolean upsertMany(int slot, int sceneId, int[][] blocks) {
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

    public static void main(String[] args) throws IOException {
        try {
            testPureFlagsAndBudgets();

            ClassLoader cl = Mc264BlockSceneUiBeTest.class.getClassLoader();
            if (cl.getResource("org/slf4j/Logger.class") == null
                || cl.getResource("com/mojang/logging/LogUtils.class") == null
                || cl.getResource("com/mojang/util/UndashedUuid.class") == null) {
                System.out.println("[Mc264BlockSceneUiBeTest] PASS (" + checks
                    + " pure checks; runtime BE checks skipped on compile-only MARROW_MC264_CP)");
                return;
            }
            RuntimeBeChecks.run();
        } finally {
            Mc264BlockScene.reset();
        }
        System.out.println("[Mc264BlockSceneUiBeTest] PASS (" + checks + " checks)");
    }

    private static void testPureFlagsAndBudgets() {
        int flag = ClientVfxCodec.UI_SCENE_BLOCK_ENTITIES;
        check(flag == (1 << 3), "UI_SCENE_BLOCK_ENTITIES is bit 3 (8)");
        check((ClientVfxCodec.UI_SCENE_FLAGS_MASK & flag) != 0, "included in UI_SCENE_FLAGS_MASK");
        check((ClientVfxCodec.UI_SCENE_CAMERA_FLAGS_MASK & flag) != 0, "included in UI_SCENE_CAMERA_FLAGS_MASK");
        check((ClientVfxCodec.UI_SCENE_CAMERA_FLAGS_MASK & ClientVfxCodec.UI_SCENE_ORTHO) == 0, "ortho still excluded from camera");

        // 0-BE fast path and BE-only (maxIndexCount == 0) scene eligibility.
        check(!Mc264BlockScene.shouldRenderUiScene(0, 0, false), "empty without flag skipped");
        check(!Mc264BlockScene.shouldRenderUiScene(0, 0, true), "BE-only without flag skipped");
        check(!Mc264BlockScene.shouldRenderUiScene(0, flag, false), "empty with flag and 0 BEs skipped");
        check(Mc264BlockScene.shouldRenderUiScene(0, flag, true), "BE-only with flag rendered");
        check(Mc264BlockScene.shouldRenderUiScene(6, 0, false), "terrain-only without flag rendered");

        // Per-preview and per-frame budget clamping.
        check(Mc264BlockScene.computeUiBeBudget(0) == ClientVfxCodec.UI_BLOCK_SCENE_BE_MAX_PER_PREVIEW, "fresh budget == per-preview cap");
        check(Mc264BlockScene.computeUiBeBudget(-5) == ClientVfxCodec.UI_BLOCK_SCENE_BE_MAX_PER_PREVIEW, "negative clamped");
        int nearEnd = ClientVfxCodec.UI_BLOCK_SCENE_BE_MAX_PER_FRAME - 10;
        check(Mc264BlockScene.computeUiBeBudget(nearEnd) == 10, "remaining frame budget respected");
        check(Mc264BlockScene.computeUiBeBudget(ClientVfxCodec.UI_BLOCK_SCENE_BE_MAX_PER_FRAME) == 0, "exhausted budget is 0");
        check(Mc264BlockScene.computeUiBeBudget(ClientVfxCodec.UI_BLOCK_SCENE_BE_MAX_PER_FRAME + 99) == 0, "over budget is 0");

        // SYNC_OP_UI_BLOCK_SCENE accepts UI_SCENE_BLOCK_ENTITIES on both 64 B orbit and 68 B camera payloads.
        check(upsertSingle(2, 5, 0, 0, 0, 1), "upsert scene");
        byte[] out = new byte[1];
        byte[] orb = new byte[ClientVfxCodec.UI_BLOCK_SCENE_SYNC_BYTES];
        HostCallCodec.putLe32(orb, 0, 2);
        HostCallCodec.putLe32(orb, 4, 5);
        HostCallCodec.putLe32(orb, 8, ClientVfxCodec.UI_SCENE_ORTHO | flag);
        HostCallCodec.putLe32(orb, 20, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(orb, 24, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(orb, 44, Float.floatToRawIntBits(1.0f));
        HostCallCodec.putLe32(orb, 56, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(orb, 60, Float.floatToRawIntBits(128.0f));
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, orb, 64, out, 1) == 1 && out[0] == 1,
            "orbit accepts UI_SCENE_BLOCK_ENTITIES");
        HostCallCodec.putLe32(orb, 8, 1 << 4);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, orb, 64, out, 1) == 1 && out[0] == 0,
            "orbit rejects unknown bit 4");

        byte[] cam = new byte[ClientVfxCodec.UI_BLOCK_SCENE_CAM_SYNC_BYTES];
        HostCallCodec.putLe32(cam, 0, 2);
        HostCallCodec.putLe32(cam, 4, 5);
        HostCallCodec.putLe32(cam, 8, ClientVfxCodec.UI_SCENE_GRAYSCALE | flag);
        HostCallCodec.putLe32(cam, 20, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 24, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 36, Float.floatToRawIntBits(2.0f));
        HostCallCodec.putLe32(cam, 40, Float.floatToRawIntBits(1.5f));
        HostCallCodec.putLe32(cam, 44, Float.floatToRawIntBits(4.0f));
        HostCallCodec.putLe32(cam, 48, Float.floatToRawIntBits(70.0f));
        HostCallCodec.putLe32(cam, 60, Float.floatToRawIntBits(128.0f));
        HostCallCodec.putLe32(cam, 64, Float.floatToRawIntBits(128.0f));
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 68, out, 1) == 1 && out[0] == 1,
            "camera accepts UI_SCENE_BLOCK_ENTITIES | UI_SCENE_GRAYSCALE");
        HostCallCodec.putLe32(cam, 8, ClientVfxCodec.UI_SCENE_ORTHO | flag);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 68, out, 1) == 1 && out[0] == 0,
            "camera still rejects ORTHO with UI_SCENE_BLOCK_ENTITIES");
        HostCallCodec.putLe32(cam, 8, 1 << 4);
        check(Mc264BlockScene.handleSyncCallUncheckedThread(ClientVfxCodec.SYNC_OP_UI_BLOCK_SCENE, cam, 68, out, 1) == 1 && out[0] == 0,
            "camera rejects unknown bit 4");

        Mc264BlockScene.endFrame();
        Mc264BlockScene.reset();
    }

    /** Isolated so compile-only 18-JAR {@code MARROW_MC264_CP} never triggers {@code Block.<clinit>}. */
    private static final class RuntimeBeChecks {
        private RuntimeBeChecks() {}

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

        static void run() throws IOException {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            RegistryAccess regs = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);

            int chestId = Block.getId(Blocks.CHEST.defaultBlockState());
            int signId = Block.getId(Blocks.OAK_SIGN.defaultBlockState());
            int stoneId = Block.getId(Blocks.STONE.defaultBlockState());
            check(chestId > 0 && signId > 0 && stoneId > 0, "vanilla state IDs resolved");

            // Scene with a chest at (1, 0, 2), an oak sign at (3, 1, 2), and a distant chest at (200, 0, 0).
            check(upsertMany(1, 11, new int[][] {
                { 1, 0, 2, chestId },
                { 3, 1, 2, signId },
                { 200, 0, 0, chestId },
                { 0, 0, 0, stoneId },
            }), "upsert BE scene");

            // Attach client-view sign text via syncBlockSceneBlockEntity.
            CompoundTag front = new CompoundTag();
            ListTag msgs = new ListTag();
            msgs.add(StringTag.valueOf("Room A"));
            msgs.add(StringTag.valueOf(""));
            msgs.add(StringTag.valueOf(""));
            msgs.add(StringTag.valueOf(""));
            front.put("messages", msgs);
            CompoundTag signTag = new CompoundTag();
            signTag.put("front_text", front);
            byte[] beReq = encodeBeNbt(1, 11, 3, 1, 2, signTag);
            byte[] out = new byte[1];
            check(Mc264BlockScene.syncBlockSceneBlockEntity(regs, beReq, beReq.length, out, 1) == 1 && out[0] == 1,
                "syncBlockSceneBlockEntity sets sign NBT");

            // Snapshot is cached and reuses identity; retained BEs have getLevel() == null.
            Mc264BlockScene.SceneBeSnapshot snap1 = Mc264BlockScene.snapshotBlockEntities(1, 11, regs);
            Mc264BlockScene.SceneBeSnapshot snap2 = Mc264BlockScene.snapshotBlockEntities(1, 11, regs);
            check(snap1 != null && snap1 == snap2 && snap1.entries().length == 3, "cachedBeSnapshot reused with 3 BEs");
            check(Mc264BlockScene.hasCachedBeRegsForTest(1, 11), "cachedBeRegs populated while valid");
            BlockEntity signBe = Mc264BlockScene.sceneBlockEntityAt(1, 11, 3, 1, 2);
            check(signBe instanceof SignBlockEntity sbe
                && sbe.getLevel() == null
                && "Room A".equals(sbe.getText(SignTextSlot.FRONT).getMessages(false).get(0).getString()),
                "retained sign keeps client-view text with null level");

            // Camera render state for explicit and orbit views.
            Matrix4f mv = Mc264BlockScene.buildExplicitCameraView(2.0f, 1.5f, 6.0f, 180.0f, 10.0f, new Matrix4f());
            CameraRenderState cam = Mc264BlockScene.buildUiCameraRenderState(mv, null, true, 2.0f, 1.5f, 6.0f, 180.0f, 10.0f, 256.0f);
            check(cam.initialized && cam.depthFar == 256.0f, "explicit cam initialized");
            checkNear(2.0, cam.pos.x, 1e-5, "explicit cam x");
            checkNear(1.5, cam.pos.y, 1e-5, "explicit cam y");
            checkNear(6.0, cam.pos.z, 1e-5, "explicit cam z");

            Matrix4f orbitMv = new Matrix4f().translate(0.0f, 0.0f, -10.0f).translate(-2.0f, -1.0f, -2.0f);
            CameraRenderState orbitCam = Mc264BlockScene.buildUiCameraRenderState(orbitMv, null, false, 0f, 0f, 1f, 0f, 0f, 256.0f);
            checkNear(2.0, orbitCam.pos.x, 1e-4, "orbit cam x");
            checkNear(1.0, orbitCam.pos.y, 1e-4, "orbit cam y");
            checkNear(12.0, orbitCam.pos.z, 1e-4, "orbit cam z");

            // Submit with recording renderer: distant chest at x=200 is culled in perspective, kept in ortho.
            List<String> seen = new ArrayList<>();
            List<Integer> lights = new ArrayList<>();
            BlockEntityRenderer<BlockEntity, BlockEntityRenderState> rec = new BlockEntityRenderer<>() {
                @Override public BlockEntityRenderState createRenderState() { return new BlockEntityRenderState(); }
                @Override public void extractRenderState(BlockEntity be, BlockEntityRenderState rs, float pt, Vec3 cp, ModelFeatureRenderer.CrumblingOverlay co) {
                    check(be.getLevel() == null, "renderer sees null level (never live world)");
                    check(pt == 0.0f, "non-ticking partialTick == 0");
                    BlockEntityRenderState.extractBase(be, rs, co);
                }
                @Override public void submit(BlockEntityRenderState rs, PoseStack ps, SubmitNodeCollector col, CameraRenderState c) {
                    Vector3f t = ps.last().pose().getTranslation(new Vector3f());
                    seen.add(Math.round(t.x) + "," + Math.round(t.y) + "," + Math.round(t.z));
                    lights.add(rs.lightCoords);
                }
                @Override public int getViewDistance() { return 64; }
            };
            SubmitNodeStorage storage = new SubmitNodeStorage();
            int drawnPersp = Mc264BlockScene.submitUiBlockEntities(snap1, be -> rec, cam, false, 16, storage, null);
            check(drawnPersp == 2 && seen.contains("1,0,2") && seen.contains("3,1,2") && !seen.contains("200,0,0"),
                "perspective submits 2 nearby BEs at scene-local coords and culls distant BE: " + seen);
            check(lights.stream().allMatch(l -> l == LightCoordsUtil.FULL_BRIGHT), "full-bright lightCoords applied");

            seen.clear();
            int drawnOrtho = Mc264BlockScene.submitUiBlockEntities(snap1, be -> rec, cam, true, 16, storage, null);
            check(drawnOrtho == 3 && seen.contains("200,0,0"), "ortho skips distance culling");

            // Budget cap respected.
            seen.clear();
            int drawnCapped = Mc264BlockScene.submitUiBlockEntities(snap1, be -> rec, cam, true, 1, storage, null);
            check(drawnCapped == 1 && seen.size() == 1, "budget cap stops at 1");

            // Throwing renderer (e.g. expecting a live Level) is isolated and leaves PoseStack balanced for siblings.
            BlockEntityRenderer<BlockEntity, BlockEntityRenderState> boom = new BlockEntityRenderer<>() {
                @Override public BlockEntityRenderState createRenderState() { return new BlockEntityRenderState(); }
                @Override public void extractRenderState(BlockEntity be, BlockEntityRenderState rs, float pt, Vec3 cp, ModelFeatureRenderer.CrumblingOverlay co) {
                    BlockEntityRenderState.extractBase(be, rs, co);
                }
                @Override public void submit(BlockEntityRenderState rs, PoseStack ps, SubmitNodeCollector col, CameraRenderState c) {
                    throw new NullPointerException("simulated null-level renderer failure");
                }
            };
            seen.clear();
            int drawnIso = Mc264BlockScene.submitUiBlockEntities(
                snap1, be -> (be instanceof SignBlockEntity) ? boom : rec, cam, false, 16, storage, null);
            check(drawnIso == 1 && seen.equals(List.of("1,0,2")), "throwing renderer isolated without breaking sibling: " + seen);

            // Scene replacement with stone-only clears BEs and nulls cachedBeRegs (no RegistryAccess leak).
            check(upsertSingle(1, 11, 0, 0, 0, stoneId), "replace scene with stone");
            check(!Mc264BlockScene.hasCachedBeRegsForTest(1, 11), "cachedBeRegs cleared on replace");
            check(!Mc264BlockScene.sceneHasBlockEntities(1, 11), "replaced scene has 0 BEs");
            check(Mc264BlockScene.snapshotBlockEntities(1, 11, regs) == null, "replaced scene snapshot is null");

            // clearAllBlockEntityData also nulls cachedBeRegs.
            check(upsertSingle(1, 12, 0, 0, 0, chestId), "upsert chest-only scene");
            check(Mc264BlockScene.snapshotBlockEntities(1, 12, regs) != null, "chest-only snapshot built");
            check(Mc264BlockScene.hasCachedBeRegsForTest(1, 12), "cachedBeRegs set");
            Mc264BlockScene.clearAllBlockEntityData();
            check(!Mc264BlockScene.hasCachedBeRegsForTest(1, 12), "cachedBeRegs cleared by clearAllBlockEntityData");
        }
    }
}
