package com.marrow.mc264;

import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.util.HashSet;
import java.util.Set;

/**
 * Pure and bytecode-contract tests for per-tick {@code HOOK_CHUNK_GEN} budgeting (#4137).
 * Avoids triggering {@code Mc264Adapter.<clinit>} so it runs identically on the slim 18-JAR
 * compile-only {@code MARROW_MC264_CP} and the full runtime classpath.
 */
public final class Mc264ChunkGenBudgetTest {
    private static int checks;

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static Set<String> invoked(ClassModel cm, String methodName) {
        Set<String> out = new HashSet<>();
        for (MethodModel mm : cm.methods()) {
            if (!mm.methodName().stringValue().equals(methodName) || mm.code().isEmpty()) {
                continue;
            }
            for (CodeElement ce : mm.code().get()) {
                if (ce instanceof InvokeInstruction ii) {
                    out.add(ii.name().stringValue() + ii.typeSymbol().descriptorString());
                    out.add(ii.name().stringValue());
                }
            }
        }
        return out;
    }

    public static void main(String[] args) throws Exception {
        // 1. Forward progress: tickCount == 0 is never exhausted, even with 0 budget.
        check(!Mc264Adapter.ChunkGenBudget.isExhausted(0, 0L, 16, 6_000_000L), "fresh tick not exhausted");
        check(!Mc264Adapter.ChunkGenBudget.isExhausted(0, 99_000_000L, 1, 0L), "zero count allows >= 1 chunk");

        // 2. Count and wall-time caps.
        check(!Mc264Adapter.ChunkGenBudget.isExhausted(15, 5_999_999L, 16, 6_000_000L), "below both caps");
        check(Mc264Adapter.ChunkGenBudget.isExhausted(16, 1L, 16, 6_000_000L), "at chunk count cap");
        check(Mc264Adapter.ChunkGenBudget.isExhausted(1, 6_000_000L, 16, 6_000_000L), "at nanos cap");

        // 3. Wrap-safe and saturating elapsed accumulation.
        long nearMax = Long.MAX_VALUE - 2_000_000L;
        check(Mc264Adapter.ChunkGenBudget.addElapsed(0L, nearMax, nearMax + 5_000_000L) == 5_000_000L,
            "wrap-safe nanoTime delta");
        check(Mc264Adapter.ChunkGenBudget.addElapsed(1_000L, 500L, 400L) == 1_000L,
            "negative delta clamped to 0");
        check(Mc264Adapter.ChunkGenBudget.addElapsed(Long.MAX_VALUE - 10L, 0L, 100L) == Long.MAX_VALUE,
            "saturates at Long.MAX_VALUE");

        // 4. Inline deferral: FIFO when backlog exists, never drops when queue is full.
        check(!Mc264Adapter.ChunkGenBudget.shouldDeferInline(0, 8192, 0, 0L, 16, 6_000_000L),
            "empty queue + fresh tick runs inline");
        check(Mc264Adapter.ChunkGenBudget.shouldDeferInline(1, 8192, 0, 0L, 16, 6_000_000L),
            "non-empty queue defers for FIFO ordering");
        check(Mc264Adapter.ChunkGenBudget.shouldDeferInline(0, 8192, 1, 6_000_000L, 16, 6_000_000L),
            "exhausted time budget defers inline promotion");
        check(Mc264Adapter.ChunkGenBudget.shouldDeferInline(0, 8192, 16, 100L, 16, 6_000_000L),
            "exhausted count budget defers inline promotion");
        check(!Mc264Adapter.ChunkGenBudget.shouldDeferInline(8192, 8192, 16, 50_000_000L, 16, 6_000_000L),
            "full queue enters bounded FIFO overflow path");

        // 4b. (#4205) Extended render-distance scaling (1.5x of (2*rd+5)^2, clamped to [8192, 131072]).
        check(Mc264Adapter.ChunkGenBudget.maxPendingForRenderDistance(12) == 8_192, "RD 12 unchanged");
        check(Mc264Adapter.ChunkGenBudget.maxPendingForRenderDistance(32) == 8_192, "RD 32 unchanged");
        check(Mc264Adapter.ChunkGenBudget.maxPendingForRenderDistance(33) == 8_192, "RD 33 stays >= 8192");
        check(Mc264Adapter.ChunkGenBudget.maxPendingForRenderDistance(48) == 15_301, "RD 48 = 1.5x 101^2");
        check(Mc264Adapter.ChunkGenBudget.maxPendingForRenderDistance(64) == 26_533, "RD 64 = 1.5x 133^2");
        check(Mc264Adapter.ChunkGenBudget.maxPendingForRenderDistance(96) == 58_213, "RD 96 = 1.5x 197^2");
        check(Mc264Adapter.ChunkGenBudget.maxPendingForRenderDistance(125) == 97_537, "RD 125 = 1.5x 255^2");
        check(Mc264Adapter.ChunkGenBudget.maxPendingForRenderDistance(200) == 97_537, "RD 200 clamped to RD 125");
        check(Mc264Adapter.ChunkGenBudget.hardMaxPending(8_192) == 16_384, "hard cap 2x at RD 32");
        check(Mc264Adapter.ChunkGenBudget.hardMaxPending(26_533) == 53_066, "hard cap 2x at RD 64");
        check(Mc264Adapter.ChunkGenBudget.hardMaxPending(97_537) == 131_072, "hard cap clamped at 131072");

        // 4c. (#4205) Smooth monotonic pressure ramp between maxPending/4 and maxPending.
        int rd64Cap = 26_533;
        int rd64Soft = rd64Cap >>> 2;
        check(Mc264Adapter.ChunkGenBudget.effectiveMaxChunks(0, rd64Cap) == 16, "0 backlog -> 16 chunks");
        check(Mc264Adapter.ChunkGenBudget.effectiveMaxChunks(rd64Soft, rd64Cap) == 16, "softStart -> 16 chunks");
        check(Mc264Adapter.ChunkGenBudget.effectiveBudgetNanos(rd64Soft, rd64Cap) == 6_000_000L, "softStart -> 6 ms");
        int mid = rd64Soft + (rd64Cap - rd64Soft) / 2;
        int midChunks = Mc264Adapter.ChunkGenBudget.effectiveMaxChunks(mid, rd64Cap);
        long midNanos = Mc264Adapter.ChunkGenBudget.effectiveBudgetNanos(mid, rd64Cap);
        check(midChunks == 40, "midpoint -> 40 chunks (got " + midChunks + ")");
        check(midNanos == 13_000_000L, "midpoint -> 13 ms (got " + midNanos + ")");
        check(Mc264Adapter.ChunkGenBudget.effectiveMaxChunks(rd64Cap, rd64Cap) == 64, "at cap -> 64 chunks");
        check(Mc264Adapter.ChunkGenBudget.effectiveBudgetNanos(rd64Cap, rd64Cap) == 20_000_000L, "at cap -> 20 ms");
        check(Mc264Adapter.ChunkGenBudget.effectiveMaxChunks(rd64Cap + 5_000, rd64Cap) == 64, "above cap -> 64 chunks");
        check(Mc264Adapter.ChunkGenBudget.effectiveBudgetNanos(rd64Cap + 5_000, rd64Cap) == 20_000_000L, "above cap -> 20 ms");

        // 4d. (#4205) Bounded FIFO inline head-drain between maxPending and hardMaxPending.
        int rd64Hard = Mc264Adapter.ChunkGenBudget.hardMaxPending(rd64Cap);
        check(!Mc264Adapter.ChunkGenBudget.shouldDrainHeadInline(rd64Cap - 1, rd64Cap, rd64Hard, 0, 0L),
            "below soft cap does not drain head inline");
        check(Mc264Adapter.ChunkGenBudget.shouldDrainHeadInline(rd64Cap, rd64Cap, rd64Hard, 16, 6_000_000L),
            "soft overflow drains head while under pressure budget");
        check(!Mc264Adapter.ChunkGenBudget.shouldDrainHeadInline(rd64Cap, rd64Cap, rd64Hard, 64, 1_000_000L),
            "soft overflow stops inline drain at 64 chunks/tick");
        check(!Mc264Adapter.ChunkGenBudget.shouldDrainHeadInline(rd64Cap, rd64Cap, rd64Hard, 10, 20_000_000L),
            "soft overflow stops inline drain at 20 ms/tick");
        check(Mc264Adapter.ChunkGenBudget.shouldDrainHeadInline(rd64Hard, rd64Cap, rd64Hard, 64, 50_000_000L),
            "hard cap drains head FIFO so memory stays bounded without dropping worldgen");

        // 5. Bytecode contract: onServerTick uses budgeted 6-arg flush, while unload and stop stay unbudgeted.
        byte[] bytes;
        try (InputStream in = Mc264ChunkGenBudgetTest.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/Mc264Adapter.class")) {
            check(in != null, "Mc264Adapter.class readable");
            bytes = in.readAllBytes();
        }
        ClassModel cm = ClassFile.of().parse(bytes);
        Set<String> tickInv = invoked(cm, "onServerTick");
        check(tickInv.contains("flushPendingChunkGen(Lnet/minecraft/server/MinecraftServer;Ljava/util/ArrayList;ZZJZ)V"),
            "onServerTick invokes budgeted 6-arg flushPendingChunkGen");
        Set<String> inlineInv = invoked(cm, "onLevelChunkUnsavedListenerSet");
        check(inlineInv.contains("shouldDeferInline") && inlineInv.contains("shouldDrainHeadInline")
                && inlineInv.contains("drainOneDeferredChunkGenHead") && inlineInv.contains("addElapsed"),
            "onLevelChunkUnsavedListenerSet checks ChunkGenBudget and bounded FIFO head drain");
        Set<String> unloadInv = invoked(cm, "onLevelChunkSetLoaded");
        check(unloadInv.contains("runChunkGen") && !unloadInv.contains("isExhausted") && !unloadInv.contains("shouldDeferInline"),
            "onLevelChunkSetLoaded flushes deferred chunks unbudgeted before save");
        Set<String> finishInv = invoked(cm, "finishServerCommands");
        check(!finishInv.contains("isExhausted") && !finishInv.contains("shouldDeferInline"),
            "finishServerCommands stays unbudgeted for shutdown");
        Set<String> flushInv = invoked(cm, "flushPendingChunkGen");
        check(flushInv.contains("isExhausted") && flushInv.contains("effectiveMaxChunks")
                && flushInv.contains("effectiveBudgetNanos") && flushInv.contains("requeueDeferredChunkGenPrefix"),
            "flushPendingChunkGen uses ramped budget and preserves FIFO prefix on early stop");

        System.out.println("[Mc264ChunkGenBudgetTest] PASS (" + checks + " checks)");
    }
}