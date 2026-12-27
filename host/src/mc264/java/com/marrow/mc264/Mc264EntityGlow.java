package com.marrow.mc264;

import com.marrow.hostcore.ClientVfxCodec;
import com.marrow.hostcore.HostCallCodec;
import java.util.Arrays;
import java.util.HashMap;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.TreeMap;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.PlayerTeam;

/**
 * Client-only, per-mod-slot entity glowing outline, hidden, and invisibility render overrides
 * ({@code Gpu.set_entity_glow_overrides} / {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_GLOW_OVERRIDES},
 * {@code Gpu.set_entity_hidden_overrides} /
 * {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES}, and
 * {@code Gpu.set_entity_invisible_overrides} /
 * {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES}).
 *
 * <p>Each override set is backed by an immutable sorted {@code int[]} union snapshot and a
 * {@code volatile boolean} fast-path so {@code Minecraft.shouldEntityAppearGlowing},
 * {@code EntityRenderDispatcher.shouldRender}, {@code EntityRenderer.extractRenderState}, and
 * {@code LivingEntityRenderer} stay zero-allocation and lock-free without mutating any
 * {@link Entity}'s {@code SynchedEntityData}.
 * Auto-cleared on slot disable/quarantine/trap/unload, world swap, disconnect, and shutdown.
 */
public final class Mc264EntityGlow {
    /** No active invisibility render override for an entity. */
    static final int INVIS_NONE = 0;
    /** Force the renderer to treat an entity as invisible. */
    static final int INVIS_FORCE_INVISIBLE = 1;
    /** Force the renderer to treat an entity as visible (wins over {@link #INVIS_FORCE_INVISIBLE} across slots). */
    static final int INVIS_FORCE_VISIBLE = -1;

    private static final int[] EMPTY_IDS = new int[0];
    private static final OverrideSet GLOW = new OverrideSet(new Object());
    private static final OverrideSet HIDDEN = new OverrideSet(new Object());
    private static final Object INVIS_LOCK = new Object();
    private static final OverrideSet FORCE_INVISIBLE = new OverrideSet(INVIS_LOCK);
    private static final OverrideSet FORCE_VISIBLE = new OverrideSet(INVIS_LOCK);
    private static volatile boolean hasAnyInvisibleOverride;
    private static final Object NAME_TAG_LOCK = new Object();
    private static final OverrideSet NAME_TAG_HIDDEN = new OverrideSet(NAME_TAG_LOCK);
    private static int nameTagHiddenTotalEntries;
    private static volatile boolean hasAnyNameTagHidden;
    private static final HashMap<Integer, TreeMap<Integer, SuffixEntry>> NAME_TAG_SUFFIX_BY_ENTITY = new HashMap<>();
    private static final HashMap<Integer, Integer> NAME_TAG_SUFFIX_COUNT_BY_SLOT = new HashMap<>();
    private static int nameTagSuffixTotalEntries;
    private static final SuffixSnapshot EMPTY_SUFFIX_SNAPSHOT = new SuffixSnapshot(new int[0], new SuffixEntry[0][]);
    private static volatile SuffixSnapshot suffixSnapshot = EMPTY_SUFFIX_SNAPSHOT;
    private static volatile boolean hasAnyNameTagSuffix;
    /** Combined single {@code volatile boolean} fast path for {@link #onAfterExtractNameTags}. */
    private static volatile boolean hasAnyNameTagOverride;

    private Mc264EntityGlow() {}

    /** Lock-free, zero-allocation query called from {@code Minecraft.shouldEntityAppearGlowing}. */
    public static boolean shouldGlow(Entity entity) {
        return GLOW.containsEntity(entity);
    }

    /** Pure glow entity-ID lookup shared with unit tests (no Minecraft bootstrap needed). */
    static boolean shouldGlowId(int mcEntityId) {
        return GLOW.containsId(mcEntityId);
    }

    /** Lock-free, zero-allocation query called from {@code EntityRenderDispatcher.shouldRender}. */
    public static boolean shouldHide(Entity entity) {
        return HIDDEN.containsEntity(entity);
    }

    /** Pure hidden entity-ID lookup shared with unit tests (no Minecraft bootstrap needed). */
    static boolean shouldHideId(int mcEntityId) {
        return HIDDEN.containsId(mcEntityId);
    }

    /** Returns the current immutable sorted hidden-entity union snapshot for unit-test identity checks. */
    static int[] hiddenSnapshotForTest() {
        return HIDDEN.unionSorted;
    }

    /**
     * Lock-free, zero-allocation redirect target for {@code Entity.isInvisible()} in
     * {@code EntityRenderer.extractRenderState}. Does not mutate {@code entity}.
     */
    public static boolean isEntityInvisibleForRender(Entity entity) {
        if (!hasAnyInvisibleOverride) {
            return entity != null && entity.isInvisible();
        }
        if (entity == null) return false;
        int ov = invisibleOverrideId(entity.getId());
        if (ov != INVIS_NONE) {
            return ov > 0;
        }
        return entity.isInvisible();
    }

    /**
     * Lock-free, zero-allocation redirect target for {@code LivingEntity.isInvisibleTo(Player)} in
     * {@code LivingEntityRenderer.extractRenderState} and {@code LivingEntityRenderer.shouldShowName}.
     * Mirrors vanilla {@code Entity.isInvisibleTo(Player)} (spectators and same-team players with
     * {@code canSeeFriendlyInvisibles} still see force-invisible entities as translucent) without
     * mutating {@code entity}.
     */
    public static boolean isEntityInvisibleToForRender(LivingEntity entity, Player player) {
        if (!hasAnyInvisibleOverride) {
            return entity != null && entity.isInvisibleTo(player);
        }
        if (entity == null) return false;
        int ov = invisibleOverrideId(entity.getId());
        if (ov == INVIS_NONE) {
            return entity.isInvisibleTo(player);
        }
        if (ov < 0) {
            return false;
        }
        if (player != null) {
            if (player.isSpectator()) {
                return false;
            }
            PlayerTeam team = entity.getTeam();
            if (team != null && player.getTeam() == team && team.canSeeFriendlyInvisibles()) {
                return false;
            }
        }
        return true;
    }

    /**
     * Pure invisibility override lookup shared with unit tests. Returns {@link #INVIS_FORCE_VISIBLE}
     * ({@code -1}), {@link #INVIS_FORCE_INVISIBLE} ({@code 1}), or {@link #INVIS_NONE} ({@code 0}).
     * Across slots, force-visible wins over force-invisible.
     */
    static int invisibleOverrideId(int mcEntityId) {
        if (!hasAnyInvisibleOverride) return INVIS_NONE;
        if (FORCE_VISIBLE.containsId(mcEntityId)) return INVIS_FORCE_VISIBLE;
        if (FORCE_INVISIBLE.containsId(mcEntityId)) return INVIS_FORCE_INVISIBLE;
        return INVIS_NONE;
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_GLOW_OVERRIDES}. */
    static int syncSetEntityGlowOverrides(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) return -1;
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncSetEntityGlowOverridesUnchecked(ad, in, inLen, out, outCap);
    }

    /** Thread-check-free glow handler shared with unit tests. */
    static int syncSetEntityGlowOverridesUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return GLOW.syncSetUnchecked(ad, ClientVfxCodec.ENTITY_GLOW_MAX_PER_SLOT, false, in, inLen, out, outCap);
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_HIDDEN_OVERRIDES}. */
    static int syncSetEntityHiddenOverrides(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) return -1;
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncSetEntityHiddenOverridesUnchecked(ad, in, inLen, out, outCap);
    }

    /** Thread-check-free hidden handler shared with unit tests. */
    static int syncSetEntityHiddenOverridesUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        return HIDDEN.syncSetUnchecked(ad, ClientVfxCodec.ENTITY_HIDDEN_MAX_PER_SLOT, true, in, inLen, out, outCap);
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_SET_ENTITY_INVISIBLE_OVERRIDES}. */
    static int syncSetEntityInvisibleOverrides(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (out == null || outCap < 1) return -1;
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncSetEntityInvisibleOverridesUnchecked(ad, in, inLen, out, outCap);
    }

    /**
     * Thread-check-free invisibility override handler shared with unit tests.
     * Wire layout: {@code slot: u32, count: u32, invisible: u8 (0|1), reserved: u8[7] (0), ids: u64[count]}.
     */
    static int syncSetEntityInvisibleOverridesUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int hdr = ClientVfxCodec.ENTITY_INVISIBLE_SYNC_HEADER_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 1) return -1;
        int slot = HostCallCodec.getLe32(in, 0);
        int count = HostCallCodec.getLe32(in, 4);
        int invisByte = in[8] & 0xFF;
        if (slot < 0 || count < 0 || count > ClientVfxCodec.ENTITY_INVISIBLE_MAX_PER_SLOT
            || inLen != hdr + count * 8 || invisByte > 1) {
            return -1;
        }
        for (int i = 9; i < hdr; i++) {
            if (in[i] != 0) return -1;
        }
        boolean invisible = invisByte == 1;
        int[] sorted = decodeEntityIds(ad, in, hdr, count);
        OverrideSet target = invisible ? FORCE_INVISIBLE : FORCE_VISIBLE;
        OverrideSet opposite = invisible ? FORCE_VISIBLE : FORCE_INVISIBLE;
        synchronized (INVIS_LOCK) {
            target.replaceSlotLocked(slot, sorted);
            if (sorted.length > 0) {
                opposite.removeIdsFromSlotLocked(slot, sorted);
            }
            hasAnyInvisibleOverride = FORCE_INVISIBLE.hasAny || FORCE_VISIBLE.hasAny;
        }
        out[0] = 1;
        return 1;
    }

    /**
     * Handles {@link ClientVfxCodec#SYNC_OP_ENTITY_USE_ITEM_SHOW}.
     * Wire layout: {@code entity: u64, hand: u8 (0|1), reserved: u8[7] (0)}.
     */
    static int syncEntityUseItemShow(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        int reqLen = ClientVfxCodec.ENTITY_USE_ITEM_SHOW_REQ_BYTES;
        if (in == null || inLen != reqLen || in.length < reqLen || out == null || outCap < 1) {
            return -1;
        }
        int hand = in[8] & 0xFF;
        if (hand > 1) return -1;
        for (int i = 9; i < reqLen; i++) {
            if (in[i] != 0) return -1;
        }
        if (ad == null || mc == null || !mc.isSameThread() || mc.level == null) {
            out[0] = 0;
            return 1;
        }
        long bits = HostCallCodec.getLe64(in, 0);
        if (bits == 0L || (bits >>> 32) == 0L) {
            out[0] = 0;
            return 1;
        }
        Entity entity = ad.resolveClientEntityForGlow(bits);
        if (entity == null || entity.level() != mc.level) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (tryShowEntityUseItem(entity, mc.player, hand) ? 1 : 0);
        return 1;
    }

    /**
     * Mirrors the client-side {@code LivingEntity.onSyncedDataUpdated(DATA_LIVING_ENTITY_FLAGS)}
     * copy when the held item arrived after the synced using-item flag (MC-238293), without
     * calling {@code startUsingItem} or touching {@code SynchedEntityData}.
     */
    static boolean tryShowEntityUseItem(Entity entity, Entity localPlayer, int hand) {
        if (hand != 0 && hand != 1) return false;
        if (!(entity instanceof LivingEntity living) || !(living instanceof LivingEntityUseItemAccess acc)) {
            return false;
        }
        if (entity == localPlayer || living.isRemoved() || !living.isAlive()) {
            return false;
        }
        InteractionHand targetHand = hand == 0 ? InteractionHand.MAIN_HAND : InteractionHand.OFF_HAND;
        if (!living.isUsingItem() || living.getUsedItemHand() != targetHand) {
            return false;
        }
        if (!living.getUseItem().isEmpty()) {
            return false;
        }
        ItemStack held = living.getItemInHand(targetHand);
        if (held == null || held.isEmpty()) {
            return false;
        }
        acc.marrow$setUseItem(held);
        acc.marrow$setUseItemRemaining(held.getUseDuration(living));
        return true;
    }

    /**
     * Lock-free, zero-allocation tail hook on
     * {@code EntityRenderer.extractNameTags(Entity, EntityRenderState, float, double, double)}.
     * Hide-only: clears both {@code state.nameTag} and {@code state.scoreText} when at least one
     * active mod slot hides {@code entity}'s name tag, leaving {@code distanceToCameraSq} and
     * {@code ENTITY_FLAG_NAME_TAG_HIDDEN} untouched.
     */
    public static void onAfterExtractNameTags(Entity entity, EntityRenderState state) {
        if (!hasAnyNameTagOverride || entity == null || state == null) {
            return;
        }
        int id = entity.getId();
        if (hasAnyNameTagHidden && NAME_TAG_HIDDEN.containsId(id)) {
            state.nameTag = null;
            state.scoreText = null;
            return;
        }
        if (hasAnyNameTagSuffix && state.nameTag != null) {
            SuffixEntry[] suffixes = lookupNameTagSuffixes(id);
            if (suffixes != null && suffixes.length > 0) {
                MutableComponent combined = null;
                for (SuffixEntry se : suffixes) {
                    int rgba = se.rgba();
                    if (rgba != 0 && (rgba & 0xFF) == 0) {
                        continue;
                    }
                    if (combined == null) {
                        combined = state.nameTag.copy();
                    }
                    MutableComponent part = Component.literal(se.text());
                    if (rgba != 0) {
                        part = part.withColor(rgba >>> 8);
                    }
                    combined.append(part);
                }
                if (combined != null) {
                    state.nameTag = combined;
                }
            }
        }
    }

    /** Pure name-tag-hidden entity-ID lookup shared with unit tests. */
    static boolean shouldHideNameTagId(int mcEntityId) {
        return hasAnyNameTagHidden && NAME_TAG_HIDDEN.containsId(mcEntityId);
    }

    static boolean hasAnyNameTagHidden() {
        return hasAnyNameTagHidden;
    }

    static int activeNameTagHiddenUnionSize() {
        return NAME_TAG_HIDDEN.unionSorted.length;
    }

    static int activeNameTagHiddenEntryCount() {
        synchronized (NAME_TAG_LOCK) {
            return nameTagHiddenTotalEntries;
        }
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_ENTITY_NAME_TAG_SET_HIDDEN}. */
    static int syncEntityNameTagSetHidden(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        int reqLen = ClientVfxCodec.ENTITY_NAME_TAG_SET_HIDDEN_SYNC_BYTES;
        if (in == null || inLen != reqLen || in.length < reqLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 8);
        int hiddenByte = in[12] & 0xFF;
        if (slot < 0 || hiddenByte > 1 || in[13] != 0 || in[14] != 0 || in[15] != 0) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncEntityNameTagSetHiddenUnchecked(ad, in, inLen, out, outCap);
    }

    /**
     * Thread-check-free name-tag-hidden handler shared with unit tests.
     * Wire layout: {@code entity: u64, slot: u32, hidden: u8 (0|1), reserved: u8[3] (0)}.
     */
    static int syncEntityNameTagSetHiddenUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int reqLen = ClientVfxCodec.ENTITY_NAME_TAG_SET_HIDDEN_SYNC_BYTES;
        if (in == null || inLen != reqLen || in.length < reqLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 8);
        int hiddenByte = in[12] & 0xFF;
        if (slot < 0 || hiddenByte > 1 || in[13] != 0 || in[14] != 0 || in[15] != 0) {
            return -1;
        }
        long bits = HostCallCodec.getLe64(in, 0);
        if (bits == 0L) {
            out[0] = 0;
            return 1;
        }
        long gen = bits >>> 32;
        int mcId = 0;
        if (gen == 1L) {
            mcId = (int) bits;
        } else if (gen != 0L && ad != null) {
            Entity resolved = ad.resolveClientEntityForGlow(bits);
            if (resolved != null) mcId = resolved.getId();
        }
        if (mcId == 0) {
            out[0] = 0;
            return 1;
        }
        boolean hidden = hiddenByte == 1;
        boolean ok;
        synchronized (NAME_TAG_LOCK) {
            Integer key = Integer.valueOf(slot);
            int[] cur = NAME_TAG_HIDDEN.bySlot.get(key);
            if (hidden) {
                if (cur != null && Arrays.binarySearch(cur, mcId) >= 0) {
                    ok = true;
                } else if ((cur != null && cur.length >= ClientVfxCodec.ENTITY_NAME_TAG_HIDDEN_MAX_PER_SLOT)
                    || nameTagHiddenTotalEntries >= ClientVfxCodec.ENTITY_NAME_TAG_HIDDEN_MAX_GLOBAL) {
                    ok = false;
                } else {
                    int[] next = cur == null ? new int[1] : Arrays.copyOf(cur, cur.length + 1);
                    next[next.length - 1] = mcId;
                    Arrays.sort(next);
                    NAME_TAG_HIDDEN.bySlot.put(key, next);
                    nameTagHiddenTotalEntries++;
                    NAME_TAG_HIDDEN.rebuildLocked();
                    hasAnyNameTagHidden = NAME_TAG_HIDDEN.hasAny;
                    hasAnyNameTagOverride = hasAnyNameTagHidden || hasAnyNameTagSuffix;
                    ok = true;
                }
            } else {
                if (cur != null) {
                    int pos = Arrays.binarySearch(cur, mcId);
                    if (pos >= 0) {
                        if (cur.length == 1) {
                            NAME_TAG_HIDDEN.bySlot.remove(key);
                        } else {
                            int[] next = new int[cur.length - 1];
                            System.arraycopy(cur, 0, next, 0, pos);
                            System.arraycopy(cur, pos + 1, next, pos, cur.length - pos - 1);
                            NAME_TAG_HIDDEN.bySlot.put(key, next);
                        }
                        nameTagHiddenTotalEntries--;
                        NAME_TAG_HIDDEN.rebuildLocked();
                        hasAnyNameTagHidden = NAME_TAG_HIDDEN.hasAny;
                    hasAnyNameTagOverride = hasAnyNameTagHidden || hasAnyNameTagSuffix;
                    }
                }
                ok = true;
            }
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Clears all mod slots' hidden name-tag overrides (also called on client pack swap). */
    static void resetNameTagHidden() {
        if (!hasAnyNameTagHidden) {
            return;
        }
        synchronized (NAME_TAG_LOCK) {
            NAME_TAG_HIDDEN.resetLocked();
            nameTagHiddenTotalEntries = 0;
            hasAnyNameTagHidden = false;
            hasAnyNameTagOverride = hasAnyNameTagSuffix;
        }
    }

    /** Immutable name-tag suffix entry ({@code rgba} in {@code 0xRRGGBBAA} order). */
    record SuffixEntry(String text, int rgba) {}

    private record SuffixSnapshot(int[] ids, SuffixEntry[][] entries) {}

    static boolean hasAnyNameTagSuffix() {
        return hasAnyNameTagSuffix;
    }

    static int activeNameTagSuffixEntryCount() {
        synchronized (NAME_TAG_LOCK) {
            return nameTagSuffixTotalEntries;
        }
    }

    /** Lock-free lookup of ascending-slot-ordered suffixes for {@code mcEntityId}, or {@code null}. */
    static SuffixEntry[] lookupNameTagSuffixes(int mcEntityId) {
        if (!hasAnyNameTagSuffix || mcEntityId == 0) {
            return null;
        }
        SuffixSnapshot s = suffixSnapshot;
        int idx = Arrays.binarySearch(s.ids, mcEntityId);
        return idx >= 0 ? s.entries[idx] : null;
    }

    /**
     * Strictly decodes a {@code 0..=32}-byte UTF-8 name-tag suffix, rejecting malformed UTF-8,
     * NUL/C0 controls (including newlines), DEL ({@code 0x7F}), C1 controls ({@code U+0080..U+009F}),
     * and the legacy formatting section sign ({@code U+00A7}).
     */
    static String decodeNameTagSuffix(byte[] buf, int off, int len) {
        if (buf == null || off < 0 || len < 0 || len > ClientVfxCodec.ENTITY_NAME_TAG_SUFFIX_MAX_BYTES
            || off + len > buf.length) {
            return null;
        }
        if (len == 0) {
            return "";
        }
        final String decoded;
        try {
            decoded = StandardCharsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
                .decode(ByteBuffer.wrap(buf, off, len))
                .toString();
        } catch (CharacterCodingException ex) {
            return null;
        }
        for (int i = 0; i < decoded.length(); i++) {
            char c = decoded.charAt(i);
            if (c < 0x20 || c == 0x7F || (c >= 0x80 && c <= 0x9F) || c == '\u00A7') {
                return null;
            }
        }
        return decoded;
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_ENTITY_NAME_TAG_SET_SUFFIX}. */
    static int syncEntityNameTagSetSuffix(Mc264Adapter ad, Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        int hdr = ClientVfxCodec.ENTITY_NAME_TAG_SET_SUFFIX_SYNC_HDR_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 8);
        int textLen = in[16] & 0xFF;
        if (slot < 0 || textLen > ClientVfxCodec.ENTITY_NAME_TAG_SUFFIX_MAX_BYTES
            || in[17] != 0 || in[18] != 0 || in[19] != 0 || inLen != hdr + textLen) {
            return -1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        return syncEntityNameTagSetSuffixUnchecked(ad, in, inLen, out, outCap);
    }

    /**
     * Thread-check-free handler for {@link ClientVfxCodec#SYNC_OP_ENTITY_NAME_TAG_SET_SUFFIX}.
     * Wire layout: {@code entity: u64, slot: u32, rgba: u32, text_len: u8 (0..=32), reserved: u8[3] (0), text: u8[text_len]}.
     */
    static int syncEntityNameTagSetSuffixUnchecked(Mc264Adapter ad, byte[] in, int inLen, byte[] out, int outCap) {
        int hdr = ClientVfxCodec.ENTITY_NAME_TAG_SET_SUFFIX_SYNC_HDR_BYTES;
        if (in == null || inLen < hdr || in.length < inLen || out == null || outCap < 1) {
            return -1;
        }
        int slot = HostCallCodec.getLe32(in, 8);
        int rgba = HostCallCodec.getLe32(in, 12);
        int textLen = in[16] & 0xFF;
        if (slot < 0 || textLen > ClientVfxCodec.ENTITY_NAME_TAG_SUFFIX_MAX_BYTES
            || in[17] != 0 || in[18] != 0 || in[19] != 0 || inLen != hdr + textLen) {
            return -1;
        }
        String text = decodeNameTagSuffix(in, hdr, textLen);
        if (text == null) {
            return -1;
        }
        long bits = HostCallCodec.getLe64(in, 0);
        if (bits == 0L) {
            out[0] = 0;
            return 1;
        }
        long gen = bits >>> 32;
        int mcId = 0;
        if (gen == 1L) {
            mcId = (int) bits;
        } else if (gen != 0L && ad != null) {
            Entity resolved = ad.resolveClientEntityForGlow(bits);
            if (resolved != null) mcId = resolved.getId();
        }
        if (mcId == 0) {
            out[0] = 0;
            return 1;
        }
        boolean ok;
        synchronized (NAME_TAG_LOCK) {
            Integer eKey = Integer.valueOf(mcId);
            Integer sKey = Integer.valueOf(slot);
            TreeMap<Integer, SuffixEntry> bySlot = NAME_TAG_SUFFIX_BY_ENTITY.get(eKey);
            if (text.isEmpty()) {
                if (bySlot != null && bySlot.remove(sKey) != null) {
                    if (bySlot.isEmpty()) {
                        NAME_TAG_SUFFIX_BY_ENTITY.remove(eKey);
                    }
                    decSuffixSlotCountLocked(sKey);
                    nameTagSuffixTotalEntries--;
                    rebuildSuffixSnapshotLocked();
                }
                ok = true;
            } else {
                boolean exists = bySlot != null && bySlot.containsKey(sKey);
                if (!exists) {
                    int sc = NAME_TAG_SUFFIX_COUNT_BY_SLOT.getOrDefault(sKey, 0);
                    if (sc >= ClientVfxCodec.ENTITY_NAME_TAG_SUFFIX_MAX_PER_SLOT
                        || nameTagSuffixTotalEntries >= ClientVfxCodec.ENTITY_NAME_TAG_SUFFIX_MAX_GLOBAL) {
                        ok = false;
                    } else {
                        if (bySlot == null) {
                            bySlot = new TreeMap<>();
                            NAME_TAG_SUFFIX_BY_ENTITY.put(eKey, bySlot);
                        }
                        bySlot.put(sKey, new SuffixEntry(text, rgba));
                        NAME_TAG_SUFFIX_COUNT_BY_SLOT.put(sKey, sc + 1);
                        nameTagSuffixTotalEntries++;
                        rebuildSuffixSnapshotLocked();
                        ok = true;
                    }
                } else {
                    bySlot.put(sKey, new SuffixEntry(text, rgba));
                    rebuildSuffixSnapshotLocked();
                    ok = true;
                }
            }
        }
        out[0] = (byte) (ok ? 1 : 0);
        return 1;
    }

    /** Clears all mod slots' name-tag suffixes (also called on client pack swap). */
    static void resetNameTagSuffixes() {
        if (!hasAnyNameTagSuffix) {
            return;
        }
        synchronized (NAME_TAG_LOCK) {
            NAME_TAG_SUFFIX_BY_ENTITY.clear();
            NAME_TAG_SUFFIX_COUNT_BY_SLOT.clear();
            nameTagSuffixTotalEntries = 0;
            suffixSnapshot = EMPTY_SUFFIX_SNAPSHOT;
            hasAnyNameTagSuffix = false;
            hasAnyNameTagOverride = hasAnyNameTagHidden;
        }
    }

    private static void decSuffixSlotCountLocked(Integer sKey) {
        Integer cur = NAME_TAG_SUFFIX_COUNT_BY_SLOT.get(sKey);
        if (cur == null || cur <= 1) {
            NAME_TAG_SUFFIX_COUNT_BY_SLOT.remove(sKey);
        } else {
            NAME_TAG_SUFFIX_COUNT_BY_SLOT.put(sKey, cur - 1);
        }
    }

    private static void rebuildSuffixSnapshotLocked() {
        int n = NAME_TAG_SUFFIX_BY_ENTITY.size();
        if (n == 0) {
            suffixSnapshot = EMPTY_SUFFIX_SNAPSHOT;
            hasAnyNameTagSuffix = false;
            hasAnyNameTagOverride = hasAnyNameTagHidden;
            return;
        }
        int[] ids = new int[n];
        int i = 0;
        for (Integer k : NAME_TAG_SUFFIX_BY_ENTITY.keySet()) {
            ids[i++] = k.intValue();
        }
        Arrays.sort(ids);
        SuffixEntry[][] vals = new SuffixEntry[n][];
        for (int j = 0; j < n; j++) {
            TreeMap<Integer, SuffixEntry> m = NAME_TAG_SUFFIX_BY_ENTITY.get(Integer.valueOf(ids[j]));
            vals[j] = m.values().toArray(new SuffixEntry[0]);
        }
        suffixSnapshot = new SuffixSnapshot(ids, vals);
        hasAnyNameTagSuffix = true;
        hasAnyNameTagOverride = true;
    }


    /** Prunes a removed client entity from all slots' hidden name-tag overrides (called from {@code ClientLevel.removeEntity}). */
    static void onEntityRemoved(int mcEntityId) {
        if (!hasAnyNameTagOverride || mcEntityId == 0) {
            return;
        }
        synchronized (NAME_TAG_LOCK) {
            boolean changed = false;
            var it = NAME_TAG_HIDDEN.bySlot.entrySet().iterator();
            while (it.hasNext()) {
                var e = it.next();
                int[] cur = e.getValue();
                int pos = Arrays.binarySearch(cur, mcEntityId);
                if (pos < 0) continue;
                changed = true;
                nameTagHiddenTotalEntries--;
                if (cur.length == 1) {
                    it.remove();
                } else {
                    int[] next = new int[cur.length - 1];
                    System.arraycopy(cur, 0, next, 0, pos);
                    System.arraycopy(cur, pos + 1, next, pos, cur.length - pos - 1);
                    e.setValue(next);
                }
            }
            if (changed) {
                NAME_TAG_HIDDEN.rebuildLocked();
                hasAnyNameTagHidden = NAME_TAG_HIDDEN.hasAny;
                hasAnyNameTagOverride = hasAnyNameTagHidden || hasAnyNameTagSuffix;
            }
            TreeMap<Integer, SuffixEntry> sRemoved = NAME_TAG_SUFFIX_BY_ENTITY.remove(Integer.valueOf(mcEntityId));
            if (sRemoved != null) {
                for (Integer sKey : sRemoved.keySet()) {
                    decSuffixSlotCountLocked(sKey);
                }
                nameTagSuffixTotalEntries -= sRemoved.size();
                rebuildSuffixSnapshotLocked();
            }
        }
    }

    /** Thread-safely clears one mod slot's glowing, hidden, invisibility, and name-tag overrides. */
    static void clearSlot(int slot) {
        GLOW.clearSlot(slot);
        HIDDEN.clearSlot(slot);
        synchronized (INVIS_LOCK) {
            FORCE_INVISIBLE.clearSlotLocked(slot);
            FORCE_VISIBLE.clearSlotLocked(slot);
            hasAnyInvisibleOverride = FORCE_INVISIBLE.hasAny || FORCE_VISIBLE.hasAny;
        }
        synchronized (NAME_TAG_LOCK) {
            int[] removed = NAME_TAG_HIDDEN.bySlot.remove(Integer.valueOf(slot));
            if (removed != null) {
                nameTagHiddenTotalEntries -= removed.length;
                NAME_TAG_HIDDEN.rebuildLocked();
                hasAnyNameTagHidden = NAME_TAG_HIDDEN.hasAny;
                    hasAnyNameTagOverride = hasAnyNameTagHidden || hasAnyNameTagSuffix;
            }
        }
        if (hasAnyNameTagSuffix) {
            synchronized (NAME_TAG_LOCK) {
                Integer sKey = Integer.valueOf(slot);
                if (NAME_TAG_SUFFIX_COUNT_BY_SLOT.remove(sKey) != null) {
                    var it = NAME_TAG_SUFFIX_BY_ENTITY.entrySet().iterator();
                    while (it.hasNext()) {
                        TreeMap<Integer, SuffixEntry> m = it.next().getValue();
                        if (m.remove(sKey) != null) {
                            nameTagSuffixTotalEntries--;
                            if (m.isEmpty()) it.remove();
                        }
                    }
                    rebuildSuffixSnapshotLocked();
                }
            }
        }
        clearEntityHitboxesSlot(slot);
        clearOwnNameTagSlot(slot);
        clearNameTagStyleSlot(slot);
    }

    /** Thread-safely clears all mod slots' glowing, hidden, and invisibility overrides (world swap, disconnect, shutdown). */
    static void reset() {
        GLOW.reset();
        HIDDEN.reset();
        synchronized (INVIS_LOCK) {
            FORCE_INVISIBLE.resetLocked();
            FORCE_VISIBLE.resetLocked();
            hasAnyInvisibleOverride = false;
        }
        resetNameTagHidden();
        resetNameTagSuffixes();
    }

    static int activeUnionSize() {
        return GLOW.unionSorted.length;
    }

    static int activeHiddenUnionSize() {
        return HIDDEN.unionSorted.length;
    }

    static boolean hasAnyInvisibleOverride() {
        return hasAnyInvisibleOverride;
    }

    static int activeForceInvisibleUnionSize() {
        return FORCE_INVISIBLE.unionSorted.length;
    }

    static int activeForceVisibleUnionSize() {
        return FORCE_VISIBLE.unionSorted.length;
    }

    private static int[] decodeEntityIds(Mc264Adapter ad, byte[] in, int offset, int count) {
        if (count == 0) return EMPTY_IDS;
        int[] tmp = new int[count];
        int n = 0;
        for (int i = 0; i < count; i++) {
            long bits = HostCallCodec.getLe64(in, offset + i * 8);
            if (bits == 0L) continue;
            long gen = bits >>> 32;
            int mcId = 0;
            if (gen == 1L) {
                mcId = (int) bits;
            } else if (gen != 0L && ad != null) {
                Entity resolved = ad.resolveClientEntityForGlow(bits);
                if (resolved != null) mcId = resolved.getId();
            }
            if (mcId != 0) {
                tmp[n++] = mcId;
            }
        }
        if (n == 0) return EMPTY_IDS;
        int[] trimmed = n == tmp.length ? tmp : Arrays.copyOf(tmp, n);
        Arrays.sort(trimmed);
        return trimmed;
    }

    private static final class OverrideSet {
        private final Object lock;
        private final HashMap<Integer, int[]> bySlot = new HashMap<>();
        private volatile int[] unionSorted = EMPTY_IDS;
        private volatile boolean hasAny;

        OverrideSet(Object lock) {
            this.lock = lock;
        }

        boolean containsEntity(Entity entity) {
            if (!hasAny || entity == null) return false;
            return containsId(entity.getId());
        }

        boolean containsId(int mcEntityId) {
            if (!hasAny) return false;
            int[] snap = unionSorted;
            return snap.length > 0 && Arrays.binarySearch(snap, mcEntityId) >= 0;
        }

        int syncSetUnchecked(
            Mc264Adapter ad, int maxPerSlot, boolean rejectNegativeSlot,
            byte[] in, int inLen, byte[] out, int outCap
        ) {
            if (in == null || inLen < 8 || out == null || outCap < 1) return -1;
            int slot = HostCallCodec.getLe32(in, 0);
            int count = HostCallCodec.getLe32(in, 4);
            if ((rejectNegativeSlot && slot < 0) || count < 0 || count > maxPerSlot || inLen != 8 + count * 8) {
                return -1;
            }
            if (count == 0) {
                clearSlot(slot);
                out[0] = 1;
                return 1;
            }
            int[] sorted = decodeEntityIds(ad, in, 8, count);
            synchronized (lock) {
                replaceSlotLocked(slot, sorted);
            }
            out[0] = 1;
            return 1;
        }

        void replaceSlotLocked(int slot, int[] sorted) {
            if (sorted.length == 0) {
                clearSlotLocked(slot);
                return;
            }
            Integer key = Integer.valueOf(slot);
            if (Arrays.equals(bySlot.get(key), sorted)) {
                return;
            }
            bySlot.put(key, sorted);
            rebuildLocked();
        }

        void removeIdsFromSlotLocked(int slot, int[] sortedRemove) {
            Integer key = Integer.valueOf(slot);
            int[] cur = bySlot.get(key);
            if (cur == null || cur.length == 0) return;
            int kept = 0;
            int[] next = null;
            for (int i = 0; i < cur.length; i++) {
                int id = cur[i];
                if (Arrays.binarySearch(sortedRemove, id) >= 0) {
                    if (next == null) {
                        next = new int[cur.length - 1];
                        System.arraycopy(cur, 0, next, 0, i);
                        kept = i;
                    }
                } else if (next != null) {
                    next[kept++] = id;
                }
            }
            if (next == null) return;
            if (kept == 0) {
                bySlot.remove(key);
            } else {
                bySlot.put(key, kept == next.length ? next : Arrays.copyOf(next, kept));
            }
            rebuildLocked();
        }

        void clearSlot(int slot) {
            synchronized (lock) {
                clearSlotLocked(slot);
            }
        }

        void clearSlotLocked(int slot) {
            if (bySlot.remove(Integer.valueOf(slot)) != null) {
                rebuildLocked();
            }
        }

        void reset() {
            synchronized (lock) {
                resetLocked();
            }
        }

        void resetLocked() {
            if (!bySlot.isEmpty() || hasAny) {
                bySlot.clear();
                unionSorted = EMPTY_IDS;
                hasAny = false;
            }
        }

        private void rebuildLocked() {
            if (bySlot.isEmpty()) {
                unionSorted = EMPTY_IDS;
                hasAny = false;
                return;
            }
            HashSet<Integer> set = new HashSet<>();
            for (int[] arr : bySlot.values()) {
                for (int id : arr) set.add(Integer.valueOf(id));
            }
            if (set.isEmpty()) {
                unionSorted = EMPTY_IDS;
                hasAny = false;
                return;
            }
            int[] out = new int[set.size()];
            int i = 0;
            for (Integer id : set) out[i++] = id.intValue();
            Arrays.sort(out);
            unionSorted = out;
            hasAny = true;
        }
    }

    // ---- Per-mod-slot F3+B entity-hitbox query & replacement (Gpu.entity_hitboxes, SYNC_OP_ENTITY_HITBOXES = 431) ----

    private static final Object HITBOX_LOCK = new Object();
    private static final java.util.BitSet HITBOX_REPLACE_SLOTS = new java.util.BitSet();
    private static volatile boolean replaceEntityHitboxes;

    /**
     * {@code HEAD_VETO} hook on {@code EntityHitboxDebugRenderer.emitGizmos}: returns {@code true}
     * to suppress vanilla F3+B entity-hitbox rendering while any active mod slot has requested
     * {@code replace == true}, without modifying the player's saved debug-screen entry status.
     */
    public static boolean shouldSuppressEntityHitboxes() {
        return replaceEntityHitboxes;
    }

    /** Sets or clears one mod slot's entity-hitbox replacement flag. */
    static boolean setEntityHitboxesReplace(int slot, boolean replace) {
        if (slot < 0 || slot >= ClientVfxCodec.ENTITY_HITBOXES_MAX_MOD_SLOTS) {
            return false;
        }
        if (!replace && !replaceEntityHitboxes) {
            return true;
        }
        synchronized (HITBOX_LOCK) {
            if (replace) {
                HITBOX_REPLACE_SLOTS.set(slot);
                replaceEntityHitboxes = true;
            } else {
                HITBOX_REPLACE_SLOTS.clear(slot);
                replaceEntityHitboxes = !HITBOX_REPLACE_SLOTS.isEmpty();
            }
        }
        return true;
    }

    /** Thread-safely clears one mod slot's entity-hitbox replacement flag. */
    static void clearEntityHitboxesSlot(int slot) {
        if (!replaceEntityHitboxes || slot < 0 || slot >= ClientVfxCodec.ENTITY_HITBOXES_MAX_MOD_SLOTS) {
            return;
        }
        synchronized (HITBOX_LOCK) {
            HITBOX_REPLACE_SLOTS.clear(slot);
            replaceEntityHitboxes = !HITBOX_REPLACE_SLOTS.isEmpty();
        }
    }

    /** Clears all entity-hitbox replacement flags (disconnect, level drop, pack swap, client close, uninstall). */
    static void resetEntityHitboxes() {
        if (!replaceEntityHitboxes) {
            return;
        }
        synchronized (HITBOX_LOCK) {
            HITBOX_REPLACE_SLOTS.clear();
            replaceEntityHitboxes = false;
        }
    }

    /**
     * Handles {@link ClientVfxCodec#SYNC_OP_ENTITY_HITBOXES} (8-byte LE request:
     * {@code slot: u32, replace: u8, pad: u8[3]}; 1-byte bool reply reporting whether F3+B entity
     * hitboxes are currently enabled in the active client level).
     */
    static int syncEntityHitboxes(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        if (in == null || inLen != ClientVfxCodec.ENTITY_HITBOXES_SYNC_BYTES || out == null || outCap < 1) {
            return -1;
        }
        int slot = com.marrow.hostcore.PlayerOpsCodec.le32(in, 0);
        int repByte = in[4] & 0xFF;
        if (slot < 0 || slot >= ClientVfxCodec.ENTITY_HITBOXES_MAX_MOD_SLOTS
            || repByte > 1 || in[5] != 0 || in[6] != 0 || in[7] != 0) {
            out[0] = 0;
            return 1;
        }
        if (mc == null || !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        boolean replace = repByte == 1;
        if (mc.level == null) {
            if (!replace) {
                clearEntityHitboxesSlot(slot);
            }
            out[0] = 0;
            return 1;
        }
        setEntityHitboxesReplace(slot, replace);
        boolean shown = mc.debugEntries != null
            && mc.debugEntries.isCurrentlyEnabled(
                net.minecraft.client.gui.components.debug.DebugScreenEntries.ENTITY_HITBOXES);
        out[0] = (byte) (shown ? 1 : 0);
        return 1;
    }

    // ---- Per-mod-slot third-person own name tag (Gpu.set_own_name_tag) ----

    private static final HashSet<Integer> OWN_NAME_TAG_SLOTS = new HashSet<>();
    private static volatile boolean ownNameTagShown;

    /** Returns {@code true} when at least one active mod slot enables the local player's own name tag. */
    static boolean isOwnNameTagShown() {
        return ownNameTagShown;
    }

    /**
     * Pure fairness predicate for {@link #filterCameraEntityForNameTag}: only bypasses the
     * {@code entity != mc.getCameraEntity()} check when enabled, the camera entity is the local
     * player itself, the camera is not in first person, and the local player's own team does not
     * hide its tag ({@code NEVER} or {@code HIDE_FOR_OWN_TEAM}).
     */
    static boolean shouldBypassOwnCameraEntity(
        boolean shown,
        boolean camIsLocalPlayer,
        boolean isFirstPerson,
        net.minecraft.world.scores.Team.Visibility teamVisibility
    ) {
        if (!shown || !camIsLocalPlayer || isFirstPerson) {
            return false;
        }
        if (teamVisibility == null) {
            return true;
        }
        return teamVisibility != net.minecraft.world.scores.Team.Visibility.NEVER
            && teamVisibility != net.minecraft.world.scores.Team.Visibility.HIDE_FOR_OWN_TEAM;
    }

    /**
     * Redirects {@code Minecraft.getCameraEntity()} inside
     * {@code LivingEntityRenderer.shouldShowName(LivingEntity, double)} (also called via
     * {@code super.shouldShowName} from {@code AvatarRenderer.shouldShowName}). Single
     * {@code volatile boolean} fast path when idle.
     *
     * <p>Returns {@code null} only when {@code cam == mc.player} in third person and the local
     * player's own team allows showing its tag (since vanilla skips the team switch when
     * {@code entity == mc.player}). For any other entity {@code e != mc.player}, {@code e == null}
     * is identical to {@code e == mc.player} ({@code false}); when spectating another entity
     * ({@code cam != mc.player}), {@code cam} is returned unchanged. Hidden HUD, sneaking distance,
     * invisibility, {@code isVehicle()}, {@code entity_name_tag_set_hidden}, and
     * {@code entity_name_tag_set_suffix} continue to apply normally, and
     * {@code ENTITY_FLAG_NAME_TAG_HIDDEN} is unaffected.
     */
    public static Entity filterCameraEntityForNameTag(Minecraft mc) {
        if (mc == null) {
            return null;
        }
        Entity cam = mc.getCameraEntity();
        if (!ownNameTagShown || cam == null || cam != mc.player) {
            return cam;
        }
        boolean firstPerson = mc.options == null || mc.options.getCameraType().isFirstPerson();
        if (firstPerson) {
            return cam;
        }
        PlayerTeam team = mc.player.getTeam();
        net.minecraft.world.scores.Team.Visibility vis = team != null ? team.getNameTagVisibility() : null;
        return shouldBypassOwnCameraEntity(true, true, false, vis) ? null : cam;
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_SET_OWN_NAME_TAG} (8-byte LE request, 1-byte bool reply; {@code .Init}-safe). */
    static int syncSetOwnNameTag(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        int reqLen = ClientVfxCodec.SET_OWN_NAME_TAG_SYNC_BYTES;
        if (in == null || inLen != reqLen || in.length < reqLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = com.marrow.hostcore.PlayerOpsCodec.le32(in, 0);
        int flag = in[4] & 0xFF;
        if (flag > 1 || in[5] != 0 || in[6] != 0 || in[7] != 0) {
            out[0] = 0;
            return 1;
        }
        out[0] = (byte) (setOwnNameTag(slot, flag == 1) ? 1 : 0);
        return 1;
    }

    static boolean setOwnNameTag(int slot, boolean shown) {
        if (slot < 0 || slot >= ClientVfxCodec.ENTITY_HITBOXES_MAX_MOD_SLOTS) {
            return false;
        }
        if (!shown && !ownNameTagShown) {
            return true;
        }
        Integer key = Integer.valueOf(slot);
        synchronized (NAME_TAG_LOCK) {
            if (shown) {
                OWN_NAME_TAG_SLOTS.add(key);
            } else {
                OWN_NAME_TAG_SLOTS.remove(key);
            }
            ownNameTagShown = !OWN_NAME_TAG_SLOTS.isEmpty();
        }
        return true;
    }

    static void clearOwnNameTagSlot(int slot) {
        if (!ownNameTagShown || slot < 0 || slot >= ClientVfxCodec.ENTITY_HITBOXES_MAX_MOD_SLOTS) {
            return;
        }
        synchronized (NAME_TAG_LOCK) {
            if (OWN_NAME_TAG_SLOTS.remove(Integer.valueOf(slot))) {
                ownNameTagShown = !OWN_NAME_TAG_SLOTS.isEmpty();
            }
        }
    }

    /** Clears all own-name-tag flags (disconnect, pack swap, client close, uninstall). */
    static void resetOwnNameTag() {
        if (!ownNameTagShown) {
            return;
        }
        synchronized (NAME_TAG_LOCK) {
            OWN_NAME_TAG_SLOTS.clear();
            ownNameTagShown = false;
        }
    }

    // ---- Per-mod-slot name-tag style (Gpu.set_name_tag_style) ----

    private record NameTagStyleEntry(float backgroundAlpha, int flags) {}

    private static final HashMap<Integer, NameTagStyleEntry> NAME_TAG_STYLE_BY_SLOT = new HashMap<>();
    private static volatile float nameTagBgAlpha = ClientVfxCodec.NAME_TAG_BG_INHERIT;
    private static volatile int nameTagStyleFlags;
    private static volatile boolean nameTagShadow;
    private static volatile boolean nameTagStyleActive;

    /** Returns {@code true} when at least one active mod slot overrides name-tag styling. */
    static boolean isNameTagStyleActive() {
        return nameTagStyleActive;
    }

    /** Returns the merged name-tag background alpha ({@code -1.0f} when inheriting). */
    static float activeNameTagBackgroundAlpha() {
        return nameTagStyleActive ? nameTagBgAlpha : ClientVfxCodec.NAME_TAG_BG_INHERIT;
    }

    /** Returns the merged name-tag style flags bitmask ({@code 0} when idle). */
    static int activeNameTagStyleFlags() {
        return nameTagStyleActive ? nameTagStyleFlags : 0;
    }

    /**
     * Redirects {@code OptionsRenderState.getBackgroundOpacity(float)} inside
     * {@code SubmitNodeCollection.submitNameTag} so {@code Gpu.set_name_tag_style} replaces the
     * background opacity for name tags only (never chat, subtitles, HUD, or text displays).
     * Single {@code volatile boolean} fast path when idle.
     */
    public static float filterNameTagBackgroundOpacity(
        net.minecraft.client.renderer.state.OptionsRenderState opts,
        float fallback
    ) {
        if (nameTagStyleActive) {
            float a = nameTagBgAlpha;
            if (a >= 0.0f) {
                return a;
            }
        }
        return opts != null ? opts.getBackgroundOpacity(fallback) : fallback;
    }

    /**
     * Redirects {@code SubmitNodeCollection.nameTag} inside
     * {@code SubmitNodeCollection.submitNameTag}. Mirrors vanilla {@code 26.4.1} with zero extra
     * allocations, enabling {@code dropShadow} strictly for {@code Font.DisplayMode.NORMAL} when
     * {@link ClientVfxCodec#NAME_TAG_SHADOW} is active (never for {@code SEE_THROUGH}).
     */
    public static net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit createNameTagSubmit(
        org.joml.Matrix4f pose,
        float x,
        float y,
        net.minecraft.util.FormattedCharSequence text,
        int lightCoords,
        int color,
        int backgroundColor,
        net.minecraft.client.gui.Font.DisplayMode displayMode
    ) {
        boolean shadow = nameTagStyleActive
            && nameTagShadow
            && displayMode == net.minecraft.client.gui.Font.DisplayMode.NORMAL;
        var content = new net.minecraft.client.renderer.feature.TextFeatureRenderer.Content.Text(
            x, y, text, shadow, color, backgroundColor, 0);
        return new net.minecraft.client.renderer.feature.TextFeatureRenderer.Submit(
            pose, displayMode, lightCoords, content);
    }

    /** Handles {@link ClientVfxCodec#SYNC_OP_SET_NAME_TAG_STYLE} (12-byte LE request, 1-byte bool reply; {@code .Init}-safe). */
    static int syncSetNameTagStyle(Minecraft mc, byte[] in, int inLen, byte[] out, int outCap) {
        int reqLen = ClientVfxCodec.SET_NAME_TAG_STYLE_SYNC_BYTES;
        if (in == null || inLen != reqLen || in.length < reqLen
            || out == null || outCap < 1 || out.length < 1) {
            return -1;
        }
        if (mc != null && !mc.isSameThread()) {
            out[0] = 0;
            return 1;
        }
        int slot = com.marrow.hostcore.PlayerOpsCodec.le32(in, 0);
        float bgAlpha = Float.intBitsToFloat(com.marrow.hostcore.PlayerOpsCodec.le32(in, 4));
        int flags = com.marrow.hostcore.PlayerOpsCodec.le32(in, 8);
        out[0] = (byte) (setNameTagStyle(slot, bgAlpha, flags) ? 1 : 0);
        return 1;
    }

    static boolean setNameTagStyle(int slot, float backgroundAlpha, int flags) {
        if (slot < 0 || slot >= ClientVfxCodec.ENTITY_HITBOXES_MAX_MOD_SLOTS
            || !ClientVfxCodec.isValidNameTagStyle(backgroundAlpha, flags)) {
            return false;
        }
        float a = backgroundAlpha == 0.0f ? 0.0f : backgroundAlpha;
        Integer key = Integer.valueOf(slot);
        if (ClientVfxCodec.isNameTagStyleClear(a, flags)) {
            if (!nameTagStyleActive) {
                return true;
            }
            synchronized (NAME_TAG_LOCK) {
                if (NAME_TAG_STYLE_BY_SLOT.remove(key) != null) {
                    recomputeNameTagStyleLocked();
                }
            }
            return true;
        }
        synchronized (NAME_TAG_LOCK) {
            NAME_TAG_STYLE_BY_SLOT.put(key, new NameTagStyleEntry(a, flags));
            recomputeNameTagStyleLocked();
        }
        return true;
    }

    static void clearNameTagStyleSlot(int slot) {
        if (!nameTagStyleActive || slot < 0 || slot >= ClientVfxCodec.ENTITY_HITBOXES_MAX_MOD_SLOTS) {
            return;
        }
        synchronized (NAME_TAG_LOCK) {
            if (NAME_TAG_STYLE_BY_SLOT.remove(Integer.valueOf(slot)) != null) {
                recomputeNameTagStyleLocked();
            }
        }
    }

    /** Clears all name-tag style overrides (disconnect, pack swap, client close, uninstall). */
    static void resetNameTagStyle() {
        if (!nameTagStyleActive) {
            return;
        }
        synchronized (NAME_TAG_LOCK) {
            NAME_TAG_STYLE_BY_SLOT.clear();
            nameTagBgAlpha = ClientVfxCodec.NAME_TAG_BG_INHERIT;
            nameTagStyleFlags = 0;
            nameTagShadow = false;
            nameTagStyleActive = false;
        }
    }

    private static void recomputeNameTagStyleLocked() {
        if (NAME_TAG_STYLE_BY_SLOT.isEmpty()) {
            nameTagBgAlpha = ClientVfxCodec.NAME_TAG_BG_INHERIT;
            nameTagStyleFlags = 0;
            nameTagShadow = false;
            nameTagStyleActive = false;
            return;
        }
        boolean hasBg = false;
        int bestSlot = -1;
        float bestBg = ClientVfxCodec.NAME_TAG_BG_INHERIT;
        int mergedFlags = 0;
        for (var entry : NAME_TAG_STYLE_BY_SLOT.entrySet()) {
            int s = entry.getKey().intValue();
            NameTagStyleEntry v = entry.getValue();
            mergedFlags |= v.flags();
            if (v.backgroundAlpha() >= 0.0f && (!hasBg || s > bestSlot)) {
                hasBg = true;
                bestSlot = s;
                bestBg = v.backgroundAlpha();
            }
        }
        nameTagBgAlpha = bestBg;
        nameTagStyleFlags = mergedFlags;
        nameTagShadow = (mergedFlags & ClientVfxCodec.NAME_TAG_SHADOW) != 0;
        nameTagStyleActive = true;
    }
}
