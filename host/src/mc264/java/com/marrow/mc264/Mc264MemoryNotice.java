package com.marrow.mc264;

import com.marrow.hostcore.HeapWatch;
import com.sun.management.OperatingSystemMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryType;
import java.lang.management.MemoryUsage;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

/** Tells the player that the game is out of memory, and how much to allow, while it still runs. */
final class Mc264MemoryNotice {
    private static final long START_NANOS = System.nanoTime();
    private static final String FALLBACK_LOG = "[Marrow WARN] OUT_OF_MEMORY: Minecraft is out of memory.";
    private static final HeapWatch WATCH = new HeapWatch();
    private static final SystemToast.SystemToastId TOAST_ID = new SystemToast.SystemToastId(30_000L);
    private static final Component TITLE = Component.literal("Minecraft is out of memory");

    private static List<GarbageCollectorMXBean> gcBeans;
    private static List<MemoryPoolMXBean> poolBeans;
    private static String preparedLog;
    private static Component preparedAdvice;
    private static boolean done;

    private Mc264MemoryNotice() {}

    static void onFrame(Minecraft mc) {
        if (done || mc == null || mc.gui == null || mc.gui.toastManager() == null) {
            return;
        }
        long now = (System.nanoTime() - START_NANOS) / 1_000_000L;
        if (!WATCH.due(now)) {
            return;
        }
        try {
            long max = Runtime.getRuntime().maxMemory();
            prepareOnce(max);
            if (!WATCH.check(now, collectingMs(), keptBytes(), max)) {
                return;
            }
            done = true;
            System.err.println(preparedLog != null ? preparedLog : FALLBACK_LOG);
            if (preparedAdvice != null) {
                SystemToast.add(mc.gui.toastManager(), TOAST_ID, TITLE, preparedAdvice);
            }
        } catch (OutOfMemoryError oom) {
            if (!done) {
                done = true;
                try {
                    System.err.println(preparedLog != null ? preparedLog : FALLBACK_LOG);
                } catch (Throwable ignored) {
                    // Never propagate a secondary OOM from the notice path.
                }
            }
        } catch (RuntimeException ignored) {
            // Best-effort diagnostic notice; never abort a render frame.
        }
    }

    /** Pre-allocates the fixed-for-JVM-lifetime notice strings and MXBean lists before heap pressure hits. */
    private static void prepareOnce(long maxBytes) {
        if (gcBeans == null) {
            gcBeans = ManagementFactory.getGarbageCollectorMXBeans();
        }
        if (poolBeans == null) {
            poolBeans = ManagementFactory.getMemoryPoolMXBeans();
        }
        if (preparedLog == null) {
            long ram = 0L;
            try {
                OperatingSystemMXBean os = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
                if (os != null) {
                    ram = Math.max(0L, os.getTotalMemorySize());
                }
            } catch (RuntimeException ignored) {
                ram = 0L;
            }
            String advice = HeapWatch.advice(maxBytes >> 20, ram >> 20);
            preparedLog = "[Marrow WARN] OUT_OF_MEMORY: " + advice;
            preparedAdvice = Component.literal(advice);
        }
    }

    private static long collectingMs() {
        long total = 0;
        for (GarbageCollectorMXBean collector : gcBeans) {
            long t = collector.getCollectionTime();
            if (t > 0) {
                total += t;
            }
        }
        return total;
    }

    private static long keptBytes() {
        long kept = 0;
        for (MemoryPoolMXBean pool : poolBeans) {
            if (pool.getType() != MemoryType.HEAP) {
                continue;
            }
            MemoryUsage usage = pool.getCollectionUsage();
            if (usage != null) {
                long used = usage.getUsed();
                if (used > 0) {
                    kept += used;
                }
            }
        }
        return kept;
    }
}