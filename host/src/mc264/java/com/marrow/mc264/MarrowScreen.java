package com.marrow.mc264;

import java.nio.file.Path;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.network.chat.Component;

/**
 * Vanilla {@link Screen} installed while a Marrow mod screen is open (both in-world and on
 * {@code TitleScreen} when {@code mc.level == null}).
 *
 * <p>Keeping a real {@code Screen} active on {@code Minecraft.gui} prevents vanilla
 * {@code MouseHandler} from re-grabbing the cursor on click, keeps camera look and world
 * attack/use/movement keybinds suppressed, releases held keys on open, preserves an optional
 * {@code parentScreen} for clean return-to-menu, supports pausing and vanilla menu backgrounds,
 * and suspends/resumes cleanly across vanilla child screens ({@code OptionsScreen},
 * {@code ConfirmLinkScreen}, {@code CreditsAndAttributionScreen}).
 */
final class MarrowScreen extends Screen {
    private final Mc264Adapter adapter;
    private Screen parentScreen;
    private boolean parentIsSuspendedEditor;
    private GuiEventListener parentSavedFocus;
    private Object parentSavedLevel;
    private final boolean pausesGame;
    private final boolean menuBackground;

    MarrowScreen(Mc264Adapter adapter) {
        this(adapter, null, false, false);
    }

    MarrowScreen(Mc264Adapter adapter, Screen parentScreen, boolean pausesGame, boolean menuBackground) {
        super(Component.empty());
        this.adapter = adapter;
        this.parentScreen = parentScreen instanceof MarrowScreen ? null : parentScreen;
        this.pausesGame = pausesGame;
        this.menuBackground = menuBackground;
    }

    /** Installs a {@code MarrowScreen} inside this client-only class so dedicated servers can verify {@link Mc264Adapter}. */
    static void open(Minecraft mc, Mc264Adapter adapter) {
        open(mc, adapter, null, false, false);
    }

    static void open(Minecraft mc, Mc264Adapter adapter, Screen parent, boolean pausesGame, boolean menuBackground) {
        open(mc, adapter, parent, pausesGame, menuBackground, false);
    }

    static void open(
        Minecraft mc,
        Mc264Adapter adapter,
        Screen parent,
        boolean pausesGame,
        boolean menuBackground,
        boolean suspendEditor
    ) {
        Screen cur = mc.gui.screen();
        Mc264Wearables.captureParentScreen(parent != null ? parent : cur);
        MarrowScreen next = new MarrowScreen(adapter, parent, pausesGame, menuBackground);
        if (suspendEditor && parent != null && parent == cur && !(parent instanceof MarrowScreen)) {
            next.parentIsSuspendedEditor = true;
            next.parentSavedFocus = parent.getFocused();
            next.parentSavedLevel = mc.level;
            Mc264ScreenHooks.setSuspendingEditor(parent);
            try {
                mc.gui.setScreen(next);
            } finally {
                Mc264ScreenHooks.setSuspendingEditor(null);
            }
            return;
        }
        mc.gui.setScreen(next);
    }

    /** Closes the active {@code MarrowScreen}, restoring {@code parentScreen} (or a fresh {@link TitleScreen} when offline). */
    static boolean close(Minecraft mc) {
        Screen cur = mc.gui.screen();
        Screen parent = null;
        boolean suspended = false;
        GuiEventListener savedFocus = null;
        Object savedLevel = null;
        if (cur instanceof MarrowScreen ms) {
            parent = ms.parentScreen;
            suspended = ms.parentIsSuspendedEditor;
            savedFocus = ms.parentSavedFocus;
            savedLevel = ms.parentSavedLevel;
            ms.clearParentFields();
        }
        if (parent != null) {
            if (suspended) {
                if (Mc264ScreenHooks.isEditorParentStillValid(mc, parent, savedLevel)) {
                    int prevW = parent.width;
                    int prevH = parent.height;
                    Mc264ScreenHooks.setResumingEditor(parent);
                    try {
                        mc.gui.setScreen(parent);
                    } finally {
                        Mc264ScreenHooks.setResumingEditor(null);
                    }
                    if (mc.gui.screen() == parent && parent.width == prevW && parent.height == prevH && savedFocus != null) {
                        parent.setFocused(savedFocus);
                        savedFocus.setFocused(true);
                    }
                    return true;
                }
                discardSuspendedEditor(mc, parent, savedLevel);
            } else {
                mc.gui.setScreen(parent);
                return true;
            }
        }
        if (mc.level == null) {
            mc.gui.setScreen(new TitleScreen());
            return true;
        }
        mc.gui.setScreen(null);
        return false;
    }

    /** Clears any retained {@code parentScreen} on disconnect/world unload so stale screens never leak. */
    static void clearParent(Minecraft mc) {
        if (mc != null && mc.gui != null && mc.gui.screen() instanceof MarrowScreen ms) {
            ms.clearParentFields();
        }
    }

    /** Drops a suspended editor parent on dimension/world swap without firing stale packets into the new level. */
    static void clearSuspendedEditorParent(Minecraft mc) {
        if (mc != null && mc.gui != null && mc.gui.screen() instanceof MarrowScreen ms && ms.parentIsSuspendedEditor) {
            ms.clearParentFields();
        }
    }

    private void clearParentFields() {
        this.parentScreen = null;
        this.parentIsSuspendedEditor = false;
        this.parentSavedFocus = null;
        this.parentSavedLevel = null;
    }

    private static void discardSuspendedEditor(Minecraft mc, Screen parent, Object savedLevel) {
        if (parent == null || mc == null || mc.level == null || mc.level != savedLevel) {
            return;
        }
        parent.removed();
    }

    static boolean isInstance(Object screen) {
        return screen instanceof MarrowScreen;
    }

    static boolean hasParent(Object screen) {
        return screen instanceof MarrowScreen ms && ms.parentScreen != null;
    }

    Screen parentScreen() {
        return parentScreen;
    }

    @Override
    public boolean isPauseScreen() {
        return pausesGame || (parentScreen != null && parentScreen.isPauseScreen());
    }

    @Override
    public boolean isInGameUi() {
        return this.minecraft != null && this.minecraft.level != null && !menuBackground;
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public void extractBackground(GuiGraphicsExtractor graphics) {
        if (menuBackground || (this.minecraft != null && this.minecraft.level == null)) {
            super.extractBackground(graphics);
        }
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics) {
        Mc264ScreenHooks.applyRequestedCursor(graphics);
    }

    @Override
    public void onFilesDrop(List<Path> paths) {
        Mc264ScreenHooks.onMarrowScreenFilesDrop(this.minecraft, adapter, this, paths);
    }

    @Override
    public void added() {
        super.added();
        adapter.onMarrowScreenAdded();
    }

    @Override
    public void removed() {
        if (parentIsSuspendedEditor && parentScreen != null && !adapter.isSuspendedForVanillaChild()) {
            Screen abandoned = parentScreen;
            Object savedLevel = parentSavedLevel;
            clearParentFields();
            discardSuspendedEditor(this.minecraft, abandoned, savedLevel);
        }
        super.removed();
        adapter.onMarrowScreenRemoved();
    }
}