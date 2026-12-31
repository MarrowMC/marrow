package com.marrow.mc264;

import com.marrow.hostcore.BlockFactsCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.LodBridgeCodec;
import com.marrow.hostcore.LodBridgeCodec.CameraMatricesSnapshot;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.PlayerOpsCodec;
import com.marrow.hostcore.ScreenMetaCodec.ScreenFrame;
import com.marrow.hostcore.Xxh64;
import java.nio.charset.StandardCharsets;
import net.minecraft.ChatFormatting;
import net.minecraft.client.renderer.state.OptionsRenderState;
import net.minecraft.client.renderer.state.level.CameraEntityRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;
import org.joml.Matrix4f;

/** Unit tests for Pillar K PR 1 (teams, MHP1 head/pose/item_ex, camera matrices, mouse keybind, visual raycast flags). */
public final class Mc264PillarKPwTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("[Mc264PillarKPwTest] FAIL: " + msg);
        }
    }

    private static void testPlayerTeamCodecAndFormatting() {
        MutableComponent comp = Component.literal("[A] ")
            .withStyle(Style.EMPTY.withColor(ChatFormatting.AQUA).withBold(true))
            .append(Component.literal("Steve").withStyle(Style.EMPTY.withColor(TextColor.fromRgb(0x123456)).withBold(false)));
        String encoded = Mc264Teams.encodeFormatted(comp, 256);
        check(encoded.startsWith("\u00A7b\u00A7l[A] "), "opening legacy color+bold emitted: " + encoded);
        check(encoded.contains("\u00A7#123456Steve"), "hex color emitted: " + encoded);
        Component reparsed = Mc264HudPhases.parseFormattedText(encoded, false, false);
        check("[A] Steve".equals(reparsed.getString()), "round-trip plain text matches: " + reparsed.getString());

        byte[] buf = new byte[PlayerOpsCodec.PLAYER_TEAM_MAX_BYTES];
        int flags = PlayerOpsCodec.PLAYER_TEAM_FLAG_ONLINE
            | PlayerOpsCodec.PLAYER_TEAM_FLAG_HAS_TEAM
            | PlayerOpsCodec.PLAYER_TEAM_FLAG_HAS_COLOR
            | PlayerOpsCodec.PLAYER_TEAM_FLAG_ALLOW_FRIENDLY_FIRE;
        long th = Xxh64.hash("aqua");
        int n = PlayerOpsCodec.encodePlayerTeam(buf, 0, buf.length, th, 0xFF55_FFFF, flags, "aqua", "\u00A7b[A] ", "", encoded);
        check(n > PlayerOpsCodec.PLAYER_TEAM_HDR_BYTES && n <= PlayerOpsCodec.PLAYER_TEAM_MAX_BYTES, "encoded len valid: " + n);
        check(PlayerOpsCodec.le64(buf, 0) == th, "team_name_hash");
        check(PlayerOpsCodec.le32(buf, 8) == 0x0055_FFFF, "color_rgb masked to 24-bit");
        check(PlayerOpsCodec.le32(buf, 12) == flags, "flags");

        // UTF-8 boundary-safe truncation on 3-byte codepoints (128 / 3 = 42 -> 126 bytes, not 128).
        String many = "\u2605".repeat(80);
        int nt = PlayerOpsCodec.encodePlayerTeam(buf, 0, buf.length, th, 0, PlayerOpsCodec.PLAYER_TEAM_FLAG_ONLINE | PlayerOpsCodec.PLAYER_TEAM_FLAG_HAS_TEAM, many, "", "", "");
        int nlen = (buf[16] & 0xFF) | ((buf[17] & 0xFF) << 8);
        check(nlen == 126 && nt == 24 + 126, "UTF-8 boundary clamp 126, got " + nlen);
        String decoded = new String(buf, 24, nlen, StandardCharsets.UTF_8);
        check(decoded.length() == 42 && decoded.indexOf('\uFFFD') < 0, "no split UTF-8 codepoint");

        // Unknown flags and undersized buffer rejected; nil UUID returns 0.
        check(PlayerOpsCodec.encodePlayerTeam(buf, 0, buf.length, 0, 0, 1 << 8, "", "", "", "") == -1, "bad flags rejected");
        check(PlayerOpsCodec.encodePlayerTeam(buf, 0, 16, 0, 0, 1, "", "", "", "") == -1, "short cap rejected");
        check(Mc264Teams.handleSyncCall(null, null, new byte[16], 16, buf, buf.length) == 0, "nil UUID returns 0");
    }

    private static void testCameraMatricesAndEffects() {
        float[] v = new float[16];
        float[] p = new float[16];
        v[0] = v[5] = v[10] = v[15] = 1.0f;
        p[0] = 1.5f;
        p[5] = 2.0f;
        p[10] = -1.0f;
        p[15] = 1.0f;
        byte[] buf = new byte[LodBridgeCodec.MGM1_CAMERA_MATRICES_BYTES];
        int flags = LodBridgeCodec.CAM_MAT_VALID | LodBridgeCodec.CAM_MAT_HAS_BOB | LodBridgeCodec.CAM_MAT_HAS_WARP;
        int n = LodBridgeCodec.encodeCameraMatrices(buf, 0, 12.5, 64.62, -9.25, v, p, 0.75f, flags);
        check(n == 168, "encodeCameraMatrices returns 168");
        CameraMatricesSnapshot snap = LodBridgeCodec.decodeCameraMatrices(buf, 0, 168);
        check(snap != null, "decodeCameraMatrices succeeds");
        check(snap.camX() == 12.5 && snap.camY() == 64.62 && snap.camZ() == -9.25, "camPos");
        check(snap.proj()[0] == 1.5f && snap.view()[5] == 1.0f, "matrices");
        check(snap.partialTick() == 0.75f && snap.flags() == flags, "pt and flags");

        p[2] = Float.NaN;
        check(LodBridgeCodec.encodeCameraMatrices(buf, 0, 0, 0, 0, v, p, 0, 1) == -1, "NaN rejected");
        p[2] = 0.0f;
        check(LodBridgeCodec.encodeCameraMatrices(buf, 0, 0, 0, 0, v, p, 0, 0x80) == -1, "bad flags rejected");

        // Bob & portal warp helpers report whether they mutated proj (requires runtime CP for OptionsRenderState).
        if (Mc264PillarKPwTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null) {
            Matrix4f m = new Matrix4f();
            CameraEntityRenderState ent = new CameraEntityRenderState();
            OptionsRenderState opts = new OptionsRenderState();
            opts.bobView = true;
            ent.isPlayer = true;
            ent.bob = 0.1f;
            ent.backwardsInterpolatedWalkDistance = 0.25f;
            check(RenderpearlTerrainAccel.applyEntityCameraEffects(m, ent, opts), "bobView applied");
            PlayerRenderState prs = new PlayerRenderState();
            opts.screenEffectScale = 1.0f;
            prs.portalEffectIntensity = 0.5f;
            prs.spinningEffectAngle = 30.0f;
            check(RenderpearlTerrainAccel.applyPortalWarp(m, prs, opts), "portal warp applied");
            prs.portalEffectIntensity = 0.0f;
            prs.nauseaEffectIntensity = 0.0f;
            check(!RenderpearlTerrainAccel.applyPortalWarp(m, prs, opts), "zero warp skipped");
        }
    }

    private static void testMouseKeybindAndVisualFlags() {
        McntDefs.KeybindDef kb = new McntDefs.KeybindDef(0, "pingwheel:ping_location", 1L, "pingwheel", 5, 0, McntDefs.KEYCTX_INGAME, McntDefs.KEYTYPE_MOUSE);
        check(kb.keyType() == McntDefs.KEYTYPE_MOUSE && kb.defaultKey() == 5, "Mouse 5 KeybindDef");
        boolean threw0 = false;
        try { new McntDefs.KeybindDef(0, "a:b", 1L, "c", 0, 0, 0, McntDefs.KEYTYPE_MOUSE); } catch (IllegalArgumentException e) { threw0 = true; }
        check(threw0, "mouse button 0 rejected");
        boolean threw33 = false;
        try { new McntDefs.KeybindDef(0, "a:b", 1L, "c", 33, 0, 0, McntDefs.KEYTYPE_MOUSE); } catch (IllegalArgumentException e) { threw33 = true; }
        check(threw33, "mouse button 33 rejected");
        boolean threwType = false;
        try { new McntDefs.KeybindDef(0, "a:b", 1L, "c", 5, 0, 0, 2); } catch (IllegalArgumentException e) { threwType = true; }
        check(threwType, "keyType 2 rejected");

        // BlockFacts visual bits are strictly disjoint from BLOCK_SOLID_RENDER (24) and BLOCK_AIR (25).
        int vis = BlockFactsCodec.BLOCK_VISUAL_EMPTY | BlockFactsCodec.BLOCK_VISUAL_OUTLINE;
        int prev = BlockFactsCodec.BLOCK_SOLID_RENDER | BlockFactsCodec.BLOCK_AIR | BlockFactsCodec.BLOCK_CONNECT_EXCEPTION;
        check(BlockFactsCodec.BLOCK_VISUAL_EMPTY == (1 << 26), "BLOCK_VISUAL_EMPTY == 1<<26");
        check(BlockFactsCodec.BLOCK_VISUAL_OUTLINE == (1 << 27), "BLOCK_VISUAL_OUTLINE == 1<<27");
        check((vis & prev) == 0, "visual bits disjoint from existing bits");

        // Premultiplied alpha conversion.
        check(HudPhaseCodec.rgbaToPremultipliedArgb(0xFFFF_FFFF) == 0xFFFF_FFFF, "opaque white");
        check(HudPhaseCodec.rgbaToPremultipliedArgb(0xFF00_0000) == 0, "transparent");
        check(HudPhaseCodec.rgbaToPremultipliedArgb(0xFFFF_FF80) == 0x8080_8080, "half-alpha white premul");
        Mc264HudPhases.onGuiRenderStateReset();
    }

    private static void testPlayerOpenMenuTracker() {
        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        byte[] out = new byte[PlayerOpsCodec.PLAYER_OPEN_MENU_RESP_BYTES];

        // Unknown player with no vanilla menu returns closed (menuSeq = 0).
        check(ops.encodeTrackedOpenMenu(10, false, 0, 0, out, out.length) == 28, "initial closed len");
        check(PlayerOpsCodec.le16(out, 0) == 0 && PlayerOpsCodec.le32(out, 8) == 0, "initial closed seq=0");

        // Two players track independent vanilla menus, positions, gens, and menuSeqs.
        ops.recordVanillaMenuOpen(10, 3, true, -1, 12, 64, -8);
        ops.recordVanillaMenuOpen(20, 4, false, 0, 99, 99, 99);
        check(ops.encodeTrackedOpenMenu(10, true, 3, 0, out, out.length) == 28, "p10 open len");
        check(PlayerOpsCodec.le16(out, 0) == 3, "p10 vanilla+has_pos");
        check(PlayerOpsCodec.le16(out, 2) == 3, "p10 cid");
        check(PlayerOpsCodec.le32(out, 4) == 1, "p10 gen=1");
        check(PlayerOpsCodec.le32(out, 8) == 1, "p10 seq=1");
        check(PlayerOpsCodec.le32(out, 12) == -1 && PlayerOpsCodec.le32(out, 16) == 12
            && PlayerOpsCodec.le32(out, 20) == 64 && PlayerOpsCodec.le32(out, 24) == -8, "p10 pos");

        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, out, out.length) == 28, "p20 open len");
        check(PlayerOpsCodec.le16(out, 0) == PlayerOpsCodec.PLAYER_OPEN_MENU_FLAG_VANILLA_OPEN, "p20 no pos");
        check(PlayerOpsCodec.le32(out, 16) == 0 && PlayerOpsCodec.le32(out, 20) == 0, "p20 pos zeroed");

        // Closing p10 clears vanillaOpen and bumps menuSeq without affecting p20.
        ops.recordMenuClosed(10);
        check(ops.encodeTrackedOpenMenu(10, false, 0, 0, out, out.length) == 28, "p10 closed len");
        check(PlayerOpsCodec.le16(out, 0) == 0 && PlayerOpsCodec.le32(out, 8) == 2, "p10 closed seq=2");
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, out, out.length) == 28, "p20 still open");
        check(PlayerOpsCodec.le16(out, 0) == 1 && PlayerOpsCodec.le32(out, 8) == 1, "p20 seq untouched");

        // Re-opening p10 increments vanillaGen and menuSeq; untracked live container falls back cleanly.
        ops.recordVanillaMenuOpen(10, 3, true, 0, 1, 2, 3);
        check(ops.encodeTrackedOpenMenu(10, true, 3, 0, out, out.length) == 28, "p10 reopen len");
        check(PlayerOpsCodec.le32(out, 4) == 2 && PlayerOpsCodec.le32(out, 8) == 3, "p10 gen=2 seq=3");
        check(ops.encodeTrackedOpenMenu(10, true, 99, 1, out, out.length) == 28, "untracked cid len");
        check(PlayerOpsCodec.le16(out, 0) == 1 && PlayerOpsCodec.le16(out, 2) == 99
            && PlayerOpsCodec.le32(out, 12) == 1, "untracked cid fallback");

        // Closing a mod screen counts on once, and a late answer about an older screen changes nothing.
        int first = ops.recordScreenOpened(20);
        int second = ops.recordScreenOpened(20);
        check(first != 0 && second != 0 && first != second, "screen tokens differ");
        ops.onScreenClosed(20, first);
        ops.onScreenClosed(20, 0);
        ops.onScreenClosed(99, second);
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, out, out.length) == 28, "p20 after stale close len");
        check(PlayerOpsCodec.le32(out, 8) == 1, "stale screen close ignored");
        ops.onScreenClosed(20, second);
        ops.onScreenClosed(20, second);
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, out, out.length) == 28, "p20 after close len");
        check(PlayerOpsCodec.le16(out, 0) == 1 && PlayerOpsCodec.le32(out, 8) == 2, "screen close counts on once and keeps the container");

        // Expired screen-handshake encoding reports the next sequence without mutating OpenMenuEntry.
        int third = ops.recordScreenOpened(20);
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, true, out, out.length) == 28, "p20 expired preview len");
        check(PlayerOpsCodec.le32(out, 8) == 3, "expired screen preview bumps seq");
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, false, out, out.length) == 28, "p20 still unmutated len");
        check(PlayerOpsCodec.le32(out, 8) == 2, "expired screen preview is strictly read-only");
        ops.onScreenClosed(20, third);
        check(ops.encodeTrackedOpenMenu(20, true, 4, 0, false, out, out.length) == 28, "p20 after third close len");
        check(PlayerOpsCodec.le32(out, 8) == 3, "token preserved after read-only preview");

        long ownerHash = Xxh64.hash("extendeddrawers");
        ScreenFrame open = new ScreenFrame(true, second, 0xFEFF, -1, 0x1234_5678_9ABCL, ownerHash);
        byte[] openBytes = open.encode();
        check(openBytes.length == 36 && open.equals(ScreenFrame.decode(openBytes)), "MSC1 v2 open round-trips");
        ScreenFrame openZero = new ScreenFrame(true, second, 0, 0, 0L, 0L);
        check(openZero.equals(ScreenFrame.decode(openZero.encode())), "MSC1 v2 open screenId 0 round-trips");
        ScreenFrame closed = new ScreenFrame(false, second, 0, 0, 0L, 0L);
        check(closed.equals(ScreenFrame.decode(closed.encode())), "MSC1 v2 close round-trips");
        ScreenFrame hello = new ScreenFrame(false, 0, 0, 0, 0L, 0L);
        check(hello.equals(ScreenFrame.decode(hello.encode())), "MSC1 v2 hello round-trips");
        check(ScreenFrame.decode(null) == null && ScreenFrame.decode(new byte[36]) == null, "MSC1 needs its magic");
        byte[] legacyV1 = java.util.Arrays.copyOf(openBytes, 28);
        legacyV1[4] = 1;
        check(ScreenFrame.decode(legacyV1) == null, "MSC1 legacy 28B v1 frame rejected");
        check(ScreenFrame.decode(java.util.Arrays.copyOf(openBytes, 35)) == null, "MSC1 short frame rejected");
        check(ScreenFrame.decode(java.util.Arrays.copyOf(openBytes, 37)) == null, "MSC1 long frame rejected");
        check(ScreenFrame.decode(new ScreenFrame(true, 0, 5, 0, 0L, ownerHash).encode()) == null, "MSC1 open needs a token");
        for (int reserved : new int[] {0xFF00, 0xFF01, 0xFF02, 0xFFFF}) {
            check(ScreenFrame.decode(new ScreenFrame(true, second, reserved, 0, 0L, ownerHash).encode()) == null,
                "MSC1 reserved screenId " + reserved + " rejected");
        }
        check(ScreenFrame.decode(new ScreenFrame(false, second, 1, 0, 0L, 0L).encode()) == null, "MSC1 close screenId rejected");
        check(ScreenFrame.decode(new ScreenFrame(false, second, 0, 1, 0L, 0L).encode()) == null, "MSC1 close dim rejected");
        check(ScreenFrame.decode(new ScreenFrame(false, second, 0, 0, 1L, 0L).encode()) == null, "MSC1 close pos rejected");
        check(ScreenFrame.decode(new ScreenFrame(false, second, 0, 0, 0L, ownerHash).encode()) == null, "MSC1 close ownerModHash rejected");
        for (int at : new int[] {4, 5, 6, 14, 15}) {
            byte[] bad = open.encode();
            bad[at] = 3;
            check(ScreenFrame.decode(bad) == null, "MSC1 bad byte " + at + " rejected");
        }
        byte[] badV1 = open.encode();
        badV1[4] = 1;
        check(ScreenFrame.decode(badV1) == null, "MSC1 36B v1 version rejected");

        // SUB_SCREEN 32-byte command decoding and validation (including owner_mod_hash).
        byte[] subCmd = new byte[PlayerOpsCodec.SCREEN_CMD_BYTES];
        PlayerOpsCodec.putLe16(subCmd, 0, PlayerOpsCodec.SUB_SCREEN);
        PlayerOpsCodec.putLe16(subCmd, 2, 1);
        PlayerOpsCodec.putLe32(subCmd, 4, 70_008);
        PlayerOpsCodec.putLe16(subCmd, 8, 0x4501);
        PlayerOpsCodec.putLe32(subCmd, 12, -1);
        PlayerOpsCodec.putLe64(subCmd, 16, 0x1234_5678_9ABCL);
        PlayerOpsCodec.putLe64(subCmd, 24, ownerHash);
        check(new ScreenFrame(true, second, 0x4501, -1, 0x1234_5678_9ABCL, ownerHash)
            .equals(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 0, subCmd.length, second)), "SUB_SCREEN open decodes ownerModHash");
        check(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 0, 24, second) == null, "SUB_SCREEN 24B rejected");
        check(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 1, subCmd.length, second) == null, "SUB_SCREEN oob offset rejected");
        check(Mc264PlayerOps.decodeScreenCommand(2, subCmd, 0, subCmd.length, second) == null, "SUB_SCREEN bad flags rejected");
        check(Mc264PlayerOps.decodeScreenCommand(4, subCmd, 0, subCmd.length, second) == null, "SUB_SCREEN flag 4 rejected");
        check(new ScreenFrame(true, second, 0x4501, -1, 0x1234_5678_9ABCL, ownerHash)
            .equals(Mc264PlayerOps.decodeScreenCommand(
                PlayerOpsCodec.SCREEN_SUBFLAG_OPEN | PlayerOpsCodec.SCREEN_SUBFLAG_PREARMED,
                subCmd, 0, subCmd.length, second)), "SUB_SCREEN prearmed open decodes");
        PlayerOpsCodec.putLe16(subCmd, 10, 1);
        check(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 0, subCmd.length, second) == null, "SUB_SCREEN non-zero pad rejected");
        PlayerOpsCodec.putLe16(subCmd, 10, 0);
        PlayerOpsCodec.putLe16(subCmd, 8, 0xFF01);
        check(Mc264PlayerOps.decodeScreenCommand(1, subCmd, 0, subCmd.length, second) == null, "SUB_SCREEN 0xFF01 rejected");
        byte[] subClose = new byte[PlayerOpsCodec.SCREEN_CMD_BYTES];
        check(new ScreenFrame(false, 0, 0, 0, 0L, 0L)
            .equals(Mc264PlayerOps.decodeScreenCommand(0, subClose, 0, subClose.length, second)), "SUB_SCREEN close decodes");
        PlayerOpsCodec.putLe64(subClose, 24, ownerHash);
        check(Mc264PlayerOps.decodeScreenCommand(0, subClose, 0, subClose.length, 0) == null, "SUB_SCREEN close ownerModHash rejected");
        // Bytecode contract (avoids Mc264ScreenHooks.<clinit> on compile-only MARROW_MC264_CP).
        check(methodReferences("com/marrow/mc264/Mc264ScreenHooks.class", "isBlockedForServerScreen",
            "com/marrow/mc264/MarrowPackConsentScreen",
            "net/minecraft/client/gui/screens/DisconnectedScreen",
            "isProtectedScreen",
            "isAllowOverMenuScreen"), "isBlockedForServerScreen guards consent, disconnect, protected, and menu screens");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "applyServerScreen",
            "isBlockedForServerScreen", "hasParent"), "applyServerScreen checks blocked and parented screens");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "applyOpenScreen",
            "isBlockedForServerScreen"), "applyOpenScreen re-checks blocked screens");

        // #4122: return-carried virtual screen lifecycle, settle-once, FIFO pre-arm, and drop parity.
        check(!Mc264PlayerOps.shouldDropCarriedOnClose(false, false, false), "i4122: live player places back");
        check(!Mc264PlayerOps.shouldDropCarriedOnClose(true, true, false), "i4122: CHANGED_DIMENSION places back");
        check(Mc264PlayerOps.shouldDropCarriedOnClose(true, false, false), "i4122: removed player drops");
        check(Mc264PlayerOps.shouldDropCarriedOnClose(false, false, true), "i4122: disconnected player drops");
        check(Mc264PlayerOps.shouldDropCarriedOnClose(true, true, true), "i4122: disconnected CHANGED_DIMENSION drops");

        long ownerA = Xxh64.hash("mod_a");
        long ownerB = Xxh64.hash("mod_b");
        int plainTok = ops.recordScreenOpened(30);
        check(!ops.isReturnCarriedArmed(30), "i4122: plain open leaves returnCarried false");
        check(!ops.consumeScreenClosed(30, plainTok), "i4122: plain close does not settle");

        int rc1 = ops.armReturnCarriedScreen(30, false, ownerA);
        check(rc1 != 0 && ops.isReturnCarriedArmed(30) && ops.hasPendingPrearmedOpen(30), "i4122: remote arm sets pending");
        int rc2 = ops.armReturnCarriedScreen(30, false, ownerA);
        check(rc2 != rc1 && ops.consumePrearmedRemoteOpen(30) == 0, "i4122: superseded same-hook prearmed open skipped");
        check(ops.consumePrearmedRemoteOpen(30) == rc2 && !ops.hasPendingPrearmedOpen(30), "i4122: latest prearmed open keeps token");
        check(!ops.consumeScreenClosed(30, rc1), "i4122: stale token does not settle");
        check(!ops.consumeScreenClosed(30, 0), "i4122: zero token does not settle");
        check(!ops.disarmReturnCarriedForOwner(30, ownerB), "i4122: wrong owner does not disarm");
        check(ops.consumeScreenClosed(30, rc2), "i4122: matching token settles once");
        check(!ops.consumeScreenClosed(30, rc2) && !ops.isReturnCarriedArmed(30), "i4122: duplicate close does not double-settle");

        int rcAbort = ops.armReturnCarriedScreen(31, false, ownerA);
        check(rcAbort != 0 && ops.abortPrearmedRemoteScreen(31), "i4122: abort disarms prearmed remote");
        check(!ops.hasPendingPrearmedOpen(31) && !ops.isReturnCarriedArmed(31), "i4122: abort clears pending count");
        check(ops.consumePrearmedRemoteOpen(31) == 0, "i4122: aborted remote yields 0");

        int rcVan = ops.armReturnCarriedScreen(32, true, ownerA);
        ops.recordVanillaMenuOpen(32, 7, false, 0, 0, 0, 0);
        check(!ops.isReturnCarriedArmed(32) && !ops.consumeScreenClosed(32, rcVan), "i4122: vanilla open clears token and disarms");

        ops.armReturnCarriedScreen(33, true, ownerA);
        ops.armReturnCarriedScreen(34, true, ownerB);
        ops.settleAllReturnCarried(null, ownerA, false);
        check(!ops.isReturnCarriedArmed(33) && ops.isReturnCarriedArmed(34), "i4122: owner-filtered settleAll");
        ops.settleAllReturnCarried(null, 0L, false);
        check(!ops.isReturnCarriedArmed(34), "i4122: unfiltered settleAll");

        byte[] rcReq = new byte[com.marrow.hostcore.ServerPolicyCodec.SCREEN_RETURN_CARRIED_REQ_BYTES];
        byte[] rcOut = new byte[1];
        check(Mc264PlayerOps.hcScreenReturnCarried(null, rcReq, 15, rcOut, 1) == com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG, "i4122: short req rejected");
        check(Mc264PlayerOps.hcScreenReturnCarried(null, rcReq, 16, rcOut, 0) == com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL, "i4122: small out rejected");
        check(!Mc264PlayerOps.isValidScreenReturnCarriedReq(0, 0, 0L), "i4122: settle_player requires pid");
        check(Mc264PlayerOps.isValidScreenReturnCarriedReq(0, 5, ownerA), "i4122: settle_player accepts owner filter");
        check(!Mc264PlayerOps.isValidScreenReturnCarriedReq(1, 0, 0L), "i4122: arm_local requires pid");
        check(!Mc264PlayerOps.isValidScreenReturnCarriedReq(2, 0, 0L), "i4122: arm_remote requires pid");
        check(!Mc264PlayerOps.isValidScreenReturnCarriedReq(3, 5, 0L), "i4122: settle_all requires pid 0");
        check(Mc264PlayerOps.isValidScreenReturnCarriedReq(3, 0, ownerA), "i4122: settle_all accepts owner filter");
        check(!Mc264PlayerOps.isValidScreenReturnCarriedReq(4, 5, ownerA), "i4122: abort_remote requires owner 0");
        check(Mc264PlayerOps.isValidScreenReturnCarriedReq(4, 5, 0L), "i4122: abort_remote valid");
        check(!Mc264PlayerOps.isValidScreenReturnCarriedReq(99, 5, 0L), "i4122: unknown action rejected");
        PlayerOpsCodec.putLe32(rcReq, 0, com.marrow.hostcore.ServerPolicyCodec.SCREEN_RC_ACTION_ARM_LOCAL);
        PlayerOpsCodec.putLe32(rcReq, 4, 5);
        check(Mc264PlayerOps.hcScreenReturnCarried(null, rcReq, 16, rcOut, 1) == 1 && rcOut[0] == 0, "i4122: null adapter fails closed");

        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "returnCarriedFromMenu",
            "setCarried", "shouldDropCarriedOnClose", "CHANGED_DIMENSION", "hasDisconnected", "placeItemBackInInventory"),
            "i4122: returnCarriedFromMenu mirrors dropOrPlaceInInventory");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "settleInventoryMenuCarried",
            "inventoryMenu", "returnCarriedFromMenu", "broadcastChanges", "forceRepublishServerPlayerInventory"),
            "i4122: settleInventoryMenuCarried targets inventoryMenu and republishes");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "syncScreenOpenFlag",
            "suspendedForVanillaChild", "dispatchLocalServerScreenClosed"),
            "i4122: syncScreenOpenFlag dispatches singleplayer close and respects suspension");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "onInitMenu",
            "settleReturnCarried"), "i4122: onInitMenu settles opted-in inventoryMenu");

        // onWorldLoad clears all tracked entries; handleSyncCall rejects null server.
        ops.onWorldLoad();
        check(ops.encodeTrackedOpenMenu(10, false, 0, 0, out, out.length) == 28, "post worldLoad len");
        check(PlayerOpsCodec.le32(out, 8) == 0, "post worldLoad seq=0");
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_OPEN_MENU, new byte[4], 4, out, out.length) == -1,
            "null server rejected");
    }

    private static boolean methodReferences(String resource, String methodName, String... expected) {
        try (java.io.InputStream in = Mc264PillarKPwTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return false;
            }
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (!mm.methodName().equalsString(methodName)) {
                    continue;
                }
                mm.code().ifPresent(code -> {
                    for (java.lang.classfile.CodeElement el : code) {
                        if (el instanceof java.lang.classfile.instruction.TypeCheckInstruction tc) {
                            seen.add(tc.type().asInternalName());
                        } else if (el instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                            seen.add(inv.name().stringValue());
                        } else if (el instanceof java.lang.classfile.instruction.NewObjectInstruction no) {
                            seen.add(no.className().asInternalName());
                        } else if (el instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                            seen.add(fi.name().stringValue());
                        }
                    }
                });
            }
            for (String want : expected) {
                if (!seen.contains(want)) {
                    return false;
                }
            }
            return true;
        } catch (java.io.IOException e) {
            throw new AssertionError("Failed reading " + resource, e);
        }
    }

    private static void testPlayerSetGameMode() {
        check(PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE == 33, "SYNC_OP_PLAYER_SET_GAME_MODE == 33");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE), "in player sync op range");
        // GameType.<clinit> touches Component.translatable -> ExtraCodecs -> StringEscapeUtils (runtime CP).
        if (Mc264PillarKPwTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null) {
            check(Mc264PlayerOps.gameTypeForCode(0) == net.minecraft.world.level.GameType.SURVIVAL, "mode 0 -> SURVIVAL");
            check(Mc264PlayerOps.gameTypeForCode(1) == net.minecraft.world.level.GameType.CREATIVE, "mode 1 -> CREATIVE");
            check(Mc264PlayerOps.gameTypeForCode(2) == net.minecraft.world.level.GameType.ADVENTURE, "mode 2 -> ADVENTURE");
            check(Mc264PlayerOps.gameTypeForCode(3) == net.minecraft.world.level.GameType.SPECTATOR, "mode 3 -> SPECTATOR");
            check(net.minecraft.world.level.GameType.SURVIVAL.getId() == 0, "SURVIVAL id 0");
            check(net.minecraft.world.level.GameType.CREATIVE.getId() == 1, "CREATIVE id 1");
            check(net.minecraft.world.level.GameType.ADVENTURE.getId() == 2, "ADVENTURE id 2");
            check(net.minecraft.world.level.GameType.SPECTATOR.getId() == 3, "SPECTATOR id 3");
            check(!Mc264PlayerOps.applyPlayerSetGameMode(null, net.minecraft.world.level.GameType.ADVENTURE),
                "applyPlayerSetGameMode rejects null player");
        }
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 4, 5, 127, 255, Integer.MAX_VALUE }) {
            check(Mc264PlayerOps.gameTypeForCode(bad) == null, "invalid mode rejected: " + bad);
        }

        byte[] req = new byte[PlayerOpsCodec.PLAYER_SET_GAME_MODE_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, 42);
        req[4] = 2;
        byte[] out = new byte[4];
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, null, 5, out, 1) == -1, "null in rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 4, out, 1) == -1, "short inLen rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, new byte[6], 6, out, 1) == -1, "long inLen rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, new byte[4], 5, out, 1) == -1, "short backing in rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 5, null, 1) == -1, "null out rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 5, out, 0) == -1, "zero outCap rejected");
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 5, new byte[0], 1) == -1, "empty out rejected");

        out[0] = 9;
        check(Mc264PlayerOps.syncPlayerSetGameMode(null, null, req, 5, out, 1) == 1, "null server returns 1B");
        check(out[0] == 0, "null server returns false");

        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_SET_GAME_MODE, req, 5, out, 1) == -1,
            "handleSyncCall rejects null server");

        check(!Mc264PlayerOps.applyPlayerSetGameMode(null, null),
            "applyPlayerSetGameMode rejects null player and mode");

        // Bytecode contract against Mc264PlayerOps and real Minecraft 26.4.1 ServerPlayer.
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "handleSyncCall",
            "isSameThread", "syncPlayerSetGameMode"),
            "handleSyncCall routes SYNC_OP_PLAYER_SET_GAME_MODE on server thread");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerSetGameMode",
            "isSameThread", "isServerStoppingOrStopped", "isInChunkGen",
            "gameTypeForCode", "applyPlayerSetGameMode", "publishServerPlayerVitals"),
            "syncPlayerSetGameMode enforces thread, stop, chunkgen guards and republishes vitals");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "gameTypeForCode",
            "SURVIVAL", "CREATIVE", "ADVENTURE", "SPECTATOR"),
            "gameTypeForCode maps all four GameType constants");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "applyPlayerSetGameMode",
            "isRemoved", "connection", "isSyntheticPlayer", "getGameModeForPlayer", "setGameMode"),
            "applyPlayerSetGameMode checks removed/synthetic/current mode and calls ServerPlayer.setGameMode");
        check(hasMethod("net/minecraft/server/level/ServerPlayer.class", "setGameMode",
            "(Lnet/minecraft/world/level/GameType;)Z"),
            "26.4.1 ServerPlayer.setGameMode(GameType)Z present");
        check(hasMethod("net/minecraft/server/level/ServerPlayerGameMode.class", "getGameModeForPlayer",
            "()Lnet/minecraft/world/level/GameType;"),
            "26.4.1 ServerPlayerGameMode.getGameModeForPlayer()GameType present");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "publishServerPlayerVitals",
            "isSyntheticPlayer", "isEntityMirrorActive", "publishPlayerVitals"),
            "publishServerPlayerVitals guards synthetic/mirror-active and delegates to publishPlayerVitals");
    }

    private static void testPlayerUseBlock() {
        check(PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK == 35, "SYNC_OP_PLAYER_USE_BLOCK == 35");
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_REQ_BYTES == 21, "PLAYER_USE_BLOCK_REQ_BYTES == 21");
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_RESP_BYTES == 1, "PLAYER_USE_BLOCK_RESP_BYTES == 1");
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH == 4, "PLAYER_USE_BLOCK_MAX_DEPTH == 4");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK), "in player sync op range");

        // Direction.<clinit> loads commons-lang3 (absent on the 18-jar compile-only CP).
        if (Mc264PillarKPwTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null) {
            net.minecraft.core.Direction[] expected = {
                net.minecraft.core.Direction.DOWN,
                net.minecraft.core.Direction.UP,
                net.minecraft.core.Direction.NORTH,
                net.minecraft.core.Direction.SOUTH,
                net.minecraft.core.Direction.WEST,
                net.minecraft.core.Direction.EAST,
            };
            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(-12, 64, 105);
            for (int f = 0; f < expected.length; f++) {
                net.minecraft.core.Direction d = Mc264PlayerOps.directionForFace(f);
                check(d == expected[f], "face " + f + " -> " + expected[f]);
                check(d.get3DDataValue() == f, "3D data value " + f);
                net.minecraft.world.phys.BlockHitResult hit = Mc264PlayerOps.faceCenterHit(pos, d);
                check(hit.getType() == net.minecraft.world.phys.HitResult.Type.BLOCK, "hit type BLOCK " + f);
                check(hit.getDirection() == d, "hit dir " + f);
                check(hit.getBlockPos().equals(pos), "hit pos " + f);
                check(!hit.isInside(), "hit not inside " + f);
                net.minecraft.world.phys.Vec3 loc = hit.getLocation();
                check(loc.x == pos.getX() + 0.5d + d.getStepX() * 0.5d, "hit x " + f);
                check(loc.y == pos.getY() + 0.5d + d.getStepY() * 0.5d, "hit y " + f);
                check(loc.z == pos.getZ() + 0.5d + d.getStepZ() * 0.5d, "hit z " + f);
            }
            check(!Mc264PlayerOps.applyPlayerUseBlock(null, null, null, null, pos, net.minecraft.core.Direction.UP),
                "applyPlayerUseBlock rejects null player/level");
        }
        for (int bad : new int[] { Integer.MIN_VALUE, -1, 6, 7, 127, 255, Integer.MAX_VALUE }) {
            check(Mc264PlayerOps.directionForFace(bad) == null, "invalid face rejected: " + bad);
        }

        byte[] req = new byte[PlayerOpsCodec.PLAYER_USE_BLOCK_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, 42);
        PlayerOpsCodec.putLe32(req, 4, -1);
        PlayerOpsCodec.putLe32(req, 8, -12);
        PlayerOpsCodec.putLe32(req, 12, 64);
        PlayerOpsCodec.putLe32(req, 16, 105);
        req[20] = 2;
        byte[] out = new byte[4];
        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, null, 21, out, 1) == -1, "null in rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 20, out, 1) == -1, "short inLen rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, new byte[23], 23, out, 1) == -1, "long inLen rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, new byte[20], 21, out, 1) == -1, "short backing in rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 21, null, 1) == -1, "null out rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 21, out, 0) == -1, "zero outCap rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 21, new byte[0], 1) == -1, "empty out rejected");

        out[0] = 9;
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req, 21, out, 1) == 1, "null server returns 1B");
        check(out[0] == 0, "null server returns false");
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK, req, 21, out, 1) == -1,
            "handleSyncCall rejects null server");
        check(!Mc264PlayerOps.applyPlayerUseBlock(null, ops, null, null, null, null),
            "applyPlayerUseBlock rejects all-null args");
        check(!Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, null),
            "runGuardedPlayerUseBlock rejects null action");

        // Bounded re-entrancy guard (depth 4) + pendingUseItemOn save/restore + exception safety.
        int[] entered = new int[1];
        int[] maxSeen = new int[1];
        boolean[] overflowBlocked = new boolean[1];
        java.util.function.BooleanSupplier[] rec = new java.util.function.BooleanSupplier[1];
        rec[0] = () -> {
            entered[0]++;
            int d = Mc264PlayerOps.localUseBlockDepth();
            if (d > maxSeen[0]) {
                maxSeen[0] = d;
            }
            ops.beginUseItemOn(100 + d, d, d, 64, d);
            boolean inner = Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, rec[0]);
            if (d == PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH) {
                overflowBlocked[0] = !inner;
            }
            ops.endUseItemOn();
            return true;
        };
        ops.beginUseItemOn(7, 0, 1, 64, 2);
        check(Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, rec[0]), "outer guarded call succeeds");
        check(entered[0] == PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH, "entered exactly MAX_DEPTH times");
        check(maxSeen[0] == PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH, "max depth == MAX_DEPTH");
        check(overflowBlocked[0], "5th nested call returns false without entering");
        check(Mc264PlayerOps.localUseBlockDepth() == 0, "depth restored to 0");
        check(ops.hasPendingUseItemOn(7, 0, 1, 64, 2), "outer pendingUseItemOn restored after nested endUseItemOn");

        // Sibling call succeeds after return, and thrown exception still restores depth and hint.
        check(Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, () -> true), "sibling call succeeds");
        boolean threw = false;
        try {
            Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, () -> {
                ops.beginUseItemOn(99, 1, 9, 9, 9);
                throw new IllegalStateException("boom");
            });
        } catch (IllegalStateException expectedEx) {
            threw = true;
        }
        check(threw, "exception propagates");
        check(Mc264PlayerOps.localUseBlockDepth() == 0, "depth restored after exception");
        check(ops.hasPendingUseItemOn(7, 0, 1, 64, 2), "outer pendingUseItemOn restored after exception");
        ops.endUseItemOn();
        check(!ops.isPendingUseItemOnValid(), "pendingUseItemOn cleared");
        check(Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, () -> {
            ops.beginUseItemOn(8, 0, 3, 4, 5);
            return true;
        }), "guarded call with no outer hint succeeds");
        check(!ops.isPendingUseItemOnValid(), "no outer hint stays cleared after return");

        // Bytecode contract against Mc264PlayerOps and real Minecraft 26.4.1 classes.
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "handleSyncCall",
            "isSameThread", "syncPlayerUseBlock"),
            "handleSyncCall routes SYNC_OP_PLAYER_USE_BLOCK on server thread");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerUseBlock",
            "isSameThread", "isServerStoppingOrStopped", "isInChunkGen",
            "directionForFace", "levelForDim", "applyPlayerUseBlock"),
            "syncPlayerUseBlock enforces thread, stop, chunkgen, face, and dim guards");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "directionForFace",
            "DOWN", "UP", "NORTH", "SOUTH", "WEST", "EAST"),
            "directionForFace maps all six Direction constants");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "applyPlayerUseBlock",
            "isRemoved", "isAlive", "connection", "hasDisconnected", "isSyntheticPlayer",
            "level", "isInWorldBounds", "getWorldBorder", "isWithinBounds", "hasChunk",
            "mayInteract", "isWithinBlockInteractionRange", "isSpectator",
            "net/minecraft/world/level/block/Portal", "getMenuProvider", "runGuardedPlayerUseBlock"),
            "applyPlayerUseBlock enforces all player, dim, bounds, border, chunk, reach, spectator, and guard checks");
        check(hasMethod("net/minecraft/server/level/ServerPlayerGameMode.class", "useItemOn",
            "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;)Lnet/minecraft/world/InteractionResult;"),
            "26.4.1 ServerPlayerGameMode.useItemOn descriptor present");
        check(hasMethod("net/minecraft/world/entity/player/Player.class", "isWithinBlockInteractionRange",
            "(Lnet/minecraft/core/BlockPos;D)Z"),
            "26.4.1 Player.isWithinBlockInteractionRange(BlockPos, double)Z present");
        check(hasMethod("net/minecraft/server/level/ServerLevel.class", "mayInteract",
            "(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/core/BlockPos;)Z"),
            "26.4.1 ServerLevel.mayInteract(Entity, BlockPos)Z present");
        check(hasMethod("net/minecraft/server/level/ServerPlayer.class", "hasDisconnected", "()Z"),
            "26.4.1 ServerPlayer.hasDisconnected()Z present");
        check(hasMethod("net/minecraft/world/InteractionResult.class", "consumesAction", "()Z"),
            "26.4.1 InteractionResult.consumesAction()Z present");
        check(hasMethod("net/minecraft/world/level/Level.class", "isInWorldBounds",
            "(Lnet/minecraft/core/BlockPos;)Z"),
            "26.4.1 Level.isInWorldBounds(BlockPos)Z present");
        check(hasMethod("net/minecraft/world/level/border/WorldBorder.class", "isWithinBounds",
            "(Lnet/minecraft/core/BlockPos;)Z"),
            "26.4.1 WorldBorder.isWithinBounds(BlockPos)Z present");
    }

    private static void testPlayerRespawn() {
        check(PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN == 36, "SYNC_OP_PLAYER_RESPAWN == 36");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN), "respawn in player sync op range");

        byte[] req = new byte[PlayerOpsCodec.PLAYER_RESPAWN_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, 42);
        byte[] out = new byte[PlayerOpsCodec.PLAYER_RESPAWN_RESP_BYTES];
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, null, 4, out, 25) == -1, "respawn null in rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 3, out, 25) == -1, "respawn short inLen rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, new byte[5], 5, out, 25) == -1, "respawn long inLen rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, new byte[3], 4, out, 25) == -1, "respawn short backing in rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 4, null, 25) == -1, "respawn null out rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 4, out, 24) == -1, "respawn short outCap rejected");
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 4, new byte[24], 25) == -1, "respawn short backing out rejected");

        out[0] = 0x77;
        check(Mc264PlayerOps.syncPlayerRespawn(null, null, req, 4, out, 25) == 0, "respawn null server returns 0");
        check(out[0] == 0x77, "respawn null server leaves out untouched");

        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_RESPAWN, req, 4, out, 25) == -1,
            "handleSyncCall rejects null server for respawn");

        check(Mc264PlayerOps.encodePlayerRespawnConfig(null, out, 25) == 0, "null RespawnConfig returns 0");
        check(Mc264PlayerOps.encodePlayerRespawnConfig(null, null, 25) == 0, "null RespawnConfig and out returns 0");

        // Level.<clinit> touches ExtraCodecs (StringEscapeUtils) and BuiltInRegistries (requires Bootstrap + slf4j).
        if (Mc264PillarKPwTest.class.getClassLoader().getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null
            && Mc264PillarKPwTest.class.getClassLoader().getResource("org/slf4j/LoggerFactory.class") != null) {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            // Direct encoding against real Minecraft 26.4.1 RespawnConfig / RespawnData / Level keys.
            net.minecraft.world.level.storage.LevelData.RespawnData rdNether =
                net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.NETHER,
                    new net.minecraft.core.BlockPos(10, 64, -20),
                    90.5f,
                    -15.25f
                );
            net.minecraft.server.level.ServerPlayer.RespawnConfig cfgNether =
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(rdNether, true);
            check(Mc264PlayerOps.encodePlayerRespawnConfig(cfgNether, out, 25) == 25, "encode nether respawn");
            check(PlayerOpsCodec.le32(out, 0) == -1, "nether dim == -1");
            check(PlayerOpsCodec.le32(out, 4) == 10, "respawn x == 10");
            check(PlayerOpsCodec.le32(out, 8) == 64, "respawn y == 64");
            check(PlayerOpsCodec.le32(out, 12) == -20, "respawn z == -20");
            check(Float.intBitsToFloat(PlayerOpsCodec.le32(out, 16)) == 90.5f, "respawn yaw == 90.5");
            check(Float.intBitsToFloat(PlayerOpsCodec.le32(out, 20)) == -15.25f, "respawn pitch == -15.25");
            check(out[24] == 1, "respawn forced == 1");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(cfgNether, out, 24) == 0, "encode short outCap returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(cfgNether, out, 64) == 25, "encode clamps outCap to out.length");

            net.minecraft.world.level.storage.LevelData.RespawnData rdOw =
                net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.OVERWORLD,
                    new net.minecraft.core.BlockPos(-5, 70, 12),
                    0.0f,
                    0.0f
                );
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(rdOw, false), out, 25) == 25,
                "encode overworld respawn");
            check(PlayerOpsCodec.le32(out, 0) == 0, "overworld dim == 0");
            check(out[24] == 0, "respawn forced == 0");

            net.minecraft.world.level.storage.LevelData.RespawnData rdEnd =
                net.minecraft.world.level.storage.LevelData.RespawnData.of(
                    net.minecraft.world.level.Level.END,
                    new net.minecraft.core.BlockPos(0, 50, 0),
                    180.0f,
                    45.0f
                );
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(rdEnd, true), out, 25) == 25,
                "encode end respawn");
            check(PlayerOpsCodec.le32(out, 0) == 1, "end dim == 1");

            // Null nested fields and non-finite angles return 0 (no silent Overworld fallback).
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(null, false), out, 25) == 0,
                "null respawnData returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(null, 0f, 0f), false), out, 25) == 0,
                "null globalPos returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(
                        new net.minecraft.core.GlobalPos(null, new net.minecraft.core.BlockPos(1, 2, 3)), 0f, 0f),
                    false), out, 25) == 0,
                "null dimension returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(
                        new net.minecraft.core.GlobalPos(net.minecraft.world.level.Level.OVERWORLD, null), 0f, 0f),
                    false), out, 25) == 0,
                "null pos returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(
                        net.minecraft.core.GlobalPos.of(net.minecraft.world.level.Level.OVERWORLD,
                            new net.minecraft.core.BlockPos(1, 2, 3)), Float.NaN, 0f),
                    false), out, 25) == 0,
                "NaN yaw returns 0");
            check(Mc264PlayerOps.encodePlayerRespawnConfig(
                new net.minecraft.server.level.ServerPlayer.RespawnConfig(
                    new net.minecraft.world.level.storage.LevelData.RespawnData(
                        net.minecraft.core.GlobalPos.of(net.minecraft.world.level.Level.OVERWORLD,
                            new net.minecraft.core.BlockPos(1, 2, 3)), 0f, Float.POSITIVE_INFINITY),
                    false), out, 25) == 0,
                "Inf pitch returns 0");

            // #1564: live-object round-trip against real 26.4.1 ServerPlayer.setRespawnPosition(cfg, false) + encodePlayerRespawnConfig.
            try {
                Class<?> uc = Class.forName("sun.misc.Unsafe");
                java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
                uf.setAccessible(true);
                Object unsafe = uf.get(null);
                java.lang.reflect.Method alloc = uc.getMethod("allocateInstance", Class.class);
                net.minecraft.server.level.ServerPlayer sp =
                    (net.minecraft.server.level.ServerPlayer) alloc.invoke(unsafe, net.minecraft.server.level.ServerPlayer.class);
                net.minecraft.world.level.storage.LevelData.RespawnData rdEndSet =
                    net.minecraft.world.level.storage.LevelData.RespawnData.of(
                        net.minecraft.world.level.Level.END,
                        new net.minecraft.core.BlockPos(100, 64, -200),
                        45.5f,
                        -10.0f
                    );
                sp.setRespawnPosition(new net.minecraft.server.level.ServerPlayer.RespawnConfig(rdEndSet, true), false);
                check(sp.getRespawnConfig() != null && sp.getRespawnConfig().forced(), "i1564/bs: set forced End respawn");
                check(Mc264PlayerOps.encodePlayerRespawnConfig(sp.getRespawnConfig(), out, 25) == 25, "i1564/bs: encode round-trip");
                check(PlayerOpsCodec.le32(out, 0) == 1 && PlayerOpsCodec.le32(out, 4) == 100
                    && PlayerOpsCodec.le32(out, 8) == 64 && PlayerOpsCodec.le32(out, 12) == -200
                    && Float.intBitsToFloat(PlayerOpsCodec.le32(out, 16)) == 45.5f
                    && Float.intBitsToFloat(PlayerOpsCodec.le32(out, 20)) == -10.0f
                    && out[24] == 1, "i1564/bs: round-trip fields exact");
                sp.setRespawnPosition(null, false);
                check(sp.getRespawnConfig() == null, "i1564/bs: clear sets null");
            } catch (ReflectiveOperationException roe) {
                throw new AssertionError("i1564/bs failed", roe);
            }
        }

        // #1564: WorldWrite.player_set_respawn wire validation, routing, and bytecode contract.
        {
            final int setOp = com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_PLAYER_SET_RESPAWN;
            check(com.marrow.hostcore.ServerPolicyCodec.isServerPolicySyncOp(setOp), "i1564: in ServerPolicyCodec range");
            byte[] clr = new byte[5];
            PlayerOpsCodec.putLe32(clr, 0, 42);
            clr[4] = 0;
            byte[] set = new byte[30];
            PlayerOpsCodec.putLe32(set, 0, 42);
            set[4] = 1;
            PlayerOpsCodec.putLe32(set, 5, 1);
            PlayerOpsCodec.putLe32(set, 9, 100);
            PlayerOpsCodec.putLe32(set, 13, 64);
            PlayerOpsCodec.putLe32(set, 17, -200);
            PlayerOpsCodec.putLe32(set, 21, Float.floatToRawIntBits(45.5f));
            PlayerOpsCodec.putLe32(set, 25, Float.floatToRawIntBits(-10.0f));
            set[29] = 1;
            byte[] sOut = new byte[1];
            final int badArg = com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG;
            final int tooSmall = com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL;
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, clr, 5, null, 1) == tooSmall, "i1564: null out");
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, clr, 5, sOut, 0) == tooSmall, "i1564: small out");
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, null, 5, sOut, 1) == badArg, "i1564: null in");
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, clr, 4, sOut, 1) == badArg, "i1564: len 4");
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, set, 29, sOut, 1) == badArg, "i1564: len 29");
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, new byte[31], 31, sOut, 1) == badArg, "i1564: len 31");
            byte[] bad = clr.clone();
            bad[4] = 1;
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, bad, 5, sOut, 1) == badArg, "i1564: present=1 with len 5");
            bad[4] = 2;
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, bad, 5, sOut, 1) == badArg, "i1564: present=2");
            byte[] badSet = set.clone();
            badSet[4] = 0;
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, badSet, 30, sOut, 1) == badArg, "i1564: present=0 with len 30");
            badSet = set.clone();
            badSet[29] = 2;
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, badSet, 30, sOut, 1) == badArg, "i1564: forced=2");
            badSet = set.clone();
            PlayerOpsCodec.putLe32(badSet, 21, Float.floatToRawIntBits(Float.NaN));
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, badSet, 30, sOut, 1) == badArg, "i1564: NaN yaw");
            badSet = set.clone();
            PlayerOpsCodec.putLe32(badSet, 25, Float.floatToRawIntBits(Float.NEGATIVE_INFINITY));
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, badSet, 30, sOut, 1) == badArg, "i1564: -Inf pitch");
            sOut[0] = 9;
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, clr, 5, sOut, 1) == 1 && sOut[0] == 0, "i1564: null ad clear -> false");
            sOut[0] = 9;
            check(Mc264ServerPolicy.handleSyncCall(null, setOp, set, 30, sOut, 1) == 1 && sOut[0] == 0, "i1564: null ad set -> false");

            check(methodReferences("com/marrow/mc264/Mc264ServerPolicy.class", "handleSyncCall", "syncPlayerSetRespawn"),
                "i1564: Mc264ServerPolicy routes to syncPlayerSetRespawn");
            check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerSetRespawn",
                "isSameThread", "isServerStoppingOrStopped", "getPlayerList", "findPlayerByMcId",
                "isEligibleMovementCheckPlayer", "levelForDim", "isInValidBounds", "setRespawnPosition"),
                "i1564: syncPlayerSetRespawn enforces all guards");
            for (String forbidden : new String[] {
                "findRespawnPositionAndUseSpawnBlock", "findRespawnAndUseSpawnBlock",
                "getChunk", "getChunkNow", "getBlockState", "sendSystemMessage"
            }) {
                check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerSetRespawn", forbidden),
                    "i1564: syncPlayerSetRespawn must not call " + forbidden);
            }
            check(hasMethod("net/minecraft/server/level/ServerPlayer.class", "setRespawnPosition",
                "(Lnet/minecraft/server/level/ServerPlayer$RespawnConfig;Z)V"),
                "i1564: 26.4.1 ServerPlayer.setRespawnPosition present");
        }

        // Bytecode contract against Mc264PlayerOps and real Minecraft 26.4.1 classes (no chunk loading).
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "handleSyncCall",
            "isSameThread", "syncPlayerRespawn"),
            "handleSyncCall routes SYNC_OP_PLAYER_RESPAWN on server thread");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerRespawn",
            "isSameThread", "isServerStoppingOrStopped", "getPlayerList", "findPlayerByMcId",
            "isRemoved", "isSyntheticPlayer", "getRespawnConfig", "respawnData", "globalPos",
            "dimension", "identifier", "getLevel", "encodePlayerRespawnConfig"),
            "syncPlayerRespawn enforces thread/stop/player/dimension guards");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "encodePlayerRespawnConfig",
            "respawnData", "globalPos", "dimension", "identifier", "pos", "yaw", "pitch",
            "isFinite", "dimensionId", "forced", "encodePlayerRespawn"),
            "encodePlayerRespawnConfig reads all RespawnConfig fields");
        for (String forbidden : new String[] {
            "findRespawnPositionAndUseSpawnBlock", "findRespawnAndUseSpawnBlock",
            "getChunk", "getChunkNow", "getBlockState"
        }) {
            check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerRespawn", forbidden),
                "syncPlayerRespawn must not call " + forbidden);
            check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "encodePlayerRespawnConfig", forbidden),
                "encodePlayerRespawnConfig must not call " + forbidden);
        }
        check(hasMethod("net/minecraft/server/level/ServerPlayer.class", "getRespawnConfig",
            "()Lnet/minecraft/server/level/ServerPlayer$RespawnConfig;"),
            "26.4.1 ServerPlayer.getRespawnConfig present");
        check(hasMethod("net/minecraft/server/level/ServerPlayer$RespawnConfig.class", "respawnData",
            "()Lnet/minecraft/world/level/storage/LevelData$RespawnData;"),
            "26.4.1 RespawnConfig.respawnData present");
        check(hasMethod("net/minecraft/server/level/ServerPlayer$RespawnConfig.class", "forced", "()Z"),
            "26.4.1 RespawnConfig.forced present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "globalPos",
            "()Lnet/minecraft/core/GlobalPos;"),
            "26.4.1 RespawnData.globalPos present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "dimension",
            "()Lnet/minecraft/resources/ResourceKey;"),
            "26.4.1 RespawnData.dimension present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "pos",
            "()Lnet/minecraft/core/BlockPos;"),
            "26.4.1 RespawnData.pos present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "yaw", "()F"),
            "26.4.1 RespawnData.yaw present");
        check(hasMethod("net/minecraft/world/level/storage/LevelData$RespawnData.class", "pitch", "()F"),
            "26.4.1 RespawnData.pitch present");
        check(hasMethod("net/minecraft/server/MinecraftServer.class", "getLevel",
            "(Lnet/minecraft/resources/ResourceKey;)Lnet/minecraft/server/level/ServerLevel;"),
            "26.4.1 MinecraftServer.getLevel present");
    }

    private static boolean hasMethod(String resource, String methodName, String descriptor) {
        try (java.io.InputStream in = Mc264PillarKPwTest.class.getClassLoader().getResourceAsStream(resource)) {
            if (in == null) {
                return false;
            }
            java.lang.classfile.ClassModel cm = java.lang.classfile.ClassFile.of().parse(in.readAllBytes());
            for (java.lang.classfile.MethodModel mm : cm.methods()) {
                if (mm.methodName().equalsString(methodName) && mm.methodType().equalsString(descriptor)) {
                    return true;
                }
            }
            return false;
        } catch (java.io.IOException e) {
            throw new AssertionError("Failed reading " + resource, e);
        }
    }

    private static String nestedArrayJson(int depth) {
        return "[".repeat(depth) + "\"x\"" + "]".repeat(depth);
    }

    private static String flatArrayJson(int elems) {
        StringBuilder sb = new StringBuilder(elems * 3 + 2);
        sb.append('[');
        for (int i = 0; i < elems; i++) {
            if (i > 0) sb.append(',');
            sb.append("\"\"");
        }
        sb.append(']');
        return sb.toString();
    }

    private static boolean hasDiagCode(com.marrow.hostcore.HostDiagRing diag, String code) {
        for (var e : diag.snapshot()) {
            if (code.equals(e.code())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasClientJsonBootstrapDeps() {
        try {
            Class.forName("com.mojang.logging.LogUtils");
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("io.netty.handler.codec.DecoderException");
            Class.forName("org.apache.commons.lang3.StringEscapeUtils");
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    private static void testClientJsonMessages() {
        // Depth pre-scan handles extreme nesting without StackOverflowError and ignores brackets in strings.
        check(Mc264PlayerOps.withinJsonNestingDepth(nestedArrayJson(16), 16), "depth pre-scan allows 16");
        check(Mc264PlayerOps.withinJsonNestingDepth("[".repeat(17) + "]".repeat(17), 16), "depth pre-scan allows 17 open");
        check(!Mc264PlayerOps.withinJsonNestingDepth("[".repeat(18) + "]".repeat(18), 16), "depth pre-scan rejects 18 open");
        check(!Mc264PlayerOps.withinJsonNestingDepth("[".repeat(2048) + "]".repeat(2048), 16), "depth pre-scan rejects 2048");
        check(Mc264PlayerOps.withinJsonNestingDepth("{\"text\":\"\\\"\\\\\\\\" + "[".repeat(64) + "\"}", 16),
            "depth pre-scan ignores brackets inside escaped strings");
        check(!Mc264PlayerOps.withinJsonNestingDepth(null, 16), "depth pre-scan rejects null");

        // Server path still rejects ALL click_event/clickEvent and enforces depth/node bounds.
        String calc = "{\"text\":\"42\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"42\"}}";
        check(!Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(calc), 0),
            "server rejects copy_to_clipboard");
        check(!Mc264PlayerOps.isSafeJsonComponent(
            net.minecraft.util.StrictJsonParser.parse("{\"text\":\"42\",\"clickEvent\":{\"action\":\"copy_to_clipboard\",\"value\":\"42\"}}"), 0),
            "server rejects legacy clickEvent");
        check(Mc264PlayerOps.isSafeJsonComponent(
            net.minecraft.util.StrictJsonParser.parse("{\"text\":\"ok\",\"color\":\"green\"}"), 0),
            "server allows plain styled component");
        check(Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(nestedArrayJson(16)), 0),
            "server allows depth 16");
        check(!Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(nestedArrayJson(17)), 0),
            "server rejects depth 17");
        check(Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(flatArrayJson(255)), 0),
            "server allows 256 nodes");
        check(!Mc264PlayerOps.isSafeJsonComponent(net.minecraft.util.StrictJsonParser.parse(flatArrayJson(256)), 0),
            "server rejects 257 nodes");

        // Client pre-codec JSON validator (runs on compile-only CP in CI).
        String[] allowed = {
            calc,
            "\"hello\"",
            "[\"a\",{\"text\":\"b\"}]",
            "{\"type\":\"translatable\",\"translate\":\"calc.res\",\"fallback\":\"= %s\",\"with\":[\"x\",1,true,{\"text\":\"y\"}]}",
            "{\"translate\":\"k\",\"with\":[]}",
            "{\"type\":\"keybind\",\"keybind\":\"key.jump\"}",
            "{\"text\":\"s\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/calc 2+2\"}}",
            "{\"text\":\"p\",\"click_event\":{\"action\":\"change_page\",\"page\":1}}",
            "{\"text\":\"p\",\"click_event\":{\"action\":\"change_page\",\"page\":2147483647}}",
            "{\"text\":\"u\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://marrowmc.com/docs\"}}",
            "{\"text\":\"u\",\"click_event\":{\"action\":\"open_url\",\"url\":\"http://example.com:8080/a?b=1#c\"}}",
            "{\"text\":\"h\",\"hover_event\":{\"action\":\"show_text\",\"value\":{\"text\":\"tip\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\"}}}}",
            "{\"text\":\"e\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:pig\",\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"name\":\"Pig\"}}",
            "{\"text\":\"e\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:pig\",\"uuid\":[0,0,0,1]}}",
            "{\"text\":\"i\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond\",\"count\":2,\"components\":{\"minecraft:custom_data\":{\"score\":1}}}}",
            nestedArrayJson(16),
            flatArrayJson(255),
        };
        for (String ok : allowed) {
            check(Mc264PlayerOps.isSafeClientJsonComponent(net.minecraft.util.StrictJsonParser.parse(ok)),
                "client JSON allowed: " + ok);
        }

        String[] rejected = {
            "null",
            "42",
            "true",
            "[]",
            "{}",
            "{\"color\":\"red\"}",
            "{\"text\":42}",
            "{\"text\":\"a\",\"extra\":[]}",
            "{\"type\":\"text\",\"translate\":\"k\"}",
            "{\"translate\":\"k\",\"with\":[null]}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op evil\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"show_dialog\",\"dialog\":\"minecraft:notice\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"custom\",\"id\":\"minecraft:test\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\",\"extra\":\"2\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"suggest_command\",\"value\":\"/hi\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/a\\nb\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/a\\u00a7cb\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":0}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":-1}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":1.5}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":1e2}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"change_page\",\"page\":2147483648}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"file:///etc/passwd\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"javascript:alert(1)\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"mailto:dev@example.com\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://user@example.com\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://example.com\\\\x\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"http://:80\"}}",
            "{\"text\":\"x\",\"clickEvent\":{\"action\":\"copy_to_clipboard\",\"value\":\"1\"}}",
            "{\"text\":\"x\",\"hoverEvent\":{\"action\":\"show_text\",\"value\":\"hi\"}}",
            "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_text\",\"contents\":\"hi\"}}",
            "{\"text\":\"x\",\"\\u0063lick_event\":{\"action\":\"\\u0072un_command\",\"command\":\"/op\"}}",
            "{\"text\":\"a\",\"extra\":[{\"text\":\"b\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}]}",
            "[\"a\",{\"text\":\"b\",\"click_event\":{\"action\":\"open_file\",\"path\":\"x\"}}]",
            "{\"translate\":\"%s\",\"with\":[{\"text\":\"b\",\"click_event\":{\"action\":\"custom\",\"id\":\"a:b\"}}]}",
            "{\"text\":\"a\",\"hover_event\":{\"action\":\"show_text\",\"value\":{\"text\":\"b\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}}}",
            "{\"text\":\"a\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:pig\",\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"name\":{\"text\":\"b\",\"click_event\":{\"action\":\"show_dialog\",\"dialog\":\"a:b\"}}}}",
            "{\"text\":\"a\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond\",\"components\":{\"minecraft:custom_name\":{\"text\":\"b\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}}}}",
            "{\"nbt\":\"Items\",\"block\":\"0 0 0\"}",
            "{\"selector\":\"@a\"}",
            "{\"score\":{\"name\":\"@p\",\"objective\":\"kills\"}}",
            "{\"type\":\"object\",\"object\":\"player\",\"player\":\"Notch\"}",
            "{\"player\":\"Notch\"}",
            "{\"sprite\":\"minecraft:block/stone\"}",
            "{\"text\":\"a\",\"extra\":[{\"selector\":\"@e\"}]}",
            nestedArrayJson(17),
            flatArrayJson(256),
        };
        for (String bad : rejected) {
            check(!Mc264PlayerOps.isSafeClientJsonComponent(net.minecraft.util.StrictJsonParser.parse(bad)),
                "client JSON rejected: " + bad);
        }

        // handleLocalClientMessage flag/length guards with mc == null.
        int localPlain = com.marrow.hostcore.HostAbi.CHAT_FLAG_LOCAL;
        int localJson = localPlain | HudPhaseCodec.CHAT_FLAG_LOCAL_JSON;
        byte[] sample = calc.getBytes(StandardCharsets.UTF_8);
        var diag0 = new com.marrow.hostcore.HostDiagRing(16, 0L);
        check(!Mc264HudPhases.handleLocalClientMessage(null, 0, sample, 0, sample.length, diag0),
            "flags=0 not handled as local");
        check(!Mc264HudPhases.handleLocalClientMessage(null, HudPhaseCodec.CHAT_FLAG_LOCAL_JSON, sample, 0, sample.length, diag0),
            "JSON bit without CHAT_FLAG_LOCAL not handled as local");
        check(Mc264HudPhases.handleLocalClientMessage(null, localJson, new byte[4096], 0, 4096, diag0),
            "local JSON 4096 B consumed");
        check(diag0.size() == 0, "local JSON 4096 B emits no CMD_LOCAL_MSG_BAD");

        var diagOverJson = new com.marrow.hostcore.HostDiagRing(16, 0L);
        check(Mc264HudPhases.handleLocalClientMessage(null, localJson, new byte[4097], 0, 4097, diagOverJson),
            "local JSON 4097 B consumed");
        check(hasDiagCode(diagOverJson, "CMD_LOCAL_MSG_BAD"), "local JSON 4097 B warns CMD_LOCAL_MSG_BAD");

        var diagOverPlain = new com.marrow.hostcore.HostDiagRing(16, 0L);
        check(Mc264HudPhases.handleLocalClientMessage(null, localPlain, new byte[1025], 0, 1025, diagOverPlain),
            "local plain 1025 B consumed");
        check(hasDiagCode(diagOverPlain, "CMD_LOCAL_MSG_BAD"), "local plain 1025 B warns CMD_LOCAL_MSG_BAD");

        var diagBadFlag = new com.marrow.hostcore.HostDiagRing(16, 0L);
        check(Mc264HudPhases.handleLocalClientMessage(null, localPlain | 0x80, sample, 0, sample.length, diagBadFlag),
            "local 0x80 consumed");
        check(hasDiagCode(diagBadFlag, "CMD_LOCAL_MSG_BAD"), "local 0x80 warns CMD_LOCAL_MSG_BAD");

        // Bytecode contract: shared StrictJsonParser + ComponentSerialization.CODEC, never resolves contents.
        check(methodReferences("com/marrow/mc264/Mc264HudPhases.class", "handleLocalClientMessage",
            "maxLocalChatBytes", "isLocalChatJson", "parseClientJsonComponent"),
            "handleLocalClientMessage routes JSON via parseClientJsonComponent");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "parseJsonComponent",
            "withinJsonNestingDepth", "parse", "isSafeClientJsonComponent", "isSafeJsonComponent",
            "CODEC", "isSafeClientComponent"),
            "parseJsonComponent enforces pre-scan, strict parse, codec, and post-codec check");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "parseJsonComponent", "resolve"),
            "parseJsonComponent never calls ComponentContents.resolve");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "parseJsonComponent", "updateForEntity"),
            "parseJsonComponent never calls ComponentUtils.updateForEntity");
        check(!methodReferences("com/marrow/mc264/Mc264HudPhases.class", "handleLocalClientMessage", "updateForEntity"),
            "handleLocalClientMessage never calls ComponentUtils.updateForEntity");

        // #1807: Server player message JSON click_event allowlist (pure 18-JAR checks).
        check(Mc264PlayerOps.isSafeRunCommand("/tpaccept"), "i1807: /tpaccept allowed");
        check(Mc264PlayerOps.isSafeRunCommand("/home base 1"), "i1807: /home base 1 allowed");
        check(Mc264PlayerOps.isSafeRunCommand("/" + "a".repeat(255)), "i1807: 256-char run_command allowed");
        check(!Mc264PlayerOps.isSafeRunCommand("/" + "a".repeat(256)), "i1807: 257-char run_command rejected");
        check(!Mc264PlayerOps.isSafeRunCommand("tpaccept"), "i1807: missing leading slash rejected");
        check(!Mc264PlayerOps.isSafeRunCommand("/"), "i1807: bare slash rejected");
        check(!Mc264PlayerOps.isSafeRunCommand("/ tpaccept"), "i1807: space after slash rejected");
        check(!Mc264PlayerOps.isSafeRunCommand("/tp\naccept"), "i1807: newline rejected");
        check(!Mc264PlayerOps.isSafeRunCommand("/tp\u0000a"), "i1807: NUL rejected");
        check(!Mc264PlayerOps.isSafeRunCommand("/tp\u007fa"), "i1807: DEL rejected");
        check(!Mc264PlayerOps.isSafeRunCommand("/tp\u0085a"), "i1807: C1 control rejected");
        check(!Mc264PlayerOps.isSafeRunCommand("/tp\u00a7ca"), "i1807: section sign rejected");
        for (String okJson : java.util.List.of(
            "{\"text\":\"[Accept]\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/tpaccept\"}}",
            "{\"text\":\"[Fill]\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/tpa \"}}",
            "{\"text\":\"[Copy]\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"ABC-123\"}}",
            "{\"text\":\"[Rules]\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://example.com/rules\"}}",
            "{\"text\":\"[Http]\",\"click_event\":{\"action\":\"open_url\",\"url\":\"http://example.com\"}}",
            "{\"text\":\"[Next]\",\"click_event\":{\"action\":\"change_page\",\"page\":2}}"
        )) {
            var parsed = net.minecraft.util.StrictJsonParser.parse(okJson);
            check(Mc264PlayerOps.isSafeServerMessageJsonComponent(parsed), "i1807: server msg allows " + okJson);
            check(!Mc264PlayerOps.isSafeJsonComponent(parsed, 0), "i1807: isSafeJsonComponent still rejects " + okJson);
        }
        for (String badJson : java.util.List.of(
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"custom\",\"id\":\"m:x\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"show_dialog\",\"dialog\":\"m:x\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"file:///etc/passwd\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"open_url\",\"url\":\"javascript:alert(1)\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"tpaccept\"}}",
            "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/tp\",\"extra\":1}}",
            "{\"text\":\"x\",\"clickEvent\":{\"action\":\"run_command\",\"value\":\"/tpaccept\"}}",
            "{\"text\":\"x\",\"extra\":[{\"text\":\"y\",\"click_event\":{\"action\":\"open_file\",\"path\":\"a\"}}]}"
        )) {
            var parsed = net.minecraft.util.StrictJsonParser.parse(badJson);
            check(!Mc264PlayerOps.isSafeServerMessageJsonComponent(parsed), "i1807: server msg rejects " + badJson);
        }
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "buildComponent", "parseServerMessageJsonComponent"),
            "i1807: buildComponent routes MSG_FMT_JSON via parseServerMessageJsonComponent");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "parseServerMessageJsonComponent", "resolve"),
            "i1807: parseServerMessageJsonComponent never calls resolve");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "parseServerMessageJsonComponent", "updateForEntity"),
            "i1807: parseServerMessageJsonComponent never calls updateForEntity");
    }

    /** Isolated so compile-only MARROW_MC264_CP never initializes ComponentSerialization or Bootstrap. */
    private static final class ClientJsonBootstrapChecks {
        private ClientJsonBootstrapChecks() {}

        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var regs = net.minecraft.core.RegistryAccess.fromRegistryOfRegistries(
                net.minecraft.core.registries.BuiltInRegistries.REGISTRY);
            var regOps = regs.createSerializationContext(com.mojang.serialization.JsonOps.INSTANCE);
            var plainOps = com.mojang.serialization.JsonOps.INSTANCE;

            // Guard against new ClickEvent.Action variants landing in future MC releases.
            check(net.minecraft.network.chat.ClickEvent.Action.values().length == 8,
                "26.4.1 ClickEvent.Action has 8 variants");

            // Exact issue #1073 example on both plain JsonOps and RegistryOps.
            String calc = "{\"text\":\"42\",\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"42\"}}";
            for (var ops : java.util.List.of(plainOps, regOps)) {
                Component c = Mc264PlayerOps.parseClientJsonComponent(ops, calc, null);
                check(c != null && "42".equals(c.getString()), "calc example parses to 42");
                check(c != null && c.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.CopyToClipboard cp
                    && "42".equals(cp.value()), "calc example carries CopyToClipboard(42)");
            }

            // Other allowlisted click_event variants.
            Component sug = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"s\",\"click_event\":{\"action\":\"suggest_command\",\"command\":\"/calc 2+2\"}}", null);
            check(sug != null && sug.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.SuggestCommand sc
                && "/calc 2+2".equals(sc.command()), "suggest_command parses");

            Component pg = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"p\",\"click_event\":{\"action\":\"change_page\",\"page\":3}}", null);
            check(pg != null && pg.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.ChangePage cp
                && cp.page() == 3, "change_page parses");

            Component url = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"docs\",\"click_event\":{\"action\":\"open_url\",\"url\":\"https://marrowmc.com/docs\"}}", null);
            check(url != null && url.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.OpenUrl ou
                && "https://marrowmc.com/docs".equals(ou.uri().toString()), "https open_url parses");

            Component httpUrl = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"docs\",\"click_event\":{\"action\":\"open_url\",\"url\":\"http://example.com:8080/x\"}}", null);
            check(httpUrl != null && httpUrl.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.OpenUrl,
                "http open_url parses");

            // Hover events, styling, translatable, keybind, extra, array, and string forms.
            Component rich = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"2+2 = \",\"color\":\"#55FF55\",\"shadow_color\":-16777216,\"extra\":["
                    + "{\"text\":\"4\",\"bold\":true,\"click_event\":{\"action\":\"copy_to_clipboard\",\"value\":\"4\"},"
                    + "\"hover_event\":{\"action\":\"show_text\",\"value\":\"Click to copy\"}}]}", null);
            check(rich != null && "2+2 = 4".equals(rich.getString()), "rich extra+hover parses");
            check(rich != null && rich.getSiblings().size() == 1
                && rich.getSiblings().get(0).getStyle().getHoverEvent() instanceof net.minecraft.network.chat.HoverEvent.ShowText,
                "show_text preserved");

            Component tr = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"translate\":\"calc.missing\",\"fallback\":\"ans=%s\",\"with\":[42]}", null);
            check(tr != null && "ans=42".equals(tr.getString()), "translatable fallback+with parses");

            Component kb = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"keybind\":\"key.jump\"}", null);
            check(kb != null && kb.getContents() instanceof net.minecraft.network.chat.contents.KeybindContents,
                "keybind parses");

            Component showEnt = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"pig\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:pig\","
                    + "\"uuid\":\"00000000-0000-0000-0000-000000000001\",\"name\":\"Pig\"}}", null);
            check(showEnt != null && showEnt.getStyle().getHoverEvent() instanceof net.minecraft.network.chat.HoverEvent.ShowEntity,
                "show_entity parses");

            Component showItem = Mc264PlayerOps.parseClientJsonComponent(regOps,
                "{\"text\":\"gem\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:diamond\",\"count\":2}}", null);
            check(showItem != null && showItem.getStyle().getHoverEvent() instanceof net.minecraft.network.chat.HoverEvent.ShowItem,
                "show_item parses");

            // Strict JSON & codec rejections (with diagnostics).
            String[] badInputs = {
                "",
                "{text:\"42\"}",
                "{'text':'42'}",
                "{\"text\":\"42\",}",
                "{\"text\":\"42\"} /*comment*/",
                "null",
                "null garbage",
                "{\"text\":\"x\",\"color\":\"not_a_color\"}",
                "{\"text\":\"x\",\"font\":\"BAD FONT!\"}",
                "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_item\",\"id\":\"minecraft:does_not_exist\"}}",
                "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_entity\",\"id\":\"minecraft:does_not_exist\",\"uuid\":\"00000000-0000-0000-0000-000000000001\"}}",
            };
            for (String bad : badInputs) {
                var d = new com.marrow.hostcore.HostDiagRing(8, 0L);
                check(Mc264PlayerOps.parseClientJsonComponent(regOps, bad, d) == null, "parse rejects bad: " + bad);
                check(hasDiagCode(d, "CMD_LOCAL_MSG_JSON_BAD"), "bad emits CMD_LOCAL_MSG_JSON_BAD: " + bad);
            }

            String[] deniedInputs = {
                "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op evil\"}}",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"show_dialog\",\"dialog\":\"minecraft:notice\"}}",
                "{\"text\":\"x\",\"click_event\":{\"action\":\"custom\",\"id\":\"minecraft:test\"}}",
                "{\"text\":\"x\",\"extra\":[{\"text\":\"y\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/op\"}}]}",
                "{\"text\":\"x\",\"hover_event\":{\"action\":\"show_text\",\"value\":{\"text\":\"y\",\"click_event\":{\"action\":\"open_file\",\"path\":\"x\"}}}}",
                "{\"nbt\":\"Items\",\"block\":\"0 0 0\"}",
                "{\"selector\":\"@a\"}",
                "{\"score\":{\"name\":\"@p\",\"objective\":\"kills\"}}",
                "{\"sprite\":\"minecraft:block/stone\"}",
                "{\"player\":\"Notch\"}",
                "[".repeat(2048) + "]".repeat(2048),
            };
            for (String denied : deniedInputs) {
                var d = new com.marrow.hostcore.HostDiagRing(8, 0L);
                check(Mc264PlayerOps.parseClientJsonComponent(regOps, denied, d) == null, "parse rejects denied");
                check(hasDiagCode(d, "CMD_LOCAL_MSG_JSON_REJECTED"), "denied emits CMD_LOCAL_MSG_JSON_REJECTED");
            }

            // Server path via shared parseJsonComponent still rejects copy_to_clipboard, allows styled text.
            check(Mc264PlayerOps.parseJsonComponent(regOps, calc, false, null, "R", "B") == null,
                "server parseJsonComponent rejects copy_to_clipboard");
            Component srvOk = Mc264PlayerOps.parseJsonComponent(regOps, "{\"text\":\"hello\",\"color\":\"green\"}", false, null, "R", "B");
            check(srvOk != null && "hello".equals(srvOk.getString()), "server parseJsonComponent allows styled text");

            // #1807: Full-runtime codec + post-codec checks for parseServerMessageJsonComponent.
            Component srvRun = Mc264PlayerOps.parseServerMessageJsonComponent(
                regOps, "{\"text\":\"[Accept]\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/tpaccept\"}}", null);
            check(srvRun != null && srvRun.getStyle().getClickEvent() instanceof net.minecraft.network.chat.ClickEvent.RunCommand rc
                && "/tpaccept".equals(rc.command()), "i1807: parseServerMessageJsonComponent decodes run_command");
            check(Mc264PlayerOps.parseClientJsonComponent(
                regOps, "{\"text\":\"[Accept]\",\"click_event\":{\"action\":\"run_command\",\"command\":\"/tpaccept\"}}", null) == null,
                "i1807: client parseClientJsonComponent still rejects run_command");
            Component srvCopy = Mc264PlayerOps.parseServerMessageJsonComponent(regOps, calc, null);
            check(srvCopy != null, "i1807: parseServerMessageJsonComponent allows copy_to_clipboard");
            var d1807 = new com.marrow.hostcore.HostDiagRing(8, 0L);
            check(Mc264PlayerOps.parseServerMessageJsonComponent(
                regOps, "{\"text\":\"x\",\"click_event\":{\"action\":\"open_file\",\"path\":\"/etc/passwd\"}}", d1807) == null,
                "i1807: parseServerMessageJsonComponent rejects open_file");
            check(hasDiagCode(d1807, "PLAYER_MSG_JSON_REJECTED"), "i1807: open_file warns PLAYER_MSG_JSON_REJECTED");
            check(Mc264PlayerOps.hasOnlySafeServerClickEvents(
                Component.literal("ok").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/home")))),
                "i1807: post-codec allows /home RunCommand");
            check(!Mc264PlayerOps.hasOnlySafeServerClickEvents(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("home")))),
                "i1807: post-codec rejects slashless RunCommand");
            check(!Mc264PlayerOps.hasOnlySafeServerClickEvents(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenFile("/etc/passwd")))),
                "i1807: post-codec rejects OpenFile");

            // Direct post-codec isSafeClientComponent defense-in-depth checks.
            check(Mc264PlayerOps.isSafeClientComponent(
                Component.literal("ok").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.CopyToClipboard("42")))),
                "post-codec allows CopyToClipboard");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenFile("/etc/passwd")))),
                "post-codec rejects OpenFile");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/op")))),
                "post-codec rejects RunCommand");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.ShowDialog(null)))),
                "post-codec rejects ShowDialog");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.Custom(
                    net.minecraft.resources.Identifier.withDefaultNamespace("test"), java.util.Optional.empty())))),
                "post-codec rejects Custom");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenUrl(
                    java.net.URI.create("file:///etc/passwd"))))),
                "post-codec rejects file: OpenUrl");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenUrl(
                    java.net.URI.create("https://user@example.com"))))),
                "post-codec rejects userinfo OpenUrl");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.ChangePage(0)))),
                "post-codec rejects ChangePage(0)");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("x").withStyle(Style.EMPTY.withHoverEvent(new net.minecraft.network.chat.HoverEvent.ShowText(
                    Component.literal("y").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.RunCommand("/op"))))))),
                "post-codec rejects RunCommand inside ShowText");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.translatable("%s",
                    Component.literal("y").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.OpenFile("x"))))),
                "post-codec rejects OpenFile inside TranslatableContents arg");
            check(!Mc264PlayerOps.isSafeClientComponent(
                Component.literal("a").append(
                    Component.literal("b").withStyle(Style.EMPTY.withClickEvent(new net.minecraft.network.chat.ClickEvent.Custom(
                        net.minecraft.resources.Identifier.withDefaultNamespace("q"), java.util.Optional.empty()))))),
                "post-codec rejects Custom inside sibling");

            for (String raw : new String[] {
                "{\"score\":{\"name\":\"Steve\",\"objective\":\"kills\"}}",
                "{\"selector\":\"@a\"}",
                "{\"nbt\":\"Items\",\"block\":\"0 0 0\"}",
                "{\"sprite\":\"minecraft:block/stone\"}",
            }) {
                Component decoded = net.minecraft.network.chat.ComponentSerialization.CODEC
                    .parse(regOps, net.minecraft.util.StrictJsonParser.parse(raw)).getOrThrow();
                check(!Mc264PlayerOps.isSafeClientComponent(decoded), "post-codec rejects content: " + raw);
            }
        }
    }

    private static void testPlayerSave() {
        check(PlayerOpsCodec.SYNC_OP_PLAYER_SAVE == 48, "SYNC_OP_PLAYER_SAVE == 48");
        check(PlayerOpsCodec.PLAYER_SAVE_REQ_BYTES == 4, "PLAYER_SAVE_REQ_BYTES == 4");
        check(PlayerOpsCodec.PLAYER_SAVE_RESP_BYTES == 1, "PLAYER_SAVE_RESP_BYTES == 1");
        check(PlayerOpsCodec.PLAYER_SAVE_COOLDOWN_MS == 1000L, "PLAYER_SAVE_COOLDOWN_MS == 1000");
        check(PlayerOpsCodec.PLAYER_SAVE_COOLDOWN_NS == 1_000_000_000L, "PLAYER_SAVE_COOLDOWN_NS == 1s");
        check(PlayerOpsCodec.PLAYER_SAVE_MAX_PER_TICK == 16, "PLAYER_SAVE_MAX_PER_TICK == 16");
        check(PlayerOpsCodec.PLAYER_SAVE_MAX_PENDING == 1024, "PLAYER_SAVE_MAX_PENDING == 1024");
        check(PlayerOpsCodec.PLAYER_SAVE_MAX_TRACKED == 4096, "PLAYER_SAVE_MAX_TRACKED == 4096");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_SAVE), "48 in player sync op range");

        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        byte[] req = new byte[4];
        PlayerOpsCodec.putLe32(req, 0, 7);
        byte[] out = new byte[] { 9 };

        // Buffer validation.
        check(Mc264PlayerOps.syncPlayerSave(null, null, ops, null, 4, out, 1) == -1, "null in rejected");
        check(Mc264PlayerOps.syncPlayerSave(null, null, ops, req, 3, out, 1) == -1, "short inLen rejected");
        check(Mc264PlayerOps.syncPlayerSave(null, null, ops, new byte[5], 5, out, 1) == -1, "long inLen rejected");
        check(Mc264PlayerOps.syncPlayerSave(null, null, ops, new byte[3], 4, out, 1) == -1, "short backing in rejected");
        check(Mc264PlayerOps.syncPlayerSave(null, null, ops, req, 4, null, 1) == -1, "null out rejected");
        check(Mc264PlayerOps.syncPlayerSave(null, null, ops, req, 4, out, 0) == -1, "zero outCap rejected");
        check(Mc264PlayerOps.syncPlayerSave(null, null, ops, req, 4, new byte[0], 1) == -1, "empty out rejected");

        // Null server / adapter / ops fail closed with 1B 0 (and handleSyncCall rejects null server with -1).
        check(Mc264PlayerOps.syncPlayerSave(null, null, ops, req, 4, out, 1) == 1 && out[0] == 0,
            "null server returns 1B 0");
        out[0] = 9;
        check(Mc264PlayerOps.syncPlayerSave(null, null, null, req, 4, out, 1) == 1 && out[0] == 0,
            "null ops returns 1B 0");
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_SAVE, req, 4, out, 1) == -1,
            "handleSyncCall rejects null server");
        check(!Mc264PlayerOps.isSaveablePlayer(null), "null player not saveable");
        check(ops.flushPendingPlayerSaves(null, null) == 0, "empty flush on null server is 0");

        // PlayerSaveQueue: coalescing, FIFO order, single paired blob flush, cooldown, wraparound.
        Mc264PlayerOps.PlayerSaveQueue q = new Mc264PlayerOps.PlayerSaveQueue(
            PlayerOpsCodec.PLAYER_SAVE_COOLDOWN_NS,
            PlayerOpsCodec.PLAYER_SAVE_MAX_PER_TICK,
            PlayerOpsCodec.PLAYER_SAVE_MAX_PENDING,
            PlayerOpsCodec.PLAYER_SAVE_MAX_TRACKED
        );
        java.util.UUID u1 = new java.util.UUID(0L, 1L);
        java.util.UUID u2 = new java.util.UUID(0L, 2L);
        java.util.UUID u3 = new java.util.UUID(0L, 3L);
        java.util.ArrayList<java.util.UUID> saved = new java.util.ArrayList<>();
        int[] blobFlushes = new int[1];

        check(!q.enqueue(null), "null uuid rejected");
        check(q.isEmpty() && q.pendingCount() == 0, "queue starts empty");
        check(q.drain(0L, saved::add, () -> blobFlushes[0]++) == 0 && blobFlushes[0] == 0,
            "empty drain does not flush blobs");

        // Same-tick coalescing + FIFO batching with one paired blob flush.
        for (int i = 0; i < 5; i++) {
            check(q.enqueue(u1), "repeat enqueue u1 returns true");
        }
        check(q.enqueue(u2), "enqueue u2");
        check(q.enqueue(u1), "re-enqueue u1 stays coalesced");
        check(q.pendingCount() == 2, "two distinct players pending");
        long t0 = 5_000_000_000L;
        check(q.drain(t0, saved::add, () -> blobFlushes[0]++) == 2, "both saved in one tick");
        check(saved.equals(java.util.List.of(u1, u2)), "saved in FIFO order");
        check(blobFlushes[0] == 1, "one paired blob flush for batch");
        check(q.isEmpty(), "queue empty after flush");

        // Cooldown: calls within 1000 ms coalesce and defer without flushing blobs; ready player u3 is not blocked.
        saved.clear();
        blobFlushes[0] = 0;
        check(q.enqueue(u1), "enqueue u1 during cooldown returns true");
        check(q.enqueue(u1), "repeat enqueue u1 during cooldown returns true");
        check(q.drain(t0 + 1L, saved::add, () -> blobFlushes[0]++) == 0 && blobFlushes[0] == 0,
            "u1 deferred at +1 ns");
        check(q.drain(t0 + 999_999_999L, saved::add, () -> blobFlushes[0]++) == 0 && blobFlushes[0] == 0,
            "u1 deferred at +999_999_999 ns");
        check(q.enqueue(u3), "enqueue u3 behind cooling u1");
        check(q.drain(t0 + 999_999_999L, saved::add, () -> blobFlushes[0]++) == 1,
            "u3 saved without waiting for u1 cooldown");
        check(saved.equals(java.util.List.of(u3)) && blobFlushes[0] == 1 && q.pendingCount() == 1,
            "only u3 saved; u1 remains queued");
        saved.clear();
        blobFlushes[0] = 0;
        check(q.drain(t0 + 1_000_000_000L, saved::add, () -> blobFlushes[0]++) == 1,
            "u1 saved once cooldown expires at +1s");
        check(saved.equals(java.util.List.of(u1)) && blobFlushes[0] == 1 && q.isEmpty(),
            "u1 flushed once with paired blob flush");

        // Wrap-safe System.nanoTime() subtraction across Long.MAX_VALUE -> Long.MIN_VALUE.
        Mc264PlayerOps.PlayerSaveQueue wrapQ = new Mc264PlayerOps.PlayerSaveQueue(1_000_000_000L, 16, 16, 16);
        long nearMax = Long.MAX_VALUE - 400_000_000L;
        check(wrapQ.enqueue(u1), "wrap enqueue 1");
        check(wrapQ.drain(nearMax, u -> true, null) == 1, "wrap drain 1");
        check(wrapQ.enqueue(u1), "wrap enqueue 2");
        check(wrapQ.drain(nearMax + 999_999_999L, u -> true, null) == 0, "wrap still on cooldown");
        check(wrapQ.drain(nearMax + 1_000_000_000L, u -> true, null) == 1, "wrap cooldown expired");

        // Global per-tick cap of 16 players in FIFO order; skipped (false) players do not consume cap or flush blobs.
        q.clear();
        saved.clear();
        blobFlushes[0] = 0;
        java.util.UUID skipped = new java.util.UUID(9L, 9L);
        check(q.enqueue(skipped), "enqueue skipped");
        for (int i = 0; i < 20; i++) {
            check(q.enqueue(new java.util.UUID(1L, i)), "enqueue batch " + i);
        }
        check(q.drain(t0, u -> {
            if (u.equals(skipped)) {
                return false;
            }
            saved.add(u);
            return true;
        }, () -> blobFlushes[0]++) == 16, "capped at 16 saved per tick (skipped excluded)");
        check(saved.get(0).equals(new java.util.UUID(1L, 0))
                && saved.get(15).equals(new java.util.UUID(1L, 15))
                && q.pendingCount() == 4
                && blobFlushes[0] == 1,
            "first 16 FIFO saved, 4 remain, 1 blob flush");
        saved.clear();
        blobFlushes[0] = 0;
        check(q.drain(t0 + 50_000_000L, saved::add, () -> blobFlushes[0]++) == 4, "remaining 4 saved next tick");
        check(saved.get(0).equals(new java.util.UUID(1L, 16))
                && saved.get(3).equals(new java.util.UUID(1L, 19))
                && q.isEmpty()
                && blobFlushes[0] == 1,
            "remaining 4 FIFO saved, 1 blob flush");
        // Skipped player did not record cooldown and triggers no blob flush when alone.
        blobFlushes[0] = 0;
        check(q.enqueue(skipped), "re-enqueue skipped");
        check(q.drain(t0 + 50_000_000L, u -> false, () -> blobFlushes[0]++) == 0 && blobFlushes[0] == 0,
            "all-skipped drain does not flush blobs");
        check(q.enqueue(skipped), "re-enqueue skipped 2");
        check(q.drain(t0 + 50_000_000L, u -> true, () -> blobFlushes[0]++) == 1 && blobFlushes[0] == 1,
            "skipped player had no cooldown recorded");

        // Re-entrancy inside drain is rejected and flushing flag resets on exception.
        boolean[] reenterOk = new boolean[3];
        check(q.enqueue(u1), "enqueue for re-entrancy");
        check(q.drain(t0 + 5_000_000_000L, u -> {
            reenterOk[0] = q.isFlushing();
            reenterOk[1] = !q.enqueue(u2) && !q.removePending(u1);
            reenterOk[2] = q.drain(t0 + 5_000_000_000L, x -> true, null) == 0;
            return true;
        }, null) == 1, "outer drain completes");
        check(reenterOk[0] && reenterOk[1] && reenterOk[2] && !q.isFlushing(),
            "re-entrant enqueue/remove/drain blocked and flag cleared");
        check(q.enqueue(u2), "enqueue for throw");
        boolean threw = false;
        try {
            q.drain(t0 + 5_000_000_000L, u -> { throw new IllegalStateException("boom"); }, null);
        } catch (IllegalStateException expected) {
            threw = true;
        }
        check(threw && !q.isFlushing(), "flushing flag cleared on exception");

        // Bounded pending set (1024) and bounded LRU cooldown map.
        q.clear();
        for (int i = 0; i < PlayerOpsCodec.PLAYER_SAVE_MAX_PENDING; i++) {
            check(q.enqueue(new java.util.UUID(2L, i)), "fill pending " + i);
        }
        check(!q.enqueue(new java.util.UUID(2L, 9999)), "1025th distinct pending rejected");
        check(q.enqueue(new java.util.UUID(2L, 0)), "already-pending uuid still coalesces when full");
        check(q.removePending(new java.util.UUID(2L, 0)), "removePending returns true once");
        check(!q.removePending(new java.util.UUID(2L, 0)), "removePending returns false on repeat");
        check(q.enqueue(new java.util.UUID(2L, 9999)), "slot freed after removePending");

        Mc264PlayerOps.PlayerSaveQueue lruQ = new Mc264PlayerOps.PlayerSaveQueue(1_000_000_000L, 16, 16, 2);
        lruQ.recordSaved(u1, 100L);
        lruQ.recordSaved(u2, 200L);
        lruQ.recordSaved(u3, 300L);
        check(lruQ.trackedCount() == 2, "tracked cooldown map capped at maxTracked");
        check(lruQ.enqueue(u1) && lruQ.drain(350L, u -> true, null) == 1, "eldest u1 evicted from LRU");

        // Lifecycle clears on onWorldLoad, onServerStop, and onDetach (called from uninstall).
        check(ops.enqueuePlayerSaveForTest(u1) && ops.pendingPlayerSaveCount() == 1, "queued before onWorldLoad");
        ops.onWorldLoad();
        check(ops.pendingPlayerSaveCount() == 0, "onWorldLoad clears pending player saves");
        check(ops.enqueuePlayerSaveForTest(u1) && ops.pendingPlayerSaveCount() == 1, "queued before onServerStop");
        ops.onServerStop();
        check(ops.pendingPlayerSaveCount() == 0, "onServerStop clears pending player saves");
        check(ops.enqueuePlayerSaveForTest(u1) && ops.pendingPlayerSaveCount() == 1, "queued before onDetach");
        ops.onDetach();
        check(ops.pendingPlayerSaveCount() == 0, "onDetach clears pending player saves");

        // Bytecode contract against Mc264PlayerOps, Mc264Adapter, PlayerListAccess, and 26.4.1 classes.
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "handleSyncCall",
            "isSameThread", "syncPlayerSave"),
            "handleSyncCall routes SYNC_OP_PLAYER_SAVE on server thread");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerSave",
            "isSameThread", "isServerStoppingOrStopped", "isStopped", "isRunning",
            "isCurrentlySaving", "isFlushing", "isInChunkGen", "getPlayerList",
            "com/marrow/mc264/PlayerListAccess", "findPlayerByMcId", "isSaveablePlayer", "enqueue"),
            "syncPlayerSave enforces thread, stop, saving, chunkgen, accessor, and player guards");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "isSaveablePlayer",
            "isRemoved", "connection", "hasDisconnected", "isSyntheticPlayer", "getUUID"),
            "isSaveablePlayer checks removed, connection, disconnected, synthetic, and UUID");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "isSaveablePlayer", "isAlive"),
            "isSaveablePlayer allows freshly dead non-removed players");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "flushPendingPlayerSaves",
            "isSameThread", "isServerStoppingOrStopped", "isStopped", "isRunning",
            "isCurrentlySaving", "isInNativeDispatch", "isInHostCall", "drain"),
            "flushPendingPlayerSaves enforces guards and drains PlayerSaveQueue");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "lambda$flushPendingPlayerSaves$0",
            "getPlayer", "isSaveablePlayer", "marrow$save"),
            "flushPendingPlayerSaves saver invokes PlayerListAccess.marrow$save");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "onServerTick",
            "flushPendingPlayerSaves"),
            "Mc264Adapter.onServerTick calls flushPendingPlayerSaves");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "uninstall", "onDetach"),
            "Mc264Adapter.uninstall calls playerOps.onDetach");
        check(hasMethod("com/marrow/mc264/PlayerListAccess.class", "marrow$save",
            "(Lnet/minecraft/server/level/ServerPlayer;)V"),
            "PlayerListAccess.marrow$save descriptor present");
        check(hasMethod("net/minecraft/server/players/PlayerList.class", "save",
            "(Lnet/minecraft/server/level/ServerPlayer;)V"),
            "26.4.1 PlayerList.save(ServerPlayer)V present");
        check(hasMethod("net/minecraft/server/MinecraftServer.class", "isCurrentlySaving", "()Z"),
            "26.4.1 MinecraftServer.isCurrentlySaving()Z present");
        check(hasMethod("net/minecraft/server/MinecraftServer.class", "isRunning", "()Z"),
            "26.4.1 MinecraftServer.isRunning()Z present");
        check(hasMethod("net/minecraft/server/MinecraftServer.class", "isStopped", "()Z"),
            "26.4.1 MinecraftServer.isStopped()Z present");
    }

    /** Isolated real-class integration checks for SYNC_OP_PLAYER_SAVE (full runtime CP only). */
    private static final class PlayerSaveBootstrapChecks {
        private PlayerSaveBootstrapChecks() {}

        private static final class RecordingPlayerList extends net.minecraft.server.dedicated.DedicatedPlayerList
            implements PlayerListAccess {
            java.util.List<net.minecraft.server.level.ServerPlayer> saved;
            boolean throwNext;

            RecordingPlayerList() {
                super(null, null, null);
            }

            @Override
            public void marrow$save(net.minecraft.server.level.ServerPlayer player) {
                if (throwNext) {
                    throwNext = false;
                    throw new IllegalStateException("simulated save failure");
                }
                saved.add(player);
            }
        }

        private static <T> T alloc(Object unsafe, Class<T> cls) throws Exception {
            java.lang.reflect.Method m = unsafe.getClass().getMethod("allocateInstance", Class.class);
            return cls.cast(m.invoke(unsafe, cls));
        }

        private static void setField(Object target, Class<?> owner, String name, Object val) throws Exception {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, val);
        }

        private static net.minecraft.server.level.ServerPlayer makePlayer(
            Object unsafe,
            int id,
            java.util.UUID uuid,
            net.minecraft.server.network.ServerGamePacketListenerImpl conn
        ) throws Exception {
            net.minecraft.server.level.ServerPlayer sp =
                alloc(unsafe, net.minecraft.server.level.ServerPlayer.class);
            setField(sp, net.minecraft.world.entity.Entity.class, "id", Integer.valueOf(id));
            setField(sp, net.minecraft.world.entity.Entity.class, "uuid", uuid);
            sp.connection = conn;
            return sp;
        }

        private static int callSave(
            net.minecraft.server.MinecraftServer srv,
            Mc264Adapter ad,
            Mc264PlayerOps ops,
            int mcId
        ) {
            byte[] in = new byte[4];
            PlayerOpsCodec.putLe32(in, 0, mcId);
            byte[] out = new byte[] { 9 };
            int rc = Mc264PlayerOps.syncPlayerSave(srv, ad, ops, in, 4, out, 1);
            check(rc == 1, "syncPlayerSave returns 1B for mcId=" + mcId);
            return out[0] & 0xFF;
        }

        static void run() {
            try {
                runInner();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new AssertionError("[Mc264PillarKPwTest] PlayerSaveBootstrapChecks failed", e);
            }
        }

        private static void runInner() throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            net.minecraft.server.dedicated.DedicatedServer srv =
                alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            net.minecraft.server.network.ServerGamePacketListenerImpl conn =
                alloc(unsafe, net.minecraft.server.network.ServerGamePacketListenerImpl.class);

            java.util.UUID uLive = new java.util.UUID(0L, 10L);
            java.util.UUID uDisc = new java.util.UUID(0L, 20L);
            java.util.UUID uRem = new java.util.UUID(0L, 30L);
            java.util.UUID uNoConn = new java.util.UUID(0L, 40L);
            java.util.UUID uLeave = new java.util.UUID(0L, 50L);

            net.minecraft.server.level.ServerPlayer spLive = makePlayer(unsafe, 10, uLive, conn);
            net.minecraft.server.level.ServerPlayer spDisc = makePlayer(unsafe, 20, uDisc, conn);
            setField(spDisc, net.minecraft.server.level.ServerPlayer.class, "disconnected", Boolean.TRUE);
            net.minecraft.server.level.ServerPlayer spRem = makePlayer(unsafe, 30, uRem, conn);
            setField(spRem, net.minecraft.world.entity.Entity.class, "removalReason",
                net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
            net.minecraft.server.level.ServerPlayer spNoConn = makePlayer(unsafe, 40, uNoConn, null);
            net.minecraft.server.level.ServerPlayer spLeave = makePlayer(unsafe, 50, uLeave, conn);

            RecordingPlayerList plist = alloc(unsafe, RecordingPlayerList.class);
            plist.saved = new java.util.ArrayList<>();
            setField(plist, net.minecraft.server.players.PlayerList.class, "players",
                java.util.List.of(spLive, spDisc, spRem, spNoConn, spLeave));
            java.util.HashMap<java.util.UUID, net.minecraft.server.level.ServerPlayer> byUuid = new java.util.HashMap<>();
            byUuid.put(uLive, spLive);
            byUuid.put(uDisc, spDisc);
            byUuid.put(uRem, spRem);
            byUuid.put(uNoConn, spNoConn);
            byUuid.put(uLeave, spLeave);
            setField(plist, net.minecraft.server.players.PlayerList.class, "playersByUUID", byUuid);

            setField(srv, net.minecraft.server.MinecraftServer.class, "playerList", plist);
            setField(srv, net.minecraft.server.MinecraftServer.class, "running", Boolean.TRUE);
            setField(srv, net.minecraft.server.MinecraftServer.class, "stopped", Boolean.FALSE);
            setField(srv, net.minecraft.server.MinecraftServer.class, "isSaving", Boolean.FALSE);
            setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread",
                new Thread("marrow-psave-other"));

            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-kpw-psave-");
            com.marrow.hostcore.HostCoreRuntime rt = new com.marrow.hostcore.HostCoreRuntime(
                com.marrow.hostcore.NativeBackend.create(),
                tmpDir, com.marrow.hostcore.HostAbi.MC_26_4_1, true, false, true);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                Mc264PlayerOps ops = ad.playerOps();

                // Off-thread rejected.
                check(callSave(srv, ad, ops, 10) == 0, "boot: off-thread rejected");

                // Switch to server thread.
                setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

                // Invalid / ineligible players rejected.
                check(callSave(srv, ad, ops, 0) == 0, "boot: mcId 0 rejected");
                check(callSave(srv, ad, ops, 999) == 0, "boot: missing player rejected");
                check(callSave(srv, ad, ops, 20) == 0, "boot: disconnected player rejected");
                check(callSave(srv, ad, ops, 30) == 0, "boot: removed player rejected");
                check(callSave(srv, ad, ops, 40) == 0, "boot: null connection rejected");

                // Server state guards: isCurrentlySaving, !isRunning, isStopped, serverStopping.
                setField(srv, net.minecraft.server.MinecraftServer.class, "isSaving", Boolean.TRUE);
                check(callSave(srv, ad, ops, 10) == 0, "boot: isCurrentlySaving rejected");
                setField(srv, net.minecraft.server.MinecraftServer.class, "isSaving", Boolean.FALSE);

                setField(srv, net.minecraft.server.MinecraftServer.class, "running", Boolean.FALSE);
                check(callSave(srv, ad, ops, 10) == 0, "boot: !isRunning rejected");
                setField(srv, net.minecraft.server.MinecraftServer.class, "running", Boolean.TRUE);

                setField(srv, net.minecraft.server.MinecraftServer.class, "stopped", Boolean.TRUE);
                check(callSave(srv, ad, ops, 10) == 0, "boot: isStopped rejected");
                setField(srv, net.minecraft.server.MinecraftServer.class, "stopped", Boolean.FALSE);

                setField(ad, Mc264Adapter.class, "serverStopping", Boolean.TRUE);
                check(callSave(srv, ad, ops, 10) == 0, "boot: adapter serverStopping rejected");
                setField(ad, Mc264Adapter.class, "serverStopping", Boolean.FALSE);

                // Unpatched PlayerList (not implementing PlayerListAccess) rejected.
                net.minecraft.server.dedicated.DedicatedPlayerList unpatched =
                    alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
                if (!(unpatched instanceof PlayerListAccess)) {
                    setField(srv, net.minecraft.server.MinecraftServer.class, "playerList", unpatched);
                    check(callSave(srv, ad, ops, 10) == 0, "boot: unpatched PlayerList rejected");
                    setField(srv, net.minecraft.server.MinecraftServer.class, "playerList", plist);
                }

                // Happy path: enqueue twice (coalesced) + flushPendingPlayerSaves writes once + flushes blobs.
                check(callSave(srv, ad, ops, 10) == 1, "boot: live player queued");
                check(callSave(srv, ad, ops, 10) == 1, "boot: live player coalesced");
                check(ops.pendingPlayerSaveCount() == 1, "boot: 1 pending");

                int[] flushes = new int[1];
                // Flush skipped while isCurrentlySaving is true (keeps entry pending).
                setField(srv, net.minecraft.server.MinecraftServer.class, "isSaving", Boolean.TRUE);
                check(ops.flushPendingPlayerSaves(srv, ad, 1_000_000_000L, () -> flushes[0]++) == 0
                        && ops.pendingPlayerSaveCount() == 1 && flushes[0] == 0,
                    "boot: flush deferred while isCurrentlySaving");
                setField(srv, net.minecraft.server.MinecraftServer.class, "isSaving", Boolean.FALSE);

                check(ops.flushPendingPlayerSaves(srv, ad, 1_000_000_000L, () -> flushes[0]++) == 1,
                    "boot: flush saves 1 player");
                check(plist.saved.size() == 1 && plist.saved.get(0) == spLive && flushes[0] == 1,
                    "boot: marrow$save called once with spLive and blob flush paired");

                // RuntimeException in marrow$save is caught, logged, and does not crash or flush blobs.
                plist.throwNext = true;
                check(callSave(srv, ad, ops, 10) == 1, "boot: re-queue after save");
                check(ops.flushPendingPlayerSaves(srv, ad, 2_000_000_000L, () -> flushes[0]++) == 0
                        && flushes[0] == 1,
                    "boot: throwing marrow$save caught cleanly");
                check(hasDiagCode(rt.diagnostics(), "PLAYER_SAVE_FAIL"), "boot: PLAYER_SAVE_FAIL logged");

                // Disconnect while pending drops the entry before flush.
                check(callSave(srv, ad, ops, 50) == 1 && ops.pendingPlayerSaveCount() == 1, "boot: spLeave queued");
                ops.onPlayerLeave(spLeave);
                check(ops.pendingPlayerSaveCount() == 0, "boot: onPlayerLeave removes pending save");

                // Respawn replaces ServerPlayer under the same UUID: flush writes the new instance.
                check(callSave(srv, ad, ops, 10) == 1, "boot: queue before respawn");
                net.minecraft.server.level.ServerPlayer spRespawned = makePlayer(unsafe, 11, uLive, conn);
                byUuid.put(uLive, spRespawned);
                check(ops.flushPendingPlayerSaves(srv, ad, 3_000_000_000L, () -> flushes[0]++) == 1
                        && plist.saved.get(plist.saved.size() - 1) == spRespawned
                        && flushes[0] == 2,
                    "boot: flush saves respawned ServerPlayer for same UUID");

                // uninstall() clears pending saves.
                check(callSave(srv, ad, ops, 50) == 1 && ops.pendingPlayerSaveCount() == 1, "boot: queue before uninstall");
                ad.uninstall();
                check(ops.pendingPlayerSaveCount() == 0, "boot: uninstall clears pending saves");
            } finally {
                rt.shutdown();
                try (var walk = java.nio.file.Files.walk(tmpDir)) {
                    walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> {
                        try { java.nio.file.Files.deleteIfExists(p); } catch (java.io.IOException ignored) {}
                    });
                }
            }
        }
    }

    private static void testPlayerPlaceFromSlot() {
        check(PlayerOpsCodec.SYNC_OP_PLAYER_PLACE_FROM_SLOT == 49, "SYNC_OP_PLAYER_PLACE_FROM_SLOT == 49");
        check(PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_REQ_BYTES == 48, "PLAYER_PLACE_FROM_SLOT_REQ_BYTES == 48");
        check(PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES == 24, "PLAYER_PLACE_FROM_SLOT_RESP_BYTES == 24");
        check(PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_MAX_DEPTH == 4, "PLAYER_PLACE_FROM_SLOT_MAX_DEPTH == 4");
        check(PlayerOpsCodec.isPlayerSyncOp(PlayerOpsCodec.SYNC_OP_PLAYER_PLACE_FROM_SLOT), "49 in player sync op range");

        byte[] req = new byte[PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_REQ_BYTES];
        PlayerOpsCodec.putLe32(req, 0, 42);
        PlayerOpsCodec.putLe16(req, 4, 5);
        req[6] = 1;
        req[7] = 0;
        PlayerOpsCodec.putLe32(req, 8, -1);
        PlayerOpsCodec.putLe32(req, 12, -12);
        PlayerOpsCodec.putLe32(req, 16, 64);
        PlayerOpsCodec.putLe32(req, 20, 105);
        PlayerOpsCodec.putLe64(req, 24, Double.doubleToRawLongBits(-11.5d));
        PlayerOpsCodec.putLe64(req, 32, Double.doubleToRawLongBits(65.0d));
        PlayerOpsCodec.putLe64(req, 40, Double.doubleToRawLongBits(105.25d));
        byte[] out = new byte[PlayerOpsCodec.PLAYER_PLACE_FROM_SLOT_RESP_BYTES];
        Mc264PlayerOps ops = new Mc264PlayerOps(null);

        check(Mc264PlayerOps.syncPlayerPlaceFromSlot(null, null, ops, null, 48, out, 24) == -1, "place null in rejected");
        check(Mc264PlayerOps.syncPlayerPlaceFromSlot(null, null, ops, req, 47, out, 24) == -1, "place short inLen rejected");
        check(Mc264PlayerOps.syncPlayerPlaceFromSlot(null, null, ops, new byte[49], 49, out, 24) == -1, "place long inLen rejected");
        check(Mc264PlayerOps.syncPlayerPlaceFromSlot(null, null, ops, new byte[47], 48, out, 24) == -1, "place short backing in rejected");
        check(Mc264PlayerOps.syncPlayerPlaceFromSlot(null, null, ops, req, 48, null, 24) == -1, "place null out rejected");
        check(Mc264PlayerOps.syncPlayerPlaceFromSlot(null, null, ops, req, 48, out, 23) == -1, "place short outCap rejected");
        check(Mc264PlayerOps.syncPlayerPlaceFromSlot(null, null, ops, req, 48, new byte[23], 24) == -1, "place short backing out rejected");

        java.util.Arrays.fill(out, (byte) 0x7F);
        check(Mc264PlayerOps.syncPlayerPlaceFromSlot(null, null, ops, req, 48, out, 24) == 24, "place null server returns 24");
        for (int i = 0; i < 24; i++) {
            check(out[i] == 0, "place null server zeroes byte " + i);
        }
        check(ops.handleSyncCall(null, null, PlayerOpsCodec.SYNC_OP_PLAYER_PLACE_FROM_SLOT, req, 48, out, 24) == -1,
            "handleSyncCall rejects null server for place_from_slot");
        check(!Mc264PlayerOps.applyPlayerPlaceFromSlot(null, null, null, null, 0, null, null, null),
            "applyPlayerPlaceFromSlot rejects nulls");
        check(!Mc264PlayerOps.isWithinPlaceReach(null, null), "isWithinPlaceReach rejects nulls");
        check(Mc264PlayerOps.resolvePlaceableBlockItem(null) == null, "resolvePlaceableBlockItem rejects null");

        // Bytecode contract against Mc264PlayerOps, deferred-stack-copy hooks, and real 26.4.1 classes.
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "handleSyncCall",
            "isSameThread", "syncPlayerPlaceFromSlot"),
            "handleSyncCall routes SYNC_OP_PLAYER_PLACE_FROM_SLOT on server thread");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerPlaceFromSlot",
            "isSameThread", "isServerStoppingOrStopped", "isInChunkGen",
            "isValidPlayerPlaceSlot", "isValidBlockHit", "directionForFace", "levelForDim",
            "applyPlayerPlaceFromSlot", "forceRepublishServerPlayerInventory",
            "encodePlayerPlaceFromSlotResponse"),
            "syncPlayerPlaceFromSlot enforces thread, stop, chunkgen, validation, and mirror republish");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "applyPlayerPlaceFromSlot",
            "isValidPlayerPlaceSlot", "isValidBlockHit", "isRemoved", "isAlive", "connection",
            "hasDisconnected", "isSyntheticPlayer", "isSpectator", "SPECTATOR", "level",
            "getChunkSource", "getChunkNow", "isLoadedAndInteractable", "isWithinPlaceReach",
            "resolvePlaceableBlockItem", "isItemEnabled", "isOnCooldown", "mayBuild",
            "canPlaceOnBlockInAdventureMode", "net/minecraft/world/item/context/BlockPlaceContext",
            "net/minecraft/world/item/ScaffoldingBlockItem",
            "net/minecraft/world/level/block/AbstractBedBlock",
            "net/minecraft/world/item/DoubleHighBlockItem",
            "runGuardedPlayerUseBlock"),
            "applyPlayerPlaceFromSlot enforces all player, chunk, reach, item, adventure, companion, and depth guards");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "applyPlayerPlaceFromSlot", "setItemInHand"),
            "applyPlayerPlaceFromSlot never calls setItemInHand");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "applyPlayerPlaceFromSlot", "getItemInHand"),
            "applyPlayerPlaceFromSlot never calls getItemInHand");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "lambda$applyPlayerPlaceFromSlot$0",
            "hasInfiniteMaterials", "place", "awardStat", "transformAfterSuccessfulInteraction",
            "commitPlacedSlotStack", "ITEM_USED_ON_BLOCK", "setChanged", "broadcastChanges"),
            "applyPlayerPlaceFromSlot body places, awards stat, commits slot, triggers criteria, and broadcasts");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "lambda$applyPlayerPlaceFromSlot$0", "setItemInHand"),
            "applyPlayerPlaceFromSlot body never calls setItemInHand");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "lambda$applyPlayerPlaceFromSlot$0", "getItemInHand"),
            "applyPlayerPlaceFromSlot body never calls getItemInHand");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "isLoadedAndInteractable",
            "isInWorldBounds", "getWorldBorder", "isWithinBounds", "getChunkNow", "mayInteract"),
            "isLoadedAndInteractable checks bounds, border, getChunkNow, and mayInteract");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "isWithinPlaceReach",
            "isWithinBlockInteractionRange", "distanceToSqr", "getEyePosition"),
            "isWithinPlaceReach enforces vanilla range plus hard 64.0 cap");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "onBlockItemSetPlacedBy",
            "isInHostCall", "copy"),
            "onBlockItemSetPlacedBy copies stack for deferred HOOK_BLOCK_PLACE");
        check(methodReferences("com/marrow/mc264/MarrowBlock.class", "setPlacedBy",
            "isInHostCall", "copy"),
            "MarrowBlock.setPlacedBy copies stack for deferred HOOK_BLOCK_PLACE");
        check(hasMethod("net/minecraft/world/item/BlockItem.class", "place",
            "(Lnet/minecraft/world/item/context/BlockPlaceContext;)Lnet/minecraft/world/InteractionResult;"),
            "26.4.1 BlockItem.place(BlockPlaceContext) present");
        check(hasMethod("net/minecraft/world/item/context/BlockPlaceContext.class", "<init>",
            "(Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/phys/BlockHitResult;)V"),
            "26.4.1 public BlockPlaceContext(Player, InteractionHand, ItemStack, BlockHitResult) present");
        check(hasMethod("net/minecraft/world/item/ItemStack.class", "canPlaceOnBlockInAdventureMode",
            "(Lnet/minecraft/world/level/block/state/pattern/BlockInWorld;)Z"),
            "26.4.1 ItemStack.canPlaceOnBlockInAdventureMode present");
        check(hasMethod("net/minecraft/world/item/ItemStack.class", "transformAfterSuccessfulInteraction",
            "(Lnet/minecraft/world/InteractionResult$Success;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;)Lnet/minecraft/world/InteractionResult$Success;"),
            "26.4.1 ItemStack.transformAfterSuccessfulInteraction present");
        check(hasMethod("net/minecraft/server/level/ServerChunkCache.class", "getChunkNow",
            "(II)Lnet/minecraft/world/level/chunk/LevelChunk;"),
            "26.4.1 ServerChunkCache.getChunkNow present");
        check(!methodReferences("net/minecraft/world/item/BlockItem.class", "place", "setItemInHand"),
            "26.4.1 BlockItem.place never calls setItemInHand");
        check(methodReferences("net/minecraft/world/item/BlockItem.class", "place",
            "PLACED_BLOCK", "updateCustomBlockEntityTag", "updateBlockEntityComponents", "consume"),
            "26.4.1 BlockItem.place preserves components, triggers PLACED_BLOCK, and consumes context stack");
    }

    /** Isolated full-runtime-CP checks for {@code player_place_from_slot} against bootstrapped 26.4.1 items. */
    private static final class PlaceFromSlotBootstrapChecks {
        static void run() {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }

            check(net.minecraft.world.entity.player.Inventory.INVENTORY_SIZE == PlayerOpsCodec.PLAYER_PLACE_MAIN_SLOTS,
                "Inventory.INVENTORY_SIZE == 36");
            check(net.minecraft.world.entity.player.Inventory.SLOT_OFFHAND == PlayerOpsCodec.PLAYER_PLACE_SLOT_OFFHAND,
                "Inventory.SLOT_OFFHAND == 40");
            for (int s = 0; s < 36; s++) {
                check(Mc264PlayerOps.handForPlaceSlot(s) == net.minecraft.world.InteractionHand.MAIN_HAND,
                    "slot " + s + " -> MAIN_HAND");
            }
            check(Mc264PlayerOps.handForPlaceSlot(40) == net.minecraft.world.InteractionHand.OFF_HAND,
                "slot 40 -> OFF_HAND");

            // Accepted BlockItems (including signs, banners, beds, doors, scaffolding, operator blocks, heads, shulkers, crops).
            net.minecraft.world.item.Item[] allowed = {
                net.minecraft.world.item.Items.STONE,
                net.minecraft.world.item.Items.SHULKER_BOX,
                net.minecraft.world.item.Items.OAK_SIGN,
                net.minecraft.world.item.Items.OAK_HANGING_SIGN,
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("white_banner")),
                net.minecraft.core.registries.BuiltInRegistries.ITEM.getValue(net.minecraft.resources.Identifier.withDefaultNamespace("red_bed")),
                net.minecraft.world.item.Items.STRAW_BED,
                net.minecraft.world.item.Items.OAK_DOOR,
                net.minecraft.world.item.Items.SCAFFOLDING,
                net.minecraft.world.item.Items.COMMAND_BLOCK,
                net.minecraft.world.item.Items.PLAYER_HEAD,
                net.minecraft.world.item.Items.TORCH,
                net.minecraft.world.item.Items.CARROT,
            };
            for (net.minecraft.world.item.Item it : allowed) {
                net.minecraft.world.item.ItemStack st = new net.minecraft.world.item.ItemStack(it);
                check(Mc264PlayerOps.resolvePlaceableBlockItem(st) == it, "accepts BlockItem " + it);
            }

            // Rejected: empty, non-BlockItem, SolidBucketItem, and PlaceOnFluidBlockItem.
            check(Mc264PlayerOps.resolvePlaceableBlockItem(net.minecraft.world.item.ItemStack.EMPTY) == null,
                "rejects EMPTY");
            net.minecraft.world.item.Item[] rejected = {
                net.minecraft.world.item.Items.FLINT_AND_STEEL,
                net.minecraft.world.item.Items.BUCKET,
                net.minecraft.world.item.Items.WATER_BUCKET,
                net.minecraft.world.item.Items.LAVA_BUCKET,
                net.minecraft.world.item.Items.POWDER_SNOW_BUCKET,
                net.minecraft.world.item.Items.LILY_PAD,
                net.minecraft.world.item.Items.FROGSPAWN,
                net.minecraft.world.item.Items.ZOMBIE_SPAWN_EGG,
                net.minecraft.world.item.Items.DIAMOND_PICKAXE,
                net.minecraft.world.item.Items.STICK,
            };
            for (net.minecraft.world.item.Item it : rejected) {
                net.minecraft.world.item.ItemStack st = new net.minecraft.world.item.ItemStack(it);
                check(Mc264PlayerOps.resolvePlaceableBlockItem(st) == null, "rejects non-placeable " + it);
            }

            // commitPlacedSlotStack: survival decrement keeps DataComponents, empty clears to EMPTY,
            // creative restores count, USE_REMAINDER writes into target slot, and held slot 0 is untouched.
            net.minecraft.world.entity.player.Inventory inv =
                new net.minecraft.world.entity.player.Inventory(null, new net.minecraft.world.entity.EntityEquipment());
            net.minecraft.world.item.ItemStack held =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.DIAMOND_PICKAXE);
            inv.setItem(0, held);
            inv.setSelectedSlot(0);

            net.minecraft.world.item.ItemStack named =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 3);
            named.set(net.minecraft.core.component.DataComponents.CUSTOM_NAME, Component.literal("KeepMe"));
            inv.setItem(5, named);
            named.shrink(1);
            Mc264PlayerOps.commitPlacedSlotStack(inv, 5, named, named, false, 3);
            check(inv.getItem(5).getCount() == 2, "survival count 3 -> 2");
            check("KeepMe".equals(inv.getItem(5).get(net.minecraft.core.component.DataComponents.CUSTOM_NAME).getString()),
                "survival keeps CUSTOM_NAME on remaining stack");
            check(inv.getItem(0) == held && inv.getItem(0).getCount() == 1, "held slot 0 untouched");

            net.minecraft.world.item.ItemStack off =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SHULKER_BOX, 1);
            inv.setItem(40, off);
            off.shrink(1);
            Mc264PlayerOps.commitPlacedSlotStack(inv, 40, off, off, false, 1);
            check(inv.getItem(40) == net.minecraft.world.item.ItemStack.EMPTY, "offhand cleared to ItemStack.EMPTY");

            net.minecraft.world.item.ItemStack creative =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.OAK_SIGN, 1);
            inv.setItem(9, creative);
            creative.shrink(1);
            Mc264PlayerOps.commitPlacedSlotStack(inv, 9, creative, null, true, 1);
            check(inv.getItem(9) == creative && inv.getItem(9).getCount() == 1, "creative restores count");

            net.minecraft.world.item.ItemStack remSrc =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.STONE, 1);
            net.minecraft.world.item.ItemStack rem =
                new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.BOWL, 1);
            inv.setItem(12, remSrc);
            remSrc.shrink(1);
            Mc264PlayerOps.commitPlacedSlotStack(inv, 12, remSrc, rem, false, 1);
            check(inv.getItem(12) == rem, "remainder written into source slot 12");
            check(inv.getItem(0) == held, "held slot 0 still untouched after remainder");

            net.minecraft.core.BlockPos pos = new net.minecraft.core.BlockPos(2, 64, 2);
            net.minecraft.world.phys.Vec3 hit = new net.minecraft.world.phys.Vec3(2.5d, 65.0d, 2.5d);
            check(!Mc264PlayerOps.applyPlayerPlaceFromSlot(
                null, null, null, null, 5, pos, net.minecraft.core.Direction.UP, hit),
                "applyPlayerPlaceFromSlot rejects null player/level with real pos/dir/hit");
        }
    }

    private static void testPlayerUseBlockLater() {
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_EX_REQ_BYTES == 22, "PLAYER_USE_BLOCK_EX_REQ_BYTES == 22");
        check(PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED == 1, "PLAYER_USE_FLAG_DEFERRED == 1");
        check(PlayerOpsCodec.PLAYER_USE_FLAG_ITEM_ON == 2, "PLAYER_USE_FLAG_ITEM_ON == 2");
        check(PlayerOpsCodec.PLAYER_USE_FLAG_OFF_HAND == 4, "PLAYER_USE_FLAG_OFF_HAND == 4");
        check(PlayerOpsCodec.PLAYER_USE_FLAG_MASK == 7, "PLAYER_USE_FLAG_MASK == 7");
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PENDING == 256, "PLAYER_USE_BLOCK_MAX_PENDING == 256");
        check(PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PER_DRAIN == 1024, "PLAYER_USE_BLOCK_MAX_PER_DRAIN == 1024");

        Mc264PlayerOps ops = new Mc264PlayerOps(null);
        byte[] req22 = new byte[PlayerOpsCodec.PLAYER_USE_BLOCK_EX_REQ_BYTES];
        PlayerOpsCodec.putLe32(req22, 0, 42);
        PlayerOpsCodec.putLe32(req22, 4, 0);
        PlayerOpsCodec.putLe32(req22, 8, 2);
        PlayerOpsCodec.putLe32(req22, 12, 64);
        PlayerOpsCodec.putLe32(req22, 16, 0);
        req22[20] = 2;
        byte[] out = new byte[2];

        // 22 B with valid flags (0 or DEFERRED) passes framing and returns 1B false on null server.
        for (int fl : new int[] {
            0,
            PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED,
            PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED | PlayerOpsCodec.PLAYER_USE_FLAG_ITEM_ON,
            PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED | PlayerOpsCodec.PLAYER_USE_FLAG_ITEM_ON | PlayerOpsCodec.PLAYER_USE_FLAG_OFF_HAND,
        }) {
            req22[21] = (byte) fl;
            out[0] = 9;
            check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req22, 22, out, 1) == 1,
                "22B flags=" + fl + " returns 1B on null server");
            check(out[0] == 0, "22B flags=" + fl + " returns false on null server");
        }
        // Unknown flag bits, short backing buffer, and 23 B rejected with -1.
        for (int bad : new int[] { 2, 4, 5, 6, 8, 0x80, 0xFF }) {
            req22[21] = (byte) bad;
            check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, req22, 22, out, 1) == -1,
                "22B bad flags=" + bad + " rejected");
        }
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, new byte[21], 22, out, 1) == -1,
            "22B short backing rejected");
        check(Mc264PlayerOps.syncPlayerUseBlock(null, null, ops, new byte[23], 23, out, 1) == -1,
            "23B long inLen rejected");
        check(!Mc264PlayerOps.canUseBlockDeferred(null, null, null, null), "canUseBlockDeferred rejects nulls");
        check(ops.drainDeferredUseBlocks(null, null) == 0, "drainDeferredUseBlocks null server returns 0");

        // DeferredUseBlockQueue: FIFO, cap 64, depth cap, validation, UUID-scoped removal, clear.
        Mc264PlayerOps.DeferredUseBlockQueue q =
            new Mc264PlayerOps.DeferredUseBlockQueue(PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PENDING);
        java.util.UUID u1 = new java.util.UUID(0L, 1L);
        java.util.UUID u2 = new java.util.UUID(0L, 2L);
        check(!q.enqueue(null, 0, 0, 64, 0, 1, 0), "queue rejects null uuid");
        check(!q.enqueue(u1, 0, 0, 64, 0, -1, 0), "queue rejects face -1");
        check(!q.enqueue(u1, 0, 0, 64, 0, 6, 0), "queue rejects face 6");
        check(!q.enqueue(u1, 0, 0, 64, 0, 1, -1), "queue rejects parentDepth -1");
        check(!q.enqueue(u1, 0, 0, 64, 0, 1, PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_DEPTH),
            "queue rejects parentDepth == MAX_DEPTH");
        check(q.isEmpty(), "queue stays empty after rejections");

        for (int i = 0; i < PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PENDING; i++) {
            check(q.enqueue((i % 2 == 0) ? u1 : u2, 0, i, 64, 0, i % 6, i % 4), "queue accepts #" + i);
        }
        check(q.pendingCount() == 256, "queue full at 256");
        check(!q.enqueue(u1, 0, 99, 64, 0, 1, 0), "queue rejects 257th entry");
        check(q.removeForPlayer(u1) == 128, "removeForPlayer drops only u1 (128)");
        check(q.pendingCount() == 128, "128 u2 entries remain");
        check(!q.enqueue(u1, 0, 0, 64, 0, 1, 0, true, 2), "queue rejects hand 2");
        check(!q.enqueue(u1, 0, 0, 64, 0, 1, 0, false, PlayerOpsCodec.HAND_OFF), "queue rejects offhand without itemOnly");
        check(q.enqueue(u1, 0, 5, 64, 0, 1, 0, true, PlayerOpsCodec.HAND_OFF), "queue accepts itemOnly offhand");
        check(q.removeForPlayer(u1) == 1, "removeForPlayer drops itemOnly u1");
        Mc264PlayerOps.DeferredUseBlock first = q.poll();
        check(first != null && first.playerUuid().equals(u2) && first.x() == 1 && first.parentDepth() == 1,
            "FIFO preserves order for u2");
        q.clear();
        check(q.isEmpty() && q.poll() == null, "clear empties queue");

        // Fallback parent-depth helper (no HostCoreRuntime).
        check(!Mc264PlayerOps.runAtParentUseBlockDepth(null, -1, () -> true), "fallback neg depth rejected");
        check(!Mc264PlayerOps.runAtParentUseBlockDepth(null, 4, () -> true), "fallback max depth rejected");
        check(Mc264PlayerOps.runAtParentUseBlockDepth(null, 3, () -> {
            check(Mc264PlayerOps.currentUseBlockDepth(null) == 3, "fallback depth == 3");
            return Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, () -> {
                check(Mc264PlayerOps.currentUseBlockDepth(null) == 4, "fallback entered 4");
                return !Mc264PlayerOps.runGuardedPlayerUseBlock(null, ops, () -> true);
            });
        }), "fallback 5th nested blocked");
        check(Mc264PlayerOps.currentUseBlockDepth(null) == 0, "fallback depth restored to 0");

        // Bytecode contract checks (18-JAR safe).
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "syncPlayerUseBlock",
            "isValidPlayerUseBlockFlags", "enqueuePlayerUseBlock", "applyPlayerUseBlock"),
            "syncPlayerUseBlock checks flags and routes deferred/sync");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "enqueuePlayerUseBlock",
            "isSameThread", "isServerStoppingOrStopped", "isInChunkGen", "currentUseBlockDepth",
            "canUseBlockDeferred", "deferPostDispatch"),
            "enqueuePlayerUseBlock validates and schedules deferPostDispatch");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "drainDeferredUseBlocks",
            "isSameThread", "isServerStoppingOrStopped", "isInChunkGen", "isInHostCall",
            "isInNativeDispatch", "getPlayer", "levelForDim", "canUseBlockDeferred",
            "releaseBlockInteractDedup", "runAtParentUseBlockDepth", "clearDeferredUseBlocks"),
            "drainDeferredUseBlocks runs outside dispatch, re-validates by UUID, and releases dedup");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "drainDeferredUseBlocks",
            "isHeldItemReadyForUseOn"),
            "drainDeferredUseBlocks checks held item readiness for itemOnly entries");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "applyPlayerUseItemOn",
            "canUseBlockDeferred", "isHeldItemReadyForUseOn", "runGuardedPlayerUseBlock"),
            "applyPlayerUseItemOn validates player, held item, and depth guard");
        check(!Mc264PlayerOps.isHeldItemReadyForUseOn(null, null),
            "isHeldItemReadyForUseOn rejects nulls (18-JAR safe)");
        check(!Mc264PlayerOps.applyPlayerUseItemOn(null, ops, null, null, null, null, null),
            "applyPlayerUseItemOn rejects nulls (18-JAR safe)");

        // --- #1537: WorldWrite.player_break_block_later queue, framing, and bytecode contract ---
        check(com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_PLAYER_BREAK_BLOCK_LATER == 915, "pbbl: op == 908");
        check(com.marrow.hostcore.ServerPolicyCodec.PLAYER_BREAK_BLOCK_REQ_BYTES == 20, "pbbl: req == 20");
        check(com.marrow.hostcore.ServerPolicyCodec.PLAYER_BREAK_BLOCK_MAX_PENDING == 256, "pbbl: max pending == 256");
        check(com.marrow.hostcore.ServerPolicyCodec.PLAYER_BREAK_BLOCK_MAX_PER_DRAIN == 1024, "pbbl: max per drain == 1024");
        check(com.marrow.hostcore.WorldEventGate.EV_FLAG_QUEUED == (1 << 20), "pbbl: EV_FLAG_QUEUED == 1<<20");
        check(com.marrow.hostcore.HostCoreRuntime.BLOCK_BREAK_COMMITTED_FLAG_QUEUED == (1 << 3), "pbbl: BBC queued == 8");
        check(!Mc264PlayerOps.isInQueuedBlockBreak(), "pbbl: not in queued break initially");
        check(!Mc264PlayerOps.canBreakBlockDeferred(null, null, null), "pbbl: canBreak rejects nulls");
        check(ops.drainDeferredBreakBlocks(null, null) == 0, "pbbl: drain null returns 0");
        byte[] bReq = new byte[20];
        check(Mc264PlayerOps.syncPlayerBreakBlockLater(null, null, ops, bReq, 19, out, 1) == -1, "pbbl: short in");
        check(Mc264PlayerOps.syncPlayerBreakBlockLater(null, null, ops, bReq, 21, out, 1) == -1, "pbbl: long in");
        check(Mc264PlayerOps.syncPlayerBreakBlockLater(null, null, ops, bReq, 20, out, 0) == -1, "pbbl: outCap 0");
        check(Mc264ServerPolicy.handleSyncCall(
            null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_PLAYER_BREAK_BLOCK_LATER, bReq, 20, out, 1) == 1
            && out[0] == 0, "pbbl: null adapter -> false");
        Mc264PlayerOps.DeferredBreakBlockQueue bq =
            new Mc264PlayerOps.DeferredBreakBlockQueue(com.marrow.hostcore.ServerPolicyCodec.PLAYER_BREAK_BLOCK_MAX_PENDING);
        check(!bq.enqueue(null, 0, 0, 64, 0, 0, 0, false, null, null), "pbbl: q rejects null uuid");
        check(!bq.enqueue(u1, 0, 0, 64, 0, 4, 0, false, null, null), "pbbl: q rejects depth 4");
        check(!bq.enqueue(u1, 0, 0, 64, 0, 0, 9, false, null, null), "pbbl: q rejects slot 9");
        for (int i = 0; i < 256; i++) {
            check(bq.enqueue((i % 2 == 0) ? u1 : u2, 0, i, 64, 0, 0, 0, false, null, null), "pbbl: q #" + i);
        }
        check(!bq.enqueue(u1, 0, 999, 64, 0, 0, 0, false, null, null), "pbbl: q rejects 257th");
        check(bq.removeForPlayer(u1) == 128 && bq.pendingCount() == 128, "pbbl: removeForPlayer u1");
        bq.clear();
        check(bq.isEmpty(), "pbbl: clear");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "canBreakBlockDeferred",
            "isRemoved", "isAlive", "hasDisconnected", "isSyntheticPlayer", "isSpectator",
            "isInWorldBounds", "getWorldBorder", "getChunkNow", "mayInteract", "isAir",
            "hasInfiniteMaterials", "getDestroySpeed"),
            "canBreakBlockDeferred enforces all guards including unbreakable check");
        check(!methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "canBreakBlockDeferred",
            "isWithinBlockInteractionRange"),
            "canBreakBlockDeferred intentionally omits reach check");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "drainDeferredBreakBlocks",
            "matchesQueuedBreakTool", "removeForPlayer", "releaseBlockBreakDedup", "runAtParentUseBlockDepth"),
            "drainDeferredBreakBlocks checks tool guard and releases dedup");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "onServerTick", "drainDeferredBreakBlocks"),
            "onServerTick drains deferred breaks");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "onBeforeServerStop", "clearDeferredBreakBlocks"),
            "onBeforeServerStop clears deferred breaks");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "canUseBlockDeferred",
            "isRemoved", "isAlive", "hasDisconnected", "isSyntheticPlayer", "isSpectator",
            "SPECTATOR", "isInWorldBounds", "getWorldBorder", "isWithinBounds", "getChunkNow",
            "mayInteract", "isWithinBlockInteractionRange"),
            "canUseBlockDeferred enforces all guards including non-spectator and getChunkNow");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "onPlayerLeave", "removeForPlayer"),
            "onPlayerLeave removes pending deferred uses for leaving player UUID");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "onWorldLoad", "clearDeferredUseBlocks"),
            "onWorldLoad clears deferred uses");
        check(methodReferences("com/marrow/mc264/Mc264PlayerOps.class", "onServerStop", "clearDeferredUseBlocks"),
            "onServerStop clears deferred uses");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "onServerTick", "drainDeferredUseBlocks"),
            "onServerTick tail drains deferred uses as safety net");
        check(methodReferences("com/marrow/mc264/Mc264Adapter.class", "onBeforeServerStop", "clearDeferredUseBlocks"),
            "onBeforeServerStop clears deferred uses");
        check(methodReferences("com/marrow/hostcore/HostCoreRuntime.class", "dispatchEntityInteractRaw",
            "drainDeferredPostDispatch"),
            "dispatchEntityInteractRaw drains deferred post-dispatch tasks immediately");
        check(com.marrow.hostcore.Mc264Hooks.class != null
            && hasMethod("com/marrow/mc264/Mc264Adapter.class", "onBeforeUseItemOn",
                "(Lnet/minecraft/server/level/ServerPlayer;Lnet/minecraft/world/level/Level;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/phys/BlockHitResult;Lnet/minecraft/world/level/GameType;)Lnet/minecraft/world/InteractionResult;"),
            "Mc264Adapter.onBeforeUseItemOn head hook present");
    }

    /**
     * Full-runtime-CP tests for {@code WorldWrite.player_use_block_later}: verifies immediate
     * post-dispatch drain from {@code .EntityInteract} and {@code .BlockInteract}, synchronous
     * {@code .BlockInteract} veto preventing vanilla {@code useItemOn}, same-tick dedup release,
     * non-veto execution, depth-4 chain cap, queue cap 64, disconnect/world-load/stop/uninstall
     * clearing, and drain-time re-validation.
     */
    private static final class PlayerUseBlockLaterBootstrapChecks {
        private PlayerUseBlockLaterBootstrapChecks() {}

        private static final class DispatchStubBackend implements com.marrow.hostcore.NativeBackend {
            private final com.marrow.hostcore.NativeBackend delegate;
            long hooksMask;
            HostSyncCallHandler syncHandler;
            java.util.function.LongToIntFunction onDispatch = hb -> 0;

            DispatchStubBackend(com.marrow.hostcore.NativeBackend delegate, long hooksMask) {
                this.delegate = delegate;
                this.hooksMask = hooksMask;
            }

            @Override public String backendName() { return delegate.backendName(); }
            @Override public long hostCapBit() { return delegate.hostCapBit(); }
            @Override public boolean bind(String absDllPath) { return true; }
            @Override public boolean isBound() { return true; }
            @Override public com.marrow.hostcore.OffHeapRegion allocAligned(long bytes, long align) {
                return delegate.allocAligned(bytes, align);
            }
            @Override public int abiVersion() { return com.marrow.hostcore.HostAbi.ABI_VERSION; }
            @Override public int init(long frameAddr, long glLoaderAddr) {
                if (frameAddr != 0L && hooksMask != 0L) {
                    delegate.storeLongRelease(frameAddr + com.marrow.hostcore.HostAbi.HF_ACTIVE_HOOKS_MASK, hooksMask);
                }
                return 0;
            }
            @Override public void shutdown() {}
            @Override public long bindHostSyncCall(HostSyncCallHandler handler) {
                this.syncHandler = handler;
                return handler != null ? 0x51C0_1346L : 0L;
            }
            @Override public int dispatch(long frameAddr, long hookBit) {
                return onDispatch.applyAsInt(hookBit);
            }
            @Override public int pollControl(long frameAddr) { return 0; }
            @Override public void onResize(long frameAddr, int width, int height) {}
            @Override public long mmapClot(long slot, String clotPath) { return 0L; }
            @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
            @Override public int setConfig(long flags, String key, String val) { return 0; }
            @Override public long query(long kind, long arg, long outAddr, long outCap) {
                if (kind == com.marrow.hostcore.HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                    delegate.storeLongRelease(outAddr, com.marrow.hostcore.HostAbi.ABI_SCHEMA_HASH);
                    return 8L;
                }
                return -1L;
            }
            @Override public int threadEnter() { return 0; }
            @Override public void threadLeave() {}
            @Override public int lastTrap() { return 0; }
            @Override public void releaseFence() { delegate.releaseFence(); }
            @Override public void acquireFence() { delegate.acquireFence(); }
            @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
            @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
        }

        private static final class StubChunkCache extends net.minecraft.server.level.ServerChunkCache {
            net.minecraft.world.level.chunk.LevelChunk chunk;
            boolean loaded = true;

            StubChunkCache() {
                super(null, null, null, null, null, null, 0, 0, false, null);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunkNow(int cx, int cz) {
                return loaded ? chunk : null;
            }

            @Override
            public boolean hasChunk(int cx, int cz) {
                return loaded;
            }
        }

        private static final class StubLevel extends net.minecraft.server.level.ServerLevel {
            net.minecraft.server.MinecraftServer srv;
            StubChunkCache cache;
            net.minecraft.world.level.border.WorldBorder border;
            boolean inBounds = true;
            boolean mayInteract = true;
            long gameTime = 100L;

            StubLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override public net.minecraft.server.MinecraftServer getServer() { return srv; }
            @Override public net.minecraft.server.level.ServerChunkCache getChunkSource() { return cache; }
            @SuppressWarnings("deprecation")
            @Override public boolean hasChunk(int cx, int cz) { return cache != null && cache.hasChunk(cx, cz); }
            @Override public boolean isInWorldBounds(net.minecraft.core.BlockPos pos) { return inBounds; }
            @Override public net.minecraft.world.level.border.WorldBorder getWorldBorder() { return border; }
            @Override public boolean mayInteract(net.minecraft.world.entity.Entity e, net.minecraft.core.BlockPos pos) {
                return mayInteract;
            }
            @Override public net.minecraft.world.level.block.state.BlockState getBlockState(net.minecraft.core.BlockPos pos) {
                return net.minecraft.world.level.block.Blocks.CHEST.defaultBlockState();
            }
            @Override public net.minecraft.world.flag.FeatureFlagSet enabledFeatures() {
                return net.minecraft.world.flag.FeatureFlags.DEFAULT_FLAGS;
            }
            @Override public long getGameTime() { return gameTime; }
        }

        private static final class StubConn extends net.minecraft.server.network.ServerGamePacketListenerImpl {
            int sentPackets;

            StubConn() {
                super(null, null, null, null);
            }

            @Override
            public void send(net.minecraft.network.protocol.Packet<?> packet) {
                sentPackets++;
            }
        }

        /** Mirrors the {@code Mc264Hooks} headOverrideRef on {@code ServerPlayerGameMode.useItemOn}. */
        private static final class HookedGameMode extends net.minecraft.server.level.ServerPlayerGameMode {
            net.minecraft.world.level.GameType mode = net.minecraft.world.level.GameType.SURVIVAL;
            int vetoedCalls;
            int vanillaCalls;
            net.minecraft.core.BlockPos lastVanillaPos;

            HookedGameMode() {
                super(null);
            }

            @Override
            public net.minecraft.world.level.GameType getGameModeForPlayer() {
                return mode;
            }

            @Override
            public net.minecraft.world.InteractionResult useItemOn(
                net.minecraft.server.level.ServerPlayer player,
                net.minecraft.world.level.Level level,
                net.minecraft.world.item.ItemStack stack,
                net.minecraft.world.InteractionHand hand,
                net.minecraft.world.phys.BlockHitResult hit
            ) {
                net.minecraft.world.InteractionResult override =
                    Mc264Adapter.onBeforeUseItemOn(player, level, stack, hand, hit, mode);
                if (override != null) {
                    vetoedCalls++;
                    return override;
                }
                vanillaCalls++;
                lastVanillaPos = hit.getBlockPos();
                return net.minecraft.world.InteractionResult.SUCCESS;
            }
        }

        /**
         * Builds a {@code ServerPlayer} subclass at runtime via {@code java.lang.classfile} so the
         * test compiles on the 18-JAR classpath without {@code com.mojang.authlib.GameProfile}.
         */
        private static Class<?> defineStubPlayerClass() throws Exception {
            java.lang.constant.ClassDesc cdSelf =
                java.lang.constant.ClassDesc.of("com.marrow.mc264.KpwUseBlockLaterStubPlayer");
            java.lang.constant.ClassDesc cdSuper =
                java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
            java.lang.constant.ClassDesc cdBlockPos =
                java.lang.constant.ClassDesc.of("net.minecraft.core.BlockPos");
            java.lang.constant.MethodTypeDesc mtdBool =
                java.lang.constant.MethodTypeDesc.of(java.lang.constant.ConstantDescs.CD_boolean);
            java.lang.constant.MethodTypeDesc mtdRange = java.lang.constant.MethodTypeDesc.of(
                java.lang.constant.ConstantDescs.CD_boolean, cdBlockPos, java.lang.constant.ConstantDescs.CD_double);
            int pub = java.lang.classfile.ClassFile.ACC_PUBLIC;
            byte[] bytes = java.lang.classfile.ClassFile.of().build(cdSelf, cb -> {
                cb.withFlags(pub | java.lang.classfile.ClassFile.ACC_FINAL);
                cb.withSuperclass(cdSuper);
                cb.withField("testAlive", java.lang.constant.ConstantDescs.CD_boolean, pub);
                cb.withField("testSpectator", java.lang.constant.ConstantDescs.CD_boolean, pub);
                cb.withField("testInRange", java.lang.constant.ConstantDescs.CD_boolean, pub);
                cb.withMethodBody("isAlive", mtdBool, pub, code ->
                    code.aload(0).getfield(cdSelf, "testAlive", java.lang.constant.ConstantDescs.CD_boolean).ireturn());
                cb.withMethodBody("isSpectator", mtdBool, pub, code ->
                    code.aload(0).getfield(cdSelf, "testSpectator", java.lang.constant.ConstantDescs.CD_boolean).ireturn());
                cb.withMethodBody("isCreative", mtdBool, pub, code -> code.iconst_0().ireturn());
                cb.withMethodBody("isCrouching", mtdBool, pub, code -> code.iconst_0().ireturn());
                cb.withMethodBody("isShiftKeyDown", mtdBool, pub, code -> code.iconst_0().ireturn());
                cb.withMethodBody("isWithinBlockInteractionRange", mtdRange, pub, code ->
                    code.aload(0).getfield(cdSelf, "testInRange", java.lang.constant.ConstantDescs.CD_boolean).ireturn());
            });
            return java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
        }

        private static <T> T alloc(Object unsafe, Class<T> cls) throws Exception {
            return cls.cast(unsafe.getClass().getMethod("allocateInstance", Class.class).invoke(unsafe, cls));
        }

        private static void setField(Object target, Class<?> owner, String name, Object val) throws Exception {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, val);
        }

        private static byte[] makeDeferredReq(int mcId, int dim, int x, int y, int z, int face) {
            byte[] req = new byte[PlayerOpsCodec.PLAYER_USE_BLOCK_EX_REQ_BYTES];
            PlayerOpsCodec.putLe32(req, 0, mcId);
            PlayerOpsCodec.putLe32(req, 4, dim);
            PlayerOpsCodec.putLe32(req, 8, x);
            PlayerOpsCodec.putLe32(req, 12, y);
            PlayerOpsCodec.putLe32(req, 16, z);
            req[20] = (byte) face;
            req[21] = (byte) PlayerOpsCodec.PLAYER_USE_FLAG_DEFERRED;
            return req;
        }

        static void run() {
            try {
                runInner();
            } catch (RuntimeException | Error e) {
                throw e;
            } catch (Exception e) {
                throw new AssertionError("[Mc264PillarKPwTest] PlayerUseBlockLaterBootstrapChecks failed", e);
            }
        }

        private static void runInner() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();

            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);

            Class<?> stubPlayerCls = defineStubPlayerClass();
            net.minecraft.server.dedicated.DedicatedServer srv =
                alloc(unsafe, net.minecraft.server.dedicated.DedicatedServer.class);
            setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());
            setField(srv, net.minecraft.server.MinecraftServer.class, "running", Boolean.TRUE);
            setField(srv, net.minecraft.server.MinecraftServer.class, "stopped", Boolean.FALSE);

            StubChunkCache cache = alloc(unsafe, StubChunkCache.class);
            cache.chunk = alloc(unsafe, net.minecraft.world.level.chunk.LevelChunk.class);
            cache.loaded = true;

            StubLevel overworld = alloc(unsafe, StubLevel.class);
            overworld.srv = srv;
            overworld.cache = cache;
            overworld.border = new net.minecraft.world.level.border.WorldBorder();
            overworld.inBounds = true;
            overworld.mayInteract = true;
            overworld.gameTime = 100L;
            setField(overworld, net.minecraft.world.level.Level.class, "isClientSide", Boolean.FALSE);
            setField(overworld, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.OVERWORLD);

            StubLevel nether = alloc(unsafe, StubLevel.class);
            nether.srv = srv;
            nether.cache = cache;
            nether.border = new net.minecraft.world.level.border.WorldBorder();
            nether.inBounds = true;
            nether.mayInteract = true;
            setField(nether, net.minecraft.world.level.Level.class, "isClientSide", Boolean.FALSE);
            setField(nether, net.minecraft.world.level.Level.class, "dimension", net.minecraft.world.level.Level.NETHER);

            java.util.HashMap<net.minecraft.resources.ResourceKey<net.minecraft.world.level.Level>,
                net.minecraft.server.level.ServerLevel> levels = new java.util.HashMap<>();
            levels.put(net.minecraft.world.level.Level.OVERWORLD, overworld);
            levels.put(net.minecraft.world.level.Level.NETHER, nether);
            setField(srv, net.minecraft.server.MinecraftServer.class, "levels", levels);

            StubConn conn = alloc(unsafe, StubConn.class);
            HookedGameMode gm = alloc(unsafe, HookedGameMode.class);
            gm.mode = net.minecraft.world.level.GameType.SURVIVAL;

            java.util.UUID u1 = new java.util.UUID(0L, 101L);
            java.util.UUID u2 = new java.util.UUID(0L, 102L);
            net.minecraft.server.level.ServerPlayer sp1 =
                (net.minecraft.server.level.ServerPlayer) alloc(unsafe, stubPlayerCls);
            setField(sp1, net.minecraft.world.entity.Entity.class, "id", Integer.valueOf(101));
            setField(sp1, net.minecraft.world.entity.Entity.class, "uuid", u1);
            setField(sp1, net.minecraft.world.entity.Entity.class, "level", overworld);
            setField(sp1, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm);
            sp1.connection = conn;
            setField(sp1, stubPlayerCls, "testAlive", Boolean.TRUE);
            setField(sp1, stubPlayerCls, "testSpectator", Boolean.FALSE);
            setField(sp1, stubPlayerCls, "testInRange", Boolean.TRUE);

            HookedGameMode gm2 = alloc(unsafe, HookedGameMode.class);
            gm2.mode = net.minecraft.world.level.GameType.SURVIVAL;
            net.minecraft.server.level.ServerPlayer sp2 =
                (net.minecraft.server.level.ServerPlayer) alloc(unsafe, stubPlayerCls);
            setField(sp2, net.minecraft.world.entity.Entity.class, "id", Integer.valueOf(102));
            setField(sp2, net.minecraft.world.entity.Entity.class, "uuid", u2);
            setField(sp2, net.minecraft.world.entity.Entity.class, "level", overworld);
            setField(sp2, net.minecraft.server.level.ServerPlayer.class, "gameMode", gm2);
            sp2.connection = conn;
            setField(sp2, stubPlayerCls, "testAlive", Boolean.TRUE);
            setField(sp2, stubPlayerCls, "testSpectator", Boolean.FALSE);
            setField(sp2, stubPlayerCls, "testInRange", Boolean.TRUE);

            net.minecraft.server.dedicated.DedicatedPlayerList plist =
                alloc(unsafe, net.minecraft.server.dedicated.DedicatedPlayerList.class);
            setField(plist, net.minecraft.server.players.PlayerList.class, "players", java.util.List.of(sp1, sp2));
            java.util.HashMap<java.util.UUID, net.minecraft.server.level.ServerPlayer> byUuid = new java.util.HashMap<>();
            byUuid.put(u1, sp1);
            byUuid.put(u2, sp2);
            setField(plist, net.minecraft.server.players.PlayerList.class, "playersByUUID", byUuid);
            setField(srv, net.minecraft.server.MinecraftServer.class, "playerList", plist);

            long mask = com.marrow.hostcore.HostAbi.HOOK_ENTITY_INTERACT
                | com.marrow.hostcore.HostAbi.HOOK_BLOCK_INTERACT
                | com.marrow.hostcore.HostAbi.HOOK_ITEM_ACTION;
            DispatchStubBackend be = new DispatchStubBackend(com.marrow.hostcore.NativeBackend.create(), mask);
            java.nio.file.Path tmpDir = java.nio.file.Files.createTempDirectory("marrow-kpw-ubl-");
            com.marrow.hostcore.HostCoreRuntime rt = new com.marrow.hostcore.HostCoreRuntime(
                be, tmpDir, com.marrow.hostcore.HostAbi.MC_26_4_1, true, false, true);
            java.lang.reflect.Field activeField = Mc264Adapter.class.getDeclaredField("active");
            activeField.setAccessible(true);
            Object prevActive = activeField.get(null);
            try {
                Mc264Adapter ad = new Mc264Adapter(rt);
                setField(ad, Mc264Adapter.class, "server", srv);
                activeField.set(null, ad);
                Mc264PlayerOps ops = ad.playerOps();
                rt.setBlockDefIdResolver(new com.marrow.hostcore.WorldEventGate.DefIdResolver() {
                    @Override public int resolveDefId(Object obj) { return 0; }
                    @Override public int resolveStateMeta(Object obj) { return 0; }
                });
                rt.setHostSyncCallHandler((op, in, inLen, out, outCap) ->
                    ops.handleSyncCall(srv, ad, op, in, inLen, out, outCap));
                check(rt.init(0L), "ubl: rt.init");
                check(be.syncHandler != null, "ubl: syncHandler bound");

                byte[] dummyPayload = new byte[com.marrow.hostcore.ServerEventCodec.ENTITY_INTERACT_EVENT_BYTES];
                boolean[] veto = { true };
                int[] interactCount = { 0 };
                int[] duringHookVanilla = { -1 };
                boolean[] sawNotInHostCall = { false };

                // 1. Veto from .BlockInteract prevents vanilla useItemOn when queued from .EntityInteract.
                be.onDispatch = hb -> {
                    if (hb == com.marrow.hostcore.HostAbi.HOOK_ENTITY_INTERACT) {
                        byte[] req = makeDeferredReq(101, 0, 2, 64, 0, 2);
                        byte[] out = new byte[1];
                        int rc = be.syncHandler.onHostSyncCall(
                            PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK, req, req.length, out, 1);
                        check(rc == 1 && out[0] == 1, "ubl: queued from ENTITY_INTERACT");
                        duringHookVanilla[0] = gm.vanillaCalls + gm.vetoedCalls;
                        return com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT;
                    }
                    if (hb == com.marrow.hostcore.HostAbi.HOOK_BLOCK_INTERACT) {
                        interactCount[0]++;
                        sawNotInHostCall[0] = !rt.isInHostCall();
                        return veto[0] ? com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT : 0;
                    }
                    return 0;
                };
                rt.dispatchServerEvent(com.marrow.hostcore.HostAbi.HOOK_ENTITY_INTERACT,
                    com.marrow.hostcore.ServerEventCodec.KIND_ENTITY_INTERACT,
                    dummyPayload, dummyPayload.length, 0, 2, 64, -1);
                check(duringHookVanilla[0] == 0, "ubl: did not run synchronously inside ENTITY_INTERACT");
                check(sawNotInHostCall[0], "ubl: .BlockInteract ran outside isInHostCall");
                check(interactCount[0] == 1, "ubl: .BlockInteract fired immediately after ENTITY_INTERACT");
                check(gm.vetoedCalls == 1 && gm.vanillaCalls == 0, "ubl: veto prevented vanilla useItemOn");
                check(ops.pendingDeferredUseBlockCount() == 0, "ubl: queue drained");

                // 2. Second deferred call to the SAME chest on the SAME tick still fires .BlockInteract and is vetoed.
                rt.dispatchServerEvent(com.marrow.hostcore.HostAbi.HOOK_ENTITY_INTERACT,
                    com.marrow.hostcore.ServerEventCodec.KIND_ENTITY_INTERACT,
                    dummyPayload, dummyPayload.length, 0, 2, 64, -1);
                check(interactCount[0] == 2, "ubl: same-tick dedup released so .BlockInteract re-fired");
                check(gm.vetoedCalls == 2 && gm.vanillaCalls == 0, "ubl: second same-tick veto still blocked useItemOn");

                // 3. Non-veto runs vanilla useItemOn immediately (no extra tick).
                veto[0] = false;
                rt.dispatchServerEvent(com.marrow.hostcore.HostAbi.HOOK_ENTITY_INTERACT,
                    com.marrow.hostcore.ServerEventCodec.KIND_ENTITY_INTERACT,
                    dummyPayload, dummyPayload.length, 0, 2, 64, -1);
                check(interactCount[0] == 3, "ubl: .BlockInteract fired for allowed click");
                check(gm.vanillaCalls == 1 && new net.minecraft.core.BlockPos(2, 64, 0).equals(gm.lastVanillaPos),
                    "ubl: non-veto executed vanilla useItemOn");

                // 4. Chain depth cap: .BlockInteract calling player_use_block_later stops at depth 4.
                java.util.ArrayList<Integer> seenDepths = new java.util.ArrayList<>();
                int[] chainAccepted = { 0 };
                int[] chainRefused = { 0 };
                be.onDispatch = hb -> {
                    if (hb == com.marrow.hostcore.HostAbi.HOOK_BLOCK_INTERACT) {
                        int d = rt.playerUseBlockDepth();
                        seenDepths.add(Integer.valueOf(d));
                        byte[] req = makeDeferredReq(101, 0, 10 + d, 64, 0, 2);
                        byte[] out = new byte[1];
                        int rc = be.syncHandler.onHostSyncCall(
                            PlayerOpsCodec.SYNC_OP_PLAYER_USE_BLOCK, req, req.length, out, 1);
                        check(rc == 1, "ubl: chain sync rc == 1");
                        if (out[0] == 1) chainAccepted[0]++;
                        else chainRefused[0]++;
                        return com.marrow.hostcore.HostAbi.OUT_CANCEL_EVENT;
                    }
                    return 0;
                };
                rt.onBlockEvent(false, false, com.marrow.hostcore.HostAbi.EV_BLOCK_INTERACT,
                    101L, 0, 9, 64, 0, 2, net.minecraft.world.level.block.Blocks.OAK_SIGN.defaultBlockState(),
                    0, false, null, 0, 0x9999L);
                check(seenDepths.equals(java.util.List.of(0, 1, 2, 3, 4)),
                    "ubl: chain depths 0..4, got " + seenDepths);
                check(chainAccepted[0] == 4 && chainRefused[0] == 1, "ubl: 4 accepted, 5th refused");
                check(rt.playerUseBlockDepth() == 0, "ubl: depth restored to 0 after chain");
                check(ops.pendingDeferredUseBlockCount() == 0, "ubl: chain queue empty");

                // 5. Enqueue guards: mcId 0, spectator, off-thread, queue cap 64.
                be.onDispatch = hb -> 0;
                byte[] out = new byte[1];
                check(Mc264PlayerOps.syncPlayerUseBlock(srv, ad, ops, makeDeferredReq(0, 0, 2, 64, 0, 2), 22, out, 1) == 1
                    && out[0] == 0, "ubl: mcId 0 rejected");
                setField(sp1, stubPlayerCls, "testSpectator", Boolean.TRUE);
                check(Mc264PlayerOps.syncPlayerUseBlock(srv, ad, ops, makeDeferredReq(101, 0, 2, 64, 0, 2), 22, out, 1) == 1
                    && out[0] == 0, "ubl: spectator rejected at enqueue");
                setField(sp1, stubPlayerCls, "testSpectator", Boolean.FALSE);
                setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", new Thread("ubl-other"));
                check(Mc264PlayerOps.syncPlayerUseBlock(srv, ad, ops, makeDeferredReq(101, 0, 2, 64, 0, 2), 22, out, 1) == 1
                    && out[0] == 0, "ubl: off-thread rejected");
                setField(srv, net.minecraft.server.MinecraftServer.class, "serverThread", Thread.currentThread());

                for (int i = 0; i < PlayerOpsCodec.PLAYER_USE_BLOCK_MAX_PENDING; i++) {
                    int rc = Mc264PlayerOps.syncPlayerUseBlock(srv, ad, ops, makeDeferredReq(101, 0, 2, 64, 0, 2), 22, out, 1);
                    check(rc == 1 && out[0] == 1, "ubl: enqueue #" + i);
                }
                check(Mc264PlayerOps.syncPlayerUseBlock(srv, ad, ops, makeDeferredReq(101, 0, 2, 64, 0, 2), 22, out, 1) == 1
                    && out[0] == 0, "ubl: 65th enqueue rejected");

                // 6. Disconnect / world load / server stop / uninstall / serverStopping clearing.
                ops.onWorldLoad();
                check(ops.pendingDeferredUseBlockCount() == 0, "ubl: onWorldLoad cleared queue");
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, new net.minecraft.core.BlockPos(2, 64, 0), net.minecraft.core.Direction.NORTH), "ubl: q sp1");
                check(ops.enqueuePlayerUseBlock(srv, ad, sp2, overworld, 0, new net.minecraft.core.BlockPos(2, 64, 0), net.minecraft.core.Direction.NORTH), "ubl: q sp2");
                ops.onPlayerLeave(sp1);
                check(ops.pendingDeferredUseBlockCount() == 1, "ubl: onPlayerLeave removed only sp1");
                ops.onServerStop();
                check(ops.pendingDeferredUseBlockCount() == 0, "ubl: onServerStop cleared queue");
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, new net.minecraft.core.BlockPos(2, 64, 0), net.minecraft.core.Direction.NORTH), "ubl: q before detach");
                ops.onDetach();
                check(ops.pendingDeferredUseBlockCount() == 0, "ubl: onDetach cleared queue");
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, new net.minecraft.core.BlockPos(2, 64, 0), net.minecraft.core.Direction.NORTH), "ubl: q before stopping");
                setField(ad, Mc264Adapter.class, "serverStopping", Boolean.TRUE);
                check(ops.drainDeferredUseBlocks(srv, ad) == 0 && ops.pendingDeferredUseBlockCount() == 0,
                    "ubl: drain clears queue when serverStopping");
                setField(ad, Mc264Adapter.class, "serverStopping", Boolean.FALSE);

                // 7. Drain-time re-validation (each mutation happens between enqueue and drain).
                net.minecraft.core.BlockPos target = new net.minecraft.core.BlockPos(2, 64, 0);
                int beforeVanilla = gm.vanillaCalls;

                // 7a. Player becomes spectator
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval spec q");
                gm.mode = net.minecraft.world.level.GameType.SPECTATOR;
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops spectator");
                gm.mode = net.minecraft.world.level.GameType.SURVIVAL;

                // 7b. Player disconnects (without onPlayerLeave yet)
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval disc q");
                setField(sp1, net.minecraft.server.level.ServerPlayer.class, "disconnected", Boolean.TRUE);
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops disconnected");
                setField(sp1, net.minecraft.server.level.ServerPlayer.class, "disconnected", Boolean.FALSE);

                // 7c. Player dies
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval dead q");
                setField(sp1, stubPlayerCls, "testAlive", Boolean.FALSE);
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops dead");
                setField(sp1, stubPlayerCls, "testAlive", Boolean.TRUE);

                // 7d. Player changes dimension
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval dim q");
                setField(sp1, net.minecraft.world.entity.Entity.class, "level", nether);
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops wrong dim");
                setField(sp1, net.minecraft.world.entity.Entity.class, "level", overworld);

                // 7e. Player moves out of reach
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval reach q");
                setField(sp1, stubPlayerCls, "testInRange", Boolean.FALSE);
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops out of reach");
                setField(sp1, stubPlayerCls, "testInRange", Boolean.TRUE);

                // 7f. Spawn protection denies
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval mayInteract q");
                overworld.mayInteract = false;
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops !mayInteract");
                overworld.mayInteract = true;

                // 7g. Chunk unloaded
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval chunk q");
                cache.loaded = false;
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops unloaded chunk");
                cache.loaded = true;

                // 7h. Outside build height / world bounds
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval bounds q");
                overworld.inBounds = false;
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops out of bounds");
                overworld.inBounds = true;

                // 7i. Outside world border
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval border q");
                overworld.border.setSize(1.0d);
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops outside world border");
                overworld.border.setSize(1000.0d);

                // 7j. Player removed from PlayerList (UUID lookup misses)
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: reval uuid q");
                byUuid.remove(u1);
                check(ops.drainDeferredUseBlocks(srv, ad) == 0, "ubl: reval drops missing UUID");
                byUuid.put(u1, sp1);

                check(gm.vanillaCalls == beforeVanilla, "ubl: zero vanilla calls across all failed re-validations");

                // 8. Safety-net drain executes valid queued entry directly.
                check(ops.enqueuePlayerUseBlock(srv, ad, sp1, overworld, 0, target, net.minecraft.core.Direction.NORTH), "ubl: safety-net q");
                check(ops.drainDeferredUseBlocks(srv, ad) == 1 && gm.vanillaCalls == beforeVanilla + 1,
                    "ubl: safety-net drain executes valid entry");
            } finally {
                activeField.set(null, prevActive);
                rt.shutdown();
            }
        }
    }

    public static void main(String[] args) {
        testPlayerTeamCodecAndFormatting();
        testCameraMatricesAndEffects();
        testMouseKeybindAndVisualFlags();
        testPlayerOpenMenuTracker();
        testPlayerSetGameMode();
        testPlayerUseBlock();
        testPlayerUseBlockLater();
        testPlayerSave();
        testPlayerPlaceFromSlot();
        testPlayerRespawn();
        testClientJsonMessages();
        boolean ranBoot = false;
        if (hasClientJsonBootstrapDeps()) {
            ClientJsonBootstrapChecks.run();
            PlayerSaveBootstrapChecks.run();
            PlaceFromSlotBootstrapChecks.run();
            PlayerUseBlockLaterBootstrapChecks.run();
            ranBoot = true;
        }
        System.out.println("[Mc264PillarKPwTest] PASS (" + checks + " checks, clientJsonBootstrap=" + ranBoot + ")");
    }
}