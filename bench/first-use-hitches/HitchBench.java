import java.io.IOException;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeBuilder;
import java.lang.classfile.CodeElement;
import java.lang.classfile.CodeTransform;
import java.lang.constant.ClassDesc;
import java.lang.constant.MethodTypeDesc;
import java.lang.instrument.ClassFileTransformer;
import java.lang.instrument.Instrumentation;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.ProtectionDomain;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.TreeMap;
import java.util.stream.Collectors;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.world.Difficulty;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.CreativeModeTabs;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.LevelSettings;
import net.minecraft.world.level.WorldDataConfiguration;
import net.minecraft.world.level.levelgen.WorldOptions;
import net.minecraft.world.level.levelgen.presets.WorldPresets;

/**
 * Java agent that plays one scripted session and times every client frame.
 * Agent argument: {@code out-file;make} creates the world, {@code out-file;play} measures.
 */
public final class HitchBench {
    private static final String WORLD = "hitch";
    private static final double FLY_BLOCKS_PER_SEC = 40.0;

    private record Step(String name, double seconds, Runnable start) {}

    private static final long JVM_START = java.lang.management.ManagementFactory.getRuntimeMXBean().getStartTime();
    private static final StringBuilder LOG = new StringBuilder();
    private static List<Step> steps;
    private static int step = -1;
    private static long stepStart;
    private static long lastFrame;
    private static long[] frames = new long[1 << 20];
    private static int frameCount;

    public static void frame(Minecraft mc) {
        long now = System.nanoTime();
        if (steps == null) {
            if (mc.gui.screen() instanceof TitleScreen && mc.gui.overlay() == null) {
                LOG.append("title_ms ").append(System.currentTimeMillis() - JVM_START).append('\n');
                steps = Agent.make ? makeSteps(mc) : playSteps(mc);
                next(now);
            }
        } else {
            frames[frameCount++] = now - lastFrame;
            boolean joining = steps.get(step).name.equals("join");
            boolean done = joining
                ? mc.level != null && mc.player != null && mc.gui.screen() == null
                : (now - stepStart) / 1e9 >= steps.get(step).seconds;
            if (steps.get(step).name.startsWith("fly")) {
                double dt = Math.min((now - lastFrame) / 1e9, 0.1);
                mc.player.setPos(mc.player.getX() + FLY_BLOCKS_PER_SEC * dt, 160.0, mc.player.getZ());
                mc.player.setDeltaMovement(0.0, 0.0, 0.0);
            }
            if (done) {
                report(steps.get(step).name, now - stepStart);
                next(System.nanoTime());
            }
        }
        lastFrame = System.nanoTime();
    }

    private static void next(long now) {
        frameCount = 0;
        stepStart = now;
        if (++step < steps.size()) {
            steps.get(step).start.run();
        } else {
            step = 0;
        }
    }

    private static List<Step> makeSteps(Minecraft mc) {
        return List.of(
            new Step("join", 0, () -> mc.createWorldOpenFlows().createFreshLevel(WORLD,
                new LevelSettings(WORLD, GameType.CREATIVE,
                    new LevelSettings.DifficultySettings(Difficulty.PEACEFUL, false, false), true,
                    WorldDataConfiguration.DEFAULT),
                new WorldOptions(20261231L, true, false), WorldPresets::createNormalWorldDimensions, null)),
            new Step("settle", 25, () -> {}),
            quit(mc));
    }

    private static List<Step> playSteps(Minecraft mc) {
        List<Step> s = new ArrayList<>();
        s.add(new Step("title", 2, () -> {}));
        s.add(new Step("join", 0, () -> mc.createWorldOpenFlows().openWorld(WORLD, () -> {})));
        s.add(new Step("settle", 15, () -> {}));
        for (String pass : new String[] {"1", "2"}) {
            screen(mc, s, "inventory" + pass, () -> KeyMapping.click(InputConstants.getKey("key.keyboard.e")));
            screen(mc, s, "chat" + pass, () -> mc.gui.setScreen(new ChatScreen("", false)));
            screen(mc, s, "pause" + pass, () -> mc.gui.setPauseScreen(false, false));
        }
        s.add(new Step("fly", 25, () -> {
            mc.player.getAbilities().flying = true;
            mc.player.onUpdateAbilities();
        }));
        s.add(quit(mc));
        return s;
    }

    private static void screen(Minecraft mc, List<Step> s, String name, Runnable open) {
        s.add(new Step(name, 1.5, open));
        s.add(new Step("close_" + name, 0.5, () -> mc.gui.setScreen(null)));
    }

    private static Step quit(Minecraft mc) {
        return new Step("quit", 60, () -> {
            Thread.getAllStackTraces().keySet().stream()
                .collect(Collectors.groupingBy(
                    t -> t.getName().replaceAll("[0-9]+", "N") + " prio=" + t.getPriority(),
                    TreeMap::new, Collectors.counting()))
                .forEach((k, v) -> LOG.append("thread ").append(v).append("x ").append(k).append('\n'));
            logCreativeTabs();
            Runtime rt = Runtime.getRuntime();
            LOG.append("cpus ").append(rt.availableProcessors()).append('\n');
            LOG.append("heap_used_mb ").append((rt.totalMemory() - rt.freeMemory()) >> 20).append('\n');
            try {
                Files.writeString(Agent.out, LOG);
            } catch (IOException e) {
                throw new java.io.UncheckedIOException(e);
            }
            mc.stop();
        });
    }

    /** Lets two agents be compared for identical tab contents and order. */
    private static void logCreativeTabs() {
        int stacks = 0;
        int hash = 0;
        for (CreativeModeTab tab : CreativeModeTabs.allTabs()) {
            for (Collection<ItemStack> items : List.of(tab.getDisplayItems(), tab.getSearchTabDisplayItems())) {
                for (ItemStack stack : items) {
                    stacks++;
                    hash = 31 * hash + stack.toString().hashCode();
                }
            }
        }
        LOG.append("creative_stacks ").append(stacks).append("\ncreative_hash ").append(hash).append('\n');
    }

    private static void report(String name, long tookNs) {
        long[] f = Arrays.copyOf(frames, frameCount);
        Arrays.sort(f);
        int n = f.length;
        int tail = Math.max(1, n / 100);
        double slow = 0;
        for (int i = n - tail; i < n; i++) slow += f[i] / 1e6;
        LOG.append(String.format(Locale.ROOT,
            "step %s took_ms %.0f frames %d avg_fps %.1f low1_fps %.1f p50_ms %.2f p99_ms %.2f max_ms %.2f over25ms %d%n",
            name, tookNs / 1e6, n, n / (tookNs / 1e9), 1000.0 * tail / slow, f[n / 2] / 1e6,
            f[(int) (n * 0.99)] / 1e6, f[n - 1] / 1e6, Arrays.stream(f).filter(x -> x > 25_000_000L).count()));
    }

    /** Separate from the class that names game types, because the JVM resolves every method signature of the agent class. */
    public static final class Agent {
        private static Path out;
        private static boolean make;

        public static void premain(String args, Instrumentation inst) {
            String[] a = args.split(";");
            out = Path.of(a[0]);
            make = a[1].equals("make");
            inst.addTransformer(new ClassFileTransformer() {
                @Override
                public byte[] transform(ClassLoader l, String name, Class<?> c, ProtectionDomain d, byte[] b) {
                    if (!"net/minecraft/client/Minecraft".equals(name)) return null;
                    try {
                        return hookRunTick(b);
                    } catch (Throwable t) {
                        t.printStackTrace();
                        throw t;
                    }
                }
            });
        }

        private static byte[] hookRunTick(byte[] bytes) {
            ClassFile cf = ClassFile.of();
            return cf.transformClass(cf.parse(bytes), ClassTransform.transformingMethodBodies(
                m -> m.methodName().equalsString("runTick"),
                CodeTransform.ofStateful(() -> new CodeTransform() {
                    @Override
                    public void atStart(CodeBuilder b) {
                        b.aload(0).invokestatic(ClassDesc.of("HitchBench"), "frame",
                            MethodTypeDesc.ofDescriptor("(Lnet/minecraft/client/Minecraft;)V"));
                    }

                    @Override
                    public void accept(CodeBuilder b, CodeElement e) {
                        b.with(e);
                    }
                })));
        }
    }
}
