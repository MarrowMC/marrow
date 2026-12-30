package com.marrow.mc264;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.MimicCodec;
import com.marrow.hostcore.MimicCodec.SetMaterialsCmd;
import com.marrow.hostcore.MimicCodec.SetMimicCmd;
import com.marrow.hostcore.Xxh64;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.serialization.DataResult;
import com.mojang.serialization.JsonOps;
import com.mojang.serialization.Lifecycle;
import com.mojang.serialization.MapCodec;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import javax.imageio.ImageIO;
import net.minecraft.SharedConstants;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.renderer.PlayerSkinRenderCache;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.block.dispatch.ModelState;
import net.minecraft.client.renderer.blockentity.BannerRenderer;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.SpecialModelWrapper;
import net.minecraft.client.renderer.item.properties.conditional.ConditionalItemModelProperty;
import net.minecraft.client.renderer.special.ShieldSpecialRenderer;
import net.minecraft.client.renderer.special.SpecialModelRenderer;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.UnbakedModel;
import net.minecraft.client.resources.model.cuboid.MissingCuboidModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.MaterialBaker;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.HolderOwner;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.component.DataComponentInitializers;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceProvider;
import net.minecraft.util.CommonColors;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.item.DyeColor;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.item.component.TypedEntityData;
import net.minecraft.world.level.block.entity.BannerPattern;
import net.minecraft.world.level.block.entity.BannerPatternLayers;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.entity.BlockEntityTypes;
import org.joml.Vector3f;
import org.joml.Vector3fc;

/** Unit tests for {@link MimicCodec}, {@link BlockFactsCodec} occlusion flags, and {@link Mc264MimicModels} table lifecycle. */
public final class Mc264MimicModelsTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkNear(float got, float want, float eps, String msg) {
        checks++;
        if (!Float.isFinite(got) || Math.abs(got - want) > eps) {
            throw new AssertionError("FAIL: " + msg + " (got " + got + ", want " + want + ")");
        }
    }

    private static byte[] mimicPkt(int slot, int dim, int x, int y, int z, int stateId) {
        ByteBuffer bb = ByteBuffer.allocate(32).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, MimicCodec.MRHI_RES_BLOCK_MIMIC);
        bb.putInt(4, slot);
        bb.putInt(8, dim);
        bb.putInt(12, x);
        bb.putInt(16, y);
        bb.putInt(20, z);
        bb.putInt(24, stateId);
        return bb.array();
    }

    private static byte[] clearPkt(int slot) {
        ByteBuffer bb = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(0, MimicCodec.MRHI_RES_BLOCK_MIMIC_CLEAR);
        bb.putInt(4, slot);
        return bb.array();
    }

    private static byte[] tintBatchReq(int slot, int dim, int tintRgba, int... coords) {
        int count = coords.length / 3;
        byte[] req = new byte[16 + count * 12];
        HostCallCodec.putLe32(req, 0, slot);
        HostCallCodec.putLe32(req, 4, dim);
        HostCallCodec.putLe32(req, 8, tintRgba);
        HostCallCodec.putLe32(req, 12, count);
        for (int i = 0; i < count * 3; i++) {
            HostCallCodec.putLe32(req, 16 + i * 4, coords[i]);
        }
        return req;
    }

    public static void main(String[] args) {
        check(BlockFactsCodec.BLOCK_OCCLUDES == 8192, "BLOCK_OCCLUDES == 1<<13");
        check(BlockFactsCodec.BLOCK_FULL_CUBE == 16384, "BLOCK_FULL_CUBE == 1<<14");

        // UV remapping & clamping.
        checkNear(MimicCodec.remapUv(0.15f, 0.1f, 0.2f, 0.5f, 0.7f), 0.6f, 1e-6f, "remap midpoint");
        checkNear(MimicCodec.remapUv(0.0f, 0.1f, 0.2f, 0.5f, 0.7f), 0.5f, 1e-6f, "remap clamp lo");
        checkNear(MimicCodec.remapUv(0.9f, 0.1f, 0.2f, 0.5f, 0.7f), 0.7f, 1e-6f, "remap clamp hi");

        // Position pack/unpack including negative coords.
        long pk = Mc264MimicModels.packPos(-12345, -60, 98765);
        check(Mc264MimicModels.unpackX(pk) == -12345, "unpackX");
        check(Mc264MimicModels.unpackY(pk) == -60, "unpackY");
        check(Mc264MimicModels.unpackZ(pk) == 98765, "unpackZ");

        // MCP1 material overrides text + @face suffix.
        Map<String, String> parsed = MimicCodec.parseMaterialOverridesText(
            "side=minecraft:oak_planks\ntrim=minecraft:gold_block;front=minecraft:grass_block@up\nbad\n".getBytes(StandardCharsets.UTF_8));
        check(parsed.size() == 3, "parsed 3 entries");
        check("minecraft:gold_block".equals(parsed.get("trim")), "trim entry");
        check(MimicCodec.parseFaceSuffix(parsed.get("front")) == 1, "face suffix @up");
        check("minecraft:grass_block".equals(MimicCodec.stripFaceSuffix(parsed.get("front"))), "strip @up");

        // Codec validation.
        SetMimicCmd sm = MimicCodec.decodeSetMimic(ByteBuffer.wrap(mimicPkt(3, 0, 1, 64, 2, 42)));
        check(sm != null && sm.modSlot() == 3 && sm.mimicStateId() == 42, "decodeSetMimic");
        check(MimicCodec.decodeSetMimic(ByteBuffer.wrap(mimicPkt(3, 0, 1, 64, 2, -1))) == null, "reject stateId=-1");
        check(MimicCodec.decodeSetMimic(ByteBuffer.wrap(mimicPkt(1023, 0, 1, 64, 2, 1))) != null, "accept slot=1023");
        check(MimicCodec.decodeSetMimic(ByteBuffer.wrap(mimicPkt(1024, 0, 1, 64, 2, 1))) == null, "reject slot=1024");

        ByteBuffer mb = ByteBuffer.allocate(32 + 24).order(ByteOrder.LITTLE_ENDIAN);
        mb.putInt(0, MimicCodec.MRHI_RES_BLOCK_MATERIALS);
        mb.putInt(4, 1);
        mb.putInt(12, 2); mb.putInt(16, 65); mb.putInt(20, 3);
        mb.putInt(24, MimicCodec.FLAG_ALLOW_TRANSLUCENT);
        mb.putInt(28, 1);
        mb.putLong(32 + 8, 0x1234L);
        mb.put(32 + 20, (byte) MimicCodec.MATCH_TINT_INDEX);
        mb.put(32 + 21, (byte) 2);
        mb.put(32 + 22, (byte) MimicCodec.FACE_AUTO);
        SetMaterialsCmd mc = MimicCodec.decodeSetMaterials(mb);
        check(mc != null && mc.slots().size() == 1 && mc.slots().get(0).matchArg() == 2, "decodeSetMaterials");
        mb.putInt(24, 0x80);
        check(MimicCodec.decodeSetMaterials(mb) == null, "reject unknown flag");

        // Table lifecycle & per-slot clear through RenderpearlWorldBridge.setMimicSink.
        Mc264MimicModels.reset();
        try (RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.setMimicSink(bb -> Mc264MimicModels.applyResourcePacket(bb, null, null));
            bridge.enqueueResourceCommand(mimicPkt(1, 0, 0, 64, 0, 10));
            bridge.enqueueResourceCommand(mimicPkt(2, 0, 1, 64, 0, 20));
            check(Mc264MimicModels.totalOverrideCount() == 2 && Mc264MimicModels.hasAnyOverrides(), "2 overrides added");
            bridge.enqueueResourceCommand(clearPkt(1));
            check(Mc264MimicModels.totalOverrideCount() == 1, "clear slot 1 keeps slot 2");
            bridge.enqueueResourceCommand(mimicPkt(2, 0, 1, 64, 0, 0));
            check(Mc264MimicModels.totalOverrideCount() == 0 && !Mc264MimicModels.hasAnyOverrides(), "stateId=0 clears");
            bridge.enqueueResourceCommand(mimicPkt(2, 0, 1, 64, 0, 20));
            bridge.enqueueResourceCommand(clearPkt(MimicCodec.ALL_SLOTS));
            check(Mc264MimicModels.totalOverrideCount() == 0 && !Mc264MimicModels.hasAnyOverrides(), "ALL_SLOTS clears");

            // #839: async MRHI_RES_BLOCK_MIMIC_CLEAR draining after synchronous set_block_tint_batch
            // must preserve per-position block tints (with 0 mimics, with active mimics/materials, and ALL_SLOTS).
            byte[] out = new byte[4];
            byte[] t5 = tintBatchReq(5, 0, 0xFF3366FF, 1, 64, 2);
            byte[] t6 = tintBatchReq(6, 0, 0x96FFC8FF, 3, 64, 4);
            check(Mc264MimicModels.syncSetBlockTintBatch(null, t5, t5.length, out, out.length) == 4
                && HostCallCodec.getLe32(out, 0) == 1, "#839 set slot 5 tint");
            check(Mc264MimicModels.syncSetBlockTintBatch(null, t6, t6.length, out, out.length) == 4
                && HostCallCodec.getLe32(out, 0) == 1, "#839 set slot 6 tint");
            bridge.enqueueResourceCommand(clearPkt(5));
            check(Mc264MimicModels.totalTintCount() == 2 && Mc264MimicModels.hasAnyTints(),
                "#839 clear_block_mimics with 0 mimics keeps tints");
            check(new Mc264MimicModels.TintEntry(5, 0xFFFF3366).equals(Mc264MimicModels.tintAt(0, 1, 64, 2)),
                "#839 slot 5 tint ARGB intact");
            check(new Mc264MimicModels.TintEntry(6, 0xFF96FFC8).equals(Mc264MimicModels.tintAt(0, 3, 64, 4)),
                "#839 slot 6 tint ARGB intact");

            // Active mimic + material override on slot 5 (including overlapping coord) and mimic on slot 6.
            bridge.enqueueResourceCommand(mimicPkt(5, 0, 1, 64, 2, 42));
            mb.putInt(4, 5);
            mb.putInt(24, MimicCodec.FLAG_ALLOW_TRANSLUCENT);
            bridge.enqueueResourceCommand(mb.array().clone());
            bridge.enqueueResourceCommand(mimicPkt(6, 0, 3, 64, 4, 99));
            check(Mc264MimicModels.totalOverrideCount() == 3, "#839 3 mimic/material overrides added");
            bridge.enqueueResourceCommand(clearPkt(5));
            check(Mc264MimicModels.totalOverrideCount() == 1, "#839 clear slot 5 drops slot 5 mimics only");
            check(Mc264MimicModels.totalTintCount() == 2
                && new Mc264MimicModels.TintEntry(5, 0xFFFF3366).equals(Mc264MimicModels.tintAt(0, 1, 64, 2)),
                "#839 clear slot 5 with active mimics keeps slot 5 tint");

            // Single-position mimic clear (stateId=0) and ALL_SLOTS clear also preserve tints.
            bridge.enqueueResourceCommand(mimicPkt(6, 0, 3, 64, 4, 0));
            check(Mc264MimicModels.totalOverrideCount() == 0
                && new Mc264MimicModels.TintEntry(6, 0xFF96FFC8).equals(Mc264MimicModels.tintAt(0, 3, 64, 4)),
                "#839 stateId=0 keeps overlapping tint");
            bridge.enqueueResourceCommand(mimicPkt(5, 0, 1, 64, 2, 42));
            bridge.enqueueResourceCommand(clearPkt(MimicCodec.ALL_SLOTS));
            check(Mc264MimicModels.totalOverrideCount() == 0 && !Mc264MimicModels.hasAnyOverrides(),
                "#839 ALL_SLOTS drops mimics");
            check(Mc264MimicModels.totalTintCount() == 2 && Mc264MimicModels.hasAnyTints(),
                "#839 ALL_SLOTS mimic clear keeps tints");

            // Explicit set_block_tint_batch(0, 0, []) clears only slot 5 tints and keeps slot 5 mimics.
            bridge.enqueueResourceCommand(mimicPkt(5, 0, 1, 64, 2, 42));
            byte[] clrT5 = tintBatchReq(5, 0, 0);
            check(Mc264MimicModels.syncSetBlockTintBatch(null, clrT5, clrT5.length, out, out.length) == 4
                && HostCallCodec.getLe32(out, 0) == 1, "#839 explicit slot 5 tint clear");
            check(Mc264MimicModels.tintAt(0, 1, 64, 2) == null
                && Mc264MimicModels.totalTintCount() == 1
                && Mc264MimicModels.totalOverrideCount() == 1,
                "#839 explicit tint clear keeps slot 6 tint and slot 5 mimic");

            // Per-slot lifecycle cleanup via Mc264ClientParticles.clearSlot clears slot 6 tints.
            Mc264ClientParticles.clearSlot(6);
            check(Mc264MimicModels.totalTintCount() == 0 && !Mc264MimicModels.hasAnyTints()
                && Mc264MimicModels.totalOverrideCount() == 1,
                "#839 client VFX clearSlot clears slot 6 tint only");

            // Full reset (disconnect, world swap, pack swap, shutdown, uninstall) clears both tables.
            check(Mc264MimicModels.syncSetBlockTintBatch(null, t5, t5.length, out, out.length) == 4, "#839 re-add tint");
            Mc264MimicModels.reset();
            check(Mc264MimicModels.totalOverrideCount() == 0 && !Mc264MimicModels.hasAnyOverrides()
                && Mc264MimicModels.totalTintCount() == 0 && !Mc264MimicModels.hasAnyTints(),
                "#839 reset clears mimics and tints");
        } finally {
            Mc264MimicModels.reset();
        }
        testEntityItemRendererPure();
        testPatternedRendererPure();
        testComponentNbtPropertyPure();
        boolean ranEntityItemBoot = false;
        if (hasBootstrapRuntimeDeps()) {
            EntityItemBootstrapChecks.run();
            PatternedBootstrapChecks.run();
            ComponentNbtBootstrapChecks.run();
            ranEntityItemBoot = true;
        } else {
            System.out.println("[Mc264MimicModelsTest] NOTE: skipped EntityItemBootstrapChecks/PatternedBootstrapChecks/ComponentNbtBootstrapChecks (compile-only MARROW_MC264_CP)");
        }
        // #4100: SYNC_OP_SET_BLOCK_QUADS validation, ownership, replace, chunk unload, reload epoch, and quota.
        {
            Mc264MimicModels.reset();
            byte[] out4 = new byte[4];
            long hStone = Xxh64.hash("minecraft:stone");
            java.util.function.BiFunction<int[], Integer, byte[]> mkReq = (meta, cnt) -> {
                byte[] b = new byte[com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_SYNC_HDR_BYTES
                    + cnt * com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_WIRE_BYTES];
                ByteBuffer bb = ByteBuffer.wrap(b).order(ByteOrder.LITTLE_ENDIAN);
                for (int i = 0; i < 6; i++) bb.putInt(i * 4, meta[i]);
                bb.putInt(24, cnt);
                for (int q = 0; q < cnt; q++) {
                    int o = 28 + q * 104;
                    float[] ps = { 0f, 0f, 0f, 0f, 1f, 0f, 1f, 1f, 0f, 1f, 0f, 0f };
                    for (int k = 0; k < 12; k++) bb.putFloat(o + k * 4, ps[k]);
                    float[] uvs = { 0f, 0f, 0f, 1f, 1f, 1f, 1f, 0f };
                    for (int k = 0; k < 8; k++) bb.putFloat(o + 48 + k * 4, uvs[k]);
                    bb.putLong(o + 80, hStone);
                    bb.putInt(o + 88, 0);
                    bb.putInt(o + 92, 0xFFFF_FFFF);
                    bb.put(o + 96, (byte) 2);
                    bb.put(o + 97, (byte) 255);
                    bb.put(o + 98, (byte) 255);
                    bb.put(o + 99, (byte) 0);
                    bb.put(o + 100, (byte) 0);
                    bb.put(o + 101, (byte) 0);
                    bb.putShort(o + 102, (short) 0);
                }
                return b;
            };
            byte[] r1 = mkReq.apply(new int[] { 1, 0, 5, 64, 5, 0 }, 3);
            check(Mc264MimicModels.syncSetBlockQuads(null, r1, r1.length, out4, 4) == 4
                && HostCallCodec.getLe32(out4, 0) == com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_OK, "i4100: set 3 quads");
            check(Mc264MimicModels.totalBlockQuadPositions() == 1 && Mc264MimicModels.totalBlockQuadCount() == 3, "i4100: counts 1/3");
            // Replace same position updates quad count accurately (3 -> 1).
            byte[] r1b = mkReq.apply(new int[] { 1, 0, 5, 64, 5, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_FLAG_KEEP_BASE }, 1);
            check(Mc264MimicModels.syncSetBlockQuads(null, r1b, r1b.length, out4, 4) == 4
                && HostCallCodec.getLe32(out4, 0) == 0 && Mc264MimicModels.totalBlockQuadCount() == 1, "i4100: replace 3->1");
            // Another slot cannot overwrite or clear.
            byte[] rOther = mkReq.apply(new int[] { 2, 0, 5, 64, 5, 0 }, 1);
            Mc264MimicModels.syncSetBlockQuads(null, rOther, rOther.length, out4, 4);
            check(HostCallCodec.getLe32(out4, 0) == com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_OWNED, "i4100: ERR_OWNED");
            // Invalid coord / UV / pad rejected without altering counts.
            byte[] rBad = mkReq.apply(new int[] { 1, 0, 6, 64, 5, 0 }, 1);
            ByteBuffer.wrap(rBad).order(ByteOrder.LITTLE_ENDIAN).putFloat(28, Float.NaN);
            Mc264MimicModels.syncSetBlockQuads(null, rBad, rBad.length, out4, 4);
            check(HostCallCodec.getLe32(out4, 0) == com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_INVALID, "i4100: NaN rejected");
            // Chunk unload discards (0, 0) only, keeping (2, 0).
            byte[] rFar = mkReq.apply(new int[] { 1, 0, 33, 64, 1, 0 }, 2);
            Mc264MimicModels.syncSetBlockQuads(null, rFar, rFar.length, out4, 4);
            check(Mc264MimicModels.onClientChunkUnloaded(0, 0, 0) == 1
                && Mc264MimicModels.totalBlockQuadPositions() == 1
                && Mc264MimicModels.totalBlockQuadCount() == 2, "i4100: chunk unload isolated");
            // Resource reload bumps epoch (requires full runtime CP for Mc264LayeredItemModel/Identifier <clinit>).
            if (ranEntityItemBoot) {
                int ep0 = Mc264MimicModels.blockQuadModelEpoch();
                Mc264MimicModels.onModelsReloaded(null);
                check(Mc264MimicModels.blockQuadModelEpoch() == ep0 + 1, "i4100: reload bumps epoch");
            }
            // CLEAR_SLOT clears slot 1.
            byte[] rClr = mkReq.apply(new int[] { 1, 0, 0, 0, 0, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_FLAG_CLEAR_SLOT }, 0);
            Mc264MimicModels.syncSetBlockQuads(null, rClr, rClr.length, out4, 4);
            check(HostCallCodec.getLe32(out4, 0) == 0 && Mc264MimicModels.totalBlockQuadPositions() == 0
                && Mc264MimicModels.totalBlockQuadCount() == 0, "i4100: CLEAR_SLOT");
            // Per-slot quad quota (512 * 256 = 131,072 OK; +1 -> ERR_QUOTA).
            byte[] r256 = mkReq.apply(new int[] { 3, 0, 0, 64, 0, 0 }, 256);
            ByteBuffer bb256 = ByteBuffer.wrap(r256).order(ByteOrder.LITTLE_ENDIAN);
            for (int i = 0; i < 512; i++) {
                bb256.putInt(8, i);
                Mc264MimicModels.syncSetBlockQuads(null, r256, r256.length, out4, 4);
                check(HostCallCodec.getLe32(out4, 0) == 0, "i4100: quota fill " + i);
            }
            byte[] rOver = mkReq.apply(new int[] { 3, 0, 512, 64, 0, 0 }, 1);
            Mc264MimicModels.syncSetBlockQuads(null, rOver, rOver.length, out4, 4);
            check(HostCallCodec.getLe32(out4, 0) == com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_QUOTA, "i4100: ERR_QUOTA");
            Mc264MimicModels.reset();
            check(Mc264MimicModels.totalBlockQuadPositions() == 0 && Mc264MimicModels.totalBlockQuadCount() == 0, "i4100: reset");
        }
        System.out.println("[Mc264MimicModelsTest] PASS (" + checks + " checks, entityItemBootstrap=" + ranEntityItemBoot + ")");
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264MimicModelsTest.class.getClassLoader();
        return cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/authlib/GameProfile.class") != null
            && cl.getResource("io/netty/handler/codec/ByteToMessageDecoder.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null;
    }

    /** #906: Pure codec, bounds, MCP1, LRU, lifecycle, pose-unwind, and recursion-guard checks (18-JAR CP). */
    private static void testEntityItemRendererPure() {
        Mc264EntityItemRenderer.reset();
        try {
            // 1. Config & SpecialUnbaked codec defaults and round-trip.
            DataResult<Mc264EntityItemRenderer.SpecialUnbaked> defRes =
                Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, new JsonObject());
            check(defRes.isSuccess(), "#906 empty JSON decodes default SpecialUnbaked: " + defRes);
            Mc264EntityItemRenderer.Config defCfg = defRes.getOrThrow().config();
            check(Mc264EntityItemRenderer.DEFAULT_ENTITY_KEY.equals(defCfg.entityKey()), "#906 default entity_key");
            checkNear(defCfg.scale(), Mc264EntityItemRenderer.DEFAULT_SCALE, 1e-6f, "#906 default scale");
            check(List.of(0.0f, 0.0f, 0.0f).equals(defCfg.offset()), "#906 default offset");
            check(List.of(0.0f, 0.0f, 0.0f).equals(defCfg.rotation()), "#906 default rotation");

            JsonElement customJson = JsonParser.parseString(
                "{\"entity_key\":\"demo:captured\",\"scale\":0.75,\"offset\":[0.1,-0.2,0.25],\"rotation\":[15,-35,5]}");
            DataResult<Mc264EntityItemRenderer.SpecialUnbaked> parsed =
                Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, customJson);
            check(parsed.isSuccess(), "#906 custom SpecialUnbaked parses: " + parsed);
            Mc264EntityItemRenderer.SpecialUnbaked unbaked = parsed.getOrThrow();
            check(unbaked.type() == Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC, "#906 SpecialUnbaked.type()");
            DataResult<JsonElement> encoded =
                Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec().encodeStart(JsonOps.INSTANCE, unbaked);
            check(encoded.isSuccess(), "#906 SpecialUnbaked encodes: " + encoded);
            DataResult<Mc264EntityItemRenderer.SpecialUnbaked> reparsed =
                Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, encoded.getOrThrow());
            check(reparsed.isSuccess() && unbaked.equals(reparsed.getOrThrow()), "#906 SpecialUnbaked round-trip");

            // 2. Codec validation & bounds rejection (plus exact boundary acceptance).
            String[] validEdge = {
                "{\"scale\":0.01}",
                "{\"scale\":4.0}",
                "{\"offset\":[-4.0,0.0,4.0]}",
                "{\"rotation\":[-360.0,0.0,360.0]}"
            };
            for (String js : validEdge) {
                check(Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec()
                    .parse(JsonOps.INSTANCE, JsonParser.parseString(js)).isSuccess(),
                    "#906 accepts boundary config: " + js);
            }
            String longKey = "a".repeat(Mc264EntityItemRenderer.MAX_ENTITY_KEY_LEN + 1);
            String[] invalidConfigs = {
                "{\"entity_key\":\"\"}",
                "{\"entity_key\":\"   \"}",
                "{\"entity_key\":\"bad\\nkey\"}",
                "{\"entity_key\":\"" + longKey + "\"}",
                "{\"scale\":0.0}",
                "{\"scale\":-0.5}",
                "{\"scale\":0.009}",
                "{\"scale\":4.01}",
                "{\"offset\":[0,0]}",
                "{\"offset\":[0,0,0,0]}",
                "{\"offset\":[4.1,0,0]}",
                "{\"offset\":[0,-4.1,0]}",
                "{\"rotation\":[0,0]}",
                "{\"rotation\":[360.5,0,0]}",
                "{\"rotation\":[0,-361,0]}"
            };
            for (String js : invalidConfigs) {
                check(Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC.codec()
                    .parse(JsonOps.INSTANCE, JsonParser.parseString(js)).isError(),
                    "#906 rejects invalid config: " + js.substring(0, Math.min(48, js.length())));
            }
            boolean threwNan = false;
            try {
                new Mc264EntityItemRenderer.Config("marrow:entity_preview", Float.NaN,
                    List.of(0f, 0f, 0f), List.of(0f, 0f, 0f));
            } catch (IllegalArgumentException expected) {
                threwNan = true;
            }
            check(threwNan, "#906 Config rejects NaN scale");
            boolean threwInf = false;
            try {
                new Mc264EntityItemRenderer.Config("marrow:entity_preview", 0.5f,
                    List.of(Float.POSITIVE_INFINITY, 0f, 0f), List.of(0f, 0f, 0f));
            } catch (IllegalArgumentException expected) {
                threwInf = true;
            }
            check(threwInf, "#906 Config rejects infinite offset");

            // 3. Entity ID normalization and forbidden IDs.
            check("minecraft:cow".equals(Mc264EntityItemRenderer.normalizeEntityId("cow")), "#906 normalize bare id");
            check("minecraft:cow".equals(Mc264EntityItemRenderer.normalizeEntityId(" minecraft:cow ")), "#906 trim id");
            check("demo:sub/mob_1".equals(Mc264EntityItemRenderer.normalizeEntityId("demo:sub/mob_1")), "#906 mod id");
            for (String bad : new String[] {
                null, "", "   ", "minecraft:player", "player",
                "minecraft:command_block_minecart", "minecraft:spawner_minecart",
                "minecraft:lightning_bolt", "minecraft:marker", "minecraft:fishing_bobber",
                "Minecraft:Cow", "a:b:c", ":cow", "minecraft:", "bad/ns:cow",
                "demo:" + "x".repeat(Mc264EntityItemRenderer.MAX_ENTITY_ID_LEN)
            }) {
                check(Mc264EntityItemRenderer.normalizeEntityId(bad) == null, "#906 rejects entity id: " + bad);
            }

            // 4. UTF-8 byte-length and unpaired surrogate guard.
            check(!Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("abc", 3), "#906 utf8 exact fit");
            check(Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("abcd", 3), "#906 utf8 overflow");
            check(Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("\u00E9\u00E9", 3), "#906 utf8 2-byte overflow");
            check(!Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("\uD83D\uDE00", 4), "#906 utf8 valid pair");
            check(Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("\uD83D", 10), "#906 utf8 lone high surrogate");
            check(Mc264EntityItemRenderer.utf8ByteLengthInvalidOrExceeds("\uDE00", 10), "#906 utf8 lone low surrogate");

            // 5. Pure MCP1 raw payload decoding.
            byte[] idBytes = "minecraft:sheep".getBytes(StandardCharsets.UTF_8);
            var rId = Mc264EntityItemRenderer.decodeMcp1Raw(idBytes, 0, idBytes.length);
            check(rId != null && "minecraft:sheep".equals(rId.entityId()) && rId.entityHash() == 0L
                && rId.rawSnbt().isEmpty(), "#906 mcp1 UTF-8 id");

            byte[] id8 = "mod:wolf".getBytes(StandardCharsets.UTF_8);
            check(id8.length == 8, "#906 mod:wolf is 8 bytes");
            var rId8 = Mc264EntityItemRenderer.decodeMcp1Raw(id8, 0, 8);
            check(rId8 != null && "mod:wolf".equals(rId8.entityId()), "#906 mcp1 8-byte id preferred over hash");

            byte[] forbId = "minecraft:player".getBytes(StandardCharsets.UTF_8);
            check(Mc264EntityItemRenderer.decodeMcp1Raw(forbId, 0, forbId.length) == null,
                "#906 mcp1 rejects forbidden id");

            long cowHash = Xxh64.hash("minecraft:cow");
            byte[] hash8 = new byte[8];
            HostCallCodec.putLe64(hash8, 0, cowHash);
            var rHash = Mc264EntityItemRenderer.decodeMcp1Raw(hash8, 0, 8);
            check(rHash != null && rHash.entityHash() == cowHash && rHash.entityId().isEmpty(),
                "#906 mcp1 8-byte LE hash");
            check(Mc264EntityItemRenderer.decodeMcp1Raw(new byte[8], 0, 8) == null, "#906 mcp1 rejects zero hash");

            byte[] snbtBytes = "  {id:\"minecraft:sheep\",Color:14b} \n".getBytes(StandardCharsets.UTF_8);
            var rSnbt = Mc264EntityItemRenderer.decodeMcp1Raw(snbtBytes, 0, snbtBytes.length);
            check(rSnbt != null && "{id:\"minecraft:sheep\",Color:14b}".equals(rSnbt.rawSnbt()),
                "#906 mcp1 UTF-8 SNBT");

            byte[] snbt8 = "{id:cow}".getBytes(StandardCharsets.UTF_8);
            var rSnbt8 = Mc264EntityItemRenderer.decodeMcp1Raw(snbt8, 0, snbt8.length);
            check(rSnbt8 != null && "{id:cow}".equals(rSnbt8.rawSnbt()), "#906 mcp1 8-byte SNBT");

            byte[] tailSnbt = "{Color:14b}".getBytes(StandardCharsets.UTF_8);
            byte[] hashPlusSnbt = new byte[8 + tailSnbt.length];
            HostCallCodec.putLe64(hashPlusSnbt, 0, cowHash);
            System.arraycopy(tailSnbt, 0, hashPlusSnbt, 8, tailSnbt.length);
            var rBoth = Mc264EntityItemRenderer.decodeMcp1Raw(hashPlusSnbt, 0, hashPlusSnbt.length);
            check(rBoth != null && rBoth.entityHash() == cowHash && "{Color:14b}".equals(rBoth.rawSnbt()),
                "#906 mcp1 hash + SNBT");

            byte[] zeroHashPlusSnbt = hashPlusSnbt.clone();
            HostCallCodec.putLe64(zeroHashPlusSnbt, 0, 0L);
            check(Mc264EntityItemRenderer.decodeMcp1Raw(zeroHashPlusSnbt, 0, zeroHashPlusSnbt.length) == null,
                "#906 mcp1 rejects zero hash + SNBT");

            byte[] badUtf8 = new byte[] { '{', 'a', ':', '"', (byte) 0xFF, '"', '}', ' ', ' ' };
            check(Mc264EntityItemRenderer.decodeMcp1Raw(badUtf8, 0, badUtf8.length) == null,
                "#906 mcp1 rejects malformed UTF-8 SNBT");

            String deep = "{a:".repeat(Mc264EntityItemRenderer.MAX_NBT_DEPTH + 1) + "1"
                + "}".repeat(Mc264EntityItemRenderer.MAX_NBT_DEPTH + 1);
            byte[] deepBytes = deep.getBytes(StandardCharsets.UTF_8);
            check(Mc264EntityItemRenderer.decodeMcp1Raw(deepBytes, 0, deepBytes.length) == null,
                "#906 mcp1 rejects overly deep SNBT");

            byte[] huge = ("{a:\"" + "x".repeat(Mc264EntityItemRenderer.MAX_SNBT_BYTES) + "\"}")
                .getBytes(StandardCharsets.UTF_8);
            check(Mc264EntityItemRenderer.decodeMcp1Raw(huge, 0, huge.length) == null,
                "#906 mcp1 rejects oversized SNBT");
            check(Mc264EntityItemRenderer.decodeMcp1Raw(idBytes, 1, idBytes.length) == null,
                "#906 mcp1 rejects out-of-bounds slice");

            // 6. Fit-scale math, extents, and PoseStack unwind.
            checkNear(Mc264EntityItemRenderer.computeFitScale(0.62f, 0.6f, 2.0f), 0.31f, 1e-6f, "#906 fit tall mob");
            checkNear(Mc264EntityItemRenderer.computeFitScale(0.62f, 4.0f, 4.0f), 0.155f, 1e-6f, "#906 fit large mob");
            checkNear(Mc264EntityItemRenderer.computeFitScale(0.5f, 0.2f, 0.2f), 1.0f, 1e-6f, "#906 fit tiny floor");
            checkNear(Mc264EntityItemRenderer.computeFitScale(Float.NaN, Float.NaN, -1f),
                Mc264EntityItemRenderer.DEFAULT_SCALE, 1e-6f, "#906 fit non-finite fallback");

            SpecialModelRenderer<Mc264EntityItemRenderer.RenderArg> baked = unbaked.bake(null);
            List<Vector3fc> ext = new ArrayList<>();
            baked.getExtents(ext::add);
            check(ext.size() == 8, "#906 getExtents emits 8 corners");
            float minX = Float.POSITIVE_INFINITY;
            float maxX = Float.NEGATIVE_INFINITY;
            for (Vector3fc v : ext) {
                minX = Math.min(minX, v.x());
                maxX = Math.max(maxX, v.x());
            }
            checkNear(minX, 0.5f + 0.1f - 0.375f, 1e-5f, "#906 extents minX");
            checkNear(maxX, 0.5f + 0.1f + 0.375f, 1e-5f, "#906 extents maxX");

            PoseStack ps = new PoseStack();
            ps.pushPose();
            PoseStack.Pose saved = ps.last();
            ps.pushPose();
            ps.pushPose();
            Mc264EntityItemRenderer.unwindPoseStack(ps, saved);
            check(ps.last() == saved && !ps.isEmpty(), "#906 unwindPoseStack restores exact depth");
            ps.popPose();
            check(ps.isEmpty(), "#906 PoseStack balanced");

            // 7. Bounded LRU, failure cache eviction, epoch bumps, and Mc264MimicModels.reset propagation.
            Map<Integer, String> lru = Mc264EntityItemRenderer.newBoundedLru(2);
            lru.put(1, "a");
            lru.put(2, "b");
            check("a".equals(lru.get(1)), "#906 LRU touch 1");
            lru.put(3, "c");
            check(lru.size() == 2 && lru.containsKey(1) && !lru.containsKey(2) && lru.containsKey(3),
                "#906 LRU evicts least-recently-used");

            for (int i = 0; i < Mc264EntityItemRenderer.MAX_FAILED_SPECS + 20; i++) {
                Mc264EntityItemRenderer.markFailed(
                    new Mc264EntityItemRenderer.EntitySpec("demo:bad_" + i, 0L, ""));
            }
            check(Mc264EntityItemRenderer.failedCacheSize() == Mc264EntityItemRenderer.MAX_FAILED_SPECS,
                "#906 FAILED_CACHE bounded");
            check(!Mc264EntityItemRenderer.isFailed(
                new Mc264EntityItemRenderer.EntitySpec("demo:bad_0", 0L, "")), "#906 oldest failure evicted");
            check(Mc264EntityItemRenderer.isFailed(
                new Mc264EntityItemRenderer.EntitySpec(
                    "demo:bad_" + (Mc264EntityItemRenderer.MAX_FAILED_SPECS + 19), 0L, "")),
                "#906 newest failure retained");

            long e0 = Mc264EntityItemRenderer.cacheEpoch();
            Mc264EntityItemRenderer.onModelsReloaded();
            long e1 = Mc264EntityItemRenderer.cacheEpoch();
            check(e1 > e0 && Mc264EntityItemRenderer.failedCacheSize() == 0
                && Mc264EntityItemRenderer.entityCacheSize() == 0, "#906 onModelsReloaded clears and bumps epoch");

            Mc264EntityItemRenderer.markFailed(new Mc264EntityItemRenderer.EntitySpec("demo:x", 0L, ""));
            Mc264MimicModels.reset();
            long e2 = Mc264EntityItemRenderer.cacheEpoch();
            check(e2 > e1 && Mc264EntityItemRenderer.failedCacheSize() == 0,
                "#906 Mc264MimicModels.reset clears entity item caches and bumps epoch");

            // RenderArg equality includes epoch so GuiItemAtlas invalidates across resets/reloads.
            var specA = new Mc264EntityItemRenderer.EntitySpec("minecraft:cow", 0L, "");
            check(!new Mc264EntityItemRenderer.RenderArg(specA, e1)
                .equals(new Mc264EntityItemRenderer.RenderArg(specA, e2)), "#906 RenderArg differs across epochs");
            check(new Mc264EntityItemRenderer.RenderArg(specA, e2)
                .equals(new Mc264EntityItemRenderer.RenderArg(specA, e2)), "#906 RenderArg equal within epoch");

            // 8. Null / recursion-guard safety and BoatRenderState preparation.
            check(baked.extractArgument(null) == null, "#906 extractArgument(null) == null");
            baked.submit(null, ps, null, 0x00F0_00F0, 0, false, 0);
            check(!Mc264EntityItemRenderer.isRendering(), "#906 not rendering initially");
            Mc264EntityItemRenderer.runWithRenderGuardForTest(() -> {
                check(Mc264EntityItemRenderer.isRendering(), "#906 render guard active");
                check(baked.extractArgument(null) == null, "#906 guarded extractArgument returns null");
                baked.submit(new Mc264EntityItemRenderer.RenderArg(specA, e2), ps, null, 0x00F0_00F0, 0, false, 0);
            });
            check(!Mc264EntityItemRenderer.isRendering(), "#906 render guard released");

            BoatRenderState boat = new BoatRenderState();
            boat.isUnderWater = false;
            boat.displayFireAnimation = true;
            boat.isInvisible = true;
            boat.shadowRadius = 0.8f;
            Mc264EntityItemRenderer.prepareItemEntityState(boat, 0x00F0_00F0, 0xFF00_FF00);
            check(boat.isUnderWater && !boat.displayFireAnimation && !boat.isInvisible
                && boat.shadowRadius == 0.0f && boat.lightCoords == 0x00F0_00F0
                && boat.outlineColor == 0xFF00_FF00, "#906 prepareItemEntityState boat");
        } finally {
            Mc264EntityItemRenderer.reset();
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads Bootstrap, CompoundTag, or registries. */
    private static final class EntityItemBootstrapChecks {
        private EntityItemBootstrapChecks() {}

        static void run() {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            HolderLookup.Provider worldLookup = VanillaRegistries.createWorldLookup();
            HolderLookup.Provider reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
            for (DataComponentInitializers.PendingComponents<?> pending
                : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                pending.apply();
            }
            Mc264EntityItemRenderer.reset();
            try {
                // 1. ItemUnbaked codec round-trip (with and without base) + dependency resolution.
                JsonElement withBase = JsonParser.parseString(
                    "{\"base\":\"demo:item/catcher\",\"entity_key\":\"demo:mob\","
                        + "\"scale\":0.5,\"offset\":[0,0.05,0.2],\"rotation\":[10,30,0]}");
                var iuRes = Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, withBase);
                check(iuRes.isSuccess(), "#906 ItemUnbaked with base parses: " + iuRes);
                Mc264EntityItemRenderer.ItemUnbaked iu = iuRes.getOrThrow();
                check(iu.base().equals(Optional.of(Identifier.fromNamespaceAndPath("demo", "item/catcher"))),
                    "#906 ItemUnbaked base id");
                var iuEnc = Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC.codec().encodeStart(JsonOps.INSTANCE, iu);
                check(iuEnc.isSuccess(), "#906 ItemUnbaked encodes");
                var iuRt = Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC.codec()
                    .parse(JsonOps.INSTANCE, iuEnc.getOrThrow());
                check(iuRt.isSuccess() && iu.equals(iuRt.getOrThrow()), "#906 ItemUnbaked round-trip");

                List<Identifier> deps = new ArrayList<>();
                iu.resolveDependencies(deps::add);
                check(deps.equals(List.of(Identifier.fromNamespaceAndPath("demo", "item/catcher"))),
                    "#906 ItemUnbaked marks base dependency");

                var bare = Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC.codec()
                    .parse(JsonOps.INSTANCE, new JsonObject()).getOrThrow();
                deps.clear();
                bare.resolveDependencies(deps::add);
                check(bare.base().isEmpty()
                    && deps.equals(List.of(Identifier.withDefaultNamespace("item/generated"))),
                    "#906 bare ItemUnbaked marks item/generated dependency");

                // 2. Real MappedRegistry registration for both SpecialModelRenderers and ItemModels.
                Identifier targetId = Identifier.fromNamespaceAndPath("marrow", "entity_item");
                MappedRegistry<MapCodec<? extends SpecialModelRenderer.Unbaked<?>>> smrReg =
                    new MappedRegistry<>(
                        ResourceKey.createRegistryKey(Identifier.fromNamespaceAndPath("marrow", "test_smr")),
                        Lifecycle.stable());
                Mc264EntityItemRenderer.onSpecialModelRenderersBootstrap(smrReg);
                smrReg.freeze();
                check(smrReg.getValue(targetId) == Mc264EntityItemRenderer.SpecialUnbaked.MAP_CODEC,
                    "#906 registers marrow:entity_item in SpecialModelRenderers registry");

                MappedRegistry<MapCodec<? extends ItemModel.Unbaked>> imReg =
                    new MappedRegistry<>(
                        ResourceKey.createRegistryKey(Identifier.fromNamespaceAndPath("marrow", "test_im")),
                        Lifecycle.stable());
                Mc264MimicModels.onItemModelsBootstrap(imReg);
                imReg.freeze();
                check(imReg.getValue(targetId) == Mc264EntityItemRenderer.ItemUnbaked.MAP_CODEC,
                    "#906 registers marrow:entity_item in ItemModels registry");

                // 3. EntityType allowlist and DefaultedRegistry non-fallback to pig.
                check(Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.COW), "#906 allows cow");
                check(Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.SHEEP), "#906 allows sheep");
                check(Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.ZOMBIE), "#906 allows zombie");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.PLAYER), "#906 denies player");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.COMMAND_BLOCK_MINECART),
                    "#906 denies command_block_minecart");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.SPAWNER_MINECART),
                    "#906 denies spawner_minecart");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.LIGHTNING_BOLT),
                    "#906 denies lightning_bolt");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.MARKER), "#906 denies marker");
                check(!Mc264EntityItemRenderer.isAllowedEntityType(EntityTypes.FISHING_BOBBER),
                    "#906 denies fishing_bobber");

                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("minecraft:does_not_exist", 0L, "")) == null,
                    "#906 unknown entity id returns null, never pig");
                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("minecraft:cow", 0L, "")) == EntityTypes.COW,
                    "#906 resolves cow by id");
                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("", Xxh64.hash("minecraft:sheep"), "")) == EntityTypes.SHEEP,
                    "#906 resolves sheep by xxh64 hash");
                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("", Xxh64.hash("minecraft:player"), "")) == null,
                    "#906 denies player by xxh64 hash");
                check(Mc264EntityItemRenderer.resolveEntityType(
                    new Mc264EntityItemRenderer.EntitySpec("", Xxh64.hash("minecraft:fishing_bobber"), "")) == null,
                    "#906 denies non-summonable by xxh64 hash");

                // 4. custom_data extraction variants (string ID, string SNBT, numeric hash, compound, MCP1).
                String key = Mc264EntityItemRenderer.DEFAULT_ENTITY_KEY;
                CompoundTag cd = new CompoundTag();
                cd.putString(key, "minecraft:cow");
                check(new Mc264EntityItemRenderer.EntitySpec("minecraft:cow", 0L, "")
                    .equals(Mc264EntityItemRenderer.readEntitySpec(cd, key)), "#906 direct string id");

                cd = new CompoundTag();
                cd.putString(key, "{id:\"minecraft:sheep\",Color:14b,Pos:[1.0d,2.0d,3.0d],UUID:[I;1,2,3,4],"
                    + "Passengers:[{id:\"minecraft:zombie\"}],HurtTime:5s,Fire:40s}");
                var sheepSpec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(sheepSpec != null && "minecraft:sheep".equals(sheepSpec.entityId())
                    && sheepSpec.snbt().contains("Color:14b")
                    && !sheepSpec.snbt().contains("Pos")
                    && !sheepSpec.snbt().contains("UUID")
                    && !sheepSpec.snbt().contains("Passengers")
                    && !sheepSpec.snbt().contains("HurtTime")
                    && !sheepSpec.snbt().contains("Fire"),
                    "#906 direct SNBT sanitized: " + sheepSpec);

                cd = new CompoundTag();
                cd.putLong(key, Xxh64.hash("minecraft:zombie"));
                var hashSpec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(hashSpec != null && hashSpec.entityHash() == Xxh64.hash("minecraft:zombie"),
                    "#906 direct numeric hash");

                // Compound with wrapped nbt string (and inner id stripped in favor of outer id).
                CompoundTag wrap = new CompoundTag();
                wrap.putString("id", "minecraft:sheep");
                wrap.putString("nbt", "{id:\"minecraft:player\",Color:3b}");
                cd = new CompoundTag();
                cd.put(key, wrap);
                var wrapSpec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(wrapSpec != null && "minecraft:sheep".equals(wrapSpec.entityId())
                    && wrapSpec.snbt().contains("Color:3b") && !wrapSpec.snbt().contains("player"),
                    "#906 wrapped nbt strips inner id");

                // Raw saved entity compound containing vanilla "data" tag keeps sibling visual fields.
                CompoundTag rawEnt = new CompoundTag();
                rawEnt.putString("id", "minecraft:sheep");
                rawEnt.putByte("Color", (byte) 6);
                CompoundTag extraData = new CompoundTag();
                extraData.putInt("foo", 1);
                rawEnt.put("data", extraData);
                cd = new CompoundTag();
                cd.put(key, rawEnt);
                var rawSpec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(rawSpec != null && "minecraft:sheep".equals(rawSpec.entityId())
                    && rawSpec.snbt().contains("Color:6b"),
                    "#906 raw compound with vanilla data tag preserves Color: " + rawSpec);

                // Invalid / oversized SNBT rejected.
                CompoundTag badWrap = new CompoundTag();
                badWrap.putString("id", "minecraft:sheep");
                badWrap.putString("snbt", "{Color:broken");
                cd = new CompoundTag();
                cd.put(key, badWrap);
                check(Mc264EntityItemRenderer.readEntitySpec(cd, key) == null, "#906 rejects malformed snbt");

                CompoundTag tooManyNodes = new CompoundTag();
                tooManyNodes.putString("id", "minecraft:sheep");
                ListTag bigList = new ListTag();
                for (int i = 0; i < Mc264EntityItemRenderer.MAX_NBT_NODES + 5; i++) {
                    bigList.add(new CompoundTag());
                }
                tooManyNodes.put("junk", bigList);
                cd = new CompoundTag();
                cd.put(key, tooManyNodes);
                check(Mc264EntityItemRenderer.readEntitySpec(cd, key) == null, "#906 rejects node-budget overflow");

                // Canonical marrow:mcp1 envelope (SNBT and hash+SNBT and 8-byte {id:cow}).
                byte[] mcp1Snbt = ComponentInternBridge.encodePatchChecked(List.of(
                    ComponentEntry.present(key, "{id:\"minecraft:sheep\",Color:11b}".getBytes(StandardCharsets.UTF_8))));
                cd = new CompoundTag();
                cd.putByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG, mcp1Snbt);
                var mcp1Spec = Mc264EntityItemRenderer.readEntitySpec(cd, key);
                check(mcp1Spec != null && "minecraft:sheep".equals(mcp1Spec.entityId())
                    && mcp1Spec.snbt().contains("Color:11b"), "#906 mcp1 canonical SNBT");

                byte[] h8 = "{id:cow}".getBytes(StandardCharsets.UTF_8);
                var cow8 = Mc264EntityItemRenderer.resolveMcp1EntityEntry(h8, 0, h8.length);
                check(cow8 != null && "minecraft:cow".equals(cow8.entityId()) && cow8.snbt().isEmpty(),
                    "#906 mcp1 8-byte {id:cow} resolves");

                // 5. ItemStack extraction: ENTITY_DATA, CUSTOM_DATA precedence, and no silent fallback on invalid key.
                ItemStack stack = new ItemStack(Items.STICK);
                CompoundTag edTag = new CompoundTag();
                edTag.putByte("Color", (byte) 2);
                edTag.putShort("DeathTime", (short) 10);
                stack.set(DataComponents.ENTITY_DATA, TypedEntityData.of(EntityTypes.SHEEP, edTag));
                var fromEd = Mc264EntityItemRenderer.extractSpec(stack, key);
                check(fromEd != null && "minecraft:sheep".equals(fromEd.entityId())
                    && fromEd.snbt().contains("Color:2b") && !fromEd.snbt().contains("DeathTime"),
                    "#906 extractSpec from minecraft:entity_data");

                // Unrelated custom_data still reads minecraft:entity_data.
                CompoundTag unrelated = new CompoundTag();
                unrelated.putInt("demo:energy", 50);
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(unrelated));
                check(fromEd.equals(Mc264EntityItemRenderer.extractSpec(stack, key)),
                    "#906 unrelated custom_data allows entity_data");

                // Explicit valid custom_data[entity_key] overrides entity_data.
                CompoundTag override = new CompoundTag();
                override.putString(key, "minecraft:cow");
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(override));
                var fromOv = Mc264EntityItemRenderer.extractSpec(stack, key);
                check(fromOv != null && "minecraft:cow".equals(fromOv.entityId()),
                    "#906 custom_data[entity_key] takes precedence");

                // Explicit forbidden custom_data[entity_key] does NOT fall through to entity_data.
                CompoundTag forbiddenOv = new CompoundTag();
                forbiddenOv.putString(key, "minecraft:player");
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(forbiddenOv));
                check(Mc264EntityItemRenderer.extractSpec(stack, key) == null,
                    "#906 forbidden custom_data[entity_key] does not fall through to entity_data");

                // Forbidden ENTITY_DATA rejected.
                ItemStack badEd = new ItemStack(Items.STICK);
                badEd.set(DataComponents.ENTITY_DATA, TypedEntityData.of(EntityTypes.PLAYER, new CompoundTag()));
                check(Mc264EntityItemRenderer.extractSpec(badEd, key) == null,
                    "#906 forbidden ENTITY_DATA rejected");

                // extractArgumentFor returns null when level or dispatcher is null or guard is active.
                Mc264EntityItemRenderer.Renderer renderer =
                    new Mc264EntityItemRenderer.Renderer(Mc264EntityItemRenderer.Config.defaults());
                stack.set(DataComponents.CUSTOM_DATA, CustomData.of(override));
                check(renderer.extractArgumentFor(stack, null, null) == null,
                    "#906 extractArgumentFor returns null when level is null");

                // 6. LivingEntityRenderState faces +Z (bodyRot == 0) and clears hurt/death/fire/invis.
                LivingEntityRenderState lrs = new LivingEntityRenderState();
                lrs.scale = 2.0f;
                lrs.boundingBoxWidth = 1.2f;
                lrs.boundingBoxHeight = 3.6f;
                lrs.eyeHeight = 3.2f;
                lrs.bodyRot = 90.0f;
                lrs.yRot = 25.0f;
                lrs.xRot = -15.0f;
                lrs.deathTime = 12.0f;
                lrs.hasRedOverlay = true;
                lrs.isInvisible = true;
                lrs.isInvisibleToPlayer = true;
                lrs.displayFireAnimation = true;
                Mc264EntityItemRenderer.prepareItemEntityState(lrs, 0x00C0_0080, 0);
                checkNear(lrs.scale, 1.0f, 1e-6f, "#906 living scale normalized");
                checkNear(lrs.boundingBoxHeight, 1.8f, 1e-6f, "#906 living bbH normalized");
                checkNear(lrs.bodyRot, 0.0f, 1e-6f, "#906 living bodyRot=0 faces +Z");
                checkNear(lrs.yRot, 0.0f, 1e-6f, "#906 living yRot=0");
                checkNear(lrs.xRot, 0.0f, 1e-6f, "#906 living xRot=0");
                checkNear(lrs.deathTime, 0.0f, 1e-6f, "#906 living deathTime=0");
                check(!lrs.hasRedOverlay && !lrs.isInvisible && !lrs.isInvisibleToPlayer
                    && !lrs.displayFireAnimation && lrs.lightCoords == 0x00C0_0080,
                    "#906 living overlay/invis/fire/light");

                // Ensure EntityType import is referenced cleanly via TypedEntityData check.
                TypedEntityData<EntityType<?>> ted = TypedEntityData.of(EntityTypes.COW, new CompoundTag());
                check(new Mc264EntityItemRenderer.EntitySpec("minecraft:cow", 0L, "")
                    .equals(Mc264EntityItemRenderer.readTypedEntityData(ted)), "#906 empty TypedEntityData");
            } finally {
                Mc264EntityItemRenderer.reset();
            }
        }
    }

    private static byte[] makePngHeader(int w, int h) {
        byte[] hdr = new byte[24];
        hdr[0] = (byte) 0x89;
        hdr[1] = 'P';
        hdr[2] = 'N';
        hdr[3] = 'G';
        hdr[4] = 0x0D;
        hdr[5] = 0x0A;
        hdr[6] = 0x1A;
        hdr[7] = 0x0A;
        hdr[11] = 13;
        hdr[12] = 'I';
        hdr[13] = 'H';
        hdr[14] = 'D';
        hdr[15] = 'R';
        hdr[16] = (byte) (w >>> 24);
        hdr[17] = (byte) (w >>> 16);
        hdr[18] = (byte) (w >>> 8);
        hdr[19] = (byte) w;
        hdr[20] = (byte) (h >>> 24);
        hdr[21] = (byte) (h >>> 16);
        hdr[22] = (byte) (h >>> 8);
        hdr[23] = (byte) h;
        return hdr;
    }

    private static boolean pngHeaderAccepted(byte[] hdr, int len, int maxDim) {
        try {
            Mc264PatternedRenderer.checkPngHeader(hdr, len, maxDim);
            return true;
        } catch (IOException expected) {
            return false;
        }
    }

    private static Mc264PatternedRenderer.ArgbImage solidImage(int w, int h, int argb) {
        int[] px = new int[w * h];
        Arrays.fill(px, argb);
        return new Mc264PatternedRenderer.ArgbImage(w, h, px);
    }

    private static Mc264PatternedRenderer.CloseableHandle trackingHandle(
        String name, List<String> events, AtomicInteger closeCount
    ) {
        return new Mc264PatternedRenderer.CloseableHandle() {
            private boolean closed;

            @Override
            public boolean requiresRenderThread() {
                return false;
            }

            @Override
            public void close() {
                if (this.closed) {
                    return;
                }
                this.closed = true;
                closeCount.incrementAndGet();
                if (events != null) {
                    events.add("close:" + name);
                }
            }
        };
    }

    /** Pure #1236 tests that run on both the 18-JAR compile-only CP and the full runtime CP. */
    private static void testPatternedRendererPure() {
        Mc264PatternedRenderer.reset();
        try {
            // 1. PatternAtlas codec parse/encode and validation.
            check(Mc264PatternedRenderer.PatternAtlas.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("\"shield\""))
                .result().orElse(null) == Mc264PatternedRenderer.PatternAtlas.SHIELD, "#1236 atlas shield");
            check(Mc264PatternedRenderer.PatternAtlas.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("\"banner\""))
                .result().orElse(null) == Mc264PatternedRenderer.PatternAtlas.BANNER, "#1236 atlas banner");
            check(Mc264PatternedRenderer.PatternAtlas.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("\"blocks\""))
                .isError(), "#1236 atlas rejects blocks");
            check(Mc264PatternedRenderer.PatternAtlas.CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("\"SHIELD\""))
                .isError(), "#1236 atlas rejects uppercase");
            check("\"banner\"".equals(Mc264PatternedRenderer.PatternAtlas.CODEC
                .encodeStart(JsonOps.INSTANCE, Mc264PatternedRenderer.PatternAtlas.BANNER)
                .getOrThrow().toString()), "#1236 atlas encodes banner");

            // 2. Exact 8-bit UNORM multiply, tint, and Porter-Duff SRC_OVER math.
            boolean mulExact = true;
            for (int a = 0; a <= 255; a++) {
                for (int b = 0; b <= 255; b++) {
                    int want = (int) Math.round((a * b) / 255.0);
                    if (Mc264PatternedRenderer.mulDiv255(a, b) != want) {
                        mulExact = false;
                        break;
                    }
                }
            }
            check(mulExact, "#1236 mulDiv255 exact for all 256x256 pairs");
            check(Mc264PatternedRenderer.tintArgb(0x00FF_00FF, 0xFFFF_FFFF) == 0, "#1236 tint zero texel alpha -> 0");
            check(Mc264PatternedRenderer.tintArgb(0xFFFF_FFFF, 0x00FF_0000) == 0, "#1236 tint zero tint alpha -> 0");
            check(Mc264PatternedRenderer.tintArgb(0xFFFF_FFFF, 0xFF80_4020) == 0xFF80_4020, "#1236 tint white identity");
            check(Mc264PatternedRenderer.tintArgb(0x80FF_8000, 0xFF80_FFFF) == 0x8080_8000, "#1236 tint component multiply");

            check(Mc264PatternedRenderer.blendSrcOver(0x0012_3456, 0xFFAA_BBCC) == 0xFFAA_BBCC, "#1236 blend srcA=0");
            check(Mc264PatternedRenderer.blendSrcOver(0xFF12_3456, 0xFFAA_BBCC) == 0xFF12_3456, "#1236 blend srcA=255");
            check(Mc264PatternedRenderer.blendSrcOver(0x8012_3456, 0x0000_0000) == 0x8012_3456, "#1236 blend dstA=0");
            check(Mc264PatternedRenderer.blendSrcOver(0x80C8_6432, 0xFFC8_6432) == 0xFFC8_6432, "#1236 blend same RGB no drift (opaque)");
            int semiSame = Mc264PatternedRenderer.blendSrcOver(0x80C8_6432, 0x80C8_6432);
            check((semiSame & 0x00FF_FFFF) == 0x00C8_6432 && (semiSame >>> 24) == 192,
                "#1236 blend same RGB no drift (semi): " + Integer.toHexString(semiSame));
            int halfBlend = Mc264PatternedRenderer.blendSrcOver(0x80FF_0000, 0xFF00_00FF);
            check((halfBlend >>> 24) == 255
                && ((halfBlend >>> 16) & 0xFF) == 128
                && ((halfBlend >>> 8) & 0xFF) == 0
                && (halfBlend & 0xFF) == 127,
                "#1236 blend 128/255 red over blue: " + Integer.toHexString(halfBlend));

            // 3. Pixel-center nearest-neighbor sampling symmetry and bounds.
            for (int x = 0; x < 10; x++) {
                check(Mc264PatternedRenderer.sampleIndex(x, 10, 10) == x, "#1236 sampleIndex identity " + x);
            }
            for (int[] pair : new int[][] { {12, 10}, {24, 10}, {16, 10}, {12, 20} }) {
                int dst = pair[0];
                int src = pair[1];
                boolean sym = true;
                for (int x = 0; x < dst; x++) {
                    int l = Mc264PatternedRenderer.sampleIndex(x, dst, src);
                    int r = Mc264PatternedRenderer.sampleIndex(dst - 1 - x, dst, src);
                    if (l + r != src - 1) {
                        sym = false;
                        break;
                    }
                }
                check(sym, "#1236 sampleIndex symmetric " + src + "->" + dst);
            }
            check(Mc264PatternedRenderer.sampleIndex(-5, 10, 10) == 0, "#1236 sampleIndex low clamp");
            check(Mc264PatternedRenderer.sampleIndex(99, 10, 10) == 9, "#1236 sampleIndex high clamp");

            // 4. Pattern canvas cropping (64x64 vanilla + 128x128 HD + banner).
            int[] sheet64 = new int[64 * 64];
            sheet64[2 * 64 + 2] = 0xFF11_2233;
            sheet64[21 * 64 + 11] = 0xFF44_5566;
            sheet64[1 * 64 + 1] = 0xFFAA_0001;
            sheet64[40 * 64 + 20] = 0xFFBB_0002;
            var full64 = new Mc264PatternedRenderer.ArgbImage(64, 64, sheet64);
            var cropShield = Mc264PatternedRenderer.cropPatternCanvas(full64, Mc264PatternedRenderer.PatternAtlas.SHIELD);
            check(cropShield != null && cropShield.width == 10 && cropShield.height == 20
                && cropShield.pixel(0, 0) == 0xFF11_2233 && cropShield.pixel(9, 19) == 0xFF44_5566,
                "#1236 crop shield 64x64 -> 10x20 at (2,2)");
            var cropBanner = Mc264PatternedRenderer.cropPatternCanvas(full64, Mc264PatternedRenderer.PatternAtlas.BANNER);
            check(cropBanner != null && cropBanner.width == 20 && cropBanner.height == 40
                && cropBanner.pixel(0, 0) == 0xFFAA_0001 && cropBanner.pixel(19, 39) == 0xFFBB_0002,
                "#1236 crop banner 64x64 -> 20x40 at (1,1)");
            int[] sheet128 = new int[128 * 128];
            sheet128[4 * 128 + 4] = 0xFF77_8899;
            sheet128[43 * 128 + 23] = 0xFF99_8877;
            var cropHd = Mc264PatternedRenderer.cropPatternCanvas(
                new Mc264PatternedRenderer.ArgbImage(128, 128, sheet128),
                Mc264PatternedRenderer.PatternAtlas.SHIELD);
            check(cropHd != null && cropHd.width == 20 && cropHd.height == 40
                && cropHd.pixel(0, 0) == 0xFF77_8899 && cropHd.pixel(19, 39) == 0xFF99_8877,
                "#1236 crop shield 128x128 HD -> 20x40 at (4,4)");
            check(Mc264PatternedRenderer.cropPatternCanvas(null, Mc264PatternedRenderer.PatternAtlas.SHIELD) == null,
                "#1236 crop null returns null");

            // 5. MaskImage bbox, rim, boss hole, partial alpha, and compositing.
            var emptyMask = Mc264PatternedRenderer.MaskImage.fromArgb(solidImage(8, 8, 0x00FF_FFFF));
            check(emptyMask.isEmpty(), "#1236 all-zero-alpha mask is empty");
            check(Mc264PatternedRenderer.composite(emptyMask, solidImage(10, 20, 0xFFFF_FFFF), 0xFFFF_0000, List.of()) == null,
                "#1236 empty mask returns null composite");
            check(Mc264PatternedRenderer.composite(null, null, 0xFFFF_0000, List.of()) == null,
                "#1236 null base returns null composite");

            // 12x22 mask with 1px transparent rim, 2x2 center boss hole, and one half-alpha pixel at (2, 2).
            int[] maskPx = new int[12 * 22];
            for (int y = 1; y <= 20; y++) {
                for (int x = 1; x <= 10; x++) {
                    maskPx[y * 12 + x] = 0xFF00_0000; // RGB ignored; only alpha counts
                }
            }
            maskPx[10 * 12 + 5] = 0x0000_0000; // boss hole
            maskPx[10 * 12 + 6] = 0x0000_0000;
            maskPx[2 * 12 + 2] = 0x8012_3456; // half alpha
            var rimMask = Mc264PatternedRenderer.MaskImage.fromArgb(new Mc264PatternedRenderer.ArgbImage(12, 22, maskPx));
            check(!rimMask.isEmpty() && rimMask.minX == 1 && rimMask.minY == 1
                && rimMask.maxX == 10 && rimMask.maxY == 20, "#1236 12x22 rim mask bbox [1..10,1..20]");

            // 10x20 base (white) + 10x20 border pattern (top-left (0,0) and bottom-right (9,19) opaque white).
            int[] borderPx = new int[10 * 20];
            borderPx[0] = 0xFFFF_FFFF;
            borderPx[19 * 10 + 9] = 0xFFFF_FFFF;
            var borderLayer = new Mc264PatternedRenderer.TintedLayer(
                new Mc264PatternedRenderer.ArgbImage(10, 20, borderPx), 0xFF00_FF00);
            var comp = Mc264PatternedRenderer.composite(
                rimMask, solidImage(10, 20, 0xFFFF_FFFF), 0xFFFF_0000, List.of(borderLayer));
            check(comp != null && comp.width == 12 && comp.height == 22, "#1236 12x22 mask + 10x20 stays 12x22 (scale=1)");
            check(comp.pixel(0, 0) == 0 && comp.pixel(11, 21) == 0 && comp.pixel(5, 0) == 0,
                "#1236 rim pixels stay transparent");
            check(comp.pixel(1, 1) == 0xFF00_FF00 && comp.pixel(10, 20) == 0xFF00_FF00,
                "#1236 pattern border fits mask bbox 1:1 without clipping");
            check(comp.pixel(3, 3) == 0xFFFF_0000, "#1236 interior uses tinted base (ignores mask RGB)");
            check(comp.pixel(5, 10) == 0 && comp.pixel(6, 10) == 0, "#1236 center boss hole stays transparent");
            check(comp.pixel(2, 2) == 0x80FF_0000, "#1236 partial mask alpha scales final alpha in straight ARGB");

            // Same 12x22 mask with 20x40 banner canvas upscales cleanly by 2x to 24x44.
            var compBanner = Mc264PatternedRenderer.composite(
                rimMask, solidImage(20, 40, 0xFFFF_FFFF), 0xFF00_00FF, List.of());
            check(compBanner != null && compBanner.width == 24 && compBanner.height == 44
                && compBanner.pixel(1, 1) == 0 && compBanner.pixel(2, 2) == 0xFF00_00FF
                && compBanner.pixel(21, 41) == 0xFF00_00FF && compBanner.pixel(22, 42) == 0,
                "#1236 12x22 mask + 20x40 banner upscales 2x to 24x44");

            // Unmasked composite + upscale cap + max composite dim cap.
            var unmasked = Mc264PatternedRenderer.composite(
                null, solidImage(10, 20, 0xFFFF_FFFF), 0xFF11_2233, List.of());
            check(unmasked != null && unmasked.width == 10 && unmasked.height == 20
                && unmasked.pixel(0, 0) == 0xFF11_2233 && unmasked.pixel(9, 19) == 0xFF11_2233,
                "#1236 unmasked composite fills 10x20");
            int[] dotPx = new int[16 * 16];
            dotPx[8 * 16 + 8] = 0xFFFF_FFFF;
            var dotMask = Mc264PatternedRenderer.MaskImage.fromArgb(new Mc264PatternedRenderer.ArgbImage(16, 16, dotPx));
            var dotComp = Mc264PatternedRenderer.composite(
                dotMask, solidImage(20, 40, 0xFFFF_FFFF), 0xFFFF_FFFF, List.of());
            check(dotComp != null && dotComp.width == 16 * Mc264PatternedRenderer.MAX_MASK_UPSCALE
                && dotComp.height == 16 * Mc264PatternedRenderer.MAX_MASK_UPSCALE,
                "#1236 mask upscale capped at MAX_MASK_UPSCALE");
            var hugeUnmasked = Mc264PatternedRenderer.composite(
                null, solidImage(600, 600, 0xFFFF_FFFF), 0xFF22_3344, List.of());
            check(hugeUnmasked != null && hugeUnmasked.width == Mc264PatternedRenderer.MAX_COMPOSITE_DIM
                && hugeUnmasked.height == Mc264PatternedRenderer.MAX_COMPOSITE_DIM,
                "#1236 unmasked composite capped at MAX_COMPOSITE_DIM");
            var overMask = Mc264PatternedRenderer.MaskImage.fromArgb(solidImage(513, 4, 0xFFFF_FFFF));
            check(Mc264PatternedRenderer.composite(overMask, solidImage(10, 20, 0xFFFF_FFFF), 0xFFFF_FFFF, List.of()) == null,
                "#1236 oversized mask rejected");

            // 6. Layer cap (MAX_PATTERNS = 16): layers 16..19 ignored.
            List<Mc264PatternedRenderer.TintedLayer> twenty = new ArrayList<>();
            for (int i = 0; i < 20; i++) {
                int col = i == 15 ? 0xFF00_FF00 : (i > 15 ? 0xFFFF_0000 : 0xFF00_00FF);
                twenty.add(new Mc264PatternedRenderer.TintedLayer(solidImage(2, 2, 0xFFFF_FFFF), col));
            }
            var capped = Mc264PatternedRenderer.composite(null, solidImage(2, 2, 0xFFFF_FFFF), 0xFF00_0000, twenty);
            check(capped != null && capped.pixel(0, 0) == 0xFF00_FF00,
                "#1236 composite caps at 16 layers (16th=green wins over 17..20=red)");

            // 7. PNG IHDR pre-check (rejects truncated, non-PNG, zero, oversized, high-bit).
            check(pngHeaderAccepted(makePngHeader(16, 16), 24, 512), "#1236 PNG header 16x16 ok");
            check(pngHeaderAccepted(makePngHeader(512, 512), 24, 512), "#1236 PNG header 512x512 ok");
            check(!pngHeaderAccepted(makePngHeader(16, 16), 23, 512), "#1236 PNG header truncated rejected");
            check(!pngHeaderAccepted(makePngHeader(0, 16), 24, 512), "#1236 PNG header 0 width rejected");
            check(!pngHeaderAccepted(makePngHeader(513, 16), 24, 512), "#1236 PNG header 513 width rejected");
            check(!pngHeaderAccepted(makePngHeader(16, 513), 24, 512), "#1236 PNG header 513 height rejected");
            check(!pngHeaderAccepted(makePngHeader(0x8000_0001, 16), 24, 512), "#1236 PNG header negative width rejected");
            byte[] badSig = makePngHeader(16, 16);
            badSig[1] = 'X';
            check(!pngHeaderAccepted(badSig, 24, 512), "#1236 PNG header bad sig rejected");
            byte[] badChunk = makePngHeader(16, 16);
            badChunk[12] = 'X';
            check(!pngHeaderAccepted(badChunk, 24, 512), "#1236 PNG header missing IHDR rejected");

            // 8. Geometric outward normal and light emission helpers.
            Vector3f north = new Vector3f(0.0f, 0.0f, -1.0f);
            Vector3f nFlip = Mc264PatternedRenderer.computeOutwardNormal(
                new Vector3f(0, 0, 0), new Vector3f(1, 0, 0),
                new Vector3f(1, 1, 0), new Vector3f(0, 1, 0), north);
            checkNear(nFlip.z(), -1.0f, 1e-6f, "#1236 outward normal aligned with fallback");
            Vector3f nTilt = Mc264PatternedRenderer.computeOutwardNormal(
                new Vector3f(0, 0, 0), new Vector3f(1, 0, 1),
                new Vector3f(1, 1, 1), new Vector3f(0, 1, 0), north);
            checkNear(nTilt.x(), (float) (Math.sqrt(0.5)), 1e-5f, "#1236 tilted normal x");
            checkNear(nTilt.z(), (float) (-Math.sqrt(0.5)), 1e-5f, "#1236 tilted normal z");
            Vector3f nDeg = Mc264PatternedRenderer.computeOutwardNormal(
                new Vector3f(0, 0, 0), new Vector3f(0, 0, 0),
                new Vector3f(0, 0, 0), new Vector3f(0, 0, 0), north);
            checkNear(nDeg.z(), -1.0f, 1e-6f, "#1236 degenerate normal uses fallback");
            check(Mc264PatternedRenderer.applyLightEmission(0x00A0_0030, 0) == 0x00A0_0030, "#1236 emission 0");
            check(Mc264PatternedRenderer.applyLightEmission(0x00A0_0030, 12) == 0x00A0_00C0, "#1236 emission raises block light");
            check(Mc264PatternedRenderer.applyLightEmission(0x00A0_00E0, 5) == 0x00A0_00E0, "#1236 emission keeps higher light");
            check(Mc264PatternedRenderer.applyLightEmission(0x00A0_0010, 99) == 0x00A0_00F0, "#1236 emission clamps to 15");

            // 9. TextureSlotCache LRU eviction, close-before-reuse ordering, byte budget, failure rollback, drainAll.
            List<String> events = new ArrayList<>();
            AtomicInteger closed = new AtomicInteger();
            var cache = new Mc264PatternedRenderer.TextureSlotCache<String>(2, 100L);
            var ea = cache.put("a", 40L, s -> { events.add("create:a@" + s); return trackingHandle("a", events, closed); },
                Mc264PatternedRenderer.CloseableHandle::close);
            var eb = cache.put("b", 40L, s -> { events.add("create:b@" + s); return trackingHandle("b", events, closed); },
                Mc264PatternedRenderer.CloseableHandle::close);
            check(ea.slot == 0 && eb.slot == 1 && cache.size() == 2 && cache.totalBytes() == 80L,
                "#1236 slot cache initial insert");
            check(cache.get("a") == ea, "#1236 slot cache touch a");
            events.clear();
            var ec = cache.put("c", 40L, s -> { events.add("create:c@" + s); return trackingHandle("c", events, closed); },
                Mc264PatternedRenderer.CloseableHandle::close);
            check(ec.slot == 1 && events.equals(List.of("close:b", "create:c@1")),
                "#1236 slot cache closes evicted b BEFORE reusing slot 1: " + events);
            check(cache.get("b") == null && cache.size() == 2 && cache.usedSlotCount() == 2,
                "#1236 slot cache evicted b");

            // Oversized entry rejected without evicting live entries.
            check(cache.put("huge", 101L, s -> trackingHandle("huge", events, closed),
                Mc264PatternedRenderer.CloseableHandle::close) == null
                && cache.size() == 2 && cache.totalBytes() == 80L,
                "#1236 slot cache rejects > maxBytes without eviction");

            // Byte-budget eviction evicts both a (40) and c (40) to fit d (90).
            var ed = cache.put("d", 90L, s -> trackingHandle("d", events, closed),
                Mc264PatternedRenderer.CloseableHandle::close);
            check(ed != null && ed.slot == 0 && cache.size() == 1 && cache.totalBytes() == 90L
                && cache.usedSlotCount() == 1 && closed.get() == 3,
                "#1236 slot cache byte-budget eviction");

            // Factory returning null or throwing releases the allocated slot cleanly.
            check(cache.put("nil", 5L, s -> null, Mc264PatternedRenderer.CloseableHandle::close) == null
                && cache.size() == 1 && cache.usedSlotCount() == 1 && cache.totalBytes() == 90L,
                "#1236 slot cache null factory frees slot");
            boolean threw = false;
            try {
                cache.put("boom", 5L, s -> { throw new IllegalStateException("upload failed"); },
                    Mc264PatternedRenderer.CloseableHandle::close);
            } catch (IllegalStateException expected) {
                threw = true;
            }
            check(threw && cache.size() == 1 && cache.usedSlotCount() == 1 && cache.totalBytes() == 90L,
                "#1236 slot cache throwing factory frees slot");

            // Replacing same key closes old handle before creating new one.
            events.clear();
            var ed2 = cache.put("d", 50L, s -> { events.add("create:d2@" + s); return trackingHandle("d2", events, closed); },
                Mc264PatternedRenderer.CloseableHandle::close);
            check(ed2.slot == 0 && events.equals(List.of("close:d", "create:d2@0")) && cache.totalBytes() == 50L,
                "#1236 slot cache replace closes old before create: " + events);

            for (var h : cache.drainAll()) {
                h.close();
            }
            check(cache.size() == 0 && cache.totalBytes() == 0L && cache.usedSlotCount() == 0 && closed.get() == 5,
                "#1236 slot cache drainAll resets and closes everything");

            // ByteBoundedLru checks.
            var blru = new Mc264PatternedRenderer.ByteBoundedLru<String, String>(3, 10L);
            blru.put("x", "1", 6L);
            blru.put("y", "2", 6L);
            check(blru.size() == 1 && blru.get("x") == null && "2".equals(blru.get("y")),
                "#1236 ByteBoundedLru evicts by bytes");
            blru.put("too_big", "3", 11L);
            check(blru.size() == 1 && blru.get("too_big") == null, "#1236 ByteBoundedLru rejects oversized");
            blru.clear();
            check(blru.size() == 0, "#1236 ByteBoundedLru clear");

            // 10. Global cache bounds, onModelsReloaded, and Mc264MimicModels.reset propagation.
            for (int i = 0; i < Mc264PatternedRenderer.MAX_FAILED_KEYS + 25; i++) {
                Mc264PatternedRenderer.markFailedSourceForTest("mask:demo:bad_" + i);
            }
            check(Mc264PatternedRenderer.failedSourceCount() == Mc264PatternedRenderer.MAX_FAILED_KEYS,
                "#1236 FAILED_SOURCES bounded");

            AtomicInteger globalClosed = new AtomicInteger();
            var testKey = new Mc264PatternedRenderer.CompositeKey(
                null, Mc264PatternedRenderer.PatternAtlas.SHIELD, null, List.of());
            Mc264PatternedRenderer.putTestHandle(testKey, 64L, trackingHandle("g1", null, globalClosed));
            check(Mc264PatternedRenderer.gpuCacheSize() == 1, "#1236 global gpu cache populated");
            long ep0 = Mc264PatternedRenderer.cacheEpoch();
            Mc264PatternedRenderer.onModelsReloaded();
            long ep1 = Mc264PatternedRenderer.cacheEpoch();
            check(ep1 > ep0 && globalClosed.get() == 1 && Mc264PatternedRenderer.gpuCacheSize() == 0
                && Mc264PatternedRenderer.failedSourceCount() == 0,
                "#1236 onModelsReloaded closes GPU handles, clears failures, bumps epoch");

            Mc264PatternedRenderer.putTestHandle(testKey, 64L, trackingHandle("g2", null, globalClosed));
            Mc264PatternedRenderer.markFailedSourceForTest("mask:demo:x");
            Mc264MimicModels.reset();
            long ep2 = Mc264PatternedRenderer.cacheEpoch();
            check(ep2 > ep1 && globalClosed.get() == 2 && Mc264PatternedRenderer.gpuCacheSize() == 0
                && Mc264PatternedRenderer.failedSourceCount() == 0,
                "#1236 Mc264MimicModels.reset closes GPU handles and bumps epoch");
        } finally {
            Mc264PatternedRenderer.reset();
        }
    }

    /** Isolated #1236 checks requiring full Minecraft runtime classpath (codecs, registries, ItemStack, PNGs). */
    private static final class PatternedBootstrapChecks {
        private PatternedBootstrapChecks() {}

        private static BakedQuad makeQuad(
            Direction dir, Vector3fc p0, Vector3fc p1, Vector3fc p2, Vector3fc p3,
            BakedQuad.MaterialInfo mat
        ) {
            return new BakedQuad(
                p0, p1, p2, p3,
                UVPair.pack(0.0f, 0.0f), UVPair.pack(0.0f, 1.0f),
                UVPair.pack(1.0f, 1.0f), UVPair.pack(1.0f, 0.0f),
                dir, mat
            );
        }

        private static ModelBaker stubBaker(java.util.function.Function<Identifier, ResolvedModel> fn) {
            return new ModelBaker() {
                @Override public ResolvedModel getModel(Identifier id) { return fn.apply(id); }
                @Override public BlockStateModelPart missingBlockModelPart() { return null; }
                @Override public MaterialBaker materials() { return null; }
                @Override public ModelBaker.Interner interner() { return null; }
                @Override public <T> T compute(ModelBaker.SharedOperationKey<T> key) { return null; }
            };
        }

        private static ResolvedModel stubResolved(String debugName, QuadCollection quads) {
            return new ResolvedModel() {
                @Override public UnbakedModel wrapped() { return null; }
                @Override public ResolvedModel parent() { return null; }
                @Override public String debugName() { return debugName; }
                @Override public TextureSlots getTopTextureSlots() { return TextureSlots.EMPTY; }
                @Override public QuadCollection bakeTopGeometry(TextureSlots slots, ModelBaker baker, ModelState state) {
                    return quads;
                }
            };
        }

        private static Mc264PatternedRenderer.ArgbImage decodeWithImageIo(InputStream in, int maxDim) throws IOException {
            byte[] all = in.readAllBytes();
            Mc264PatternedRenderer.checkPngHeader(all, all.length, maxDim);
            BufferedImage bi = ImageIO.read(new ByteArrayInputStream(all));
            if (bi == null) {
                throw new IOException("ImageIO returned null");
            }
            int w = bi.getWidth();
            int h = bi.getHeight();
            int[] px = bi.getRGB(0, 0, w, h, null, 0, w);
            return new Mc264PatternedRenderer.ArgbImage(w, h, px);
        }

        private static byte[] encodeRoundMaskPng(int size) {
            BufferedImage bi = new BufferedImage(size, size, BufferedImage.TYPE_INT_ARGB);
            double c = (size - 1) * 0.5;
            double r = size * 0.38;
            for (int y = 0; y < size; y++) {
                for (int x = 0; x < size; x++) {
                    double dx = x - c;
                    double dy = y - c;
                    if (dx * dx + dy * dy <= r * r) {
                        bi.setRGB(x, y, 0xFFFF_FFFF);
                    }
                }
            }
            try {
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                ImageIO.write(bi, "png", out);
                return out.toByteArray();
            } catch (IOException ex) {
                throw new AssertionError(ex);
            }
        }

        static void run() {
            Mc264PatternedRenderer.reset();
            try {
                // 1. Codec decode/encode round-trip and fail-closed validation.
                var codec = Mc264PatternedRenderer.Unbaked.MAP_CODEC.codec();
                JsonElement issueJson = JsonParser.parseString(
                    "{\"model\":\"mymod:item/tower_shield\",\"face\":\"north\",\"mask\":\"mymod:entity/shield/tower\"}");
                var parsed = codec.parse(JsonOps.INSTANCE, issueJson);
                check(parsed.isSuccess(), "#1236 issue JSON parses: " + parsed);
                var u = parsed.getOrThrow();
                check(u.config().model().equals(Identifier.fromNamespaceAndPath("mymod", "item/tower_shield"))
                    && u.config().faces().equals(List.of(Direction.NORTH))
                    && u.config().mask().equals(Optional.of(Identifier.fromNamespaceAndPath("mymod", "entity/shield/tower")))
                    && u.config().atlas() == Mc264PatternedRenderer.PatternAtlas.SHIELD,
                    "#1236 issue JSON fields");
                var enc = codec.encodeStart(JsonOps.INSTANCE, u).getOrThrow();
                check(u.equals(codec.parse(JsonOps.INSTANCE, enc).getOrThrow()), "#1236 issue JSON round-trip");

                var minimal = codec.parse(JsonOps.INSTANCE,
                    JsonParser.parseString("{\"model\":\"mymod:item/round_shield\"}")).getOrThrow();
                check(minimal.config().faces().equals(List.of(Direction.NORTH))
                    && minimal.config().mask().isEmpty()
                    && minimal.config().atlas() == Mc264PatternedRenderer.PatternAtlas.SHIELD,
                    "#1236 minimal JSON defaults");

                var southOnly = codec.parse(JsonOps.INSTANCE,
                    JsonParser.parseString("{\"model\":\"mymod:item/s\",\"face\":\"south\"}")).getOrThrow();
                JsonObject southEnc = codec.encodeStart(JsonOps.INSTANCE, southOnly).getOrThrow().getAsJsonObject();
                check(southEnc.get("face").isJsonPrimitive() && "south".equals(southEnc.get("face").getAsString()),
                    "#1236 single face encodes as string");

                var multi = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"model\":\"mymod:item/s\",\"face\":[\"north\",\"south\",\"north\"],\"atlas\":\"banner\"}"))
                    .getOrThrow();
                check(multi.config().faces().equals(List.of(Direction.NORTH, Direction.SOUTH))
                    && multi.config().atlas() == Mc264PatternedRenderer.PatternAtlas.BANNER,
                    "#1236 multi-face dedup + banner atlas");
                JsonObject multiEnc = codec.encodeStart(JsonOps.INSTANCE, multi).getOrThrow().getAsJsonObject();
                check(multiEnc.get("face").isJsonArray() && multiEnc.getAsJsonArray("face").size() == 2
                    && multi.equals(codec.parse(JsonOps.INSTANCE, multiEnc).getOrThrow()),
                    "#1236 multi-face encodes as array and round-trips");

                for (String bad : new String[] {
                    "{}",
                    "{\"model\":\"Bad ID!\"}",
                    "{\"model\":\"mymod:item/s\",\"face\":\"sideways\"}",
                    "{\"model\":\"mymod:item/s\",\"face\":[]}",
                    "{\"model\":\"mymod:item/s\",\"face\":[\"north\",\"nope\"]}",
                    "{\"model\":\"mymod:item/s\",\"mask\":\"BAD:mask\"}",
                    "{\"model\":\"mymod:item/s\",\"atlas\":\"items\"}"
                }) {
                    check(codec.parse(JsonOps.INSTANCE, JsonParser.parseString(bad)).isError(),
                        "#1236 codec rejects: " + bad);
                }

                // 2. SpecialModelRenderers registration + SpecialModelWrapper.Unbaked dependency forwarding.
                MappedRegistry<MapCodec<? extends SpecialModelRenderer.Unbaked<?>>> smrReg =
                    new MappedRegistry<>(
                        ResourceKey.createRegistryKey(Identifier.fromNamespaceAndPath("marrow", "test_smr_1236")),
                        Lifecycle.stable());
                Mc264EntityItemRenderer.onSpecialModelRenderersBootstrap(smrReg);
                smrReg.freeze();
                check(smrReg.getValue(Identifier.fromNamespaceAndPath("marrow", "patterned"))
                    == Mc264PatternedRenderer.Unbaked.MAP_CODEC,
                    "#1236 registers marrow:patterned in SpecialModelRenderers");

                Identifier blockingId = Identifier.fromNamespaceAndPath("mymod", "item/tower_shield_blocking");
                Identifier bodyId = Identifier.fromNamespaceAndPath("mymod", "item/tower_shield");
                SpecialModelWrapper.Unbaked wrapper = new SpecialModelWrapper.Unbaked(blockingId, Optional.empty(), u);
                List<Identifier> deps = new ArrayList<>();
                wrapper.resolveDependencies(deps::add);
                Mc264PatternedRenderer.onSpecialModelResolveDependencies(wrapper, deps::add);
                check(deps.equals(List.of(blockingId, bodyId)),
                    "#1236 forwards model dependency when model != base: " + deps);

                deps.clear();
                SpecialModelWrapper.Unbaked vanillaWrap =
                    new SpecialModelWrapper.Unbaked(blockingId, Optional.empty(), ShieldSpecialRenderer.Unbaked.INSTANCE);
                Mc264PatternedRenderer.onSpecialModelResolveDependencies(vanillaWrap, deps::add);
                Mc264PatternedRenderer.onSpecialModelResolveDependencies(null, deps::add);
                Mc264PatternedRenderer.onSpecialModelResolveDependencies(wrapper, null);
                check(deps.isEmpty(), "#1236 non-resolvable and null wrapper are no-ops");

                // 3. Planar projection right-handedness for all 6 directions + overlay/glint geometry.
                for (Direction d : Direction.values()) {
                    Vector3f right = new Vector3f(
                        Mc264PatternedRenderer.projectRight(d, 1, 0, 0),
                        Mc264PatternedRenderer.projectRight(d, 0, 1, 0),
                        Mc264PatternedRenderer.projectRight(d, 0, 0, 1));
                    Vector3f up = new Vector3f(
                        -Mc264PatternedRenderer.projectDown(d, 1, 0, 0),
                        -Mc264PatternedRenderer.projectDown(d, 0, 1, 0),
                        -Mc264PatternedRenderer.projectDown(d, 0, 0, 1));
                    Vector3f cross = right.cross(up, new Vector3f());
                    Vector3fc n = d.getUnitVec3f();
                    checkNear(cross.x(), n.x(), 1e-6f, "#1236 right-handed x " + d);
                    checkNear(cross.y(), n.y(), 1e-6f, "#1236 right-handed y " + d);
                    checkNear(cross.z(), n.z(), 1e-6f, "#1236 right-handed z " + d);
                }

                BakedQuad.MaterialInfo solidMat = new BakedQuad.MaterialInfo(
                    null, ChunkSectionLayer.CUTOUT,
                    Sheets.cutoutItemSheet(), Sheets.cutoutItemGlintSheet(), Sheets.cutoutItemGlintSpecialSheet(),
                    -1, null, 7);
                // NORTH quad: viewer at -Z looking +Z -> top-left is (x=0.8, y=0.9), bottom-right is (x=0.2, y=0.1).
                BakedQuad northQuad = makeQuad(
                    Direction.NORTH,
                    new Vector3f(0.8f, 0.9f, 0.4f),
                    new Vector3f(0.8f, 0.1f, 0.4f),
                    new Vector3f(0.2f, 0.1f, 0.4f),
                    new Vector3f(0.2f, 0.9f, 0.4f),
                    solidMat);
                BakedQuad southQuad = makeQuad(
                    Direction.SOUTH,
                    new Vector3f(0.2f, 0.9f, 0.5f),
                    new Vector3f(0.2f, 0.1f, 0.5f),
                    new Vector3f(0.8f, 0.1f, 0.5f),
                    new Vector3f(0.8f, 0.9f, 0.5f),
                    solidMat);
                var oqs = Mc264PatternedRenderer.buildOverlayQuads(List.of(northQuad, southQuad), List.of(Direction.NORTH));
                check(oqs.length == 1, "#1236 filters to requested NORTH face");
                checkNear(oqs[0].u0, 0.0f, 1e-6f, "#1236 NORTH top-left u=0");
                checkNear(oqs[0].v0, 0.0f, 1e-6f, "#1236 NORTH top-left v=0");
                checkNear(oqs[0].u1, 0.0f, 1e-6f, "#1236 NORTH bottom-left u=0");
                checkNear(oqs[0].v1, 1.0f, 1e-6f, "#1236 NORTH bottom-left v=1");
                checkNear(oqs[0].u2, 1.0f, 1e-6f, "#1236 NORTH bottom-right u=1");
                checkNear(oqs[0].v2, 1.0f, 1e-6f, "#1236 NORTH bottom-right v=1");
                checkNear(oqs[0].u3, 1.0f, 1e-6f, "#1236 NORTH top-right u=1");
                checkNear(oqs[0].v3, 0.0f, 1e-6f, "#1236 NORTH top-right v=0");
                checkNear(oqs[0].p0.z(), 0.4f - Mc264PatternedRenderer.OVERLAY_NORMAL_OFFSET, 1e-6f,
                    "#1236 NORTH offset along -Z");
                check(oqs[0].lightEmission == 7, "#1236 preserves quad lightEmission");

                // Multi-part curved NORTH shield (two halves x in [0, 0.5] and [0.5, 1.0], right half angled).
                BakedQuad leftHalf = makeQuad(
                    Direction.NORTH,
                    new Vector3f(1.0f, 1.0f, 0.4f), new Vector3f(1.0f, 0.0f, 0.4f),
                    new Vector3f(0.5f, 0.0f, 0.4f), new Vector3f(0.5f, 1.0f, 0.4f), solidMat);
                BakedQuad rightWing = makeQuad(
                    Direction.NORTH,
                    new Vector3f(0.5f, 1.0f, 0.4f), new Vector3f(0.5f, 0.0f, 0.4f),
                    new Vector3f(0.0f, 0.0f, 0.6f), new Vector3f(0.0f, 1.0f, 0.6f), solidMat);
                var curved = Mc264PatternedRenderer.buildOverlayQuads(List.of(leftHalf, rightWing), List.of(Direction.NORTH));
                check(curved.length == 2, "#1236 curved shield keeps both NORTH quads");
                checkNear(curved[0].u0, 0.0f, 1e-6f, "#1236 curved left outer u=0");
                checkNear(curved[0].u2, 0.5f, 1e-6f, "#1236 curved seam u=0.5 (left)");
                checkNear(curved[1].u0, 0.5f, 1e-6f, "#1236 curved seam u=0.5 (right)");
                checkNear(curved[1].u2, 1.0f, 1e-6f, "#1236 curved right outer u=1");
                check(curved[1].p0.x() < 0.5f && curved[1].p0.z() < 0.4f,
                    "#1236 angled wing offsets along tilted outward normal");

                // Degenerate zero-width quad skipped without NaN.
                BakedQuad degen = makeQuad(
                    Direction.NORTH,
                    new Vector3f(0.5f, 1.0f, 0.4f), new Vector3f(0.5f, 0.0f, 0.4f),
                    new Vector3f(0.5f, 0.0f, 0.4f), new Vector3f(0.5f, 1.0f, 0.4f), solidMat);
                check(Mc264PatternedRenderer.buildOverlayQuads(List.of(degen), List.of(Direction.NORTH)).length == 0,
                    "#1236 degenerate quad skipped");

                // OverlayQuadCube and GlintQuadCube compile into a recording VertexConsumer.
                List<float[]> emitted = new ArrayList<>();
                List<Integer> emittedLights = new ArrayList<>();
                VertexConsumer rec = new VertexConsumer() {
                    @Override public VertexConsumer addVertex(float x, float y, float z) { return this; }
                    @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
                    @Override public VertexConsumer setColor(int argb) { return this; }
                    @Override public VertexConsumer setUv(float u, float v) { return this; }
                    @Override public VertexConsumer setUv1(int u, int v) { return this; }
                    @Override public VertexConsumer setUv2(int u, int v) { return this; }
                    @Override public VertexConsumer setUv3(float u, float v) { return this; }
                    @Override public VertexConsumer setNormal(float x, float y, float z) { return this; }
                    @Override public VertexConsumer setLineWidth(float w) { return this; }
                    @Override
                    public void addVertex(float x, float y, float z, int col, float u, float v,
                        int ov, int lt, float nx, float ny, float nz) {
                        emitted.add(new float[] { x, y, z, u, v, nx, ny, nz });
                        emittedLights.add(Integer.valueOf(lt));
                    }
                };
                PoseStack ps = new PoseStack();
                ps.translate(2.0f, 3.0f, 4.0f);
                new Mc264PatternedRenderer.OverlayQuadCube(oqs).compile(ps.last(), rec, 0x00A0_0020, 0, -1);
                check(emitted.size() == 4 && emittedLights.get(0).intValue() == 0x00A0_0070,
                    "#1236 OverlayQuadCube emits 4 verts with lightEmission");
                emitted.clear();
                new Mc264PatternedRenderer.GlintQuadCube(List.of(northQuad)).compile(ps.last(), rec, 0x00F0_00F0, 0, -1);
                Vector3f wantP0 = ps.last().pose().transformPosition(northQuad.position0(), new Vector3f());
                check(emitted.size() == 4
                    && Float.floatToRawIntBits(emitted.get(0)[0]) == Float.floatToRawIntBits(wantP0.x())
                    && Float.floatToRawIntBits(emitted.get(0)[1]) == Float.floatToRawIntBits(wantP0.y())
                    && Float.floatToRawIntBits(emitted.get(0)[2]) == Float.floatToRawIntBits(wantP0.z()),
                    "#1236 GlintQuadCube matches Matrix4f.transformPosition bit-for-bit");

                // 4. Unbaked.bake fail-closed cases + valid bake + getExtents + undecorated submit.
                check(u.bake(null) == null, "#1236 bake(null) -> null");
                SpecialModelRenderer.BakingContext nonItemCtx = new SpecialModelRenderer.BakingContext() {
                    @Override public EntityModelSet entityModelSet() { return null; }
                    @Override public SpriteGetter sprites() { return null; }
                    @Override public PlayerSkinRenderCache playerSkinRenderCache() { return null; }
                };
                check(u.bake(nonItemCtx) == null, "#1236 bake(non-ItemModel ctx) -> null");
                check(u.bake(new ItemModel.BakingContext(null, null, null, null, null, null)) == null,
                    "#1236 bake(null baker) -> null");
                check(u.bake(new ItemModel.BakingContext(stubBaker(id -> null), null, null, null, null, null)) == null,
                    "#1236 bake(null resolved) -> null");
                check(u.bake(new ItemModel.BakingContext(
                    stubBaker(id -> stubResolved(MissingCuboidModel.LOCATION.toString(), QuadCollection.EMPTY)),
                    null, null, null, null, null)) == null,
                    "#1236 bake(missing model) -> null");
                check(u.bake(new ItemModel.BakingContext(
                    stubBaker(id -> stubResolved(id.toString(), QuadCollection.EMPTY)),
                    null, null, null, null, null)) == null,
                    "#1236 bake(empty model) -> null");
                check(u.bake(new ItemModel.BakingContext(
                    stubBaker(id -> { throw new IllegalStateException("bad model"); }),
                    null, null, null, null, null)) == null,
                    "#1236 bake(throwing baker) -> null");

                QuadCollection.Builder southOnlyQb = new QuadCollection.Builder();
                southOnlyQb.addUnculledFace(southQuad);
                var noMatchBaked = (Mc264PatternedRenderer.Renderer) u.bake(new ItemModel.BakingContext(
                    stubBaker(id -> stubResolved(id.toString(), southOnlyQb.build())),
                    null, null, null, null, null));
                check(noMatchBaked != null && noMatchBaked.overlayQuadCount() == 0,
                    "#1236 bake with no matching face keeps base renderer with 0 overlay quads");

                QuadCollection.Builder bothQb = new QuadCollection.Builder();
                bothQb.addUnculledFace(northQuad);
                bothQb.addUnculledFace(southQuad);
                var baked = (Mc264PatternedRenderer.Renderer) u.bake(new ItemModel.BakingContext(
                    stubBaker(id -> stubResolved(id.toString(), bothQb.build())),
                    null, null, null, null, null));
                check(baked != null && baked.overlayQuadCount() == 1, "#1236 bake valid model has 1 overlay quad");
                List<Vector3fc> extents = new ArrayList<>();
                baked.getExtents(extents::add);
                baked.getExtents(null);
                check(!extents.isEmpty(), "#1236 getExtents returns baked quad vertices");
                baked.submit(null, null, null, 0, 0, false, 0);
                SubmitNodeStorage storage = new SubmitNodeStorage();
                baked.submit(null, new PoseStack(), storage, 0x00F0_00F0, 0, true, 0);
                check(!storage.getSubmitsPerOrder().isEmpty(), "#1236 undecorated submit records base item");

                // 5. extractFromStack on real ItemStack (BASE_COLOR, BANNER_PATTERNS, 16-layer cap, unbound holder).
                check(Mc264PatternedRenderer.extractFromStack(null) == null, "#1236 extract null");
                check(Mc264PatternedRenderer.extractFromStack(ItemStack.EMPTY) == null, "#1236 extract EMPTY");
                ItemStack customShield = new ItemStack(Items.STICK);
                check(Mc264PatternedRenderer.extractFromStack(customShield) == null, "#1236 extract plain stack");

                customShield.set(DataComponents.BASE_COLOR, DyeColor.RED);
                var baseOnly = Mc264PatternedRenderer.extractFromStack(customShield);
                check(baseOnly != null && baseOnly.baseColor() == DyeColor.RED && baseOnly.layers().isEmpty(),
                    "#1236 extract BASE_COLOR only");

                ItemStack patOnlyStack = new ItemStack(Items.STICK);
                Holder<BannerPattern> stripeHolder = Holder.direct(new BannerPattern(
                    Identifier.withDefaultNamespace("stripe_center"), "block.minecraft.banner.stripe_center"));
                patOnlyStack.set(DataComponents.BANNER_PATTERNS, new BannerPatternLayers(
                    List.of(new BannerPatternLayers.Layer(stripeHolder, DyeColor.BLUE))));
                var patOnly = Mc264PatternedRenderer.extractFromStack(patOnlyStack);
                check(patOnly != null && patOnly.baseColor() == DyeColor.WHITE
                    && patOnly.layers().size() == 1
                    && patOnly.layers().get(0).color() == DyeColor.BLUE,
                    "#1236 extract BANNER_PATTERNS only defaults baseColor to WHITE");

                List<BannerPatternLayers.Layer> manyLayers = new ArrayList<>();
                for (int i = 0; i < 20; i++) {
                    Holder<BannerPattern> h = Holder.direct(new BannerPattern(
                        Identifier.fromNamespaceAndPath("demo", "p" + i), "demo.p" + i));
                    manyLayers.add(new BannerPatternLayers.Layer(h, DyeColor.byId(i & 15)));
                }
                customShield.set(DataComponents.BANNER_PATTERNS, new BannerPatternLayers(manyLayers));
                var cappedArg = Mc264PatternedRenderer.extractFromStack(customShield);
                check(cappedArg != null && cappedArg.layers().size() == Mc264PatternedRenderer.MAX_PATTERNS
                    && cappedArg.layers().get(15).assetId().equals(Identifier.fromNamespaceAndPath("demo", "p15")),
                    "#1236 extract caps layers at 16 in order");

                HolderOwner<BannerPattern> owner = new HolderOwner<>() {};
                Holder.Reference<BannerPattern> unbound = Holder.Reference.createStandAlone(
                    owner, ResourceKey.create(Registries.BANNER_PATTERN, Identifier.fromNamespaceAndPath("demo", "unbound")));
                ItemStack unboundStack = new ItemStack(Items.STICK);
                unboundStack.set(DataComponents.BANNER_PATTERNS, new BannerPatternLayers(
                    List.of(new BannerPatternLayers.Layer(unbound, DyeColor.LIME))));
                check(Mc264PatternedRenderer.extractFromStack(unboundStack) == null,
                    "#1236 unbound pattern holder skipped cleanly");

                Mc264PatternedRenderer.onModelsReloaded();
                var afterReload = Mc264PatternedRenderer.extractFromStack(patOnlyStack);
                check(afterReload != null && !afterReload.equals(patOnly),
                    "#1236 RenderArg epoch advances on reload");

                // 6. Dye tint parity with BannerRenderer.DYED_PATTERN_COLOR.
                for (DyeColor dc : DyeColor.values()) {
                    check(CommonColors.TEXTURE_TINT_COLORS.pick(dc).equals(BannerRenderer.DYED_PATTERN_COLOR.pick(dc)),
                        "#1236 tint matches BannerRenderer for " + dc);
                }

                // 7. buildComposite against real 26.4.1 vanilla PNGs + synthetic round mask + fail-closed paths.
                byte[] roundMaskPng = encodeRoundMaskPng(16);
                byte[] corruptPng = "not a png".getBytes(StandardCharsets.UTF_8);
                byte[] oversizedPng = makePngHeader(1024, 1024);
                Identifier roundMaskId = Identifier.fromNamespaceAndPath("mymod", "entity/shield/round");
                Identifier missingMaskId = Identifier.fromNamespaceAndPath("mymod", "entity/shield/missing");
                Identifier corruptMaskId = Identifier.fromNamespaceAndPath("mymod", "entity/shield/corrupt");
                Identifier overMaskId = Identifier.fromNamespaceAndPath("mymod", "entity/shield/oversized");
                AtomicInteger missingLookups = new AtomicInteger();
                ClassLoader cl = Mc264MimicModelsTest.class.getClassLoader();
                ResourceProvider rp = loc -> {
                    if (loc.equals(Mc264PatternedRenderer.maskResourceLocation(roundMaskId))) {
                        return Optional.of(new Resource(null, () -> new ByteArrayInputStream(roundMaskPng)));
                    }
                    if (loc.equals(Mc264PatternedRenderer.maskResourceLocation(missingMaskId))) {
                        missingLookups.incrementAndGet();
                        return Optional.empty();
                    }
                    if (loc.equals(Mc264PatternedRenderer.maskResourceLocation(corruptMaskId))) {
                        return Optional.of(new Resource(null, () -> new ByteArrayInputStream(corruptPng)));
                    }
                    if (loc.equals(Mc264PatternedRenderer.maskResourceLocation(overMaskId))) {
                        return Optional.of(new Resource(null, () -> new ByteArrayInputStream(oversizedPng)));
                    }
                    String cpPath = "assets/" + loc.getNamespace() + "/" + loc.getPath();
                    if (cl.getResource(cpPath) == null) {
                        return Optional.empty();
                    }
                    return Optional.of(new Resource(null, () -> cl.getResourceAsStream(cpPath)));
                };

                // Missing, corrupt, and oversized masks fail closed (null, never unmasked) and cache failure.
                check(Mc264PatternedRenderer.buildComposite(rp, missingMaskId,
                    Mc264PatternedRenderer.PatternAtlas.SHIELD, DyeColor.RED, List.of(),
                    PatternedBootstrapChecks::decodeWithImageIo) == null, "#1236 missing mask fails closed");
                check(Mc264PatternedRenderer.buildComposite(rp, missingMaskId,
                    Mc264PatternedRenderer.PatternAtlas.SHIELD, DyeColor.BLUE, List.of(),
                    PatternedBootstrapChecks::decodeWithImageIo) == null && missingLookups.get() == 1,
                    "#1236 missing mask failure cached (no repeat lookup)");
                check(Mc264PatternedRenderer.buildComposite(rp, corruptMaskId,
                    Mc264PatternedRenderer.PatternAtlas.SHIELD, DyeColor.RED, List.of(),
                    PatternedBootstrapChecks::decodeWithImageIo) == null, "#1236 corrupt mask fails closed");
                check(Mc264PatternedRenderer.buildComposite(rp, overMaskId,
                    Mc264PatternedRenderer.PatternAtlas.SHIELD, DyeColor.RED, List.of(),
                    PatternedBootstrapChecks::decodeWithImageIo) == null, "#1236 oversized mask fails closed");
                check(Mc264PatternedRenderer.buildComposite(loc -> Optional.empty(), null,
                    Mc264PatternedRenderer.PatternAtlas.SHIELD, DyeColor.RED, List.of(),
                    PatternedBootstrapChecks::decodeWithImageIo) == null, "#1236 missing base.png fails closed");

                Mc264PatternedRenderer.onModelsReloaded();
                var stripeKey = new Mc264PatternedRenderer.PatternLayerKey(
                    Identifier.withDefaultNamespace("stripe_center"), DyeColor.WHITE);
                var missingLayerKey = new Mc264PatternedRenderer.PatternLayerKey(
                    Identifier.fromNamespaceAndPath("mymod", "no_such_pattern"), DyeColor.LIME);
                var roundComp = Mc264PatternedRenderer.buildComposite(
                    rp, roundMaskId, Mc264PatternedRenderer.PatternAtlas.SHIELD,
                    DyeColor.RED, List.of(stripeKey, missingLayerKey),
                    PatternedBootstrapChecks::decodeWithImageIo);
                check(roundComp != null && roundComp.width == 32 && roundComp.height == 32,
                    "#1236 real 26.4.1 round shield composite is 32x32");
                check(roundComp.pixel(0, 0) == 0 && roundComp.pixel(31, 31) == 0,
                    "#1236 round shield corners masked out");
                int centerPx = roundComp.pixel(16, 16);
                int cr = (centerPx >>> 16) & 0xFF;
                int cg = (centerPx >>> 8) & 0xFF;
                int cb = centerPx & 0xFF;
                check((centerPx >>> 24) == 255 && cr > 180 && cg > 180 && cb > 180,
                    "#1236 round shield center has white stripe: " + Integer.toHexString(centerPx));
                int sidePx = roundComp.pixel(6, 16);
                int sr = (sidePx >>> 16) & 0xFF;
                int sg = (sidePx >>> 8) & 0xFF;
                int sb = sidePx & 0xFF;
                check((sidePx >>> 24) == 255 && sr > sg + 60 && sr > sb + 60,
                    "#1236 round shield side inside circle is red base: " + Integer.toHexString(sidePx));
                check(Mc264PatternedRenderer.maskCacheSize() == 1 && Mc264PatternedRenderer.patternCacheSize() == 2,
                    "#1236 source image caches hold 1 mask + 2 patterns");

                var bannerComp = Mc264PatternedRenderer.buildComposite(
                    rp, null, Mc264PatternedRenderer.PatternAtlas.BANNER,
                    DyeColor.BLUE, List.of(), PatternedBootstrapChecks::decodeWithImageIo);
                check(bannerComp != null && bannerComp.width == 20 && bannerComp.height == 40
                    && (bannerComp.pixel(10, 20) >>> 24) == 255,
                    "#1236 real 26.4.1 banner atlas crops 20x40");

                Mc264PatternedRenderer.onModelsReloaded();
                check(Mc264PatternedRenderer.maskCacheSize() == 0 && Mc264PatternedRenderer.patternCacheSize() == 0,
                    "#1236 onModelsReloaded clears mask and pattern caches");
            } finally {
                Mc264PatternedRenderer.reset();
            }
        }
    }

    /** Pure #1358 tests that run on both the 18-JAR compile-only CP and the full runtime CP. */
    private static void testComponentNbtPropertyPure() {
        Mc264ComponentNbtProperty.reset();
        try {
            // 1. Path parsing and validation.
            var single = Mc264ComponentNbtProperty.parsePath("Age");
            check(single.isSuccess() && Arrays.equals(single.getOrThrow(), new String[] { "Age" }),
                "#1358 parsePath single");
            var nested = Mc264ComponentNbtProperty.parsePath("a.b.c");
            check(nested.isSuccess() && Arrays.equals(nested.getOrThrow(), new String[] { "a", "b", "c" }),
                "#1358 parsePath nested");
            var depth8 = Mc264ComponentNbtProperty.parsePath("1.2.3.4.5.6.7.8");
            check(depth8.isSuccess() && depth8.getOrThrow().length == 8, "#1358 parsePath max depth 8 ok");
            check(Mc264ComponentNbtProperty.parsePath("1.2.3.4.5.6.7.8.9").isError(),
                "#1358 parsePath rejects depth 9");
            String len256 = "a".repeat(Mc264ComponentNbtProperty.MAX_PATH_LENGTH);
            check(Mc264ComponentNbtProperty.parsePath(len256).isSuccess(), "#1358 parsePath len 256 ok");
            check(Mc264ComponentNbtProperty.parsePath(len256 + "a").isError(), "#1358 parsePath rejects len 257");
            for (String bad : new String[] { null, "", ".", "..", ".Age", "Age.", "a..b", "a.\nb", "a\u0000b", "a\u007Fb" }) {
                check(Mc264ComponentNbtProperty.parsePath(bad).isError(),
                    "#1358 parsePath rejects: " + String.valueOf(bad));
            }

            // 2. PATH_CODEC and FINITE_DOUBLE_CODEC validation (including NaN / +-Inf).
            check(Mc264ComponentNbtProperty.PATH_CODEC.parse(JsonOps.INSTANCE, new JsonPrimitive("Age")).isSuccess(),
                "#1358 PATH_CODEC accepts Age");
            check(Mc264ComponentNbtProperty.PATH_CODEC.parse(JsonOps.INSTANCE, new JsonPrimitive("a..b")).isError(),
                "#1358 PATH_CODEC rejects a..b");
            check(Mc264ComponentNbtProperty.FINITE_DOUBLE_CODEC.parse(JsonOps.INSTANCE, new JsonPrimitive(-1.0)).isSuccess(),
                "#1358 FINITE_DOUBLE_CODEC accepts -1");
            check(Mc264ComponentNbtProperty.FINITE_DOUBLE_CODEC.parse(JsonOps.INSTANCE, new JsonPrimitive(Double.NaN)).isError(),
                "#1358 FINITE_DOUBLE_CODEC rejects NaN");
            check(Mc264ComponentNbtProperty.FINITE_DOUBLE_CODEC
                .parse(JsonOps.INSTANCE, new JsonPrimitive(Double.POSITIVE_INFINITY)).isError(),
                "#1358 FINITE_DOUBLE_CODEC rejects +Inf");
            check(Mc264ComponentNbtProperty.FINITE_DOUBLE_CODEC
                .parse(JsonOps.INSTANCE, new JsonPrimitive(Double.NEGATIVE_INFINITY)).isError(),
                "#1358 FINITE_DOUBLE_CODEC rejects -Inf");

            // 3. validateBounds and matchesBounds (inclusive, neither, min-only, max-only, both, -0.0, NaN/Inf).
            check(Mc264ComponentNbtProperty.validateBounds(Optional.empty(), Optional.empty()).isSuccess(),
                "#1358 bounds empty ok");
            check(Mc264ComponentNbtProperty.validateBounds(Optional.of(5.0), Optional.of(5.0)).isSuccess(),
                "#1358 bounds min == max ok");
            check(Mc264ComponentNbtProperty.validateBounds(Optional.of(5.0), Optional.of(4.999)).isError(),
                "#1358 bounds min > max rejected");
            check(Mc264ComponentNbtProperty.validateBounds(Optional.of(Double.NaN), Optional.empty()).isError(),
                "#1358 bounds NaN min rejected");
            check(Mc264ComponentNbtProperty.validateBounds(Optional.empty(), Optional.of(Double.POSITIVE_INFINITY)).isError(),
                "#1358 bounds +Inf max rejected");

            check(Mc264ComponentNbtProperty.matchesBounds(0.0, false, 0, false, 0), "#1358 neither bound accepts 0");
            check(!Mc264ComponentNbtProperty.matchesBounds(Double.NaN, false, 0, false, 0), "#1358 neither rejects NaN");
            check(!Mc264ComponentNbtProperty.matchesBounds(Double.POSITIVE_INFINITY, false, 0, false, 0),
                "#1358 neither rejects +Inf");
            check(!Mc264ComponentNbtProperty.matchesBounds(Double.NEGATIVE_INFINITY, true, -10, false, 0),
                "#1358 min-only rejects -Inf");
            check(!Mc264ComponentNbtProperty.matchesBounds(Double.POSITIVE_INFINITY, true, 0, false, 0),
                "#1358 min-only rejects +Inf");
            check(Mc264ComponentNbtProperty.matchesBounds(-24000, false, 0, true, -1), "#1358 max=-1 accepts -24000");
            check(Mc264ComponentNbtProperty.matchesBounds(-1, false, 0, true, -1), "#1358 max=-1 accepts -1 (inclusive)");
            check(!Mc264ComponentNbtProperty.matchesBounds(0, false, 0, true, -1), "#1358 max=-1 rejects 0");
            check(Mc264ComponentNbtProperty.matchesBounds(-0.0, true, 0.0, true, 0.0), "#1358 -0.0 matches [0,0]");
            check(Mc264ComponentNbtProperty.matchesBounds(10.0, true, 10.0, true, 20.0), "#1358 [10,20] accepts 10");
            check(Mc264ComponentNbtProperty.matchesBounds(20.0, true, 10.0, true, 20.0), "#1358 [10,20] accepts 20");
            check(!Mc264ComponentNbtProperty.matchesBounds(9.999, true, 10.0, true, 20.0), "#1358 [10,20] rejects 9.999");
            check(!Mc264ComponentNbtProperty.matchesBounds(20.001, true, 10.0, true, 20.0), "#1358 [10,20] rejects 20.001");

            // 4. Epoch bump and Mc264MimicModels.reset propagation on compile-only CP.
            long e0 = Mc264ComponentNbtProperty.cacheEpoch();
            Mc264ComponentNbtProperty.onModelsReloaded();
            long e1 = Mc264ComponentNbtProperty.cacheEpoch();
            check(e1 > e0, "#1358 onModelsReloaded bumps epoch");
            Mc264MimicModels.reset();
            long e2 = Mc264ComponentNbtProperty.cacheEpoch();
            check(e2 > e1, "#1358 Mc264MimicModels.reset bumps epoch");
        } finally {
            Mc264ComponentNbtProperty.reset();
        }
    }

    /** Isolated #1358 checks requiring full Minecraft runtime classpath (codecs, registries, NBT, ItemStack). */
    private static final class ComponentNbtBootstrapChecks {
        private ComponentNbtBootstrapChecks() {}

        private static boolean eval(Mc264ComponentNbtProperty.Property prop, ItemStack stack) {
            return prop.get(stack, null, null, 0, ItemDisplayContext.GUI);
        }

        static void run() {
            Mc264ComponentNbtProperty.reset();
            try {
                // 1. Registry bootstrap + dispatchMap codec round-trip (matches ConditionalItemModelProperties).
                MappedRegistry<MapCodec<? extends ConditionalItemModelProperty>> reg =
                    new MappedRegistry<>(
                        ResourceKey.createRegistryKey(Identifier.fromNamespaceAndPath("marrow", "test_cimp_1358")),
                        Lifecycle.stable());
                Mc264ComponentNbtProperty.onConditionalItemModelPropertiesBootstrap(null);
                Mc264ComponentNbtProperty.onConditionalItemModelPropertiesBootstrap(reg);
                reg.freeze();
                Identifier propId = Identifier.fromNamespaceAndPath("marrow", "component_nbt");
                check(reg.getValue(propId) == Mc264ComponentNbtProperty.Property.MAP_CODEC,
                    "#1358 registers marrow:component_nbt in ConditionalItemModelProperties registry");

                com.mojang.serialization.Codec<ConditionalItemModelProperty> dispatchCodec = reg.byNameCodec()
                    .<ConditionalItemModelProperty>dispatchMap(
                        "property",
                        (ConditionalItemModelProperty p) -> p.type(),
                        (MapCodec<? extends ConditionalItemModelProperty> c) -> c)
                    .codec();
                JsonElement issueJson = JsonParser.parseString(
                    "{\"property\":\"marrow:component_nbt\",\"component\":\"minecraft:bucket_entity_data\","
                        + "\"path\":\"Age\",\"max\":-1}");
                var dispRes = dispatchCodec.parse(JsonOps.INSTANCE, issueJson);
                check(dispRes.isSuccess() && dispRes.getOrThrow() instanceof Mc264ComponentNbtProperty.Property,
                    "#1358 dispatchMap parses issue JSON: " + dispRes);
                var babyProp = (Mc264ComponentNbtProperty.Property) dispRes.getOrThrow();
                check(babyProp.component().equals(Identifier.withDefaultNamespace("bucket_entity_data"))
                    && "Age".equals(babyProp.path())
                    && babyProp.segmentCount() == 1
                    && babyProp.min().isEmpty()
                    && babyProp.max().equals(Optional.of(-1.0)),
                    "#1358 issue JSON fields");
                var dispEnc = dispatchCodec.encodeStart(JsonOps.INSTANCE, babyProp).getOrThrow();
                check(babyProp.equals(dispatchCodec.parse(JsonOps.INSTANCE, dispEnc).getOrThrow()),
                    "#1358 dispatchMap round-trip");

                // 2. Property.MAP_CODEC round-trips (min-only, both, neither) and invalid inputs.
                var codec = Mc264ComponentNbtProperty.Property.MAP_CODEC.codec();
                var bothProp = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"a.b.c\",\"min\":-2.5,\"max\":10.5}"))
                    .getOrThrow();
                check(bothProp.segmentCount() == 3
                    && bothProp.equals(codec.parse(JsonOps.INSTANCE,
                        codec.encodeStart(JsonOps.INSTANCE, bothProp).getOrThrow()).getOrThrow()),
                    "#1358 both-bounds nested round-trip");
                var minOnlyProp = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"tier\",\"min\":3}")).getOrThrow();
                var neitherProp = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"tier\"}")).getOrThrow();
                check(neitherProp.min().isEmpty() && neitherProp.max().isEmpty(), "#1358 neither-bound defaults");

                for (String bad : new String[] {
                    "{}",
                    "{\"component\":\"minecraft:custom_data\"}",
                    "{\"path\":\"Age\"}",
                    "{\"component\":\"Bad ID!\",\"path\":\"Age\"}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"\"}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\".Age\"}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"Age.\"}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"a..b\"}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"1.2.3.4.5.6.7.8.9\"}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"" + "x".repeat(257) + "\"}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"Age\",\"min\":5,\"max\":4}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"Age\",\"min\":\"0\"}",
                    "{\"component\":\"minecraft:custom_data\",\"path\":\"Age\",\"max\":true}"
                }) {
                    check(codec.parse(JsonOps.INSTANCE, JsonParser.parseString(bad)).isError(),
                        "#1358 codec rejects: " + (bad.length() > 80 ? bad.substring(0, 80) + "..." : bad));
                }
                for (double nonFinite : new double[] { Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY }) {
                    JsonObject objMin = new JsonObject();
                    objMin.addProperty("component", "minecraft:custom_data");
                    objMin.addProperty("path", "Age");
                    objMin.add("min", new JsonPrimitive(nonFinite));
                    check(codec.parse(JsonOps.INSTANCE, objMin).isError(), "#1358 codec rejects non-finite min " + nonFinite);

                    JsonObject objMax = new JsonObject();
                    objMax.addProperty("component", "minecraft:custom_data");
                    objMax.addProperty("path", "Age");
                    objMax.add("max", new JsonPrimitive(nonFinite));
                    check(codec.parse(JsonOps.INSTANCE, objMax).isError(), "#1358 codec rejects non-finite max " + nonFinite);
                }

                // 3. bucket_entity_data: Age = -24000, -1, 0, missing, empty, null stack, and non-mutation.
                check(!eval(babyProp, null), "#1358 null stack -> false");
                check(!eval(babyProp, ItemStack.EMPTY), "#1358 empty stack -> false");
                ItemStack bucket = new ItemStack(Items.AXOLOTL_BUCKET);
                check(!eval(babyProp, bucket), "#1358 default axolotl bucket without Age -> false");
                bucket.set(DataComponents.BUCKET_ENTITY_DATA, CustomData.EMPTY);
                check(!eval(babyProp, bucket), "#1358 empty CustomData -> false");

                CompoundTag babyTag = new CompoundTag();
                babyTag.putInt("Age", -24000);
                babyTag.putFloat("Health", 14.0f);
                CompoundTag babySnapshot = babyTag.copy();
                CustomData babyCd = CustomData.of(babyTag);
                bucket.set(DataComponents.BUCKET_ENTITY_DATA, babyCd);
                check(eval(babyProp, bucket), "#1358 bucket Age=-24000 matches max=-1");
                // Second call hits weak-ref CustomData cache and returns the same result.
                check(eval(babyProp, bucket) && Mc264ComponentNbtProperty.customCacheOccupiedCount() >= 1,
                    "#1358 bucket cached hit");
                check(bucket.get(DataComponents.BUCKET_ENTITY_DATA) == babyCd
                    && babyCd.copyTag().equals(babySnapshot),
                    "#1358 bucket_entity_data not mutated");

                CompoundTag edgeTag = new CompoundTag();
                edgeTag.putInt("Age", -1);
                bucket.set(DataComponents.BUCKET_ENTITY_DATA, CustomData.of(edgeTag));
                check(eval(babyProp, bucket), "#1358 bucket Age=-1 matches max=-1 (inclusive)");

                CompoundTag adultTag = new CompoundTag();
                adultTag.putInt("Age", 0);
                bucket.set(DataComponents.BUCKET_ENTITY_DATA, CustomData.of(adultTag));
                check(!eval(babyProp, bucket), "#1358 bucket Age=0 does not match max=-1");

                // 4. custom_data: nested path, all 6 NumericTag types, min/max/both/neither, NaN/Inf/non-numeric/missing.
                ItemStack item = new ItemStack(Items.STICK);
                CompoundTag root = new CompoundTag();
                CompoundTag a = new CompoundTag();
                CompoundTag b = new CompoundTag();
                b.putDouble("c", 10.5);
                a.put("b", b);
                root.put("a", a);
                root.put("tier", IntTag.valueOf(3));
                root.put("byte_v", ByteTag.valueOf((byte) 1));
                root.put("short_v", ShortTag.valueOf((short) -50));
                root.put("long_v", LongTag.valueOf(1_000_000_000_000L));
                root.put("float_v", FloatTag.valueOf(2.5f));
                root.put("double_v", DoubleTag.valueOf(-0.25));
                root.put("nan_d", DoubleTag.valueOf(Double.NaN));
                root.put("nan_f", FloatTag.valueOf(Float.NaN));
                root.put("inf_d", DoubleTag.valueOf(Double.POSITIVE_INFINITY));
                root.put("ninf_f", FloatTag.valueOf(Float.NEGATIVE_INFINITY));
                root.put("str_num", StringTag.valueOf("-1"));
                root.put("list_v", new ListTag());
                root.put("comp_v", new CompoundTag());
                CompoundTag rootSnapshot = root.copy();
                item.set(DataComponents.CUSTOM_DATA, CustomData.of(root));

                check(eval(bothProp, item), "#1358 nested a.b.c=10.5 in [-2.5,10.5]");
                check(eval(minOnlyProp, item), "#1358 min-only tier=3 >= 3");
                check(eval(neitherProp, item), "#1358 neither-bound tier=3 present");

                Identifier cdId = Identifier.withDefaultNamespace("custom_data");
                check(eval(new Mc264ComponentNbtProperty.Property(cdId, "byte_v", Optional.of(1.0), Optional.of(1.0)), item),
                    "#1358 ByteTag");
                check(eval(new Mc264ComponentNbtProperty.Property(cdId, "short_v", Optional.of(-50.0), Optional.of(-50.0)), item),
                    "#1358 ShortTag");
                check(eval(new Mc264ComponentNbtProperty.Property(cdId, "long_v", Optional.of(1e12), Optional.of(1e12)), item),
                    "#1358 LongTag");
                check(eval(new Mc264ComponentNbtProperty.Property(cdId, "float_v", Optional.of(2.5), Optional.of(2.5)), item),
                    "#1358 FloatTag");
                check(eval(new Mc264ComponentNbtProperty.Property(cdId, "double_v", Optional.of(-0.5), Optional.of(0.0)), item),
                    "#1358 DoubleTag");

                for (String missingOrBad : new String[] {
                    "missing", "a.missing.c", "tier.sub", "nan_d", "nan_f", "inf_d", "ninf_f", "str_num", "list_v", "comp_v"
                }) {
                    var p = new Mc264ComponentNbtProperty.Property(cdId, missingOrBad, Optional.empty(), Optional.empty());
                    check(!eval(p, item), "#1358 returns false for " + missingOrBad);
                }
                check(!eval(new Mc264ComponentNbtProperty.Property(cdId, "inf_d", Optional.of(0.0), Optional.empty()), item),
                    "#1358 +Inf rejected even with min=0");
                check(!eval(new Mc264ComponentNbtProperty.Property(cdId, "tier", Optional.of(4.0), Optional.empty()), item),
                    "#1358 min-only tier=3 < 4 -> false");
                check(!eval(new Mc264ComponentNbtProperty.Property(cdId, "a.b.c", Optional.of(-2.5), Optional.of(10.4)), item),
                    "#1358 nested a.b.c=10.5 > 10.4 -> false");
                check(item.get(DataComponents.CUSTOM_DATA).copyTag().equals(rootSnapshot),
                    "#1358 custom_data not mutated");

                // 5. entity_data and block_entity_data (TypedEntityData<?>, zero-copy read-only, non-mutation).
                CompoundTag entTag = new CompoundTag();
                entTag.putInt("Age", -12000);
                CompoundTag entNested = new CompoundTag();
                entNested.putInt("level", 4);
                entTag.put("meta", entNested);
                CompoundTag entSnapshot = entTag.copy();
                ItemStack egg = new ItemStack(Items.AXOLOTL_SPAWN_EGG);
                TypedEntityData<EntityType<?>> ted = TypedEntityData.of(EntityTypes.AXOLOTL, entTag);
                egg.set(DataComponents.ENTITY_DATA, ted);
                Identifier edId = Identifier.withDefaultNamespace("entity_data");
                check(eval(new Mc264ComponentNbtProperty.Property(edId, "Age", Optional.empty(), Optional.of(-1.0)), egg),
                    "#1358 entity_data Age=-12000 matches max=-1");
                check(eval(new Mc264ComponentNbtProperty.Property(edId, "meta.level", Optional.of(4.0), Optional.of(4.0)), egg),
                    "#1358 entity_data nested meta.level=4");
                check(!eval(new Mc264ComponentNbtProperty.Property(edId, "nope", Optional.empty(), Optional.empty()), egg),
                    "#1358 entity_data missing key -> false");
                check(entTag.equals(entSnapshot) && ted.copyTagWithoutId().equals(entSnapshot),
                    "#1358 entity_data not mutated");

                CompoundTag beTag = new CompoundTag();
                beTag.putShort("lit_time_remaining", (short) 120);
                CompoundTag beSnapshot = beTag.copy();
                ItemStack furnace = new ItemStack(Items.FURNACE);
                TypedEntityData<BlockEntityType<?>> beData = TypedEntityData.of(BlockEntityTypes.FURNACE, beTag);
                furnace.set(DataComponents.BLOCK_ENTITY_DATA, beData);
                Identifier bedId = Identifier.withDefaultNamespace("block_entity_data");
                check(eval(new Mc264ComponentNbtProperty.Property(bedId, "lit_time_remaining", Optional.of(1.0), Optional.empty()), furnace),
                    "#1358 block_entity_data lit_time_remaining=120 >= 1");
                check(!eval(new Mc264ComponentNbtProperty.Property(bedId, "lit_time_remaining", Optional.of(200.0), Optional.empty()), furnace),
                    "#1358 block_entity_data lit_time_remaining=120 < 200 -> false");
                check(beTag.equals(beSnapshot) && beData.copyTagWithoutId().equals(beSnapshot),
                    "#1358 block_entity_data not mutated");

                // 6. Unknown and unsupported components fail closed (false + one-time warning, never crash decode/reload).
                var unknownRes = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"component\":\"mymod:no_such_component\",\"path\":\"Age\"}"));
                check(unknownRes.isSuccess(), "#1358 unknown component decodes cleanly without crashing reload");
                var unknownProp = unknownRes.getOrThrow();
                int w0 = Mc264ComponentNbtProperty.warnedKeyCount();
                check(!eval(unknownProp, item) && !eval(unknownProp, item), "#1358 unknown component -> false");
                check(Mc264ComponentNbtProperty.warnedKeyCount() == w0 + 1, "#1358 unknown component warned once");

                var unsupportedProp = codec.parse(JsonOps.INSTANCE, JsonParser.parseString(
                    "{\"component\":\"minecraft:damage\",\"path\":\"Age\"}")).getOrThrow();
                ItemStack sword = new ItemStack(Items.IRON_SWORD);
                sword.set(DataComponents.DAMAGE, 5);
                check(!eval(unsupportedProp, sword) && !eval(unsupportedProp, sword),
                    "#1358 unsupported component (Integer) -> false");
                check(Mc264ComponentNbtProperty.warnedKeyCount() == w0 + 2, "#1358 unsupported component warned once");

                // 7. Reset clears weak-ref cache and warning keys.
                Mc264ComponentNbtProperty.onModelsReloaded();
                check(Mc264ComponentNbtProperty.customCacheOccupiedCount() == 0
                    && Mc264ComponentNbtProperty.warnedKeyCount() == 0,
                    "#1358 onModelsReloaded clears cache and warned keys");
            } finally {
                Mc264ComponentNbtProperty.reset();
            }
        }
    }
}
