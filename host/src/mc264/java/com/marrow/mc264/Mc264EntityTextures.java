package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.EntityRenderStateAccess;
import com.marrow.hostcore.HostCallCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.Identifier;
import net.minecraft.util.ARGB;
import net.minecraft.world.entity.Entity;

/**
 * Client-only, per-mod-slot base texture and extra model-layer overrides for
 * {@link LivingEntityRenderer} ({@code Gpu.entity_texture_set} and {@code Gpu.entity_layers_set}).
 *
 * <p>Uses {@link EntityRenderStateAccess} (populated in {@code LivingEntityRenderer.extractRenderState})
 * to correlate extracted render states with {@code Entity.getId()} across Minecraft 26.4.1's
 * separated extract/submit phases with zero reflection, zero OpenGL, and a single
 * {@code volatile boolean} zero-allocation fast path on each hook when unused.
 *
 * <p>Entries are owned per {@code (modSlot, mcEntityId)} with last-writer-wins precedence across
 * slots (clearing or unloading the winning slot restores the previous slot's entry), matching
 * {@link Mc264HeldItemTint}.
 */
public final class Mc264EntityTextures {
    /** Fullbright packed lightmap coordinate used for emissive ({@code glow == true}) layers. */
    static final int FULLBRIGHT_LIGHT = 0x00F0_00F0;
    /** Vanilla {@code LivingEntityRenderer.submit} translucent-to-player tint ({@code 654311423}). */
    static final int TRANSLUCENT_TO_PLAYER_ARGB = 0x26FF_FFFF;

    /** Immutable resolved extra layer submitted on the entity's own {@link EntityModel}. */
    record LayerSpec(Identifier texture, int tintArgb, boolean glow) {}

    private record TexSnapshot(int[] ids, Identifier[] textures) {}
    private record LayerSnapshot(int[] ids, LayerSpec[][] layers) {}

    private static final TexSnapshot EMPTY_TEX = new TexSnapshot(new int[0], new Identifier[0]);
    private static final LayerSnapshot EMPTY_LAYERS = new LayerSnapshot(new int[0], new LayerSpec[0][]);

    private static final Object LOCK = new Object();
    /** {@code mcEntityId -> (modSlot -> resolved Identifier)}, insertion-ordered (last writer wins). */
    private static final HashMap<Integer, LinkedHashMap<Integer, Identifier>> TEX_BY_ENTITY = new HashMap<>();
    private static final HashMap<Integer, Integer> TEX_COUNT_BY_SLOT = new HashMap<>();
    private static int texTotalEntries;

    /** {@code mcEntityId -> (modSlot -> LayerSpec[])}, insertion-ordered (last writer wins). */
    private static final HashMap<Integer, LinkedHashMap<Integer, LayerSpec[]>> LAYERS_BY_ENTITY = new HashMap<>();
    private static final HashMap<Integer, Integer> LAYERS_COUNT_BY_SLOT = new HashMap<>();
    private static int layersTotalEntries;

    private static volatile TexSnapshot texSnapshot = EMPTY_TEX;
    private static volatile LayerSnapshot layerSnapshot = EMPTY_LAYERS;
    private static volatile boolean hasAnyTexture;
    private static volatile boolean hasAnyLayers;

    private Mc264EntityTextures() {}

    /** Converts packed {@code 0xRRGGBBAA} to Minecraft {@code 0xAARRGGBB}. */
    static int rgbaToArgb(int rgba) {
        return (rgba >>> 8) | (rgba << 24);
    }

    static boolean hasAny() {
        return hasAnyTexture || hasAnyLayers;
    }

    static boolean hasAnyTexture() {
        return hasAnyTexture;
    }

    static boolean hasAnyLayers() {
        return hasAnyLayers;
    }

    static int totalTextureEntries() {
        synchronized (LOCK) {
            return texTotalEntries;
        }
    }

    static int totalLayerEntries() {
        synchronized (LOCK) {
            return layersTotalEntries;
        }
    }

    /**
     * Validates a strict {@code ns:path} entity texture token (ASCII, {@code 1..=256} bytes,
     * lowercase Minecraft {@link Identifier} characters only, no {@code ..}, no empty or {@code .}
     * path segments, no control/NUL bytes) and resolves it to {@code ns:textures/<path>.png},
     * matching {@link Mc264ArmorLayers} (preserving an existing {@code textures/} prefix or
     * {@code .png} suffix without doubling).
     */
    static Identifier resolveTextureLocation(byte[] buf, int off, int len) {
        if (!isValidTextureIdBytes(buf, off, len)) {
            return null;
        }
        String raw = new String(buf, off, len, StandardCharsets.US_ASCII);
        return resolveValidatedTexture(raw);
    }

    static Identifier resolveTextureLocation(String raw) {
        if (raw == null || raw.isEmpty() || raw.length() > ClientVfxCodec.ENTITY_TEXTURE_MAX_BYTES) {
            return null;
        }
        byte[] bytes = raw.getBytes(StandardCharsets.UTF_8);
        return resolveTextureLocation(bytes, 0, bytes.length);
    }

    private static Identifier resolveValidatedTexture(String raw) {
        Identifier id = Identifier.tryParse(raw);
        if (id == null) {
            return null;
        }
        String path = id.getPath();
        if (!path.startsWith("textures/")) {
            path = "textures/" + path;
        }
        if (!path.endsWith(".png")) {
            path = path + ".png";
        }
        if ("textures/.png".equals(path) || path.endsWith("/.png")) {
            return null;
        }
        return Identifier.tryBuild(id.getNamespace(), path);
    }

    static boolean isValidTextureIdBytes(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 3 || len > ClientVfxCodec.ENTITY_TEXTURE_MAX_BYTES
            || off + len > buf.length) {
            return false;
        }
        int end = off + len;
        int colon = -1;
        for (int i = off; i < end; i++) {
            int b = buf[i] & 0xFF;
            if (b == ':') {
                if (colon >= 0 || i == off || i + 1 == end) {
                    return false;
                }
                colon = i;
            } else if (colon < 0) {
                if (!isNsByte(b)) {
                    return false;
                }
            } else {
                if (!isPathByte(b)) {
                    return false;
                }
            }
            if (b == '.' && i > off && (buf[i - 1] & 0xFF) == '.') {
                return false;
            }
        }
        if (colon < 0) {
            return false;
        }
        if (colon - off == 1 && (buf[off] & 0xFF) == '.') {
            return false;
        }
        int pStart = colon + 1;
        if ((buf[pStart] & 0xFF) == '/' || (buf[end - 1] & 0xFF) == '/') {
            return false;
        }
        int segStart = pStart;
        for (int i = pStart; i <= end; i++) {
            if (i == end || (buf[i] & 0xFF) == '/') {
                int segLen = i - segStart;
                if (segLen == 0) {
                    return false;
                }
                if (segLen == 1 && (buf[segStart] & 0xFF) == '.') {
                    return false;
                }
                segStart = i + 1;
            }
        }
        return true;
    }

    private static boolean isNsByte(int b) {
        return (b >= 'a' && b <= 'z') || (b >= '0' && b <= '9') || b == '_' || b == '-' || b == '.';
    }

    private static boolean isPathByte(int b) {
        return isNsByte(b) || b == '/';
    }

    /** Lock-free, zero-allocation lookup for an entity's winning base texture override, or {@code null}. */
    static Identifier lookupTexture(int mcEntityId) {
        if (!hasAnyTexture || mcEntityId == 0) {
            return null;
        }
        TexSnapshot s = texSnapshot;
        int idx = Arrays.binarySearch(s.ids, mcEntityId);
        return idx >= 0 ? s.textures[idx] : null;
    }

    /** Lock-free, zero-allocation lookup for an entity's winning extra layers, or {@code null}. */
    static LayerSpec[] lookupLayers(int mcEntityId) {
        if (!hasAnyLayers || mcEntityId == 0) {
            return null;
        }
        LayerSnapshot s = layerSnapshot;
        int idx = Arrays.binarySearch(s.ids, mcEntityId);
        return idx >= 0 ? s.layers[idx] : null;
    }

    /**
     * Redirect hook for {@code LivingEntityRenderer.getTextureLocation(LivingEntityRenderState)}
     * inside {@code LivingEntityRenderer.getRenderType}.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static Identifier resolveBaseTexture(LivingEntityRenderer renderer, LivingEntityRenderState state) {
        if (hasAnyTexture && state instanceof EntityRenderStateAccess acc) {
            Identifier override = lookupTexture(acc.marrow$entityId());
            if (override != null) {
                return override;
            }
        }
        return renderer.getTextureLocation(state);
    }

    /**
     * Hook immediately after {@code SubmitNodeCollector.submitModel} inside
     * {@code LivingEntityRenderer.submit}: submits any active extra layers in order on the same
     * {@link EntityModel} before vanilla {@code RenderLayer}s (such as armor) run.
     */
    @SuppressWarnings({"rawtypes", "unchecked"})
    public static void onAfterSubmitBody(
        LivingEntityRenderState state,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        EntityModel model
    ) {
        if (!hasAnyLayers || state == null || poseStack == null || collector == null || model == null) {
            return;
        }
        if (!(state instanceof EntityRenderStateAccess acc)) {
            return;
        }
        LayerSpec[] layers = lookupLayers(acc.marrow$entityId());
        if (layers == null || layers.length == 0) {
            return;
        }
        boolean invisible = state.isInvisible;
        boolean translucentToPlayer = invisible && !state.isInvisibleToPlayer;
        if (invisible && !translucentToPlayer) {
            return;
        }
        int overlay = LivingEntityRenderer.getOverlayCoords(state, 0.0f);
        for (int i = 0; i < layers.length; i++) {
            LayerSpec layer = layers[i];
            int argb = layer.tintArgb();
            if (translucentToPlayer) {
                argb = ARGB.multiply(argb, TRANSLUCENT_TO_PLAYER_ARGB);
            }
            int alpha = argb >>> 24;
            if (alpha == 0) {
                continue;
            }
            RenderType rt;
            int light;
            int layerOverlay;
            if (layer.glow()) {
                rt = RenderTypes.eyes(layer.texture());
                light = FULLBRIGHT_LIGHT;
                layerOverlay = OverlayTexture.NO_OVERLAY;
            } else {
                rt = (translucentToPlayer || alpha < 0xFF)
                    ? RenderTypes.entityTranslucent(layer.texture())
                    : RenderTypes.entityCutout(layer.texture());
                light = state.lightCoords;
                layerOverlay = overlay;
            }
            collector.order(1 + i).submitModel(
                model, state, poseStack, rt, light, layerOverlay, argb, null, state.outlineColor);
        }
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_ENTITY_TEXTURE_SET}. */
    static int syncEntityTextureSet(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        int hdr = ClientVfxCodec.ENTITY_TEXTURE_SET_SYNC_HDR_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 8);
        int texLen = HostCallCodec.getLe16(in, 12) & 0xFFFF;
        int reserved = HostCallCodec.getLe16(in, 14) & 0xFFFF;
        if (slot < 0 || reserved != 0 || texLen > ClientVfxCodec.ENTITY_TEXTURE_MAX_BYTES || inLen != hdr + texLen) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncEntityTextureSetUnchecked(ad, in, inLen, out, outCap);
    }

    /**
     * Thread-check-free handler for {@link ClientVfxCodec#SYNC_OP_ENTITY_TEXTURE_SET}.
     * Wire layout: {@code entity: u64, slot: u32, tex_len: u16, reserved: u16 (0), tex: u8[tex_len]}.
     */
    static int syncEntityTextureSetUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int hdr = ClientVfxCodec.ENTITY_TEXTURE_SET_SYNC_HDR_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 8);
        int texLen = HostCallCodec.getLe16(in, 12) & 0xFFFF;
        int reserved = HostCallCodec.getLe16(in, 14) & 0xFFFF;
        if (slot < 0 || reserved != 0 || texLen > ClientVfxCodec.ENTITY_TEXTURE_MAX_BYTES || inLen != hdr + texLen) {
            return -1;
        }
        Identifier resolved = null;
        if (texLen > 0) {
            resolved = resolveTextureLocation(in, hdr, texLen);
            if (resolved == null) {
                return -1;
            }
        }
        int mcId = resolveEntityId(ad, HostCallCodec.getLe64(in, 0));
        if (mcId == 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setTexture(slot, mcId, resolved) ? 1 : 0);
        return 1;
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_ENTITY_LAYERS_SET}. */
    static int syncEntityLayersSet(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        int hdr = ClientVfxCodec.ENTITY_LAYERS_SET_SYNC_HDR_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 8);
        int count = in[12] & 0xFF;
        if (slot < 0 || count > ClientVfxCodec.ENTITY_LAYERS_MAX
            || in[13] != 0 || in[14] != 0 || in[15] != 0) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncEntityLayersSetUnchecked(ad, in, inLen, out, outCap);
    }

    /**
     * Thread-check-free handler for {@link ClientVfxCodec#SYNC_OP_ENTITY_LAYERS_SET}.
     * Wire layout: {@code entity: u64, slot: u32, count: u8 (0..=4), reserved: u8[3] (0)}, followed
     * by {@code count} entries of {@code tint_rgba: u32, glow: u8 (0|1), reserved: u8 (0),
     * tex_len: u16 (1..=256), tex: u8[tex_len]}.
     */
    static int syncEntityLayersSetUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int hdr = ClientVfxCodec.ENTITY_LAYERS_SET_SYNC_HDR_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 8);
        int count = in[12] & 0xFF;
        if (slot < 0 || count > ClientVfxCodec.ENTITY_LAYERS_MAX
            || in[13] != 0 || in[14] != 0 || in[15] != 0) {
            return -1;
        }
        LayerSpec[] specs = count == 0 ? null : new LayerSpec[count];
        int pos = hdr;
        int entryHdr = ClientVfxCodec.ENTITY_LAYER_ENTRY_HDR_BYTES;
        for (int i = 0; i < count; i++) {
            if (pos + entryHdr > inLen) {
                return -1;
            }
            int tintRgba = HostCallCodec.getLe32(in, pos);
            int glowByte = in[pos + 4] & 0xFF;
            int resByte = in[pos + 5] & 0xFF;
            int texLen = HostCallCodec.getLe16(in, pos + 6) & 0xFFFF;
            pos += entryHdr;
            if (glowByte > 1 || resByte != 0 || texLen == 0
                || texLen > ClientVfxCodec.ENTITY_TEXTURE_MAX_BYTES || pos + texLen > inLen) {
                return -1;
            }
            Identifier tex = resolveTextureLocation(in, pos, texLen);
            if (tex == null) {
                return -1;
            }
            pos += texLen;
            specs[i] = new LayerSpec(tex, rgbaToArgb(tintRgba), glowByte == 1);
        }
        if (pos != inLen) {
            return -1;
        }
        int mcId = resolveEntityId(ad, HostCallCodec.getLe64(in, 0));
        if (mcId == 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setLayers(slot, mcId, specs) ? 1 : 0);
        return 1;
    }

    private static int resolveEntityId(Mc264Adapter ad, long bits) {
        if (bits == 0L) {
            return 0;
        }
        long gen = bits >>> 32;
        if (gen == 1L) {
            return (int) bits;
        }
        if (gen != 0L && ad != null) {
            Entity resolved = ad.resolveClientEntityForGlow(bits);
            if (resolved != null) {
                return resolved.getId();
            }
        }
        return 0;
    }

    static boolean setTexture(int slot, int mcEntityId, Identifier texture) {
        if (slot < 0 || mcEntityId == 0) {
            return false;
        }
        synchronized (LOCK) {
            Integer eKey = Integer.valueOf(mcEntityId);
            Integer sKey = Integer.valueOf(slot);
            LinkedHashMap<Integer, Identifier> owners = TEX_BY_ENTITY.get(eKey);
            if (texture == null) {
                if (owners != null && owners.remove(sKey) != null) {
                    if (owners.isEmpty()) {
                        TEX_BY_ENTITY.remove(eKey);
                    }
                    decSlotCount(TEX_COUNT_BY_SLOT, sKey);
                    texTotalEntries--;
                    rebuildTexLocked();
                }
                return true;
            }
            boolean exists = owners != null && owners.containsKey(sKey);
            if (!exists) {
                int slotCount = TEX_COUNT_BY_SLOT.getOrDefault(sKey, 0);
                if (slotCount >= ClientVfxCodec.ENTITY_TEXTURE_MAX_PER_SLOT
                    || texTotalEntries >= ClientVfxCodec.ENTITY_TEXTURE_MAX_GLOBAL) {
                    return false;
                }
                TEX_COUNT_BY_SLOT.put(sKey, slotCount + 1);
                texTotalEntries++;
            }
            if (owners == null) {
                owners = new LinkedHashMap<>();
                TEX_BY_ENTITY.put(eKey, owners);
            } else if (exists) {
                owners.remove(sKey);
            }
            owners.put(sKey, texture);
            rebuildTexLocked();
            return true;
        }
    }

    static boolean setLayers(int slot, int mcEntityId, LayerSpec[] layers) {
        if (slot < 0 || mcEntityId == 0) {
            return false;
        }
        if (layers != null && layers.length > ClientVfxCodec.ENTITY_LAYERS_MAX) {
            return false;
        }
        boolean clear = layers == null || layers.length == 0;
        synchronized (LOCK) {
            Integer eKey = Integer.valueOf(mcEntityId);
            Integer sKey = Integer.valueOf(slot);
            LinkedHashMap<Integer, LayerSpec[]> owners = LAYERS_BY_ENTITY.get(eKey);
            if (clear) {
                if (owners != null && owners.remove(sKey) != null) {
                    if (owners.isEmpty()) {
                        LAYERS_BY_ENTITY.remove(eKey);
                    }
                    decSlotCount(LAYERS_COUNT_BY_SLOT, sKey);
                    layersTotalEntries--;
                    rebuildLayersLocked();
                }
                return true;
            }
            boolean exists = owners != null && owners.containsKey(sKey);
            if (!exists) {
                int slotCount = LAYERS_COUNT_BY_SLOT.getOrDefault(sKey, 0);
                if (slotCount >= ClientVfxCodec.ENTITY_LAYERS_MAX_PER_SLOT
                    || layersTotalEntries >= ClientVfxCodec.ENTITY_LAYERS_MAX_GLOBAL) {
                    return false;
                }
                LAYERS_COUNT_BY_SLOT.put(sKey, slotCount + 1);
                layersTotalEntries++;
            }
            if (owners == null) {
                owners = new LinkedHashMap<>();
                LAYERS_BY_ENTITY.put(eKey, owners);
            } else if (exists) {
                owners.remove(sKey);
            }
            owners.put(sKey, layers);
            rebuildLayersLocked();
            return true;
        }
    }

    /** Clears all base texture and extra layer overrides owned by {@code slot}. */
    static void clearSlot(int slot) {
        if (!hasAnyTexture && !hasAnyLayers) {
            return;
        }
        synchronized (LOCK) {
            Integer sKey = Integer.valueOf(slot);
            if (TEX_COUNT_BY_SLOT.remove(sKey) != null) {
                int removed = removeSlotFromMap(TEX_BY_ENTITY, sKey);
                texTotalEntries -= removed;
                rebuildTexLocked();
            }
            if (LAYERS_COUNT_BY_SLOT.remove(sKey) != null) {
                int removed = removeSlotFromMap(LAYERS_BY_ENTITY, sKey);
                layersTotalEntries -= removed;
                rebuildLayersLocked();
            }
        }
    }

    /** Prunes a removed client entity from all slots' texture and layer overrides. */
    static void onEntityRemoved(int mcEntityId) {
        if ((!hasAnyTexture && !hasAnyLayers) || mcEntityId == 0) {
            return;
        }
        synchronized (LOCK) {
            Integer eKey = Integer.valueOf(mcEntityId);
            LinkedHashMap<Integer, Identifier> texOwners = TEX_BY_ENTITY.remove(eKey);
            if (texOwners != null) {
                for (Integer sKey : texOwners.keySet()) {
                    decSlotCount(TEX_COUNT_BY_SLOT, sKey);
                }
                texTotalEntries -= texOwners.size();
                rebuildTexLocked();
            }
            LinkedHashMap<Integer, LayerSpec[]> layOwners = LAYERS_BY_ENTITY.remove(eKey);
            if (layOwners != null) {
                for (Integer sKey : layOwners.keySet()) {
                    decSlotCount(LAYERS_COUNT_BY_SLOT, sKey);
                }
                layersTotalEntries -= layOwners.size();
                rebuildLayersLocked();
            }
        }
    }

    /** Clears all slots' base texture and extra layer overrides (world swap, disconnect, pack swap, shutdown). */
    static void reset() {
        if (!hasAnyTexture && !hasAnyLayers) {
            return;
        }
        synchronized (LOCK) {
            TEX_BY_ENTITY.clear();
            TEX_COUNT_BY_SLOT.clear();
            texTotalEntries = 0;
            texSnapshot = EMPTY_TEX;
            hasAnyTexture = false;

            LAYERS_BY_ENTITY.clear();
            LAYERS_COUNT_BY_SLOT.clear();
            layersTotalEntries = 0;
            layerSnapshot = EMPTY_LAYERS;
            hasAnyLayers = false;
        }
    }

    private static void decSlotCount(HashMap<Integer, Integer> counts, Integer sKey) {
        Integer cur = counts.get(sKey);
        if (cur == null || cur <= 1) {
            counts.remove(sKey);
        } else {
            counts.put(sKey, cur - 1);
        }
    }

    private static <V> int removeSlotFromMap(HashMap<Integer, LinkedHashMap<Integer, V>> map, Integer sKey) {
        int removed = 0;
        var it = map.entrySet().iterator();
        while (it.hasNext()) {
            LinkedHashMap<Integer, V> owners = it.next().getValue();
            if (owners.remove(sKey) != null) {
                removed++;
                if (owners.isEmpty()) {
                    it.remove();
                }
            }
        }
        return removed;
    }

    private static <V> V lastValue(LinkedHashMap<Integer, V> owners) {
        Map.Entry<Integer, V> last = owners.lastEntry();
        return last != null ? last.getValue() : null;
    }

    private static void rebuildTexLocked() {
        int n = TEX_BY_ENTITY.size();
        if (n == 0) {
            texSnapshot = EMPTY_TEX;
            hasAnyTexture = false;
            return;
        }
        int[] ids = new int[n];
        int i = 0;
        for (Integer k : TEX_BY_ENTITY.keySet()) {
            ids[i++] = k.intValue();
        }
        Arrays.sort(ids);
        Identifier[] vals = new Identifier[n];
        for (int j = 0; j < n; j++) {
            vals[j] = lastValue(TEX_BY_ENTITY.get(Integer.valueOf(ids[j])));
        }
        texSnapshot = new TexSnapshot(ids, vals);
        hasAnyTexture = true;
    }

    private static void rebuildLayersLocked() {
        int n = LAYERS_BY_ENTITY.size();
        if (n == 0) {
            layerSnapshot = EMPTY_LAYERS;
            hasAnyLayers = false;
            return;
        }
        int[] ids = new int[n];
        int i = 0;
        for (Integer k : LAYERS_BY_ENTITY.keySet()) {
            ids[i++] = k.intValue();
        }
        Arrays.sort(ids);
        LayerSpec[][] vals = new LayerSpec[n][];
        for (int j = 0; j < n; j++) {
            vals[j] = lastValue(LAYERS_BY_ENTITY.get(Integer.valueOf(ids[j])));
        }
        layerSnapshot = new LayerSnapshot(ids, vals);
        hasAnyLayers = true;
    }
}