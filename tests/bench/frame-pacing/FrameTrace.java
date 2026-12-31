import java.lang.classfile.*;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.constant.*;
import java.lang.instrument.*;
import java.nio.file.*;
import java.security.ProtectionDomain;
import java.util.Map;

/** Scratch diagnostic: per-frame phase times of Minecraft.runTick plus chunk packets handled. */
public final class FrameTrace implements ClassFileTransformer {
    static final int COLS = 26, MAX = 60_000;
    static final long[] rows = new long[COLS * MAX];
    static int n = -1;
    static final String[] COL = {"t_ns","packets","tasks","tick","render","chunks","ticks","gc","atlas","acquire","level_update","poll_light","run_light","gr_update","extract","gr_render","submit","present","blit","pending","end_frame","limit","compile_sections","upload_terrain","resort","lvl_extract"};
    static final Map<String, Map<String, Integer>> SITES = Map.of(
        "net/minecraft/client/Minecraft.runTick", Map.of("processQueuedPackets", 1, "runAllTasks", 2, "Minecraft.tick", 3, "renderFrame", 4, "AtlasManager.tick", 8),
        "net/minecraft/client/Minecraft.renderFrame", Map.ofEntries(Map.entry("acquireNextTexture", 9), Map.entry("ClientLevel.update", 10), Map.entry("GameRenderer.update", 13),
            Map.entry("GameRenderer.extract", 14), Map.entry("GameRenderer.render", 15), Map.entry("submit", 16), Map.entry("present", 17), Map.entry("blitFromTexture", 18),
            Map.entry("executePendingTasks", 19), Map.entry("LevelRenderer.endFrame", 20), Map.entry("limitDisplayFPS", 21)),
        "net/minecraft/client/multiplayer/ClientLevel.update", Map.of("pollLightUpdates", 11, "runLightUpdates", 12),
        "net/minecraft/client/renderer/LevelRenderer.render", Map.of("compileSections", 22, "uploadTerrainBuffersToGpu", 23, "scheduleTranslucentSectionResort", 24),
        "net/minecraft/client/renderer/LevelRenderer.compileSections", Map.of("uploadTerrainBuffersToGpu", 23),
        "net/minecraft/client/renderer/GameRenderer.extract", Map.of("LevelExtractor.extract", 25));
    static final java.util.List<java.lang.management.GarbageCollectorMXBean> GCS = java.lang.management.ManagementFactory.getGarbageCollectorMXBeans();
    static final long[] opened = new long[32];
    static long gcSeen;

    public static void premain(String a, Instrumentation in) {
        in.addTransformer(new FrameTrace());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> dump(a)));
    }
    public static void frame() { if (n + 1 < MAX) n++; rows[n * COLS] = System.nanoTime(); long g = 0; for (var x : GCS) g += x.getCollectionTime(); if (n > 0) rows[(n - 1) * COLS + 7] = g - gcSeen; gcSeen = g; }
    public static void begin(int p) { opened[p] = System.nanoTime(); }
    public static void end(int phase) { if (n >= 0) { rows[n * COLS + phase] += System.nanoTime() - opened[phase]; if (phase == 3) rows[n * COLS + 6]++; } }
    public static void chunk() { if (n >= 0) rows[n * COLS + 5]++; }
    static void dump(String out) {
        StringBuilder b = new StringBuilder(String.join(",", COL)).append('\n');
        for (int i = 0; i <= n; i++) { for (int c = 0; c < COLS; c++) b.append(c == 0 ? "" : ",").append(rows[i * COLS + c]); b.append('\n'); }
        try { Files.writeString(Path.of(out), b); } catch (Exception e) { e.printStackTrace(); }
    }
    static final ClassDesc ME = ClassDesc.of("FrameTrace");
    static final MethodTypeDesc V = MethodTypeDesc.ofDescriptor("()V"), I = MethodTypeDesc.ofDescriptor("(I)V");

    static Integer site(Map<String, Integer> sites, InvokeInstruction i) {
        String n = i.name().stringValue(), o = i.owner().asInternalName();
        Integer p = sites.get(n);
        return p != null ? p : sites.get(o.substring(o.lastIndexOf('/') + 1) + "." + n);
    }
    @Override public byte[] transform(ClassLoader l, String name, Class<?> c, ProtectionDomain d, byte[] b) {
        boolean cpl = "net/minecraft/client/multiplayer/ClientPacketListener".equals(name);
        if (name == null || !cpl && SITES.keySet().stream().noneMatch(k -> k.startsWith(name + "."))) return null;
        try {
            ClassFile cf = ClassFile.of(ClassFile.ClassHierarchyResolverOption.of(ClassHierarchyResolver.ofResourceParsing(l)));
            return cf.transformClass(cf.parse(b), (cb, ce) -> {
                if (!(ce instanceof MethodModel mm) || mm.code().isEmpty()) { cb.with(ce); return; }
                String m = mm.methodName().stringValue();
                Map<String, Integer> sites = SITES.get(name + "." + m);
                String head = cpl && m.equals("handleLevelChunkWithLight") ? "chunk" : m.equals("runTick") ? "frame" : null;
                if (sites == null && head == null) { cb.with(ce); return; }
                cb.transformMethod(mm, MethodTransform.transformingCode(new CodeTransform() {
                    public void atStart(CodeBuilder x) { if (head != null) x.invokestatic(ME, head, V); }
                    public void accept(CodeBuilder x, CodeElement e) {
                        Integer p = sites != null && e instanceof InvokeInstruction i ? site(sites, i) : null;
                        if (p == null) { x.with(e); return; }
                        x.loadConstant(p).invokestatic(ME, "begin", I); x.with(e); x.loadConstant(p).invokestatic(ME, "end", I);
                    }
                }));
            });
        } catch (Throwable t) { t.printStackTrace(); return null; }
    }
}
