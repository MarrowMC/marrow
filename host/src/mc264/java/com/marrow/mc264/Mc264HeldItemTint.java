package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.EntityRenderStateAccess;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.LayeredModelCodec;
import com.marrow.hostcore.WearablesCodec;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.IntPredicate;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.Model;
import net.minecraft.client.model.object.equipment.ShieldModel;
import net.minecraft.client.model.object.projectile.TridentModel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.Sheets;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.PlayerRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.client.resources.model.sprite.SpriteGetter;
import net.minecraft.client.resources.model.sprite.SpriteId;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;

/**
 * Client-only retained per-mod-slot multiplicative held-item tint table and scoped
 * {@link SubmitNodeCollector} wrapper for {@code Gpu.held_item_tint_set}
 * ({@link WearablesCodec#SYNC_OP_HELD_ITEM_TINT_SET}) on Minecraft {@code 26.4.1}.
 *
 * <p>All render hooks take a single {@code volatile boolean} fast-path branch when no mod holds an
 * active tint. When active, lookups binary-search an immutable sorted {@code long[]} snapshot with
 * zero locking and zero boxing. Each tinted {@link ItemStackRenderState#submit} call receives a
 * short-lived {@link SubmitNodeCollector} wrapper that multiplies colors on both regular item quads
 * (including untinted quads with {@code tintIndex == -1}) and special models (such as shields with
 * banner patterns, tridents, banners, chests, skulls, and decorated pots) before forwarding
 * standard submit nodes to the real collector, so tint never leaks across items or entities and
 * {@code FeatureRenderDispatcher} never observes the wrapper.
 *
 * <p>Listed in {@code DedicatedServerTest.CLIENT_ONLY_ADAPTER_CLASSES}; never loaded on a dedicated
 * server.
 */
public final class Mc264HeldItemTint {
    private static final int NO_TINT_ARGB = 0xFFFF_FFFF;
    private static final int PRUNE_INTERVAL_TICKS = 20;
    private static final int MAX_QUAD_CACHE = 256;
    private static final int MAX_VARIANTS_PER_QUAD = 4;

    private record Snapshot(long[] keys, int[] argb) {}

    private record CachedVariant(int fallbackIdx, boolean translucent, ItemQuads quads) {}

    private static final Snapshot EMPTY_SNAPSHOT = new Snapshot(new long[0], new int[0]);

    private static final Object LOCK = new Object();
    /** Maps packed {@code (mcEntityId, hand)} to insertion-ordered {@code modSlot -> argb} (last writer wins). */
    private static final HashMap<Long, LinkedHashMap<Integer, Integer>> BY_KEY = new HashMap<>();
    private static final HashMap<Integer, Integer> COUNT_BY_SLOT = new HashMap<>();
    private static int totalEntries;
    private static volatile Snapshot snapshot = EMPTY_SNAPSHOT;
    private static volatile boolean hasAny;
    /** Maps packed {@code (mcEntityId, hand)} to insertion-ordered {@code modSlot -> texId} (last writer wins). */
    private static final HashMap<Long, LinkedHashMap<Integer, Integer>> TEX_BY_KEY = new HashMap<>();
    private static final HashMap<Integer, Integer> TEX_COUNT_BY_SLOT = new HashMap<>();
    private static int texTotalEntries;
    private static volatile Snapshot texSnapshot = EMPTY_SNAPSHOT;
    private static volatile boolean hasAnyTexture;
    /** Combined single {@code volatile boolean} fast path ({@code hasAny || hasAnyTexture}) for render hooks. */
    private static volatile boolean hasAnyOverride;
    private static final LinkedHashMap<Integer, FirstPersonOffset> FP_MAIN_BY_SLOT = new LinkedHashMap<>();
    private static final LinkedHashMap<Integer, FirstPersonOffset> FP_OFF_BY_SLOT = new LinkedHashMap<>();
    private static volatile FirstPersonOffset fpMainOffset;
    private static volatile FirstPersonOffset fpOffOffset;
    private static volatile boolean hasAnyFpOffset;
    /** Single {@code volatile boolean} fast path ({@code hasAnyOverride || hasAnyFpOffset}) for {@link #submitFirstPersonItem}. */
    private static volatile boolean hasAnyFpHook;
    private static final LinkedHashMap<Integer, FirstPersonOffset> FP_ARM_MAIN_BY_SLOT = new LinkedHashMap<>();
    private static final LinkedHashMap<Integer, FirstPersonOffset> FP_ARM_OFF_BY_SLOT = new LinkedHashMap<>();
    private static volatile FirstPersonOffset fpArmMainOffset;
    private static volatile FirstPersonOffset fpArmOffOffset;
    /** Single {@code volatile boolean} fast path for {@link #submitFirstPersonRightHand} / {@link #submitFirstPersonLeftHand}. */
    private static volatile boolean hasAnyFpArmOffset;
    private static int pruneTickCounter;

    private static final Object QUAD_CACHE_LOCK = new Object();
    private static final WeakHashMap<ItemQuads, CachedVariant[]> QUAD_CACHE = new WeakHashMap<>();

    private Mc264HeldItemTint() {}

    static long packKey(int mcEntityId, int hand) {
        return (Integer.toUnsignedLong(mcEntityId) << 1) | (hand & 1L);
    }

    private static int unpackEntityId(long key) {
        return (int) (key >>> 1);
    }

    /** Returns {@code true} when at least one held-item tint override is currently active. */
    static boolean hasAny() {
        return hasAny;
    }

    /** Returns the total number of retained {@code (modSlot, entity, hand)} entries. */
    static int totalEntryCount() {
        synchronized (LOCK) {
            return totalEntries;
        }
    }

    /** Returns the number of distinct active {@code (entity, hand)} keys. */
    static int activeKeyCount() {
        return snapshot.keys.length;
    }

    /** Returns the number of cached {@link ItemQuads} keys. */
    static int quadCacheSize() {
        synchronized (QUAD_CACHE_LOCK) {
            return QUAD_CACHE.size();
        }
    }

    /** Lock-free, zero-allocation lookup returning the effective {@code 0xAARRGGBB} tint, or {@code -1}. */
    static int lookupTintArgb(int mcEntityId, int hand) {
        if (!hasAny || mcEntityId == 0 || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN
            && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)) {
            return NO_TINT_ARGB;
        }
        Snapshot s = snapshot;
        int idx = Arrays.binarySearch(s.keys, packKey(mcEntityId, hand));
        return idx >= 0 ? s.argb[idx] : NO_TINT_ARGB;
    }

    /** Immutable first-person held-item transform offset ({@code Gpu.first_person_item_offset}). */
    record FirstPersonOffset(float px, float py, float pz, float rx, float ry, float rz, float scale) {}

    /** Returns {@code true} when at least one first-person held-item offset is active. */
    static boolean hasAnyFirstPersonOffset() {
        return hasAnyFpOffset;
    }

    /** Lock-free lookup of the winning first-person offset for {@code hand} ({@code 0} main, {@code 1} off), or {@code null}. */
    static FirstPersonOffset lookupFirstPersonOffset(int hand) {
        if (!hasAnyFpOffset) {
            return null;
        }
        if (hand == WearablesCodec.HELD_ITEM_TINT_HAND_MAIN) {
            return fpMainOffset;
        }
        if (hand == WearablesCodec.HELD_ITEM_TINT_HAND_OFF) {
            return fpOffOffset;
        }
        return null;
    }

    /**
     * Handles {@link WearablesCodec#SYNC_OP_FIRST_PERSON_ITEM_OFFSET} (36-byte LE request, 1-byte bool reply).
     * Layout: {@code modSlot(4) + hand(1) + pad(3) + pos(3*f32) + rotRad(3*f32) + scale(f32)}.
     * Safe to call during {@code .Init} (does not require an active world or player).
     */
    static int handleSyncSetFirstPersonOffset(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WearablesCodec.FIRST_PERSON_ITEM_OFFSET_REQ_BYTES
            || in.length < WearablesCodec.FIRST_PERSON_ITEM_OFFSET_REQ_BYTES
            || out == null || outCap < 1) {
            return -1;
        }
        if (adapter != null) {
            Minecraft mc = adapter.clientInstance();
            if (mc != null && !mc.isSameThread()) {
                out[0] = 0;
                return 1;
            }
        }
        int modSlot = WearablesCodec.le32(in, 0);
        int hand = in[4] & 0xFF;
        if (in[5] != 0 || in[6] != 0 || in[7] != 0) {
            out[0] = 0;
            return 1;
        }
        float px = Float.intBitsToFloat(WearablesCodec.le32(in, 8));
        float py = Float.intBitsToFloat(WearablesCodec.le32(in, 12));
        float pz = Float.intBitsToFloat(WearablesCodec.le32(in, 16));
        float rx = Float.intBitsToFloat(WearablesCodec.le32(in, 20));
        float ry = Float.intBitsToFloat(WearablesCodec.le32(in, 24));
        float rz = Float.intBitsToFloat(WearablesCodec.le32(in, 28));
        float scale = Float.intBitsToFloat(WearablesCodec.le32(in, 32));
        out[0] = (byte) (setFirstPersonOffset(modSlot, hand, px, py, pz, rx, ry, rz, scale) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears (on identity {@code ([0,0,0], [0,0,0], 1.0)}) one mod slot's first-person
     * held-item offset for {@code hand}. Last writer wins across slots.
     */
    static boolean setFirstPersonOffset(
        int modSlot, int hand,
        float px, float py, float pz,
        float rx, float ry, float rz,
        float scale
    ) {
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || !WearablesCodec.isValidFirstPersonItemOffset(hand, px, py, pz, rx, ry, rz, scale)) {
            return false;
        }
        boolean identity = px == 0.0f && py == 0.0f && pz == 0.0f
            && rx == 0.0f && ry == 0.0f && rz == 0.0f && scale == 1.0f;
        Integer slotObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            LinkedHashMap<Integer, FirstPersonOffset> map =
                hand == WearablesCodec.HELD_ITEM_TINT_HAND_OFF ? FP_OFF_BY_SLOT : FP_MAIN_BY_SLOT;
            if (identity) {
                if (map.remove(slotObj) != null) {
                    rebuildFpLocked();
                }
                return true;
            }
            map.remove(slotObj);
            map.put(slotObj, new FirstPersonOffset(
                cleanZero(px), cleanZero(py), cleanZero(pz),
                cleanZero(rx), cleanZero(ry), cleanZero(rz),
                scale));
            rebuildFpLocked();
            return true;
        }
    }

    private static float cleanZero(float v) {
        return v == 0.0f ? 0.0f : v;
    }

    /** Clears one mod slot's first-person held-item offsets (also called from slot clear {@code 403}). */
    static void clearFirstPersonOffsetSlot(int modSlot) {
        if (!hasAnyFpOffset && !hasAnyFpArmOffset) {
            return;
        }
        Integer slotObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            clearFirstPersonOffsetSlotLocked(slotObj);
        }
    }

    private static void clearFirstPersonOffsetSlotLocked(Integer slotObj) {
        boolean changed = FP_MAIN_BY_SLOT.remove(slotObj) != null;
        changed |= FP_OFF_BY_SLOT.remove(slotObj) != null;
        if (changed) {
            rebuildFpLocked();
        }
        boolean armChanged = FP_ARM_MAIN_BY_SLOT.remove(slotObj) != null;
        armChanged |= FP_ARM_OFF_BY_SLOT.remove(slotObj) != null;
        if (armChanged) {
            rebuildFpArmLocked();
        }
    }

    /**
     * Clears all first-person held-item offsets (pack swap, client close, {@code uninstall()}).
     * Intentionally separate from {@link #reset()} so offsets set during {@code .Init} survive
     * world loads and world swaps.
     */
    static void resetFirstPersonOffsets() {
        if (!hasAnyFpOffset && !hasAnyFpArmOffset) {
            return;
        }
        synchronized (LOCK) {
            FP_MAIN_BY_SLOT.clear();
            FP_OFF_BY_SLOT.clear();
            rebuildFpLocked();
            FP_ARM_MAIN_BY_SLOT.clear();
            FP_ARM_OFF_BY_SLOT.clear();
            rebuildFpArmLocked();
        }
    }

    private static void rebuildFpLocked() {
        Map.Entry<Integer, FirstPersonOffset> m = FP_MAIN_BY_SLOT.lastEntry();
        Map.Entry<Integer, FirstPersonOffset> o = FP_OFF_BY_SLOT.lastEntry();
        fpMainOffset = m != null ? m.getValue() : null;
        fpOffOffset = o != null ? o.getValue() : null;
        hasAnyFpOffset = fpMainOffset != null || fpOffOffset != null;
        hasAnyFpHook = hasAnyOverride || hasAnyFpOffset;
    }

    /** Applies {@code off} to {@code poseStack}: translate, rotate X/Y/Z (radians), then uniform scale. */
    static void applyFirstPersonOffset(PoseStack poseStack, FirstPersonOffset off) {
        if (off.px != 0.0f || off.py != 0.0f || off.pz != 0.0f) {
            poseStack.translate(off.px, off.py, off.pz);
        }
        if (off.rx != 0.0f) {
            poseStack.rotate(Axis.XP, off.rx);
        }
        if (off.ry != 0.0f) {
            poseStack.rotate(Axis.YP, off.ry);
        }
        if (off.rz != 0.0f) {
            poseStack.rotate(Axis.ZP, off.rz);
        }
        if (off.scale != 1.0f) {
            poseStack.scale(off.scale, off.scale, off.scale);
        }
    }

    /** Returns {@code true} when at least one first-person arm offset is active. */
    static boolean hasAnyFirstPersonArmOffset() {
        return hasAnyFpArmOffset;
    }

    /** Lock-free lookup of the winning first-person arm offset for {@code hand} ({@code 0} main, {@code 1} off), or {@code null}. */
    static FirstPersonOffset lookupFirstPersonArmOffset(int hand) {
        if (!hasAnyFpArmOffset) {
            return null;
        }
        if (hand == WearablesCodec.HELD_ITEM_TINT_HAND_MAIN) {
            return fpArmMainOffset;
        }
        if (hand == WearablesCodec.HELD_ITEM_TINT_HAND_OFF) {
            return fpArmOffOffset;
        }
        return null;
    }

    /** Resolves a rendered {@link HumanoidArm} to {@code HAND_MAIN} ({@code 0}) or {@code HAND_OFF} ({@code 1}). */
    static int handIndexForArm(HumanoidArm arm, HumanoidArm mainArm) {
        HumanoidArm effectiveMain = mainArm != null ? mainArm : HumanoidArm.RIGHT;
        return arm == effectiveMain
            ? WearablesCodec.HELD_ITEM_TINT_HAND_MAIN
            : WearablesCodec.HELD_ITEM_TINT_HAND_OFF;
    }

    /**
     * Handles {@link WearablesCodec#SYNC_OP_FIRST_PERSON_ARM_OFFSET} (36-byte LE request, 1-byte bool reply).
     * Same layout and {@code .Init}-safety as {@link #handleSyncSetFirstPersonOffset}.
     */
    static int handleSyncSetFirstPersonArmOffset(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WearablesCodec.FIRST_PERSON_ITEM_OFFSET_REQ_BYTES
            || in.length < WearablesCodec.FIRST_PERSON_ITEM_OFFSET_REQ_BYTES
            || out == null || outCap < 1) {
            return -1;
        }
        if (adapter != null) {
            Minecraft mc = adapter.clientInstance();
            if (mc != null && !mc.isSameThread()) {
                out[0] = 0;
                return 1;
            }
        }
        int modSlot = WearablesCodec.le32(in, 0);
        int hand = in[4] & 0xFF;
        if (in[5] != 0 || in[6] != 0 || in[7] != 0) {
            out[0] = 0;
            return 1;
        }
        float px = Float.intBitsToFloat(WearablesCodec.le32(in, 8));
        float py = Float.intBitsToFloat(WearablesCodec.le32(in, 12));
        float pz = Float.intBitsToFloat(WearablesCodec.le32(in, 16));
        float rx = Float.intBitsToFloat(WearablesCodec.le32(in, 20));
        float ry = Float.intBitsToFloat(WearablesCodec.le32(in, 24));
        float rz = Float.intBitsToFloat(WearablesCodec.le32(in, 28));
        float scale = Float.intBitsToFloat(WearablesCodec.le32(in, 32));
        out[0] = (byte) (setFirstPersonArmOffset(modSlot, hand, px, py, pz, rx, ry, rz, scale) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears (on identity {@code ([0,0,0], [0,0,0], 1.0)}) one mod slot's first-person
     * arm offset for {@code hand}. Last writer wins across slots.
     */
    static boolean setFirstPersonArmOffset(
        int modSlot, int hand,
        float px, float py, float pz,
        float rx, float ry, float rz,
        float scale
    ) {
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || !WearablesCodec.isValidFirstPersonItemOffset(hand, px, py, pz, rx, ry, rz, scale)) {
            return false;
        }
        boolean identity = px == 0.0f && py == 0.0f && pz == 0.0f
            && rx == 0.0f && ry == 0.0f && rz == 0.0f && scale == 1.0f;
        Integer slotObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            LinkedHashMap<Integer, FirstPersonOffset> map =
                hand == WearablesCodec.HELD_ITEM_TINT_HAND_OFF ? FP_ARM_OFF_BY_SLOT : FP_ARM_MAIN_BY_SLOT;
            if (identity) {
                if (map.remove(slotObj) != null) {
                    rebuildFpArmLocked();
                }
                return true;
            }
            map.remove(slotObj);
            map.put(slotObj, new FirstPersonOffset(
                cleanZero(px), cleanZero(py), cleanZero(pz),
                cleanZero(rx), cleanZero(ry), cleanZero(rz),
                scale));
            rebuildFpArmLocked();
            return true;
        }
    }

    private static void rebuildFpArmLocked() {
        Map.Entry<Integer, FirstPersonOffset> m = FP_ARM_MAIN_BY_SLOT.lastEntry();
        Map.Entry<Integer, FirstPersonOffset> o = FP_ARM_OFF_BY_SLOT.lastEntry();
        fpArmMainOffset = m != null ? m.getValue() : null;
        fpArmOffOffset = o != null ? o.getValue() : null;
        hasAnyFpArmOffset = fpArmMainOffset != null || fpArmOffOffset != null;
    }

    private static FirstPersonOffset resolveArmOffset(HumanoidArm arm, PlayerRenderState prs) {
        if (!hasAnyFpArmOffset) {
            return null;
        }
        HumanoidArm mainArm = (prs != null && prs.avatarRenderState != null)
            ? prs.avatarRenderState.mainArm
            : HumanoidArm.RIGHT;
        return lookupFirstPersonArmOffset(handIndexForArm(arm, mainArm));
    }

    /**
     * Redirects {@code AvatarRenderer.submitRightHand} inside
     * {@code FirstPersonHandsAndItemsRenderer.submitPlayerHand} (covers empty hand, one-handed map,
     * and two-handed map). Single {@code volatile boolean} fast path when idle.
     */
    public static void submitFirstPersonRightHand(
        net.minecraft.client.renderer.entity.player.AvatarRenderer<?> renderer,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        Identifier skinTexture,
        boolean showSleeve,
        PlayerRenderState prs
    ) {
        boolean prevSleeve = Mc264Wearables.pushFirstPersonSleeveShown(showSleeve);
        boolean effSleeve = showSleeve && !Mc264Wearables.shouldHideFirstPersonSleeve(WearablesCodec.BONE_RIGHT_ARM);
        try {
            FirstPersonOffset off = hasAnyFpArmOffset ? resolveArmOffset(HumanoidArm.RIGHT, prs) : null;
            if (off == null || poseStack == null) {
                renderer.submitRightHand(poseStack, collector, lightCoords, skinTexture, effSleeve);
                return;
            }
            poseStack.pushPose();
            try {
                applyFirstPersonOffset(poseStack, off);
                renderer.submitRightHand(poseStack, collector, lightCoords, skinTexture, effSleeve);
            } finally {
                poseStack.popPose();
            }
        } finally {
            Mc264Wearables.popFirstPersonSleeveShown(prevSleeve);
        }
    }

    /**
     * Redirects {@code AvatarRenderer.submitLeftHand} inside
     * {@code FirstPersonHandsAndItemsRenderer.submitPlayerHand} (covers empty hand, one-handed map,
     * and two-handed map). Single {@code volatile boolean} fast path when idle.
     */
    public static void submitFirstPersonLeftHand(
        net.minecraft.client.renderer.entity.player.AvatarRenderer<?> renderer,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        Identifier skinTexture,
        boolean showSleeve,
        PlayerRenderState prs
    ) {
        boolean prevSleeve = Mc264Wearables.pushFirstPersonSleeveShown(showSleeve);
        boolean effSleeve = showSleeve && !Mc264Wearables.shouldHideFirstPersonSleeve(WearablesCodec.BONE_LEFT_ARM);
        try {
            FirstPersonOffset off = hasAnyFpArmOffset ? resolveArmOffset(HumanoidArm.LEFT, prs) : null;
            if (off == null || poseStack == null) {
                renderer.submitLeftHand(poseStack, collector, lightCoords, skinTexture, effSleeve);
                return;
            }
            poseStack.pushPose();
            try {
                applyFirstPersonOffset(poseStack, off);
                renderer.submitLeftHand(poseStack, collector, lightCoords, skinTexture, effSleeve);
            } finally {
                poseStack.popPose();
            }
        } finally {
            Mc264Wearables.popFirstPersonSleeveShown(prevSleeve);
        }
    }
    /** Returns {@code true} when at least one held-item texture override is currently active. */
    static boolean hasAnyTexture() {
        return hasAnyTexture;
    }

    /** Returns the total number of retained {@code (modSlot, entity, hand)} texture overrides. */
    static int totalTextureEntryCount() {
        synchronized (LOCK) {
            return texTotalEntries;
        }
    }

    /** Returns {@code true} when {@code stack} uses a supported single-sheet special model (shield or trident). */
    static boolean isSupportedHeldItem(ItemStack stack) {
        return stack != null && !stack.isEmpty() && (stack.is(Items.SHIELD) || stack.is(Items.TRIDENT));
    }

    /** Returns {@code true} when {@code model} is a supported held special model (shield or trident). */
    static boolean isSupportedSpecialModel(Model<?> model) {
        return model instanceof ShieldModel || model instanceof TridentModel;
    }

    /** Lock-free, zero-allocation lookup returning the winning mod {@code texture_id}, or {@code 0}. */
    static int lookupTextureId(int mcEntityId, int hand) {
        if (!hasAnyTexture || mcEntityId == 0 || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN
            && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)) {
            return 0;
        }
        Snapshot s = texSnapshot;
        int idx = Arrays.binarySearch(s.keys, packKey(mcEntityId, hand));
        return idx >= 0 ? s.argb[idx] : 0;
    }

    /**
     * Handles {@link WearablesCodec#SYNC_OP_HELD_ITEM_TEXTURE_SET} (20-byte LE request, 1-byte bool reply).
     * Calling-slot ownership of {@code texture_id} is verified in the Blood runtime before dispatch;
     * when {@code texture_id != 0} and a live client level is present, this also verifies that the
     * target entity is a live {@link LivingEntity} currently holding a shield or trident in {@code hand}.
     */
    static int handleSyncSetTexture(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WearablesCodec.HELD_ITEM_TEXTURE_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        Minecraft mc = adapter != null ? adapter.clientInstance() : null;
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int hand = in[12] & 0xFF;
        if (in[13] != 0 || in[14] != 0 || in[15] != 0) {
            out[0] = 0;
            return 1;
        }
        int texId = WearablesCodec.le32(in, 16);
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || entityBits == 0L
            || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)
            || texId < 0
            || (texId & ~HostQueryCodec.GPU_STREAM_MAX_HANDLE) != 0) {
            out[0] = 0;
            return 1;
        }
        long gen = entityBits >>> 32;
        int mcId = 0;
        if (gen == 1L) {
            mcId = (int) entityBits;
        } else if (adapter != null) {
            Entity resolved = adapter.resolveClientEntityForGlow(entityBits);
            if (resolved != null) {
                mcId = resolved.getId();
            }
        }
        if (mcId == 0) {
            out[0] = 0;
            return 1;
        }
        if (texId != WearablesCodec.HELD_ITEM_TEXTURE_CLEAR && adapter != null) {
            if (mc == null || mc.level == null) {
                out[0] = 0;
                return 1;
            }
            Entity target = mc.level.getEntity(mcId);
            if (!(target instanceof LivingEntity living) || living.isRemoved()) {
                out[0] = 0;
                return 1;
            }
            InteractionHand ih = hand == WearablesCodec.HELD_ITEM_TINT_HAND_OFF
                ? InteractionHand.OFF_HAND
                : InteractionHand.MAIN_HAND;
            if (!isSupportedHeldItem(living.getItemInHand(ih))) {
                out[0] = 0;
                return 1;
            }
        }
        out[0] = (byte) (setTexture(modSlot, mcId, hand, texId) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears ({@code texId == 0}) one mod slot's held-item texture override for
     * {@code (mcEntityId, hand)}. Last writer wins across slots.
     */
    static boolean setTexture(int modSlot, int mcEntityId, int hand, int texId) {
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || mcEntityId == 0
            || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)
            || texId < 0
            || (texId & ~HostQueryCodec.GPU_STREAM_MAX_HANDLE) != 0) {
            return false;
        }
        Long keyObj = Long.valueOf(packKey(mcEntityId, hand));
        Integer slotObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            LinkedHashMap<Integer, Integer> owners = TEX_BY_KEY.get(keyObj);
            if (texId == WearablesCodec.HELD_ITEM_TEXTURE_CLEAR) {
                if (owners != null && owners.remove(slotObj) != null) {
                    decrementTexSlotLocked(slotObj);
                    if (owners.isEmpty()) {
                        TEX_BY_KEY.remove(keyObj);
                    }
                    rebuildTexLocked();
                }
                return true;
            }
            boolean exists = owners != null && owners.containsKey(slotObj);
            if (!exists) {
                int slotCount = TEX_COUNT_BY_SLOT.getOrDefault(slotObj, 0);
                if (slotCount >= WearablesCodec.HELD_ITEM_TEXTURE_MAX_PER_SLOT
                    || texTotalEntries >= WearablesCodec.HELD_ITEM_TEXTURE_MAX_GLOBAL) {
                    return false;
                }
                TEX_COUNT_BY_SLOT.put(slotObj, Integer.valueOf(slotCount + 1));
                texTotalEntries++;
            }
            if (owners == null) {
                owners = new LinkedHashMap<>();
                TEX_BY_KEY.put(keyObj, owners);
            } else if (exists) {
                owners.remove(slotObj);
            }
            owners.put(slotObj, Integer.valueOf(texId));
            rebuildTexLocked();
            return true;
        }
    }

    /** Clears all held-item texture overrides owned by {@code modSlot} (also called from slot clear {@code 403}). */
    static void clearTextureSlot(int modSlot) {
        if (!hasAnyTexture) {
            return;
        }
        Integer slotObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            clearTextureSlotLocked(slotObj);
        }
    }

    private static void clearTextureSlotLocked(Integer slotObj) {
        if (!TEX_COUNT_BY_SLOT.containsKey(slotObj)) {
            return;
        }
        boolean changed = false;
        Iterator<Map.Entry<Long, LinkedHashMap<Integer, Integer>>> it = TEX_BY_KEY.entrySet().iterator();
        while (it.hasNext()) {
            LinkedHashMap<Integer, Integer> owners = it.next().getValue();
            if (owners.remove(slotObj) != null) {
                texTotalEntries--;
                changed = true;
                if (owners.isEmpty()) {
                    it.remove();
                }
            }
        }
        TEX_COUNT_BY_SLOT.remove(slotObj);
        if (changed) {
            rebuildTexLocked();
        }
    }

    /** Drops every held-item texture override referencing a destroyed mod {@code texId}. */
    static void onTextureDestroyed(int texId) {
        if (!hasAnyTexture || texId <= 0) {
            return;
        }
        synchronized (LOCK) {
            boolean changed = false;
            Iterator<Map.Entry<Long, LinkedHashMap<Integer, Integer>>> it = TEX_BY_KEY.entrySet().iterator();
            while (it.hasNext()) {
                LinkedHashMap<Integer, Integer> owners = it.next().getValue();
                Iterator<Map.Entry<Integer, Integer>> oit = owners.entrySet().iterator();
                while (oit.hasNext()) {
                    Map.Entry<Integer, Integer> oe = oit.next();
                    if (oe.getValue().intValue() == texId) {
                        oit.remove();
                        decrementTexSlotLocked(oe.getKey());
                        changed = true;
                    }
                }
                if (owners.isEmpty()) {
                    it.remove();
                }
            }
            if (changed) {
                rebuildTexLocked();
            }
        }
    }

    private static boolean removeTexKeyLocked(Long keyObj) {
        LinkedHashMap<Integer, Integer> owners = TEX_BY_KEY.remove(keyObj);
        if (owners == null) {
            return false;
        }
        for (Integer slotObj : owners.keySet()) {
            decrementTexSlotLocked(slotObj);
        }
        return true;
    }

    private static void decrementTexSlotLocked(Integer slotObj) {
        texTotalEntries--;
        Integer cur = TEX_COUNT_BY_SLOT.get(slotObj);
        if (cur == null || cur.intValue() <= 1) {
            TEX_COUNT_BY_SLOT.remove(slotObj);
        } else {
            TEX_COUNT_BY_SLOT.put(slotObj, Integer.valueOf(cur.intValue() - 1));
        }
    }

    private static void rebuildTexLocked() {
        int n = TEX_BY_KEY.size();
        if (n == 0) {
            texSnapshot = EMPTY_SNAPSHOT;
            hasAnyTexture = false;
            hasAnyOverride = hasAny;
            hasAnyFpHook = hasAnyOverride || hasAnyFpOffset;
            return;
        }
        long[] keys = new long[n];
        int i = 0;
        for (Long k : TEX_BY_KEY.keySet()) {
            keys[i++] = k.longValue();
        }
        Arrays.sort(keys);
        int[] vals = new int[n];
        for (int j = 0; j < n; j++) {
            LinkedHashMap<Integer, Integer> owners = TEX_BY_KEY.get(Long.valueOf(keys[j]));
            Map.Entry<Integer, Integer> last = owners != null ? owners.lastEntry() : null;
            vals[j] = last != null ? last.getValue().intValue() : 0;
        }
        texSnapshot = new Snapshot(keys, vals);
        hasAnyTexture = true;
        hasAnyOverride = true;
        hasAnyFpHook = true;
    }

    private static boolean isSolidGlintRenderType(RenderType rt) {
        if (rt == null) {
            return false;
        }
        return rt == RenderTypes.entitySolidGlint(Sheets.SHIELD_BASE_NO_PATTERN.atlasLocation())
            || rt == RenderTypes.entitySolidGlint(TridentModel.TEXTURE);
    }
    /** Handles {@link WearablesCodec#SYNC_OP_HELD_ITEM_TINT_SET} (20-byte LE request, 1-byte bool reply). */
    static int handleSyncSet(Mc264Adapter adapter, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != WearablesCodec.HELD_ITEM_TINT_REQ_BYTES || out == null || outCap < 1) {
            return -1;
        }
        if (adapter != null) {
            Minecraft mc = adapter.clientInstance();
            if (mc != null && !mc.isSameThread()) {
                out[0] = 0;
                return 1;
            }
        }
        int modSlot = WearablesCodec.le32(in, 0);
        long entityBits = WearablesCodec.le64(in, 4);
        int hand = in[12] & 0xFF;
        if (in[13] != 0 || in[14] != 0 || in[15] != 0) {
            out[0] = 0;
            return 1;
        }
        int rgba = WearablesCodec.le32(in, 16);
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || entityBits == 0L
            || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)) {
            out[0] = 0;
            return 1;
        }
        long gen = entityBits >>> 32;
        int mcId = 0;
        if (gen == 1L) {
            mcId = (int) entityBits;
        } else if (adapter != null) {
            Entity resolved = adapter.resolveClientEntityForGlow(entityBits);
            if (resolved != null) {
                mcId = resolved.getId();
            }
        }
        if (mcId == 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setTint(modSlot, mcId, hand, rgba) ? 1 : 0);
        return 1;
    }

    /**
     * Sets or clears one mod slot's {@code 0xRRGGBBAA} tint for {@code (mcEntityId, hand)}.
     * Passing {@code 0} or {@code 0xFFFFFFFF} clears the calling slot's entry.
     */
    static boolean setTint(int modSlot, int mcEntityId, int hand, int rgba) {
        if (modSlot < 0 || modSlot >= WearablesCodec.MAX_MOD_SLOTS
            || mcEntityId == 0
            || (hand != WearablesCodec.HELD_ITEM_TINT_HAND_MAIN && hand != WearablesCodec.HELD_ITEM_TINT_HAND_OFF)) {
            return false;
        }
        Long keyObj = Long.valueOf(packKey(mcEntityId, hand));
        Integer slotObj = Integer.valueOf(modSlot);
        if (WearablesCodec.isHeldItemTintClear(rgba)) {
            if (!hasAny) {
                return true;
            }
            synchronized (LOCK) {
                LinkedHashMap<Integer, Integer> owners = BY_KEY.get(keyObj);
                if (owners != null && owners.remove(slotObj) != null) {
                    decrementSlotLocked(slotObj);
                    if (owners.isEmpty()) {
                        BY_KEY.remove(keyObj);
                    }
                    rebuildLocked();
                }
            }
            return true;
        }
        int argb = ClientVfxCodec.rgbaToArgb(rgba);
        synchronized (LOCK) {
            LinkedHashMap<Integer, Integer> owners = BY_KEY.get(keyObj);
            if (owners != null && owners.containsKey(slotObj)) {
                Map.Entry<Integer, Integer> last = owners.lastEntry();
                if (last != null && last.getKey().intValue() == modSlot && last.getValue().intValue() == argb) {
                    return true;
                }
                owners.remove(slotObj);
                owners.put(slotObj, Integer.valueOf(argb));
                rebuildLocked();
                return true;
            }
            Integer curCountObj = COUNT_BY_SLOT.get(slotObj);
            int curCount = curCountObj != null ? curCountObj.intValue() : 0;
            if (curCount >= WearablesCodec.HELD_ITEM_TINT_MAX_PER_SLOT
                || totalEntries >= WearablesCodec.HELD_ITEM_TINT_MAX_GLOBAL) {
                return false;
            }
            if (owners == null) {
                owners = new LinkedHashMap<>();
                BY_KEY.put(keyObj, owners);
            }
            owners.put(slotObj, Integer.valueOf(argb));
            COUNT_BY_SLOT.put(slotObj, Integer.valueOf(curCount + 1));
            totalEntries++;
            rebuildLocked();
            return true;
        }
    }

    /** Thread-safely clears every held-item tint owned by {@code modSlot}. */
    static void clearSlot(int modSlot) {
        if (!hasAnyFpHook && !hasAnyFpArmOffset) {
            return;
        }
        Integer slotObj = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            clearFirstPersonOffsetSlotLocked(slotObj);
            clearTextureSlotLocked(slotObj);
            if (!COUNT_BY_SLOT.containsKey(slotObj)) {
                return;
            }
            boolean changed = false;
            Iterator<Map.Entry<Long, LinkedHashMap<Integer, Integer>>> it = BY_KEY.entrySet().iterator();
            while (it.hasNext()) {
                LinkedHashMap<Integer, Integer> owners = it.next().getValue();
                if (owners.remove(slotObj) != null) {
                    totalEntries--;
                    changed = true;
                    if (owners.isEmpty()) {
                        it.remove();
                    }
                }
            }
            COUNT_BY_SLOT.remove(slotObj);
            if (changed) {
                rebuildLocked();
            }
        }
    }

    /** Clears all held-item tints and cached remapped quads (disconnect, level change, pack swap, shutdown). */
    static void reset() {
        synchronized (LOCK) {
            if (!BY_KEY.isEmpty() || !COUNT_BY_SLOT.isEmpty() || totalEntries != 0 || hasAny) {
                BY_KEY.clear();
                COUNT_BY_SLOT.clear();
                totalEntries = 0;
                snapshot = EMPTY_SNAPSHOT;
                hasAny = false;
            }
            if (!TEX_BY_KEY.isEmpty() || !TEX_COUNT_BY_SLOT.isEmpty() || texTotalEntries != 0 || hasAnyTexture) {
                TEX_BY_KEY.clear();
                TEX_COUNT_BY_SLOT.clear();
                texTotalEntries = 0;
                texSnapshot = EMPTY_SNAPSHOT;
                hasAnyTexture = false;
            }
            hasAnyOverride = false;
            hasAnyFpHook = hasAnyFpOffset;
            pruneTickCounter = 0;
        }
        clearQuadCache();
    }

    /** Clears the bounded remapped {@link ItemQuads} cache (for example after resource reload). */
    static void clearQuadCache() {
        synchronized (QUAD_CACHE_LOCK) {
            QUAD_CACHE.clear();
        }
    }

    /** Tail hook on {@code ClientLevel.removeEntity(int, Entity$RemovalReason)}: prunes removed entity tints. */
    public static void onEntityRemoved(int mcEntityId) {
        Mc264EntityGlow.onEntityRemoved(mcEntityId);
        Mc264EntityTextures.onEntityRemoved(mcEntityId);
        if (!hasAnyOverride || mcEntityId == 0) {
            return;
        }
        Long mainKey = Long.valueOf(packKey(mcEntityId, WearablesCodec.HELD_ITEM_TINT_HAND_MAIN));
        Long offKey = Long.valueOf(packKey(mcEntityId, WearablesCodec.HELD_ITEM_TINT_HAND_OFF));
        synchronized (LOCK) {
            if (hasAny) {
                boolean changed = removeKeyLocked(mainKey);
                changed |= removeKeyLocked(offKey);
                if (changed) {
                    rebuildLocked();
                }
            }
            if (hasAnyTexture) {
                boolean tChanged = removeTexKeyLocked(mainKey);
                tChanged |= removeTexKeyLocked(offKey);
                if (tChanged) {
                    rebuildTexLocked();
                }
            }
        }
    }

    /** Periodic client-tick sweep that prunes entities discarded without {@code ClientLevel.removeEntity}. */
    static void onClientTick(Minecraft mc) {
        if (!hasAnyOverride || mc == null) {
            return;
        }
        if (++pruneTickCounter < PRUNE_INTERVAL_TICKS) {
            return;
        }
        pruneTickCounter = 0;
        ClientLevel level = mc.level;
        if (level == null) {
            reset();
            return;
        }
        IntPredicate alive = eid -> {
            Entity e = level.getEntity(eid);
            return e != null && !e.isRemoved();
        };
        pruneMissing(alive);
        if (hasAnyTexture) {
            long[] tKeys = texSnapshot.keys;
            int last = 0;
            for (int i = 0; i < tKeys.length; i++) {
                int eid = unpackEntityId(tKeys[i]);
                if ((i == 0 || eid != last) && !alive.test(eid)) {
                    synchronized (LOCK) {
                        boolean tc = removeTexKeyLocked(Long.valueOf(packKey(eid, WearablesCodec.HELD_ITEM_TINT_HAND_MAIN)));
                        tc |= removeTexKeyLocked(Long.valueOf(packKey(eid, WearablesCodec.HELD_ITEM_TINT_HAND_OFF)));
                        if (tc) rebuildTexLocked();
                    }
                }
                last = eid;
            }
        }
    }

    /** Removes all entries whose entity ID fails {@code isAlive}; returns the number of removed keys. */
    static int pruneMissing(IntPredicate isAlive) {
        if (!hasAny || isAlive == null) {
            return 0;
        }
        long[] keys = snapshot.keys;
        int[] dead = null;
        int deadCount = 0;
        int lastChecked = 0;
        boolean lastAlive = true;
        for (int i = 0; i < keys.length; i++) {
            int eid = unpackEntityId(keys[i]);
            if (i == 0 || eid != lastChecked) {
                lastChecked = eid;
                lastAlive = isAlive.test(eid);
                if (!lastAlive) {
                    if (dead == null) {
                        dead = new int[keys.length - i];
                    }
                    dead[deadCount++] = eid;
                }
            }
        }
        if (deadCount == 0) {
            return 0;
        }
        int removedKeys = 0;
        synchronized (LOCK) {
            for (int i = 0; i < deadCount; i++) {
                int eid = dead[i];
                if (removeKeyLocked(Long.valueOf(packKey(eid, WearablesCodec.HELD_ITEM_TINT_HAND_MAIN)))) {
                    removedKeys++;
                }
                if (removeKeyLocked(Long.valueOf(packKey(eid, WearablesCodec.HELD_ITEM_TINT_HAND_OFF)))) {
                    removedKeys++;
                }
            }
            if (removedKeys > 0) {
                rebuildLocked();
            }
        }
        return removedKeys;
    }

    private static boolean removeKeyLocked(Long keyObj) {
        LinkedHashMap<Integer, Integer> owners = BY_KEY.remove(keyObj);
        if (owners == null) {
            return false;
        }
        for (Integer slotObj : owners.keySet()) {
            decrementSlotLocked(slotObj);
        }
        return true;
    }

    private static void decrementSlotLocked(Integer slotObj) {
        totalEntries--;
        Integer cur = COUNT_BY_SLOT.get(slotObj);
        if (cur == null || cur.intValue() <= 1) {
            COUNT_BY_SLOT.remove(slotObj);
        } else {
            COUNT_BY_SLOT.put(slotObj, Integer.valueOf(cur.intValue() - 1));
        }
    }

    private static void rebuildLocked() {
        int n = BY_KEY.size();
        if (n == 0) {
            snapshot = EMPTY_SNAPSHOT;
            hasAny = false;
            hasAnyOverride = hasAnyTexture;
            hasAnyFpHook = hasAnyOverride || hasAnyFpOffset;
            return;
        }
        long[] keys = new long[n];
        int i = 0;
        for (Long k : BY_KEY.keySet()) {
            keys[i++] = k.longValue();
        }
        Arrays.sort(keys);
        int[] vals = new int[n];
        for (int j = 0; j < n; j++) {
            LinkedHashMap<Integer, Integer> owners = BY_KEY.get(Long.valueOf(keys[j]));
            Map.Entry<Integer, Integer> last = owners != null ? owners.lastEntry() : null;
            vals[j] = last != null ? last.getValue().intValue() : NO_TINT_ARGB;
        }
        snapshot = new Snapshot(keys, vals);
        hasAny = true;
        hasAnyOverride = true;
        hasAnyFpHook = true;
    }

    // -----------------------------------------------------------------------
    // ClassFileHooker callbacks (single volatile boolean read when inactive)
    // -----------------------------------------------------------------------

    /**
     * Redirect hook for {@code ItemStackRenderState.submit} inside
     * {@code FirstPersonHandsAndItemsRenderer.submitArmWithItem}.
     */
    public static void submitFirstPersonItem(
        ItemStackRenderState itemState,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        PlayerRenderState playerState,
        InteractionHand hand
    ) {
        if (!hasAnyFpHook || itemState == null || collector == null || hand == null) {
            if (itemState != null) {
                itemState.submit(poseStack, collector, lightCoords, overlayCoords, outlineColor);
            }
            return;
        }
        int handIdx = hand == InteractionHand.OFF_HAND
            ? WearablesCodec.HELD_ITEM_TINT_HAND_OFF
            : WearablesCodec.HELD_ITEM_TINT_HAND_MAIN;
        int tintArgb = NO_TINT_ARGB;
        Identifier overrideTex = null;
        if (hasAnyOverride) {
            int eid = 0;
            if (playerState != null && playerState.avatarRenderState != null) {
                AvatarRenderState ars = playerState.avatarRenderState;
                if (ars instanceof EntityRenderStateAccess acc) {
                    eid = acc.marrow$entityId();
                }
                if (eid == 0) {
                    eid = ars.id;
                }
            }
            if (eid == 0) {
                Minecraft mc = Minecraft.getInstance();
                if (mc != null && mc.player != null) {
                    eid = mc.player.getId();
                }
            }
            tintArgb = hasAny ? lookupTintArgb(eid, handIdx) : NO_TINT_ARGB;
            int texId = hasAnyTexture ? lookupTextureId(eid, handIdx) : 0;
            overrideTex = texId != 0 ? Mc264HeldCanvas.bindPooledTexture(texId, false) : null;
        }
        FirstPersonOffset fpOff = hasAnyFpOffset ? lookupFirstPersonOffset(handIdx) : null;
        if (fpOff != null && poseStack != null) {
            poseStack.pushPose();
            try {
                applyFirstPersonOffset(poseStack, fpOff);
                submitWithOverrides(itemState, poseStack, collector, lightCoords, overlayCoords, outlineColor,
                    tintArgb, overrideTex);
            } finally {
                poseStack.popPose();
            }
            return;
        }
        submitWithOverrides(itemState, poseStack, collector, lightCoords, overlayCoords, outlineColor,
            tintArgb, overrideTex);
    }

    /**
     * Redirect hook for {@code ItemStackRenderState.submit} inside
     * {@code ItemInHandLayer.submitArmWithItem} and {@code PlayerItemInHandLayer.renderItemHeldToEye}.
     */
    public static void submitThirdPersonItem(
        ItemStackRenderState itemState,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        ArmedEntityRenderState entityState,
        HumanoidArm arm
    ) {
        if (!hasAnyOverride || itemState == null || collector == null || entityState == null || arm == null) {
            if (itemState != null) {
                itemState.submit(poseStack, collector, lightCoords, overlayCoords, outlineColor);
            }
            return;
        }
        int eid = 0;
        if (entityState instanceof EntityRenderStateAccess acc) {
            eid = acc.marrow$entityId();
        }
        if (eid == 0 && entityState instanceof AvatarRenderState ars) {
            eid = ars.id;
        }
        int handIdx = arm == entityState.mainArm
            ? WearablesCodec.HELD_ITEM_TINT_HAND_MAIN
            : WearablesCodec.HELD_ITEM_TINT_HAND_OFF;
        int tintArgb = hasAny ? lookupTintArgb(eid, handIdx) : NO_TINT_ARGB;
        int texId = hasAnyTexture ? lookupTextureId(eid, handIdx) : 0;
        Identifier overrideTex = texId != 0 ? Mc264HeldCanvas.bindPooledTexture(texId, false) : null;
        submitWithOverrides(itemState, poseStack, collector, lightCoords, overlayCoords, outlineColor,
            tintArgb, overrideTex);
    }

    static void submitWithTint(
        ItemStackRenderState itemState,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        int tintArgb
    ) {
        if (tintArgb == NO_TINT_ARGB) {
            itemState.submit(poseStack, collector, lightCoords, overlayCoords, outlineColor);
            return;
        }
        if ((tintArgb >>> 24) == 0) {
            return;
        }
        itemState.submit(poseStack, wrapCollector(collector, tintArgb), lightCoords, overlayCoords, outlineColor);
    }

    /** Wraps {@code delegate} so submitted items, models, and custom geometry are multiplied by {@code tintArgb}. */
    static void submitWithOverrides(
        ItemStackRenderState itemState,
        PoseStack poseStack,
        SubmitNodeCollector collector,
        int lightCoords,
        int overlayCoords,
        int outlineColor,
        int tintArgb,
        Identifier overrideTex
    ) {
        if (tintArgb == NO_TINT_ARGB && overrideTex == null) {
            itemState.submit(poseStack, collector, lightCoords, overlayCoords, outlineColor);
            return;
        }
        if ((tintArgb >>> 24) == 0) {
            return;
        }
        itemState.submit(poseStack, wrapCollector(collector, tintArgb, overrideTex),
            lightCoords, overlayCoords, outlineColor);
    }

    static SubmitNodeCollector wrapCollector(SubmitNodeCollector delegate, int tintArgb) {
        return wrapCollector(delegate, tintArgb, null);
    }

    /** Wraps {@code delegate} with an optional multiplicative tint and/or shield/trident sheet texture override. */
    static SubmitNodeCollector wrapCollector(SubmitNodeCollector delegate, int tintArgb, Identifier overrideTex) {
        if (delegate == null || (tintArgb == NO_TINT_ARGB && overrideTex == null)) {
            return delegate;
        }
        return new TintedSubmitNodeCollector(delegate, tintArgb, overrideTex);
    }

    /**
     * Returns an {@link ItemQuads} copy where untinted (or out-of-range) quads point at
     * {@code fallbackIdx}, and when {@code forceTranslucent} is {@code true}, vanilla cutout item
     * sheets are upgraded to their translucent equivalents.
     */
    static ItemQuads remapQuads(ItemQuads src, int fallbackIdx, boolean forceTranslucent) {
        if (src == null || src.isEmpty()) {
            return src;
        }
        synchronized (QUAD_CACHE_LOCK) {
            CachedVariant[] existing = QUAD_CACHE.get(src);
            if (existing != null) {
                for (CachedVariant v : existing) {
                    if (v.fallbackIdx == fallbackIdx && v.translucent == forceTranslucent) {
                        return v.quads;
                    }
                }
            }
        }
        ItemQuads computed = buildRemappedQuads(src, fallbackIdx, forceTranslucent);
        synchronized (QUAD_CACHE_LOCK) {
            CachedVariant[] existing = QUAD_CACHE.get(src);
            CachedVariant entry = new CachedVariant(fallbackIdx, forceTranslucent, computed);
            if (existing == null) {
                if (QUAD_CACHE.size() >= MAX_QUAD_CACHE) {
                    QUAD_CACHE.clear();
                }
                QUAD_CACHE.put(src, new CachedVariant[] { entry });
            } else {
                for (CachedVariant v : existing) {
                    if (v.fallbackIdx == fallbackIdx && v.translucent == forceTranslucent) {
                        return v.quads;
                    }
                }
                if (existing.length < MAX_VARIANTS_PER_QUAD) {
                    CachedVariant[] next = Arrays.copyOf(existing, existing.length + 1);
                    next[existing.length] = entry;
                    QUAD_CACHE.put(src, next);
                } else {
                    CachedVariant[] next = Arrays.copyOf(existing, existing.length);
                    next[0] = entry;
                    QUAD_CACHE.put(src, next);
                }
            }
        }
        return computed;
    }

    private static ItemQuads buildRemappedQuads(ItemQuads src, int fallbackIdx, boolean forceTranslucent) {
        if (!forceTranslucent) {
            List<BakedQuad> solid = remapList(src.solid(), fallbackIdx, false);
            List<BakedQuad> trans = remapList(src.translucent(), fallbackIdx, false);
            if (solid == src.solid() && trans == src.translucent()) {
                return src;
            }
            if (trans.isEmpty()) {
                return new ItemQuads(solid, solid, List.of());
            }
            if (solid.isEmpty()) {
                return new ItemQuads(trans, List.of(), trans);
            }
            List<BakedQuad> all = remapList(src.all(), fallbackIdx, false);
            return new ItemQuads(all, solid, trans);
        }
        List<BakedQuad> all = src.all();
        List<BakedQuad> remapped = remapList(all, fallbackIdx, true);
        if (remapped == all) {
            return src;
        }
        List<BakedQuad> solid = new ArrayList<>();
        List<BakedQuad> trans = new ArrayList<>();
        for (int i = 0; i < remapped.size(); i++) {
            BakedQuad q = remapped.get(i);
            RenderType rt = q.materialInfo().itemRenderType();
            if (rt != null && rt.hasBlending()) {
                trans.add(q);
            } else {
                solid.add(q);
            }
        }
        if (trans.isEmpty()) {
            return new ItemQuads(remapped, remapped, List.of());
        }
        if (solid.isEmpty()) {
            return new ItemQuads(remapped, List.of(), remapped);
        }
        return new ItemQuads(remapped, List.copyOf(solid), List.copyOf(trans));
    }

    private static List<BakedQuad> remapList(List<BakedQuad> list, int fallbackIdx, boolean forceTranslucent) {
        int n = list.size();
        if (n == 0) {
            return list;
        }
        ArrayList<BakedQuad> out = null;
        for (int i = 0; i < n; i++) {
            BakedQuad q = list.get(i);
            BakedQuad mapped = remapQuad(q, fallbackIdx, forceTranslucent);
            if (mapped != q) {
                if (out == null) {
                    out = new ArrayList<>(n);
                    for (int j = 0; j < i; j++) {
                        out.add(list.get(j));
                    }
                }
                out.add(mapped);
            } else if (out != null) {
                out.add(q);
            }
        }
        return out != null ? List.copyOf(out) : list;
    }

    private static BakedQuad remapQuad(BakedQuad q, int fallbackIdx, boolean forceTranslucent) {
        BakedQuad.MaterialInfo mi = q.materialInfo();
        int ti = mi.tintIndex();
        int newTi = (!mi.isTinted() || ti < 0 || ti >= fallbackIdx) ? fallbackIdx : ti;
        RenderType rt = mi.itemRenderType();
        RenderType rtGlint = mi.itemGlintRenderType();
        RenderType rtGlintSpec = mi.itemGlintSpecialRenderType();
        if (forceTranslucent) {
            rt = toTranslucentItemRenderType(rt);
            rtGlint = toTranslucentItemRenderType(rtGlint);
            rtGlintSpec = toTranslucentItemRenderType(rtGlintSpec);
        }
        if (newTi == ti
            && rt == mi.itemRenderType()
            && rtGlint == mi.itemGlintRenderType()
            && rtGlintSpec == mi.itemGlintSpecialRenderType()) {
            return q;
        }
        BakedQuad.MaterialInfo newMi = new BakedQuad.MaterialInfo(
            mi.sprite(),
            mi.layer(),
            rt,
            rtGlint,
            rtGlintSpec,
            newTi,
            mi.shadeDirectionOverride(),
            mi.lightEmission()
        );
        return new BakedQuad(
            q.position0(),
            q.position1(),
            q.position2(),
            q.position3(),
            q.packedUV0(),
            q.packedUV1(),
            q.packedUV2(),
            q.packedUV3(),
            q.direction(),
            newMi
        );
    }

    private static final int MAX_TRANSLUCENT_RT_CACHE = 512;
    private static final Object TRANSLUCENT_RT_LOCK = new Object();
    private static final WeakHashMap<RenderType, RenderType> TRANSLUCENT_RT_CACHE = new WeakHashMap<>();

    /** Lazy {@link java.lang.invoke.VarHandle} access to {@code RenderType}'s name and {@code Sampler0} texture. */
    private static final class RenderTypeAccess {
        static final java.lang.invoke.VarHandle RT_NAME;
        static final java.lang.invoke.VarHandle RT_STATE;
        static final java.lang.invoke.VarHandle RS_TEXTURES;
        static final java.lang.invoke.VarHandle TB_LOCATION;

        static {
            java.lang.invoke.VarHandle name = null;
            java.lang.invoke.VarHandle state = null;
            java.lang.invoke.VarHandle textures = null;
            java.lang.invoke.VarHandle location = null;
            try {
                java.lang.invoke.MethodHandles.Lookup self = java.lang.invoke.MethodHandles.lookup();
                java.lang.invoke.MethodHandles.Lookup rtl =
                    java.lang.invoke.MethodHandles.privateLookupIn(RenderType.class, self);
                Class<?> rsCls = net.minecraft.client.renderer.rendertype.RenderSetup.class;
                java.lang.invoke.MethodHandles.Lookup rsl =
                    java.lang.invoke.MethodHandles.privateLookupIn(rsCls, self);
                Class<?> tbCls = Class.forName(
                    "net.minecraft.client.renderer.rendertype.RenderSetup$TextureBinding",
                    false, rsCls.getClassLoader());
                java.lang.invoke.MethodHandles.Lookup tbl =
                    java.lang.invoke.MethodHandles.privateLookupIn(tbCls, self);
                name = rtl.findVarHandle(RenderType.class, "name", String.class);
                state = rtl.findVarHandle(RenderType.class, "state", rsCls);
                textures = rsl.findVarHandle(rsCls, "textures", Map.class);
                location = tbl.findVarHandle(tbCls, "location", Identifier.class);
            } catch (ReflectiveOperationException | RuntimeException ignored) {
                name = null;
                state = null;
                textures = null;
                location = null;
            }
            RT_NAME = name;
            RT_STATE = state;
            RS_TEXTURES = textures;
            TB_LOCATION = location;
        }
    }

    /**
     * Upgrades an opaque or cutout entity, armor, banner, or item {@link RenderType} to its
     * translucent equivalent sharing the same {@code Sampler0} texture. Already-blended, outline,
     * and unrecognized render types are returned unchanged.
     */
    static RenderType toTranslucentModelRenderType(RenderType rt) {
        if (rt == null || rt.isOutline()) {
            return rt;
        }
        if (rt == RenderTypes.bannerPattern(Sheets.SHIELD_SHEET)) {
            return RenderTypes.entityTranslucent(Sheets.SHIELD_SHEET);
        }
        if (rt == RenderTypes.bannerPattern(Sheets.BANNER_SHEET)) {
            return RenderTypes.entityTranslucent(Sheets.BANNER_SHEET);
        }
        if (rt.hasBlending()) {
            return rt;
        }
        RenderType itemMapped = toTranslucentItemRenderType(rt);
        if (itemMapped != rt) {
            return itemMapped;
        }
        synchronized (TRANSLUCENT_RT_LOCK) {
            RenderType cached = TRANSLUCENT_RT_CACHE.get(rt);
            if (cached != null) {
                return cached;
            }
        }
        RenderType mapped = computeTranslucentModelRenderType(rt);
        synchronized (TRANSLUCENT_RT_LOCK) {
            if (TRANSLUCENT_RT_CACHE.size() >= MAX_TRANSLUCENT_RT_CACHE) {
                TRANSLUCENT_RT_CACHE.clear();
            }
            TRANSLUCENT_RT_CACHE.put(rt, mapped);
        }
        return mapped;
    }

    private static RenderType computeTranslucentModelRenderType(RenderType rt) {
        if (RenderTypeAccess.RT_NAME == null) {
            return rt;
        }
        String name = (String) RenderTypeAccess.RT_NAME.get(rt);
        if (name == null) {
            return rt;
        }
        Object state = RenderTypeAccess.RT_STATE.get(rt);
        if (state == null) {
            return rt;
        }
        Map<?, ?> textures = (Map<?, ?>) RenderTypeAccess.RS_TEXTURES.get(state);
        if (textures == null) {
            return rt;
        }
        Object binding = textures.get("Sampler0");
        if (binding == null) {
            return rt;
        }
        Identifier tex = (Identifier) RenderTypeAccess.TB_LOCATION.get(binding);
        if (tex == null) {
            return rt;
        }
        RenderType candidate = switch (name) {
            case "entity_solid", "entity_solid_glint", "entity_solid_z_offset_forward", "entity_cutout_cull" ->
                RenderTypes.entityTranslucentCull(tex);
            case "entity_cutout", "entity_cutout_z_offset", "entity_cutout_dissolve",
                 "armor_cutout_no_cull", "armor_cutout_no_cull_glint",
                 "armor_trim", "armor_trim_decal", "wolf_armor_cracks" ->
                RenderTypes.entityTranslucent(tex, rt.outline().isPresent());
            case "banner_pattern" -> RenderTypes.entityTranslucent(tex);
            case "item_cutout" -> RenderTypes.itemTranslucent(tex);
            case "item_cutout_glint" -> RenderTypes.itemTranslucentGlint(tex);
            case "item_cutout_glint_special" -> RenderTypes.itemTranslucentGlintSpecial(tex);
            default -> rt;
        };
        if (candidate != rt
            && (candidate.format() != rt.format() || candidate.primitiveTopology() != rt.primitiveTopology())) {
            return rt;
        }
        return candidate;
    }

    static RenderType toTranslucentItemRenderType(RenderType rt) {
        if (rt == null || rt.hasBlending()) {
            return rt;
        }
        if (rt == Sheets.cutoutItemSheet()) return Sheets.translucentItemSheet();
        if (rt == Sheets.cutoutItemGlintSheet()) return Sheets.translucentItemGlintSheet();
        if (rt == Sheets.cutoutItemGlintSpecialSheet()) return Sheets.translucentItemGlintSpecialSheet();
        if (rt == Sheets.cutoutBlockItemSheet()) return Sheets.translucentBlockItemSheet();
        if (rt == Sheets.cutoutBlockItemGlintSheet()) return Sheets.translucentBlockItemGlintSheet();
        if (rt == Sheets.cutoutBlockItemGlintSpecialSheet()) return Sheets.translucentBlockItemGlintSpecialSheet();
        return rt;
    }

    private static int[] multiplyTintLayersWithFallback(int[] tintLayers, int tintArgb) {
        int baseLen = tintLayers != null ? tintLayers.length : 0;
        int[] out = new int[baseLen + 1];
        for (int i = 0; i < baseLen; i++) {
            out[i] = LayeredModelCodec.multiplyArgb(tintLayers[i], tintArgb);
        }
        out[baseLen] = tintArgb;
        return out;
    }

    private static class TintedOrderedCollector implements OrderedSubmitNodeCollector {
        private final OrderedSubmitNodeCollector delegate;
        final int tintArgb;
        final Identifier overrideTex;
        private final int order;
        private final boolean translucent;

        TintedOrderedCollector(OrderedSubmitNodeCollector delegate, int tintArgb, Identifier overrideTex, int order) {
            this.delegate = delegate;
            this.tintArgb = tintArgb;
            this.overrideTex = overrideTex;
            this.order = order;
            this.translucent = (tintArgb >>> 24) < 0xFF;
        }

        @Override
        public void submitShadow(PoseStack poseStack, float radius, List<EntityRenderState.ShadowPiece> pieces) {
            delegate.submitShadow(poseStack, radius, pieces);
        }

        @Override
        public void submitNameTag(
            PoseStack poseStack, Vec3 pos, int yOffset, Component text,
            boolean seeThrough, int lightCoords, CameraRenderState camera
        ) {
            delegate.submitNameTag(poseStack, pos, yOffset, text, seeThrough, lightCoords, camera);
        }

        @Override
        public void submitText(
            PoseStack poseStack, float x, float y, FormattedCharSequence text, boolean dropShadow,
            Font.DisplayMode displayMode, int lightCoords, int color, int backgroundColor, int outlineColor
        ) {
            delegate.submitText(poseStack, x, y, text, dropShadow, displayMode, lightCoords,
                color, backgroundColor, outlineColor);
        }

        @Override
        public void submitTextBackground(
            PoseStack poseStack, float x0, float y0, float x1, float y1,
            int color, Font.DisplayMode displayMode, int lightCoords
        ) {
            delegate.submitTextBackground(poseStack, x0, y0, x1, y1, color, displayMode, lightCoords);
        }

        @Override
        public void submitFlame(PoseStack poseStack, EntityRenderState state, Quaternionf rotation) {
            delegate.submitFlame(poseStack, state, rotation);
        }

        @Override
        public void submitLeash(PoseStack poseStack, EntityRenderState.LeashState leashState) {
            delegate.submitLeash(poseStack, leashState);
        }

        @Override
        public <S> void submitModel(
            Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
            int lightCoords, int overlayCoords, int tintedColor, UvMapping uvMapping, int outlineColor
        ) {
            if (renderType != null && renderType.isOutline()) {
                delegate.submitModel(model, state, poseStack, renderType, lightCoords, overlayCoords,
                    tintedColor, uvMapping, outlineColor);
                return;
            }
            if (overrideTex != null && isSupportedSpecialModel(model)) {
                int color = tintArgb == NO_TINT_ARGB ? tintedColor : LayeredModelCodec.multiplyArgb(tintedColor, tintArgb);
                if (order > 0) {
                    if (renderType == RenderTypes.patternedShieldGlint()) {
                        delegate.submitModel(model, state, poseStack, renderType, lightCoords, overlayCoords,
                            color, null, outlineColor);
                    }
                    return;
                }
                RenderType ovRt;
                if (isSolidGlintRenderType(renderType)) {
                    ovRt = RenderTypes.entitySolidGlint(overrideTex);
                } else if (translucent) {
                    ovRt = RenderTypes.entityTranslucent(overrideTex);
                } else {
                    ovRt = RenderTypes.entityCutout(overrideTex);
                }
                delegate.submitModel(model, state, poseStack, ovRt, lightCoords, overlayCoords,
                    color, null, outlineColor);
                return;
            }
            if (tintArgb == NO_TINT_ARGB) {
                delegate.submitModel(model, state, poseStack, renderType, lightCoords, overlayCoords,
                    tintedColor, uvMapping, outlineColor);
                return;
            }
            RenderType effectiveRt = (translucent && renderType != null)
                ? toTranslucentModelRenderType(renderType)
                : renderType;
            int color = LayeredModelCodec.multiplyArgb(tintedColor, tintArgb);
            delegate.submitModel(model, state, poseStack, effectiveRt, lightCoords, overlayCoords,
                color, uvMapping, outlineColor);
        }

        @Override
        public <S> void submitModel(
            Model<? super S> model, S state, PoseStack poseStack, Identifier texture,
            int lightCoords, int overlayCoords, int outlineColor
        ) {
            if (translucent) {
                RenderType rt = model.renderType(texture);
                if (rt != null && !rt.hasBlending()) {
                    rt = RenderTypes.entityTranslucent(texture);
                }
                submitModel(model, state, poseStack, rt, lightCoords, overlayCoords,
                    NO_TINT_ARGB, null, outlineColor);
                return;
            }
            OrderedSubmitNodeCollector.super.submitModel(
                model, state, poseStack, texture, lightCoords, overlayCoords, outlineColor);
        }

        @Override
        public <S> void submitModel(
            Model<S> model, S state, PoseStack poseStack, int lightCoords, int overlayCoords,
            int tintedColor, SpriteId spriteId, SpriteGetter sprites, int outlineColor
        ) {
            if (overrideTex != null && isSupportedSpecialModel(model)) {
                submitModel(model, state, poseStack, (RenderType) null, lightCoords, overlayCoords,
                    tintedColor, null, outlineColor);
                return;
            }
            if (translucent) {
                RenderType rt = spriteId.renderType(model.renderType());
                if (rt != null && !rt.hasBlending()) {
                    rt = RenderTypes.entityTranslucent(spriteId.atlasLocation());
                }
                submitModel(model, state, poseStack, rt, lightCoords, overlayCoords,
                    tintedColor, sprites.get(spriteId), outlineColor);
                return;
            }
            OrderedSubmitNodeCollector.super.submitModel(
                model, state, poseStack, lightCoords, overlayCoords, tintedColor, spriteId, sprites, outlineColor);
        }

        @Override
        public <S> void submitCrumblingOverlay(
            Model<? super S> model, S state, PoseStack poseStack, RenderType renderType,
            int lightCoords, int overlayCoords, int tintedColor,
            ModelFeatureRenderer.CrumblingOverlay crumblingOverlay
        ) {
            delegate.submitCrumblingOverlay(model, state, poseStack, renderType, lightCoords, overlayCoords,
                LayeredModelCodec.multiplyArgb(tintedColor, tintArgb), crumblingOverlay);
        }

        @Override
        public void submitMovingBlock(PoseStack poseStack, MovingBlockRenderState state, int lightCoords) {
            delegate.submitMovingBlock(poseStack, state, lightCoords);
        }

        @Override
        public void submitBlockModel(
            PoseStack poseStack, RenderType renderType, List<BlockStateModelPart> parts,
            int[] tintLayers, int lightCoords, int overlayCoords, int outlineColor
        ) {
            int[] outTints = tintLayers;
            if (tintLayers != null && tintLayers.length > 0) {
                outTints = new int[tintLayers.length];
                for (int i = 0; i < tintLayers.length; i++) {
                    outTints[i] = LayeredModelCodec.multiplyArgb(tintLayers[i], tintArgb);
                }
            }
            delegate.submitBlockModel(poseStack, renderType, parts, outTints, lightCoords, overlayCoords, outlineColor);
        }

        @Override
        public void submitBreakingBlockModel(
            PoseStack poseStack, List<BlockStateModelPart> parts, int progress, boolean flag
        ) {
            delegate.submitBreakingBlockModel(poseStack, parts, progress, flag);
        }

        @Override
        public void submitShapeOutline(
            PoseStack poseStack, VoxelShape shape, RenderType renderType, int color, float lineWidth, boolean flag
        ) {
            delegate.submitShapeOutline(poseStack, shape, renderType, color, lineWidth, flag);
        }

        @Override
        public void submitItem(
            PoseStack poseStack, ItemDisplayContext displayContext, int lightCoords, int overlayCoords,
            int outlineColor, int[] tintLayers, ItemQuads quads, ItemStackRenderState.FoilType foilType
        ) {
            if (tintArgb == NO_TINT_ARGB || quads == null || quads.isEmpty()) {
                delegate.submitItem(poseStack, displayContext, lightCoords, overlayCoords,
                    outlineColor, tintLayers, quads, foilType);
                return;
            }
            int fallbackIdx = tintLayers != null ? tintLayers.length : 0;
            int[] outTints = multiplyTintLayersWithFallback(tintLayers, tintArgb);
            ItemQuads outQuads = remapQuads(quads, fallbackIdx, translucent);
            delegate.submitItem(poseStack, displayContext, lightCoords, overlayCoords,
                outlineColor, outTints, outQuads, foilType);
        }

        @Override
        public void submitCustomGeometry(
            PoseStack poseStack, RenderType renderType, SubmitNodeCollector.CustomGeometryRenderer renderer
        ) {
            if (tintArgb == NO_TINT_ARGB || renderer == null || (renderType != null && renderType.isOutline())) {
                delegate.submitCustomGeometry(poseStack, renderType, renderer);
                return;
            }
            final int argb = this.tintArgb;
            RenderType effectiveRt = (translucent && renderType != null)
                ? toTranslucentModelRenderType(renderType)
                : renderType;
            delegate.submitCustomGeometry(poseStack, effectiveRt,
                (pose, vc) -> renderer.render(pose, new TintedVertexConsumer(vc, argb)));
        }

        @Override
        public void submitQuadParticleGroup(QuadParticleRenderState state) {
            delegate.submitQuadParticleGroup(state);
        }

        @Override
        public void submitGizmoPrimitives(
            DrawableGizmoPrimitives.Group group, CameraRenderState camera, boolean flag
        ) {
            delegate.submitGizmoPrimitives(group, camera, flag);
        }
    }

    private static final class TintedSubmitNodeCollector extends TintedOrderedCollector implements SubmitNodeCollector {
        private final SubmitNodeCollector root;

        TintedSubmitNodeCollector(SubmitNodeCollector root, int tintArgb, Identifier overrideTex) {
            super(root, tintArgb, overrideTex, 0);
            this.root = root;
        }

        @Override
        public OrderedSubmitNodeCollector order(int order) {
            return new TintedOrderedCollector(root.order(order), tintArgb, overrideTex, order);
        }
    }

    static final class TintedVertexConsumer implements VertexConsumer {
        private final VertexConsumer delegate;
        private final int tintArgb;
        private final int ta;
        private final int tr;
        private final int tg;
        private final int tb;

        TintedVertexConsumer(VertexConsumer delegate, int tintArgb) {
            this.delegate = delegate;
            this.tintArgb = tintArgb;
            this.ta = (tintArgb >>> 24) & 0xFF;
            this.tr = (tintArgb >>> 16) & 0xFF;
            this.tg = (tintArgb >>> 8) & 0xFF;
            this.tb = tintArgb & 0xFF;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            delegate.addVertex(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            delegate.setColor(
                ((r & 0xFF) * tr + 127) / 255,
                ((g & 0xFF) * tg + 127) / 255,
                ((b & 0xFF) * tb + 127) / 255,
                ((a & 0xFF) * ta + 127) / 255
            );
            return this;
        }

        @Override
        public VertexConsumer setColor(int argb) {
            delegate.setColor(LayeredModelCodec.multiplyArgb(argb, tintArgb));
            return this;
        }

        @Override
        public void addVertex(
            float x, float y, float z, int color, float u, float v,
            int overlayCoords, int lightCoords, float nx, float ny, float nz
        ) {
            delegate.addVertex(x, y, z, LayeredModelCodec.multiplyArgb(color, tintArgb),
                u, v, overlayCoords, lightCoords, nx, ny, nz);
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            delegate.setUv(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            delegate.setUv1(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            delegate.setUv2(u, v);
            return this;
        }

        @Override
        public VertexConsumer setUv3(float u, float v) {
            delegate.setUv3(u, v);
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            delegate.setNormal(x, y, z);
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float width) {
            delegate.setLineWidth(width);
            return this;
        }
    }
}
