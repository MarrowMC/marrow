package com.marrow.mc264;

import com.marrow.hostcore.HostAbi;
import com.marrow.hostcore.HostCallCodec;
import com.marrow.hostcore.HostCoreRuntime;
import com.marrow.hostcore.Mc264LightAccelHooks.CowStateHolder;
import com.marrow.hostcore.Mc264LightAccelHooks.LightEngineBridge;
import com.marrow.hostcore.Mc264LightAccelHooks.LightStorageBridge;
import com.marrow.hostcore.Mc264LightAccelHooks.LightStateHolder;
import com.marrow.hostcore.NativeBackend;
import com.marrow.hostcore.PerfAccelConfig;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Properties;
import java.util.TreeSet;
import java.util.function.BiConsumer;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import com.marrow.hostcore.Mc264WorldgenAccelHooks.PackBridge;
import net.minecraft.util.BitStorage;
import net.minecraft.util.SimpleBitStorage;
import net.minecraft.world.level.chunk.PalettedContainer;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.IntSupplier;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.IdMap;
import net.minecraft.core.MappedRegistry;
import net.minecraft.core.SectionPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.BlockLightEngine;
import net.minecraft.world.level.lighting.DataLayerStorageMap;
import net.minecraft.world.level.lighting.LayerLightSectionStorage;
import net.minecraft.world.level.lighting.LightEngine;
import net.minecraft.world.level.lighting.SkyLightEngine;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.server.Bootstrap;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.ChunkTaskDispatcher;
import net.minecraft.server.level.ThreadedLevelLightEngine;
import net.minecraft.util.thread.ConsecutiveExecutor;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LevelHeightAccessor;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.SlabBlock;
import net.minecraft.world.level.block.StairBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.Half;
import net.minecraft.world.level.block.state.properties.SlabType;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import net.minecraft.world.level.chunk.PalettedContainerFactory;
import net.minecraft.world.level.chunk.ProtoChunk;
import net.minecraft.world.level.chunk.Strategy;
import net.minecraft.world.level.chunk.UpgradeData;
import net.minecraft.world.level.levelgen.blending.BlendingData;
import net.minecraft.world.level.lighting.ChunkSkyLightSources;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.FluidState;

/**
 * Verifies {@link LightAccelState} defaults/kill-switches on a compile-only classpath and,
 * when full Minecraft runtime dependencies are present, checks bit-exact parity of
 * {@link LightAccelRuntime#findLowestSourceBelow} (toggling {@code lightAccel = false} when
 * calling vanilla so {@code -javaagent} runs never compare the hook against itself) and, when
 * {@code HostCoreAgent} is attached, {@link ThreadedLevelLightEngine} coalescing, barriers,
 * ordering, and {@code close()} cleanup against a vanilla {@link LevelLightEngine}.
 */
public final class LightAccelParityTest {
    private static int checks;

    private LightAccelParityTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static boolean hasBootstrapRuntimeDeps() {
        ClassLoader cl = LightAccelParityTest.class.getClassLoader();
        return cl.getResource("org/slf4j/LoggerFactory.class") != null
            && cl.getResource("com/mojang/logging/LogUtils.class") != null;
    }

    private static long packSecPos(int cx, int sy, int cz) {
        return (((long) cx & 0x3FFFFFL) << 42) | ((long) sy & 0xFFFFFL) | (((long) cz & 0x3FFFFFL) << 20);
    }

    private static void testCompileOnlyStateAndClassload() {
        if (!LightAccelState.FORCE) {
            check(!LightAccelState.lightAccel, "lightAccel defaults to false");
        }
        Set<String> disabled = LightAccelState.parseDisableSet("light_sky_height, LIGHT_THREADED , ");
        check(disabled.equals(Set.of("light_sky_height", "light_threaded")),
            "parseDisableSet normalizes tokens");
        check(LightAccelState.parseDisableSet("").isEmpty(), "empty disable set");
        check(LightAccelState.parseDisableSet(null).isEmpty(), "null disable set");
        check(LightAccelRuntime.MAX_COALESCED_PER_BATCH == 2048, "slice cap is 2048");
        check(LightAccelRuntime.MAX_PENDING_BLOCKS == 65_536, "pending cap is 65536");
        LightAccelState.resetStats();
        check(LightAccelState.statsSummary().contains("skyHeight("), "statsSummary includes skyHeight");
        check(LightAccelState.statsSummary().contains("threaded("), "statsSummary includes threaded");
        check(LightAccelState.statsSummary().contains("cow("), "statsSummary includes cow");
        check(LightAccelState.statsSummary().contains("bfs("), "statsSummary includes bfs");
        check(LightAccelState.parseDisableSet("light_cow, light_block_bfs, light_sky_bfs").equals(
            Set.of("light_cow", "light_block_bfs", "light_sky_bfs")), "parseDisableSet parses cow/bfs tokens");

        // Vessel master/parity bypass contract: lightAccel gates respect PerfAccelConfig.
        boolean origLightAccel = LightAccelState.lightAccel;
        try {
            LightAccelState.lightAccel = true;
            PerfAccelConfig.resetFromSystemProperties();
            check(LightAccelState.isActive(), "isActive true when lightAccel=true and Vessel not bypassed");

            Properties disabledMaster = new Properties();
            disabledMaster.setProperty("marrow.vessel.enabled", "false");
            PerfAccelConfig.resetFromSystemProperties();
            PerfAccelConfig.applyProperties(disabledMaster);
            check(!LightAccelState.isActive()
                && !LightAccelState.isSkyHeightEnabled()
                && !LightAccelState.isThreadedEnabled()
                && !LightAccelState.isCowEnabled()
                && !LightAccelState.isBlockBfsEnabled()
                && !LightAccelState.isSkyBfsEnabled(),
                "vessel.enabled=false bypasses all LightAccelState gates");

            Properties parityProfile = new Properties();
            parityProfile.setProperty("marrow.vessel.profile", "vanilla_parity");
            PerfAccelConfig.resetFromSystemProperties();
            PerfAccelConfig.applyProperties(parityProfile);
            check(!LightAccelState.isActive(), "vessel.profile=vanilla_parity bypasses LightAccelState");

            Properties offProfile = new Properties();
            offProfile.setProperty("marrow.vessel.profile", "off");
            PerfAccelConfig.resetFromSystemProperties();
            PerfAccelConfig.applyProperties(offProfile);
            check(!LightAccelState.isActive(), "vessel.profile=off bypasses LightAccelState");

            // Vessel #30: exact-parity LightAccel stays enabled in safe/balanced/max/low_memory,
            // bypasses on vessel.light_accel=false or light_accel.enabled=false (canonical wins),
            // and honors explicit -Dmarrow.accel.light=false opt-out.
            for (String prof : new String[] { "safe", "safe_mode", "balanced", "max", "max_fps", "low_memory", "full" }) {
                PerfAccelConfig.resetFromSystemProperties();
                PerfAccelConfig.applyConfig("vessel.profile", prof);
                check(!PerfAccelConfig.isVesselLightAccelDisabled(), "profile " + prof + " allows LightAccel");
                check(LightAccelState.isActive(), "profile " + prof + " keeps LightAccel active");
            }
            PerfAccelConfig.resetFromSystemProperties();
            PerfAccelConfig.applyConfig("light_accel.enabled", "false");
            check(!LightAccelState.isActive(), "light_accel.enabled=false bypasses LightAccelState");
            PerfAccelConfig.applyConfig("vessel.light_accel", "true");
            check(LightAccelState.isActive(), "canonical vessel.light_accel=true overrides light_accel.enabled=false");
            PerfAccelConfig.applyConfig("vessel.light_accel", "false");
            check(!LightAccelState.isActive(), "vessel.light_accel=false bypasses LightAccelState");

            PerfAccelConfig.resetFromSystemProperties();
            LightAccelState.syncFromVessel(true);
            check(LightAccelState.lightAccel == !LightAccelState.EXPLICIT_OFF, "syncFromVessel(true) enables unless EXPLICIT_OFF");
            LightAccelState.syncFromVessel(false);
            check(LightAccelState.lightAccel == LightAccelState.FORCE, "syncFromVessel(false) restores FORCE");

            check(PerfAccelConfig.isExplicitlyFalse("false")
                && PerfAccelConfig.isExplicitlyFalse(" FALSE ")
                && PerfAccelConfig.isExplicitlyFalse("0")
                && PerfAccelConfig.isExplicitlyFalse("off")
                && !PerfAccelConfig.isExplicitlyFalse(null)
                && !PerfAccelConfig.isExplicitlyFalse("")
                && !PerfAccelConfig.isExplicitlyFalse("true"), "isExplicitlyFalse contract");
            check(!PerfAccelConfig.resolveHostAccelGate("false", true, true), "explicit false beats force and Vessel");
            check(!PerfAccelConfig.resolveHostAccelGate(null, false, false), "bare Marrow defaults off");
            check(PerfAccelConfig.resolveHostAccelGate(null, false, true), "local Vessel auto-enables");
            check(PerfAccelConfig.resolveHostAccelGate("true", false, false), "explicit true enables on bare Marrow");
            check(PerfAccelConfig.resolveHostAccelGate(null, true, false), "force enables on bare Marrow");
        } finally {
            PerfAccelConfig.resetFromSystemProperties();
            LightAccelState.lightAccel = origLightAccel;
        }

        // Compile-only CowBuckets 64-bucket persistent COW isolation and clean-snapshot reuse.
        LightAccelRuntime.CowBuckets live = new LightAccelRuntime.CowBuckets();
        long k1 = packSecPos(3, 4, -2);
        long k2 = packSecPos(3, 5, -2);
        long k3 = packSecPos(-7, 2, 11);
        check(LightAccelRuntime.CowBuckets.bucketOf(k1) == LightAccelRuntime.CowBuckets.bucketOf(k2),
            "vertical sections in same column share bucket");
        DataLayer d1 = new DataLayer(5);
        DataLayer d2 = new DataLayer(9);
        DataLayer d3 = new DataLayer(12);
        live.put(k1, d1);
        live.put(k2, d2);
        live.put(k3, d3);
        LightAccelRuntime.CowBuckets snap1 = live.snapshot();
        check(snap1.get(k1) == d1 && snap1.get(k2) == d2 && snap1.get(k3) == d3, "snap1 sees all entries");
        check(live.snapshot().buckets == snap1.buckets, "clean snapshot reuses bucket array zero-copy");
        DataLayer d1Copy = live.copyDataLayer(k1);
        d1Copy.set(0, 0, 0, 15);
        check(snap1.get(k1).get(0, 0, 0) == 5 && live.get(k1).get(0, 0, 0) == 15, "copyDataLayer isolates snap1");
        LightAccelRuntime.CowBuckets snap2 = live.snapshot();
        int bk1 = LightAccelRuntime.CowBuckets.bucketOf(k1);
        int bk3 = LightAccelRuntime.CowBuckets.bucketOf(k3);
        if (bk1 != bk3) {
            check(snap2.buckets[bk3] == snap1.buckets[bk3], "untouched bucket shared");
            check(snap2.buckets[bk1] != snap1.buckets[bk1], "dirty bucket cloned");
        }
        check(live.remove(k3) == d3 && !live.contains(k3) && snap2.get(k3) == d3, "remove isolates snap2");

        // #2943: Removing a missing section from a populated bucket does not dirty the bucket,
        // preserves preexisting dirty bits, and still marks dirty when removing a null-valued key.
        LightAccelRuntime.CowBuckets snap3 = live.snapshot();
        long absentInK1 = packSecPos(3, 19, -2);
        check(live.remove(absentInK1) == null, "remove missing key returns null");
        check(live.snapshot().buckets == snap3.buckets, "remove missing key reuses previous snapshot buckets");
        live.put(absentInK1, null);
        LightAccelRuntime.CowBuckets snapNull = live.snapshot();
        check(snapNull.contains(absentInK1), "null-valued entry present in snapshot");
        check(live.remove(absentInK1) == null && !live.contains(absentInK1), "remove null-valued entry clears key");
        LightAccelRuntime.CowBuckets snapAfterNull = live.snapshot();
        check(snapAfterNull.buckets != snapNull.buckets && !snapAfterNull.contains(absentInK1)
            && snapNull.contains(absentInK1), "remove null-valued entry dirties bucket and isolates old snapshot");
        live.put(k2, d1);
        check(live.remove(absentInK1) == null, "missing remove after put returns null");
        LightAccelRuntime.CowBuckets snapDirty = live.snapshot();
        check(snapDirty.get(k2) == d1 && snapAfterNull.get(k2) == d2,
            "missing remove preserves preexisting dirty bit");

        // #2928: CowBuckets.bucketOf spreads rows, columns, (x, x) diagonals, 8x8 squares, and
        // 32-chunk-strided diagonals across all 64 buckets while keeping every Y in a column together.
        long rowMask = 0L, colMask = 0L, diagMask = 0L, sq8Mask = 0L, str32Mask = 0L;
        for (int i = 0; i < 64; i++) {
            rowMask |= 1L << LightAccelRuntime.CowBuckets.bucketOf(packSecPos(i, 0, 0));
            colMask |= 1L << LightAccelRuntime.CowBuckets.bucketOf(packSecPos(0, 0, i));
            diagMask |= 1L << LightAccelRuntime.CowBuckets.bucketOf(packSecPos(i, 0, i));
            sq8Mask |= 1L << LightAccelRuntime.CowBuckets.bucketOf(packSecPos(i & 7, 0, i >>> 3));
            str32Mask |= 1L << LightAccelRuntime.CowBuckets.bucketOf(packSecPos(i * 32, 0, i * 32));
        }
        check(rowMask == -1L && colMask == -1L && diagMask == -1L && sq8Mask == -1L && str32Mask == -1L,
            "bucketOf hits all 64 buckets for row, col, diagonal, 8x8 square, and stride-32 diagonal");
        int negColBucket = LightAccelRuntime.CowBuckets.bucketOf(packSecPos(-12345, -4, 6789));
        check(negColBucket >= 0 && negColBucket < 64
            && negColBucket == LightAccelRuntime.CowBuckets.bucketOf(packSecPos(-12345, 19, 6789)),
            "bucketOf stays in 0..63 and ignores Y for negative/large coords");

        // Compile-only ChunkBucket dedup, negative/extreme Y round-trip, linear->bitset promotion,
        // multi-section extraSecBits, pool recycling, and post-flush byChunk re-seeding (A -> B -> flush -> A -> B -> A).
        LightAccelRuntime.ThreadedState st = new LightAccelRuntime.ThreadedState();
        LightAccelRuntime.ChunkBucket b = st.borrowBucket(-3, 5, 0L);
        int[] testYs = { -2048, -64, -1, 0, 15, 16, 64, 319, 2047 };
        for (int i = 0; i < testYs.length; i++) {
            int y = testYs[i];
            int lx = i & 15;
            int lz = (i * 3) & 15;
            int lk = ((y & 0xFFF) << 8) | (lz << 4) | lx;
            int secIdx = ((y & 15) << 8) | (lz << 4) | lx;
            check(b.add(lk, y >> 4, secIdx, st), "linear add unique y=" + y);
            check(!b.add(lk, y >> 4, secIdx, st), "linear dedup duplicate y=" + y);
        }
        check(b.firstSecBits == null, "stays in linear mode below 16 entries");
        for (int i = 0; i < 40; i++) {
            int y = (i % 2 == 0) ? (-64 + (i % 16)) : (304 + (i % 16));
            int lx = (i + 1) & 15;
            int lz = (i * 5) & 15;
            int lk = ((y & 0xFFF) << 8) | (lz << 4) | lx;
            int secIdx = ((y & 15) << 8) | (lz << 4) | lx;
            b.add(lk, y >> 4, secIdx, st);
            check(!b.add(lk, y >> 4, secIdx, st), "bitset dedup duplicate i=" + i);
        }
        check(b.firstSecBits != null && b.extraSecBits != null, "promoted to multi-section bitsets");
        LightAccelRuntime.FlushedChunk fc = b.detachAndRecycleBitsets(st);
        check(fc.cx == -3 && fc.cz == 5 && fc.size >= testYs.length, "detached FlushedChunk preserves coords/size");
        for (int i = 0; i < testYs.length; i++) {
            int k = fc.keys[i];
            check(((k << 12) >> 20) == testYs[i], "sign-extended Y round-trip for y=" + testYs[i]);
            check((k & 15) == (i & 15), "lx round-trip");
            check(((k >>> 4) & 15) == ((i * 3) & 15), "lz round-trip");
        }
        check(st.bitsetPoolSize > 0, "recycled bitsets into pool on detach");
        st.returnBucket(b);
        check(st.bucketPoolSize == 1, "recycled bucket into pool");

        // #2929: Pooled ChunkBucket reuses its bounded scratch key array (<= 4096) without
        // aliasing or overwriting an earlier detached FlushedChunk, and drops > 4096 arrays.
        LightAccelRuntime.ChunkBucket rb1 = st.borrowBucket(0, 0, 1L);
        for (int i = 0; i < 300; i++) {
            check(rb1.add(i, 0, i, st), "rb1 add " + i);
        }
        int[] scratchRef = rb1.keys;
        LightAccelRuntime.FlushedChunk rfc1 = rb1.detachAndRecycleBitsets(st);
        check(rfc1.size == 300 && rfc1.keys.length == 300 && rfc1.keys != scratchRef,
            "detached keys are exact-sized and independent of scratch");
        st.returnBucket(rb1);
        LightAccelRuntime.ChunkBucket rb2 = st.borrowBucket(0, 0, 2L);
        check(rb2 == rb1 && rb2.keys == scratchRef, "reused bucket keeps bounded scratch keys");
        for (int i = 0; i < 5; i++) {
            int lk = 1000 + i;
            check(rb2.add(lk, 0, lk, st), "rb2 add " + i);
        }
        LightAccelRuntime.FlushedChunk rfc2 = rb2.detachAndRecycleBitsets(st);
        check(rfc2.size == 5 && rfc2.keys.length == 5 && rfc1.keys[0] == 0 && rfc1.keys[4] == 4,
            "subsequent borrow does not overwrite earlier detached keys");
        st.returnBucket(rb2);
        LightAccelRuntime.ChunkBucket rb3 = st.borrowBucket(0, 0, 3L);
        for (int i = 0; i < LightAccelRuntime.MAX_RETAINED_BUCKET_KEYS + 1; i++) {
            int sy = i >>> 12;
            int idx = i & 4095;
            int y = (sy << 4) | (idx >>> 8);
            int lk = ((y & 0xFFF) << 8) | (idx & 0xFF);
            check(rb3.add(lk, sy, idx, st), "rb3 add " + i);
        }
        int[] hugeRef = rb3.keys;
        LightAccelRuntime.FlushedChunk rfc3 = rb3.detachAndRecycleBitsets(st);
        check(rfc3.keys == hugeRef && rb3.keys == null, "oversized bucket keys handed off and not retained");
        st.returnBucket(rb3);

        // #3260: Two-section edits (including negative Y boundary -1/0) stay in the two inline
        // slots without allocating extraSecBits; 3..18-section maps are cleared and reused;
        // > 16 extra sections drop the map on detach.
        LightAccelRuntime.ThreadedState spanSt = new LightAccelRuntime.ThreadedState();
        LightAccelRuntime.ChunkBucket sb = spanSt.borrowBucket(0, 0, 10L);
        for (int i = 0; i < 32; i++) {
            int y = (i & 1) == 0 ? -1 : 0;
            int lx = (i >>> 1) & 15;
            int lk = ((y & 0xFFF) << 8) | lx;
            int idx = ((y & 15) << 8) | lx;
            check(sb.add(lk, y >> 4, idx, spanSt), "2-sec add " + i);
            check(!sb.add(lk, y >> 4, idx, spanSt), "2-sec dup " + i);
        }
        check(sb.firstSecBits != null && sb.secondSecBits != null && sb.extraSecBits == null,
            "2-section edit uses inline slots with null extraSecBits");
        LightAccelRuntime.FlushedChunk sfc = sb.detachAndRecycleBitsets(spanSt);
        check(sfc.size == 32 && sb.firstSecBits == null && sb.secondSecBits == null
            && spanSt.bitsetPoolSize == 2, "2-section detach recycles both inline bitsets");
        spanSt.returnBucket(sb);
        // 4 sections allocates extraSecBits once and reuses it (cleared) on the next borrow.
        LightAccelRuntime.ChunkBucket sb4 = spanSt.borrowBucket(0, 0, 11L);
        for (int i = 0; i < 20; i++) {
            int y = (i & 3) * 16;
            int xz = i & 0xFF;
            int lk = ((y & 0xFFF) << 8) | xz;
            check(sb4.add(lk, y >> 4, xz, spanSt), "4-sec add " + i);
        }
        Object mapRef = sb4.extraSecBits;
        check(mapRef != null, "4-section edit populates extraSecBits");
        sb4.detachAndRecycleBitsets(spanSt);
        check(sb4.extraSecBits == mapRef && sb4.extraSecBits.isEmpty(), "small extraSecBits cleared and retained");
        // > MAX_RETAINED_EXTRA_SECS extra sections (2 inline + 17 extra = 19) drops the map.
        sb4.init(0, 0, 12L);
        for (int sy = 0; sy < LightAccelRuntime.MAX_RETAINED_EXTRA_SECS + 3; sy++) {
            int y = sy * 16;
            int lk = ((y & 0xFFF) << 8);
            check(sb4.add(lk, sy, 0, spanSt), "19-sec add " + sy);
        }
        sb4.detachAndRecycleBitsets(spanSt);
        check(sb4.extraSecBits == null, "oversized extraSecBits dropped on detach");

        // Ring-buffer wraparound growth and MAX_RETAINED_QUEUE_CAP retention eviction (works on compile-only CP).
        LightAccelRuntime.EngineScratch ringSc = new LightAccelRuntime.EngineScratch();
        for (int i = 0; i < 600; i++) {
            ringSc.pushDec(i, i * 3L);
            ringSc.pushInc(i + 10_000L, i * 5L);
        }
        // Advance head past halfway so subsequent pushes wrap around the 2048-long buffer before growing.
        for (int i = 0; i < 600; i++) {
            int dh = ringSc.decH & ringSc.decMask;
            int ih = ringSc.incH & ringSc.incMask;
            check(ringSc.decQ[dh] == i && ringSc.decQ[dh + 1] == i * 3L, "ring dec initial order " + i);
            check(ringSc.incQ[ih] == i + 10_000L && ringSc.incQ[ih + 1] == i * 5L, "ring inc initial order " + i);
            ringSc.decH += 2;
            ringSc.incH += 2;
        }
        for (int i = 0; i < 1500; i++) {
            ringSc.pushDec(20_000L + i, i * 7L);
            ringSc.pushInc(30_000L + i, i * 11L);
        }
        check(ringSc.decQ.length == 4096 && ringSc.incQ.length == 4096, "ring buffers grew cleanly on wraparound");
        for (int i = 0; i < 1500; i++) {
            int dh = ringSc.decH & ringSc.decMask;
            int ih = ringSc.incH & ringSc.incMask;
            check(ringSc.decQ[dh] == 20_000L + i && ringSc.decQ[dh + 1] == i * 7L, "ring dec post-wrap order " + i);
            check(ringSc.incQ[ih] == 30_000L + i && ringSc.incQ[ih + 1] == i * 11L, "ring inc post-wrap order " + i);
            ringSc.decH += 2;
            ringSc.incH += 2;
        }
        check(ringSc.decH == ringSc.decT && ringSc.incH == ringSc.incT, "ring buffers drained empty");
        ringSc.decQ = new long[1_048_576];
        ringSc.incQ = new long[1_048_576];
        ringSc.clearCaches();
        check(ringSc.decQ.length == 0 && ringSc.incQ.length == 0, "oversized ring buffers dropped in clearCaches");

        // #2927: 262,145-pair burst keeps the 1,048,576-long ring warm across consecutive bursts,
        // preserves FIFO order, drops back to 0 after OVERSIZE_GRACE_PASSES cold passes, and drops
        // arrays above MAX_WARM_QUEUE_CAP (2,097,152 longs) immediately.
        LightAccelRuntime.EngineScratch burstSc = new LightAccelRuntime.EngineScratch();
        for (int i = 0; i < 262_145; i++) {
            burstSc.pushInc(i, ~((long) i));
            burstSc.pushDec(i, i + 1L);
        }
        long[] warmInc = burstSc.incQ;
        long[] warmDec = burstSc.decQ;
        check(warmInc.length == 1_048_576 && warmDec.length == 1_048_576, "burst grew to 1,048,576 longs");
        check(burstSc.incQ[0] == 0L && burstSc.incQ[262_144 * 2] == 262_144L
            && burstSc.incQ[262_144 * 2 + 1] == ~262_144L, "burst inc FIFO endpoints preserved");
        burstSc.clearCaches();
        check(burstSc.incQ == warmInc && burstSc.decQ == warmDec, "warm 1M ring retained after oversized burst");
        for (int i = 0; i < 262_145; i++) {
            burstSc.pushInc(i, i);
        }
        check(burstSc.incQ == warmInc, "second consecutive burst reuses warm inc ring");
        burstSc.clearCaches();
        for (int cold = 1; cold < LightAccelRuntime.EngineScratch.OVERSIZE_GRACE_PASSES; cold++) {
            burstSc.pushInc(1L, 2L);
            burstSc.clearCaches();
            check(burstSc.incQ == warmInc, "warm inc ring kept during grace pass " + cold);
        }
        burstSc.clearCaches();
        check(burstSc.incQ.length == 0 && burstSc.decQ.length == 0, "warm rings evicted after cold grace window");
        burstSc.ensureEmptyIncCap(1_048_578);
        check(burstSc.incQ.length == 2_097_152, "huge burst allocates 2M ring");
        burstSc.clearCaches();
        check(burstSc.incQ.length == 0, "ring above MAX_WARM_QUEUE_CAP evicted immediately");

        // #3098: drainIntoInc preserves FIFO order across wraparound, empty and non-empty
        // destinations, small (1-pair and sub-quarter) batches, retains capacity <= 65,536,
        // and trims exceptional spikes above MAX_RETAINED_FIFO_CAP.
        LongArrayFIFOQueue vanFifo = new LongArrayFIFOQueue(256);
        for (int i = 0; i < 100; i++) { vanFifo.enqueue(i); vanFifo.dequeueLong(); }
        for (int i = 0; i < 100; i++) { vanFifo.enqueue(1000L + i); vanFifo.enqueue(-(1000L + i)); }
        int capBefore = vanFifo.capacity();
        LightAccelRuntime.EngineScratch drainSc = new LightAccelRuntime.EngineScratch();
        drainSc.drainIntoInc(vanFifo);
        check(vanFifo.isEmpty() && vanFifo.capacity() == capBefore, "drainIntoInc retains warm FIFO capacity");
        check(drainSc.incT - drainSc.incH == 200, "drainIntoInc empty dest count");
        for (int i = 0; i < 100; i++) {
            check(drainSc.incQ[i * 2] == 1000L + i && drainSc.incQ[i * 2 + 1] == -(1000L + i),
                "drainIntoInc wrapped FIFO order " + i);
        }
        // Non-empty destination: rotate path (100 pairs), 1-pair path, and sub-quarter path (4 pairs).
        for (int i = 0; i < 100; i++) { vanFifo.enqueue(2000L + i); vanFifo.enqueue(i); }
        drainSc.drainIntoInc(vanFifo);
        vanFifo.enqueue(3000L); vanFifo.enqueue(3001L);
        drainSc.drainIntoInc(vanFifo);
        for (int i = 0; i < 4; i++) { vanFifo.enqueue(4000L + i); vanFifo.enqueue(i); }
        drainSc.drainIntoInc(vanFifo);
        check(vanFifo.isEmpty() && vanFifo.capacity() == capBefore, "sub-quarter and 1-pair drains keep capacity");
        check(drainSc.incT - drainSc.incH == 410, "non-empty dest total count");
        check(drainSc.incQ[200] == 2000L && drainSc.incQ[398] == 2099L
            && drainSc.incQ[400] == 3000L && drainSc.incQ[401] == 3001L
            && drainSc.incQ[402] == 4000L && drainSc.incQ[408] == 4003L, "non-empty dest FIFO order");
        // Exceptional spike above MAX_RETAINED_FIFO_CAP is trimmed once drained.
        LongArrayFIFOQueue hugeFifo = new LongArrayFIFOQueue(LightAccelRuntime.EngineScratch.MAX_RETAINED_FIFO_CAP + 16);
        hugeFifo.enqueue(7L); hugeFifo.enqueue(8L);
        drainSc.clearCaches();
        drainSc.drainIntoInc(hugeFifo);
        check(hugeFifo.isEmpty() && hugeFifo.capacity() <= 4, "oversized vanilla FIFO trimmed after drain");
        // #3098 follow-up: after a 4,096-pair spike, FIFO_LOW_OCC_GRACE consecutive small drains
        // right-size the vanilla FIFO to vsz + 1 so subsequent drains stay on the 0-byte rotate path.
        for (int smallPairs : new int[] { 2, 64, 1280 }) {
            LongArrayFIFOQueue spFifo = new LongArrayFIFOQueue();
            LightAccelRuntime.EngineScratch spSc = new LightAccelRuntime.EngineScratch();
            for (int j = 0; j < 4096; j++) { spFifo.enqueue(j); spFifo.enqueue(~((long) j)); }
            spSc.drainIntoInc(spFifo);
            int spikeCap = spFifo.capacity();
            spSc.clearCaches();
            for (int r = 1; r <= LightAccelRuntime.EngineScratch.FIFO_LOW_OCC_GRACE + 2; r++) {
                for (int j = 0; j < smallPairs; j++) { spFifo.enqueue(j); spFifo.enqueue(~((long) j)); }
                spSc.drainIntoInc(spFifo);
                check(spFifo.isEmpty() && spSc.incT == smallPairs * 2, "post-spike drain count " + smallPairs);
                check(spSc.incQ[0] == 0L && spSc.incQ[smallPairs * 2 - 1] == ~((long) (smallPairs - 1)),
                    "post-spike FIFO order " + smallPairs);
                if (r < LightAccelRuntime.EngineScratch.FIFO_LOW_OCC_GRACE) {
                    check(spFifo.capacity() == spikeCap, "post-spike keeps warm cap during grace " + r);
                } else {
                    check(spFifo.capacity() == smallPairs * 2 + 1,
                        "post-spike right-sized to vsz+1 for pairs=" + smallPairs + " got " + spFifo.capacity());
                }
                spSc.clearCaches();
            }
        }

        // #3099: clearAndTrimNodes keeps dense (<= 16,384) node-set capacity warm across
        // NODE_SET_GRACE_PASSES sparse passes, trims back to 512 once cold, and trims spikes
        // above NODE_SET_MAX_WARM immediately.
        LightAccelRuntime.EngineScratch nodeSc = new LightAccelRuntime.EngineScratch();
        final class ProbedNodeSet extends LongOpenHashSet {
            private static final long serialVersionUID = 1L;
            int tableSize() { return this.n; }
        }
        ProbedNodeSet nodeSet = new ProbedNodeSet();
        for (int i = 0; i < 4096; i++) nodeSet.add(i + 1L);
        int warmLen = nodeSet.tableSize();
        nodeSc.clearAndTrimNodes(nodeSet);
        check(nodeSet.isEmpty() && nodeSet.tableSize() == warmLen,
            "dense 4096 node set retains capacity after pass");
        for (int cold = 1; cold < LightAccelRuntime.EngineScratch.NODE_SET_GRACE_PASSES; cold++) {
            nodeSet.add(cold);
            nodeSc.clearAndTrimNodes(nodeSet);
            check(nodeSet.tableSize() == warmLen,
                "node set stays warm during grace pass " + cold);
        }
        nodeSet.add(99L);
        nodeSc.clearAndTrimNodes(nodeSet);
        int trimmedLen = nodeSet.tableSize();
        check(trimmedLen < warmLen && trimmedLen <= 1024,
            "node set trims back to 512 expected keys after cold grace window");
        for (int i = 0; i < LightAccelRuntime.EngineScratch.NODE_SET_MAX_WARM + 1; i++) {
            nodeSet.add(i + 1L);
        }
        nodeSc.clearAndTrimNodes(nodeSet);
        check(nodeSet.tableSize() == trimmedLen,
            "node set above NODE_SET_MAX_WARM trims immediately");

        // #3355: clearAndTrimSkyCols keeps 257..4,096-column dedup capacity warm across
        // SKY_COL_GRACE_PASSES sparse passes (0 repeat rehashes), trims back to 256 once cold,
        // and trims spikes above SKY_COL_MAX_WARM immediately.
        final class ProbedColSet extends LongOpenHashSet {
            private static final long serialVersionUID = 1L;
            int rehashes;
            ProbedColSet() { super(64, 0.5f); }
            @Override protected void rehash(int newN) { rehashes++; super.rehash(newN); }
            int tableSize() { return this.n; }
        }
        ProbedColSet colSet = new ProbedColSet();
        for (int i = 0; i < 257; i++) colSet.add(i + 1L);
        int warmColLen = colSet.tableSize();
        colSet.rehashes = 0;
        nodeSc.clearAndTrimSkyCols(colSet);
        for (int i = 0; i < 257; i++) colSet.add(i + 1L);
        nodeSc.clearAndTrimSkyCols(colSet);
        check(colSet.isEmpty() && colSet.rehashes == 0 && colSet.tableSize() == warmColLen,
            "257-column sky dedup set retains capacity with 0 repeat rehashes");
        for (int cold = 1; cold < LightAccelRuntime.EngineScratch.SKY_COL_GRACE_PASSES; cold++) {
            colSet.add(cold);
            nodeSc.clearAndTrimSkyCols(colSet);
            check(colSet.tableSize() == warmColLen, "sky col set stays warm on grace pass " + cold);
        }
        colSet.add(77L);
        nodeSc.clearAndTrimSkyCols(colSet);
        int trimmedColLen = colSet.tableSize();
        check(trimmedColLen == 512, "sky col set trims back to 512 slots (256 @ 0.5f) once cold, got " + trimmedColLen);
        for (int i = 0; i < LightAccelRuntime.EngineScratch.SKY_COL_MAX_WARM + 1; i++) colSet.add(i + 1L);
        nodeSc.clearAndTrimSkyCols(colSet);
        check(colSet.tableSize() == 512, "sky col set above SKY_COL_MAX_WARM trims immediately");

        // #2942: secSlot stays conflict-free across an entire 256-section vertical column,
        // any unaligned 8x8x8 cube, and a 4x32x4 tall neighborhood.
        boolean[] seen = new boolean[LightAccelRuntime.EngineScratch.SEC_CACHE_SIZE];
        for (int sy = -128; sy < 128; sy++) {
            int slot = LightAccelRuntime.EngineScratch.secSlot(0, sy, 0);
            check(!seen[slot], "secSlot vertical column unique sy=" + sy);
            seen[slot] = true;
        }
        java.util.Arrays.fill(seen, false);
        for (int sx = -3; sx < 5; sx++) {
            for (int sy = 5; sy < 13; sy++) {
                for (int sz = 2; sz < 10; sz++) {
                    int slot = LightAccelRuntime.EngineScratch.secSlot(sx, sy, sz);
                    check(!seen[slot], "secSlot 8x8x8 cube unique");
                    seen[slot] = true;
                }
            }
        }
        java.util.Arrays.fill(seen, false);
        for (int sx = 0; sx < 4; sx++) {
            for (int sy = -4; sy < 28; sy++) {
                for (int sz = 0; sz < 4; sz++) {
                    int slot = LightAccelRuntime.EngineScratch.secSlot(sx, sy, sz);
                    check(!seen[slot], "secSlot 4x32x4 box unique");
                    seen[slot] = true;
                }
            }
        }

        // Regression: after clearing a non-null byChunk map, A -> B -> A must reuse A's bucket (no duplicate).
        LightAccelRuntime.ChunkBucket a1 = st.getOrCreateBucket(1, 2, 101L);
        LightAccelRuntime.ChunkBucket b1 = st.getOrCreateBucket(3, 4, 202L);
        check(a1 != b1 && st.activeCount == 2 && st.byChunk != null, "first multi-chunk wave populates byChunk");
        st.active[0] = null;
        st.active[1] = null;
        st.activeCount = 0;
        st.lastBucket = null;
        st.lastChunkKey = Long.MIN_VALUE;
        st.byChunk.clear();
        LightAccelRuntime.ChunkBucket a2 = st.getOrCreateBucket(1, 2, 101L);
        LightAccelRuntime.ChunkBucket b2 = st.getOrCreateBucket(3, 4, 202L);
        LightAccelRuntime.ChunkBucket a2Again = st.getOrCreateBucket(1, 2, 101L);
        check(a2 != b2 && a2Again == a2 && st.activeCount == 2, "post-flush A -> B -> A reuses active[0] bucket");
    }

    private static final class BootstrapRunner {
        private static final int MIN_Y = -64;
        private static final int HEIGHT = 384;

        private static final LevelHeightAccessor OVERWORLD_HEIGHT = new LevelHeightAccessor() {
            @Override public int getHeight() { return HEIGHT; }
            @Override public int getMinY() { return MIN_Y; }
        };

        static boolean run() throws Throwable {
            SharedConstants.tryDetectVersion();
            Bootstrap.bootStrap();

            MethodHandles.Lookup l =
                MethodHandles.privateLookupIn(ChunkSkyLightSources.class, MethodHandles.lookup());
            MethodHandle vanillaFindLowest = l.findVirtual(
                ChunkSkyLightSources.class,
                "findLowestSourceBelow",
                MethodType.methodType(int.class, BlockGetter.class, BlockPos.class, BlockState.class)
            );

            PalettedContainerFactory factory = createMinimalFactory();
            ProtoChunk chunk = new ProtoChunk(
                new ChunkPos(0, 0), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, (BlendingData) null);

            BlockState air = Blocks.AIR.defaultBlockState();
            BlockState caveAir = Blocks.CAVE_AIR.defaultBlockState();
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState glass = Blocks.GLASS.defaultBlockState();
            BlockState water = Blocks.WATER.defaultBlockState();
            BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState();
            BlockState topSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
            BlockState botSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
            BlockState topStair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.TOP);
            BlockState botStair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.BOTTOM);
            BlockState[] palette = {
                air, air, air, air, air, stone, glass, water, leaves, topSlab, botSlab, topStair, botStair
            };

            Random rng = new Random(0x5EED_2641L);
            LevelChunkSection[] sections = chunk.getSections();
            for (int x = 0; x < 16; x++) {
                for (int z = 0; z < 16; z++) {
                    if (x == 0 && z == 0) {
                        // All-air column with CAVE_AIR inside the [128, 240) air-only band.
                        setBlock(chunk, sections, x, 160, z, caveAir);
                        continue;
                    }
                    if (x == 1 && z == 0) {
                        setBlock(chunk, sections, x, 250, z, stone);
                        setBlock(chunk, sections, x, -60, z, topSlab);
                        continue;
                    }
                    if (x == 2 && z == 0) {
                        setBlock(chunk, sections, x, 16, z, botSlab);
                        setBlock(chunk, sections, x, 15, z, topSlab);
                        continue;
                    }
                    if (x == 3 && z == 0) {
                        // Bottom slab directly above an empty air section (y=240 above [128,240)).
                        setBlock(chunk, sections, x, 240, z, botSlab);
                        continue;
                    }
                    if (x == 4 && z == 0) {
                        // Bottom slab at exact MIN_Y (-64), directly above minYMinus1 (-65).
                        setBlock(chunk, sections, x, MIN_Y, z, botSlab);
                        continue;
                    }
                    int sparseBands = 1 + rng.nextInt(4);
                    for (int b = 0; b < sparseBands; b++) {
                        int y = rng.nextBoolean() ? (MIN_Y + rng.nextInt(192)) : (240 + rng.nextInt(80));
                        BlockState st = palette[rng.nextInt(palette.length)];
                        if (st != air) {
                            setBlock(chunk, sections, x, y, z, st);
                        }
                    }
                }
            }

            ChunkSkyLightSources sources = new ChunkSkyLightSources(OVERWORLD_HEIGHT);
            sources.fillFrom(chunk);
            int minYMinus1 = MIN_Y - 1;

            boolean prevEnabled = LightAccelState.lightAccel;
            try {
                testSkyFillFromParity(factory);
                testFaceOcclusionCacheParity();
                testBulkBlockBfsAndInteriorParity(factory);
                BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
                int[] probeYs = { 320, 319, 251, 240, 128, 65, 64, 17, 16, 0, -48, -63, -64 };
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        for (int y : probeYs) {
                            mp.set(x, y, z);
                            BlockState startState = chunk.getBlockState(mp);
                            // Disable hook so vanillaFindLowest always executes unmodified vanilla code.
                            LightAccelState.lightAccel = false;
                            int expected = (int) vanillaFindLowest.invokeExact(
                                sources, (BlockGetter) chunk, (BlockPos) mp, startState);
                            LightAccelState.lightAccel = true;
                            int actual = LightAccelRuntime.findLowestSourceBelow(
                                minYMinus1, chunk, mp, startState);
                            check(actual == expected,
                                "findLowestSourceBelow mismatch at (" + x + "," + y + "," + z
                                    + "): expected=" + expected + " actual=" + actual);
                        }
                    }
                }

                // Sentinel checks: disabled, null args, MIN_VALUE minY.
                LightAccelState.lightAccel = false;
                mp.set(0, 319, 0);
                check(LightAccelRuntime.findLowestSourceBelow(minYMinus1, chunk, mp, air) == Integer.MIN_VALUE,
                    "disabled hook returns MIN_VALUE");
                LightAccelState.lightAccel = true;
                check(LightAccelRuntime.findLowestSourceBelow(Integer.MIN_VALUE, chunk, mp, air) == Integer.MIN_VALUE,
                    "MIN_VALUE minY falls through");
                check(LightAccelRuntime.findLowestSourceBelow(minYMinus1, chunk, null, air) == Integer.MIN_VALUE,
                    "null startPos falls through");
                check(LightAccelRuntime.findLowestSourceBelow(minYMinus1, chunk, mp, null) == Integer.MIN_VALUE,
                    "null startState falls through");

                // #3957: blockCheckNodes skips PULL_LIGHT_IN_ENTRY only when em == 15 (and em >= old).
                {
                    BlockState airSt = Blocks.AIR.defaultBlockState();
                    BlockState bedSt = Blocks.BEDROCK.defaultBlockState();
                    BlockState l14 = Blocks.LIGHT.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.LightBlock.LEVEL, 14);
                    BlockState l15 = Blocks.LIGHT.defaultBlockState()
                        .setValue(net.minecraft.world.level.block.LightBlock.LEVEL, 15);
                    ProtoChunk pc = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                    var bGetter = new net.minecraft.world.level.chunk.LightChunkGetter() {
                        @Override public net.minecraft.world.level.chunk.LightChunk getChunkForLighting(int cx, int cz) {
                            return (cx == 0 && cz == 0) ? pc : null;
                        }
                        @Override public net.minecraft.world.level.BlockGetter getLevel() { return pc; }
                    };
                    var bSc = new LightAccelRuntime.EngineScratch();
                    var bCow = new LightAccelRuntime.CowBuckets();
                    var bChg = new LongOpenHashSet();
                    var bAff = new LongOpenHashSet();
                    var bCols = new LongOpenHashSet();
                    var bNodes = new LongOpenHashSet();
                    long sk0 = SectionPos.asLong(0, 0, 0);
                    bCols.add(SectionPos.getZeroNode(0, 0));
                    final class DummyMap extends DataLayerStorageMap<DummyMap> {
                        DummyMap() { super(new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>()); }
                        @Override public DummyMap copy() { return this; }
                    }
                    var bMap = new DummyMap();
                    // (a) em=15, old=14 at boundary (0,0,0): no pull, 1 emission inc.
                    pc.getSection(4).setBlockState(0, 0, 0, l15, false);
                    bCow.put(sk0, new DataLayer(14));
                    bNodes.add(BlockPos.asLong(0, 0, 0));
                    LightAccelRuntime.blockCheckNodes(bSc, bGetter, bMap, bCow, bChg, bAff, bCols, bNodes, airSt, bedSt);
                    check(bSc.decT == 0 && bSc.incT == 2, "i3957: em=15 old=14 skips pull");
                    bSc.incH = bSc.incT; bSc.decH = bSc.decT; bSc.clearCaches();
                    // (b) em=15, old=15 at interior (4,4,4): no pull, 1 emission inc.
                    pc.getSection(4).setBlockState(4, 4, 4, l15, false);
                    bCow.put(sk0, new DataLayer(15));
                    bNodes.add(BlockPos.asLong(4, 4, 4));
                    LightAccelRuntime.blockCheckNodes(bSc, bGetter, bMap, bCow, bChg, bAff, bCols, bNodes, airSt, bedSt);
                    check(bSc.decT == 0 && bSc.incT == 2, "i3957: em=15 old=15 skips pull");
                    bSc.incH = bSc.incT; bSc.decH = bSc.decT; bSc.clearCaches();
                    // (c) em=14, old=14: pull preserved + 1 emission inc.
                    pc.getSection(4).setBlockState(4, 4, 4, l14, false);
                    bCow.put(sk0, new DataLayer(14));
                    bNodes.add(BlockPos.asLong(4, 4, 4));
                    LightAccelRuntime.blockCheckNodes(bSc, bGetter, bMap, bCow, bChg, bAff, bCols, bNodes, airSt, bedSt);
                    check(bSc.decT == 2 && bSc.incT == 2, "i3957: em=14 old=14 keeps pull");
                    bSc.incH = bSc.incT; bSc.decH = bSc.decT; bSc.clearCaches();
                    // (d) em=14, old=15: decrease preserved, nibble cleared to 0, 1 emission inc.
                    bCow.put(sk0, new DataLayer(15));
                    bNodes.add(BlockPos.asLong(4, 4, 4));
                    LightAccelRuntime.blockCheckNodes(bSc, bGetter, bMap, bCow, bChg, bAff, bCols, bNodes, airSt, bedSt);
                    check(bSc.decT == 2 && bSc.incT == 2 && bCow.get(sk0).get(4, 4, 4) == 0,
                        "i3957: em=14 old=15 keeps decrease");
                    bSc.incH = bSc.incT; bSc.decH = bSc.decT; bSc.clearCaches();
                }

                boolean agentAttached = false;
                if (LightStateHolder.class.isAssignableFrom(ThreadedLevelLightEngine.class)) {
                    agentAttached = true;
                    testThreadedCoalescingAndBarriers(factory);
                }
                if (CowStateHolder.class.isAssignableFrom(DataLayerStorageMap.class)
                    && LightEngineBridge.class.isAssignableFrom(LightEngine.class)) {
                    agentAttached = true;
                    testBlockSourceParity(factory);
                    testSkySourceParity(factory);
                    testFullEngineSuiteParity(factory);
                    testImitateLightParity();
                }
                return agentAttached;
            } finally {
                LightAccelState.lightAccel = prevEnabled;
            }
        }

        private record TestPack(Object palette, BitStorage storage) implements PackBridge {
            @Override public void marrow$readPackData(Object[] out) {
                out[0] = palette;
                out[1] = storage;
            }
            @Override public int marrow$bitsInStorage(Object strategy, int size) {
                throw new AssertionError();
            }
        }

        private static Object readField(Object obj, String name) throws ReflectiveOperationException {
            Field field = obj.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(obj);
        }

        private static void compareSkyFill(ProtoChunk chunk, int expectedBits) throws ReflectiveOperationException {
            LightAccelState.lightAccel = false;
            ChunkSkyLightSources sources = new ChunkSkyLightSources(OVERWORLD_HEIGHT);
            sources.fillFrom(chunk);
            BitStorage vanilla = (BitStorage) readField(sources, "heightmap");
            int highest = chunk.getHighestFilledSectionIndex();
            PackBridge[] packed = new PackBridge[chunk.getSections().length];
            for (int i = 0; i <= highest; i++) {
                Object data = readField(chunk.getSection(i).getStates(), "data");
                BitStorage storage = (BitStorage) readField(data, "storage");
                packed[i] = new TestPack(readField(data, "palette"), storage);
                if (i == highest) check(storage.getBits() == expectedBits,
                    "expected " + expectedBits + " bits, got " + storage.getBits());
            }
            SimpleBitStorage actual = new SimpleBitStorage(vanilla.getBits(), 256);
            check(!LightAccelRuntime.fillSkyLightSources(MIN_Y - 1, actual, chunk), "disabled fill declines");
            LightAccelState.lightAccel = true;
            for (int mode = 0; mode < 3; mode++) {
                for (int col = 0; col < 256; col++) actual.set(col, 511);
                boolean handled = mode == 0 ? LightAccelRuntime.fillSkyLightSources(MIN_Y - 1, actual, chunk)
                    : LightAccelRuntime.fillSkyLightSources(MIN_Y - 1, actual, chunk,
                        mode == 1 ? packed : new PackBridge[packed.length]);
                Field local = LightAccelRuntime.class.getDeclaredField("SKY_FILL");
                local.setAccessible(true);
                Object scratch = ((ThreadLocal<?>) local.get(null)).get();
                for (String name : new String[] {"prevComplex", "packPair", "down", "up"}) {
                    Object[] slots = (Object[]) readField(scratch, name);
                    check(java.util.Arrays.stream(slots).allMatch(v -> v == null), "retained sky fill " + name);
                }
                check(handled, "sky fill handled mode " + mode);
                for (int col = 0; col < 256; col++) {
                    check(actual.get(col) == vanilla.get(col), "sky fill mode " + mode + " col " + col
                        + " expected " + vanilla.get(col) + " got " + actual.get(col));
                }
            }
        }

        private static void testSkyFillFromParity(PalettedContainerFactory factory) throws Exception {
            ProtoChunk chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
            compareSkyFill(chunk, -1);
            BlockState air = Blocks.AIR.defaultBlockState();
            BlockState glass = Blocks.GLASS.defaultBlockState();
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState slab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
            BlockState stair = Blocks.STONE_STAIRS.defaultBlockState();
            Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
            for (BlockState state : new BlockState[] {stone, glass, slab, slab.setValue(SlabBlock.TYPE, SlabType.TOP)}) {
                chunk.getSections()[3] = new LevelChunkSection(new PalettedContainer<>(state, strategy),
                    chunk.getSection(3).getBiomes());
                compareSkyFill(chunk, 0);
            }
            chunk.getSections()[3] = new LevelChunkSection(factory);
            chunk.getSection(3).setBlockState(15, 0, 15, slab);
            compareSkyFill(chunk, 4); // An all-air section below discards the slab's down face.
            chunk.getSection(2).setBlockState(0, 0, 0, glass);
            compareSkyFill(chunk, 4); // Transparent non-air section must test that same edge.
            BlockState[] pool = {
                air, glass, stone, Blocks.WATER.defaultBlockState(), Blocks.OAK_LEAVES.defaultBlockState(),
                slab, slab.setValue(SlabBlock.TYPE, SlabType.TOP), stair.setValue(StairBlock.HALF, Half.TOP),
                stair.setValue(StairBlock.HALF, Half.BOTTOM), Blocks.CARPET.white().defaultBlockState(),
                Blocks.OAK_TRAPDOOR.defaultBlockState(), Blocks.TORCH.defaultBlockState(),
                Blocks.DANDELION.defaultBlockState(), Blocks.SHORT_GRASS.defaultBlockState(),
                Blocks.STAINED_GLASS.red().defaultBlockState(), Blocks.STAINED_GLASS.blue().defaultBlockState(),
                Blocks.STAINED_GLASS.green().defaultBlockState(), Blocks.STAINED_GLASS.yellow().defaultBlockState(),
                Blocks.OAK_SLAB.defaultBlockState(), Blocks.BIRCH_STAIRS.defaultBlockState()
            };
            Random rng = new Random(2641);
            for (int trial = 0; trial < 24; trial++) {
                int top = 4 + rng.nextInt(20);
                chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                for (int idx = top; idx >= 0; idx--) {
                    if (idx != top && rng.nextInt(4) == 0) continue;
                    LevelChunkSection sec = chunk.getSection(idx);
                    int size = ((trial + top - idx) & 1) == 0 ? 11 : pool.length;
                    for (int j = 0; j < size; j++) sec.setBlockState(j & 15, 0, j >> 4, pool[j]);
                    for (int j = 0; j < 400; j++) {
                        sec.setBlockState(rng.nextInt(16), rng.nextInt(16), rng.nextInt(16), pool[rng.nextInt(size)]);
                    }
                }
                compareSkyFill(chunk, trial % 2 == 0 ? 4 : 5);
            }
        }

        private static void testBulkBlockBfsAndInteriorParity(PalettedContainerFactory factory) {
            if (!((Object) new BlockLightEngine(makeChunkGetter(new ProtoChunk[9], null)) instanceof LightEngineBridge)) {
                return;
            }
            BlockState air = Blocks.AIR.defaultBlockState();
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState lava = Blocks.LAVA.defaultBlockState();
            BlockState glow = Blocks.GLOWSTONE.defaultBlockState();
            BlockState magma = Blocks.MAGMA_BLOCK.defaultBlockState();
            BlockState fire = Blocks.FIRE.defaultBlockState();
            BlockState torch = Blocks.TORCH.defaultBlockState();
            BlockState slab = Blocks.NETHER_BRICK_SLAB.defaultBlockState();
            BlockState water = Blocks.WATER.defaultBlockState();
            BlockState tinted = Blocks.TINTED_GLASS.defaultBlockState();
            BlockState[] fiveBitPool = {
                air, stone, Blocks.DIRT.defaultBlockState(), Blocks.OAK_PLANKS.defaultBlockState(),
                Blocks.COBBLESTONE.defaultBlockState(), Blocks.SAND.defaultBlockState(),
                Blocks.GRAVEL.defaultBlockState(), Blocks.GLASS.defaultBlockState(),
                Blocks.OAK_LEAVES.defaultBlockState(), Blocks.BRICKS.defaultBlockState(),
                Blocks.GRANITE.defaultBlockState(), Blocks.DIORITE.defaultBlockState(),
                Blocks.ANDESITE.defaultBlockState(), Blocks.DEEPSLATE.defaultBlockState(),
                Blocks.TUFF.defaultBlockState(), Blocks.CALCITE.defaultBlockState(),
                slab, water, glow, magma
            };

            ProtoChunk[] vanChunks = new ProtoChunk[9];
            ProtoChunk[] optChunks = new ProtoChunk[9];
            for (int i = 0; i < 9; i++) {
                ChunkPos cp = new ChunkPos((i % 3) - 1, (i / 3) - 1);
                vanChunks[i] = new ProtoChunk(cp, UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                optChunks[i] = new ProtoChunk(cp, UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
            }
            Random rng = new Random(0xBEEF_2641L);
            for (int ci = 0; ci < 9; ci++) {
                LevelChunkSection[] vs = vanChunks[ci].getSections();
                LevelChunkSection[] os = optChunks[ci].getSections();
                int si0 = 0 - vanChunks[ci].getMinSectionY();
                for (int ly = 0; ly < 16; ly++) {
                    for (int lz = 0; lz < 16; lz++) {
                        for (int lx = 0; lx < 16; lx++) {
                            // Section sy=0: overlapping lava(15) + magma(3) + air (>512 emitters total).
                            BlockState s0 = (ly < 6 && ci == 4) ? lava
                                : (ly == 6 && rng.nextInt(8) == 0 ? magma : air);
                            if (s0 != air) {
                                vs[si0].setBlockState(lx, ly, lz, s0, false);
                                os[si0].setBlockState(lx, ly, lz, s0, false);
                            }
                            // Section sy=1: 4-bit mixed with glowstone, fire, slab, water, tinted glass.
                            int r = rng.nextInt(120);
                            BlockState s1 = r == 0 ? glow : (r == 1 ? fire : (r == 2 ? magma
                                : (r == 3 ? slab : (r == 4 ? water : (r == 5 ? tinted : (r < 25 ? stone : air))))));
                            if (s1 != air) {
                                vs[si0 + 1].setBlockState(lx, ly, lz, s1, false);
                                os[si0 + 1].setBlockState(lx, ly, lz, s1, false);
                            }
                        }
                    }
                }
                // Section sy=2 in center chunk: 5-bit palette (20 distinct states -> raw4 == null fallback).
                if (ci == 4) {
                    for (int j = 0; j < fiveBitPool.length; j++) {
                        vs[si0 + 2].setBlockState(j & 15, 0, j >> 4, fiveBitPool[j], false);
                        os[si0 + 2].setBlockState(j & 15, 0, j >> 4, fiveBitPool[j], false);
                    }
                    // Section sy=3 in center chunk: all-air-like + torch (BLK_ALL_AIR | BLK_HAS_EMIT).
                    vs[si0 + 3].setBlockState(8, 8, 8, torch, false);
                    os[si0 + 3].setBlockState(8, 8, 8, torch, false);
                }
            }

            Set<String> vanNotifs = new TreeSet<>();
            Set<String> optNotifs = new TreeSet<>();
            BlockLightEngine van = new BlockLightEngine(makeChunkGetter(vanChunks, vanNotifs));
            BlockLightEngine opt = new BlockLightEngine(makeChunkGetter(optChunks, optNotifs));
            for (int cz = -1; cz <= 1; cz++) {
                for (int cx = -1; cx <= 1; cx++) {
                    ChunkPos cp = new ChunkPos(cx, cz);
                    for (int sy = -1; sy <= 4; sy++) {
                        LightAccelState.lightAccel = false;
                        van.updateSectionStatus(SectionPos.of(cp, sy), false);
                        LightAccelState.lightAccel = true;
                        opt.updateSectionStatus(SectionPos.of(cp, sy), false);
                    }
                    LightAccelState.lightAccel = false;
                    van.setLightEnabled(cp, true);
                    LightAccelState.lightAccel = true;
                    opt.setLightEnabled(cp, true);
                }
            }
            LightAccelState.lightAccel = false;
            van.runLightUpdates();
            vanNotifs.clear();
            for (int cz = -1; cz <= 1; cz++) {
                for (int cx = -1; cx <= 1; cx++) {
                    van.propagateLightSources(new ChunkPos(cx, cz));
                }
            }
            int vanSeedSize = ((LongArrayFIFOQueue) ((LightEngineBridge) (Object) van).marrow$increaseQueue()).size();
            check(vanSeedSize > 512, "bulk block BFS test exercises >512 vanInc entries (got " + vanSeedSize + ")");
            van.runLightUpdates();

            LightAccelState.lightAccel = true;
            opt.runLightUpdates();
            optNotifs.clear();
            for (int cz = -1; cz <= 1; cz++) {
                for (int cx = -1; cx <= 1; cx++) {
                    opt.propagateLightSources(new ChunkPos(cx, cz));
                }
            }
            opt.runLightUpdates();

            for (int sy = 0; sy <= 3; sy++) {
                assertBlockSectionEqual(van, opt, sy);
            }
            check(!vanNotifs.isEmpty() && optNotifs.equals(vanNotifs),
                "bulk increase onLightUpdate parity: van=" + vanNotifs.size() + " opt=" + optNotifs.size());
            vanNotifs.clear();
            optNotifs.clear();

            // Now break emitters in sy=0, sy=1, sy=2, sy=3 to exercise interior + raw4 + no-emit decrease paths.
            BlockPos[] edits = {
                new BlockPos(8, 5, 8), new BlockPos(7, 5, 8), new BlockPos(8, 5, 7),
                new BlockPos(8, 56, 8), new BlockPos(0, 16, 0), new BlockPos(15, 31, 15)
            };
            for (BlockPos p : edits) {
                int si = (p.getY() >> 4) - vanChunks[4].getMinSectionY();
                vanChunks[4].getSections()[si].setBlockState(p.getX() & 15, p.getY() & 15, p.getZ() & 15, air, false);
                optChunks[4].getSections()[si].setBlockState(p.getX() & 15, p.getY() & 15, p.getZ() & 15, air, false);
                LightAccelState.lightAccel = false;
                van.checkBlock(p);
                LightAccelState.lightAccel = true;
                opt.checkBlock(p);
            }
            LightAccelState.lightAccel = false;
            van.runLightUpdates();
            LightAccelState.lightAccel = true;
            opt.runLightUpdates();
            for (int sy = 0; sy <= 3; sy++) {
                assertBlockSectionEqual(van, opt, sy);
            }
            check(!vanNotifs.isEmpty() && optNotifs.equals(vanNotifs),
                "bulk decrease onLightUpdate parity: van=" + vanNotifs.size() + " opt=" + optNotifs.size());
        }

        private static void testFaceOcclusionCacheParity() {
            LightAccelRuntime.EngineScratch sc = new LightAccelRuntime.EngineScratch();
            check(sc.occA == null && sc.occB == null && sc.occVal == null,
                "EngineScratch occlusion cache is lazily allocated");
            net.minecraft.world.phys.shapes.VoxelShape empty = net.minecraft.world.phys.shapes.Shapes.empty();
            net.minecraft.world.phys.shapes.VoxelShape block = net.minecraft.world.phys.shapes.Shapes.block();
            check(sc.faceShapeOccludes(block, empty), "block occludes empty");
            check(!sc.faceShapeOccludes(empty, empty), "empty does not occlude empty");
            check(sc.occA == null, "trivial block/empty checks do not allocate cache");

            BlockState botSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
            BlockState topSlab = Blocks.OAK_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
            BlockState botStair = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.BOTTOM);
            BlockState topStair = Blocks.OAK_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.TOP);
            BlockState[] states = { Blocks.AIR.defaultBlockState(), Blocks.STONE.defaultBlockState(),
                botSlab, topSlab, botStair, topStair };
            net.minecraft.world.phys.shapes.VoxelShape[] shapes = new net.minecraft.world.phys.shapes.VoxelShape[states.length * 6];
            int k = 0;
            for (BlockState st : states) {
                for (net.minecraft.core.Direction d : net.minecraft.core.Direction.values()) {
                    shapes[k++] = net.minecraft.world.level.lighting.LightEngine.getOcclusionShape(st, d);
                }
            }
            for (int pass = 0; pass < 2; pass++) {
                for (int i = 0; i < shapes.length; i++) {
                    for (int j = 0; j < shapes.length; j++) {
                        boolean exp = net.minecraft.world.phys.shapes.Shapes.faceShapeOccludes(shapes[i], shapes[j]);
                        boolean got = sc.faceShapeOccludes(shapes[i], shapes[j]);
                        check(got == exp, "faceShapeOccludes parity pass=" + pass + " i=" + i + " j=" + j);
                    }
                }
            }
            check(sc.occA != null && sc.occUsedMask != 0L, "non-trivial pairs populated occlusion cache");
            sc.clearCaches();
            check(sc.occUsedMask == 0L, "clearCaches resets occUsedMask");
            for (int i = 0; i < sc.occA.length; i++) {
                check(sc.occA[i] == null && sc.occB[i] == null && sc.occVal[i] == 0,
                    "clearCaches clears occlusion cache slot " + i);
            }
        }

        private static void testThreadedCoalescingAndBarriers(PalettedContainerFactory factory) throws Exception {
            ProtoChunk[] vanChunks = new ProtoChunk[9];
            ProtoChunk[] optChunks = new ProtoChunk[9];
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState torch = Blocks.TORCH.defaultBlockState();
            BlockState glowstone = Blocks.GLOWSTONE.defaultBlockState();
            BlockState air = Blocks.AIR.defaultBlockState();
            for (int i = 0; i < 9; i++) {
                int cx = (i % 3) - 1;
                int cz = (i / 3) - 1;
                vanChunks[i] = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                optChunks[i] = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        setBlock(vanChunks[i], vanChunks[i].getSections(), x, 64, z, stone);
                        setBlock(optChunks[i], optChunks[i].getSections(), x, 64, z, stone);
                    }
                }
                vanChunks[i].initializeLightSources();
                optChunks[i].initializeLightSources();
            }

            LightAccelState.lightAccel = false;
            LevelLightEngine van = new LevelLightEngine(makeChunkGetter(vanChunks, null), true, true);
            for (int i = 0; i < 9; i++) {
                ChunkPos cp = vanChunks[i].getPos();
                for (int sy = -4; sy < 20; sy++) {
                    van.updateSectionStatus(SectionPos.of(cp, sy), vanChunks[i].getSection(sy + 4).hasOnlyAir());
                }
                van.setLightEnabled(cp, true);
                van.propagateLightSources(cp);
            }
            van.runLightUpdates();

            ExecutorService pool = Executors.newSingleThreadExecutor(r -> {
                Thread t = new Thread(r, "light-parity-worker");
                t.setDaemon(true);
                return t;
            });
            try {
                ConsecutiveExecutor exec = new ConsecutiveExecutor(pool, "light-parity");
                ChunkTaskDispatcher dispatcher = new ChunkTaskDispatcher(exec, pool);
                ChunkMap stubChunkMap = allocateStubChunkMap();
                LightAccelState.lightAccel = true;
                ThreadedLevelLightEngine opt =
                    new ThreadedLevelLightEngine(makeChunkGetter(optChunks, null), stubChunkMap, true, exec, dispatcher);

                LightAccelState.lightAccel = true;
                for (int i = 0; i < 9; i++) {
                    ChunkPos cp = optChunks[i].getPos();
                    for (int sy = -4; sy < 20; sy++) {
                        opt.updateSectionStatus(SectionPos.of(cp, sy), optChunks[i].getSection(sy + 4).hasOnlyAir());
                    }
                    opt.setLightEnabled(cp, true);
                    opt.propagateLightSources(cp);
                }
                // Immediately enqueue a checkBlock right after setLightEnabled (without draining first)
                // to verify no priority inversion ahead of chunk-priority setLightEnabled.
                setBlock(vanChunks[4], vanChunks[4].getSections(), 8, 65, 8, glowstone);
                setBlock(optChunks[4], optChunks[4].getSections(), 8, 65, 8, glowstone);
                van.checkBlock(new BlockPos(8, 65, 8));
                opt.checkBlock(new BlockPos(8, 65, 8));
                check(LightAccelRuntime.pendingCountForTest(opt) == 1, "checkBlock buffered before flush");
                drainThreaded(opt);
                check(LightAccelRuntime.pendingCountForTest(opt) == 0, "pending cleared after drain");
                LightAccelState.lightAccel = false;
                van.runLightUpdates();
                LightAccelState.lightAccel = true;

                // Burst > 2048 unique checkBlock edits (forcing multi-slice batching + dedup) + mid-burst barrier.
                Random rng = new Random(0xBEEF_2641L);
                BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
                for (int n = 0; n < 2400; n++) {
                    int x = (n % 48) - 16;
                    int z = ((n / 48) % 48) - 16;
                    int y = 65 + (n / (48 * 48));
                    BlockState st = (n % 7 == 0) ? glowstone : (n % 5 == 0) ? torch : (n % 3 == 0) ? stone : air;
                    int idx = ((z >> 4) + 1) * 3 + ((x >> 4) + 1);
                    setBlock(vanChunks[idx], vanChunks[idx].getSections(), x & 15, y, z & 15, st);
                    setBlock(optChunks[idx], optChunks[idx].getSections(), x & 15, y, z & 15, st);
                    mp.set(x, y, z);
                    vanChunks[idx].getSkyLightSources().update(vanChunks[idx], x & 15, y, z & 15);
                    optChunks[idx].getSkyLightSources().update(optChunks[idx], x & 15, y, z & 15);
                    van.checkBlock(mp);
                    opt.checkBlock(mp);
                    if (n % 4 == 0) {
                        opt.checkBlock(mp);
                    }
                }
                opt.tryScheduleUpdate();
                check(LightAccelRuntime.pendingCountForTest(opt) == 0, "tryScheduleUpdate flushes pending");

                for (int n = 0; n < 400; n++) {
                    int x = rng.nextInt(48) - 16;
                    int z = rng.nextInt(48) - 16;
                    int y = (n % 8 == 0) ? (-64 + (n % 16)) : (68 + (n % 16));
                    BlockState st = (n % 5 == 0) ? glowstone : (n % 3 == 0) ? stone : air;
                    int idx = ((z >> 4) + 1) * 3 + ((x >> 4) + 1);
                    setBlock(vanChunks[idx], vanChunks[idx].getSections(), x & 15, y, z & 15, st);
                    setBlock(optChunks[idx], optChunks[idx].getSections(), x & 15, y, z & 15, st);
                    mp.set(x, y, z);
                    vanChunks[idx].getSkyLightSources().update(vanChunks[idx], x & 15, y, z & 15);
                    optChunks[idx].getSkyLightSources().update(optChunks[idx], x & 15, y, z & 15);
                    van.checkBlock(mp);
                    opt.checkBlock(mp);
                    if (n == 200) {
                        SectionPos sp = SectionPos.of(0, 5, 0);
                        van.updateSectionStatus(sp, false);
                        opt.updateSectionStatus(sp, false);
                        check(LightAccelRuntime.pendingCountForTest(opt) == 0, "barrier flushes pending");
                    }
                }
                drainThreaded(opt);
                LightAccelState.lightAccel = false;
                van.runLightUpdates();
                LightAccelState.lightAccel = true;

                for (int y = -64; y <= -48; y++) {
                    for (int z = -16; z < 32; z++) {
                        for (int x = -16; x < 32; x++) {
                            mp.set(x, y, z);
                            int vb = van.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                            int ob = opt.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                            check(vb == ob, "neg-y block light mismatch at " + mp + ": van=" + vb + " opt=" + ob);
                            int vs = van.getLayerListener(LightLayer.SKY).getLightValue(mp);
                            int os = opt.getLayerListener(LightLayer.SKY).getLightValue(mp);
                            check(vs == os, "neg-y sky light mismatch at " + mp + ": van=" + vs + " opt=" + os);
                        }
                    }
                }
                for (int y = 56; y <= 92; y++) {
                    for (int z = -16; z < 32; z++) {
                        for (int x = -16; x < 32; x++) {
                            mp.set(x, y, z);
                            int vb = van.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                            int ob = opt.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                            check(vb == ob, "block light mismatch at " + mp + ": van=" + vb + " opt=" + ob);
                            int vs = van.getLayerListener(LightLayer.SKY).getLightValue(mp);
                            int os = opt.getLayerListener(LightLayer.SKY).getLightValue(mp);
                            check(vs == os, "sky light mismatch at " + mp + ": van=" + vs + " opt=" + os);
                        }
                    }
                }

                // close() clears any remaining buffered positions without throwing.
                opt.checkBlock(new BlockPos(0, 70, 0));
                check(LightAccelRuntime.pendingCountForTest(opt) == 1, "buffered before close");
                opt.close();
                check(LightAccelRuntime.pendingCountForTest(opt) == 0, "close clears pending");
                dispatcher.close();
                exec.close();
            } finally {
                pool.shutdownNow();
                pool.awaitTermination(5, TimeUnit.SECONDS);
            }
        }

        private static void testBlockSourceParity(PalettedContainerFactory factory) throws Exception {
            ProtoChunk chunk = new ProtoChunk(new ChunkPos(0, 0), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
            PackBridge[] packed = new PackBridge[chunk.getSections().length];
            compareBlockSources(chunk, packed, 0);
            Strategy<BlockState> strategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
            BlockState[] emitters = {
                Blocks.TORCH.defaultBlockState(), Blocks.LAVA.defaultBlockState(), Blocks.MAGMA_BLOCK.defaultBlockState(),
                Blocks.BREWING_STAND.defaultBlockState(), Blocks.SEA_LANTERN.defaultBlockState()
            };
            int[] counts = {0, 1, 1, 2, 3, 5, 2, 0};
            int sources = 0;
            for (int i = 0; i < counts.length; i++) {
                int idx = i + 1;
                LevelChunkSection sec = chunk.getSection(idx);
                if (i < 2) {
                    BlockState state = i == 0 ? Blocks.STONE.defaultBlockState() : Blocks.LAVA.defaultBlockState();
                    sec = new LevelChunkSection(new PalettedContainer<>(state, strategy), sec.getBiomes());
                    chunk.getSections()[idx] = sec;
                    if (i == 1) sources += 4096;
                } else {
                    sec.setBlockState(0, 0, 0, Blocks.STONE.defaultBlockState());
                    if (i == 6) {
                        var states = Blocks.STONE_STAIRS.getStateDefinition().getPossibleStates();
                        for (int j = 0; j < 18; j++) sec.setBlockState(j & 15, 1, j >>> 4, states.get(j));
                    }
                    if (counts[i] > 0) {
                        for (int j = 0; j < 128; j++) {
                            int index = j < 16 ? 4095 - j : 16 + ((j * 509) % 4064);
                            sec.setBlockState(index & 15, index >>> 8, (index >>> 4) & 15, emitters[j % counts[i]]);
                            sources++;
                        }
                    }
                }
                Object data = readField(sec.getStates(), "data");
                BitStorage bits = (BitStorage) readField(data, "storage");
                var palette = (net.minecraft.world.level.chunk.Palette<?>) readField(data, "palette");
                packed[idx] = new TestPack(palette, bits);
                check(bits.getBits() == (i < 2 ? 0 : i == 6 ? 5 : 4), "block source storage width " + i);
                int emitting = 0;
                for (int id = 0; id < palette.getSize(); id++) {
                    if (((BlockState) palette.valueFor(id)).getLightEmission() != 0) emitting++;
                }
                check(emitting == counts[i], "emitting palette entries " + i);
                if (i == 0) compareBlockSources(chunk, packed, 0);
            }
            compareBlockSources(chunk, packed, sources);
        }

        private static void compareBlockSources(ProtoChunk chunk, PackBridge[] packed, int sources) throws Exception {
            ProtoChunk[] chunks = new ProtoChunk[9];
            chunks[4] = chunk;
            ChunkPos cp = chunk.getPos();
            BlockLightEngine[] engines = new BlockLightEngine[3];
            long[] words = new long[2 * sources];
            Field fProp = LightAccelRuntime.class.getDeclaredField("BLOCK_PROP");
            fProp.setAccessible(true);
            for (int mode = 0; mode < engines.length; mode++) {
                LightAccelState.lightAccel = mode != 0;
                BlockLightEngine engine = new BlockLightEngine(makeChunkGetter(chunks, null));
                engines[mode] = engine;
                for (int i = 0; i < packed.length; i++) {
                    if (packed[i] != null) engine.updateSectionStatus(SectionPos.of(cp, chunk.getMinSectionY() + i), false);
                }
                LightEngineBridge bridge = (LightEngineBridge) (Object) engine;
                if (mode == 0) {
                    engine.propagateLightSources(cp);
                } else {
                    check(LightAccelRuntime.propagateBlockLightSources(engine, cp,
                        mode == 1 ? packed : new PackBridge[packed.length]), "block source hook handled chunk");
                    check(bridge.marrow$getEngineScratch() == null,
                        "propagateBlockLightSources does not eagerly allocate EngineScratch");
                    Object bp = ((ThreadLocal<?>) fProp.get(null)).get();
                    Object[] pair = (Object[]) readField(bp, "packPair");
                    check(pair[0] == null && pair[1] == null, "released block pack data");
                }
                LongArrayFIFOQueue queue = (LongArrayFIFOQueue) bridge.marrow$increaseQueue();
                check(queue.size() == words.length, "block source queue size " + queue.size());
                for (int j = 0; j < words.length; j++) {
                    long word = queue.dequeueLong();
                    if (mode == 0) words[j] = word;
                    else check(word == words[j], "block source queue word " + j + " mode " + mode);
                    queue.enqueue(word);
                }
                engine.runLightUpdates();
                if (mode != 0) {
                    for (int sy = MIN_Y >> 4; sy < (MIN_Y + HEIGHT) >> 4; sy++) {
                        assertBlockSectionEqual(engines[0], engine, sy);
                    }
                }
            }
        }

        private static void testSkySourceParity(PalettedContainerFactory factory) {
            ProtoChunk[] chunks = new ProtoChunk[9];
            for (int i = 0; i < chunks.length; i++) {
                ProtoChunk chunk = new ProtoChunk(new ChunkPos(i % 3 - 1, i / 3 - 1),
                    UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                chunks[i] = chunk;
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        // The center reaches the section boundary. Higher neighbors seed side entries.
                        int y = i == 4 ? 64 + ((x + 3 * z) & 15) : 81 + i;
                        setBlock(chunk, chunk.getSections(), x, y, z, Blocks.STONE.defaultBlockState());
                    }
                }
                chunk.initializeLightSources();
            }
            ChunkPos cp = chunks[4].getPos();
            SkyLightEngine[] engines = new SkyLightEngine[2];
            LongArrayFIFOQueue[] queues = new LongArrayFIFOQueue[2];
            for (int i = 0; i < 2; i++) {
                LightAccelState.lightAccel = i == 1;
                SkyLightEngine engine = new SkyLightEngine(makeChunkGetter(chunks, null));
                engines[i] = engine;
                engine.updateSectionStatus(SectionPos.of(cp, 4), false);
                engine.propagateLightSources(cp);
                LightEngineBridge bridge = (LightEngineBridge) (Object) engine;
                queues[i] = (LongArrayFIFOQueue) bridge.marrow$increaseQueue();
                if (i == 1) {
                    LightStorageBridge storage = (LightStorageBridge) bridge.marrow$storage();
                    DataLayerStorageMap<?> map = (DataLayerStorageMap<?>) storage.marrow$updatingSectionData();
                    check(map.getLayer(SectionPos.asLong(0, 5, 0)).isDefinitelyFilledWith(15),
                        "full sky section stays compact");
                    DataLayer surface = map.getLayer(SectionPos.asLong(0, 4, 0));
                    check(surface.get(0, 0, 0) == 0 && surface.get(0, 15, 0) == 15,
                        "partial sky section spans the surface");
                    LightAccelRuntime.EngineScratch sc = (LightAccelRuntime.EngineScratch) bridge.marrow$getEngineScratch();
                    check(sc.skyPropHeights != null && sc.incQ.length == 0 && sc.decQ.length == 0 && sc.updatedSkyCols == null,
                        "source propagation leaves BFS buffers unallocated");
                }
            }
            int size = queues[0].size();
            check(size > 0 && queues[1].size() == size, "sky increase queue size");
            for (int i = 0; i < size; i++) {
                long expected = queues[0].dequeueLong();
                long actual = queues[1].dequeueLong();
                check(expected == actual, "sky increase queue word " + i);
                queues[0].enqueue(expected);
                queues[1].enqueue(actual);
            }
            LightAccelState.lightAccel = false;
            engines[0].runLightUpdates();
            LightAccelState.lightAccel = true;
            engines[1].runLightUpdates();
            BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
            for (int y = MIN_Y; y < MIN_Y + HEIGHT; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        pos.set(x, y, z);
                        check(engines[0].getLightValue(pos) == engines[1].getLightValue(pos),
                            "sky source parity at " + pos);
                    }
                }
            }
        }

        private static void testFullEngineSuiteParity(PalettedContainerFactory factory) throws Exception {
            ProtoChunk[] vanChunks = new ProtoChunk[9];
            ProtoChunk[] optChunks = new ProtoChunk[9];
            BlockState air = Blocks.AIR.defaultBlockState();
            BlockState stone = Blocks.STONE.defaultBlockState();
            BlockState glass = Blocks.GLASS.defaultBlockState();
            BlockState water = Blocks.WATER.defaultBlockState();
            BlockState leaves = Blocks.OAK_LEAVES.defaultBlockState();
            BlockState torch = Blocks.TORCH.defaultBlockState();
            BlockState glowstone = Blocks.GLOWSTONE.defaultBlockState();
            BlockState topSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.TOP);
            BlockState botSlab = Blocks.STONE_SLAB.defaultBlockState().setValue(SlabBlock.TYPE, SlabType.BOTTOM);
            BlockState topStair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.TOP);
            BlockState botStair = Blocks.STONE_STAIRS.defaultBlockState().setValue(StairBlock.HALF, Half.BOTTOM);
            BlockState[] palette = {
                air, air, air, stone, glass, water, leaves, torch, glowstone,
                topSlab, botSlab, topStair, botStair
            };

            for (int i = 0; i < 9; i++) {
                int cx = (i % 3) - 1;
                int cz = (i / 3) - 1;
                vanChunks[i] = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                optChunks[i] = new ProtoChunk(new ChunkPos(cx, cz), UpgradeData.EMPTY, OVERWORLD_HEIGHT, factory, null);
                for (int x = 0; x < 16; x++) {
                    for (int z = 0; z < 16; z++) {
                        setBlock(vanChunks[i], vanChunks[i].getSections(), x, 64, z, stone);
                        setBlock(optChunks[i], optChunks[i].getSections(), x, 64, z, stone);
                    }
                }
                vanChunks[i].initializeLightSources();
                optChunks[i].initializeLightSources();
            }

            Set<String> vanNotifs = new TreeSet<>();
            Set<String> optNotifs = new TreeSet<>();

            LightAccelState.lightAccel = false;
            LevelLightEngine van = new LevelLightEngine(makeChunkGetter(vanChunks, vanNotifs), true, true);
            for (int i = 0; i < 9; i++) {
                ChunkPos cp = vanChunks[i].getPos();
                for (int sy = -4; sy < 20; sy++) {
                    van.updateSectionStatus(SectionPos.of(cp, sy), vanChunks[i].getSection(sy + 4).hasOnlyAir());
                }
                van.setLightEnabled(cp, true);
                van.propagateLightSources(cp);
            }
            van.runLightUpdates();

            LightAccelState.lightAccel = true;
            LevelLightEngine opt = new LevelLightEngine(makeChunkGetter(optChunks, optNotifs), true, true);
            for (int i = 0; i < 9; i++) {
                ChunkPos cp = optChunks[i].getPos();
                for (int sy = -4; sy < 20; sy++) {
                    opt.updateSectionStatus(SectionPos.of(cp, sy), optChunks[i].getSection(sy + 4).hasOnlyAir());
                }
                opt.setLightEnabled(cp, true);
                opt.propagateLightSources(cp);
            }
            opt.runLightUpdates();

            Field fBlockEngine = LevelLightEngine.class.getDeclaredField("blockEngine");
            fBlockEngine.setAccessible(true);
            Field fSkyEngine = LevelLightEngine.class.getDeclaredField("skyEngine");
            fSkyEngine.setAccessible(true);
            Field fStorage = LightEngine.class.getDeclaredField("storage");
            fStorage.setAccessible(true);
            Field fVis = LayerLightSectionStorage.class.getDeclaredField("visibleSectionData");
            fVis.setAccessible(true);
            Field fUpd = LayerLightSectionStorage.class.getDeclaredField("updatingSectionData");
            fUpd.setAccessible(true);
            Object optBlockStorage = fStorage.get(fBlockEngine.get(opt));
            Object visBefore = fVis.get(optBlockStorage);

            // Regression: prime updatingSectionData's 2-slot cache before an accelerated BFS write,
            // then confirm ensureWritable cleared the cache so getLayer() returns the new DataLayer.
            if (!LightAccelState.DISABLE_COW && !LightAccelState.DISABLE_BLOCK_BFS) {
                DataLayerStorageMap<?> updMap = (DataLayerStorageMap<?>) fUpd.get(optBlockStorage);
                long sk4 = SectionPos.asLong(0, 4, 0);
                DataLayer primed = updMap.getLayer(sk4);
                check(primed != null, "primed section (0,4,0) in 2-slot cache");
                setBlock(vanChunks[4], vanChunks[4].getSections(), 2, 65, 2, glowstone);
                setBlock(optChunks[4], optChunks[4].getSections(), 2, 65, 2, glowstone);
                LightAccelState.lightAccel = false;
                van.checkBlock(new BlockPos(2, 65, 2));
                van.runLightUpdates();
                LightAccelState.lightAccel = true;
                opt.checkBlock(new BlockPos(2, 65, 2));
                opt.runLightUpdates();
                DataLayer after = updMap.getLayer(sk4);
                check(after != primed && after.get(2, 1, 2) == 15,
                    "ensureWritable invalidates updatingSectionData 2-slot cache when COW is active");
                check(primed.get(2, 1, 2) == 0, "previously published DataLayer was not mutated in place");
            }

            // Regression: markSkyTopSectionsDirty still marks COW dirty when lightAccel is toggled false.
            if (!LightAccelState.DISABLE_COW) {
                Object optSkyStorage = fStorage.get(fSkyEngine.get(opt));
                Object skyUpd = fUpd.get(optSkyStorage);
                LightAccelRuntime.CowBuckets skyCow =
                    (LightAccelRuntime.CowBuckets) ((CowStateHolder) skyUpd).marrow$getCowState();
                check(skyCow != null, "sky updatingSectionData has COW state");
                skyCow.topSectionsDirty = false;
                LightAccelState.lightAccel = false;
                LightAccelRuntime.markSkyTopSectionsDirty((net.minecraft.world.level.lighting.SkyLightSectionStorage) optSkyStorage);
                check(skyCow.topSectionsDirty, "markSkyTopSectionsDirty marks dirty even when lightAccel=false");
                LightAccelState.lightAccel = true;
            }

            // Regression: high-altitude overhang spanning many empty sections (exercises countEmptyBelow
            // and propagateFromEmpty across direct-mapped 64-slot secSlot collisions).
            for (int x = 0; x < 16; x++) {
                setBlock(vanChunks[4], vanChunks[4].getSections(), x, 208, 0, stone);
                setBlock(optChunks[4], optChunks[4].getSections(), x, 208, 0, stone);
                setBlock(vanChunks[1], vanChunks[1].getSections(), x, 144, 15, stone);
                setBlock(optChunks[1], optChunks[1].getSections(), x, 144, 15, stone);
            }
            for (int x = 0; x < 16; x++) {
                LightAccelState.lightAccel = false;
                vanChunks[4].getSkyLightSources().update(vanChunks[4], x, 208, 0);
                vanChunks[1].getSkyLightSources().update(vanChunks[1], x, 144, 15);
                van.updateSectionStatus(SectionPos.of(0, 13, 0), false);
                van.updateSectionStatus(SectionPos.of(0, 9, -1), false);
                van.checkBlock(new BlockPos(x, 208, 0));
                van.checkBlock(new BlockPos(x, 144, -1));
                LightAccelState.lightAccel = true;
                optChunks[4].getSkyLightSources().update(optChunks[4], x, 208, 0);
                optChunks[1].getSkyLightSources().update(optChunks[1], x, 144, 15);
                opt.updateSectionStatus(SectionPos.of(0, 13, 0), false);
                opt.updateSectionStatus(SectionPos.of(0, 9, -1), false);
                opt.checkBlock(new BlockPos(x, 208, 0));
                opt.checkBlock(new BlockPos(x, 144, -1));
            }
            LightAccelState.lightAccel = false;
            van.runLightUpdates();
            LightAccelState.lightAccel = true;
            opt.runLightUpdates();

            Random rng = new Random(0xC0DE_2641L);
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            for (int wave = 0; wave < 30; wave++) {
                vanNotifs.clear();
                optNotifs.clear();
                for (int e = 0; e < 50; e++) {
                    int x = rng.nextInt(48) - 16;
                    int z = rng.nextInt(48) - 16;
                    int y = 52 + rng.nextInt(48);
                    BlockState st = palette[rng.nextInt(palette.length)];
                    int idx = ((z >> 4) + 1) * 3 + ((x >> 4) + 1);
                    setBlock(vanChunks[idx], vanChunks[idx].getSections(), x & 15, y, z & 15, st);
                    setBlock(optChunks[idx], optChunks[idx].getSections(), x & 15, y, z & 15, st);
                    SectionPos sp = SectionPos.of(x >> 4, y >> 4, z >> 4);
                    boolean emptyNow = vanChunks[idx].getSection((y >> 4) + 4).hasOnlyAir();
                    mp.set(x, y, z);

                    LightAccelState.lightAccel = false;
                    vanChunks[idx].getSkyLightSources().update(vanChunks[idx], x & 15, y, z & 15);
                    van.updateSectionStatus(sp, emptyNow);
                    van.checkBlock(mp);

                    LightAccelState.lightAccel = true;
                    optChunks[idx].getSkyLightSources().update(optChunks[idx], x & 15, y, z & 15);
                    opt.updateSectionStatus(sp, emptyNow);
                    opt.checkBlock(mp);
                }
                LightAccelState.lightAccel = false;
                van.runLightUpdates();
                LightAccelState.lightAccel = true;
                opt.runLightUpdates();
                check(vanNotifs.equals(optNotifs),
                    "onLightUpdate mismatch on wave " + wave + ": van=" + vanNotifs.size() + " opt=" + optNotifs.size());
            }

            Object visAfter = fVis.get(optBlockStorage);
            if (!LightAccelState.DISABLE_COW) {
                check(visBefore != visAfter, "visibleSectionData swaps on commit");
                check(((CowStateHolder) visAfter).marrow$getCowState() != null, "COW state attached to visibleSectionData");
            }

            for (int y = 32; y <= 112; y++) {
                for (int z = -16; z < 32; z++) {
                    for (int x = -16; x < 32; x++) {
                        mp.set(x, y, z);
                        LightAccelState.lightAccel = false;
                        int vb = van.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                        int vs = van.getLayerListener(LightLayer.SKY).getLightValue(mp);
                        LightAccelState.lightAccel = true;
                        int ob = opt.getLayerListener(LightLayer.BLOCK).getLightValue(mp);
                        int os = opt.getLayerListener(LightLayer.SKY).getLightValue(mp);
                        check(vb == ob, "suite block light mismatch at " + mp + ": van=" + vb + " opt=" + ob);
                        check(vs == os, "suite sky light mismatch at " + mp + ": van=" + vs + " opt=" + os);
                    }
                }
            }
            for (int y = 140; y <= 212; y += 4) {
                for (int z = -4; z <= 4; z++) {
                    for (int x = 0; x < 16; x++) {
                        mp.set(x, y, z);
                        LightAccelState.lightAccel = false;
                        int vs = van.getLayerListener(LightLayer.SKY).getLightValue(mp);
                        LightAccelState.lightAccel = true;
                        int os = opt.getLayerListener(LightLayer.SKY).getLightValue(mp);
                        check(vs == os, "overhang sky light mismatch at " + mp + ": van=" + vs + " opt=" + os);
                    }
                }
            }
        }

        private static void testImitateLightParity() throws Exception {
            Path tmpDir = Files.createTempDirectory("marrow-light-imitate-test");
            Mc264BlockExtras.reset();
            Field fr = MappedRegistry.class.getDeclaredField("frozen");
            fr.setAccessible(true);
            Field ih = MappedRegistry.class.getDeclaredField("unregisteredIntrusiveHolders");
            ih.setAccessible(true);
            boolean prevFrozen = fr.getBoolean(BuiltInRegistries.BLOCK);
            Object prevIntrusive = ih.get(BuiltInRegistries.BLOCK);
            try {
                fr.setBoolean(BuiltInRegistries.BLOCK, false);
                ih.set(BuiltInRegistries.BLOCK, new IdentityHashMap<>());
                HostCoreRuntime rt = new HostCoreRuntime(
                    NativeBackend.create(), tmpDir, HostAbi.MC_26_4_1, true, false, true);
                Mc264Adapter adapter = new Mc264Adapter(rt);

                MarrowBlock dimFacade = new MarrowBlock(
                    9001,
                    BlockBehaviour.Properties.of().setId(ResourceKey.create(
                        Registries.BLOCK, Identifier.parse("light_parity:dim_facade"))),
                    false, Shapes.block(), Shapes.block(), rt);
                MarrowBlock brightFacade = new MarrowBlock(
                    9002,
                    BlockBehaviour.Properties.of()
                        .setId(ResourceKey.create(Registries.BLOCK, Identifier.parse("light_parity:bright_facade")))
                        .lightLevel(_ -> 15),
                    false, Shapes.block(), Shapes.block(), rt);

                BlockState dimState = dimFacade.defaultBlockState();
                BlockState brightState = brightFacade.defaultBlockState();
                ImitateLevel lvl = allocateImitateLevel();
                BlockPos posDim = new BlockPos(4, 70, 4);
                BlockPos posBright = new BlockPos(12, 70, 12);
                lvl.blocks.put(posDim.asLong(), dimState);
                lvl.blocks.put(posBright.asLong(), brightState);

                LightChunkGetter getter = makeMapLightChunkGetter(lvl);
                ChunkPos cp0 = new ChunkPos(0, 0);

                LightAccelState.lightAccel = false;
                BlockLightEngine van = new BlockLightEngine(getter);
                van.updateSectionStatus(SectionPos.of(0, 4, 0), false);
                van.setLightEnabled(cp0, true);
                van.runLightUpdates();

                LightAccelState.lightAccel = true;
                BlockLightEngine opt = new BlockLightEngine(getter);
                opt.updateSectionStatus(SectionPos.of(0, 4, 0), false);
                opt.setLightEnabled(cp0, true);
                opt.runLightUpdates();

                check(setImitate(adapter, 0, posDim, Block.getId(Blocks.GLOWSTONE.defaultBlockState()), Mc264BlockExtras.IMITATE_LIGHT, 1),
                    "set posDim imitate 15");
                check(setImitate(adapter, 0, posBright, Block.getId(Blocks.STONE.defaultBlockState()), Mc264BlockExtras.IMITATE_LIGHT, 1),
                    "set posBright imitate 0");

                LightAccelState.lightAccel = false;
                van.checkBlock(posDim); van.checkBlock(posBright); van.runLightUpdates();
                LightAccelState.lightAccel = true;
                opt.checkBlock(posDim); opt.checkBlock(posBright); opt.runLightUpdates();
                check(opt.getLightValue(posDim) == 15 && opt.getLightValue(posDim.above()) == 14 && opt.getLightValue(posBright) == 0,
                    "IMITATE_LIGHT 0->15 and 15->0 applied");
                assertBlockSectionEqual(van, opt, 4);

                check(setImitate(adapter, 0, posDim, 0, 0, 1), "clear posDim imitate");
                check(setImitate(adapter, 0, posBright, 0, 0, 1), "clear posBright imitate");
                LightAccelState.lightAccel = false;
                van.checkBlock(posDim); van.checkBlock(posBright); van.runLightUpdates();
                LightAccelState.lightAccel = true;
                opt.checkBlock(posDim); opt.checkBlock(posBright); opt.runLightUpdates();
                check(opt.getLightValue(posDim) == 0 && opt.getLightValue(posBright) == 15 && opt.getLightValue(posBright.above()) == 14,
                    "IMITATE_LIGHT cleared back to base");
                assertBlockSectionEqual(van, opt, 4);
                rt.shutdown();
            } finally {
                ih.set(BuiltInRegistries.BLOCK, prevIntrusive);
                fr.setBoolean(BuiltInRegistries.BLOCK, prevFrozen);
                Mc264BlockExtras.reset();
                deleteTreeQuiet(tmpDir);
            }
        }

        private static void assertBlockSectionEqual(BlockLightEngine van, BlockLightEngine opt, int sy) {
            BlockPos.MutableBlockPos mp = new BlockPos.MutableBlockPos();
            int yBase = sy << 4;
            for (int y = yBase; y < yBase + 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        mp.set(x, y, z);
                        LightAccelState.lightAccel = false;
                        int vb = van.getLightValue(mp);
                        LightAccelState.lightAccel = true;
                        int ob = opt.getLightValue(mp);
                        check(vb == ob, "block light mismatch at " + mp + ": van=" + vb + " opt=" + ob);
                    }
                }
            }
        }

        private static boolean setImitate(Mc264Adapter ad, int dim, BlockPos pos, int stateId, int flags, int ownerSlot) {
            byte[] in = new byte[32];
            HostCallCodec.putLe32(in, 0, dim);
            HostCallCodec.putLe32(in, 4, pos.getX());
            HostCallCodec.putLe32(in, 8, pos.getY());
            HostCallCodec.putLe32(in, 12, pos.getZ());
            HostCallCodec.putLe32(in, 16, stateId);
            HostCallCodec.putLe32(in, 20, Float.floatToRawIntBits(0.0f));
            HostCallCodec.putLe32(in, 24, flags);
            HostCallCodec.putLe32(in, 28, ownerSlot);
            byte[] out = new byte[1];
            return Mc264BlockExtras.handleHostCall(ad, HostCallCodec.HC_SET_BLOCK_IMITATE, in, in.length, out, out.length) == 1
                && out[0] == 1;
        }

        private static final class ImitateLevel extends ServerLevel {
            Map<Long, BlockState> blocks;
            ImitateLevel() { super(null, null, null, null, null, null, null, false); }
            @Override public ResourceKey<Level> dimension() { return Level.OVERWORLD; }
            @Override public boolean isClientSide() { return false; }
            @Override public int getHeight() { return HEIGHT; }
            @Override public int getMinY() { return MIN_Y; }
            @Override public BlockState getBlockState(BlockPos pos) {
                BlockState s = blocks.get(pos.asLong());
                return s != null ? s : Blocks.AIR.defaultBlockState();
            }
            @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
        }

        private static ImitateLevel allocateImitateLevel() throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);
            ImitateLevel lvl = (ImitateLevel) alloc.invoke(unsafe, ImitateLevel.class);
            lvl.blocks = new HashMap<>();
            return lvl;
        }

        private static LightChunkGetter makeMapLightChunkGetter(ImitateLevel lvl) {
            ChunkSkyLightSources skySources = new ChunkSkyLightSources(OVERWORLD_HEIGHT);
            LightChunk singleChunk = new LightChunk() {
                @Override public void findBlockLightSources(BiConsumer<BlockPos, BlockState> consumer) {
                    for (Map.Entry<Long, BlockState> e : lvl.blocks.entrySet()) {
                        if (e.getValue().getLightEmission() > 0) consumer.accept(BlockPos.of(e.getKey()), e.getValue());
                    }
                }
                @Override public ChunkSkyLightSources getSkyLightSources() { return skySources; }
                @Override public BlockEntity getBlockEntity(BlockPos pos) { return null; }
                @Override public BlockState getBlockState(BlockPos pos) { return lvl.getBlockState(pos); }
                @Override public FluidState getFluidState(BlockPos pos) { return lvl.getFluidState(pos); }
                @Override public int getHeight() { return HEIGHT; }
                @Override public int getMinY() { return MIN_Y; }
            };
            return new LightChunkGetter() {
                @Override public LightChunk getChunkForLighting(int cx, int cz) { return (cx == 0 && cz == 0) ? singleChunk : null; }
                @Override public BlockGetter getLevel() { return lvl; }
            };
        }

        private static void deleteTreeQuiet(Path root) {
            if (root == null || !Files.exists(root)) return;
            try (var walk = Files.walk(root)) {
                walk.sorted(Collections.reverseOrder()).forEach(path -> {
                    try { Files.deleteIfExists(path); } catch (Exception ignored) {}
                });
            } catch (Exception ignored) {}
        }

        private static final class StubChunkMap extends ChunkMap {
            StubChunkMap() {
                super(null, null, null, null, null, null, null, null, null, null, 0, false);
            }

            @Override
            protected IntSupplier getChunkQueueLevel(long chunkPos) {
                return () -> 33;
            }
        }

        private static ChunkMap allocateStubChunkMap() throws Exception {
            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            Field uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            Method alloc = unsafeCls.getMethod("allocateInstance", Class.class);
            return (ChunkMap) alloc.invoke(unsafe, StubChunkMap.class);
        }

        private static LightChunkGetter makeChunkGetter(ProtoChunk[] chunks, Set<String> notifs) {
            return new LightChunkGetter() {
                @Override
                public LightChunk getChunkForLighting(int cx, int cz) {
                    if (cx < -1 || cx > 1 || cz < -1 || cz > 1) return null;
                    return chunks[(cz + 1) * 3 + (cx + 1)];
                }

                @Override
                public void onLightUpdate(LightLayer layer, SectionPos pos) {
                    if (notifs != null) {
                        notifs.add(layer.name() + ":" + pos.asLong());
                    }
                }

                @Override
                public BlockGetter getLevel() {
                    return new BlockGetter() {
                        @Override public BlockEntity getBlockEntity(BlockPos p) { return null; }
                        @Override public BlockState getBlockState(BlockPos p) {
                            int cx = p.getX() >> 4, cz = p.getZ() >> 4;
                            if (cx < -1 || cx > 1 || cz < -1 || cz > 1) return Blocks.AIR.defaultBlockState();
                            return chunks[(cz + 1) * 3 + (cx + 1)].getBlockState(p);
                        }
                        @Override public FluidState getFluidState(BlockPos p) { return getBlockState(p).getFluidState(); }
                        @Override public int getHeight() { return HEIGHT; }
                        @Override public int getMinY() { return MIN_Y; }
                    };
                }
            };
        }

        private static void drainThreaded(ThreadedLevelLightEngine opt) throws Exception {
            List<CompletableFuture<?>> futures = new ArrayList<>(9);
            for (int cz = -1; cz <= 1; cz++) {
                for (int cx = -1; cx <= 1; cx++) {
                    futures.add(opt.waitForPendingTasks(cx, cz));
                }
            }
            CompletableFuture<Void> all = CompletableFuture.allOf(futures.toArray(CompletableFuture<?>[]::new));
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15);
            while (!all.isDone()) {
                opt.tryScheduleUpdate();
                if (System.nanoTime() > deadline) {
                    throw new AssertionError("Timed out draining ThreadedLevelLightEngine");
                }
                Thread.sleep(1);
            }
            all.join();
        }

        private static void setBlock(
            ProtoChunk chunk, LevelChunkSection[] sections, int lx, int y, int lz, BlockState state
        ) {
            int si = (y >> 4) - chunk.getMinSectionY();
            sections[si].setBlockState(lx, y & 15, lz, state, false);
        }

        private static PalettedContainerFactory createMinimalFactory() {
            Strategy<BlockState> blockStrategy = Strategy.createForBlockStates(Block.BLOCK_STATE_REGISTRY);
            Holder<Biome> dummyBiome = Holder.direct(null);
            IdMap<Holder<Biome>> biomeIdMap = new IdMap<>() {
                @Override public int getId(Holder<Biome> v) { return 0; }
                @Override public Holder<Biome> byId(int id) { return dummyBiome; }
                @Override public int size() { return 1; }
                @Override public Iterator<Holder<Biome>> iterator() {
                    return Collections.singletonList(dummyBiome).iterator();
                }
            };
            Strategy<Holder<Biome>> biomeStrategy = Strategy.createForBiomes(biomeIdMap);
            return new PalettedContainerFactory(
                blockStrategy, Blocks.AIR.defaultBlockState(), null,
                dummyBiome, biomeStrategy, null, biomeStrategy, null);
        }
    }

    public static void main(String[] args) throws Throwable {
        testCompileOnlyStateAndClassload();
        if (hasBootstrapRuntimeDeps()) {
            // Verify EngineScratch inline 27-bit secAffMask markAffected / markAffectedStrip parity
            // against SectionPos.aroundAndAtBlockPos across all interior, face, edge, and corner cases.
            LightAccelRuntime.EngineScratch sc = new LightAccelRuntime.EngineScratch();
            int[][] testCoords = {
                { 8, 24, 8 },   // interior
                { 0, 24, 8 },   // west face
                { 15, 24, 8 },  // east face
                { 8, 16, 8 },   // bottom face
                { 8, 31, 8 },   // top face
                { 8, 24, 0 },   // north face
                { 8, 24, 15 },  // south face
                { 15, 16, 15 }, // corner crossing X, Y, Z boundaries
                { -1, -1, -1 }, // negative corner
                { -16, 31, 0 }  // negative edge + top face
            };
            for (int[] c : testCoords) {
                LongOpenHashSet expected = new LongOpenHashSet();
                SectionPos.aroundAndAtBlockPos(c[0], c[1], c[2], expected::add);
                LongOpenHashSet actual = new LongOpenHashSet();
                sc.clearCaches();
                int sx = c[0] >> 4, sy = c[1] >> 4, sz = c[2] >> 4;
                int slot = LightAccelRuntime.EngineScratch.secSlot(sx, sy, sz);
                long sk = SectionPos.asLong(sx, sy, sz);
                sc.secKey[slot] = sk;
                sc.secUsed[sc.secUsedCount++] = (short) slot;
                sc.markAffected(actual, slot, sk, c[0], c[1], c[2]);
                // Second identical call exercises the secAffMask bit hit path.
                sc.markAffected(actual, slot, sk, c[0], c[1], c[2]);
                check(actual.equals(expected),
                    "markAffected matches SectionPos.aroundAndAtBlockPos at (" + c[0] + "," + c[1] + "," + c[2] + ")");
            }
            LongOpenHashSet stripExpected = new LongOpenHashSet();
            for (int y = 16; y <= 31; y++) {
                SectionPos.aroundAndAtBlockPos(15, y, 0, stripExpected::add);
            }
            final class CountingAffSet extends LongOpenHashSet {
                private static final long serialVersionUID = 1L;
                int adds;
                @Override public boolean add(long k) { adds++; return super.add(k); }
            }
            CountingAffSet stripActual = new CountingAffSet();
            sc.clearCaches();
            int stripSlot = LightAccelRuntime.EngineScratch.secSlot(0, 1, 0);
            long stripSk = SectionPos.asLong(0, 1, 0);
            sc.secKey[stripSlot] = stripSk;
            sc.secUsed[sc.secUsedCount++] = (short) stripSlot;
            sc.markAffectedStrip(stripActual, stripSlot, stripSk, 15, 0, 16, 31, true);
            check(stripActual.equals(stripExpected) && stripActual.adds == stripExpected.size(),
                "markAffectedStrip edge column matches SectionPos with zero duplicate adds");

            // #3584: Coalesce repeated strip and single-block markings through secAffMask[s]
            // across positive/negative sections, partial strips, corners, interleaving, and
            // multi-pass clearCaches() / slot eviction.
            for (int[] sec : new int[][] { { 0, 1, 0 }, { -2, -1, -3 } }) {
                int sx = sec[0], sy = sec[1], sz = sec[2];
                int bx = sx << 4, by = sy << 4, bz = sz << 4;
                long sk = SectionPos.asLong(sx, sy, sz);
                for (int side : new int[] { 1, 14, 16 }) {
                    int lo = (16 - side) / 2, hi = lo + side;
                    LongOpenHashSet exp = new LongOpenHashSet();
                    CountingAffSet act = new CountingAffSet();
                    sc.clearCaches();
                    int slot = LightAccelRuntime.EngineScratch.secSlot(sx, sy, sz);
                    sc.secKey[slot] = sk;
                    sc.secUsed[sc.secUsedCount++] = (short) slot;
                    for (int lz = lo; lz < hi; lz++) {
                        for (int lx = lo; lx < hi; lx++) {
                            boolean edge = lx == 0 || lx == 15 || lz == 0 || lz == 15;
                            sc.markAffectedStrip(act, slot, sk, bx + lx, bz + lz, by, by + 15, edge);
                            SectionPos.aroundAndAtBlockPos(bx + lx, by, bz + lz, exp::add);
                            SectionPos.aroundAndAtBlockPos(bx + lx, by + 15, bz + lz, exp::add);
                        }
                    }
                    int want = side == 16 ? 27 : 3;
                    check(act.equals(exp) && act.size() == want && act.adds == want,
                        "strip coalesce side=" + side + " sec=(" + sx + "," + sy + "," + sz + ") adds=" + act.adds);
                }
                // Partial strips interleaved with single-block markAffected on the same slot.
                LongOpenHashSet pExp = new LongOpenHashSet();
                CountingAffSet pAct = new CountingAffSet();
                sc.clearCaches();
                int slot = LightAccelRuntime.EngineScratch.secSlot(sx, sy, sz);
                sc.secKey[slot] = sk;
                sc.secUsed[sc.secUsedCount++] = (short) slot;
                int[][] spans = { { 5, 5, 3, 10 }, { 5, 5, 0, 5 }, { 0, 5, 12, 15 }, { 15, 15, 0, 0 }, { 0, 15, 15, 15 } };
                for (int[] sp : spans) {
                    int x = bx + sp[0], z = bz + sp[1], yLo = by + sp[2], yHi = by + sp[3];
                    boolean edge = sp[0] == 0 || sp[0] == 15 || sp[1] == 0 || sp[1] == 15;
                    sc.markAffectedStrip(pAct, slot, sk, x, z, yLo, yHi, edge);
                    sc.markAffected(pAct, slot, sk, x, yLo, z);
                    sc.markAffected(pAct, slot, sk, x, yHi, z);
                    for (int y = yLo; y <= yHi; y++) {
                        SectionPos.aroundAndAtBlockPos(x, y, z, pExp::add);
                    }
                }
                check(pAct.equals(pExp) && pAct.adds == pExp.size(),
                    "partial strips + markAffected parity with zero duplicate adds");
                // Simulated eviction resets secAffMask[slot] and re-populates a fresh set.
                sc.secAffMask[slot] = 0;
                CountingAffSet afterEvict = new CountingAffSet();
                sc.markAffectedStrip(afterEvict, slot, sk, bx + 5, bz + 5, by, by + 15, false);
                check(afterEvict.size() == 3 && afterEvict.adds == 3, "evicted slot re-adds all 3 neighbors");
            }

            // #3632: updateSkyColumnFast delays the 4 neighbor source-height reads until a column
            // actually writes a new 15 at ay != lowestY (0 neighbor reads and 0 adjacent-chunk
            // lookups on already-lit columns or 1-block openings at lowestY).
            {
                final int[] cnt = new int[3]; // [reads, adjReads, chunkLookups]
                final class SkyGridChunk implements net.minecraft.world.level.chunk.LightChunkGetter,
                    net.minecraft.world.level.chunk.LightChunk {
                    final SkyGridChunk[] grid;
                    final net.minecraft.world.level.lighting.ChunkSkyLightSources sky;
                    SkyGridChunk(SkyGridChunk[] grid, int cx, int cz, int y) {
                        this.grid = grid;
                        grid[(cz + 1) * 3 + (cx + 1)] = this;
                        this.sky = new net.minecraft.world.level.lighting.ChunkSkyLightSources(this) {
                            @Override public int getLowestSourceY(int x, int z) {
                                cnt[0]++;
                                if (cx != 0 || cz != 0) cnt[1]++;
                                return y;
                            }
                        };
                    }
                    @Override public net.minecraft.world.level.chunk.LightChunk getChunkForLighting(int x, int z) {
                        cnt[2]++;
                        return grid[(z + 1) * 3 + (x + 1)];
                    }
                    @Override public net.minecraft.world.level.BlockGetter getLevel() { return this; }
                    @Override public int getHeight() { return 16; }
                    @Override public int getMinY() { return 0; }
                    @Override public net.minecraft.world.level.lighting.ChunkSkyLightSources getSkyLightSources() { return sky; }
                    @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos p) { throw new AssertionError(); }
                    @Override public net.minecraft.world.level.block.state.BlockState getBlockState(BlockPos p) { throw new AssertionError(); }
                    @Override public net.minecraft.world.level.material.FluidState getFluidState(BlockPos p) { throw new AssertionError(); }
                    @Override public void findBlockLightSources(java.util.function.BiConsumer<BlockPos, net.minecraft.world.level.block.state.BlockState> f) {}
                }
                final class SkyStorageView extends net.minecraft.world.level.lighting.SkyLightSectionStorage {
                    SkyStorageView() { super(null); }
                    net.minecraft.world.level.lighting.DataLayerStorageMap<?> map() { return updatingSectionData; }
                }
                var sMap = new SkyStorageView().map();
                var hsc = new LightAccelRuntime.EngineScratch();
                var hcow = new LightAccelRuntime.CowBuckets();
                var hChanged = new LongOpenHashSet();
                var hAff = new LongOpenHashSet();
                var hCols = new LongOpenHashSet();
                var hTop = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
                var hNodes = new LongOpenHashSet();
                long hsk = SectionPos.asLong(0, 0, 0);
                hCols.add(hsk);
                hTop.put(hsk, 1);

                SkyGridChunk[] g12 = new SkyGridChunk[9];
                for (int cz = -1; cz <= 1; cz++) for (int cx = -1; cx <= 1; cx++) {
                    new SkyGridChunk(g12, cx, cz, (cx == 0 && cz == 0) ? 0 : 12);
                }
                // Lit 16x16: 256 central reads, 0 adjacent reads, 1 chunk lookup, layer untouched.
                DataLayer litLayer = new DataLayer(15);
                hcow.put(hsk, litLayer);
                for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) hNodes.add(BlockPos.asLong(x, 1, z));
                java.util.Arrays.fill(cnt, 0);
                LightAccelRuntime.skyCheckNodes(hsc, g12[4], sMap, hcow, hChanged, hAff, hCols, hTop, 0, hNodes);
                check(cnt[0] == 256 && cnt[1] == 0 && cnt[2] == 1 && hcow.get(hsk) == litLayer
                    && hChanged.isEmpty() && hAff.isEmpty() && hsc.incT == 512 && hsc.decT == 512,
                    "lit 16x16 skips all neighbor height reads (reads=" + cnt[0] + " adj=" + cnt[1] + " chunks=" + cnt[2] + ")");
                hsc.incH = hsc.incT; hsc.decH = hsc.decT; hsc.clearCaches();

                // 1-block-tall dark opening strictly at ay == lowestY (0) on a corner: still 0 neighbor reads.
                DataLayer oneDark = new DataLayer(15);
                oneDark.set(0, 0, 0, 0);
                hcow.put(hsk, oneDark);
                hNodes.add(BlockPos.asLong(0, 1, 0));
                java.util.Arrays.fill(cnt, 0);
                LightAccelRuntime.skyCheckNodes(hsc, g12[4], sMap, hcow, hChanged, hAff, hCols, hTop, 0, hNodes);
                check(cnt[0] == 1 && cnt[1] == 0 && cnt[2] == 1 && hsc.incT == 4 && hcow.get(hsk).get(0, 0, 0) == 15,
                    "1-block dark corner at lowestY skips neighbor reads and queues source");
                hChanged.clear(); hAff.clear(); hsc.incH = hsc.incT; hsc.decH = hsc.decT; hsc.clearCaches();

                // Dark corner with edgeY=12: reads neighbors once and queues 13 increases (1 node + 12 strip).
                hcow.put(hsk, new DataLayer());
                hNodes.add(BlockPos.asLong(0, 1, 0));
                java.util.Arrays.fill(cnt, 0);
                LightAccelRuntime.skyCheckNodes(hsc, g12[4], sMap, hcow, hChanged, hAff, hCols, hTop, 0, hNodes);
                check(cnt[0] == 5 && cnt[1] == 2 && cnt[2] == 3 && hsc.incT == 26,
                    "dark corner edgeY=12 reads 4 neighbors once and queues 13 increases, got incT=" + hsc.incT);
                hChanged.clear(); hAff.clear(); hsc.incH = hsc.incT; hsc.decH = hsc.decT; hsc.clearCaches();

                // Dark corner with missing (null) adjacent chunks: falls back to MIN_VALUE and queues 2 increases.
                SkyGridChunk[] gMissing = new SkyGridChunk[9];
                new SkyGridChunk(gMissing, 0, 0, 0);
                hcow.put(hsk, new DataLayer());
                hNodes.add(BlockPos.asLong(0, 1, 0));
                java.util.Arrays.fill(cnt, 0);
                LightAccelRuntime.skyCheckNodes(hsc, gMissing[4], sMap, hcow, hChanged, hAff, hCols, hTop, 0, hNodes);
                check(cnt[0] == 3 && cnt[1] == 0 && hsc.incT == 4,
                    "dark corner with missing adjacent chunks falls back cleanly, got incT=" + hsc.incT);
                hsc.incH = hsc.incT; hsc.decH = hsc.decT; hsc.clearCaches();

                // #3729: Simultaneous 16x16 skylight openings 8/16 chunks apart on X or Z (including
                // negative coordinates) keep secBytes and secAffMask resident via XOR buddies,
                // avoiding redundant changed/affected set insertions.
                final class GapFlat implements net.minecraft.world.level.chunk.LightChunkGetter,
                    net.minecraft.world.level.chunk.LightChunk {
                    final net.minecraft.world.level.lighting.ChunkSkyLightSources sky =
                        new net.minecraft.world.level.lighting.ChunkSkyLightSources(this) {
                            @Override public int getLowestSourceY(int x, int z) { return 0; }
                        };
                    @Override public net.minecraft.world.level.chunk.LightChunk getChunkForLighting(int x, int z) { return this; }
                    @Override public net.minecraft.world.level.BlockGetter getLevel() { return this; }
                    @Override public int getHeight() { return 16; }
                    @Override public int getMinY() { return 0; }
                    @Override public net.minecraft.world.level.lighting.ChunkSkyLightSources getSkyLightSources() { return sky; }
                    @Override public net.minecraft.world.level.block.entity.BlockEntity getBlockEntity(BlockPos p) { throw new AssertionError(); }
                    @Override public net.minecraft.world.level.block.state.BlockState getBlockState(BlockPos p) { throw new AssertionError(); }
                    @Override public net.minecraft.world.level.material.FluidState getFluidState(BlockPos p) { throw new AssertionError(); }
                    @Override public void findBlockLightSources(java.util.function.BiConsumer<BlockPos, net.minecraft.world.level.block.state.BlockState> f) {}
                }
                GapFlat gf = new GapFlat();
                DataLayer gDark = new DataLayer();
                for (int[] gap : new int[][] { { 8, 0 }, { -8, 0 }, { 16, 0 }, { 0, 8 }, { 0, -8 } }) {
                    var gCow = new LightAccelRuntime.CowBuckets();
                    var gChg = new CountingAffSet();
                    var gAff = new CountingAffSet();
                    var gCols = new LongOpenHashSet();
                    var gTop = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
                    var gNodes = new LongOpenHashSet(512);
                    long[] gKeys = { SectionPos.asLong(0, 0, 0), SectionPos.asLong(gap[0], 0, gap[1]) };
                    for (int a = 0; a < 2; a++) {
                        gCols.add(gKeys[a]);
                        gTop.put(gKeys[a], 1);
                        gCow.put(gKeys[a], gDark);
                        for (int z = 0; z < 16; z++) for (int x = 0; x < 16; x++) {
                            gNodes.add(BlockPos.asLong(a * gap[0] * 16 + x, 1, a * gap[1] * 16 + z));
                        }
                    }
                    LightAccelRuntime.skyCheckNodes(hsc, gf, sMap, gCow, gChg, gAff, gCols, gTop, 0, gNodes);
                    check(gChg.size() == 2 && gChg.adds == 2 && gAff.size() == 54 && gAff.adds == 54,
                        "8-chunk gap (" + gap[0] + "," + gap[1] + ") avoids eviction: chg=" + gChg.adds + " aff=" + gAff.adds);
                    hsc.incH = hsc.incT; hsc.decH = hsc.decT; hsc.clearCaches();
                }
            }

            // #3097: scanBlockEmitBits packed-word scan matches voxel-by-voxel order for 5..8 bits,
            // skips unused trailing lanes in the final word, and handles emissive palette entry 0.
            for (int width : new int[] { 5, 6, 7, 8 }) {
                SimpleBitStorage sbs = new SimpleBitStorage(width, 4096);
                long[] entries = new long[256];
                int palSize = Math.min(256, 1 << width);
                entries[1] = 11L;
                entries[palSize - 1] = 15L;
                int[] hot = { 0, 1, 11, 12, 13, 255, 256, 2047, 4091, 4092, 4095 };
                for (int hi = 0; hi < hot.length; hi++) {
                    sbs.set(hot[hi], (hi & 1) == 0 ? 1 : (palSize - 1));
                }
                // Dirty unused padding bits in the final word (must never be emitted).
                int vpl = 64 / width;
                int tailLanes = 4096 % vpl;
                if (tailLanes != 0) {
                    long[] raw = sbs.getRaw();
                    raw[raw.length - 1] |= (-1L) << (tailLanes * width);
                }
                LongArrayFIFOQueue got = new LongArrayFIFOQueue();
                LightAccelRuntime.scanBlockEmitBits(sbs, entries, palSize, got, -32, 64, 16);
                check(got.size() == hot.length * 2, "scanBlockEmitBits count width=" + width);
                for (int hi = 0; hi < hot.length; hi++) {
                    int p = hot[hi];
                    long wantPos = BlockPos.asLong(-32 | (p & 15), 64 | (p >>> 8), 16 | ((p >>> 4) & 15));
                    long wantE = (hi & 1) == 0 ? 11L : 15L;
                    check(got.dequeueLong() == wantPos && got.dequeueLong() == wantE,
                        "scanBlockEmitBits order width=" + width + " idx=" + p);
                }
                // Palette entry 0 emissive: every zero cell (and no padding lane) must be emitted.
                SimpleBitStorage sbsZero = new SimpleBitStorage(width, 4096);
                sbsZero.fill(2);
                sbsZero.set(0, 0);
                sbsZero.set(123, 0);
                sbsZero.set(4095, 0);
                long[] zEntries = new long[256];
                zEntries[0] = 9L;
                got.clear();
                LightAccelRuntime.scanBlockEmitBits(sbsZero, zEntries, palSize, got, 0, 0, 0);
                check(got.size() == 6, "scanBlockEmitBits emissive palette 0 count width=" + width);
                for (int p : new int[] { 0, 123, 4095 }) {
                    long wantPos = BlockPos.asLong(p & 15, p >>> 8, (p >>> 4) & 15);
                    check(got.dequeueLong() == wantPos && got.dequeueLong() == 9L,
                        "scanBlockEmitBits emissive palette 0 pos=" + p);
                }
                // All-zero section with emissive palette 0 emits exactly 4096 entries (no padding).
                SimpleBitStorage allZero = new SimpleBitStorage(width, 4096);
                got.clear();
                LightAccelRuntime.scanBlockEmitBits(allZero, zEntries, palSize, got, 0, 0, 0);
                check(got.size() == 4096 * 2, "scanBlockEmitBits all-zero emissive palette 0 width=" + width);
            }

            // #3261: Wide flushes (65..256 chunks) keep active[] and byChunk warm for
            // ACTIVE_GRACE_FLUSHES quiet flushes, shrink once cold, and shrink immediately above 256.
            {
                final class StubTlle extends net.minecraft.server.level.ThreadedLevelLightEngine implements LightStateHolder {
                    Object s;
                    int tasks;
                    StubTlle() {
                        super(new net.minecraft.world.level.chunk.LightChunkGetter() {
                            @Override public net.minecraft.world.level.chunk.LightChunk getChunkForLighting(int x, int z) { return null; }
                            @Override public net.minecraft.world.level.BlockGetter getLevel() { return net.minecraft.world.level.EmptyBlockGetter.INSTANCE; }
                        }, null, false, null, null);
                    }
                    @Override public Object marrow$getLightState() { return s; }
                    @Override public void marrow$setLightState(Object v) { s = v; }
                    @Override public Object marrow$lightTasks() { throw new AssertionError(); }
                    @Override public void marrow$addPreUpdateTask(int x, int z, Runnable r) { tasks++; r.run(); }
                    @Override public int marrow$superRunLightUpdates() { throw new AssertionError(); }
                    @Override public void marrow$superCheckBlock(Object p) {}
                }
                boolean prevLa = LightAccelState.lightAccel;
                LightAccelState.lightAccel = true;
                try {
                    StubTlle eng = new StubTlle();
                    for (int i = 0; i < 65; i++) {
                        check(LightAccelRuntime.onThreadedCheckBlock(eng, new BlockPos(i * 16, 64, 0)), "wide check " + i);
                    }
                    LightAccelRuntime.onThreadedFlush(eng);
                    check(eng.tasks == 65, "wide flush submits 65 tasks");
                    LightAccelRuntime.ThreadedState ts = (LightAccelRuntime.ThreadedState) eng.s;
                    Object warmArr = ts.active;
                    check(ts.active.length == 128, "65-chunk flush retains 128-slot active array");
                    for (int q = 1; q < LightAccelRuntime.ACTIVE_GRACE_FLUSHES; q++) {
                        LightAccelRuntime.onThreadedCheckBlock(eng, new BlockPos(0, 64, 0));
                        LightAccelRuntime.onThreadedFlush(eng);
                        check(ts.active == warmArr, "active array stays warm on quiet flush " + q);
                    }
                    LightAccelRuntime.onThreadedCheckBlock(eng, new BlockPos(0, 64, 0));
                    LightAccelRuntime.onThreadedFlush(eng);
                    check(ts.active.length == 16, "active array shrinks back to 16 after grace window");
                    for (int i = 0; i < LightAccelRuntime.ACTIVE_MAX_WARM_CAP + 1; i++) {
                        LightAccelRuntime.onThreadedCheckBlock(eng, new BlockPos(i * 16, 64, 0));
                    }
                    LightAccelRuntime.onThreadedFlush(eng);
                    check(ts.active.length == 16, "active array shrinks immediately above ACTIVE_MAX_WARM_CAP");
                    LightAccelRuntime.onThreadedClose(eng);

                    // #3520: Adaptive warm-tier bitset pool (32..256) and bucket pool (32..128)
                    // retain recurring multi-section/multi-chunk working sets, suppress duplicates,
                    // cap warm-tier bucket key arrays, cool back to 32 after POOL_GRACE_FLUSHES
                    // sparse flushes, cap spikes at MAX_WARM_POOLED_*, and release on close.
                    final java.util.List<Long> seen = new java.util.ArrayList<>();
                    final class RecordingTlle extends net.minecraft.server.level.ThreadedLevelLightEngine implements LightStateHolder {
                        Object s;
                        int tasks;
                        RecordingTlle() {
                            super(new net.minecraft.world.level.chunk.LightChunkGetter() {
                                @Override public net.minecraft.world.level.chunk.LightChunk getChunkForLighting(int x, int z) { return null; }
                                @Override public net.minecraft.world.level.BlockGetter getLevel() { return net.minecraft.world.level.EmptyBlockGetter.INSTANCE; }
                            }, null, false, null, null);
                        }
                        @Override public Object marrow$getLightState() { return s; }
                        @Override public void marrow$setLightState(Object v) { s = v; }
                        @Override public Object marrow$lightTasks() { throw new AssertionError(); }
                        @Override public void marrow$addPreUpdateTask(int x, int z, Runnable r) { tasks++; r.run(); }
                        @Override public int marrow$superRunLightUpdates() { throw new AssertionError(); }
                        @Override public void marrow$superCheckBlock(Object p) { seen.add(((BlockPos) p).asLong()); }
                    }
                    RecordingTlle peng = new RecordingTlle();
                    // 8 chunks x 16 sections x 4 distinct positions (512 total) + duplicates.
                    for (int pass = 0; pass < 2; pass++) {
                        seen.clear();
                        peng.tasks = 0;
                        for (int c = 0; c < 8; c++) {
                            for (int i = 0; i < 64; i++) {
                                BlockPos p = new BlockPos((c & 3) * 16 + (i & 15), (i & 15) * 16, (c >>> 2) * 16 + (i >>> 4));
                                LightAccelRuntime.onThreadedCheckBlock(peng, p);
                                if ((i & 3) == 0) {
                                    LightAccelRuntime.onThreadedCheckBlock(peng, p);
                                }
                            }
                        }
                        LightAccelRuntime.onThreadedFlush(peng);
                        check(peng.tasks == 8 && seen.size() == 512, "8x16 flush dedups cleanly pass=" + pass);
                        check(seen.get(0) == new BlockPos(0, 0, 0).asLong()
                            && seen.get(511) == new BlockPos(3 * 16 + 15, 15 * 16, 16 + 3).asLong(),
                            "8x16 flush preserves exact position and callback order pass=" + pass);
                    }
                    LightAccelRuntime.ThreadedState pts = (LightAccelRuntime.ThreadedState) peng.s;
                    check(pts.bitsetPoolSize == 128, "8x16 retains 128 pooled bitsets, got " + pts.bitsetPoolSize);
                    // Cool back to 32 after POOL_GRACE_FLUSHES sparse flushes.
                    for (int q = 1; q < LightAccelRuntime.POOL_GRACE_FLUSHES; q++) {
                        LightAccelRuntime.onThreadedCheckBlock(peng, new BlockPos(0, 64, 0));
                        LightAccelRuntime.onThreadedFlush(peng);
                        check(pts.bitsetPoolSize == 128, "bitset pool stays warm on sparse flush " + q);
                    }
                    LightAccelRuntime.onThreadedCheckBlock(peng, new BlockPos(0, 64, 0));
                    LightAccelRuntime.onThreadedFlush(peng);
                    check(pts.bitsetPoolSize == LightAccelRuntime.MAX_POOLED_BITSETS
                        && pts.bitsetPool.length == LightAccelRuntime.MAX_POOLED_BITSETS,
                        "bitset pool cools back to base 32 after grace window");
                    // Spike above MAX_WARM_POOLED_BITSETS (20 chunks x 16 sections = 320) stays capped at 256.
                    for (int c = 0; c < 20; c++) {
                        for (int i = 0; i < 32; i++) {
                            LightAccelRuntime.onThreadedCheckBlock(peng, new BlockPos(c * 16 + (i & 15), (i & 15) * 16, i >>> 4));
                        }
                    }
                    LightAccelRuntime.onThreadedFlush(peng);
                    check(pts.bitsetPoolSize == LightAccelRuntime.MAX_WARM_POOLED_BITSETS,
                        "bitset pool caps spike at MAX_WARM_POOLED_BITSETS, got " + pts.bitsetPoolSize);
                    // Warm-tier bucket pool: 64 chunks with 128 checks each (> MAX_WARM_BUCKET_KEYS)
                    // retains 64 buckets, drops oversized keys/extraSecBits on slots >= 32, cools, and clears on close.
                    for (int c = 0; c < 64; c++) {
                        for (int i = 0; i < 128; i++) {
                            LightAccelRuntime.onThreadedCheckBlock(peng, new BlockPos(c * 16 + (i & 15), 64, i >>> 4));
                        }
                    }
                    LightAccelRuntime.onThreadedFlush(peng);
                    check(pts.bucketPoolSize == 64, "bucket pool retains 64 buckets, got " + pts.bucketPoolSize);
                    boolean warmCompact = true;
                    for (int i = LightAccelRuntime.MAX_POOLED_BUCKETS; i < pts.bucketPoolSize; i++) {
                        LightAccelRuntime.ChunkBucket wb = pts.bucketPool[i];
                        if ((wb.keys != null && wb.keys.length > LightAccelRuntime.MAX_WARM_BUCKET_KEYS)
                            || wb.extraSecBits != null) {
                            warmCompact = false;
                        }
                    }
                    check(warmCompact, "warm-tier pooled buckets drop oversized keys and extraSecBits");
                    for (int q = 0; q < LightAccelRuntime.POOL_GRACE_FLUSHES; q++) {
                        LightAccelRuntime.onThreadedCheckBlock(peng, new BlockPos(0, 64, 0));
                        LightAccelRuntime.onThreadedFlush(peng);
                    }
                    check(pts.bucketPoolSize == LightAccelRuntime.MAX_POOLED_BUCKETS
                        && pts.bucketPool.length == LightAccelRuntime.MAX_POOLED_BUCKETS,
                        "bucket pool cools back to base 32 after grace window");
                    // Re-warm and confirm onThreadedClose releases everything and resets backing arrays.
                    for (int c = 0; c < 48; c++) {
                        LightAccelRuntime.onThreadedCheckBlock(peng, new BlockPos(c * 16, 64, 0));
                    }
                    LightAccelRuntime.onThreadedFlush(peng);
                    LightAccelRuntime.onThreadedClose(peng);
                    check(pts.bitsetPoolSize == 0 && pts.bitsetPool.length == LightAccelRuntime.MAX_POOLED_BITSETS
                        && pts.bucketPoolSize == 0 && pts.bucketPool.length == LightAccelRuntime.MAX_POOLED_BUCKETS,
                        "onThreadedClose releases warm-tier pools and resets backing lengths");
                } finally {
                    LightAccelState.lightAccel = prevLa;
                }
            }

            // #3262: EngineScratch.getChunk keeps elongated strips (up to 64x3 and 3x32) and
            // unaligned 16x16 squares resident with zero repeat misses, caches nulls, and resets
            // buddy slots cleanly in clearCaches().
            {
                final int[] calls = { 0 };
                net.minecraft.world.level.chunk.LightChunkGetter getter =
                    new net.minecraft.world.level.chunk.LightChunkGetter() {
                        @Override public net.minecraft.world.level.chunk.LightChunk getChunkForLighting(int x, int z) {
                            calls[0]++;
                            return null;
                        }
                        @Override public net.minecraft.world.level.BlockGetter getLevel() { throw new AssertionError(); }
                    };
                LightAccelRuntime.EngineScratch csc = new LightAccelRuntime.EngineScratch();
                for (int z = -1; z <= 1; z++) {
                    for (int x = -32; x < 32; x++) {
                        check(csc.getChunk(getter, x, z) == null, "64x3 cold null");
                    }
                }
                check(calls[0] == 192, "64x3 cold calls == 192");
                calls[0] = 0;
                for (int z = -1; z <= 1; z++) {
                    for (int x = -32; x < 32; x++) {
                        check(csc.getChunk(getter, x, z) == null, "64x3 warm null");
                    }
                }
                check(calls[0] == 0, "64x3 repeat calls == 0");
                csc.clearCaches();
                check(csc.chkUsedCount == 0, "clearCaches resets chkUsedCount");
                for (int z = -5; z < 11; z++) {
                    for (int x = -5; x < 11; x++) {
                        csc.getChunk(getter, x, z);
                    }
                }
                check(calls[0] == 256, "unaligned 16x16 cold calls == 256 after clearCaches");
                calls[0] = 0;
                for (int z = -5; z < 11; z++) {
                    for (int x = -5; x < 11; x++) {
                        csc.getChunk(getter, x, z);
                    }
                }
                check(calls[0] == 0, "unaligned 16x16 repeat calls == 0");
            }

            boolean threaded = BootstrapRunner.run();
            System.out.println("[LightAccelParityTest] PASS (" + checks
                + " checks, bootstrap=true, agentThreaded=" + threaded + ")");
        } else {
            System.out.println("[LightAccelParityTest] PASS (" + checks + " checks, bootstrap=false)");
        }
    }
}
