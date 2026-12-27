package com.marrow.hostcore;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/**
 * Unit tests for the loader-owned "Mods" menu button records: an {@code MSA1_SET_MENU_BUTTON}
 * record owned by {@code -1} ({@code NO_ACTIVE_MOD_SLOT}) may open a reserved built-in screen
 * ({@code 0xFF01}+), while a mod-owned record still may not.
 */
public final class ModsMenuButtonTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(long expected, long actual, String msg) {
        check(expected == actual, msg + " (expected=" + expected + ", actual=" + actual + ")");
    }

    private static ByteBuffer str(ByteBuffer bb, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        bb.putInt(b.length).put(b);
        return bb;
    }

    private static byte[] setButtonRecord(
        int owner, long idHash, int target, int placement, int openScreenId, int actionId,
        String anchor, String label, String tooltip
    ) {
        ByteBuffer bb = ByteBuffer.allocate(512).order(ByteOrder.LITTLE_ENDIAN);
        bb.putInt(ScreenMetaCodec.MSA1_MAGIC).putShort((short) 1)
            .putShort((short) ScreenMetaCodec.ACT_SET_MENU_BUTTON).putInt(owner);
        bb.putLong(idHash);
        bb.put((byte) target).put((byte) placement).put((byte) 0).put((byte) 0);
        bb.putShort((short) openScreenId).putShort((short) 0).putInt(actionId);
        str(bb, anchor);
        str(bb, label);
        str(bb, tooltip);
        str(bb, "");
        str(bb, "");
        str(bb, "");
        byte[] out = new byte[bb.position()];
        System.arraycopy(bb.array(), 0, out, 0, out.length);
        return out;
    }

    public static void main(String[] args) {
        long titleHash = 0x1122_3344_5566_7788L;
        // Loader-owned title button: owner -1 may point at the built-in workbench screen.
        byte[] loaderTitle = setButtonRecord(
            -1, titleHash, ScreenMetaCodec.TARGET_TITLE, ScreenMetaCodec.PLACE_SPLIT_RIGHT_OF_KEY,
            ScreenMetaCodec.BUILTIN_SCREEN_WORKBENCH, 0, "menu.singleplayer", "Mods", "Loaded Marrow mods");
        ScreenMetaCodec.ScreenAction act = ScreenMetaCodec.decodeAction(loaderTitle, loaderTitle.length);
        check(act != null, "loader-owned title button decodes");
        checkEq(ScreenMetaCodec.ACT_SET_MENU_BUTTON, act.kind(), "title button kind");
        checkEq(-1, act.ownerSlot(), "title button owner");
        ScreenMetaCodec.MenuButton tb = act.button();
        check(tb != null, "title button payload");
        checkEq(titleHash, tb.idHash(), "title button id hash");
        checkEq(ScreenMetaCodec.TARGET_TITLE, tb.target(), "title button target");
        checkEq(ScreenMetaCodec.PLACE_SPLIT_RIGHT_OF_KEY, tb.placement(), "title button placement");
        checkEq(ScreenMetaCodec.BUILTIN_SCREEN_WORKBENCH, tb.openScreenId(), "title button open screen");
        checkEq(0, tb.actionId(), "title button action");
        check("menu.singleplayer".equals(tb.anchorKey()), "title button anchor");
        check("Mods".equals(tb.label()), "title button label");
        check("Loaded Marrow mods".equals(tb.tooltip()), "title button tooltip");

        // Loader-owned pause button: full-width row after the pause icon row.
        byte[] loaderPause = setButtonRecord(
            -1, titleHash ^ 1L, ScreenMetaCodec.TARGET_PAUSE, ScreenMetaCodec.PLACE_FULL_ROW_AFTER_ICONS,
            ScreenMetaCodec.BUILTIN_SCREEN_WORKBENCH, 0, "", "Mods", "Loaded Marrow mods");
        act = ScreenMetaCodec.decodeAction(loaderPause, loaderPause.length);
        check(act != null && act.button() != null, "loader-owned pause button decodes");
        checkEq(ScreenMetaCodec.TARGET_PAUSE, act.button().target(), "pause button target");
        checkEq(ScreenMetaCodec.PLACE_FULL_ROW_AFTER_ICONS, act.button().placement(), "pause button placement");
        checkEq(ScreenMetaCodec.BUILTIN_SCREEN_WORKBENCH, act.button().openScreenId(), "pause button open screen");

        // A mod-owned button still cannot open a reserved built-in screen.
        byte[] modOwned = setButtonRecord(
            3, titleHash, ScreenMetaCodec.TARGET_TITLE, ScreenMetaCodec.PLACE_SPLIT_RIGHT_OF_KEY,
            ScreenMetaCodec.BUILTIN_SCREEN_WORKBENCH, 0, "menu.singleplayer", "Mods", "");
        check(ScreenMetaCodec.decodeAction(modOwned, modOwned.length) == null,
            "mod-owned button cannot open a built-in screen");

        // Mod-owned buttons with ordinary screen ids keep working.
        byte[] modScreen = setButtonRecord(
            3, titleHash, ScreenMetaCodec.TARGET_TITLE, ScreenMetaCodec.PLACE_SPLIT_RIGHT_OF_KEY,
            0x0042, 0, "menu.singleplayer", "Config", "");
        act = ScreenMetaCodec.decodeAction(modScreen, modScreen.length);
        check(act != null && act.button() != null && act.button().openScreenId() == 0x0042,
            "mod-owned button with an ordinary screen id still decodes");

        System.out.println("[ModsMenuButtonTest] PASS (" + checks + " checks)");
    }
}
