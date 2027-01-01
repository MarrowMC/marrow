package com.marrow.mc264;

import com.marrow.hostcore.ComponentInternBridge;
import com.marrow.hostcore.ComponentInternBridge.ComponentEntry;
import com.marrow.hostcore.MimicCodec;
import com.marrow.hostcore.MimicCodec.MaterialSlot;
import com.marrow.hostcore.MimicCodec.SetMaterialsCmd;
import com.marrow.hostcore.MimicCodec.SetMimicCmd;
import com.marrow.hostcore.Xxh64;
import com.mojang.math.Transformation;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import com.mojang.serialization.codecs.RecordCodecBuilder;
import it.unimi.dsi.fastutil.ints.IntList;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntFunction;
import java.util.function.Supplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.color.block.BlockColors;
import net.minecraft.client.color.block.BlockTintSource;
import net.minecraft.client.model.geom.builders.UVPair;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockModelRotation;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.client.renderer.item.CuboidItemModelWrapper;
import net.minecraft.client.renderer.item.ItemModel;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.item.ModelRenderProperties;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.client.resources.model.ModelBaker;
import net.minecraft.client.resources.model.ModelManager;
import net.minecraft.client.resources.model.ResolvableModel;
import net.minecraft.client.resources.model.ResolvedModel;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.geometry.QuadCollection;
import net.minecraft.client.resources.model.sprite.Material;
import net.minecraft.client.resources.model.sprite.TextureSlots;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Registry;
import net.minecraft.core.WritableRegistry;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.Identifier;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.ItemOwner;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RenderShape;
import net.minecraft.world.level.block.state.BlockState;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;

/**
 * Client-only dynamic chunk-baked {@link BlockState} mimic/facade renderer, multi-slot framed-block
 * retexturer, break-particle override, and {@code marrow:retextured} {@link ItemModel} for
 * standalone vanilla Minecraft {@code 26.4.1}.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}. Avoids eager Minecraft
 * {@code <clinit>} in the outer class so codec/table unit tests run on compile-only classpaths.
 * All chunk-compile lookups are thread-safe for background {@code SectionCompiler} workers and
 * take a single {@code volatile boolean} fast-path when no overrides are registered.
 */
public final class Mc264MimicModels {
    private static final int RETEXTURED_CACHE_MAX = 2048;
    private static final int MAT_FACE_CACHE_MAX = 4096;
    private static final int ITEM_VARIANT_CACHE_MAX = 512;
    private static final long SAMPLE_SEED = 42L;

    /** Stored per-position override (either full {@code mimicStateId != 0} or multi-slot {@code slots}). */
    record OverrideEntry(int ownerSlot, int mimicStateId, int flags, List<MaterialSlot> slots) {}

    private record RetextureKey(BlockState baseState, int flags, List<MaterialSlot> slots) {}
    private record MatFaceKey(BlockState state, int faceCode) {}
    private record TintBinding(BlockState state, int tintIndex) {}
    private record ResolvedMat(BakedQuad.MaterialInfo info, BlockState state, int tintIndex, Material.Baked particle) {}
    private record RetexturedModel(BlockStateModel model, IdentityHashMap<BakedQuad, TintBinding> tints) {}

    /** Stored client-side per-position block tint ({@code 0xAARRGGBB}). */
    record TintEntry(int ownerSlot, int argb) {}

    /**
     * Thread-local coordinate override bound around {@code SectionCompiler.compile} in
     * {@link Mc264PosedBlockScene} so background worker threads resolve mimics, materials,
     * tints, and block quads from a linked posed space's {@code srcDim} without racing
     * main-world chunk compilation.
     */
    public record MimicSpaceOverride(int srcDim, int offsetX, int offsetY, int offsetZ) {}

    private static final ThreadLocal<MimicSpaceOverride> MIMIC_SPACE_OVERRIDE = new ThreadLocal<>();

    /** Binds {@code override} on the calling thread for posed-scene section baking. */
    public static void setMimicSpaceOverride(MimicSpaceOverride override) {
        if (override == null) {
            MIMIC_SPACE_OVERRIDE.remove();
        } else {
            MIMIC_SPACE_OVERRIDE.set(override);
        }
    }

    /** Clears any thread-local posed-scene mimic override bound on the calling thread. */
    public static void clearMimicSpaceOverride() {
        MIMIC_SPACE_OVERRIDE.remove();
    }

    /** Returns the active thread-local {@link MimicSpaceOverride}, or {@code null}. */
    public static MimicSpaceOverride currentMimicSpaceOverride() {
        return MIMIC_SPACE_OVERRIDE.get();
    }

    private static final ConcurrentHashMap<Integer, ConcurrentHashMap<Long, OverrideEntry>> BY_DIM = new ConcurrentHashMap<>();
    private static final AtomicInteger TOTAL_ENTRIES = new AtomicInteger();
    private static volatile boolean hasAnyOverrides;
    private static final int TINT_LAYER_COUNT = com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_LAYER_MAX + 1;
    private static final ConcurrentHashMap<Integer, ConcurrentHashMap<Long, TintEntry>> TINT_BY_DIM = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Integer, ConcurrentHashMap<Long, TintEntry[]>> LAYER_TINT_BY_DIM = new ConcurrentHashMap<>();
    private static final AtomicInteger TOTAL_TINTS = new AtomicInteger();
    private static final AtomicInteger TOTAL_LAYER_TINTS = new AtomicInteger();
    private static volatile boolean hasAnyTints;
    static volatile boolean hasAnyLayerTints;
    private static volatile int activeDim;
    private static volatile IntFunction<BlockState> stateResolver;
    private static volatile BlockStateModelSet cachedModelSet;
    private static volatile BlockColors cachedBlockColors;

    private static final ConcurrentHashMap<RetextureKey, RetexturedModel> RETEXTURED_CACHE = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<MatFaceKey, ResolvedMat> MAT_FACE_CACHE = new ConcurrentHashMap<>();
    private static volatile Map<Long, Block> blockByHash = Collections.emptyMap();
    private static volatile int indexedBlockCount = -1;
    private static volatile int indexedItemCount = -1;
    private static final ThreadLocal<Boolean> IN_PARTICLE_REDIRECT = ThreadLocal.withInitial(() -> Boolean.FALSE);

    private Mc264MimicModels() {}

    /** Returns the total number of registered overrides across all dimensions (for tests). */
    public static int totalOverrideCount() {
        return TOTAL_ENTRIES.get();
    }

    /** Returns {@code true} when at least one override is currently registered. */
    public static boolean hasAnyOverrides() {
        return hasAnyOverrides;
    }

    /** Returns the total number of registered per-position block tints across all dimensions (for tests). */
    public static int totalTintCount() {
        return TOTAL_TINTS.get();
    }

    /** Returns {@code true} when at least one per-position block tint is currently registered. */
    public static boolean hasAnyTints() {
        return hasAnyTints;
    }

    /** Converts canonical {@code 0xRRGGBBAA} to Minecraft {@code 0xAARRGGBB}. */
    static int rgbaToArgb(int rgba) {
        return ((rgba & 0xFF) << 24) | (rgba >>> 8);
    }

    /** Channel-wise multiplies two {@code 0xAARRGGBB} colors with rounding. */
    static int multiplyArgb(int a, int b) {
        if (a == -1) return b;
        if (b == -1) return a;
        int aa = (((a >>> 24) & 0xFF) * ((b >>> 24) & 0xFF) + 127) / 255;
        int rr = (((a >>> 16) & 0xFF) * ((b >>> 16) & 0xFF) + 127) / 255;
        int gg = (((a >>> 8) & 0xFF) * ((b >>> 8) & 0xFF) + 127) / 255;
        int bb = ((a & 0xFF) * (b & 0xFF) + 127) / 255;
        return (aa << 24) | (rr << 16) | (gg << 8) | bb;
    }

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_SET_BLOCK_TINT_BATCH}. */
    static int syncSetBlockTintBatch(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 16 || out == null || outCap < 4) return -1;
        int slot = com.marrow.hostcore.HostCallCodec.getLe32(in, 0);
        int dim = com.marrow.hostcore.HostCallCodec.getLe32(in, 4);
        int tintRgba = com.marrow.hostcore.HostCallCodec.getLe32(in, 8);
        int count = com.marrow.hostcore.HostCallCodec.getLe32(in, 12);
        if (slot < 0 || count < 0 || count > com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_BATCH_MAX) {
            return -1;
        }
        final int hdrLen;
        final int tintIndex;
        if (inLen == 16 + count * 12) {
            hdrLen = 16;
            tintIndex = com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_LAYER_ALL;
        } else if (inLen == 20 + count * 12) {
            hdrLen = 20;
            tintIndex = in[16] & 0xFF;
            if ((tintIndex > com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_LAYER_MAX
                && tintIndex != com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_LAYER_ALL)
                || in[17] != 0 || in[18] != 0 || in[19] != 0) {
                return -1;
            }
        } else {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, 0);
            return 4;
        }
        if (mc != null && mc.level != null) {
            activeDim = Mc264Adapter.dimensionId(mc.level);
        }
        if (count == 0) {
            int cleared = 0;
            if (tintRgba == 0) {
                cleared = tintIndex == com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_LAYER_ALL
                    ? clearTintsBySlot(mc, slot)
                    : clearLayerTintsBySlot(mc, slot, tintIndex);
            }
            com.marrow.hostcore.HostCallCodec.putLe32(out, 0, cleared);
            return 4;
        }
        int argb = rgbaToArgb(tintRgba);
        int applied = 0;
        java.util.HashSet<Long> dirtySections =
            ((mc != null && mc.level != null && Mc264Adapter.dimensionId(mc.level) == dim)
                || Mc264PosedSpaceRegistry.CLIENT.hasSceneSpaceInSrcDim(dim))
            ? new java.util.HashSet<>() : null;
        if (tintIndex != com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_LAYER_ALL) {
            applied = applyLayerTintBatch(slot, dim, tintIndex, tintRgba, argb, in, hdrLen, count, dirtySections);
        } else if (tintRgba == 0) {
            ConcurrentHashMap<Long, TintEntry> map = TINT_BY_DIM.get(dim);
            if (map != null) {
                for (int i = 0; i < count; i++) {
                    int at = hdrLen + i * 12;
                    int x = com.marrow.hostcore.HostCallCodec.getLe32(in, at);
                    int y = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 4);
                    int z = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 8);
                    long pk = packPos(x, y, z);
                    TintEntry cur = map.get(pk);
                    if (cur != null && cur.ownerSlot() == slot && map.remove(pk, cur)) {
                        TOTAL_TINTS.decrementAndGet();
                        applied++;
                        if (dirtySections != null) dirtySections.add(packPos(x >> 4, y >> 4, z >> 4));
                    }
                }
                if (TOTAL_TINTS.get() <= 0) {
                    TOTAL_TINTS.set(0);
                    hasAnyTints = false;
                }
            }
        } else {
            ConcurrentHashMap<Long, TintEntry> map = TINT_BY_DIM.computeIfAbsent(dim, _ -> new ConcurrentHashMap<>());
            TintEntry entry = new TintEntry(slot, argb);
            for (int i = 0; i < count; i++) {
                int at = hdrLen + i * 12;
                int x = com.marrow.hostcore.HostCallCodec.getLe32(in, at);
                int y = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 4);
                int z = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 8);
                long pk = packPos(x, y, z);
                TintEntry prev = map.get(pk);
                if (entry.equals(prev)) {
                    applied++;
                    continue;
                }
                if (prev == null && TOTAL_TINTS.get() >= com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_MAX_ENTRIES) {
                    continue;
                }
                TintEntry replaced = map.put(pk, entry);
                if (replaced == null) TOTAL_TINTS.incrementAndGet();
                applied++;
                if (dirtySections != null) dirtySections.add(packPos(x >> 4, y >> 4, z >> 4));
            }
            hasAnyTints = TOTAL_TINTS.get() > 0;
        }
        if (dirtySections != null && !dirtySections.isEmpty()) {
            markSectionsDirty(mc, dim, dirtySections);
        }
        com.marrow.hostcore.HostCallCodec.putLe32(out, 0, applied);
        return 4;
    }

    /** Thread-safely clears all per-position block tints owned by {@code slot}. */
    public static int clearTintsBySlot(int slot) {
        if (!hasAnyTints) return 0;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        Minecraft mc = (ad != null && ad.runtime() != null && !ad.runtime().isDedicatedServer()) ? ad.clientInstance() : null;
        return clearTintsBySlot(mc, slot);
    }

    private static int clearTintsBySlot(Minecraft mc, int slot) {
        if (!hasAnyTints) return 0;
        int removed = 0;
        java.util.HashMap<Integer, java.util.HashSet<Long>> dirtyByDim = mc != null ? new java.util.HashMap<>() : null;
        for (Map.Entry<Integer, ConcurrentHashMap<Long, TintEntry>> de : TINT_BY_DIM.entrySet()) {
            int dim = de.getKey();
            ConcurrentHashMap<Long, TintEntry> map = de.getValue();
            for (Map.Entry<Long, TintEntry> e : map.entrySet()) {
                if (slot == MimicCodec.ALL_SLOTS || e.getValue().ownerSlot() == slot) {
                    if (map.remove(e.getKey(), e.getValue())) {
                        TOTAL_TINTS.decrementAndGet();
                        removed++;
                        if (dirtyByDim != null) {
                            long pk = e.getKey();
                            dirtyByDim.computeIfAbsent(dim, _ -> new java.util.HashSet<>())
                                .add(packPos(unpackX(pk) >> 4, unpackY(pk) >> 4, unpackZ(pk) >> 4));
                        }
                    }
                }
            }
        }
        removed += removeLayerTintsForSlot(slot, -1, dirtyByDim);
        if (TOTAL_TINTS.get() <= 0) {
            TOTAL_TINTS.set(0);
            hasAnyTints = false;
        }
        if (dirtyByDim != null && !dirtyByDim.isEmpty()) {
            if (mc.isSameThread()) {
                for (Map.Entry<Integer, java.util.HashSet<Long>> de : dirtyByDim.entrySet()) {
                    markSectionsDirty(mc, de.getKey(), de.getValue());
                }
            } else {
                mc.execute(() -> {
                    for (Map.Entry<Integer, java.util.HashSet<Long>> de : dirtyByDim.entrySet()) {
                        markSectionsDirty(mc, de.getKey(), de.getValue());
                    }
                });
            }
        }
        return removed;
    }

    private static void markSectionsDirty(Minecraft mc, int dim, java.util.Set<Long> sections) {
        if (sections == null || sections.isEmpty()) return;
        Mc264PosedBlockScene.markDirtyForPosedSpaceSections(dim, sections);
        if (mc == null || mc.level == null || Mc264Adapter.dimensionId(mc.level) != dim) return;
        for (Long sec : sections) {
            long s = sec.longValue();
            int sx = unpackX(s);
            int sy = unpackY(s);
            int sz = unpackZ(s);
            mc.level.setSectionRangeDirty(sx, sy, sz, sx, sy, sz);
        }
    }

    /** Returns the active per-position tint entry at {@code (dim, x, y, z)}, or {@code null}. */
    static TintEntry tintAt(int dim, int x, int y, int z) {
        if (!hasAnyTints) return null;
        ConcurrentHashMap<Long, TintEntry> map = TINT_BY_DIM.get(dim);
        return map != null ? map.get(packPos(x, y, z)) : null;
    }

    /** Returns the active per-position, per-layer tint entry at {@code (dim, x, y, z, layer)}, or {@code null}. */
    static TintEntry layerTintAt(int dim, int x, int y, int z, int layer) {
        if (!hasAnyLayerTints || layer < 0 || layer >= TINT_LAYER_COUNT) return null;
        ConcurrentHashMap<Long, TintEntry[]> map = LAYER_TINT_BY_DIM.get(dim);
        if (map == null) return null;
        TintEntry[] arr = map.get(packPos(x, y, z));
        return arr != null ? arr[layer] : null;
    }

    /** Returns the active per-layer tint entry at {@code pos} in the active (or thread-local overridden) dimension. */
    static TintEntry layerTintAtActive(BlockPos pos, int layer) {
        if (pos == null) return null;
        MimicSpaceOverride ov = MIMIC_SPACE_OVERRIDE.get();
        if (ov != null) {
            return layerTintAt(ov.srcDim(), pos.getX() + ov.offsetX(), pos.getY() + ov.offsetY(), pos.getZ() + ov.offsetZ(), layer);
        }
        return layerTintAt(activeDim, pos.getX(), pos.getY(), pos.getZ(), layer);
    }

    private static TintEntry[] lookupActiveLayerTints(BlockPos pos) {
        if (!hasAnyLayerTints || pos == null) return null;
        MimicSpaceOverride ov = MIMIC_SPACE_OVERRIDE.get();
        int dim = ov != null ? ov.srcDim() : activeDim;
        int x = ov != null ? pos.getX() + ov.offsetX() : pos.getX();
        int y = ov != null ? pos.getY() + ov.offsetY() : pos.getY();
        int z = ov != null ? pos.getZ() + ov.offsetZ() : pos.getZ();
        ConcurrentHashMap<Long, TintEntry[]> map = LAYER_TINT_BY_DIM.get(dim);
        return map != null ? map.get(packPos(x, y, z)) : null;
    }

    private static int applyLayerTintBatch(
        int slot, int dim, int layer, int tintRgba, int argb,
        byte[] in, int hdrLen, int count, java.util.HashSet<Long> dirtySections
    ) {
        int applied = 0;
        if (tintRgba == 0) {
            ConcurrentHashMap<Long, TintEntry[]> map = LAYER_TINT_BY_DIM.get(dim);
            if (map == null) return 0;
            for (int i = 0; i < count; i++) {
                int at = hdrLen + i * 12;
                int x = com.marrow.hostcore.HostCallCodec.getLe32(in, at);
                int y = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 4);
                int z = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 8);
                long pk = packPos(x, y, z);
                boolean did = false;
                while (true) {
                    TintEntry[] cur = map.get(pk);
                    if (cur == null || cur[layer] == null || cur[layer].ownerSlot() != slot) break;
                    TintEntry[] next = cur.clone();
                    next[layer] = null;
                    boolean empty = isAllNull(next);
                    if (empty ? map.remove(pk, cur) : map.replace(pk, cur, next)) {
                        did = true;
                        break;
                    }
                }
                if (did) {
                    TOTAL_LAYER_TINTS.decrementAndGet();
                    TOTAL_TINTS.decrementAndGet();
                    applied++;
                    if (dirtySections != null) dirtySections.add(packPos(x >> 4, y >> 4, z >> 4));
                }
            }
            refreshTintFlags();
            return applied;
        }
        ConcurrentHashMap<Long, TintEntry[]> map = LAYER_TINT_BY_DIM.computeIfAbsent(dim, _ -> new ConcurrentHashMap<>());
        TintEntry entry = new TintEntry(slot, argb);
        for (int i = 0; i < count; i++) {
            int at = hdrLen + i * 12;
            int x = com.marrow.hostcore.HostCallCodec.getLe32(in, at);
            int y = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 4);
            int z = com.marrow.hostcore.HostCallCodec.getLe32(in, at + 8);
            long pk = packPos(x, y, z);
            while (true) {
                TintEntry[] cur = map.get(pk);
                TintEntry prev = cur != null ? cur[layer] : null;
                if (entry.equals(prev)) {
                    applied++;
                    break;
                }
                if (prev == null && TOTAL_TINTS.get() >= com.marrow.hostcore.ClientVfxCodec.BLOCK_TINT_MAX_ENTRIES) {
                    break;
                }
                TintEntry[] next = cur != null ? cur.clone() : new TintEntry[TINT_LAYER_COUNT];
                next[layer] = entry;
                boolean ok = cur == null ? (map.putIfAbsent(pk, next) == null) : map.replace(pk, cur, next);
                if (ok) {
                    if (prev == null) {
                        TOTAL_LAYER_TINTS.incrementAndGet();
                        TOTAL_TINTS.incrementAndGet();
                    }
                    applied++;
                    if (dirtySections != null) dirtySections.add(packPos(x >> 4, y >> 4, z >> 4));
                    break;
                }
            }
        }
        refreshTintFlags();
        return applied;
    }

    private static int clearLayerTintsBySlot(Minecraft mc, int slot, int layer) {
        if (!hasAnyLayerTints) return 0;
        java.util.HashMap<Integer, java.util.HashSet<Long>> dirtyByDim = mc != null ? new java.util.HashMap<>() : null;
        int removed = removeLayerTintsForSlot(slot, layer, dirtyByDim);
        if (dirtyByDim != null && !dirtyByDim.isEmpty()) {
            for (Map.Entry<Integer, java.util.HashSet<Long>> de : dirtyByDim.entrySet()) {
                markSectionsDirty(mc, de.getKey(), de.getValue());
            }
        }
        return removed;
    }

    private static int removeLayerTintsForSlot(
        int slot, int onlyLayer, java.util.HashMap<Integer, java.util.HashSet<Long>> dirtyByDim
    ) {
        if (!hasAnyLayerTints) return 0;
        int removed = 0;
        for (Map.Entry<Integer, ConcurrentHashMap<Long, TintEntry[]>> de : LAYER_TINT_BY_DIM.entrySet()) {
            int dim = de.getKey();
            ConcurrentHashMap<Long, TintEntry[]> map = de.getValue();
            for (Long pkObj : map.keySet()) {
                long pk = pkObj.longValue();
                while (true) {
                    TintEntry[] cur = map.get(pkObj);
                    if (cur == null) break;
                    TintEntry[] next = null;
                    int cnt = 0;
                    int start = onlyLayer >= 0 ? onlyLayer : 0;
                    int end = onlyLayer >= 0 ? onlyLayer + 1 : TINT_LAYER_COUNT;
                    for (int l = start; l < end; l++) {
                        TintEntry te = cur[l];
                        if (te != null && (slot == MimicCodec.ALL_SLOTS || te.ownerSlot() == slot)) {
                            if (next == null) next = cur.clone();
                            next[l] = null;
                            cnt++;
                        }
                    }
                    if (cnt == 0) break;
                    boolean empty = isAllNull(next);
                    if (empty ? map.remove(pkObj, cur) : map.replace(pkObj, cur, next)) {
                        TOTAL_LAYER_TINTS.addAndGet(-cnt);
                        TOTAL_TINTS.addAndGet(-cnt);
                        removed += cnt;
                        if (dirtyByDim != null) {
                            dirtyByDim.computeIfAbsent(dim, _ -> new java.util.HashSet<>())
                                .add(packPos(unpackX(pk) >> 4, unpackY(pk) >> 4, unpackZ(pk) >> 4));
                        }
                        break;
                    }
                }
            }
        }
        refreshTintFlags();
        return removed;
    }

    private static boolean isAllNull(TintEntry[] arr) {
        for (int i = 0; i < arr.length; i++) {
            if (arr[i] != null) return false;
        }
        return true;
    }

    private static void refreshTintFlags() {
        if (TOTAL_LAYER_TINTS.get() <= 0) {
            TOTAL_LAYER_TINTS.set(0);
            hasAnyLayerTints = false;
        } else {
            hasAnyLayerTints = true;
        }
        if (TOTAL_TINTS.get() <= 0) {
            TOTAL_TINTS.set(0);
            hasAnyTints = false;
        } else {
            hasAnyTints = true;
        }
    }

    private static TintEntry lookupActiveTint(BlockPos pos) {
        if (pos == null) return null;
        return resolveEffectiveTint(pos.getX(), pos.getY(), pos.getZ());
    }

    /** Pure coordinate-based lookup checking thread-local {@link MimicSpaceOverride} before {@code activeDim}. */
    static TintEntry resolveEffectiveTint(int x, int y, int z) {
        if (!hasAnyTints) return null;
        MimicSpaceOverride ov = MIMIC_SPACE_OVERRIDE.get();
        if (ov != null) {
            return tintAt(ov.srcDim(), x + ov.offsetX(), y + ov.offsetY(), z + ov.offsetZ());
        }
        return tintAt(activeDim, x, y, z);
    }

    static void putTintForTest(int dim, int ownerSlot, int x, int y, int z, int argb) {
        TINT_BY_DIM.computeIfAbsent(dim, k -> new ConcurrentHashMap<>())
            .put(packPos(x, y, z), new TintEntry(ownerSlot, argb));
        TOTAL_TINTS.incrementAndGet();
        hasAnyTints = true;
    }

    static void putLayerTintForTest(int dim, int ownerSlot, int x, int y, int z, int layer, int argb) {
        if (layer < 0 || layer >= TINT_LAYER_COUNT) return;
        TintEntry[] arr = LAYER_TINT_BY_DIM.computeIfAbsent(dim, k -> new ConcurrentHashMap<>())
            .computeIfAbsent(packPos(x, y, z), k -> new TintEntry[TINT_LAYER_COUNT]);
        arr[layer] = new TintEntry(ownerSlot, argb);
        TOTAL_LAYER_TINTS.incrementAndGet();
        hasAnyLayerTints = true;
    }

    /** Pure coordinate-based per-layer tint lookup checking thread-local {@link MimicSpaceOverride} before {@code activeDim}. */
    static TintEntry resolveEffectiveLayerTint(int x, int y, int z, int layer) {
        if (!hasAnyLayerTints) return null;
        MimicSpaceOverride ov = MIMIC_SPACE_OVERRIDE.get();
        if (ov != null) {
            return layerTintAt(ov.srcDim(), x + ov.offsetX(), y + ov.offsetY(), z + ov.offsetZ(), layer);
        }
        return layerTintAt(activeDim, x, y, z, layer);
    }

    /** Pure coordinate-based override lookup checking thread-local {@link MimicSpaceOverride} before {@code activeDim}. */
    static OverrideEntry resolveEffectiveOverride(int x, int y, int z) {
        if (!hasAnyOverrides) return null;
        MimicSpaceOverride ov = MIMIC_SPACE_OVERRIDE.get();
        int dim = ov != null ? ov.srcDim() : activeDim;
        int rx = ov != null ? x + ov.offsetX() : x;
        int ry = ov != null ? y + ov.offsetY() : y;
        int rz = ov != null ? z + ov.offsetZ() : z;
        ConcurrentHashMap<Long, OverrideEntry> map = BY_DIM.get(dim);
        return map != null ? map.get(packPos(rx, ry, rz)) : null;
    }

    /** Pure coordinate-based block-quad presence check honoring thread-local {@link MimicSpaceOverride}. */
    static boolean hasEffectiveQuads(int x, int y, int z) {
        if (!hasAnyBlockQuads) return false;
        MimicSpaceOverride ov = MIMIC_SPACE_OVERRIDE.get();
        int dim = ov != null ? ov.srcDim() : activeDim;
        int rx = ov != null ? x + ov.offsetX() : x;
        int ry = ov != null ? y + ov.offsetY() : y;
        int rz = ov != null ? z + ov.offsetZ() : z;
        ConcurrentHashMap<Long, QuadEntry> map = QUADS_BY_DIM.get(Integer.valueOf(dim));
        return map != null && map.containsKey(Long.valueOf(packPos(rx, ry, rz)));
    }

    /** Packs {@code (x, y, z)} using Minecraft's {@code BlockPos.asLong} layout (without triggering MC {@code <clinit>}). */
    static long packPos(int x, int y, int z) {
        return (((long) x & 0x3FFFFFFL) << 38) | (((long) z & 0x3FFFFFFL) << 12) | ((long) y & 0xFFFL);
    }

    static int unpackX(long packed) {
        return (int) (packed << 0 >> 38);
    }

    static int unpackY(long packed) {
        return (int) (packed << 52 >> 52);
    }

    static int unpackZ(long packed) {
        return (int) (packed << 26 >> 38);
    }

    // -----------------------------------------------------------------------
    // Per-position chunk-baked textured block quads (Gpu.set_block_quads, #4100)
    // -----------------------------------------------------------------------

    private record RawBlockQuad(
        float[] pos,
        float[] uv,
        long materialHash,
        int materialStateId,
        int tintArgb,
        int face,
        int cullFace,
        int sourceFace,
        int layer,
        int lightEmission,
        int flags
    ) {}

    private record QuadTint(BlockState state, int tintIndex, int mulArgb) {}

    private record BakedQuadModel(int epoch, BlockStateModel model, IdentityHashMap<BakedQuad, QuadTint> tints) {}

    private static final class QuadEntry {
        final int ownerSlot;
        final int flags;
        final RawBlockQuad[] quads;
        volatile BakedQuadModel baked;

        QuadEntry(int ownerSlot, int flags, RawBlockQuad[] quads) {
            this.ownerSlot = ownerSlot;
            this.flags = flags;
            this.quads = quads;
        }
    }

    private static final Object QUAD_LOCK = new Object();
    private static final ConcurrentHashMap<Integer, ConcurrentHashMap<Long, QuadEntry>> QUADS_BY_DIM = new ConcurrentHashMap<>();
    private static final HashMap<Integer, HashMap<Long, java.util.HashSet<Long>>> QUAD_POS_BY_CHUNK = new HashMap<>();
    private static final HashMap<Integer, int[]> QUAD_SLOT_COUNTS = new HashMap<>(); // [0]=positions, [1]=quads
    private static int totalQuadPositions;
    private static int totalQuadCount;
    private static volatile boolean hasAnyBlockQuads;
    private static volatile int quadModelEpoch;

    private static long packChunkKey(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFF_FFFFL);
    }

    /** Returns the total number of active {@code Gpu.set_block_quads} positions (for tests). */
    public static int totalBlockQuadPositions() {
        synchronized (QUAD_LOCK) {
            return totalQuadPositions;
        }
    }

    /** Returns the total number of active {@code Gpu.set_block_quads} quads (for tests). */
    public static int totalBlockQuadCount() {
        synchronized (QUAD_LOCK) {
            return totalQuadCount;
        }
    }

    /** Returns the current resource-reload epoch for cached {@code Gpu.set_block_quads} models (for tests). */
    static int blockQuadModelEpoch() {
        return quadModelEpoch;
    }

    private static int replyStatus(byte[] out, int status) {
        com.marrow.hostcore.HostCallCodec.putLe32(out, 0, status);
        return 4;
    }

    private static void indexChunkPosLocked(int dim, int x, int z, long pk) {
        QUAD_POS_BY_CHUNK
            .computeIfAbsent(Integer.valueOf(dim), k -> new HashMap<>())
            .computeIfAbsent(Long.valueOf(packChunkKey(x >> 4, z >> 4)), k -> new java.util.HashSet<>())
            .add(Long.valueOf(pk));
    }

    private static void unindexChunkPosLocked(int dim, int x, int z, long pk) {
        HashMap<Long, java.util.HashSet<Long>> byChunk = QUAD_POS_BY_CHUNK.get(Integer.valueOf(dim));
        if (byChunk == null) return;
        Long ck = Long.valueOf(packChunkKey(x >> 4, z >> 4));
        java.util.HashSet<Long> set = byChunk.get(ck);
        if (set == null) return;
        set.remove(Long.valueOf(pk));
        if (set.isEmpty()) {
            byChunk.remove(ck);
            if (byChunk.isEmpty()) {
                QUAD_POS_BY_CHUNK.remove(Integer.valueOf(dim));
            }
        }
    }

    private static void adjustSlotCountsLocked(int slot, int dPos, int dQuads) {
        Integer sk = Integer.valueOf(slot);
        int[] sc = QUAD_SLOT_COUNTS.get(sk);
        if (sc == null) {
            if (dPos <= 0 && dQuads <= 0) return;
            sc = new int[2];
            QUAD_SLOT_COUNTS.put(sk, sc);
        }
        sc[0] = Math.max(0, sc[0] + dPos);
        sc[1] = Math.max(0, sc[1] + dQuads);
        if (sc[0] == 0 && sc[1] == 0) {
            QUAD_SLOT_COUNTS.remove(sk);
        }
        totalQuadPositions = Math.max(0, totalQuadPositions + dPos);
        totalQuadCount = Math.max(0, totalQuadCount + dQuads);
        hasAnyBlockQuads = totalQuadPositions > 0;
    }

    private static BlockState resolveQuadMaterial(long materialHash, int materialStateId) {
        if (materialStateId != 0) {
            BlockState st = resolveStateById(materialStateId);
            return (st != null && !st.isAir()) ? st : null;
        }
        Block blk = resolveBlockByHash(materialHash);
        if (blk == null || blk == Blocks.AIR) return null;
        BlockState st = blk.defaultBlockState();
        return (st != null && !st.isAir()) ? st : null;
    }

    @SuppressWarnings("deprecation")
    private static boolean isValidBlockAtlasSprite(TextureAtlasSprite sp) {
        if (sp == null || sp.contents() == null || sp.contents().name() == null) {
            return false;
        }
        if (!net.minecraft.client.renderer.texture.TextureAtlas.LOCATION_BLOCKS.equals(sp.atlasLocation())) {
            return false;
        }
        return !net.minecraft.client.renderer.texture.MissingTextureAtlasSprite.getLocation().equals(sp.contents().name());
    }

    private static RawBlockQuad decodeRawBlockQuad(byte[] in, int off) {
        float[] pos = new float[12];
        for (int i = 0; i < 12; i++) {
            float v = Float.intBitsToFloat(com.marrow.hostcore.HostCallCodec.getLe32(in, off + i * 4));
            if (!Float.isFinite(v) || v < com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_MIN_COORD
                || v > com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_MAX_COORD) {
                return null;
            }
            pos[i] = v;
        }
        float[] uv = new float[8];
        for (int i = 0; i < 8; i++) {
            float v = Float.intBitsToFloat(com.marrow.hostcore.HostCallCodec.getLe32(in, off + 48 + i * 4));
            if (!Float.isFinite(v) || v < 0.0f || v > 1.0f) {
                return null;
            }
            uv[i] = v;
        }
        long matHash = com.marrow.hostcore.HostCallCodec.getLe64(in, off + 80);
        int matState = com.marrow.hostcore.HostCallCodec.getLe32(in, off + 88);
        int tintRgba = com.marrow.hostcore.HostCallCodec.getLe32(in, off + 92);
        int face = in[off + 96] & 0xFF;
        int cullFace = in[off + 97] & 0xFF;
        int srcFace = in[off + 98] & 0xFF;
        int layer = in[off + 99] & 0xFF;
        int light = in[off + 100] & 0xFF;
        int qFlags = in[off + 101] & 0xFF;
        int pad = (in[off + 102] & 0xFF) | ((in[off + 103] & 0xFF) << 8);
        if (pad != 0 || (qFlags & ~com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_FLAG_VALID_MASK) != 0) {
            return null;
        }
        if (face > 5 || (cullFace > 5 && cullFace != com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_CULL_NONE)) {
            return null;
        }
        if (srcFace > 5 && srcFace != MimicCodec.FACE_PARTICLE && srcFace != MimicCodec.FACE_AUTO) {
            return null;
        }
        if (layer > com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_LAYER_TRANSLUCENT || light > 15) {
            return null;
        }
        if (matState == -1 || (matHash == 0L && matState == 0)) {
            return null;
        }
        return new RawBlockQuad(pos, uv, matHash, matState, rgbaToArgb(tintRgba), face, cullFace, srcFace, layer, light, qFlags);
    }

    /** Handles {@link com.marrow.hostcore.ClientVfxCodec#SYNC_OP_SET_BLOCK_QUADS}. */
    static int syncSetBlockQuads(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        final int hdrLen = com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_SYNC_HDR_BYTES;
        final int stride = com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_WIRE_BYTES;
        if (in == null || inLen < hdrLen || out == null || outCap < 4) return -1;
        int slot = com.marrow.hostcore.HostCallCodec.getLe32(in, 0);
        int dim = com.marrow.hostcore.HostCallCodec.getLe32(in, 4);
        int x = com.marrow.hostcore.HostCallCodec.getLe32(in, 8);
        int y = com.marrow.hostcore.HostCallCodec.getLe32(in, 12);
        int z = com.marrow.hostcore.HostCallCodec.getLe32(in, 16);
        int flags = com.marrow.hostcore.HostCallCodec.getLe32(in, 20);
        int count = com.marrow.hostcore.HostCallCodec.getLe32(in, 24);
        if (slot < 0 || slot >= 1024 || count < 0 || count > com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_MAX_PER_POS
            || inLen != hdrLen + count * stride) {
            return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_INVALID);
        }
        if ((flags & ~com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_FLAG_VALID_MASK) != 0) {
            return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_INVALID);
        }
        if (mc != null && !mc.isSameThread()) {
            return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_DENIED);
        }
        if (mc != null) {
            if (mc.getModelManager() != null) cachedModelSet = mc.getModelManager().getBlockStateModelSet();
            if (mc.getBlockColors() != null) cachedBlockColors = mc.getBlockColors();
            if (mc.level != null) activeDim = Mc264Adapter.dimensionId(mc.level);
        }
        if ((flags & com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_FLAG_CLEAR_SLOT) != 0) {
            if (count != 0 || (flags & com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_FLAG_KEEP_BASE) != 0) {
                return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_INVALID);
            }
            clearQuadsBySlot(mc, slot);
            return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_OK);
        }
        if (x < -30_000_000 || x > 30_000_000 || z < -30_000_000 || z > 30_000_000 || y < -2048 || y > 2047) {
            return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_INVALID);
        }
        long pk = packPos(x, y, z);
        if (count == 0) {
            boolean removed = false;
            synchronized (QUAD_LOCK) {
                ConcurrentHashMap<Long, QuadEntry> map = QUADS_BY_DIM.get(Integer.valueOf(dim));
                if (map != null) {
                    QuadEntry cur = map.get(Long.valueOf(pk));
                    if (cur != null) {
                        if (cur.ownerSlot != slot) {
                            return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_OWNED);
                        }
                        map.remove(Long.valueOf(pk));
                        if (map.isEmpty()) QUADS_BY_DIM.remove(Integer.valueOf(dim));
                        unindexChunkPosLocked(dim, x, z, pk);
                        adjustSlotCountsLocked(slot, -1, -cur.quads.length);
                        removed = true;
                    }
                }
            }
            if (removed) {
                markDirty(mc, dim, x, y, z);
            }
            return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_OK);
        }
        RawBlockQuad[] parsed = new RawBlockQuad[count];
        for (int i = 0; i < count; i++) {
            RawBlockQuad rq = decodeRawBlockQuad(in, hdrLen + i * stride);
            if (rq == null) {
                return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_INVALID);
            }
            parsed[i] = rq;
        }
        if (mc != null) {
            ClientLevel level = mc.level;
            if (level == null || Mc264Adapter.dimensionId(level) != dim || !level.hasChunk(x >> 4, z >> 4)) {
                return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_UNLOADED);
            }
            BlockState target = level.getBlockState(new BlockPos(x, y, z));
            if (target == null || target.isAir()) {
                return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_UNLOADED);
            }
            if (!(target.getBlock() instanceof MarrowBlockBases.MarrowBlockRef)) {
                return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_INVALID);
            }
            BlockStateModelSet ms = modelSet();
            if (ms == null) {
                return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_UNLOADED);
            }
            for (RawBlockQuad rq : parsed) {
                BlockState mat = resolveQuadMaterial(rq.materialHash(), rq.materialStateId());
                if (mat == null) {
                    return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_MATERIAL);
                }
                Direction dir = faceFromCode(rq.face(), Direction.NORTH);
                ResolvedMat rm = resolveMaterialFace(ms, mat, rq.sourceFace(), dir);
                TextureAtlasSprite sp = rm == null ? null
                    : (rm.info() != null ? rm.info().sprite() : (rm.particle() != null ? rm.particle().sprite() : null));
                if (!isValidBlockAtlasSprite(sp)) {
                    return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_MATERIAL);
                }
            }
        }
        QuadEntry next = new QuadEntry(slot, flags, parsed);
        synchronized (QUAD_LOCK) {
            ConcurrentHashMap<Long, QuadEntry> map = QUADS_BY_DIM.get(Integer.valueOf(dim));
            QuadEntry prev = map != null ? map.get(Long.valueOf(pk)) : null;
            if (prev != null && prev.ownerSlot != slot) {
                return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_OWNED);
            }
            int dPos = prev == null ? 1 : 0;
            int prevQ = prev == null ? 0 : prev.quads.length;
            int dQuads = count - prevQ;
            int[] sc = QUAD_SLOT_COUNTS.get(Integer.valueOf(slot));
            int curSlotPos = sc != null ? sc[0] : 0;
            int curSlotQ = sc != null ? sc[1] : 0;
            if (curSlotPos + dPos > com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_MAX_POS_PER_SLOT
                || totalQuadPositions + dPos > com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_MAX_POS_GLOBAL
                || curSlotQ + dQuads > com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_MAX_QUADS_PER_SLOT
                || totalQuadCount + dQuads > com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_MAX_QUADS_GLOBAL) {
                return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_ERR_QUOTA);
            }
            if (map == null) {
                map = new ConcurrentHashMap<>();
                QUADS_BY_DIM.put(Integer.valueOf(dim), map);
            }
            map.put(Long.valueOf(pk), next);
            if (prev == null) {
                indexChunkPosLocked(dim, x, z, pk);
            }
            adjustSlotCountsLocked(slot, dPos, dQuads);
        }
        markDirty(mc, dim, x, y, z);
        return replyStatus(out, com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_OK);
    }

    /** Clears all {@code Gpu.set_block_quads} overrides owned by {@code slot} and dirties affected sections. */
    public static int clearQuadsBySlot(int slot) {
        if (!hasAnyBlockQuads) return 0;
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        Minecraft mc = (ad != null && ad.runtime() != null && !ad.runtime().isDedicatedServer()) ? ad.clientInstance() : null;
        return clearQuadsBySlot(mc, slot);
    }

    private static int clearQuadsBySlot(Minecraft mc, int slot) {
        if (!hasAnyBlockQuads) return 0;
        ArrayList<long[]> dirty = (mc != null && mc.level != null) ? new ArrayList<>() : null;
        int removed = 0;
        synchronized (QUAD_LOCK) {
            ArrayList<Integer> emptyDims = new ArrayList<>();
            for (Map.Entry<Integer, ConcurrentHashMap<Long, QuadEntry>> de : QUADS_BY_DIM.entrySet()) {
                int dim = de.getKey().intValue();
                ConcurrentHashMap<Long, QuadEntry> map = de.getValue();
                for (Map.Entry<Long, QuadEntry> e : map.entrySet()) {
                    QuadEntry qe = e.getValue();
                    if (slot == MimicCodec.ALL_SLOTS || qe.ownerSlot == slot) {
                        long pk = e.getKey().longValue();
                        if (map.remove(e.getKey(), qe)) {
                            int x = unpackX(pk);
                            int z = unpackZ(pk);
                            unindexChunkPosLocked(dim, x, z, pk);
                            adjustSlotCountsLocked(qe.ownerSlot, -1, -qe.quads.length);
                            removed++;
                            if (dirty != null) dirty.add(new long[] { dim, pk });
                        }
                    }
                }
                if (map.isEmpty()) emptyDims.add(de.getKey());
            }
            for (Integer d : emptyDims) QUADS_BY_DIM.remove(d);
        }
        if (dirty != null && !dirty.isEmpty() && mc.isSameThread()) {
            for (long[] dp : dirty) {
                long pk = dp[1];
                markDirty(mc, (int) dp[0], unpackX(pk), unpackY(pk), unpackZ(pk));
            }
        }
        return removed;
    }

    /** Discards all {@code Gpu.set_block_quads} overrides in an unloaded client chunk {@code (dim, cx, cz)}. */
    public static int onClientChunkUnloaded(int dim, int cx, int cz) {
        if (!hasAnyBlockQuads) return 0;
        int removed = 0;
        synchronized (QUAD_LOCK) {
            HashMap<Long, java.util.HashSet<Long>> byChunk = QUAD_POS_BY_CHUNK.get(Integer.valueOf(dim));
            if (byChunk == null) return 0;
            java.util.HashSet<Long> set = byChunk.remove(Long.valueOf(packChunkKey(cx, cz)));
            if (byChunk.isEmpty()) QUAD_POS_BY_CHUNK.remove(Integer.valueOf(dim));
            if (set == null || set.isEmpty()) return 0;
            ConcurrentHashMap<Long, QuadEntry> map = QUADS_BY_DIM.get(Integer.valueOf(dim));
            if (map == null) return 0;
            for (Long pk : set) {
                QuadEntry qe = map.remove(pk);
                if (qe != null) {
                    adjustSlotCountsLocked(qe.ownerSlot, -1, -qe.quads.length);
                    removed++;
                }
            }
            if (map.isEmpty()) QUADS_BY_DIM.remove(Integer.valueOf(dim));
        }
        return removed;
    }

    private static QuadEntry lookupActiveQuads(BlockPos pos) {
        if (!hasAnyBlockQuads || pos == null) return null;
        MimicSpaceOverride ov = MIMIC_SPACE_OVERRIDE.get();
        int dim = ov != null ? ov.srcDim() : activeDim;
        int x = ov != null ? pos.getX() + ov.offsetX() : pos.getX();
        int y = ov != null ? pos.getY() + ov.offsetY() : pos.getY();
        int z = ov != null ? pos.getZ() + ov.offsetZ() : pos.getZ();
        ConcurrentHashMap<Long, QuadEntry> map = QUADS_BY_DIM.get(Integer.valueOf(dim));
        return map != null ? map.get(Long.valueOf(packPos(x, y, z))) : null;
    }

    private static BakedQuadModel getOrBakeQuadEntry(QuadEntry entry, BlockStateModelSet ms, BlockStateModel baseModel) {
        int epoch = quadModelEpoch;
        BakedQuadModel cur = entry.baked;
        if (cur != null && cur.epoch() == epoch) {
            return cur;
        }
        @SuppressWarnings("unchecked")
        ArrayList<BakedQuad>[] aoByDir = (ArrayList<BakedQuad>[]) new ArrayList<?>[7];
        @SuppressWarnings("unchecked")
        ArrayList<BakedQuad>[] flatByDir = (ArrayList<BakedQuad>[]) new ArrayList<?>[7];
        int aoFlags = 0;
        int flatFlags = 0;
        boolean hasAo = false;
        boolean hasFlat = false;
        IdentityHashMap<BakedQuad, QuadTint> tints = new IdentityHashMap<>();
        Material.Baked primaryParticle = baseModel != null ? baseModel.particleMaterial() : null;
        boolean setParticle = false;
        for (RawBlockQuad rq : entry.quads) {
            BlockState mat = resolveQuadMaterial(rq.materialHash(), rq.materialStateId());
            if (mat == null) continue;
            Direction dir = faceFromCode(rq.face(), Direction.NORTH);
            ResolvedMat rm = resolveMaterialFace(ms, mat, rq.sourceFace(), dir);
            if (rm == null) continue;
            BakedQuad.MaterialInfo dmi = rm.info();
            TextureAtlasSprite sp = dmi != null ? dmi.sprite() : (rm.particle() != null ? rm.particle().sprite() : null);
            if (!isValidBlockAtlasSprite(sp)) continue;
            ChunkSectionLayer layer = switch (rq.layer()) {
                case com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_LAYER_SOLID -> ChunkSectionLayer.SOLID;
                case com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_LAYER_CUTOUT -> ChunkSectionLayer.CUTOUT;
                case com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_LAYER_TRANSLUCENT -> ChunkSectionLayer.TRANSLUCENT;
                default -> dmi != null ? dmi.layer() : ChunkSectionLayer.byTransparency(sp.transparency());
            };
            int light = dmi != null ? Math.max(rq.lightEmission(), dmi.lightEmission()) : rq.lightEmission();
            BakedQuad.MaterialInfo mi;
            if (dmi != null) {
                mi = new BakedQuad.MaterialInfo(
                    sp, layer, dmi.itemRenderType(), dmi.itemGlintRenderType(), dmi.itemGlintSpecialRenderType(),
                    -1, null, light);
            } else {
                BakedQuad.MaterialInfo baseMi = BakedQuad.MaterialInfo.of(rm.particle(), sp.transparency(), -1, null, light);
                mi = baseMi.layer() == layer ? baseMi : new BakedQuad.MaterialInfo(
                    sp, layer, baseMi.itemRenderType(), baseMi.itemGlintRenderType(), baseMi.itemGlintSpecialRenderType(),
                    -1, null, light);
            }
            float[] p = rq.pos();
            float[] u = rq.uv();
            BakedQuad bq = new BakedQuad(
                new org.joml.Vector3f(p[0], p[1], p[2]),
                new org.joml.Vector3f(p[3], p[4], p[5]),
                new org.joml.Vector3f(p[6], p[7], p[8]),
                new org.joml.Vector3f(p[9], p[10], p[11]),
                UVPair.pack(sp.getU(u[0]), sp.getV(u[1])),
                UVPair.pack(sp.getU(u[2]), sp.getV(u[3])),
                UVPair.pack(sp.getU(u[4]), sp.getV(u[5])),
                UVPair.pack(sp.getU(u[6]), sp.getV(u[7])),
                dir,
                mi
            );
            boolean useBiome = (rq.flags() & com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_FLAG_NO_BIOME_TINT) == 0
                && rm.tintIndex() >= 0;
            if (useBiome || rq.tintArgb() != -1) {
                tints.put(bq, new QuadTint(useBiome ? rm.state() : null, useBiome ? rm.tintIndex() : -1, rq.tintArgb()));
            }
            if (!setParticle && rm.particle() != null) {
                primaryParticle = rm.particle();
                setParticle = true;
            }
            int bucket = rq.cullFace() <= 5 ? faceFromCode(rq.cullFace(), dir).ordinal() : 6;
            if ((rq.flags() & com.marrow.hostcore.ClientVfxCodec.BLOCK_QUAD_FLAG_NO_AO) != 0) {
                if (flatByDir[bucket] == null) flatByDir[bucket] = new ArrayList<>();
                flatByDir[bucket].add(bq);
                flatFlags |= mi.flags();
                hasFlat = true;
            } else {
                if (aoByDir[bucket] == null) aoByDir[bucket] = new ArrayList<>();
                aoByDir[bucket].add(bq);
                aoFlags |= mi.flags();
                hasAo = true;
            }
        }
        ArrayList<BlockStateModelPart> parts = new ArrayList<>(2);
        if (hasAo) parts.add(new SimplePart(freezeBuckets(aoByDir), true, primaryParticle, aoFlags));
        if (hasFlat) parts.add(new SimplePart(freezeBuckets(flatByDir), false, primaryParticle, flatFlags));
        BakedQuadModel built = new BakedQuadModel(epoch, new SimpleModel(List.copyOf(parts), primaryParticle, aoFlags | flatFlags), tints);
        entry.baked = built;
        return built;
    }

    @SuppressWarnings("unchecked")
    private static List<BakedQuad>[] freezeBuckets(ArrayList<BakedQuad>[] src) {
        List<BakedQuad>[] out = (List<BakedQuad>[]) new List<?>[7];
        for (int i = 0; i < 7; i++) {
            out[i] = src[i] != null ? List.copyOf(src[i]) : List.of();
        }
        return out;
    }

    private static void tesselateQuadEntry(
        ModelBlockRenderer renderer,
        BlockQuadOutput targetOut,
        float ox, float oy, float oz,
        BlockAndTintGetter getter,
        BlockPos pos,
        BlockState state,
        BlockStateModel baseModel,
        long seed,
        QuadEntry qe
    ) {
        BlockStateModelSet ms = modelSet();
        if (ms == null) return;
        BakedQuadModel bm = getOrBakeQuadEntry(qe, ms, baseModel);
        IdentityHashMap<BakedQuad, QuadTint> tintMap = bm.tints();
        if (tintMap.isEmpty()) {
            renderer.tesselateBlock(targetOut, ox, oy, oz, getter, pos, state, bm.model(), seed);
            return;
        }
        BlockColors bc = blockColors();
        BlockQuadOutput qOut = (qx, qy, qz, quad, qi) -> {
            QuadTint qt = tintMap.get(quad);
            if (qt != null) {
                int c = -1;
                if (qt.state() != null && bc != null) {
                    BlockTintSource src = bc.getTintSource(qt.state(), qt.tintIndex());
                    if (src != null) c = src.colorInWorld(qt.state(), getter, pos);
                }
                if (qt.mulArgb() != -1) {
                    c = multiplyArgb(c, qt.mulArgb());
                }
                qi.setColor(c);
            }
            targetOut.put(qx, qy, qz, quad, qi);
        };
        renderer.tesselateBlock(qOut, ox, oy, oz, getter, pos, state, bm.model(), seed);
    }

    /** Installs the active client dimension ID and quiet {@code stateId -> BlockState} resolver. */
    public static void setActiveContext(int dim, IntFunction<BlockState> resolver) {
        activeDim = dim;
        if (resolver != null) {
            stateResolver = resolver;
        }
    }

    /** Invalidates cached retextured models and material-face sprites on resource-pack reload. */
    public static void onModelsReloaded(ModelManager modelManager) {
        RETEXTURED_CACHE.clear();
        MAT_FACE_CACHE.clear();
        quadModelEpoch++;
        if (modelManager != null) {
            cachedModelSet = modelManager.getBlockStateModelSet();
        }
        Mc264LayeredItemModel.onModelsReloaded();
        Mc264EntityItemRenderer.onModelsReloaded();
        Mc264PatternedRenderer.onModelsReloaded();
        Mc264ComponentNbtProperty.onModelsReloaded();
        Mc264ArmorLayers.onModelsReloaded();
        Mc264ConnectedModels.onModelsReloaded();
        Mc264ConnectedRadiusModel.onModelsReloaded();
    }

    /** Clears all registered overrides and model caches on disconnect, world change, or shutdown. */
    public static void reset() {
        BY_DIM.clear();
        TOTAL_ENTRIES.set(0);
        hasAnyOverrides = false;
        TINT_BY_DIM.clear();
        LAYER_TINT_BY_DIM.clear();
        TOTAL_TINTS.set(0);
        TOTAL_LAYER_TINTS.set(0);
        hasAnyTints = false;
        hasAnyLayerTints = false;
        synchronized (QUAD_LOCK) {
            QUADS_BY_DIM.clear();
            QUAD_POS_BY_CHUNK.clear();
            QUAD_SLOT_COUNTS.clear();
            totalQuadPositions = 0;
            totalQuadCount = 0;
            hasAnyBlockQuads = false;
        }
        RETEXTURED_CACHE.clear();
        MAT_FACE_CACHE.clear();
        blockByHash = Collections.emptyMap();
        indexedBlockCount = -1;
        indexedItemCount = -1;
        Mc264EntityItemRenderer.reset();
        Mc264PatternedRenderer.reset();
        Mc264ComponentNbtProperty.reset();
    }

    /** Applies a {@code CMD_MRHI_RESOURCE} packet ({@code 30..32}) on the client/render thread. */
    public static boolean applyResourcePacket(ByteBuffer bb, Minecraft mc, IntFunction<BlockState> resolver) {
        if (bb == null || bb.remaining() < 16) return false;
        if (resolver != null) stateResolver = resolver;
        if (mc != null) {
            if (mc.getModelManager() != null) cachedModelSet = mc.getModelManager().getBlockStateModelSet();
            if (mc.getBlockColors() != null) cachedBlockColors = mc.getBlockColors();
            if (mc.level != null) activeDim = Mc264Adapter.dimensionId(mc.level);
        }
        int sub = bb.duplicate().order(ByteOrder.LITTLE_ENDIAN).getInt(bb.position());
        if (sub == MimicCodec.MRHI_RES_BLOCK_MIMIC) {
            SetMimicCmd cmd = MimicCodec.decodeSetMimic(bb);
            if (cmd == null) return false;
            if (cmd.mimicStateId() == 0) {
                removeEntry(mc, cmd.dim(), cmd.x(), cmd.y(), cmd.z());
                return true;
            }
            return putEntry(mc, cmd.dim(), cmd.x(), cmd.y(), cmd.z(),
                new OverrideEntry(cmd.modSlot(), cmd.mimicStateId(), 0, List.of()));
        }
        if (sub == MimicCodec.MRHI_RES_BLOCK_MATERIALS) {
            SetMaterialsCmd cmd = MimicCodec.decodeSetMaterials(bb);
            if (cmd == null) return false;
            if (cmd.slots().isEmpty()) {
                removeEntry(mc, cmd.dim(), cmd.x(), cmd.y(), cmd.z());
                return true;
            }
            return putEntry(mc, cmd.dim(), cmd.x(), cmd.y(), cmd.z(),
                new OverrideEntry(cmd.modSlot(), 0, cmd.flags(), cmd.slots()));
        }
        if (sub == MimicCodec.MRHI_RES_BLOCK_MIMIC_CLEAR) {
            int slot = MimicCodec.decodeClearSlot(bb);
            if (slot == Integer.MIN_VALUE) return false;
            clearBySlot(mc, slot);
            return true;
        }
        return false;
    }

    private static boolean putEntry(Minecraft mc, int dim, int x, int y, int z, OverrideEntry entry) {
        long key = packPos(x, y, z);
        ConcurrentHashMap<Long, OverrideEntry> map = BY_DIM.computeIfAbsent(dim, _ -> new ConcurrentHashMap<>());
        OverrideEntry prev = map.get(key);
        if (prev == null && TOTAL_ENTRIES.get() >= MimicCodec.MAX_ENTRIES) {
            return false;
        }
        if (entry.equals(prev)) {
            return true;
        }
        OverrideEntry replaced = map.put(key, entry);
        if (replaced == null) {
            TOTAL_ENTRIES.incrementAndGet();
        }
        hasAnyOverrides = TOTAL_ENTRIES.get() > 0;
        markDirty(mc, dim, x, y, z);
        return true;
    }

    private static void removeEntry(Minecraft mc, int dim, int x, int y, int z) {
        ConcurrentHashMap<Long, OverrideEntry> map = BY_DIM.get(dim);
        if (map == null) return;
        OverrideEntry removed = map.remove(packPos(x, y, z));
        if (removed != null) {
            int left = TOTAL_ENTRIES.decrementAndGet();
            if (left <= 0) {
                TOTAL_ENTRIES.set(0);
                hasAnyOverrides = false;
            }
            markDirty(mc, dim, x, y, z);
        }
    }

    private static void clearBySlot(Minecraft mc, int slot) {
        // Per-position block tints have their own lifecycle (set_block_tint_batch, clearTintsBySlot, reset)
        // and must not be wiped when an async MRHI_RES_BLOCK_MIMIC_CLEAR packet drains (#839).
        if (!hasAnyOverrides) return;
        for (Map.Entry<Integer, ConcurrentHashMap<Long, OverrideEntry>> de : BY_DIM.entrySet()) {
            int dim = de.getKey();
            ConcurrentHashMap<Long, OverrideEntry> map = de.getValue();
            for (Map.Entry<Long, OverrideEntry> e : map.entrySet()) {
                if (slot == MimicCodec.ALL_SLOTS || e.getValue().ownerSlot() == slot) {
                    if (map.remove(e.getKey(), e.getValue())) {
                        TOTAL_ENTRIES.decrementAndGet();
                        long pk = e.getKey();
                        markDirty(mc, dim, unpackX(pk), unpackY(pk), unpackZ(pk));
                    }
                }
            }
        }
        if (TOTAL_ENTRIES.get() <= 0) {
            TOTAL_ENTRIES.set(0);
            hasAnyOverrides = false;
        }
    }

    private static void markDirty(Minecraft mc, int dim, int x, int y, int z) {
        Mc264PosedBlockScene.markDirtyForPosedSpaceBlock(dim, x, y, z);
        if (mc == null || mc.level == null) return;
        if (Mc264Adapter.dimensionId(mc.level) != dim) return;
        mc.level.setSectionRangeDirty(
            (x - 1) >> 4, (y - 1) >> 4, (z - 1) >> 4,
            (x + 1) >> 4, (y + 1) >> 4, (z + 1) >> 4);
    }

    private static OverrideEntry lookupActive(BlockPos pos) {
        if (!hasAnyOverrides || pos == null) return null;
        return resolveEffectiveOverride(pos.getX(), pos.getY(), pos.getZ());
    }

    private static BlockStateModelSet modelSet() {
        BlockStateModelSet ms = cachedModelSet;
        if (ms != null) return ms;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null && mc.getModelManager() != null) {
            ms = mc.getModelManager().getBlockStateModelSet();
            cachedModelSet = ms;
        }
        return ms;
    }

    private static BlockColors blockColors() {
        BlockColors bc = cachedBlockColors;
        if (bc != null) return bc;
        Minecraft mc = Minecraft.getInstance();
        if (mc != null) {
            bc = mc.getBlockColors();
            cachedBlockColors = bc;
        }
        return bc;
    }

    private static BlockState resolveStateById(int stateId) {
        if (stateId == 0 || stateId == -1) return null;
        IntFunction<BlockState> res = stateResolver;
        if (res != null) return res.apply(stateId);
        if (stateId > 0 && stateId < Block.BLOCK_STATE_REGISTRY.size()) {
            return Block.BLOCK_STATE_REGISTRY.byId(stateId);
        }
        return null;
    }

    private static Block resolveBlockByHash(long hash) {
        if (hash == 0L) return null;
        int bsz = BuiltInRegistries.BLOCK.size();
        int isz = BuiltInRegistries.ITEM.size();
        Map<Long, Block> map = blockByHash;
        if (bsz != indexedBlockCount || isz != indexedItemCount) {
            HashMap<Long, Block> next = new HashMap<>(bsz * 2);
            for (Block b : BuiltInRegistries.BLOCK) {
                if (b == Blocks.AIR) continue;
                Identifier id = BuiltInRegistries.BLOCK.getKey(b);
                if (id != null) next.put(Xxh64.hash(id.toString()), b);
            }
            for (Item it : BuiltInRegistries.ITEM) {
                if (it instanceof BlockItem bi && bi.getBlock() != Blocks.AIR) {
                    Identifier id = BuiltInRegistries.ITEM.getKey(it);
                    if (id != null) next.putIfAbsent(Xxh64.hash(id.toString()), bi.getBlock());
                }
            }
            blockByHash = next;
            indexedBlockCount = bsz;
            indexedItemCount = isz;
            map = next;
        }
        return map.get(hash);
    }

    private static BlockState resolveSlotMaterial(MaterialSlot slot) {
        if (slot.materialStateId() != 0) {
            BlockState st = resolveStateById(slot.materialStateId());
            if (st != null && !st.isAir()) return st;
        }
        if (slot.materialHash() != 0L) {
            Block b = resolveBlockByHash(slot.materialHash());
            if (b != null && b != Blocks.AIR) return b.defaultBlockState();
        }
        return null;
    }

    private static BlockState resolveBlockStateByName(String raw) {
        String idStr = MimicCodec.stripFaceSuffix(raw);
        Identifier id = Identifier.tryParse(idStr);
        if (id == null) return null;
        Optional<Block> ob = BuiltInRegistries.BLOCK.getOptional(id);
        if (ob.isPresent() && ob.get() != Blocks.AIR) {
            return ob.get().defaultBlockState();
        }
        Optional<Item> oi = BuiltInRegistries.ITEM.getOptional(id);
        if (oi.isPresent() && oi.get() instanceof BlockItem bi && bi.getBlock() != Blocks.AIR) {
            return bi.getBlock().defaultBlockState();
        }
        return null;
    }

    /**
     * Redirect hook on {@code ModelBlockRenderer.tesselateBlock} inside {@code SectionCompiler.compile}.
     * Only overrides Marrow mod blocks ({@link MarrowBlockBases.MarrowBlockRef}) so vanilla terrain
     * cannot be disguised or X-rayed.
     */
    public static void onTesselateBlock(
        ModelBlockRenderer renderer,
        BlockQuadOutput out,
        float ox, float oy, float oz,
        BlockAndTintGetter getter,
        BlockPos pos,
        BlockState state,
        BlockStateModel model,
        long seed
    ) {
        if ((!hasAnyOverrides && !hasAnyTints && !hasAnyBlockQuads && !Mc264ConnectedModels.hasAnyRules
                && !Mc264ConnectedRadiusModel.hasAnySpecs)
            || state == null || !(state.getBlock() instanceof MarrowBlockBases.MarrowBlockRef)) {
            renderer.tesselateBlock(out, ox, oy, oz, getter, pos, state, model, seed);
            return;
        }
        TintEntry posTint = lookupActiveTint(pos);
        TintEntry[] layerTints = lookupActiveLayerTints(pos);
        final BlockQuadOutput targetOut;
        if (posTint != null || layerTints != null) {
            final int allArgb = posTint != null ? posTint.argb() : -1;
            final boolean hasAll = posTint != null;
            targetOut = (qx, qy, qz, quad, qi) -> {
                int c = qi.getColor();
                if (layerTints != null && quad != null) {
                    int ti = quad.materialInfo().tintIndex();
                    if (ti >= 0 && ti < layerTints.length && layerTints[ti] != null) {
                        c = layerTints[ti].argb();
                    }
                }
                if (hasAll) {
                    c = multiplyArgb(c, allArgb);
                }
                qi.setColor(c);
                out.put(qx, qy, qz, quad, qi);
            };
        } else {
            targetOut = out;
        }
        QuadEntry quadEntry = lookupActiveQuads(pos);
        if (quadEntry != null) {
            tesselateQuadEntry(renderer, targetOut, ox, oy, oz, getter, pos, state, model, seed, quadEntry);
            if ((quadEntry.flags & com.marrow.hostcore.ClientVfxCodec.BLOCK_QUADS_FLAG_KEEP_BASE) == 0) {
                return;
            }
        }
        OverrideEntry entry = lookupActive(pos);
        if (entry == null) {
            BlockStateModel resolved = Mc264ConnectedRadiusModel.resolveModel(getter, pos, state, model);
            BlockQuadOutput ctmOut = Mc264ConnectedModels.wrapOutput(targetOut, getter, pos, state);
            renderer.tesselateBlock(ctmOut, ox, oy, oz, getter, pos, state, resolved, seed);
            return;
        }
        BlockStateModelSet ms = modelSet();
        if (ms == null) {
            BlockStateModel resolved = Mc264ConnectedRadiusModel.resolveModel(getter, pos, state, model);
            BlockQuadOutput ctmOut = Mc264ConnectedModels.wrapOutput(targetOut, getter, pos, state);
            renderer.tesselateBlock(ctmOut, ox, oy, oz, getter, pos, state, resolved, seed);
            return;
        }
        // Mode A: full BlockState mimic/facade.
        if (entry.mimicStateId() != 0) {
            BlockState mimic = resolveStateById(entry.mimicStateId());
            if (mimic != null && !mimic.isAir() && mimic.getBlock() != state.getBlock()
                && mimic.getRenderShape() == RenderShape.MODEL) {
                BlockStateModel mimicModel = ms.get(mimic);
                renderer.tesselateBlock(targetOut, ox, oy, oz, getter, pos, mimic, mimicModel, mimic.getSeed(pos));
                return;
            }
            renderer.tesselateBlock(targetOut, ox, oy, oz, getter, pos, state, model, seed);
            return;
        }
        // Mode B: multi-slot framed-block sprite retexturing.
        RetexturedModel rm = getOrBuildRetextured(ms, state, model, entry.flags(), entry.slots());
        if (rm == null) {
            renderer.tesselateBlock(targetOut, ox, oy, oz, getter, pos, state, model, seed);
            return;
        }
        if (rm.tints().isEmpty()) {
            renderer.tesselateBlock(targetOut, ox, oy, oz, getter, pos, state, rm.model(), seed);
            return;
        }
        BlockColors bc = blockColors();
        if (bc == null) {
            renderer.tesselateBlock(targetOut, ox, oy, oz, getter, pos, state, rm.model(), seed);
            return;
        }
        IdentityHashMap<BakedQuad, TintBinding> tintMap = rm.tints();
        BlockQuadOutput tintedOut = (qx, qy, qz, quad, qi) -> {
            TintBinding tb = tintMap.get(quad);
            if (tb != null) {
                BlockTintSource src = bc.getTintSource(tb.state(), tb.tintIndex());
                if (src != null) {
                    qi.setColor(src.colorInWorld(tb.state(), getter, pos));
                }
            }
            targetOut.put(qx, qy, qz, quad, qi);
        };
        renderer.tesselateBlock(tintedOut, ox, oy, oz, getter, pos, state, rm.model(), seed);
    }

    private static BlockState resolvePrimaryParticleState(BlockPos pos, BlockState base) {
        if (!hasAnyOverrides || base == null || !(base.getBlock() instanceof MarrowBlockBases.MarrowBlockRef)) {
            return null;
        }
        OverrideEntry entry = lookupActive(pos);
        if (entry == null) return null;
        if (entry.mimicStateId() != 0) {
            BlockState m = resolveStateById(entry.mimicStateId());
            return (m != null && !m.isAir() && m.getBlock() != base.getBlock()) ? m : null;
        }
        for (MaterialSlot s : entry.slots()) {
            BlockState m = resolveSlotMaterial(s);
            if (m != null && !m.isAir() && m.getBlock() != base.getBlock()) return m;
        }
        return null;
    }

    /** Head-veto hook on {@code ClientLevel.addDestroyBlockEffect} so break particles match the mimic. */
    public static boolean onDestroyBlockEffect(ClientLevel level, BlockPos pos, BlockState state) {
        if (!hasAnyOverrides || level == null || Boolean.TRUE.equals(IN_PARTICLE_REDIRECT.get())) {
            return false;
        }
        BlockState mimic = resolvePrimaryParticleState(pos, state);
        if (mimic == null) return false;
        IN_PARTICLE_REDIRECT.set(Boolean.TRUE);
        try {
            level.addDestroyBlockEffect(pos, mimic);
        } finally {
            IN_PARTICLE_REDIRECT.set(Boolean.FALSE);
        }
        return true;
    }

    /** Redirect hook on {@code ClientLevel.getBlockState} inside {@code ClientLevel.addBreakingBlockEffects}. */
    public static BlockState resolveParticleState(ClientLevel level, BlockPos pos) {
        BlockState base = level.getBlockState(pos);
        BlockState mimic = resolvePrimaryParticleState(pos, base);
        return mimic != null ? mimic : base;
    }

    private static Direction faceFromCode(int code, Direction fallback) {
        return switch (code) {
            case 0 -> Direction.DOWN;
            case 1 -> Direction.UP;
            case 2 -> Direction.NORTH;
            case 3 -> Direction.SOUTH;
            case 4 -> Direction.WEST;
            case 5 -> Direction.EAST;
            default -> fallback;
        };
    }

    private static ResolvedMat resolveMaterialFace(BlockStateModelSet ms, BlockState matState, int faceCode, Direction quadDir) {
        Direction dir = (faceCode == MimicCodec.FACE_PARTICLE) ? null : faceFromCode(faceCode, quadDir);
        int cacheCode = dir == null ? MimicCodec.FACE_PARTICLE : dir.ordinal();
        MatFaceKey key = new MatFaceKey(matState, cacheCode);
        ResolvedMat cached = MAT_FACE_CACHE.get(key);
        if (cached != null) return cached;

        BlockStateModel matModel = ms.get(matState);
        if (matModel == null) return null;
        Material.Baked particle = matModel.particleMaterial();
        BakedQuad chosen = null;
        if (dir != null) {
            ArrayList<BlockStateModelPart> parts = new ArrayList<>(2);
            matModel.collectParts(RandomSource.create(SAMPLE_SEED), parts);
            for (BlockStateModelPart p : parts) {
                List<BakedQuad> dq = p.getQuads(dir);
                if (!dq.isEmpty()) {
                    chosen = dq.get(0);
                    break;
                }
            }
            if (chosen == null) {
                for (BlockStateModelPart p : parts) {
                    for (BakedQuad q : p.getQuads(null)) {
                        if (q.direction() == dir) {
                            chosen = q;
                            break;
                        }
                    }
                    if (chosen != null) break;
                }
            }
            if (chosen == null) {
                for (BlockStateModelPart p : parts) {
                    List<BakedQuad> uq = p.getQuads(null);
                    if (!uq.isEmpty()) {
                        chosen = uq.get(0);
                        break;
                    }
                }
            }
        }
        ResolvedMat res;
        if (chosen != null) {
            BakedQuad.MaterialInfo mi = chosen.materialInfo();
            res = new ResolvedMat(mi, matState, mi.isTinted() ? mi.tintIndex() : -1, particle);
        } else if (particle != null && particle.sprite() != null) {
            res = new ResolvedMat(null, matState, -1, particle);
        } else {
            return null;
        }
        if (MAT_FACE_CACHE.size() >= MAT_FACE_CACHE_MAX) {
            MAT_FACE_CACHE.clear();
        }
        MAT_FACE_CACHE.put(key, res);
        return res;
    }

    private static MaterialSlot findMatchingSlot(BakedQuad quad, List<MaterialSlot> slots) {
        BakedQuad.MaterialInfo mi = quad.materialInfo();
        long spriteHash = 0L;
        boolean hashed = false;
        for (int i = 0, n = slots.size(); i < n; i++) {
            MaterialSlot s = slots.get(i);
            int kind = s.matchKind();
            if (kind == MimicCodec.MATCH_ALL) {
                return s;
            }
            if (kind == MimicCodec.MATCH_TINT_INDEX) {
                if (mi.tintIndex() == s.matchArg()) return s;
            } else if (kind == MimicCodec.MATCH_SPRITE) {
                if (!hashed) {
                    TextureAtlasSprite sp = mi.sprite();
                    if (sp != null && sp.contents() != null && sp.contents().name() != null) {
                        spriteHash = Xxh64.hash(sp.contents().name().toString());
                    }
                    hashed = true;
                }
                if (spriteHash != 0L && spriteHash == s.targetSpriteHash()) return s;
            }
        }
        return null;
    }

    private static BakedQuad retextureQuad(
        BakedQuad src, ResolvedMat mat, boolean allowTranslucent, int outTintIndex
    ) {
        BakedQuad.MaterialInfo smi = src.materialInfo();
        TextureAtlasSprite srcSp = smi.sprite();
        TextureAtlasSprite dstSp = mat.info() != null ? mat.info().sprite()
            : (mat.particle() != null ? mat.particle().sprite() : null);
        if (srcSp == null || dstSp == null || !dstSp.atlasLocation().equals(srcSp.atlasLocation())) {
            return src;
        }
        float su0 = srcSp.getU0(), su1 = srcSp.getU1(), sv0 = srcSp.getV0(), sv1 = srcSp.getV1();
        float du0 = dstSp.getU0(), du1 = dstSp.getU1(), dv0 = dstSp.getV0(), dv1 = dstSp.getV1();
        long uv0 = remapPackedUv(src.packedUV0(), su0, su1, sv0, sv1, du0, du1, dv0, dv1);
        long uv1 = remapPackedUv(src.packedUV1(), su0, su1, sv0, sv1, du0, du1, dv0, dv1);
        long uv2 = remapPackedUv(src.packedUV2(), su0, su1, sv0, sv1, du0, du1, dv0, dv1);
        long uv3 = remapPackedUv(src.packedUV3(), su0, su1, sv0, sv1, du0, du1, dv0, dv1);

        BakedQuad.MaterialInfo dmi = mat.info();
        ChunkSectionLayer layer = dmi != null ? dmi.layer() : smi.layer();
        if (layer == ChunkSectionLayer.TRANSLUCENT && !allowTranslucent) {
            layer = ChunkSectionLayer.CUTOUT;
        }
        BakedQuad.MaterialInfo newMi = new BakedQuad.MaterialInfo(
            dstSp,
            layer,
            (dmi != null && (allowTranslucent || dmi.layer() != ChunkSectionLayer.TRANSLUCENT))
                ? dmi.itemRenderType() : smi.itemRenderType(),
            dmi != null ? dmi.itemGlintRenderType() : smi.itemGlintRenderType(),
            dmi != null ? dmi.itemGlintSpecialRenderType() : smi.itemGlintSpecialRenderType(),
            outTintIndex,
            smi.shadeDirectionOverride(),
            dmi != null ? Math.max(smi.lightEmission(), dmi.lightEmission()) : smi.lightEmission()
        );
        return new BakedQuad(
            src.position0(), src.position1(), src.position2(), src.position3(),
            uv0, uv1, uv2, uv3, src.direction(), newMi);
    }

    private static long remapPackedUv(
        long packed, float su0, float su1, float sv0, float sv1,
        float du0, float du1, float dv0, float dv1
    ) {
        float u = MimicCodec.remapUv(UVPair.unpackU(packed), su0, su1, du0, du1);
        float v = MimicCodec.remapUv(UVPair.unpackV(packed), sv0, sv1, dv0, dv1);
        return UVPair.pack(u, v);
    }

    private static RetexturedModel getOrBuildRetextured(
        BlockStateModelSet ms, BlockState baseState, BlockStateModel baseModel, int flags, List<MaterialSlot> slots
    ) {
        RetextureKey key = new RetextureKey(baseState, flags, slots);
        RetexturedModel cached = RETEXTURED_CACHE.get(key);
        if (cached != null) return cached;

        boolean allowTrans = (flags & MimicCodec.FLAG_ALLOW_TRANSLUCENT) != 0;
        ArrayList<BlockStateModelPart> baseParts = new ArrayList<>(2);
        baseModel.collectParts(RandomSource.create(SAMPLE_SEED), baseParts);
        if (baseParts.isEmpty()) return null;

        IdentityHashMap<BakedQuad, TintBinding> tints = new IdentityHashMap<>();
        ArrayList<BlockStateModelPart> outParts = new ArrayList<>(baseParts.size());
        Direction[] dirs = Direction.values();
        Material.Baked primaryParticle = baseModel.particleMaterial();
        boolean setParticle = false;
        int modelFlags = 0;

        for (BlockStateModelPart bp : baseParts) {
            @SuppressWarnings("unchecked")
            List<BakedQuad>[] byDir = (List<BakedQuad>[]) new List<?>[7];
            int partFlags = 0;
            for (int di = 0; di < 7; di++) {
                Direction d = di < 6 ? dirs[di] : null;
                List<BakedQuad> srcList = bp.getQuads(d);
                if (srcList.isEmpty()) {
                    byDir[di] = List.of();
                    continue;
                }
                ArrayList<BakedQuad> dstList = new ArrayList<>(srcList.size());
                for (BakedQuad q : srcList) {
                    MaterialSlot slot = findMatchingSlot(q, slots);
                    BakedQuad outQ = q;
                    if (slot != null) {
                        BlockState matState = resolveSlotMaterial(slot);
                        if (matState != null && matState.getBlock() != baseState.getBlock()) {
                            ResolvedMat rm = resolveMaterialFace(ms, matState, slot.sourceFace(), q.direction());
                            if (rm != null) {
                                outQ = retextureQuad(q, rm, allowTrans, -1);
                                if (outQ != q && rm.tintIndex() >= 0) {
                                    tints.put(outQ, new TintBinding(rm.state(), rm.tintIndex()));
                                }
                                if (!setParticle && rm.particle() != null) {
                                    primaryParticle = rm.particle();
                                    setParticle = true;
                                }
                            }
                        }
                    }
                    partFlags |= outQ.materialInfo().flags();
                    dstList.add(outQ);
                }
                byDir[di] = dstList;
            }
            modelFlags |= partFlags;
            outParts.add(new SimplePart(byDir, bp.useAmbientOcclusion(), primaryParticle, partFlags));
        }
        RetexturedModel built = new RetexturedModel(new SimpleModel(outParts, primaryParticle, modelFlags), tints);
        if (RETEXTURED_CACHE.size() >= RETEXTURED_CACHE_MAX) {
            RETEXTURED_CACHE.clear();
        }
        RETEXTURED_CACHE.put(key, built);
        return built;
    }

    private record SimplePart(
        List<BakedQuad>[] byDir, boolean ao, Material.Baked particle, int flags
    ) implements BlockStateModelPart {
        @Override
        public List<BakedQuad> getQuads(Direction dir) {
            return byDir[dir == null ? 6 : dir.ordinal()];
        }
        @Override
        public boolean useAmbientOcclusion() { return ao; }
        @Override
        public Material.Baked particleMaterial() { return particle; }
        @Override
        public int materialFlags() { return flags; }
    }

    private record SimpleModel(
        List<BlockStateModelPart> parts, Material.Baked particle, int flags
    ) implements BlockStateModel {
        @Override
        public void collectParts(RandomSource random, List<BlockStateModelPart> out) {
            out.addAll(parts);
        }
        @Override
        public Material.Baked particleMaterial() { return particle; }
        @Override
        public int materialFlags() { return flags; }
    }

    /** Tail hook on {@code ItemModels.bootstrap}: registers the {@code marrow:retextured} {@link ItemModel}. */
    public static void onItemModelsBootstrap(
        WritableRegistry<MapCodec<? extends ItemModel.Unbaked>> registry
    ) {
        if (registry == null) return;
        Identifier id = Identifier.fromNamespaceAndPath("marrow", "retextured");
        Registry.register(registry, id, RetexturedItemModel.Unbaked.MAP_CODEC);
        Mc264LayeredItemModel.register(registry);
        Mc264FluidBoxModel.register(registry);
        Mc264EntityItemRenderer.registerItemModel(registry);
    }

    /**
     * Generic {@code "type": "marrow:retextured"} {@link ItemModel} for framed blocks and painted
     * facades in inventories, hotbar, hand, item frames, {@code Ui.item}, and {@code Gpu.world_item_draw}.
     *
     * <p>Reads {@value MimicCodec#KEY_MATERIALS} (a {@link CompoundTag} of {@code slot -> "ns:block"}
     * or an {@code MCP1} UTF-8 {@code "slot=ns:block\n"} entry inside {@code marrow:mcp1}) and
     * {@value MimicCodec#KEY_MIMIC} (full-block mimic {@code "ns:block"}) from
     * {@link DataComponents#CUSTOM_DATA}.
     */
    public static final class RetexturedItemModel implements ItemModel {
        private record BakedVariant(ItemQuads quads, int[] tints, boolean animated) {}
        private record ItemMatSpec(String mimic, Map<String, String> materials) {}

        private final List<BakedQuad> baseQuads;
        private final ItemQuads baseItemQuads;
        private final boolean baseAnimated;
        private final Supplier<Vector3fc[]> extents;
        private final ModelRenderProperties properties;
        private final Matrix4fc transformation;
        private final Map<String, Identifier> slotSprites;
        private final Map<String, Integer> tintSlots;
        private final TextureSlots modelTexSlots;
        private final boolean allowTranslucent;
        private final Map<Map<String, String>, BakedVariant> variantCache =
            Collections.synchronizedMap(new LinkedHashMap<>(32, 0.75f, true) {
                private static final long serialVersionUID = 1L;
                @Override
                protected boolean removeEldestEntry(Map.Entry<Map<String, String>, BakedVariant> eldest) {
                    return size() > ITEM_VARIANT_CACHE_MAX;
                }
            });

        RetexturedItemModel(
            QuadCollection quads,
            ModelRenderProperties properties,
            Matrix4fc transformation,
            Map<String, Identifier> slotSprites,
            Map<String, Integer> tintSlots,
            TextureSlots modelTexSlots,
            boolean allowTranslucent
        ) {
            this.baseQuads = quads.getAll();
            this.baseItemQuads = ItemQuads.split(this.baseQuads);
            this.baseAnimated = quads.hasMaterialFlag(BakedQuad.FLAG_ANIMATED);
            Vector3fc[] ext = CuboidItemModelWrapper.computeExtents(this.baseQuads);
            this.extents = () -> ext;
            this.properties = properties;
            this.transformation = transformation;
            this.slotSprites = slotSprites;
            this.tintSlots = tintSlots;
            this.modelTexSlots = modelTexSlots;
            this.allowTranslucent = allowTranslucent;
        }

        private static ItemMatSpec extractSpec(ItemStack stack) {
            CustomData cd = stack.get(DataComponents.CUSTOM_DATA);
            if (cd == null || cd.isEmpty()) return null;
            CompoundTag tag = cd.copyTag();
            String mimic = tag.getStringOr(MimicCodec.KEY_MIMIC, "");
            TreeMap<String, String> mats = null;

            Optional<CompoundTag> matTag = tag.getCompound(MimicCodec.KEY_MATERIALS);
            if (matTag.isPresent()) {
                CompoundTag mt = matTag.get();
                for (String k : mt.keySet()) {
                    String v = mt.getStringOr(k, "");
                    if (!k.isEmpty() && !v.isEmpty()) {
                        if (mats == null) mats = new TreeMap<>();
                        mats.put(k, v);
                        if (mats.size() >= MimicCodec.MAX_SLOTS) break;
                    }
                }
            }
            Optional<byte[]> rawMcp1 = tag.getByteArray(Mc264StackSerializer.CUSTOM_DATA_RAW_MCP1_TAG);
            if (rawMcp1.isPresent() && rawMcp1.get().length > 0) {
                try {
                    byte[] bytes = rawMcp1.get();
                    List<ComponentEntry> entries = ComponentInternBridge.decodePatch(bytes, 0, bytes.length);
                    if (entries != null) {
                        for (ComponentEntry ce : entries) {
                            if (ce.isRemoved()) continue;
                            if (MimicCodec.KEY_MIMIC.equals(ce.keyId()) && mimic.isEmpty()) {
                                byte[] p = ce.payload();
                                if (p.length > 0 && p.length <= 128) {
                                    mimic = new String(p, StandardCharsets.UTF_8).trim();
                                }
                            } else if (MimicCodec.KEY_MATERIALS.equals(ce.keyId())) {
                                Map<String, String> parsed = MimicCodec.parseMaterialOverridesText(ce.payload());
                                if (!parsed.isEmpty()) {
                                    if (mats == null) mats = new TreeMap<>();
                                    for (Map.Entry<String, String> pe : parsed.entrySet()) {
                                        if (mats.size() >= MimicCodec.MAX_SLOTS) break;
                                        mats.putIfAbsent(pe.getKey(), pe.getValue());
                                    }
                                }
                            }
                        }
                    }
                } catch (RuntimeException ignored) {
                    // Malformed MCP1 envelope falls back to the unframed base model.
                }
            }
            if (mimic.isEmpty() && (mats == null || mats.isEmpty())) return null;
            return new ItemMatSpec(mimic, mats != null ? mats : Collections.emptyMap());
        }

        private MaterialSlot buildSlotRule(String slotKey, String matSpec) {
            int face = MimicCodec.parseFaceSuffix(matSpec);
            String blockId = MimicCodec.stripFaceSuffix(matSpec);
            long matHash = Xxh64.hash(blockId);
            if ("*".equals(slotKey)) {
                return new MaterialSlot(0L, matHash, 0, MimicCodec.MATCH_ALL, 0, face);
            }
            Integer tintIdx = tintSlots.get(slotKey);
            if (tintIdx != null && tintIdx >= 0 && tintIdx <= 255) {
                return new MaterialSlot(0L, matHash, 0, MimicCodec.MATCH_TINT_INDEX, tintIdx, face);
            }
            if (slotKey.length() >= 2 && slotKey.charAt(0) == '#') {
                try {
                    int idx = Integer.parseInt(slotKey.substring(1));
                    if (idx >= 0 && idx <= 255) {
                        return new MaterialSlot(0L, matHash, 0, MimicCodec.MATCH_TINT_INDEX, idx, face);
                    }
                } catch (NumberFormatException ignored) {
                    // Not a numeric tint-index selector; fall through to sprite lookup.
                }
            }
            Identifier mapped = slotSprites.get(slotKey);
            if (mapped != null) {
                return new MaterialSlot(Xxh64.hash(mapped.toString()), matHash, 0, MimicCodec.MATCH_SPRITE, 0, face);
            }
            if (modelTexSlots != null) {
                Material m = modelTexSlots.getMaterial(slotKey);
                if (m != null && m.sprite() != null) {
                    return new MaterialSlot(Xxh64.hash(m.sprite().toString()), matHash, 0, MimicCodec.MATCH_SPRITE, 0, face);
                }
            }
            if (slotKey.indexOf(':') >= 0) {
                return new MaterialSlot(Xxh64.hash(slotKey), matHash, 0, MimicCodec.MATCH_SPRITE, 0, face);
            }
            return null;
        }

        private BakedVariant getOrBakeVariant(Map<String, String> mats) {
            BakedVariant cached = variantCache.get(mats);
            if (cached != null) return cached;
            BlockStateModelSet ms = modelSet();
            if (ms == null) return null;
            BlockColors bc = blockColors();

            ArrayList<MaterialSlot> rules = new ArrayList<>(mats.size());
            HashMap<MaterialSlot, BlockState> resolvedStates = new HashMap<>();
            for (Map.Entry<String, String> e : mats.entrySet()) {
                MaterialSlot r = buildSlotRule(e.getKey(), e.getValue());
                if (r == null) continue;
                BlockState st = resolveBlockStateByName(e.getValue());
                if (st == null) continue;
                rules.add(r);
                resolvedStates.put(r, st);
            }
            if (rules.isEmpty()) return null;

            ArrayList<BakedQuad> out = new ArrayList<>(baseQuads.size());
            ArrayList<Integer> tintList = new ArrayList<>();
            boolean animated = false;
            for (BakedQuad q : baseQuads) {
                MaterialSlot rule = findMatchingSlot(q, rules);
                BakedQuad outQ = q;
                if (rule != null) {
                    BlockState matState = resolvedStates.get(rule);
                    ResolvedMat rm = matState != null ? resolveMaterialFace(ms, matState, rule.sourceFace(), q.direction()) : null;
                    if (rm != null) {
                        int outTint = -1;
                        if (rm.tintIndex() >= 0 && bc != null) {
                            BlockTintSource src = bc.getTintSource(rm.state(), rm.tintIndex());
                            if (src != null) {
                                int col = src.color(rm.state());
                                outTint = tintList.size();
                                tintList.add(col);
                            }
                        }
                        outQ = retextureQuad(q, rm, allowTranslucent, outTint);
                    }
                }
                if (outQ == q && q.materialInfo().tintIndex() >= 0) {
                    // Prevent an unmatched slot-selector tintindex from indexing into another slot's tintList entry.
                    BakedQuad.MaterialInfo smi = q.materialInfo();
                    BakedQuad.MaterialInfo untinted = new BakedQuad.MaterialInfo(
                        smi.sprite(), smi.layer(), smi.itemRenderType(),
                        smi.itemGlintRenderType(), smi.itemGlintSpecialRenderType(),
                        -1, smi.shadeDirectionOverride(), smi.lightEmission());
                    outQ = new BakedQuad(
                        q.position0(), q.position1(), q.position2(), q.position3(),
                        q.packedUV0(), q.packedUV1(), q.packedUV2(), q.packedUV3(),
                        q.direction(), untinted);
                }
                if ((outQ.materialInfo().flags() & BakedQuad.FLAG_ANIMATED) != 0) {
                    animated = true;
                }
                out.add(outQ);
            }
            int[] tints = new int[tintList.size()];
            for (int i = 0; i < tints.length; i++) tints[i] = tintList.get(i);
            BakedVariant built = new BakedVariant(ItemQuads.split(out), tints, animated);
            variantCache.put(Collections.unmodifiableMap(new TreeMap<>(mats)), built);
            return built;
        }

        @Override
        public void update(
            ItemStackRenderState state,
            ItemStack stack,
            ItemModelResolver resolver,
            ItemDisplayContext displayContext,
            ClientLevel level,
            ItemOwner owner,
            int seed
        ) {
            ItemMatSpec spec = extractSpec(stack);
            if (spec != null && !spec.mimic().isEmpty() && resolver != null) {
                BlockState mimicState = resolveBlockStateByName(spec.mimic());
                if (mimicState != null) {
                    Item mimicItem = mimicState.getBlock().asItem();
                    if (mimicItem != null && mimicItem != Items.AIR && mimicItem != stack.getItem()) {
                        state.appendModelIdentityElement(this);
                        state.appendModelIdentityElement(spec.mimic());
                        resolver.appendItemLayers(state, new ItemStack(mimicItem), displayContext, level, owner, seed);
                        return;
                    }
                }
            }
            BakedVariant variant = (spec != null && !spec.materials().isEmpty())
                ? getOrBakeVariant(spec.materials()) : null;

            state.appendModelIdentityElement(this);
            if (variant != null) {
                state.appendModelIdentityElement(spec.materials());
            }
            ItemStackRenderState.LayerRenderState layer = state.newLayer();
            if (stack.hasFoil()) {
                layer.setFoilType(ItemStackRenderState.FoilType.STANDARD);
                state.setAnimated();
                state.appendModelIdentityElement(ItemStackRenderState.FoilType.STANDARD);
            }
            if (variant != null && variant.tints().length > 0) {
                IntList tl = layer.tintLayers();
                for (int c : variant.tints()) tl.add(c);
            }
            layer.setExtents(this.extents);
            layer.setLocalTransform(this.transformation);
            this.properties.applyToLayer(layer, displayContext);
            layer.setQuads(variant != null ? variant.quads() : this.baseItemQuads);
            if (variant != null ? variant.animated() : this.baseAnimated) {
                state.setAnimated();
            }
        }

        /** Unbaked JSON codec for {@code "type": "marrow:retextured"}. */
        public record Unbaked(
            Identifier model,
            Map<String, Identifier> slots,
            Map<String, Integer> tintSlots,
            boolean allowTranslucent,
            Optional<Transformation> transformation
        ) implements ItemModel.Unbaked {
            public static final MapCodec<Unbaked> MAP_CODEC = RecordCodecBuilder.mapCodec(inst -> inst.group(
                Identifier.CODEC.fieldOf("model").forGetter(Unbaked::model),
                Codec.unboundedMap(Codec.STRING, Identifier.CODEC).optionalFieldOf("slots", Map.of()).forGetter(Unbaked::slots),
                Codec.unboundedMap(Codec.STRING, Codec.INT).optionalFieldOf("tint_slots", Map.of()).forGetter(Unbaked::tintSlots),
                Codec.BOOL.optionalFieldOf("allow_translucent", Boolean.TRUE).forGetter(Unbaked::allowTranslucent),
                Transformation.EXTENDED_CODEC.optionalFieldOf("transformation").forGetter(Unbaked::transformation)
            ).apply(inst, Unbaked::new));

            @Override
            public void resolveDependencies(ResolvableModel.Resolver resolver) {
                resolver.markDependency(this.model);
            }

            @Override
            public ItemModel bake(ItemModel.BakingContext ctx, Matrix4fc parentTransform) {
                ModelBaker baker = ctx.blockModelBaker();
                ResolvedModel resolved = baker.getModel(this.model);
                TextureSlots texSlots = resolved.getTopTextureSlots();
                QuadCollection quads = resolved.bakeTopGeometry(texSlots, baker, BlockModelRotation.IDENTITY);
                ModelRenderProperties props = ModelRenderProperties.fromResolvedModel(baker, resolved, texSlots);
                Matrix4fc xform = Transformation.compose(parentTransform, this.transformation);
                return new RetexturedItemModel(quads, props, xform, this.slots, this.tintSlots, texSlots, this.allowTranslucent);
            }

            @Override
            public MapCodec<Unbaked> type() {
                return MAP_CODEC;
            }
        }
    }
}
