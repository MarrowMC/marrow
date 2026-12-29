package com.marrow.mc264;

import com.marrow.hostcore.Mc264TerrainHooks.TaskQueueAccess;
import com.marrow.hostcore.Mc264TerrainHooks.TaskStateAccess;
import it.unimi.dsi.fastutil.objects.ObjectArrayList;
import java.util.ArrayDeque;
import java.util.Arrays;
import java.util.Deque;
import java.util.List;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.client.renderer.chunk.CompiledSectionMesh;
import net.minecraft.client.renderer.chunk.SectionMesh;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.chunk.VisGraph;
import net.minecraft.client.renderer.chunk.VisibilitySet;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Direct-typed unit and parity tests for {@link ClientArrivalAccel}:
 * <ol>
 *   <li>Time-budgeted {@code ClientLevel.pollLightUpdates()} floor, cap, FIFO order, and bare-Marrow gate.</li>
 *   <li>Bit-for-bit parity of {@link ClientArrivalAccel#computeVisibilityBitsFromOpaque} against
 *       vanilla {@link VisGraph#resolve()} across adversarial and randomized 16x16x16 grids.</li>
 *   <li>Frustum / forward-cone scoring, O(1) swap-remove, cancelled-task skipping, and exact
 *       {@code recompileQuota} fairness semantics for {@code SectionTaskDynamicQueue}.</li>
 * </ol>
 */
public final class ClientArrivalAccelTest {
    private static final boolean HAS_COMMONS_LANG3 = probeCommonsLang3();
    private static int checks;

    private ClientArrivalAccelTest() {}

    private static boolean probeCommonsLang3() {
        ClassLoader cl = ClientArrivalAccelTest.class.getClassLoader();
        return cl != null && cl.getResource("org/apache/commons/lang3/StringEscapeUtils.class") != null;
    }

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void testLightPollBudget() {
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            // 1. Bare Marrow (terrainRebuildEnabled == false) must return false without draining.
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            Deque<Runnable> q = new ArrayDeque<>();
            AtomicInteger ran = new AtomicInteger();
            q.add(ran::incrementAndGet);
            check(!ClientArrivalAccel.tryPollLightUpdates(q), "bare Marrow returns false");
            check(ran.get() == 0 && q.size() == 1, "bare Marrow leaves queue untouched");

            // 2. Enabled: empty queue returns true cleanly.
            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            Deque<Runnable> empty = new ArrayDeque<>();
            check(ClientArrivalAccel.tryPollLightUpdates(empty), "empty queue returns true");

            // 3. Burst of 300 fast items with generous budget drains up to MAX_LIGHT_POLL_ITEMS (48)
            // in FIFO order so the following unbounded runLightUpdates() cannot spike the frame.
            Deque<Runnable> burst = new ArrayDeque<>();
            int[] order = new int[300];
            AtomicInteger idx = new AtomicInteger();
            for (int i = 0; i < 300; i++) {
                final int id = i;
                burst.add(() -> order[idx.getAndIncrement()] = id);
            }
            check(ClientArrivalAccel.pollLightUpdatesWithBudget(burst, 50_000_000L), "burst handled");
            check(idx.get() == ClientArrivalAccel.MAX_LIGHT_POLL_ITEMS
                && burst.size() == 300 - ClientArrivalAccel.MAX_LIGHT_POLL_ITEMS,
                "burst capped at MAX_LIGHT_POLL_ITEMS=" + ClientArrivalAccel.MAX_LIGHT_POLL_ITEMS
                    + ", got " + idx.get());
            for (int i = 0; i < ClientArrivalAccel.MAX_LIGHT_POLL_ITEMS; i++) {
                check(order[i] == i, "FIFO order at " + i);
            }

            // 3b. Queue of 600 items has vanillaLimit=60 > MAX_LIGHT_POLL_ITEMS (48), so it still
            // respects vanilla's floor of 60 even with zero budget.
            Deque<Runnable> medium = new ArrayDeque<>();
            AtomicInteger medCount = new AtomicInteger();
            for (int i = 0; i < 600; i++) {
                medium.add(medCount::incrementAndGet);
            }
            ClientArrivalAccel.pollLightUpdatesWithBudget(medium, 0L);
            check(medCount.get() == 60 && medium.size() == 540,
                "size 600 respects vanilla floor 60 > cap 48, got " + medCount.get());

            // 4. Zero budget still drains at least vanilla's minimum floor (max(10, 300/10) = 30).
            Deque<Runnable> floored = new ArrayDeque<>();
            AtomicInteger floorCount = new AtomicInteger();
            for (int i = 0; i < 300; i++) {
                floored.add(floorCount::incrementAndGet);
            }
            ClientArrivalAccel.pollLightUpdatesWithBudget(floored, 0L);
            check(floorCount.get() == 30 && floored.size() == 270,
                "zero budget respects vanilla floor 30, got " + floorCount.get());

            // 5. Small queue (<= 10) drains all items even with 0 budget.
            Deque<Runnable> small = new ArrayDeque<>();
            AtomicInteger smallCount = new AtomicInteger();
            for (int i = 0; i < 7; i++) {
                small.add(smallCount::incrementAndGet);
            }
            ClientArrivalAccel.pollLightUpdatesWithBudget(small, 0L);
            check(smallCount.get() == 7 && small.isEmpty(), "small queue drains completely");

            // 6. Self-requeueing tasks never exceed initial snapshot size (no infinite loop).
            Deque<Runnable> selfRequeue = new ArrayDeque<>();
            AtomicInteger selfCount = new AtomicInteger();
            for (int i = 0; i < 25; i++) {
                selfRequeue.add(new Runnable() {
                    @Override
                    public void run() {
                        selfCount.incrementAndGet();
                        selfRequeue.add(this);
                    }
                });
            }
            ClientArrivalAccel.pollLightUpdatesWithBudget(selfRequeue, 50_000_000L);
            check(selfCount.get() == 25 && selfRequeue.size() == 25,
                "self-requeue bounded to initial size 25, got " + selfCount.get());

            // 7. Queue >= 1000 drains all initial items identically to vanilla.
            Deque<Runnable> huge = new ArrayDeque<>();
            AtomicInteger hugeCount = new AtomicInteger();
            for (int i = 0; i < 1050; i++) {
                huge.add(hugeCount::incrementAndGet);
            }
            ClientArrivalAccel.pollLightUpdatesWithBudget(huge, 0L);
            check(hugeCount.get() == 1050 && huge.isEmpty(), "size >= 1000 drains all 1050");

            // 8. #3344: Opt-in smooth burst mode eliminates the 99 -> 1,000 cliff for both the
            // zero-budget floor (99 -> 100) and the budgeted target (255 -> 256), stays FIFO,
            // bounds self-requeueing callbacks to the initial snapshot, and drains to completion.
            int[][] zeroCases = { { 479, 47 }, { 480, 48 }, { 999, 99 }, { 1000, 100 }, { 1001, 100 }, { 4000, 400 } };
            for (int[] tc : zeroCases) {
                Deque<Runnable> sq = new ArrayDeque<>(tc[0]);
                AtomicInteger sc = new AtomicInteger();
                for (int i = 0; i < tc[0]; i++) sq.add(sc::incrementAndGet);
                ClientArrivalAccel.pollLightUpdatesWithBudget(sq, 0L, 48, true, 256);
                check(sc.get() == tc[1], "smooth zero-budget n=" + tc[0] + " want=" + tc[1] + " got=" + sc.get());
            }
            int[][] fastCases = { { 479, 48 }, { 480, 48 }, { 999, 255 }, { 1000, 256 }, { 1001, 256 }, { 4000, 400 } };
            for (int[] tc : fastCases) {
                Deque<Runnable> sq = new ArrayDeque<>(tc[0]);
                AtomicInteger sc = new AtomicInteger();
                for (int i = 0; i < tc[0]; i++) sq.add(sc::incrementAndGet);
                ClientArrivalAccel.pollLightUpdatesWithBudget(sq, 50_000_000L, 48, true, 256);
                check(sc.get() == tc[1], "smooth budgeted n=" + tc[0] + " want=" + tc[1] + " got=" + sc.get());
            }
            // Eventual FIFO completion of 1,000 items in smooth mode.
            Deque<Runnable> drainAll = new ArrayDeque<>(1000);
            AtomicInteger nextId = new AtomicInteger();
            for (int i = 0; i < 1000; i++) {
                final int id = i;
                drainAll.add(() -> check(nextId.getAndIncrement() == id, "smooth FIFO " + id));
            }
            int polls = 0;
            while (!drainAll.isEmpty() && polls < 64) {
                ClientArrivalAccel.pollLightUpdatesWithBudget(drainAll, 50_000_000L, 48, true, 256);
                polls++;
            }
            check(drainAll.isEmpty() && nextId.get() == 1000 && polls <= 16,
                "smooth mode drains 1000 items in bounded polls, got " + polls);
            // Self-requeueing at 1,000 stays bounded to maxBurstItems (256).
            Deque<Runnable> sr = new ArrayDeque<>(1000);
            AtomicInteger srCount = new AtomicInteger();
            for (int i = 0; i < 1000; i++) {
                sr.add(new Runnable() {
                    @Override public void run() { srCount.incrementAndGet(); sr.add(this); }
                });
            }
            ClientArrivalAccel.pollLightUpdatesWithBudget(sr, 50_000_000L, 48, true, 256);
            check(srCount.get() == 256 && sr.size() == 1000, "smooth self-requeue bounded to 256");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    private static long referenceVisBitsVanilla(boolean[] solid) {
        VisGraph vg = new VisGraph();
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (solid[(y << 8) | (z << 4) | x]) {
                        pos.set(x, y, z);
                        vg.setOpaque(pos);
                    }
                }
            }
        }
        VisibilitySet vs = vg.resolve();
        Direction[] dirs = Direction.values();
        long bits = 0L;
        for (Direction a : dirs) {
            for (Direction b : dirs) {
                if (vs.visibilityBetween(a, b)) {
                    bits |= 1L << (a.ordinal() * 6 + b.ordinal());
                }
            }
        }
        return bits;
    }

    /**
     * Independent 3D 6-neighbor flood-fill oracle matching {@code VisGraph.resolve()} without
     * touching {@code Direction.<clinit>} (which pulls {@code commons-lang3}, absent on the slim
     * 18-JAR CI compile/test classpath).
     */
    private static long referenceVisBitsStandalone(boolean[] solid) {
        int solidCount = 0;
        for (boolean b : solid) {
            if (b) {
                solidCount++;
            }
        }
        if (solidCount < 256) {
            return ClientArrivalAccel.ALL_VIS_BITS;
        }
        if (solidCount >= 4096) {
            return 0L;
        }
        boolean[] visited = new boolean[4096];
        int[] q = new int[4096];
        long bits = 0L;
        for (int y0 = 0; y0 < 16; y0++) {
            for (int z0 = 0; z0 < 16; z0++) {
                for (int x0 = 0; x0 < 16; x0++) {
                    if (x0 != 0 && x0 != 15 && y0 != 0 && y0 != 15 && z0 != 0 && z0 != 15) {
                        continue;
                    }
                    int start = (y0 << 8) | (z0 << 4) | x0;
                    if (solid[start] || visited[start]) {
                        continue;
                    }
                    visited[start] = true;
                    int head = 0;
                    int tail = 0;
                    q[tail++] = start;
                    int faceMask = 0;
                    while (head < tail) {
                        int cur = q[head++];
                        int x = cur & 15;
                        int z = (cur >>> 4) & 15;
                        int y = cur >>> 8;
                        if (y == 0) {
                            faceMask |= 1 << ClientArrivalAccel.DIR_DOWN;
                        } else if (!solid[cur - 256] && !visited[cur - 256]) {
                            visited[cur - 256] = true;
                            q[tail++] = cur - 256;
                        }
                        if (y == 15) {
                            faceMask |= 1 << ClientArrivalAccel.DIR_UP;
                        } else if (!solid[cur + 256] && !visited[cur + 256]) {
                            visited[cur + 256] = true;
                            q[tail++] = cur + 256;
                        }
                        if (z == 0) {
                            faceMask |= 1 << ClientArrivalAccel.DIR_NORTH;
                        } else if (!solid[cur - 16] && !visited[cur - 16]) {
                            visited[cur - 16] = true;
                            q[tail++] = cur - 16;
                        }
                        if (z == 15) {
                            faceMask |= 1 << ClientArrivalAccel.DIR_SOUTH;
                        } else if (!solid[cur + 16] && !visited[cur + 16]) {
                            visited[cur + 16] = true;
                            q[tail++] = cur + 16;
                        }
                        if (x == 0) {
                            faceMask |= 1 << ClientArrivalAccel.DIR_WEST;
                        } else if (!solid[cur - 1] && !visited[cur - 1]) {
                            visited[cur - 1] = true;
                            q[tail++] = cur - 1;
                        }
                        if (x == 15) {
                            faceMask |= 1 << ClientArrivalAccel.DIR_EAST;
                        } else if (!solid[cur + 1] && !visited[cur + 1]) {
                            visited[cur + 1] = true;
                            q[tail++] = cur + 1;
                        }
                    }
                    for (int a = 0; a < 6; a++) {
                        if ((faceMask & (1 << a)) == 0) {
                            continue;
                        }
                        for (int b = 0; b < 6; b++) {
                            if ((faceMask & (1 << b)) != 0) {
                                bits |= 1L << (a * 6 + b);
                            }
                        }
                    }
                }
            }
        }
        return bits;
    }

    private static void verifyVisParity(String label, boolean[] solid) {
        long expected = HAS_COMMONS_LANG3 ? referenceVisBitsVanilla(solid) : referenceVisBitsStandalone(solid);
        long[] opaque = new long[64];
        int solidCount = 0;
        for (int i = 0; i < 4096; i++) {
            if (solid[i]) {
                opaque[i >>> 6] |= 1L << (i & 63);
                solidCount++;
            }
        }
        long actual = ClientArrivalAccel.computeVisibilityBitsFromOpaque(opaque, solidCount, new int[4096]);
        check(actual == expected,
            "VisGraph parity mismatch for " + label
                + ": expected=0x" + Long.toHexString(expected)
                + " actual=0x" + Long.toHexString(actual));
    }

    private static void verifyDirectionOrdinalsIfAvailable() {
        if (!HAS_COMMONS_LANG3) {
            System.out.println("[ClientArrivalAccelTest] NOTE: commons-lang3 absent; using standalone BFS oracle");
            return;
        }
        check(Direction.DOWN.ordinal() == ClientArrivalAccel.DIR_DOWN, "DIR_DOWN ordinal");
        check(Direction.UP.ordinal() == ClientArrivalAccel.DIR_UP, "DIR_UP ordinal");
        check(Direction.NORTH.ordinal() == ClientArrivalAccel.DIR_NORTH, "DIR_NORTH ordinal");
        check(Direction.SOUTH.ordinal() == ClientArrivalAccel.DIR_SOUTH, "DIR_SOUTH ordinal");
        check(Direction.WEST.ordinal() == ClientArrivalAccel.DIR_WEST, "DIR_WEST ordinal");
        check(Direction.EAST.ordinal() == ClientArrivalAccel.DIR_EAST, "DIR_EAST ordinal");
    }

    private static void testVisibilityParity() {
        verifyDirectionOrdinalsIfAvailable();
        // 1. All air
        verifyVisParity("all_air", new boolean[4096]);

        // 2. All solid
        boolean[] allSolid = new boolean[4096];
        Arrays.fill(allSolid, true);
        verifyVisParity("all_solid", allSolid);

        // 3. 255 solids (below 256 cut threshold)
        boolean[] cut255 = new boolean[4096];
        for (int i = 0; i < 255; i++) {
            cut255[i] = true;
        }
        verifyVisParity("255_solids", cut255);

        // 3b. 256 solids scattered (triggers BFS early-exit when all 6 faces connect) and 4095 edge/interior holes
        boolean[] scattered256 = new boolean[4096];
        for (int i = 0; i < 256; i++) {
            scattered256[(i * 13) & 4095] = true;
        }
        verifyVisParity("256_scattered", scattered256);

        boolean[] hole4095Interior = allSolid.clone();
        hole4095Interior[(8 << 8) | (8 << 4) | 8] = false;
        verifyVisParity("4095_interior_hole", hole4095Interior);

        boolean[] hole4095Edge = allSolid.clone();
        hole4095Edge[(8 << 8) | (8 << 4) | 0] = false;
        verifyVisParity("4095_edge_hole", hole4095Edge);

        boolean[] checker3d = new boolean[4096];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    checker3d[(y << 8) | (z << 4) | x] = ((x + y + z) & 1) == 0;
                }
            }
        }
        verifyVisParity("checker_3d", checker3d);

        // #3342: Uniform horizontal Y layers (all floor heights, all roof heights, middle slab,
        // floor+roof, and 1-hole/moved-voxel variants) match vanilla VisGraph bit-for-bit without
        // flooding open cells on uniform sections.
        for (int h = 1; h <= 15; h++) {
            boolean[] floor = new boolean[4096];
            Arrays.fill(floor, 0, h * 256, true);
            verifyVisParity("flat_floor_h" + h, floor);

            boolean[] roof = new boolean[4096];
            Arrays.fill(roof, (16 - h) * 256, 4096, true);
            verifyVisParity("flat_roof_h" + h, roof);

            // One hole in the top layer of the floor, moved to an upper layer so solidCount stays % 256 == 0.
            boolean[] moved = floor.clone();
            moved[(h - 1) * 256 + 135] = false;
            moved[h * 256 + 7] = true;
            verifyVisParity("flat_floor_hole_moved_h" + h, moved);
        }
        boolean[] midSlab = new boolean[4096];
        Arrays.fill(midSlab, 8 * 256, 9 * 256, true);
        verifyVisParity("flat_mid_slab_y8", midSlab);
        boolean[] floorAndRoof = new boolean[4096];
        Arrays.fill(floorAndRoof, 0, 256, true);
        Arrays.fill(floorAndRoof, 15 * 256, 4096, true);
        verifyVisParity("flat_floor_and_roof", floorAndRoof);
        // Confirm zero open cells are marked on a 1-layer solid floor.
        long[] floorBits = new long[64];
        Arrays.fill(floorBits, 0, 4, -1L);
        long floorVis = ClientArrivalAccel.computeVisibilityBitsFromOpaque(floorBits, 256, new int[4096]);
        int setAfter = 0;
        for (long w : floorBits) setAfter += Long.bitCount(w);
        check(setAfter == 256 && Long.bitCount(floorVis) == 25,
            "1-layer solid floor skips flood fill (marked=" + (setAfter - 256) + ", vis=" + Long.bitCount(floorVis) + ")");

        // #3673: Uneven terrain/ceilings with one sealed Y face and one completely open opposite
        // Y face skip BFS (0 open cells marked) and match VisGraph across both orientations, while
        // 1-hole, 1-block-on-open-face, and both-sealed controls retain exact parity.
        boolean[] floorPlus1 = new boolean[4096];
        Arrays.fill(floorPlus1, 0, 256, true);
        floorPlus1[256 + 8 * 16 + 8] = true;
        verifyVisParity("sealed_bot_plus_1", floorPlus1);
        long[] fpBits = new long[64];
        Arrays.fill(fpBits, 0, 4, -1L);
        fpBits[6] |= 1L << 8;
        long fpVis = ClientArrivalAccel.computeVisibilityBitsFromOpaque(fpBits, 257, new int[4096]);
        int fpAfter = 0;
        for (long w : fpBits) fpAfter += Long.bitCount(w);
        check(fpAfter == 257 && Long.bitCount(fpVis) == 25,
            "sealed floor + 1 block skips flood fill (marked=" + (fpAfter - 257) + ")");

        boolean[] hillside = new boolean[4096];
        boolean[] ceiling = new boolean[4096];
        boolean[] hillHole = new boolean[4096];
        boolean[] hillTopBlocked = new boolean[4096];
        boolean[] bothSealedWall = new boolean[4096];
        for (int i = 0; i < 4096; i++) {
            int x = i & 15, z = (i >>> 4) & 15, y = i >>> 8;
            hillside[i] = y <= x / 2 + z / 4;
            ceiling[i] = (15 - y) <= x / 2 + z / 4;
            hillHole[i] = y <= x / 2 + z / 4 && (x != 8 || z != 8);
            hillTopBlocked[i] = y == 0 || (x == 8 && y >= 1);
            bothSealedWall[i] = y == 0 || y == 15 || x == 8;
        }
        verifyVisParity("sealed_bot_hillside", hillside);
        verifyVisParity("sealed_top_ceiling", ceiling);
        verifyVisParity("hillside_one_hole", hillHole);
        verifyVisParity("sealed_bot_wall_to_top", hillTopBlocked);
        verifyVisParity("both_sealed_with_wall", bothSealedWall);

        java.util.Random visRng = new java.util.Random(3673L);
        for (int c = 0; c < 64; c++) {
            boolean invert = (c & 1) != 0;
            boolean hole = (c & 2) != 0;
            int holeIdx = visRng.nextInt(256);
            int density = (c * 2) + 1;
            boolean[] shape = new boolean[4096];
            for (int i = 0; i < 4096; i++) {
                int y = invert ? (15 - (i >>> 8)) : (i >>> 8);
                shape[i] = y == 0 ? (!hole || (i & 255) != holeIdx) : (y != 15 && visRng.nextInt(128) < density);
            }
            verifyVisParity("sealed_open_rand_" + c, shape);
        }

        // #3815: packOpaqueBits4 matches per-nibble unpacking across palette sizes 2..16 (including
        // solid palette 0 and all-zero words) and returns -1 for any out-of-range nibble in any lane.
        {
            java.util.Random pRng = new java.util.Random(3815L);
            long[] raw = new long[256];
            long[] gotBits = new long[64];
            long[] expBits = new long[64];
            int[] lut = new int[256];
            boolean[] solid = new boolean[16];
            for (int palSize = 2; palSize <= 16; palSize++) {
                for (int trial = 0; trial < 4; trial++) {
                    for (int p = 0; p < palSize; p++) {
                        solid[p] = (trial == 0 && p == 0) || pRng.nextBoolean();
                    }
                    Arrays.fill(raw, 0L);
                    Arrays.fill(expBits, 0L);
                    int expCount = 0;
                    for (int i = 0; i < 4096; i++) {
                        // Leave one quarter of words all-zero to exercise the w == 0L shortcut.
                        int id = ((i >>> 4) & 3) == 0 ? 0 : pRng.nextInt(palSize);
                        raw[i >>> 4] |= ((long) id) << ((i & 15) << 2);
                        if (solid[id]) {
                            expBits[i >>> 6] |= 1L << (i & 63);
                            expCount++;
                        }
                    }
                    int gotCount = ClientArrivalAccel.packOpaqueBits4(raw, solid, palSize, lut, gotBits);
                    check(gotCount == expCount && Arrays.equals(gotBits, expBits),
                        "packOpaqueBits4 parity pal=" + palSize + " trial=" + trial);
                }
                if (palSize < 16) {
                    Arrays.fill(raw, 0L);
                    for (int pos : new int[] { 0, 1, 7, 14, 15, 16, 63, 64, 4094, 4095 }) {
                        int wi = pos >>> 4, sh = (pos & 15) << 2;
                        raw[wi] = ((long) palSize) << sh;
                        check(ClientArrivalAccel.packOpaqueBits4(raw, solid, palSize, lut, gotBits) == -1,
                            "packOpaqueBits4 rejects invalid id pal=" + palSize + " pos=" + pos);
                        raw[wi] = 0L;
                    }
                }
            }
        }

        // #3857: packOpaqueBits5 matches per-lane unpacking across palette sizes 17..32 (both
        // transparent and solid palette 0, all-zero words, and ignored padding/trailing lanes in
        // word 341) and returns -1 for any out-of-range active lane.
        {
            java.util.Random p5Rng = new java.util.Random(3857L);
            long[] raw5 = new long[342];
            long[] got5 = new long[64];
            long[] exp5 = new long[64];
            boolean[] solid5 = new boolean[32];
            for (int palSize = 17; palSize <= 32; palSize++) {
                for (int trial = 0; trial < 4; trial++) {
                    for (int p = 0; p < palSize; p++) {
                        solid5[p] = p == 0 ? (trial == 0) : p5Rng.nextBoolean();
                    }
                    Arrays.fill(raw5, 0L);
                    Arrays.fill(exp5, 0L);
                    int expCount = 0;
                    for (int i = 0; i < 4096; i++) {
                        int wi = i / 12, lane = i % 12;
                        int id = (wi & 3) == 0 ? 0 : p5Rng.nextInt(palSize);
                        raw5[wi] |= ((long) id) << (lane * 5);
                        if (solid5[id]) {
                            exp5[i >>> 6] |= 1L << i;
                            expCount++;
                        }
                    }
                    // Set unused high padding bits and unused trailing lanes in word 341 to ensure they are ignored.
                    raw5[0] |= 0xF000_0000_0000_0000L;
                    raw5[341] |= ~0xFFFFFL;
                    int gotCount = ClientArrivalAccel.packOpaqueBits5(raw5, solid5, palSize, got5);
                    check(gotCount == expCount && Arrays.equals(got5, exp5),
                        "packOpaqueBits5 parity pal=" + palSize + " trial=" + trial);
                }
                if (palSize < 32) {
                    Arrays.fill(raw5, 0L);
                    for (int pos : new int[] { 0, 11, 12, 63, 64, 4091, 4092, 4095 }) {
                        int wi = pos / 12, sh = (pos % 12) * 5;
                        raw5[wi] = ((long) palSize) << sh;
                        check(ClientArrivalAccel.packOpaqueBits5(raw5, solid5, palSize, got5) == -1,
                            "packOpaqueBits5 rejects invalid id pal=" + palSize + " pos=" + pos);
                        raw5[wi] = 0L;
                    }
                }
            }
        }

        // 4. Single horizontal solid slab at y=8 (separates UP from DOWN, all sides still connected via air)
        boolean[] slabY = new boolean[4096];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                slabY[(8 << 8) | (z << 4) | x] = true;
            }
        }
        verifyVisParity("slab_y8", slabY);

        // 5. Bottom half solid (y=0..7), top half air (y=8..15): typical surface hill section
        boolean[] halfHill = new boolean[4096];
        for (int y = 0; y < 8; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    halfHill[(y << 8) | (z << 4) | x] = true;
                }
            }
        }
        verifyVisParity("half_hill", halfHill);

        // 6. Vertical walls on X and Z isolating 4 quadrants
        boolean[] crossWall = new boolean[4096];
        for (int y = 0; y < 16; y++) {
            for (int i = 0; i < 16; i++) {
                crossWall[(y << 8) | (8 << 4) | i] = true;
                crossWall[(y << 8) | (i << 4) | 8] = true;
            }
        }
        verifyVisParity("cross_wall", crossWall);

        // 7. Sealed outer shell (all 6 faces solid, hollow interior)
        boolean[] hollowBox = new boolean[4096];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (x == 0 || x == 15 || y == 0 || y == 15 || z == 0 || z == 15) {
                        hollowBox[(y << 8) | (z << 4) | x] = true;
                    }
                }
            }
        }
        verifyVisParity("hollow_box", hollowBox);

        // 8. Hollow box with 1-block tunnel from WEST to UP only
        boolean[] tunnel = hollowBox.clone();
        tunnel[(8 << 8) | (8 << 4) | 0] = false;
        tunnel[(15 << 8) | (8 << 4) | 8] = false;
        verifyVisParity("tunnel_west_up", tunnel);

        // 9. Single corner face sealed (y=15 solid)
        boolean[] sealedTop = new boolean[4096];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                sealedTop[(15 << 8) | (z << 4) | x] = true;
            }
        }
        verifyVisParity("sealed_top", sealedTop);

        // 10. 300 randomized densities spanning 15%..95% solid (heavy percolation threshold coverage)
        Random rng = new Random(0x5EED2641L);
        int[] densitiesPct = { 15, 30, 50, 60, 65, 68, 70, 72, 75, 80, 85, 90, 95 };
        for (int d : densitiesPct) {
            for (int trial = 0; trial < 25; trial++) {
                boolean[] grid = new boolean[4096];
                for (int i = 0; i < 4096; i++) {
                    grid[i] = rng.nextInt(100) < d;
                }
                verifyVisParity("rand_" + d + "_" + trial, grid);
            }
        }

        // 11. Bare Marrow gate on resolveOcclusionMesh leaves UNCOMPILED untouched.
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            SectionMesh res = ClientArrivalAccel.resolveOcclusionMesh(null, CompiledSectionMesh.UNCOMPILED);
            check(res == CompiledSectionMesh.UNCOMPILED, "bare Marrow resolveOcclusionMesh returns UNCOMPILED");
            SectionMesh emptyRes = ClientArrivalAccel.resolveOcclusionMesh(null, CompiledSectionMesh.EMPTY);
            check(emptyRes == CompiledSectionMesh.EMPTY, "non-UNCOMPILED mesh passes through unchanged");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    private static ClientArrivalAccel.PriorityView makeForwardZNegView(double camX, double camY, double camZ) {
        // Looking straight along -Z (identity viewRotationMatrix) with 70 deg vertical FOV, 16:9 aspect.
        Matrix4f proj = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 512.0f, true);
        float[] planes = new float[16];
        ClientArrivalAccel.extractSideFrustumPlanes(proj, planes);
        return new ClientArrivalAccel.PriorityView(
            camX, camY, camZ, 0.0f, 0.0f, -1.0f, proj.m00(), proj.m11(), planes
        );
    }

    private static void testTaskQueueScoring() {
        ClientArrivalAccel.PriorityView view = makeForwardZNegView(0.0, 64.0, 0.0);

        // 1. Dead-center ahead (-Z, 64 blocks away) vs equal-distance off-center vs closer behind (+Z, 32 blocks away).
        double centerAhead = ClientArrivalAccel.scoreSection(-8, 56, -72, 0.0, 64.0, 0.0, view);
        double edgeAhead = ClientArrivalAccel.scoreSection(32, 56, -64, 0.0, 64.0, 0.0, view);
        double closerBehind = ClientArrivalAccel.scoreSection(-8, 56, 24, 0.0, 64.0, 0.0, view);
        check(centerAhead < edgeAhead, "dead-center ahead beats off-center ahead: " + centerAhead + " vs " + edgeAhead);
        check(centerAhead < closerBehind,
            "64-block ahead beats 32-block behind: " + centerAhead + " vs " + closerBehind);

        // 2. Immediate neighbor behind camera (within 16 blocks, distSqr <= 256) is NOT penalized.
        double nearBehind = ClientArrivalAccel.scoreSection(-8, 56, 0, 0.0, 64.0, 0.0, view);
        check(nearBehind < centerAhead, "immediate nearby section beats distant ahead section");

        // 3. Frustum plane extraction is depth-range agnostic (Vulkan [0,1] == OpenGL [-1,1]).
        Matrix4f projGl = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 512.0f, false);
        float[] planesGl = new float[16];
        ClientArrivalAccel.extractSideFrustumPlanes(projGl, planesGl);
        ClientArrivalAccel.PriorityView viewGl = new ClientArrivalAccel.PriorityView(
            0.0, 64.0, 0.0, 0.0f, 0.0f, -1.0f, projGl.m00(), projGl.m11(), planesGl
        );
        for (int ox = -80; ox <= 80; ox += 16) {
            for (int oz = -80; oz <= 80; oz += 16) {
                boolean vkIn = ClientArrivalAccel.isSectionInSideFrustum(ox, 56, oz, view);
                boolean glIn = ClientArrivalAccel.isSectionInSideFrustum(ox, 56, oz, viewGl);
                check(vkIn == glIn, "side frustum matches across depth conventions at (" + ox + "," + oz + ")");
            }
        }

        // 4. Null view falls back to pure squared distance.
        double d1 = ClientArrivalAccel.scoreSection(-8, 56, -40, 0.0, 64.0, 0.0, null);
        double d2 = ClientArrivalAccel.scoreSection(-8, 56, 24, 0.0, 64.0, 0.0, null);
        check(Math.abs(d1 - d2) < 1.0e-6, "null view is symmetric pure distance");

        // 5. Pre-vis candidate gate includes ahead & nearby behind, excludes far behind camera.
        check(ClientArrivalAccel.isPreVisCandidate(0, 4, -5, view), "ahead in frustum is pre-vis candidate");
        check(ClientArrivalAccel.isPreVisCandidate(0, 4, 1, view), "nearby behind camera is pre-vis candidate");
        check(!ClientArrivalAccel.isPreVisCandidate(0, 4, 6, view), "far behind camera skipped for pre-vis");

        // 6. Non-finite (NaN / Infinity) camera matrices fall back to safe all-accepting planes.
        Matrix4f nanMat = new Matrix4f().set(
            Float.NaN, 0, 0, 0,
            0, Float.POSITIVE_INFINITY, 0, 0,
            0, 0, Float.NaN, 0,
            0, 0, 0, Float.NaN
        );
        float[] nanPlanes = new float[16];
        ClientArrivalAccel.extractSideFrustumPlanes(nanMat, nanPlanes);
        for (int off = 0; off < 16; off += 4) {
            check(nanPlanes[off] == 0.0f && nanPlanes[off + 1] == 0.0f
                && nanPlanes[off + 2] == 0.0f && nanPlanes[off + 3] == 1.0f,
                "NaN/Inf matrix plane falls back to safe (0,0,0,1) at off=" + off);
        }
        ClientArrivalAccel.PriorityView nanView = new ClientArrivalAccel.PriorityView(
            0.0, 64.0, 0.0, Float.NaN, 0.0f, -1.0f, 1.0f, 1.0f, nanPlanes
        );
        check(ClientArrivalAccel.isSectionInSideFrustum(0, 56, -64, nanView),
            "fallback planes never reject sections");
    }

    private static final class StubQueueAccess implements TaskQueueAccess {
        int quota = 2;

        @Override
        public int marrow$getRecompileQuota() {
            return quota;
        }

        @Override
        public void marrow$setRecompileQuota(int q) {
            this.quota = q;
        }
    }

    /**
     * Exercises {@link ClientArrivalAccel#pollPrioritizedWithView} using a lightweight dynamic
     * proxy-free test harness: verifies empty queue handling, bare-Marrow gate, and scoring
     * monotonicity. Full {@code SectionTask} invocation is verified via real 26.4.1 bytecode in
     * {@code Mc264TerrainHooksTest} and live client runs.
     */
    private static void testQueueGateAndEmptyPoll() {
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            RenderpearlTerrainAccel.terrainRebuildEnabled = false;
            check(!ClientArrivalAccel.isTaskQueuePriorityActive(), "bare Marrow disables task queue priority");

            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            check(ClientArrivalAccel.isTaskQueuePriorityActive() == !ClientArrivalAccel.DISABLE_TASK_QUEUE_PRIORITY,
                "enabled state respects ablation flag");

            StubQueueAccess qa = new StubQueueAccess();
            qa.quota = 0;
            List<SectionRenderDispatcher.RenderSection.SectionTask> empty = new ObjectArrayList<>();
            SectionRenderDispatcher.RenderSection.SectionTask polled = ClientArrivalAccel.pollPrioritizedWithView(
                qa, empty, Vec3.ZERO, makeForwardZNegView(0.0, 64.0, 0.0)
            );
            check(polled == null && qa.quota == 2, "empty poll returns null and resets quota to 2");

            // Sanity-check TaskStateAccess interface linkability.
            TaskStateAccess tsa = () -> true;
            check(tsa.marrow$isCancelled(), "TaskStateAccess functional check");
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    private static void testOpaqueKeySortDisorder() {
        // #3522: Exact order/tie parity against Arrays.sort across small, nearly-sorted, ring,
        // row-major grid, reversed, and swapped-half layouts for both 2-arg and 3-arg entrypoints.
        for (int n : new int[] { 0, 1, 2, 48, 49, 64, 65, 256, 1024 }) {
            for (int shape = 0; shape < 5; shape++) {
                long[] src = new long[n];
                if (shape == 2) {
                    int side = Math.max(1, (int) Math.ceil(Math.sqrt(n)));
                    for (int i = 0; i < n; i++) {
                        float dx = ((i % side) - side / 2) * 16.0f;
                        float dz = -(i / side) * 16.0f;
                        src[i] = ((long) Float.floatToRawIntBits(dx * dx + dz * dz) << 32) | i;
                    }
                } else {
                    int i = 0;
                    for (int r = 0; i < n; r++) {
                        for (int x = -r; x <= r && i < n; x++) {
                            float dx = x * 16.0f;
                            float dz = (Math.abs(x) - r) * 16.0f;
                            src[i] = ((long) Float.floatToRawIntBits(dx * dx + dz * dz) << 32) | i;
                            i++;
                        }
                    }
                    if (shape == 0 && n >= 2) {
                        Arrays.sort(src);
                        long tmp = src[0]; src[0] = src[1]; src[1] = tmp;
                        for (int k = 0; k < n; k++) src[k] = (src[k] & ~0xFFFFFFFFL) | k;
                    } else if (shape == 3) {
                        Arrays.sort(src);
                        for (int l = 0, r = n - 1; l < r; l++, r--) {
                            long tmp = src[l]; src[l] = src[r]; src[r] = tmp;
                        }
                        for (int k = 0; k < n; k++) src[k] = (src[k] & ~0xFFFFFFFFL) | k;
                    } else if (shape == 4 && n >= 4) {
                        Arrays.sort(src);
                        int half = n >>> 1;
                        long[] rot = new long[n];
                        System.arraycopy(src, half, rot, 0, n - half);
                        System.arraycopy(src, 0, rot, n - half, half);
                        for (int k = 0; k < n; k++) src[k] = (rot[k] & ~0xFFFFFFFFL) | k;
                    }
                }
                int desc = 0;
                for (int i = 1; i < n; i++) {
                    if (src[i] < src[i - 1]) desc++;
                }
                long[] ref = src.clone();
                Arrays.sort(ref);
                long[] a2 = src.clone();
                RenderpearlTerrainAccel.sortOpaqueKeys(a2, n);
                check(Arrays.equals(a2, ref), "sortOpaqueKeys(2) parity shape=" + shape + " n=" + n);
                long[] a3 = src.clone();
                RenderpearlTerrainAccel.sortOpaqueKeys(a3, n, desc);
                check(Arrays.equals(a3, ref), "sortOpaqueKeys(3) parity shape=" + shape + " n=" + n);
            }
        }
        // Progressive prefix budget aborts reversed 1,024-key input well before the full 4,096 budget,
        // leaving the tail untouched, while a single inversion completes in insertion sort.
        long[] rev = new long[1024];
        for (int i = 0; i < 1024; i++) rev[i] = ((long) (1024 - i) << 32) | i;
        long tailSentinel = rev[32];
        check(!RenderpearlTerrainAccel.insertionSortKeys(rev, 1024, 1024 << 2),
            "reversed 1024 aborts bounded insertion sort");
        check(rev[32] == tailSentinel, "reversed 1024 aborts before touching index 32");
        long[] oneInv = new long[1024];
        for (int i = 0; i < 1024; i++) oneInv[i] = ((long) i << 32) | i;
        long t = oneInv[500]; oneInv[500] = oneInv[501]; oneInv[501] = t;
        check(RenderpearlTerrainAccel.insertionSortKeys(oneInv, 1024, 1024 << 2),
            "single-inversion 1024 stays on insertion sort");

        // #3613: Many short local swaps (displacement 1 or 2) do not trigger hasWideDisorder even
        // when descents > len / 8, while wide disorder (grid, reversed, large rings) does.
        for (int n : new int[] { 65, 256, 1024 }) {
            for (int stride : new int[] { 2, 4 }) {
                long[] sw = new long[n];
                for (int i = 0; i < n; i++) sw[i] = ((long) (i * 10) << 32) | i;
                for (int i = 0; i + 1 < n; i += stride) {
                    long tmp = sw[i]; sw[i] = sw[i + 1]; sw[i + 1] = tmp;
                }
                int desc = 0;
                for (int i = 0; i < n; i++) {
                    sw[i] = (sw[i] & ~0xFFFFFFFFL) | i;
                    if (i > 0 && sw[i] < sw[i - 1]) desc++;
                }
                check(desc > (n >>> 3) && !RenderpearlTerrainAccel.hasWideDisorder(sw, n),
                    "local swaps stay off wide-disorder skip n=" + n + " stride=" + stride);
                long[] ref = sw.clone();
                Arrays.sort(ref);
                RenderpearlTerrainAccel.sortOpaqueKeys(sw, n, desc);
                check(Arrays.equals(sw, ref), "local swaps exact parity n=" + n + " stride=" + stride);
            }
            long[] grid = new long[n];
            int side = (int) Math.ceil(Math.sqrt(n));
            for (int i = 0; i < n; i++) {
                float dx = ((i % side) - side / 2) * 16.0f;
                float dz = -(i / side) * 16.0f;
                grid[i] = ((long) Float.floatToRawIntBits(dx * dx + dz * dz) << 32) | i;
            }
            check(RenderpearlTerrainAccel.hasWideDisorder(grid, n),
                "row-major grid detected as wide disorder n=" + n);
        }
        long[] revWide = new long[256];
        for (int i = 0; i < 256; i++) revWide[i] = ((long) (256 - i) << 32) | i;
        check(RenderpearlTerrainAccel.hasWideDisorder(revWide, 256), "reversed 256 detected as wide disorder");
    }

    private static void testMovingCameraLazyHeap() {
        // #3540: First poll for a view scores flat without heapifying; repeated 1-poll camera
        // moves bypass cache-array writes via direct scan; a second poll on the same view
        // heapifies bottom-up and preserves exact scores, cancellation, quota, and appends.
        final SectionRenderDispatcher.RenderSection dummy;
        try {
            // BlockPos.<clinit> (via Vec3i) requires netty-codec, which is absent on the 18-JAR slim CP.
            Class.forName("io.netty.handler.codec.DecoderException");
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            java.lang.reflect.Field uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            dummy = (SectionRenderDispatcher.RenderSection) uc.getMethod("allocateInstance", Class.class)
                .invoke(uf.get(null), SectionRenderDispatcher.RenderSection.class);
        } catch (ReflectiveOperationException | LinkageError e) {
            System.out.println("[ClientArrivalAccelTest] NOTE: skipping lazy-heap stub test: " + e.getClass().getSimpleName());
            return;
        }
        final int[] reads = { 0 };
        final class StubTask extends SectionRenderDispatcher.RenderSection.SectionTask implements TaskStateAccess {
            final BlockPos origin;
            StubTask(int ox, int oy, int oz, boolean rec) {
                dummy.super(rec);
                this.origin = new BlockPos(ox, oy, oz);
            }
            @Override public BlockPos getRenderOrigin() { reads[0]++; return origin; }
            @Override public boolean marrow$isCancelled() { return isCancelled; }
            @Override protected SectionTaskResult doTask(net.minecraft.client.renderer.SectionBufferBuilderPack b) {
                throw new AssertionError();
            }
            @Override protected void complete() { throw new AssertionError(); }
        }
        boolean prevRebuild = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            ClientArrivalAccel.onLevelReset();
            StubQueueAccess qa = new StubQueueAccess();
            qa.quota = 2;
            ObjectArrayList<SectionRenderDispatcher.RenderSection.SectionTask> list = new ObjectArrayList<>();
            for (int i = 0; i < 8; i++) {
                list.add(new StubTask(i * 16, 64, -16, false));
            }
            // 1. First poll: flat scan, not heapified.
            var v0 = makeForwardZNegView(0.0, 64.0, 0.0);
            var p0 = ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(0.0, 64.0, 0.0), v0);
            check(p0 != null && !ClientArrivalAccel.isQueueCacheHeapifiedForTest()
                && ClientArrivalAccel.queueCacheTrackedSizeForTest() == 7,
                "first poll scores flat without heapifying");
            // 2. Camera moves after 1 poll: enters direct-scan bypass (trackedSize == 0, not heapified).
            var v1 = makeForwardZNegView(1.0, 64.0, 0.0);
            var p1 = ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(1.0, 64.0, 0.0), v1);
            check(p1 != null && !ClientArrivalAccel.isQueueCacheHeapifiedForTest()
                && ClientArrivalAccel.queueCacheTrackedSizeForTest() == 0,
                "second 1-poll camera move uses direct scan bypass");
            // 3. Camera stops at v1: poll 2 populates flat, poll 3 heapifies with 0 extra origin reads.
            var p2 = ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(1.0, 64.0, 0.0), v1);
            check(p2 != null && !ClientArrivalAccel.isQueueCacheHeapifiedForTest()
                && ClientArrivalAccel.queueCacheTrackedSizeForTest() == 5,
                "second poll at stopped view populates flat cache");
            int beforeHeapify = reads[0];
            var p3 = ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(1.0, 64.0, 0.0), v1);
            check(p3 != null && ClientArrivalAccel.isQueueCacheHeapifiedForTest() && reads[0] == beforeHeapify,
                "third poll at stopped view heapifies with 0 extra origin reads");
            // 4. Next view after a multi-poll view starts flat again, then heapifies on poll 2 (with append + cancel).
            var v2 = makeForwardZNegView(2.0, 64.0, 0.0);
            ((StubTask) list.get(0)).cancel();
            var p4 = ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(2.0, 64.0, 0.0), v2);
            check(p4 != null && !ClientArrivalAccel.isQueueCacheHeapifiedForTest() && list.size() == 2,
                "flat rebuild drops cancelled task without heapifying");
            list.add(new StubTask(320, 64, -16, false));
            int beforeAppend = reads[0];
            var p5 = ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(2.0, 64.0, 0.0), v2);
            check(p5 != null && ClientArrivalAccel.isQueueCacheHeapifiedForTest() && reads[0] == beforeAppend + 1,
                "poll 2 after flat rebuild scores only appended task and heapifies");
            // Drain remaining and verify cache clears.
            while (!list.isEmpty()) {
                ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(2.0, 64.0, 0.0), v2);
            }
            check(ClientArrivalAccel.queueCacheTrackedSizeForTest() == 0
                && !ClientArrivalAccel.isQueueCacheHeapifiedForTest(),
                "empty drain resets lazy-heap cache");
            // 5. All-cancelled queue returns null and resets recompile quota.
            StubTask dead = new StubTask(0, 64, 0, true);
            dead.cancel();
            list.add(dead);
            qa.quota = 0;
            check(ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(0.0, 64.0, 0.0), v0) == null
                && qa.quota == 2 && list.isEmpty(),
                "all-cancelled flat rebuild returns null and resets quota");

            // 6. #3600: Steady 32-task queue with 8,192 replacements reuses freed slots without
            // growing past 32 and performs only 1 full scan (32 + 8,191 origin reads).
            ClientArrivalAccel.onLevelReset();
            int capBefore = ClientArrivalAccel.queueCacheSlotCapacityForTest();
            for (int i = 0; i < 32; i++) {
                list.add(new StubTask((i & 7) * 16, 64, -16 - (i >>> 3) * 16, false));
            }
            reads[0] = 0;
            int fullScans = 0;
            for (int j = 0; j < 8192; j++) {
                int before = reads[0];
                var polled = ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(0.0, 64.0, 0.0), v0);
                if (polled == null) throw new AssertionError("steady poll null");
                if (reads[0] - before == 32) fullScans++;
                list.add(new StubTask(((j + 32) & 7) * 16, 64, -16 - (((j + 32) >>> 3) & 7) * 16, false));
            }
            check(ClientArrivalAccel.queueCacheSlotCapacityForTest() == Math.max(32, capBefore)
                && fullScans == 1 && reads[0] == 32 + 8191,
                "steady 32-task queue stays at cap 32 with 1 full scan (cap="
                    + ClientArrivalAccel.queueCacheSlotCapacityForTest() + ", full=" + fullScans + ", reads=" + reads[0] + ")");
            list.clear();
            ClientArrivalAccel.onLevelReset();

            // 7. #3600: FIFO tie-breaking is preserved when a newer equal-score task reuses a lower freed slot.
            StubTask tie0 = new StubTask(0, 64, -16, false);
            StubTask tie1 = new StubTask(0, 64, -16, false);
            StubTask tie2 = new StubTask(0, 64, -16, false);
            list.add(tie0);
            list.add(tie1);
            check(ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(0.0, 64.0, 0.0), v0) == tie0,
                "tie-break pops tie0 first (frees slot 0)");
            list.add(tie2); // reuses slot 0, must still order after tie1 (slot 1)
            check(ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(0.0, 64.0, 0.0), v0) == tie1,
                "tie-break pops older tie1 before newer tie2 reusing slot 0");
            check(ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(0.0, 64.0, 0.0), v0) == tie2,
                "tie-break pops tie2 last");

            // 8. #3600: Refilling at MAX_CACHED_QUEUE_TASKS (4,096) scores only 1 new task per poll.
            ClientArrivalAccel.onLevelReset();
            int maxCap = ClientArrivalAccel.MAX_CACHED_QUEUE_TASKS;
            for (int i = 0; i < maxCap; i++) {
                list.add(new StubTask((i & 15) * 16, 64, -16 - (i >>> 4) * 16, false));
            }
            reads[0] = 0;
            for (int j = 0; j < 32; j++) {
                var polled = ClientArrivalAccel.pollPrioritizedWithView(qa, list, new Vec3(0.0, 64.0, 0.0), v0);
                if (polled == null) throw new AssertionError("4096 refill null");
                list.add(new StubTask(j * 16, 80, -16, false));
            }
            check(reads[0] == maxCap + 31,
                "4096 refill scores 1 new task per replacement, got " + reads[0]);
            list.clear();
            ClientArrivalAccel.onLevelReset();
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRebuild;
        }
    }

    private static void verifyRowSpanMatchesCellBfs(String label, long[] mask, int[] queue) {
        long[] a = mask.clone();
        long[] b = mask.clone();
        long[] c = mask.clone();
        int solidCount = 0;
        for (long w : mask) {
            solidCount += Long.bitCount(w);
        }
        long cell = ClientArrivalAccel.floodCellBfs(a, queue);
        long span = ClientArrivalAccel.floodRowSpans(b, queue);
        check(span == cell,
            "i3950 row-span mismatch for " + label
                + ": cell=0x" + Long.toHexString(cell)
                + " span=0x" + Long.toHexString(span));
        // Symmetry check on all 36 bits (d1 -> d2 iff d2 -> d1).
        for (int d1 = 0; d1 < 6; d1++) {
            for (int d2 = d1 + 1; d2 < 6; d2++) {
                boolean ab = ((span >>> (d1 * 6 + d2)) & 1L) != 0L;
                boolean ba = ((span >>> (d2 * 6 + d1)) & 1L) != 0L;
                if (ab != ba) {
                    check(false, "i3950 asymmetric visBits for " + label + " (" + d1 + "," + d2 + ")");
                }
            }
        }
        if (solidCount >= 256 && solidCount < 4096) {
            long full = ClientArrivalAccel.computeVisibilityBitsFromOpaque(c, solidCount, queue);
            check(full == cell,
                "i3950 computeVisibilityBitsFromOpaque mismatch for " + label
                    + ": cell=0x" + Long.toHexString(cell)
                    + " full=0x" + Long.toHexString(full));
        }
    }

    private static void testIssue3950RowSpanFloodParity() {
        int[] queue = new int[4096];

        // 1. 3D checkerboard (guard must route to per-cell BFS; direct row-span still matches).
        long[] checker = new long[64];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (((x + y + z) & 1) == 0) {
                        int idx = (y << 8) | (z << 4) | x;
                        checker[idx >>> 6] |= 1L << idx;
                    }
                }
            }
        }
        check(!ClientArrivalAccel.hasContiguousAirRuns(checker),
            "i3950: 3D checkerboard stays on per-cell BFS");
        verifyRowSpanMatchesCellBfs("checker_3d", checker, queue);

        // 2. 1-cell alternating X stripes (mean run length == 1) and 2-cell runs (mean == 2).
        long[] run2 = new long[64];
        Arrays.fill(run2, 0x3333_3333_3333_3333L);
        check(!ClientArrivalAccel.hasContiguousAirRuns(run2),
            "i3950: mean run length 2 stays on per-cell BFS");
        verifyRowSpanMatchesCellBfs("run_len_2", run2, queue);

        // 3. Clustered uneven hillside with 1 blocked top cell and 1 bottom hole (bypasses Y fast path).
        long[] hill = new long[64];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    int h = 3 + ((x + z) >> 1);
                    if (y < h) {
                        int idx = (y << 8) | (z << 4) | x;
                        hill[idx >>> 6] |= 1L << idx;
                    }
                }
            }
        }
        hill[0] &= ~1L;
        hill[63] |= 1L << 63;
        check(ClientArrivalAccel.hasContiguousAirRuns(hill),
            "i3950: clustered hillside selects row-span BFS");
        verifyRowSpanMatchesCellBfs("hillside_hole", hill, queue);

        // 4. Disconnected components sharing the same X-row (verifies single-bit boundary seeding).
        long[] splitRow = new long[64];
        Arrays.fill(splitRow, -1L);
        for (int z = 0; z < 16; z++) {
            // Two separate X-runs on y=8: [0..5] touches WEST, [10..15] touches EAST, blocked at [6..9].
            int yz = (8 << 4) | z;
            int shift = (yz & 3) << 4;
            if (z == 0) {
                splitRow[yz >>> 2] &= ~((0x003FL | 0xFC00L) << shift);
            } else if (z < 15) {
                splitRow[yz >>> 2] &= ~(0x0003L << shift);
            }
        }
        verifyRowSpanMatchesCellBfs("split_same_row", splitRow, queue);

        // 5. Forked multi-run row reached from a single component (tests carry +X and prefix -X union).
        long[] fork = new long[64];
        Arrays.fill(fork, -1L);
        // Open bar at y=4, z=0: x=0..15
        fork[16] &= ~0xFFFFL;
        // Three narrow bridges at y=4, z=1: x=2, x=7, x=13
        fork[16] &= ~((1L << 2 | 1L << 7 | 1L << 13) << 16);
        // Three wider disjoint runs at y=4, z=2: [0..4], [6..10], [12..15] (separated at 5 and 11)
        fork[16] &= ~((0x001FL | 0x07C0L | 0xF000L) << 32);
        // Continue only x=0 (left-expanded) to z=15 (SOUTH)
        for (int z = 3; z < 16; z++) {
            int idx = (4 << 8) | (z << 4);
            fork[idx >>> 6] &= ~(1L << idx);
        }
        verifyRowSpanMatchesCellBfs("fork_multi_run", fork, queue);

        // 6. 1-cell winding tunnel, vertical shaft, diagonal wall, and sealed interior cavity.
        long[] tunnel = new long[64];
        Arrays.fill(tunnel, -1L);
        for (int i = 0; i < 16; i++) {
            int idx1 = (i << 8) | (i << 4) | i;
            tunnel[idx1 >>> 6] &= ~(1L << idx1);
            if (i + 1 < 16) {
                int idx2 = (i << 8) | (i << 4) | (i + 1);
                int idx3 = (i << 8) | ((i + 1) << 4) | (i + 1);
                tunnel[idx2 >>> 6] &= ~(1L << idx2);
                tunnel[idx3 >>> 6] &= ~(1L << idx3);
            }
        }
        verifyRowSpanMatchesCellBfs("winding_tunnel", tunnel, queue);

        long[] diagWall = new long[64];
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                int x = z;
                int idx = (y << 8) | (z << 4) | x;
                diagWall[idx >>> 6] |= 1L << idx;
                if (x + 1 < 16) {
                    int idx2 = idx + 1;
                    diagWall[idx2 >>> 6] |= 1L << idx2;
                }
            }
        }
        verifyRowSpanMatchesCellBfs("diag_wall", diagWall, queue);

        // 7. Randomized parity across occupancies (both i.i.d. and clustered run-length masks).
        Random rng = new Random(0x3950_2641L);
        long[] m = new long[64];
        for (int t = 0; t < 300; t++) {
            Arrays.fill(m, 0L);
            if (t < 150) {
                double p = 0.08 + (t % 15) * 0.06;
                for (int i = 0; i < 4096; i++) {
                    if (rng.nextDouble() < p) {
                        m[i >>> 6] |= 1L << i;
                    }
                }
            } else {
                // Clustered 3D boxes + random X-runs (exercises both multi-run merges and splits).
                boolean startSolid = (t & 1) == 0;
                if (startSolid) {
                    Arrays.fill(m, -1L);
                }
                int boxes = 2 + rng.nextInt(12);
                for (int b = 0; b < boxes; b++) {
                    int x0 = rng.nextInt(16), x1 = x0 + rng.nextInt(16 - x0);
                    int y0 = rng.nextInt(16), y1 = y0 + rng.nextInt(16 - y0);
                    int z0 = rng.nextInt(16), z1 = z0 + rng.nextInt(16 - z0);
                    boolean fill = rng.nextBoolean();
                    int xMask = ((1 << (x1 - x0 + 1)) - 1) << x0;
                    for (int y = y0; y <= y1; y++) {
                        for (int z = z0; z <= z1; z++) {
                            int yz = (y << 4) | z;
                            long shifted = (long) xMask << ((yz & 3) << 4);
                            if (fill) {
                                m[yz >>> 2] |= shifted;
                            } else {
                                m[yz >>> 2] &= ~shifted;
                            }
                        }
                    }
                }
            }
            verifyRowSpanMatchesCellBfs("rand_" + t, m, queue);
        }
    }

    /** Test suite entrypoint invoked by {@code build-core.sh} and {@code build-core.ps1}. */
    public static void main(String[] args) {
        testLightPollBudget();
        testVisibilityParity();
        testIssue3950RowSpanFloodParity();
        testTaskQueueScoring();
        testQueueGateAndEmptyPoll();
        testOpaqueKeySortDisorder();
        testMovingCameraLazyHeap();
        testTerrainBucketPartition();
        System.out.println("[ClientArrivalAccelTest] OK (" + checks + " checks)");
    }

    private static void testTerrainBucketPartition() {
        // #3731: Already-ordered multi-sub-bucket inputs in EMIT_ORDER (0, 2, 4, 6, 1, 3, 5)
        // and ascending slab order skip scatterFaces completely (scratchBuf remains null and
        // base = 0L is never dereferenced), while reversed, interleaved, raw-bucket-ordered,
        // and descending-slab inputs report false without mutating cursor.
        // Pure isAlreadyPartitioned checks run on both slim and full CPs.
        int[] cur0 = new int[97];
        cur0[RenderpearlTerrainAccel.BUCKET_NEG_X << 4] = 0;
        cur0[RenderpearlTerrainAccel.BUCKET_NEG_Y << 4] = 1;
        cur0[RenderpearlTerrainAccel.BUCKET_POS_X << 4] = 2;
        check(RenderpearlTerrainAccel.isAlreadyPartitioned(new byte[] {
            (byte) (RenderpearlTerrainAccel.BUCKET_NEG_X << 4),
            (byte) (RenderpearlTerrainAccel.BUCKET_NEG_Y << 4),
            (byte) (RenderpearlTerrainAccel.BUCKET_POS_X << 4)
        }, cur0, 3), "EMIT_ORDER NEG_X, NEG_Y, POS_X is already partitioned");
        // #3961: Single-pass packed neighbor-readiness column cache (slim-CP-safe).
        {
            long mask = RenderpearlTerrainAccel.SECTION_COL_MASK;
            long bit = RenderpearlTerrainAccel.NEIGHBOR_READY_BIT;
            long maxStamp = RenderpearlTerrainAccel.NEIGHBOR_READY_MAX_STAMP;
            check((mask & bit) == 0L && (mask & maxStamp) == 0L && (bit & maxStamp) == 0L
                && (mask | bit | maxStamp) == -1L,
                "i3961: packed [col(44)|ready(1)|stamp(19)] fields partition 64 bits");

            int s1 = RenderpearlTerrainAccel.beginNeighborReadyPass();
            check(s1 >= 1 && s1 <= RenderpearlTerrainAccel.NEIGHBOR_READY_MAX_STAMP, "i3961: valid stamp");
            // Chunk (0, 0) at y = 0 must miss on a fresh pass (stamp != 0).
            check(RenderpearlTerrainAccel.lookupNeighborReady(0L, s1) == -1, "i3961: (0,0,0) misses initially");
            RenderpearlTerrainAccel.storeNeighborReady(0L, s1, false);
            // Same (0, 0) column across positive and negative 20-bit Y values hits cached false.
            check(RenderpearlTerrainAccel.lookupNeighborReady(19L, s1) == 0, "i3961: (0,19,0) hits false");
            check(RenderpearlTerrainAccel.lookupNeighborReady(0xFFFFCL, s1) == 0, "i3961: (0,-4,0) hits false");

            // Negative (x, z) column (-17, -9) hits cached true across distinct Y sections.
            long negBase = (((long) (-17 & 0x3FFFFF)) << 42) | (((long) (-9 & 0x3FFFFF)) << 20);
            check(RenderpearlTerrainAccel.lookupNeighborReady(negBase | 5L, s1) == -1, "i3961: neg col misses");
            RenderpearlTerrainAccel.storeNeighborReady(negBase | 5L, s1, true);
            check(RenderpearlTerrainAccel.lookupNeighborReady(negBase | 0xFFFFFL, s1) == 1, "i3961: neg col hits true");

            // Direct-mapped slot collision (z + 512) misses and replaces cleanly without leaking readiness.
            long collide = (((long) (-17 & 0x3FFFFF)) << 42) | (((long) ((-9 + 512) & 0x3FFFFF)) << 20);
            check(RenderpearlTerrainAccel.neighborReadySlot(negBase)
                == RenderpearlTerrainAccel.neighborReadySlot(collide), "i3961: collision shares slot");
            check(RenderpearlTerrainAccel.lookupNeighborReady(collide | 5L, s1) == -1, "i3961: colliding col misses");
            RenderpearlTerrainAccel.storeNeighborReady(collide | 5L, s1, false);
            check(RenderpearlTerrainAccel.lookupNeighborReady(collide | 2L, s1) == 0, "i3961: colliding col hits false");
            check(RenderpearlTerrainAccel.lookupNeighborReady(negBase | 5L, s1) == -1, "i3961: evicted col misses");

            // Zero collisions across a contiguous 22x22 chunk region spanning negative and positive coords.
            boolean[] seen = new boolean[RenderpearlTerrainAccel.NEIGHBOR_READY_SLOTS];
            boolean dup = false;
            for (int x = -11; x <= 10; x++) {
                for (int z = -11; z <= 10; z++) {
                    long col = (((long) (x & 0x3FFFFF)) << 42) | (((long) (z & 0x3FFFFF)) << 20);
                    int sl = RenderpearlTerrainAccel.neighborReadySlot(col);
                    if (seen[sl]) dup = true;
                    seen[sl] = true;
                }
            }
            check(!dup, "i3961: 22x22 chunk region has zero slot collisions");

            // Next pass never retains positive or negative results from s1.
            int s2 = RenderpearlTerrainAccel.beginNeighborReadyPass();
            check(s2 != s1, "i3961: next pass advances stamp");
            check(RenderpearlTerrainAccel.lookupNeighborReady(0L, s2) == -1, "i3961: negative result not retained");
            check(RenderpearlTerrainAccel.lookupNeighborReady(collide, s2) == -1, "i3961: prior entry not retained");

            // Stamp wrap from NEIGHBOR_READY_MAX_STAMP clears the table (no stale stamp=1 match).
            RenderpearlTerrainAccel.storeNeighborReady(0L, 1, true);
            RenderpearlTerrainAccel.neighborReadyStamp = RenderpearlTerrainAccel.NEIGHBOR_READY_MAX_STAMP;
            int sw = RenderpearlTerrainAccel.beginNeighborReadyPass();
            check(sw == 1, "i3961: stamp wraps to 1");
            check(RenderpearlTerrainAccel.lookupNeighborReady(0L, sw) == -1, "i3961: wrap clears stale stamp=1 entry");

            // onLevelReset clears cached entries and resets stamp to 0.
            RenderpearlTerrainAccel.storeNeighborReady(0L, sw, true);
            RenderpearlTerrainAccel.onLevelReset();
            check(RenderpearlTerrainAccel.neighborReadyStamp == 0
                && RenderpearlTerrainAccel.lookupNeighborReady(0L, sw) == -1,
                "i3961: onLevelReset clears neighborReadyTable and stamp");
        }
        try {
            // CompileContext.<init> constructs MutableBlockPos (Vec3i.<clinit> needs netty-codec).
            Class.forName("io.netty.handler.codec.DecoderException");
        } catch (ClassNotFoundException e) {
            System.out.println("[ClientArrivalAccelTest] NOTE: skipping CompileContext partition checks (no netty-codec)");
            return;
        }
        var ctx = new RenderpearlTerrainAccel.CompileContext();
        int[] emitOrder = {
            RenderpearlTerrainAccel.BUCKET_NEG_X,
            RenderpearlTerrainAccel.BUCKET_NEG_Y,
            RenderpearlTerrainAccel.BUCKET_NEG_Z,
            RenderpearlTerrainAccel.BUCKET_UNASSIGNED,
            RenderpearlTerrainAccel.BUCKET_POS_X,
            RenderpearlTerrainAccel.BUCKET_POS_Y,
            RenderpearlTerrainAccel.BUCKET_POS_Z
        };
        // -Z then +Z at 2, 32, 512 faces.
        for (int n : new int[] { 2, 32, 512 }) {
            ctx.ensureFaceCapacity(n);
            ctx.resetBucketScan();
            ctx.scratchBuf = null;
            int half = n >>> 1;
            for (int i = 0; i < n; i++) {
                int b = i < half ? RenderpearlTerrainAccel.BUCKET_NEG_Z : RenderpearlTerrainAccel.BUCKET_POS_Z;
                float pl = i < half ? 3f : 12f;
                int sub = RenderpearlTerrainAccel.updateBucketPlane(ctx.planeExt, b, 0f, 0f, 0f, pl);
                ctx.fBucket[i] = (byte) sub;
                ctx.subCounts[sub]++;
                ctx.counts[b]++;
            }
            var bd = RenderpearlTerrainAccel.partitionFacesIntoBuckets(ctx, 0L, n);
            check(ctx.scratchBuf == null && bd.physCount(2) == half && bd.physCount(6) == half
                && bd.physStart(2) == 0 && bd.physStart(6) == half && bd.unassignedCount() == 0,
                "-Z then +Z skips scratchBuf n=" + n);
        }
        // Full 7-bucket EMIT_ORDER (raw indices 0, 2, 4, 6, 1, 3, 5 are NOT numerically sorted).
        ctx.ensureFaceCapacity(7);
        ctx.resetBucketScan();
        ctx.scratchBuf = null;
        for (int i = 0; i < 7; i++) {
            int b = emitOrder[i];
            int sub = RenderpearlTerrainAccel.updateBucketPlane(ctx.planeExt, b, 0f, 0f, 0f, 4f);
            ctx.fBucket[i] = (byte) sub;
            ctx.subCounts[sub]++;
            ctx.counts[b]++;
        }
        var bd7 = RenderpearlTerrainAccel.partitionFacesIntoBuckets(ctx, 0L, 7);
        check(ctx.scratchBuf == null && bd7.physStart(6) == 6 && bd7.physCount(6) == 1
            && bd7.unassignedCount() == 1 && bd7.physEnd(6) == 7,
            "full 7-bucket EMIT_ORDER skips scratchBuf");

        // Negative cases for isAlreadyPartitioned (using cursor from EMIT_ORDER).
        int[] cur = new int[97];
        cur[RenderpearlTerrainAccel.BUCKET_NEG_X << 4] = 0;
        cur[RenderpearlTerrainAccel.BUCKET_NEG_Y << 4] = 1;
        cur[RenderpearlTerrainAccel.BUCKET_POS_X << 4] = 2;
        cur[(RenderpearlTerrainAccel.BUCKET_NEG_Z << 4) | 3] = 0;
        cur[(RenderpearlTerrainAccel.BUCKET_POS_Z << 4) | 12] = 2;
        int[] curSnap = cur.clone();
        byte[] rawOrder = {
            (byte) (RenderpearlTerrainAccel.BUCKET_NEG_X << 4),
            (byte) (RenderpearlTerrainAccel.BUCKET_POS_X << 4),
            (byte) (RenderpearlTerrainAccel.BUCKET_NEG_Y << 4)
        };
        check(!RenderpearlTerrainAccel.isAlreadyPartitioned(rawOrder, cur, 3),
            "raw bucket order NEG_X, POS_X, NEG_Y is not EMIT_ORDER");
        byte nz = (byte) ((RenderpearlTerrainAccel.BUCKET_NEG_Z << 4) | 3);
        byte pz = (byte) ((RenderpearlTerrainAccel.BUCKET_POS_Z << 4) | 12);
        check(!RenderpearlTerrainAccel.isAlreadyPartitioned(new byte[] { pz, pz, nz, nz }, cur, 4),
            "reversed +Z then -Z needs scatter");
        check(!RenderpearlTerrainAccel.isAlreadyPartitioned(new byte[] { nz, pz, nz, pz }, cur, 4),
            "interleaved -Z/+Z needs scatter");
        check(Arrays.equals(cur, curSnap), "isAlreadyPartitioned leaves cursor unmodified");

        // #3730: Omit the 96-entry slabStarts table whenever every occupied directional bucket
        // fits in a single slab; retain it when any direction spans two or more slabs.
        check(bd7.slabStarts == null, "7-bucket single-slab-per-direction omits slabStarts");
        for (int b = 0; b < 6; b++) {
            for (int p = 0; p <= 16; p++) {
                for (float d : new float[] { 0.0f, 0.5f }) {
                    ctx.resetBucketScan();
                    int sub = RenderpearlTerrainAccel.updateBucketPlane(ctx.planeExt, b, 0f, 0f, 0f, p + d);
                    ctx.fBucket[0] = (byte) sub;
                    ctx.subCounts[sub]++;
                    ctx.counts[b]++;
                    var bd1 = RenderpearlTerrainAccel.partitionFacesIntoBuckets(ctx, 0L, 1);
                    check(bd1.slabStarts == null, "single-plane b=" + b + " p=" + (p + d) + " omits slabStarts");
                }
            }
        }
        // Two heights (4 and 12) in POS_Y (bucket 3) must keep the 96-entry slabStarts table.
        ctx.ensureFaceCapacity(256);
        ctx.resetBucketScan();
        for (int i = 0; i < 256; i++) {
            float pl = i < 128 ? 4.0f : 12.0f;
            int sub = RenderpearlTerrainAccel.updateBucketPlane(ctx.planeExt, RenderpearlTerrainAccel.BUCKET_POS_Y, 0f, 0f, 0f, pl);
            ctx.fBucket[i] = (byte) sub;
            ctx.subCounts[sub]++;
            ctx.counts[RenderpearlTerrainAccel.BUCKET_POS_Y]++;
        }
        var bd2 = RenderpearlTerrainAccel.partitionFacesIntoBuckets(ctx, 0L, 256);
        if (!RenderpearlTerrainAccel.DISABLE_BUCKET_SLABS) {
            check(bd2.slabStarts != null && bd2.slabStarts.length == 96
                && bd2.slabStarts[(RenderpearlTerrainAccel.BUCKET_POS_Y << 4) | 4] == 0
                && bd2.slabStarts[(RenderpearlTerrainAccel.BUCKET_POS_Y << 4) | 12] == 128,
                "two-height POS_Y retains exact 96-entry slabStarts");
        }

        // #3761: Contiguous translucent GroupBuilders start at CONTIGUOUS_INIT_CMDS (4), opaque
        // builders keep DEFAULT_INIT_CMDS (256), and resetGroups shrinks excess pooled builders
        // back to GROUP_BASE_CAP (4) after GROUP_SHRINK_GRACE quiet resets.
        var ds = new RenderpearlTerrainAccel.DrawState();
        var va = (com.mojang.renderpearl.api.buffers.GpuBuffer) java.lang.reflect.Proxy.newProxyInstance(
            ClientArrivalAccelTest.class.getClassLoader(),
            new Class<?>[] { com.mojang.renderpearl.api.buffers.GpuBuffer.class },
            (p, m, a) -> { throw new AssertionError(); });
        var vb = (com.mojang.renderpearl.api.buffers.GpuBuffer) java.lang.reflect.Proxy.newProxyInstance(
            ClientArrivalAccelTest.class.getClassLoader(),
            new Class<?>[] { com.mojang.renderpearl.api.buffers.GpuBuffer.class },
            (p, m, a) -> { throw new AssertionError(); });
        var og = ds.findOrAddOpaqueGroup(0, va);
        check(og.cmds.length == RenderpearlTerrainAccel.GroupBuilder.DEFAULT_INIT_CMDS * 5,
            "opaque GroupBuilder keeps 256-command initial capacity");
        for (int i = 0; i < 64; i++) {
            var tg = ds.findOrAddGroup(2, (i & 1) == 0 ? va : vb, null, null, true);
            tg.addCmd(6, 1, 0, 0, i);
        }
        check(ds.groupCounts[2] == 64 && ds.groups[2][0].cmds.length == RenderpearlTerrainAccel.GroupBuilder.CONTIGUOUS_INIT_CMDS * 5,
            "contiguous translucent GroupBuilder starts at 4 commands");
        // First reset records gc=64 (not quiet); next GROUP_SHRINK_GRACE resets with gc=1 shrink to 4.
        ds.resetGroups();
        for (int r = 1; r < RenderpearlTerrainAccel.DrawState.GROUP_SHRINK_GRACE; r++) {
            ds.findOrAddGroup(2, va, null, null, true).addCmd(6, 1, 0, 0, 0);
            ds.resetGroups();
            check(ds.groups[2].length == 64, "translucent group pool stays warm during grace " + r);
        }
        ds.findOrAddGroup(2, va, null, null, true).addCmd(6, 1, 0, 0, 0);
        ds.resetGroups();
        check(ds.groups[2].length == RenderpearlTerrainAccel.DrawState.GROUP_BASE_CAP,
            "translucent group pool shrinks back to 4 after grace window, got " + ds.groups[2].length);

        // #3812: Regrowing right after a shrink doubles the shrink grace (once per cycle, capped at
        // GROUP_MAX_SHRINK_GRACE) so oscillating scenes stop thrashing while permanently small
        // scenes still reclaim memory.
        for (int i = 0; i < 64; i++) {
            ds.findOrAddGroup(2, (i & 1) == 0 ? va : vb, null, null, true).addCmd(6, 1, 0, 0, i);
        }
        check(ds.groupShrinkLimit[2] == RenderpearlTerrainAccel.DrawState.GROUP_SHRINK_GRACE * 2,
            "group pool doubles shrink grace once on regrow, got " + ds.groupShrinkLimit[2]);
        ds.resetGroups();
        for (int r = 0; r < RenderpearlTerrainAccel.DrawState.GROUP_SHRINK_GRACE; r++) {
            ds.findOrAddGroup(2, va, null, null, true).addCmd(6, 1, 0, 0, 0);
            ds.resetGroups();
        }
        check(ds.groups[2].length == 64, "8 small resets no longer shrink after backoff");
        for (int r = 0; r < RenderpearlTerrainAccel.DrawState.GROUP_SHRINK_GRACE; r++) {
            ds.findOrAddGroup(2, va, null, null, true).addCmd(6, 1, 0, 0, 0);
            ds.resetGroups();
        }
        check(ds.groups[2].length == RenderpearlTerrainAccel.DrawState.GROUP_BASE_CAP,
            "16 small resets still shrink after 1x backoff");

        // Same backoff on a single GroupBuilder's cmds array (1,024 -> 128 -> 1,024).
        var dsCmd = new RenderpearlTerrainAccel.DrawState();
        var cg = dsCmd.findOrAddGroup(2, va, null, null, true);
        for (int i = 0; i < 1024; i++) cg.addCmd(6, 1, 0, 0, i);
        dsCmd.resetGroups();
        for (int r = 0; r < RenderpearlTerrainAccel.DrawState.GROUP_SHRINK_GRACE; r++) {
            var g = dsCmd.findOrAddGroup(2, va, null, null, true);
            for (int i = 0; i < 128; i++) g.addCmd(6, 1, 0, 0, i);
            dsCmd.resetGroups();
        }
        check(dsCmd.groups[2][0].cmds.length == 256 * 5, "isolated 1024-cmd peak shrinks to 256");
        var cg2 = dsCmd.findOrAddGroup(2, va, null, null, true);
        for (int i = 0; i < 1024; i++) cg2.addCmd(6, 1, 0, 0, i);
        check(cg2.shrinkGrace == RenderpearlTerrainAccel.DrawState.GROUP_SHRINK_GRACE * 2,
            "GroupBuilder doubles shrinkGrace once on regrow, got " + cg2.shrinkGrace);
        dsCmd.resetGroups();
        for (int r = 0; r < RenderpearlTerrainAccel.DrawState.GROUP_SHRINK_GRACE; r++) {
            var g = dsCmd.findOrAddGroup(2, va, null, null, true);
            for (int i = 0; i < 128; i++) g.addCmd(6, 1, 0, 0, i);
            dsCmd.resetGroups();
        }
        check(dsCmd.groups[2][0].cmds.length == 1024 * 5, "8 small resets keep 1024-cmd buffer after backoff");

        // #3930: fadeInfoRing stays unallocated on zero-fade/empty uploads, writeSectionInfo writes
        // strictly infoCount * 24 bytes (leaving trailing bytes untouched) identically for direct
        // and heap ByteBuffers, and DrawState.close() closes cleanly without allocating a ring.
        var dsFade = new RenderpearlTerrainAccel.DrawState();
        check(dsFade.fadeInfoRing.ring == null && dsFade.uploadFadeInfo(0) == null
            && dsFade.fadeInfoRing.ring == null,
            "i3930: zero-byte fade upload leaves fadeInfoRing unallocated");
        dsFade.pushSectionInfo(16, -64, 32, 0.25f, 100, 200);
        dsFade.pushSectionInfo(-16, 80, 48, 0.75f, 300, 400);
        int infoBytes = 2 * 24;
        var direct = java.nio.ByteBuffer.allocateDirect(infoBytes + 16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        var heap = java.nio.ByteBuffer.allocate(infoBytes + 16).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        for (int i = 0; i < infoBytes + 16; i++) {
            direct.put(i, (byte) 0x5A);
            heap.put(i, (byte) 0x5A);
        }
        dsFade.writeSectionInfo(direct, infoBytes);
        dsFade.writeSectionInfo(heap, infoBytes);
        byte[] dBytes = new byte[infoBytes + 16];
        byte[] hBytes = new byte[infoBytes + 16];
        direct.get(0, dBytes);
        heap.get(0, hBytes);
        check(Arrays.equals(dBytes, hBytes), "i3930: direct and heap writeSectionInfo match byte-for-byte");
        check(direct.getInt(0) == 16 && Float.intBitsToFloat(direct.getInt(12)) == 0.25f
            && direct.getInt(24) == -16 && Float.intBitsToFloat(direct.getInt(36)) == 0.75f
            && dBytes[infoBytes] == (byte) 0x5A && dBytes[infoBytes + 15] == (byte) 0x5A,
            "i3930: writeSectionInfo writes exact section info and leaves trailing region untouched");
        dsFade.close();
        check(dsFade.fadeInfoRing.ring == null && dsFade.drawDataRing.ring == null,
            "i3930: DrawState.close leaves rings null");

        // #3934: collectAnimatedSprites skips traversing candMeta when curAnyAnimated is false
        // (verified with null candMeta entries and unchanged animStamp), still respects the keep
        // mask when true, and beginRebuild resets curAnyAnimated to false.
        var dsAnim = new RenderpearlTerrainAccel.DrawState();
        dsAnim.beginRebuild();
        dsAnim.curCandCount = 64;
        int stampBefore = dsAnim.animStamp;
        RenderpearlTerrainAccel.collectAnimatedSprites(dsAnim);
        check(dsAnim.animCount == 0 && dsAnim.animStamp == stampBefore,
            "i3934: collectAnimatedSprites skips candidate scan when curAnyAnimated is false");
        dsAnim.curAnyAnimated = true;
        dsAnim.curCandCount = 2;
        dsAnim.candMeta[0] = new RenderpearlTerrainAccel.MeshMeta();
        dsAnim.candMeta[1] = null; // masked out by hookKeep[1] == 0
        dsAnim.curHasKeepMask = true;
        dsAnim.hookKeep = new byte[] { 1, 0 };
        RenderpearlTerrainAccel.collectAnimatedSprites(dsAnim);
        check(dsAnim.animCount == 0 && dsAnim.animStamp != stampBefore,
            "i3934: collectAnimatedSprites runs and respects keep mask when curAnyAnimated is true");
        dsAnim.beginRebuild();
        check(!dsAnim.curAnyAnimated && dsAnim.animCount == 0,
            "i3934: beginRebuild resets curAnyAnimated");

        // #3937: Bounded, deduplicated pending dirty-node queue, overflow/reassignment fallback,
        // and visible-index resolution (0 hits for off-screen nodes, sorted visibleSections order,
        // and -1 fallback on unexpected in-place mutation).
        boolean prevRb = RenderpearlTerrainAccel.terrainRebuildEnabled;
        try {
            RenderpearlTerrainAccel.terrainRebuildEnabled = true;
            long[] drainedBuf = new long[RenderpearlTerrainAccel.MAX_PENDING_DIRTY_NODES];
            long[] epOut = new long[1];
            // Reset to clean (non-overflowed) state.
            RenderpearlTerrainAccel.drainPendingDirtyNodes(drainedBuf, epOut);
            // 54 setDirty calls across 27 distinct nodes (2x duplicates) collapse to 27.
            for (int r = 0; r < 2; r++) {
                for (int i = 0; i < 27; i++) {
                    RenderpearlTerrainAccel.onSectionMarkedDirty(1000L + i);
                }
            }
            int d27 = RenderpearlTerrainAccel.drainPendingDirtyNodes(drainedBuf, epOut);
            check(d27 == 27, "i3937: 54 duplicate dirty calls collapse to 27, got " + d27);
            // Overflow past MAX_PENDING_DIRTY_NODES returns -1 (forces full scan), then resets.
            for (int i = 0; i <= RenderpearlTerrainAccel.MAX_PENDING_DIRTY_NODES; i++) {
                RenderpearlTerrainAccel.onSectionMarkedDirty(5000L + i);
            }
            check(RenderpearlTerrainAccel.drainPendingDirtyNodes(drainedBuf, epOut) == -1,
                "i3937: overflow past MAX_PENDING_DIRTY_NODES requests full scan");
            check(RenderpearlTerrainAccel.drainPendingDirtyNodes(drainedBuf, epOut) == 0,
                "i3937: drain after overflow resets to empty");
            // bumpDirtyMutationEpoch (reassignment / tracker init / reset) forces full scan.
            RenderpearlTerrainAccel.onSectionMarkedDirty(42L);
            RenderpearlTerrainAccel.bumpDirtyMutationEpoch();
            check(RenderpearlTerrainAccel.drainPendingDirtyNodes(drainedBuf, epOut) == -1,
                "i3937: bumpDirtyMutationEpoch forces full scan");

            // resolveChangedDirtyIndices: off-screen -> 0 hits; stale/null slot -> -1 fallback.
            var visIdx = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
            visIdx.defaultReturnValue(-1);
            for (int i = 0; i < 310; i++) visIdx.put(10_000L + i, i);
            int[] idxOut = new int[16];
            check(RenderpearlTerrainAccel.resolveChangedDirtyIndices(
                new long[] { 999L, 888L, 777L }, 3, visIdx, new Object[310], 310, idxOut) == 0,
                "i3937: off-screen dirty nodes produce 0 visible hits");
            check(RenderpearlTerrainAccel.resolveChangedDirtyIndices(
                new long[] { 10_005L }, 1, visIdx, new Object[310], 310, idxOut) == -1,
                "i3937: null/stale visibleSections entry falls back to full scan");
            RenderpearlTerrainAccel.onLevelReset();
        } finally {
            RenderpearlTerrainAccel.terrainRebuildEnabled = prevRb;
        }

        // #3961 (full CP): Confirm SECTION_COL_MASK matches 26.4.1 SectionPos.getZeroNode bit-for-bit.
        int[][] coords = { { 0, -4, 0 }, { -1, 19, -1 }, { 12345, -64, -54321 }, { -1875000, 127, 1875000 } };
        for (int[] c : coords) {
            long n = net.minecraft.core.SectionPos.asLong(c[0], c[1], c[2]);
            check((n & RenderpearlTerrainAccel.SECTION_COL_MASK) == net.minecraft.core.SectionPos.getZeroNode(n),
                "i3961: SECTION_COL_MASK matches SectionPos.getZeroNode for " + Arrays.toString(c));
        }
    }
}
