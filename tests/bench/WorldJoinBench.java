import com.sun.management.OperatingSystemMXBean;
import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.instruction.ReturnInstruction;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.lang.management.ManagementFactory;
import java.nio.file.FileVisitResult;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.SimpleFileVisitor;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.ProtectionDomain;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.jar.Attributes;
import java.util.jar.JarEntry;
import java.util.jar.JarOutputStream;
import java.util.jar.Manifest;
import java.util.stream.Stream;
import javax.tools.ToolProvider;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;

/**
 * Times a singleplayer join in Minecraft 26.4.1 with Marrow attached, from the click on the world to the first
 * frame presented without the loading screen.
 *
 * <p>Each run starts one headless game in its own directory, waits on the title screen, then creates a world from a
 * fixed seed ({@code world=new}) or opens a copy of one saved earlier ({@code world=existing}). Arms alternate their
 * order from run to run. A run starts once no other {@code javaw} is alive and the CPU is at most 70% busy.
 *
 * <pre>
 * java -cp "$MARROW_MC264_CP" tests/bench/WorldJoinBench.java games=DIR dll=FILE work=DIR \
 *     arm=before:AGENT_JAR arm=after:AGENT_JAR runs=7 world=new world=existing out=FILE
 * </pre>
 */
public final class WorldJoinBench {
    private static final String SEED = "marrow-join";
    private static final int TITLE_SETTLE_MS = 3000;
    private static final int RUN_TIMEOUT_S = 180;
    private static final double MAX_START_CPU_LOAD = 0.7;
    private static final long[] VIEW_SAMPLES_MS = {0, 1000, 3000};

    /** Methods whose first entry and last exit are recorded, relative to the click. */
    private static final Map<String, Set<String>> MARKS = Map.of(
        "net/minecraft/client/Minecraft", Set.of("doWorldLoad"),
        "net/minecraft/server/MinecraftServer", Set.of("runServer", "prepareLevels", "buildServerStatus"),
        "net/minecraft/server/network/ServerLoginPacketListenerImpl", Set.of("handleHello", "handleLoginAcknowledgement"),
        "net/minecraft/server/network/ServerConfigurationPacketListenerImpl",
            Set.of("startConfiguration", "handleSelectKnownPacks", "handleConfigurationFinished"),
        "net/minecraft/server/network/config/PrepareSpawnTask", Set.of("start", "spawnPlayer"),
        "net/minecraft/client/multiplayer/RegistryDataCollector", Set.of("collectGameRegistries"),
        "net/minecraft/client/multiplayer/ClientPacketListener", Set.of("handleLogin"),
        "net/minecraft/client/multiplayer/LevelLoadTracker", Set.of("startClientLoad", "loadingPacketsReceived"),
        "net/minecraft/client/gui/screens/LevelLoadingScreen", Set.of("onClose"));

    private static final Map<String, Long> firstEntry = new ConcurrentHashMap<>();
    private static final Map<String, Long> lastExit = new ConcurrentHashMap<>();
    private static volatile long clickNs;

    private WorldJoinBench() {}

    public static void enter(String mark) {
        if (clickNs != 0) firstEntry.putIfAbsent(mark, System.nanoTime());
    }

    public static void exit(String mark) {
        if (clickNs != 0) lastExit.put(mark, System.nanoTime());
    }

    public static void frame() {
        Driver.frame();
    }

    public static void premain(String args, Instrumentation inst) {
        inst.addTransformer(new ClassFileTransformer() {
            @Override
            public byte[] transform(ClassLoader loader, String name, Class<?> redefined, ProtectionDomain domain, byte[] bytes) {
                Set<String> marks = MARKS.get(name);
                return marks == null ? null : instrument(name, marks, bytes);
            }
        }, true);
    }

    private static byte[] instrument(String name, Set<String> marks, byte[] bytes) {
        ClassDesc self = ClassDesc.of("WorldJoinBench");
        MethodTypeDesc markType = MethodTypeDesc.of(ConstantDescs.CD_void, ConstantDescs.CD_String);
        String owner = name.substring(name.lastIndexOf('/') + 1);
        ClassTransform transform = (cb, element) -> {
            if (!(element instanceof java.lang.classfile.MethodModel method)) {
                cb.with(element);
                return;
            }
            String methodName = method.methodName().stringValue();
            boolean frame = owner.equals("Minecraft") && methodName.equals("runTick");
            if (method.code().isEmpty() || !frame && !marks.contains(methodName)) {
                cb.with(element);
                return;
            }
            String mark = owner + "." + methodName;
            cb.transformMethod(method, java.lang.classfile.MethodTransform.transformingCode(new CodeTransform() {
                @Override
                public void atStart(CodeBuilder code) {
                    if (!frame) code.ldc(mark).invokestatic(self, "enter", markType);
                }

                @Override
                public void accept(CodeBuilder code, CodeElement e) {
                    if (e instanceof ReturnInstruction) {
                        if (frame) code.invokestatic(self, "frame", ConstantDescs.MTD_void);
                        else code.ldc(mark).invokestatic(self, "exit", markType);
                    }
                    code.with(e);
                }
            }));
        };
        ClassFile cf = ClassFile.of(ClassFile.StackMapsOption.STACK_MAPS_WHEN_REQUIRED);
        return cf.transformClass(cf.parse(bytes), transform);
    }

    /** Runs on the render thread at the end of every frame. */
    private static final class Driver {
        private static final boolean NEW_WORLD = System.getProperty("join.world").equals("new");
        private static final Path OUT = Path.of(System.getProperty("join.out"));
        private static final Map<String, Object> result = new LinkedHashMap<>();
        private static long titleNs;
        private static boolean creating;
        private static long viewNs;
        private static int samples;

        static void frame() {
            Minecraft mc = Minecraft.getInstance();
            if (viewNs != 0) {
                sampleView(mc);
            } else if (clickNs != 0) {
                if (mc.level != null && mc.player != null && mc.gui.screen() == null) {
                    viewNs = System.nanoTime();
                    sampleView(mc);
                }
            } else if (mc.gui.overlay() == null && mc.gui.screen() instanceof TitleScreen) {
                if (titleNs == 0) titleNs = System.nanoTime();
                if (System.nanoTime() - titleNs > TITLE_SETTLE_MS * 1_000_000L && !creating) {
                    creating = true;
                    if (NEW_WORLD) {
                        CreateWorldScreen.openFresh(mc, () -> {});
                    } else {
                        clickNs = System.nanoTime();
                        mc.createWorldOpenFlows().openWorld("bench", () -> {});
                    }
                }
            } else if (creating && mc.gui.screen() instanceof CreateWorldScreen screen) {
                screen.getUiState().setName("bench");
                screen.getUiState().setSeed(SEED);
                try {
                    var create = CreateWorldScreen.class.getDeclaredMethod("onCreate");
                    create.setAccessible(true);
                    clickNs = System.nanoTime();
                    create.invoke(screen);
                } catch (ReflectiveOperationException e) {
                    throw new IllegalStateException(e);
                }
            }
        }

        private static void sampleView(Minecraft mc) {
            if (samples == VIEW_SAMPLES_MS.length
                || System.nanoTime() - viewNs < VIEW_SAMPLES_MS[samples] * 1_000_000L) return;
            result.put("sections_at_" + VIEW_SAMPLES_MS[samples] + "ms", mc.levelRenderer.visibleSections().stream()
                .filter(s -> s.getSectionMesh() != CompiledSectionMesh.UNCOMPILED).count());
            if (++samples < VIEW_SAMPLES_MS.length) return;
            result.put("first_view_ms", ms(viewNs));
            var marks = new TreeMap<Long, String>();
            firstEntry.forEach((k, v) -> marks.put(v, k));
            lastExit.forEach((k, v) -> marks.merge(v, k + ".end", (a, b) -> a + "+" + b));
            marks.forEach((k, v) -> result.put(v, ms(k)));
            try {
                Files.writeString(OUT, json(result));
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            mc.stop();
        }

        private static double ms(long ns) {
            return Math.round((ns - clickNs) / 1e4) / 100.0;
        }
    }

    public static void main(String[] args) throws Exception {
        Map<String, List<String>> options = new LinkedHashMap<>();
        for (String arg : args) {
            int eq = arg.indexOf('=');
            options.computeIfAbsent(arg.substring(0, eq), k -> new ArrayList<>()).add(arg.substring(eq + 1));
        }
        Path games = Path.of(options.get("games").getFirst());
        Path dll = Path.of(options.get("dll").getFirst());
        Path work = Path.of(options.get("work").getFirst()).toAbsolutePath();
        int runs = Integer.parseInt(options.get("runs").getFirst());
        List<String[]> arms = options.get("arm").stream().map(a -> a.split(":", 2)).toList();
        Files.createDirectories(work);
        Path probe = buildProbe(work);
        Path saved = work.resolve("saved-world");

        var rows = new ArrayList<String>();
        var times = new TreeMap<String, List<Double>>();
        for (String world : options.get("world")) {
            if (world.equals("existing") && !Files.exists(saved)) {
                launch(games, dll, work, probe, arms.getFirst()[1], "new", null);
                copyTree(work.resolve("game/saves/bench"), saved);
            }
            for (int run = 0; run < runs; run++) {
                for (int i = 0; i < arms.size(); i++) {
                    String[] arm = arms.get((i + run) % arms.size());
                    String out = launch(games, dll, work, probe, arm[1], world, saved);
                    rows.add("{\"world\":\"" + world + "\",\"arm\":\"" + arm[0] + "\",\"run\":" + run + "," + out.substring(1));
                    double view = value(out, "first_view_ms");
                    String key = world + " " + arm[0];
                    times.computeIfAbsent(key + " click_to_view", k -> new ArrayList<>()).add(view);
                    times.computeIfAbsent(key + " server_ready_to_view", k -> new ArrayList<>())
                        .add(view - value(out, "MinecraftServer.buildServerStatus"));
                    times.computeIfAbsent(key + " chunks_received_to_view", k -> new ArrayList<>())
                        .add(view - value(out, "LevelLoadTracker.loadingPacketsReceived"));
                    System.out.println(world + " " + arm[0] + " run " + run + " first_view_ms " + view);
                }
            }
        }
        var summary = new ArrayList<String>();
        times.forEach((key, values) -> {
            double[] v = values.stream().mapToDouble(d -> d).sorted().toArray();
            double median = v.length % 2 == 1 ? v[v.length / 2] : (v[v.length / 2 - 1] + v[v.length / 2]) / 2;
            summary.add("\"" + key + "\":{\"runs\":" + v.length + ",\"median_ms\":" + median + ",\"min_ms\":" + v[0]
                + ",\"max_ms\":" + v[v.length - 1] + "}");
        });
        String receipt = "{\"schema_version\":\"marrow.receipt/1\",\"receipt_type\":\"world_join\","
            + "\"generated_at\":\"" + Instant.now().truncatedTo(ChronoUnit.SECONDS) + "\","
            + "\"generator\":\"tests/bench/WorldJoinBench.java\",\"seed\":\"" + SEED + "\",\n\"summary\":{\n"
            + String.join(",\n", summary) + "},\n\"runs\":[\n" + String.join(",\n", rows) + "]}\n";
        Files.writeString(Path.of(options.get("out").getFirst()), receipt);
        System.out.println(String.join("\n", summary));
    }

    private static double value(String row, String key) {
        return Double.parseDouble(row.replaceAll(".*\"" + key + "\":([0-9.]+).*", "$1"));
    }

    private static Path buildProbe(Path work) throws IOException {
        Path classes = work.resolve("probe-classes");
        deleteTree(classes);
        Files.createDirectories(classes);
        String source = System.getProperty("jdk.launcher.sourcefile");
        int code = ToolProvider.getSystemJavaCompiler().run(null, null, null,
            "-cp", System.getProperty("java.class.path"), "-d", classes.toString(), source);
        if (code != 0) throw new IOException("probe did not compile");
        var manifest = new Manifest();
        manifest.getMainAttributes().put(Attributes.Name.MANIFEST_VERSION, "1.0");
        manifest.getMainAttributes().putValue("Premain-Class", "WorldJoinBench");
        manifest.getMainAttributes().putValue("Can-Retransform-Classes", "true");
        Path jar = work.resolve("world-join-probe.jar");
        try (var out = new JarOutputStream(Files.newOutputStream(jar), manifest); Stream<Path> files = Files.list(classes)) {
            for (Path file : files.toList()) {
                out.putNextEntry(new JarEntry(file.getFileName().toString()));
                Files.copy(file, out);
            }
        }
        return jar;
    }

    private static String launch(Path games, Path dll, Path work, Path probe, String agentJar, String world, Path saved)
        throws IOException, InterruptedException {
        Path game = work.resolve("game");
        deleteTree(game);
        Files.createDirectories(game.resolve("saves"));
        Files.writeString(game.resolve("options.txt"), String.join("\n", "tutorialStep:none", "narrator:0",
            "soundCategory_master:0.0", "onboardAccessibility:false", "pauseOnLostFocus:false", ""));
        if (world.equals("existing")) copyTree(saved, game.resolve("saves/bench"));
        Path result = work.resolve("result.json");
        Files.deleteIfExists(result);

        Path natives = games.resolve("natives/26.4.1");
        String cp;
        try (Stream<Path> files = Files.walk(games.resolve("libraries"))) {
            cp = Stream.concat(Stream.of(games.resolve("versions/26.4.1/26.4.1.jar")),
                files.filter(f -> f.toString().endsWith(".jar"))).map(Path::toString)
                .reduce((a, b) -> a + java.io.File.pathSeparator + b).orElseThrow();
        }
        var command = new ArrayList<>(List.of(
            games.resolve("java/java-runtime-epsilon-25.0.5.1-1/bin/javaw.exe").toString(),
            "-XX:ErgoHeapSizeLimit=4G", "-XX:MaxRAMPercentage=25", "-XX:+UseCompactObjectHeaders",
            "-XX:+AlwaysPreTouch", "-XX:+UseStringDeduplication", "-XX:+UseZGC", "-XX:StackShadowPages=32",
            "--enable-native-access=ALL-UNNAMED", "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED",
            "-Djava.library.path=" + natives.resolve("java"), "-Djna.tmpdir=" + natives.resolve("jna"),
            "-Dorg.lwjgl.system.SharedLibraryExtractPath=" + natives.resolve("lwjgl"),
            "-Dio.netty.native.workdir=" + natives.resolve("netty"),
            "-javaagent:" + agentJar, "-javaagent:" + probe,
            "-Dmarrow.headless=true", "-Dmarrow.mc=26.4.1", "-Dmarrow.agent=false", "-Dmarrow.accel.force=true",
            "-Dmarrow.dll=" + dll, "-Dmarrow.gamedir=" + game,
            "-Djoin.world=" + world, "-Djoin.out=" + result,
            "-cp", cp, "net.minecraft.client.main.Main",
            "--username", "MarrowBench", "--version", "26.4.1", "--gameDir", game.toString(),
            "--assetsDir", games.resolve("assets").toString(), "--assetIndex", "36",
            "--uuid", "00000000000030008000000000000001", "--accessToken", "0", "--versionType", "release",
            "--width", "1280", "--height", "720"));
        awaitFreeMachine();
        Path argFile = work.resolve("game.args");
        Files.write(argFile, command.stream().skip(1).map(a -> '"' + a.replace('\\', '/') + '"').toList());
        var builder = new ProcessBuilder(command.getFirst(), "@" + argFile).directory(game.toFile())
            .redirectErrorStream(true).redirectOutput(work.resolve("game.log").toFile());
        builder.environment().put("ALSOFT_DRIVERS", "null");
        Process process = builder.start();
        if (!process.waitFor(RUN_TIMEOUT_S, TimeUnit.SECONDS)) {
            process.destroyForcibly().waitFor();
        }
        if (!Files.exists(result)) throw new IOException("no result, see " + work.resolve("game.log"));
        return Files.readString(result);
    }

    private static void awaitFreeMachine() throws InterruptedException {
        var system = ManagementFactory.getPlatformMXBean(OperatingSystemMXBean.class);
        system.getCpuLoad();
        do {
            TimeUnit.SECONDS.sleep(4);
        } while (system.getCpuLoad() > MAX_START_CPU_LOAD
            || ProcessHandle.allProcesses().anyMatch(p -> p.info().command().orElse("").endsWith("javaw.exe")));
    }

    private static String json(Map<String, Object> values) {
        return values.entrySet().stream().map(e -> "\"" + e.getKey() + "\":" + e.getValue())
            .reduce((a, b) -> a + "," + b).map(s -> "{" + s + "}").orElseThrow();
    }

    private static void copyTree(Path from, Path to) throws IOException {
        try (Stream<Path> files = Files.walk(from)) {
            for (Path file : files.toList()) {
                Path target = to.resolve(from.relativize(file).toString());
                if (Files.isDirectory(file)) Files.createDirectories(target);
                else if (!file.endsWith("session.lock")) Files.copy(file, target);
            }
        }
    }

    private static void deleteTree(Path root) throws IOException {
        if (!Files.exists(root)) return;
        Files.walkFileTree(root, new SimpleFileVisitor<>() {
            @Override
            public FileVisitResult visitFile(Path file, BasicFileAttributes attrs) throws IOException {
                Files.delete(file);
                return FileVisitResult.CONTINUE;
            }

            @Override
            public FileVisitResult postVisitDirectory(Path dir, IOException e) throws IOException {
                Files.delete(dir);
                return FileVisitResult.CONTINUE;
            }
        });
    }
}
