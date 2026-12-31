import java.lang.instrument.*;
import java.lang.reflect.*;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.concurrent.locks.LockSupport;

/** Read-only startup timer. Args: out file, linger ms after the menu is visible, optional comma list of screenshot times (ms after screen_set). */
public final class StartupProbe {
    static final long T0 = ProcessHandle.current().info().startInstant().orElseThrow().toEpochMilli();
    static volatile ClassLoader loader;
    static long now() { return System.currentTimeMillis() - T0; }

    public static void premain(String args, Instrumentation inst) {
        String[] a = args.split("\\|");
        long pre = now();
        inst.addTransformer(new ClassFileTransformer() {
            @Override public byte[] transform(ClassLoader l, String n, Class<?> c, ProtectionDomain d, byte[] b) {
                if ("net/minecraft/client/Minecraft".equals(n)) loader = l;
                return null;
            }
        });
        Thread t = new Thread(() -> {
            try { run(Path.of(a[0]), Long.parseLong(a[1]), a.length > 2 ? a[2].split(",") : new String[0], pre); } catch (Throwable e) { e.printStackTrace(); Runtime.getRuntime().halt(9); }
        }, "startup-probe");
        t.setDaemon(true);
        t.start();
    }

    static void nap() { LockSupport.parkNanos(2_000_000L); }

    static Object get(Class<?> c, String f, Object o) throws Exception {
        Field x = c.getDeclaredField(f); x.setAccessible(true); return x.get(o);
    }

    static void run(Path out, long linger, String[] shots, long pre) throws Exception {
        while (loader == null) nap();
        long loaded = now();
        Thread.sleep(200);
        Class<?> mcC = Class.forName("net.minecraft.client.Minecraft", false, loader);
        Object mc;
        while ((mc = get(mcC, "instance", null)) == null) nap();
        long ctor = now();
        Object gui;
        while ((gui = get(mcC, "gui", mc)) == null) nap();
        Class<?> guiC = gui.getClass();
        Field ov = guiC.getDeclaredField("overlay"), sc = guiC.getDeclaredField("screen");
        ov.setAccessible(true); sc.setAccessible(true);
        while (ov.get(gui) == null) nap();
        long overlay = now();
        String s = "";
        while (true) {
            Object o = sc.get(gui);
            if (o != null && !(s = o.getClass().getSimpleName()).equals("GenericMessageScreen")) break;
            nap();
        }
        long title = now();
        if (shots.length > 0) shoot(out, shots, title, mcC, mc);
        while (ov.get(gui) != null) nap();
        long usable = now();
        long cpu = ProcessHandle.current().info().totalCpuDuration().orElseThrow().toMillis();
        long menu = usable;
        if (s.equals("TitleScreen")) {
            Object ts = sc.get(gui);
            Field fading = ts.getClass().getDeclaredField("fading");
            fading.setAccessible(true);
            while (fading.getBoolean(ts)) nap();
            menu = now();
        }
        Thread.sleep(linger);
        Runtime rt = Runtime.getRuntime();
        Files.writeString(out, String.format("{\"premain_done\":%d,\"mc_class\":%d,\"mc_ctor\":%d,\"overlay\":%d,\"screen_set\":%d,\"usable\":%d,\"menu_visible\":%d,\"cpu_ms\":%d,\"screen\":\"%s\",\"heap_mb\":%d}",
            pre, loaded, ctor, overlay, title, usable, menu, cpu, s, (rt.totalMemory() - rt.freeMemory()) >> 20));
        Method stop = mcC.getMethod("stop");
        final Object m = mc;
        ((java.util.concurrent.Executor) mc).execute(() -> { try { stop.invoke(m); } catch (Exception e) { throw new RuntimeException(e); } });
    }

    static void shoot(Path out, String[] shots, long title, Class<?> mcC, Object mc) {
        Thread t = new Thread(() -> {
            try {
                Object gr = get(mcC, "gameRenderer", mc);
                Object target = gr.getClass().getMethod("mainRenderTarget").invoke(gr);
                Method grab = null;
                for (Method m : Class.forName("net.minecraft.client.Screenshot", false, loader).getMethods())
                    if (m.getName().equals("grab") && m.getParameterCount() == 5) grab = m;
                final Method g = grab;
                for (String at : shots) {
                    long wait = title + Long.parseLong(at) - now();
                    if (wait > 0) Thread.sleep(wait);
                    ((java.util.concurrent.Executor) mc).execute(() -> {
                        try { g.invoke(null, out.getParent().toFile(), at + ".png", target, 1, (java.util.function.Consumer<Object>) c -> {}); }
                        catch (Exception e) { throw new RuntimeException(e); }
                    });
                }
            } catch (Exception e) { e.printStackTrace(); }
        }, "startup-shots");
        t.setDaemon(true);
        t.start();
    }
}
