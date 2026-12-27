package com.marrow.mc264;

import java.util.List;
import net.minecraft.client.gui.components.AbstractWidget;

/**
 * Client-only layout helper for {@code BeaconScreen.init()} when {@code MEXT}/{@code MBEF} v1 adds
 * extra beacon-menu effects.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES} so dedicated servers never
 * load {@code net.minecraft.client.*} classes.
 *
 * <p>Minecraft {@code 26.4.1} {@code beacon.png} ({@code 230x219}) geometry:
 * <ul>
 *   <li>Primary well (levels 1..3): {@code x = 10..114}, tier pyramid icon {@code x = 18..36},
 *       divider {@code x = 115..116}, rows at {@code y = 22, 47, 72} ({@code 22x22} buttons).
 *       {@code 1..3} buttons keep exact vanilla centering ({@code x = 76}, stride {@code 24},
 *       {@code 41..110} for 3). {@code 4} buttons use stride {@code 23} ({@code x = 22..112}).
 *       {@code 5+} buttons compact inside {@code x = 11..113} so nothing clips off the panel.</li>
 *   <li>Secondary well (level 4): {@code x = 117..219}, pyramid icon {@code y = 22..41}, open area
 *       {@code y = 42..97}. {@code 1..4} buttons (including Regeneration and the {@code II} upgrade)
 *       keep exact vanilla single-row centering at {@code y = 47} ({@code x = 120..213} for 4).
 *       {@code 5..8} buttons wrap cleanly onto 2 rows ({@code y = 47} and {@code y = 72}, up to 4
 *       per row, zero overlap). {@code 9+} split across those 2 rows and compact inside
 *       {@code x = 118..218}.</li>
 * </ul>
 */
public final class Mc264BeaconEffectsClient {
    static final int BUTTON_SIZE = 22;
    static final int VANILLA_GAP = 2;
    static final int VANILLA_STRIDE = BUTTON_SIZE + VANILLA_GAP;
    static final int PRIMARY_CENTER_X = 76;
    static final int PRIMARY_ROW_Y0 = 22;
    static final int ROW_STEP_Y = 25;
    static final int PRIMARY_CLEAN_MAX = 3;
    static final int PRIMARY_FOUR_START_X = 22;
    static final int PRIMARY_FOUR_STRIDE = 23;
    static final int PRIMARY_COMPACT_MIN_X = 11;
    static final int PRIMARY_COMPACT_MAX_RIGHT = 113;

    static final int SECONDARY_CENTER_X = 167;
    static final int SECONDARY_ROW_Y0 = 47;
    static final int SECONDARY_PER_ROW = 4;
    static final int SECONDARY_COMPACT_MIN_X = 118;
    static final int SECONDARY_COMPACT_MAX_RIGHT = 218;

    private Mc264BeaconEffectsClient() {}

    /** Computes the {@code leftPos}-relative X coordinate for button {@code index} in a primary row of {@code count}. */
    static int computePrimaryRowX(int count, int index) {
        if (count <= PRIMARY_CLEAN_MAX) {
            int rowWidth = count * BUTTON_SIZE + Math.max(0, count - 1) * VANILLA_GAP;
            return PRIMARY_CENTER_X + index * VANILLA_STRIDE - rowWidth / 2;
        }
        if (count == 4) {
            return PRIMARY_FOUR_START_X + index * PRIMARY_FOUR_STRIDE;
        }
        int span = (PRIMARY_COMPACT_MAX_RIGHT - PRIMARY_COMPACT_MIN_X + 1) - BUTTON_SIZE;
        return PRIMARY_COMPACT_MIN_X + (index * span) / (count - 1);
    }

    /**
     * Computes the {@code (leftPos, topPos)}-relative position packed as {@code (relX << 16) | (relY & 0xFFFF)}
     * for button {@code index} in the level-4 secondary panel (of {@code totalCount} buttons including
     * the {@code II} upgrade button).
     */
    static int computeSecondaryPos(int totalCount, int index) {
        final int row;
        final int rowCount;
        final int col;
        if (totalCount <= SECONDARY_PER_ROW) {
            row = 0;
            rowCount = totalCount;
            col = index;
        } else {
            int row0 = totalCount <= SECONDARY_PER_ROW * 2
                ? SECONDARY_PER_ROW
                : (totalCount + 1) / 2;
            if (index < row0) {
                row = 0;
                rowCount = row0;
                col = index;
            } else {
                row = 1;
                rowCount = totalCount - row0;
                col = index - row0;
            }
        }
        final int rx;
        if (rowCount <= SECONDARY_PER_ROW) {
            int rowWidth = rowCount * BUTTON_SIZE + Math.max(0, rowCount - 1) * VANILLA_GAP;
            rx = SECONDARY_CENTER_X + col * VANILLA_STRIDE - rowWidth / 2;
        } else {
            int span = (SECONDARY_COMPACT_MAX_RIGHT - SECONDARY_COMPACT_MIN_X + 1) - BUTTON_SIZE;
            rx = SECONDARY_COMPACT_MIN_X + (col * span) / (rowCount - 1);
        }
        int ry = SECONDARY_ROW_Y0 + row * ROW_STEP_Y;
        return (rx << 16) | (ry & 0xFFFF);
    }

    /** Tail hook on {@code BeaconScreen.init()}: compacts/wraps overflowing beacon power rows in place. */
    public static void layoutButtons(List<?> beaconButtons, int leftPos, int topPos) {
        if (!Mc264BeaconEffects.isActive() || beaconButtons == null) {
            return;
        }
        int[] sizes = Mc264BeaconEffects.effectiveTierSizes();
        if (sizes == null || sizes.length != 4) {
            return;
        }
        int secTotal = sizes[3] + 1; // tier-4 effects + BeaconUpgradePowerButton
        int totalPower = sizes[0] + sizes[1] + sizes[2] + secTotal;
        if (beaconButtons.size() < totalPower) {
            return;
        }
        int cursor = 0;
        for (int tier = 0; tier < 3; tier++) {
            int count = sizes[tier];
            if (count > PRIMARY_CLEAN_MAX) {
                int y = topPos + PRIMARY_ROW_Y0 + tier * ROW_STEP_Y;
                for (int i = 0; i < count; i++) {
                    Object obj = beaconButtons.get(cursor + i);
                    if (obj instanceof AbstractWidget w) {
                        w.setX(leftPos + computePrimaryRowX(count, i));
                        w.setY(y);
                    }
                }
            }
            cursor += count;
        }
        if (secTotal > SECONDARY_PER_ROW) {
            for (int i = 0; i < secTotal; i++) {
                Object obj = beaconButtons.get(cursor + i);
                if (obj instanceof AbstractWidget w) {
                    int packed = computeSecondaryPos(secTotal, i);
                    w.setX(leftPos + (packed >> 16));
                    w.setY(topPos + (short) (packed & 0xFFFF));
                }
            }
        }
    }
}
