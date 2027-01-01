package com.marrow.mc264;

import com.marrow.hostcore.EntityRenderStateAccess;
import com.marrow.hostcore.MountScreenAccess;
import com.marrow.hostcore.WearablesCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import com.marrow.hostcore.ScreenMetaCodec;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractMountInventoryScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.model.EntityModel;
import net.minecraft.client.model.HeadedModel;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.EntityModelSet;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.object.equipment.ElytraModel;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.entity.layers.CustomHeadLayer;
import net.minecraft.client.renderer.entity.layers.EquipmentLayerRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EquineRenderState;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.client.renderer.entity.state.WolfRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.client.resources.model.EquipmentClientInfo;
import net.minecraft.core.component.DataComponents;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.equipment.Equippable;

/**
 * Client-only retained 3D bone-attached worn-accessory renderer, cosmetic equipment override table,
 * {@code Ui.open_vanilla_screen} driver, and {@code Ui.menu_mount_entity} lookup for Minecraft
 * {@code 26.4.1}.
 *
 * <p>All render hooks take a single {@code volatile int == 0} fast-path branch when no mod has
 * registered attachments or cosmetic overrides. Listed in
 * {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}.
 */
public final class Mc264Wearables {
    private static final int FULL_BRIGHT = 0x00F0_00F0;
    private static volatile ItemDisplayContext[] displayContexts;

    private static ItemDisplayContext displayContext(int idx) {
        ItemDisplayContext[] arr = displayContexts;
        if (arr == null) {
            arr = ItemDisplayContext.values();
            displayContexts = arr;
        }
        return (idx >= 0 && idx < arr.length) ? arr[idx] : ItemDisplayContext.NONE;
    }

    record Attachment(
        int bone,
        int kind,
        int displayCtx,
        int flags,
        long itemHash,
        int metaId,
        float tx, float ty, float tz,
        float rx, float ry, float rz,
        float sx, float sy, float sz,
        int tintRgba,
        int ownerSlot,
        long meshGen
    ) {
        Attachment withTransform(
            float ntx, float nty, float ntz,
            float nrx, float nry, float nrz,
            float nsx, float nsy, float nsz
        ) {
            return new Attachment(bone, kind, displayCtx, flags, itemHash, metaId, ntx, nty, ntz, nrx, nry, nrz, nsx, nsy, nsz, tintRgba, ownerSlot, meshGen);
        }

        Attachment withMeshIdentity(int slot, long gen) {
            return new Attachment(bone, kind, displayCtx, flags, itemHash, metaId, tx, ty, tz, rx, ry, rz, sx, sy, sz, tintRgba, slot, gen);
        }
    }

    record EquipOverride(int ownerSlot, int mode, long itemHash, int metaId) {}

    private static final class EntityWearableState {
        final TreeMap<Integer, Attachment[]> byMod = new TreeMap<>();
        final EquipOverride[] overrides = new EquipOverride[WearablesCodec.EQUIP_SLOT_COUNT];
        volatile Attachment[] merged = new Attachment[0];
        volatile boolean hideCape;
        volatile boolean hasHideOuterLayer;
        volatile boolean hasOverrides;

        void rebuild() {
            List<Attachment> list = new ArrayList<>();
            boolean hc = false;
            boolean hol = false;
            for (Attachment[] arr : byMod.values()) {
                for (Attachment a : arr) {
                    list.add(a);
                    if ((a.flags & WearablesCodec.ATTACH_FLAG_HIDE_CAPE) != 0) {
                        hc = true;
                    }
                    if ((a.flags & WearablesCodec.ATTACH_FLAG_HIDE_OUTER_LAYER) != 0) {
                        hol = true;
                    }
                }
            }
            this.merged = list.toArray(new Attachment[0]);
            this.hideCape = hc;
            this.hasHideOuterLayer = hol;
            boolean ov = false;
            for (EquipOverride eo : overrides) {
                if (eo != null) {
                    ov = true;
                    break;
                }
            }
            this.hasOverrides = ov;
        }

        boolean isEmpty() {
            return merged.length == 0 && !hasOverrides;
        }
    }

    private static final ConcurrentHashMap<Integer, EntityWearableState> STATES = new ConcurrentHashMap<>();
    private static volatile int activeEntityCount;
    private static volatile Mc264Adapter boundAdapter;

    private static volatile ItemModelResolver cachedItemResolver;
    private static volatile EquipmentLayerRenderer cachedEquipRenderer;
    private static volatile EntityModelSet cachedModelSet;
    private static ElytraModel cachedElytraModel;
    private static ElytraModel cachedElytraBabyModel;
    private static EntityModelSet elytraModelOwner;

    private static volatile WeakReference<Screen> lastParentScreen = new WeakReference<>(null);

    private Mc264Wearables() {}

    static void bind(Mc264Adapter adapter) {
        boundAdapter = adapter;
    }

    static void reset() {
        Mc264EntityTraits.resetRemoteClient();
        Mc264HeldItemTint.reset();
        Mc264SlotTint.reset();
        STATES.clear();
        activeEntityCount = 0;
        synchronized (MESH_LOCK) {
            MESHES.clear();
            cachedMeshBytes = 0L;
        }
        fpOrigSleeveShown = true;
        lastParentScreen = new WeakReference<>(null);
    }

    static void captureParentScreen(Screen current) {
        if (current != null && !MarrowScreen.isInstance(current)) {
            lastParentScreen = new WeakReference<>(current);
        }
    }

    static void clearSlot(int modSlot) {
        Mc264HeldItemTint.clearSlot(modSlot);
        Mc264SlotTint.clearSlot(modSlot);
        clearWearablesOnly(modSlot);
        clearMeshesForSlot(modSlot);
    }

    private static void clearWearablesOnly(int modSlot) {
        if (activeEntityCount == 0) {
            return;
        }
        Integer key = Integer.valueOf(modSlot);
        for (Map.Entry<Integer, EntityWearableState> e : STATES.entrySet()) {
            EntityWearableState st = e.getValue();
            synchronized (st) {
                boolean changed = st.byMod.remove(key) != null;
                for (int i = 0; i < st.overrides.length; i++) {
                    EquipOverride eo = st.overrides[i];
                    if (eo != null && eo.ownerSlot == modSlot) {
                        st.overrides[i] = null;
                        changed = true;
                    }
                }
                if (changed) {
                    st.rebuild();
                    if (st.isEmpty()) {
                        STATES.remove(e.getKey(), st);
                    }
                }
            }
        }
        activeEntityCount = STATES.size();
    }

    static int activeEntityCount() {
        return activeEntityCount;
    }

    static int handleSyncCall(Mc264Adapter adapter, int op, byte[] in, int inLen, byte[] out, int outCap) {
        boundAdapter = adapter;
        return switch (op) {
            case WearablesCodec.SYNC_OP_ATTACHMENTS_SET -> opAttachmentsSet(in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_EQUIP_OVERRIDE -> opEquipOverride(in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_ATTACHMENTS_CLEAR -> opAttachmentsClear(in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_WEARABLES_CLEAR_SLOT -> {
                if (inLen != 4) yield -1;
                clearSlot(WearablesCodec.le32(in, 0));
                yield replyBool(out, outCap, true);
            }
            case WearablesCodec.SYNC_OP_MENU_MOUNT_ENTITY -> opMenuMountEntity(adapter, out, outCap);
            case WearablesCodec.SYNC_OP_HELD_ITEM_TINT_SET -> Mc264HeldItemTint.handleSyncSet(adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_SLOT_TINT_SET -> Mc264SlotTint.handleSyncSet(adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_HELD_ITEM_TEXTURE_SET -> Mc264HeldItemTint.handleSyncSetTexture(adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_FIRST_PERSON_ITEM_OFFSET -> Mc264HeldItemTint.handleSyncSetFirstPersonOffset(adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_FIRST_PERSON_ARM_OFFSET -> Mc264HeldItemTint.handleSyncSetFirstPersonArmOffset(adapter, in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_ATTACHMENTS_UPDATE_TRANSFORMS -> opAttachmentsUpdateTransforms(in, inLen, out, outCap);
            case WearablesCodec.SYNC_OP_WEARABLE_MESH_SYNC -> opWearableMeshSync(in, inLen, out, outCap);
            default -> -1;
        };
    }

    private static final int MAX_CACHED_MESHES = 512;
    private static final long MAX_CACHED_MESH_BYTES = 16L * 1024L * 1024L;

    /** Unpacked CPU snapshot of one mod-owned {@code Vertex32} mesh keyed by {@code (ownerSlot, meshId, gen)}. */
    static final class MeshSnapshot {
        final int ownerSlot;
        final int meshId;
        final long gen;
        final int flags;
        final int vertCount;
        final int byteSize;
        /** Interleaved {@code [px, py, pz, nx, ny, nz, u, v]} (8 floats per vertex). */
        final float[] verts;
        final int[] indices;
        volatile int texId;

        MeshSnapshot(int ownerSlot, int meshId, long gen, int texId, int flags, int vertCount, int byteSize, float[] verts, int[] indices) {
            this.ownerSlot = ownerSlot;
            this.meshId = meshId;
            this.gen = gen;
            this.texId = texId;
            this.flags = flags;
            this.vertCount = vertCount;
            this.byteSize = byteSize;
            this.verts = verts;
            this.indices = indices;
        }
    }

    private static final Object MESH_LOCK = new Object();
    private static final ConcurrentHashMap<Integer, MeshSnapshot> MESHES = new ConcurrentHashMap<>();
    private static long cachedMeshBytes;
    // Render-thread-only original `showSleeve` flag across `AvatarRenderer.submit{Right,Left}Hand`.
    private static boolean fpOrigSleeveShown = true;

    static int cachedMeshCountForTest() {
        return MESHES.size();
    }

    static boolean pushFirstPersonSleeveShown(boolean shown) {
        boolean prev = fpOrigSleeveShown;
        fpOrigSleeveShown = shown;
        return prev;
    }

    static void popFirstPersonSleeveShown(boolean prev) {
        fpOrigSleeveShown = prev;
    }

    static boolean currentFirstPersonSleeveShown() {
        return fpOrigSleeveShown;
    }

    static int rgbaToArgb(int rgba) {
        return ((rgba & 0xFF) << 24) | (rgba >>> 8);
    }

    /** Matches {@code mesh.oct_decode_snorm16} in {@code packages/engine/mesh/vertex32.blood}. */
    static float[] decodeOctSnorm16(short ox, short oy) {
        float ex = Math.max(-1.0f, Math.min(1.0f, ox / 32767.0f));
        float ey = Math.max(-1.0f, Math.min(1.0f, oy / 32767.0f));
        float vx = ex;
        float vy = ey;
        float vz = 1.0f - Math.abs(ex) - Math.abs(ey);
        if (vz < 0.0f) {
            float fx = (1.0f - Math.abs(vy)) * (vx >= 0.0f ? 1.0f : -1.0f);
            float fy = (1.0f - Math.abs(vx)) * (vy >= 0.0f ? 1.0f : -1.0f);
            vx = fx;
            vy = fy;
        }
        float lenSq = vx * vx + vy * vy + vz * vz;
        if (!(lenSq > 1.0e-8f) || !Float.isFinite(lenSq)) {
            return new float[] { 0.0f, 1.0f, 0.0f };
        }
        float inv = 1.0f / (float) Math.sqrt(lenSq);
        return new float[] { vx * inv, vy * inv, vz * inv };
    }

    private static int opWearableMeshSync(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 4 || in.length < inLen) return -1;
        int sub = in[0] & 0xFF;
        if (in[1] != 0 || in[2] != 0 || in[3] != 0) {
            return replyBool(out, outCap, false);
        }
        if (sub == WearablesCodec.WEARABLE_MESH_SUB_REMOVE) {
            if (inLen != WearablesCodec.WEARABLE_MESH_REMOVE_BYTES) return replyBool(out, outCap, false);
            int ownerSlot = WearablesCodec.le32(in, 4);
            int meshId = WearablesCodec.le32(in, 8);
            long gen = WearablesCodec.le64(in, 12);
            if (meshId == 0 || gen == 0L) return replyBool(out, outCap, false);
            synchronized (MESH_LOCK) {
                Integer key = Integer.valueOf(meshId);
                MeshSnapshot cur = MESHES.get(key);
                if (cur != null && cur.ownerSlot == ownerSlot && cur.gen == gen) {
                    MESHES.remove(key, cur);
                    cachedMeshBytes = Math.max(0L, cachedMeshBytes - cur.byteSize);
                }
            }
            return replyBool(out, outCap, true);
        }
        if (sub == WearablesCodec.WEARABLE_MESH_SUB_SET_TEX) {
            if (inLen != WearablesCodec.WEARABLE_MESH_SET_TEX_BYTES) return replyBool(out, outCap, false);
            int ownerSlot = WearablesCodec.le32(in, 4);
            int meshId = WearablesCodec.le32(in, 8);
            long gen = WearablesCodec.le64(in, 12);
            int texId = WearablesCodec.le32(in, 20);
            if (meshId == 0 || gen == 0L || texId < 0) return replyBool(out, outCap, false);
            MeshSnapshot cur = MESHES.get(Integer.valueOf(meshId));
            if (cur == null || cur.ownerSlot != ownerSlot || cur.gen != gen) {
                return replyBool(out, outCap, false);
            }
            cur.texId = texId;
            return replyBool(out, outCap, true);
        }
        if (sub != WearablesCodec.WEARABLE_MESH_SUB_UPSERT) {
            return replyBool(out, outCap, false);
        }
        if (inLen < WearablesCodec.WEARABLE_MESH_UPSERT_HDR_BYTES) return replyBool(out, outCap, false);
        int ownerSlot = WearablesCodec.le32(in, 4);
        int meshId = WearablesCodec.le32(in, 8);
        long gen = WearablesCodec.le64(in, 12);
        int texId = WearablesCodec.le32(in, 20);
        int flags = WearablesCodec.le32(in, 24);
        int vertCount = WearablesCodec.le32(in, 28);
        int indexCount = WearablesCodec.le32(in, 32);
        if (ownerSlot < 0 || meshId == 0 || gen == 0L || texId < 0
            || vertCount <= 0 || vertCount > WearablesCodec.ATTACH_MESH_MAX_VERTS
            || indexCount < 3 || (indexCount % 3) != 0 || indexCount > WearablesCodec.ATTACH_MESH_MAX_INDICES) {
            return replyBool(out, outCap, false);
        }
        int vertBytes = vertCount * 32;
        int idxBytes = indexCount * 4;
        int rawBytes = vertBytes + idxBytes;
        if (inLen != WearablesCodec.WEARABLE_MESH_UPSERT_HDR_BYTES + rawBytes) {
            return replyBool(out, outCap, false);
        }
        float[] verts = new float[vertCount * 8];
        int vBase = WearablesCodec.WEARABLE_MESH_UPSERT_HDR_BYTES;
        for (int i = 0; i < vertCount; i++) {
            int off = vBase + i * 32;
            float px = Float.intBitsToFloat(WearablesCodec.le32(in, off));
            float py = Float.intBitsToFloat(WearablesCodec.le32(in, off + 4));
            float pz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 8));
            if (!Float.isFinite(px) || !Float.isFinite(py) || !Float.isFinite(pz)) {
                return replyBool(out, outCap, false);
            }
            short ox = (short) ((in[off + 12] & 0xFF) | ((in[off + 13] & 0xFF) << 8));
            short oy = (short) ((in[off + 14] & 0xFF) | ((in[off + 15] & 0xFF) << 8));
            float[] n = decodeOctSnorm16(ox, oy);
            int uRaw = (in[off + 20] & 0xFF) | ((in[off + 21] & 0xFF) << 8);
            int vRaw = (in[off + 22] & 0xFF) | ((in[off + 23] & 0xFF) << 8);
            int dst = i * 8;
            verts[dst] = px;
            verts[dst + 1] = py;
            verts[dst + 2] = pz;
            verts[dst + 3] = n[0];
            verts[dst + 4] = n[1];
            verts[dst + 5] = n[2];
            verts[dst + 6] = uRaw * (1.0f / 65535.0f);
            verts[dst + 7] = vRaw * (1.0f / 65535.0f);
        }
        int[] indices = new int[indexCount];
        int iBase = vBase + vertBytes;
        for (int i = 0; i < indexCount; i++) {
            int idx = WearablesCodec.le32(in, iBase + i * 4);
            if (idx < 0 || idx >= vertCount) {
                return replyBool(out, outCap, false);
            }
            indices[i] = idx;
        }
        MeshSnapshot snap = new MeshSnapshot(ownerSlot, meshId, gen, texId, flags, vertCount, rawBytes, verts, indices);
        Integer key = Integer.valueOf(meshId);
        synchronized (MESH_LOCK) {
            MeshSnapshot prev = MESHES.get(key);
            long nextBytes = cachedMeshBytes - (prev != null ? prev.byteSize : 0L) + rawBytes;
            int nextCount = MESHES.size() + (prev != null ? 0 : 1);
            if (nextCount > MAX_CACHED_MESHES || nextBytes > MAX_CACHED_MESH_BYTES) {
                return replyBool(out, outCap, false);
            }
            MESHES.put(key, snap);
            cachedMeshBytes = Math.max(0L, nextBytes);
        }
        return replyBool(out, outCap, true);
    }

    private static void clearMeshesForSlot(int modSlot) {
        synchronized (MESH_LOCK) {
            MESHES.entrySet().removeIf(e -> {
                if (e.getValue().ownerSlot == modSlot) {
                    cachedMeshBytes = Math.max(0L, cachedMeshBytes - e.getValue().byteSize);
                    return true;
                }
                return false;
            });
        }
    }

    static MeshSnapshot resolveLiveMesh(Attachment a) {
        if (a == null || a.kind != WearablesCodec.ATTACH_KIND_MESH || a.metaId == 0 || a.meshGen == 0L) {
            return null;
        }
        MeshSnapshot snap = MESHES.get(Integer.valueOf(a.metaId));
        if (snap == null || snap.ownerSlot != a.ownerSlot || snap.gen != a.meshGen) {
            return null;
        }
        return snap;
    }

    static boolean hasLiveTexturedMesh(Attachment a) {
        MeshSnapshot snap = resolveLiveMesh(a);
        return snap != null && snap.texId > 0;
    }

    private static boolean isDrawableForHide(Mc264Adapter ad, Attachment a, boolean firstPerson) {
        if (a.kind == WearablesCodec.ATTACH_KIND_MESH) {
            MeshSnapshot snap = resolveLiveMesh(a);
            return snap != null && snap.texId > 0 && Mc264HeldCanvas.bindPooledTexture(snap.texId, false) != null;
        }
        if (a.kind == WearablesCodec.ATTACH_KIND_WINGS) {
            return !firstPerson;
        }
        return ad != null && !resolveStack(ad, a.itemHash, a.metaId).isEmpty();
    }

    /** Returns the outer-layer bitmask bit for {@code bone} ({@code 0} for {@code BONE_ROOT} or invalid). */
    static int outerLayerBitForBone(int bone) {
        return (bone >= WearablesCodec.BONE_HEAD && bone <= WearablesCodec.BONE_LEFT_LEG) ? (1 << bone) : 0;
    }

    static int vanillaOuterLayerMask(AvatarRenderState ars) {
        int m = 0;
        if (ars.showHat) m |= 1 << WearablesCodec.BONE_HEAD;
        if (ars.showJacket) m |= 1 << WearablesCodec.BONE_BODY;
        if (ars.showRightSleeve) m |= 1 << WearablesCodec.BONE_RIGHT_ARM;
        if (ars.showLeftSleeve) m |= 1 << WearablesCodec.BONE_LEFT_ARM;
        if (ars.showRightPants) m |= 1 << WearablesCodec.BONE_RIGHT_LEG;
        if (ars.showLeftPants) m |= 1 << WearablesCodec.BONE_LEFT_LEG;
        return m;
    }

    static boolean isVanillaOuterLayerShown(AvatarRenderState ars, int bone) {
        return switch (bone) {
            case WearablesCodec.BONE_HEAD -> ars.showHat;
            case WearablesCodec.BONE_BODY -> ars.showJacket;
            case WearablesCodec.BONE_RIGHT_ARM -> ars.showRightSleeve;
            case WearablesCodec.BONE_LEFT_ARM -> ars.showLeftSleeve;
            case WearablesCodec.BONE_RIGHT_LEG -> ars.showRightPants;
            case WearablesCodec.BONE_LEFT_LEG -> ars.showLeftPants;
            default -> true;
        };
    }

    /**
     * Computes which vanilla outer-layer bone bits to suppress for a single draw.
     * Never flips a player-disabled layer on, and returns {@code 0} when invisible or spectating.
     */
    static int computeOuterLayerHideMask(
        Attachment[] list,
        boolean isSlim,
        boolean isInvisible,
        boolean isSpectator,
        boolean firstPerson,
        int vanillaShownMask,
        java.util.function.Predicate<Attachment> drawable
    ) {
        if (list == null || list.length == 0 || isInvisible || isSpectator || vanillaShownMask == 0) {
            return 0;
        }
        int hide = 0;
        for (int i = 0; i < list.length; i++) {
            Attachment a = list[i];
            if ((a.flags & WearablesCodec.ATTACH_FLAG_HIDE_OUTER_LAYER) == 0) continue;
            if (firstPerson && (a.flags & WearablesCodec.ATTACH_FLAG_FIRST_PERSON_ARM) == 0) continue;
            if ((a.tintRgba & 0xFF) == 0 || !matchesSkinModel(a.flags, isSlim)) continue;
            int bit = outerLayerBitForBone(a.bone);
            if (bit == 0 || (vanillaShownMask & bit) == 0 || (hide & bit) != 0) continue;
            if (drawable.test(a)) {
                hide |= bit;
            }
        }
        return hide;
    }

    /**
     * Called from {@link Mc264EntityPose#onAfterPrepareModel} right after {@code Model.setupAnim}
     * and before {@code Model.renderToBuffer}. Hides matching {@link PlayerModel} outer-layer parts
     * without mutating the (possibly shared/reused) {@link AvatarRenderState}.
     */
    static void onAfterPrepareModel(net.minecraft.client.renderer.feature.ModelFeatureRenderer.Submit<?> submit) {
        if (activeEntityCount == 0 || submit == null) {
            return;
        }
        if (!(submit.model() instanceof PlayerModel pm)
            || !(submit.state() instanceof AvatarRenderState ars)
            || !(ars instanceof EntityRenderStateAccess acc)) {
            return;
        }
        EntityWearableState st = STATES.get(Integer.valueOf(acc.marrow$entityId()));
        if (st == null || !st.hasHideOuterLayer) {
            return;
        }
        boolean isSlim = ars.skin != null && ars.skin.model() == PlayerModelType.SLIM;
        Mc264Adapter ad = boundAdapter;
        int hide = computeOuterLayerHideMask(
            st.merged, isSlim, ars.isInvisible, ars.isSpectator, false,
            vanillaOuterLayerMask(ars), a -> isDrawableForHide(ad, a, false));
        if (hide == 0) {
            return;
        }
        if ((hide & (1 << WearablesCodec.BONE_HEAD)) != 0 && pm.hat != null) pm.hat.visible = false;
        if ((hide & (1 << WearablesCodec.BONE_BODY)) != 0 && pm.jacket != null) pm.jacket.visible = false;
        if ((hide & (1 << WearablesCodec.BONE_RIGHT_ARM)) != 0 && pm.rightSleeve != null) pm.rightSleeve.visible = false;
        if ((hide & (1 << WearablesCodec.BONE_LEFT_ARM)) != 0 && pm.leftSleeve != null) pm.leftSleeve.visible = false;
        if ((hide & (1 << WearablesCodec.BONE_RIGHT_LEG)) != 0 && pm.rightPants != null) pm.rightPants.visible = false;
        if ((hide & (1 << WearablesCodec.BONE_LEFT_LEG)) != 0 && pm.leftPants != null) pm.leftPants.visible = false;
    }

    /** Returns {@code true} when a drawable first-person replacement hides {@code armBone}'s vanilla sleeve. */
    static boolean shouldHideFirstPersonSleeve(int armBone) {
        if (activeEntityCount == 0) {
            return false;
        }
        Minecraft mc = Minecraft.getInstance();
        Mc264Adapter ad = boundAdapter;
        if (mc == null || mc.player == null || ad == null || mc.player.isInvisible()) {
            return false;
        }
        EntityWearableState st = STATES.get(Integer.valueOf(mc.player.getId()));
        if (st == null || !st.hasHideOuterLayer) {
            return false;
        }
        int bit = outerLayerBitForBone(armBone);
        if (bit == 0) {
            return false;
        }
        boolean isSlim = mc.player.getSkin() != null && mc.player.getSkin().model() == PlayerModelType.SLIM;
        return computeOuterLayerHideMask(
            st.merged, isSlim, false, mc.player.isSpectator(), true, bit,
            a -> isDrawableForHide(ad, a, true)) != 0;
    }

    private static void submitMeshAttachment(
        Attachment a,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int baseLight,
        int overlay
    ) {
        MeshSnapshot snap = resolveLiveMesh(a);
        if (snap == null || snap.texId <= 0) {
            return;
        }
        Identifier tex = Mc264HeldCanvas.bindPooledTexture(snap.texId, false);
        if (tex == null) {
            return;
        }
        boolean translucent = (a.tintRgba & 0xFF) < 255;
        boolean mirrored = (a.sx * a.sy * a.sz) < 0.0f;
        net.minecraft.client.renderer.rendertype.RenderType rt;
        if (translucent) {
            rt = mirrored
                ? net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucent(tex)
                : net.minecraft.client.renderer.rendertype.RenderTypes.entityTranslucentCull(tex);
        } else {
            rt = mirrored
                ? net.minecraft.client.renderer.rendertype.RenderTypes.entityCutout(tex)
                : net.minecraft.client.renderer.rendertype.RenderTypes.entityCutoutCull(tex);
        }
        int argb = rgbaToArgb(a.tintRgba);
        int light = (a.flags & WearablesCodec.ATTACH_FLAG_FULLBRIGHT) != 0 ? FULL_BRIGHT : baseLight;
        collector.submitCustomGeometry(poseStack, rt, (pose, vc) -> emitMeshQuads(snap, pose, vc, argb, light, overlay));
    }

    private static void emitMeshQuads(
        MeshSnapshot snap,
        PoseStack.Pose pose,
        com.mojang.blaze3d.vertex.VertexConsumer vc,
        int argb,
        int light,
        int overlay
    ) {
        float[] v = snap.verts;
        int[] idx = snap.indices;
        int n = idx.length;
        int i = 0;
        while (i + 2 < n) {
            int i0 = idx[i];
            int i1 = idx[i + 1];
            int i2 = idx[i + 2];
            int i3;
            if (i + 5 < n && idx[i + 3] == i0 && idx[i + 4] == i2) {
                // Coalesce Vertex32Builder's (0, 1, 2, 0, 2, 3) triangle pair into one true quad.
                i3 = idx[i + 5];
                i += 6;
            } else {
                i3 = i2;
                i += 3;
            }
            emitMeshVertex(v, i0, pose, vc, argb, light, overlay);
            emitMeshVertex(v, i1, pose, vc, argb, light, overlay);
            emitMeshVertex(v, i2, pose, vc, argb, light, overlay);
            emitMeshVertex(v, i3, pose, vc, argb, light, overlay);
        }
    }

    private static void emitMeshVertex(
        float[] v,
        int vi,
        PoseStack.Pose pose,
        com.mojang.blaze3d.vertex.VertexConsumer vc,
        int argb,
        int light,
        int overlay
    ) {
        int o = vi * 8;
        vc.addVertex(pose, v[o], v[o + 1], v[o + 2])
            .setColor(argb)
            .setUv(v[o + 6], v[o + 7])
            .setOverlay(overlay)
            .setLight(light)
            .setNormal(pose, v[o + 3], v[o + 4], v[o + 5]);
    }
    private static int replyBool(byte[] out, int outCap, boolean ok) {
        if (outCap < 1) return -1;
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    static boolean isValidTransform(
        float tx, float ty, float tz,
        float rx, float ry, float rz,
        float sx, float sy, float sz
    ) {
        return Float.isFinite(tx) && Float.isFinite(ty) && Float.isFinite(tz)
            && Float.isFinite(rx) && Float.isFinite(ry) && Float.isFinite(rz)
            && Float.isFinite(sx) && Float.isFinite(sy) && Float.isFinite(sz)
            && Math.abs(sx) <= 16.0f && Math.abs(sy) <= 16.0f && Math.abs(sz) <= 16.0f
            && Math.abs(tx) <= 16.0f && Math.abs(ty) <= 16.0f && Math.abs(tz) <= 16.0f;
    }

    static Attachment decodeAttachment(byte[] in, int off) {
        int bone = in[off] & 0xFF;
        int kind = in[off + 1] & 0xFF;
        int dctx = in[off + 2] & 0xFF;
        int flags = in[off + 3] & 0xFF;
        if (bone > WearablesCodec.BONE_MAX
            || (kind != WearablesCodec.ATTACH_KIND_ITEM
                && kind != WearablesCodec.ATTACH_KIND_WINGS
                && kind != WearablesCodec.ATTACH_KIND_HEAD_BANNER
                && kind != WearablesCodec.ATTACH_KIND_MESH)
            || dctx > WearablesCodec.DISPLAY_CTX_MAX
            || (flags & ~WearablesCodec.ATTACH_FLAG_MASK) != 0) {
            return null;
        }
        int metaId = WearablesCodec.le32(in, off + 4);
        long itemHash = WearablesCodec.le64(in, off + 8);
        if (kind == WearablesCodec.ATTACH_KIND_MESH
            && (metaId == 0 || itemHash != 0L || dctx != WearablesCodec.DISPLAY_CTX_NONE)) {
            return null;
        }
        float tx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 16));
        float ty = Float.intBitsToFloat(WearablesCodec.le32(in, off + 20));
        float tz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 24));
        float rx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 28));
        float ry = Float.intBitsToFloat(WearablesCodec.le32(in, off + 32));
        float rz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 36));
        float sx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 40));
        float sy = Float.intBitsToFloat(WearablesCodec.le32(in, off + 44));
        float sz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 48));
        int tint = WearablesCodec.le32(in, off + 52);
        if (!isValidTransform(tx, ty, tz, rx, ry, rz, sx, sy, sz)) {
            return null;
        }
        return new Attachment(bone, kind, dctx, flags, itemHash, metaId, tx, ty, tz, rx, ry, rz, sx, sy, sz, tint, 0, 0L);
    }

    private static int opAttachmentsSet(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen < 16) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int count = WearablesCodec.le32(in, 12);
        if (entityBits == 0L || count < 0 || count > WearablesCodec.MAX_ATTACHMENTS_PER_ENTITY_MOD
            || inLen != 16 + count * WearablesCodec.ATTACHMENT_BYTES) {
            return replyBool(out, outCap, false);
        }
        int eid = (int) entityBits;
        if (count == 0) {
            removeModAttachments(eid, modSlot);
            return replyBool(out, outCap, true);
        }
        Attachment[] arr = new Attachment[count];
        for (int i = 0; i < count; i++) {
            Attachment a = decodeAttachment(in, 16 + i * WearablesCodec.ATTACHMENT_BYTES);
            if (a == null) {
                return replyBool(out, outCap, false);
            }
            if (a.kind == WearablesCodec.ATTACH_KIND_MESH) {
                MeshSnapshot snap = MESHES.get(Integer.valueOf(a.metaId));
                if (snap == null || snap.ownerSlot != modSlot) {
                    return replyBool(out, outCap, false);
                }
                a = a.withMeshIdentity(modSlot, snap.gen);
            }
            arr[i] = a;
        }
        Integer eKey = Integer.valueOf(eid);
        if (!STATES.containsKey(eKey) && STATES.size() >= WearablesCodec.MAX_TRACKED_ENTITIES) {
            return replyBool(out, outCap, false);
        }
        EntityWearableState st = STATES.computeIfAbsent(eKey, k -> new EntityWearableState());
        synchronized (st) {
            st.byMod.put(Integer.valueOf(modSlot), arr);
            st.rebuild();
        }
        activeEntityCount = STATES.size();
        return replyBool(out, outCap, true);
    }

    static Attachment[] mergedSnapshotForTest(int eid) {
        EntityWearableState st = STATES.get(Integer.valueOf(eid));
        return st != null ? st.merged : null;
    }

    static Attachment[] modSnapshotForTest(int eid, int modSlot) {
        EntityWearableState st = STATES.get(Integer.valueOf(eid));
        if (st == null) return null;
        synchronized (st) {
            return st.byMod.get(Integer.valueOf(modSlot));
        }
    }

    private static int opAttachmentsUpdateTransforms(byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen < 16 || in.length < inLen) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int count = WearablesCodec.le32(in, 12);
        if (entityBits == 0L || (int) entityBits == 0
            || count <= 0 || count > WearablesCodec.MAX_ATTACHMENTS_PER_ENTITY_MOD
            || inLen != 16 + count * WearablesCodec.ATTACHMENT_TRANSFORM_BYTES) {
            return replyBool(out, outCap, false);
        }
        int eid = (int) entityBits;
        EntityWearableState st = STATES.get(Integer.valueOf(eid));
        if (st == null) {
            return replyBool(out, outCap, false);
        }
        Integer slotKey = Integer.valueOf(modSlot);
        synchronized (st) {
            Attachment[] cur = st.byMod.get(slotKey);
            if (cur == null || cur.length == 0 || count > cur.length) {
                return replyBool(out, outCap, false);
            }
            // Pass 1: validate the entire batch before mutating or allocating.
            int seen = 0;
            for (int i = 0; i < count; i++) {
                int off = 16 + i * WearablesCodec.ATTACHMENT_TRANSFORM_BYTES;
                int idx = WearablesCodec.le32(in, off);
                if (idx < 0 || idx >= cur.length) {
                    return replyBool(out, outCap, false);
                }
                int bit = 1 << idx;
                if ((seen & bit) != 0) {
                    return replyBool(out, outCap, false);
                }
                seen |= bit;
                float tx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 4));
                float ty = Float.intBitsToFloat(WearablesCodec.le32(in, off + 8));
                float tz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 12));
                float rx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 16));
                float ry = Float.intBitsToFloat(WearablesCodec.le32(in, off + 20));
                float rz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 24));
                float sx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 28));
                float sy = Float.intBitsToFloat(WearablesCodec.le32(in, off + 32));
                float sz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 36));
                if (!isValidTransform(tx, ty, tz, rx, ry, rz, sx, sy, sz)) {
                    return replyBool(out, outCap, false);
                }
            }
            // Pass 2: copy-on-write update reusing all unchanged Attachment instances and other mods' slices.
            int baseOff = 0;
            for (Map.Entry<Integer, Attachment[]> e : st.byMod.entrySet()) {
                if (e.getKey().intValue() >= modSlot) {
                    break;
                }
                baseOff += e.getValue().length;
            }
            Attachment[] next = cur.clone();
            Attachment[] nextMerged = st.merged.clone();
            for (int i = 0; i < count; i++) {
                int off = 16 + i * WearablesCodec.ATTACHMENT_TRANSFORM_BYTES;
                int idx = WearablesCodec.le32(in, off);
                float tx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 4));
                float ty = Float.intBitsToFloat(WearablesCodec.le32(in, off + 8));
                float tz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 12));
                float rx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 16));
                float ry = Float.intBitsToFloat(WearablesCodec.le32(in, off + 20));
                float rz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 24));
                float sx = Float.intBitsToFloat(WearablesCodec.le32(in, off + 28));
                float sy = Float.intBitsToFloat(WearablesCodec.le32(in, off + 32));
                float sz = Float.intBitsToFloat(WearablesCodec.le32(in, off + 36));
                Attachment updated = cur[idx].withTransform(tx, ty, tz, rx, ry, rz, sx, sy, sz);
                next[idx] = updated;
                nextMerged[baseOff + idx] = updated;
            }
            st.byMod.put(slotKey, next);
            st.merged = nextMerged;
        }
        return replyBool(out, outCap, true);
    }
    private static void removeModAttachments(int eid, int modSlot) {
        Integer eKey = Integer.valueOf(eid);
        EntityWearableState st = STATES.get(eKey);
        if (st == null) return;
        synchronized (st) {
            if (st.byMod.remove(Integer.valueOf(modSlot)) != null) {
                st.rebuild();
                if (st.isEmpty()) {
                    STATES.remove(eKey, st);
                }
            }
        }
        activeEntityCount = STATES.size();
    }

    private static int opEquipOverride(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 28) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int eqSlot = in[12] & 0xFF;
        int mode = in[13] & 0xFF;
        long itemHash = WearablesCodec.le64(in, 16);
        int metaId = WearablesCodec.le32(in, 24);
        if (entityBits == 0L || eqSlot < WearablesCodec.EQUIP_SLOT_FEET || eqSlot >= WearablesCodec.EQUIP_SLOT_COUNT
            || mode > WearablesCodec.EQUIP_OVERRIDE_REPLACE) {
            return replyBool(out, outCap, false);
        }
        Integer eKey = Integer.valueOf((int) entityBits);
        if (mode == WearablesCodec.EQUIP_OVERRIDE_CLEAR) {
            EntityWearableState st = STATES.get(eKey);
            if (st != null) {
                synchronized (st) {
                    EquipOverride cur = st.overrides[eqSlot];
                    if (cur != null && cur.ownerSlot == modSlot) {
                        st.overrides[eqSlot] = null;
                        st.rebuild();
                        if (st.isEmpty()) STATES.remove(eKey, st);
                    }
                }
                activeEntityCount = STATES.size();
            }
            return replyBool(out, outCap, true);
        }
        if (!STATES.containsKey(eKey) && STATES.size() >= WearablesCodec.MAX_TRACKED_ENTITIES) {
            return replyBool(out, outCap, false);
        }
        EntityWearableState st = STATES.computeIfAbsent(eKey, k -> new EntityWearableState());
        synchronized (st) {
            st.overrides[eqSlot] = new EquipOverride(modSlot, mode, itemHash, metaId);
            st.rebuild();
        }
        activeEntityCount = STATES.size();
        return replyBool(out, outCap, true);
    }

    private static int opAttachmentsClear(byte[] in, int inLen, byte[] out, int outCap) {
        if (inLen != 12) return -1;
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        if (entityBits == 0L) {
            clearWearablesOnly(modSlot);
        } else {
            Integer eKey = Integer.valueOf((int) entityBits);
            EntityWearableState st = STATES.get(eKey);
            if (st != null) {
                synchronized (st) {
                    st.byMod.remove(Integer.valueOf(modSlot));
                    for (int i = 0; i < st.overrides.length; i++) {
                        if (st.overrides[i] != null && st.overrides[i].ownerSlot == modSlot) {
                            st.overrides[i] = null;
                        }
                    }
                    st.rebuild();
                    if (st.isEmpty()) STATES.remove(eKey, st);
                }
                activeEntityCount = STATES.size();
            }
        }
        return replyBool(out, outCap, true);
    }

    private static int opMenuMountEntity(Mc264Adapter adapter, byte[] out, int outCap) {
        if (outCap < 9) return -1;
        out[0] = 0;
        WearablesCodec.putLe64(out, 1, 0L);
        Minecraft mc = adapter != null ? adapter.clientInstance() : Minecraft.getInstance();
        if (mc != null && mc.gui != null && mc.gui.screen() instanceof AbstractMountInventoryScreen<?> ams
            && ams instanceof MountScreenAccess acc
            && acc.marrow$mount() instanceof LivingEntity mount) {
            out[0] = 1;
            WearablesCodec.putLe64(out, 1, Mc264Adapter.liveEntityId(mount.getId()));
        }
        return 9;
    }

    /** Opens an inventory or parent-return vanilla screen for {@code Ui.open_vanilla_screen}, replacing any active {@link MarrowScreen}. */
    static void openReplacingVanillaScreen(Minecraft mc, Mc264Adapter adapter, int kind) {
        if (mc == null || mc.gui == null) {
            return;
        }
        if (kind == ScreenMetaCodec.VANILLA_RETURN_PARENT) {
            Screen fallback = lastParentScreen.get();
            lastParentScreen = new WeakReference<>(null);
            if (MarrowScreen.isInstance(mc.gui.screen())) {
                if (!MarrowScreen.close(mc) && fallback != null && !MarrowScreen.isInstance(fallback)) {
                    mc.gui.setScreen(fallback);
                }
                if (adapter != null) adapter.syncScreenOpenFlag(mc);
            }
            return;
        }
        LocalPlayer player = mc.player;
        if (player == null) {
            return;
        }
        Screen target;
        if (kind == ScreenMetaCodec.VANILLA_CREATIVE_OR_INVENTORY
            && player.hasInfiniteMaterials() && player.connection != null) {
            target = new CreativeModeInventoryScreen(
                player,
                player.connection.enabledFeatures(),
                Boolean.TRUE.equals(mc.options.operatorItemsTab().get())
            );
        } else {
            target = new InventoryScreen(player);
        }
        lastParentScreen = new WeakReference<>(null);
        mc.gui.setScreen(target);
        if (adapter != null) adapter.syncScreenOpenFlag(mc);
    }

    // -----------------------------------------------------------------------
    // ClassFileHooker callbacks (all zero-tax when activeEntityCount == 0)
    // -----------------------------------------------------------------------

    /** Tail hook on {@code LivingEntityRenderer.<init>}: captures shared client render helpers. */
    public static void onLivingRendererInit(EntityRendererProvider.Context ctx) {
        if (ctx == null) return;
        cachedItemResolver = ctx.getItemModelResolver();
        cachedEquipRenderer = ctx.getEquipmentRenderer();
        cachedModelSet = ctx.getModelSet();
    }

    /** Head hook on {@code LivingEntityRenderer.submit}: applies cosmetic equipment overrides & cape hide. */
    public static void onBeforeLivingSubmit(LivingEntityRenderState state) {
        if (activeEntityCount == 0 || !(state instanceof EntityRenderStateAccess acc)) {
            return;
        }
        EntityWearableState st = STATES.get(Integer.valueOf(acc.marrow$entityId()));
        if (st == null) {
            return;
        }
        if (st.hideCape && state instanceof AvatarRenderState ars) {
            ars.showCape = false;
        }
        if (!st.hasOverrides) {
            return;
        }
        Mc264Adapter ad = boundAdapter;
        if (state instanceof HumanoidRenderState hrs) {
            applyHumanoidOverride(ad, st.overrides[WearablesCodec.EQUIP_SLOT_FEET], hrs, WearablesCodec.EQUIP_SLOT_FEET);
            applyHumanoidOverride(ad, st.overrides[WearablesCodec.EQUIP_SLOT_LEGS], hrs, WearablesCodec.EQUIP_SLOT_LEGS);
            applyHumanoidOverride(ad, st.overrides[WearablesCodec.EQUIP_SLOT_CHEST], hrs, WearablesCodec.EQUIP_SLOT_CHEST);
            EquipOverride headOv = st.overrides[WearablesCodec.EQUIP_SLOT_HEAD];
            if (headOv != null) {
                ItemStack rep = resolveOverrideStack(ad, headOv);
                hrs.headEquipment = rep;
                state.wornHeadType = null;
                state.wornHeadProfile = null;
                state.headItem.clear();
                if (!rep.isEmpty() && cachedItemResolver != null) {
                    Equippable eq = rep.get(DataComponents.EQUIPPABLE);
                    if (eq == null || eq.assetId().isEmpty()) {
                        Minecraft mc = Minecraft.getInstance();
                        cachedItemResolver.updateForTopItem(
                            state.headItem, rep, ItemDisplayContext.HEAD,
                            mc != null ? mc.level : null, null, acc.marrow$entityId());
                    }
                }
            }
        }
        if (state instanceof EquineRenderState ers) {
            EquipOverride bodyOv = st.overrides[WearablesCodec.EQUIP_SLOT_BODY];
            if (bodyOv != null) ers.bodyArmorItem = resolveOverrideStack(ad, bodyOv);
            EquipOverride sadOv = st.overrides[WearablesCodec.EQUIP_SLOT_SADDLE];
            if (sadOv != null) ers.saddle = resolveOverrideStack(ad, sadOv);
        } else if (state instanceof WolfRenderState wrs) {
            EquipOverride bodyOv = st.overrides[WearablesCodec.EQUIP_SLOT_BODY];
            if (bodyOv != null) wrs.bodyArmorItem = resolveOverrideStack(ad, bodyOv);
        }
    }

    private static void applyHumanoidOverride(Mc264Adapter ad, EquipOverride ov, HumanoidRenderState hrs, int slot) {
        if (ov == null) return;
        ItemStack rep = resolveOverrideStack(ad, ov);
        switch (slot) {
            case WearablesCodec.EQUIP_SLOT_FEET -> hrs.feetEquipment = rep;
            case WearablesCodec.EQUIP_SLOT_LEGS -> hrs.legsEquipment = rep;
            case WearablesCodec.EQUIP_SLOT_CHEST -> hrs.chestEquipment = rep;
            default -> {}
        }
    }

    private static ItemStack resolveOverrideStack(Mc264Adapter ad, EquipOverride ov) {
        if (ov.mode == WearablesCodec.EQUIP_OVERRIDE_HIDE || ov.itemHash == 0L || ad == null) {
            return ItemStack.EMPTY;
        }
        return resolveStack(ad, ov.itemHash, ov.metaId);
    }

    private static ItemStack resolveStack(Mc264Adapter ad, long itemHash, int metaId) {
        if (ad == null || itemHash == 0L) return ItemStack.EMPTY;
        Item item = ad.resolveItemByHash(itemHash);
        if (item == null || item == Items.AIR) return ItemStack.EMPTY;
        ItemStack stack = ad.buildItemStack(item, itemHash, 1, metaId, "WEARABLE_META");
        return stack != null ? stack : new ItemStack(item);
    }

    /**
     * Hook immediately before {@code PoseStack.popPose()} in {@code LivingEntityRenderer.submit}:
     * renders retained bone-attached 3D accessories inside the entity's transformed model space.
     */
    @SuppressWarnings({ "rawtypes", "unchecked" })
    public static void onSubmitLivingAttachments(
        LivingEntityRenderState state,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        EntityModel model,
        List<?> layers
    ) {
        if (activeEntityCount == 0 || !(state instanceof EntityRenderStateAccess acc)) {
            return;
        }
        if (state instanceof AvatarRenderState ars && ars.isSpectator) {
            return;
        }
        int eid = acc.marrow$entityId();
        EntityWearableState st = STATES.get(Integer.valueOf(eid));
        if (st == null) return;
        Attachment[] list = st.merged;
        if (list.length == 0) return;
        Mc264Adapter ad = boundAdapter;
        ItemModelResolver resolver = cachedItemResolver;
        Minecraft mc = Minecraft.getInstance();
        if (ad == null || mc == null) return;
        if (resolver == null) {
            resolver = mc.getItemModelResolver();
            cachedItemResolver = resolver;
        }
        if (model != null && layers != null && layers.isEmpty()) {
            model.setupAnim(state);
        }
        // Non-player humanoid mobs (zombies, skeletons) have no AvatarRenderState skin model and use wide arms.
        boolean isSlim = state instanceof AvatarRenderState ars
            && ars.skin != null
            && ars.skin.model() == PlayerModelType.SLIM;
        for (int i = 0; i < list.length; i++) {
            Attachment a = list[i];
            if ((a.tintRgba & 0xFF) == 0 || !matchesSkinModel(a.flags, isSlim)) continue;
            if ((a.flags & WearablesCodec.ATTACH_FLAG_HIDE_OUTER_LAYER) != 0) {
                if (state.isInvisible) continue;
                if (state instanceof AvatarRenderState ars && !isVanillaOuterLayerShown(ars, a.bone)) continue;
            }
            int light = computeLight(state.lightCoords, a.flags, a.tintRgba);
            poseStack.pushPose();
            try {
                applyBoneTransform(poseStack, model, a.bone);
                applyLocalTransform(poseStack, a);
                submitAttachment(ad, mc, resolver, state, eid, a, poseStack, collector, light);
            } finally {
                poseStack.popPose();
            }
        }
    }

    /** Tail hook on {@code AvatarRenderer.submitHand}: renders first-person arm accessories. */
    public static void onSubmitFirstPersonHand(
        AvatarRenderer<?> renderer,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int packedLight,
        ModelPart arm
    ) {
        if (activeEntityCount == 0 || renderer == null || arm == null) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Mc264Adapter ad = boundAdapter;
        if (mc == null || mc.player == null || ad == null) return;
        int eid = mc.player.getId();
        EntityWearableState st = STATES.get(Integer.valueOf(eid));
        if (st == null) return;
        Attachment[] list = st.merged;
        if (list.length == 0) return;
        PlayerModel pm = renderer.getModel();
        int targetBone = (pm != null && arm == pm.leftArm)
            ? WearablesCodec.BONE_LEFT_ARM
            : WearablesCodec.BONE_RIGHT_ARM;
        ItemModelResolver resolver = cachedItemResolver != null ? cachedItemResolver : mc.getItemModelResolver();
        boolean isSlim = mc.player.getSkin() != null && mc.player.getSkin().model() == PlayerModelType.SLIM;
        boolean invisible = mc.player.isInvisible();
        for (int i = 0; i < list.length; i++) {
            Attachment a = list[i];
            if ((a.flags & WearablesCodec.ATTACH_FLAG_FIRST_PERSON_ARM) == 0 || a.bone != targetBone) continue;
            if ((a.kind != WearablesCodec.ATTACH_KIND_ITEM && a.kind != WearablesCodec.ATTACH_KIND_MESH)
                || (a.tintRgba & 0xFF) == 0) continue;
            if (!matchesSkinModel(a.flags, isSlim)) continue;
            if ((a.flags & WearablesCodec.ATTACH_FLAG_HIDE_OUTER_LAYER) != 0 && (invisible || !fpOrigSleeveShown)) continue;
            if (a.kind == WearablesCodec.ATTACH_KIND_MESH) {
                if (!hasLiveTexturedMesh(a)) continue;
                poseStack.pushPose();
                try {
                    arm.translateAndRotate(poseStack);
                    applyLocalTransform(poseStack, a);
                    submitMeshAttachment(a, poseStack, collector, packedLight, OverlayTexture.NO_OVERLAY);
                } finally {
                    poseStack.popPose();
                }
                continue;
            }
            if (resolver == null) continue;
            ItemStack stack = resolveStack(ad, a.itemHash, a.metaId);
            if (stack.isEmpty()) continue;
            int light = computeLight(packedLight, a.flags, a.tintRgba);
            poseStack.pushPose();
            try {
                arm.translateAndRotate(poseStack);
                applyLocalTransform(poseStack, a);
                ItemStackRenderState isrs = new ItemStackRenderState();
                resolver.updateForTopItem(isrs, stack, displayContext(a.displayCtx), mc.level, null, eid);
                isrs.submit(poseStack, collector, light, OverlayTexture.NO_OVERLAY, 0);
            } finally {
                poseStack.popPose();
            }
        }
    }

    private static void submitAttachment(
        Mc264Adapter ad,
        Minecraft mc,
        ItemModelResolver resolver,
        LivingEntityRenderState state,
        int eid,
        Attachment a,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int light
    ) {
        if (a.kind == WearablesCodec.ATTACH_KIND_MESH) {
            int overlay = (a.flags & WearablesCodec.ATTACH_FLAG_HURT_OVERLAY) != 0
                ? LivingEntityRenderer.getOverlayCoords(state, 0.0f)
                : OverlayTexture.NO_OVERLAY;
            submitMeshAttachment(a, poseStack, collector, state.lightCoords, overlay);
            return;
        }
        if (a.kind == WearablesCodec.ATTACH_KIND_WINGS) {
            if (!(state instanceof HumanoidRenderState hrs)) return;
            EquipmentLayerRenderer eqr = cachedEquipRenderer;
            EntityModelSet ms = cachedModelSet;
            if (eqr == null || ms == null) return;
            if (elytraModelOwner != ms || cachedElytraModel == null) {
                cachedElytraModel = new ElytraModel(ms.bakeLayer(ModelLayers.ELYTRA));
                cachedElytraBabyModel = new ElytraModel(ms.bakeLayer(ModelLayers.ELYTRA_BABY));
                elytraModelOwner = ms;
            }
            ItemStack stack = a.itemHash != 0L ? resolveStack(ad, a.itemHash, a.metaId) : new ItemStack(Items.ELYTRA);
            if (stack.isEmpty()) return;
            Equippable eq = stack.get(DataComponents.EQUIPPABLE);
            if (eq == null || eq.assetId().isEmpty()) {
                eq = Items.ELYTRA.components().get(DataComponents.EQUIPPABLE);
                if (eq == null || eq.assetId().isEmpty()) return;
            }
            Identifier playerTex = null;
            if (hrs instanceof AvatarRenderState ars && ars.skin != null) {
                if (ars.skin.elytra() != null) {
                    playerTex = ars.skin.elytra().texturePath();
                } else if (ars.skin.cape() != null && ars.showCape) {
                    playerTex = ars.skin.cape().texturePath();
                }
            }
            ElytraModel em = hrs.isBaby ? cachedElytraBabyModel : cachedElytraModel;
            poseStack.translate(0.0f, 0.0f, 0.125f);
            eqr.renderLayers(
                EquipmentClientInfo.LayerType.WINGS,
                eq.assetId().get(),
                em,
                hrs,
                stack,
                poseStack,
                collector,
                light,
                playerTex,
                hrs.outlineColor,
                0
            );
            return;
        }
        if (resolver == null) return;
        ItemStack stack = resolveStack(ad, a.itemHash, a.metaId);
        if (stack.isEmpty()) return;
        ItemDisplayContext ctx = displayContext(a.displayCtx);
        if (a.kind == WearablesCodec.ATTACH_KIND_HEAD_BANNER) {
            CustomHeadLayer.translateToHead(poseStack, CustomHeadLayer.Transforms.DEFAULT);
            ctx = ItemDisplayContext.HEAD;
        }
        ItemStackRenderState isrs = new ItemStackRenderState();
        resolver.updateForTopItem(isrs, stack, ctx, mc.level, null, eid);
        int overlay = (a.flags & WearablesCodec.ATTACH_FLAG_HURT_OVERLAY) != 0
            ? LivingEntityRenderer.getOverlayCoords(state, 0.0f)
            : OverlayTexture.NO_OVERLAY;
        isrs.submit(poseStack, collector, light, overlay, state.outlineColor);
    }

    private static void applyBoneTransform(PoseStack poseStack, EntityModel<?> model, int bone) {
        if (bone == WearablesCodec.BONE_ROOT || model == null) return;
        if (model instanceof HumanoidModel<?> hm) {
            ModelPart part = switch (bone) {
                case WearablesCodec.BONE_HEAD -> hm.head;
                case WearablesCodec.BONE_BODY -> hm.body;
                case WearablesCodec.BONE_RIGHT_ARM -> hm.rightArm;
                case WearablesCodec.BONE_LEFT_ARM -> hm.leftArm;
                case WearablesCodec.BONE_RIGHT_LEG -> hm.rightLeg;
                case WearablesCodec.BONE_LEFT_LEG -> hm.leftLeg;
                default -> null;
            };
            if (part != null) {
                part.translateAndRotate(poseStack);
            }
        } else if (bone == WearablesCodec.BONE_HEAD && model instanceof HeadedModel headed) {
            ModelPart head = headed.getHead();
            if (head != null) {
                head.translateAndRotate(poseStack);
            }
        }
    }

    private static void applyLocalTransform(PoseStack poseStack, Attachment a) {
        if (a.tx != 0.0f || a.ty != 0.0f || a.tz != 0.0f) {
            poseStack.translate(a.tx, a.ty, a.tz);
        }
        if (a.rx != 0.0f) poseStack.rotateDegrees(Axis.XP, a.rx);
        if (a.ry != 0.0f) poseStack.rotateDegrees(Axis.YP, a.ry);
        if (a.rz != 0.0f) poseStack.rotateDegrees(Axis.ZP, a.rz);
        if (a.sx != 1.0f || a.sy != 1.0f || a.sz != 1.0f) {
            poseStack.scale(a.sx, a.sy, a.sz);
        }
    }

    /** Returns {@code true} when {@code ATTACH_FLAG_SLIM_ONLY}/{@code WIDE_ONLY} match {@code isSlim}. */
    static boolean matchesSkinModel(int flags, boolean isSlim) {
        if ((flags & WearablesCodec.ATTACH_FLAG_SLIM_ONLY) != 0 && !isSlim) return false;
        if ((flags & WearablesCodec.ATTACH_FLAG_WIDE_ONLY) != 0 && isSlim) return false;
        return true;
    }

    static int computeLight(int baseLight, int flags, int tintRgba) {
        int light = (flags & WearablesCodec.ATTACH_FLAG_FULLBRIGHT) != 0 ? FULL_BRIGHT : baseLight;
        if ((tintRgba & 0xFFFF_FF00) == 0xFFFF_FF00) {
            return light;
        }
        int r = (tintRgba >>> 24) & 0xFF;
        int g = (tintRgba >>> 16) & 0xFF;
        int b = (tintRgba >>> 8) & 0xFF;
        int luma = (r * 77 + g * 150 + b * 29) >> 8;
        int block = ((light & 0xFFFF) * luma) / 255;
        int sky = (((light >>> 16) & 0xFFFF) * luma) / 255;
        return (Math.min(240, sky) << 16) | Math.min(240, block);
    }
}