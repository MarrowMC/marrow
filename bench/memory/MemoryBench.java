import java.lang.foreign.Arena;
import java.lang.foreign.FunctionDescriptor;
import java.lang.foreign.Linker;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.SymbolLookup;
import java.lang.foreign.ValueLayout;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.function.BooleanSupplier;
import javax.management.ObjectName;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.world.Difficulty;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Agent that measures a real client at the title screen and in a world, then quits.
 *
 * <p>Agent argument: {@code out-file;make} creates the world, {@code out-file;play} measures,
 * {@code out-file;title} stops at the title, and {@code out-file;dump} also writes a heap dump beside the results at each stop.
 */
public final class MemoryBench {
    private static final String WORLD = "memory";
    private static final StringBuilder LOG = new StringBuilder();
    private static Path out;
    private static String mode;

    public static void premain(String args, Instrumentation inst) {
        String[] a = args.split(";");
        out = Path.of(a[0]);
        mode = a[1];
        Thread.ofPlatform().daemon().name("memory-bench").start(() -> {
            try {
                run();
            } catch (Throwable t) {
                t.printStackTrace();
                Runtime.getRuntime().halt(3);
            }
        });
    }

    private static void run() throws Throwable {
        until(() -> Thread.getAllStackTraces().keySet().stream().anyMatch(t -> t.getName().equals("Render thread")));
        until(() -> Minecraft.getInstance() != null && Minecraft.getInstance().gui != null
            && Minecraft.getInstance().gui.screen() instanceof TitleScreen && Minecraft.getInstance().gui.overlay() == null);
        Minecraft mc = Minecraft.getInstance();
        put("title_ms", System.currentTimeMillis() - ManagementFactory.getRuntimeMXBean().getStartTime());
        put("title_cpu_ms", ManagementFactory.getPlatformMXBean(com.sun.management.OperatingSystemMXBean.class)
            .getProcessCpuTime() / 1_000_000);
        if (!mode.equals("make")) {
            sample("title", 5);
        }
        if (mode.equals("title")) {
            Files.writeString(out, LOG);
            mc.execute(mc::stop);
            return;
        }
        long join = System.nanoTime();
        mc.execute(() -> {
            if (mode.equals("make")) {
                mc.createWorldOpenFlows().createFreshLevel(WORLD,
                    new LevelSettings(WORLD, GameType.CREATIVE, new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false),
                        true, WorldDataConfiguration.DEFAULT),
                    new WorldOptions(2641L, true, false), WorldPresets::createNormalWorldDimensions, mc.gui.screen());
            } else {
                mc.createWorldOpenFlows().openWorld(WORLD, () -> {});
            }
        });
        until(() -> mc.level != null && mc.player != null && mc.gui.screen() == null && mc.levelRenderer.hasRenderedAllSections());
        put("join_ms", (System.nanoTime() - join) / 1_000_000);
        if (mode.equals("make")) {
            Thread.sleep(30_000);
        } else {
            sample("world", 20);
        }
        Files.writeString(out, LOG);
        mc.execute(mc::stop);
    }

    private static void sample(String at, int settleSeconds) throws Throwable {
        Thread.sleep(settleSeconds * 1000L);
        for (int i = 0; i < 3; i++) {
            System.gc();
            Thread.sleep(500);
        }
        put(at + "_heap_kb", ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed() >> 10);
        put(at + "_nonheap_kb", ManagementFactory.getMemoryMXBean().getNonHeapMemoryUsage().getUsed() >> 10);
        put(at + "_live_kb", liveBytes() >> 10);
        long[] process = processMemory();
        put(at + "_rss_kb", process[0] >> 10);
        put(at + "_private_kb", process[1] >> 10);
        if (mode.equals("dump")) {
            ManagementFactory.getPlatformMXBean(com.sun.management.HotSpotDiagnosticMXBean.class)
                .dumpHeap(out.resolveSibling(at + ".hprof").toString(), true);
        }
    }

    /** Bytes of reachable objects, without what the running game has thrown away since the collection. */
    private static long liveBytes() throws Exception {
        String histogram = (String) ManagementFactory.getPlatformMBeanServer().invoke(
            new ObjectName("com.sun.management:type=DiagnosticCommand"), "gcClassHistogram",
            new Object[] { new String[0] }, new String[] { String[].class.getName() });
        String total = histogram.substring(histogram.lastIndexOf("Total"));
        return Long.parseLong(total.trim().split("\\s+")[2]);
    }

    /** Working set and private bytes, from {@code PROCESS_MEMORY_COUNTERS_EX}. */
    private static long[] processMemory() throws Throwable {
        try (Arena arena = Arena.ofConfined()) {
            Linker linker = Linker.nativeLinker();
            MemorySegment call = SymbolLookup.libraryLookup("kernel32", arena).find("K32GetProcessMemoryInfo").orElseThrow();
            MemorySegment counters = arena.allocate(80, 8);
            int ok = (int) linker.downcallHandle(call, FunctionDescriptor.of(ValueLayout.JAVA_INT,
                ValueLayout.JAVA_LONG, ValueLayout.ADDRESS, ValueLayout.JAVA_INT)).invokeExact(-1L, counters, 80);
            if (ok == 0) throw new IllegalStateException("K32GetProcessMemoryInfo failed");
            return new long[] { counters.get(ValueLayout.JAVA_LONG, 16), counters.get(ValueLayout.JAVA_LONG, 72) };
        }
    }

    private static void put(String key, long value) {
        LOG.append(key).append(' ').append(value).append('\n');
    }

    private static void until(BooleanSupplier done) throws InterruptedException {
        long end = System.nanoTime() + 240_000_000_000L;
        while (!done.getAsBoolean()) {
            if (System.nanoTime() > end) throw new IllegalStateException("timed out");
            Thread.sleep(20);
        }
    }
}
