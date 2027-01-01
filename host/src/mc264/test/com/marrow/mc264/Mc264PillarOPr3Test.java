package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HostDiagRing;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.McntExtDir;
import com.marrow.hostcore.RecipeBookCodec;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/**
 * Unit tests for Pillar O PR 3 (MIT2 v2 + fishing rod/shears bases, BLK_CROP / BLK_EXPLOSION_IMMUNE,
 * EV_FLAG_ITEM_BROKEN, HostCallCodec 145..150, and ClientVfxCodec 422 world_entity_draw).
 */
public final class Mc264PillarOPr3Test {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) throw new AssertionError("FAIL: " + msg);
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected " + expected + ", got " + actual + ")");
    }

    public static void main(String[] args) {
        // 1. Constants & flag masks.
        checkEq(145, HostCallCodec.HC_ITEM_FUEL_INFO, "HC_ITEM_FUEL_INFO");
        checkEq(146, HostCallCodec.HC_ENCHANTMENT_CHECK, "HC_ENCHANTMENT_CHECK");
        checkEq(147, HostCallCodec.HC_ITEM_CRAFT_PROPS, "HC_ITEM_CRAFT_PROPS");
        checkEq(148, HostCallCodec.HC_MATCH_STONECUTTING, "HC_MATCH_STONECUTTING");
        checkEq(149, HostCallCodec.HC_RANDOM_TICK_BLOCK, "HC_RANDOM_TICK_BLOCK");
        checkEq(150, HostCallCodec.HC_APPLY_BONEMEAL_EX, "HC_APPLY_BONEMEAL_EX");
        for (int op = 145; op <= 150; op++) {
            check(HostCallCodec.isHostCallOp(op), "isHostCallOp " + op);
        }
        checkEq(7, HostCallCodec.BONEMEAL_FLAGS_MASK, "BONEMEAL_FLAGS_MASK");
        checkEq(32_768, RecipeBookCodec.MAX_RECIPES, "RecipeBookCodec.MAX_RECIPES");
        checkEq(RecipeBookCodec.MAX_RECIPES, HostCallCodec.MATCH_CRAFTING_MAX_CUSTOM_RECIPES,
            "MATCH_CRAFTING_MAX_CUSTOM_RECIPES");
        checkEq(HostCallCodec.MATCH_CRAFTING_MAX_CUSTOM_RECIPES, Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES,
            "MAX_CUSTOM_RECIPE_HASHES");
        check(Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES <= 0xFFFF, "MAX_CUSTOM_RECIPE_HASHES fits u16");
        check(HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES
                + Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES * 8 <= 1024 * 1024,
            "max unmatched HC_MATCH_CRAFTING reply fits 1 MiB FFM sync cap");
        checkEq(16, HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES, "MATCH_CRAFTING_UNMATCHED_HDR_BYTES");
        checkEq(15, HostCallCodec.MATCH_CRAFTING_REQ_FLAGS_MASK, "MATCH_CRAFTING_REQ_FLAGS_MASK");
        checkEq(7, HostCallCodec.MATCH_CRAFTING_RESP_FLAGS_MASK, "MATCH_CRAFTING_RESP_FLAGS_MASK");

        checkEq(422, ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW, "SYNC_OP_WORLD_ENTITY_DRAW");
        check(ClientVfxCodec.isClientSyncOp(422), "isClientSyncOp 422");
        check(!ClientVfxCodec.isClientSyncOp(460), "!isClientSyncOp 460");
        checkEq(48, ClientVfxCodec.WORLD_ENTITY_INSTANCE_BYTES, "WORLD_ENTITY_INSTANCE_BYTES");
        checkEq(256, ClientVfxCodec.WORLD_ENTITY_MAX_PER_FRAME, "WORLD_ENTITY_MAX_PER_FRAME");

        checkEq(1 << 21, McntDefs.BLK_CROP, "BLK_CROP");
        checkEq(1 << 22, McntDefs.BLK_EXPLOSION_IMMUNE, "BLK_EXPLOSION_IMMUNE");
        checkEq(1 << 23, McntDefs.BLK_AXIS_FROM_LOOK, "BLK_AXIS_FROM_LOOK");
        checkEq(1 << 24, McntDefs.BLK_DROPS_SELF, "BLK_DROPS_SELF");
        checkEq(1 << 25, McntDefs.BLK_CONSUME_USE_CLIENT, "BLK_CONSUME_USE_CLIENT");
        checkEq(0xFFFF_FFFF, McntDefs.MBLX_FLAGS_MASK, "MBLX_FLAGS_MASK");

        checkEq(1 << 14, HostCoreRuntime.EV_FLAG_ITEM_BROKEN, "EV_FLAG_ITEM_BROKEN");
        check((HostCoreRuntime.EV_FLAG_ITEM_BROKEN & HostCoreRuntime.EV_FLAG_ITEM_CRAFTED) == 0,
            "EV_FLAG_ITEM_BROKEN disjoint");

        checkEq(5, McntExtDir.ITEM_BASE_FISHING_ROD, "ITEM_BASE_FISHING_ROD");
        checkEq(6, McntExtDir.ITEM_BASE_SHEARS, "ITEM_BASE_SHEARS");
        checkEq(6, McntExtDir.ITEM_BASE_MAX, "ITEM_BASE_MAX");
        checkEq(2, McntExtDir.MIT2_VERSION_V2, "MIT2_VERSION_V2");
        checkEq(72, McntExtDir.STRIDE_ITEM_EXT2_V2, "STRIDE_ITEM_EXT2_V2");

        // 2. Pure bow/crossbow scaling helpers.
        checkEq(25, MarrowRangedItems.scaleCrossbowChargeDuration(25, 25, 1.0f), "xbow default");
        checkEq(13, MarrowRangedItems.scaleCrossbowChargeDuration(25, 25, 2.0f), "xbow 2x speed");
        checkEq(12, MarrowRangedItems.scaleCrossbowChargeDuration(25, 25, 2.1f), "xbow 2.1x speed");
        checkEq(1, MarrowRangedItems.scaleCrossbowChargeDuration(5, 25, 16.0f), "xbow clamp >= 1");
        checkEq(71990, MarrowRangedItems.scaleBowTimeLeft(72000, 71990, 20, 1.0f), "bow default");
        checkEq(71980, MarrowRangedItems.scaleBowTimeLeft(72000, 71990, 20, 2.0f), "bow 2x speed");
        checkEq(71980, MarrowRangedItems.scaleBowTimeLeft(72000, 71990, 10, 1.0f), "bow drawTicks=10");

        // 3. HostCallCodec 143..148 bad-arg / too-small / null-adapter fail-closed checks.
        byte[] out = new byte[64];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_FUEL_INFO, new byte[8], 8, out, 64),
            "fuel bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_FUEL_INFO, new byte[16], 16, out, 23),
            "fuel too small");
        checkEq(24,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_FUEL_INFO, new byte[16], 16, out, 64),
            "fuel null adapter");
        checkEq(0, out[0], "fuel null adapter absent");

        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_CHECK, new byte[16], 16, out, 64),
            "ench bad len");
        checkEq(4,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ENCHANTMENT_CHECK, new byte[20], 20, out, 64),
            "ench null adapter");
        checkEq(0, out[0], "ench null adapter absent");

        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_CRAFT_PROPS, new byte[12], 12, out, 64),
            "props bad len");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_CRAFT_PROPS, new byte[16], 16, out, 47),
            "props too small");
        byte[] negMax = new byte[16];
        HostCallCodec.putLe32(negMax, 12, -1);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_ITEM_CRAFT_PROPS, negMax, 16, out, 64),
            "props negative max_repair");

        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_MATCH_STONECUTTING, new byte[20], 20, out, 64),
            "stone bad len");
        checkEq(8,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_MATCH_STONECUTTING, new byte[24], 24, out, 64),
            "stone null adapter");
        checkEq(0, HostCallCodec.getLe32(out, 0), "stone null total");

        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_RANDOM_TICK_BLOCK, new byte[16], 16, out, 64),
            "rtick bad len");
        checkEq(1,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_RANDOM_TICK_BLOCK, new byte[20], 20, out, 64),
            "rtick null adapter");
        checkEq(0, out[0], "rtick null false");

        byte[] bmBad = new byte[20];
        HostCallCodec.putLe32(bmBad, 16, 1 << 3);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_APPLY_BONEMEAL_EX, bmBad, 20, out, 64),
            "bonemeal_ex unknown flag");
        checkEq(1,
            Mc264CropQueryOps.handleHostCall(null, HostCallCodec.HC_APPLY_BONEMEAL_EX, new byte[20], 20, out, 64),
            "bonemeal_ex null adapter");
        checkEq(0, out[0], "bonemeal_ex null false");
        checkEq(HostCallCodec.HC_ERR_UNKNOWN_OP,
            Mc264CropQueryOps.handleHostCall(null, 199, new byte[0], 0, out, 64),
            "unknown op 199");

        // 4. Null-safe hook fast paths.
        check(Mc264ItemProps.filterCraftingRemainder(null, null) == null, "filterCraftingRemainder null");
        check(Mc264ItemProps.filterDefaultCraftingRemainder(null, null) == null, "filterDefaultCraftingRemainder null");
        check(!Mc264ItemProps.keepsCraftRemainderComponents(null), "keepsCraftRemainderComponents null");
        check(Mc264CollisionPolicy.filterShouldBlockExplode(true, null), "filterShouldBlockExplode null");
        check(!Mc264CollisionPolicy.filterShouldBlockExplode(false, null), "filterShouldBlockExplode false");
        check(!Mc264CraftBlockOps.isMarrowCrop(null), "isMarrowCrop null");
        check(!Mc264CraftBlockOps.isExplosionImmune(null), "isExplosionImmune null");

        // 5. SYNC_OP_WORLD_ENTITY_DRAW validation, per-slot clear, and 256/frame cap.
        Mc264WorldItemText.clearPendingWorldEntities();
        try {
            ByteBuffer bb = ByteBuffer.allocate(8 + 3 * 48).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(7).putInt(3);
            // valid #1
            bb.putLong(0x1111L).putDouble(1.0).putDouble(64.0).putDouble(2.0)
                .putFloat(45.0f).putFloat(0.0f).putFloat(1.0f)
                .putInt(ClientVfxCodec.WORLD_ENTITY_FLAG_SPAWNER_FIT);
            // invalid #2 (NaN scale)
            bb.putLong(0x2222L).putDouble(1.0).putDouble(64.0).putDouble(2.0)
                .putFloat(0.0f).putFloat(0.0f).putFloat(Float.NaN).putInt(0);
            // invalid #3 (unknown flag)
            bb.putLong(0x3333L).putDouble(1.0).putDouble(64.0).putDouble(2.0)
                .putFloat(0.0f).putFloat(0.0f).putFloat(1.0f).putInt(1 << 4);
            byte[] r = new byte[4];
            checkEq(4, Mc264WorldItemText.syncWorldEntityDrawUncheckedThread(bb.array(), bb.capacity(), r, 4), "wed rc");
            checkEq(1, HostCallCodec.getLe32(r, 0), "wed accepted 1/3");
            checkEq(1, Mc264WorldItemText.pendingWorldEntityCount(), "wed pending 1");

            // Second slot
            ByteBuffer bb2 = ByteBuffer.allocate(8 + 48).order(ByteOrder.LITTLE_ENDIAN);
            bb2.putInt(9).putInt(1);
            bb2.putLong(0x4444L).putDouble(0.0).putDouble(65.0).putDouble(0.0)
                .putFloat(90.0f).putFloat(10.0f).putFloat(0.5f)
                .putInt(ClientVfxCodec.WORLD_ENTITY_FLAG_FULLBRIGHT);
            checkEq(4, Mc264WorldItemText.syncWorldEntityDrawUncheckedThread(bb2.array(), bb2.capacity(), r, 4), "wed2 rc");
            checkEq(2, Mc264WorldItemText.pendingWorldEntityCount(), "wed pending 2");
            Mc264WorldItemText.clearWorldEntitiesBySlot(7);
            checkEq(1, Mc264WorldItemText.pendingWorldEntityCount(), "wed after clear slot 7");

            // Bad length rejected
            checkEq(-1, Mc264WorldItemText.syncWorldEntityDrawUncheckedThread(bb2.array(), 12, r, 4), "wed bad len");
        } finally {
            Mc264WorldItemText.clearPendingWorldEntities();
        }

        // 6. Issue #936: HC_MATCH_CRAFTING custom recipe hash cap (> 255), validation, and overflow diagnostics.
        testMatchCraftingCustomRecipeCap();

        // 7. Issue #1878: SYNC_OP_ENTITY_PREVIEW_INTERN (458) & SYNC_OP_WORLD_ENTITY_DRAW_EX (459).
        boolean rt = testIssue1878EntityPreviewAndDrawEx();

        // 8. Issue #2279: WORLD_ENTITY_FLAG_TINT (6-bit RGBA in bits 8..31) & translucent RenderType upgrade.
        testIssue2279WorldEntityTint(rt);

        System.out.println("[Mc264PillarOPr3Test] PASS (" + checks + " checks, runtimeCp=" + rt + ")");
    }

    private static void testIssue2279WorldEntityTint(boolean runtimeCp) {
        checkEq(1 << 2, ClientVfxCodec.WORLD_ENTITY_FLAG_TINT, "i2279: flag bit 2");
        checkEq(8, ClientVfxCodec.WORLD_ENTITY_TINT_SHIFT, "i2279: tint shift 8");
        checkEq(0xFFFF_FF00, ClientVfxCodec.WORLD_ENTITY_TINT_MASK, "i2279: tint mask");
        checkEq(0xFFFF_FF07, ClientVfxCodec.WORLD_ENTITY_FLAGS_MASK, "i2279: flags mask");

        // Validation: tint bits without WORLD_ENTITY_FLAG_TINT and reserved bits 3..7 rejected.
        check(ClientVfxCodec.isValidWorldEntityFlags(0), "i2279: 0 valid");
        check(ClientVfxCodec.isValidWorldEntityFlags(ClientVfxCodec.WORLD_ENTITY_FLAG_TINT), "i2279: alpha=0 tint valid");
        check(!ClientVfxCodec.isValidWorldEntityFlags(1 << 8), "i2279: bit 8 without flag rejected");
        check(!ClientVfxCodec.isValidWorldEntityFlags(1 << 31), "i2279: bit 31 without flag rejected");
        check(!ClientVfxCodec.isValidWorldEntityFlags(0xFFFF_FF00), "i2279: all tint bits without flag rejected");
        for (int b = 3; b <= 7; b++) {
            check(!ClientVfxCodec.isValidWorldEntityFlags(1 << b), "i2279: reserved bit " + b + " rejected");
            check(!ClientVfxCodec.isValidWorldEntityFlags(ClientVfxCodec.WORLD_ENTITY_FLAG_TINT | (1 << b)),
                "i2279: tint + reserved bit " + b + " rejected");
        }

        // Pack/unpack 0xRRGGBBAA -> 6-bit R/G/B/A -> 0xAARRGGBB.
        checkEq(0xFFFF_FFFF, ClientVfxCodec.unpackWorldEntityTintArgb(0), "i2279: unset -> opaque white");
        checkEq(0xFFFF_FFFF, ClientVfxCodec.unpackWorldEntityTintArgb(ClientVfxCodec.packWorldEntityTint(0xFFFF_FFFF)),
            "i2279: white -> 0xFFFFFFFF");
        checkEq(0x0000_0000, ClientVfxCodec.unpackWorldEntityTintArgb(ClientVfxCodec.packWorldEntityTint(0x0000_0000)),
            "i2279: zero -> 0x00000000");
        int redHalf = ClientVfxCodec.packWorldEntityTint(0xFF00_0080);
        checkEq(ClientVfxCodec.WORLD_ENTITY_FLAG_TINT | (63 << 8) | (32 << 26), redHalf, "i2279: redHalf packed");
        checkEq(0x82FF_0000, ClientVfxCodec.unpackWorldEntityTintArgb(redHalf), "i2279: redHalf unpacked ARGB");
        int gba = ClientVfxCodec.packWorldEntityTint(0x00FF_40FF);
        checkEq(0xFF00_FF41, ClientVfxCodec.unpackWorldEntityTintArgb(gba), "i2279: green/blue/opaque unpacked ARGB");
        // Every 6-bit alpha < 63 unpacks strictly below 255, and 1..62 strictly above 0.
        for (int a6 = 0; a6 < 64; a6++) {
            int a8 = ClientVfxCodec.unpackWorldEntityTintArgb(ClientVfxCodec.WORLD_ENTITY_FLAG_TINT | (a6 << 26)) >>> 24;
            if (a6 == 0) checkEq(0, a8, "i2279: a6=0 -> 0");
            else if (a6 == 63) checkEq(255, a8, "i2279: a6=63 -> 255");
            else check(a8 > 0 && a8 < 255, "i2279: a6=" + a6 + " -> " + a8);
        }

        // Enqueue validation for both world_entity_draw (48 B) and world_entity_draw_ex (52 B).
        Mc264WorldItemText.clearPendingWorldEntities();
        try {
            byte[] out = new byte[4];
            ByteBuffer bb = ByteBuffer.allocate(8 + 3 * 48).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(5).putInt(3);
            bb.putLong(0x1111L).putDouble(0).putDouble(64).putDouble(0).putFloat(0).putFloat(0).putFloat(1)
                .putInt(ClientVfxCodec.WORLD_ENTITY_FLAG_FULLBRIGHT | redHalf);
            bb.putLong(0x2222L).putDouble(0).putDouble(64).putDouble(0).putFloat(0).putFloat(0).putFloat(1)
                .putInt(redHalf & ~ClientVfxCodec.WORLD_ENTITY_FLAG_TINT);
            bb.putLong(0x3333L).putDouble(0).putDouble(64).putDouble(0).putFloat(0).putFloat(0).putFloat(1)
                .putInt(ClientVfxCodec.WORLD_ENTITY_FLAG_TINT);
            checkEq(4, Mc264WorldItemText.syncWorldEntityDrawUncheckedThread(bb.array(), bb.capacity(), out, 4), "i2279: wed rc");
            checkEq(2, HostCallCodec.getLe32(out, 0), "i2279: wed accepted 2/3 (rejected tint without flag)");

            ByteBuffer bbx = ByteBuffer.allocate(8 + 2 * 52).order(ByteOrder.LITTLE_ENDIAN);
            bbx.putInt(5).putInt(2);
            bbx.putLong(0x4444L).putDouble(0).putDouble(64).putDouble(0).putFloat(0).putFloat(0).putFloat(1)
                .putInt(redHalf).putInt(12);
            bbx.putLong(0x5555L).putDouble(0).putDouble(64).putDouble(0).putFloat(0).putFloat(0).putFloat(1)
                .putInt(1 << 20).putInt(13);
            checkEq(4, Mc264WorldItemText.syncWorldEntityDrawExUncheckedThread(bbx.array(), bbx.capacity(), out, 4), "i2279: wedx rc");
            checkEq(1, HostCallCodec.getLe32(out, 0), "i2279: wedx accepted 1/2");
        } finally {
            Mc264WorldItemText.clearPendingWorldEntities();
        }

        if (!runtimeCp) return;
        // Real 26.4.1 RenderTypes: opaque/cutout entity & armor render types upgrade to translucent with same texture.
        var tex = net.minecraft.resources.Identifier.withDefaultNamespace("textures/entity/zombie/zombie.png");
        var transCull = net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucentCull(tex);
        var trans = net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(tex, true);
        var transNoOut = net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(tex, false);
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.entitySolid(tex)) == transCull,
            "i2279: entitySolid -> entityTranslucentCull");
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.entitySolidGlint(tex)) == transCull,
            "i2279: entitySolidGlint -> entityTranslucentCull");
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.entityCutoutCull(tex)) == transCull,
            "i2279: entityCutoutCull -> entityTranslucentCull");
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.entityCutout(tex, true)) == trans,
            "i2279: entityCutout(true) -> entityTranslucent(true)");
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.entityCutout(tex, false)) == transNoOut,
            "i2279: entityCutout(false) -> entityTranslucent(false)");
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.entityCutoutZOffset(tex, true)) == trans,
            "i2279: entityCutoutZOffset -> entityTranslucent");
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.armorCutoutNoCull(tex)) == trans,
            "i2279: armorCutoutNoCull -> entityTranslucent");
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.armorCutoutNoCullGlint(tex)) == trans,
            "i2279: armorCutoutNoCullGlint -> entityTranslucent");
        check(Mc264HeldItemTint.toTranslucentModelRenderType(
            net.minecraft.client.renderer.rendertype.RenderTypes.itemCutout(tex))
            == net.minecraft.client.renderer.rendertype.RenderTypes.itemTranslucent(tex),
            "i2279: itemCutout -> itemTranslucent");
        // Already translucent, outline, and eyes stay unchanged.
        check(Mc264HeldItemTint.toTranslucentModelRenderType(trans) == trans, "i2279: translucent unchanged");
        var outline = net.minecraft.client.renderer.rendertype.RenderTypes.outline(tex);
        check(Mc264HeldItemTint.toTranslucentModelRenderType(outline) == outline, "i2279: outline unchanged");
        var eyes = net.minecraft.client.renderer.rendertype.RenderTypes.eyes(tex);
        check(Mc264HeldItemTint.toTranslucentModelRenderType(eyes) == eyes, "i2279: eyes unchanged");
        // wrapCollector leaves 0xFFFFFFFF unwrapped.
        var storage = new net.minecraft.client.renderer.SubmitNodeStorage();
        check(Mc264HeldItemTint.wrapCollector(storage, 0xFFFF_FFFF) == storage, "i2279: opaque white unwrapped");
        check(Mc264HeldItemTint.wrapCollector(storage, 0xFFFF_0000) != storage, "i2279: opaque red wrapped");
        check(Mc264HeldItemTint.wrapCollector(storage, 0x82FF_0000) != storage, "i2279: translucent red wrapped");
    }

    private static boolean hasRuntimeCp() {
        try {
            Class.forName("io.netty.handler.codec.DecoderException", false, Mc264PillarOPr3Test.class.getClassLoader());
            Class.forName("com.mojang.util.UndashedUuid", false, Mc264PillarOPr3Test.class.getClassLoader());
            Class.forName("org.apache.commons.lang3.StringEscapeUtils", false, Mc264PillarOPr3Test.class.getClassLoader());
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static byte[] buildInternReq(int slot, long typeHash, byte[] snbt) {
        ByteBuffer bb = ByteBuffer.allocate(ClientVfxCodec.ENTITY_PREVIEW_INTERN_HDR_BYTES + snbt.length)
            .order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(slot).putLong(typeHash).putInt(snbt.length).put(snbt);
        return bb.array();
    }

    private static int internHelper(net.minecraft.world.level.Level lvl, int slot, long typeHash, String snbt) {
        byte[] req = buildInternReq(slot, typeHash, snbt.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        byte[] out = new byte[4];
        int rc = Mc264WorldItemText.syncEntityPreviewInternForLevel(lvl, req, req.length, out, 4);
        checkEq(4, rc, "i1878: intern rc for " + snbt);
        return HostCallCodec.getLe32(out, 0);
    }

    private static final class StubClientLevel extends net.minecraft.client.multiplayer.ClientLevel {
        private StubClientLevel() { super(null, null, null, null, 0, 0, null, 0); }
        @Override public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
            return net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS;
        }
        @Override public net.minecraft.world.Difficulty getDifficulty() {
            return net.minecraft.world.Difficulty.NORMAL;
        }
        @Override public long getGameTime() {
            return 0L;
        }
        @Override public net.minecraft.world.attribute.EnvironmentAttributeSystem environmentAttributes() {
            return net.minecraft.world.attribute.EnvironmentAttributeSystem.builder().build();
        }
    }

    private static net.minecraft.client.multiplayer.ClientLevel makeStubClientLevel(
        net.minecraft.core.RegistryAccess regs
    ) throws Exception {
        Class<?> uc = Class.forName("sun.misc.Unsafe");
        java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
        uf.setAccessible(true);
        Object unsafe = uf.get(null);
        net.minecraft.client.multiplayer.ClientLevel lvl =
            (net.minecraft.client.multiplayer.ClientLevel) uc.getMethod("allocateInstance", Class.class)
                .invoke(unsafe, StubClientLevel.class);
        setLevelField(lvl, "isClientSide", Boolean.TRUE);
        setLevelField(lvl, "random", net.minecraft.util.RandomSource.create(1L));
        setLevelField(lvl, "dimension", net.minecraft.world.level.Level.OVERWORLD);
        setLevelField(lvl, "registryAccess", regs);
        return lvl;
    }

    private static void setLevelField(Object o, String name, Object val) throws Exception {
        java.lang.reflect.Field f = net.minecraft.world.level.Level.class.getDeclaredField(name);
        f.setAccessible(true);
        f.set(o, val);
    }

    private static boolean testIssue1878EntityPreviewAndDrawEx() {
        checkEq(458, ClientVfxCodec.SYNC_OP_ENTITY_PREVIEW_INTERN, "i1878: op 458");
        checkEq(459, ClientVfxCodec.SYNC_OP_WORLD_ENTITY_DRAW_EX, "i1878: op 459");
        checkEq(52, ClientVfxCodec.WORLD_ENTITY_EX_INSTANCE_BYTES, "i1878: ex stride 52");
        checkEq(16, ClientVfxCodec.ENTITY_PREVIEW_INTERN_HDR_BYTES, "i1878: intern hdr 16");
        checkEq(16_384, ClientVfxCodec.ENTITY_PREVIEW_SNBT_MAX_BYTES, "i1878: max snbt 16384");
        checkEq(256, ClientVfxCodec.ENTITY_PREVIEW_MAX_PER_SLOT, "i1878: max per slot 256");
        checkEq(1_024, ClientVfxCodec.ENTITY_PREVIEW_MAX_GLOBAL, "i1878: max global 1024");
        check(ClientVfxCodec.isClientSyncOp(458) && !ClientVfxCodec.isCommonSyncOp(458), "i1878: 458 client-only");
        check(ClientVfxCodec.isClientSyncOp(459) && !ClientVfxCodec.isCommonSyncOp(459), "i1878: 459 client-only");

        // Framing & null-mc/null-level guards.
        byte[] out = new byte[4];
        byte[] req = buildInternReq(1, 0x1234L, "{Color:14b}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        checkEq(4, Mc264WorldItemText.syncEntityPreviewIntern(null, req, req.length, out, 4), "i1878: null mc rc");
        checkEq(0, HostCallCodec.getLe32(out, 0), "i1878: null mc -> 0");
        checkEq(-1, Mc264WorldItemText.syncEntityPreviewInternForLevel(null, req, 15, out, 4), "i1878: short hdr");
        checkEq(-1, Mc264WorldItemText.syncEntityPreviewInternForLevel(null, req, req.length - 1, out, 4), "i1878: len mismatch");
        byte[] over = buildInternReq(1, 0x1234L, new byte[ClientVfxCodec.ENTITY_PREVIEW_SNBT_MAX_BYTES + 1]);
        checkEq(-1, Mc264WorldItemText.syncEntityPreviewInternForLevel(null, over, over.length, out, 4), "i1878: oversized");
        checkEq(0, internHelper(null, 1, 0x1234L, "{Color:14b}"), "i1878: null level -> 0");
        checkEq(0, internHelper(null, 1, 0L, "{Color:14b}"), "i1878: zero type -> 0");
        checkEq(0, internHelper(null, 1, 0x1234L, ""), "i1878: empty snbt -> 0");

        // SYNC_OP_WORLD_ENTITY_DRAW_EX framing, preview handle retention, and per-slot clear.
        Mc264WorldItemText.clearPendingWorldEntities();
        try {
            ByteBuffer bb = ByteBuffer.allocate(8 + 2 * 52).order(ByteOrder.LITTLE_ENDIAN);
            bb.putInt(3).putInt(2);
            bb.putLong(0x1111L).putDouble(1.0).putDouble(64.0).putDouble(2.0)
                .putFloat(15.0f).putFloat(0.0f).putFloat(1.0f).putInt(0).putInt(55);
            bb.putLong(0x2222L).putDouble(1.0).putDouble(64.0).putDouble(2.0)
                .putFloat(0.0f).putFloat(0.0f).putFloat(Float.NaN).putInt(0).putInt(66);
            checkEq(4, Mc264WorldItemText.syncWorldEntityDrawEx(null, bb.array(), bb.capacity(), out, 4), "i1878: ex null mc");
            checkEq(0, HostCallCodec.getLe32(out, 0), "i1878: ex null mc -> 0");
            checkEq(-1, Mc264WorldItemText.syncWorldEntityDrawExUncheckedThread(bb.array(), 8 + 2 * 48, out, 4), "i1878: ex rejects 48B stride");
            checkEq(4, Mc264WorldItemText.syncWorldEntityDrawExUncheckedThread(bb.array(), bb.capacity(), out, 4), "i1878: ex rc");
            checkEq(1, HostCallCodec.getLe32(out, 0), "i1878: ex accepted 1/2");
            checkEq(55, Mc264WorldItemText.pendingWorldEntityPreviewHandle(0), "i1878: ex handle preserved");
            Mc264WorldItemText.clearWorldEntitiesBySlot(3);
            checkEq(0, Mc264WorldItemText.pendingWorldEntityCount(), "i1878: ex cleared by slot");
        } finally {
            Mc264WorldItemText.clearPendingWorldEntities();
        }

        if (!hasRuntimeCp()) return false;
        // Tag stripping keeps visual tags and removes identity/transform/AI/inventory/command tags.
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        String[] stripped = {
            "id", "UUID", "Pos", "Motion", "Rotation", "Passengers", "PortalCooldown", "fall_distance",
            "Brain", "ActiveEffects", "active_effects", "Offers", "Inventory", "Items",
            "Command", "command_storage"
        };
        String[] kept = {
            "equipment", "HandItems", "ArmorItems", "carriedBlockState", "VillagerData", "variant",
            "MainGene", "HiddenGene", "Color", "Size", "Sleeping", "Sitting", "CollarColor"
        };
        for (String k : stripped) tag.putInt(k, 1);
        for (String k : kept) tag.putInt(k, 2);
        Mc264WorldItemText.stripPreviewEntityTag(tag);
        for (String k : stripped) check(!tag.contains(k), "i1878: stripped " + k);
        for (String k : kept) check(tag.contains(k), "i1878: kept " + k);
        // #2281: marrow:aggressive is read and stripped before loading vanilla NBT.
        check(!Mc264WorldItemText.consumePreviewAggressive(null), "i2281: null tag -> false");
        check(!Mc264WorldItemText.consumePreviewAggressive(tag), "i2281: absent -> false");
        tag.putBoolean(Mc264WorldItemText.PREVIEW_TAG_AGGRESSIVE, true);
        check(Mc264WorldItemText.consumePreviewAggressive(tag), "i2281: 1b -> true");
        check(!tag.contains(Mc264WorldItemText.PREVIEW_TAG_AGGRESSIVE), "i2281: stripped after 1b");
        tag.putBoolean(Mc264WorldItemText.PREVIEW_TAG_AGGRESSIVE, false);
        check(!Mc264WorldItemText.consumePreviewAggressive(tag), "i2281: 0b -> false");
        check(!tag.contains(Mc264WorldItemText.PREVIEW_TAG_AGGRESSIVE), "i2281: stripped after 0b");
        net.minecraft.SharedConstants.tryDetectVersion();
        net.minecraft.server.Bootstrap.bootStrap();
        Mc264WorldItemText.clearEntityPreviews();
        try {
            net.minecraft.core.RegistryAccess regs =
                net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
            net.minecraft.client.multiplayer.ClientLevel lvl1 = makeStubClientLevel(regs);
            net.minecraft.client.multiplayer.ClientLevel lvl2 = makeStubClientLevel(regs);
            long sheepH = com.marrow.hostcore.Xxh64.hash("minecraft:sheep");
            long slimeH = com.marrow.hostcore.Xxh64.hash("minecraft:slime");
            long foxH = com.marrow.hostcore.Xxh64.hash("minecraft:fox");
            long villagerH = com.marrow.hostcore.Xxh64.hash("minecraft:villager");
            long playerH = com.marrow.hostcore.Xxh64.hash("minecraft:player");

            // Rejections: player, NUL, invalid UTF-8, bad SNBT, depth > 32.
            checkEq(0, internHelper(lvl1, 1, playerH, "{}"), "i1878: player rejected");
            checkEq(0, internHelper(lvl1, 1, sheepH, "{Color:14b\0}"), "i1878: NUL rejected");
            byte[] badUtf8 = buildInternReq(1, sheepH, new byte[] { '{', (byte) 0xFF, '}' });
            checkEq(4, Mc264WorldItemText.syncEntityPreviewInternForLevel(lvl1, badUtf8, badUtf8.length, out, 4), "i1878: bad utf8 rc");
            checkEq(0, HostCallCodec.getLe32(out, 0), "i1878: bad utf8 -> 0");
            checkEq(0, internHelper(lvl1, 1, sheepH, "{not valid snbt"), "i1878: malformed snbt -> 0");
            String deep = "{a:".repeat(33) + "1" + "}".repeat(33);
            checkEq(0, internHelper(lvl1, 1, sheepH, deep), "i1878: depth > 32 rejected");

            // Real 26.4.1 Sheep Color, Slime Size, Fox Sleeping, Villager VillagerData + Pos stripped/reset.
            int hSheep = internHelper(lvl1, 1, sheepH, "{Color:14b,Pos:[99.0d,88.0d,77.0d]}");
            int hSheepDup = internHelper(lvl1, 1, sheepH, "{Color:14b,Pos:[99.0d,88.0d,77.0d]}");
            check(hSheep != 0 && hSheep == hSheepDup, "i1878: sheep interned & deduped");
            var sheep = (net.minecraft.world.entity.animal.sheep.Sheep)
                Mc264WorldItemText.resolveInternedPreview(lvl1, 1, sheepH, hSheep);
            check(sheep != null && sheep.getColor() == net.minecraft.world.item.DyeColor.RED, "i1878: sheep Color=RED");
            check(sheep.getX() == 0.0d && sheep.getY() == 0.0d && sheep.getZ() == 0.0d, "i1878: sheep pos reset to origin");

            // Slot isolation & type mismatch.
            check(Mc264WorldItemText.resolveInternedPreview(lvl1, 2, sheepH, hSheep) == null, "i1878: wrong slot blocked");
            check(Mc264WorldItemText.resolveInternedPreview(lvl1, 1, foxH, hSheep) == null, "i1878: wrong type blocked");
            int hSheepSlot2 = internHelper(lvl1, 2, sheepH, "{Color:14b,Pos:[99.0d,88.0d,77.0d]}");
            check(hSheepSlot2 != 0 && hSheepSlot2 != hSheep, "i1878: distinct handle per slot");

            int hSlime = internHelper(lvl1, 1, slimeH, "{Size:3}");
            var slime = (net.minecraft.world.entity.monster.cubemob.Slime)
                Mc264WorldItemText.resolveInternedPreview(lvl1, 1, slimeH, hSlime);
            check(slime != null && slime.getSize() == 4, "i1878: slime Size:3 -> getSize()==4");

            int hFox = internHelper(lvl1, 1, foxH, "{Sleeping:1b}");
            var fox = (net.minecraft.world.entity.animal.fox.Fox)
                Mc264WorldItemText.resolveInternedPreview(lvl1, 1, foxH, hFox);
            check(fox != null && fox.isSleeping(), "i1878: fox Sleeping=true");

            int hVill = internHelper(lvl1, 1, villagerH,
                "{VillagerData:{profession:\"minecraft:weaponsmith\",type:\"minecraft:plains\",level:2}}");
            var vill = (net.minecraft.world.entity.npc.villager.Villager)
                Mc264WorldItemText.resolveInternedPreview(lvl1, 1, villagerH, hVill);
            check(vill != null && vill.getVillagerData().profession().is(
                net.minecraft.world.entity.npc.villager.VillagerProfession.WEAPONSMITH),
                "i1878: villager profession=weaponsmith");

            // Slot clear removes only slot 1; slot 2 stays.
            Mc264WorldItemText.clearWorldEntitiesBySlot(1);
            check(Mc264WorldItemText.resolveInternedPreview(lvl1, 1, sheepH, hSheep) == null, "i1878: slot 1 cleared");
            check(Mc264WorldItemText.resolveInternedPreview(lvl1, 2, sheepH, hSheepSlot2) != null, "i1878: slot 2 intact");

            // Level change clears all handles.
            check(Mc264WorldItemText.resolveInternedPreview(lvl2, 2, sheepH, hSheepSlot2) == null, "i1878: level change invalidates");
            checkEq(0, Mc264WorldItemText.internedPreviewCount(), "i1878: cache empty after level change");
        } catch (Exception ex) {
            throw new RuntimeException("i1878 runtimeCp check failed", ex);
        } finally {
            Mc264WorldItemText.clearEntityPreviews();
        }
        return true;
    }

    private static void testMatchCraftingCustomRecipeCap() {
        int hdr = HostCallCodec.MATCH_CRAFTING_UNMATCHED_HDR_BYTES;
        int maxCap = Mc264CraftBlockOps.MAX_CUSTOM_RECIPE_HASHES;

        // Buffer-capacity math (16 B header + 8 B per hash, clamped to 32_768).
        checkEq(0, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(0), "maxH 0");
        checkEq(0, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(15), "maxH 15");
        checkEq(0, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(16), "maxH 16");
        checkEq(0, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(23), "maxH 23");
        checkEq(1, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(24), "maxH 24");
        checkEq(19, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(168), "maxH 168");
        checkEq(254, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(2048), "maxH 2048");
        checkEq(510, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(4096), "maxH 4096");
        checkEq(maxCap, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(hdr + maxCap * 8), "maxH exact cap");
        checkEq(maxCap, Mc264CraftBlockOps.maxCustomRecipeHashesForBuffer(1024 * 1024), "maxH clamped at 1 MiB");

        // Request validation & stale-scratch zeroing on null adapter.
        byte[] req = new byte[152];
        req[4] = 3;
        req[5] = 3;
        byte[] resp = new byte[256];
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, null, 152, resp, 168),
            "match_crafting null in");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 151, resp, 168),
            "match_crafting short inLen");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, new byte[100], 152, resp, 168),
            "match_crafting short in array");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, null, 168),
            "match_crafting null out");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 167),
            "match_crafting outCap < 168");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, new byte[168], 256),
            "match_crafting out.length < outCap");

        req[4] = 0;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting w=0");
        req[4] = 4;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting w=4");
        req[4] = 2;
        req[5] = 0;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting h=0");
        req[5] = 4;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting h=4");
        req[5] = 2;

        req[6] = 1 << 4;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting unknown req flag");
        req[6] = (byte) (HostCallCodec.MATCH_CRAFTING_REQ_VANILLA_ONLY
            | HostCallCodec.MATCH_CRAFTING_REQ_CUSTOM_ONLY);
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting conflicting VANILLA_ONLY|CUSTOM_ONLY");
        req[6] = 0;
        req[7] = 1;
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
            "match_crafting non-zero reserved byte");
        req[7] = 0;

        int[] validFlags = {
            0,
            HostCallCodec.MATCH_CRAFTING_REQ_VANILLA_ONLY,
            HostCallCodec.MATCH_CRAFTING_REQ_CUSTOM_ONLY,
            HostCallCodec.MATCH_CRAFTING_REQ_WILL_GROW,
            HostCallCodec.MATCH_CRAFTING_REQ_DEFAULT_REMAINDERS,
        };
        for (int fl : validFlags) {
            req[6] = (byte) fl;
            Arrays.fill(resp, (byte) 0xAA);
            checkEq(hdr,
                Mc264CraftBlockOps.handleHostCall(null, HostCallCodec.HC_MATCH_CRAFTING, req, 152, resp, 168),
                "match_crafting null adapter flag=" + fl);
            for (int i = 0; i < hdr; i++) {
                checkEq(0, resp[i] & 0xFF, "match_crafting zeroes stale header byte " + i + " flag=" + fl);
            }
        }

        // Empty and null-holder recipe collections (no Bootstrap required).
        HostDiagRing diag = new HostDiagRing(16, 5_000L, () -> 1_000L, () -> 1_000_000L);
        Arrays.fill(resp, (byte) 0x55);
        checkEq(hdr,
            Mc264CraftBlockOps.writeCustomRecipeHashes(List.of(), 1, 2, 1, 1, true, resp, 256, diag),
            "writeCustomRecipeHashes empty");
        checkEq(0, resp[0] & 0xFF, "empty status");
        checkEq(0, resp[1] & 0xFF, "empty flags");
        checkEq(1, resp[2] & 0xFF, "empty left");
        checkEq(2, resp[3] & 0xFF, "empty top");
        checkEq(1, resp[4] & 0xFF, "empty tw");
        checkEq(1, resp[5] & 0xFF, "empty th");
        checkEq(0, HostCallCodec.getLe16(resp, 6), "empty written");
        checkEq(0, HostCallCodec.getLe32(resp, 8), "empty total");
        checkEq(0, HostCallCodec.getLe32(resp, 12), "empty reserved");
        checkEq(hdr,
            Mc264CraftBlockOps.writeCustomRecipeHashes(Collections.singletonList(null), 0, 0, 1, 1, false, resp, 256, diag),
            "writeCustomRecipeHashes null holder");
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.writeCustomRecipeHashes(null, 0, 0, 0, 0, false, resp, 15, diag),
            "writeCustomRecipeHashes outCap < 16");
        check(diag.snapshot().isEmpty(), "no warning on empty custom recipes");

        // Header encoding across u8 boundary (255 -> 256 -> 320 -> 510 -> 511 -> 600 -> 32_768).
        byte[] big = new byte[hdr + maxCap * 8];
        int[] exactCounts = { 0, 255, 256, 320, 510, 511, 600, maxCap };
        for (int cnt : exactCounts) {
            int cap = hdr + cnt * 8;
            Arrays.fill(big, 0, hdr, (byte) 0xCC);
            int writtenBytes = Mc264CraftBlockOps.finishUnmatchedCustomReply(
                big, cap, 1, 0, 2, 3, cnt, cnt, false, diag);
            checkEq(cap, writtenBytes, "finish exact bytes cnt=" + cnt);
            checkEq(0, big[0] & 0xFF, "finish status cnt=" + cnt);
            checkEq(0, big[1] & 0xFF, "finish flags cnt=" + cnt);
            checkEq(1, big[2] & 0xFF, "finish left cnt=" + cnt);
            checkEq(0, big[3] & 0xFF, "finish top cnt=" + cnt);
            checkEq(2, big[4] & 0xFF, "finish tw cnt=" + cnt);
            checkEq(3, big[5] & 0xFF, "finish th cnt=" + cnt);
            checkEq(cnt, HostCallCodec.getLe16(big, 6), "finish u16 written cnt=" + cnt);
            checkEq(cnt, HostCallCodec.getLe32(big, 8), "finish u32 total cnt=" + cnt);
            checkEq(0, HostCallCodec.getLe32(big, 12), "finish reserved cnt=" + cnt);
        }
        check(diag.snapshot().isEmpty(), "no warning when all active recipes fit up to 32_768");

        // Probe with willGrow=true below hard cap: sets TRUNCATED without warning.
        byte[] fast = new byte[4096];
        checkEq(4096,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 1, 2, 2, 510, 600, true, diag),
            "probe 510/600 bytes");
        checkEq(HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED, fast[1] & 0xFF, "probe 510/600 TRUNCATED only");
        checkEq(510, HostCallCodec.getLe16(fast, 6), "probe 510/600 written");
        checkEq(600, HostCallCodec.getLe32(fast, 8), "probe 510/600 total");
        check(diag.snapshot().isEmpty(), "willGrow probe below hard cap does not warn");

        // Non-growing truncation below hard cap: sets TRUNCATED and emits MATCH_CRAFT_CUSTOM_CAP.
        checkEq(2048,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 2048, 0, 0, 1, 1, 254, 320, false, diag),
            "non-grow 254/320 bytes");
        checkEq(HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED, fast[1] & 0xFF, "non-grow 254/320 TRUNCATED");
        List<HostDiagRing.Entry> snap1 = diag.snapshot();
        checkEq(1, snap1.size(), "non-grow truncation records 1 warning");
        check(Mc264CraftBlockOps.DIAG_CUSTOM_RECIPE_CAP.equals(snap1.get(0).code()), "non-grow warn code");
        check(snap1.get(0).message().contains("254 of 320") && snap1.get(0).message().contains("dropping 66"),
            "non-grow warn details: " + snap1.get(0).message());

        // Hard-cap overflow (32_769 and 40_000): warns even when willGrow=true, and probe + retry deduplicate.
        HostDiagRing capDiag = new HostDiagRing(16, 5_000L, () -> 2_000L, () -> 2_000_000L);
        int bothFlags = HostCallCodec.MATCH_CRAFTING_RESP_TRUNCATED | HostCallCodec.MATCH_CRAFTING_RESP_CAP_EXCEEDED;
        checkEq(4096,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 0, 1, 1, 510, maxCap + 1, true, capDiag),
            "overflow probe 510/32769");
        checkEq(bothFlags, fast[1] & 0xFF, "overflow probe flags");
        checkEq(maxCap + 1, HostCallCodec.getLe32(fast, 8), "overflow probe total");
        checkEq(big.length,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(big, big.length, 0, 0, 0, 0, maxCap, maxCap + 1, false, capDiag),
            "overflow retry 32768/32769");
        checkEq(bothFlags, big[1] & 0xFF, "overflow retry flags");
        checkEq(maxCap, HostCallCodec.getLe16(big, 6), "overflow retry written");
        checkEq(maxCap + 1, HostCallCodec.getLe32(big, 8), "overflow retry total");
        List<HostDiagRing.Entry> capSnap = capDiag.snapshot();
        checkEq(1, capSnap.size(), "overflow probe + retry deduplicate to 1 warning");
        check(Mc264CraftBlockOps.DIAG_CUSTOM_RECIPE_CAP.equals(capSnap.get(0).code()), "overflow warn code");
        check(capSnap.get(0).severity() == HostDiagRing.Severity.WARN, "overflow warn severity");
        check(capSnap.get(0).message().contains("32769") && capSnap.get(0).message().contains("dropping 1"),
            "overflow warn message: " + capSnap.get(0).message());
        checkEq(1, capSnap.get(0).suppressed(), "overflow retry deduplicated");

        // Invalid finishUnmatchedCustomReply arguments fail closed.
        checkEq(HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 15, 0, 0, 1, 1, 0, 0, false, capDiag),
            "finish outCap < 16");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 0, 1, 1, 511, 511, false, capDiag),
            "finish written > maxH");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 0, 1, 1, 10, 9, false, capDiag),
            "finish total < written");
        checkEq(HostCallCodec.HC_ERR_BAD_ARG,
            Mc264CraftBlockOps.finishUnmatchedCustomReply(fast, 4096, 0, 0, 1, 1, -1, 0, false, capDiag),
            "finish negative written");
    }
}