package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.Mc264SceneHooks.GuiNodeAccess;
import com.marrow.hostcore.Mc264SceneHooks.GuiRenderStateAccess;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.ScreenArea;

/**
 * Zero-allocation, exact-parity spatial index accelerating
 * {@code GuiRenderState.navigateToAboveHighestElementWithIntersectingBounds} on Minecraft 26.4.1.
 *
 * <p>Vanilla {@code findAppropriateNode} remains compact so HotSpot C2 keeps monomorphic inlining
 * of {@code ScreenArea.bounds()} and {@code lastElementBounds.encompasses(bounds)} into
 * {@code addItem}, {@code addText}, {@code addGuiElement}, and {@code addPicturesInPictureState}.
 *
 * <p>Each {@link GuiRenderState} instance owns its own {@link SpatialIndex} attached via
 * {@link GuiRenderStateAccess} (safe across concurrent instances such as main GUI,
 * {@code Mc264TooltipBridge.postGuiState}, and {@code Mc264WorldItemText.entityGuiState}).
 *
 * <p>Per active-stratum layer, bounds are stored in a pooled flat {@code int[]} array
 * {@code [left, top, right, bottom, ...]} guarded by:
 * <ol>
 *   <li>A 64-bit 8x8 screen-space tile bitmask ({@code long tileMask}) for O(1) layer pruning.</li>
 *   <li>8-rect pixel-exact chunk AABBs ({@code int[] chunkAabb}) and chunk tile masks
 *       ({@code long[] chunkMasks}) so spatially clustered widgets (creative inventory grids,
 *       F3 columns, HUD bars) prune 8 rects per comparison even within the same coarse tile.</li>
 *   <li>A lazy 64-tile bucket index for very dense layers ({@code count >= 128}) so large
 *       interleaved modded GUIs stay sub-linear without per-frame bucket thrash on normal HUDs.</li>
 * </ol>
 *
 * <p>Disabled by default on bare Marrow ({@code accel == false}). Enabled alongside render
 * acceleration ({@code HOOK_HUD_CACHE} or {@code HOOK_STATE_DEDUP}, or
 * {@code -Dmarrow.accel.force=true}). Ablate with {@code -Dmarrow.accel.disable=gui_spatial}
 * (or {@code all}). Print stats with {@code -Dmarrow.accel.stats=true}.
 */
public final class GuiRenderStateSpatialAccel {
    private static final boolean FORCE = Boolean.getBoolean("marrow.accel.force");
    private static final boolean STATS = Boolean.getBoolean("marrow.accel.stats");

    private static final long LAYER_MASK = 0x00FFFFFFL;
    private static final int EPOCH_SHIFT = 24;
    private static final int MAX_LAYER_INDEX = (int) LAYER_MASK;

    private static final int INITIAL_LAYER_CAP = 8;
    static final int MAX_RETAINED_LAYERS = 64;
    /** Hard upper bound on {@code SpatialIndex.layers} kept warm across consecutive deep frames. */
    static final int MAX_WARM_LAYERS = 256;
    static final int MAX_RETAINED_BOUNDS_INTS = 16384; // 4096 rects
    /** Hard upper bound on a layer's {@code bounds} length kept warm across dense frames (16,384 rects). */
    static final int MAX_WARM_BOUNDS_INTS = 65536;
    /** Consecutive quiet resets before trimming warm-tier oversized spatial arrays back to base caps. */
    static final int OVERSIZED_GRACE_RESETS = 8;
    private static final int DEFAULT_GUI_SIZE = 512;

    /** Dynamic enable switch synced from render-accel hooks; {@code false} on bare Marrow. */
    public static volatile boolean enabled = FORCE;
    private static volatile boolean disableGuiSpatial;
    private static volatile boolean active;

    private static volatile int lastGuiWidth = DEFAULT_GUI_SIZE;
    private static volatile int lastGuiHeight = DEFAULT_GUI_SIZE;

    // Telemetry counters (render thread; only incremented when STATS is true).
    private static long spatialQueries;
    private static long encompassesFast;
    private static long tileMaskPruned;
    private static long chunkPruned;
    private static long bucketQueries;
    private static long blitInserts;
    private static long debugRectInserts;
    private static long strataBegun;
    private static long resets;

    static {
        reloadFlags();
        if (STATS) {
            Thread hook = new Thread(
                () -> EntityCullBridge.printStatsLine(statsSummary()),
                "marrow-gui-spatial-stats"
            );
            hook.setDaemon(true);
            try {
                Runtime.getRuntime().addShutdownHook(hook);
            } catch (IllegalStateException ignored) {
                // JVM is already shutting down.
            }
        }
    }

    private GuiRenderStateSpatialAccel() {}

    /** Reloads {@code -Dmarrow.accel.disable} ablation tokens and refreshes the active gate. */
    public static void reloadFlags() {
        String raw = System.getProperty("marrow.accel.disable", "");
        disableGuiSpatial = EntityCullBridge.hasToken(raw, "gui_spatial");
        refreshActive();
    }

    /** Syncs enablement from the effective runtime perf hook mask. */
    public static void syncFromHooksMask(long activeHooksMask) {
        enabled = FORCE
            || (activeHooksMask & (HostAbi.HOOK_HUD_CACHE | HostAbi.HOOK_STATE_DEDUP)) != 0L;
        refreshActive();
    }

    /** Updates the cached active flag from enablement and ablation switches (writes only on change). */
    public static void refreshActive() {
        boolean want = (enabled || HudCacheBridge.enabled || RenderAccelState.stateDedup || FORCE)
            && !disableGuiSpatial;
        if (want != active) {
            active = want;
        }
    }

    /** Returns {@code true} when GUI spatial indexing is currently active. */
    public static boolean isActive() {
        return active;
    }

    /** Updates the GUI-scaled viewport size used for the 8x8 tile grid on subsequent frames. */
    public static void setGuiScreenSize(int guiWidth, int guiHeight) {
        if (guiWidth > 0 && guiHeight > 0) {
            if (lastGuiWidth != guiWidth) {
                lastGuiWidth = guiWidth;
            }
            if (lastGuiHeight != guiHeight) {
                lastGuiHeight = guiHeight;
            }
        }
    }

    /**
     * Hooked right after {@code this.up()} on the {@code lastElementBounds.encompasses(bounds)}
     * fast path inside {@code GuiRenderState.findAppropriateNode(ScreenArea)}.
     */
    public static void onEncompassesUp(GuiRenderState state, ScreenRectangle bounds) {
        if (!active) {
            GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
            SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
            if (idx != null && idx.synced) {
                idx.unsync();
            }
            return;
        }
        GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
        SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
        if (idx == null || !idx.synced) {
            return;
        }
        GuiNodeAccess cur = (GuiNodeAccess) acc.marrow$getCurrentNode();
        long tag = cur != null ? cur.marrow$getSpatialTag() : 0L;
        if (idx.matchesEpoch(tag)) {
            int layerIdx = (int) (tag & LAYER_MASK);
            if (layerIdx < idx.layerCount) {
                int left = bounds.left();
                int top = bounds.top();
                int right = bounds.right();
                int bottom = bounds.bottom();
                long mask = idx.computeTileMask(left, top, right, bottom);
                idx.layers[layerIdx].addBounds(idx, left, top, right, bottom, mask);
            }
        }
        if (STATS) {
            encompassesFast++;
        }
    }

    /**
     * Hooked at {@code HEAD} of
     * {@code GuiRenderState.navigateToAboveHighestElementWithIntersectingBounds(ScreenRectangle)}.
     *
     * @return {@code true} when handled via the spatial index (skipping vanilla loop),
     *         or {@code false} to run vanilla unchanged
     */
    public static boolean tryNavigate(GuiRenderState state, ScreenRectangle bounds) {
        if (!active) {
            GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
            SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
            if (idx != null && idx.synced) {
                idx.unsync();
            }
            return false;
        }
        GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
        SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
        if (idx == null || !idx.synced) {
            return false;
        }
        int left = bounds.left();
        int top = bounds.top();
        int right = bounds.right();
        int bottom = bounds.bottom();
        long qMask = idx.computeTileMask(left, top, right, bottom);

        int layerCount = idx.layerCount;
        NodeLayer[] layers = idx.layers;
        if (layerCount == 1 && layers[0].count == 0) {
            acc.marrow$setCurrentNode(idx.nodes[0]);
            layers[0].addBounds(idx, left, top, right, bottom, qMask);
            if (STATS) {
                spatialQueries++;
            }
            return true;
        }

        int hitLayer = -1;
        for (int i = layerCount - 1; i >= 0; i--) {
            NodeLayer layer = layers[i];
            if ((layer.tileMask & qMask) == 0L) {
                if (STATS) {
                    tileMaskPruned++;
                }
                continue;
            }
            if (layer.intersects(qMask, left, top, right, bottom)) {
                hitLayer = i;
                break;
            }
        }

        int targetLayer;
        if (hitLayer < 0) {
            targetLayer = 0;
            acc.marrow$setCurrentNode(idx.nodes[0]);
        } else {
            targetLayer = hitLayer + 1;
            if (targetLayer < layerCount) {
                acc.marrow$setCurrentNode(idx.nodes[targetLayer]);
            } else {
                acc.marrow$setCurrentNode(idx.nodes[hitLayer]);
                state.up();
            }
        }

        if (idx.synced && targetLayer < idx.layerCount) {
            idx.layers[targetLayer].addBounds(idx, left, top, right, bottom, qMask);
        }
        if (STATS) {
            spatialQueries++;
        }
        return true;
    }

    /** Hooked at {@code TAIL} of {@code GuiRenderState.nextStratum()}. */
    public static void onNextStratum(GuiRenderState state) {
        if (state.getClass() != GuiRenderState.class) {
            return;
        }
        GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
        if (!active) {
            SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
            if (idx != null && idx.synced) {
                idx.unsync();
            }
            return;
        }
        SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
        if (idx == null) {
            idx = new SpatialIndex();
            acc.marrow$setSpatialIndex(idx);
        }
        idx.beginStratum((GuiNodeAccess) acc.marrow$getCurrentNode(), lastGuiWidth, lastGuiHeight);
        if (STATS) {
            strataBegun++;
        }
    }

    /** Maximum recycled stratum root {@code GuiRenderState$Node} instances retained per state. */
    static final int MAX_POOLED_ROOT_NODES = 8;
    /** Maximum {@code elementStates} list size recycled onto a pooled root node. */
    static final int MAX_RETAINED_ELEMENT_LIST = 2048;

    /**
     * Clears {@code current} (releasing all element references) and returns it for reuse when it
     * is a plain {@link ArrayList} at or below {@code maxRetained}; otherwise drops it.
     */
    public static List<?> recycleElementList(List<?> current, List<?> existingCached, int maxRetained) {
        if (current == null) {
            return existingCached;
        }
        int sz = current.size();
        current.clear();
        if (sz <= maxRetained && current.getClass() == ArrayList.class) {
            return current;
        }
        return null;
    }

    /** Hooked at {@code HEAD} of {@code GuiRenderState.nextStratum()} to reuse a pooled root node. */
    public static Object pollRootNode(GuiRenderState state) {
        if (!active || state.getClass() != GuiRenderState.class) {
            return null;
        }
        SpatialIndex idx = (SpatialIndex) ((GuiRenderStateAccess) state).marrow$getSpatialIndex();
        if (idx == null || idx.pooledRootCount == 0) {
            return null;
        }
        int top = --idx.pooledRootCount;
        GuiNodeAccess node = idx.pooledRoots[top];
        idx.pooledRoots[top] = null;
        return node;
    }

    /** Hooked at {@code HEAD} of {@code GuiRenderState.reset()} before {@code strata.clear()}. */
    public static void onBeforeReset(GuiRenderState state) {
        refreshActive();
        if (state.getClass() != GuiRenderState.class) {
            return;
        }
        GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
        SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
        if (idx == null) {
            return;
        }
        if (!active) {
            idx.clearPooledRoots();
            return;
        }
        List<?> strata = (List<?>) acc.marrow$getStrata();
        if (strata == null || strata.isEmpty()) {
            return;
        }
        int room = MAX_POOLED_ROOT_NODES - idx.pooledRootCount;
        if (room <= 0) {
            return;
        }
        // Push in reverse so stratum 0 is popped first on the next frame's reset -> nextStratum().
        int take = Math.min(strata.size(), room);
        for (int i = take - 1; i >= 0; i--) {
            Object o = strata.get(i);
            if (o instanceof GuiNodeAccess na && na.marrow$parent() == null) {
                na.marrow$resetForReuse(MAX_RETAINED_ELEMENT_LIST);
                idx.pooledRoots[idx.pooledRootCount++] = na;
            }
        }
    }

    /** Hooked at {@code TAIL} of {@code GuiRenderState.reset()}. */
    public static void onReset(GuiRenderState state) {
        refreshActive();
        if (state.getClass() != GuiRenderState.class) {
            return;
        }
        GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
        SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
        if (!active) {
            if (idx != null) {
                idx.clearPooledRoots();
                if (idx.synced) {
                    idx.unsync();
                }
                if (idx.hasOversized) {
                    idx.trimAfterReset(true);
                }
            }
            return;
        }
        if (idx == null) {
            idx = new SpatialIndex();
            acc.marrow$setSpatialIndex(idx);
            idx.beginStratum((GuiNodeAccess) acc.marrow$getCurrentNode(), lastGuiWidth, lastGuiHeight);
        } else if (!idx.synced) {
            idx.beginStratum((GuiNodeAccess) acc.marrow$getCurrentNode(), lastGuiWidth, lastGuiHeight);
        }
        if (idx.hasOversized) {
            idx.trimAfterReset();
        }
        if (STATS) {
            resets++;
        }
    }

    /** Hooked at {@code TAIL} of {@code GuiRenderState.up()}. */
    public static void onUp(GuiRenderState state) {
        if (!active) {
            GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
            SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
            if (idx != null && idx.synced) {
                idx.unsync();
            }
            return;
        }
        GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
        SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
        if (idx == null || !idx.synced) {
            return;
        }
        idx.onUp((GuiNodeAccess) acc.marrow$getCurrentNode());
    }

    /** Hooked at {@code TAIL} of {@code GuiRenderState.addBlitToCurrentLayer(BlitRenderState)}. */
    public static void onAddBlitToCurrentLayer(GuiRenderState state, BlitRenderState blit) {
        if (blit == null) {
            return;
        }
        recordAreaOnCurrent(state, blit, true);
    }

    /**
     * Hooked before {@code Node.addGuiElement} inside
     * {@code GuiRenderState.addDebugRectangleIfEnabled(ScreenRectangle)}.
     */
    public static void onAddElementToCurrent(GuiRenderState state, GuiElementRenderState elem) {
        if (elem == null) {
            return;
        }
        recordAreaOnCurrent(state, elem, false);
    }

    private static void recordAreaOnCurrent(GuiRenderState state, ScreenArea area, boolean isBlit) {
        if (!active) {
            GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
            SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
            if (idx != null && idx.synced) {
                idx.unsync();
            }
            return;
        }
        GuiRenderStateAccess acc = (GuiRenderStateAccess) state;
        SpatialIndex idx = (SpatialIndex) acc.marrow$getSpatialIndex();
        if (idx == null || !idx.synced) {
            return;
        }
        GuiNodeAccess cur = (GuiNodeAccess) acc.marrow$getCurrentNode();
        if (cur == null) {
            return;
        }
        long tag = cur.marrow$getSpatialTag();
        if (!idx.matchesEpoch(tag)) {
            return;
        }
        ScreenRectangle bounds = area.bounds();
        if (bounds == null) {
            return;
        }
        int layerIdx = (int) (tag & LAYER_MASK);
        if (layerIdx < idx.layerCount) {
            int left = bounds.left();
            int top = bounds.top();
            int right = bounds.right();
            int bottom = bounds.bottom();
            long mask = idx.computeTileMask(left, top, right, bottom);
            idx.layers[layerIdx].addBounds(idx, left, top, right, bottom, mask);
            if (STATS) {
                if (isBlit) {
                    blitInserts++;
                } else {
                    debugRectInserts++;
                }
            }
        }
    }

    /** Resets all telemetry counters. */
    public static void resetStats() {
        spatialQueries = 0L;
        encompassesFast = 0L;
        tileMaskPruned = 0L;
        chunkPruned = 0L;
        bucketQueries = 0L;
        blitInserts = 0L;
        debugRectInserts = 0L;
        strataBegun = 0L;
        resets = 0L;
    }

    /** Returns a single-line summary of GUI spatial-index telemetry counters. */
    public static String statsSummary() {
        long total = spatialQueries + encompassesFast;
        String pruneRate = spatialQueries == 0L
            ? "0.0"
            : String.format(Locale.ROOT, "%.1f", (100.0 * tileMaskPruned) / spatialQueries);
        return "[marrow-accel] gui_spatial"
            + " active=" + active
            + " total=" + total
            + " spatial=" + spatialQueries
            + " encompasses=" + encompassesFast
            + " tilePruned=" + tileMaskPruned
            + " (" + pruneRate + "%/q)"
            + " chunkPruned=" + chunkPruned
            + " bucketQueries=" + bucketQueries
            + " blitInserts=" + blitInserts
            + " debugRectInserts=" + debugRectInserts
            + " strata=" + strataBegun
            + " resets=" + resets;
    }

    /**
     * Per-{@link GuiRenderState} spatial index for the active (latest) stratum.
     * Package-private for direct unit testing.
     */
    static final class SpatialIndex {
        boolean synced;
        boolean hasOversized;
        boolean oversizedUsed;
        int oversizedGrace;
        long epoch; // monotonic non-zero 40-bit epoch (stored shifted left by 24 in Node tag)
        int layerCount;
        GuiNodeAccess[] nodes = new GuiNodeAccess[INITIAL_LAYER_CAP];
        NodeLayer[] layers = new NodeLayer[INITIAL_LAYER_CAP];
        final GuiNodeAccess[] pooledRoots = new GuiNodeAccess[MAX_POOLED_ROOT_NODES];
        int pooledRootCount;

        void clearPooledRoots() {
            int n = this.pooledRootCount;
            if (n > 0) {
                Arrays.fill(this.pooledRoots, 0, n, null);
                this.pooledRootCount = 0;
            }
        }

        // Power-of-two shift parameters for branchless 8x8 tile grid mapping (updated only on empty stratum).
        int gridW;
        int gridH;
        int xShift;
        int yShift;

        SpatialIndex() {
            for (int i = 0; i < INITIAL_LAYER_CAP; i++) {
                this.layers[i] = new NodeLayer();
            }
            updateGrid(DEFAULT_GUI_SIZE, DEFAULT_GUI_SIZE);
        }

        void updateGrid(int w, int h) {
            if (w <= 0) {
                w = DEFAULT_GUI_SIZE;
            }
            if (h <= 0) {
                h = DEFAULT_GUI_SIZE;
            }
            if (this.gridW == w && this.gridH == h) {
                return;
            }
            this.gridW = w;
            this.gridH = h;
            this.xShift = computeShift(w);
            this.yShift = computeShift(h);
        }

        private static int computeShift(int dim) {
            // Choose tile size 2^s so 8 tiles cover ~dim cleanly (e.g. 427..640 -> 64px (s=6),
            // 641..1280 -> 128px (s=7), 240..360 -> 32..64px).
            int target = Math.max(1, (dim + 7) >>> 3);
            int shift = 31 - Integer.numberOfLeadingZeros(target);
            // Round up when dim would overflow 8 tiles by >25% (e.g. 960/8=120 -> 128px, while 640/8=80 -> 64px).
            if (target > (1 << shift) + ((1 << shift) >>> 2)) {
                shift++;
            }
            return Math.max(4, Math.min(16, shift));
        }

        void beginStratum(GuiNodeAccess root, int guiW, int guiH) {
            int lc = this.layerCount;
            GuiNodeAccess[] ns = this.nodes;
            NodeLayer[] ls = this.layers;
            for (int i = 0; i < lc; i++) {
                ns[i] = null;
                ls[i].clear();
            }
            if (root == null) {
                this.layerCount = 0;
                this.synced = false;
                return;
            }
            if (this.gridW != guiW || this.gridH != guiH) {
                updateGrid(guiW, guiH);
            }
            long nextEpoch = (this.epoch + 1L) & 0xFFFFFFFFFFL;
            if (nextEpoch == 0L) {
                nextEpoch = 1L;
            }
            this.epoch = nextEpoch;
            ns[0] = root;
            root.marrow$setSpatialTag(nextEpoch << EPOCH_SHIFT);
            this.layerCount = 1;
            this.synced = true;
        }

        void unsync() {
            int lc = this.layerCount;
            for (int i = 0; i < lc; i++) {
                this.nodes[i] = null;
                this.layers[i].clear();
            }
            this.layerCount = 0;
            this.synced = false;
        }

        void trimAfterReset() {
            trimAfterReset(false);
        }

        void trimAfterReset(boolean force) {
            boolean used = this.oversizedUsed;
            this.oversizedUsed = false;
            boolean trimToBase;
            if (force) {
                trimToBase = true;
                this.oversizedGrace = 0;
            } else if (used) {
                trimToBase = false;
                this.oversizedGrace = OVERSIZED_GRACE_RESETS;
            } else if (this.oversizedGrace > 1) {
                trimToBase = false;
                this.oversizedGrace--;
            } else {
                trimToBase = true;
                this.oversizedGrace = 0;
            }

            int layerLimit = trimToBase ? MAX_RETAINED_LAYERS : MAX_WARM_LAYERS;
            int boundsLimit = trimToBase ? MAX_RETAINED_BOUNDS_INTS : MAX_WARM_BOUNDS_INTS;
            int cap = this.layers.length;
            if (cap > layerLimit) {
                this.nodes = Arrays.copyOf(this.nodes, MAX_RETAINED_LAYERS);
                this.layers = Arrays.copyOf(this.layers, MAX_RETAINED_LAYERS);
                cap = MAX_RETAINED_LAYERS;
            }
            boolean stillOversized = cap > MAX_RETAINED_LAYERS;
            for (int i = 0; i < cap; i++) {
                NodeLayer layer = this.layers[i];
                if (layer == null) {
                    continue;
                }
                if (layer.bounds.length > boundsLimit) {
                    layer.trimOversized();
                }
                if (layer.bounds.length > MAX_RETAINED_BOUNDS_INTS) {
                    stillOversized = true;
                }
            }
            this.hasOversized = stillOversized;
            if (!stillOversized) {
                this.oversizedGrace = 0;
            }
        }

        boolean matchesEpoch(long tag) {
            return (tag >>> EPOCH_SHIFT) == this.epoch;
        }

        void onUp(GuiNodeAccess cur) {
            if (cur == null) {
                return;
            }
            long tag = cur.marrow$getSpatialTag();
            if (matchesEpoch(tag)) {
                return;
            }
            GuiNodeAccess parent = (GuiNodeAccess) cur.marrow$parent();
            if (parent == null) {
                return;
            }
            long pTag = parent.marrow$getSpatialTag();
            if (!matchesEpoch(pTag)) {
                return;
            }
            int nextLayer = (int) (pTag & LAYER_MASK) + 1;
            if (nextLayer == this.layerCount && nextLayer <= MAX_LAYER_INDEX) {
                appendLayer(cur);
            } else {
                // Unexpected external mutation of Node.up; fail safe to vanilla and drop node refs.
                unsync();
            }
        }

        private void appendLayer(GuiNodeAccess node) {
            int idx = this.layerCount;
            if (idx == this.nodes.length) {
                int newCap = this.nodes.length << 1;
                this.nodes = Arrays.copyOf(this.nodes, newCap);
                this.layers = Arrays.copyOf(this.layers, newCap);
                if (newCap > MAX_RETAINED_LAYERS) {
                    this.hasOversized = true;
                }
            }
            if (idx >= MAX_RETAINED_LAYERS) {
                this.oversizedUsed = true;
            }
            this.nodes[idx] = node;
            NodeLayer layer = this.layers[idx];
            if (layer == null) {
                layer = new NodeLayer();
                this.layers[idx] = layer;
            } else {
                layer.clear();
            }
            node.marrow$setSpatialTag((this.epoch << EPOCH_SHIFT) | (idx & LAYER_MASK));
            this.layerCount = idx + 1;
        }

        /**
         * Computes a conservative 64-bit 8x8 tile bitmask for {@code (left, top, right, bottom)}.
         *
         * <p>Exact-parity guarantee with vanilla {@code ScreenRectangle.intersects}
         * ({@code aL < bR && aR > bL && aT < bB && aB > bT}):
         * <ul>
         *   <li>When {@code left < right}, X covers buckets {@code [bx(left), bx(right - 1)]}.</li>
         *   <li>When {@code left >= right} (zero-width or inverted), vanilla {@code intersects}
         *       can still return {@code true} against a normal rect with {@code bL < right <= left < bR},
         *       so {@code bL <= left <= bR - 1}; emitting single bucket {@code [bx(left), bx(left)]}
         *       guarantees bit overlap whenever vanilla returns {@code true}.</li>
         *   <li>Same on Y; always returns a non-zero mask.</li>
         * </ul>
         */
        long computeTileMask(int left, int top, int right, int bottom) {
            int xs = this.xShift;
            int ys = this.yShift;
            int xEnd = left < right ? right - 1 : left;
            int yEnd = top < bottom ? bottom - 1 : top;

            int x0 = left >> xs;
            int x1 = xEnd >> xs;
            int y0 = top >> ys;
            int y1 = yEnd >> ys;

            x0 = x0 < 0 ? 0 : (x0 > 7 ? 7 : x0);
            x1 = x1 < 0 ? 0 : (x1 > 7 ? 7 : x1);
            y0 = y0 < 0 ? 0 : (y0 > 7 ? 7 : y0);
            y1 = y1 < 0 ? 0 : (y1 > 7 ? 7 : y1);

            long colBits = (0xFFL >>> (7 - (x1 - x0))) << x0;
            long rowMask = (0x0101010101010101L >>> ((7 - (y1 - y0)) << 3)) << (y0 << 3);
            return colBits * rowMask;
        }
    }

    /**
     * Pooled per-Node spatial storage: flat packed {@code int[]} bounds, 64-bit union tile mask,
     * 8-rect pixel-exact chunk AABBs + chunk tile masks, and lazy 64-tile buckets for very dense
     * layers ({@code count >= 128}).
     */
    static final class NodeLayer {
        static final int CHUNK_SHIFT = 3; // 8 rects per chunk
        static final int CHUNK_SIZE = 1 << CHUNK_SHIFT;
        static final int CHUNK_MASK = CHUNK_SIZE - 1;
        static final int BUCKET_THRESHOLD = 128;
        static final int LARGE_RECT_TILE_LIMIT = 16;

        long tileMask;
        int count;
        int[] bounds = new int[16 << 2]; // 16 rects * 4 ints = 64 ints
        int[] chunkAabb = new int[4 << 2]; // 4 chunks * 4 ints [minL, minT, maxR, maxB]
        long[] chunkMasks = new long[4];

        // Lazy 64-tile bucket index activated only when count reaches BUCKET_THRESHOLD (128).
        boolean bucketActive;
        int[] tileHead;
        int[] tileCount;
        int[] bucketRectIdx;
        int[] bucketNext;
        int bucketSize;
        int[] largeRects;
        int largeCount;

        void clear() {
            this.tileMask = 0L;
            this.count = 0;
            if (this.bucketActive) {
                Arrays.fill(this.tileHead, -1);
                Arrays.fill(this.tileCount, 0);
                this.bucketSize = 0;
                this.largeCount = 0;
                this.bucketActive = false;
            }
        }

        void trimOversized() {
            if (this.count == 0 && this.bounds.length > MAX_RETAINED_BOUNDS_INTS) {
                this.bounds = new int[256];
                this.chunkAabb = new int[32];
                this.chunkMasks = new long[8];
                this.bucketRectIdx = null;
                this.bucketNext = null;
                this.largeRects = null;
                this.tileHead = null;
                this.tileCount = null;
                this.bucketActive = false;
                this.bucketSize = 0;
                this.largeCount = 0;
            }
        }

        void addBounds(SpatialIndex idx, int left, int top, int right, int bottom, long mask) {
            int n = this.count;
            int idx4 = n << 2;
            if (idx4 + 4 > this.bounds.length) {
                int newLen = this.bounds.length << 1;
                this.bounds = Arrays.copyOf(this.bounds, newLen);
                if (newLen > MAX_RETAINED_BOUNDS_INTS) {
                    idx.hasOversized = true;
                }
            }
            if (idx4 >= MAX_RETAINED_BOUNDS_INTS) {
                idx.oversizedUsed = true;
            }
            int[] b = this.bounds;
            b[idx4] = left;
            b[idx4 + 1] = top;
            b[idx4 + 2] = right;
            b[idx4 + 3] = bottom;

            this.tileMask |= mask;
            int chunk = n >>> CHUNK_SHIFT;
            int c4 = chunk << 2;
            if (chunk >= this.chunkMasks.length) {
                int newChunks = this.chunkMasks.length << 1;
                this.chunkMasks = Arrays.copyOf(this.chunkMasks, newChunks);
                this.chunkAabb = Arrays.copyOf(this.chunkAabb, newChunks << 2);
            }
            int[] ca = this.chunkAabb;
            if ((n & CHUNK_MASK) == 0) {
                this.chunkMasks[chunk] = mask;
                ca[c4] = left;
                ca[c4 + 1] = top;
                ca[c4 + 2] = right;
                ca[c4 + 3] = bottom;
            } else {
                this.chunkMasks[chunk] |= mask;
                if (left < ca[c4]) {
                    ca[c4] = left;
                }
                if (top < ca[c4 + 1]) {
                    ca[c4 + 1] = top;
                }
                if (right > ca[c4 + 2]) {
                    ca[c4 + 2] = right;
                }
                if (bottom > ca[c4 + 3]) {
                    ca[c4 + 3] = bottom;
                }
            }
            this.count = n + 1;

            if (this.bucketActive) {
                insertIntoBuckets(idx4, mask);
            } else if (this.count >= BUCKET_THRESHOLD && Long.bitCount(this.tileMask) > 1) {
                promoteToBuckets(idx);
            }
        }

        private void promoteToBuckets(SpatialIndex idx) {
            if (this.tileHead == null) {
                this.tileHead = new int[64];
                Arrays.fill(this.tileHead, -1);
                this.tileCount = new int[64];
            }
            if (this.bucketRectIdx == null) {
                this.bucketRectIdx = new int[512];
                this.bucketNext = new int[512];
            }
            if (this.largeRects == null) {
                this.largeRects = new int[16];
            }
            this.bucketSize = 0;
            this.largeCount = 0;
            this.bucketActive = true;
            int[] b = this.bounds;
            int end = this.count << 2;
            for (int i = 0; i < end; i += 4) {
                long m = idx.computeTileMask(b[i], b[i + 1], b[i + 2], b[i + 3]);
                insertIntoBuckets(i, m);
            }
        }

        private void insertIntoBuckets(int rectIdx4, long mask) {
            int bits = Long.bitCount(mask);
            if (bits > LARGE_RECT_TILE_LIMIT) {
                if (this.largeCount == this.largeRects.length) {
                    this.largeRects = Arrays.copyOf(this.largeRects, this.largeRects.length << 1);
                }
                this.largeRects[this.largeCount++] = rectIdx4;
                return;
            }
            int needed = this.bucketSize + bits;
            if (needed > this.bucketRectIdx.length) {
                int newCap = Math.max(this.bucketRectIdx.length << 1, needed);
                this.bucketRectIdx = Arrays.copyOf(this.bucketRectIdx, newCap);
                this.bucketNext = Arrays.copyOf(this.bucketNext, newCap);
            }
            int[] heads = this.tileHead;
            int[] counts = this.tileCount;
            int[] rIdx = this.bucketRectIdx;
            int[] next = this.bucketNext;
            int bs = this.bucketSize;
            for (long m = mask; m != 0L; m &= m - 1L) {
                int tile = Long.numberOfTrailingZeros(m);
                rIdx[bs] = rectIdx4;
                next[bs] = heads[tile];
                heads[tile] = bs;
                counts[tile]++;
                bs++;
            }
            this.bucketSize = bs;
        }

        boolean intersects(long qMask, int qLeft, int qTop, int qRight, int qBottom) {
            int n = this.count;
            if (n == 0) {
                return false;
            }
            int[] b = this.bounds;
            if (n <= CHUNK_SIZE) {
                int[] ca = this.chunkAabb;
                if (ca[0] >= qRight || ca[2] <= qLeft || ca[1] >= qBottom || ca[3] <= qTop) {
                    if (STATS) {
                        chunkPruned++;
                    }
                    return false;
                }
                for (int i = (n - 1) << 2; i >= 0; i -= 4) {
                    if (b[i] < qRight && b[i + 2] > qLeft && b[i + 1] < qBottom && b[i + 3] > qTop) {
                        return true;
                    }
                }
                return false;
            }

            if (this.bucketActive) {
                long hitMask = this.tileMask & qMask;
                if (hitMask == 0L) {
                    return false;
                }
                if (Long.bitCount(hitMask) <= LARGE_RECT_TILE_LIMIT && shouldUseBuckets(hitMask, n)) {
                    return intersectsBuckets(hitMask, qLeft, qTop, qRight, qBottom);
                }
            }

            return intersectsChunks(qMask, qLeft, qTop, qRight, qBottom);
        }

        /**
         * Prefers sequential 8-rect chunk AABB pruning when the touched tile lists plus
         * {@code largeRects} would visit more than {@code 2 * numChunks} (~{@code n / 4})
         * linked-list entries (for example a crowded clamped edge tile).
         */
        boolean shouldUseBuckets(long hitMask, int n) {
            int budget = ((n + CHUNK_MASK) >>> CHUNK_SHIFT) << 1;
            int candidates = this.largeCount;
            if (candidates > budget) {
                return false;
            }
            int[] counts = this.tileCount;
            for (long m = hitMask; m != 0L; m &= m - 1L) {
                candidates += counts[Long.numberOfTrailingZeros(m)];
                if (candidates > budget) {
                    return false;
                }
            }
            return true;
        }

        private boolean intersectsChunks(long qMask, int qLeft, int qTop, int qRight, int qBottom) {
            int n = this.count;
            int[] b = this.bounds;
            int[] ca = this.chunkAabb;
            long[] cm = this.chunkMasks;
            int lastChunk = (n - 1) >>> CHUNK_SHIFT;
            int lc4 = lastChunk << 2;
            if ((cm[lastChunk] & qMask) != 0L
                && ca[lc4] < qRight && ca[lc4 + 2] > qLeft
                && ca[lc4 + 1] < qBottom && ca[lc4 + 3] > qTop) {
                int start = lastChunk << (CHUNK_SHIFT + 2);
                for (int i = (n - 1) << 2; i >= start; i -= 4) {
                    if (b[i] < qRight && b[i + 2] > qLeft && b[i + 1] < qBottom && b[i + 3] > qTop) {
                        return true;
                    }
                }
            } else if (STATS) {
                chunkPruned++;
            }
            for (int c = lastChunk - 1; c >= 0; c--) {
                int c4 = c << 2;
                if ((cm[c] & qMask) == 0L
                    || ca[c4] >= qRight || ca[c4 + 2] <= qLeft
                    || ca[c4 + 1] >= qBottom || ca[c4 + 3] <= qTop) {
                    if (STATS) {
                        chunkPruned++;
                    }
                    continue;
                }
                int start = c << (CHUNK_SHIFT + 2);
                for (int i = start + ((CHUNK_SIZE - 1) << 2); i >= start; i -= 4) {
                    if (b[i] < qRight && b[i + 2] > qLeft && b[i + 1] < qBottom && b[i + 3] > qTop) {
                        return true;
                    }
                }
            }
            return false;
        }

        private boolean intersectsBuckets(long hitMask, int qLeft, int qTop, int qRight, int qBottom) {
            if (STATS) {
                bucketQueries++;
            }
            int[] b = this.bounds;
            int[] lr = this.largeRects;
            for (int j = this.largeCount - 1; j >= 0; j--) {
                int i = lr[j];
                if (b[i] < qRight && b[i + 2] > qLeft && b[i + 1] < qBottom && b[i + 3] > qTop) {
                    return true;
                }
            }
            int[] heads = this.tileHead;
            int[] rIdx = this.bucketRectIdx;
            int[] next = this.bucketNext;
            for (long m = hitMask; m != 0L; m &= m - 1L) {
                int tile = Long.numberOfTrailingZeros(m);
                for (int e = heads[tile]; e >= 0; e = next[e]) {
                    int i = rIdx[e];
                    if (b[i] < qRight && b[i + 2] > qLeft && b[i + 1] < qBottom && b[i + 3] > qTop) {
                        return true;
                    }
                }
            }
            return false;
        }
    }
}
