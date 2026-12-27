package com.marrow.mc264;

import com.marrow.hostcore.ContainerScreenAccess;
import com.marrow.mc264.Mc264LargeContainers.MarrowLargeContainerMenu;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.components.inventory.SlotWidget;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.MenuType;
import net.minecraft.world.inventory.Slot;

/**
 * Client-only Minecraft-native scrollable 9x6 container screen for
 * {@link MarrowLargeContainerMenu} ({@code 7..56} rows, {@code 63..504} slots).
 *
 * <p>Uses classic vanilla light-stone geometry snapped to the integer GUI pixel grid: {@code 1px}
 * black outline with stepped notched corners, {@code 2px} {@code #FFFFFF}/{@code #555555} bevels
 * over {@code #C6C6C6}, recessed {@code #373737}/{@code #FFFFFF}/{@code #8B8B8B} slot wells, and
 * vanilla's {@code container/creative_inventory/scroller} ({@code 12x15}) thumb sprite.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class MarrowLargeContainerScreen extends AbstractContainerScreen<MarrowLargeContainerMenu> {
    static final int IMAGE_WIDTH = 194;
    static final int IMAGE_HEIGHT = 114 + Mc264LargeContainers.VISIBLE_ROWS * 18; // 222
    static final int SLOT_SIZE = 18;
    static final int GRID_WELL_X = 7;
    static final int GRID_WELL_Y = 17;
    static final int PLAYER_WELL_Y = MarrowLargeContainerMenu.PLAYER_INV_Y - 1; // 138
    static final int HOTBAR_WELL_Y = PLAYER_WELL_Y + 58; // 196
    static final int SCROLL_WELL_X = GRID_WELL_X + Mc264LargeContainers.COLS * SLOT_SIZE + 4; // 173
    static final int SCROLL_WELL_Y = GRID_WELL_Y; // 17
    static final int SCROLL_WELL_W = 14;
    static final int SCROLL_WELL_H = Mc264LargeContainers.VISIBLE_ROWS * SLOT_SIZE; // 108
    static final int SCROLL_TRACK_X = SCROLL_WELL_X + 1; // 174
    static final int SCROLL_TRACK_Y = SCROLL_WELL_Y + 1; // 18
    static final int SCROLL_TRACK_H = SCROLL_WELL_H - 2; // 106
    static final int SCROLLER_W = 12;
    static final int SCROLLER_H = 15;

    private static final int COL_OUTLINE = 0xFF000000;
    private static final int COL_PANEL = 0xFFC6C6C6;
    private static final int COL_BEVEL_LIGHT = 0xFFFFFFFF;
    private static final int COL_BEVEL_DARK = 0xFF555555;
    private static final int COL_SLOT_BG = 0xFF8B8B8B;
    private static final int COL_SLOT_TL = 0xFF373737;
    private static final int COL_SLOT_BR = 0xFFFFFFFF;

    private static final Identifier SCROLLER_SPRITE =
        Identifier.withDefaultNamespace("container/creative_inventory/scroller");

    private int scrollRow;
    private boolean scrolling;

    /** Constructs the scrollable 9x6 screen for {@code menu}. */
    public MarrowLargeContainerScreen(MarrowLargeContainerMenu menu, Inventory playerInv, Component title) {
        super(menu, playerInv, title, IMAGE_WIDTH, IMAGE_HEIGHT);
        this.inventoryLabelY = this.imageHeight - 94;
    }

    /**
     * {@code HEAD_VETO} on {@code MenuScreens.create}. Always consumes any pending row count for
     * {@code containerId} so stale entries never leak across wrapped container IDs.
     */
    public static boolean tryOpen(MenuType<?> type, Minecraft mc, int containerId, Component title) {
        int rows = Mc264LargeContainers.consumePendingOpen(containerId);
        if (rows < Mc264LargeContainers.MIN_LARGE_ROWS
            || rows > Mc264LargeContainers.MAX_LARGE_ROWS
            || type != MenuType.GENERIC_9x6
            || mc == null || mc.player == null || mc.gui == null) {
            return false;
        }
        Inventory inv = mc.player.getInventory();
        MarrowLargeContainerMenu menu = new MarrowLargeContainerMenu(
            containerId, inv, new SimpleContainer(rows * Mc264LargeContainers.COLS), rows);
        MarrowLargeContainerScreen screen = new MarrowLargeContainerScreen(menu, inv, title);
        mc.player.containerMenu = menu;
        mc.gui.setScreen(screen);
        return true;
    }

    /** Computes the integer pixel Y offset ({@code 0..91}) of the {@code 12x15} scrollbar thumb. */
    static int thumbOffsetY(int scrollRow, int maxScrollRow) {
        if (maxScrollRow <= 0) {
            return 0;
        }
        int travel = SCROLL_TRACK_H - SCROLLER_H;
        int clamped = Math.clamp(scrollRow, 0, maxScrollRow);
        return Math.clamp(Math.round((float) clamped * (float) travel / (float) maxScrollRow), 0, travel);
    }

    /** Maps a pointer Y coordinate on the scrollbar track to a clamped top scroll row. */
    static int rowForMouseY(double mouseY, int trackTop, int maxScrollRow) {
        if (maxScrollRow <= 0) {
            return 0;
        }
        int travel = SCROLL_TRACK_H - SCROLLER_H;
        double frac = (mouseY - trackTop - SCROLLER_H * 0.5) / (double) travel;
        if (frac <= 0.0) return 0;
        if (frac >= 1.0) return maxScrollRow;
        return Math.clamp((int) Math.round(frac * maxScrollRow), 0, maxScrollRow);
    }

    /** Converts a vertical mouse-wheel delta into a signed row offset (positive scrolls down). */
    static int scrollDeltaForWheel(double dy) {
        if (!Double.isFinite(dy) || dy == 0.0) {
            return 0;
        }
        int mag = Math.max(1, (int) Math.round(Math.abs(dy)));
        return dy > 0.0 ? -mag : mag;
    }

    int scrollRow() {
        return scrollRow;
    }

    private boolean isDraggingQuickCraft() {
        if (!this.quickCraftSlots.isEmpty()) {
            return true;
        }
        return ((Object) this) instanceof ContainerScreenAccess acc && acc.marrow$isQuickCrafting();
    }

    boolean setScrollRow(int nextRow) {
        int clamped = Math.clamp(nextRow, 0, this.menu.getMaxScrollRow());
        if (clamped == this.scrollRow || isDraggingQuickCraft()) {
            return false;
        }
        this.scrollRow = clamped;
        if (this.minecraft != null) {
            updateSlotWidgets();
        }
        return true;
    }

    private boolean insideScrollbar(double mouseX, double mouseY) {
        int x0 = this.leftPos + SCROLL_TRACK_X;
        int y0 = this.topPos + SCROLL_TRACK_Y;
        return mouseX >= x0 && mouseX < x0 + SCROLLER_W
            && mouseY >= y0 && mouseY < y0 + SCROLL_TRACK_H;
    }

    @Override
    protected void updateSlotWidgets() {
        int containerSlots = this.menu.getContainerSlotCount();
        int totalSlots = this.menu.slots.size();
        int first = this.scrollRow * Mc264LargeContainers.COLS;
        int end = Math.min(containerSlots, first + Mc264LargeContainers.VANILLA_MAX_SLOTS);
        int shiftedTop = this.topPos - this.scrollRow * SLOT_SIZE;
        SlotWidget.TooltipProvider tooltip = SlotWidget.defaultTooltip(this.minecraft);
        List<SlotWidget> widgets = new ArrayList<>((end - first) + (totalSlots - containerSlots));
        for (int i = first; i < end; i++) {
            Slot slot = this.menu.slots.get(i);
            widgets.add(new SlotWidget(slot, this.minecraft, this.imageWidth, this.leftPos, shiftedTop, tooltip));
        }
        for (int i = containerSlots; i < totalSlots; i++) {
            Slot slot = this.menu.slots.get(i);
            widgets.add(new SlotWidget(slot, this.minecraft, this.imageWidth, this.leftPos, this.topPos, tooltip));
        }
        setSlotWidgets(widgets);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (super.mouseScrolled(mouseX, mouseY, scrollX, scrollY)) {
            return true;
        }
        int delta = scrollDeltaForWheel(scrollY);
        if (delta == 0) {
            return false;
        }
        setScrollRow(this.scrollRow + delta);
        return true;
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.isLeftMouse() && insideScrollbar(event.x(), event.y()) && !isDraggingQuickCraft()) {
            this.scrolling = true;
            setScrollRow(rowForMouseY(event.y(), this.topPos + SCROLL_TRACK_Y, this.menu.getMaxScrollRow()));
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double dragX, double dragY) {
        if (this.scrolling) {
            setScrollRow(rowForMouseY(event.y(), this.topPos + SCROLL_TRACK_Y, this.menu.getMaxScrollRow()));
            return true;
        }
        return super.mouseDragged(event, dragX, dragY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (this.scrolling && event.isLeftMouse()) {
            this.scrolling = false;
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor g) {
        super.extractBackground(g);
        int x = this.leftPos;
        int y = this.topPos;
        drawStonePanel(g, x, y, this.imageWidth, this.imageHeight);

        // 6x9 visible container slot wells.
        for (int r = 0; r < Mc264LargeContainers.VISIBLE_ROWS; r++) {
            int sy = y + GRID_WELL_Y + r * SLOT_SIZE;
            for (int c = 0; c < Mc264LargeContainers.COLS; c++) {
                drawRecessedWell(g, x + GRID_WELL_X + c * SLOT_SIZE, sy, SLOT_SIZE, SLOT_SIZE);
            }
        }

        // Scrollbar recessed well + vanilla 12x15 beveled scroller thumb.
        drawRecessedWell(g, x + SCROLL_WELL_X, y + SCROLL_WELL_Y, SCROLL_WELL_W, SCROLL_WELL_H);
        int thumbY = y + SCROLL_TRACK_Y + thumbOffsetY(this.scrollRow, this.menu.getMaxScrollRow());
        g.blitSprite(GuiPipeline.TEXTURED, SCROLLER_SPRITE, x + SCROLL_TRACK_X, thumbY, SCROLLER_W, SCROLLER_H);

        // 3x9 player inventory + 1x9 hotbar slot wells.
        for (int r = 0; r < 3; r++) {
            int sy = y + PLAYER_WELL_Y + r * SLOT_SIZE;
            for (int c = 0; c < Mc264LargeContainers.COLS; c++) {
                drawRecessedWell(g, x + GRID_WELL_X + c * SLOT_SIZE, sy, SLOT_SIZE, SLOT_SIZE);
            }
        }
        int hy = y + HOTBAR_WELL_Y;
        for (int c = 0; c < Mc264LargeContainers.COLS; c++) {
            drawRecessedWell(g, x + GRID_WELL_X + c * SLOT_SIZE, hy, SLOT_SIZE, SLOT_SIZE);
        }
    }

    private static void drawStonePanel(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        int x1 = x + w;
        int y1 = y + h;
        // 1px black outer outline with stepped 1px notched corners.
        g.fill(x + 2, y, x1 - 2, y + 1, COL_OUTLINE);
        g.fill(x + 2, y1 - 1, x1 - 2, y1, COL_OUTLINE);
        g.fill(x, y + 2, x + 1, y1 - 2, COL_OUTLINE);
        g.fill(x1 - 1, y + 2, x1, y1 - 2, COL_OUTLINE);
        g.fill(x + 1, y + 1, x + 2, y + 2, COL_OUTLINE);
        g.fill(x1 - 2, y + 1, x1 - 1, y + 2, COL_OUTLINE);
        g.fill(x + 1, y1 - 2, x + 2, y1 - 1, COL_OUTLINE);
        g.fill(x1 - 2, y1 - 2, x1 - 1, y1 - 1, COL_OUTLINE);
        // Classic #C6C6C6 stone face.
        g.fill(x + 2, y + 1, x1 - 2, y1 - 1, COL_PANEL);
        g.fill(x + 1, y + 2, x1 - 1, y1 - 2, COL_PANEL);
        // 2px top-left light bevel (#FFFFFF) and bottom-right dark bevel (#555555).
        g.fill(x + 2, y + 1, x1 - 3, y + 3, COL_BEVEL_LIGHT);
        g.fill(x + 1, y + 2, x + 3, y1 - 3, COL_BEVEL_LIGHT);
        g.fill(x + 3, y1 - 3, x1 - 2, y1 - 1, COL_BEVEL_DARK);
        g.fill(x1 - 3, y + 3, x1 - 1, y1 - 2, COL_BEVEL_DARK);
        // Clean diagonal miter pixels at top-right and bottom-left bevel joins.
        g.fill(x1 - 3, y + 2, x1 - 2, y + 3, COL_PANEL);
        g.fill(x + 2, y1 - 3, x + 3, y1 - 2, COL_PANEL);
    }

    private static void drawRecessedWell(GuiGraphicsExtractor g, int x, int y, int w, int h) {
        int x1 = x + w;
        int y1 = y + h;
        g.fill(x, y, x1, y1, COL_SLOT_BG);
        g.fill(x, y, x1 - 1, y + 1, COL_SLOT_TL);
        g.fill(x, y, x + 1, y1 - 1, COL_SLOT_TL);
        g.fill(x + 1, y1 - 1, x1, y1, COL_SLOT_BR);
        g.fill(x1 - 1, y + 1, x1, y1, COL_SLOT_BR);
    }
}
