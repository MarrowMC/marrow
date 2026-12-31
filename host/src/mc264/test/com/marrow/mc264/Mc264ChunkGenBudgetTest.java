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
            "full queue runs inline instead of dropping worldgen");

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
        check(inlineInv.contains("shouldDeferInline") && inlineInv.contains("addElapsed"),
            "onLevelChunkUnsavedListenerSet checks and charges ChunkGenBudget");
        Set<String> unloadInv = invoked(cm, "onLevelChunkSetLoaded");
        check(unloadInv.contains("runChunkGen") && !unloadInv.contains("isExhausted") && !unloadInv.contains("shouldDeferInline"),
            "onLevelChunkSetLoaded flushes deferred chunks unbudgeted before save");
        Set<String> finishInv = invoked(cm, "finishServerCommands");
        check(!finishInv.contains("isExhausted") && !finishInv.contains("shouldDeferInline"),
            "finishServerCommands stays unbudgeted for shutdown");
        Set<String> flushInv = invoked(cm, "flushPendingChunkGen");
        check(flushInv.contains("isExhausted") && flushInv.contains("requeueDeferredChunkGenPrefix"),
            "flushPendingChunkGen checks budget and preserves FIFO prefix on early stop");

        System.out.println("[Mc264ChunkGenBudgetTest] PASS (" + checks + " checks)");
    }
}