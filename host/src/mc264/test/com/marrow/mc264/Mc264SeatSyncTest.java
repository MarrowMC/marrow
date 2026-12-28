package com.marrow.mc264;

import com.google.common.collect.ImmutableList;
import com.marrow.hostcore.DualSpscRing;
import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.McntDefs;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.OffHeapRegion;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.FieldInstruction;
import java.lang.classfile.instruction.InvokeInstruction;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.Stream;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.server.IntegratedServer;
import net.minecraft.world.entity.vehicle.boat.Boat;
import net.minecraft.world.item.Items;
import net.minecraft.core.HolderLookup;
import net.minecraft.data.registries.VanillaRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetPassengersPacket;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.util.ProblemReporter;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.UpdateInterval;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.TagValueInput;
import net.minecraft.world.level.storage.TagValueOutput;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.phys.Vec3;

public final class Mc264SeatSyncTest {
    private static final String[] REQUIRED_RUNTIME_RESOURCES = {
        "org/slf4j/LoggerFactory.class",
        "com/mojang/logging/LogUtils.class",
        "org/apache/logging/log4j/LogManager.class",
        "org/apache/commons/lang3/StringUtils.class",
        "com/mojang/authlib/GameProfile.class"
    };

    private static int checks;

    private Mc264SeatSyncTest() {}

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = Mc264SeatSyncTest.class.getClassLoader();
        for (String res : REQUIRED_RUNTIME_RESOURCES) {
            if (cl.getResource(res) == null) {
                return false;
            }
        }
        return true;
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkEq(Object expected, Object actual, String msg) {
        checks++;
        if (!Objects.equals(expected, actual)) {
            throw new AssertionError("FAIL: " + msg + " (expected=" + expected + ", actual=" + actual + ")");
        }
    }

    private static final int MEM1_MAGIC = 0x314D_454D;
    private static final int MEM1_FLAG_BEGIN_TICK_CLEAR = 1 << 0;
    private static final int MEM1_FLAG_HAS_PASSENGERS = 1 << 2;
    private static final int MEM1_FLAG_OWN_PLAYER = 1 << 9;

    public static void main(String[] args) throws Exception {
        verifyClientPassengerMirrorContract();
        verifyOwnControlledVehicleContract();
        verifyAtomicEntityMirrorBatchFlags();
        if (!hasBootstrapRuntimeDeps()) {
            System.out.println("[Mc264SeatSyncTest] PASS (" + checks
                + " compile-only checks; bootstrap checks skipped on compile-only MARROW_MC264_CP)");
            return;
        }
        BootstrapRunner.run();
        System.out.println("[Mc264SeatSyncTest] PASS (" + checks + " checks)");
    }

    private static void verifyAtomicEntityMirrorBatchFlags() throws Exception {
        final int begin = 1 << 0;
        final int commitPlayers = 1 << 1;
        final int xp = 1 << 3;
        final int names = 1 << 5;
        final int more = 1 << 12;
        final int commitEntities = 1 << 13;

        // Single-batch full snapshot keeps legacy flags (no MORE/COMMIT_ENTITIES).
        checkEq(begin | commitPlayers | xp | names,
            Mc264Adapter.computeEntityMirrorBatchFlags(0, true, true, false, 1),
            "i2046: single-batch snapshot flags unchanged");
        checkEq(begin | commitPlayers,
            Mc264Adapter.computeEntityMirrorBatchFlags(0, true, true, false, 0),
            "i2046: empty single-batch snapshot flags unchanged");

        // 6-batch 2,049-entity snapshot (1 player + 2,048 displays): first, middle, final.
        checkEq(begin | commitPlayers | more | xp | names,
            Mc264Adapter.computeEntityMirrorBatchFlags(0, true, true, true, 1),
            "i2046: batch 0 sets BEGIN_TICK_CLEAR | COMMIT_PLAYERS | MORE_ENTITIES");
        checkEq(more,
            Mc264Adapter.computeEntityMirrorBatchFlags(0, false, false, true, 0),
            "i2046: middle batch sets MORE_ENTITIES only");
        checkEq(commitEntities,
            Mc264Adapter.computeEntityMirrorBatchFlags(0, false, false, false, 0),
            "i2046: final batch sets COMMIT_ENTITIES only");

        // Multi-batch players-only snapshot (> 435 players, 0 entities).
        checkEq(begin | more | xp | names,
            Mc264Adapter.computeEntityMirrorBatchFlags(0, true, false, true, 435),
            "i2046: multi-batch players first");
        checkEq(commitPlayers | commitEntities | xp | names,
            Mc264Adapter.computeEntityMirrorBatchFlags(0, false, true, false, 154),
            "i2046: multi-batch players final");

        // Incremental refreshActingPlayer / OWN_PLAYER never sets BEGIN/MORE/COMMIT_ENTITIES.
        checkEq(xp | names,
            Mc264Adapter.computeEntityMirrorBatchFlags(xp | names, true, true, false, 1),
            "i2046: refreshActingPlayer stays incremental");
        checkEq(MEM1_FLAG_OWN_PLAYER | xp | names,
            Mc264Adapter.computeEntityMirrorBatchFlags(MEM1_FLAG_OWN_PLAYER, true, true, false, 1),
            "i2046: OWN_PLAYER stays incremental");

        // Bytecode contract: publishEntityMirror delegates flag calculation to computeEntityMirrorBatchFlags.
        ClassModel cm = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean found = false;
        for (MethodModel mm : cm.methods()) {
            if ("publishEntityMirror".equals(mm.methodName().stringValue())) {
                found = invokedNames(mm).contains("computeEntityMirrorBatchFlags");
            }
        }
        check(found, "i2046: publishEntityMirror calls computeEntityMirrorBatchFlags");
    }

    private static ClassModel readClassModel(String resource) throws Exception {
        try (InputStream in = Mc264SeatSyncTest.class.getClassLoader().getResourceAsStream(resource)) {
            check(in != null, "class resource present: " + resource);
            return ClassFile.of().parse(in.readAllBytes());
        }
    }

    private static List<String> invokedNames(MethodModel mm) {
        List<String> out = new ArrayList<>();
        if (mm.code().isEmpty()) {
            return out;
        }
        for (CodeElement ce : mm.code().get()) {
            if (ce instanceof InvokeInstruction inv) {
                out.add(inv.name().stringValue());
            }
        }
        return out;
    }

    private static void deleteTree(Path root) {
        if (root == null || !Files.exists(root)) {
            return;
        }
        try (Stream<Path> walk = Files.walk(root)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (Exception ignored) {
                    // Best-effort temp cleanup.
                }
            });
        } catch (Exception ignored) {
            // Best-effort temp cleanup.
        }
    }

    private static void verifyClientPassengerMirrorContract() throws Exception {
        // 1. Bytecode contract: remote client mirror publishes passenger links using its own buffer,
        //    guards against singleplayer, keeps publishPassengerLinks server-safe, and clears on teardown.
        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean sawClientStream = false;
        boolean sawServerStream = false;
        boolean sawPublishLinks = false;
        boolean uninstallClears = false;
        boolean leaveRemoteClears = false;
        boolean levelChangedClears = false;
        boolean clientTickClears = false;
        boolean disconnectLeavesRemote = false;
        for (MethodModel mm : ad.methods()) {
            String name = mm.methodName().stringValue();
            if ("streamClientEntityMirror".equals(name)) {
                sawClientStream = true;
                List<String> calls = invokedNames(mm);
                int guardIdx = calls.indexOf("isRemoteClientSession");
                int emIdx = calls.indexOf("publishEntityMirror");
                int paxIdx = calls.indexOf("publishPassengerLinks");
                check(guardIdx >= 0 && emIdx > guardIdx && paxIdx > emIdx,
                    "streamClientEntityMirror guards remote session then calls publishEntityMirror before publishPassengerLinks: " + calls);
                boolean touchesServerBuf = false;
                for (CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof FieldInstruction fi && "mirrorPassengerLinks".equals(fi.name().stringValue())) {
                        touchesServerBuf = true;
                    }
                }
                check(!touchesServerBuf, "streamClientEntityMirror never touches server mirrorPassengerLinks");
            } else if ("streamEntityMirror".equals(name)) {
                sawServerStream = true;
                check(invokedNames(mm).contains("publishPassengerLinks"),
                    "streamEntityMirror calls publishPassengerLinks");
                boolean touchesClientBuf = false;
                for (CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof FieldInstruction fi && "clientMirrorPassengerLinks".equals(fi.name().stringValue())) {
                        touchesClientBuf = true;
                    }
                }
                check(!touchesClientBuf, "streamEntityMirror never touches clientMirrorPassengerLinks");
            } else if ("publishPassengerLinks".equals(name)) {
                sawPublishLinks = true;
                boolean touchesClientClass = false;
                for (CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof InvokeInstruction inv
                        && inv.owner().asInternalName().startsWith("net/minecraft/client/")) {
                        touchesClientClass = true;
                    } else if (ce instanceof FieldInstruction fi
                        && fi.owner().asInternalName().startsWith("net/minecraft/client/")) {
                        touchesClientClass = true;
                    }
                }
                check(!touchesClientClass, "publishPassengerLinks references no net/minecraft/client/ class");
            } else if ("uninstall".equals(name)) {
                uninstallClears = invokedNames(mm).contains("clearClientPassengerLinks");
            } else if ("leaveRemoteServer".equals(name)) {
                leaveRemoteClears = invokedNames(mm).contains("clearClientPassengerLinks");
            } else if ("onClientLevelChanged".equals(name)) {
                levelChangedClears = invokedNames(mm).contains("clearClientPassengerLinks");
            } else if ("onClientTick".equals(name)) {
                clientTickClears = invokedNames(mm).contains("clearClientPassengerLinks");
            } else if ("onClientDisconnect".equals(name)) {
                disconnectLeavesRemote = invokedNames(mm).contains("leaveRemoteServer");
            }
        }
        check(sawClientStream && sawServerStream && sawPublishLinks, "expected mirror methods present");
        check(uninstallClears, "uninstall clears client passenger links");
        check(leaveRemoteClears, "leaveRemoteServer clears client passenger links");
        check(levelChangedClears, "onClientLevelChanged clears client passenger links");
        check(clientTickClears, "onClientTick clears client passenger links when inactive/leaving remote");
        check(disconnectLeavesRemote, "onClientDisconnect calls leaveRemoteServer");

        // 2. Client-side MarrowSeatedEntity.seatOccupantId reads synced PASSENGER_SEATS via seatIndexOf.
        for (String res : List.of("com/marrow/mc264/MarrowEntity.class", "com/marrow/mc264/MarrowPlainEntity.class")) {
            ClassModel cm = readClassModel(res);
            boolean ok = false;
            for (MethodModel mm : cm.methods()) {
                if ("seatOccupantId".equals(mm.methodName().stringValue())) {
                    List<String> calls = invokedNames(mm);
                    ok = calls.contains("isClientSide") && calls.contains("seatIndexOf");
                }
            }
            check(ok, res + " seatOccupantId consults seatIndexOf on client side");
        }

        // 3. appendPassengerLink grows and caps at 131_072 * 2 longs without overflowing.
        long[] small = new long[4];
        small = Mc264Adapter.appendPassengerLink(small, 0, 10L, 20L);
        small = Mc264Adapter.appendPassengerLink(small, 1, 10L, 21L);
        checkEq(4, small.length, "appendPassengerLink reuses buffer within capacity");
        small = Mc264Adapter.appendPassengerLink(small, 2, 10L, 22L);
        checkEq(8, small.length, "appendPassengerLink doubles when growing");
        checkEq(10L, small[4], "appendPassengerLink stores vehicle id");
        checkEq(22L, small[5], "appendPassengerLink stores passenger id");
        long[] nearCap = new long[131_072 * 2 - 4];
        long[] capped = Mc264Adapter.appendPassengerLink(nearCap, 131_072 - 1, 99L, 100L);
        checkEq(131_072 * 2, capped.length, "appendPassengerLink caps buffer at MAX_ENTITIES * 2 longs");
        checkEq(99L, capped[131_072 * 2 - 2], "appendPassengerLink stores final vehicle id at cap");
        checkEq(100L, capped[131_072 * 2 - 1], "appendPassengerLink stores final passenger id at cap");

        // 4. Dedicated server never publishes a client BEGIN_TICK_CLEAR and still resets scratch state.
        Path tmp = Files.createTempDirectory("marrow-i1286-ded-");
        HostCoreRuntime rt = new HostCoreRuntime(
            new StubBackend(NativeBackend.create()), tmp, HostAbi.MC_26_4_1, true, false, true);
        try {
            check(rt.init(0L), "i1286 ded: runtime init");
            Mc264Adapter adapter = new Mc264Adapter(rt);
            byte[] buf = new byte[1024];
            check(!adapter.publishPassengerLinks(List.of(), true, buf, 1),
                "i1286 ded: empty entity list publishes nothing");
            Field pubField = Mc264Adapter.class.getDeclaredField("clientPassengerLinksPublished");
            pubField.setAccessible(true);
            pubField.setBoolean(adapter, true);
            Field bufField = Mc264Adapter.class.getDeclaredField("clientMirrorPassengerLinks");
            bufField.setAccessible(true);
            bufField.set(adapter, new long[256]);
            check(adapter.clearClientPassengerLinks(true), "i1286 ded: reports prior published flag");
            check(!pubField.getBoolean(adapter), "i1286 ded: clears published flag");
            checkEq(64, ((long[]) bufField.get(adapter)).length, "i1286 ded: shrinks oversized scratch buffer");
            checkEq(-1, DualSpscRing.attach(rt.entityMirrorRing()).tryPop(buf),
                "i1286 ded: never queues BEGIN_TICK_CLEAR on dedicated server");
            adapter.uninstall();
        } finally {
            rt.shutdown();
            deleteTree(tmp);
        }
    }

    private static void verifyOwnControlledVehicleContract() throws Exception {
        ClassModel ad = readClassModel("com/marrow/mc264/Mc264Adapter.class");
        boolean sawStreamOwn = false;
        boolean sawResolve = false;
        boolean uninstallClears = false;
        boolean disconnectClears = false;
        boolean closeClears = false;
        boolean levelChangedClears = false;
        boolean clientTickClears = false;
        boolean leaveRemoteClears = false;
        for (MethodModel mm : ad.methods()) {
            String name = mm.methodName().stringValue();
            if ("streamOwnPlayer".equals(name)) {
                sawStreamOwn = true;
                List<String> calls = invokedNames(mm);
                int resIdx = calls.indexOf("resolveOwnControlledVehicle");
                int pubIdx = calls.indexOf("publishEntityMirror");
                check(resIdx >= 0 && pubIdx > resIdx,
                    "i1287: streamOwnPlayer calls resolveOwnControlledVehicle before publishEntityMirror: " + calls);
                int entityClears = 0;
                boolean writesFlag = false;
                for (CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof FieldInstruction fi) {
                        if ("ownControlledVehiclePublished".equals(fi.name().stringValue())) {
                            writesFlag = true;
                        } else if ("clientMirrorEntities".equals(fi.name().stringValue())) {
                            entityClears++;
                        }
                    }
                }
                check(writesFlag, "i1287: streamOwnPlayer updates ownControlledVehiclePublished");
                check(entityClears >= 4,
                    "i1287: streamOwnPlayer accesses clientMirrorEntities for entry clear, add, publish, and finally clear");
            } else if ("resolveOwnControlledVehicle".equals(name)) {
                sawResolve = true;
                List<String> calls = invokedNames(mm);
                check(calls.contains("getControlledVehicle"), "i1287: resolveOwnControlledVehicle uses getControlledVehicle");
                check(!calls.contains("getRootVehicle"), "i1287: resolveOwnControlledVehicle does not use getRootVehicle");
                check(calls.contains("isLocalInstanceAuthoritative"),
                    "i1287: resolveOwnControlledVehicle checks isLocalInstanceAuthoritative");
                boolean touchesClientClass = false;
                for (CodeElement ce : mm.code().orElseThrow()) {
                    if (ce instanceof InvokeInstruction inv
                        && inv.owner().asInternalName().startsWith("net/minecraft/client/")) {
                        touchesClientClass = true;
                    } else if (ce instanceof FieldInstruction fi
                        && fi.owner().asInternalName().startsWith("net/minecraft/client/")) {
                        touchesClientClass = true;
                    }
                }
                check(!touchesClientClass, "i1287: resolveOwnControlledVehicle references no net/minecraft/client/ class");
            } else if ("uninstall".equals(name)) {
                uninstallClears = invokedNames(mm).contains("clearOwnControlledVehicle");
            } else if ("onClientDisconnect".equals(name)) {
                disconnectClears = invokedNames(mm).contains("clearOwnControlledVehicle");
            } else if ("onClientClose".equals(name)) {
                closeClears = invokedNames(mm).contains("clearOwnControlledVehicle");
            } else if ("onClientLevelChanged".equals(name)) {
                levelChangedClears = invokedNames(mm).contains("clearOwnControlledVehicle");
            } else if ("onClientTick".equals(name)) {
                clientTickClears = invokedNames(mm).contains("clearOwnControlledVehicle");
            } else if ("leaveRemoteServer".equals(name)) {
                leaveRemoteClears = invokedNames(mm).contains("clearOwnControlledVehicle");
            }
        }
        check(sawStreamOwn && sawResolve, "i1287: streamOwnPlayer and resolveOwnControlledVehicle present");
        check(uninstallClears, "i1287: uninstall clears own controlled vehicle");
        check(disconnectClears, "i1287: onClientDisconnect clears own controlled vehicle");
        check(closeClears, "i1287: onClientClose clears own controlled vehicle");
        check(levelChangedClears, "i1287: onClientLevelChanged clears own controlled vehicle");
        check(clientTickClears, "i1287: onClientTick clears own controlled vehicle when inactive");
        check(leaveRemoteClears, "i1287: leaveRemoteServer clears own controlled vehicle");
        checkEq(null, Mc264Adapter.resolveOwnControlledVehicle(null, null),
            "i1287: resolveOwnControlledVehicle(null, null) is null");

        // Dedicated server never publishes OWN_PLAYER clear frames.
        Path tmp = Files.createTempDirectory("marrow-i1287-ded-");
        HostCoreRuntime rt = new HostCoreRuntime(
            new StubBackend(NativeBackend.create()), tmp, HostAbi.MC_26_4_1, true, false, true);
        try {
            check(rt.init(0L), "i1287 ded: runtime init");
            Mc264Adapter adapter = new Mc264Adapter(rt);
            Field ownF = Mc264Adapter.class.getDeclaredField("ownControlledVehiclePublished");
            ownF.setAccessible(true);
            ownF.setBoolean(adapter, true);
            check(adapter.clearOwnControlledVehicle(true), "i1287 ded: reports prior published flag");
            check(!ownF.getBoolean(adapter), "i1287 ded: clears published flag");
            checkEq(-1, DualSpscRing.attach(rt.entityMirrorRing()).tryPop(new byte[64]),
                "i1287 ded: never queues OWN_PLAYER clear on dedicated server");
            adapter.uninstall();
        } finally {
            rt.shutdown();
            deleteTree(tmp);
        }
    }

    private static final class StubBackend implements NativeBackend {
        private final NativeBackend delegate;
        final List<String> configEvents = new ArrayList<>();

        StubBackend(NativeBackend delegate) {
            this.delegate = delegate;
        }

        @Override public String backendName() { return delegate.backendName(); }
        @Override public long hostCapBit() { return delegate.hostCapBit(); }
        @Override public boolean bind(String absDllPath) { return true; }
        @Override public boolean isBound() { return true; }
        @Override public OffHeapRegion allocAligned(long bytes, long align) {
            return delegate.allocAligned(bytes, align);
        }
        @Override public int abiVersion() { return HostAbi.ABI_VERSION; }
        @Override public int init(long frameAddr, long glLoaderAddr) { return 0; }
        @Override public void shutdown() {}
        @Override public long bindHostSyncCall(HostSyncCallHandler handler) {
            return handler != null ? 0x51C0_0000L : 0L;
        }
        @Override public int dispatch(long frameAddr, long hookBit) { return 0; }
        @Override public int pollControl(long frameAddr) { return 0; }
        @Override public void onResize(long frameAddr, int width, int height) {}
        @Override public long mmapClot(long slot, String clotPath) { return 0L; }
        @Override public int reloadMod(long slot, String dllPath, String shadowDir) { return 0; }
        @Override public int setConfig(long flags, String key, String val) {
            if ("world_dir".equals(key)) {
                configEvents.add(key + "=" + val);
            }
            return 0;
        }
        @Override public long query(long kind, long arg, long outAddr, long outCap) {
            if (kind == HostCoreRuntime.QUERY_ABI_SCHEMA_HASH && outAddr != 0L && outCap >= 8L) {
                delegate.storeLongRelease(outAddr, HostAbi.ABI_SCHEMA_HASH);
                return 8L;
            }
            return -1L;
        }
        @Override public int threadEnter() { return 0; }
        @Override public void threadLeave() {}
        @Override public int lastTrap() { return 0; }
        @Override public void releaseFence() { delegate.releaseFence(); }
        @Override public void acquireFence() { delegate.acquireFence(); }
        @Override public long loadLongAcquire(long addr) { return delegate.loadLongAcquire(addr); }
        @Override public void storeLongRelease(long addr, long value) { delegate.storeLongRelease(addr, value); }
    }

    private static final class BootstrapRunner {
        private static final List<McntDefs.EntitySeat> SEATS = List.of(
            new McntDefs.EntitySeat(0f, 1f, 1f),
            new McntDefs.EntitySeat(0f, 1f, -1f),
            new McntDefs.EntitySeat(0f, 1f, -2f)
        );

        private static Object unsafe;
        private static int nextEntityId = 1000;

        private static final class TestServerLevel extends ServerLevel {
            TestServerLevel() {
                super(null, null, null, null, null, null, null, false);
            }

            @Override
            public int getNextEntityId() {
                return nextEntityId++;
            }
        }

        private static void setField(Object o, Class<?> c, String name, Object val) throws Exception {
            Field f = c.getDeclaredField(name);
            f.setAccessible(true);
            f.set(o, val);
        }

        private static <T extends Level> T makeLevel(Class<T> cls, boolean client) throws Exception {
            T lvl = cls.cast(Class.forName("sun.misc.Unsafe").getMethod("allocateInstance", Class.class).invoke(unsafe, cls));
            setField(lvl, Level.class, "isClientSide", client);
            setField(lvl, Level.class, "random", RandomSource.create(1L));
            setField(lvl, Level.class, "dimension", Level.OVERWORLD);
            return lvl;
        }

        private static MarrowEntity makeMob(Level lvl, int id, UUID uuid, List<McntDefs.EntitySeat> seats) {
            MarrowEntity e = new MarrowEntity(EntityTypes.PIG, lvl, 0, 0L, seats, false);
            e.setId(id);
            if (uuid != null) {
                e.setUUID(uuid);
            }
            e.setYRot(0f);
            e.setPos(10.0, 64.0, 20.0);
            return e;
        }

        private static void applyPackets(List<Packet<?>> packets, MarrowEntity clientVehicle, MarrowEntity[] clientMobs) {
            for (Packet<?> pkt : packets) {
                if (pkt instanceof ClientboundSetPassengersPacket p) {
                    if (p.getVehicle() != clientVehicle.getId()) {
                        continue;
                    }
                    clientVehicle.ejectPassengers();
                    for (int riderId : p.getPassengers()) {
                        for (MarrowEntity cm : clientMobs) {
                            if (cm.getId() == riderId) {
                                cm.startRiding(clientVehicle, true, false);
                                clientVehicle.positionRider(cm);
                            }
                        }
                    }
                } else if (pkt instanceof ClientboundSetEntityDataPacket p) {
                    if (p.id() != clientVehicle.getId()) {
                        continue;
                    }
                    clientVehicle.getEntityData().assignValues(p.packedItems());
                }
            }
        }

        private static void verifyRider(String step, MarrowEntity sv, MarrowEntity cv, Entity sr, Entity cr, int expectedSeat) {
            checkEq(expectedSeat, sv.seatIndexOf(sr), step + ": server seat");
            checkEq(expectedSeat, cv.seatIndexOf(cr), step + ": client seat");
            Vec3 sp = sv.getPassengerRidingPosition(sr);
            Vec3 cp = cv.getPassengerRidingPosition(cr);
            checkEq(sp, cp, step + ": riding position");
            Vec3 expectedPos = sp.subtract(cr.getVehicleAttachmentPoint(cv));
            checkEq(expectedPos, cr.position(), step + ": client rider world position");
        }

        static void run() throws Exception {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();
            Field uf = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            unsafe = uf.get(null);

            ClientLevel sl = makeLevel(ClientLevel.class, false);
            ServerLevel trackerLvl = makeLevel(TestServerLevel.class, false);
            ClientLevel cl = makeLevel(ClientLevel.class, true);
            UUID uuidA = UUID.fromString("00000000-0000-0000-0000-00000000000a");
            UUID uuidB = UUID.fromString("00000000-0000-0000-0000-00000000000b");

            MarrowEntity sv = makeMob(sl, 100, null, SEATS);
            MarrowEntity cv = makeMob(cl, 100, null, SEATS);
            MarrowEntity[] sm = { makeMob(sl, 1, uuidA, List.of()), makeMob(sl, 2, uuidB, List.of()) };
            MarrowEntity[] cm = { makeMob(cl, 1, uuidA, List.of()), makeMob(cl, 2, uuidB, List.of()) };

            List<Packet<?>> sent = new ArrayList<>();
            ServerEntity.Synchronizer sync = new ServerEntity.Synchronizer() {
                @Override
                public void sendToTrackingPlayers(Packet<? super ClientGamePacketListener> packet) {
                    sent.add(packet);
                }

                @Override
                public void sendToTrackingPlayersAndSelf(Packet<? super ClientGamePacketListener> packet) {
                    sent.add(packet);
                }

                @Override
                public void sendToTrackingPlayersFiltered(
                    Packet<? super ClientGamePacketListener> packet,
                    Predicate<ServerPlayer> filter
                ) {
                    sent.add(packet);
                }
            };
            ServerEntity tracker = new ServerEntity(trackerLvl, sv, UpdateInterval.periodic(3), true, sync);

            check(sv.mountInSeat(sm[0], 1), "mount A in seat 1");
            sent.clear();
            tracker.sendChanges();
            applyPackets(sent, cv, cm);
            verifyRider("single rider in seat 1", sv, cv, sm[0], cm[0], 1);

            check(sv.mountInSeat(sm[1], 0), "mount B in seat 0");
            sent.clear();
            tracker.sendChanges();
            applyPackets(sent, cv, cm);
            verifyRider("A stays in seat 1 when B mounts seat 0", sv, cv, sm[0], cm[0], 1);
            verifyRider("B in seat 0", sv, cv, sm[1], cm[1], 0);

            check(sv.mountInSeat(sm[0], 2), "move A to seat 2 leaving seat 1 empty");
            sent.clear();
            tracker.sendChanges();
            boolean sawPassengers = sent.stream().anyMatch(p -> p instanceof ClientboundSetPassengersPacket);
            boolean sawEntityData = sent.stream().anyMatch(p -> p instanceof ClientboundSetEntityDataPacket);
            check(!sawPassengers, "seat-only change does not need passenger packet");
            check(sawEntityData, "seat-only change sends entity data packet immediately even off periodic interval");
            applyPackets(sent, cv, cm);
            verifyRider("two riders with free seat between: A in seat 2", sv, cv, sm[0], cm[0], 2);
            verifyRider("two riders with free seat between: B in seat 0", sv, cv, sm[1], cm[1], 0);

            MarrowEntity lateVehicle = makeMob(cl, 100, null, SEATS);
            MarrowEntity[] lateMobs = { makeMob(cl, 1, uuidA, List.of()), makeMob(cl, 2, uuidB, List.of()) };
            List<Packet<?>> pairing = new ArrayList<>();
            tracker.sendPairingData(null, pairing::add);
            applyPackets(pairing, lateVehicle, lateMobs);
            verifyRider("late tracker sees A in seat 2", sv, lateVehicle, sm[0], lateMobs[0], 2);
            verifyRider("late tracker sees B in seat 0", sv, lateVehicle, sm[1], lateMobs[1], 0);

            sm[1].removeVehicle();
            sent.clear();
            tracker.sendChanges();
            applyPackets(sent, cv, cm);
            verifyRider("after B leaves, A stays in seat 2", sv, cv, sm[0], cm[0], 2);

            setField(sm[1], Entity.class, "boardingCooldown", 0);
            check(sv.mountInSeat(sm[1], 1), "remount B in seat 1 before disk save");
            TagValueOutput out = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            sv.addAdditionalSaveData(out);
            CompoundTag saved = out.buildResult();

            HolderLookup.Provider lookup = VanillaRegistries.createWorldLookup();
            MarrowEntity reloaded = makeMob(sl, 200, null, SEATS);
            ValueInput in = TagValueInput.create(ProblemReporter.DISCARDING, lookup, saved);
            reloaded.readAdditionalSaveData(in);
            MarrowEntity[] reloadedMobs = { makeMob(sl, 11, uuidA, List.of()), makeMob(sl, 12, uuidB, List.of()) };
            check(reloadedMobs[0].startRiding(reloaded, true, false), "reload mount A");
            check(reloadedMobs[1].startRiding(reloaded, true, false), "reload mount B");
            checkEq(2, reloaded.seatIndexOf(reloadedMobs[0]), "reload restores A to seat 2");
            checkEq(1, reloaded.seatIndexOf(reloadedMobs[1]), "reload restores B to seat 1");

            ServerEntity reloadedTracker = new ServerEntity(trackerLvl, reloaded, UpdateInterval.periodic(3), true, sync);
            MarrowEntity reloadedClient = makeMob(cl, 200, null, SEATS);
            MarrowEntity[] reloadedClientMobs = { makeMob(cl, 11, uuidA, List.of()), makeMob(cl, 12, uuidB, List.of()) };
            List<Packet<?>> reloadPairing = new ArrayList<>();
            reloadedTracker.sendPairingData(null, reloadPairing::add);
            applyPackets(reloadPairing, reloadedClient, reloadedClientMobs);
            verifyRider("pairing after reload: A in seat 2", reloaded, reloadedClient, reloadedMobs[0], reloadedClientMobs[0], 2);
            verifyRider("pairing after reload: B in seat 1", reloaded, reloadedClient, reloadedMobs[1], reloadedClientMobs[1], 1);

            MarrowEntity seatlessServer = makeMob(sl, 300, null, List.of());
            MarrowEntity seatlessClient = makeMob(cl, 300, null, List.of());
            checkEq(-1, seatlessServer.seatIndexOf(sm[0]), "seatless server seatIndexOf is -1");
            checkEq(-1, seatlessClient.seatIndexOf(cm[0]), "seatless client seatIndexOf is -1");
            Field accField = MarrowEntity.class.getDeclaredField("PASSENGER_SEATS");
            accField.setAccessible(true);
            int seatsDataId = ((net.minecraft.network.syncher.EntityDataAccessor<?>) accField.get(null)).id();
            var seatlessNonDefault = seatlessServer.getEntityData().getNonDefaultValues();
            boolean hasSeatsEntry = seatlessNonDefault != null
                && seatlessNonDefault.stream().anyMatch(v -> v.id() == seatsDataId);
            check(!hasSeatsEntry, "seatless entity keeps default PASSENGER_SEATS with no extra network payload");
            TagValueOutput seatlessOut = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            seatlessServer.addAdditionalSaveData(seatlessOut);
            check(!seatlessOut.buildResult().contains("marrow_saved_seats"),
                "seatless entity writes no saved seats NBT");

            // Full 16-seat vehicle in reverse order (covers top sign-bit nibble at shift 60 and
            // entity-data-before-passengers arrival order).
            check(McntDefs.MAX_ENTITY_SEATS <= 16, "MAX_ENTITY_SEATS fits in 16 x 4-bit long");
            List<McntDefs.EntitySeat> seats16 = new ArrayList<>(16);
            for (int i = 0; i < 16; i++) {
                seats16.add(new McntDefs.EntitySeat(i * 0.5f, 1f, -i));
            }
            MarrowEntity sv16 = makeMob(sl, 400, null, seats16);
            MarrowEntity cv16 = makeMob(cl, 400, null, seats16);
            MarrowEntity[] sm16 = new MarrowEntity[16];
            MarrowEntity[] cm16 = new MarrowEntity[16];
            for (int i = 0; i < 16; i++) {
                UUID u = new UUID(0L, 100L + i);
                sm16[i] = makeMob(sl, 410 + i, u, List.of());
                cm16[i] = makeMob(cl, 410 + i, u, List.of());
                check(sv16.mountInSeat(sm16[i], 15 - i), "mount rider " + i + " in seat " + (15 - i));
            }
            ServerEntity tracker16 = new ServerEntity(trackerLvl, sv16, UpdateInterval.periodic(3), true, sync);
            List<Packet<?>> pair16 = new ArrayList<>();
            tracker16.sendPairingData(null, pair16::add);
            // Force ClientboundSetEntityDataPacket before ClientboundSetPassengersPacket.
            List<Packet<?>> dataFirst = new ArrayList<>();
            for (Packet<?> p : pair16) {
                if (p instanceof ClientboundSetEntityDataPacket) dataFirst.add(p);
            }
            for (Packet<?> p : pair16) {
                if (p instanceof ClientboundSetPassengersPacket) dataFirst.add(p);
            }
            applyPackets(dataFirst, cv16, cm16);
            for (int i = 0; i < 16; i++) {
                verifyRider("16-seat reversed rider " + i, sv16, cv16, sm16[i], cm16[i], 15 - i);
            }
            // Remount rider 0 at the tail (order 15) in seat 15 so nibble 15 (bits 60..63, sign bit) is 0xF.
            sm16[0].removeVehicle();
            setField(sm16[0], Entity.class, "boardingCooldown", 0);
            check(sv16.mountInSeat(sm16[0], 15), "remount rider 0 at order 15 in seat 15");
            checkEq(15, sv16.getPassengers().indexOf(sm16[0]), "rider 0 is at passenger index 15");
            sent.clear();
            tracker16.sendChanges();
            applyPackets(sent, cv16, cm16);
            verifyRider("16-seat order 15 in seat 15 (sign bit)", sv16, cv16, sm16[0], cm16[0], 15);
            verifyRider("16-seat order 14 in seat 0", sv16, cv16, sm16[15], cm16[15], 0);

            // Oversized marrow_saved_seats NBT is bounded to seats.size().
            TagValueOutput bloatedOut = TagValueOutput.createWithoutContext(ProblemReporter.DISCARDING);
            var bloatedList = bloatedOut.childrenList("marrow_saved_seats");
            for (int i = 0; i < 20; i++) {
                var entry = bloatedList.addChild();
                entry.putInt("seat", i % SEATS.size());
                entry.putLong("u0", 0L);
                entry.putLong("u1", 500L + i);
            }
            MarrowEntity capped = makeMob(sl, 500, null, SEATS);
            capped.readAdditionalSaveData(TagValueInput.create(ProblemReporter.DISCARDING, lookup, bloatedOut.buildResult()));
            Field savedField = MarrowEntity.class.getDeclaredField("savedSeatsByUuid");
            savedField.setAccessible(true);
            checkEq(SEATS.size(), ((java.util.Map<?, ?>) savedField.get(capped)).size(),
                "savedSeatsByUuid capped at seats.size()");

            // Issue #1286: client-side passenger-link publishing, seat order, singleplayer isolation, and teardown.
            verifyClientPassengerMirrorRuntime(cl, sv16, cv16);

            // Issue #1287: client-authoritative controlled-vehicle selection and client-only clear frames.
            verifyOwnControlledVehicleRuntime(cl, sl);
        }

        private static void verifyOwnControlledVehicleRuntime(ClientLevel cl, ClientLevel sl) throws Exception {
            ClientLevel cl2 = makeLevel(ClientLevel.class, true);
            Boat boat = new Boat(EntityTypes.OAK_BOAT, cl, () -> Items.OAK_BOAT);
            boat.setId(800);
            boat.setPos(20.0, 64.0, 8.0);
            boat.setDeltaMovement(1.75, 0.0, 0.5);
            boat.setYRot(62.5f);

            LocalPlayer lp = allocRaw(LocalPlayer.class);
            setField(lp, Entity.class, "id", 801);
            setField(lp, Entity.class, "level", cl);
            setField(lp, Entity.class, "passengers", ImmutableList.of());
            setField(lp, Entity.class, "removalReason", null);

            MarrowEntity other = makeMob(cl, 802, new UUID(0L, 802L), List.of());

            // 1. Dismounted -> null.
            setField(lp, Entity.class, "vehicle", null);
            checkEq(null, Mc264Adapter.resolveOwnControlledVehicle(lp, cl), "i1287: dismounted returns null");

            // 2. LocalPlayer in seat 0 (driver) -> boat.
            setField(lp, Entity.class, "vehicle", boat);
            setField(boat, Entity.class, "passengers", ImmutableList.of(lp, other));
            checkEq(boat, Mc264Adapter.resolveOwnControlledVehicle(lp, cl), "i1287: driver selects controlled boat");

            // 3. LocalPlayer in seat 1 (non-controlling passenger) -> null.
            setField(boat, Entity.class, "passengers", ImmutableList.of(other, lp));
            checkEq(null, Mc264Adapter.resolveOwnControlledVehicle(lp, cl),
                "i1287: non-controlling back-seat passenger returns null");

            // 4. Wrong level or server-side level -> null.
            setField(boat, Entity.class, "passengers", ImmutableList.of(lp));
            checkEq(null, Mc264Adapter.resolveOwnControlledVehicle(lp, cl2), "i1287: wrong client level returns null");
            checkEq(null, Mc264Adapter.resolveOwnControlledVehicle(lp, sl), "i1287: server-side level returns null");

            // 5. Non-local player (isLocalPlayer == false -> !isLocalInstanceAuthoritative) -> null.
            ServerPlayer sp = allocRaw(ServerPlayer.class);
            setField(sp, Entity.class, "id", 803);
            setField(sp, Entity.class, "level", cl);
            setField(sp, Entity.class, "passengers", ImmutableList.of());
            setField(sp, Entity.class, "removalReason", null);
            setField(sp, Entity.class, "vehicle", boat);
            setField(boat, Entity.class, "passengers", ImmutableList.of(sp));
            checkEq(null, Mc264Adapter.resolveOwnControlledVehicle(sp, cl),
                "i1287: non-local player is not client-authoritative");

            // 6. Removed player or removed boat -> null.
            setField(boat, Entity.class, "passengers", ImmutableList.of(lp));
            setField(lp, Entity.class, "removalReason", Entity.RemovalReason.DISCARDED);
            checkEq(null, Mc264Adapter.resolveOwnControlledVehicle(lp, cl), "i1287: removed player returns null");
            setField(lp, Entity.class, "removalReason", null);
            boat.setRemoved(Entity.RemovalReason.DISCARDED);
            checkEq(null, Mc264Adapter.resolveOwnControlledVehicle(lp, cl), "i1287: removed boat returns null");

            // 7. Singleplayer clear frames carry OWN_PLAYER | BEGIN_TICK_CLEAR (never bare BEGIN_TICK_CLEAR).
            Path tmp = Files.createTempDirectory("marrow-i1287-cli-");
            StubBackend be = new StubBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                check(rt.init(0L), "i1287 cli: runtime init");
                Mc264Adapter adapter = new Mc264Adapter(rt);
                Field ownF = Mc264Adapter.class.getDeclaredField("ownControlledVehiclePublished");
                ownF.setAccessible(true);
                IntegratedServer fakeSrv = allocRaw(IntegratedServer.class);
                setField(adapter, Mc264Adapter.class, "server", fakeSrv);

                DualSpscRing ring = DualSpscRing.attach(rt.entityMirrorRing());
                byte[] popped = new byte[128];
                int expectedFlags = MEM1_FLAG_OWN_PLAYER | MEM1_FLAG_BEGIN_TICK_CLEAR;

                ownF.setBoolean(adapter, true);
                check(adapter.clearOwnControlledVehicle(true), "i1287 cli: sp clear reports wasPublished");
                check(!ownF.getBoolean(adapter), "i1287 cli: sp clear resets flag");
                int got = ring.tryPop(popped);
                checkEq(16, got, "i1287 cli: sp clear queues 16B header");
                ByteBuffer bb = ByteBuffer.wrap(popped, 0, got).order(ByteOrder.LITTLE_ENDIAN);
                checkEq(MEM1_MAGIC, bb.getInt(0), "i1287 cli: sp clear magic");
                checkEq(expectedFlags, bb.getShort(4) & 0xFFFF, "i1287 cli: sp clear flags OWN_PLAYER|BEGIN_TICK_CLEAR");
                checkEq(0, bb.getShort(6) & 0xFFFF, "i1287 cli: sp clear pc 0");
                checkEq(0, bb.getInt(8), "i1287 cli: sp clear ec 0");
                check(!adapter.clearOwnControlledVehicle(true), "i1287 cli: second clear is no-op");
                checkEq(-1, ring.tryPop(popped), "i1287 cli: second clear queues nothing");

                // leaveRemoteServer in singleplayer (server != null, no remote dir) clears own vehicle immediately.
                Method leaveRemote = Mc264Adapter.class.getDeclaredMethod("leaveRemoteServer");
                leaveRemote.setAccessible(true);
                ownF.setBoolean(adapter, true);
                leaveRemote.invoke(adapter);
                check(!ownF.getBoolean(adapter), "i1287 cli: sp leaveRemoteServer resets flag");
                got = ring.tryPop(popped);
                checkEq(16, got, "i1287 cli: sp leaveRemoteServer queues 16B clear");
                checkEq(expectedFlags, ByteBuffer.wrap(popped, 0, got).order(ByteOrder.LITTLE_ENDIAN).getShort(4) & 0xFFFF,
                    "i1287 cli: sp leaveRemoteServer uses OWN_PLAYER|BEGIN_TICK_CLEAR");

                // leaveRemoteServer on a remote server resets flag, drains ring, and clears world_dir.
                setField(adapter, Mc264Adapter.class, "server", null);
                Path remoteDir = tmp.resolve("remote-world");
                Files.createDirectories(remoteDir);
                rt.onWorldLoad(remoteDir);
                setField(adapter, Mc264Adapter.class, "activeRemoteServerDir", remoteDir);
                ownF.setBoolean(adapter, true);
                leaveRemote.invoke(adapter);
                check(!ownF.getBoolean(adapter), "i1287 cli: remote leaveRemoteServer resets flag");
                checkEq(-1, ring.tryPop(popped), "i1287 cli: remote leaveRemoteServer leaves ring empty");
                check(be.configEvents.contains("world_dir="), "i1287 cli: remote leaveRemoteServer clears world_dir");

                // uninstall in singleplayer clears own vehicle with OWN_PLAYER|BEGIN_TICK_CLEAR only.
                setField(adapter, Mc264Adapter.class, "server", fakeSrv);
                ownF.setBoolean(adapter, true);
                adapter.uninstall();
                check(!ownF.getBoolean(adapter), "i1287 cli: sp uninstall resets flag");
                got = ring.tryPop(popped);
                checkEq(16, got, "i1287 cli: sp uninstall queues 16B clear");
                checkEq(expectedFlags, ByteBuffer.wrap(popped, 0, got).order(ByteOrder.LITTLE_ENDIAN).getShort(4) & 0xFFFF,
                    "i1287 cli: sp uninstall uses OWN_PLAYER|BEGIN_TICK_CLEAR");
                checkEq(-1, ring.tryPop(popped), "i1287 cli: sp uninstall queues no bare clear");
            } finally {
                rt.shutdown();
                deleteTree(tmp);
            }
        }

        private static <T> T allocRaw(Class<T> cls) throws Exception {
            return cls.cast(Class.forName("sun.misc.Unsafe")
                .getMethod("allocateInstance", Class.class).invoke(unsafe, cls));
        }

        private static void verifyClientPassengerMirrorRuntime(
            ClientLevel cl,
            MarrowEntity sv16,
            MarrowEntity cv16
        ) throws Exception {
            // 1. Client MarrowEntity.seatOccupantId matches synced server seat order for all 16 seats.
            for (int s = 0; s < 16; s++) {
                checkEq(sv16.seatOccupantId(s), cv16.seatOccupantId(s),
                    "i1286: client seatOccupantId matches server for seat " + s);
            }

            Path tmp = Files.createTempDirectory("marrow-i1286-cli-");
            StubBackend be = new StubBackend(NativeBackend.create());
            HostCoreRuntime rt = new HostCoreRuntime(be, tmp, HostAbi.MC_26_4_1, true, false, false);
            try {
                check(rt.init(0L), "i1286 cli: runtime init");
                Mc264Adapter adapter = new Mc264Adapter(rt);
                byte[] batchBuf = new byte[64 * 1024];
                byte[] popped = new byte[4096];

                // 2. Vanilla Boat preserves exact Entity.getPassengers() order (driver first) and skips removed riders.
                Boat boat = new Boat(EntityTypes.OAK_BOAT, cl, () -> Items.OAK_BOAT);
                boat.setId(700);
                MarrowEntity driver = makeMob(cl, 701, new UUID(0L, 701L), List.of());
                MarrowEntity removed = makeMob(cl, 702, new UUID(0L, 702L), List.of());
                MarrowEntity backSeat = makeMob(cl, 703, new UUID(0L, 703L), List.of());
                removed.setRemoved(Entity.RemovalReason.DISCARDED);
                setField(boat, Entity.class, "passengers", ImmutableList.of(driver, removed, backSeat));

                Field srvBufF = Mc264Adapter.class.getDeclaredField("mirrorPassengerLinks");
                srvBufF.setAccessible(true);
                Field cliBufF = Mc264Adapter.class.getDeclaredField("clientMirrorPassengerLinks");
                cliBufF.setAccessible(true);
                Field pubF = Mc264Adapter.class.getDeclaredField("clientPassengerLinksPublished");
                pubF.setAccessible(true);

                check(adapter.publishPassengerLinks(List.of(boat), true, batchBuf, 7),
                    "i1286 cli: boat passengers published");
                checkEq(0L, ((long[]) srvBufF.get(adapter))[0],
                    "i1286 cli: client publish leaves server mirrorPassengerLinks untouched");

                DualSpscRing ring = DualSpscRing.attach(rt.entityMirrorRing());
                int got = ring.tryPop(popped);
                checkEq(16 + 4 + 2 * 16, got, "i1286 cli: boat MEM1 passenger frame size");
                ByteBuffer bb = ByteBuffer.wrap(popped, 0, got).order(ByteOrder.LITTLE_ENDIAN);
                checkEq(MEM1_MAGIC, bb.getInt(0), "i1286 cli: MEM1 magic");
                checkEq(MEM1_FLAG_HAS_PASSENGERS, bb.getShort(4) & 0xFFFF, "i1286 cli: HAS_PASSENGERS flag");
                checkEq(0, bb.getShort(6) & 0xFFFF, "i1286 cli: player_count 0");
                checkEq(0, bb.getInt(8), "i1286 cli: entity_count 0");
                checkEq(7, bb.getInt(12), "i1286 cli: tick 7");
                checkEq(2, bb.getInt(16), "i1286 cli: 2 live passengers (removed skipped)");
                long boatLive = Mc264Adapter.liveEntityId(700);
                checkEq(boatLive, bb.getLong(20), "i1286 cli: seat 0 vehicle live id");
                checkEq(Mc264Adapter.liveEntityId(701), bb.getLong(28), "i1286 cli: seat 0 is driver");
                checkEq(boatLive, bb.getLong(36), "i1286 cli: seat 1 vehicle live id");
                checkEq(Mc264Adapter.liveEntityId(703), bb.getLong(44), "i1286 cli: seat 1 is back-seat rider");
                checkEq(-1, ring.tryPop(popped), "i1286 cli: no extra frames");

                // 3. Server publish uses its own buffer and does not overwrite clientMirrorPassengerLinks.
                Boat srvBoat = new Boat(EntityTypes.OAK_BOAT, cl, () -> Items.OAK_BOAT);
                srvBoat.setId(750);
                MarrowEntity srvRider = makeMob(cl, 751, new UUID(0L, 751L), List.of());
                setField(srvBoat, Entity.class, "passengers", ImmutableList.of(srvRider));
                check(adapter.publishPassengerLinks(List.of(srvBoat), false, batchBuf, 8),
                    "i1286 cli: server publish succeeds");
                checkEq(boatLive, ((long[]) cliBufF.get(adapter))[0],
                    "i1286 cli: server publish leaves clientMirrorPassengerLinks untouched");
                check(ring.tryPop(popped) > 0, "i1286 cli: drain server frame");

                // 4. Client MarrowEntity emits riders in synced seat order 0..15, matching the server.
                check(adapter.publishPassengerLinks(List.of(cv16), true, batchBuf, 9),
                    "i1286 cli: cv16 passengers published");
                got = ring.tryPop(popped);
                checkEq(16 + 4 + 16 * 16, got, "i1286 cli: cv16 MEM1 frame size");
                bb = ByteBuffer.wrap(popped, 0, got).order(ByteOrder.LITTLE_ENDIAN);
                checkEq(16, bb.getInt(16), "i1286 cli: cv16 link count");
                for (int s = 0; s < 16; s++) {
                    int off = 20 + s * 16;
                    checkEq(Mc264Adapter.liveEntityId(400), bb.getLong(off), "i1286 cli: cv16 vid seat " + s);
                    checkEq(Mc264Adapter.liveEntityId(sv16.seatOccupantId(s)), bb.getLong(off + 8),
                        "i1286 cli: cv16 synced rider at seat " + s);
                }

                // 5. Empty or removed vehicle emits no passenger-link frame.
                setField(boat, Entity.class, "passengers", ImmutableList.of());
                check(!adapter.publishPassengerLinks(List.of(boat), true, batchBuf, 10),
                    "i1286 cli: empty boat emits no passenger links");
                setField(boat, Entity.class, "passengers", ImmutableList.of(driver));
                boat.setRemoved(Entity.RemovalReason.DISCARDED);
                check(!adapter.publishPassengerLinks(List.of(boat), true, batchBuf, 11),
                    "i1286 cli: removed boat emits no passenger links");
                checkEq(-1, ring.tryPop(popped), "i1286 cli: ring empty after empty/removed boat");

                // 6. Remote level-change clear emits MEM1_FLAG_BEGIN_TICK_CLEAR, shrinks/zeros buffer, and is idempotent.
                Minecraft fakeMc = allocRaw(Minecraft.class);
                fakeMc.level = cl;
                fakeMc.player = allocRaw(LocalPlayer.class);
                setField(fakeMc, Minecraft.class, "isLocalServer", false);
                setField(fakeMc, Minecraft.class, "singleplayerServer", null);
                setField(adapter, Mc264Adapter.class, "client", fakeMc);
                cliBufF.set(adapter, new long[128]);
                pubF.setBoolean(adapter, true);
                check(adapter.clearClientPassengerLinks(true), "i1286 cli: remote clear reports wasPublished");
                check(!pubF.getBoolean(adapter), "i1286 cli: remote clear resets flag");
                long[] afterClear = (long[]) cliBufF.get(adapter);
                checkEq(64, afterClear.length, "i1286 cli: remote clear shrinks buffer to 64");
                checkEq(0L, afterClear[0], "i1286 cli: remote clear zeros buffer");
                got = ring.tryPop(popped);
                checkEq(16, got, "i1286 cli: remote clear pushes 16B MEM1 header");
                bb = ByteBuffer.wrap(popped, 0, got).order(ByteOrder.LITTLE_ENDIAN);
                checkEq(MEM1_MAGIC, bb.getInt(0), "i1286 cli: clear MEM1 magic");
                checkEq(MEM1_FLAG_BEGIN_TICK_CLEAR, bb.getShort(4) & 0xFFFF, "i1286 cli: clear BEGIN_TICK_CLEAR flag");
                checkEq(0, bb.getShort(6) & 0xFFFF, "i1286 cli: clear pc 0");
                checkEq(0, bb.getInt(8), "i1286 cli: clear ec 0");
                check(!adapter.clearClientPassengerLinks(true), "i1286 cli: second clear is no-op");
                checkEq(-1, ring.tryPop(popped), "i1286 cli: second clear pushes nothing");

                // 7. Singleplayer guard: never streams or publishes BEGIN_TICK_CLEAR when local/integrated server active.
                setField(fakeMc, Minecraft.class, "isLocalServer", true);
                adapter.streamClientEntityMirror(fakeMc);
                checkEq(-1, ring.tryPop(popped), "i1286 cli: streamClientEntityMirror skips when isLocalServer");
                pubF.setBoolean(adapter, true);
                check(adapter.clearClientPassengerLinks(true), "i1286 cli: local-server clear resets flag");
                checkEq(-1, ring.tryPop(popped), "i1286 cli: local-server clear does not clobber server mirror");

                setField(fakeMc, Minecraft.class, "isLocalServer", false);
                IntegratedServer fakeSrv = allocRaw(IntegratedServer.class);
                setField(adapter, Mc264Adapter.class, "server", fakeSrv);
                adapter.streamClientEntityMirror(fakeMc);
                checkEq(-1, ring.tryPop(popped), "i1286 cli: streamClientEntityMirror skips when server != null");
                pubF.setBoolean(adapter, true);
                check(adapter.clearClientPassengerLinks(true), "i1286 cli: server!=null clear resets flag");
                checkEq(-1, ring.tryPop(popped), "i1286 cli: server!=null clear does not clobber server mirror");
                setField(adapter, Mc264Adapter.class, "server", null);

                // 8. leaveRemoteServer (disconnect path) clears flag, zeros buffer, wipes ring, and clears world_dir.
                Path remoteDir = tmp.resolve("remote-world");
                Files.createDirectories(remoteDir);
                rt.onWorldLoad(remoteDir);
                setField(adapter, Mc264Adapter.class, "activeRemoteServerDir", remoteDir);
                ((long[]) cliBufF.get(adapter))[0] = boatLive;
                pubF.setBoolean(adapter, true);
                check(adapter.publishPassengerLinks(List.of(srvBoat), true, batchBuf, 12),
                    "i1286 cli: queue pending passenger frame before disconnect");
                Method leaveRemote = Mc264Adapter.class.getDeclaredMethod("leaveRemoteServer");
                leaveRemote.setAccessible(true);
                leaveRemote.invoke(adapter);
                check(!pubF.getBoolean(adapter), "i1286 cli: leaveRemoteServer clears flag");
                checkEq(0L, ((long[]) cliBufF.get(adapter))[0], "i1286 cli: leaveRemoteServer zeros buffer");
                checkEq(-1, ring.tryPop(popped), "i1286 cli: leaveRemoteServer drains entity mirror ring");
                check(be.configEvents.contains("world_dir="), "i1286 cli: leaveRemoteServer clears native world_dir");

                // 9. uninstall() clears flag, zeros buffer, and queues BEGIN_TICK_CLEAR on a remote client.
                setField(adapter, Mc264Adapter.class, "client", null);
                ((long[]) cliBufF.get(adapter))[0] = boatLive;
                pubF.setBoolean(adapter, true);
                adapter.uninstall();
                check(!pubF.getBoolean(adapter), "i1286 cli: uninstall clears flag");
                checkEq(0L, ((long[]) cliBufF.get(adapter))[0], "i1286 cli: uninstall zeros buffer");
                got = ring.tryPop(popped);
                checkEq(16, got, "i1286 cli: uninstall queues 16B clear frame");
                bb = ByteBuffer.wrap(popped, 0, got).order(ByteOrder.LITTLE_ENDIAN);
                checkEq(MEM1_FLAG_BEGIN_TICK_CLEAR, bb.getShort(4) & 0xFFFF,
                    "i1286 cli: uninstall clear frame has BEGIN_TICK_CLEAR");
            } finally {
                rt.shutdown();
                deleteTree(tmp);
            }
        }
    }
}
