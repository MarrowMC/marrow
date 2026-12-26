package com.marrow.mc264;

import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.LocalSkinAccess;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.pipeline.CompiledRenderPipeline;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.renderer.RenderPassLayouts;
import net.minecraft.client.renderer.pipeline.RenderPipelines;
import net.minecraft.client.renderer.texture.TextureHandle;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.entity.player.PlayerSkin;
import org.joml.Vector4f;
import org.joml.Vector4fc;

/**
 * Copies loaded vanilla player skin textures into bounded {@code 64x64} RGBA8 client memory for
 * {@code Ui.player_skin} via Renderpearl (zero OpenGL, zero reflection, zero filesystem or URL I/O).
 * Mods receive only the pixels and the arm model, never a profile, property, URL, or path.
 */
final class Mc264PlayerSkins {
    /** Sizes and model tags matching {@code packages/sdk/player_skin.blood}. */
    static final int SIZE = 64;
    static final int REQ_BYTES = HostQueryCodec.PLAYER_SKIN_REQ_BYTES;
    static final int PIXEL_BYTES = SIZE * SIZE * 4;
    static final int REPLY_BYTES = HostQueryCodec.PLAYER_SKIN_REPLY_BYTES;
    static final int MODEL_WIDE = 1;
    static final int MODEL_SLIM = 2;

    /** Maximum cached skin textures (covers more than the 80-entry vanilla tab list). */
    static final int MAX_CACHED = 128;
    /** Maximum concurrent scheduled or fenced GPU readbacks. */
    static final int MAX_IN_FLIGHT = 8;
    /** Upper bound on source skin texture width/height before blitting to {@code 64x64}. */
    static final int MAX_SOURCE_DIM = 4096;

    private static final Optional<Vector4fc> CLEAR_TRANSPARENT = Optional.of(new Vector4f(0.0f, 0.0f, 0.0f, 0.0f));
    private static final byte[] FAILED_COPY = new byte[0];

    private final Mc264Adapter adapter;
    private final PixelCache<Identifier> cache = new PixelCache<>();
    private final OwnLookup<PlayerSkin> own = new OwnLookup<>();
    private final Set<Target> liveTargets = new HashSet<>();

    Mc264PlayerSkins(Mc264Adapter adapter) {
        this.adapter = adapter;
    }

    /**
     * Drops cached pixels and invalidates in-flight readbacks (resource reload or disconnect).
     * Keeps the signed-in player's lookup supplier (which holds no pixels) so it starts at most once.
     */
    void clear() {
        cache.clear();
    }

    /**
     * Drops cached pixels, resets the signed-in lookup, and (when called on the client/render thread)
     * closes any still-live GPU readback targets on client close or uninstall.
     */
    void close(boolean onRenderThread) {
        cache.clear();
        own.clear();
        if (!onRenderThread) {
            return;
        }
        List<Target> toClose;
        synchronized (liveTargets) {
            if (liveTargets.isEmpty()) {
                return;
            }
            toClose = new ArrayList<>(liveTargets);
            liveTargets.clear();
        }
        for (Target t : toClose) {
            t.close();
        }
    }

    long generation() {
        return cache.generation();
    }

    /** Bounded LRU pixel cache keyed by texture identifier, with bounded in-flight copies. */
    static final class PixelCache<K> {
        /** An empty array marks a texture whose GPU copy permanently failed in this generation. */
        private final Map<K, byte[]> pixels = new LinkedHashMap<>(16, 0.75f, true) {
            private static final long serialVersionUID = 1L;

            @Override
            protected boolean removeEldestEntry(Map.Entry<K, byte[]> eldest) {
                return size() > MAX_CACHED;
            }
        };
        private final Set<K> inFlight = new HashSet<>();
        private long generation;

        synchronized void clear() {
            generation++;
            pixels.clear();
            inFlight.clear();
        }

        synchronized long generation() {
            return generation;
        }

        /**
         * Atomically reserves a copy of {@code key} and returns the current generation ({@code >= 0}),
         * or {@code -1L} when already cached, already in flight, or at {@link #MAX_IN_FLIGHT}.
         */
        synchronized long begin(K key) {
            if (key == null || pixels.containsKey(key) || inFlight.size() >= MAX_IN_FLIGHT || !inFlight.add(key)) {
                return -1L;
            }
            return generation;
        }

        /** Releases a transient in-flight reservation without caching a failure sentinel. */
        synchronized void cancel(K key, long started) {
            if (started == generation) {
                inFlight.remove(key);
            }
        }

        /** Stores the result of a copy unless {@link #clear} ran since {@code started}. */
        synchronized void finish(K key, long started, byte[] rgba) {
            if (started == generation) {
                inFlight.remove(key);
                pixels.put(key, rgba != null ? rgba : FAILED_COPY);
            }
        }

        synchronized byte[] get(K key) {
            return pixels.get(key);
        }
    }

    /** Signed-in player skin lookup, started at most once from an already-completed startup profile future. */
    static final class OwnLookup<T> {
        private boolean started;
        private Supplier<T> lookup;

        synchronized void clear() {
            started = false;
            lookup = null;
        }

        /** Returns {@code null} while {@code profile} is unfinished, or permanently if failed/empty. */
        synchronized T get(CompletableFuture<?> profile, Function<Object, Supplier<T>> start) {
            if (!started && profile != null && profile.isDone()) {
                started = true;
                Object result = (profile.isCompletedExceptionally() || profile.isCancelled())
                    ? null
                    : profile.getNow(null);
                if (result != null && start != null) {
                    lookup = start.apply(result);
                }
            }
            return lookup != null ? lookup.get() : null;
        }
    }

    /** Selects the listed tab-list entry first, else the signed-in account. Any other UUID starts nothing. */
    static <T> T select(UUID uuid, Supplier<T> listed, UUID account, Supplier<T> own) {
        if (uuid == null) {
            return null;
        }
        if (listed != null) {
            return listed.get();
        }
        return account != null && uuid.equals(account) && own != null ? own.get() : null;
    }

    static boolean isRequest(byte[] in, byte[] out) {
        return in != null && out != null && in.length == REQ_BYTES && out.length >= REPLY_BYTES;
    }

    static boolean isValidSourceDims(int width, int height) {
        return width > 0 && height > 0 && width <= MAX_SOURCE_DIM && height <= MAX_SOURCE_DIM;
    }

    /** Runs on the client thread with a request that passed {@link #isRequest}. */
    long handle(Minecraft mc, byte[] in, byte[] out) {
        if (mc == null || !mc.isSameThread() || !isRequest(in, out) || !isAdapterActive()) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        PlayerSkin skin = skin(mc, new UUID(le64(in, 0), le64(in, 8)));
        if (skin == null || skin.body() == null || skin.body().texturePath() == null) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        Identifier path = skin.body().texturePath();
        byte[] cached = cache.get(path);
        if (cached == null) {
            long started = cache.begin(path);
            if (started >= 0L) {
                // Schedule outside the active hook because a hook can run while a render pass is open.
                mc.schedule(() -> copy(mc, path, started));
            }
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        return reply(cached, skin.model() == PlayerModelType.SLIM, out);
    }

    static long reply(byte[] rgba, boolean slim, byte[] out) {
        if (rgba == null || rgba.length != PIXEL_BYTES || out == null || out.length < REPLY_BYTES) {
            return HostQueryCodec.ERR_NOT_FOUND;
        }
        out[0] = (byte) (slim ? MODEL_SLIM : MODEL_WIDE);
        System.arraycopy(rgba, 0, out, 1, PIXEL_BYTES);
        return REPLY_BYTES;
    }

    private boolean isAdapterActive() {
        if (adapter == null) {
            return true;
        }
        return Mc264Adapter.active() == adapter
            && adapter.hostRuntime() != null
            && !adapter.hostRuntime().isDedicatedServer()
            && !adapter.hostRuntime().isShutdown();
    }

    private static long le64(byte[] in, int off) {
        return Integer.toUnsignedLong(Mc264ServerMenu.le32(in, off)) | ((long) Mc264ServerMenu.le32(in, off + 4) << 32);
    }

    private PlayerSkin skin(Minecraft mc, UUID uuid) {
        ClientPacketListener connection = mc.getConnection();
        PlayerInfo info = connection != null ? connection.getPlayerInfo(uuid) : null;
        boolean listed = info != null && connection.getListedOnlinePlayers().contains(info);
        UUID account = mc.getUser() != null ? mc.getUser().getProfileId() : null;
        return select(uuid, listed ? info::getSkin : null, account, () -> ownSkin(mc));
    }

    private PlayerSkin ownSkin(Minecraft mc) {
        if (!(mc instanceof LocalSkinAccess access)) {
            return null;
        }
        return own.get(access.marrow$profileFuture(), result -> wrapOwnLookup(access, result));
    }

    private static Supplier<PlayerSkin> wrapOwnLookup(LocalSkinAccess access, Object result) {
        Supplier<?> raw;
        try {
            raw = access.marrow$createOwnSkinLookup(result);
        } catch (RuntimeException ex) {
            return null;
        }
        if (raw == null) {
            return null;
        }
        return () -> {
            Object val = raw.get();
            return val instanceof PlayerSkin ps ? ps : null;
        };
    }

    private void fail(Identifier path, long started, String detail) {
        if (started != cache.generation()) {
            return;
        }
        cache.finish(path, started, FAILED_COPY);
        if (adapter != null && adapter.hostRuntime() != null) {
            adapter.hostRuntime().diagnostics().warn(
                "PLAYER_SKIN_READ", "Could not read player skin " + path + ": " + detail);
        }
    }

    private boolean registerTarget(Target target) {
        synchronized (liveTargets) {
            if (liveTargets.size() >= MAX_IN_FLIGHT) {
                return false;
            }
            liveTargets.add(target);
            return true;
        }
    }

    private void unregisterTarget(Target target) {
        synchronized (liveTargets) {
            liveTargets.remove(target);
        }
    }

    /** Owned GPU objects for one {@code 64x64} readback; never owns the source skin texture. */
    private static final class Target implements AutoCloseable {
        private GpuTexture texture;
        private GpuTextureView view;
        private GpuBuffer buffer;
        private boolean closed;

        void create(GpuDevice device) {
            texture = device.createTexture(
                "marrow_player_skin",
                GpuTexture.USAGE_RENDER_ATTACHMENT | GpuTexture.USAGE_COPY_SRC,
                GpuFormat.RGBA8_UNORM,
                SIZE,
                SIZE,
                1,
                1
            );
            view = device.createTextureView(texture);
            buffer = device.createBuffer(
                () -> "marrow_player_skin",
                GpuBuffer.USAGE_COPY_DST | GpuBuffer.USAGE_MAP_READ,
                PIXEL_BYTES
            );
        }

        boolean isClosed() {
            return closed || buffer == null || buffer.isClosed();
        }

        @Override
        public void close() {
            if (closed) {
                return;
            }
            closed = true;
            GpuBuffer b = buffer;
            GpuTextureView v = view;
            GpuTexture t = texture;
            buffer = null;
            view = null;
            texture = null;
            closeQuietly(b);
            closeQuietly(v);
            closeQuietly(t);
        }

        private static void closeQuietly(AutoCloseable res) {
            if (res == null) {
                return;
            }
            try {
                res.close();
            } catch (Exception ignored) {
                // Keep closing the remaining owned GPU handles.
            }
        }
    }

    /**
     * Blits the skin texture into a cleared {@code 64x64} {@code RGBA8_UNORM} target and queues a
     * non-blocking fenced buffer readback. Vanilla uploads skins without {@code USAGE_COPY_SRC}, and
     * high-resolution resource-pack skins are scaled to {@code 64x64}. Because Renderpearl uses a
     * positive-height viewport and {@code screentriangle.vsh} maps {@code ndc.y = -1} to
     * {@code texCoord.y = 0}, rows stay in the uploaded PNG's top-to-bottom order with exact RGBA
     * (no blending, {@code ColorTargetState.DEFAULT}).
     */
    private void copy(Minecraft mc, Identifier path, long started) {
        if (mc == null || !mc.isSameThread() || started != cache.generation() || !isAdapterActive() || !mc.isRunning()) {
            cache.cancel(path, started);
            return;
        }
        GpuDevice device = RenderSystem.tryGetDevice();
        if (device == null) {
            cache.cancel(path, started);
            return;
        }
        CompiledRenderPipeline pipeline = RenderSystem.getCompiledPipelineNullable(
            RenderPipelines.TRACY_BLIT, RenderPassLayouts.COLOR_ONLY.subpass(0));
        if (pipeline == null) {
            cache.cancel(path, started);
            return;
        }
        Target target = new Target();
        if (!registerTarget(target)) {
            cache.cancel(path, started);
            return;
        }
        boolean queued = false;
        try {
            // Resolve before opening the pass because the first lookup of a texture uploads it.
            TextureHandle handle = mc.getTextureManager().getTexture(path);
            GpuTextureView skinView = handle != null ? handle.textureView() : null;
            if (skinView == null || skinView.isClosed()) {
                cache.cancel(path, started);
                return;
            }
            GpuTexture skinTex = skinView.texture();
            if (skinTex == null || skinTex.isClosed()) {
                cache.cancel(path, started);
                return;
            }
            if (!skinTex.getFormat().hasColorAspect()
                || (skinTex.usage() & GpuTexture.USAGE_TEXTURE_BINDING) == 0
                || !isValidSourceDims(skinTex.getWidth(0), skinTex.getHeight(0))) {
                fail(path, started, "unsupported skin texture format or dimensions");
                return;
            }
            target.create(device);
            CommandEncoder encoder = device.createCommandEncoder();
            try (RenderPass pass = encoder.createRenderPass(
                () -> "marrow_player_skin", RenderPassLayouts.COLOR_ONLY, target.view, CLEAR_TRANSPARENT)) {
                RenderSystem.bindDefaultUniforms(pass);
                pass.setPipeline(pipeline);
                pass.setUniform("InSampler", skinView,
                    RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
                pass.draw(3, 1, 0, 0);
            }
            encoder.copyTextureToBuffer(target.texture, target.buffer, 0L, 0);
            RenderSystem.queueFencedTask(() -> read(target, path, started));
            queued = true;
        } catch (RuntimeException ex) {
            fail(path, started, ex.toString());
        } finally {
            if (!queued) {
                unregisterTarget(target);
                target.close();
            }
        }
    }

    private void read(Target target, Identifier path, long started) {
        unregisterTarget(target);
        try (target) {
            if (target.isClosed() || started != cache.generation() || !isAdapterActive()) {
                return;
            }
            try (GpuBufferSlice.MappedView view = target.buffer.map(true, false)) {
                ByteBuffer data = view != null ? view.data() : null;
                if (data == null || data.capacity() < PIXEL_BYTES) {
                    fail(path, started, "short mapped readback buffer");
                    return;
                }
                byte[] rgba = new byte[PIXEL_BYTES];
                data.get(0, rgba);
                cache.finish(path, started, rgba);
            }
        } catch (RuntimeException ex) {
            fail(path, started, ex.toString());
        }
    }
}
