package com.marrow.mc264;

import com.marrow.hostcore.WorldRenderCodec;
import com.marrow.hostcore.WorldRenderCodec.PlayerArm;
import com.marrow.hostcore.WorldRenderCodec.UiEntity;
import com.marrow.hostcore.WorldRenderCodec.WorldItem;
import com.marrow.hostcore.WorldRenderCodec.WorldText;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import net.minecraft.client.renderer.entity.state.BoatRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.item.ItemDisplayContext;

/** Unit tests for {@link WorldRenderCodec} and {@link Mc264WorldItemText}. */
public final class Mc264WorldItemTextTest {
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

    private static void putItem(ByteBuffer bb, int o, long hash, int meta, int dctx, int space, int flags) {
        bb.putLong(o, hash);
        bb.putInt(o + 8, meta);
        bb.put(o + 12, (byte) dctx);
        bb.put(o + 13, (byte) space);
        bb.put(o + 14, (byte) 13);
        bb.put(o + 15, (byte) 15);
        bb.putDouble(o + 16, 1.5);
        bb.putDouble(o + 24, 65.25);
        bb.putDouble(o + 32, -3.5);
        bb.putFloat(o + 40, 0f);
        bb.putFloat(o + 44, 0f);
        bb.putFloat(o + 48, 0f);
        bb.putFloat(o + 52, 1f);
        bb.putFloat(o + 56, 0.5f);
        bb.putFloat(o + 60, 0.5f);
        bb.putFloat(o + 64, 0.01f);
        bb.putShort(o + 68, (short) flags);
        bb.putShort(o + 70, (short) 0);
    }

    private static void testCodecsAndCaps() {
        check(WorldRenderCodec.rgbaToArgb(0x11223344) == 0x44112233, "rgbaToArgb");
        check(WorldRenderCodec.rgbaToArgb(0xFF0000FF) == 0xFFFF0000, "rgbaToArgb opaque red");

        ByteBuffer ib = ByteBuffer.allocate(16 + 3 * 72).order(ByteOrder.LITTLE_ENDIAN);
        ib.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_ITEMS);
        ib.putInt(4, 3);
        putItem(ib, 16, 0xAAAAL, 7, 6, WorldRenderCodec.SPACE_WORLD, WorldRenderCodec.ITEM_FLAG_FLAT_LIGHT);
        putItem(ib, 88, 0xBBBBL, 0, 8, WorldRenderCodec.SPACE_FIRST_PERSON_MAIN_HAND, WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT);
        putItem(ib, 160, 0L, 0, 8, WorldRenderCodec.SPACE_WORLD, 0); // invalid hash=0
        ArrayList<WorldItem> w = new ArrayList<>();
        ArrayList<WorldItem> mh = new ArrayList<>();
        ArrayList<WorldItem> oh = new ArrayList<>();
        ArrayList<WorldItem> cam = new ArrayList<>();
        int n = WorldRenderCodec.decodeWorldItems(ib, w, mh, oh, cam);
        check(n == 2 && w.size() == 1 && mh.size() == 1 && oh.isEmpty() && cam.isEmpty(),
            "decodeWorldItems splits spaces and skips invalid");
        check(w.get(0).metaId() == 7 && w.get(0).blockLight() == 13, "world item meta & light");

        // ENTITY_PHASE is known, and refused together with the lighting it cannot have.
        putItem(ib, 160, 0xCCCCL, 0, 8, WorldRenderCodec.SPACE_WORLD,
            WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE | WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT);
        putItem(ib, 16, 0xAAAAL, 7, 6, WorldRenderCodec.SPACE_WORLD,
            WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE | WorldRenderCodec.ITEM_FLAG_FLAT_LIGHT);
        w.clear();
        mh.clear();
        check(WorldRenderCodec.decodeWorldItems(ib, w, mh, oh, cam) == 2 && w.size() == 1 && w.get(0).itemHash() == 0xCCCCL,
            "decodeWorldItems accepts ENTITY_PHASE and skips ENTITY_PHASE | FLAT_LIGHT");

        // #2029: OVERLAY_WHITE (bit 8) and OVERLAY_HURT (bit 9) decode and map to OverlayTexture; bit 10 is rejected.
        check(WorldRenderCodec.ITEM_FLAG_OVERLAY_WHITE == (1 << 8), "i2029: OVERLAY_WHITE == 1<<8");
        check(WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT == (1 << 9), "i2029: OVERLAY_HURT == 1<<9");
        check(WorldRenderCodec.ITEM_FLAG_VALID_MASK == ((1 << 10) - 1), "i2029: VALID_MASK covers bits 0..9");
        ByteBuffer ob = ByteBuffer.allocate(16 + 4 * 72).order(ByteOrder.LITTLE_ENDIAN);
        ob.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_ITEMS);
        ob.putInt(4, 4);
        putItem(ob, 16, 0L, 11, 0, WorldRenderCodec.SPACE_WORLD,
            WorldRenderCodec.ITEM_FLAG_BLOCK_STATE | WorldRenderCodec.ITEM_FLAG_OVERLAY_WHITE);
        putItem(ob, 16 + 72, 0xF002L, 0, 8, WorldRenderCodec.SPACE_WORLD,
            WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT);
        putItem(ob, 16 + 2 * 72, 0xF003L, 0, 8, WorldRenderCodec.SPACE_WORLD,
            WorldRenderCodec.ITEM_FLAG_OVERLAY_WHITE | WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT);
        putItem(ob, 16 + 3 * 72, 0xF004L, 0, 8, WorldRenderCodec.SPACE_WORLD, 1 << 10);
        w.clear(); mh.clear(); oh.clear(); cam.clear();
        check(WorldRenderCodec.decodeWorldItems(ob, w, mh, oh, cam) == 3 && w.size() == 3,
            "i2029: decodeWorldItems accepts white/hurt/both and skips bit 10");
        check((w.get(0).flags() & WorldRenderCodec.ITEM_FLAG_OVERLAY_WHITE) != 0
            && (w.get(1).flags() & WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT) != 0
            && w.get(2).flags() == (WorldRenderCodec.ITEM_FLAG_OVERLAY_WHITE | WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT),
            "i2029: overlay flags preserved");
        check(Mc264WorldItemText.resolveOverlayCoords(0) == net.minecraft.client.renderer.texture.OverlayTexture.NO_OVERLAY,
            "i2029: no overlay flag -> NO_OVERLAY");
        check(Mc264WorldItemText.resolveOverlayCoords(WorldRenderCodec.ITEM_FLAG_OVERLAY_WHITE)
                == net.minecraft.client.renderer.texture.OverlayTexture.pack(
                    net.minecraft.client.renderer.texture.OverlayTexture.u(1.0f), 10),
            "i2029: OVERLAY_WHITE matches TntMinecartRenderer.submitWhiteSolidBlock");
        check(Mc264WorldItemText.resolveOverlayCoords(WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT)
                == net.minecraft.client.renderer.texture.OverlayTexture.pack(
                    net.minecraft.client.renderer.texture.OverlayTexture.u(0.0f),
                    net.minecraft.client.renderer.texture.OverlayTexture.v(true)),
            "i2029: OVERLAY_HURT matches LivingEntityRenderer hurt overlay");
        check(Mc264WorldItemText.resolveOverlayCoords(
                WorldRenderCodec.ITEM_FLAG_OVERLAY_WHITE | WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT)
                == net.minecraft.client.renderer.texture.OverlayTexture.pack(
                    net.minecraft.client.renderer.texture.OverlayTexture.u(1.0f),
                    net.minecraft.client.renderer.texture.OverlayTexture.v(true)),
            "i2029: OVERLAY_WHITE | OVERLAY_HURT sets both u(1.0f) and v(true)");

        // SPACE_CAMERA (3): accepted with FLAT_LIGHT/AUTO_LIGHT/BLOCK_STATE, rejected with ENTITY_PHASE; space=4 rejected.
        check(WorldRenderCodec.SPACE_CAMERA == 3, "SPACE_CAMERA == 3");
        ByteBuffer cb = ByteBuffer.allocate(16 + 5 * 72).order(ByteOrder.LITTLE_ENDIAN);
        cb.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_ITEMS);
        cb.putInt(4, 5);
        putItem(cb, 16, 0xD001L, 0, 4, WorldRenderCodec.SPACE_CAMERA,
            WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT | WorldRenderCodec.ITEM_FLAG_FLAT_LIGHT);
        putItem(cb, 16 + 72, 0L, 19, 0, WorldRenderCodec.SPACE_CAMERA,
            WorldRenderCodec.ITEM_FLAG_BLOCK_STATE | WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT);
        putItem(cb, 16 + 2 * 72, 0xD002L, 0, 4, WorldRenderCodec.SPACE_CAMERA,
            WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE | WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT);
        putItem(cb, 16 + 3 * 72, 0xD003L, 0, 4, 4, 0);
        putItem(cb, 16 + 4 * 72, 0xD004L, 0, 3, WorldRenderCodec.SPACE_FIRST_PERSON_OFF_HAND,
            WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT);
        w.clear(); mh.clear(); oh.clear(); cam.clear();
        check(WorldRenderCodec.decodeWorldItems(cb, w, mh, oh, cam) == 3
                && cam.size() == 2 && oh.size() == 1 && mh.isEmpty() && w.isEmpty(),
            "decodeWorldItems routes SPACE_CAMERA and rejects ENTITY_PHASE / space=4");
        check(cam.get(0).itemHash() == 0xD001L && cam.get(1).metaId() == 19, "camera items preserved");

        // Shared 64-item hand-space cap across MAIN_HAND, OFF_HAND, and CAMERA; WORLD still fits.
        int capN = 70;
        ByteBuffer capBuf = ByteBuffer.allocate(16 + (capN + 1) * 72).order(ByteOrder.LITTLE_ENDIAN);
        capBuf.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_ITEMS);
        capBuf.putInt(4, capN + 1);
        for (int i = 0; i < capN; i++) {
            int sp = i < 20 ? WorldRenderCodec.SPACE_FIRST_PERSON_MAIN_HAND
                : (i < 40 ? WorldRenderCodec.SPACE_FIRST_PERSON_OFF_HAND : WorldRenderCodec.SPACE_CAMERA);
            putItem(capBuf, 16 + i * 72, 0xE000L + i, 0, 4, sp, WorldRenderCodec.ITEM_FLAG_AUTO_LIGHT);
        }
        putItem(capBuf, 16 + capN * 72, 0xF000L, 0, 8, WorldRenderCodec.SPACE_WORLD, 0);
        w.clear(); mh.clear(); oh.clear(); cam.clear();
        check(WorldRenderCodec.decodeWorldItems(capBuf, w, mh, oh, cam) == WorldRenderCodec.MAX_HAND_ITEMS_PER_FRAME + 1
                && mh.size() == 20 && oh.size() == 20 && cam.size() == 24 && w.size() == 1,
            "SPACE_CAMERA shares 64-item hand-space cap without blocking SPACE_WORLD");

        // Reject malformed length.
        ib.putInt(4, 4);
        check(WorldRenderCodec.decodeWorldItems(ib, w, mh, oh, cam) == -1, "reject bad item count framing");

        // #3022: WorldItemBuffer overload matches List<WorldItem> field-for-field, supports
        // non-zero position, big-endian views, hand caps, in-place compaction, and reuse.
        {
            WorldRenderCodec.WorldItemBuffer wb = new WorldRenderCodec.WorldItemBuffer(WorldRenderCodec.MAX_WORLD_ITEMS_PER_FRAME);
            WorldRenderCodec.WorldItemBuffer mhb = new WorldRenderCodec.WorldItemBuffer(WorldRenderCodec.MAX_HAND_ITEMS_PER_FRAME);
            WorldRenderCodec.WorldItemBuffer ohb = new WorldRenderCodec.WorldItemBuffer(WorldRenderCodec.MAX_HAND_ITEMS_PER_FRAME);
            WorldRenderCodec.WorldItemBuffer camb = new WorldRenderCodec.WorldItemBuffer(WorldRenderCodec.MAX_HAND_ITEMS_PER_FRAME);
            check(WorldRenderCodec.decodeWorldItems(ib, wb, mhb, ohb, camb) == -1, "buf rejects bad framing");

            // Parity on capBuf (shared 64-item hand cap + world item).
            check(WorldRenderCodec.decodeWorldItems(capBuf, wb, mhb, ohb, camb) == WorldRenderCodec.MAX_HAND_ITEMS_PER_FRAME + 1,
                "buf capBuf count matches list");
            check(wb.size() == w.size() && mhb.size() == mh.size() && ohb.size() == oh.size() && camb.size() == cam.size(),
                "buf capBuf partition sizes match list");
            for (int i = 0; i < w.size(); i++) check(wb.toRecord(i).equals(w.get(i)), "buf world parity " + i);
            for (int i = 0; i < mh.size(); i++) check(mhb.toRecord(i).equals(mh.get(i)), "buf mainHand parity " + i);
            for (int i = 0; i < oh.size(); i++) check(ohb.toRecord(i).equals(oh.get(i)), "buf offHand parity " + i);
            for (int i = 0; i < cam.size(); i++) check(camb.toRecord(i).equals(cam.get(i)), "buf camera parity " + i);

            // Clear & reuse with a richer direct packet at non-zero position and big-endian wrapper.
            int pLead = 3;
            int nRec = 20; // crosses initial capacity 16
            ByteBuffer mb = ByteBuffer.allocateDirect(pLead + 16 + nRec * 72).order(ByteOrder.LITTLE_ENDIAN);
            mb.putInt(pLead, WorldRenderCodec.MRHI_RES_WORLD_ITEMS);
            mb.putInt(pLead + 4, nRec);
            for (int i = 0; i < nRec; i++) {
                int o = pLead + 16 + i * 72;
                mb.putLong(o, 0x1000L + i);
                mb.putInt(o + 8, i * 3);
                mb.put(o + 12, (byte) (i % (WorldRenderCodec.ITEM_DISPLAY_MAX + 1)));
                mb.put(o + 13, (byte) WorldRenderCodec.SPACE_WORLD);
                mb.put(o + 14, (byte) (i == 0 ? 99 : (i & 15))); // clamped to 15
                mb.put(o + 15, (byte) (15 - (i & 15)));
                mb.putDouble(o + 16, i + 0.25);
                mb.putDouble(o + 24, 64.5 - i);
                mb.putDouble(o + 32, -i * 1.5);
                mb.putFloat(o + 40, 0.1f * i);
                mb.putFloat(o + 44, -0.2f);
                mb.putFloat(o + 48, 0.3f);
                mb.putFloat(o + 52, 1.0f);
                mb.putFloat(o + 56, 0.5f + i * 0.1f);
                mb.putFloat(o + 60, -1.25f);
                mb.putFloat(o + 64, 2.0f);
                int fl = (i % 2 == 0) ? WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE : WorldRenderCodec.ITEM_FLAG_OVERLAY_HURT;
                mb.putShort(o + 68, (short) fl);
            }
            mb.position(pLead);
            ByteBuffer mbBe = mb.duplicate().order(ByteOrder.BIG_ENDIAN);
            w.clear(); mh.clear(); oh.clear(); cam.clear();
            wb.clear(); mhb.clear(); ohb.clear(); camb.clear();
            check(WorldRenderCodec.decodeWorldItems(mb, w, mh, oh, cam) == nRec, "list 20");
            check(WorldRenderCodec.decodeWorldItems(mbBe, wb, mhb, ohb, camb) == nRec, "buf BE 20");
            check(mb.position() == pLead && mbBe.position() == pLead, "positions preserved");
            for (int i = 0; i < nRec; i++) {
                check(wb.toRecord(i).equals(w.get(i)), "buf rich parity " + i);
            }
            check(wb.blockLight(0) == 15, "buf clamps blockLight to 15");

            // In-place compaction matching submitEntityPhaseItems (keep odd indices).
            int kept = 0;
            for (int i = 0; i < wb.size(); i++) {
                if ((wb.flags(i) & WorldRenderCodec.ITEM_FLAG_ENTITY_PHASE) == 0) {
                    wb.copySlot(i, kept++);
                }
            }
            wb.truncate(kept);
            check(wb.size() == 10, "compacted size 10");
            for (int i = 0; i < 10; i++) {
                check(wb.toRecord(i).equals(w.get(i * 2 + 1)), "compacted slot " + i);
            }
            boolean threw = false;
            try { wb.itemHash(10); } catch (IndexOutOfBoundsException expected) { threw = true; }
            check(threw, "truncated slot rejects out-of-bounds read");
        }

        // World text decode + UTF-8 + transparent skip.
        byte[] pool = "12.5K".getBytes(StandardCharsets.UTF_8);
        ByteBuffer tb = ByteBuffer.allocate(16 + 2 * 64 + pool.length).order(ByteOrder.LITTLE_ENDIAN);
        tb.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
        tb.putInt(4, 2);
        tb.putInt(8, pool.length);
        for (int i = 0; i < 2; i++) {
            int o = 16 + i * 64;
            tb.putDouble(o, 0.5); tb.putDouble(o + 8, 65.0); tb.putDouble(o + 16, 4.99);
            tb.putFloat(o + 36, 1.0f);
            tb.putFloat(o + 40, 0.015f);
            tb.putInt(o + 44, i == 0 ? 0xFFFFFFFF : 0xFFFFFF00); // second has alpha 0
            tb.putInt(o + 52, 0);
            tb.putShort(o + 56, (short) pool.length);
            tb.put(o + 58, (byte) 15);
            tb.put(o + 59, (byte) 12);
            tb.putShort(o + 60, (short) (WorldRenderCodec.TEXT_ALIGN_CENTER | WorldRenderCodec.TEXT_FLAG_POLYGON_OFFSET));
        }
        tb.position(16 + 128);
        tb.put(pool);
        tb.position(0);
        ArrayList<WorldText> texts = new ArrayList<>();
        check(WorldRenderCodec.decodeWorldTexts(tb, texts) == 1, "decodeWorldTexts skips alpha=0");
        check("12.5K".equals(texts.get(0).text()), "decoded UTF-8 text");
        check(texts.get(0).argb() == 0xFFFFFFFF, "decoded ARGB");
        check(texts.get(0).outlineArgb() == 0, "legacy world text has outlineArgb=0");

        // #3157: TEXT_FLAG_CAMERA_SPACE (bit 10) routes to cameraOut under the shared cap; bit 11 is rejected.
        check(WorldRenderCodec.TEXT_FLAG_CAMERA_SPACE == (1 << 10), "TEXT_FLAG_CAMERA_SPACE == 1<<10");
        ByteBuffer ctb = ByteBuffer.allocate(16 + 2 * 64 + pool.length).order(ByteOrder.LITTLE_ENDIAN);
        ctb.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
        ctb.putInt(4, 2);
        ctb.putInt(8, pool.length);
        for (int i = 0; i < 2; i++) {
            int o = 16 + i * 64;
            ctb.putDouble(o, 0.1); ctb.putDouble(o + 8, -0.1); ctb.putDouble(o + 16, -0.5);
            ctb.putFloat(o + 36, 1.0f);
            ctb.putFloat(o + 40, 0.005f);
            ctb.putInt(o + 44, 0xFFFFFFFF);
            ctb.putInt(o + 52, 0);
            ctb.putShort(o + 56, (short) pool.length);
            ctb.putShort(o + 60, (short) (i == 0 ? WorldRenderCodec.TEXT_FLAG_CAMERA_SPACE : (1 << 11)));
        }
        ctb.position(16 + 128);
        ctb.put(pool);
        ctb.position(0);
        ArrayList<WorldText> wtWorld = new ArrayList<>();
        ArrayList<WorldText> wtCam = new ArrayList<>();
        check(WorldRenderCodec.decodeWorldTexts(ctb, wtWorld, wtCam) == 1 && wtWorld.isEmpty() && wtCam.size() == 1,
            "decodeWorldTexts routes TEXT_FLAG_CAMERA_SPACE and rejects bit 11");

        // Outlined world text: hdrFlags=TEXT_HDR_FLAG_OUTLINES + trailing count*4 RGBA,
        // including non-zero buffer position, skipped alpha=0 foreground, and alpha=0 outline normalization.
        byte[] opool = "bzz".getBytes(StandardCharsets.UTF_8);
        int oPktLen = 16 + 4 * 64 + opool.length + 4 * 4;
        int lead = 7;
        ByteBuffer otb = ByteBuffer.allocate(lead + oPktLen).order(ByteOrder.LITTLE_ENDIAN);
        otb.putInt(lead, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
        otb.putInt(lead + 4, 4);
        otb.putInt(lead + 8, opool.length);
        otb.putInt(lead + 12, WorldRenderCodec.TEXT_HDR_FLAG_OUTLINES);
        for (int i = 0; i < 4; i++) {
            int o = lead + 16 + i * 64;
            otb.putDouble(o, 1.0); otb.putDouble(o + 8, 66.0); otb.putDouble(o + 16, 2.0);
            otb.putFloat(o + 36, 1.0f);
            otb.putFloat(o + 40, 0.02f);
            otb.putInt(o + 44, i == 1 ? 0xFFFFFF00 : 0xFFE066FF); // cmd 1 skipped (alpha=0)
            otb.putInt(o + 52, 0);
            otb.putShort(o + 56, (short) opool.length);
            otb.put(o + 58, (byte) 15);
            otb.put(o + 59, (byte) 15);
            otb.putShort(o + 60, (short) (WorldRenderCodec.TEXT_ALIGN_CENTER | WorldRenderCodec.TEXT_FLAG_BILLBOARD));
        }
        int opoolOff = lead + 16 + 4 * 64;
        otb.position(opoolOff);
        otb.put(opool);
        int oOutOff = opoolOff + opool.length;
        otb.putInt(oOutOff, 0xF0EBCCFF);      // cmd 0 -> 0xFFF0EBCC (vanilla black glow-sign cream)
        otb.putInt(oOutOff + 4, 0xFF0000FF);  // cmd 1 (skipped fg, must not shift cmd 2)
        otb.putInt(oOutOff + 8, 0x11223380);  // cmd 2 -> 0x80112233
        otb.putInt(oOutOff + 12, 0x11223300); // cmd 3 -> alpha 0 normalized to 0
        otb.position(lead);
        otb.limit(lead + oPktLen);
        ArrayList<WorldText> otexts = new ArrayList<>();
        check(WorldRenderCodec.decodeWorldTexts(otb, otexts) == 3, "decodeWorldTexts outlined count");
        check(otexts.get(0).outlineArgb() == 0xFFF0EBCC, "outline 0 RGBA->ARGB");
        check(otexts.get(1).outlineArgb() == 0x80112233, "outline 2 aligned after skipped cmd");
        check(otexts.get(2).outlineArgb() == 0, "outline 3 alpha=0 normalized to 0");

        // Malformed outline framing and unknown header flags fail closed.
        otb.putInt(lead + 12, 0);
        check(WorldRenderCodec.decodeWorldTexts(otb, otexts) == -1, "reject trailing bytes without flag");
        otb.putInt(lead + 12, 2);
        check(WorldRenderCodec.decodeWorldTexts(otb, otexts) == -1, "reject unknown hdr flag");
        otb.putInt(lead + 12, WorldRenderCodec.TEXT_HDR_FLAG_OUTLINES);
        otb.limit(lead + oPktLen - 4);
        check(WorldRenderCodec.decodeWorldTexts(otb, otexts) == -1, "reject truncated trailing outlines");
        otb.limit(lead + oPktLen);

        // #3025: direct, read-only, and big-endian ByteBuffers with non-zero position,
        // long pool followed by short pool (no stale bytes), strict slice bounds, and outlines.
        {
            byte[] longBytes = new byte[WorldRenderCodec.MAX_WORLD_TEXT_LEN];
            java.util.Arrays.fill(longBytes, (byte) 'Z');
            longBytes[0] = 'L';
            longBytes[longBytes.length - 1] = 'E';
            int dLead = 5;
            int dLen = 16 + 2 * 64 + longBytes.length + 2 * 4;
            ByteBuffer dLong = ByteBuffer.allocateDirect(dLead + dLen).order(ByteOrder.LITTLE_ENDIAN);
            dLong.putInt(dLead, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
            dLong.putInt(dLead + 4, 2);
            dLong.putInt(dLead + 8, longBytes.length);
            dLong.putInt(dLead + 12, WorldRenderCodec.TEXT_HDR_FLAG_OUTLINES);
            // Cmd 0: valid full 512-byte label; cmd 1: out-of-bounds textOff (skipped).
            for (int i = 0; i < 2; i++) {
                int o = dLead + 16 + i * 64;
                dLong.putFloat(o + 36, 1.0f);
                dLong.putFloat(o + 40, 1.0f);
                dLong.putInt(o + 44, 0xFFFFFFFF);
                dLong.putInt(o + 52, i == 0 ? 0 : 1);
                dLong.putShort(o + 56, (short) longBytes.length);
            }
            int dPool = dLead + 16 + 2 * 64;
            dLong.put(dPool, longBytes);
            dLong.putInt(dPool + longBytes.length, 0x123456FF);
            dLong.putInt(dPool + longBytes.length + 4, 0xABCDEF80);
            dLong.position(dLead).limit(dLead + dLen);

            ArrayList<WorldText> dOut = new ArrayList<>();
            check(WorldRenderCodec.decodeWorldTexts(dLong, dOut) == 1, "direct long pool skips OOB slice");
            check(dLong.position() == dLead && dLong.limit() == dLead + dLen, "direct position/limit preserved");
            check(dOut.get(0).text().length() == 512
                && dOut.get(0).text().charAt(0) == 'L'
                && dOut.get(0).text().charAt(511) == 'E', "direct long label exact");
            check(dOut.get(0).outlineArgb() == 0xFF123456, "direct long outline preserved");

            // Read-only big-endian view of a short direct packet immediately after the long one.
            byte[] shortBytes = "ok".getBytes(StandardCharsets.UTF_8);
            int sLen = 16 + 64 + shortBytes.length;
            ByteBuffer dShort = ByteBuffer.allocateDirect(sLen).order(ByteOrder.LITTLE_ENDIAN);
            dShort.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
            dShort.putInt(4, 1);
            dShort.putInt(8, shortBytes.length);
            dShort.putFloat(16 + 36, 1.0f);
            dShort.putFloat(16 + 40, 1.0f);
            dShort.putInt(16 + 44, 0xFFFFFFFF);
            dShort.putInt(16 + 52, 0);
            dShort.putShort(16 + 56, (short) shortBytes.length);
            dShort.put(16 + 64, shortBytes);
            ByteBuffer roBe = dShort.asReadOnlyBuffer().order(ByteOrder.BIG_ENDIAN);
            dOut.clear();
            check(WorldRenderCodec.decodeWorldTexts(roBe, dOut) == 1, "read-only BE short direct decode");
            check("ok".equals(dOut.get(0).text()), "short label has no stale bytes from long pool");
            check(roBe.position() == 0 && roBe.order() == ByteOrder.BIG_ENDIAN, "roBe position/order preserved");

            // Read-only heap buffer (hasArray() == false).
            ByteBuffer roHeap = ByteBuffer.wrap(new byte[sLen]).order(ByteOrder.LITTLE_ENDIAN);
            roHeap.put(0, dShort, 0, sLen);
            ByteBuffer roHeapView = roHeap.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN);
            dOut.clear();
            check(WorldRenderCodec.decodeWorldTexts(roHeapView, dOut) == 1 && "ok".equals(dOut.get(0).text()),
                "read-only heap buffer decodes via scratch");
        }

        // #3023: repeated and interleaved UTF-8 labels at distinct offsets share String identity
        // within a batch, preserve distinct colors/outlines, handle multilingual UTF-8, and do not
        // leak across batches.
        {
            String longA = "AAAA000000X000000000000000000000BBBB000000000000000000000000CCCC";
            String longB = "AAAA000000Y000000000000000000000BBBB000000000000000000000000CCCC";
            String[] labels = { "READY", "READY", "caf\u00E9", "\u9244\u9271\u77F3", "READY", "caf\u00E9", "\uD83D\uDD25", longA, longB };
            byte[][] enc = new byte[labels.length][];
            int totalPool = 0;
            for (int i = 0; i < labels.length; i++) {
                enc[i] = labels[i].getBytes(StandardCharsets.UTF_8);
                totalPool += enc[i].length;
            }
            for (boolean direct : new boolean[] { true, false }) {
                int pktLen = 16 + labels.length * 64 + totalPool + labels.length * 4;
                ByteBuffer pb = (direct ? ByteBuffer.allocateDirect(pktLen) : ByteBuffer.allocate(pktLen))
                    .order(ByteOrder.LITTLE_ENDIAN);
                pb.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
                pb.putInt(4, labels.length);
                pb.putInt(8, totalPool);
                pb.putInt(12, WorldRenderCodec.TEXT_HDR_FLAG_OUTLINES);
                int pBase = 16 + labels.length * 64;
                int oBase = pBase + totalPool;
                int curOff = 0;
                for (int i = 0; i < labels.length; i++) {
                    int o = 16 + i * 64;
                    pb.putDouble(o, i);
                    pb.putFloat(o + 36, 1.0f);
                    pb.putFloat(o + 40, 1.0f);
                    pb.putInt(o + 44, (0x10 + i) << 24 | 0x00FF); // distinct RGB, alpha 0xFF
                    pb.putInt(o + 52, curOff);
                    pb.putShort(o + 56, (short) enc[i].length);
                    pb.put(pBase + curOff, enc[i]);
                    pb.putInt(oBase + i * 4, (0x20 + i) << 16 | 0x00FF);
                    curOff += enc[i].length;
                }
                ArrayList<WorldText> rOut = new ArrayList<>();
                check(WorldRenderCodec.decodeWorldTexts(pb, rOut) == labels.length, "dedup count direct=" + direct);
                for (int i = 0; i < labels.length; i++) {
                    check(labels[i].equals(rOut.get(i).text()), "dedup exact text " + i + " direct=" + direct);
                    check(rOut.get(i).argb() == WorldRenderCodec.rgbaToArgb((0x10 + i) << 24 | 0x00FF),
                        "dedup keeps distinct color " + i);
                    check(rOut.get(i).outlineArgb() == WorldRenderCodec.rgbaToArgb((0x20 + i) << 16 | 0x00FF),
                        "dedup keeps distinct outline " + i);
                }
                check(rOut.get(0).text() == rOut.get(1).text(), "consecutive duplicate shares String");
                check(rOut.get(0).text() == rOut.get(4).text(), "interleaved duplicate shares String");
                check(rOut.get(2).text() == rOut.get(5).text(), "interleaved UTF-8 duplicate shares String");

                // Next batch does not retain previous batch's String instances.
                ArrayList<WorldText> rOut2 = new ArrayList<>();
                check(WorldRenderCodec.decodeWorldTexts(pb, rOut2) == labels.length, "second batch count");
                check(rOut2.get(0).text() != rOut.get(0).text(), "cache cleared between batches");
            }
        }

        // UiEntity decode + cap of 16 via Mc264WorldItemText + RenderpearlWorldBridge sink.
        ByteBuffer eb = ByteBuffer.allocate(72).order(ByteOrder.LITTLE_ENDIAN);
        eb.putInt(0, WorldRenderCodec.MRHI_RES_UI_ENTITY);
        eb.putLong(16, 0xCAFEBABEL);
        eb.putFloat(24, 10f); eb.putFloat(28, 20f); eb.putFloat(32, 25f); eb.putFloat(36, 25f);
        eb.putFloat(40, 10f); eb.putFloat(44, 20f); eb.putFloat(48, 25f); eb.putFloat(52, 25f);
        eb.putFloat(56, 0f); eb.putFloat(60, 30f); eb.putFloat(64, 15f);
        UiEntity ue = WorldRenderCodec.decodeUiEntity(eb);
        check(ue != null && ue.typeHash() == 0xCAFEBABEL && ue.scale() == 0f && ue.flags() == 0, "decodeUiEntity");
        ByteBuffer ebEx = ByteBuffer.wrap(eb.array().clone()).order(ByteOrder.LITTLE_ENDIAN);
        ebEx.putInt(4, WorldRenderCodec.ENTITY_UI_KEEP_LOOK | WorldRenderCodec.ENTITY_UI_HUD_LAYER);
        UiEntity ueEx = WorldRenderCodec.decodeUiEntity(ebEx);
        check(ueEx != null && ueEx.flags() == 3, "i1818: decodeUiEntity flags");
        ebEx.putInt(4, 8);
        check(WorldRenderCodec.decodeUiEntity(ebEx) == null, "i1818: reject unknown UiEntity flag");
        // #2282: ENTITY_UI_PREVIEW carries a u32 handle in entityBits and owning slot at [68..72].
        ByteBuffer ebPrev = ByteBuffer.wrap(eb.array().clone()).order(ByteOrder.LITTLE_ENDIAN);
        ebPrev.putInt(4, WorldRenderCodec.ENTITY_UI_PREVIEW);
        ebPrev.putLong(8, 42L);
        ebPrev.putInt(68, 5);
        UiEntity uePrev = WorldRenderCodec.decodeUiEntity(ebPrev);
        check(uePrev != null && uePrev.flags() == 4 && uePrev.entityBits() == 42L && uePrev.slot() == 5, "i2282: decode ENTITY_UI_PREVIEW");
        ebPrev.putLong(16, 0L);
        check(WorldRenderCodec.decodeUiEntity(ebPrev) == null, "i2282: reject preview with zero typeHash");
        ebPrev.putLong(16, 0xCAFEBABEL);
        ebPrev.putLong(8, (1L << 32) | 42L);
        check(WorldRenderCodec.decodeUiEntity(ebPrev) == null, "i2282: reject preview handle > u32");
        ebPrev.putLong(8, 42L);
        ebPrev.putInt(68, -1);
        check(WorldRenderCodec.decodeUiEntity(ebPrev) == null, "i2282: reject negative preview slot");
        ebPrev.putInt(68, com.marrow.hostcore.ClientMediaCodec.MAX_MOD_SLOTS);
        check(WorldRenderCodec.decodeUiEntity(ebPrev) == null, "i2282: reject OOB preview slot");
        ebEx.putInt(4, WorldRenderCodec.ENTITY_UI_HUD_LAYER);
        try (Mc264WorldItemText witHud = new Mc264WorldItemText(null, null)) {
            check(witHud.applyResourcePacket(ebEx), "i1818: enqueue hud layer");
            check(witHud.hasPendingHudLayerUiEntities() && witHud.pendingHudLayerUiEntityCount() == 1, "i1818: routed to hud layer");
            check(witHud.pendingUiEntityCount() == 0, "i1818: not in post-gui queue");
            witHud.endFrame();
            check(!witHud.hasPendingHudLayerUiEntities(), "i1818: cleared on endFrame");
        }

        try (Mc264WorldItemText wit = new Mc264WorldItemText(null, null);
             RenderpearlWorldBridge bridge = new RenderpearlWorldBridge()) {
            bridge.setWorldRenderSink(wit::applyResourcePacket);
            check(WorldRenderCodec.MAX_UI_ENTITIES_PER_FRAME == 32, "i2282: MAX_UI_ENTITIES_PER_FRAME == 32");
            for (int i = 0; i < 40; i++) {
                bridge.enqueueResourceCommand(eb.array().clone());
            }
            check(wit.pendingUiEntityCount() == WorldRenderCodec.MAX_UI_ENTITIES_PER_FRAME, "Ui.entity capped at 32/frame");
            check(wit.hasPendingUiEntities(), "hasPendingUiEntities");
            byte[] oPktCopy = new byte[oPktLen];
            otb.duplicate().get(oPktCopy);
            bridge.enqueueResourceCommand(oPktCopy);
            check(wit.pendingWorldTextCount() == 3, "outlined world text routed via sink");
            check(wit.pendingWorldText(0).outlineArgb() == 0xFFF0EBCC, "queued outlineArgb 0");
            check(wit.pendingWorldText(1).outlineArgb() == 0x80112233, "queued outlineArgb 1");
            check(wit.pendingWorldText(2).outlineArgb() == 0, "queued outlineArgb 2 normalized");
            bridge.enqueueResourceCommand(cb.array().clone());
            check(wit.pendingCameraItemCount() == 2 && wit.pendingHandItemCount() == 3,
                "SPACE_CAMERA routed via sink and counted in pendingHandItemCount");
            // flushCameraSpace clears queued camera items cleanly when mc is null.
            wit.flushCameraSpace(null, null, null, null, null);
            check(wit.pendingCameraItemCount() == 0 && wit.pendingHandItemCount() == 1,
                "flushCameraSpace clears camera items without dropping off-hand items");
            bridge.enqueueResourceCommand(cb.array().clone());
            check(wit.pendingCameraItemCount() == 2, "SPACE_CAMERA re-queued");
            // PlayerArm decode, validation, non-zero buffer position, sink routing, and 16/frame cap.
            check(WorldRenderCodec.MRHI_RES_PLAYER_ARM == 38, "MRHI_RES_PLAYER_ARM == 38");
            check(WorldRenderCodec.PLAYER_ARM_BYTES == 48, "PLAYER_ARM_BYTES == 48");
            int aLead = 5;
            ByteBuffer ab = ByteBuffer.allocate(aLead + 48).order(ByteOrder.LITTLE_ENDIAN);
            ab.putInt(aLead, WorldRenderCodec.MRHI_RES_PLAYER_ARM);
            ab.putInt(aLead + 4, WorldRenderCodec.PLAYER_ARM_FLAG_MAIN_HAND);
            ab.putFloat(aLead + 8, 0.3f); ab.putFloat(aLead + 12, -0.4f); ab.putFloat(aLead + 16, -0.6f);
            ab.putFloat(aLead + 20, 0f); ab.putFloat(aLead + 24, 0f); ab.putFloat(aLead + 28, 0f); ab.putFloat(aLead + 32, 1f);
            ab.putFloat(aLead + 36, 1f); ab.putFloat(aLead + 40, -1f); ab.putFloat(aLead + 44, 64f);
            ab.position(aLead);
            PlayerArm pa = WorldRenderCodec.decodePlayerArm(ab);
            check(pa != null && pa.mainHand() && pa.z() == -0.6f && pa.sy() == -1f && pa.sz() == 64f,
                "decodePlayerArm main hand at non-zero offset");
            ab.putInt(aLead + 4, 0);
            PlayerArm paOff = WorldRenderCodec.decodePlayerArm(ab);
            check(paOff != null && !paOff.mainHand() && !paOff.followHand(), "decodePlayerArm off hand");
            ab.putInt(aLead + 4, WorldRenderCodec.PLAYER_ARM_FLAG_FOLLOW_HAND);
            PlayerArm paFollow = WorldRenderCodec.decodePlayerArm(ab);
            check(paFollow != null && !paFollow.mainHand() && paFollow.followHand(), "decodePlayerArm off hand followHand");
            ab.putInt(aLead + 4, WorldRenderCodec.PLAYER_ARM_FLAG_MAIN_HAND | WorldRenderCodec.PLAYER_ARM_FLAG_FOLLOW_HAND);
            PlayerArm paBoth = WorldRenderCodec.decodePlayerArm(ab);
            check(paBoth != null && paBoth.mainHand() && paBoth.followHand(), "decodePlayerArm main hand followHand");
            ab.putInt(aLead + 4, 4);
            check(WorldRenderCodec.decodePlayerArm(ab) == null, "decodePlayerArm rejects unknown flag");
            ab.putInt(aLead + 4, 1);
            ab.putFloat(aLead + 8, Float.NaN);
            check(WorldRenderCodec.decodePlayerArm(ab) == null, "decodePlayerArm rejects NaN pos");
            ab.putFloat(aLead + 8, 0.3f);
            ab.putFloat(aLead + 32, 0f);
            check(WorldRenderCodec.decodePlayerArm(ab) == null, "decodePlayerArm rejects zero quat");
            ab.putFloat(aLead + 32, 1f);
            ab.putFloat(aLead + 36, 0f);
            check(WorldRenderCodec.decodePlayerArm(ab) == null, "decodePlayerArm rejects zero scale");
            ab.putFloat(aLead + 36, 64.5f);
            check(WorldRenderCodec.decodePlayerArm(ab) == null, "decodePlayerArm rejects oversized scale");
            ab.putFloat(aLead + 36, 1f);
            ab.limit(aLead + 47);
            check(WorldRenderCodec.decodePlayerArm(ab) == null, "decodePlayerArm rejects truncated packet");
            ab.limit(aLead + 48);

            byte[] aPkt = new byte[48];
            ab.duplicate().get(aPkt);
            for (int i = 0; i < 20; i++) {
                bridge.enqueueResourceCommand(aPkt.clone());
            }
            check(wit.pendingPlayerArmCount() == WorldRenderCodec.MAX_PLAYER_ARMS_PER_FRAME,
                "player_arm_draw routed via sink and capped at 16/frame");
            wit.flushCameraSpace(null, null, null, null, null);
            check(wit.pendingPlayerArmCount() == 0, "flushCameraSpace clears player arms");
            bridge.enqueueResourceCommand(aPkt.clone());
            check(wit.pendingPlayerArmCount() == 1, "player_arm_draw re-queued");

            wit.endFrame();
            check(!wit.hasPendingUiEntities() && wit.pendingUiEntityCount() == 0, "endFrame clears Ui.entity");
            check(wit.pendingWorldTextCount() == 0, "endFrame clears world text");
            check(wit.pendingCameraItemCount() == 0 && wit.pendingHandItemCount() == 0, "endFrame clears camera items");
            check(wit.pendingPlayerArmCount() == 0, "endFrame clears player arms");
        }

        try {
            check(Mc264WorldItemText.resolvePlayerArm(HumanoidArm.RIGHT, true) == HumanoidArm.RIGHT, "right-handed main");
            check(Mc264WorldItemText.resolvePlayerArm(HumanoidArm.RIGHT, false) == HumanoidArm.LEFT, "right-handed off");
            check(Mc264WorldItemText.resolvePlayerArm(HumanoidArm.LEFT, true) == HumanoidArm.LEFT, "left-handed main");
            check(Mc264WorldItemText.resolvePlayerArm(HumanoidArm.LEFT, false) == HumanoidArm.RIGHT, "left-handed off");
            check(Mc264WorldItemText.resolvePlayerArm(null, true) == HumanoidArm.RIGHT, "null mainArm defaults RIGHT");
            check(Mc264WorldItemText.resolvePlayerArm(null, false) == HumanoidArm.LEFT, "null mainArm off defaults LEFT");
        } catch (NoClassDefFoundError skip) {
            System.out.println("[Mc264WorldItemTextTest] SKIP HumanoidArm enum check on compile-only CP: " + skip.getMessage());
        }

        // Camera-space pass visibility predicate (note: Gpu.set_hand_hidden is intentionally excluded).
        check(Mc264WorldItemText.shouldRenderCameraSpacePass(false, true, true, false, false, false, false, false),
            "camera-space pass renders in normal first person");
        check(!Mc264WorldItemText.shouldRenderCameraSpacePass(true, true, true, false, false, false, false, false),
            "camera-space pass skipped in panoramic mode");
        check(!Mc264WorldItemText.shouldRenderCameraSpacePass(false, false, true, false, false, false, false, false),
            "camera-space pass skipped without player");
        check(!Mc264WorldItemText.shouldRenderCameraSpacePass(false, true, false, false, false, false, false, false),
            "camera-space pass skipped in third person");
        check(!Mc264WorldItemText.shouldRenderCameraSpacePass(false, true, true, true, false, false, false, false),
            "camera-space pass skipped while sleeping");
        check(!Mc264WorldItemText.shouldRenderCameraSpacePass(false, true, true, false, true, false, false, false),
            "camera-space pass skipped when HUD hidden");
        check(!Mc264WorldItemText.shouldRenderCameraSpacePass(false, true, true, false, false, true, false, false),
            "camera-space pass skipped in spectator");
        check(!Mc264WorldItemText.shouldRenderCameraSpacePass(false, true, true, false, false, false, true, false),
            "camera-space pass skipped when detached camera hides hand");
        check(!Mc264WorldItemText.shouldRenderCameraSpacePass(false, true, true, false, false, false, false, true),
            "camera-space pass skipped when frame capture hides hand");
    }

    private static void testHelpersAndBoatState() {
        try {
            check(Mc264WorldItemText.mapDisplayContext(6) == ItemDisplayContext.GUI, "display ctx GUI");
            check(Mc264WorldItemText.mapDisplayContext(8) == ItemDisplayContext.FIXED, "display ctx FIXED");
            check(Mc264WorldItemText.mapDisplayContext(9) == ItemDisplayContext.ON_SHELF, "display ctx ON_SHELF");
        } catch (NoClassDefFoundError skip) {
            System.out.println("[Mc264WorldItemTextTest] SKIP ItemDisplayContext enum check on compile-only CP: " + skip.getMessage());
        }
        checkNear(Mc264WorldItemText.computeAlignedTextX(WorldRenderCodec.TEXT_ALIGN_LEFT, 40), 0f, 1e-6f, "align left");
        checkNear(Mc264WorldItemText.computeAlignedTextX(WorldRenderCodec.TEXT_ALIGN_CENTER, 40), -20f, 1e-6f, "align center");
        checkNear(Mc264WorldItemText.computeAlignedTextX(WorldRenderCodec.TEXT_ALIGN_RIGHT, 40), -40f, 1e-6f, "align right");
        checkNear(Mc264WorldItemText.computeEntityScale(0f, 50, 50, 0.6f, 1.8f), (50.0f * 0.62f) / 1.8f, 1e-4f, "auto-fit scale");
        checkNear(Mc264WorldItemText.computeEntityScale(30f, 50, 50, 0.6f, 1.8f), 30.0f, 1e-4f, "explicit scale");

        BoatRenderState boat = new BoatRenderState();
        boat.isUnderWater = false;
        boat.yRot = 90f;
        boat.shadowRadius = 1.0f;
        Mc264WorldItemText.prepareGuiEntityState(boat);
        check(boat.isUnderWater, "BoatRenderState.isUnderWater forced true for GUI");
        checkNear(boat.yRot, 0f, 1e-6f, "boat yRot zeroed");
        checkNear(boat.shadowRadius, 0f, 1e-6f, "boat shadow cleared");

        try {
            LivingEntityRenderState living = new LivingEntityRenderState();
            living.scale = 2.0f;
            living.boundingBoxWidth = 1.2f;
            living.boundingBoxHeight = 3.6f;
            living.eyeHeight = 3.2f;
            living.bodyRot = 42f;
            Mc264WorldItemText.prepareGuiEntityState(living);
            checkNear(living.scale, 1.0f, 1e-6f, "living scale normalized");
            checkNear(living.boundingBoxHeight, 1.8f, 1e-6f, "living bbH normalized");
            checkNear(living.bodyRot, 180.0f, 1e-6f, "living faces viewer");
            living.bodyRot = 42f;
            living.yRot = 27.5f;
            living.xRot = -14.0f;
            Mc264WorldItemText.prepareGuiEntityState(living, true);
            checkNear(living.bodyRot, 180.0f, 1e-6f, "i1818: keepLook keeps bodyRot 180");
            checkNear(living.yRot, 27.5f, 1e-6f, "i1818: keepLook preserves yRot");
            checkNear(living.xRot, -14.0f, 1e-6f, "i1818: keepLook preserves xRot");
        } catch (NoClassDefFoundError skip) {
            System.out.println("[Mc264WorldItemTextTest] SKIP LivingEntityRenderState check on compile-only CP: " + skip.getMessage());
        }
    }

    private static void testIssue1641UiMap() {
        Mc264HudPhases.clearPendingHud2dMaps();
        try {
            byte[] req = new byte[com.marrow.hostcore.ClientVfxCodec.UI_MAP_SYNC_BYTES];
            byte[] out = new byte[1];
            com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 7);
            com.marrow.hostcore.HostCallCodec.putLe32(req, 4, Float.floatToRawIntBits(10f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 8, Float.floatToRawIntBits(20f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 12, Float.floatToRawIntBits(64f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 16, Float.floatToRawIntBits(32f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 20, Float.floatToRawIntBits(10f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 24, Float.floatToRawIntBits(20f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 28, Float.floatToRawIntBits(64f));
            com.marrow.hostcore.HostCallCodec.putLe32(req, 32, Float.floatToRawIntBits(32f));

            check(Mc264HudPhases.syncUiMap(null, null, 36, out, 1) == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "i1641: null in");
            check(Mc264HudPhases.syncUiMap(null, req, 35, out, 1) == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "i1641: short in");
            check(Mc264HudPhases.syncUiMap(null, req, 36, out, 0) == com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL, "i1641: small out");
            check(Mc264HudPhases.syncUiMap(null, req, 36, out, 1) == 1 && out[0] == 0, "i1641: null mc -> false");

            com.marrow.hostcore.HostCallCodec.putLe32(req, 0, -1);
            check(Mc264HudPhases.syncUiMap(null, req, 36, out, 1) == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "i1641: neg mapId");
            com.marrow.hostcore.HostCallCodec.putLe32(req, 0, 0);
            com.marrow.hostcore.HostCallCodec.putLe32(req, 12, Float.floatToRawIntBits(0f));
            check(Mc264HudPhases.syncUiMap(null, req, 36, out, 1) == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "i1641: zero w");
            com.marrow.hostcore.HostCallCodec.putLe32(req, 12, Float.floatToRawIntBits(Float.NaN));
            check(Mc264HudPhases.syncUiMap(null, req, 36, out, 1) == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "i1641: NaN w");
            check(!Mc264HudPhases.isValidUiMapArgs(0, 0f, 0f, 16f, Float.POSITIVE_INFINITY, 0f, 0f, 16f, 16f), "i1641: inf h");
            check(!Mc264HudPhases.isValidUiMapArgs(0, 0f, 0f, 16f, -4f, 0f, 0f, 16f, 16f), "i1641: neg h");
            check(Mc264HudPhases.isValidUiMapArgs(0, -5f, 10f, 16f, 16f, 0f, 10f, 11f, 16f), "i1641: valid clipped");

            org.joml.Matrix3x2fStack pose = new org.joml.Matrix3x2fStack(4);
            pose.pushMatrix();
            Mc264HudPhases.applyMapPose(pose, 10f, 20f, 64f, 32f);
            checkNear(pose.m00, 0.5f, 1e-6f, "i1641: scale x");
            checkNear(pose.m11, 0.25f, 1e-6f, "i1641: scale y");
            checkNear(pose.m20, 10f, 1e-6f, "i1641: translate x");
            checkNear(pose.m21, 20f, 1e-6f, "i1641: translate y");
            pose.popMatrix();
            checkNear(pose.m00, 1.0f, 1e-6f, "i1641: popped m00");
            checkNear(pose.m20, 0.0f, 1e-6f, "i1641: popped m20");

            try (Mc264WorldItemText wit = new Mc264WorldItemText(null, null)) {
                check(!wit.hasPendingUiEntities(), "i1641: initially no pending");
                for (int i = 0; i < 64; i++) {
                    check(Mc264HudPhases.enqueueUiMap(new Mc264HudPhases.UiMapCmd(i, 0, 0, 16, 16, 0, 0, 16, 16), false),
                        "i1641: enqueue " + i);
                }
                check(!Mc264HudPhases.enqueueUiMap(new Mc264HudPhases.UiMapCmd(64, 0, 0, 16, 16, 0, 0, 16, 16), false),
                    "i1641: 65th rejected");
                check(Mc264HudPhases.pendingHud2dMapCount() == 64, "i1641: count == 64");
                check(wit.hasPendingUiEntities(), "i1641: wit sees pending maps");
                wit.endFrame();
                check(!Mc264HudPhases.hasPendingHud2dMaps(), "i1641: endFrame clears maps");
                check(!wit.hasPendingUiEntities(), "i1641: wit empty after endFrame");
            }
        } finally {
            Mc264HudPhases.clearPendingHud2dMaps();
        }
    }

    private static void testIssue1947PlayerArmFollowHand() {
        check(WorldRenderCodec.PLAYER_ARM_FLAG_FOLLOW_HAND == 2, "i1947: FOLLOW_HAND == 2");
        check(WorldRenderCodec.PLAYER_ARM_FLAG_VALID_MASK == 3, "i1947: VALID_MASK == 3");

        // Null-safe no-op check on both 18-JAR and full-runtime CP.
        var psNull = new com.mojang.blaze3d.vertex.PoseStack();
        Mc264WorldItemText.applyHandPassTransform(psNull, null, null, true, 1.0d);
        checkNear(psNull.last().pose().m00(), 1.0f, 1e-6f, "i1947: null camera/hands is identity");
        Mc264WorldItemText.applyHandPassTransform(null, null, null, true, 1.0d);

        ClassLoader cl = Mc264WorldItemTextTest.class.getClassLoader();
        boolean hasRt = cl.getResource("com/mojang/logging/LogUtils.class") != null
            && cl.getResource("io/netty/handler/codec/DecoderException.class") != null;
        if (!hasRt) {
            System.out.println("[Mc264WorldItemTextTest] SKIP i1947 live CameraRenderState/sway checks on compile-only CP");
            return;
        }
        Issue1947LiveCheck.run();
    }

    private static final class Issue1947LiveCheck {
        static void run() {
        Mc264CameraOps.resetViewBobbing();
        Mc264CameraOps.resetHurtTilt();
        try {
            var cam = new net.minecraft.client.renderer.state.level.CameraRenderState();
            cam.entityRenderState.isLiving = true;
            cam.entityRenderState.isPlayer = true;
            cam.entityRenderState.hurtTime = -0.5f;
            cam.entityRenderState.hurtDuration = 10;
            cam.entityRenderState.backwardsInterpolatedWalkDistance = 0.5f;
            cam.entityRenderState.bob = 0.1f;

            // 1. View bob disabled and no hurt/sway -> identity.
            var psOff = new com.mojang.blaze3d.vertex.PoseStack();
            Mc264WorldItemText.applyHandPassTransform(psOff, cam, null, false, 1.0d);
            checkNear(psOff.last().pose().m30(), 0.0f, 1e-6f, "i1947: bobView=false keeps tx=0");
            checkNear(psOff.last().pose().m31(), 0.0f, 1e-6f, "i1947: bobView=false keeps ty=0");

            // 2. View bob enabled -> matches Mc264CameraOps.onBobViewHand (sin(0.5*pi) * 0.1 * 0.5 = 0.05).
            var psBob = new com.mojang.blaze3d.vertex.PoseStack();
            Mc264WorldItemText.applyHandPassTransform(psBob, cam, null, true, 1.0d);
            checkNear(psBob.last().pose().m30(), 0.05f, 1e-5f, "i1947: bobView=true applies hand bob tx");

            // 3. Gpu.set_view_bobbing hand=0 suppresses hand bob even when bobView=true; hand=2 doubles it.
            check(Mc264CameraOps.setViewBobbing(1, 1.0f, 0.0f, 1.0f), "i1947: setViewBobbing hand=0");
            var psZero = new com.mojang.blaze3d.vertex.PoseStack();
            Mc264WorldItemText.applyHandPassTransform(psZero, cam, null, true, 1.0d);
            checkNear(psZero.last().pose().m30(), 0.0f, 1e-6f, "i1947: set_view_bobbing hand=0 zeroes bob");
            check(Mc264CameraOps.setViewBobbing(1, 1.0f, 2.0f, 1.0f), "i1947: setViewBobbing hand=2");
            var ps2x = new com.mojang.blaze3d.vertex.PoseStack();
            Mc264WorldItemText.applyHandPassTransform(ps2x, cam, null, true, 1.0d);
            checkNear(ps2x.last().pose().m30(), 0.10f, 1e-5f, "i1947: set_view_bobbing hand=2 doubles bob");
            Mc264CameraOps.resetViewBobbing();

            // 4. Hurt tilt + damageTiltStrength + Gpu.set_view_bobbing hurt=0 + hurtDuration=0 NaN guard.
            cam.entityRenderState.hurtTime = 8.0f;
            cam.entityRenderState.hurtDuration = 10;
            cam.entityRenderState.hurtDir = 0.0f;
            var psHurt = new com.mojang.blaze3d.vertex.PoseStack();
            Mc264WorldItemText.applyHandPassTransform(psHurt, cam, null, false, 1.0d);
            check(Math.abs(psHurt.last().pose().m01()) > 0.05f, "i1947: hurt tilt rotates Z");
            check(Mc264CameraOps.setViewBobbing(1, 1.0f, 1.0f, 0.0f), "i1947: setViewBobbing hurt=0");
            var psNoHurt = new com.mojang.blaze3d.vertex.PoseStack();
            Mc264WorldItemText.applyHandPassTransform(psNoHurt, cam, null, false, 1.0d);
            checkNear(psNoHurt.last().pose().m01(), 0.0f, 1e-6f, "i1947: hurt=0 suppresses hurt tilt");
            Mc264CameraOps.resetViewBobbing();
            cam.entityRenderState.hurtTime = 0.0f;
            cam.entityRenderState.hurtDuration = 0;
            var psGuard = new com.mojang.blaze3d.vertex.PoseStack();
            Mc264WorldItemText.applyHandPassTransform(psGuard, cam, null, false, 1.0d);
            check(Float.isFinite(psGuard.last().pose().m00()) && Math.abs(psGuard.last().pose().m01()) < 1e-6f,
                "i1947: hurtDuration=0 does not produce NaN");

            // 5. Turn sway (FirstPersonHandsAndItemsRenderState) on full-runtime CP.
            Issue1947SwayCheck.run();
        } finally {
            Mc264CameraOps.resetViewBobbing();
            Mc264CameraOps.resetHurtTilt();
        }
        }
    }

    private static final class Issue1947SwayCheck {
        static void run() {
            var hands = new net.minecraft.client.renderer.state.level.FirstPersonHandsAndItemsRenderState();
            hands.viewXRot = 30.0f;
            hands.xBob = 10.0f; // (30 - 10) * 0.1 = +2 deg XP
            hands.viewYRot = -40.0f;
            hands.yBob = 10.0f; // (-40 - 10) * 0.1 = -5 deg YP
            var actual = new com.mojang.blaze3d.vertex.PoseStack();
            Mc264WorldItemText.applyHandPassTransform(actual, null, hands, false, 1.0d);
            var expected = new com.mojang.blaze3d.vertex.PoseStack();
            expected.rotateDegrees(com.mojang.math.Axis.XP, 2.0f);
            expected.rotateDegrees(com.mojang.math.Axis.YP, -5.0f);
            check(actual.last().pose().equals(expected.last().pose(), 1e-6f),
                "i1947: sway matches (viewXRot-xBob)*0.1 XP then (viewYRot-yBob)*0.1 YP");
        }
    }

    private static void testIssue1955PeacefulEntityPreviews() throws Exception {
        // Null guards work on both 18-JAR and full-runtime CP.
        check(Mc264WorldItemText.createPreviewEntity(null, null) == null, "i1955: null/null -> null");
        check(Mc264WorldItemText.createLoadedPreviewEntity(null, null, null) == null, "i1955: loaded null -> null");
        check(Mc264EntityItemRenderer.resolveDummyEntity(null, null) == null, "i1955: item renderer null -> null");

        // Bytecode audit: neither preview class may call EntityType.create(Level, EntitySpawnReason),
        // and Mc264WorldItemText must call EntityType.create(Level, EntitySpawnRequest).
        ClassLoader cl = Mc264WorldItemTextTest.class.getClassLoader();
        String reasonDesc = "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnReason;)Lnet/minecraft/world/entity/Entity;";
        String reqDesc = "(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/EntitySpawnRequest;)Lnet/minecraft/world/entity/Entity;";
        for (String cls : new String[] {
            "com/marrow/mc264/Mc264WorldItemText.class",
            "com/marrow/mc264/Mc264EntityItemRenderer.class",
        }) {
            try (var in = cl.getResourceAsStream(cls)) {
                check(in != null, "i1955: class present " + cls);
                var cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
                int reasonCalls = 0;
                int reqCalls = 0;
                int helperCalls = 0;
                for (var mm : cm.methods()) {
                    if (mm.code().isEmpty()) continue;
                    for (var el : mm.code().get()) {
                        if (el instanceof java.lang.classfile.instruction.InvokeInstruction ii) {
                            String owner = ii.owner().asInternalName();
                            String name = ii.name().stringValue();
                            String desc = ii.type().stringValue();
                            if ("net/minecraft/world/entity/EntityType".equals(owner) && "create".equals(name)) {
                                if (reasonDesc.equals(desc)) reasonCalls++;
                                if (reqDesc.equals(desc)) reqCalls++;
                            }
                            if ("com/marrow/mc264/Mc264WorldItemText".equals(owner) && "createPreviewEntity".equals(name)) {
                                helperCalls++;
                            }
                        }
                    }
                }
                check(reasonCalls == 0, "i1955: " + cls + " has 0 EntityType.create(Level, EntitySpawnReason) calls");
                if (cls.endsWith("Mc264WorldItemText.class")) {
                    check(reqCalls == 1 && helperCalls >= 2, "i1955: Mc264WorldItemText routes both sites through createPreviewEntity");
                } else {
                    check(reqCalls == 0 && helperCalls == 1, "i1955: Mc264EntityItemRenderer routes through createPreviewEntity");
                }
            }
        }

        // Real 26.4.1 EntityTypes check on full-runtime CP.
        boolean hasRt = cl.getResource("com/mojang/logging/LogUtils.class") != null
            && cl.getResource("io/netty/handler/codec/DecoderException.class") != null
            && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && cl.getResource("com/mojang/authlib/GameProfile.class") != null;
        if (!hasRt) {
            System.out.println("[Mc264WorldItemTextTest] SKIP i1955 live peaceful entity preview checks on compile-only CP");
            return;
        }
        Issue1955LiveCheck.run();
    }

    private static final class Issue1955LiveCheck {
        private static final class StubClientLevel extends net.minecraft.client.multiplayer.ClientLevel {
            net.minecraft.world.Difficulty difficulty;
            net.minecraft.world.flag.FeatureFlagSet features;
            net.minecraft.core.RegistryAccess registries;
            int addEntityCalls;

            StubClientLevel() {
                super(null, null, null, null, 0, 0, null, 0);
            }

            @Override
            public net.minecraft.world.Difficulty getDifficulty() {
                return difficulty;
            }

            @Override
            public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
                return features;
            }

            @Override
            public net.minecraft.core.RegistryAccess registryAccess() {
                return registries;
            }

            @Override
            public void addEntity(net.minecraft.world.entity.Entity entity) {
                addEntityCalls++;
            }

            @Override
            public boolean addFreshEntity(net.minecraft.world.entity.Entity entity) {
                addEntityCalls++;
                return false;
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            }

            @Override
            public net.minecraft.world.level.material.FluidState getFluidState(net.minecraft.core.BlockPos pos) {
                return net.minecraft.world.level.material.Fluids.EMPTY.defaultFluidState();
            }

            @Override
            public net.minecraft.world.level.chunk.ChunkAccess getChunk(
                int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                return null;
            }

            @Override
            public boolean noCollision(net.minecraft.world.entity.Entity entity, net.minecraft.world.phys.AABB box) {
                return true;
            }
        }

        private static <T> net.minecraft.core.MappedRegistry<T> copyRegistry(
            net.minecraft.core.HolderLookup.Provider lookup,
            net.minecraft.resources.ResourceKey<net.minecraft.core.Registry<T>> key
        ) {
            var reg = new net.minecraft.core.MappedRegistry<>(key, com.mojang.serialization.Lifecycle.stable());
            lookup.lookupOrThrow(key).listElements().forEach(h ->
                reg.register(h.key(), h.value(), net.minecraft.core.RegistrationInfo.BUILT_IN));
            return reg;
        }

        private static void setField(Object o, Class<?> owner, String name, Object val) throws Exception {
            var f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(o, val);
        }

        static void run() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();

            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            StubClientLevel lvl = (StubClientLevel) uc.getMethod("allocateInstance", Class.class)
                .invoke(unsafe, StubClientLevel.class);
            setField(lvl, net.minecraft.world.level.Level.class, "isClientSide", true);
            setField(lvl, net.minecraft.world.level.Level.class, "random", net.minecraft.util.RandomSource.create(1955L));
            setField(lvl, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);
            var worldLookup = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            var reloadable = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            java.util.List<net.minecraft.core.Registry<?>> regs = new java.util.ArrayList<>();
            for (net.minecraft.core.Registry<?> r : net.minecraft.core.registries.BuiltInRegistries.REGISTRY) {
                regs.add(r);
            }
            regs.add(copyRegistry(reloadable, net.minecraft.core.registries.Registries.PIG_VARIANT));
            regs.add(copyRegistry(reloadable, net.minecraft.core.registries.Registries.PIG_SOUND_VARIANT));
            lvl.registries = new net.minecraft.core.RegistryAccess.ImmutableRegistryAccess(regs);
            lvl.features = net.minecraft.world.flag.FeatureFlags.VANILLA_SET;
            lvl.difficulty = net.minecraft.world.Difficulty.PEACEFUL;

            // Confirm vanilla 26.4.1 rejects monsters on PEACEFUL via EntityType.create(Level, EntitySpawnReason).
            check(!net.minecraft.world.entity.EntityTypes.CREEPER.canSpawn(lvl), "i1955: creeper canSpawn=false on PEACEFUL");
            check(!net.minecraft.world.entity.EntityTypes.ZOMBIE.canSpawn(lvl), "i1955: zombie canSpawn=false on PEACEFUL");
            check(net.minecraft.world.entity.EntityTypes.PIG.canSpawn(lvl), "i1955: pig canSpawn=true on PEACEFUL");
            check(net.minecraft.world.entity.EntityTypes.CREEPER.create(lvl, net.minecraft.world.entity.EntitySpawnReason.LOAD) == null,
                "i1955: vanilla create(LOAD) returns null for creeper on PEACEFUL");

            // Preview helper creates creeper, zombie, and pig identically on PEACEFUL and EASY.
            for (var diff : new net.minecraft.world.Difficulty[] {
                net.minecraft.world.Difficulty.PEACEFUL,
                net.minecraft.world.Difficulty.EASY,
            }) {
                lvl.difficulty = diff;
                var creeper = Mc264WorldItemText.createPreviewEntity(lvl, net.minecraft.world.entity.EntityTypes.CREEPER);
                var zombie = Mc264WorldItemText.createPreviewEntity(lvl, net.minecraft.world.entity.EntityTypes.ZOMBIE);
                var pig = Mc264WorldItemText.createPreviewEntity(lvl, net.minecraft.world.entity.EntityTypes.PIG);
                check(creeper != null && creeper.getType() == net.minecraft.world.entity.EntityTypes.CREEPER,
                    "i1955: creeper preview created on " + diff);
                check(zombie != null && zombie.getType() == net.minecraft.world.entity.EntityTypes.ZOMBIE,
                    "i1955: zombie preview created on " + diff);
                check(pig != null && pig.getType() == net.minecraft.world.entity.EntityTypes.PIG,
                    "i1955: pig preview created on " + diff);
                check(Mc264WorldItemText.createPreviewEntity(lvl, net.minecraft.world.entity.EntityTypes.PLAYER) == null,
                    "i1955: PLAYER returns null on " + diff);
                check(Mc264WorldItemText.createPreviewEntity(lvl, null) == null,
                    "i1955: null type returns null on " + diff);
            }

            // All 3 preview entry points succeed on PEACEFUL with id == -1 and never add to level.
            lvl.difficulty = net.minecraft.world.Difficulty.PEACEFUL;
            var loaded = Mc264WorldItemText.createLoadedPreviewEntity(
                lvl, net.minecraft.world.entity.EntityTypes.CREEPER, new net.minecraft.nbt.CompoundTag());
            check(loaded != null && loaded.getId() == -1, "i1955: createLoadedPreviewEntity creeper on PEACEFUL");

            try (Mc264WorldItemText wit = new Mc264WorldItemText(null, null)) {
                var resolved = wit.resolvePreviewEntity(lvl, 0L, com.marrow.hostcore.Xxh64.hash("minecraft:zombie"));
                check(resolved != null && resolved.getId() == -1
                    && resolved.getType() == net.minecraft.world.entity.EntityTypes.ZOMBIE,
                    "i1955: resolvePreviewEntity zombie on PEACEFUL");
            }

            Mc264EntityItemRenderer.reset();
            try {
                var dummy = Mc264EntityItemRenderer.resolveDummyEntity(
                    lvl, new Mc264EntityItemRenderer.EntitySpec("minecraft:creeper", 0L, ""));
                check(dummy != null && dummy.getId() == -1
                    && dummy.getType() == net.minecraft.world.entity.EntityTypes.CREEPER,
                    "i1955: Mc264EntityItemRenderer.resolveDummyEntity creeper on PEACEFUL");
            } finally {
                Mc264EntityItemRenderer.reset();
            }

            // Feature-flag guard stays enforced even though ignoreChecks=true.
            lvl.features = net.minecraft.world.flag.FeatureFlagSet.of();
            check(Mc264WorldItemText.createPreviewEntity(lvl, net.minecraft.world.entity.EntityTypes.CREEPER) == null,
                "i1955: disabled feature flag rejects creeper");
            check(Mc264WorldItemText.createPreviewEntity(lvl, net.minecraft.world.entity.EntityTypes.PIG) == null,
                "i1955: disabled feature flag rejects pig");
            lvl.features = null;
            check(Mc264WorldItemText.createPreviewEntity(lvl, net.minecraft.world.entity.EntityTypes.PIG) == null,
                "i1955: null enabledFeatures rejects pig");

            check(lvl.addEntityCalls == 0, "i1955: preview entities are never added to level");
        }
    }

    private static void testPosedWriSpaceTaggingAndFirstPersonSkip() {
        Mc264WorldItemText.clearPendingWorldEntities();
        try (Mc264WorldItemText wit = new Mc264WorldItemText(null, null)) {
            Mc264PosedSpaceRegistry.Registry reg = new Mc264PosedSpaceRegistry.Registry();
            int sid = reg.upsert(
                1, 0, com.marrow.hostcore.ServerPolicyCodec.POSED_SPACE_FLAG_WRI_PASS, 99, 0,
                0, 0, 0, 15, 15, 15,
                0.0d, 0.0d, 0.0d,
                100.0d, 64.0d, 200.0d,
                0.0f, 0.0f, 0.0f, 1.0f, 1.0f, 0
            );
            wit.registerWriSpace(2, reg.findById(sid));

            // Build a 3-item packet: item 0 = SPACE_WORLD, item 1 = MAIN_HAND, item 2 = CAMERA.
            ByteBuffer itemsBb = ByteBuffer.allocate(WorldRenderCodec.HEADER_BYTES + 3 * WorldRenderCodec.WORLD_ITEM_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
            itemsBb.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_ITEMS);
            itemsBb.putInt(4, 3);
            putItem(itemsBb, WorldRenderCodec.HEADER_BYTES, 0x1234L, 0, 8, WorldRenderCodec.SPACE_WORLD, 0);
            putItem(itemsBb, WorldRenderCodec.HEADER_BYTES + WorldRenderCodec.WORLD_ITEM_BYTES,
                0x1235L, 0, 4, WorldRenderCodec.SPACE_FIRST_PERSON_MAIN_HAND, 0);
            putItem(itemsBb, WorldRenderCodec.HEADER_BYTES + 2 * WorldRenderCodec.WORLD_ITEM_BYTES,
                0x1236L, 0, 4, WorldRenderCodec.SPACE_CAMERA, 0);
            itemsBb.position(0);

            // Build a 2-text packet: text 0 = world text, text 1 = camera-space text.
            byte[] hello = "Hi".getBytes(StandardCharsets.UTF_8);
            ByteBuffer textsBb = ByteBuffer.allocate(
                WorldRenderCodec.HEADER_BYTES + 2 * WorldRenderCodec.WORLD_TEXT_BYTES + hello.length
            ).order(ByteOrder.LITTLE_ENDIAN);
            textsBb.putInt(0, WorldRenderCodec.MRHI_RES_WORLD_TEXT);
            textsBb.putInt(4, 2);
            textsBb.putInt(8, hello.length);
            for (int k = 0; k < 2; k++) {
                int base = WorldRenderCodec.HEADER_BYTES + k * WorldRenderCodec.WORLD_TEXT_BYTES;
                textsBb.putDouble(base, 5.0d + k);
                textsBb.putDouble(base + 8, 6.0d);
                textsBb.putDouble(base + 16, 7.0d);
                textsBb.putFloat(base + 36, 1.0f);
                textsBb.putFloat(base + 40, 0.015f);
                textsBb.putInt(base + 44, 0xFFFF_FFFF);
                textsBb.putInt(base + 52, 0);
                textsBb.putShort(base + 56, (short) hello.length);
                textsBb.put(base + 58, (byte) 15);
                textsBb.put(base + 59, (byte) 15);
                textsBb.putShort(base + 60, (short) (k == 1 ? WorldRenderCodec.TEXT_FLAG_CAMERA_SPACE : 0));
            }
            textsBb.position(WorldRenderCodec.HEADER_BYTES + 2 * WorldRenderCodec.WORLD_TEXT_BYTES);
            textsBb.put(hello);
            textsBb.position(0);

            // Build a 1-arm packet (48 B).
            ByteBuffer armBb = ByteBuffer.allocate(WorldRenderCodec.PLAYER_ARM_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
            armBb.putInt(0, WorldRenderCodec.MRHI_RES_PLAYER_ARM);
            armBb.putInt(4, WorldRenderCodec.PLAYER_ARM_FLAG_MAIN_HAND);
            armBb.putFloat(8, 0.3f); armBb.putFloat(12, -0.4f); armBb.putFloat(16, -0.6f);
            armBb.putFloat(20, 0f); armBb.putFloat(24, 0f); armBb.putFloat(28, 0f); armBb.putFloat(32, 1f);
            armBb.putFloat(36, 1f); armBb.putFloat(40, 1f); armBb.putFloat(44, 1f);
            armBb.position(0);

            // During posed pass (spaceIndex = 2): world items/texts/entities tagged with spaceIndex=2; hand/camera/arms skipped!
            wit.setActiveEnqueueSpaceIndex(2);
            check(wit.applyResourcePacket(itemsBb.duplicate().order(ByteOrder.LITTLE_ENDIAN)), "posed_wri: items applied");
            check(wit.applyResourcePacket(textsBb.duplicate().order(ByteOrder.LITTLE_ENDIAN)), "posed_wri: texts applied");
            check(wit.applyResourcePacket(armBb.duplicate().order(ByteOrder.LITTLE_ENDIAN)), "posed_wri: arm packet handled");

            check(wit.pendingWorldItemCount() == 1, "posed_wri: only 1 world item queued");
            check(wit.pendingWorldItemSpaceIndex(0) == 2, "posed_wri: world item tagged spaceIndex=2");
            check(wit.pendingHandItemCount() == 0, "posed_wri: main/off hand items skipped");
            check(wit.pendingCameraItemCount() == 0, "posed_wri: cameraItems skipped");
            check(wit.pendingPlayerArmCount() == 0, "posed_wri: playerArms skipped");
            check(wit.pendingWorldTextCount() == 1, "posed_wri: only 1 world text queued");
            check(wit.pendingWorldTextSpaceIndex(0) == 2, "posed_wri: world text tagged spaceIndex=2");
            check(wit.pendingCameraTextCount() == 0, "posed_wri: cameraTexts skipped");

            // WorldEntityDraw during posed pass tags PENDING_WORLD_ENTITIES with spaceIndex=2.
            byte[] entReq = new byte[8 + com.marrow.hostcore.ClientVfxCodec.WORLD_ENTITY_INSTANCE_BYTES];
            ByteBuffer ebb = ByteBuffer.wrap(entReq).order(ByteOrder.LITTLE_ENDIAN);
            ebb.putInt(0, 1);
            ebb.putInt(4, 1);
            ebb.putLong(8, 0xABCDL);
            ebb.putDouble(16, 1.0d);
            ebb.putDouble(24, 2.0d);
            ebb.putDouble(32, 3.0d);
            ebb.putFloat(40, 0.0f);
            ebb.putFloat(44, 0.0f);
            ebb.putFloat(48, 1.0f);
            ebb.putInt(52, 0);
            byte[] out = new byte[4];
            check(Mc264WorldItemText.syncWorldEntityDrawUncheckedThread(entReq, entReq.length, out, 4) == 4,
                "posed_wri: world entity enqueued");
            check(Mc264WorldItemText.pendingWorldEntityCount() == 1, "posed_wri: 1 pending world entity");
            check(Mc264WorldItemText.pendingWorldEntitySpaceIndex(0) == 2,
                "posed_wri: PENDING_WORLD_ENTITIES tagged spaceIndex=2");

            // Restoring Pass 0 (spaceIndex = 0) accepts hand/camera items, camera texts, and player arms normally.
            wit.setActiveEnqueueSpaceIndex(0);
            check(wit.applyResourcePacket(itemsBb.duplicate().order(ByteOrder.LITTLE_ENDIAN)), "pass0: items applied");
            check(wit.applyResourcePacket(textsBb.duplicate().order(ByteOrder.LITTLE_ENDIAN)), "pass0: texts applied");
            check(wit.applyResourcePacket(armBb.duplicate().order(ByteOrder.LITTLE_ENDIAN)), "pass0: arm applied");
            check(wit.pendingWorldItemCount() == 2 && wit.pendingWorldItemSpaceIndex(1) == 0,
                "pass0: second world item tagged spaceIndex=0");
            check(wit.pendingHandItemCount() == 2 && wit.pendingCameraItemCount() == 1,
                "pass0: hand and camera items accepted on Pass 0");
            check(wit.pendingPlayerArmCount() == 1 && wit.pendingCameraTextCount() == 1,
                "pass0: arm and camera text accepted on Pass 0");
        } finally {
            Mc264WorldItemText.clearPendingWorldEntities();
        }
    }

    public static void main(String[] args) throws Exception {
        testCodecsAndCaps();
        testHelpersAndBoatState();
        testIssue1641UiMap();
        testIssue1947PlayerArmFollowHand();
        testIssue1955PeacefulEntityPreviews();
        testPosedWriSpaceTaggingAndFirstPersonSkip();
        System.out.println("[Mc264WorldItemTextTest] PASS (" + checks + " checks)");
    }
}
