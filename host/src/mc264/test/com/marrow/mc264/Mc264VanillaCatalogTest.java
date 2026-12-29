package com.marrow.mc264;

import com.marrow.hostcore.Xxh64;
import java.util.Arrays;
import java.util.List;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.server.Bootstrap;
import net.minecraft.util.context.ContextMap;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.display.SlotDisplay;

/** Unit tests for {@link Mc264VanillaCatalog#resolveAtoms} singleton fast path (#3803). */
public final class Mc264VanillaCatalogTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        // Compile-only CP checks.
        Mc264VanillaCatalog.AtomCache lazy = new Mc264VanillaCatalog.AtomCache();
        check(!lazy.isAllocated(), "AtomCache starts unallocated");
        check(Mc264VanillaCatalog.resolveAtoms(null, null, lazy).length == 0, "null SlotDisplay -> empty");
        check(!lazy.isAllocated(), "null SlotDisplay does not allocate map");

        if (Mc264VanillaCatalogTest.class.getClassLoader().getResource("org/slf4j/Logger.class") == null
            || Mc264VanillaCatalogTest.class.getClassLoader().getResource("com/mojang/util/UndashedUuid.class") == null) {
            System.out.println("[Mc264VanillaCatalogTest] SKIP bootstrapped SlotDisplay checks on compile-only CP");
            System.out.println("[Mc264VanillaCatalogTest] PASS (" + checks + " checks)");
            return;
        }

        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        var look = net.minecraft.data.registries.VanillaRegistries.createWorldLookup();
        var reload = net.minecraft.data.registries.VanillaRegistries.createReloadableLookup(look);
        for (var pending : net.minecraft.core.registries.BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reload)) {
            pending.apply();
        }
        long stoneH = Xxh64.hash("minecraft:stone");
        long dirtH = Xxh64.hash("minecraft:dirt");

        // Empty display and empty TagSlotDisplay.
        check(Mc264VanillaCatalog.resolveAtoms(SlotDisplay.Empty.INSTANCE, ContextMap.EMPTY, lazy).length == 0,
            "Empty.INSTANCE -> empty");
        check(Mc264VanillaCatalog.resolveAtoms(new SlotDisplay.TagSlotDisplay(HolderSet.empty()), ContextMap.EMPTY, lazy).length == 0,
            "empty HolderSet -> empty");
        check(!lazy.isAllocated(), "empty displays do not allocate map");

        // Two-item ingredient uses general path and leaves singleton cache unallocated.
        SlotDisplay two = Ingredient.of(Items.STONE, Items.DIRT).display();
        long[] twoAtoms = Mc264VanillaCatalog.resolveAtoms(two, ContextMap.EMPTY, lazy);
        check(Arrays.equals(new long[] { stoneH, dirtH }, twoAtoms), "two-item ordered parity");
        check(!lazy.isAllocated(), "multi-item display does not allocate singleton map");

        // Singleton TagSlotDisplay (Ingredient.of(Items.STONE).display()) and ItemSlotDisplay share cached array.
        SlotDisplay oneTag = Ingredient.of(Items.STONE).display();
        SlotDisplay oneItem = new SlotDisplay.ItemSlotDisplay(Items.STONE);
        long[] a1 = Mc264VanillaCatalog.resolveAtoms(oneTag, ContextMap.EMPTY, lazy);
        long[] a2 = Mc264VanillaCatalog.resolveAtoms(oneTag, ContextMap.EMPTY, lazy);
        long[] a3 = Mc264VanillaCatalog.resolveAtoms(oneItem, ContextMap.EMPTY, lazy);
        check(Arrays.equals(new long[] { stoneH }, a1), "singleton stone hash");
        check(a1 == a2 && a1 == a3, "singleton array reused across TagSlotDisplay and ItemSlotDisplay");
        check(lazy.isAllocated(), "cache allocated on first singleton");

        // Uncached overload returns equal distinct array.
        long[] unc = Mc264VanillaCatalog.resolveAtoms(oneTag, ContextMap.EMPTY);
        check(Arrays.equals(a1, unc) && unc != a1, "uncached singleton matches");

        // AIR resolves to empty.
        SlotDisplay airTag = new SlotDisplay.TagSlotDisplay(HolderSet.direct(Holder.direct(Items.AIR)));
        check(Mc264VanillaCatalog.resolveAtoms(airTag, ContextMap.EMPTY, lazy).length == 0, "AIR -> empty");

        // Unbound and throwing HolderSets fall through safely without throwing.
        @SuppressWarnings("unchecked")
        HolderSet<Item> unbound = (HolderSet<Item>) java.lang.reflect.Proxy.newProxyInstance(
            Mc264VanillaCatalogTest.class.getClassLoader(),
            new Class<?>[] { HolderSet.class },
            (_, m, _) -> switch (m.getName()) {
                case "isBound" -> Boolean.FALSE;
                case "stream" -> java.util.stream.Stream.empty();
                default -> throw new IllegalStateException("unbound");
            });
        check(Mc264VanillaCatalog.resolveAtoms(new SlotDisplay.TagSlotDisplay(unbound), ContextMap.EMPTY, lazy).length == 0,
            "unbound HolderSet -> empty");
        @SuppressWarnings("unchecked")
        HolderSet<Item> throwing = (HolderSet<Item>) java.lang.reflect.Proxy.newProxyInstance(
            Mc264VanillaCatalogTest.class.getClassLoader(),
            new Class<?>[] { HolderSet.class },
            (_, _, _) -> { throw new IllegalStateException("boom"); });
        check(Mc264VanillaCatalog.resolveAtoms(new SlotDisplay.TagSlotDisplay(throwing), ContextMap.EMPTY, lazy).length == 0,
            "throwing HolderSet -> empty");

        // Composite display preserves first-seen order and deduplicates.
        SlotDisplay comp = new SlotDisplay.Composite(List.of(oneItem, new SlotDisplay.ItemSlotDisplay(Items.DIRT), oneItem));
        check(Arrays.equals(new long[] { stoneH, dirtH },
            Mc264VanillaCatalog.resolveAtoms(comp, ContextMap.EMPTY, lazy)), "composite dedup order");

        // Fresh cache per build does not share across builds.
        Mc264VanillaCatalog.AtomCache nextBuild = new Mc264VanillaCatalog.AtomCache();
        long[] b1 = Mc264VanillaCatalog.resolveAtoms(oneTag, ContextMap.EMPTY, nextBuild);
        check(Arrays.equals(a1, b1) && b1 != a1, "fresh AtomCache per build");

        System.out.println("[Mc264VanillaCatalogTest] PASS (" + checks + " checks)");
    }
}