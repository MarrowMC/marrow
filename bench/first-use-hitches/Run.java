import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Runs {@code HitchBench} sessions one at a time, alternating agent jars, and prints a median table.
 *
 * <pre>java Run.java games=DIR dll=marrow.dll work=TEMP_DIR arm=before:A.jar arm=after:B.jar [runs=5] [cpus=4] [tag=name]</pre>
 *
 * {@code games} is the Marrow games folder ({@code versions}, {@code libraries}, {@code assets}, {@code java}).
 * {@code cpus} limits the game to that many logical processors.
 */
public final class Run {
    private static final String MC = "26.4.1";
    private static final String OPTIONS = """
        onboardAccessibility:false
        skipMultiplayerWarning:true
        tutorialStep:none
        narrator:0
        soundCategory_master:0.0
        pauseOnLostFocus:false
        inactivityFpsLimit:"minimized"
        enableVsync:false
        maxFps:260
        renderDistance:12
        simulationDistance:8
        guiScale:2
        """;
    private static final Pattern REPORTED = Pattern.compile("(inventory1|inventory2|chat1|pause1|fly|settle)\\.(max_ms|p99_ms|low1_fps|avg_fps|over25ms)|join\\.took_ms|heap_used_mb|creative_.*|other_game_s");

    private static Path games, dll, work, bin;
    private static int cpus;

    public static void main(String[] args) throws Exception {
        Map<String, Path> arms = new LinkedHashMap<>();
        int runs = 5;
        String tag = "all";
        for (String a : args) {
            String v = a.substring(a.indexOf('=') + 1);
            switch (a.substring(0, a.indexOf('='))) {
                case "games" -> games = Path.of(v).toAbsolutePath();
                case "dll" -> dll = Path.of(v).toAbsolutePath();
                case "work" -> work = Path.of(v).toAbsolutePath();
                case "arm" -> arms.put(v.substring(0, v.indexOf(':')), Path.of(v.substring(v.indexOf(':') + 1)).toAbsolutePath());
                case "runs" -> runs = Integer.parseInt(v);
                case "cpus" -> cpus = Integer.parseInt(v);
                case "tag" -> tag = v;
                default -> throw new IllegalArgumentException(a);
            }
        }
        try (Stream<Path> s = Files.list(games.resolve("java"))) {
            bin = s.filter(Files::isDirectory).findFirst().orElseThrow().resolve("bin");
        }
        Files.createDirectories(work.resolve("raw"));
        buildAgent();
        Path world = work.resolve("world");
        if (!Files.exists(world)) {
            Path game = work.resolve("make");
            launch(arms.values().iterator().next(), game, "make", work.resolve("make.txt"));
            copy(game.resolve("saves/hitch"), world);
            delete(game);
        }
        Map<String, Map<String, List<Double>>> got = new LinkedHashMap<>();
        for (int i = 1; i <= runs; i++) {
            List<String> order = new ArrayList<>(arms.keySet());
            if (i % 2 == 0) order = order.reversed();
            for (String arm : order) {
                Path game = work.resolve("game-" + tag + "-" + arm + "-" + i);
                copy(world, game.resolve("saves/hitch"));
                Path out = work.resolve("raw/" + tag + "-" + arm + "-" + i + ".txt");
                launch(arms.get(arm), game, "play", out);
                delete(game);
                for (String line : Files.readAllLines(out)) {
                    String[] w = line.split(" ");
                    if (w[0].equals("step")) {
                        for (int k = 2; k < w.length; k += 2) add(got, w[1] + "." + w[k], arm, w[k + 1]);
                    } else {
                        add(got, w[0], arm, w[1]);
                    }
                }
                System.out.println("done " + out.getFileName());
            }
        }
        System.out.println("| metric | " + String.join(" | ", arms.keySet()) + " |");
        got.forEach((metric, byArm) -> {
            if (!REPORTED.matcher(metric).matches()) return;
            StringBuilder row = new StringBuilder("| " + metric);
            for (String arm : arms.keySet()) {
                double[] v = byArm.get(arm).stream().mapToDouble(d -> d).sorted().toArray();
                double median = (v[(v.length - 1) / 2] + v[v.length / 2]) / 2;
                row.append(String.format(Locale.ROOT, " | %.1f (%.1f to %.1f)", median, v[0], v[v.length - 1]));
            }
            System.out.println(row + " |");
        });
    }

    private static void add(Map<String, Map<String, List<Double>>> got, String metric, String arm, String value) {
        if (metric.equals("thread")) return;
        got.computeIfAbsent(metric, _ -> new LinkedHashMap<>()).computeIfAbsent(arm, _ -> new ArrayList<>()).add(Double.valueOf(value));
    }

    private static void buildAgent() throws Exception {
        Path classes = work.resolve("classes");
        Files.writeString(work.resolve("javac.args"), "-cp \"" + classpath().replace('\\', '/') + "\"");
        exec(bin.resolve("javac.exe"), "@" + work.resolve("javac.args"), "-proc:none", "-d", classes, Path.of("HitchBench.java").toAbsolutePath());
        Files.writeString(work.resolve("manifest.txt"), "Premain-Class: HitchBench$Agent\n");
        exec(bin.resolve("jar.exe"), "-cfm", work.resolve("hitch.jar"), work.resolve("manifest.txt"), "-C", classes, ".");
    }

    private static String classpath() throws IOException {
        List<String> cp = new ArrayList<>(List.of(games.resolve("versions/" + MC + "/" + MC + ".jar").toString()));
        try (Stream<Path> s = Files.walk(games.resolve("libraries"))) {
            s.map(Path::toString).filter(p -> p.endsWith(".jar") && !p.contains("arm64") && !p.contains("aarch")).forEach(cp::add);
        }
        return String.join(File.pathSeparator, cp);
    }

    private static void exec(Object... cmd) throws Exception {
        if (new ProcessBuilder(Arrays.stream(cmd).map(Object::toString).toList()).inheritIO().start().waitFor() != 0) {
            throw new IllegalStateException("failed: " + cmd[0]);
        }
    }

    private static void launch(Path agent, Path game, String mode, Path out) throws Exception {
        Files.createDirectories(game);
        Files.writeString(game.resolve("options.txt"), OPTIONS);
        Path natives = games.resolve("natives/" + MC);
        String jvm = String.join("\n",
            "-Xms1G", "-Xmx4G", "-Xss8m", "-XX:ActiveProcessorCount=" + (cpus > 0 ? cpus : Runtime.getRuntime().availableProcessors()), "-XX:+UseZGC", "-XX:+UseCompactObjectHeaders",
            "-javaagent:" + agent, "-javaagent:" + work.resolve("hitch.jar") + "=" + out + ";" + mode,
            "--enable-native-access=ALL-UNNAMED", "--add-exports", "java.base/jdk.internal.misc=ALL-UNNAMED",
            "-Dorg.lwjgl.system.SharedLibraryExtractPath=" + natives.resolve("lwjgl"), "-Djna.tmpdir=" + natives.resolve("jna"),
            "-Dmarrow.headless=true", "-Dmarrow.mc=" + MC, "-Dmarrow.gamedir=" + game, "-Dmarrow.dll=" + dll,
            "-cp", classpath(), "net.minecraft.client.main.Main",
            "--username", "Bench", "--uuid", "0".repeat(32), "--accessToken", "0", "--version", MC, "--gameDir", game.toString(),
            "--assetsDir", games.resolve("assets").toString(), "--assetIndex", "36", "--width", "1920", "--height", "1080");
        Path argFile = game.resolve("java.args");
        Files.writeString(argFile, jvm.lines().map(l -> '"' + l.replace("\\", "/") + '"').reduce("", (a, b) -> a + b + "\n"));
        List<String> cmd = new ArrayList<>();
        if (cpus > 0) {
            cmd.addAll(List.of("cmd", "/c", "start", "/wait", "/b", "/affinity", Long.toHexString((1L << cpus) - 1)));
        }
        cmd.addAll(List.of(bin.resolve("javaw.exe").toString(), "@" + argFile));
        while (runningGames() > 0) Thread.sleep(500);
        ProcessBuilder pb = new ProcessBuilder(cmd).directory(game.toFile())
            .redirectErrorStream(true).redirectOutput(game.resolve("stdout.txt").toFile());
        pb.environment().put("ALSOFT_DRIVERS", "null");
        Process p = pb.start();
        long deadline = System.nanoTime() + TimeUnit.MINUTES.toNanos(6);
        int shared = 0;
        while (!p.waitFor(1, TimeUnit.SECONDS) && System.nanoTime() < deadline) {
            if (runningGames() > 1) shared++;
        }
        if (p.isAlive()) {
            p.descendants().forEach(ProcessHandle::destroyForcibly);
            p.destroyForcibly();
        }
        if (!Files.exists(out)) throw new IllegalStateException("no result, see " + game);
        Files.writeString(out, "other_game_s " + shared + "\n", StandardOpenOption.APPEND);
    }

    private static long runningGames() {
        return ProcessHandle.allProcesses().filter(p -> p.info().command().orElse("").endsWith("javaw.exe")).count();
    }

    private static void copy(Path from, Path to) throws IOException {
        try (Stream<Path> s = Files.walk(from)) {
            for (Path p : (Iterable<Path>) s::iterator) {
                Path t = to.resolve(from.relativize(p).toString());
                if (Files.isDirectory(p)) Files.createDirectories(t); else Files.copy(p, t);
            }
        }
    }

    private static void delete(Path dir) throws IOException {
        try (Stream<Path> s = Files.walk(dir)) {
            for (Path p : (Iterable<Path>) s.sorted(Comparator.reverseOrder())::iterator) Files.delete(p);
        }
    }
}
