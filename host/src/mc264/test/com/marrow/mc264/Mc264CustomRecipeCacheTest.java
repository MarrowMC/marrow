package com.marrow.mc264;

import com.marrow.hostcore.HostCallCodec;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.HashSet;
import java.util.Set;

/**
 * Slim-CP-safe unit and bytecode tests for issue #4177: {@link MarrowCustomRecipe} bounded
 * per-tick LRU evaluation cache, shift-click monotone miss reuse, epoch invalidation, and
 * {@code hasActiveExtHook} / {@code hasPendingServerCommands} fast-path wiring.
 */
public final class Mc264CustomRecipeCacheTest {
    private Mc264CustomRecipeCacheTest() {}

    private static void check(boolean cond, String msg) {
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static Set<String> methodInvokes(String resource, String methodName) throws Exception {
        Set<String> out = new HashSet<>();
        try (InputStream is = Mc264CustomRecipeCacheTest.class.getClassLoader().getResourceAsStream(resource)) {
            check(is != null, resource + " present");
            ClassModel cm = ClassFile.of().parse(is.readAllBytes());
            for (MethodModel mm : cm.methods()) {
                if (!mm.methodName().stringValue().equals(methodName)) {
                    continue;
                }
                mm.code().ifPresent(code -> {
                    for (CodeElement el : code) {
                        if (el instanceof InvokeInstruction inv) {
                            out.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                        }
                    }
                });
            }
        }
        return out;
    }

    private static HostCallCodec.CraftStack[] grid(long itemHash, int count, int meta) {
        return new HostCallCodec.CraftStack[] {
            new HostCallCodec.CraftStack(itemHash, count, meta),
            HostCallCodec.CraftStack.EMPTY,
        };
    }

    private static void testCacheBehavior() {
        MarrowCustomRecipe.EvalCache cache = new MarrowCustomRecipe.EvalCache();
        cache.syncEpoch(10, 1, 0L, 1L, 1L, 1L);

        // 1. 300 distinct custom recipes fit without thrashing on the same tick.
        HostCallCodec.CraftStack[] g64 = grid(0xAAAAL, 64, 0);
        for (int r = 0; r < 300; r++) {
            long rh = 0x1000L + r;
            MarrowCustomRecipe.MissKey mk = new MarrowCustomRecipe.MissKey(rh, 2, 1, g64);
            check(!cache.isCachedMiss(mk, g64), "initial miss absent for r=" + r);
            cache.putMiss(mk, g64);
        }
        check(cache.missCount() == 300, "300 misses retained without thrashing");

        // 2. Shift-click decrement 64 -> 63 -> ... -> 1 reuses all 300 cached misses.
        int dispatches = 0;
        for (int c = 63; c >= 1; c--) {
            HostCallCodec.CraftStack[] gc = grid(0xAAAAL, c, 0);
            for (int r = 0; r < 300; r++) {
                MarrowCustomRecipe.MissKey mk = new MarrowCustomRecipe.MissKey(0x1000L + r, 2, 1, gc);
                if (!cache.isCachedMiss(mk, gc)) {
                    dispatches++;
                }
            }
        }
        check(dispatches == 0, "0 extra dispatches across 63 shift-click decrements (got " + dispatches + ")");

        // 3. Different component meta or higher slot count re-evaluates.
        HostCallCodec.CraftStack[] gMeta = grid(0xAAAAL, 1, 7);
        check(!cache.isCachedMiss(new MarrowCustomRecipe.MissKey(0x1000L, 2, 1, gMeta), gMeta),
            "different metaId misses cache");
        HostCallCodec.CraftStack[] g1 = grid(0xBBBBL, 1, 0);
        HostCallCodec.CraftStack[] g2 = grid(0xBBBBL, 2, 0);
        MarrowCustomRecipe.MissKey mkB = new MarrowCustomRecipe.MissKey(0x2000L, 2, 1, g1);
        cache.putMiss(mkB, g1);
        check(cache.isCachedMiss(mkB, g1), "same count hits miss cache");
        check(!cache.isCachedMiss(mkB, g2), "increased count re-evaluates");

        // 4. Positive hits key on exact count (preserving stateful per-craft handlers).
        MarrowCustomRecipe.CachedEval dummyHit = new MarrowCustomRecipe.CachedEval(null, false, null);
        MarrowCustomRecipe.EvalKey hk2 = new MarrowCustomRecipe.EvalKey(0x3000L, 2, 1, g2);
        MarrowCustomRecipe.EvalKey hk1 = new MarrowCustomRecipe.EvalKey(0x3000L, 2, 1, g1);
        cache.putHit(hk2, dummyHit);
        check(cache.getHit(hk2) == dummyHit, "exact-count hit returned");
        check(cache.getHit(hk1) == null, "different-count hit misses so stateful handlers re-run");

        // 5. Bounded LRU cap evicts eldest past MAX_EVAL_CACHE_ENTRIES.
        int cap = MarrowCustomRecipe.MAX_EVAL_CACHE_ENTRIES;
        for (int r = 0; r < cap + 50; r++) {
            long rh = 0x9000L + r;
            cache.putMiss(new MarrowCustomRecipe.MissKey(rh, 2, 1, g1), g1);
        }
        check(cache.missCount() == cap, "miss cache capped at " + cap + " (got " + cache.missCount() + ")");

        // 6. Invalidation on tick, serverId, cacheEpoch, packEpoch, dataRevision, and componentEpoch.
        cache.syncEpoch(11, 1, 0L, 1L, 1L, 1L);
        check(cache.hitCount() == 0 && cache.missCount() == 0, "cleared on tick change");

        cache.putHit(hk2, dummyHit);
        cache.syncEpoch(11, 2, 0L, 1L, 1L, 1L);
        check(cache.hitCount() == 0, "cleared on server identity change");

        cache.putHit(hk2, dummyHit);
        cache.syncEpoch(11, 2, 1L, 1L, 1L, 1L);
        check(cache.hitCount() == 0, "cleared on cacheEpoch change");

        cache.putHit(hk2, dummyHit);
        cache.syncEpoch(11, 2, 1L, 2L, 1L, 1L);
        check(cache.hitCount() == 0, "cleared on packEpoch change");

        cache.putHit(hk2, dummyHit);
        cache.syncEpoch(11, 2, 1L, 2L, 2L, 1L);
        check(cache.hitCount() == 0, "cleared on dataRevision change");

        cache.putHit(hk2, dummyHit);
        cache.syncEpoch(11, 2, 1L, 2L, 2L, 2L);
        check(cache.hitCount() == 0, "cleared on componentEpoch change");

        long epBefore = MarrowCustomRecipe.EvalCache.currentEpoch();
        MarrowCustomRecipe.EvalCache.invalidate();
        check(MarrowCustomRecipe.EvalCache.currentEpoch() == epBefore + 1L, "EvalCache.invalidate bumps epoch");
    }

    private static void testBytecodeWiring() throws Exception {
        Set<String> mcrEval = methodInvokes("com/marrow/mc264/MarrowCustomRecipe.class", "evaluate");
        check(mcrEval.contains("com/marrow/hostcore/HostCoreRuntime.hasActiveExtHook"),
            "MarrowCustomRecipe.evaluate uses hasActiveExtHook");
        check(!mcrEval.contains("com/marrow/hostcore/HostCoreRuntime.hasActiveExtHooks"),
            "MarrowCustomRecipe.evaluate does not use coarse hasActiveExtHooks");

        Set<String> mcrAssemble = methodInvokes("com/marrow/mc264/MarrowCustomRecipe.class", "assemble");
        check(mcrAssemble.contains("net/minecraft/world/item/ItemStack.copy"),
            "MarrowCustomRecipe.assemble returns a copy of cached ItemStack");

        Set<String> mcrMatches = methodInvokes("com/marrow/mc264/MarrowCustomRecipe.class", "matches");
        check(!mcrMatches.contains("net/minecraft/world/item/crafting/ShapedRecipePattern.matches"),
            "MarrowCustomRecipe.matches does not reject sample shapedDisplay recipes");

        Set<String> mcsrEval = methodInvokes("com/marrow/mc264/MarrowCustomSmithingRecipe.class", "evaluate");
        check(mcsrEval.contains("com/marrow/hostcore/HostCoreRuntime.hasActiveExtHook"),
            "MarrowCustomSmithingRecipe.evaluate uses hasActiveExtHook");
        check(!mcsrEval.contains("com/marrow/hostcore/HostCoreRuntime.hasActiveExtHooks"),
            "MarrowCustomSmithingRecipe.evaluate does not use coarse hasActiveExtHooks");

        Set<String> hcrInv = methodInvokes("com/marrow/hostcore/HostCoreRuntime.class", "invokeCraftEval");
        check(hcrInv.contains("com/marrow/hostcore/HostCoreRuntime.hasActiveExtHook"),
            "HostCoreRuntime.invokeCraftEval uses hasActiveExtHook");
        check(!hcrInv.contains("com/marrow/hostcore/HostCoreRuntime.hasActiveExtHooks"),
            "HostCoreRuntime.invokeCraftEval does not use coarse hasActiveExtHooks");
        check(hcrInv.contains("com/marrow/hostcore/HostCoreRuntime.hasPendingServerCommands"),
            "HostCoreRuntime.invokeCraftEval skips drain when no server commands are pending");
    }

    public static void main(String[] args) throws Exception {
        testCacheBehavior();
        testBytecodeWiring();
        System.out.println("[Mc264CustomRecipeCacheTest] OK");
    }
}
