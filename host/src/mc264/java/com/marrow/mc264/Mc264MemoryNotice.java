package com.marrow.mc264;

import com.marrow.hostcore.HeapWatch;
import com.sun.management.OperatingSystemMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.lang.management.MemoryPoolMXBean;
import java.lang.management.MemoryUsage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

/** Tells the player that the game is out of memory, and how much to allow, while it still runs. */
final class Mc264MemoryNotice {
    private static final HeapWatch WATCH = new HeapWatch();

    private Mc264MemoryNotice() {}

    static void onFrame(Minecraft mc) {
        long now = System.currentTimeMillis();
        if (!WATCH.due(now)) {
            return;
        }
        long max = Runtime.getRuntime().maxMemory();
        if (!WATCH.check(now, collectingMs(), keptBytes(), max)) {
            return;
        }
        long ram = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class).getTotalMemorySize();
        String advice = HeapWatch.advice(max >> 20, ram >> 20);
        System.err.println("[Marrow WARN] OUT_OF_MEMORY: " + advice);
        SystemToast.add(mc.gui.toastManager(), new SystemToast.SystemToastId(30_000L),
            Component.literal("Minecraft is out of memory"), Component.literal(advice));
    }

    private static long collectingMs() {
        long total = 0;
        for (GarbageCollectorMXBean collector : ManagementFactory.getGarbageCollectorMXBeans()) {
            total += collector.getCollectionTime();
        }
        return total;
    }

    private static long keptBytes() {
        long kept = 0;
        for (MemoryPoolMXBean pool : ManagementFactory.getMemoryPoolMXBeans()) {
            MemoryUsage usage = pool.getCollectionUsage();
            if (usage != null) {
                kept += usage.getUsed();
            }
        }
        return kept;
    }
}
