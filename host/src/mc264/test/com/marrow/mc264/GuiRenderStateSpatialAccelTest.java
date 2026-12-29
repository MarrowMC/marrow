package com.marrow.mc264;

import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.Mc264Hooks;
import com.marrow.hostcore.Mc264SceneHooks;
import com.marrow.hostcore.Mc264SceneHooks.GuiNodeAccess;
import com.marrow.hostcore.Mc264SceneHooks.GuiRenderStateAccess;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.classfile.ClassHierarchyResolver;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.client.renderer.state.gui.pip.PictureInPictureRenderState;
import org.joml.Matrix3x2f;
import org.joml.Matrix3x2fc;

/**
 * Deterministic unit, parity, edge-case, multi-instance, ablation, and zero-allocation reuse tests
 * for {@link GuiRenderStateSpatialAccel} and {@link Mc264SceneHooks}'s {@code GuiRenderState} /
 * {@code GuiRenderState$Node} bytecode hooks.
 *
 * <p>Runs cleanly on both the slim 18-JAR CI classpath and the full MC 26.4.1 runtime classpath,
 * launching a fresh {@code -javaagent} child JVM to verify real patched {@link GuiRenderState}
 * behavior bit-for-bit against vanilla.
 */
public final class GuiRenderStateSpatialAccelTest {
    private static final boolean HAS_COMMONS_LANG3 = probeCommonsLang3();
    private static int checks;

    private GuiRenderStateSpatialAccelTest() {}

    private static boolean probeCommonsLang3() {
        ClassLoader cl = GuiRenderStateSpatialAccelTest.class.getClassLoader();
        return cl != null && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null;
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static class SubGuiRenderState extends GuiRenderState {
        int upCalls;

        @Override
        public void up() {
            upCalls++;
            super.up();
        }
    }

    private record DummyElement(ScreenRectangle bounds) implements GuiElementRenderState {
        @Override
        public void buildVertices(VertexConsumer vc) {}

        @Override
        public GuiPipeline pipeline() {
            return null;
        }

        @Override
        public TextureSetup textureSetup() {
            return null;
        }

        @Override
        public ScreenRectangle scissorArea() {
            return null;
        }
    }

    private record DummyPip(ScreenRectangle bounds) implements PictureInPictureRenderState {
        @Override
        public int x0() {
            return bounds != null ? bounds.left() : 0;
        }

        @Override
        public int x1() {
            return bounds != null ? bounds.right() : 0;
        }

        @Override
        public int y0() {
            return bounds != null ? bounds.top() : 0;
        }

        @Override
        public int y1() {
            return bounds != null ? bounds.bottom() : 0;
        }

        @Override
        public float scale() {
            return 1.0f;
        }

        @Override
        public ScreenRectangle scissorArea() {
            return null;
        }
    }

    private static BlitRenderState dummyBlit(ScreenRectangle bounds) {
        int l = bounds != null ? bounds.left() : 0;
        int t = bounds != null ? bounds.top() : 0;
        int r = bounds != null ? bounds.right() : 0;
        int b = bounds != null ? bounds.bottom() : 0;
        return new BlitRenderState(
            null,
            null,
            new Matrix3x2f(),
            l, t, r, b,
            0f, 1f, 0f, 1f,
            -1,
            null,
            bounds
        );
    }

    private static void testTileMaskMathematicalSoundness() {
        int[][] sizes = {
            { 427, 240 },
            { 480, 270 },
            { 512, 512 },
            { 640, 360 },
            { 854, 480 },
            { 960, 540 },
            { 1920, 1080 },
            { 1, 1 },
            { 100000, 100000 }
        };
        ScreenRectangle[] edgeRects = {
            ScreenRectangle.empty(),
            new ScreenRectangle(0, 0, 0, 0),
            new ScreenRectangle(10, 10, 0, 0),
            new ScreenRectangle(64, 64, 0, 0),
            new ScreenRectangle(64, 64, 0, 20),
            new ScreenRectangle(64, 64, 20, 0),
            new ScreenRectangle(50, 50, -10, -10),
            new ScreenRectangle(50, 50, -10, 20),
            new ScreenRectangle(50, 50, 20, -10),
            new ScreenRectangle(0, 0, 100, 100),
            new ScreenRectangle(100, 0, 100, 100),
            new ScreenRectangle(99, 0, 100, 100),
            new ScreenRectangle(0, 100, 100, 100),
            new ScreenRectangle(-500, -500, 1000, 1000),
            new ScreenRectangle(-100, -100, 50, 50),
            new ScreenRectangle(-10, -10, 11, 11),
            new ScreenRectangle(-10, -10, 10, 10),
            new ScreenRectangle(639, 359, 1, 1),
            new ScreenRectangle(640, 360, 100, 100),
            new ScreenRectangle(Integer.MIN_VALUE, Integer.MIN_VALUE, 100, 100),
            new ScreenRectangle(Integer.MAX_VALUE - 50, Integer.MAX_VALUE - 50, 50, 50),
            new ScreenRectangle(Integer.MIN_VALUE, 0, Integer.MAX_VALUE, 100),
            new ScreenRectangle(0, Integer.MIN_VALUE, 100, Integer.MAX_VALUE),
            new ScreenRectangle(Integer.MAX_VALUE, 10, 10, 10), // x + width wraps negative!
            new ScreenRectangle(10, Integer.MAX_VALUE, 10, 10)  // y + height wraps negative!
        };

        for (int[] sz : sizes) {
            GuiRenderStateSpatialAccel.SpatialIndex idx = new GuiRenderStateSpatialAccel.SpatialIndex();
            idx.updateGrid(sz[0], sz[1]);
            for (ScreenRectangle a : edgeRects) {
                long ma = idx.computeTileMask(a.left(), a.top(), a.right(), a.bottom());
                check(ma != 0L, "tileMask never 0 for " + a + " at " + sz[0] + "x" + sz[1]);
                for (ScreenRectangle b : edgeRects) {
                    long mb = idx.computeTileMask(b.left(), b.top(), b.right(), b.bottom());
                    if (a.intersects(b)) {
                        check((ma & mb) != 0L,
                            "false negative at " + sz[0] + "x" + sz[1] + ": a=" + a + " b=" + b);
                    }
                }
            }
            // Randomized soundness sweep (degenerate + normal + negative + huge).
            Random rng = new Random(0x5A17_0001L + sz[0] * 31L + sz[1]);
            ScreenRectangle[] rand = new ScreenRectangle[120];
            for (int i = 0; i < rand.length; i++) {
                int x = rng.nextInt(1400) - 200;
                int y = rng.nextInt(900) - 150;
                int w = rng.nextInt(240) - 20;
                int h = rng.nextInt(180) - 20;
                rand[i] = new ScreenRectangle(x, y, w, h);
            }
            for (int i = 0; i < rand.length; i++) {
                ScreenRectangle a = rand[i];
                long ma = idx.computeTileMask(a.left(), a.top(), a.right(), a.bottom());
                for (int j = i; j < rand.length; j++) {
                    ScreenRectangle b = rand[j];
                    if (a.intersects(b)) {
                        long mb = idx.computeTileMask(b.left(), b.top(), b.right(), b.bottom());
                        check((ma & mb) != 0L, "random false negative a=" + a + " b=" + b);
                    }
                }
            }
        }
    }

    private static void testGatingAndAblation() {
        boolean prevEnabled = GuiRenderStateSpatialAccel.enabled;
        boolean prevHud = HudCacheBridge.enabled;
        boolean prevState = RenderAccelState.stateDedup;
        String prevDisable = System.getProperty("marrow.accel.disable");
        try {
            // Bare Marrow default: all flags false -> inactive.
            System.clearProperty("marrow.accel.disable");
            GuiRenderStateSpatialAccel.enabled = false;
            HudCacheBridge.enabled = false;
            RenderAccelState.stateDedup = false;
            GuiRenderStateSpatialAccel.reloadFlags();
            if (!RenderAccelState.FORCE) {
                check(!GuiRenderStateSpatialAccel.isActive(), "bare Marrow keeps gui_spatial inactive");
            }

            // Enable via HOOK_HUD_CACHE or HOOK_STATE_DEDUP.
            GuiRenderStateSpatialAccel.syncFromHooksMask(HostAbi.HOOK_HUD_CACHE);
            check(GuiRenderStateSpatialAccel.isActive(), "active with HOOK_HUD_CACHE");
            GuiRenderStateSpatialAccel.syncFromHooksMask(HostAbi.HOOK_STATE_DEDUP);
            check(GuiRenderStateSpatialAccel.isActive(), "active with HOOK_STATE_DEDUP");
            GuiRenderStateSpatialAccel.syncFromHooksMask(0L);
            if (!RenderAccelState.FORCE) {
                check(!GuiRenderStateSpatialAccel.isActive(), "inactive when hook mask cleared");
            }

            // Ablate via -Dmarrow.accel.disable=gui_spatial and =all.
            GuiRenderStateSpatialAccel.syncFromHooksMask(HostAbi.HOOK_HUD_CACHE | HostAbi.HOOK_STATE_DEDUP);
            System.setProperty("marrow.accel.disable", "gui_spatial");
            GuiRenderStateSpatialAccel.reloadFlags();
            check(!GuiRenderStateSpatialAccel.isActive(), "disabled by -Dmarrow.accel.disable=gui_spatial");

            System.setProperty("marrow.accel.disable", "hud_cache, GUI_SPATIAL , vignette_skip");
            GuiRenderStateSpatialAccel.reloadFlags();
            check(!GuiRenderStateSpatialAccel.isActive(), "disabled by comma list with GUI_SPATIAL");

            System.setProperty("marrow.accel.disable", "all");
            GuiRenderStateSpatialAccel.reloadFlags();
            check(!GuiRenderStateSpatialAccel.isActive(), "disabled by -Dmarrow.accel.disable=all");

            System.setProperty("marrow.accel.disable", "hud_cache");
            GuiRenderStateSpatialAccel.reloadFlags();
            check(GuiRenderStateSpatialAccel.isActive(), "unrelated disable token keeps gui_spatial active");
        } finally {
            GuiRenderStateSpatialAccel.enabled = prevEnabled;
            HudCacheBridge.enabled = prevHud;
            RenderAccelState.stateDedup = prevState;
            if (prevDisable == null) {
                System.clearProperty("marrow.accel.disable");
            } else {
                System.setProperty("marrow.accel.disable", prevDisable);
            }
            GuiRenderStateSpatialAccel.reloadFlags();
        }

        // #3927: HudCacheBridge.isThirdTextureUsable accepts only the exact live UiLightmap view
        // (open view, closed 1x1 parent, distinct from levelLightmap) with the open matching
        // linear clamp-to-edge sampler, while rejecting closed views, arbitrary closed-parent
        // textures, levelLightmap, and closed/mismatched/null samplers.
        {
            ClassLoader cl = GuiRenderStateSpatialAccelTest.class.getClassLoader();
            var openTex = (com.mojang.renderpearl.api.textures.GpuTexture) java.lang.reflect.Proxy.newProxyInstance(
                cl, new Class<?>[] { com.mojang.renderpearl.api.textures.GpuTexture.class },
                (p, m, a) -> "isClosed".equals(m.getName()) ? Boolean.FALSE : null);
            var closedTex = (com.mojang.renderpearl.api.textures.GpuTexture) java.lang.reflect.Proxy.newProxyInstance(
                cl, new Class<?>[] { com.mojang.renderpearl.api.textures.GpuTexture.class },
                (p, m, a) -> "isClosed".equals(m.getName()) ? Boolean.TRUE : null);
            java.util.function.BiFunction<Boolean, com.mojang.renderpearl.api.textures.GpuTexture,
                com.mojang.renderpearl.api.textures.GpuTextureView> mkView = (vc, parent) ->
                (com.mojang.renderpearl.api.textures.GpuTextureView) java.lang.reflect.Proxy.newProxyInstance(
                    cl, new Class<?>[] { com.mojang.renderpearl.api.textures.GpuTextureView.class },
                    (p, m, a) -> "isClosed".equals(m.getName()) ? vc : ("texture".equals(m.getName()) ? parent : null));
            java.util.function.Function<Boolean, com.mojang.renderpearl.api.textures.GpuSampler> mkSmp = sc ->
                (com.mojang.renderpearl.api.textures.GpuSampler) java.lang.reflect.Proxy.newProxyInstance(
                    cl, new Class<?>[] { com.mojang.renderpearl.api.textures.GpuSampler.class },
                    (p, m, a) -> "isClosed".equals(m.getName()) ? sc : null);

            var uiLm = mkView.apply(false, closedTex);
            var otherClosedParent = mkView.apply(false, closedTex);
            var closedUiLm = mkView.apply(true, closedTex);
            var normalOpen = mkView.apply(false, openTex);
            var levelLm = mkView.apply(false, closedTex);
            var liveSmp = mkSmp.apply(false);
            var otherSmp = mkSmp.apply(false);
            var closedSmp = mkSmp.apply(true);

            check(HudCacheBridge.isThirdTextureUsable(null, null, uiLm, levelLm, liveSmp),
                "i3927: null tex2 is usable");
            check(HudCacheBridge.isThirdTextureUsable(normalOpen, otherSmp, uiLm, levelLm, liveSmp),
                "i3927: normal open view with open parent is usable");
            check(HudCacheBridge.isThirdTextureUsable(uiLm, liveSmp, uiLm, levelLm, liveSmp),
                "i3927: live UiLightmap with closed parent and matching open sampler is usable");
            check(!HudCacheBridge.isThirdTextureUsable(closedUiLm, liveSmp, closedUiLm, levelLm, liveSmp),
                "i3927: closed UiLightmap view is rejected");
            check(!HudCacheBridge.isThirdTextureUsable(otherClosedParent, liveSmp, uiLm, levelLm, liveSmp),
                "i3927: arbitrary closed-parent view is rejected");
            check(!HudCacheBridge.isThirdTextureUsable(levelLm, liveSmp, levelLm, levelLm, liveSmp),
                "i3927: levelLightmap with closed parent is rejected even when active");
            check(!HudCacheBridge.isThirdTextureUsable(uiLm, otherSmp, uiLm, levelLm, liveSmp),
                "i3927: mismatched sampler is rejected");
            check(!HudCacheBridge.isThirdTextureUsable(uiLm, closedSmp, uiLm, levelLm, closedSmp),
                "i3927: closed sampler is rejected");
            check(!HudCacheBridge.isThirdTextureUsable(uiLm, null, uiLm, levelLm, liveSmp),
                "i3927: null sampler is rejected");
            check(!HudCacheBridge.isThirdTextureUsable(uiLm, liveSmp, null, null, null),
                "i3927: null live UiLightmap (no GameRenderer) is rejected");
        }
    }

    private static void testNodeLayerChunkAndBucketModes() {
        GuiRenderStateSpatialAccel.SpatialIndex idx = new GuiRenderStateSpatialAccel.SpatialIndex();
        idx.updateGrid(640, 360);
        GuiRenderStateSpatialAccel.NodeLayer layer = new GuiRenderStateSpatialAccel.NodeLayer();
        List<ScreenRectangle> truth = new ArrayList<>();
        Random rng = new Random(0xC0DE_2641L);

        // Add 250 mixed elements (small grid slots + degenerate + full-screen backdrop) across
        // small (<=16), chunk (17..63), and bucket (>=64) regimes.
        for (int i = 0; i < 250; i++) {
            ScreenRectangle r;
            if (i == 70 || i == 150) {
                // Large rect spanning > 16 tiles (goes into largeRects in bucket mode).
                r = new ScreenRectangle(0, 0, 640, 360);
            } else if (i % 19 == 0) {
                // Zero-width / degenerate rect.
                r = new ScreenRectangle(rng.nextInt(640), rng.nextInt(360), 0, rng.nextInt(20));
            } else {
                r = new ScreenRectangle(rng.nextInt(620), rng.nextInt(340), 16, 16);
            }
            long qMask = idx.computeTileMask(r.left(), r.top(), r.right(), r.bottom());
            boolean expected = false;
            for (ScreenRectangle e : truth) {
                if (e.intersects(r)) {
                    expected = true;
                    break;
                }
            }
            boolean actual = (layer.tileMask & qMask) != 0L
                && layer.intersects(qMask, r.left(), r.top(), r.right(), r.bottom());
            check(actual == expected, "NodeLayer parity mismatch at i=" + i + " r=" + r);

            layer.addBounds(idx, r.left(), r.top(), r.right(), r.bottom(), qMask);
            truth.add(r);
            if (i == 127) {
                check(layer.bucketActive, "bucket mode activates at count=128");
            }
        }
        check(layer.largeCount == 2, "large rects tracked separately in bucket mode");
        layer.clear();
        check(layer.count == 0 && layer.tileMask == 0L && !layer.bucketActive, "layer.clear resets state");

        // #3219: Crowded clamped edge tile falls back to 8-rect chunk AABBs while sparse tiles
        // still use buckets; tileCount resets on clear() and exact hit/touch/miss parity holds.
        idx.updateGrid(640, 360);
        for (int i = 0; i < 128; i++) {
            int l = 448 + 11 * (i & 15);
            int t = 7 * (i >>> 4);
            long m = idx.computeTileMask(l, t, l + 10, t + 6);
            layer.addBounds(idx, l, t, l + 10, t + 6, m);
        }
        // #3839: While every rectangle stays in one tile, bucket promotion is deferred because
        // shouldUseBuckets would skip the bucket chain for every query anyway.
        check(!layer.bucketActive && layer.bucketSize == 0,
            "single-tile crowded edge layer defers bucket promotion at 128");
        long edgeMask = idx.computeTileMask(630, 24, 631, 25);
        check(!layer.intersects(edgeMask, 630, 24, 631, 25), "crowded edge miss returns false");
        // Touching edge (right == 458, next starts at 459) does not overlap; interior does.
        long touchMask = idx.computeTileMask(458, 0, 459, 6);
        check(!layer.intersects(touchMask, 458, 0, 459, 6), "crowded edge touching gap returns false");
        long hitMask = idx.computeTileMask(457, 0, 458, 1);
        check(layer.intersects(hitMask, 457, 0, 458, 1), "crowded edge overlap returns true");
        // Add one rect in a sparse tile (0, 200): late promotion indexes all 129 rects, while the
        // crowded edge tile still prefers chunk bounds and the sparse tile uses buckets.
        long sparseMask = idx.computeTileMask(0, 200, 10, 210);
        layer.addBounds(idx, 0, 200, 10, 210, sparseMask);
        check(layer.bucketActive && layer.bucketSize == 129,
            "second tile triggers late bucket promotion for all 129 rects");
        check(!layer.shouldUseBuckets(layer.tileMask & edgeMask, layer.count),
            "crowded edge tile prefers chunk bounds over 128-entry bucket chain");
        check(layer.shouldUseBuckets(layer.tileMask & sparseMask, layer.count),
            "sparse tile continues to use bucket lookup");
        // Fresh NodeLayer with 256 rects in one interior tile allocates none of the 5 bucket arrays.
        GuiRenderStateSpatialAccel.NodeLayer freshSingle = new GuiRenderStateSpatialAccel.NodeLayer();
        for (int i = 0; i < 256; i++) {
            int l = (i & 15) * 4;
            int t = (i >>> 4) * 4;
            freshSingle.addBounds(idx, l, t, l + 3, t + 3, idx.computeTileMask(l, t, l + 3, t + 3));
        }
        check(!freshSingle.bucketActive && freshSingle.tileHead == null && freshSingle.bucketRectIdx == null
            && freshSingle.largeRects == null && freshSingle.bucketSize == 0,
            "fresh 256-rect single-tile layer allocates no bucket arrays");
        check(freshSingle.intersects(idx.computeTileMask(1, 1, 2, 2), 1, 1, 2, 2)
            && !freshSingle.intersects(idx.computeTileMask(3, 0, 4, 3), 3, 0, 4, 3),
            "fresh 256-rect single-tile layer preserves exact overlap parity");
        check(layer.intersects(sparseMask, 2, 202, 4, 204), "sparse tile hit returns true");
        layer.clear();
        int sumCounts = 0;
        for (int c : layer.tileCount) sumCounts += c;
        check(sumCounts == 0, "layer.clear zeroes tileCount");

        // #3881: Warm-tier grace window keeps 65..256 layers (with lazy NodeLayer allocation) and
        // 4,097..16,384-rect bounds across OVERSIZED_GRACE_RESETS quiet resets, trims once cold,
        // and trims immediately above MAX_WARM_* or when forced (!active).
        final class StubGuiNode implements GuiNodeAccess {
            final StubGuiNode parent;
            long tag;
            StubGuiNode(StubGuiNode parent) { this.parent = parent; }
            @Override public Object marrow$parent() { return parent; }
            @Override public Object marrow$up() { return null; }
            @Override public long marrow$getSpatialTag() { return tag; }
            @Override public void marrow$setSpatialTag(long t) { tag = t; }
            @Override public void marrow$resetForReuse(int maxList) {}
        }
        StubGuiNode[] chain = new StubGuiNode[65];
        for (int i = 0; i < chain.length; i++) chain[i] = new StubGuiNode(i == 0 ? null : chain[i - 1]);
        GuiRenderStateSpatialAccel.SpatialIndex gIdx = new GuiRenderStateSpatialAccel.SpatialIndex();
        gIdx.beginStratum(chain[0], 640, 360);
        for (int i = 1; i < 65; i++) gIdx.onUp(chain[i]);
        check(gIdx.layers.length == 128 && gIdx.layers[64] != null && gIdx.layers[65] == null,
            "65-layer growth allocates NodeLayer lazily (slot 65 stays null)");
        // Reset 0 sees oversizedUsed=true -> sets grace=OVERSIZED_GRACE_RESETS; stays warm.
        gIdx.beginStratum(chain[0], 640, 360);
        gIdx.trimAfterReset();
        check(gIdx.layers.length == 128 && gIdx.nodes[64] == null,
            "65-layer table stays warm after reset while clearing node references");
        for (int q = 1; q < GuiRenderStateSpatialAccel.OVERSIZED_GRACE_RESETS; q++) {
            gIdx.beginStratum(chain[0], 640, 360);
            gIdx.trimAfterReset();
            check(gIdx.layers.length == 128, "layers stay warm on quiet reset " + q);
        }
        gIdx.beginStratum(chain[0], 640, 360);
        gIdx.trimAfterReset();
        check(gIdx.layers.length == GuiRenderStateSpatialAccel.MAX_RETAINED_LAYERS && !gIdx.hasOversized,
            "layers trim back to 64 after grace window");

        // Breadth: 4,097 rects stay warm across grace; > MAX_WARM_BOUNDS_INTS trims immediately.
        for (int i = 0; i < 4097; i++) {
            int x = (i % 80) * 7, y = (i / 80) * 6;
            gIdx.layers[0].addBounds(gIdx, x, y, x + 5, y + 5, gIdx.computeTileMask(x, y, x + 5, y + 5));
        }
        int[] warmBounds = gIdx.layers[0].bounds;
        check(warmBounds.length == 32768, "4,097 rects grow bounds to 32,768 ints");
        gIdx.beginStratum(chain[0], 640, 360);
        gIdx.trimAfterReset();
        check(gIdx.layers[0].bounds == warmBounds, "4,097-rect bounds retained on next reset");
        gIdx.layers[0].bounds = new int[GuiRenderStateSpatialAccel.MAX_WARM_BOUNDS_INTS * 2];
        gIdx.hasOversized = true;
        gIdx.oversizedUsed = true;
        gIdx.trimAfterReset();
        check(gIdx.layers[0].bounds.length == 256 && !gIdx.hasOversized,
            "bounds above MAX_WARM_BOUNDS_INTS trim immediately");
    }

    // ---- Reflection helpers for bit-for-bit GuiRenderState tree comparison ----

    private static Field fStrata;
    private static Field fCurrent;
    private static Field fLastBounds;
    private static Field fFirstAfterBlur;
    private static Field fNodeUp;
    private static Field fNodeElements;
    private static Field fNodeGlyphs;
    private static Field fNodeItems;
    private static Field fNodeTexts;
    private static Field fNodePips;
    private static Method mFindAppropriateNode;
    private static Method mNodeAddGuiElement;
    private static Method mNodeAddPip;

    private static void initReflection() throws Exception {
        fStrata = GuiRenderState.class.getDeclaredField("strata");
        fStrata.setAccessible(true);
        fCurrent = GuiRenderState.class.getDeclaredField("current");
        fCurrent.setAccessible(true);
        fLastBounds = GuiRenderState.class.getDeclaredField("lastElementBounds");
        fLastBounds.setAccessible(true);
        fFirstAfterBlur = GuiRenderState.class.getDeclaredField("firstStratumAfterBlur");
        fFirstAfterBlur.setAccessible(true);
        mFindAppropriateNode = GuiRenderState.class.getDeclaredMethod(
            "findAppropriateNode", net.minecraft.client.renderer.state.gui.ScreenArea.class);
        mFindAppropriateNode.setAccessible(true);

        Class<?> nodeCls = Class.forName("net.minecraft.client.renderer.state.gui.GuiRenderState$Node");
        fNodeUp = nodeCls.getDeclaredField("up");
        fNodeUp.setAccessible(true);
        fNodeElements = nodeCls.getDeclaredField("elementStates");
        fNodeElements.setAccessible(true);
        fNodeGlyphs = nodeCls.getDeclaredField("glyphStates");
        fNodeGlyphs.setAccessible(true);
        fNodeItems = nodeCls.getDeclaredField("itemStates");
        fNodeItems.setAccessible(true);
        fNodeTexts = nodeCls.getDeclaredField("textStates");
        fNodeTexts.setAccessible(true);
        fNodePips = nodeCls.getDeclaredField("picturesInPictureStates");
        fNodePips.setAccessible(true);
        mNodeAddGuiElement = nodeCls.getDeclaredMethod("addGuiElement", GuiElementRenderState.class);
        mNodeAddGuiElement.setAccessible(true);
        mNodeAddPip = nodeCls.getDeclaredMethod("addPicturesInPictureState", PictureInPictureRenderState.class);
        mNodeAddPip.setAccessible(true);
    }

    /**
     * Calls {@link GuiRenderState#addGuiElement} when full runtime deps ({@code commons-lang3} for
     * {@code SharedConstants.<clinit>}) are present, or invokes {@code findAppropriateNode} +
     * {@code current.addGuiElement} directly on the slim 18-JAR CI classpath.
     */
    private static void addElem(GuiRenderState state, GuiElementRenderState elem) {
        if (HAS_COMMONS_LANG3) {
            state.addGuiElement(elem);
            return;
        }
        try {
            if ((boolean) mFindAppropriateNode.invoke(state, elem)) {
                mNodeAddGuiElement.invoke(fCurrent.get(state), elem);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    private static void addPip(GuiRenderState state, PictureInPictureRenderState pip) {
        if (HAS_COMMONS_LANG3) {
            state.addPicturesInPictureState(pip);
            return;
        }
        try {
            if ((boolean) mFindAppropriateNode.invoke(state, pip)) {
                mNodeAddPip.invoke(fCurrent.get(state), pip);
            }
        } catch (Exception e) {
            throw new RuntimeException(e);
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertStateParity(String label, GuiRenderState vanilla, GuiRenderState accel)
        throws Exception {
        check(fFirstAfterBlur.getInt(vanilla) == fFirstAfterBlur.getInt(accel),
            label + ": firstStratumAfterBlur matches");
        check(fLastBounds.get(vanilla) == fLastBounds.get(accel),
            label + ": lastElementBounds matches");

        List<Object> vs = (List<Object>) fStrata.get(vanilla);
        List<Object> as = (List<Object>) fStrata.get(accel);
        check(vs.size() == as.size(),
            label + ": strata count " + vs.size() + " vs " + as.size());

        Object vCur = fCurrent.get(vanilla);
        Object aCur = fCurrent.get(accel);
        int vCurStratum = -1;
        int vCurDepth = -1;
        int aCurStratum = -1;
        int aCurDepth = -1;

        for (int s = 0; s < vs.size(); s++) {
            Object vn = vs.get(s);
            Object an = as.get(s);
            int depth = 0;
            while (vn != null || an != null) {
                check(vn != null && an != null,
                    label + ": stratum " + s + " depth mismatch at layer " + depth);
                if (vn == vCur) {
                    vCurStratum = s;
                    vCurDepth = depth;
                }
                if (an == aCur) {
                    aCurStratum = s;
                    aCurDepth = depth;
                }
                assertListIdentity(label + " s" + s + "L" + depth + " elements",
                    (List<?>) fNodeElements.get(vn), (List<?>) fNodeElements.get(an));
                assertListIdentity(label + " s" + s + "L" + depth + " glyphs",
                    (List<?>) fNodeGlyphs.get(vn), (List<?>) fNodeGlyphs.get(an));
                assertListIdentity(label + " s" + s + "L" + depth + " items",
                    (List<?>) fNodeItems.get(vn), (List<?>) fNodeItems.get(an));
                assertListIdentity(label + " s" + s + "L" + depth + " texts",
                    (List<?>) fNodeTexts.get(vn), (List<?>) fNodeTexts.get(an));
                assertListIdentity(label + " s" + s + "L" + depth + " pips",
                    (List<?>) fNodePips.get(vn), (List<?>) fNodePips.get(an));
                vn = fNodeUp.get(vn);
                an = fNodeUp.get(an);
                depth++;
            }
        }
        check(vCurStratum == aCurStratum && vCurDepth == aCurDepth,
            label + ": current node position (" + vCurStratum + "," + vCurDepth
                + ") vs (" + aCurStratum + "," + aCurDepth + ")");
    }

    private static void assertListIdentity(String label, List<?> a, List<?> b) {
        if (a == null && b == null) {
            return;
        }
        check(a != null && b != null, label + ": nullness mismatch");
        check(a.size() == b.size(), label + ": size " + a.size() + " vs " + b.size());
        for (int i = 0; i < a.size(); i++) {
            check(a.get(i) == b.get(i), label + ": element mismatch at index " + i);
        }
    }

    private interface Op {
        void apply(GuiRenderState state);
    }

    private static void runDifferentialScenario(String name, int guiW, int guiH, List<Op> ops)
        throws Exception {
        GuiRenderStateSpatialAccel.setGuiScreenSize(guiW, guiH);

        // Run vanilla (spatial disabled).
        setSpatialEnabled(false);
        GuiRenderState vanilla = new GuiRenderState();
        for (Op op : ops) {
            op.apply(vanilla);
        }

        // Run accelerated (spatial enabled).
        setSpatialEnabled(true);
        GuiRenderState accel = new GuiRenderState();
        for (Op op : ops) {
            op.apply(accel);
        }

        assertStateParity(name, vanilla, accel);
    }

    private static void setSpatialEnabled(boolean on) {
        GuiRenderStateSpatialAccel.enabled = on;
        HudCacheBridge.enabled = false;
        RenderAccelState.stateDedup = false;
        GuiRenderStateSpatialAccel.refreshActive();
    }

    private static void runTransformedParity() throws Exception {
        initReflection();
        GuiRenderStateSpatialAccel.resetStats();

        // Verify instrumentation actually injected our interfaces!
        GuiRenderState probe = new GuiRenderState();
        check(probe instanceof GuiRenderStateAccess, "GuiRenderState implements GuiRenderStateAccess");
        Object curNode = ((GuiRenderStateAccess) probe).marrow$getCurrentNode();
        check(curNode instanceof GuiNodeAccess, "GuiRenderState$Node implements GuiNodeAccess");

        // 1. Bare Marrow untouched check: when disabled, spatialIndex remains null.
        setSpatialEnabled(false);
        GuiRenderState bare = new GuiRenderState();
        addElem(bare, new DummyElement(new ScreenRectangle(10, 10, 50, 50)));
        addElem(bare, new DummyElement(new ScreenRectangle(20, 20, 10, 10)));
        check(((GuiRenderStateAccess) bare).marrow$getSpatialIndex() == null,
            "bare Marrow never allocates SpatialIndex");

        // 2. Empty / null / zero-size / negative-size / touching / negative / huge coords.
        List<Op> edgeOps = new ArrayList<>();
        ScreenRectangle[] rects = {
            null,
            ScreenRectangle.empty(),
            new ScreenRectangle(0, 0, 100, 100),
            new ScreenRectangle(10, 10, 0, 0),       // zero-size inside (0,0,100,100) -> intersects AND encompasses!
            new ScreenRectangle(50, 50, -10, -10),   // negative-size inside (0,0,100,100)
            new ScreenRectangle(100, 0, 50, 50),     // touching right edge (no intersection)
            new ScreenRectangle(0, 100, 50, 50),     // touching bottom edge (no intersection)
            new ScreenRectangle(99, 0, 50, 50),      // overlaps by 1px
            new ScreenRectangle(-200, -200, 150, 150),
            new ScreenRectangle(-100, -100, 150, 150),
            new ScreenRectangle(Integer.MIN_VALUE, 0, 100, 100),
            new ScreenRectangle(Integer.MAX_VALUE - 20, 0, 20, 100),
            new ScreenRectangle(Integer.MAX_VALUE - 5, 10, 10, 10), // wraparound right
            new ScreenRectangle(10, 10, 0, 20),
            new ScreenRectangle(10, 10, 20, 0),
            new ScreenRectangle(5, 5, 10, 30)
        };
        for (ScreenRectangle r : rects) {
            GuiElementRenderState el = new DummyElement(r);
            edgeOps.add(s -> addElem(s, el));
        }
        runDifferentialScenario("edge-cases", 640, 360, edgeOps);

        // 3. Encompasses fast-path across nextStratum() and across reset()!
        List<Op> encompassOps = new ArrayList<>();
        DummyElement big = new DummyElement(new ScreenRectangle(0, 0, 200, 200));
        DummyElement small1 = new DummyElement(new ScreenRectangle(20, 20, 30, 30));
        DummyElement small2 = new DummyElement(new ScreenRectangle(25, 25, 10, 10));
        DummyElement outside = new DummyElement(new ScreenRectangle(300, 300, 20, 20));
        encompassOps.add(s -> addElem(s, big));
        encompassOps.add(s -> addElem(s, small1)); // encompasses -> up()
        encompassOps.add(s -> addElem(s, small2)); // encompasses -> up()
        encompassOps.add(s -> addElem(s, outside)); // navigates back to layer 0
        encompassOps.add(s -> addElem(s, big));     // intersects layer 0 -> layer 1 (no new node!)
        encompassOps.add(GuiRenderState::nextStratum);
        encompassOps.add(GuiRenderState::blurBeforeThisStratum);
        // lastElementBounds is still `big` across nextStratum()!
        encompassOps.add(s -> addElem(s, small1));  // encompasses across stratum -> up() on empty root!
        encompassOps.add(s -> addElem(s, outside));
        encompassOps.add(GuiRenderState::reset);
        // lastElementBounds is still `outside` across reset()!
        DummyElement insideOutside = new DummyElement(new ScreenRectangle(305, 305, 5, 5));
        encompassOps.add(s -> addElem(s, insideOutside)); // encompasses across reset()!
        encompassOps.add(s -> addElem(s, big));
        runDifferentialScenario("encompasses-stratum-reset", 640, 360, encompassOps);

        // 4. addBlitToCurrentLayer (both directly on active stratum AND via forEachPictureInPicture on earlier stratum)
        List<Op> blitOps = new ArrayList<>();
        DummyElement bg = new DummyElement(new ScreenRectangle(10, 10, 80, 80));
        DummyPip pip0 = new DummyPip(new ScreenRectangle(20, 20, 32, 32));
        BlitRenderState blitOnS0 = dummyBlit(new ScreenRectangle(20, 20, 32, 32));
        BlitRenderState directBlit = dummyBlit(new ScreenRectangle(200, 200, 40, 40));
        BlitRenderState nullBoundsBlit = dummyBlit(null);
        DummyElement overlappingDirectBlit = new DummyElement(new ScreenRectangle(210, 210, 20, 20));
        DummyElement nonOverlapping = new DummyElement(new ScreenRectangle(300, 200, 20, 20));
        DummyElement glyph = new DummyElement(new ScreenRectangle(210, 210, 20, 20));
        blitOps.add(s -> addElem(s, bg));
        blitOps.add(s -> addPip(s, pip0));
        blitOps.add(GuiRenderState::nextStratum);
        blitOps.add(s -> s.addBlitToCurrentLayer(directBlit));
        blitOps.add(s -> s.addBlitToCurrentLayer(nullBoundsBlit));
        blitOps.add(s -> s.addGlyphToCurrentLayer(glyph)); // glyphs are NOT checked by findAppropriateNode!
        // Simulate GuiRenderer.preparePictureInPicture adding blit to earlier stratum 0:
        blitOps.add(s -> s.forEachPictureInPicture(p -> s.addBlitToCurrentLayer(blitOnS0)));
        // Now add an element overlapping directBlit in stratum 1: MUST go to layer 1!
        blitOps.add(s -> addElem(s, overlappingDirectBlit));
        blitOps.add(s -> addElem(s, nonOverlapping));
        runDifferentialScenario("addBlitToCurrentLayer-and-forEachPip", 640, 360, blitOps);

        // 5. Dense 500-element creative / F3 / interleaved layout (triggers chunk + bucket + largeRects).
        List<Op> denseOps = new ArrayList<>();
        Random rng = new Random(0xF3_C2EA71FEL);
        // 500 elements across 3 strata with mixed PiP, elements, blits, and full-screen overlays
        for (int i = 0; i < 200; i++) {
            // F3-style left and right columns (background + text-like overlay)
            int x = (i & 1) == 0 ? 2 : 420;
            int y = 2 + (i >> 1) * 9;
            int w = 140 + rng.nextInt(80);
            DummyElement lineBg = new DummyElement(new ScreenRectangle(x, y, w, 9));
            DummyElement lineFg = new DummyElement(new ScreenRectangle(x + 1, y + 1, w - 2, 7));
            denseOps.add(s -> addElem(s, lineBg));
            denseOps.add(s -> addElem(s, lineFg));
        }
        denseOps.add(GuiRenderState::nextStratum);
        // Full-screen translucent dimmer + 18x12 = 216 inventory slots + interleaved random rects
        DummyElement dimmer = new DummyElement(new ScreenRectangle(0, 0, 640, 360));
        denseOps.add(s -> addElem(s, dimmer));
        for (int row = 0; row < 12; row++) {
            for (int col = 0; col < 18; col++) {
                int sx = 40 + col * 18;
                int sy = 30 + row * 18;
                DummyElement slotBg = new DummyElement(new ScreenRectangle(sx, sy, 18, 18));
                DummyElement itemIcon = new DummyElement(new ScreenRectangle(sx + 1, sy + 1, 16, 16));
                DummyElement countText = new DummyElement(new ScreenRectangle(sx + 8, sy + 9, 9, 8));
                denseOps.add(s -> addElem(s, slotBg));
                denseOps.add(s -> addElem(s, itemIcon));
                denseOps.add(s -> addElem(s, countText));
            }
        }
        // Interleaved random rects (stress bucket mode with non-spatial order)
        for (int i = 0; i < 200; i++) {
            int x = rng.nextInt(700) - 30;
            int y = rng.nextInt(400) - 20;
            int w = rng.nextInt(120) - 5;
            int h = rng.nextInt(60) - 5;
            if (i % 17 == 0) {
                BlitRenderState b = dummyBlit(new ScreenRectangle(x, y, w, h));
                denseOps.add(s -> s.addBlitToCurrentLayer(b));
            } else if (i % 13 == 0) {
                DummyPip p = new DummyPip(new ScreenRectangle(x, y, w, h));
                denseOps.add(s -> addPip(s, p));
            } else {
                DummyElement e = new DummyElement(new ScreenRectangle(x, y, w, h));
                denseOps.add(s -> addElem(s, e));
            }
        }
        runDifferentialScenario("dense-f3-and-creative-500plus", 640, 360, denseOps);

        // 6. Multiple concurrent GuiRenderState instances interleaved (main + postGuiState + entityGuiState).
        setSpatialEnabled(false);
        GuiRenderState vMain = new GuiRenderState();
        GuiRenderState vPost = new GuiRenderState();
        GuiRenderState vEntity = new GuiRenderState();
        setSpatialEnabled(true);
        GuiRenderState aMain = new GuiRenderState();
        GuiRenderState aPost = new GuiRenderState();
        GuiRenderState aEntity = new GuiRenderState();

        Random multiRng = new Random(0xBEEF_1234L);
        for (int step = 0; step < 300; step++) {
            int which = multiRng.nextInt(3);
            int action = multiRng.nextInt(20);
            Op op;
            if (action == 0) {
                op = GuiRenderState::nextStratum;
            } else if (action == 1) {
                op = GuiRenderState::reset;
            } else if (action == 2) {
                op = GuiRenderState::up;
            } else if (action == 3) {
                BlitRenderState b = dummyBlit(new ScreenRectangle(
                    multiRng.nextInt(500), multiRng.nextInt(300), 20, 20));
                op = s -> s.addBlitToCurrentLayer(b);
            } else {
                DummyElement e = new DummyElement(new ScreenRectangle(
                    multiRng.nextInt(500), multiRng.nextInt(300),
                    multiRng.nextInt(80), multiRng.nextInt(60)));
                op = s -> addElem(s, e);
            }
            setSpatialEnabled(false);
            op.apply(which == 0 ? vMain : (which == 1 ? vPost : vEntity));
            setSpatialEnabled(true);
            op.apply(which == 0 ? aMain : (which == 1 ? aPost : aEntity));
        }
        assertStateParity("multi-instance main", vMain, aMain);
        assertStateParity("multi-instance post", vPost, aPost);
        assertStateParity("multi-instance entity", vEntity, aEntity);
        check(((GuiRenderStateAccess) aMain).marrow$getSpatialIndex()
                != ((GuiRenderStateAccess) aPost).marrow$getSpatialIndex()
            && ((GuiRenderStateAccess) aPost).marrow$getSpatialIndex()
                != ((GuiRenderStateAccess) aEntity).marrow$getSpatialIndex(),
            "each GuiRenderState owns an isolated SpatialIndex");

        // 7. Zero-allocation steady-state reuse across reset() frames!
        setSpatialEnabled(true);
        GuiRenderState reuse = new GuiRenderState();
        // Warmup frame: populate 4 layers with elements
        for (int i = 0; i < 4; i++) {
            addElem(reuse, new DummyElement(new ScreenRectangle(100, 100, 40, 40)));
        }
        GuiRenderStateSpatialAccel.SpatialIndex idx =
            (GuiRenderStateSpatialAccel.SpatialIndex) ((GuiRenderStateAccess) reuse).marrow$getSpatialIndex();
        check(idx != null && idx.layerCount == 4, "warmup produced 4 layers");
        GuiRenderStateSpatialAccel.NodeLayer layer0Ref = idx.layers[0];
        int[] bounds0Ref = layer0Ref.bounds;
        int[] chunkAabb0Ref = layer0Ref.chunkAabb;
        long[] chunks0Ref = layer0Ref.chunkMasks;
        GuiNodeAccess[] nodesArrRef = idx.nodes;

        for (int frame = 0; frame < 10; frame++) {
            reuse.reset();
            check(idx.nodes[1] == null && idx.nodes[2] == null && idx.nodes[3] == null,
                "reset releases prior frame Node references");
            for (int i = 0; i < 4; i++) {
                addElem(reuse, new DummyElement(new ScreenRectangle(100, 100, 40, 40)));
            }
            check(((GuiRenderStateAccess) reuse).marrow$getSpatialIndex() == idx,
                "SpatialIndex instance reused across reset()");
            check(idx.nodes == nodesArrRef, "nodes array reused across reset()");
            check(idx.layers[0] == layer0Ref, "NodeLayer instance reused across reset()");
            check(idx.layers[0].bounds == bounds0Ref, "bounds[] reused across reset()");
            check(idx.layers[0].chunkAabb == chunkAabb0Ref, "chunkAabb[] reused across reset()");
            check(idx.layers[0].chunkMasks == chunks0Ref, "chunkMasks[] reused across reset()");
        }

        // 8. Mid-frame enable transition safety (disabled -> enabled mid-frame -> stays vanilla until next reset/stratum).
        setSpatialEnabled(false);
        GuiRenderState midVanilla = new GuiRenderState();
        GuiRenderState midToggle = new GuiRenderState();
        DummyElement pre1 = new DummyElement(new ScreenRectangle(50, 50, 40, 40));
        DummyElement pre2 = new DummyElement(new ScreenRectangle(60, 60, 40, 40));
        addElem(midVanilla, pre1);
        addElem(midToggle, pre1);
        // Now flip spatial ON mid-stratum!
        setSpatialEnabled(true);
        addElem(midToggle, pre2); // must fall back to vanilla because idx is unsynced!
        setSpatialEnabled(false);
        addElem(midVanilla, pre2);
        assertStateParity("mid-frame-enable-fallback", midVanilla, midToggle);
        // After reset(), spatial index syncs cleanly and produces identical results.
        setSpatialEnabled(true);
        midToggle.reset();
        addElem(midToggle, pre1);
        addElem(midToggle, pre2);
        setSpatialEnabled(false);
        midVanilla.reset();
        addElem(midVanilla, pre1);
        addElem(midVanilla, pre2);
        assertStateParity("post-reset-resync", midVanilla, midToggle);

        // 8b. Mid-stratum true -> false -> (non-overlapping add) -> true -> (overlapping add)
        // must unsync on the disabled navigate so the re-enabled add falls back to vanilla.
        setSpatialEnabled(true);
        GuiRenderState tftToggle = new GuiRenderState();
        setSpatialEnabled(false);
        GuiRenderState tftVanilla = new GuiRenderState();
        DummyElement first = new DummyElement(new ScreenRectangle(10, 10, 20, 20));
        DummyElement nonOverlap = new DummyElement(new ScreenRectangle(300, 200, 40, 40));
        DummyElement overlapSecond = new DummyElement(new ScreenRectangle(310, 210, 20, 20));
        setSpatialEnabled(true);
        addElem(tftToggle, first);
        setSpatialEnabled(false);
        addElem(tftVanilla, first);
        // Flip OFF mid-stratum and add a non-overlapping element (hits tryNavigate while !active).
        addElem(tftToggle, nonOverlap);
        addElem(tftVanilla, nonOverlap);
        GuiRenderStateSpatialAccel.SpatialIndex tftIdx =
            (GuiRenderStateSpatialAccel.SpatialIndex) ((GuiRenderStateAccess) tftToggle).marrow$getSpatialIndex();
        check(tftIdx != null && !tftIdx.synced, "tryNavigate while !active unsyncs SpatialIndex");
        // Flip back ON in the same stratum and add an element overlapping nonOverlap.
        setSpatialEnabled(true);
        addElem(tftToggle, overlapSecond);
        setSpatialEnabled(false);
        addElem(tftVanilla, overlapSecond);
        assertStateParity("mid-stratum-true-false-true-navigate", tftVanilla, tftToggle);

        // 8c. Same mid-stratum true -> false -> true via encompasses (onEncompassesUp while !active).
        setSpatialEnabled(true);
        GuiRenderState encToggle = new GuiRenderState();
        setSpatialEnabled(false);
        GuiRenderState encVanilla = new GuiRenderState();
        DummyElement encOuter = new DummyElement(new ScreenRectangle(0, 0, 100, 100));
        DummyElement encInner = new DummyElement(new ScreenRectangle(10, 10, 20, 20));
        DummyElement encOverlap = new DummyElement(new ScreenRectangle(15, 15, 10, 10));
        setSpatialEnabled(true);
        addElem(encToggle, encOuter);
        setSpatialEnabled(false);
        addElem(encVanilla, encOuter);
        addElem(encToggle, encInner); // encompasses while !active -> up() + onEncompassesUp unsyncs
        addElem(encVanilla, encInner);
        GuiRenderStateSpatialAccel.SpatialIndex encIdx =
            (GuiRenderStateSpatialAccel.SpatialIndex) ((GuiRenderStateAccess) encToggle).marrow$getSpatialIndex();
        check(encIdx != null && !encIdx.synced, "onEncompassesUp while !active unsyncs SpatialIndex");
        setSpatialEnabled(true);
        addElem(encToggle, encOverlap);
        setSpatialEnabled(false);
        addElem(encVanilla, encOverlap);
        assertStateParity("mid-stratum-true-false-true-encompasses", encVanilla, encToggle);

        // 9. Exact-class guard: subclasses of GuiRenderState stay on vanilla with no SpatialIndex.
        setSpatialEnabled(true);
        SubGuiRenderState sub = new SubGuiRenderState();
        addElem(sub, new DummyElement(new ScreenRectangle(0, 0, 50, 50)));
        addElem(sub, new DummyElement(new ScreenRectangle(10, 10, 20, 20)));
        sub.reset();
        addElem(sub, new DummyElement(new ScreenRectangle(10, 10, 20, 20)));
        check(((GuiRenderStateAccess) sub).marrow$getSpatialIndex() == null,
            "GuiRenderState subclass never attaches SpatialIndex");
        check(sub.upCalls > 0, "GuiRenderState subclass keeps its overridden up() calls");

        // 10. onReset trims oversized buffers even when disabled (!active).
        setSpatialEnabled(true);
        GuiRenderState trimState = new GuiRenderState();
        GuiRenderStateSpatialAccel.SpatialIndex trimIdx =
            (GuiRenderStateSpatialAccel.SpatialIndex) ((GuiRenderStateAccess) trimState).marrow$getSpatialIndex();
        check(trimIdx != null, "trimState initialized SpatialIndex");
        trimIdx.layers[0].bounds = new int[32768];
        trimIdx.hasOversized = true;
        setSpatialEnabled(false);
        trimState.reset();
        check(!trimIdx.synced && !trimIdx.hasOversized && trimIdx.layers[0].bounds.length == 256,
            "onReset while !active unsyncs and trims oversized buffers");

        // 11. #3239: Root node and elementStates ArrayList reuse across reset(), null on empty
        // frame, child/up cleared, oversized list dropped, distinct states isolated, and pool
        // cleared when disabled.
        setSpatialEnabled(true);
        GuiRenderState poolA = new GuiRenderState();
        GuiRenderState poolB = new GuiRenderState();
        GuiRenderStateAccess accA = (GuiRenderStateAccess) poolA;
        GuiRenderStateAccess accB = (GuiRenderStateAccess) poolB;
        DummyElement e0 = new DummyElement(new ScreenRectangle(0, 0, 10, 10));
        DummyElement e1 = new DummyElement(new ScreenRectangle(0, 0, 10, 10));
        addElem(poolA, e0);
        addElem(poolA, e1); // overlaps -> creates up node
        Object rootA1 = ((List<?>) fStrata.get(poolA)).get(0);
        Object listA1 = fNodeElements.get(rootA1);
        check(fNodeUp.get(rootA1) != null, "rootA1 has child up node before reset");
        poolA.nextStratum();
        poolA.blurBeforeThisStratum();
        Object rootA1s2 = accA.marrow$getCurrentNode();
        poolA.reset();
        Object rootA2 = accA.marrow$getCurrentNode();
        check(rootA2 == rootA1, "stratum 0 root node reused across reset");
        check(fNodeUp.get(rootA2) == null, "reused root clears up link");
        check(fNodeElements.get(rootA2) == null, "reused root keeps elementStates null when empty");
        check(fFirstAfterBlur.getInt(poolA) == Integer.MAX_VALUE, "blur boundary resets to MAX_VALUE");
        // Use disjoint bounds so vanilla's preserved lastElementBounds does not trigger up().
        DummyElement e2 = new DummyElement(new ScreenRectangle(50, 50, 10, 10));
        addElem(poolA, e2);
        check(fNodeElements.get(rootA2) == listA1 && ((List<?>) listA1).size() == 1,
            "reused root reuses cleared elementStates ArrayList");
        poolA.nextStratum();
        check(accA.marrow$getCurrentNode() == rootA1s2, "stratum 1 root node reused in order");
        poolB.reset();
        check(accB.marrow$getCurrentNode() != rootA1 && accB.marrow$getCurrentNode() != rootA1s2,
            "distinct GuiRenderState instances never share pooled root nodes");
        // Oversized element list (> MAX_RETAINED_ELEMENT_LIST) is dropped on reset.
        poolA.reset();
        for (int i = 0; i <= GuiRenderStateSpatialAccel.MAX_RETAINED_ELEMENT_LIST; i++) {
            mNodeAddGuiElement.invoke(accA.marrow$getCurrentNode(), e0);
        }
        Object hugeList = fNodeElements.get(accA.marrow$getCurrentNode());
        poolA.reset();
        DummyElement e3 = new DummyElement(new ScreenRectangle(100, 100, 10, 10));
        addElem(poolA, e3);
        check(fNodeElements.get(accA.marrow$getCurrentNode()) != hugeList,
            "oversized elementStates list is dropped on reset");
        // Disabling drops pooled roots and allocates a fresh root on reset.
        Object beforeDisable = accA.marrow$getCurrentNode();
        setSpatialEnabled(false);
        poolA.reset();
        check(accA.marrow$getCurrentNode() != beforeDisable, "disabled reset does not reuse root node");
        GuiRenderStateSpatialAccel.SpatialIndex idxA =
            (GuiRenderStateSpatialAccel.SpatialIndex) accA.marrow$getSpatialIndex();
        check(idxA.pooledRootCount == 0, "disabled reset clears pooled root nodes");

        String summary = GuiRenderStateSpatialAccel.statsSummary();
        check(summary.startsWith("[marrow-accel] gui_spatial "), "statsSummary format: " + summary);
        System.out.println("[GuiRenderStateSpatialAccelTest:agent-run] PASS (" + checks + " checks) " + summary);
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && "agent-run".equals(args[0])) {
            runTransformedParity();
            return;
        }
        testTileMaskMathematicalSoundness();
        testGatingAndAblation();
        testNodeLayerChunkAndBucketModes();

        // Launch child JVM with minimal -javaagent applying Mc264Hooks + Mc264SceneHooks.
        Path agentJar = Files.createTempFile("marrow-gui-spatial-test-", ".jar");
        try {
            Manifest mf = new Manifest();
            mf.getMainAttributes().putValue("Manifest-Version", "1.0");
            mf.getMainAttributes().putValue("Premain-Class", Agent.class.getName());
            try (JarOutputStream out = new JarOutputStream(Files.newOutputStream(agentJar), mf)) {
                out.finish();
            }
            List<String> cmd = new ArrayList<>();
            cmd.add(Path.of(System.getProperty("java.home"), "bin", "java").toString());
            cmd.add("--enable-native-access=ALL-UNNAMED");
            cmd.add("-ea");
            cmd.add("-Dmarrow.accel.stats=true");
            cmd.add("-javaagent:" + agentJar);
            cmd.add("-cp");
            cmd.add(System.getProperty("java.class.path"));
            cmd.add(GuiRenderStateSpatialAccelTest.class.getName());
            cmd.add("agent-run");
            int rc = new ProcessBuilder(cmd).inheritIO().start().waitFor();
            check(rc == 0, "agent-run child exited " + rc);
        } finally {
            Files.deleteIfExists(agentJar);
        }
        System.out.println("[GuiRenderStateSpatialAccelTest] PASS (" + checks + " checks)");
    }

    /** Minimal test-only transformer applying {@link Mc264Hooks} then {@link Mc264SceneHooks}. */
    public static final class Agent implements ClassFileTransformer {
        public static void premain(String args, Instrumentation inst) {
            inst.addTransformer(new Agent());
        }

        @Override
        public byte[] transform(
            ClassLoader loader,
            String className,
            Class<?> classBeingRedefined,
            ProtectionDomain protectionDomain,
            byte[] classfileBuffer
        ) {
            if (!Mc264SceneHooks.CLS_GUI_RENDER_STATE.equals(className)
                && !Mc264SceneHooks.CLS_GUI_RENDER_STATE_NODE.equals(className)) {
                return null;
            }
            ClassHierarchyResolver resolver = ClassFileHooker.offlineResolver(
                loader != null ? ClassFileHooker.resolverFor(loader) : null);
            byte[] cur = classfileBuffer;
            if (Mc264Hooks.isTargetClass(className, false)) {
                byte[] p = Mc264Hooks.patchClass(className, cur, false, resolver);
                if (p != null) {
                    cur = p;
                }
            }
            byte[] p2 = Mc264SceneHooks.patchClass(className, cur, false, resolver);
            return p2 != null ? p2 : cur;
        }
    }
}
