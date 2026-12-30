package com.marrow.mc264;

import com.marrow.hostcore.ClientMediaCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.PlayerOpsCodec;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.LongFunction;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.GuiPipeline;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemStackTemplate;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemContainerContents;

/**
 * Client-only, per-mod-slot declarative item-decoration mark table for {@code Ui.set_item_marks}
 * ({@link ClientMediaCodec#SYNC_OP_SET_ITEM_MARKS}) on Minecraft {@code 26.4.1}.
 *
 * <p>Hooked at the tail of {@code GuiGraphicsExtractor.itemDecorations(Font, ItemStack, int, int,
 * String)} (the 4-argument overload delegates directly to it). Matching marks blit in the same GUI
 * stratum immediately after the vanilla durability bar, cooldown overlay, and stack count, so they
 * sit above the item and its decorations and strictly below the carried cursor item (which calls
 * {@code nextStratum()}) and deferred tooltips.
 *
 * <p>Zero mod code executes per item, zero reflection, and zero OpenGL. When no visible mark is
 * registered, {@link #onItemDecorationsTail} reduces to a single {@code volatile boolean} read
 * ({@link #hasItemMarks}) with zero allocation. Active rules are compiled lazily on the render
 * thread into an immutable snapshot and refreshed on rule changes, tag updates, resource reloads,
 * {@code Ui.sprite_require}, pack-epoch changes, and registry growth.
 */
public final class Mc264ItemMarks {
    /** Validated, unresolved rule stored per owning mod slot. */
    record RawMark(
        long targetHash,
        long componentHash,
        long spriteHash,
        short offsetX,
        short offsetY,
        int width,
        int height,
        int rgba,
        int flags
    ) {}

    private record SlotRules(boolean remote, RawMark[] marks, int visibleCount) {}

    /** Pre-resolved, immutable draw rule evaluated per non-empty {@link ItemStack}. */
    record CompiledMark(
        Item item,
        TagKey<Item> tag,
        boolean targetTag,
        DataComponentType<?> component,
        boolean componentNonDefault,
        Identifier textureId,
        int texW,
        int texH,
        int offsetX,
        int offsetY,
        int width,
        int height,
        int argb,
        int barCapacitySlots
    ) {}

    /** Immutable render-thread snapshot of all compiled marks across slots. */
    record CompiledSnapshot(
        long rulesGen,
        long tagGen,
        long spriteGen,
        long packEpoch,
        int itemRegSize,
        int compRegSize,
        long compGen,
        CompiledMark[] marks
    ) {
        static final CompiledMark[] NO_MARKS = new CompiledMark[0];
        static final CompiledSnapshot EMPTY = new CompiledSnapshot(-1L, -1L, -1L, -1L, -1, -1, -1L, NO_MARKS);
    }

    /** Zero-allocation blit sink so matching and re-entrancy are testable without a GPU context. */
    interface MarkDrawSink {
        void blit(
            GuiPipeline pipeline,
            Identifier textureId,
            int x,
            int y,
            int width,
            int height,
            int texW,
            int texH,
            int argb
        );

        default void fill(GuiPipeline pipeline, int x0, int y0, int x1, int y1, int argb) {}
    }

    private static final class GuiMarkDrawSink implements MarkDrawSink {
        GuiGraphicsExtractor g;

        @Override
        public void blit(
            GuiPipeline pipeline,
            Identifier textureId,
            int x,
            int y,
            int width,
            int height,
            int texW,
            int texH,
            int argb
        ) {
            g.blit(pipeline, textureId, x, y, 0.0f, 0.0f, width, height, texW, texH, texW, texH, argb);
        }

        @Override
        public void fill(GuiPipeline pipeline, int x0, int y0, int x1, int y1, int argb) {
            g.fill(pipeline, x0, y0, x1, y1, argb);
        }
    }

    private static final RawMark[] EMPTY_RAW = new RawMark[0];
    private static final GuiMarkDrawSink GUI_SINK = new GuiMarkDrawSink();
    static final int CONTAINER_CACHE_MAX = 256;
    private static final int BAR_OFFSET_X = 2;
    private static final int BAR_OFFSET_Y = 13;
    private static final int BAR_MAX_WIDTH = 13;
    private static final int BAR_BG_HEIGHT = 2;
    private static final int BAR_BG_ARGB = 0xFF000000;
    /** Bounded LRU cache of {@code sum(count / maxStackSize)} keyed by immutable {@link ItemContainerContents}. */
    private static final LinkedHashMap<ItemContainerContents, Double> CONTAINER_CACHE =
        new LinkedHashMap<>(64, 0.75f, true) {
            private static final long serialVersionUID = 1L;
            @Override
            protected boolean removeEldestEntry(Map.Entry<ItemContainerContents, Double> eldest) {
                return size() > CONTAINER_CACHE_MAX;
            }
        };

    private static final Object LOCK = new Object();
    /** Ascending mod-slot order for deterministic multi-mod draw ordering. */
    private static final TreeMap<Integer, SlotRules> RULES_BY_SLOT = new TreeMap<>();
    private static int totalRuleCount;
    private static int visibleRuleCount;
    private static long rulesGeneration;

    /** Fast-path flag: {@code true} iff at least one registered rule has non-zero alpha. */
    private static volatile boolean hasItemMarks;
    private static volatile boolean snapshotDirty;
    private static volatile CompiledSnapshot compiled = CompiledSnapshot.EMPTY;

    /** Render-thread re-entrancy guard, always cleared in {@code finally}. */
    private static boolean drawing;

    private Mc264ItemMarks() {}

    /** Returns {@code true} when at least one non-zero-alpha mark rule is currently registered. */
    static boolean hasActiveMarks() {
        return hasItemMarks;
    }

    /** Returns {@code true} when the compiled snapshot needs to be rebuilt on the next draw. */
    static boolean isSnapshotDirty() {
        return snapshotDirty;
    }

    /** Returns {@code true} while the render-thread draw guard is held (for tests). */
    static boolean isDrawing() {
        return drawing;
    }

    /** Returns the total number of registered rules across all mod slots (including zero-alpha). */
    static int totalRuleCount() {
        synchronized (LOCK) {
            return totalRuleCount;
        }
    }

    /** Returns the number of registered rules owned by {@code modSlot}. */
    static int ruleCountForSlot(int modSlot) {
        synchronized (LOCK) {
            SlotRules sr = RULES_BY_SLOT.get(Integer.valueOf(modSlot));
            return sr != null ? sr.marks().length : 0;
        }
    }

    /** Marks the compiled snapshot dirty after a resource reload or {@code Ui.sprite_require}. */
    static void markSnapshotDirty() {
        snapshotDirty = true;
    }

    /** Marks the compiled snapshot dirty after a client tag update. */
    static void onTagsUpdated() {
        snapshotDirty = true;
    }

    /**
     * Handles {@link ClientMediaCodec#SYNC_OP_SET_ITEM_MARKS}. Returns {@code -1} on malformed or
     * invalid payloads (without altering prior rules), or {@code 1} with {@code out[0]} set to
     * {@code 1} (accepted) or {@code 0} (rejected, e.g. global 512-rule cap exceeded).
     */
    static int handleSyncSetItemMarks(byte[] in, int inLen, byte[] out, int outCap) {
        final int hdr = ClientMediaCodec.ITEM_MARKS_REQ_HDR_BYTES;
        if (in == null || out == null
            || inLen < hdr || inLen > ClientMediaCodec.ITEM_MARKS_MAX_REQ_BYTES
            || in.length < inLen || outCap < 1 || out.length < 1) {
            return -1;
        }
        int ownerSlot = PlayerOpsCodec.le32(in, 0);
        int reqFlags = in[4] & 0xFF;
        int pad = in[5] & 0xFF;
        int count = (in[6] & 0xFF) | ((in[7] & 0xFF) << 8);
        if (ownerSlot < 0 || ownerSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || (reqFlags & ~ClientMediaCodec.ITEM_MARKS_REQ_FLAG_REMOTE) != 0
            || pad != 0
            || count > ClientMediaCodec.ITEM_MARKS_MAX_PER_SLOT
            || inLen != hdr + count * ClientMediaCodec.ITEM_MARK_WIRE_BYTES) {
            return -1;
        }
        RawMark[] marks = count == 0 ? EMPTY_RAW : new RawMark[count];
        for (int i = 0; i < count; i++) {
            int off = hdr + i * ClientMediaCodec.ITEM_MARK_WIRE_BYTES;
            long targetHash = PlayerOpsCodec.le64(in, off);
            long componentHash = PlayerOpsCodec.le64(in, off + 8);
            long spriteHash = PlayerOpsCodec.le64(in, off + 16);
            short offsetX = (short) ((in[off + 24] & 0xFF) | ((in[off + 25] & 0xFF) << 8));
            short offsetY = (short) ((in[off + 26] & 0xFF) | ((in[off + 27] & 0xFF) << 8));
            int width = (in[off + 28] & 0xFF) | ((in[off + 29] & 0xFF) << 8);
            int height = (in[off + 30] & 0xFF) | ((in[off + 31] & 0xFF) << 8);
            int rgba = PlayerOpsCodec.le32(in, off + 32);
            int flags = PlayerOpsCodec.le32(in, off + 36);
            if (!ClientMediaCodec.isValidItemMark(
                targetHash, componentHash, spriteHash, offsetX, offsetY, width, height, flags
            )) {
                return -1;
            }
            marks[i] = new RawMark(
                targetHash, componentHash, spriteHash, offsetX, offsetY, width, height, rgba, flags
            );
        }
        boolean remote = (reqFlags & ClientMediaCodec.ITEM_MARKS_REQ_FLAG_REMOTE) != 0;
        out[0] = setForSlot(ownerSlot, remote, marks) ? (byte) 1 : (byte) 0;
        return 1;
    }

    /**
     * Atomically replaces {@code modSlot}'s rule list (empty clears). Rejects invalid slots,
     * invalid entries, or per-slot/global cap overflow without modifying prior valid rules.
     */
    static boolean setForSlot(int modSlot, boolean remote, RawMark[] marks) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS
            || marks == null || marks.length > ClientMediaCodec.ITEM_MARKS_MAX_PER_SLOT) {
            return false;
        }
        int newVisible = 0;
        for (RawMark m : marks) {
            if (m == null || !ClientMediaCodec.isValidItemMark(
                m.targetHash(), m.componentHash(), m.spriteHash(),
                m.offsetX(), m.offsetY(), m.width(), m.height(), m.flags()
            )) {
                return false;
            }
            if ((m.rgba() & 0xFF) != 0) {
                newVisible++;
            }
        }
        RawMark[] copy = marks.length == 0 ? EMPTY_RAW : marks.clone();
        Integer key = Integer.valueOf(modSlot);
        synchronized (LOCK) {
            SlotRules prev = RULES_BY_SLOT.get(key);
            int prevLen = prev != null ? prev.marks().length : 0;
            int prevVis = prev != null ? prev.visibleCount() : 0;
            int nextTotal = totalRuleCount - prevLen + copy.length;
            if (nextTotal > ClientMediaCodec.ITEM_MARKS_MAX_TOTAL) {
                return false;
            }
            if (copy.length == 0) {
                if (prev == null) {
                    return true;
                }
                RULES_BY_SLOT.remove(key);
            } else {
                RULES_BY_SLOT.put(key, new SlotRules(remote, copy, newVisible));
            }
            totalRuleCount = nextTotal;
            visibleRuleCount = visibleRuleCount - prevVis + newVisible;
            rulesGeneration++;
            publishFlagsLocked();
            return true;
        }
    }

    /** Thread-safely removes all rules owned by {@code modSlot} (disable, quarantine, unload). */
    static void clearSlot(int modSlot) {
        if (modSlot < 0 || modSlot >= ClientMediaCodec.MAX_MOD_SLOTS) {
            return;
        }
        synchronized (LOCK) {
            SlotRules prev = RULES_BY_SLOT.remove(Integer.valueOf(modSlot));
            if (prev == null) {
                return;
            }
            totalRuleCount -= prev.marks().length;
            visibleRuleCount -= prev.visibleCount();
            rulesGeneration++;
            publishFlagsLocked();
        }
    }

    /**
     * Clears rules owned by remote server-pushed mod slots on disconnect or baseline pack restore,
     * keeping local {@code .Init}-registered marks across worlds (matching {@code Ui.sprite_require}).
     */
    static void clearRemote() {
        clearContainerCache();
        synchronized (LOCK) {
            if (RULES_BY_SLOT.isEmpty()) {
                return;
            }
            boolean changed = false;
            Iterator<Map.Entry<Integer, SlotRules>> it = RULES_BY_SLOT.entrySet().iterator();
            while (it.hasNext()) {
                SlotRules sr = it.next().getValue();
                if (sr.remote()) {
                    it.remove();
                    totalRuleCount -= sr.marks().length;
                    visibleRuleCount -= sr.visibleCount();
                    changed = true;
                }
            }
            if (changed) {
                rulesGeneration++;
                publishFlagsLocked();
            }
        }
    }

    /** Clears all rules across all slots on pack swap, client close, or adapter uninstall. */
    static void resetAll() {
        clearContainerCache();
        synchronized (LOCK) {
            RULES_BY_SLOT.clear();
            totalRuleCount = 0;
            visibleRuleCount = 0;
            rulesGeneration++;
            compiled = CompiledSnapshot.EMPTY;
            snapshotDirty = false;
            hasItemMarks = false;
        }
    }

    private static void publishFlagsLocked() {
        if (visibleRuleCount <= 0) {
            visibleRuleCount = 0;
            compiled = CompiledSnapshot.EMPTY;
            snapshotDirty = false;
            hasItemMarks = false;
            clearContainerCache();
        } else {
            snapshotDirty = true;
            hasItemMarks = true;
        }
    }

    /** Returns a flat copy of all stored rules in ascending mod-slot order, then rule order. */
    static RawMark[] snapshotRawMarks() {
        synchronized (LOCK) {
            return snapshotRawMarksLocked();
        }
    }

    private static RawMark[] snapshotRawMarksLocked() {
        if (totalRuleCount == 0) {
            return EMPTY_RAW;
        }
        RawMark[] out = new RawMark[totalRuleCount];
        int pos = 0;
        for (SlotRules sr : RULES_BY_SLOT.values()) {
            RawMark[] src = sr.marks();
            System.arraycopy(src, 0, out, pos, src.length);
            pos += src.length;
        }
        return out;
    }

    /**
     * {@code TAIL} hook on {@code GuiGraphicsExtractor.itemDecorations(Font, ItemStack, int, int,
     * String)}. Draws matching marks in the caller's current pose and GUI stratum.
     */
    public static void onItemDecorationsTail(
        GuiGraphicsExtractor g, ItemStack stack, int x, int y
    ) {
        if (!hasItemMarks || g == null || stack == null || stack.isEmpty() || drawing) {
            return;
        }
        Mc264Adapter ad = Mc264Adapter.activeAdapter();
        if (ad == null) {
            return;
        }
        HostCoreRuntime rt = ad.hostRuntime();
        Minecraft mc = ad.clientInstance();
        if (rt == null || rt.isDedicatedServer() || mc == null) {
            return;
        }
        drawing = true;
        GuiGraphicsExtractor prev = GUI_SINK.g;
        GUI_SINK.g = g;
        try {
            CompiledSnapshot snap = ensureCompiled(ad, rt, mc);
            CompiledMark[] marks = snap.marks();
            if (marks.length > 0) {
                drawCompiled(GUI_SINK, stack, x, y, marks);
            }
        } finally {
            GUI_SINK.g = prev;
            drawing = false;
        }
    }

    private static CompiledSnapshot ensureCompiled(Mc264Adapter ad, HostCoreRuntime rt, Minecraft mc) {
        long tagGen = Mc264CollisionPolicy.tagGeneration();
        long spriteGen = Mc264HudPhases.spriteIndexGeneration();
        long packEpoch = rt.packEpoch();
        int itemRegSize = BuiltInRegistries.ITEM.size();
        int compRegSize = BuiltInRegistries.DATA_COMPONENT_TYPE.size();
        long compGen = Mc264CustomComponents.generation();
        CompiledSnapshot snap = compiled;
        if (!snapshotDirty
            && snap.tagGen() == tagGen
            && snap.spriteGen() == spriteGen
            && snap.packEpoch() == packEpoch
            && snap.itemRegSize() == itemRegSize
            && snap.compRegSize() == compRegSize
            && snap.compGen() == compGen) {
            return snap;
        }
        if (mc.getResourceManager() == null) {
            return CompiledSnapshot.EMPTY;
        }
        final RawMark[] raw;
        final long rGen;
        synchronized (LOCK) {
            if (visibleRuleCount == 0) {
                compiled = CompiledSnapshot.EMPTY;
                snapshotDirty = false;
                hasItemMarks = false;
                return CompiledSnapshot.EMPTY;
            }
            raw = snapshotRawMarksLocked();
            rGen = rulesGeneration;
        }
        CompiledMark[] built = compileMarks(
            raw,
            ad::resolveItemByHash,
            Mc264CollisionPolicy::resolveItemTag,
            Mc264TooltipBridge::resolveComponentType,
            h -> Mc264HudPhases.resolveSprite(rt, mc, h)
        );
        CompiledSnapshot next = new CompiledSnapshot(
            rGen, tagGen, spriteGen, packEpoch, itemRegSize, compRegSize, compGen, built
        );
        synchronized (LOCK) {
            if (visibleRuleCount == 0) {
                compiled = CompiledSnapshot.EMPTY;
                snapshotDirty = false;
                hasItemMarks = false;
                return CompiledSnapshot.EMPTY;
            }
            if (rulesGeneration == rGen
                && Mc264CollisionPolicy.tagGeneration() == tagGen
                && Mc264HudPhases.spriteIndexGeneration() == spriteGen) {
                compiled = next;
                snapshotDirty = false;
            } else {
                snapshotDirty = true;
            }
        }
        return next;
    }

    /**
     * Resolves {@code raw} rules into an immutable {@link CompiledMark} array, skipping zero-alpha
     * rules, missing sprites, and unresolved items, tags, or data component types (fail closed).
     */
    static CompiledMark[] compileMarks(
        RawMark[] raw,
        LongFunction<Item> itemResolver,
        LongFunction<TagKey<Item>> tagResolver,
        LongFunction<DataComponentType<?>> componentResolver,
        LongFunction<Mc264HudPhases.SpriteRef> spriteResolver
    ) {
        if (raw == null || raw.length == 0) {
            return CompiledSnapshot.NO_MARKS;
        }
        ArrayList<CompiledMark> out = new ArrayList<>(raw.length);
        for (RawMark r : raw) {
            if (r == null || (r.rgba() & 0xFF) == 0) {
                continue;
            }
            boolean barContainer = (r.flags() & ClientMediaCodec.ITEM_MARK_FLAG_BAR_CONTAINER) != 0;
            Identifier texId = null;
            int texW = 0;
            int texH = 0;
            int barCap = 0;
            if (barContainer) {
                long cap = r.spriteHash();
                if (cap < ClientMediaCodec.ITEM_MARK_BAR_CAPACITY_MIN
                    || cap > ClientMediaCodec.ITEM_MARK_BAR_CAPACITY_MAX) {
                    continue;
                }
                barCap = (int) cap;
            } else {
                Mc264HudPhases.SpriteRef sprite = spriteResolver.apply(r.spriteHash());
                if (sprite == null || sprite.textureId() == null
                    || sprite.width() <= 0 || sprite.height() <= 0) {
                    continue;
                }
                texId = sprite.textureId();
                texW = sprite.width();
                texH = sprite.height();
            }
            boolean targetTag = (r.flags() & ClientMediaCodec.ITEM_MARK_FLAG_TARGET_TAG) != 0;
            Item item = null;
            TagKey<Item> tag = null;
            if (targetTag) {
                tag = tagResolver.apply(r.targetHash());
                if (tag == null) {
                    continue;
                }
            } else if (r.targetHash() != 0L) {
                item = itemResolver.apply(r.targetHash());
                if (item == null || item == Items.AIR) {
                    continue;
                }
            }
            DataComponentType<?> comp = null;
            boolean compNonDefault =
                (r.flags() & ClientMediaCodec.ITEM_MARK_FLAG_COMPONENT_NON_DEFAULT) != 0;
            if (r.componentHash() != 0L) {
                comp = componentResolver.apply(r.componentHash());
                if (comp == null) {
                    continue;
                }
            } else if (compNonDefault || (!targetTag && item == null)) {
                continue;
            }
            out.add(new CompiledMark(
                item,
                tag,
                targetTag,
                comp,
                compNonDefault,
                texId,
                texW,
                texH,
                r.offsetX(),
                r.offsetY(),
                r.width(),
                r.height(),
                HudPhaseCodec.rgbaToArgb(r.rgba()),
                barCap
            ));
        }
        return out.isEmpty() ? CompiledSnapshot.NO_MARKS : out.toArray(CompiledSnapshot.NO_MARKS);
    }

    /** Returns {@code true} when {@code m} matches non-empty {@code stack} (zero allocation). */
    static boolean matches(CompiledMark m, ItemStack stack) {
        if (m == null || stack == null || stack.isEmpty()) {
            return false;
        }
        if (m.targetTag()) {
            if (m.tag() == null || !Mc264CollisionPolicy.safeHolderIs(stack.typeHolder(), m.tag())) {
                return false;
            }
        } else if (m.item() != null && !stack.is(m.item())) {
            return false;
        }
        DataComponentType<?> comp = m.component();
        if (comp != null) {
            if (!stack.has(comp)) {
                return false;
            }
            if (m.componentNonDefault() && !stack.hasNonDefault(comp)) {
                return false;
            }
        }
        return true;
    }

    /** Draws matching {@code marks} into {@code sink} under the render-thread re-entrancy guard. */
    static int drawWithGuard(MarkDrawSink sink, ItemStack stack, int x, int y, CompiledMark[] marks) {
        if (drawing || sink == null || stack == null || stack.isEmpty()
            || marks == null || marks.length == 0) {
            return 0;
        }
        drawing = true;
        try {
            return drawCompiled(sink, stack, x, y, marks);
        } finally {
            drawing = false;
        }
    }

    /** Clears the bounded {@link ItemContainerContents} fullness-sum cache. */
    static void clearContainerCache() {
        synchronized (CONTAINER_CACHE) {
            CONTAINER_CACHE.clear();
        }
    }

    /** Returns the current entry count of the bounded container fullness-sum cache (for tests). */
    static int containerCacheSize() {
        synchronized (CONTAINER_CACHE) {
            return CONTAINER_CACHE.size();
        }
    }

    /**
     * Returns {@code sum(count / max(1, maxStackSize))} across non-empty entries in {@code contents},
     * memoized in the bounded 256-entry LRU cache without copying {@link ItemStack} instances.
     */
    static double containerFillSum(ItemContainerContents contents) {
        if (contents == null || contents == ItemContainerContents.EMPTY) {
            return 0.0;
        }
        synchronized (CONTAINER_CACHE) {
            Double cached = CONTAINER_CACHE.get(contents);
            if (cached != null) {
                return cached.doubleValue();
            }
        }
        double sum = 0.0;
        for (ItemStackTemplate t : contents.nonEmptyItems()) {
            if (t == null) {
                continue;
            }
            int count = t.count();
            if (count <= 0) {
                continue;
            }
            int max = Math.max(1, t.getMaxStackSize());
            sum += count / (double) max;
        }
        synchronized (CONTAINER_CACHE) {
            CONTAINER_CACHE.put(contents, Double.valueOf(sum));
        }
        return sum;
    }

    /**
     * Converts a container fullness {@code sum} and {@code capacitySlots} into a vanilla bar width
     * in {@code 1..13} pixels (or {@code 0} when empty/invalid). Non-empty containers always show at
     * least {@code 1} pixel.
     */
    static int computeContainerBarWidth(double sum, int capacitySlots) {
        if (!(sum > 0.0) || capacitySlots <= 0) {
            return 0;
        }
        double fill = Math.clamp(sum / (double) capacitySlots, 0.0, 1.0);
        return (int) Math.clamp(Math.round(fill * (double) BAR_MAX_WIDTH), 1L, (long) BAR_MAX_WIDTH);
    }

    private static int drawCompiled(
        MarkDrawSink sink, ItemStack stack, int x, int y, CompiledMark[] marks
    ) {
        int drawn = 0;
        for (int i = 0; i < marks.length; i++) {
            CompiledMark m = marks[i];
            if (!matches(m, stack)) {
                continue;
            }
            if (m.barCapacitySlots() > 0) {
                if (stack.isBarVisible() || (m.argb() >>> 24) == 0) {
                    continue;
                }
                ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
                if (contents == null || contents == ItemContainerContents.EMPTY) {
                    continue;
                }
                int barWidth = computeContainerBarWidth(containerFillSum(contents), m.barCapacitySlots());
                if (barWidth <= 0) {
                    continue;
                }
                int bx = x + BAR_OFFSET_X;
                int by = y + BAR_OFFSET_Y;
                sink.fill(GuiPipeline.DEFAULT, bx, by, bx + BAR_MAX_WIDTH, by + BAR_BG_HEIGHT, BAR_BG_ARGB);
                sink.fill(GuiPipeline.DEFAULT, bx, by, bx + barWidth, by + 1, m.argb());
                drawn++;
                continue;
            }
            sink.blit(
                GuiPipeline.TEXTURED,
                m.textureId(),
                x + m.offsetX(),
                y + m.offsetY(),
                m.width(),
                m.height(),
                m.texW(),
                m.texH(),
                m.argb()
            );
            drawn++;
        }
        return drawn;
    }
}
