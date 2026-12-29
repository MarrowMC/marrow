package com.marrow.mc264;

import com.marrow.bridge.MarrowBridge;
import com.marrow.bridge.MarrowComponentBindTracked;
import net.minecraft.SharedConstants;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.Item;

/**
 * Verifies O(1) generation-gated caching and exact transition semantics for
 * {@link Mc264BlockOps#areItemComponentsBound()} (#3582).
 */
public final class Mc264ItemComponentsReadinessTest {
    private static int checks;

    private Mc264ItemComponentsReadinessTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testBridgeGenerationAndNull() {
        long g0 = MarrowBridge.holderComponentsGeneration();
        MarrowBridge.onHolderComponentsBound();
        long g1 = MarrowBridge.holderComponentsGeneration();
        check(g1 == g0 + 1L, "onHolderComponentsBound increments generation");
        check(!Mc264BlockOps.areItemComponentsBound(null, false), "null registry returns false");
        check(!Mc264BlockOps.areItemComponentsBound(null, true), "null registry tracked returns false");
    }

    @SuppressWarnings("deprecation")
    private static void testBootstrapTransitions() {
        var reg = BuiltInRegistries.ITEM;
        int size = reg.size();
        check(size > 100, "vanilla item registry populated: " + size);

        // Confirm every item's intrusive holder matches the registry's Holder.Reference.
        for (int i = 0; i < size; i++) {
            Item item = reg.byId(i);
            Holder.Reference<Item> fromReg = reg.get(i).orElse(null);
            if (item == null || item.builtInRegistryHolder() != fromReg) {
                throw new AssertionError("holder mismatch at item id " + i);
            }
        }
        check(true, "all " + size + " item builtInRegistryHolder references match registry entries");

        Holder.Reference<Item> firstRef = reg.byId(0).builtInRegistryHolder();
        boolean hookInstalled = firstRef instanceof MarrowComponentBindTracked;

        // 1. Repeated unbound checks in tracked mode perform only 1 scan across 111 calls.
        Mc264BlockOps.invalidateItemComponentsBoundCache();
        long scans0 = Mc264BlockOps.itemComponentsScanCount();
        for (int i = 0; i < 111; i++) {
            if (Mc264BlockOps.areItemComponentsBound(reg, true)) {
                throw new AssertionError("expected unbound on call " + i);
            }
        }
        long scans1 = Mc264BlockOps.itemComponentsScanCount();
        check(scans1 - scans0 == 1L, "111 tracked unbound checks perform 1 scan, got " + (scans1 - scans0));

        // 2. Partial / mixed readiness: bind only a late holder while index 0 remains unbound.
        Holder.Reference<Item> lateRef = reg.byId(size - 1).builtInRegistryHolder();
        check(!firstRef.areComponentsBound() && !lateRef.areComponentsBound(), "both holders start unbound");
        lateRef.bindComponents(DataComponentMap.EMPTY);
        if (!hookInstalled) {
            MarrowBridge.onHolderComponentsBound();
        }
        check(Mc264BlockOps.areItemComponentsBound(reg, true), "partial bind of last holder transitions to true");
        long scans2 = Mc264BlockOps.itemComponentsScanCount();
        check(scans2 - scans1 == 1L, "first check after partial bind scans once");
        for (int i = 0; i < 20; i++) {
            check(Mc264BlockOps.areItemComponentsBound(reg, true), "cached partial bound stays true");
        }
        check(Mc264BlockOps.itemComponentsScanCount() == scans2, "repeated partial bound checks skip scan");

        // 3. Unbind / reset back to unbound, then verify re-scan.
        lateRef.bindComponents(null);
        if (!hookInstalled) {
            Mc264BlockOps.invalidateItemComponentsBoundCache();
        }
        check(!Mc264BlockOps.areItemComponentsBound(reg, true), "unbind transitions back to false");
        long scans3 = Mc264BlockOps.itemComponentsScanCount();
        check(scans3 - scans2 == 1L, "first check after unbind scans once");

        // 4. Explicit registry-reset invalidation forces a fresh scan even without bindComponents.
        Mc264BlockOps.invalidateItemComponentsBoundCache();
        check(!Mc264BlockOps.areItemComponentsBound(reg, true), "still unbound after explicit invalidation");
        long scans4 = Mc264BlockOps.itemComponentsScanCount();
        check(scans4 - scans3 == 1L, "explicit invalidation forces exactly one rescan");

        // 5. Default entry point: verify unhooked fallback stays accurate (or hooked stays O(1)).
        Mc264BlockOps.invalidateItemComponentsBoundCache();
        long scansBeforeDefault = Mc264BlockOps.itemComponentsScanCount();
        for (int i = 0; i < 10; i++) {
            check(!Mc264BlockOps.areItemComponentsBound(), "default areItemComponentsBound is false pre-bind");
        }
        long defaultUnboundScans = Mc264BlockOps.itemComponentsScanCount() - scansBeforeDefault;
        if (hookInstalled) {
            check(defaultUnboundScans == 1L, "hooked default entry scans once across 10 calls, got " + defaultUnboundScans);
        } else {
            check(defaultUnboundScans == 10L, "unhooked default entry does not cache stale false, got " + defaultUnboundScans);
        }

        // 6. Full vanilla component binding (without manual generation bump!).
        var worldLookup = VanillaRegistries.createWorldLookup();
        var reloadable = VanillaRegistries.createReloadableLookup(worldLookup);
        for (var pending : BuiltInRegistries.DATA_COMPONENT_INITIALIZERS.build(reloadable)) {
            pending.apply();
        }
        long scansBeforeBound = Mc264BlockOps.itemComponentsScanCount();
        for (int i = 0; i < 111; i++) {
            if (!Mc264BlockOps.areItemComponentsBound()) {
                throw new AssertionError("expected bound after PendingComponents.apply() on call " + i);
            }
        }
        long defaultBoundScans = Mc264BlockOps.itemComponentsScanCount() - scansBeforeBound;
        if (hookInstalled) {
            check(defaultBoundScans == 1L, "hooked default entry scans once across 111 bound calls, got " + defaultBoundScans);
        } else {
            check(defaultBoundScans == 111L, "unhooked default entry checks each call, got " + defaultBoundScans);
        }
        check(firstRef.areComponentsBound(), "first item holder is bound after vanilla apply");
        Mc264BlockOps.invalidateItemComponentsBoundCache();
        System.out.println("[Mc264ItemComponentsReadinessTest] PASS (" + checks + " checks, items="
            + size + ", hookInstalled=" + hookInstalled + ")");
    }

    public static void main(String[] args) {
        testBridgeGenerationAndNull();
        if (Mc264ItemComponentsReadinessTest.class.getClassLoader().getResource("org/slf4j/LoggerFactory.class") == null) {
            System.out.println("[Mc264ItemComponentsReadinessTest] PASS (bootstrap skipped, " + checks + " checks)");
            return;
        }
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
        testBootstrapTransitions();
    }
}