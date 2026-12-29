package com.marrow.mc264;

import com.google.common.collect.Comparators;
import com.marrow.hostcore.ClassFileHooker;
import com.marrow.hostcore.Mc264NetSyncAccelHooks;
import com.marrow.hostcore.Mc264NetSyncAccelHooks.PlayerChunkSenderBridge;
import com.marrow.hostcore.PerfAccelConfig;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.io.IOException;
import java.lang.classfile.ClassBuilder;
import java.lang.classfile.ClassElement;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.ClassTransform;
import java.lang.classfile.CodeTransform;
import java.lang.classfile.Interfaces;
import java.lang.classfile.MethodModel;
import java.lang.constant.ClassDesc;
import java.lang.constant.ConstantDescs;
import java.lang.constant.MethodTypeDesc;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTrackingView;
import net.minecraft.server.network.PlayerChunkSender;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;

/** Differential tests of the original and transformed 26.4.1 methods on either CI classpath. */
public final class NetSyncAccelParityTest {
    private static int checks;

    private NetSyncAccelParityTest() {}

    private static void check(boolean ok, String message) {
        checks++;
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) throws Exception {
        var saved = System.getProperties();
        System.setProperties((java.util.Properties) saved.clone());
        try {
            System.clearProperty("marrow.accel.net_sync.forward_presend");
            System.clearProperty("marrow.accel.net_sync.forward_presend_lead");
            System.setProperty("marrow.accel.force", "true");
            System.setProperty("marrow.accel.net_sync", "off");
            gates("", false, false, false);
            System.clearProperty("marrow.accel.net_sync");
            gates("all", false, false, false);
            gates("net_sync", false, false, false);
            gates(" NET_TRACKING_VIEW ", true, true, false);
            gates("net_chunk_sender", false, false, true);
            gates("net_chunk_sender_topk", true, false, true);
            System.clearProperty("marrow.accel.force");
            System.clearProperty("marrow.accel.disable");
            System.setProperty("marrow.accel.stats", "true");
            // Class initialization runs the typed tests inside the isolated Minecraft namespace.
            Class.forName(Run.class.getName(), true, new TestLoader());
        } finally {
            System.setProperties(saved);
        }
    }

    private static void gates(String disabled, boolean sender, boolean topK, boolean view)
        throws ClassNotFoundException {
        System.setProperty("marrow.accel.disable", disabled);
        TestLoader loader = new TestLoader();
        Class.forName(GateProbe.class.getName(), true, loader);
        if (!loader.gates.equals(List.of(sender, topK, view))) throw new AssertionError(disabled);
    }

    private static final class GateProbe {
        static {
            TestLoader loader = (TestLoader) GateProbe.class.getClassLoader();
            NetSyncAccelState.syncFromVessel(true);
            check(!NetSyncAccelState.isForwardPresendEnabled(), "global force and Vessel cannot opt in");
            if (PerfAccelConfig.isExplicitlyFalse(System.getProperty("marrow.accel.net_sync"))) {
                check(NetSyncAccelState.EXPLICIT_OFF && !NetSyncAccelState.FORCE
                    && !NetSyncAccelState.isActive(), "explicit false overrides force and Vessel");
            }
            loader.gates = List.of(NetSyncAccelState.isChunkSenderEnabled(),
                NetSyncAccelState.isChunkSenderTopKEnabled(), NetSyncAccelState.isTrackingViewEnabled());
        }
    }

    public interface SenderAccess {
        void quota(float value);
        List<LevelChunk> collect(ChunkMap map, ChunkPos center);
        List<LevelChunk> originalCollect(ChunkMap map, ChunkPos center);
    }

    /**
     * Keep the vanilla method bodies alongside the patched ones, so both see the same
     * coordinate classes, set implementation and callbacks. Only non-target infrastructure
     * constructors are shortened to avoid starting region storage or generating a world.
     */
    public static final class TestLoader extends ClassLoader {
        public List<Boolean> gates;
        private static final String MAP = "net/minecraft/server/level/ChunkMap";
        private static final String STORAGE = "net/minecraft/world/level/chunk/storage/SimpleRegionStorage";
        private static final String ACCESS = "net/minecraft/world/level/chunk/ChunkAccess";
        private static final String CHUNK = "net/minecraft/world/level/chunk/LevelChunk";
        private static final String POS = "Lnet/minecraft/world/level/ChunkPos;";
        private static final Set<String> SLIM_INITIALIZERS = Set.of("net/minecraft/util/Mth",
            "net/minecraft/world/level/ChunkPos", Mc264NetSyncAccelHooks.CLS_PLAYER_CHUNK_SENDER);
        private final boolean slim = getResource("com/mojang/logging/LogUtils.class") == null;
        private final ClassFile cf = ClassFile.of();

        @Override protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if (name.equals(TestLoader.class.getName())) return TestLoader.class;
            if (!name.startsWith("net.minecraft.") && !name.startsWith("com.marrow.mc264.NetSyncAccel")) {
                return super.loadClass(name, resolve);
            }
            Class<?> loaded = findLoadedClass(name);
            if (loaded != null) return loaded;
            String internal = name.replace('.', '/');
            try (var in = getResourceAsStream(internal + ".class")) {
                if (in == null) throw new ClassNotFoundException(name);
                byte[] bytes = prepare(internal, in.readAllBytes());
                Class<?> result = defineClass(name, bytes, 0, bytes.length);
                if (resolve) resolveClass(result);
                return result;
            } catch (IOException ex) {
                throw new ClassNotFoundException(name, ex);
            }
        }

        private byte[] prepare(String name, byte[] bytes) {
            if (Mc264NetSyncAccelHooks.isTargetClass(name, true)) {
                ClassModel original = cf.parse(bytes);
                bytes = Mc264NetSyncAccelHooks.patchClass(name, bytes, true, ClassFileHooker.resolverFor(this));
                if (bytes == null) throw new AssertionError("not patched " + name);
                if (name.equals(Mc264NetSyncAccelHooks.CLS_PLAYER_CHUNK_SENDER)) {
                    bytes = addTestAccess(original, cf.parse(bytes));
                }
            }
            if (name.equals(MAP) || name.equals(STORAGE) || name.equals(CHUNK) || name.equals(ACCESS)
                || (slim && SLIM_INITIALIZERS.contains(name))) {
                ClassModel model = cf.parse(bytes);
                return cf.transformClass(model, (cb, e) -> {
                    if (e instanceof MethodModel m && m.methodName().equalsString("<clinit>")) return;
                    if (e instanceof MethodModel m && m.methodName().equalsString("<init>")) {
                        ClassDesc parent = model.superclass().orElseThrow().asSymbol();
                        ClassDesc self = model.thisClass().asSymbol();
                        switch (name) {
                            case ACCESS -> {
                                if (model.methods().stream().filter(x -> x.methodName().equalsString("<init>"))
                                    .findFirst().orElseThrow() == m) {
                                    cb.withMethodBody("<init>", MethodTypeDesc.ofDescriptor("(" + POS + ")V"),
                                        ClassFile.ACC_PUBLIC, c -> c.aload(0).invokespecial(parent, "<init>",
                                            ConstantDescs.MTD_void).aload(0).aload(1).putfield(self,
                                                "chunkPos", ClassDesc.ofDescriptor(POS))
                                            .return_());
                                }
                                return;
                            }
                            case CHUNK -> {
                                if (m.methodTypeSymbol().parameterCount() == 2
                                    && m.methodTypeSymbol().parameterType(1).descriptorString().equals(POS)) {
                                    cb.withMethodBody("<init>", m.methodTypeSymbol(), ClassFile.ACC_PUBLIC,
                                        c -> c.aload(0).aload(2).invokespecial(parent, "<init>",
                                            MethodTypeDesc.ofDescriptor("(" + POS + ")V")).return_());
                                }
                                return;
                            }
                            case STORAGE, MAP -> {
                                cb.withMethodBody("<init>", name.equals(STORAGE) ? ConstantDescs.MTD_void
                                    : m.methodTypeSymbol(), ClassFile.ACC_PUBLIC, c -> c.aload(0)
                                        .invokespecial(parent, "<init>", ConstantDescs.MTD_void).return_());
                                return;
                            }
                            default -> { }
                        }
                    }
                    cb.with(e);
                });
            }
            return bytes;
        }

        private byte[] addTestAccess(ClassModel original, ClassModel patched) {
            String target = "collectChunksToSend";
            MethodModel method = original.methods().stream().filter(m -> m.methodName().equalsString(target))
                .findFirst().orElseThrow();
            return cf.transformClass(patched, new ClassTransform() {
                @Override public void accept(ClassBuilder cb, ClassElement e) {
                    if (!(e instanceof Interfaces)) cb.with(e);
                }

                @Override public void atEnd(ClassBuilder cb) {
                    ClassDesc self = patched.thisClass().asSymbol();
                    var interfaces = new ArrayList<ClassDesc>();
                    patched.interfaces().forEach(i -> interfaces.add(i.asSymbol()));
                    interfaces.add(ClassDesc.of(SenderAccess.class.getName()));
                    cb.withInterfaceSymbols(interfaces);
                    cb.withMethod("originalCollect", method.methodTypeSymbol(),
                        ClassFile.ACC_PUBLIC, mb -> mb.transformCode(method.code().orElseThrow(), CodeTransform.ACCEPT_ALL));
                    cb.withMethodBody("quota", MethodTypeDesc.ofDescriptor("(F)V"), ClassFile.ACC_PUBLIC,
                        c -> c.aload(0).fload(1).putfield(self, "batchQuota", ConstantDescs.CD_float).return_());
                    cb.withMethodBody("collect", method.methodTypeSymbol(), ClassFile.ACC_PUBLIC,
                        c -> c.aload(0).aload(1).aload(2).invokevirtual(self, target, method.methodTypeSymbol())
                            .areturn());
                }
            });
        }
    }

    private static final class Run {
        static {
            check(!NetSyncAccelState.netSyncAccel && !NetSyncAccelState.FORCE, "default off");
            NetSyncAccelState.syncFromVessel(true);
            check(NetSyncAccelState.isActive(), "local Vessel activation");
            NetSyncAccelState.syncFromVessel(false);
            check(!NetSyncAccelState.isActive(), "Vessel removed");
            check(NetSyncAccelRuntime.onCollectChunksToSend(null, null, null) == null, "bare sender fallback");
            check(!NetSyncAccelRuntime.onTrackingViewDifference(null, null, null, null), "bare tracking fallback");
            NetSyncAccelState.netSyncAccel = true;
            try {
                for (String profile : List.of("off", "vanilla_parity")) {
                    PerfAccelConfig.applyConfig("vessel.profile", profile);
                    check(!NetSyncAccelState.isActive(), profile);
                    NetSyncAccelState.syncFromVessel(true);
                    check(!NetSyncAccelState.isActive(), "sync under " + profile);
                }
                // Direct per-module bypass without calling syncFromVessel (canonical vessel.* wins).
                PerfAccelConfig.resetFromSystemProperties();
                NetSyncAccelState.netSyncAccel = true;
                check(NetSyncAccelState.isActive(), "active after reset");
                PerfAccelConfig.applyConfig("net_sync_accel.enabled", "false");
                check(!NetSyncAccelState.isActive(), "net_sync_accel.enabled=false bypasses immediately");
                PerfAccelConfig.applyConfig("vessel.net_sync_accel", "true");
                check(NetSyncAccelState.isActive(),
                    "canonical vessel.net_sync_accel=true overrides net_sync_accel.enabled=false");
                PerfAccelConfig.applyConfig("vessel.net_sync_accel", "false");
                check(!NetSyncAccelState.isActive(), "vessel.net_sync_accel=false bypasses immediately");
                PerfAccelConfig.applyConfig("net_sync_accel.enabled", "true");
                check(!NetSyncAccelState.isActive(),
                    "canonical vessel.net_sync_accel=false overrides net_sync_accel.enabled=true");
            } finally {
                PerfAccelConfig.resetFromSystemProperties();
            }
            NetSyncAccelState.syncFromVessel(true);
            check(NetSyncAccelState.isActive(), "enabled");
            senders();
            tracking();
            forwardPresend();
            check(NetSyncAccelState.senderK1Hits.sum() > 1 && NetSyncAccelState.senderTopKHits.sum() > 0
                && NetSyncAccelState.senderFallbacks.sum() > 0, "live sender paths");
            check(NetSyncAccelState.trackingViewFastHits.sum() > 0 && NetSyncAccelState.trackingViewEqualsHits.sum() > 0
                && NetSyncAccelState.trackingViewFallbacks.sum() > 0, "live tracking paths");
            NetSyncAccelState.resetStats();
            check(NetSyncAccelState.senderK1Hits.sum() == 0 && NetSyncAccelState.trackingViewFastHits.sum() == 0,
                "reset counters");
            System.out.println("[NetSyncAccelParityTest] PASS (" + checks + " checks, 3 live transforms)");
        }
    }

    private static Class<?> failure(Runnable action) {
        try {
            action.run();
            return null;
        } catch (RuntimeException ex) {
            return ex.getClass();
        }
    }

    private static final class Lookup extends ChunkMap {
        final LongFunction<LevelChunk> resolve;

        Lookup(LongFunction<LevelChunk> resolve) {
            super(null, null, null, null, null, null, null, null, null, null, 0, false);
            this.resolve = resolve;
        }

        @Override public LevelChunk getChunkToSend(long key) {
            return resolve.apply(key);
        }
    }

    private enum Mode { READY, FIRST_MISSING, NONE, REENTER, THROW, REDIRECT }

    private static PlayerChunkSender sender(float quota, boolean memory, long[] input) {
        PlayerChunkSender sender = new PlayerChunkSender(memory);
        ((SenderAccess) sender).quota(quota);
        LongOpenHashSet pending = pending(sender);
        for (long key : input) pending.add(key);
        if (pending.remove(0L)) pending.add(0L);
        return sender;
    }

    private static LongOpenHashSet pending(PlayerChunkSender sender) {
        return (LongOpenHashSet) ((PlayerChunkSenderBridge) sender).marrow$pendingChunks();
    }

    private static final class Resolution {
        final List<Long> calls = new ArrayList<>();
        final List<Long> reads = new ArrayList<>();
        final List<Long> nested = new ArrayList<>();
        List<LevelChunk> result;
        Class<?> error;

        Resolution(PlayerChunkSender sender, ChunkPos center, boolean original, Mode mode, boolean nullMap) {
            SenderAccess access = (SenderAccess) sender;
            Lookup map = nullMap ? null : new Lookup(key -> {
                calls.add(key);
                if (mode == Mode.NONE || (mode == Mode.FIRST_MISSING && calls.size() == 1)) return null;
                if (mode == Mode.THROW && calls.size() == 2) throw new IllegalStateException("lookup");
                if (mode == Mode.REENTER && calls.size() == 1) {
                    Lookup inner = new Lookup(k -> {
                        nested.add(k);
                        return null;
                    });
                    ChunkPos other = new ChunkPos(60, -19);
                    if (original) access.originalCollect(inner, other);
                    else access.collect(inner, other);
                }
                long returned = mode == Mode.REDIRECT ? key + 1 : key;
                return new LevelChunk(null, ChunkPos.unpack(returned)) {
                    @Override public ChunkPos getPos() {
                        reads.add(returned);
                        return super.getPos();
                    }
                };
            });
            error = failure(() -> result = original ? access.originalCollect(map, center) : access.collect(map, center));
        }

        List<Long> keys() {
            return result.stream().map(chunk -> chunk.getPos().pack()).toList();
        }
    }

    private static void senderCase(long[] input, int k, ChunkPos center, boolean memory, Mode mode, boolean nullMap) {
        float quota = k + 0.75f;
        PlayerChunkSender a = sender(quota, memory, input), b = sender(quota, memory, input);
        LongOpenHashSet before = pending(a).clone();
        boolean fast = !memory && k > 0 && k <= 64 && before.size() > k && center != null && !nullMap;
        if (!fast) {
            check(NetSyncAccelRuntime.onCollectChunksToSend(b, nullMap ? null : new Lookup(key -> {
                throw new AssertionError("lookup during fallback");
            }), center) == null, "sender fallback");
        }
        Resolution vanilla = new Resolution(a, center, true, mode, nullMap);
        Resolution patched = new Resolution(b, center, false, mode, nullMap);
        check(vanilla.error == patched.error, "resolution failure");
        check(vanilla.calls.equals(patched.calls), "lookup order");
        check(vanilla.nested.equals(patched.nested), "nested lookup order");
        check(vanilla.reads.equals(patched.reads), "getPos and removal order");
        check(Arrays.equals(pending(a).toLongArray(), pending(b).toLongArray()), "pending iterator order");
        check(Arrays.equals(pending(a).longStream().toArray(), pending(b).longStream().toArray()),
            "pending stream order");
        if (vanilla.error != null) {
            Class<?> expected = nullMap || center == null ? NullPointerException.class
                : k < 0 ? IllegalArgumentException.class : IllegalStateException.class;
            check(vanilla.error == expected && Arrays.equals(before.toLongArray(), pending(b).toLongArray()),
                "lookup failure must precede removals");
            return;
        }
        check((memory || k >= 0) && mode != Mode.THROW && !nullMap && center != null, "expected exception");
        if (fast) {
            List<Long> winners = ((Set<Long>) before).stream().collect(Comparators.least(k,
                Comparator.comparingInt((Long key) -> center.distanceSquared(key.longValue()))));
            check(winners.equals(patched.calls), "Guava winner order");
            check(patched.reads.size() == patched.result.size(), "only read resolved positions for removal");
            if (mode == Mode.REENTER) check(patched.nested.size() == k, "nested lookup count");
        }
        check(vanilla.keys().equals(patched.keys()), "chunk order");
        check(failure(() -> patched.result.add(null)) == UnsupportedOperationException.class, "immutable result");
    }

    private static void senderLists(ChunkPos center) {
        long[] input = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9};
        for (int k : new int[] {1, 2, 3, 9}) {
            for (Mode mode : List.of(Mode.NONE, Mode.READY, Mode.FIRST_MISSING)) {
                var vanilla = new Resolution(sender(k, false, input), center, true, mode, false);
                var patched = new Resolution(sender(k, false, input), center, false, mode, false);
                int count = mode == Mode.NONE ? 0 : mode == Mode.READY ? k : k - 1;
                check(vanilla.result.getClass() == patched.result.getClass(), "stream list type " + count);
                for (var list : List.of(vanilla.result, patched.result)) {
                    check(list.size() == count && !list.contains(null) && list.indexOf(null) == -1
                        && list.lastIndexOf(null) == -1, "null queries " + count);
                    check(failure(() -> list.add(null)) == UnsupportedOperationException.class, "add " + count);
                    check(failure(list::clear) == UnsupportedOperationException.class, "clear " + count);
                }
            }
        }
    }

    private static void shortTraversals(ChunkPos center) {
        // Reuse populated scratch space as if the pending set shrank after the size guard.
        var min = new NetSyncAccelRuntime.Min1Selector();
        var top = new NetSyncAccelRuntime.TopKScratch();
        var input = new LongOpenHashSet(new long[] {5, 4, 3, 2, 1});
        check(min.select(input, center) && top.select(input, center, 3).length == 3, "prime selectors");
        input.clear();
        check(!min.select(input, center), "no stale minimum");
        check(top.select(input, center, 3).length == 0, "empty top k");
        input.add(8L);
        input.add(6L);
        check(Arrays.equals(top.select(input, center, 3), new long[] {6, 8}), "only visited keys");
    }

    private static void senders() {
        ChunkPos origin = new ChunkPos(0, 0);
        shortTraversals(origin);
        senderLists(origin);
        Random random = new Random(2641);
        long[] rings = new long[4096];
        for (int i = 0; i < rings.length; i += 8) {
            int d = 512 - i / 8;
            int s = 1 + d % 7;
            for (int j = 0; j < 8; j++) {
                int x = (j < 4 ? d : s) * ((j & 1) == 0 ? 1 : -1);
                int z = (j < 4 ? s : d) * ((j & 2) == 0 ? 1 : -1);
                rings[i + j] = ChunkPos.pack(x, z);
            }
        }
        long[] overflow = random.longs(4096).toArray();
        overflow[0] = 0;
        overflow[1] = ChunkPos.pack(Integer.MAX_VALUE, Integer.MIN_VALUE);
        overflow[2] = ChunkPos.pack(46341, 0);
        overflow[3] = ChunkPos.pack(32768, 32768);
        for (int k : new int[] {1, 2, 3, 4, 8, 9, 16, 32, 64}) {
            for (int size : new int[] {0, 1, 2, 16, 64, 256, 1024, 4096}) {
                senderCase(Arrays.copyOf(rings, size), k, origin, false, Mode.READY, false);
                senderCase(Arrays.copyOf(overflow, size), k, origin, false, Mode.READY, false);
                senderCase(Arrays.copyOf(overflow, size), k, new ChunkPos(Integer.MIN_VALUE, Integer.MAX_VALUE),
                    false, Mode.FIRST_MISSING, false);
            }
            for (Mode mode : Mode.values()) {
                if (k == 1 && mode == Mode.THROW) continue;
                senderCase(Arrays.copyOf(rings, 256), k, origin, false, mode, false);
            }
        }
        for (int k = 1; k <= 64; k++) {
            long[] tied = new long[1024];
            for (int i = 0; i < tied.length; i++) {
                tied[i] = ChunkPos.pack(random.nextInt(49) - 24, random.nextInt(49) - 24);
            }
            senderCase(tied, k, origin, false, Mode.READY, false);
        }
        long[] small = {0, 1, 2, 3, 4, 5, 6, 7};
        for (int k : new int[] {-1, 0, 1, 3, 8, 65}) {
            senderCase(small, k, origin, false, Mode.READY, false);
            senderCase(small, k, origin, true, Mode.READY, false);
        }
        senderCase(rings, 65, origin, false, Mode.READY, false);
        senderCase(small, 2, null, false, Mode.READY, false);
        senderCase(small, 2, origin, false, Mode.READY, true);
        senderCase(small, 2, null, false, Mode.READY, true);
        senderCase(small, 2, origin, false, Mode.REDIRECT, false);
        PlayerChunkSender direct = sender(1, false, small);
        List<LevelChunk> result = NetSyncAccelRuntime.onCollectChunksToSend(direct,
            new Lookup(key -> new LevelChunk(null, ChunkPos.unpack(key))), origin);
        check(result != null && result.size() == 1 && !pending(direct).contains(0L), "direct k1");
    }

    private record Event(boolean add, ChunkPos pos) {}

    private static final class Trace {
        final List<Event> events = new ArrayList<>();
        final RuntimeException stop = new IllegalArgumentException("consumer");
        final int throwOn;
        final boolean reenter;
        boolean nested;
        RuntimeException error;

        Trace(int throwOn, boolean reenter) {
            this.throwOn = throwOn;
            this.reenter = reenter;
        }

        void event(boolean add, ChunkPos pos) {
            events.add(new Event(add, pos));
            if (reenter && !nested) {
                nested = true;
                ChunkTrackingView.difference(view(0, 0, 2), view(1, -1, 3),
                    p -> event(true, p), p -> event(false, p));
            }
            if (events.size() >= 3 && throwOn == (add ? 1 : -1)) throw stop;
        }

        void run(ChunkTrackingView a, ChunkTrackingView b) {
            try {
                ChunkTrackingView.difference(a, b, p -> event(true, p), p -> event(false, p));
            } catch (RuntimeException ex) {
                error = ex;
            }
        }
    }

    private static ChunkTrackingView view(int x, int z, int radius) {
        return ChunkTrackingView.of(new ChunkPos(x, z), radius);
    }

    private static void difference(ChunkTrackingView a, ChunkTrackingView b, boolean fast) {
        difference(a, b, fast, 0, false);
    }

    private static void difference(ChunkTrackingView a, ChunkTrackingView b, boolean fast, int throwOn,
                                   boolean reenter) {
        Trace original = new Trace(throwOn, reenter), patched = new Trace(throwOn, reenter);
        NetSyncAccelState.netSyncAccel = false;
        original.run(a, b);
        NetSyncAccelState.netSyncAccel = true;
        patched.run(a, b);
        check(original.events.equals(patched.events), "ordered tracking events");
        if (throwOn != 0) {
            check(original.error == original.stop && patched.error == patched.stop, "consumer failure identity");
        } else if (original.error != null) {
            check(original.error instanceof NullPointerException && patched.error instanceof NullPointerException,
                "null center");
        } else {
            check(patched.error == null, "unexpected callback failure");
        }
        if (reenter) check(original.nested && patched.nested, "nested difference");
        if (!reenter && throwOn == 0) {
            Trace direct = new Trace(0, false);
            boolean handled = NetSyncAccelRuntime.onTrackingViewDifference(a, b,
                p -> direct.event(true, p), p -> direct.event(false, p));
            check(handled == fast, "tracking guard");
            check(fast ? direct.events.equals(original.events) : direct.events.isEmpty(), "direct callbacks");
        }
    }

    private static NullPointerException nullConsumer(ChunkTrackingView a, ChunkTrackingView b,
                                                     boolean enabled, boolean enter) {
        NetSyncAccelState.netSyncAccel = enabled;
        Consumer<ChunkPos> sink = pos -> { };
        try {
            ChunkTrackingView.difference(a, b, enter ? null : sink, enter ? sink : null);
            throw new AssertionError("missing null consumer failure");
        } catch (NullPointerException ex) {
            return ex;
        } finally {
            NetSyncAccelState.netSyncAccel = true;
        }
    }

    private static void nullConsumers(ChunkTrackingView a, ChunkTrackingView b) {
        ChunkTrackingView.difference(a, a, null, null);
        for (boolean enter : new boolean[] {true, false}) {
            var vanilla = nullConsumer(a, b, false, enter);
            var patched = nullConsumer(a, b, true, enter);
            check(vanilla.getClass() == patched.getClass() && java.util.Objects.equals(vanilla.getMessage(),
                patched.getMessage()), "null consumer message " + (enter ? "onEnter" : "onLeave"));
        }
    }

    private static void forwardPresend() {
        var move = new NetSyncAccelRuntime.MoveState();
        check(!move.update(new ChunkPos(0, 0), 0), "first sighting");
        move.update(new ChunkPos(1, 0), 2_500_000_000L);
        check(move.leadX == 0, "walk");
        move.update(new ChunkPos(2, 0), 4_500_000_000L);
        check(move.leadX == 1, "sprint");
        move.update(new ChunkPos(3, 1), 5_000_000_000L);
        check(move.leadX == 2 && move.leadZ != 0, "diagonal flight");
        move.update(new ChunkPos(3, 1), 6_000_000_000L);
        check(move.leadX == 2, "hold");
        move.update(new ChunkPos(3, 1), 7_100_000_000L);
        check(move.leadX == 0 && move.leadZ == 0, "idle decay");
        move.update(new ChunkPos(4, 2), 7_200_000_000L);
        check(!move.update(new ChunkPos(10, 2), 7_300_000_000L) && move.leadX == 0 && move.leadZ == 0
            && move.vx == 0 && move.vz == 0, "teleport reset");

        Random random = new Random(2641);
        for (int i = 0; i < 128; i++) {
            int r = 1 + i % 32, s = 1 + random.nextInt(32);
            ChunkPos c = new ChunkPos(-9, 7);
            ChunkPos d = new ChunkPos(i % 7 == 0 ? 900000 : random.nextInt(31) - 24, random.nextInt(31) - 8);
            int lead = i % 24;
            if (lead >= 12) lead++;
            var f = new NetSyncAccelRuntime.ForwardPresendView(c, r, lead / 5 - 2, lead % 5 - 2);
            Set<ChunkPos> seen = new HashSet<>();
            f.forEach(p -> check(seen.add(p) && Math.abs(p.x() - c.x()) <= r + 3
                && Math.abs(p.z() - c.z()) <= r + 3, "unique and inside cache"));
            for (int x = c.x() - r - 3; x <= c.x() + r + 3; x++) {
                for (int z = c.z() - r - 3; z <= c.z() + r + 3; z++) {
                    check(seen.contains(new ChunkPos(x, z)) == f.contains(x, z, true), "union membership");
                }
            }
            ChunkTrackingView vanilla = ChunkTrackingView.of(c, r);
            vanilla.forEach(p -> check(seen.contains(p), "rear retained"));
            var g = new NetSyncAccelRuntime.ForwardPresendView(d, s, -f.leadX, -f.leadZ);
            for (ChunkTrackingView old : List.of(vanilla, f)) {
                for (ChunkTrackingView next : List.of(ChunkTrackingView.of(d, s), g)) {
                    Set<ChunkPos> removed = new HashSet<>(), added = new HashSet<>();
                    old.forEach(removed::add);
                    next.forEach(p -> { if (!removed.remove(p)) added.add(p); });
                    check(NetSyncAccelRuntime.onTrackingViewDifference(old, next,
                        p -> check(added.remove(p), "unexpected add"),
                        p -> check(removed.remove(p), "unexpected remove")), "fast diff");
                    check(added.isEmpty() && removed.isEmpty(), "complete diff");
                }
            }
        }
        // An existing ForwardPresendView still diffs smoothly even when tracking and presend gates are off.
        NetSyncAccelState.netSyncAccel = false;
        NetSyncAccelState.forwardPresend = false;
        try {
            var active = new NetSyncAccelRuntime.ForwardPresendView(new ChunkPos(0, 0), 8, 2, 0);
            var back = ChunkTrackingView.of(new ChunkPos(0, 0), 8);
            Set<ChunkPos> removed = new HashSet<>(), added = new HashSet<>();
            check(NetSyncAccelRuntime.onTrackingViewDifference(active, back, added::add, removed::add),
                "smooth downgrade diff");
            check(added.isEmpty() && !removed.isEmpty(), "downgrade removes only lead overhang");
            check(!NetSyncAccelRuntime.onTrackingViewDifference(back, ChunkTrackingView.of(new ChunkPos(1, 0), 8),
                p -> { }, p -> { }), "positioned still respects gate");

            // Standalone opt-in stays independent of netSyncAccel, while Vessel disable keys turn it off.
            NetSyncAccelState.forwardPresend = true;
            check(NetSyncAccelState.isForwardPresendEnabled(), "standalone forwardPresend opt-in");
            for (String[] kv : new String[][] {
                { "vessel.net_sync_accel", "false" },
                { "net_sync_accel.enabled", "false" },
                { "vessel.enabled", "false" },
                { "vessel.profile", "off" },
                { "vessel.profile", "vanilla_parity" },
            }) {
                PerfAccelConfig.resetFromSystemProperties();
                PerfAccelConfig.applyConfig(kv[0], kv[1]);
                check(!NetSyncAccelState.isForwardPresendEnabled(), "forwardPresend blocked by " + kv[0] + "=" + kv[1]);
            }
        } finally {
            PerfAccelConfig.resetFromSystemProperties();
            NetSyncAccelState.forwardPresend = false;
            NetSyncAccelState.netSyncAccel = true;
        }

        // Extreme coordinate delta must not overflow int in MoveState.update.
        var overflow = new NetSyncAccelRuntime.MoveState();
        check(!overflow.update(new ChunkPos(Integer.MIN_VALUE, 0), 0L), "overflow init");
        check(!overflow.update(new ChunkPos(Integer.MAX_VALUE, 0), 100_000_000L)
            && overflow.leadX == 0 && overflow.vx == 0, "overflow teleport resets safely");

        // ClientChunkCache.Storage-equivalent model verifying zero ghost/leaked chunks and zero
        // duplicate forgets or drop-and-re-add churn on ForwardPresendView center shifts.
        forwardPresendDropOrder();
    }

    /** Mirrors 26.4.1 ClientChunkCache.Storage + ChunkMap.applyChunkTrackingView + PlayerChunkSender. */
    private static final class CacheModel {
        final int chunkRadius;
        final int viewRange;
        final ChunkPos[] slots;
        int centerX, centerZ, loadedCount;
        int ignoredDrops, ignoredAdds, duplicateForgets, dropAndReadd, centerPackets;
        ChunkTrackingView serverView = ChunkTrackingView.EMPTY;
        final Set<ChunkPos> pending = new HashSet<>();
        final Set<ChunkPos> forgottenThisStep = new HashSet<>();

        CacheModel(int serverRd, ChunkPos initialCenter) {
            this.chunkRadius = Math.max(2, serverRd) + 3;
            this.viewRange = chunkRadius * 2 + 1;
            this.slots = new ChunkPos[viewRange * viewRange];
            this.centerX = initialCenter.x();
            this.centerZ = initialCenter.z();
        }

        boolean inRange(int x, int z) {
            return Math.abs(x - centerX) <= chunkRadius && Math.abs(z - centerZ) <= chunkRadius;
        }

        int index(int x, int z) {
            return Math.floorMod(z, viewRange) * viewRange + Math.floorMod(x, viewRange);
        }

        void sendCenter(ChunkPos pos) {
            centerX = pos.x();
            centerZ = pos.z();
            centerPackets++;
        }

        void clientDrop(ChunkPos pos) {
            if (!forgottenThisStep.add(pos)) duplicateForgets++;
            if (!inRange(pos.x(), pos.z())) {
                ignoredDrops++;
                return;
            }
            int idx = index(pos.x(), pos.z());
            if (pos.equals(slots[idx])) {
                slots[idx] = null;
                loadedCount--;
            }
        }

        void clientReceive(ChunkPos pos) {
            if (!inRange(pos.x(), pos.z())) {
                ignoredAdds++;
                return;
            }
            int idx = index(pos.x(), pos.z());
            if (slots[idx] == null) loadedCount++;
            slots[idx] = pos;
        }

        void applyView(ChunkTrackingView next) {
            ChunkTrackingView old = serverView;
            if (next instanceof ChunkTrackingView.Positioned np
                && (!(old instanceof ChunkTrackingView.Positioned op) || !op.center().equals(np.center()))) {
                sendCenter(np.center());
            }
            Set<ChunkPos> dropped = new HashSet<>();
            Set<ChunkPos> added = new HashSet<>();
            ChunkTrackingView.difference(old, next,
                pos -> { added.add(pos); pending.add(pos); },
                pos -> {
                    dropped.add(pos);
                    if (!pending.remove(pos)) clientDrop(pos);
                });
            for (ChunkPos p : dropped) {
                if (added.contains(p)) dropAndReadd++;
            }
            serverView = next;
        }

        void transition(ChunkTrackingView next, ChunkPos newCenter, boolean flushPending) {
            forgottenThisStep.clear();
            NetSyncAccelRuntime.applyTrackingTransition(
                serverView, next, newCenter, this::applyView, v -> serverView = v, this::sendCenter);
            if (flushPending) flush();
        }

        void flush() {
            for (ChunkPos p : pending) clientReceive(p);
            pending.clear();
        }

        Set<ChunkPos> resident() {
            Set<ChunkPos> out = new HashSet<>();
            for (ChunkPos p : slots) if (p != null) out.add(p);
            return out;
        }

        void assertMatchesServer(String label) {
            Set<ChunkPos> expected = new HashSet<>();
            serverView.forEach(expected::add);
            Set<ChunkPos> actual = resident();
            check(actual.equals(expected) && loadedCount == expected.size(),
                label + ": resident=" + actual.size() + " expected=" + expected.size());
            check(ignoredDrops == 0 && ignoredAdds == 0 && duplicateForgets == 0 && dropAndReadd == 0,
                label + ": ignoredDrops=" + ignoredDrops + " ignoredAdds=" + ignoredAdds
                    + " dupForgets=" + duplicateForgets + " dropReadd=" + dropAndReadd);
        }
    }

    private static void forwardPresendDropOrder() {
        final int rd = 8;
        ChunkPos c10 = new ChunkPos(10, 0), c9 = new ChunkPos(9, 0), c11 = new ChunkPos(11, 0);
        ChunkPos edge = new ChunkPos(10 + rd + 3, 0);

        // 1. 1-chunk reversal at lead=2: (10,0) -> (9,0) -> decay to Positioned(9,0) -> back to (10,0).
        CacheModel m1 = new CacheModel(rd, c10);
        m1.transition(new NetSyncAccelRuntime.ForwardPresendView(c10, rd, 2, 0), c10, true);
        check(m1.resident().contains(edge), "edge chunk 10+rd+3 loaded");
        m1.assertMatchesServer("m1 initial");
        m1.transition(new NetSyncAccelRuntime.ForwardPresendView(c9, rd, 2, 0), c9, true);
        check(!m1.resident().contains(edge), "edge chunk dropped before center shift to 9");
        m1.assertMatchesServer("m1 reverse to 9");
        int centersBeforeDecay = m1.centerPackets;
        m1.transition(ChunkTrackingView.of(c9, rd), c9, true);
        check(m1.serverView instanceof ChunkTrackingView.Positioned, "m1 unwrapped Positioned");
        check(m1.centerPackets == centersBeforeDecay, "m1 no redundant center packet on same-center decay");
        m1.assertMatchesServer("m1 decay at 9");
        m1.transition(ChunkTrackingView.of(c10, rd), c10, true);
        check(!m1.resident().contains(edge), "m1 no stale ghost chunk on return to 10");
        m1.assertMatchesServer("m1 return to 10");

        // 2. Simultaneous reversal + ForwardPresendView -> Positioned downgrade (e.g. gate toggled off).
        CacheModel m2 = new CacheModel(rd, c10);
        m2.transition(new NetSyncAccelRuntime.ForwardPresendView(c10, rd, 2, 0), c10, true);
        NetSyncAccelState.netSyncAccel = false;
        try {
            m2.transition(ChunkTrackingView.of(c9, rd), c9, true);
        } finally {
            NetSyncAccelState.netSyncAccel = true;
        }
        check(m2.serverView instanceof ChunkTrackingView.Positioned, "m2 unwrapped Positioned");
        check(!m2.resident().contains(edge), "m2 edge dropped on downgrade reversal");
        m2.assertMatchesServer("m2 downgrade reverse");
        m2.transition(ChunkTrackingView.of(c10, rd), c10, true);
        check(!m2.resident().contains(edge), "m2 no ghost chunk on return");
        m2.assertMatchesServer("m2 return");

        // 3. Same-direction step + downgrade keeps shared leading chunk (10+rd+2) without drop-and-re-add.
        CacheModel m3 = new CacheModel(rd, c10);
        m3.transition(new NetSyncAccelRuntime.ForwardPresendView(c10, rd, 2, 0), c10, true);
        ChunkPos kept = new ChunkPos(10 + rd + 2, 0);
        m3.transition(ChunkTrackingView.of(c11, rd), c11, true);
        check(!m3.forgottenThisStep.contains(kept), "m3 kept leading chunk not forgotten");
        m3.assertMatchesServer("m3 forward downgrade");

        // 4. Teleport and rd shrink from ForwardPresendView -> Positioned.
        CacheModel m4 = new CacheModel(rd, c10);
        m4.transition(new NetSyncAccelRuntime.ForwardPresendView(c10, rd, 2, 0), c10, true);
        ChunkPos far = new ChunkPos(500, -300);
        m4.transition(ChunkTrackingView.of(far, rd), far, true);
        m4.assertMatchesServer("m4 teleport");

        CacheModel m5 = new CacheModel(rd, c10);
        m5.transition(new NetSyncAccelRuntime.ForwardPresendView(c10, rd, 2, 0), c10, true);
        m5.transition(ChunkTrackingView.of(c9, 2), c9, true);
        m5.assertMatchesServer("m5 rd shrink");

        // 5. Unsent pending overhang chunk is removed from pending without emitting ForgetLevelChunk.
        CacheModel m6 = new CacheModel(rd, c10);
        m6.transition(new NetSyncAccelRuntime.ForwardPresendView(c10, rd, 2, 0), c10, false);
        check(m6.pending.contains(edge), "m6 edge pending");
        m6.transition(ChunkTrackingView.of(c9, rd), c9, true);
        check(!m6.forgottenThisStep.contains(edge), "m6 unsent pending edge not forgotten over wire");
        m6.assertMatchesServer("m6 pending drop");
    }

    private static void tracking() {
        for (int r = 1; r <= 32; r++) {
            ChunkTrackingView a = view(-40, -50, r);
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    for (int step = 1; step <= 10; step++) {
                        if (dx == 0 && dz == 0 && step > 1) continue;
                        difference(a, view(-40 + dx * step, -50 + dz * step, r), true);
                    }
                }
            }
            for (int other = 1; other <= 32; other++) {
                difference(a, view(-38, -53, other), true);
                difference(a, view(-40, -50 + r + other + 2, other), true);
            }
        }
        for (int sign : new int[] {-1, 1}) {
            int edge = sign * 2_000_000;
            difference(view(edge, -edge, 32), view(edge - sign, -edge, 32), true);
            difference(view(edge, 0, 5), view(edge + sign, 0, 5), false);
            difference(view(0, edge + sign, 5), view(0, edge, 5), false);
        }
        ChunkTrackingView a = view(0, 0, 8), b = view(2, -1, 8);
        nullConsumers(a, b);
        difference(a, a, true);
        difference(a, view(99, -20, 8), true);
        difference(a, view(0, 0, 0), false);
        difference(view(0, 0, 33), a, false);
        difference(ChunkTrackingView.EMPTY, a, false);
        difference(a, ChunkTrackingView.EMPTY, false);
        difference(ChunkTrackingView.of(null, 8), a, false);
        difference(a, ChunkTrackingView.of(null, 8), false);
        ChunkTrackingView custom = new ChunkTrackingView() {
            @Override public boolean contains(int x, int z, boolean padding) { return x == 1 && z == 2; }
            @Override public void forEach(Consumer<ChunkPos> consumer) { consumer.accept(new ChunkPos(1, 2)); }
        };
        difference(custom, a, false);
        difference(a, custom, false);
        difference(a, b, true, 1, false);
        difference(a, b, true, -1, false);
        difference(a, b, true, 0, true);
    }
}
