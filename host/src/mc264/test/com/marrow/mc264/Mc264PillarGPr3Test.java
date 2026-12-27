package com.marrow.mc264;

import com.marrow.bridge.MarrowCreativeReset;
import com.marrow.hostcore.HostQueryCodec;
import com.marrow.hostcore.HudPhaseCodec;
import com.marrow.hostcore.MenuScreenCodec;
import com.marrow.hostcore.SlotWrapperAccess;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.Container;
import net.minecraft.world.SimpleContainer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ResultContainer;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.DyedItemColor;
import net.minecraft.world.ticks.ContainerSingleItem;

/**
 * Unit tests for Pillar G PR 3 (extended client menu metadata, {@code DYED_COLOR},
 * creative search-tab order, server-side open-menu inspect/permute/move, creative slot
 * planning, and {@code HUD_PHASE_CONTAINER_WIDGETS}).
 */
public final class Mc264PillarGPr3Test {
    private static int passed;

    private Mc264PillarGPr3Test() {}

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
        passed++;
    }

    private static void checkEq(long exp, long got, String msg) {
        if (exp != got) {
            throw new AssertionError("FAIL: " + msg + " expected=" + exp + " got=" + got);
        }
        passed++;
    }

    private static void checkStr(String exp, String got, String msg) {
        if (!exp.equals(got)) {
            throw new AssertionError("FAIL: " + msg + " expected=" + exp + " got=" + got);
        }
        passed++;
    }

    private static final class TestMenu extends AbstractContainerMenu {
        TestMenu(int id) {
            super(null, id);
        }

        Slot add(Slot s) {
            return addSlot(s);
        }

        @Override
        public ItemStack quickMoveStack(Player player, int index) {
            return ItemStack.EMPTY;
        }

        @Override
        public boolean stillValid(Player player) {
            return true;
        }
    }

    private static final class FakeWrappedSlot extends Slot implements SlotWrapperAccess {
        private final Slot target;

        FakeWrappedSlot(Slot target, int idx) {
            super(target.container, idx, 0, 0, Slot.Section.CONTAINER);
            this.target = target;
        }

        @Override
        public Object marrow$targetSlot() {
            return target;
        }

        @Override
        public ItemStack getItem() {
            return target.getItem();
        }
    }

    private static final class SingleBox extends SimpleContainer implements ContainerSingleItem {
        SingleBox() {
            super(1);
        }

        @Override
        public ItemStack getTheItem() {
            return getItem(0);
        }

        @Override
        public void setTheItem(ItemStack stack) {
            setItem(0, stack);
        }

        @Override
        public ItemStack splitTheItem(int count) {
            return removeItem(0, count);
        }
    }

    private static final class CustomBox extends SimpleContainer {
        CustomBox(int size) {
            super(size);
        }
    }

    public static void main(String[] args) {
        // Pure constant & codec checks (always run on compile-only CP).
        checkEq(1 << 10, MenuScreenCodec.SCREEN_FLAG_INVENTORY_SCREEN, "SCREEN_FLAG_INVENTORY_SCREEN");
        checkEq(15, HudPhaseCodec.PHASE_CONTAINER_WIDGETS, "PHASE_CONTAINER_WIDGETS");
        checkEq(16, HudPhaseCodec.PHASE_TABLIST_HEARTS, "PHASE_TABLIST_HEARTS");
        checkEq(17, HudPhaseCodec.PHASE_COUNT, "PHASE_COUNT");
        checkEq(16, HostQueryCodec.MENU_SLOT_META_EX_BYTES, "MENU_SLOT_META_EX_BYTES");
        checkEq(24, HostQueryCodec.SERVER_MENU_INFO_BYTES, "SERVER_MENU_INFO_BYTES");
        checkEq(32, HostQueryCodec.SERVER_MENU_SLOT_BYTES, "SERVER_MENU_SLOT_BYTES");
        checkEq(6, HostQueryCodec.CREATIVE_SLOT_OP_BYTES, "CREATIVE_SLOT_OP_BYTES");
        checkEq(28, HostQueryCodec.OP_MENU_SLOT_META_EX, "OP_MENU_SLOT_META_EX");
        checkEq(37, HostQueryCodec.OP_MENU_CREATIVE_APPLY, "OP_MENU_CREATIVE_APPLY");

        byte[] tbuf = new byte[12];
        long trc = Mc264ServerMenu.encodeTextResponse("hello world!", 5, tbuf);
        checkEq(9, trc, "encodeTextResponse truncated len");
        checkEq(12, Mc264ServerMenu.le32(tbuf, 0), "encodeTextResponse total");
        checkStr("hello", new String(tbuf, 4, 5, StandardCharsets.UTF_8), "encodeTextResponse prefix");

        String supers = Mc264ServerMenu.formatSuperclasses(CustomBox.class, 2048);
        checkStr(SimpleContainer.class.getName(), supers, "formatSuperclasses stops before Object");
        checkStr("", Mc264ServerMenu.formatSuperclasses(CustomBox.class, 4), "formatSuperclasses honors cap");

        long ep0 = MarrowCreativeReset.tabsResetEpoch();
        MarrowCreativeReset.resetTabsCache();
        checkEq(ep0 + 1, MarrowCreativeReset.tabsResetEpoch(), "tabsResetEpoch increments");

        // Multi-byte UTF-8 clamp boundary check.
        String many = "\u00E9".repeat(1025); // 2050 UTF-8 bytes
        byte[] big = new byte[4 + HostQueryCodec.MENU_TEXT_MAX_BYTES];
        long brc = Mc264ServerMenu.encodeTextResponse("a" + many, 2048, big);
        checkEq(2047, Mc264ServerMenu.le32(big, 0), "UTF-8 clamp avoids split 2-byte char");
        checkEq(4 + 2047, brc, "UTF-8 clamp bytes written");

        testMenuSelectedOfferPure();
        testClosedInventoryMenuClickPure();
        testPlayerMenuDataPure();
        testOpenPlayerInventoryPure();

        // Bootstrap-gated real 26.4.1 tests.
        try {
            Class.forName("org.slf4j.LoggerFactory");
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            net.minecraft.core.HolderLookup.Provider worldLookup =
                net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
            net.minecraft.core.HolderLookup.Provider reloadable =
                net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(worldLookup);
            for (net.minecraft.core.component.DataComponentInitializers.PendingComponents<?> p
                : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
                p.apply();
            }
        } catch (Throwable t) {
            System.out.println("[Mc264PillarGPr3Test] PASS (" + passed + " pure checks; bootstrap skipped on compile-only CP)");
            return;
        }

        testSlotMetaExAndDye();
        testCreativeOrderIndex();
        testServerMenuPermuteAndMove();
        testCreativeOpPlanning();
        MerchantSelectedOfferBootstrapChecks.run();
        ClosedInventoryBootstrapChecks.run();
        PlayerMenuDataBootstrapChecks.run();
        OpenPlayerInventoryBootstrapChecks.run();
        System.out.println("[Mc264PillarGPr3Test] PASS (" + passed + " checks)");
    }

    private static void testSlotMetaExAndDye() {
        SimpleContainer c1 = new SimpleContainer(3);
        SingleBox c2 = new SingleBox();
        ItemStack plainTunic = new ItemStack(Items.LEATHER_CHESTPLATE);
        ItemStack dyedTunic = new ItemStack(Items.LEATHER_CHESTPLATE);
        dyedTunic.set(DataComponents.DYED_COLOR, new DyedItemColor(0x112233));
        ItemStack apple = new ItemStack(Items.APPLE, 4);
        c1.setItem(0, plainTunic);
        c1.setItem(1, dyedTunic);
        c1.setItem(2, apple);

        TestMenu menu = new TestMenu(7);
        Slot s0 = menu.add(new Slot(c1, 0, 0, 0, Slot.Section.CONTAINER));
        menu.add(new Slot(c1, 1, 0, 0, Slot.Section.CONTAINER) {
            @Override
            public int getMaxStackSize() {
                return 12;
            }
        });
        menu.add(new Slot(c2, 0, 0, 0, Slot.Section.CONTAINER) {
            @Override
            public boolean mayPlace(ItemStack st) {
                return st.is(Items.APPLE);
            }
        });
        Slot target = new Slot(c1, 2, 0, 0, Slot.Section.CONTAINER);
        target.index = 38;
        menu.add(new FakeWrappedSlot(target, 9));

        byte[] out = new byte[4 + 4 * HostQueryCodec.MENU_SLOT_META_EX_BYTES];
        long rc = Mc264ClientMenuEx.encodeSlotMetaEx(menu, 4, out);
        checkEq(out.length, rc, "encodeSlotMetaEx len");
        ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(4, bb.getInt(0), "total slots");

        // Slot 0: c1 (group 1), generic ok, leather tunic
        checkEq(1, bb.getShort(4) & 0xFFFF, "s0 group");
        checkEq(s0.index, bb.getShort(6) & 0xFFFF, "s0 targetIdx");
        int f0 = bb.getShort(12) & 0xFFFF;
        check((f0 & HostQueryCodec.MENU_SLOT_EX_MAY_PLACE_GENERIC) != 0, "s0 generic");
        check((f0 & HostQueryCodec.MENU_SLOT_EX_SINGLE_ITEM) == 0, "s0 not single");

        // Slot 1: dyed tunic, slot_cap 12, HAS_DYE, rgb 0x112233
        int o1 = 4 + 16;
        checkEq(1, bb.getShort(o1) & 0xFFFF, "s1 same group as s0");
        checkEq(12, bb.getShort(o1 + 6) & 0xFFFF, "s1 slot_cap");
        int f1 = bb.getShort(o1 + 8) & 0xFFFF;
        check((f1 & HostQueryCodec.MENU_SLOT_EX_HAS_DYE) != 0, "s1 HAS_DYE");
        checkEq(0x112233, bb.getInt(o1 + 12), "s1 dye_rgb");

        // Slot 2: SingleBox (group 2), SINGLE_ITEM, not generic (rejects LIGHT)
        int o2 = 4 + 32;
        checkEq(2, bb.getShort(o2) & 0xFFFF, "s2 distinct group");
        int f2 = bb.getShort(o2 + 8) & 0xFFFF;
        check((f2 & HostQueryCodec.MENU_SLOT_EX_SINGLE_ITEM) != 0, "s2 SINGLE_ITEM");
        check((f2 & HostQueryCodec.MENU_SLOT_EX_MAY_PLACE_GENERIC) == 0, "s2 not generic");

        // Slot 3: wrapped slot -> unwraps target.index=38, target.containerSlot=2, group=1
        int o3 = 4 + 48;
        checkEq(1, bb.getShort(o3) & 0xFFFF, "s3 unwrapped group");
        checkEq(38, bb.getShort(o3 + 2) & 0xFFFF, "s3 target_menu_index");
        checkEq(2, bb.getShort(o3 + 4) & 0xFFFF, "s3 unwrapped container_slot");
        check(((bb.getShort(o3 + 8) & 0xFFFF) & HostQueryCodec.MENU_SLOT_EX_WRAPPED) != 0, "s3 WRAPPED");
        checkEq(0, bb.getInt(o3 + 12), "s3 apple dye_rgb=0");

        // SimpleContainer substitutes menu class.
        check(Mc264ServerMenu.resolveContainerRefClass(menu, null) == TestMenu.class, "SimpleContainer -> menu class");
    }

    private static void testCreativeOrderIndex() {
        ItemStack p1 = new ItemStack(Items.POTION);
        p1.set(DataComponents.CUSTOM_NAME, Component.literal("Alpha"));
        ItemStack p2 = new ItemStack(Items.POTION);
        p2.set(DataComponents.CUSTOM_NAME, Component.literal("Beta"));
        ItemStack p3 = new ItemStack(Items.POTION);
        p3.set(DataComponents.CUSTOM_NAME, Component.literal("Other"));
        Mc264ClientMenuEx.CreativeOrderIndex idx = new Mc264ClientMenuEx.CreativeOrderIndex(
            List.of(new ItemStack(Items.STONE), p1, p2));
        checkEq(0, idx.indexOf(new ItemStack(Items.STONE, 64)), "stone exact");
        checkEq(1, idx.indexOf(p1), "p1 exact");
        checkEq(2, idx.indexOf(p2), "p2 exact");
        checkEq(1, idx.indexOf(p3), "p3 falls back to first plain Item index");
        checkEq(HostQueryCodec.CREATIVE_ORDER_ABSENT, idx.indexOf(new ItemStack(Items.DIAMOND)), "absent");
        checkEq(HostQueryCodec.CREATIVE_ORDER_ABSENT, idx.indexOf(ItemStack.EMPTY), "empty");
    }

    private static void testServerMenuPermuteAndMove() {
        SimpleContainer box = new SimpleContainer(4);
        SimpleContainer other = new SimpleContainer(2);
        ResultContainer res = new ResultContainer();
        ItemStack named = new ItemStack(Items.DIAMOND_SWORD);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Excalibur"));
        named.setDamageValue(42);
        box.setItem(0, named);
        box.setItem(1, new ItemStack(Items.APPLE, 10));
        box.setItem(2, new ItemStack(Items.APPLE, 20));
        box.setItem(3, ItemStack.EMPTY);

        TestMenu menu = new TestMenu(3);
        for (int i = 0; i < 4; i++) {
            menu.add(new Slot(box, i, 0, 0, Slot.Section.CONTAINER));
        }
        menu.add(new Slot(other, 0, 0, 0, Slot.Section.CONTAINER));
        menu.add(new Slot(other, 1, 0, 0, Slot.Section.CONTAINER));
        menu.add(new Slot(res, 0, 0, 0, Slot.Section.RESULT));

        // encodeMenuInfo (null MenuType -> 0 hash)
        byte[] info = new byte[HostQueryCodec.SERVER_MENU_INFO_BYTES];
        Mc264ServerMenu.encodeMenuInfo(menu, null, false, true, info, 0);
        ByteBuffer ib = ByteBuffer.wrap(info).order(ByteOrder.LITTLE_ENDIAN);
        checkEq(3, ib.getInt(0), "info cid");
        checkEq(7, ib.getInt(8), "info slot_count");
        checkEq(HostQueryCodec.SERVER_MENU_FLAG_IS_DEDICATED, ib.getInt(12), "info dedicated flag");
        checkEq(0L, ib.getLong(16), "info null MenuType -> 0");

        // encodeMenuSlots: apples share eq_id, sword differs
        byte[] sbuf = new byte[4 + 7 * HostQueryCodec.SERVER_MENU_SLOT_BYTES];
        checkEq(sbuf.length, Mc264ServerMenu.encodeMenuSlots(menu, null, null, 7, sbuf), "slots len");
        ByteBuffer sb = ByteBuffer.wrap(sbuf).order(ByteOrder.LITTLE_ENDIAN);
        long eq0 = sb.getLong(4 + 8);
        long eq1 = sb.getLong(4 + 32 + 8);
        long eq2 = sb.getLong(4 + 64 + 8);
        check(eq0 != 0 && eq1 != 0 && eq0 != eq1 && eq1 == eq2, "eq_id groups matching stacks");

        // Permute rejections (must leave box untouched!)
        checkEq(HostQueryCodec.MENU_OP_ERR_BAD_ARGS,
            Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{0, 1}, null), "non-bijection rejected");
        checkEq(HostQueryCodec.MENU_OP_ERR_BAD_ARGS,
            Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{0, 1, 0, 2}, null), "dup src rejected");
        checkEq(HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT,
            Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{0, 4, 4, 0}, null), "mixed container rejected");
        checkEq(HostQueryCodec.MENU_OP_ERR_FORBIDDEN_SLOT,
            Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{6, 6}, null), "result slot rejected");
        check(box.getItem(0).is(Items.DIAMOND_SWORD), "box untouched after rejections");

        // Permute 3-cycle 0->3, 3->1, 1->0 preserving custom name & damage
        checkEq(3, Mc264ServerMenu.permuteMenu(menu, null, null, new int[]{0, 3, 3, 1, 1, 0}, null), "3-cycle moved 3");
        check(box.getItem(3).is(Items.DIAMOND_SWORD), "sword moved to 3");
        checkStr("Excalibur", box.getItem(3).get(DataComponents.CUSTOM_NAME).getString(), "custom name preserved");
        checkEq(42, box.getItem(3).getDamageValue(), "damage preserved");
        check(box.getItem(0).is(Items.APPLE) && box.getItem(0).getCount() == 10, "apple 10 at 0");
        check(box.getItem(1).isEmpty(), "slot 1 empty");

        // Move: collect partial apples (0 has 10, 2 has 20 -> 0 gets 30, 2 empty)
        checkEq(HostQueryCodec.MENU_OP_ERR_BAD_ARGS,
            Mc264ServerMenu.moveMenu(menu, null, null, new int[]{0, 2}, new int[]{0, 2}, 0, 0, null),
            "overlap rejected without COLLECT_SAME");
        int collected = Mc264ServerMenu.moveMenu(
            menu, null, null, new int[]{0, 1, 2, 3}, new int[]{0, 1, 2, 3},
            HostQueryCodec.MENU_MOVE_COLLECT_SAME | HostQueryCodec.MENU_MOVE_REVERSE_SRC
                | HostQueryCodec.MENU_MOVE_VALIDATE_TYPE | HostQueryCodec.MENU_MOVE_VALIDATE_SIZE,
            0, null);
        checkEq(20, collected, "collected 20 apples");
        checkEq(30, box.getItem(0).getCount(), "slot 0 has 30 apples");
        check(box.getItem(2).isEmpty(), "slot 2 emptied");

        // Stack-fill (no ALLOW_EMPTY) into empty `other` moves 0; with matching apple merges.
        checkEq(0, Mc264ServerMenu.moveMenu(menu, null, null, new int[]{0, 3}, new int[]{4, 5}, 0, 0, null),
            "stack_fill skips empty dst");
        other.setItem(0, new ItemStack(Items.APPLE, 50));
        checkEq(14, Mc264ServerMenu.moveMenu(menu, null, null, new int[]{0, 3}, new int[]{4, 5}, 0, 0, null),
            "stack_fill fills 50->64");
        checkEq(64, other.getItem(0).getCount(), "other[0]=64");
        checkEq(16, box.getItem(0).getCount(), "box[0]=16");

        // Transfer (ALLOW_EMPTY) moves remaining 16 apples into other[1].
        checkEq(16, Mc264ServerMenu.moveMenu(menu, null, null, new int[]{0}, new int[]{4, 5},
            HostQueryCodec.MENU_MOVE_ALLOW_EMPTY, 0, null), "transfer 16");
        checkEq(16, other.getItem(1).getCount(), "other[1]=16");
        check(box.getItem(0).isEmpty(), "box[0] empty");

        // Mismatch detection on a buggy slot that discards 2 items on safeInsert.
        SimpleContainer weird = new SimpleContainer(2);
        weird.setItem(0, new ItemStack(Items.APPLE, 10));
        TestMenu wm = new TestMenu(9);
        wm.add(new Slot(weird, 0, 0, 0, Slot.Section.CONTAINER));
        wm.add(new Slot(weird, 1, 0, 0, Slot.Section.CONTAINER) {
            @Override
            public ItemStack safeInsert(ItemStack st) {
                set(st.copyWithCount(Math.max(0, st.getCount() - 2)));
                return ItemStack.EMPTY;
            }
        });
        int mrc = Mc264ServerMenu.moveMenu(wm, null, null, new int[]{0}, new int[]{1},
            HostQueryCodec.MENU_MOVE_ALLOW_EMPTY | HostQueryCodec.MENU_MOVE_VALIDATE_SIZE
                | HostQueryCodec.MENU_MOVE_ABORT_ON_MISMATCH, 0, null);
        checkEq(HostQueryCodec.MENU_OP_ERR_MISMATCH, mrc, "size mismatch detected");
    }

    private static void testCreativeOpPlanning() {
        SimpleContainer inv = new SimpleContainer(10);
        ItemStack named = new ItemStack(Items.APPLE, 5);
        named.set(DataComponents.CUSTOM_NAME, Component.literal("Golden-ish"));
        inv.setItem(1, named);
        inv.setItem(2, new ItemStack(Items.STONE, 10));
        TestMenu m = new TestMenu(0);
        for (int i = 0; i < 10; i++) {
            m.add(new Slot(inv, i, 0, 0, Slot.Section.CONTAINER));
        }
        // Swap 1 <-> 2 (snapshot before write!) and clear 3.
        byte[] ops = new byte[18];
        ByteBuffer bb = ByteBuffer.wrap(ops).order(ByteOrder.LITTLE_ENDIAN);
        bb.putShort(0, (short) 1).putShort(2, (short) 2).putShort(4, (short) 5);
        bb.putShort(6, (short) 2).putShort(8, (short) 1).putShort(10, (short) 10);
        bb.putShort(12, (short) 0).putShort(14, (short) 3).putShort(16, (short) 0);
        ItemStack[] planned = Mc264ClientMenuEx.planCreativeOps(m, ops, 0, 3);
        check(planned != null && planned.length == 3, "valid creative plan");
        checkStr("Golden-ish", planned[0].get(DataComponents.CUSTOM_NAME).getString(), "creative preserves components");
        check(planned[1].is(Items.STONE) && planned[1].getCount() == 10, "creative stone 10");
        check(planned[2].isEmpty(), "creative clear");

        // Reject dst=0 (craft result), duplicate dst, and count > maxStackSize.
        bb.putShort(2, (short) 0);
        check(Mc264ClientMenuEx.planCreativeOps(m, ops, 0, 1) == null, "reject dst=0");
        bb.putShort(2, (short) 1);
        check(Mc264ClientMenuEx.planCreativeOps(m, ops, 0, 2) == null, "reject dup dst");
        bb.putShort(2, (short) 2).putShort(4, (short) 65);
        check(Mc264ClientMenuEx.planCreativeOps(m, ops, 0, 1) == null, "reject qty > maxStack");
    }

    private static void testMenuSelectedOfferPure() {
        checkEq(51, HostQueryCodec.OP_MENU_SELECTED_OFFER, "mso: OP_MENU_SELECTED_OFFER == 51");
        checkEq(0, HostQueryCodec.MENU_SELECTED_OFFER_REQ_BYTES, "mso: req == 0");
        checkEq(4, HostQueryCodec.MENU_SELECTED_OFFER_REPLY_BYTES, "mso: reply == 4");

        byte[] empty = new byte[0];
        byte[] out = new byte[4];
        Mc264ClientMenuEx handler = new Mc264ClientMenuEx();
        checkEq(HostQueryCodec.ERR_NOT_FOUND, handler.handle(HostQueryCodec.OP_MENU_SELECTED_OFFER, null, out), "mso: null in");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, handler.handle(HostQueryCodec.OP_MENU_SELECTED_OFFER, empty, null), "mso: null out");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, handler.handle(HostQueryCodec.OP_MENU_SELECTED_OFFER, new byte[1], out), "mso: inLen 1");
        checkEq(HostQueryCodec.ERR_NOT_FOUND, handler.handle(HostQueryCodec.OP_MENU_SELECTED_OFFER, empty, new byte[3]), "mso: short out");
        checkEq(-1, Mc264ClientMenuEx.readSelectedOffer(null), "mso: null screen");
        check(!Mc264ClientMenuEx.syncSelectedOfferOnScreen(null, null, 0), "mso: sync null screen");

        // Bytecode audit: Mc264ClientMenuEx dispatches handleMenuSelectedOffer with zero reflection,
        // Mc264ItemComponents routes case 51, and Mc264Adapter calls syncSelectedOffer before setSelectionHint.
        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264ClientMenuEx.class")) {
            check(is != null, "mso: readable Mc264ClientMenuEx.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean dispatches = false;
            boolean readsIdx = false;
            boolean readsHas = false;
            boolean writesIdx = false;
            boolean writesHas = false;
            boolean callsReflect = false;
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                boolean inMso = mn.equals("handleMenuSelectedOffer")
                    || mn.equals("readSelectedOffer")
                    || mn.equals("syncSelectedOffer")
                    || mn.equals("syncSelectedOfferOnScreen");
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (mn.equals("handle") && name.equals("handleMenuSelectedOffer")) dispatches = true;
                        if (inMso) {
                            if (name.equals("marrow$getSelectedOfferIndex")) readsIdx = true;
                            if (name.equals("marrow$getHasSelectedTrade")) readsHas = true;
                            if (name.equals("marrow$setSelectedOfferIndex")) writesIdx = true;
                            if (name.equals("marrow$setHasSelectedTrade")) writesHas = true;
                            if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                                callsReflect = true;
                            }
                        }
                    }
                }
            }
            check(dispatches, "mso: handle dispatches handleMenuSelectedOffer");
            check(readsIdx && readsHas, "mso: reads MerchantScreenAccess getters");
            check(writesIdx && writesHas, "mso: sync writes MerchantScreenAccess setters");
            check(!callsReflect, "mso: zero reflection");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("mso: failed reading Mc264ClientMenuEx.class", ioe);
        }

        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264ItemComponents.class")) {
            check(is != null, "mso: readable Mc264ItemComponents.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean hasCase51 = false;
            for (var mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("handle") || mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.TableSwitchInstruction ts) {
                        for (var c : ts.cases()) {
                            if (c.caseValue() == HostQueryCodec.OP_MENU_SELECTED_OFFER) hasCase51 = true;
                        }
                    } else if (ce instanceof java.lang.classfile.instruction.LookupSwitchInstruction ls) {
                        for (var c : ls.cases()) {
                            if (c.caseValue() == HostQueryCodec.OP_MENU_SELECTED_OFFER) hasCase51 = true;
                        }
                    }
                }
            }
            check(hasCase51, "mso: Mc264ItemComponents.handle switches on OP_MENU_SELECTED_OFFER (51)");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("mso: failed reading Mc264ItemComponents.class", ioe);
        }

        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264Adapter.class")) {
            check(is != null, "mso: readable Mc264Adapter.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean syncBeforeHint = false;
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                boolean sawSync = false;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String name = inv.name().stringValue();
                        if (name.equals("syncSelectedOffer")
                            && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264ClientMenuEx")) {
                            sawSync = true;
                        } else if (sawSync && name.equals("setSelectionHint")) {
                            syncBeforeHint = true;
                            break;
                        }
                    }
                }
            }
            check(syncBeforeHint, "mso: Mc264Adapter calls syncSelectedOffer before setSelectionHint");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("mso: failed reading Mc264Adapter.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never loads MerchantScreen or MerchantMenu. */
    private static final class MerchantSelectedOfferBootstrapChecks {
        private MerchantSelectedOfferBootstrapChecks() {}

        private static final class SingleClassLoader extends ClassLoader {
            SingleClassLoader(ClassLoader parent) {
                super(parent);
            }

            Class<?> define(String binaryName, byte[] bytes) {
                return defineClass(binaryName, bytes, 0, bytes.length);
            }
        }

        private static final class StubMerchantMenu extends net.minecraft.world.inventory.MerchantMenu {
            net.minecraft.world.item.trading.MerchantOffers offers;

            StubMerchantMenu() {
                super(0, null);
            }

            @Override
            public net.minecraft.world.item.trading.MerchantOffers getOffers() {
                return offers;
            }
        }

        private static final class StubMerchantScreen
            extends net.minecraft.client.gui.screens.inventory.MerchantScreen
            implements MerchantScreenAccess {
            int idx;
            boolean has;

            StubMerchantScreen() {
                super(null, null, null);
            }

            @Override public int marrow$getSelectedOfferIndex() { return idx; }
            @Override public void marrow$setSelectedOfferIndex(int index) { this.idx = index; }
            @Override public boolean marrow$getHasSelectedTrade() { return has; }
            @Override public void marrow$setHasSelectedTrade(boolean selected) { this.has = selected; }
        }

        private static Object getUnsafe() throws Exception {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field f = uc.getDeclaredField("theUnsafe");
            f.setAccessible(true);
            return f.get(null);
        }

        private static <T> T alloc(Object unsafe, Class<T> cls) throws Exception {
            java.lang.reflect.Method m = unsafe.getClass().getMethod("allocateInstance", Class.class);
            return cls.cast(m.invoke(unsafe, cls));
        }

        private static void setField(Object target, Class<?> owner, String name, Object val) throws Exception {
            java.lang.reflect.Field f = owner.getDeclaredField(name);
            f.setAccessible(true);
            f.set(target, val);
        }

        static void run() {
            try {
                runChecked();
            } catch (Exception e) {
                throw new AssertionError("MerchantSelectedOfferBootstrapChecks failed", e);
            }
        }

        private static void runChecked() throws Exception {
            Object unsafe = getUnsafe();

            // 1. Patch real 26.4.1 MerchantScreen.class and verify field accessors + ClassFile.verify.
            ClassLoader baseCl = net.minecraft.client.gui.screens.inventory.MerchantScreen.class.getClassLoader();
            byte[] raw;
            try (java.io.InputStream in = baseCl.getResourceAsStream(
                com.marrow.hostcore.Mc264Hooks.CLS_MERCHANT_SCREEN + ".class")) {
                check(in != null, "mso: MerchantScreen.class resource present");
                raw = in.readAllBytes();
            }
            var resolver = com.marrow.hostcore.ClassFileHooker.resolverFor(baseCl);
            byte[] patched = com.marrow.hostcore.Mc264Hooks.patchClass(
                com.marrow.hostcore.Mc264Hooks.CLS_MERCHANT_SCREEN, raw, false, resolver);
            check(patched != null, "mso: Mc264Hooks patches real MerchantScreen");
            List<VerifyError> vErrs = com.marrow.hostcore.ClassFileHooker.verify(patched, resolver);
            check(vErrs.isEmpty(), "mso: patched MerchantScreen passes ClassFile.verify: " + vErrs);

            Class<?> patchedCls = new SingleClassLoader(baseCl)
                .define("net.minecraft.client.gui.screens.inventory.MerchantScreen", patched);
            Object patchedInst = alloc(unsafe, patchedCls);
            check(patchedInst instanceof MerchantScreenAccess, "mso: patched instance implements MerchantScreenAccess");
            MerchantScreenAccess acc = (MerchantScreenAccess) patchedInst;
            checkEq(0, acc.marrow$getSelectedOfferIndex(), "mso: initial selectedOfferIndex == 0");
            check(!acc.marrow$getHasSelectedTrade(), "mso: initial hasSelectedTrade == false");

            acc.marrow$setSelectedOfferIndex(4);
            acc.marrow$setHasSelectedTrade(true);
            java.lang.reflect.Field fIdx = patchedCls.getDeclaredField("selectedOfferIndex");
            java.lang.reflect.Field fHas = patchedCls.getDeclaredField("hasSelectedTrade");
            fIdx.setAccessible(true);
            fHas.setAccessible(true);
            checkEq(4, fIdx.getInt(patchedInst), "mso: setter writes selectedOfferIndex");
            check(fHas.getBoolean(patchedInst), "mso: setter writes hasSelectedTrade");

            fIdx.setInt(patchedInst, 2);
            fHas.setBoolean(patchedInst, false);
            checkEq(2, acc.marrow$getSelectedOfferIndex(), "mso: getter reads selectedOfferIndex");
            check(!acc.marrow$getHasSelectedTrade(), "mso: getter reads hasSelectedTrade");

            // 2. readSelectedOffer & syncSelectedOfferOnScreen edge cases.
            var offers = new net.minecraft.world.item.trading.MerchantOffers();
            offers.add(new net.minecraft.world.item.trading.MerchantOffer(
                new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 1), new ItemStack(Items.BREAD, 6), 16, 2, 0.05f));
            offers.add(new net.minecraft.world.item.trading.MerchantOffer(
                new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 2), new ItemStack(Items.APPLE, 4), 16, 2, 0.05f));
            offers.add(new net.minecraft.world.item.trading.MerchantOffer(
                new net.minecraft.world.item.trading.ItemCost(Items.EMERALD, 3), new ItemStack(Items.COOKIE, 8), 16, 2, 0.05f));

            StubMerchantMenu menu = alloc(unsafe, StubMerchantMenu.class);
            menu.offers = offers;
            StubMerchantMenu otherMenu = alloc(unsafe, StubMerchantMenu.class);
            otherMenu.offers = offers;

            StubMerchantScreen screen = alloc(unsafe, StubMerchantScreen.class);
            setField(screen, net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class, "menu", menu);

            // Unpatched MerchantScreen fails closed.
            var unpatched = alloc(unsafe, net.minecraft.client.gui.screens.inventory.MerchantScreen.class);
            setField(unpatched, net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class, "menu", menu);
            if (!(unpatched instanceof MerchantScreenAccess)) {
                checkEq(-1, Mc264ClientMenuEx.readSelectedOffer(unpatched), "mso: unpatched returns -1");
                check(!Mc264ClientMenuEx.syncSelectedOfferOnScreen(unpatched, menu, 0), "mso: unpatched sync false");
            }

            // Initially unselected (hasSelectedTrade == false, idx == 0) -> -1.
            checkEq(-1, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: unselected returns -1");

            // Selected 0 and 2 -> 0 and 2; negative / >= size -> -1.
            screen.has = true;
            screen.idx = 0;
            checkEq(0, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: selected 0");
            screen.idx = 2;
            checkEq(2, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: selected 2");
            screen.idx = -1;
            checkEq(-1, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: negative idx -> -1");
            screen.idx = 3;
            checkEq(-1, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: idx == size -> -1");

            // Empty / null offers and null menu -> -1.
            screen.idx = 0;
            menu.offers = new net.minecraft.world.item.trading.MerchantOffers();
            checkEq(-1, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: empty offers -> -1");
            menu.offers = null;
            checkEq(-1, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: null offers -> -1");
            menu.offers = offers;
            setField(screen, net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class, "menu", null);
            checkEq(-1, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: null menu -> -1");
            setField(screen, net.minecraft.client.gui.screens.inventory.AbstractContainerScreen.class, "menu", menu);

            // syncSelectedOfferOnScreen updates matching screen and rejects bad inputs without clobbering.
            screen.has = false;
            screen.idx = 0;
            check(Mc264ClientMenuEx.syncSelectedOfferOnScreen(screen, menu, 1), "mso: sync 1 ok");
            check(screen.has && screen.idx == 1, "mso: sync sets has=true idx=1");
            checkEq(1, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: read after sync 1");
            check(!Mc264ClientMenuEx.syncSelectedOfferOnScreen(screen, otherMenu, 2), "mso: sync otherMenu rejected");
            check(!Mc264ClientMenuEx.syncSelectedOfferOnScreen(screen, null, 2), "mso: sync null menu rejected");
            check(!Mc264ClientMenuEx.syncSelectedOfferOnScreen(screen, menu, -1), "mso: sync -1 rejected");
            check(!Mc264ClientMenuEx.syncSelectedOfferOnScreen(screen, menu, 3), "mso: sync 3 rejected");
            checkEq(1, Mc264ClientMenuEx.readSelectedOffer(screen), "mso: rejected sync keeps 1");

            // No live Minecraft instance -> ERR_NOT_FOUND.
            if (net.minecraft.client.Minecraft.getInstance() == null) {
                byte[] out = new byte[4];
                checkEq(HostQueryCodec.ERR_NOT_FOUND,
                    new Mc264ClientMenuEx().handle(HostQueryCodec.OP_MENU_SELECTED_OFFER, new byte[0], out),
                    "mso: null Minecraft -> ERR_NOT_FOUND");
            }
        }
    }

    private static void testClosedInventoryMenuClickPure() {
        check(Mc264ClientMenuEx.closedInventoryMenuForClick(null, false) == null, "cic: null mc");
        checkEq(0, net.minecraft.world.inventory.InventoryMenu.CONTAINER_ID, "cic: InventoryMenu.CONTAINER_ID == 0");
        checkEq(46, Mc264ClientMenuEx.INVENTORY_MENU_SLOT_COUNT, "cic: INVENTORY_MENU_SLOT_COUNT == 46");

        // Truth table for player/level/gameMode/paused/dead/spectator/inventoryMenuActive.
        check(Mc264ClientMenuEx.canClickClosedInventory(true, true, true, false, false, false, true, null, false),
            "cic: allowed with no screen");
        check(!Mc264ClientMenuEx.canClickClosedInventory(false, true, true, false, false, false, true, null, false),
            "cic: deny no player");
        check(!Mc264ClientMenuEx.canClickClosedInventory(true, false, true, false, false, false, true, null, false),
            "cic: deny no level");
        check(!Mc264ClientMenuEx.canClickClosedInventory(true, true, false, false, false, false, true, null, false),
            "cic: deny no gameMode");
        check(!Mc264ClientMenuEx.canClickClosedInventory(true, true, true, true, false, false, true, null, false),
            "cic: deny paused");
        check(!Mc264ClientMenuEx.canClickClosedInventory(true, true, true, false, true, false, true, null, false),
            "cic: deny deadOrDying");
        check(!Mc264ClientMenuEx.canClickClosedInventory(true, true, true, false, false, true, true, null, false),
            "cic: deny spectator");
        check(!Mc264ClientMenuEx.canClickClosedInventory(true, true, true, false, false, false, false, null, false),
            "cic: deny non-inventory containerMenu");

        // Hideable non-container screens and mod-owned MarrowScreen allowed; container & protected screens denied.
        check(Mc264ClientMenuEx.canClickClosedInventory(
            true, true, true, false, false, false, true, net.minecraft.client.gui.screens.ChatScreen.class, false),
            "cic: allow ChatScreen");
        check(Mc264ClientMenuEx.canClickClosedInventory(
            true, true, true, false, false, false, true, MarrowScreen.class, false),
            "cic: allow mod MarrowScreen");
        check(!Mc264ClientMenuEx.canClickClosedInventory(
            true, true, true, false, false, false, true, MarrowScreen.class, true),
            "cic: deny built-in MarrowScreen");
        for (Class<?> denied : List.of(
            net.minecraft.client.gui.screens.inventory.InventoryScreen.class,
            net.minecraft.client.gui.screens.inventory.ContainerScreen.class,
            net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen.class,
            MarrowPackConsentScreen.class,
            net.minecraft.client.gui.screens.ConfirmScreen.class,
            net.minecraft.client.gui.screens.ConfirmLinkScreen.class,
            net.minecraft.client.gui.screens.DisconnectedScreen.class,
            net.minecraft.client.gui.screens.ErrorScreen.class,
            net.minecraft.client.gui.screens.ProgressScreen.class,
            String.class
        )) {
            check(!Mc264ClientMenuEx.canClickClosedInventory(
                true, true, true, false, false, false, true, denied, false),
                "cic: deny " + denied.getSimpleName());
        }

        // Click argument validation (46-slot InventoryMenu, 7 ContainerInput kinds).
        final int slots = Mc264ClientMenuEx.INVENTORY_MENU_SLOT_COUNT;
        final int kinds = 7;
        for (int s : new int[] { 0, 9, 36, 45 }) {
            check(Mc264ClientMenuEx.isValidMenuClick(s, slots, 0, 0, kinds), "cic: valid slot " + s);
        }
        check(Mc264ClientMenuEx.isValidMenuClick(9, slots, 0, Mc264ClientMenuEx.MENU_CLICK_SWAP, kinds), "cic: swap hotbar 0");
        check(Mc264ClientMenuEx.isValidMenuClick(9, slots, 8, Mc264ClientMenuEx.MENU_CLICK_SWAP, kinds), "cic: swap hotbar 8");
        check(Mc264ClientMenuEx.isValidMenuClick(45, slots, 40, Mc264ClientMenuEx.MENU_CLICK_SWAP, kinds), "cic: swap offhand");
        check(Mc264ClientMenuEx.isValidMenuClick(9, slots, -128, 0, kinds), "cic: button -128");
        check(Mc264ClientMenuEx.isValidMenuClick(9, slots, 127, 0, kinds), "cic: button 127");
        check(!Mc264ClientMenuEx.isValidMenuClick(9, slots, -129, 0, kinds), "cic: deny button -129");
        check(!Mc264ClientMenuEx.isValidMenuClick(9, slots, 128, 0, kinds), "cic: deny button 128");
        check(!Mc264ClientMenuEx.isValidMenuClick(46, slots, 0, 0, kinds), "cic: deny slot 46");
        check(!Mc264ClientMenuEx.isValidMenuClick(-1, slots, 0, 0, kinds), "cic: deny slot -1");
        check(!Mc264ClientMenuEx.isValidMenuClick(-998, slots, 0, 0, kinds), "cic: deny slot -998");
        check(!Mc264ClientMenuEx.isValidMenuClick(0, slots, 0, -1, kinds), "cic: deny kind -1");
        check(!Mc264ClientMenuEx.isValidMenuClick(0, slots, 0, 7, kinds), "cic: deny kind 7");
        final int outside = AbstractContainerMenu.SLOT_CLICKED_OUTSIDE;
        for (int k : new int[] { 0, 1, 3, 4, 6 }) {
            check(Mc264ClientMenuEx.isValidMenuClick(outside, slots, 0, k, kinds), "cic: outside ok kind " + k);
        }
        check(!Mc264ClientMenuEx.isValidMenuClick(outside, slots, 0, Mc264ClientMenuEx.MENU_CLICK_SWAP, kinds),
            "cic: deny outside SWAP");
        for (int b : new int[] { 0, 2, 4, 6, 8, 10 }) {
            check(Mc264ClientMenuEx.isValidMenuClick(outside, slots, b, Mc264ClientMenuEx.MENU_CLICK_QUICK_CRAFT, kinds),
                "cic: outside QUICK_CRAFT ok btn " + b);
        }
        for (int b : new int[] { 1, 5, 9, -3 }) {
            check(!Mc264ClientMenuEx.isValidMenuClick(outside, slots, b, Mc264ClientMenuEx.MENU_CLICK_QUICK_CRAFT, kinds),
                "cic: deny outside QUICK_CRAFT add btn " + b);
        }

        // Bytecode audit: zero java.lang.reflect usage in helpers and Mc264Adapter wires all guards.
        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264ClientMenuEx.class")) {
            check(is != null, "cic: readable Mc264ClientMenuEx.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean callsReflect = false;
            boolean callsCanSuppress = false;
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                if (!mn.equals("closedInventoryMenuForClick")
                    && !mn.equals("canClickClosedInventory")
                    && !mn.equals("isValidMenuClick")) {
                    continue;
                }
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (owner.startsWith("java/lang/reflect/")
                            || (owner.equals("java/lang/Class") && !name.equals("isAssignableFrom"))) {
                            callsReflect = true;
                        }
                        if (owner.equals("com/marrow/mc264/Mc264HudPhases") && name.equals("canSuppressOverlay")) {
                            callsCanSuppress = true;
                        }
                    }
                }
            }
            check(!callsReflect, "cic: zero reflection in Mc264ClientMenuEx helpers");
            check(callsCanSuppress, "cic: delegates screen check to Mc264HudPhases.canSuppressOverlay");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("cic: failed reading Mc264ClientMenuEx.class", ioe);
        }

        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264Adapter.class")) {
            check(is != null, "cic: readable Mc264Adapter.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean syncChecksWrite = false;
            int syncRingCalls = 0;
            boolean drainChecksWrite = false;
            boolean drainCallsClosedInv = false;
            boolean drainCallsValidClick = false;
            boolean drainCallsHandleInput = false;
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                if (!mn.equals("syncMenuMirror") && !mn.equals("drainMenuActions")) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (mn.equals("syncMenuMirror")) {
                            if (name.equals("isMenuWriteActive")) syncChecksWrite = true;
                            if (name.equals("menuActionRing")) syncRingCalls++;
                        } else {
                            if (name.equals("isMenuWriteActive")) drainChecksWrite = true;
                            if (owner.equals("com/marrow/mc264/Mc264ClientMenuEx")
                                && name.equals("closedInventoryMenuForClick")) {
                                drainCallsClosedInv = true;
                            }
                            if (owner.equals("com/marrow/mc264/Mc264ClientMenuEx")
                                && name.equals("isValidMenuClick")) {
                                drainCallsValidClick = true;
                            }
                            if (name.equals("handleContainerInput")) drainCallsHandleInput = true;
                        }
                    }
                }
            }
            check(syncChecksWrite && syncRingCalls >= 2, "cic: syncMenuMirror allocates ring for screenless CAP_MENU_WRITE");
            check(drainChecksWrite, "cic: drainMenuActions checks isMenuWriteActive");
            check(drainCallsClosedInv, "cic: drainMenuActions calls closedInventoryMenuForClick");
            check(drainCallsValidClick, "cic: drainMenuActions calls isValidMenuClick");
            check(drainCallsHandleInput, "cic: drainMenuActions calls handleContainerInput");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("cic: failed reading Mc264Adapter.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never initializes InventoryMenu or ContainerInput. */
    private static final class ClosedInventoryBootstrapChecks {
        private ClosedInventoryBootstrapChecks() {}

        static void run() {
            var vals = net.minecraft.world.inventory.ContainerInput.values();
            checkEq(7, vals.length, "cic-boot: ContainerInput count == 7");
            checkEq(net.minecraft.world.inventory.ContainerInput.SWAP.ordinal(),
                Mc264ClientMenuEx.MENU_CLICK_SWAP, "cic-boot: SWAP ordinal");
            checkEq(net.minecraft.world.inventory.ContainerInput.QUICK_CRAFT.ordinal(),
                Mc264ClientMenuEx.MENU_CLICK_QUICK_CRAFT, "cic-boot: QUICK_CRAFT ordinal");
            for (int b = Byte.MIN_VALUE; b <= Byte.MAX_VALUE; b++) {
                checkEq(AbstractContainerMenu.getQuickcraftHeader(b), b & 3,
                    "cic-boot: getQuickcraftHeader(" + b + ")");
            }
            var inv = new net.minecraft.world.entity.player.Inventory(
                null, new net.minecraft.world.entity.EntityEquipment());
            var menu = new net.minecraft.world.inventory.InventoryMenu(inv, true, null);
            checkEq(0, menu.containerId, "cic-boot: InventoryMenu.containerId == 0");
            checkEq(Mc264ClientMenuEx.INVENTORY_MENU_SLOT_COUNT, menu.slots.size(),
                "cic-boot: InventoryMenu.slots.size() == 46");
            check(menu.stillValid(null), "cic-boot: InventoryMenu.stillValid");
            check(Mc264ClientMenuEx.isValidMenuClick(
                net.minecraft.world.inventory.InventoryMenu.SHIELD_SLOT,
                menu.slots.size(), 40,
                net.minecraft.world.inventory.ContainerInput.SWAP.ordinal(), vals.length),
                "cic-boot: SHIELD_SLOT (45) valid");
            check(!Mc264ClientMenuEx.isValidMenuClick(
                menu.slots.size(), menu.slots.size(), 0, 0, vals.length),
                "cic-boot: slot == slots.size() rejected");
        }
    }

    private static void testPlayerMenuDataPure() {
        checkEq(199, com.marrow.hostcore.HostCallCodec.HC_PLAYER_MENU_DATA, "pmd: HC == 199");
        checkEq(12, com.marrow.hostcore.HostCallCodec.PLAYER_MENU_DATA_REQ_WIRE_BYTES, "pmd: req == 12");
        checkEq(256, com.marrow.hostcore.HostCallCodec.MENU_MAX_DATA_SLOTS, "pmd: max == 256");
        checkEq(1028, com.marrow.hostcore.HostCallCodec.PLAYER_MENU_DATA_MAX_RESP_WIRE_BYTES, "pmd: max resp == 1028");
        check(!Mc264ServerMenu.isEligibleMenuDataPlayer(null), "pmd: null player ineligible");

        // Pure gate truth table.
        check(Mc264ServerMenu.canReadPlayerMenuData(true, true, false, true, 7, true, true, 4, 4), "pmd: allow exact match");
        check(Mc264ServerMenu.canReadPlayerMenuData(true, true, false, true, 7, true, true, 0, 0), "pmd: allow cid 0");
        check(!Mc264ServerMenu.canReadPlayerMenuData(false, true, false, true, 7, true, true, 4, 4), "pmd: deny no server");
        check(!Mc264ServerMenu.canReadPlayerMenuData(true, false, false, true, 7, true, true, 4, 4), "pmd: deny off thread");
        check(!Mc264ServerMenu.canReadPlayerMenuData(true, true, true, true, 7, true, true, 4, 4), "pmd: deny stopping");
        check(!Mc264ServerMenu.canReadPlayerMenuData(true, true, false, false, 7, true, true, 4, 4), "pmd: deny not running");
        check(!Mc264ServerMenu.canReadPlayerMenuData(true, true, false, true, 0, true, true, 4, 4), "pmd: deny player_id 0");
        check(!Mc264ServerMenu.canReadPlayerMenuData(true, true, false, true, 7, false, true, 4, 4), "pmd: deny ineligible player");
        check(!Mc264ServerMenu.canReadPlayerMenuData(true, true, false, true, 7, true, false, 4, 4), "pmd: deny null menu");
        check(!Mc264ServerMenu.canReadPlayerMenuData(true, true, false, true, 7, true, true, 4, 5), "pmd: deny mismatched cid");
        check(!Mc264ServerMenu.canReadPlayerMenuData(true, true, false, true, 7, true, true, 4, -1), "pmd: deny -1 wildcard");

        // Wire validation and null-adapter fail-closed response.
        byte[] req = new byte[12];
        byte[] out = new byte[16];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerMenu.hcPlayerMenuData(null, null, 12, out, 16), "pmd: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerMenu.hcPlayerMenuData(null, req, 11, out, 16), "pmd: short inLen");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerMenu.hcPlayerMenuData(null, new byte[8], 12, out, 16), "pmd: short in array");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerMenu.hcPlayerMenuData(null, req, 12, out, 3), "pmd: outCap < 4");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerMenu.hcPlayerMenuData(null, req, 12, null, 16), "pmd: null out");
        checkEq(4, Mc264ServerMenu.hcPlayerMenuData(null, req, 12, out, 16), "pmd: null adapter -> 4B zero");
        checkEq(0, Mc264ServerMenu.le32(out, 0), "pmd: null adapter count 0");
        checkEq(4, Mc264ServerMenu.encodeMenuData(null, 8, out, 16), "pmd: null list -> 4B zero");
        checkEq(0, Mc264ServerMenu.le32(out, 0), "pmd: null list count 0");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerMenu.encodeMenuData(null, 8, out, 3), "pmd: encode outCap < 4");

        // --- #1481: WorldRead.player_menu_slot_get gate & framing ---
        checkEq(905, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_PLAYER_MENU_SLOT_GET, "pmsg: op == 904");
        checkEq(12, com.marrow.hostcore.ServerPolicyCodec.PLAYER_MENU_SLOT_GET_REQ_BYTES, "pmsg: req == 12");
        checkEq(24, com.marrow.hostcore.ServerPolicyCodec.PLAYER_MENU_SLOT_GET_RESP_BYTES, "pmsg: resp == 24");
        check(Mc264ServerMenu.canReadPlayerMenuSlot(true, true, false, true, 7, true, true, 0, -1), "pmsg: -1 selects invMenu 0");
        check(Mc264ServerMenu.canReadPlayerMenuSlot(true, true, false, true, 7, true, true, 4, -1), "pmsg: -1 selects open 4");
        check(Mc264ServerMenu.canReadPlayerMenuSlot(true, true, false, true, 7, true, true, 0, 0), "pmsg: exact 0");
        check(Mc264ServerMenu.canReadPlayerMenuSlot(true, true, false, true, 7, true, true, 4, 4), "pmsg: exact 4");
        check(!Mc264ServerMenu.canReadPlayerMenuSlot(true, true, false, true, 7, true, true, 4, 0), "pmsg: mismatch 0 vs 4");
        check(!Mc264ServerMenu.canReadPlayerMenuSlot(true, true, false, true, 7, true, true, 4, -2), "pmsg: reject -2");
        check(!Mc264ServerMenu.canReadPlayerMenuSlot(true, true, false, true, 0, true, true, 4, -1), "pmsg: reject pid 0");
        check(!Mc264ServerMenu.canReadPlayerMenuSlot(true, false, false, true, 7, true, true, 4, -1), "pmsg: reject off-thread");
        check(!Mc264ServerMenu.canReadPlayerMenuSlot(true, true, true, true, 7, true, true, 4, -1), "pmsg: reject stopping");
        check(!Mc264ServerMenu.canReadPlayerMenuSlot(true, true, false, true, 7, false, true, 4, -1), "pmsg: reject ineligible");
        byte[] out24 = new byte[24];
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerMenu.hcPlayerMenuSlotGet(null, null, 12, out24, 24), "pmsg: null in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
            Mc264ServerMenu.hcPlayerMenuSlotGet(null, req, 11, out24, 24), "pmsg: short in");
        checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
            Mc264ServerMenu.hcPlayerMenuSlotGet(null, req, 12, out24, 23), "pmsg: outCap 23");
        checkEq(24, Mc264ServerPolicy.handleSyncCall(
            null, com.marrow.hostcore.ServerPolicyCodec.SYNC_OP_PLAYER_MENU_SLOT_GET, req, 12, out24, 24),
            "pmsg: null adapter -> 24B empty");
        checkEq(0L, com.marrow.hostcore.HostCallCodec.getLe64(out24, 0), "pmsg: empty key");
        checkEq(0L, com.marrow.hostcore.HostCallCodec.getLe64(out24, 8), "pmsg: empty amount");
        checkEq(0L, com.marrow.hostcore.HostCallCodec.getLe64(out24, 16), "pmsg: empty aux");
        checkEq(24, Mc264ServerMenu.encodeMenuSlotHandle(null, 0L, s -> 99, out24), "pmsg: null menu empty");

        // Bytecode audit: Mc264ServerMenu has zero reflection and zero client imports; Mc264BlockOps routes 199.
        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264ServerMenu.class")) {
            check(is != null, "pmd: readable Mc264ServerMenu.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean callsReflect = false;
            boolean checksSynth = false;
            boolean checksDisc = false;
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                String mn = mm.methodName().stringValue();
                if (!mn.equals("hcPlayerMenuData") && !mn.equals("encodeMenuData")
                    && !mn.equals("isEligibleMenuDataPlayer") && !mn.equals("recordDataSlot")
                    && !mn.equals("pruneDataSlots")) {
                    continue;
                }
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        String name = inv.name().stringValue();
                        if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) {
                            callsReflect = true;
                        }
                        if (name.equals("isSyntheticPlayer")) checksSynth = true;
                        if (name.equals("hasDisconnected")) checksDisc = true;
                    }
                }
            }
            check(!callsReflect, "pmd: zero reflection in Mc264ServerMenu data helpers");
            check(checksSynth && checksDisc, "pmd: checks synthetic and disconnected players");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("pmd: failed reading Mc264ServerMenu.class", ioe);
        }
        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264BlockOps.class")) {
            check(is != null, "pmd: readable Mc264BlockOps.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean routes = false;
            for (var mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("handleHostCall") || mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264ServerMenu")
                        && inv.name().stringValue().equals("hcPlayerMenuData")) {
                        routes = true;
                    }
                }
            }
            check(routes, "pmd: Mc264BlockOps.handleHostCall routes to Mc264ServerMenu.hcPlayerMenuData");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("pmd: failed reading Mc264BlockOps.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never initializes AbstractContainerMenu / DataSlot. */
    private static final class PlayerMenuDataBootstrapChecks {
        private PlayerMenuDataBootstrapChecks() {}

        static void run() {
            var table = new java.util.WeakHashMap<AbstractContainerMenu, java.util.ArrayList<net.minecraft.world.inventory.DataSlot>>();
            TestMenu m = new TestMenu(11);
            int[] costs = { 1, 14, 30 };
            for (int i = 0; i < 3; i++) {
                Mc264ServerMenu.recordDataSlot(table, m, net.minecraft.world.inventory.DataSlot.shared(costs, i));
            }
            var neg = net.minecraft.world.inventory.DataSlot.standalone();
            neg.set(-123456);
            Mc264ServerMenu.recordDataSlot(table, m, neg);

            byte[] out = new byte[com.marrow.hostcore.HostCallCodec.PLAYER_MENU_DATA_MAX_RESP_WIRE_BYTES];
            checkEq(20, Mc264ServerMenu.encodeMenuData(table.get(m), 16, out, out.length), "pmd-boot: 4 slots -> 20B");
            ByteBuffer bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN);
            checkEq(4, bb.getInt(0), "pmd-boot: count 4");
            checkEq(1, bb.getInt(4), "pmd-boot: cost 0");
            checkEq(14, bb.getInt(8), "pmd-boot: cost 1");
            checkEq(30, bb.getInt(12), "pmd-boot: cost 2");
            checkEq(-123456, bb.getInt(16), "pmd-boot: negative value");

            // Live mutation reflected without clearing DataSlot update flag.
            costs[2] = 27;
            checkEq(16, Mc264ServerMenu.encodeMenuData(table.get(m), 3, out, out.length), "pmd-boot: want=3 -> 16B");
            checkEq(3, bb.getInt(0), "pmd-boot: count 3");
            checkEq(27, bb.getInt(12), "pmd-boot: live cost 2");
            checkEq(12, Mc264ServerMenu.encodeMenuData(table.get(m), 10, out, 14), "pmd-boot: outCap=14 -> 2 vals");
            checkEq(2, bb.getInt(0), "pmd-boot: count 2");
            checkEq(4, Mc264ServerMenu.encodeMenuData(table.get(m), 0, out, out.length), "pmd-boot: want=0 -> 4B");
            checkEq(0, bb.getInt(0), "pmd-boot: count 0");

            // Cap at MENU_MAX_DATA_SLOTS (256).
            TestMenu big = new TestMenu(12);
            for (int i = 0; i < 300; i++) {
                var ds = net.minecraft.world.inventory.DataSlot.standalone();
                ds.set(i * 2);
                Mc264ServerMenu.recordDataSlot(table, big, ds);
            }
            checkEq(256, table.get(big).size(), "pmd-boot: recordDataSlot caps at 256");
            checkEq(1028, Mc264ServerMenu.encodeMenuData(table.get(big), 500, out, out.length), "pmd-boot: encode caps at 256");
            checkEq(256, bb.getInt(0), "pmd-boot: count 256");
            checkEq(510, bb.getInt(4 + 255 * 4), "pmd-boot: slot 255");

            // Real AnvilMenu registers 1 DataSlot (cost) and updates via setData.
            var inv = new net.minecraft.world.entity.player.Inventory(
                null, new net.minecraft.world.entity.EntityEquipment());
            var anvilSlots = new java.util.ArrayList<net.minecraft.world.inventory.DataSlot>();
            var anvil = new net.minecraft.world.inventory.AnvilMenu(13, inv) {
                @Override
                protected net.minecraft.world.inventory.DataSlot addDataSlot(net.minecraft.world.inventory.DataSlot slot) {
                    anvilSlots.add(slot);
                    return super.addDataSlot(slot);
                }
            };
            checkEq(1, anvilSlots.size(), "pmd-boot: AnvilMenu registers 1 DataSlot");
            anvil.setData(0, 7);
            checkEq(8, Mc264ServerMenu.encodeMenuData(anvilSlots, 4, out, out.length), "pmd-boot: AnvilMenu 8B");
            checkEq(7, bb.getInt(4), "pmd-boot: AnvilMenu cost == 7");

            // Real EnchantmentMenu registers 10 DataSlots with costs[0..2] first.
            final net.minecraft.server.level.ServerPlayer stubPlayer;
            try {
                Object u = MerchantSelectedOfferBootstrapChecks.getUnsafe();
                stubPlayer = MerchantSelectedOfferBootstrapChecks.alloc(u, net.minecraft.server.level.ServerPlayer.class);
            } catch (Exception ex) {
                throw new AssertionError("pmd-boot: alloc stub ServerPlayer", ex);
            }
            var enchInv = new net.minecraft.world.entity.player.Inventory(
                stubPlayer, new net.minecraft.world.entity.EntityEquipment());
            var enchSlots = new java.util.ArrayList<net.minecraft.world.inventory.DataSlot>();
            var ench = new net.minecraft.world.inventory.EnchantmentMenu(14, enchInv) {
                @Override
                protected net.minecraft.world.inventory.DataSlot addDataSlot(net.minecraft.world.inventory.DataSlot slot) {
                    enchSlots.add(slot);
                    return super.addDataSlot(slot);
                }
            };
            checkEq(10, enchSlots.size(), "pmd-boot: EnchantmentMenu registers 10 DataSlots");
            ench.costs[0] = 3;
            ench.costs[1] = 15;
            ench.costs[2] = 30;
            checkEq(16, Mc264ServerMenu.encodeMenuData(enchSlots, 3, out, out.length), "pmd-boot: EnchantmentMenu 3 costs");
            checkEq(3, bb.getInt(4), "pmd-boot: ench cost 0");
            checkEq(15, bb.getInt(8), "pmd-boot: ench cost 1");
            checkEq(30, bb.getInt(12), "pmd-boot: ench cost 2");

            // Prune clears when no players remain.
            Mc264ServerMenu.pruneDataSlots(table, List.of());
            check(table.isEmpty(), "pmd-boot: prune clears with empty player list");
        }
    }

    private static void testOpenPlayerInventoryPure() {
        checkEq(541, com.marrow.hostcore.CombatEntityCodec.SYNC_OP_OPEN_PLAYER_INVENTORY, "opi: op == 541");
        checkEq(12, com.marrow.hostcore.CombatEntityCodec.OPEN_PLAYER_INV_REQ_BYTES, "opi: req == 12");
        checkEq(1, com.marrow.hostcore.CombatEntityCodec.OPEN_PLAYER_INV_RESP_BYTES, "opi: resp == 1");
        checkEq(0, com.marrow.hostcore.CombatEntityCodec.PLAYER_INV_FLAG_NONE, "opi: NONE == 0");
        checkEq(1, com.marrow.hostcore.CombatEntityCodec.PLAYER_INV_READ_ONLY, "opi: READ_ONLY == 1");
        checkEq(1, com.marrow.hostcore.CombatEntityCodec.PLAYER_INV_FLAGS_MASK, "opi: MASK == 1");
        checkEq(41, Mc264PlayerInventoryMenu.PADDING_START, "opi: PADDING_START == 41");
        checkEq(45, Mc264PlayerInventoryMenu.TOP_SLOT_COUNT, "opi: TOP_SLOT_COUNT == 45");
        checkEq(81, Mc264PlayerInventoryMenu.TOTAL_SLOT_COUNT, "opi: TOTAL_SLOT_COUNT == 81");

        // Bytecode audit: zero reflection and zero client-only references in Mc264PlayerInventoryMenu.
        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264PlayerInventoryMenu.class")) {
            check(is != null, "opi: readable Mc264PlayerInventoryMenu.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean callsReflect = false;
            boolean refsClient = false;
            boolean usesGeneric9x5 = false;
            for (var mm : cm.methods()) {
                if (mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv) {
                        String owner = inv.owner().asInternalName();
                        if (owner.startsWith("java/lang/reflect/") || owner.equals("java/lang/Class")) callsReflect = true;
                        if (owner.startsWith("net/minecraft/client/")) refsClient = true;
                    } else if (ce instanceof java.lang.classfile.instruction.FieldInstruction fi) {
                        if (fi.owner().asInternalName().startsWith("net/minecraft/client/")) refsClient = true;
                        if (fi.name().stringValue().equals("GENERIC_9x5")) usesGeneric9x5 = true;
                    }
                }
            }
            check(!callsReflect, "opi: zero reflection");
            check(!refsClient, "opi: zero client refs");
            check(usesGeneric9x5, "opi: uses MenuType.GENERIC_9x5");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("opi: failed reading Mc264PlayerInventoryMenu.class", ioe);
        }
        try (java.io.InputStream is = Mc264PillarGPr3Test.class.getResourceAsStream("Mc264EntityCombat.class")) {
            check(is != null, "opi: readable Mc264EntityCombat.class");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean routes = false;
            for (var mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals("handleSyncCall") || mm.code().isEmpty()) continue;
                for (var ce : mm.code().get()) {
                    if (ce instanceof java.lang.classfile.instruction.InvokeInstruction inv
                        && inv.owner().asInternalName().equals("com/marrow/mc264/Mc264PlayerInventoryMenu")
                        && inv.name().stringValue().equals("syncOpenPlayerInventory")) {
                        routes = true;
                    }
                }
            }
            check(routes, "opi: Mc264EntityCombat routes syncOpenPlayerInventory");
        } catch (java.io.IOException ioe) {
            throw new AssertionError("opi: failed reading Mc264EntityCombat.class", ioe);
        }
    }

    /** Isolated so compile-only MARROW_MC264_CP never initializes AbstractContainerMenu / ServerPlayer. */
    private static final class OpenPlayerInventoryBootstrapChecks {
        private OpenPlayerInventoryBootstrapChecks() {}

        static void run() {
            // 1. Gate truth table & wire validation.
            check(Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, true, 1, 2, true, true, true, true), "opi-b: allow");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(false, true, false, true, 1, 2, true, true, true, true), "opi-b: no srv");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, false, false, true, 1, 2, true, true, true, true), "opi-b: off thread");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, true, true, 1, 2, true, true, true, true), "opi-b: stopping");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, false, 1, 2, true, true, true, true), "opi-b: not running");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, true, 0, 2, true, true, true, true), "opi-b: viewer 0");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, true, 1, 0, true, true, true, true), "opi-b: target 0");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, true, 2, 2, true, true, true, true), "opi-b: self");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, true, 1, 2, false, true, true, true), "opi-b: bad viewer");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, true, 1, 2, true, false, true, true), "opi-b: bad target");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, true, 1, 2, true, true, false, true), "opi-b: aliased inv");
            check(!Mc264PlayerInventoryMenu.canOpenPlayerInventory(true, true, false, true, 1, 2, true, true, true, false), "opi-b: null level");

            byte[] req = new byte[12];
            byte[] out = new byte[1];
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264PlayerInventoryMenu.syncOpenPlayerInventory(null, null, req, 11, out, 1), "opi-b: short req");
            com.marrow.hostcore.PlayerOpsCodec.putLe32(req, 8, 2);
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_BAD_ARG,
                Mc264PlayerInventoryMenu.syncOpenPlayerInventory(null, null, req, 12, out, 1), "opi-b: bad flags");
            com.marrow.hostcore.PlayerOpsCodec.putLe32(req, 8, 1);
            checkEq(com.marrow.hostcore.HostCallCodec.HC_ERR_TOO_SMALL,
                Mc264PlayerInventoryMenu.syncOpenPlayerInventory(null, null, req, 12, out, 0), "opi-b: outCap 0");
            checkEq(1, Mc264PlayerInventoryMenu.syncOpenPlayerInventory(null, null, req, 12, out, 1), "opi-b: null srv -> 1B");
            checkEq(0, out[0], "opi-b: null srv -> false");

            // 2. Build runtime ServerPlayer stub via ClassFile (no compile-time GameProfile dep).
            try {
                var cdSelf = java.lang.constant.ClassDesc.of("com.marrow.mc264.InvSeePlayerStub");
                var cdSuper = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerPlayer");
                var cdBool = java.lang.constant.ConstantDescs.CD_boolean;
                var cdLvl = java.lang.constant.ClassDesc.of("net.minecraft.server.level.ServerLevel");
                var cdInv = java.lang.constant.ClassDesc.of("net.minecraft.world.entity.player.Inventory");
                int pub = java.lang.classfile.ClassFile.ACC_PUBLIC;
                byte[] bytes = java.lang.classfile.ClassFile.of().build(cdSelf, cb -> {
                    cb.withFlags(pub | java.lang.classfile.ClassFile.ACC_FINAL);
                    cb.withSuperclass(cdSuper);
                    cb.withField("alive", cdBool, pub);
                    cb.withField("dying", cdBool, pub);
                    cb.withField("removed", cdBool, pub);
                    cb.withField("disc", cdBool, pub);
                    cb.withField("spec", cdBool, pub);
                    cb.withField("inf", cdBool, pub);
                    cb.withField("allowEquip", cdBool, pub);
                    cb.withField("lvl", cdLvl, pub);
                    cb.withField("inv", cdInv, pub);
                    var z = java.lang.constant.MethodTypeDesc.ofDescriptor("()Z");
                    cb.withMethodBody("isAlive", z, pub, c -> c.aload(0).getfield(cdSelf, "alive", cdBool).ireturn());
                    cb.withMethodBody("isDeadOrDying", z, pub, c -> c.aload(0).getfield(cdSelf, "dying", cdBool).ireturn());
                    cb.withMethodBody("hasDisconnected", z, pub, c -> c.aload(0).getfield(cdSelf, "disc", cdBool).ireturn());
                    cb.withMethodBody("isSpectator", z, pub, c -> c.aload(0).getfield(cdSelf, "spec", cdBool).ireturn());
                    cb.withMethodBody("hasInfiniteMaterials", z, pub, c -> c.aload(0).getfield(cdSelf, "inf", cdBool).ireturn());
                    cb.withMethodBody("isCreative", z, pub, c -> c.aload(0).getfield(cdSelf, "inf", cdBool).ireturn());
                    cb.withMethodBody("level", java.lang.constant.MethodTypeDesc.ofDescriptor("()Lnet/minecraft/server/level/ServerLevel;"), pub,
                        c -> c.aload(0).getfield(cdSelf, "lvl", cdLvl).areturn());
                    cb.withMethodBody("getInventory", java.lang.constant.MethodTypeDesc.ofDescriptor("()Lnet/minecraft/world/entity/player/Inventory;"), pub,
                        c -> c.aload(0).getfield(cdSelf, "inv", cdInv).areturn());
                    cb.withMethodBody("canUseSlot", java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/entity/EquipmentSlot;)Z"), pub,
                        c -> c.iconst_1().ireturn());
                    cb.withMethodBody("isEquippableInSlot",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/entity/EquipmentSlot;)Z"), pub,
                        c -> c.aload(0).getfield(cdSelf, "allowEquip", cdBool).ireturn());
                    cb.withMethodBody("onEquipItem",
                        java.lang.constant.MethodTypeDesc.ofDescriptor("(Lnet/minecraft/world/entity/EquipmentSlot;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)V"), pub,
                        c -> c.return_());
                });
                Class<?> stubCls = java.lang.invoke.MethodHandles.lookup().defineClass(bytes);
                Object u = MerchantSelectedOfferBootstrapChecks.getUnsafe();
                var viewer = (net.minecraft.server.level.ServerPlayer) MerchantSelectedOfferBootstrapChecks.alloc(u, stubCls);
                var target = (net.minecraft.server.level.ServerPlayer) MerchantSelectedOfferBootstrapChecks.alloc(u, stubCls);
                var other = (net.minecraft.server.level.ServerPlayer) MerchantSelectedOfferBootstrapChecks.alloc(u, stubCls);
                var lvlA = MerchantSelectedOfferBootstrapChecks.alloc(u, net.minecraft.server.level.ServerLevel.class);
                var lvlB = MerchantSelectedOfferBootstrapChecks.alloc(u, net.minecraft.server.level.ServerLevel.class);
                var conn = MerchantSelectedOfferBootstrapChecks.alloc(u, net.minecraft.server.network.ServerGamePacketListenerImpl.class);
                var vInv = new net.minecraft.world.entity.player.Inventory(viewer, new net.minecraft.world.entity.EntityEquipment());
                var tInv = new net.minecraft.world.entity.player.Inventory(target, new net.minecraft.world.entity.EntityEquipment());
                viewer.connection = conn;
                target.connection = conn;
                stubCls.getField("alive").setBoolean(viewer, true);
                stubCls.getField("alive").setBoolean(target, true);
                stubCls.getField("lvl").set(viewer, lvlA);
                stubCls.getField("lvl").set(target, lvlB); // cross-dimension open allowed
                stubCls.getField("inv").set(viewer, vInv);
                stubCls.getField("inv").set(target, tInv);

                // Populate target inventory (including BODY slot 41 which MUST NOT leak into padding!).
                tInv.setItem(9, new ItemStack(Items.ARROW, 64));
                tInv.setItem(0, new ItemStack(Items.DIAMOND_SWORD, 1));
                tInv.setItem(36, new ItemStack(Items.IRON_BOOTS, 1));
                tInv.setItem(39, new ItemStack(Items.IRON_HELMET, 1));
                tInv.setItem(40, new ItemStack(Items.SHIELD, 1));
                tInv.setItem(41, new ItemStack(Items.DIAMOND, 5));

                var changed = new java.util.ArrayList<net.minecraft.server.level.ServerPlayer>();
                var menu = new Mc264PlayerInventoryMenu(7, vInv, viewer, target, tInv, false, changed::add);
                checkEq(81, menu.slots.size(), "opi-b: 81 slots");
                check(menu.getType() == net.minecraft.world.inventory.MenuType.GENERIC_9x5, "opi-b: GENERIC_9x5");
                check(menu.slots.get(0).getItem().is(Items.ARROW) && menu.slots.get(0).getItem().getCount() == 64, "opi-b: slot 0 -> inv 9");
                check(menu.slots.get(27).getItem().is(Items.DIAMOND_SWORD), "opi-b: slot 27 -> inv 0");
                check(menu.slots.get(36).getItem().is(Items.IRON_BOOTS), "opi-b: slot 36 -> boots");
                check(menu.slots.get(39).getItem().is(Items.IRON_HELMET), "opi-b: slot 39 -> helmet");
                check(menu.slots.get(40).getItem().is(Items.SHIELD), "opi-b: slot 40 -> offhand");
                for (int p = 41; p <= 44; p++) {
                    Slot ps = menu.slots.get(p);
                    check(ps.getItem().isEmpty(), "opi-b: padding " + p + " empty (no BODY/SADDLE leak)");
                    check(!ps.mayPlace(new ItemStack(Items.APPLE)), "opi-b: padding " + p + " no mayPlace");
                    check(!ps.mayPickup(viewer), "opi-b: padding " + p + " no mayPickup");
                    check(!menu.canDragTo(ps), "opi-b: padding " + p + " no drag");
                    check(!menu.canTakeItemForPickAll(new ItemStack(Items.APPLE), ps), "opi-b: padding " + p + " no pickAll");
                    check(menu.quickMoveStack(viewer, p).isEmpty(), "opi-b: padding " + p + " no quickMove");
                }

                // Armor slot max stack 1, mayPlace delegates to isEquippableInSlot, Curse of Binding blocks pickup.
                checkEq(1, menu.slots.get(39).getMaxStackSize(), "opi-b: armor max stack 1");
                stubCls.getField("allowEquip").setBoolean(target, false);
                check(!menu.slots.get(39).mayPlace(new ItemStack(Items.APPLE)), "opi-b: armor rejects non-equippable");
                stubCls.getField("allowEquip").setBoolean(target, true);
                check(menu.slots.get(39).mayPlace(new ItemStack(Items.IRON_HELMET)), "opi-b: armor accepts equippable");

                var wl = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
                var enchReg = wl.lookupOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT);
                var binding = enchReg.getOrThrow(net.minecraft.world.item.enchantment.Enchantments.BINDING_CURSE);
                ItemStack cursedHelm = new ItemStack(Items.IRON_HELMET, 1);
                cursedHelm.enchant(binding, 1);
                tInv.setItem(39, cursedHelm);
                stubCls.getField("inf").setBoolean(viewer, false);
                check(!menu.slots.get(39).mayPickup(viewer), "opi-b: binding curse blocks survival pickup");
                check(menu.quickMoveStack(viewer, 39).isEmpty(), "opi-b: binding curse blocks quickMove");
                stubCls.getField("inf").setBoolean(viewer, true);
                check(menu.slots.get(39).mayPickup(viewer), "opi-b: infinite materials bypasses binding curse");
                stubCls.getField("inf").setBoolean(viewer, false);

                // Live transfer (shift-click 64 arrows from target slot 0 -> viewer): zero dupe, sync callback fired.
                changed.clear();
                ItemStack moved = menu.quickMoveStack(viewer, 0);
                check(moved.is(Items.ARROW) && moved.getCount() == 64, "opi-b: quickMove arrows");
                check(tInv.getItem(9).isEmpty(), "opi-b: target inv 9 now empty");
                int vArrows = 0;
                for (int i = 0; i < 36; i++) {
                    if (vInv.getItem(i).is(Items.ARROW)) vArrows += vInv.getItem(i).getCount();
                }
                checkEq(64, vArrows, "opi-b: viewer got exact 64 arrows (zero dupe)");
                check(changed.stream().anyMatch(x -> x == target) && changed.stream().anyMatch(x -> x == viewer), "opi-b: republished target & viewer");

                // Fill target 0..35; shift-click from viewer MUST NOT move into 36..44 or loop.
                for (int i = 0; i < 36; i++) tInv.setItem(i, new ItemStack(Items.COBBLESTONE, 64));
                vInv.setItem(9, new ItemStack(Items.APPLE, 3));
                check(menu.quickMoveStack(viewer, 45).isEmpty(), "opi-b: full target returns EMPTY");
                checkEq(3, vInv.getItem(9).getCount(), "opi-b: viewer apple untouched");
                check(menu.slots.get(41).getItem().isEmpty(), "opi-b: padding still empty");

                // Read-only menu blocks all top-slot mutations (including PICKUP_ALL from viewer slot).
                tInv.setItem(9, new ItemStack(Items.APPLE, 10));
                changed.clear();
                var ro = new Mc264PlayerInventoryMenu(8, vInv, viewer, target, tInv, true, changed::add);
                for (int i = 0; i < 45; i++) {
                    Slot s = ro.slots.get(i);
                    check(!s.mayPlace(new ItemStack(Items.APPLE)), "opi-b: ro no mayPlace " + i);
                    check(!s.mayPickup(viewer), "opi-b: ro no mayPickup " + i);
                    check(!ro.canDragTo(s), "opi-b: ro no drag " + i);
                    check(!ro.canTakeItemForPickAll(new ItemStack(Items.APPLE), s), "opi-b: ro no pickAll " + i);
                }
                ro.clicked(0, 0, net.minecraft.world.inventory.ContainerInput.PICKUP, viewer);
                ro.clicked(0, 0, net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, viewer);
                ro.clicked(0, 0, net.minecraft.world.inventory.ContainerInput.SWAP, viewer);
                ro.clicked(0, 0, net.minecraft.world.inventory.ContainerInput.THROW, viewer);
                ro.clicked(45, 0, net.minecraft.world.inventory.ContainerInput.QUICK_MOVE, viewer);
                ro.setCarried(new ItemStack(Items.APPLE, 1));
                ro.clicked(45, 0, net.minecraft.world.inventory.ContainerInput.PICKUP_ALL, viewer);
                checkEq(10, tInv.getItem(9).getCount(), "opi-b: ro target apples untouched");
                check(changed.isEmpty(), "opi-b: ro never fired target sync");

                // stillValid checks: cross-dim ok, other player/death/remove/disconnect/dim-change/spectator close.
                check(menu.stillValid(viewer), "opi-b: valid initially (cross-dim)");
                check(!menu.stillValid(other), "opi-b: invalid for other player");
                stubCls.getField("spec").setBoolean(viewer, true);
                check(!menu.stillValid(viewer), "opi-b: writable closes on viewer spectator");
                check(ro.stillValid(viewer), "opi-b: read-only stays valid for spectator viewer");
                stubCls.getField("spec").setBoolean(viewer, false);
                stubCls.getField("lvl").set(target, lvlA);
                check(!menu.stillValid(viewer), "opi-b: closes on target dim change");
                stubCls.getField("lvl").set(target, lvlB);
                stubCls.getField("lvl").set(viewer, lvlB);
                check(!menu.stillValid(viewer), "opi-b: closes on viewer dim change");
                stubCls.getField("lvl").set(viewer, lvlA);
                stubCls.getField("alive").setBoolean(target, false);
                check(!menu.stillValid(viewer), "opi-b: closes on target death");
                stubCls.getField("alive").setBoolean(target, true);
                stubCls.getField("disc").setBoolean(target, true);
                check(!menu.stillValid(viewer), "opi-b: closes on target disconnect");
                stubCls.getField("disc").setBoolean(target, false);
                var rr = net.minecraft.world.entity.Entity.class.getDeclaredField("removalReason");
                rr.setAccessible(true);
                rr.set(viewer, net.minecraft.world.entity.Entity.RemovalReason.DISCARDED);
                check(!menu.stillValid(viewer), "opi-b: closes on viewer removed");
            } catch (Exception ex) {
                throw new AssertionError("opi-b: bootstrap test failed", ex);
            }
        }
    }
}
