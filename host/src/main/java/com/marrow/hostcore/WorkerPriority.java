package com.marrow.hostcore;

import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.ValueLayout;
import java.lang.invoke.MethodHandle;

/**
 * Runs vanilla's {@code Worker-Main} threads (chunk meshing, worldgen and lighting) below the
 * render thread on CPUs with few threads, where vanilla leaves both at the same priority.
 */
public final class WorkerPriority {
    /** {@code Minecraft.run} raises the render thread itself above this many processors. */
    private static final int MAX_PROCESSORS = 4;
    private static final int PRIO_PROCESS = 0;
    /** The nice value {@code job_pool.c} gives native workers. */
    private static final int LINUX_NICE = 10;
    /** Linux ignores Java thread priorities, so its workers need {@code setpriority}. */
    private static final MethodHandle SETPRIORITY = "Linux".equals(System.getProperty("os.name")) ? linkSetpriority() : null;

    private WorkerPriority() {}

    /** {@code HEAD} hook on the {@code onStart} of vanilla's background worker thread class. */
    public static void lowerCurrentThread() {
        if (Runtime.getRuntime().availableProcessors() > MAX_PROCESSORS) {
            return;
        }
        Thread.currentThread().setPriority(Thread.NORM_PRIORITY - 1);
        if (SETPRIORITY != null) {
            try {
                int ignored = (int) SETPRIORITY.invokeExact(PRIO_PROCESS, 0, LINUX_NICE);
            } catch (Throwable ignored) {
                // Best-effort scheduling hint (matches job_pool.c); never abort a worker thread.
            }
        }
    }

    @SuppressWarnings("restricted")
    private static MethodHandle linkSetpriority() {
        try {
            Linker linker = Linker.nativeLinker();
            return linker.defaultLookup().find("setpriority").map(symbol -> linker.downcallHandle(symbol,
                FunctionDescriptor.of(ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT, ValueLayout.JAVA_INT)))
                .orElse(null);
        } catch (Throwable ignored) {
            return null;
        }
    }
}
