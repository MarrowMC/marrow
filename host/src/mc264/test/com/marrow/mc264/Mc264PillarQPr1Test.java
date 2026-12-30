package com.marrow.mc264;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.LayeredModelCodec;
import com.marrow.hostcore.LayeredModelCodec.ArmorLayerSpec;
import com.marrow.hostcore.LayeredModelCodec.CtmMode;
import com.marrow.hostcore.LayeredModelCodec.CtmNaming;
import com.marrow.hostcore.LayeredModelCodec.ItemLayerSpec;
import com.marrow.hostcore.Mc264Hooks;
import com.mojang.serialization.JsonOps;
import java.nio.charset.StandardCharsets;
import java.util.BitSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Vector3f;

/**
 * Unit checks for Pillar Q PR 1 (zero-ABI {@code marrow:layered_item}, {@code marrow:armor_layers},
 * and {@code marrow:connected}).
 */
public final class Mc264PillarQPr1Test {
    private static int checks;

    private Mc264PillarQPr1Test() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("[Mc264PillarQPr1Test] FAIL: " + msg);
    }

    private static boolean near(float a, float b) {
        return Math.abs(a - b) < 1.0e-5f;
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("com.mojang.util.UndashedUuid");
            return true;
        } catch (ClassNotFoundException | NoClassDefFoundError ex) {
            return false;
        }
    }

    public static void main(String[] args) {
        testArgbParsing();
        testItemLayerParsingPure();
        testArmorLayerParsingPure();
        testCtmMasksAnd47Bijection();
        testCtmQuartersPure();
        testHookRegistration();
        boolean rt = hasRuntimeCp();
        if (rt) {
            testItemLayerSelectionAndReload();
            testItemModelJsonCodecAndMcp1();
            testSideSpanExtrusion();
            testArmorLayersRuntime();
            testCtmJsonAndUvAxes();
        }
        System.out.println("[Mc264PillarQPr1Test] PASS (" + checks + " checks, runtimeCp=" + rt + ")");
    }

    private static void testArgbParsing() {
        check(LayeredModelCodec.parseArgb("#112233", 0) == 0xFF11_2233, "#RRGGBB");
        check(LayeredModelCodec.parseArgb("#80112233", 0) == 0x8011_2233, "#AARRGGBB");
        check(LayeredModelCodec.parseArgb("0xabcdef", 0) == 0xFFAB_CDEF, "0xRRGGBB");
        check(LayeredModelCodec.parseArgb("0x40abcdef", 0) == 0x40AB_CDEF, "0xAARRGGBB");
        check(LayeredModelCodec.parseArgb("-1", 0) == 0xFFFF_FFFF, "signed -1");
        check(LayeredModelCodec.parseArgb("4294967295", 0) == 0xFFFF_FFFF, "unsigned u32 max");
        check(LayeredModelCodec.parseArgb("not_a_color", 42) == 42, "invalid fallback");
        check(LayeredModelCodec.parseArgb("#12345", 42) == 42, "bad hex len");
        check(LayeredModelCodec.multiplyArgb(0xFFFF_FFFF, 0xFF20_4080) == 0xFF20_4080, "mul white");
        check(LayeredModelCodec.multiplyArgb(0xFFFF_0000, 0xFF00_FF00) == 0xFF00_0000, "mul disjoint");
        check(LayeredModelCodec.multiplyArgb(0x80FF_FFFF, 0xFFFF_FFFF) == 0x80FF_FFFF, "mul alpha");
    }

    private static void testItemLayerParsingPure() {
        String text = "# comment\n"
            + "demo:item/handle\n"
            + "demo:item/head,#ff2376dd,0,0,0,0;"
            + "demo:item/glow,#80ffaa00,99,-1.5,2.25,48\n"
            + "demo:item/../evil,#ffffff\n"
            + "INVALID:item/x\n"
            + "demo:item/clamped,-1,-5,100,-99,0xffff\n";
        List<ItemLayerSpec> list = LayeredModelCodec.parseItemLayers(text);
        check(list.size() == 4, "parsed 4 valid item layers, got " + list.size());
        check(list.get(0).argbTint() == -1 && list.get(0).luminosity() == 0, "defaults");
        check(list.get(1).argbTint() == 0xFF23_76DD && !list.get(1).isTranslucent(), "opaque tint");
        check(list.get(2).isTranslucent() && list.get(2).luminosity() == 15, "alpha translucent + lum clamp");
        check(list.get(2).offsetX() == -1.5f && list.get(2).offsetY() == 2.25f, "offsets");
        check(list.get(2).flags() == (LayeredModelCodec.ITEM_FLAG_UNSHADED | LayeredModelCodec.ITEM_FLAG_SKIP_MISSING), "flags");
        check(list.get(3).luminosity() == 0 && list.get(3).offsetX() == 32.0f && list.get(3).offsetY() == -32.0f, "clamped");
        check(list.get(3).flags() == LayeredModelCodec.ITEM_FLAGS_MASK, "flags masked");

        // Cap at 32.
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 40; i++) sb.append("demo:item/l").append(i).append('\n');
        check(LayeredModelCodec.parseItemLayers(sb.toString()).size() == LayeredModelCodec.MAX_ITEM_LAYERS, "cap 32");

        // Oversized payload rejected.
        byte[] huge = new byte[LayeredModelCodec.MAX_PAYLOAD_BYTES + 1];
        check(LayeredModelCodec.parseItemLayers(huge, 0, huge.length).isEmpty(), "oversized rejected");

    }

    private static void testItemLayerSelectionAndReload() {
        // Large vs small selection.
        ItemLayerSpec sOnly = new ItemLayerSpec("demo:item/s", -1, 0, 0, 0, LayeredModelCodec.ITEM_FLAG_SMALL_ONLY);
        ItemLayerSpec lOnly = new ItemLayerSpec("demo:item/l", -1, 0, 0, 0, LayeredModelCodec.ITEM_FLAG_LARGE_ONLY);
        ItemLayerSpec both = new ItemLayerSpec("demo:item/b", -1, 0, 0, 0, 0);
        ItemLayerSpec defS = new ItemLayerSpec("demo:item/ds", -1, 0, 0, 0, 0);
        ItemLayerSpec defL = new ItemLayerSpec("demo:item/dl", -1, 0, 0, 0, 0);

        var guiSel = Mc264LayeredItemModel.selectLayers(false, true, List.of(sOnly, lOnly, both), false, List.of(), List.of(defS), List.of(defL));
        check(!guiSel.useLarge() && guiSel.layers().equals(List.of(sOnly, both)), "gui filters LARGE_ONLY");

        var handSel = Mc264LayeredItemModel.selectLayers(true, true, List.of(sOnly, lOnly, both), false, List.of(), List.of(defS), List.of(defL));
        check(handSel.useLarge() && handSel.layers().equals(List.of(lOnly, both)), "hand filters SMALL_ONLY when LARGE_ONLY present");

        var handExplicit = Mc264LayeredItemModel.selectLayers(true, true, List.of(both), true, List.of(defL), List.of(defS), List.of());
        check(handExplicit.useLarge() && handExplicit.layers().equals(List.of(defL)), "explicit large_key wins");

        var handSmallOnly = Mc264LayeredItemModel.selectLayers(true, true, List.of(both), false, List.of(), List.of(defS), List.of(defL));
        check(!handSmallOnly.useLarge() && handSmallOnly.layers().equals(List.of(both)), "stack small without large stays small");

        var defHand = Mc264LayeredItemModel.selectLayers(true, false, List.of(), false, List.of(), List.of(defS), List.of(defL));
        check(defHand.useLarge() && defHand.layers().equals(List.of(defL)), "default large in hand");

        check(!Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.GUI), "GUI not large");
        check(!Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.GROUND), "GROUND not large");
        check(!Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.FIXED), "FIXED not large");
        check(Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.FIRST_PERSON_RIGHT_HAND), "1P right large");
        check(Mc264LayeredItemModel.defaultLargeContexts().contains(ItemDisplayContext.THIRD_PERSON_RIGHT_HAND), "3P right large");

        int g0 = Mc264LayeredItemModel.reloadGeneration();
        Mc264LayeredItemModel.onModelsReloaded();
        check(Mc264LayeredItemModel.reloadGeneration() == g0 + 1 && Mc264LayeredItemModel.bakedCacheSize() == 0, "reload bumps gen");
    }

    private static void testItemModelJsonCodecAndMcp1() {
        String json = """
            {
              "base": "minecraft:item/handheld",
              "large_scale": 2.0,
              "large_offset": [-1.0, 1.0],
              "default_layers": [
                { "sprite": "demo:item/handle", "tint": "#8B5A2B" },
                { "sprite": "demo:item/head", "tint": -1, "luminosity": 12, "offset_x": 0.5, "flags": 16 }
              ]
            }
            """;
        var res = Mc264LayeredItemModel.Unbaked.MAP_CODEC.codec().parse(JsonOps.INSTANCE, JsonParser.parseString(json));
        check(res.result().isPresent(), "Unbaked MAP_CODEC parses: " + res.error());
        var u = res.result().get();
        check(u.base().equals(Identifier.withDefaultNamespace("item/handheld")), "base");
        check(u.largeScale() == 2.0f && u.largeOffset().size() == 2, "large scale/offset");
        check(u.defaultLayers().size() == 2 && u.defaultLayers().get(0).tint() == 0xFF8B_5A2B, "hex tint in JSON");
        check(u.defaultLayers().get(1).luminosity() == 12 && u.defaultLayers().get(1).offsetX() == 0.5f, "lum/offset");

        var bad = Mc264LayeredItemModel.ARGB_CODEC.parse(JsonOps.INSTANCE, JsonParser.parseString("\"not-hex\""));
        check(bad.error().isPresent(), "invalid ARGB string rejected by codec");

        // Direct string and canonical MCP1 lookup.
        CompoundTag direct = new CompoundTag();
        direct.putString(LayeredModelCodec.KEY_ITEM_LAYERS, "demo:item/a\n");
        check("demo:item/a\n".equals(Mc264LayeredItemModel.readCustomDataString(
            direct, LayeredModelCodec.KEY_ITEM_LAYERS, LayeredModelCodec.HASH_ITEM_LAYERS)), "direct NBT read");

        byte[] payload = "demo:item/mcp1,#ff00ff00,15\n".getBytes(StandardCharsets.UTF_8);
        byte[] mcp1 = ComponentInternBridge.encodePatchChecked(List.of(
            ComponentInternBridge.ComponentEntry.present(LayeredModelCodec.KEY_ITEM_LAYERS, payload)
        ));
        CompoundTag wrapped = new CompoundTag();
        wrapped.putByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG, mcp1);
        String got = Mc264LayeredItemModel.readCustomDataString(
            wrapped, LayeredModelCodec.KEY_ITEM_LAYERS, LayeredModelCodec.HASH_ITEM_LAYERS);
        check("demo:item/mcp1,#ff00ff00,15\n".equals(got), "canonical MCP1 read");
    }

    private static void testSideSpanExtrusion() {
        // 2x2 solid square inside a 4x4 sprite at (1..2, 1..2) -> exactly 4 merged spans (1 per side).
        BitSet sq = new BitSet(16);
        sq.set(1 * 4 + 1);
        sq.set(1 * 4 + 2);
        sq.set(2 * 4 + 1);
        sq.set(2 * 4 + 2);
        var spans = Mc264LayeredItemModel.computeSideSpans(sq, 4, 4);
        check(spans.size() == 4, "2x2 square produces 4 merged spans, got " + spans.size());
        check(spans.contains(new Mc264LayeredItemModel.SideSpan(Mc264LayeredItemModel.SideDir.UP, 1, 1, 2, 1)), "UP span");
        check(spans.contains(new Mc264LayeredItemModel.SideSpan(Mc264LayeredItemModel.SideDir.DOWN, 1, 2, 2, 2)), "DOWN span");
        check(spans.contains(new Mc264LayeredItemModel.SideSpan(Mc264LayeredItemModel.SideDir.LEFT, 1, 1, 1, 2)), "LEFT span");
        check(spans.contains(new Mc264LayeredItemModel.SideSpan(Mc264LayeredItemModel.SideDir.RIGHT, 2, 1, 2, 2)), "RIGHT span");

        // 3x3 ring with 1x1 hole in center -> 4 outer + 4 inner = 8 spans.
        BitSet ring = new BitSet(9);
        ring.set(0, 9);
        ring.clear(4);
        check(Mc264LayeredItemModel.computeSideSpans(ring, 3, 3).size() == 8, "3x3 hollow ring produces 8 spans");
        check(Mc264LayeredItemModel.computeSideSpans(new BitSet(16), 4, 4).isEmpty(), "empty sprite has 0 spans");
    }

    private static final String SAMPLE_ARMOR_RAW = "humanoid,demo:plate_maille,#ffaaaaaa\n"
        + "humanoid,demo:textures/models/armor/custom.png,#ff33cc99,12,2\n"
        + "humanoid_leggings,demo:legs_overlay,-1,0,4\n"
        + "wings,-\n"
        + "bad_no_tex\n";

    private static void testArmorLayerParsingPure() {
        List<ArmorLayerSpec> specs = LayeredModelCodec.parseArmorLayers(SAMPLE_ARMOR_RAW);
        check(specs.size() == 4, "parsed 4 armor layers, got " + specs.size());
        check(specs.get(0).argbTint() == 0xFFAA_AAAA && !specs.get(0).isOverlay(), "armor 0");
        check(specs.get(1).luminosity() == 12 && specs.get(1).flags() == LayeredModelCodec.ARMOR_FLAG_EMISSIVE, "armor 1");
        check(specs.get(2).isOverlay(), "armor 2 overlay");
        check(specs.get(3).isHideMarker(), "armor 3 hide");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) sb.append("humanoid,demo:a").append(i).append('\n');
        check(LayeredModelCodec.parseArmorLayers(sb.toString()).size() == LayeredModelCodec.MAX_ARMOR_LAYERS, "armor cap 16");
        check(LayeredModelCodec.ARMOR_FLAG_LEFT_WING == (1 << 7), "ARMOR_FLAG_LEFT_WING == 128");
        check(LayeredModelCodec.ARMOR_FLAG_RIGHT_WING == (1 << 8), "ARMOR_FLAG_RIGHT_WING == 256");
        check(LayeredModelCodec.ARMOR_FLAGS_MASK == 0x1FF, "ARMOR_FLAGS_MASK == 0x1FF");
        List<ArmorLayerSpec> wingSpecs = LayeredModelCodec.parseArmorLayers(
            "wings,demo:red,#ffff0000,0,128\n"
            + "wings,demo:blue,#ff0000ff,0,256\n"
            + "wings,demo:both,-1,0,896\n"
            + "humanoid,demo:plate,-1,0,128\n");
        check(wingSpecs.size() == 4, "parsed 4 wing specs");
        check(wingSpecs.get(0).flags() == LayeredModelCodec.ARMOR_FLAG_LEFT_WING, "left wing flag kept");
        check(wingSpecs.get(1).flags() == LayeredModelCodec.ARMOR_FLAG_RIGHT_WING, "right wing flag kept");
        check(wingSpecs.get(2).flags() == (LayeredModelCodec.ARMOR_FLAG_LEFT_WING | LayeredModelCodec.ARMOR_FLAG_RIGHT_WING),
            "both wing flags kept and bit 9 stripped");
        check(wingSpecs.get(3).flags() == LayeredModelCodec.ARMOR_FLAG_LEFT_WING, "non-wings keeps masked flag");
    }

    private static void testArmorLayersRuntime() {
        String raw = SAMPLE_ARMOR_RAW;
        check(!Mc264ArmorLayers.keepsBaseForTest(raw, EquipmentClientInfo.LayerType.HUMANOID), "humanoid replaces base");
        check(Mc264ArmorLayers.visibleCountForTest(raw, EquipmentClientInfo.LayerType.HUMANOID) == 2, "humanoid 2 visible");
        check(Mc264ArmorLayers.keepsBaseForTest(raw, EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS), "overlay keeps base");
        check(Mc264ArmorLayers.visibleCountForTest(raw, EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS) == 1, "leggings 1 visible");
        check(!Mc264ArmorLayers.keepsBaseForTest(raw, EquipmentClientInfo.LayerType.WINGS), "hide marker replaces base");
        check(Mc264ArmorLayers.visibleCountForTest(raw, EquipmentClientInfo.LayerType.WINGS) == 0, "hide marker 0 visible");
        check(Mc264ArmorLayers.keepsBaseForTest(raw, EquipmentClientInfo.LayerType.WOLF_BODY), "untouched type keeps base");

        Identifier shortTex = Mc264ArmorLayers.resolveTextureLocation(EquipmentClientInfo.LayerType.HUMANOID, "tconstruct:plate_bronze");
        check(Identifier.fromNamespaceAndPath("tconstruct", "textures/entity/equipment/humanoid/plate_bronze.png").equals(shortTex), "short armor tex");
        Identifier fullTex = Mc264ArmorLayers.resolveTextureLocation(EquipmentClientInfo.LayerType.HUMANOID, "demo:textures/models/armor/custom.png");
        check(Identifier.fromNamespaceAndPath("demo", "textures/models/armor/custom.png").equals(fullTex), "full armor tex");
        Identifier relPng = Mc264ArmorLayers.resolveTextureLocation(EquipmentClientInfo.LayerType.WINGS, "demo:entity/wings.png");
        check(Identifier.fromNamespaceAndPath("demo", "textures/entity/wings.png").equals(relPng), "rel png armor tex");
        check(Mc264ArmorLayers.resolvedTextureCacheSize() >= 3, "armor tex cache populated");
        Mc264ArmorLayers.onModelsReloaded();
        check(Mc264ArmorLayers.resolvedTextureCacheSize() == 0, "armor tex cache cleared on reload");

        int baseLight = LightCoordsUtil.pack(3, 7);
        int boosted = Mc264ArmorLayers.applyLuminosity(baseLight, 12, false);
        check(LightCoordsUtil.block(boosted) == 12 && LightCoordsUtil.sky(boosted) == 7, "luminosity boost");
        check(Mc264ArmorLayers.applyLuminosity(baseLight, 2, false) == baseLight, "luminosity never dims");
        check(Mc264ArmorLayers.applyLuminosity(baseLight, 0, true) == LightCoordsUtil.FULL_BRIGHT, "emissive fullbright");
        // #1489: per-wing elytra armor layer selection (deferred-render safe, non-wings no-op).
        ElytraWingRuntimeChecks.run();
    }

    private static final class ElytraWingRuntimeChecks {
        private static final class CountingVertexConsumer implements com.mojang.blaze3d.vertex.VertexConsumer {
            int vertices;

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer addVertex(float x, float y, float z) {
                vertices++;
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setColor(int r, int g, int b, int a) {
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setColor(int argb) {
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setUv(float u, float v) {
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setUv1(int u, int v) {
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setUv2(int u, int v) {
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setUv3(float u, float v) {
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setNormal(float x, float y, float z) {
                return this;
            }

            @Override
            public com.mojang.blaze3d.vertex.VertexConsumer setLineWidth(float width) {
                return this;
            }
        }

        static void run() {
            Mc264ArmorLayers.onModelsReloaded();
            check(Mc264ArmorLayers.singleWingModelCacheCountForTest() == 0, "wing cache starts empty");

            net.minecraft.client.model.object.equipment.ElytraModel shared =
                new net.minecraft.client.model.object.equipment.ElytraModel(
                    net.minecraft.client.model.object.equipment.ElytraModel.createLayer().bakeRoot());
            net.minecraft.client.renderer.entity.state.HumanoidRenderState adult =
                new net.minecraft.client.renderer.entity.state.HumanoidRenderState();
            adult.isBaby = false;
            adult.isCrouching = true;
            adult.elytraRotX = 0.4f;
            adult.elytraRotY = 0.2f;
            adult.elytraRotZ = -0.35f;

            int fLeft = LayeredModelCodec.ARMOR_FLAG_LEFT_WING;
            int fRight = LayeredModelCodec.ARMOR_FLAG_RIGHT_WING;

            // Neither or both set -> original shared model (both wings).
            check(Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.WINGS, shared, adult, 0) == shared,
                "neither wing flag returns shared model");
            check(Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.WINGS, shared, adult, fLeft | fRight) == shared,
                "both wing flags returns shared model");
            // Non-wings layer type -> no-op even when a single wing flag is set.
            check(Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.HUMANOID, shared, adult, fLeft) == shared,
                "humanoid ignores left wing flag");
            check(Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.HUMANOID_LEGGINGS, shared, adult, fRight) == shared,
                "leggings ignores right wing flag");
            check(Mc264ArmorLayers.singleWingModelCacheCountForTest() == 0, "no-op does not bake wing models");

            // Left-only and right-only adult models are distinct, cached, and do not mutate shared.
            net.minecraft.client.model.Model<?> leftM =
                Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.WINGS, shared, adult, fLeft);
            net.minecraft.client.model.Model<?> rightM =
                Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.WINGS, shared, adult, fRight);
            check(leftM != shared && rightM != shared && leftM != rightM, "distinct single-wing models");
            check(Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.WINGS, shared, adult, fLeft) == leftM,
                "left adult model cached");
            check(shared.root().getChild("left_wing").visible && shared.root().getChild("right_wing").visible,
                "shared ElytraModel visibility untouched");

            // Simulate deferred ModelFeatureRenderer.prepareModel: setupAnim(state) then renderToBuffer.
            net.minecraft.client.model.object.equipment.ElytraModel leftE =
                (net.minecraft.client.model.object.equipment.ElytraModel) leftM;
            net.minecraft.client.model.object.equipment.ElytraModel rightE =
                (net.minecraft.client.model.object.equipment.ElytraModel) rightM;
            shared.setupAnim(adult);
            leftE.setupAnim(adult);
            rightE.setupAnim(adult);
            check(leftE.root().getChild("left_wing").visible && !leftE.root().getChild("right_wing").visible,
                "left-only visibility survives setupAnim");
            check(!rightE.root().getChild("left_wing").visible && rightE.root().getChild("right_wing").visible,
                "right-only visibility survives setupAnim");
            check(leftE.root().getChild("left_wing").y == 3.0f
                    && leftE.root().getChild("left_wing").xRot == 0.4f,
                "left-only wing receives crouching/rotation pose");
            check(rightE.root().getChild("right_wing").yRot == -0.2f
                    && rightE.root().getChild("right_wing").zRot == 0.35f,
                "right-only wing receives mirrored rotation pose");

            com.mojang.blaze3d.vertex.PoseStack ps = new com.mojang.blaze3d.vertex.PoseStack();
            CountingVertexConsumer vcBoth = new CountingVertexConsumer();
            CountingVertexConsumer vcLeft = new CountingVertexConsumer();
            CountingVertexConsumer vcRight = new CountingVertexConsumer();
            shared.renderToBuffer(ps, vcBoth, LightCoordsUtil.FULL_BRIGHT, 0, -1);
            leftE.renderToBuffer(ps, vcLeft, LightCoordsUtil.FULL_BRIGHT, 0, -1);
            rightE.renderToBuffer(ps, vcRight, LightCoordsUtil.FULL_BRIGHT, 0, -1);
            check(vcBoth.vertices == 48, "both wings emit 48 vertices, got " + vcBoth.vertices);
            check(vcLeft.vertices == 24, "left wing emits 24 vertices, got " + vcLeft.vertices);
            check(vcRight.vertices == 24, "right wing emits 24 vertices, got " + vcRight.vertices);

            // Baby state uses BABY_TRANSFORMER (0.5x scale) and separate cache entries.
            net.minecraft.client.renderer.entity.state.HumanoidRenderState baby =
                new net.minecraft.client.renderer.entity.state.HumanoidRenderState();
            baby.isBaby = true;
            net.minecraft.client.model.object.equipment.ElytraModel babyLeft =
                (net.minecraft.client.model.object.equipment.ElytraModel)
                    Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.WINGS, shared, baby, fLeft);
            net.minecraft.client.model.object.equipment.ElytraModel babyRight =
                (net.minecraft.client.model.object.equipment.ElytraModel)
                    Mc264ArmorLayers.selectLayerModel(EquipmentClientInfo.LayerType.WINGS, shared, baby, fRight);
            check(babyLeft != leftE && babyRight != rightE, "baby models distinct from adult");
            net.minecraft.client.model.geom.ModelPart refBaby =
                net.minecraft.client.model.object.equipment.ElytraModel.createLayer()
                    .apply(net.minecraft.client.model.object.equipment.ElytraModel.BABY_TRANSFORMER)
                    .bakeRoot();
            check(babyLeft.root().getInitialPose().equals(refBaby.getInitialPose())
                    && babyLeft.root().getChild("left_wing").getInitialPose()
                        .equals(refBaby.getChild("left_wing").getInitialPose()),
                "baby left_wing matches ELYTRA_BABY initial pose");
            check(Math.abs(babyLeft.root().xScale - 0.5f) < 1e-4f
                    || Math.abs(babyLeft.root().getChild("left_wing").xScale - 0.5f) < 1e-4f,
                "baby model scaled by 0.5x (root=" + babyLeft.root().xScale
                    + ", wing=" + babyLeft.root().getChild("left_wing").xScale + ")");
            check(babyLeft.root().getChild("left_wing").visible && !babyLeft.root().getChild("right_wing").visible,
                "baby left-only visibility");
            check(!babyRight.root().getChild("left_wing").visible && babyRight.root().getChild("right_wing").visible,
                "baby right-only visibility");
            check(Mc264ArmorLayers.singleWingModelCacheCountForTest() == 4, "all 4 wing models cached");

            Mc264ArmorLayers.onModelsReloaded();
            check(Mc264ArmorLayers.singleWingModelCacheCountForTest() == 0, "wing cache cleared on reload");
        }
    }

    private static void testCtmMasksAnd47Bijection() {
        Set<Integer> canonSet = new HashSet<>();
        Set<Integer> idxSet = new HashSet<>();
        for (int raw = 0; raw < 256; raw++) {
            int c = LayeredModelCodec.canonicalizeCtmMask(CtmMode.FULL, raw);
            int idx = LayeredModelCodec.full47Index(raw);
            check(idx >= 0 && idx < 47, "valid full47 index for raw=" + raw + " canon=" + c + " got " + idx);
            check(LayeredModelCodec.full47Mask(idx) == c, "roundtrip full47 mask for " + c);
            canonSet.add(c);
            idxSet.add(idx);
        }
        check(canonSet.size() == 47 && idxSet.size() == 47, "exact 47 canonical FULL masks");
        check(LayeredModelCodec.full47Index(0) == 0, "isolated is 0");
        check(LayeredModelCodec.full47Index(0xFF) == 26, "all-8 connected is 26");
        check(LayeredModelCodec.full47Index(0x0F) == 46, "4-way cross is 46");

        // Diagonal stripped without both adjacent cardinals.
        check(LayeredModelCodec.canonicalizeCtmMask(CtmMode.FULL, LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_UL) == LayeredModelCodec.CTM_U, "strip UL without L");
        check("".equals(LayeredModelCodec.ctmSuffix(CtmMode.CORNERLESS_FULL, CtmNaming.UDLR, 0)), "mask 0 empty udlr");
        check("udlr".equals(LayeredModelCodec.ctmSuffix(CtmMode.CORNERLESS_FULL, CtmNaming.UDLR, 0xFF)), "udlr");
        check("dlr".equals(LayeredModelCodec.ctmSuffix(CtmMode.CORNERLESS_FULL, CtmNaming.UDLR, LayeredModelCodec.CTM_D | LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_R)), "dlr");
        check("lr".equals(LayeredModelCodec.ctmSuffix(CtmMode.HORIZONTAL, CtmNaming.UDLR, 0xFF)), "horiz lr");
        check("ud".equals(LayeredModelCodec.ctmSuffix(CtmMode.VERTICAL, CtmNaming.UDLR, 0xFF)), "vert ud");
        check("ul_ul".equals(LayeredModelCodec.ctmSuffix(CtmMode.FULL, CtmNaming.UDLR, LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_UL)), "full udlr corner");
        check("26".equals(LayeredModelCodec.ctmSuffix(CtmMode.FULL, CtmNaming.INDEX, 0xFF)), "full index 26");
        check("3".equals(LayeredModelCodec.ctmSuffix(CtmMode.HORIZONTAL, CtmNaming.INDEX, 0xFF)), "horiz index 3");
        check("15".equals(LayeredModelCodec.ctmSuffix(CtmMode.CORNERLESS_FULL, CtmNaming.MASK, 0xFF)), "mask 15");

        // Mirror U swaps L<->R and UL<->UR, DL<->DR.
        int m = LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_UL;
        int mirrored = LayeredModelCodec.remapCtmMaskForUvAxes(m, 1, 2);
        check(mirrored == (LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_R | LayeredModelCodec.CTM_UR), "mirror U swaps L/R");
        // 90-deg rotation: +U = +D (2), +V = -R (1) -> old D becomes R, old L becomes D, old U becomes L, old R becomes U.
        int rot = LayeredModelCodec.remapCtmMaskForUvAxes(LayeredModelCodec.CTM_D | LayeredModelCodec.CTM_R, 2, 1);
        check(rot == (LayeredModelCodec.CTM_R | LayeredModelCodec.CTM_U), "rotate 90");
    }

    private static void testCtmQuartersPure() {
        check(CtmMode.parse("quarters") == CtmMode.QUARTERS, "parse quarters");
        check(CtmMode.parse("  QUARTERS ") == CtmMode.QUARTERS, "parse QUARTERS trimmed");

        // Sheet frame size validation (square, >= 4, divisible by 4).
        check(LayeredModelCodec.isValidQuarterSheetSize(4, 4), "4x4 valid");
        check(LayeredModelCodec.isValidQuarterSheetSize(16, 16), "16x16 valid");
        check(LayeredModelCodec.isValidQuarterSheetSize(24, 24), "24x24 valid");
        check(LayeredModelCodec.isValidQuarterSheetSize(32, 32), "32x32 valid");
        check(LayeredModelCodec.isValidQuarterSheetSize(64, 64), "64x64 valid");
        check(!LayeredModelCodec.isValidQuarterSheetSize(0, 0), "0x0 invalid");
        check(!LayeredModelCodec.isValidQuarterSheetSize(-32, -32), "negative invalid");
        check(!LayeredModelCodec.isValidQuarterSheetSize(2, 2), "2x2 invalid");
        check(!LayeredModelCodec.isValidQuarterSheetSize(30, 30), "30x30 invalid");
        check(!LayeredModelCodec.isValidQuarterSheetSize(32, 256), "32x256 missing mcmeta invalid");
        check(!LayeredModelCodec.isValidQuarterSheetSize(32, 16), "non-square invalid");

        // Exact 5-row truth table for (vert, horiz, diag).
        check(LayeredModelCodec.ctmQuarterTile(false, false, false) == LayeredModelCodec.QUARTER_TILE_BASE, "000 -> base");
        check(LayeredModelCodec.ctmQuarterTile(false, false, true) == LayeredModelCodec.QUARTER_TILE_BASE, "001 -> base");
        check(LayeredModelCodec.ctmQuarterTile(true, false, false) == LayeredModelCodec.QUARTER_TILE_VERTICAL, "100 -> vert");
        check(LayeredModelCodec.ctmQuarterTile(true, false, true) == LayeredModelCodec.QUARTER_TILE_VERTICAL, "101 -> vert");
        check(LayeredModelCodec.ctmQuarterTile(false, true, false) == LayeredModelCodec.QUARTER_TILE_HORIZONTAL, "010 -> horiz");
        check(LayeredModelCodec.ctmQuarterTile(false, true, true) == LayeredModelCodec.QUARTER_TILE_HORIZONTAL, "011 -> horiz");
        check(LayeredModelCodec.ctmQuarterTile(true, true, false) == LayeredModelCodec.QUARTER_TILE_INNER_CORNER, "110 -> inner");
        check(LayeredModelCodec.ctmQuarterTile(true, true, true) == LayeredModelCodec.QUARTER_TILE_EMPTY, "111 -> empty");

        // 2x2 sheet (col, row) positions.
        check(LayeredModelCodec.ctmQuarterSheetCol(LayeredModelCodec.QUARTER_TILE_EMPTY) == 0
            && LayeredModelCodec.ctmQuarterSheetRow(LayeredModelCodec.QUARTER_TILE_EMPTY) == 0, "empty = top-left");
        check(LayeredModelCodec.ctmQuarterSheetCol(LayeredModelCodec.QUARTER_TILE_VERTICAL) == 1
            && LayeredModelCodec.ctmQuarterSheetRow(LayeredModelCodec.QUARTER_TILE_VERTICAL) == 0, "vert = top-right");
        check(LayeredModelCodec.ctmQuarterSheetCol(LayeredModelCodec.QUARTER_TILE_HORIZONTAL) == 0
            && LayeredModelCodec.ctmQuarterSheetRow(LayeredModelCodec.QUARTER_TILE_HORIZONTAL) == 1, "horiz = bottom-left");
        check(LayeredModelCodec.ctmQuarterSheetCol(LayeredModelCodec.QUARTER_TILE_INNER_CORNER) == 1
            && LayeredModelCodec.ctmQuarterSheetRow(LayeredModelCodec.QUARTER_TILE_INNER_CORNER) == 1, "inner = bottom-right");

        // All 256 raw masks: QUARTERS canonicalizes identically to FULL, and packed 4-tuples form
        // an exact bijection with the 47 canonical states (with exactly 5 uniform single-quad states).
        Set<Integer> distinctPacked = new HashSet<>();
        Set<Integer> uniformMasks = new HashSet<>();
        for (int raw = 0; raw < 256; raw++) {
            int cf = LayeredModelCodec.canonicalizeCtmMask(CtmMode.FULL, raw);
            int cq = LayeredModelCodec.canonicalizeCtmMask(CtmMode.QUARTERS, raw);
            check(cf == cq, "canon matches FULL for raw " + raw);
            int pr = LayeredModelCodec.ctmQuarterTilesPacked(raw);
            int pc = LayeredModelCodec.ctmQuarterTilesPacked(cq);
            check(pr == pc, "packed ignores stray diagonals for raw " + raw);
            for (int c = 0; c < 4; c++) {
                check(((pc >>> (c * 3)) & 7) == LayeredModelCodec.ctmQuarterTileForCorner(cq, c),
                    "corner " + c + " matches packed for " + raw);
            }
            distinctPacked.add(pc);
            if (LayeredModelCodec.ctmUniformQuarterTile(pc) >= 0) {
                uniformMasks.add(cq);
            }
        }
        check(distinctPacked.size() == 47, "47 distinct quarter 4-tuples (got " + distinctPacked.size() + ")");
        check(uniformMasks.size() == 5, "5 uniform single-quad masks (got " + uniformMasks.size() + ")");
        check(LayeredModelCodec.ctmUniformQuarterTile(LayeredModelCodec.ctmQuarterTilesPacked(0))
            == LayeredModelCodec.QUARTER_TILE_BASE, "mask 0 uniform base");
        check(LayeredModelCodec.ctmUniformQuarterTile(LayeredModelCodec.ctmQuarterTilesPacked(0xFF))
            == LayeredModelCodec.QUARTER_TILE_EMPTY, "mask 255 uniform empty");
        check(LayeredModelCodec.ctmUniformQuarterTile(LayeredModelCodec.ctmQuarterTilesPacked(
            LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_D))
            == LayeredModelCodec.QUARTER_TILE_VERTICAL, "UD uniform vertical");
        check(LayeredModelCodec.ctmUniformQuarterTile(LayeredModelCodec.ctmQuarterTilesPacked(
            LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_R))
            == LayeredModelCodec.QUARTER_TILE_HORIZONTAL, "LR uniform horizontal");
        check(LayeredModelCodec.ctmUniformQuarterTile(LayeredModelCodec.ctmQuarterTilesPacked(
            LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_D | LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_R))
            == LayeredModelCodec.QUARTER_TILE_INNER_CORNER, "UDLR uniform inner corner");
        check("26".equals(LayeredModelCodec.ctmSuffix(CtmMode.QUARTERS, CtmNaming.INDEX, 0xFF)), "quarters suffix index");
        boolean threw = false;
        try {
            LayeredModelCodec.ctmQuarterTileForCorner(0, 4);
        } catch (IllegalArgumentException expected) {
            threw = true;
        }
        check(threw, "corner 4 throws");
    }
    private static void testCtmJsonAndUvAxes() {
        JsonObject single = JsonParser.parseString("""
            {
              "type": "marrow:connected",
              "mode": "cornerless_full",
              "sprite": "tconstruct:block/clear_glass",
              "connect": ["self", "#c:glass_blocks"]
            }
            """).getAsJsonObject();
        var p1 = Mc264ConnectedModels.parseJson(Identifier.fromNamespaceAndPath("tconstruct", "clear_glass"), single);
        check(p1 != null && p1.targetBlocks().size() == 1 && p1.rules().size() == 1, "single rule parsed");
        var r1 = p1.rules().get(0);
        check(r1.checkOcclusion && r1.connect.matchSelf() && r1.connect.tags().size() == 1, "connect + occlusion");
        check(Identifier.fromNamespaceAndPath("tconstruct", "block/clear_glass/udlr")
            .equals(r1.targetSpriteId(Identifier.fromNamespaceAndPath("tconstruct", "block/clear_glass"), 15)), "target udlr sprite");
        check(r1.targetSpriteId(Identifier.fromNamespaceAndPath("tconstruct", "block/clear_glass"), 0) == null, "mask 0 keeps base");

        JsonObject pane = JsonParser.parseString("""
            {
              "type": "marrow:connected",
              "predicate": "pane",
              "blocks": ["tconstruct:clear_glass_pane", "tconstruct:soul_glass_pane"],
              "textures": {
                "tconstruct:block/clear_glass": "cornerless_full"
              }
            }
            """).getAsJsonObject();
        var p2 = Mc264ConnectedModels.parseJson(Identifier.fromNamespaceAndPath("tconstruct", "ignored"), pane);
        check(p2.targetBlocks().size() == 2 && !p2.rules().get(0).checkOcclusion, "pane disables occlusion by default");
        check(p2.rules().get(0).predicate == Mc264ConnectedModels.PredicateKind.PANE, "pane predicate");

        // Canonical SOUTH face: p0=(0,1,1) uv=(0,0), p1=(0,0,1) uv=(0,1), p3=(1,1,1) uv=(1,0).
        int southAxes = Mc264ConnectedModels.detectUvAxes(
            new Vector3f(0, 1, 1), new Vector3f(0, 0, 1), new Vector3f(1, 1, 1),
            0f, 0f, 0f, 1f, 1f, 0f, Direction.SOUTH);
        check(southAxes == (0 | (2 << 2)), "SOUTH canonical UV axes");

        // Mirrored SOUTH face (u goes 1 -> 0 left to right).
        int southMir = Mc264ConnectedModels.detectUvAxes(
            new Vector3f(0, 1, 1), new Vector3f(0, 0, 1), new Vector3f(1, 1, 1),
            1f, 0f, 1f, 1f, 0f, 0f, Direction.SOUTH);
        check(southMir == (1 | (2 << 2)), "SOUTH mirrored UV axes");

        // Canonical NORTH face: p0=(1,1,0) uv=(0,0), p1=(1,0,0) uv=(0,1), p3=(0,1,0) uv=(1,0).
        int northAxes = Mc264ConnectedModels.detectUvAxes(
            new Vector3f(1, 1, 0), new Vector3f(1, 0, 0), new Vector3f(0, 1, 0),
            0f, 0f, 0f, 1f, 1f, 0f, Direction.NORTH);
        check(northAxes == (0 | (2 << 2)), "NORTH canonical UV axes");

        // Canonical DOWN face: p0=(0,0,1) uv=(0,0), p1=(0,0,0) uv=(0,1), p3=(1,0,1) uv=(1,0).
        int downAxes = Mc264ConnectedModels.detectUvAxes(
            new Vector3f(0, 0, 1), new Vector3f(0, 0, 0), new Vector3f(1, 0, 1),
            0f, 0f, 0f, 1f, 1f, 0f, Direction.DOWN);
        check(downAxes == (0 | (2 << 2)), "DOWN canonical UV axes");

        // Issue #4092: quarters mode JSON parsing, default/explicit sheet, invalid sheet, and quad splitting.
        JsonObject qExplicit = JsonParser.parseString("""
            {
              "blocks": ["mymod:copper_coil"],
              "textures": {
                "mymod:block/copper_coil": { "mode": "quarters", "sheet": "mymod:block/custom_ctm" },
                "mymod:block/iron_coil": "quarters"
              }
            }
            """).getAsJsonObject();
        var pq = Mc264ConnectedModels.parseJson(Identifier.fromNamespaceAndPath("mymod", "copper_coil"), qExplicit);
        check(pq != null && pq.rules().size() == 2, "quarters rules parsed");
        var rq0 = pq.rules().get(0);
        var rq1 = pq.rules().get(1);
        check(rq0.mode == CtmMode.QUARTERS && rq1.mode == CtmMode.QUARTERS, "quarters mode set");
        check(Identifier.fromNamespaceAndPath("mymod", "block/custom_ctm")
            .equals(rq0.sheetSpriteId(Identifier.fromNamespaceAndPath("mymod", "block/copper_coil"))), "explicit sheet");
        check(Identifier.fromNamespaceAndPath("mymod", "block/iron_coil_ctm")
            .equals(rq1.sheetSpriteId(Identifier.fromNamespaceAndPath("mymod", "block/iron_coil"))), "default _ctm sheet");

        for (String badSheet : new String[] { "\"\"", "\"BAD:UPPER\"", "123", "[]" }) {
            JsonObject bad = JsonParser.parseString("{\"mode\":\"quarters\",\"sheet\":" + badSheet + "}").getAsJsonObject();
            boolean rejected = false;
            try {
                Mc264ConnectedModels.parseJson(Identifier.fromNamespaceAndPath("mymod", "x"), bad);
            } catch (IllegalArgumentException expected) {
                rejected = true;
            }
            check(rejected, "invalid sheet rejected: " + badSheet);
        }

        // Split a canonical SOUTH full-face quad with mask = U | L | UL:
        //   UL -> EMPTY (sheet col 0, row 0), UR -> VERTICAL (col 1, row 0),
        //   DL -> HORIZONTAL (col 0, row 1), DR -> BASE.
        // Base sprite atlas [0, 1] x [0, 1]; sheet sprite atlas [0, 2] x [0, 2] (each tile is 1x1, each quarter 0.5x0.5).
        var baseMi = new net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo(
            null, net.minecraft.client.renderer.chunk.ChunkSectionLayer.SOLID, null, null, null, 0, null, 0);
        var sheetMi = new net.minecraft.client.resources.model.geometry.BakedQuad.MaterialInfo(
            null, net.minecraft.client.renderer.chunk.ChunkSectionLayer.CUTOUT, null, null, null, 0, null, 0);
        var southQuad = new net.minecraft.client.resources.model.geometry.BakedQuad(
            new Vector3f(0, 1, 1), new Vector3f(0, 0, 1), new Vector3f(1, 0, 1), new Vector3f(1, 1, 1),
            net.minecraft.client.model.geom.builders.UVPair.pack(0f, 0f),
            net.minecraft.client.model.geom.builders.UVPair.pack(0f, 1f),
            net.minecraft.client.model.geom.builders.UVPair.pack(1f, 1f),
            net.minecraft.client.model.geom.builders.UVPair.pack(1f, 0f),
            Direction.SOUTH, baseMi);
        int maskUl = LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_L | LayeredModelCodec.CTM_UL;
        var split = Mc264ConnectedModels.buildQuarterSplit(
            southQuad, 0f, 1f, 0f, 1f, 0f, 2f, 0f, 2f, sheetMi, LayeredModelCodec.ctmQuarterTilesPacked(maskUl));
        check(split != null && split.quads.length == 4, "full face splits into 4");
        // Order: (s=0,t=0)=UL, (s=0,t=1)=DL, (s=1,t=0)=UR, (s=1,t=1)=DR.
        check(split.quads[0].materialInfo() == sheetMi
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(split.quads[0].packedUV0()), 0.0f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(split.quads[0].packedUV0()), 0.0f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(split.quads[0].packedUV2()), 0.5f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(split.quads[0].packedUV2()), 0.5f),
            "UL uses top-left quarter of EMPTY tile (0,0)");
        check(split.quads[1].materialInfo() == sheetMi
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(split.quads[1].packedUV0()), 0.0f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(split.quads[1].packedUV0()), 1.5f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(split.quads[1].packedUV2()), 0.5f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(split.quads[1].packedUV2()), 2.0f),
            "DL uses bottom-left quarter of HORIZONTAL tile (0,1)");
        check(split.quads[2].materialInfo() == sheetMi
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(split.quads[2].packedUV0()), 1.5f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(split.quads[2].packedUV0()), 0.0f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(split.quads[2].packedUV2()), 2.0f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(split.quads[2].packedUV2()), 0.5f),
            "UR uses top-right quarter of VERTICAL tile (1,0)");
        check(split.quads[3].materialInfo() == baseMi
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(split.quads[3].packedUV0()), 0.5f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(split.quads[3].packedUV0()), 0.5f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(split.quads[3].packedUV2()), 1.0f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(split.quads[3].packedUV2()), 1.0f),
            "DR uses bottom-right quarter of BASE sprite");
        // Verify outward +Z winding preserved on all 4 sub-quads.
        for (int i = 0; i < 4; i++) {
            var q = split.quads[i];
            Vector3f e1 = new Vector3f(q.position1()).sub(q.position0());
            Vector3f e2 = new Vector3f(q.position3()).sub(q.position0());
            check(e1.cross(e2).z() > 0.0f, "sub-quad " + i + " preserves +Z winding");
        }

        // Inner corner (U | L without UL): UL picks bottom-right tile (1,1) -> [1.0, 1.5] x [1.0, 1.5].
        var splitInner = Mc264ConnectedModels.buildQuarterSplit(
            southQuad, 0f, 1f, 0f, 1f, 0f, 2f, 0f, 2f, sheetMi,
            LayeredModelCodec.ctmQuarterTilesPacked(LayeredModelCodec.CTM_U | LayeredModelCodec.CTM_L));
        check(splitInner != null
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(splitInner.quads[0].packedUV0()), 1.0f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(splitInner.quads[0].packedUV0()), 1.0f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackU(splitInner.quads[0].packedUV2()), 1.5f)
            && near(net.minecraft.client.model.geom.builders.UVPair.unpackV(splitInner.quads[0].packedUV2()), 1.5f),
            "UL inner corner uses top-left quarter of INNER_CORNER tile (1,1)");

        // 90-degree rotated UV quad still splits into 4 and preserves winding.
        var rotQuad = new net.minecraft.client.resources.model.geometry.BakedQuad(
            new Vector3f(0, 1, 1), new Vector3f(0, 0, 1), new Vector3f(1, 0, 1), new Vector3f(1, 1, 1),
            net.minecraft.client.model.geom.builders.UVPair.pack(0f, 1f),
            net.minecraft.client.model.geom.builders.UVPair.pack(1f, 1f),
            net.minecraft.client.model.geom.builders.UVPair.pack(1f, 0f),
            net.minecraft.client.model.geom.builders.UVPair.pack(0f, 0f),
            Direction.SOUTH, baseMi);
        var splitRot = Mc264ConnectedModels.buildQuarterSplit(
            rotQuad, 0f, 1f, 0f, 1f, 0f, 2f, 0f, 2f, sheetMi, LayeredModelCodec.ctmQuarterTilesPacked(maskUl));
        check(splitRot != null && splitRot.quads.length == 4, "rotated UV splits into 4");
        // (s=0,t=0) has nu in [0,0.5], nv in [0.5,1] -> DL (HORIZONTAL tile, sheetMi).
        // (s=0,t=1) has nu in [0.5,1], nv in [0.5,1] -> DR (BASE, baseMi).
        check(splitRot.quads[0].materialInfo() == sheetMi && splitRot.quads[1].materialInfo() == baseMi,
            "rotated UV selects corner from normalized UV midpoint");

        // Partial quad (bottom slab: v in [0.5, 1.0]) emits only 2 sub-quads (no degenerate slices).
        var slabQuad = new net.minecraft.client.resources.model.geometry.BakedQuad(
            new Vector3f(0, 0.5f, 1), new Vector3f(0, 0, 1), new Vector3f(1, 0, 1), new Vector3f(1, 0.5f, 1),
            net.minecraft.client.model.geom.builders.UVPair.pack(0f, 0.5f),
            net.minecraft.client.model.geom.builders.UVPair.pack(0f, 1f),
            net.minecraft.client.model.geom.builders.UVPair.pack(1f, 1f),
            net.minecraft.client.model.geom.builders.UVPair.pack(1f, 0.5f),
            Direction.SOUTH, baseMi);
        var splitSlab = Mc264ConnectedModels.buildQuarterSplit(
            slabQuad, 0f, 1f, 0f, 1f, 0f, 2f, 0f, 2f, sheetMi, LayeredModelCodec.ctmQuarterTilesPacked(maskUl));
        check(splitSlab != null && splitSlab.quads.length == 2
            && splitSlab.quads[0].materialInfo() == sheetMi && splitSlab.quads[1].materialInfo() == baseMi,
            "bottom slab emits 2 sub-quads (DL sheet, DR base)");

        // Degenerate zero-span source UV returns null cleanly.
        check(Mc264ConnectedModels.buildQuarterSplit(
            southQuad, 0.5f, 0.5f, 0f, 1f, 0f, 2f, 0f, 2f, sheetMi, 1) == null, "zero-span UV returns null");

        // emitSplitQuads interpolates AO brightness/light and resets color even if downstream mutates qi.
        var qi = new com.mojang.blaze3d.vertex.QuadInstance();
        qi.setColor(0xFF808080);
        qi.setBrightness(0, (short) 100);
        qi.setBrightness(1, (short) 200);
        qi.setBrightness(2, (short) 200);
        qi.setBrightness(3, (short) 100);
        qi.setLightCoords(0, LightCoordsUtil.pack(0, 0));
        qi.setLightCoords(1, LightCoordsUtil.pack(12, 12));
        qi.setLightCoords(2, LightCoordsUtil.pack(12, 12));
        qi.setLightCoords(3, LightCoordsUtil.pack(0, 0));
        int[] seen = new int[1];
        int[] seenColors = new int[4];
        int[] ulBright = new int[4];
        int[] ulLight = new int[4];
        Mc264ConnectedModels.emitSplitQuads((qx, qy, qz, q, sqi) -> {
            int k = seen[0]++;
            seenColors[k] = sqi.getColor();
            if (k == 0) {
                for (int v = 0; v < 4; v++) {
                    ulBright[v] = sqi.getBrightness(v);
                    ulLight[v] = sqi.getLightCoords(v);
                }
            }
            sqi.setColor(0xFF010101); // simulate mutating tint wrapper
        }, 0f, 0f, 0f, split, qi);
        check(seen[0] == 4, "emitted 4 sub-quads");
        for (int k = 0; k < 4; k++) {
            check(seenColors[k] == 0xFF808080, "color reset before sub-quad " + k);
        }
        check(qi.getColor() == 0xFF808080, "caller QuadInstance not mutated");
        check(ulBright[0] == 100 && ulBright[1] == 150 && ulBright[2] == 150 && ulBright[3] == 100,
            "UL AO brightness bilinearly interpolated");
        check(LightCoordsUtil.block(ulLight[0]) == 0 && LightCoordsUtil.block(ulLight[1]) == 6
            && LightCoordsUtil.sky(ulLight[2]) == 6 && LightCoordsUtil.sky(ulLight[3]) == 0,
            "UL lightCoords bilinearly interpolated");    }

    private static void testHookRegistration() {
        check(!Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EQUIPMENT_LAYER_RENDERER, true), "server skips EquipmentLayerRenderer");
        check(Mc264Hooks.isTargetClass(Mc264Hooks.CLS_EQUIPMENT_LAYER_RENDERER, false, false, false), "base client targets EquipmentLayerRenderer");
    }
}
