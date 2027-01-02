package com.marrow.mc264;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import org.joml.Matrix4d;
import org.joml.Matrix4f;
import org.joml.Vector4d;

/**
 * Conservative-soundness fuzz and Hi-Z invariant test suite for {@link TerrainSwOccluder}.
 *
 * <p>Verifies zero false culls against exact double-precision ray-AABB intersections across
 * random reverse-Z perspective cameras, near-clipped boxes, 1/2/3 entry planes, grazing planes,
 * packed {@code 4x4} terrace grids (including elevated cameras exercising
 * {@code scanLevelRangeDown}), and {@code 8x8} Hi-Z tile boundary/pinhole cases.
 */
public final class TerrainSwOccluderTest {
    private static int checks;

    private TerrainSwOccluderTest() {}

    private record Box(double x0, double y0, double z0, double x1, double y1, double z1) {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    /** Builds a reverse-Z {@code [0, 1]} perspective projection (near -> 1, far -> 0). */
    private static Matrix4f reverseZPerspective(float fovYRad, float aspect, float zNear, float zFar) {
        float f = (float) (1.0 / Math.tan(fovYRad * 0.5));
        float a = zNear / (zFar - zNear);
        float b = (zFar * zNear) / (zFar - zNear);
        // Column-major: z_clip = a * z_view + b, w_clip = -z_view (right-handed, looking down -Z).
        return new Matrix4f(
            f / aspect, 0.0f, 0.0f, 0.0f,
            0.0f, f, 0.0f, 0.0f,
            0.0f, 0.0f, a, -1.0f,
            0.0f, 0.0f, b, 0.0f
        );
    }

    private static Matrix4f makeMvp(
        float fovDeg, float aspect, float zNear, float zFar,
        float yaw, float pitch, float roll,
        float bobX, float bobY, float bobZ
    ) {
        Matrix4f proj = reverseZPerspective((float) Math.toRadians(fovDeg), aspect, zNear, zFar);
        Matrix4f view = new Matrix4f()
            .rotateZ(roll)
            .rotateX(pitch)
            .rotateY(yaw)
            .translate(-bobX, -bobY, -bobZ);
        return proj.mul(view);
    }

    /** Returns entry {@code t} in {@code [0, maxT]} for ray {@code o + t * d}, or {@code +Inf}. */
    private static double rayBoxEntry(
        double ox, double oy, double oz,
        double dx, double dy, double dz,
        Box b
    ) {
        double tMin = 0.0;
        double tMax = Double.POSITIVE_INFINITY;
        if (Math.abs(dx) < 1.0e-15) {
            if (ox < b.x0 || ox > b.x1) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dx;
            double t0 = (b.x0 - ox) * inv;
            double t1 = (b.x1 - ox) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tMin = Math.max(tMin, t0);
            tMax = Math.min(tMax, t1);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }
        if (Math.abs(dy) < 1.0e-15) {
            if (oy < b.y0 || oy > b.y1) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dy;
            double t0 = (b.y0 - oy) * inv;
            double t1 = (b.y1 - oy) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tMin = Math.max(tMin, t0);
            tMax = Math.min(tMax, t1);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }
        if (Math.abs(dz) < 1.0e-15) {
            if (oz < b.z0 || oz > b.z1) return Double.POSITIVE_INFINITY;
        } else {
            double inv = 1.0 / dz;
            double t0 = (b.z0 - oz) * inv;
            double t1 = (b.z1 - oz) * inv;
            if (t0 > t1) { double tmp = t0; t0 = t1; t1 = tmp; }
            tMin = Math.max(tMin, t0);
            tMax = Math.min(tMax, t1);
            if (tMin > tMax) return Double.POSITIVE_INFINITY;
        }
        return tMin;
    }

    private static int verifyOccludedCandidate(
        Matrix4d mvpD, double ex, double ey, double ez,
        List<Box> occluders, Box cand, SplittableRandom rng, int samples, String tag
    ) {
        Vector4d v = new Vector4d();
        int tested = 0;
        for (int s = 0; s < samples; s++) {
            double px;
            double py;
            double pz;
            if (s < 8) {
                px = (s & 1) == 0 ? cand.x0 : cand.x1;
                py = (s & 2) == 0 ? cand.y0 : cand.y1;
                pz = (s & 4) == 0 ? cand.z0 : cand.z1;
            } else {
                px = cand.x0 + rng.nextDouble() * (cand.x1 - cand.x0);
                py = cand.y0 + rng.nextDouble() * (cand.y1 - cand.y0);
                pz = cand.z0 + rng.nextDouble() * (cand.z1 - cand.z0);
            }
            v.set(px, py, pz, 1.0);
            mvpD.transform(v);
            if (!(v.w > 1.0e-6)) {
                continue;
            }
            double nx = v.x / v.w;
            double ny = v.y / v.w;
            double nz = v.z / v.w;
            if (nx < -1.0 || nx > 1.0 || ny < -1.0 || ny > 1.0 || nz < 0.0 || nz > 1.0) {
                continue;
            }
            double dx = px - ex;
            double dy = py - ey;
            double dz = pz - ez;
            boolean blocked = false;
            double bestAnyT = Double.POSITIVE_INFINITY;
            for (int i = 0, n = occluders.size(); i < n; i++) {
                double t = rayBoxEntry(ex, ey, ez, dx, dy, dz, occluders.get(i));
                if (t < bestAnyT) {
                    bestAnyT = t;
                }
                // Ignore near-clipped occluder hits; another occluder behind the near plane may block.
                if (t < 1.0 - 1.0e-6) {
                    v.set(ex + dx * t, ey + dy * t, ez + dz * t, 1.0);
                    mvpD.transform(v);
                    if (v.w > 0.0 && v.z / v.w <= 1.0 + 1.0e-6) {
                        blocked = true;
                        break;
                    }
                }
            }
            tested++;
            if (!blocked) {
                throw new AssertionError("FALSE CULL (" + tag + "): bestAnyT=" + bestAnyT
                    + " ndc=(" + nx + "," + ny + "," + nz + ") cand=" + cand);
            }
        }
        return tested;
    }

    private static void testInvalidMatricesAndEdgeCases() {
        TerrainSwOccluder occ = new TerrainSwOccluder();
        check(!occ.begin(null, 0, 0, 0), "null mvp rejected");
        check(!occ.begin(new Matrix4f().zero(), 0, 0, 0), "singular mvp rejected");
        check(!occ.begin(new Matrix4f().ortho(-10, 10, -10, 10, 0.1f, 100f, true), 0, 0, 0),
            "ortho mvp rejected");
        // Standard forward-Z [0, 1] must be rejected.
        Matrix4f fwd = new Matrix4f().perspective((float) Math.toRadians(70.0), 16f / 9f, 0.05f, 512f, true);
        check(!occ.begin(fwd, 0, 0, 0), "forward-Z mvp rejected");

        // Valid reverse-Z: big wall at z in [-12, -10] occludes a box at z in [-40, -30].
        Matrix4f mvp = makeMvp(70f, 16f / 9f, 0.05f, 512f, 0f, 0f, 0f, 0f, 0f, 0f);
        check(occ.begin(mvp, 0, 64, 0), "reverse-Z mvp accepted");
        check(!occ.hasOccluders(), "initially empty");
        check(occ.verifyHiZInvariant(), "empty Hi-Z valid");
        occ.rasterizeBox(-30f, -20f, -12f, 30f, 20f, -10f);
        check(occ.hasOccluders(), "wall wrote zbuf");
        check(occ.verifyHiZInvariant(), "dirty Hi-Z invariant holds after wall");
        check(occ.isOccluded(-4f, -4f, -40f, 4f, 4f, -30f), "box behind wall occluded");
        check(occ.verifyHiZInvariant(), "Hi-Z invariant holds after query");
        // Too close (<= 16 blocks from eye) must never cull.
        check(!occ.isOccluded(-1f, -1f, -15f, 1f, 1f, -13f), "near box not culled");
        // In front of wall must never cull.
        check(!occ.isOccluded(-1f, -1f, -9f, 1f, 1f, -8f), "front box not culled");
        // NaN/Inf coordinates must never cull.
        check(!occ.isOccluded(Float.NaN, -1f, -40f, 1f, 1f, -30f), "NaN x0 not culled");
        check(!occ.isOccluded(-1f, -1f, -40f, Float.POSITIVE_INFINITY, 1f, -30f), "Inf x1 not culled");

        // Pinhole gap between two walls inside an 8x8 tile must NOT cull a box spanning the gap.
        check(occ.begin(mvp, 0, 64, 0), "begin pinhole test");
        occ.rasterizeBox(-30f, -20f, -12f, -0.05f, 20f, -10f);
        occ.rasterizeBox(0.05f, -20f, -12f, 30f, 20f, -10f);
        check(occ.verifyHiZInvariant(), "pinhole Hi-Z invariant");
        check(!occ.isOccluded(-8f, -8f, -40f, 8f, 8f, -30f), "box spanning narrow gap not culled");
        check(occ.isOccluded(4f, -4f, -40f, 10f, 4f, -30f), "box fully right of gap occluded");
        check(occ.verifyHiZInvariant(), "pinhole Hi-Z invariant after queries");

        // Eye inside occluder box must be safely ignored.
        check(occ.begin(mvp, 0, 64, 0), "begin eye-inside test");
        occ.rasterizeBox(-5f, -5f, -5f, 5f, 5f, 5f);
        check(!occ.hasOccluders(), "eye-inside box ignored");
    }

    private static void testRandomBoxFuzz() {
        SplittableRandom rng = new SplittableRandom(0x5EED31A7L);
        TerrainSwOccluder occ = new TerrainSwOccluder();
        int totalBoxes = 0;
        int totalCands = 0;
        int totalCulled = 0;
        int totalRays = 0;
        int cameras = 180;
        for (int c = 0; c < cameras; c++) {
            float fov = 50f + (float) rng.nextDouble() * 60f;
            float aspect = 1.2f + (float) rng.nextDouble() * 1.2f;
            float zNear = 0.05f + (float) rng.nextDouble() * 0.2f;
            float zFar = 256f + (float) rng.nextDouble() * 768f;
            float yaw = (float) (rng.nextDouble() * Math.PI * 2.0);
            float pitch = (float) ((rng.nextDouble() - 0.5) * Math.PI * 0.85);
            float roll = (c % 3 == 0) ? (float) ((rng.nextDouble() - 0.5) * 0.4) : 0.0f;
            float bobX = (c % 4 == 0) ? (float) ((rng.nextDouble() - 0.5) * 0.2) : 0.0f;
            float bobY = (c % 4 == 0) ? (float) ((rng.nextDouble() - 0.5) * 0.2) : 0.0f;
            float bobZ = (c % 4 == 0) ? (float) ((rng.nextDouble() - 0.5) * 0.2) : 0.0f;
            Matrix4f mvp = makeMvp(fov, aspect, zNear, zFar, yaw, pitch, roll, bobX, bobY, bobZ);
            Matrix4d mvpD = new Matrix4d(mvp);
            Matrix4d invD = new Matrix4d(mvpD).invert();
            double ex = invD.m20() / invD.m23();
            double ey = invD.m21() / invD.m23();
            double ez = invD.m22() / invD.m23();
            check(occ.begin(mvp, 0, 0, 0), "fuzz begin cam " + c);

            // Forward direction in camera-relative world space (from view inverse).
            Vector4d fwd = new Vector4d(0, 0, 0.01, 1);
            invD.transform(fwd);
            double fx = fwd.x / fwd.w - ex;
            double fy = fwd.y / fwd.w - ey;
            double fz = fwd.z / fwd.w - ez;
            double fl = Math.sqrt(fx * fx + fy * fy + fz * fz);
            fx /= fl; fy /= fl; fz /= fl;

            List<Box> boxes = new ArrayList<>(48);
            int nOcc = 35;
            for (int i = 0; i < nOcc; i++) {
                double dist = (i < 5) ? (0.3 + rng.nextDouble() * 4.0) : (4.0 + rng.nextDouble() * 45.0);
                double spread = dist * 0.8 + 4.0;
                double cx = ex + fx * dist + (rng.nextDouble() - 0.5) * spread;
                double cy = ey + fy * dist + (rng.nextDouble() - 0.5) * spread;
                double cz = ez + fz * dist + (rng.nextDouble() - 0.5) * spread;
                double hx = 1.5 + rng.nextDouble() * 14.0;
                double hy = 1.5 + rng.nextDouble() * 12.0;
                double hz = 1.5 + rng.nextDouble() * 14.0;
                float x0 = (float) (cx - hx), x1 = (float) (cx + hx);
                float y0 = (float) (cy - hy), y1 = (float) (cy + hy);
                float z0 = (float) (cz - hz), z1 = (float) (cz + hz);
                // Force occasional grazing planes near eye axis.
                if (i == 6) {
                    x0 = (float) (ex + 0.025);
                    x1 = x0 + 12.0f;
                }
                if (ex >= x0 && ex <= x1 && ey >= y0 && ey <= y1 && ez >= z0 && ez <= z1) {
                    continue;
                }
                occ.rasterizeBox(x0, y0, z0, x1, y1, z1);
                boxes.add(new Box(x0, y0, z0, x1, y1, z1));
                totalBoxes++;
                if ((i & 7) == 7) {
                    check(occ.verifyHiZInvariant(), "Hi-Z invariant mid-frame cam=" + c + " i=" + i);
                }
            }
            check(occ.verifyHiZInvariant(), "Hi-Z invariant end-frame cam=" + c);

            for (int j = 0; j < 60; j++) {
                double dist = 18.0 + rng.nextDouble() * 120.0;
                double spread = dist * 0.7;
                double cx = ex + fx * dist + (rng.nextDouble() - 0.5) * spread;
                double cy = ey + fy * dist + (rng.nextDouble() - 0.5) * spread;
                double cz = ez + fz * dist + (rng.nextDouble() - 0.5) * spread;
                double hx = 0.5 + rng.nextDouble() * 8.0;
                double hy = 0.5 + rng.nextDouble() * 8.0;
                double hz = 0.5 + rng.nextDouble() * 8.0;
                float x0 = (float) (cx - hx), x1 = (float) (cx + hx);
                float y0 = (float) (cy - hy), y1 = (float) (cy + hy);
                float z0 = (float) (cz - hz), z1 = (float) (cz + hz);
                totalCands++;
                if (occ.isOccluded(x0, y0, z0, x1, y1, z1)) {
                    totalCulled++;
                    totalRays += verifyOccludedCandidate(
                        mvpD, ex, ey, ez, boxes, new Box(x0, y0, z0, x1, y1, z1),
                        rng, 24, "box cam=" + c + " j=" + j);
                }
            }
            check(occ.verifyHiZInvariant(), "Hi-Z invariant post-query cam=" + c);
        }
        check(totalBoxes + totalCands >= 15_000, "enough boxes tested: " + (totalBoxes + totalCands));
        check(totalCulled >= 1_000, "enough candidates actually culled: " + totalCulled);
        check(totalRays >= 25_000, "enough rays verified: " + totalRays);
        System.out.println("[TerrainSwOccluderTest] boxFuzz: occ=" + totalBoxes
            + " cand=" + totalCands + " culled=" + totalCulled + " rays=" + totalRays + " fp=0");
    }

    private static void testTerraceGridFuzz() {
        SplittableRandom rng = new SplittableRandom(0xC0FFEE31L);
        TerrainSwOccluder occ = new TerrainSwOccluder();
        int totalCulled = 0;
        int totalRays = 0;
        int totalBuilt = 0;
        for (int t = 0; t < 24; t++) {
            double camX = -329.5 + (rng.nextDouble() - 0.5) * 40.0;
            // Alternate surface (y~74) and elevated fly (y~110) cameras to hit scanLevelRangeDown.
            double camY = (t & 1) == 0 ? 74.0 + rng.nextDouble() * 8.0 : 110.0 + rng.nextDouble() * 12.0;
            double camZ = 92.5 + (rng.nextDouble() - 0.5) * 40.0;
            float yaw = (float) (rng.nextDouble() * Math.PI * 2.0);
            float pitch = (t & 1) == 0
                ? (float) ((rng.nextDouble() - 0.5) * 0.4)
                : (float) (0.2 + rng.nextDouble() * 0.5);
            Matrix4f mvp = makeMvp(70f, 16f / 9f, 0.05f, 512f, yaw, pitch, 0f, 0f, 0f, 0f);
            Matrix4d mvpD = new Matrix4d(mvp);
            check(occ.begin(mvp, camX, camY, camZ), "grid begin " + t);

            List<Box> cols = new ArrayList<>(2048);
            int baseSx = ((int) Math.floor(camX)) >> 4;
            int baseSz = ((int) Math.floor(camZ)) >> 4;
            for (int dsz = -4; dsz <= 4; dsz++) {
                for (int dsx = -4; dsx <= 4; dsx++) {
                    int ox = (baseSx + dsx) << 4;
                    int oz = (baseSz + dsz) << 4;
                    int oy = 64;
                    int mask = 0;
                    long lo = 0L;
                    long hi = 0L;
                    int extendDown = rng.nextInt(3) * 16;
                    for (int col = 0; col < 16; col++) {
                        if (rng.nextDouble() < 0.08) {
                            continue; // leave occasional holes/caves
                        }
                        int ly0 = rng.nextDouble() < 0.8 ? 0 : rng.nextInt(6);
                        int ly1 = Math.min(15, ly0 + 4 + rng.nextInt(12));
                        int packed = ly0 | (ly1 << 4);
                        mask |= (1 << col);
                        if (col < 8) {
                            lo |= ((long) packed) << (col << 3);
                        } else {
                            hi |= ((long) packed) << ((col - 8) << 3);
                        }
                        double wx0 = ox + (col & 3) * 4 - camX;
                        double wz0 = oz + (col >>> 2) * 4 - camZ;
                        double wy0 = oy + ly0 - (ly0 == 0 ? extendDown : 0) - camY;
                        double wy1 = oy + ly1 + 1 - camY;
                        cols.add(new Box(wx0, wy0, wz0, wx0 + 4.0, wy1, wz0 + 4.0));
                    }
                    occ.addSection(ox, oy, oz, (short) mask, lo, hi, extendDown);
                }
            }
            // Add a couple of full sections beneath the terrain.
            occ.addFullSection(baseSx << 4, 48, (baseSz + 1) << 4);
            double fx0 = (baseSx << 4) - camX;
            double fz0 = ((baseSz + 1) << 4) - camZ;
            cols.add(new Box(fx0, 48 - camY, fz0, fx0 + 16.0, 64 - camY, fz0 + 16.0));

            int built = occ.buildAndRasterize();
            totalBuilt += built;
            check(occ.verifyHiZInvariant(), "grid Hi-Z exact after buildAndRasterize t=" + t);

            // Test underground and behind-hill candidate sections.
            for (int dsz = -6; dsz <= 6; dsz++) {
                for (int dsx = -6; dsx <= 6; dsx++) {
                    for (int sy = 2; sy <= 4; sy++) {
                        float x0 = (float) (((baseSx + dsx) << 4) - camX);
                        float y0 = (float) ((sy << 4) - camY);
                        float z0 = (float) (((baseSz + dsz) << 4) - camZ);
                        if (occ.isOccluded(x0, y0, z0, x0 + 16f, y0 + 16f, z0 + 16f)) {
                            totalCulled++;
                            totalRays += verifyOccludedCandidate(
                                mvpD, 0.0, 0.0, 0.0, cols,
                                new Box(x0, y0, z0, x0 + 16.0, y0 + 16.0, z0 + 16.0),
                                rng, 12, "grid t=" + t + " s=(" + dsx + "," + sy + "," + dsz + ")");
                        }
                    }
                }
            }
        }
        check(totalBuilt > 0 && totalCulled >= 50, "grid culled=" + totalCulled + " built=" + totalBuilt);
        System.out.println("[TerrainSwOccluderTest] gridFuzz: built=" + totalBuilt
            + " culled=" + totalCulled + " rays=" + totalRays + " fp=0");
    }

    private static void runMicrobench() {
        SplittableRandom rng = new SplittableRandom(42L);
        int secs = 16 * 16;
        int[] ox = new int[secs];
        int[] oz = new int[secs];
        short[] masks = new short[secs];
        long[] los = new long[secs];
        long[] his = new long[secs];
        int idx = 0;
        for (int sz = -8; sz < 8; sz++) {
            for (int sx = -8; sx < 8; sx++) {
                ox[idx] = sx << 4;
                oz[idx] = sz << 4;
                int m = 0;
                long lo = 0L;
                long hi = 0L;
                for (int col = 0; col < 16; col++) {
                    if (rng.nextDouble() < 0.05) continue;
                    int h = 4 + (int) (5.0 * (1.0 + Math.sin((sx * 4 + (col & 3)) * 0.15)
                        * Math.cos((sz * 4 + (col >>> 2)) * 0.15)));
                    h = Math.max(1, Math.min(15, h));
                    m |= 1 << col;
                    long p = (long) (h << 4);
                    if (col < 8) lo |= p << (col << 3);
                    else hi |= p << ((col - 8) << 3);
                }
                masks[idx] = (short) m;
                los[idx] = lo;
                his[idx] = hi;
                idx++;
            }
        }
        TerrainSwOccluder occ = new TerrainSwOccluder();
        Matrix4f mvp = makeMvp(70f, 16f / 9f, 0.05f, 512f, 0.3f, 0.26f, 0f, 0f, 0f, 0f);
        for (double camY : new double[] { 78.0, 110.0 }) {
            int sink = 0;
            for (int it = 0; it < 3000; it++) {
                occ.begin(mvp, 0.5, camY, 0.5);
                for (int i = 0; i < secs; i++) {
                    occ.addSection(ox[i], 64, oz[i], masks[i], los[i], his[i], 32);
                }
                sink += occ.buildAndRasterize();
            }
            int iters = 2000;
            long t0 = System.nanoTime();
            int boxes = 0;
            int culled = 0;
            for (int it = 0; it < iters; it++) {
                occ.begin(mvp, 0.5, camY, 0.5);
                for (int i = 0; i < secs; i++) {
                    occ.addSection(ox[i], 64, oz[i], masks[i], los[i], his[i], 32);
                }
                boxes = occ.buildAndRasterize();
                culled = 0;
                for (int i = 0; i < secs; i++) {
                    if (occ.isOccluded(ox[i] - 0.5f, (float) (32 - camY), oz[i] - 0.5f,
                        ox[i] + 15.5f, (float) (48 - camY), oz[i] + 15.5f)) {
                        culled++;
                    }
                }
                sink += boxes + culled;
            }
            double us = (System.nanoTime() - t0) / 1000.0 / iters;
            System.out.printf("[TerrainSwOccluderTest] bench camY=%.0f: %.1f us/frame (boxes=%d culled=%d sink=%d)%n",
                camY, us, boxes, culled, sink);
        }
    }

    private static void checkSpirvHeader(byte[] spv, String label) {
        check(spv != null && spv.length >= 20 && (spv.length & 3) == 0, label + " length aligned >= 20");
        java.nio.ByteBuffer bb = java.nio.ByteBuffer.wrap(spv).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        check(bb.getInt(0) == 0x0723_0203, label + " SPIR-V magic");
        check(bb.getInt(4) == 0x0001_0000, label + " SPIR-V 1.0 version");
        check(bb.getInt(12) > 0, label + " SPIR-V bound > 0");
    }

    private static com.marrow.hostcore.LodBridgeCodec.RegionDesc lodDesc(
        long id, int dim, int pass, int fmt, int flags,
        double ox, double oy, double oz, float minD, float maxD
    ) {
        return new com.marrow.hostcore.LodBridgeCodec.RegionDesc(
            id, dim, pass, fmt, 2, flags,
            ox, oy, oz, 1.0f, 1.0f,
            0.0f, 0.0f, 0.0f, 16.0f, 16.0f, 16.0f,
            minD, maxD
        );
    }

    private static void testLodRendererMathAndShaders() {
        // 1. Reversed-Z finite & infinite-far 6-plane frustum culling (looking down -Z, z in [0, 1]).
        Matrix4f revZ = new Matrix4f().setPerspective((float) Math.toRadians(90.0), 1.0f, 1000.0f, 0.1f, true);
        float[] planes = new float[24];
        Mc264LodRenderer.extractFrustumPlanes(revZ, true, planes);
        check(Mc264LodRenderer.isAabbInFrustum(planes, -8f, -8f, -100f, 8f, 8f, -80f), "lod frustum: ahead visible");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -8f, -8f, 10f, 8f, 8f, 30f), "lod frustum: behind culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, 200f, -8f, -100f, 220f, 8f, -80f), "lod frustum: right culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -220f, -8f, -100f, -200f, 8f, -80f), "lod frustum: left culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -8f, 200f, -100f, 8f, 220f, -80f), "lod frustum: top culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -8f, -220f, -100f, 8f, -200f, -80f), "lod frustum: bottom culled");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -8f, -8f, -1200f, 8f, 8f, -1050f), "lod frustum: beyond far culled");
        check(Mc264LodRenderer.isAabbInFrustum(planes, -8f, -8f, -10f, 8f, 8f, 10f), "lod frustum: straddling near kept");

        // Infinite reversed-Z far plane: row2 = (0, 0, 0, near).
        Matrix4f infRevZ = new Matrix4f(
            1f, 0f, 0f, 0f,
            0f, 1f, 0f, 0f,
            0f, 0f, 0f, -1f,
            0f, 0f, 0.05f, 0f
        );
        Mc264LodRenderer.extractFrustumPlanes(infRevZ, true, planes);
        check(Mc264LodRenderer.isAabbInFrustum(planes, -16f, -16f, -32000f, 16f, 16f, -31900f), "lod inf revZ: 32km visible");
        check(!Mc264LodRenderer.isAabbInFrustum(planes, -16f, -16f, 1f, 16f, 16f, 10f), "lod inf revZ: behind culled");

        // 2. Distance band (double precision, no overflow at 30M blocks).
        check(Mc264LodRenderer.isAabbInDistanceBand(100, 0, 0, 116, 16, 16, 50f, 200f), "lod dist: inside");
        check(!Mc264LodRenderer.isAabbInDistanceBand(250, 0, 0, 266, 16, 16, 50f, 200f), "lod dist: beyond max");
        check(!Mc264LodRenderer.isAabbInDistanceBand(0, 0, 0, 10, 10, 10, 50f, 200f), "lod dist: inside min");
        check(Mc264LodRenderer.isAabbInDistanceBand(3.0e7, 0, 0, 3.0e7 + 16, 16, 16, 50f, 0f), "lod dist: unbounded max at 30M");
        check(!Mc264LodRenderer.isAabbInDistanceBand(3.0e7, 0, 0, 3.0e7 + 16, 16, 16, 0f, 4096f), "lod dist: 30M culled");

        // 3. f64 camera-relative origin (zero jitter at 30,000,000 blocks) and 32 B instance packing.
        java.nio.ByteBuffer inst = java.nio.ByteBuffer.allocate(32).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        Mc264LodRenderer.putInstance32(
            inst, 29_999_990.125, 64.5, -29_999_990.25,
            29_999_990.0, 64.0, -29_999_990.0,
            4.0f, 2.0f, 5, 0.75f, com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED
        );
        check(inst.position() == 32, "lod instance size 32 B");
        check(inst.getFloat(0) == 0.125f, "lod f64 relX exact at 30M: " + inst.getFloat(0));
        check(inst.getFloat(4) == 0.5f, "lod f64 relY exact");
        check(inst.getFloat(8) == -0.25f, "lod f64 relZ exact at -30M: " + inst.getFloat(8));
        check(inst.getFloat(12) == 4.0f && inst.getFloat(16) == 2.0f, "lod instance scales");
        check(inst.getFloat(20) == 5.0f && inst.getFloat(24) == 0.75f, "lod instance lod/fade");
        check(inst.getInt(28) == com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED, "lod instance flags");

        // 4. Sequential u32 quad IBO (0, 1, 2, 2, 3, 0).
        java.nio.ByteBuffer ibo = java.nio.ByteBuffer.allocate(2 * 6 * 4).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        Mc264LodRenderer.fillSequentialQuadIndices(ibo, 2);
        int[] expectIdx = { 0, 1, 2, 2, 3, 0, 4, 5, 6, 6, 7, 4 };
        for (int i = 0; i < expectIdx.length; i++) {
            check(ibo.getInt(i * 4) == expectIdx[i], "lod quad ibo[" + i + "]");
        }

        // 5. Graceful memory-info queries when neither Vulkan nor Metal is initialized.
        long[] mem3 = { 99L, 99L, 99L };
        check(!RenderpearlVulkanAccel.queryMemoryInfo(mem3) && mem3[0] == 0L && mem3[1] == 0L && mem3[2] == 0L,
            "vulkan queryMemoryInfo inactive zeroes out3");
        mem3[0] = 99L; mem3[1] = 99L; mem3[2] = 99L;
        check(!com.marrow.mc264.metal.MetalBackend.queryMemoryInfo(mem3) && mem3[0] == 0L && mem3[1] == 0L && mem3[2] == 0L,
            "metal queryMemoryInfo unloaded zeroes out3");

        // 6. Embedded SPIR-V header checks (always run) + shaderc compile/validate & MSL (when natives present).
        byte[] vsSpv = Mc264LodRenderer.lodV16VertSpv();
        byte[] fsSpv = Mc264LodRenderer.lodV16FragSpv();
        byte[] fdSpv = Mc264LodRenderer.lodV16DitherFragSpv();
        byte[] ftSpv = Mc264LodRenderer.lodV16TransFragSpv();
        byte[] bgvSpv = com.marrow.mc264.bloodstream.BloodstreamSpirv.lodGbufVert();
        byte[] bgfSpv = com.marrow.mc264.bloodstream.BloodstreamSpirv.lodGbufFrag();
        checkSpirvHeader(vsSpv, "lod_v16.vert");
        checkSpirvHeader(fsSpv, "lod_v16.frag");
        checkSpirvHeader(fdSpv, "lod_v16_dither.frag");
        checkSpirvHeader(ftSpv, "lod_v16_trans.frag");
        checkSpirvHeader(bgvSpv, "bs/lod_gbuf.vert");
        checkSpirvHeader(bgfSpv, "bs/lod_gbuf.frag");
        check(Mc264LodRenderer.FRAME_UBO_BYTES == 160, "MarrowLodFrame UBO is 160 B");

        try {
            var env = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.TargetEnv.VULKAN_1_0;
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_v16.vert", vsSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_v16.frag", fsSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_v16_dither.frag", fdSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_v16_trans.frag", ftSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_gbuf.vert", bgvSpv, env);
            com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.validateSpirv("lod_gbuf.frag", bgfSpv, env);
            java.nio.file.Path vPath = java.nio.file.Path.of("host/src/mc264/shaders/lod_v16.vert");
            java.nio.file.Path fPath = java.nio.file.Path.of("host/src/mc264/shaders/lod_v16.frag");
            if (java.nio.file.Files.isRegularFile(vPath) && java.nio.file.Files.isRegularFile(fPath)) {
                String vSrc = java.nio.file.Files.readString(vPath, java.nio.charset.StandardCharsets.UTF_8);
                String fSrc = java.nio.file.Files.readString(fPath, java.nio.charset.StandardCharsets.UTF_8);
                String fdSrc = fSrc.replaceFirst("#version 450", "#version 450\n#define LOD_DITHER 1\n#define LOD_SEAM 1");
                String ftSrc = fSrc.replaceFirst("#version 450", "#version 450\n#define LOD_SEAM 1");
                byte[] cv = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.compileSingle(
                    "lod_v16.vert", com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX, vSrc, null, env);
                byte[] cf = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.compileSingle(
                    "lod_v16.frag", com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, fSrc, null, env);
                byte[] cfd = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.compileSingle(
                    "lod_v16_dither.frag", com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, fdSrc, null, env);
                checkSpirvHeader(cv, "shaderc lod_v16.vert");
                checkSpirvHeader(cf, "shaderc lod_v16.frag");
                byte[] cft = com.marrow.mc264.bloodstream.zip.BloodstreamShaderc.compileSingle(
                    "lod_v16_trans.frag", com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, ftSrc, null, env);
                checkSpirvHeader(cfd, "shaderc lod_v16_dither.frag");
                checkSpirvHeader(cft, "shaderc lod_v16_trans.frag");
                System.out.println("[TerrainSwOccluderTest] shaderc validated lod_v16 ("
                    + cv.length + "/" + cf.length + "/" + cfd.length + " B)");
            }
        } catch (UnsatisfiedLinkError | NoClassDefFoundError | ExceptionInInitializerError skip) {
            System.out.println("[TerrainSwOccluderTest] SKIP shaderc native validation: " + skip.getClass().getSimpleName());
        } catch (Exception ex) {
            throw new AssertionError("FAIL: lod_v16 shaderc validation failed", ex);
        }

        try {
            var mv = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(vsSpv), com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX, "main", "lod_v16.vert");
            var mf = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(fsSpv), com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, "main", "lod_v16.frag");
            var mfd = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(fdSpv), com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, "main", "lod_v16_dither.frag");
            var mft = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(ftSpv), com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, "main", "lod_v16_trans.frag");
            var mbgv = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(bgvSpv), com.mojang.renderpearl.api.pipeline.ShaderType.VERTEX, "main", "lod_gbuf.vert");
            var mbgf = com.marrow.mc264.metal.SpvcMslTranslator.translate(
                java.nio.ByteBuffer.wrap(bgfSpv), com.mojang.renderpearl.api.pipeline.ShaderType.FRAGMENT, "main", "lod_gbuf.frag");
            check(!mv.source().isEmpty() && !mf.source().isEmpty() && !mfd.source().isEmpty()
                && !mft.source().isEmpty() && !mbgv.source().isEmpty() && !mbgf.source().isEmpty(), "spvc MSL non-empty");
            System.out.println("[TerrainSwOccluderTest] spvc MSL 3.0 translated lod_v16");
        } catch (UnsatisfiedLinkError | NoClassDefFoundError | ExceptionInInitializerError skip) {
            System.out.println("[TerrainSwOccluderTest] SKIP spvc native translation: " + skip.getClass().getSimpleName());
        }

        // 7. Full Mc264LodRenderer + vanilla TlsfAllocator lifecycle (requires LogUtils + slf4j on runtime CP).
        boolean hasLogging = TerrainSwOccluderTest.class.getClassLoader().getResource("org/slf4j/Logger.class") != null
            && TerrainSwOccluderTest.class.getClassLoader().getResource("com/mojang/logging/LogUtils.class") != null;
        if (!hasLogging) {
            System.out.println("[TerrainSwOccluderTest] SKIP TlsfAllocator lifecycle (slf4j/logging not on compile-only CP)");
            return;
        }
        testLodRendererLifecycle(revZ);
    }

    private static void testLodRendererLifecycle(Matrix4f revZ) {
        final int heapBytes = 4096;
        final int uploadBudget = 256;
        com.marrow.hostcore.NativeBackend nb = com.marrow.hostcore.NativeBackend.create();
        com.marrow.hostcore.DualSpscRing ring = com.marrow.hostcore.DualSpscRing.allocate(nb, 16384L);
        byte[] rec = new byte[2048];
        byte[] q192 = new byte[192]; // 3 quads
        byte[] q64 = new byte[64];   // 1 quad
        byte[] t48 = new byte[48];   // 1 tri

        try (Mc264LodRenderer lr = new Mc264LodRenderer(heapBytes, null, uploadBudget)) {
            lr.setLodBudgetForTest(4096L);
            // Queue 3 upserts (192 + 192 + 64) + set_visible + remove in FIFO order.
            int n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 1, lodDesc(0L, 0, 0, 0, 0, 3.0e7 - 8.0, -8.0, -3.0e7 - 100.0, 0f, 0f), q192, 0, q192.length);
            check(ring.tryPush(rec, 0, n), "push u1");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 1, lodDesc(1L, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED,
                    3.0e7 - 8.0, -8.0, -3.0e7 - 120.0, 0f, 0f), q192, 0, q192.length);
            check(ring.tryPush(rec, 0, n), "push u2");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(0L, 0, 1, 1, 0, 3.0e7 - 8.0, -8.0, -3.0e7 - 140.0, 0f, 0f), t48, 0, t48.length);
            check(ring.tryPush(rec, 0, n), "push u3");
            n = com.marrow.hostcore.LodBridgeCodec.encodeSetVisible(rec, 0, 1, 0L, true, 0.5f);
            check(ring.tryPush(rec, 0, n), "push sv");

            // Frame 1: upload budget 256 B accepts u1 (192 B), stops before u2 (192 + 192 > 256).
            check(lr.drainRingForTest(ring) == 1, "frame 1 drains 1 upsert within budget");
            check(lr.regionCountForTest() == 1 && lr.lodUsedBytesForTest() == 192L, "frame 1 accounting");
            check(lr.fadeForTest(1, 0L) == 1.0f, "sv stayed strictly FIFO behind u2");

            // Frame 2: u2 (192) + u3 (48) = 240 <= 256, plus control sv (0 upload bytes).
            lr.advanceFrameSlot();
            check(lr.drainRingForTest(ring) == 3, "frame 2 drains u2, u3, sv");
            check(lr.regionCountForTest() == 3 && lr.lodUsedBytesForTest() == 432L, "frame 2 accounting");
            check(lr.fadeForTest(1, 0L) == 0.5f, "sv applied after u2/u3");

            // Add wrong-dim and hidden regions.
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(9L, -1, 0, 0, 0, 3.0e7 - 8.0, -8.0, -3.0e7 - 100.0, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "upsert nether region");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(10L, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_HIDDEN,
                    3.0e7 - 8.0, -8.0, -3.0e7 - 100.0, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "upsert hidden region");

            // Cull at camera (3e7, 0, -3e7) in dim 0.
            int maxQ = lr.cullAndBucket(0, 3.0e7, 0.0, -3.0e7, revZ, true);
            check(maxQ == 3, "maxQuads == 3, got " + maxQ);
            check(lr.preparedVisCountForTest() == 3, "3 visible regions");
            check(lr.preparedOpaqueCountForTest() == 2 && lr.preparedTranslucentCountForTest() == 1, "2 opaque, 1 trans");
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_OPAQUE_DITHER_CULL, 0, 0) == 1, "dither quad bucket");
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_OPAQUE_DOUBLE, 0, 0) == 1, "double-sided quad bucket");
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_TRANS_CULL, 1, 0) == 1, "translucent tri bucket");
            check(lr.sortedRelXForTest(0) == -8.0f, "f64 camera-relative X exact at 30M");

            // 3-frame deferred-free ring: removing (1, 0) keeps its 192 B deferred for 2 advances, frees on 3rd.
            int fv0 = lr.firstVertexForTest(1, 0L);
            check(fv0 >= 0, "valid firstVertex");
            check(lr.removeRegion(1, 0L), "remove (1, 0)");
            check(lr.deferredFreeBytesForTest() == 192L, "deferred 192 B immediately after remove");
            lr.advanceFrameSlot();
            check(lr.deferredFreeBytesForTest() == 192L, "still deferred after 1 frame");
            lr.advanceFrameSlot();
            check(lr.deferredFreeBytesForTest() == 192L, "still deferred after 2 frames");
            lr.advanceFrameSlot();
            check(lr.deferredFreeBytesForTest() == 0L, "freed on 3rd frame advance");

            // Per-mod clearMod leaves mod 2 untouched.
            check(lr.clearMod(1) == 1, "clearMod(1) removed 1");
            check(lr.regionCountForTest() == 3, "mod 2's 3 regions remain");

            // OP_SEAM_SUBSCRIBE toggles CPU seam request and resets on world change.
            n = com.marrow.hostcore.LodBridgeCodec.encodeSeamSubscribe(rec, 0, true);
            check(lr.applyCommand(rec, n, null, null) == 0 && lr.seamMaskForTest().isCpuRequested(), "seam subscribe on");
            // AUTO_SEAM_MASK opaque region overlapping seam window routes to dither/seam variant; outside stays early-Z.
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(20L, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_AUTO_SEAM_MASK,
                    -8.0, -8.0, -32.0, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "upsert near seam region");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 2, lodDesc(21L, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_AUTO_SEAM_MASK,
                    -8.0, -8.0, -500.0, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "upsert far seam region");
            lr.seamMaskForTest().setWindowForTest(1L, 0, 0, 0, -4, 24, 4);
            lr.cullAndBucket(0, 0.0, 0.0, 0.0, revZ, true);
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_OPAQUE_DITHER_CULL, 0, 0) == 1, "near AUTO_SEAM_MASK -> discard bucket");
            check(lr.bucketCountForTest(Mc264LodRenderer.VAR_OPAQUE_CULL, 0, 0) == 1, "far AUTO_SEAM_MASK -> early-Z bucket");
            n = com.marrow.hostcore.LodBridgeCodec.encodeSeamSubscribe(rec, 0, false);
            check(lr.applyCommand(rec, n, null, null) == 0 && !lr.seamMaskForTest().isCpuRequested(), "seam subscribe off");
            n = com.marrow.hostcore.LodBridgeCodec.encodeSeamSubscribe(rec, 0, true);
            lr.applyCommand(rec, n, null, null);

            // World change bumps epoch and clears all regions; deferred frees drain cleanly.
            int ep0 = lr.worldEpochForTest();
            lr.onWorldChanged(null);
            check(lr.worldEpochForTest() == ep0 + 1, "worldEpoch incremented");
            check(lr.regionCountForTest() == 0 && lr.lodUsedBytesForTest() == 0L, "world change cleared all");
            check(!lr.seamMaskForTest().isCpuRequested() && !lr.seamMaskForTest().isActive(), "world change reset seam mask");
            lr.advanceFrameSlot();
            lr.advanceFrameSlot();
            lr.advanceFrameSlot();
            check(lr.deferredFreeBytesForTest() == 0L, "all deferred frees drained after world change");

            // #3370: permanently rejected upserts queue MGM1_OP_LOD_REJECT (new -> retained=0, replace -> retained=old).
            lr.setLodBudgetForTest(128L);
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 1, lodDesc(100L, 0, 0, 0, 0, 0, 0, -50, 0f, 0f), q64, 0, q64.length);
            check(lr.applyCommand(rec, n, null, null) == 64, "i3370: accept 64 B");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 1, lodDesc(101L, 0, 0, 0, 0, 0, 0, -50, 0f, 0f), q192, 0, q192.length);
            check(lr.applyCommand(rec, n, null, null) == 0, "i3370: reject new 192 B");
            n = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                rec, 0, 1, lodDesc(100L, 0, 0, 0, 0, 0, 0, -50, 0f, 0f), q192, 0, q192.length);
            check(lr.applyCommand(rec, n, null, null) == 0, "i3370: reject replace 192 B");
            check(lr.pendingRejectCountForTest() == 2, "i3370: 2 rejects queued");
            byte[] rj0 = lr.pollRejectRecordForTest();
            var d0 = com.marrow.hostcore.LodBridgeCodec.decodeLodReject(rj0, 0, rj0.length);
            check(d0 != null && d0.modSlot() == 1 && d0.id() == 101L && d0.rejectedBytes() == 192 && d0.retainedBytes() == 0,
                "i3370: new reject record exact");
            byte[] rj1 = lr.pollRejectRecordForTest();
            var d1 = com.marrow.hostcore.LodBridgeCodec.decodeLodReject(rj1, 0, rj1.length);
            check(d1 != null && d1.modSlot() == 1 && d1.id() == 100L && d1.rejectedBytes() == 192 && d1.retainedBytes() == 64,
                "i3370: replace reject retains old 64 B");
            lr.applyCommand(rec, n, null, null);
            check(lr.pendingRejectCountForTest() == 1, "i3370: reject queued before world change");
            lr.onWorldChanged(null);
            check(lr.pendingRejectCountForTest() == 0, "i3370: world change clears pending rejects");
            lr.setLodBudgetForTest(4096L);

            // #3396: translucent LOD regions sort back-to-front by AABB-center distance with deterministic (slot, id) tie-break.
            try (Mc264LodRenderer tr = new Mc264LodRenderer(8192, null, 4096)) {
                tr.setLodBudgetForTest(8192L);
                int nn = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                    rec, 0, 1, lodDesc(0L, 0, com.marrow.hostcore.LodBridgeCodec.PASS_OPAQUE, 0,
                        com.marrow.hostcore.LodBridgeCodec.FLAG_HIDDEN, -8, -8, -50, 0f, 0f), q64, 0, q64.length);
                check(tr.applyCommand(rec, nn, null, null) == 64, "i3396: hidden 0");
                nn = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                    rec, 0, 1, lodDesc(1L, 0, com.marrow.hostcore.LodBridgeCodec.PASS_TRANSLUCENT, 0,
                        com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED, -8, -8, -120, 0f, 0f), q64, 0, q64.length);
                check(tr.applyCommand(rec, nn, null, null) == 64, "i3396: far 1");
                nn = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                    rec, 0, 1, lodDesc(2L, 0, com.marrow.hostcore.LodBridgeCodec.PASS_TRANSLUCENT, 0,
                        com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED, -8, -8, -60, 0f, 0f), q64, 0, q64.length);
                check(tr.applyCommand(rec, nn, null, null) == 64, "i3396: near 2");
                tr.cullAndBucket(0, 0.0, 0.0, 0.0, revZ, true);
                check(tr.preparedTranslucentCountForTest() == 2
                    && tr.sortedRegionIdForTest(0) == 1L && tr.sortedRegionIdForTest(1) == 2L,
                    "i3396: far-to-near before eviction");
                check(tr.removeRegion(1, 0L), "i3396: remove hidden 0");
                tr.cullAndBucket(0, 0.0, 0.0, 0.0, revZ, true);
                check(tr.preparedTranslucentCountForTest() == 2
                    && tr.sortedRegionIdForTest(0) == 1L && tr.sortedRegionIdForTest(1) == 2L,
                    "i3396: far-to-near preserved after eviction");
                nn = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(
                    rec, 0, 1, lodDesc(5L, 0, com.marrow.hostcore.LodBridgeCodec.PASS_TRANSLUCENT, 0,
                        com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED, -8, -8, -120, 0f, 0f), q64, 0, q64.length);
                check(tr.applyCommand(rec, nn, null, null) == 64, "i3396: tie 5");
                tr.cullAndBucket(0, 0.0, 0.0, 0.0, revZ, true);
                check(tr.sortedRegionIdForTest(0) == 1L && tr.sortedRegionIdForTest(1) == 5L && tr.sortedRegionIdForTest(2) == 2L,
                    "i3396: deterministic tie-break");
            }

            // #3405: large local V16 offsets are rebased into the f64 region origin at upload time.
            try (Mc264LodRenderer rr = new Mc264LodRenderer(8192, null, 4096)) {
                rr.setLodBudgetForTest(8192L);
                byte[] farQuad = new byte[64];
                int[] lxs = { 0, 1, 1, 0 };
                int[] lys = { 0, 0, 256, 256 };
                for (int vi = 0; vi < 4; vi++) {
                    int p = vi * 16;
                    farQuad[p] = (byte) lxs[vi];
                    farQuad[p + 1] = (byte) (lxs[vi] >>> 8);
                    farQuad[p + 2] = (byte) lys[vi];
                    farQuad[p + 3] = (byte) (lys[vi] >>> 8);
                    farQuad[p + 4] = (byte) 50000;
                    farQuad[p + 5] = (byte) (50000 >>> 8);
                    farQuad[p + 8] = (byte) 0xAB;
                }
                long mins = Mc264LodRenderer.findMinLocalV16(farQuad, 0, 64);
                check((mins & 0xFFFFL) == 0 && ((mins >>> 16) & 0xFFFFL) == 0 && ((mins >>> 32) & 0xFFFFL) == 50000L,
                    "i3405: findMinLocalV16");
                java.nio.ByteBuffer copy = java.nio.ByteBuffer.allocate(64);
                copy.put(farQuad);
                Mc264LodRenderer.rebaseV16InPlace(copy, 64, 0, 0, 50000);
                check(copy.get(4) == 0 && copy.get(5) == 0 && (copy.get(8) & 0xFF) == 0xAB,
                    "i3405: rebaseV16InPlace zeroes local_z and keeps payload");
                check(((farQuad[4] & 0xFF) | ((farQuad[5] & 0xFF) << 8)) == 50000, "i3405: caller src untouched");

                var farDesc = new com.marrow.hostcore.LodBridgeCodec.RegionDesc(
                    1L, 0, 0, 0, 0, com.marrow.hostcore.LodBridgeCodec.FLAG_DOUBLE_SIDED,
                    0.0, 0.0, 3_400_000.0, 512.0f, 1.0f,
                    0.0f, 0.0f, 25_600_000.0f, 512.0f, 256.0f, 25_600_000.0f, 0.0f, 0.0f);
                int nn = com.marrow.hostcore.LodBridgeCodec.encodeUpsert(rec, 0, 1, farDesc, farQuad, 0, 64);
                check(rr.applyCommand(rec, nn, null, null) == 64, "i3405: upsert farQuad");
                Matrix4f near05 = reverseZPerspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1000.0f);
                int misses = 0;
                for (int k = 1; k <= 1024; k++) {
                    double eyeZ = 29_000_000.0 + k / 1024.0;
                    double cpu = (3_400_000.0 - eyeZ) + 25_600_000.0;
                    rr.cullAndBucket(0, 256.0, 128.0, eyeZ, near05, true);
                    if (cpu <= -0.05) {
                        check(rr.preparedVisCountForTest() == 1, "i3405: visible at k=" + k);
                        float relZ = rr.sortedRelZForTest(0);
                        if (relZ != (float) (29_000_000.0 - eyeZ)) misses++;
                    }
                }
                check(misses == 0, "i3405: zero f32 cancellation mismatches across 1024 steps");
            }
            System.out.println("[TerrainSwOccluderTest] Mc264LodRenderer + TlsfAllocator lifecycle PASS");
        }
    }

    private static void testIssue360AtmosphereAndSeamMask() {
        // 1. Far-plane override: bit-identical when 0, max with vanilla, respects cloudRange & BSZP skip.
        Mc264Atmosphere atmo = new Mc264Atmosphere();
        float vanilla = 768.0f;
        check(Float.floatToRawIntBits(atmo.applyDepthFar(vanilla, false)) == Float.floatToRawIntBits(vanilla),
            "i360: 0.0 far plane leaves vanilla bit-identical");

        java.nio.ByteBuffer pkt = java.nio.ByteBuffer.allocate(64).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        pkt.putInt(0, com.marrow.hostcore.LodBridgeCodec.MRHI_RES_FAR_PLANE);
        pkt.putInt(4, 0);
        pkt.putFloat(8, Float.NaN);
        pkt.position(0).limit(16);
        check(!atmo.applyResourcePacket(pkt), "i360: NaN far rejected");
        pkt.putFloat(8, -5.0f);
        check(!atmo.applyResourcePacket(pkt), "i360: negative far rejected");
        pkt.putFloat(8, 32768.5f);
        check(!atmo.applyResourcePacket(pkt), "i360: >32768 far rejected");
        pkt.putFloat(8, 16384.0f);
        check(atmo.applyResourcePacket(pkt), "i360: 16384 far accepted");
        check(atmo.applyDepthFar(vanilla, false) == 16384.0f, "i360: active depthFar 16384");
        check(atmo.applyDepthFar(vanilla, true) == vanilla, "i360: BSZP keeps vanilla depthFar");
        pkt.putFloat(8, 512.0f);
        check(atmo.applyResourcePacket(pkt), "i360: 512 far accepted");
        check(atmo.applyDepthFar(vanilla, false) == vanilla, "i360: smaller override keeps vanilla max");

        // Cloud range packet clamps to 128 and extends depthFar to 128*16 = 2048.
        pkt.putInt(0, com.marrow.hostcore.LodBridgeCodec.MRHI_RES_CLOUD_RANGE);
        pkt.putInt(4, 0);
        pkt.putInt(8, 500);
        pkt.position(0).limit(16);
        check(atmo.applyResourcePacket(pkt), "i360: cloud range accepted");
        check(atmo.activeCloudRange() == 128, "i360: cloud range clamped to 128");
        check(atmo.applyDepthFar(vanilla, false) == 2048.0f, "i360: cloud range raises depthFar to 2048");

        // 2. FogOverride fluid + blindness/darkness preservation and per-field INCLUDE_FLUID.
        var ovClearOnly = new com.marrow.hostcore.LodBridgeCodec.FogOverrideSpec(
            com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_RD_RANGE
                | com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_COLOR,
            0,
            1000f, 4000f, 0f, 0f, 0f, 0f,
            1.0f, 0.0f, 0.0f, 1.0f, 0.5f
        );
        net.minecraft.client.renderer.fog.FogData fd = new net.minecraft.client.renderer.fog.FogData();
        fd.renderDistanceStart = 172f;
        fd.renderDistanceEnd = 192f;
        fd.environmentalStart = 0f;
        fd.environmentalEnd = 12f;
        fd.color = new org.joml.Vector4f(0.0f, 0.5f, 1.0f, 1.0f);

        // Water, lava, powder snow, blindness, and BSZP must NOT be modified without INCLUDE_FLUID.
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.WATER, false, false),
            "i360: water fog preserved");
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.LAVA, false, false),
            "i360: lava fog preserved");
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.POWDER_SNOW, false, false),
            "i360: powder snow fog preserved");
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.NONE, true, false),
            "i360: blindness/darkness fog preserved");
        check(!Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.NONE, false, true),
            "i360: BSZP fog preserved");
        check(fd.renderDistanceEnd == 192f && fd.color.x == 0.0f, "i360: untouched FogData");

        // Mixed per-field fluidMask: only COLOR has INCLUDE_FLUID -> underwater blends color, keeps RD fog.
        var ovMixed = new com.marrow.hostcore.LodBridgeCodec.FogOverrideSpec(
            com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_RD_RANGE
                | com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_COLOR
                | com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_INCLUDE_FLUID,
            com.marrow.hostcore.LodBridgeCodec.FOG_FLAG_COLOR,
            1000f, 4000f, 0f, 0f, 0f, 0f,
            1.0f, 0.0f, 0.0f, 1.0f, 0.5f
        );
        check(Mc264Atmosphere.applyFogOverride(fd, ovMixed, net.minecraft.world.level.material.FogType.WATER, false, false),
            "i360: mixed fluid COLOR applies underwater");
        check(fd.renderDistanceEnd == 192f, "i360: mixed fluid keeps RD fog underwater");
        check(Math.abs(fd.color.x - 0.5f) < 1e-5f && Math.abs(fd.color.y - 0.25f) < 1e-5f,
            "i360: mixed fluid blended color");

        // Clear air applies both RD_RANGE and COLOR.
        check(Mc264Atmosphere.applyFogOverride(fd, ovClearOnly, net.minecraft.world.level.material.FogType.NONE, false, false),
            "i360: clear air applies override");
        check(fd.renderDistanceStart == 1000f && fd.renderDistanceEnd == 4000f, "i360: clear air RD updated");

        // Reset clears all overrides.
        atmo.reset(null);
        check(!atmo.hasAnyOverrideOrAppliedCloud() && atmo.activeFarPlane() == 0.0f && atmo.activeCloudRange() == 0,
            "i360: reset clears atmosphere overrides");

        // 3. Mc264SeamMask window overlap + bs_common.glsl reversed-Z guard.
        try (Mc264SeamMask sm = new Mc264SeamMask()) {
            check(!sm.isActive() && !sm.isCpuRequested() && sm.gpuBytes() == 0L, "i360: seam mask idle by default");
            sm.setWindowForTest(1L, 0, 10, -10, -4, 24, 2);
            check(sm.isActive() && sm.originCx() == 10 - 64 && sm.originCz() == -10 - 64, "i360: seam origin");
            check(sm.overlapsWorldXz(100, -150, 130, -140), "i360: seam overlap inside");
            check(!sm.overlapsWorldXz(0, -150, 127.9, -140), "i360: seam overlap outside X");
            check(!sm.overlapsWorldXz(150, 0, 160, 16), "i360: seam overlap outside Z");
            sm.setCpuRequested(true);
            sm.onWorldChanged(null);
            check(!sm.isActive() && !sm.isCpuRequested(), "i360: seam mask reset on world change");
        }
        try (Mc264SeamMask sm = new Mc264SeamMask()) {
            // 3b. Tall-world vertical window centering (MarrowMC/vein#19) + dirty/epoch tracking.
            check(Mc264SeamMask.computeWindowMinSectionY(-4, 24, 4) == -4, "seam window: vanilla 24 unchanged");
            check(Mc264SeamMask.computeWindowMinSectionY(-4, 24, 100) == -4, "seam window: vanilla 24 high cam unchanged");
            check(Mc264SeamMask.computeWindowMinSectionY(-32, 64, 10) == -32, "seam window: exact 64 unchanged");
            // Avoid SectionPos.<clinit> (Vec3i pulls netty-codec, absent on the 18-JAR compile-only CP);
            // SectionPos.blockToSectionCoord(double) is Mth.floor(v) >> 4.
            int camSec64 = ((int) Math.floor(64.0)) >> 4;
            int camSecBot = ((int) Math.floor(-2000.0)) >> 4;
            int camSecTop = ((int) Math.floor(2000.0)) >> 4;
            check(camSec64 == 4 && Mc264SeamMask.computeWindowMinSectionY(-127, 254, camSec64) == -28,
                "seam window: 254-sec centered at camY=64 -> [-28, 35]");
            check(Mc264SeamMask.computeWindowMinSectionY(-127, 254, camSecBot) == -127,
                "seam window: 254-sec clamped at bottom camY=-2000 -> [-127, -64]");
            check(Mc264SeamMask.computeWindowMinSectionY(-127, 254, camSecTop) == 63,
                "seam window: 254-sec clamped at top camY=2000 -> [63, 126]");
            check(Mc264SeamMask.computeWindowMinSectionY(-127, 254,
                ((int) Math.floor(-0.5)) >> 4) == -33,
                "seam window: 254-sec negative fractional camY=-0.5 -> [-33, 30]");

            // Vertical window shift triggers metaChanged + epoch bump + MRS2 header minSectionY update,
            // even when meshEpoch, XZ center, and column masks are unchanged.
            int w0 = Mc264SeamMask.computeWindowMinSectionY(-127, 254, 4);
            check(sm.isMetaChanged(null, 0, 0, 0, w0, 64, 8), "seam window: initial inactive is dirty");
            check(sm.commitWindow(null, 0, 0, 0, w0, 64, 8, 10L, 0L, false, true), "seam window: initial commit");
            long ep0 = sm.epoch();
            check(ep0 == 1L && sm.minSectionY() == -28 && sm.sectionCount() == 64, "seam window: epoch 1 at -28");
            check(!sm.isMetaChanged(null, 0, 0, 0, w0, 64, 8), "seam window: same camSecY not dirty");
            int w1 = Mc264SeamMask.computeWindowMinSectionY(-127, 254, 5);
            check(w1 == -27 && sm.isMetaChanged(null, 0, 0, 0, w1, 64, 8), "seam window: camSecY 4->5 marks dirty");
            check(sm.commitWindow(null, 0, 0, 0, w1, 64, 8, 10L, 0L, false, true), "seam window: shift commits");
            check(sm.epoch() == ep0 + 1L && sm.minSectionY() == -27, "seam window: shift bumps epoch to 2 at -27");
            check(sm.needsCpuPublishForTest() && sm.needsGpuUploadForTest(), "seam window: shift marks CPU+GPU publish pending");

            // Clamped bottom shift (-125 -> -126) keeps minSectionY = -127 and stays clean.
            int wb0 = Mc264SeamMask.computeWindowMinSectionY(-127, 254, -125);
            int wb1 = Mc264SeamMask.computeWindowMinSectionY(-127, 254, -126);
            check(sm.commitWindow(null, 0, 0, 0, wb0, 64, 8, 10L, 0L, false, true), "seam window: jump to bottom");
            check(wb0 == -127 && wb1 == -127 && !sm.isMetaChanged(null, 0, 0, 0, wb1, 64, 8),
                "seam window: clamped bottom movement stays clean");

            // Signed i16 MRS2 header round-trip for -127 and +63.
            byte[] hdr = new byte[com.marrow.hostcore.LodBridgeCodec.MRS2_HEADER_BYTES];
            check(com.marrow.hostcore.LodBridgeCodec.encodeMrs2Header(hdr, 2L, sm.epoch(), 0, 0, 0, -127, 64, 8),
                "seam window: encode MRS2 -127");
            short gotMin = (short) ((hdr[36] & 0xFF) | ((hdr[37] & 0xFF) << 8));
            check(gotMin == -127, "seam window: MRS2 header preserves -127 (got " + gotMin + ")");
            check(com.marrow.hostcore.LodBridgeCodec.encodeMrs2Header(hdr, 4L, sm.epoch() + 1L, 0, 0, 0, 63, 64, 8),
                "seam window: encode MRS2 +63");
            short gotTop = (short) ((hdr[36] & 0xFF) | ((hdr[37] & 0xFF) << 8));
            check(gotTop == 63, "seam window: MRS2 header preserves +63 (got " + gotTop + ")");
        }

        try (Mc264SeamMask sm = new Mc264SeamMask()) {
            // 3c. #2273: vertical SectionOcclusionGraph reachability bounds + horizontal ChunkTrackingView filter.
            // Vanilla 24-section overworld (minSy = -4, secCnt = 24), render distance 12 (span = 11).
            check(Mc264SeamMask.computeDrawnLowBit(4, 12, -4, 24) == 0, "i2273: ground cam lowBit=0");
            check(Mc264SeamMask.computeDrawnHighBit(4, 12, -4, 24) == 19, "i2273: ground cam highBit=19 (secY=15)");
            // Climbing to camSecY=16 (y=256): ground secY=4 (bit 8) is excluded (lowBit=9 -> secY=5).
            check(Mc264SeamMask.computeDrawnLowBit(16, 12, -4, 24) == 9, "i2273: climb camSecY=16 lowBit=9");
            check(Mc264SeamMask.computeDrawnHighBit(16, 12, -4, 24) == 23, "i2273: climb camSecY=16 highBit=23");
            // High climb (y=8000 -> camSecY=500): empty range (lowBit > highBit).
            int hiLo = Mc264SeamMask.computeDrawnLowBit(500, 12, -4, 24);
            int hiHi = Mc264SeamMask.computeDrawnHighBit(500, 12, -4, 24);
            check(hiLo > hiHi && hiLo == 24, "i2273: camSecY=500 empty range");
            // Deep fall (camSecY=-500): empty range (lowBit > highBit).
            int loLo = Mc264SeamMask.computeDrawnLowBit(-500, 12, -4, 24);
            int loHi = Mc264SeamMask.computeDrawnHighBit(-500, 12, -4, 24);
            check(loLo > loHi && loHi == -1, "i2273: camSecY=-500 empty range");
            // Tall world (-127, 254) centered on camSecY=4 -> window [-28, 35], vd=12 -> secY [-7, 15] -> bits [21, 43].
            int tw = Mc264SeamMask.computeWindowMinSectionY(-127, 254, 4);
            check(Mc264SeamMask.computeDrawnLowBit(4, 12, tw, 64) == 21, "i2273: tall world lowBit=21");
            check(Mc264SeamMask.computeDrawnHighBit(4, 12, tw, 64) == 43, "i2273: tall world highBit=43");
            // Edge cases: viewDistance=0 (empty), viewDistance=1 (only camSecY), secCnt=0, int overflow safety.
            check(Mc264SeamMask.computeDrawnLowBit(4, 0, -4, 24) > Mc264SeamMask.computeDrawnHighBit(4, 0, -4, 24),
                "i2273: vd=0 empty");
            check(Mc264SeamMask.computeDrawnLowBit(4, 1, -4, 24) == 8
                && Mc264SeamMask.computeDrawnHighBit(4, 1, -4, 24) == 8, "i2273: vd=1 only camSecY");
            check(Mc264SeamMask.computeDrawnLowBit(4, 12, -4, 0) > Mc264SeamMask.computeDrawnHighBit(4, 12, -4, 0),
                "i2273: secCnt=0 empty");
            check(Mc264SeamMask.computeDrawnLowBit(Integer.MAX_VALUE, 12, -4, 24)
                > Mc264SeamMask.computeDrawnHighBit(Integer.MAX_VALUE, 12, -4, 24), "i2273: MAX_VALUE safe");
            check(Mc264SeamMask.computeDrawnLowBit(Integer.MIN_VALUE, 12, -4, 24)
                > Mc264SeamMask.computeDrawnHighBit(Integer.MIN_VALUE, 12, -4, 24), "i2273: MIN_VALUE safe");

            // Horizontal filter matches ChunkTrackingView.isInViewDistance (excludes square corners).
            check(Mc264SeamMask.isColumnInViewDistance(0, 0, 12, 0, 0), "i2273: center in view");
            check(Mc264SeamMask.isColumnInViewDistance(0, 0, 12, 12, 0), "i2273: axis edge in view");
            check(!Mc264SeamMask.isColumnInViewDistance(0, 0, 12, 12, 12), "i2273: corner (12,12) excluded");
            check(!Mc264SeamMask.isColumnInViewDistance(0, 0, 12, -10, 10), "i2273: corner (-10,10) excluded");
            check(Mc264SeamMask.isColumnInViewDistance(0, 0, 12, 9, 9), "i2273: (9,9) in view (8^2+8^2=128<144)");

            // Vertical range dirty-tracking triggers rescan even when minSectionY is unchanged (vanilla 24-sec).
            check(sm.isRangeChanged(0, 19, 12), "i2273: initial range dirty");
            sm.recordRangeForTest(0, 19, 12);
            check(!sm.isRangeChanged(0, 19, 12), "i2273: unchanged range clean");
            check(sm.isRangeChanged(0, 20, 12), "i2273: highBit shift dirty");
            check(sm.isRangeChanged(1, 19, 12), "i2273: lowBit shift dirty");
            check(sm.isRangeChanged(0, 19, 64), "i2273: viewDist shift dirty");
            // Fast-fall async Octree intersection keeps range empty until the new Octree is published.
            int fallLo = Math.max(
                Mc264SeamMask.computeDrawnLowBit(4, 12, -4, 24),
                Mc264SeamMask.computeDrawnLowBit(500, 12, -4, 24));
            int fallHi = Math.min(
                Mc264SeamMask.computeDrawnHighBit(4, 12, -4, 24),
                Mc264SeamMask.computeDrawnHighBit(500, 12, -4, 24));
            check(fallLo > fallHi, "i2273: fast fall 500->4 stays unmasked until graph swaps");
            sm.onWorldChanged(null);
            check(sm.isRangeChanged(0, 19, 12), "i2273: onWorldChanged resets range tracking");

            // 3d. Column EMPTY-section seam-hole guard, horizontal Octree-swap guard, and active-window ops.
            long mask03 = 0xFL;
            long mask46 = 0x7L << 4;
            long mask7_19 = ((1L << 13) - 1L) << 7;
            // Normal Overworld: uncompiled caves 0..3, solid surface 4..6, empty sky 7..19 -> 4..19 masked.
            check(Mc264SeamMask.computeColumnSeamMask(mask46, mask7_19, mask03) == (mask46 | mask7_19),
                "seam empty guard: grounded sky above compiled surface");
            // Arriving Overworld: sky 7..19 compiled EMPTY while surface 5..6 still pending -> 7..19 held back.
            check(Mc264SeamMask.computeColumnSeamMask(0L, mask7_19, 0x3L << 5) == 0L,
                "seam empty guard: uncompiled surface holds back sky EMPTY bits");
            // Partial surface: solid 5, pending ridge 6, empty sky 7..19 -> only 5 masked.
            check(Mc264SeamMask.computeColumnSeamMask(1L << 5, mask7_19, 1L << 6) == (1L << 5),
                "seam empty guard: pending top ridge holds back sky EMPTY bits");
            // Pure-air End void column (pending == 0) -> all EMPTY bits masked.
            check(Mc264SeamMask.computeColumnSeamMask(0L, mask7_19, 0L) == mask7_19,
                "seam empty guard: pure void column fully masked");
            // Overhang: solid 4, empty 5, pending 6, empty 7..10 -> both 5 (below pending) and 7..10 (above) held back.
            check(Mc264SeamMask.computeColumnSeamMask(1L << 4, (1L << 5) | (0xFL << 7), 1L << 6) == (1L << 4),
                "seam empty guard: pending overhang holds back empty below and above");
            // Bit-63 carry wrap + bit-0 pending boundary safety.
            check(Mc264SeamMask.computeColumnSeamMask(1L << 62, 1L << 63, 1L) == ((1L << 62) | (1L << 63)),
                "seam empty guard: bit-63 carry and bit-0 pending boundary");

            // Horizontal async Octree-swap reach guard: crossing (0,0) -> (1,0) at vd=12 holds leading edge (13,0).
            check(!Mc264SeamMask.isColumnReachable(1, 0, 12, true, 0, 0, 13, 0),
                "seam horiz guard: leading edge (13,0) held until Octree swaps");
            check(Mc264SeamMask.isColumnReachable(1, 0, 12, true, 0, 0, 12, 0),
                "seam horiz guard: shared column (12,0) stays masked");
            check(Mc264SeamMask.isColumnReachable(1, 0, 12, false, 0, 0, 13, 0),
                "seam horiz guard: leading edge (13,0) masked after Octree swap");
            check(sm.isHorizGuardChanged(true, 0, 0), "seam horiz guard: activation marks dirty");
            sm.recordHorizGuardForTest(true, 0, 0);
            check(!sm.isHorizGuardChanged(true, 0, 0), "seam horiz guard: steady guard clean");
            check(sm.isHorizGuardChanged(false, 1, 0), "seam horiz guard: Octree swap marks dirty");
            sm.onWorldChanged(null);
            check(!sm.isHorizGuardChanged(false, 0, 0), "seam horiz guard: onWorldChanged resets guard");

            // Active-window clear and compare match full-grid semantics across radius changes.
            long[] gridA = new long[128 * 128];
            long[] gridB = new long[128 * 128];
            gridA[(64 - 4) * 128 + (64 + 4)] = 0x55L;
            check(!Mc264SeamMask.windowsEqual(gridA, gridB, 4), "seam window eq: detects edge diff");
            gridB[(64 - 4) * 128 + (64 + 4)] = 0x55L;
            check(Mc264SeamMask.windowsEqual(gridA, gridB, 4), "seam window eq: matching windows equal");
            Mc264SeamMask.clearWindow(gridA, 4);
            check(Mc264SeamMask.windowsEqual(gridA, new long[128 * 128], 63),
                "seam window clear: zeroes active window completely");

            // #3991: Mc264SeamMask clamps cleanly without OOB at extended render distance 125.
            check(Math.min(com.marrow.hostcore.LodBridgeCodec.MRS2_MAX_RADIUS, 125) == 63,
                "i3991: MRS2 radius clamps RD 125 to 63");
            check(Mc264SeamMask.computeDrawnLowBit(4, 125, -4, 24) == 0
                && Mc264SeamMask.computeDrawnHighBit(4, 125, -4, 24) == 23,
                "i3991: vertical reach clamps cleanly at RD 125");
            check(Mc264SeamMask.isColumnReachable(0, 0, 125, false, 0, 0, 125, 0)
                && !Mc264SeamMask.isColumnReachable(0, 0, 125, false, 0, 0, 125, 125),
                "i3991: horizontal reach works at RD 125");
            Mc264SeamMask.clearWindow(gridB, 125);
            check(Mc264SeamMask.windowsEqual(gridA, gridB, 125),
                "i3991: clearWindow/windowsEqual clamp RD 125 to HALF - 1 without OOB");
        }

        try {
            java.nio.file.Path bsc = java.nio.file.Path.of("host/src/mc264/shaders/bs/bs_common.glsl");
            java.nio.file.Path gi = java.nio.file.Path.of("host/src/mc264/shaders/bs/gi.frag");
            if (java.nio.file.Files.isRegularFile(bsc) && java.nio.file.Files.isRegularFile(gi)) {
                String bscSrc = java.nio.file.Files.readString(bsc, java.nio.charset.StandardCharsets.UTF_8);
                String giSrc = java.nio.file.Files.readString(gi, java.nio.charset.StandardCharsets.UTF_8);
                check(bscSrc.contains("rawDepth <= 0.0 || denom <= 1e-9"), "i360: bs_common.glsl linearizeDepth guard");
                check(bscSrc.contains("BS_HALF_DEPTH_MAX        = 45000.0"), "i360: bs_common.glsl BS_HALF_DEPTH_MAX");
                check(giSrc.contains("BS_HALF_DEPTH_MAX"), "i360: gi.frag clamps non-sky giDepth below sky sentinel");
            }
        } catch (java.io.IOException ex) {
            throw new AssertionError("FAIL: reading bs shaders", ex);
        }

        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.NONE) == 0, "i360: NONE=0");
        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.WATER) == 1, "i360: WATER=1");
        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.LAVA) == 2, "i360: LAVA=2");
        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.POWDER_SNOW) == 3, "i360: POWDER_SNOW=3");
        check(Mc264Atmosphere.mapFogType(net.minecraft.world.level.material.FogType.ATMOSPHERIC) == 4, "i360: ATMOSPHERIC=4");
        testIssue4199IncrementalSeamMask();
        System.out.println("[TerrainSwOccluderTest] issue 360 atmosphere, fog, seam mask & shader guards PASS");
    }

    private static long i4199Key(int cx, int cz) {
        return (((long) cx) << 32) | (cz & 0xFFFF_FFFFL);
    }

    private static void i4199RefFullScan(
        long[] out, int ccx, int ccz, int rad, int viewDist, int lowBit, int highBit,
        boolean guard, int gcx, int gcz,
        Mc264SeamMask.ColumnSampler sampler
    ) {
        java.util.Arrays.fill(out, 0L);
        if (lowBit > highBit) {
            return;
        }
        boolean[] f = new boolean[1];
        for (int dz = -rad; dz <= rad; dz++) {
            int cz = ccz + dz;
            int rowBase = (dz + 64) * 128;
            for (int dx = -rad; dx <= rad; dx++) {
                int cx = ccx + dx;
                if (Mc264SeamMask.isColumnReachable(ccx, ccz, viewDist, guard, gcx, gcz, cx, cz)) {
                    f[0] = false;
                    out[rowBase + dx + 64] = sampler.sample(cx, cz, f);
                }
            }
        }
    }

    private static void testIssue4199IncrementalSeamMask() {
        // 1. RD-64 (rad = 63, viewDist = 64) exact scan-count and idle-tracking invariants.
        check(!Mc264SeamMask.isTrackingActiveForTest(), "i4199: tracking idle before first sync");
        java.util.HashMap<Long, Long> world = new java.util.HashMap<>();
        java.util.HashSet<Long> fading = new java.util.HashSet<>();
        int[] samples = new int[1];
        Mc264SeamMask.ColumnSampler sampler = (cx, cz, fOut) -> {
            samples[0]++;
            long k = i4199Key(cx, cz);
            boolean isF = fading.contains(k);
            fOut[0] = isF;
            Long v = world.get(k);
            if (v != null) {
                return isF ? (v & ~1L) : v;
            }
            long base = ((cx * 0x9E3779B1L) ^ (cz * 0x85EBCA77L)) & 0x00FF_FFFFL;
            return isF ? (base & ~1L) : base;
        };
        Mc264SeamMask.ColumnSampler refSampler = (cx, cz, fOut) -> {
            long k = i4199Key(cx, cz);
            boolean isF = fading.contains(k);
            fOut[0] = isF;
            Long v = world.get(k);
            if (v != null) {
                return isF ? (v & ~1L) : v;
            }
            long base = ((cx * 0x9E3779B1L) ^ (cz * 0x85EBCA77L)) & 0x00FF_FFFFL;
            return isF ? (base & ~1L) : base;
        };
        long[] ref = new long[128 * 128];

        try (Mc264SeamMask sm = new Mc264SeamMask()) {
            // Initial full scan at RD 64.
            samples[0] = 0;
            check(sm.syncWindow(null, 0, 0, 0, -4, 24, 63, 64, 0, 23, false, 0, 0, 500L, 1L, sampler),
                "i4199: initial RD-64 sync advances epoch");
            int fullCount = samples[0];
            check(fullCount > 12_000, "i4199: initial RD-64 full scan covers cylinder (" + fullCount + ")");
            check(Mc264SeamMask.isTrackingActiveForTest(), "i4199: tracking active after sync");
            long ep = sm.epoch();

            // Unrelated meshUploadEpoch bump (e.g. onUberFree / upload callback): 0 columns sampled.
            samples[0] = 0;
            check(!sm.syncWindow(null, 0, 0, 0, -4, 24, 63, 64, 0, 23, false, 0, 0, 500L, 2L, sampler),
                "i4199: unrelated meshEpoch bump does not advance epoch");
            check(samples[0] == 0 && sm.epoch() == ep, "i4199: unrelated meshEpoch bump samples 0 columns");

            // 5 dirty columns, each marked 24 times (all 24 vertical sections): deduplicated to 5 samples.
            for (int i = 0; i < 5; i++) {
                world.put(i4199Key(i - 2, i), 0x00AA_5500L | i);
                for (int sy = 0; sy < 24; sy++) {
                    Mc264SeamMask.markColumnDirty(i - 2, i);
                }
            }
            samples[0] = 0;
            check(sm.syncWindow(null, 0, 0, 0, -4, 24, 63, 64, 0, 23, false, 0, 0, 500L, 3L, sampler),
                "i4199: 5 dirty columns advance epoch");
            check(samples[0] == 5, "i4199: 5x24 dirty marks deduplicate to 5 samples (got " + samples[0] + ")");
            ep = sm.epoch();

            // Dirty column whose 64-bit mask did not change: 1 sample, no epoch bump.
            Mc264SeamMask.markColumnDirty(0, 2);
            samples[0] = 0;
            check(!sm.syncWindow(null, 0, 0, 0, -4, 24, 63, 64, 0, 23, false, 0, 0, 500L, 4L, sampler),
                "i4199: unchanged dirty column does not bump epoch");
            check(samples[0] == 1 && sm.epoch() == ep, "i4199: unchanged dirty column sampled once");

            // 2 fading columns: only those 2 are re-sampled each frame until fade completes.
            world.put(i4199Key(10, -10), 0x0000_00FFL);
            world.put(i4199Key(-15, 7), 0x0000_00FFL);
            fading.add(i4199Key(10, -10));
            fading.add(i4199Key(-15, 7));
            Mc264SeamMask.markColumnDirty(10, -10);
            Mc264SeamMask.markColumnDirty(-15, 7);
            samples[0] = 0;
            sm.syncWindow(null, 0, 0, 0, -4, 24, 63, 64, 0, 23, false, 0, 0, 500L, 5L, sampler);
            check(samples[0] == 2, "i4199: initial fading update samples 2");
            ep = sm.epoch();
            // Still fading, no mask change -> 2 samples, no epoch bump.
            samples[0] = 0;
            check(!sm.syncWindow(null, 0, 0, 0, -4, 24, 63, 64, 0, 23, false, 0, 0, 500L, 5L, sampler),
                "i4199: still-fading frame skips epoch bump");
            check(samples[0] == 2 && sm.epoch() == ep, "i4199: still-fading samples only 2 columns");
            // Fade finishes -> 2 samples, epoch bumps, then next frame samples 0.
            fading.clear();
            samples[0] = 0;
            check(sm.syncWindow(null, 0, 0, 0, -4, 24, 63, 64, 0, 23, false, 0, 0, 500L, 5L, sampler),
                "i4199: completed fade bumps epoch");
            check(samples[0] == 2, "i4199: completed fade samples 2");
            samples[0] = 0;
            check(!sm.syncWindow(null, 0, 0, 0, -4, 24, 63, 64, 0, 23, false, 0, 0, 500L, 5L, sampler),
                "i4199: post-fade idle frame skips epoch bump");
            check(samples[0] == 0, "i4199: post-fade idle frame samples 0");

            // +1 chunk move at RD 64 with horizGuardActive (pending async Octree): only the 25 columns at
            // cx = 64 (inside viewDist = 64 of 0, but outside the prior rad = 63 MRS2 window) are newly sampled.
            samples[0] = 0;
            check(sm.syncWindow(null, 0, 1, 0, -4, 24, 63, 64, 0, 23, true, 0, 0, 500L, 6L, sampler),
                "i4199: +1 move with horizGuard advances epoch");
            int guardedMoveSamples = samples[0];
            check(guardedMoveSamples == 25, "i4199: +1 move with horizGuard samples 25 (got " + guardedMoveSamples + ")");
            i4199RefFullScan(ref, 1, 0, 63, 64, 0, 23, true, 0, 0, refSampler);
            check(java.util.Arrays.equals(sm.masksForTest(), ref), "i4199: +1 guarded move matches full scan");

            // Async Octree catches up (horizGuard clears): only newly-reachable crescent is sampled.
            samples[0] = 0;
            sm.syncWindow(null, 0, 1, 0, -4, 24, 63, 64, 0, 23, false, 1, 0, 500L, 6L, sampler);
            int crescentSamples = samples[0];
            check(crescentSamples > 0 && crescentSamples <= 200,
                "i4199: horizGuard release samples only crescent (got " + crescentSamples + " vs " + fullCount + ")");
            i4199RefFullScan(ref, 1, 0, 63, 64, 0, 23, false, 1, 0, refSampler);
            check(java.util.Arrays.equals(sm.masksForTest(), ref), "i4199: horizGuard release matches full scan");

            // Direct +1 chunk move without horizGuard: only border strip sampled.
            samples[0] = 0;
            sm.syncWindow(null, 0, 2, 0, -4, 24, 63, 64, 0, 23, false, 2, 0, 500L, 7L, sampler);
            int stepSamples = samples[0];
            check(stepSamples > 0 && stepSamples <= 200,
                "i4199: +1 unguarded move samples only border strip (got " + stepSamples + ")");
            i4199RefFullScan(ref, 2, 0, 63, 64, 0, 23, false, 2, 0, refSampler);
            check(java.util.Arrays.equals(sm.masksForTest(), ref), "i4199: +1 unguarded move matches full scan");

            // onWorldChanged disables tracking and clears active state.
            sm.onWorldChanged(null);
            check(!sm.isActive() && !Mc264SeamMask.isTrackingActiveForTest(),
                "i4199: onWorldChanged disables tracking");
            System.out.println("[TerrainSwOccluderTest] i4199 RD-64 samples: full=" + fullCount
                + " guardedStep=" + guardedMoveSamples + " crescent=" + crescentSamples + " step=" + stepSamples);
        }
        check(!Mc264SeamMask.isTrackingActiveForTest(), "i4199: close disables tracking");

        // 2. Deterministic randomized parity fuzz vs brute-force full scan (60 steps, negative coords,
        //    shifts, horizGuard toggles, fading, toroidal aliasing, teleports, meta changes, resets).
        world.clear();
        fading.clear();
        java.util.SplittableRandom rng = new java.util.SplittableRandom(0x4199_C0DEL);
        try (Mc264SeamMask sm = new Mc264SeamMask()) {
            int ccx = -130, ccz = 255, dim = 0, minSy = -4, rad = 12, vd = 12, lo = 0, hi = 23;
            boolean guard = false;
            int gcx = ccx, gcz = ccz;
            long fadeMs = 500L;
            for (int step = 0; step < 60; step++) {
                int kind = rng.nextInt(10);
                if (kind < 4) {
                    // Dirty edits + occasional out-of-window toroidal alias (cx + 128) + fade toggles.
                    int n = 1 + rng.nextInt(8);
                    for (int i = 0; i < n; i++) {
                        int cx = ccx + rng.nextInt(-rad - 2, rad + 3);
                        int cz = ccz + rng.nextInt(-rad - 2, rad + 3);
                        long k = i4199Key(cx, cz);
                        world.put(k, rng.nextLong() & 0x00FF_FFFFL);
                        if (rng.nextInt(3) == 0) fading.add(k); else fading.remove(k);
                        Mc264SeamMask.markColumnDirty(cx, cz);
                    }
                    Mc264SeamMask.markColumnDirty(ccx + 128, ccz - 128);
                } else if (kind < 7) {
                    // Small camera move +/- 3 chunks, sometimes with async Octree horizGuard.
                    int prevX = ccx, prevZ = ccz;
                    ccx += rng.nextInt(-3, 4);
                    ccz += rng.nextInt(-3, 4);
                    guard = rng.nextBoolean();
                    gcx = guard ? prevX : ccx;
                    gcz = guard ? prevZ : ccz;
                    // Also mutate a column in the same frame as the move.
                    int cx = ccx + rng.nextInt(-rad, rad + 1);
                    int cz = ccz + rng.nextInt(-rad, rad + 1);
                    world.put(i4199Key(cx, cz), rng.nextLong() & 0x00FF_FFFFL);
                    Mc264SeamMask.markColumnDirty(cx, cz);
                } else if (kind == 7) {
                    // Complete some fades.
                    fading.removeIf(k -> (k & 1L) == 0L);
                    if (rng.nextBoolean()) fading.clear();
                } else if (kind == 8) {
                    // Teleport or vertical/fade/dim/radius change.
                    int sub = rng.nextInt(4);
                    if (sub == 0) { ccx += 500; ccz -= 500; guard = false; gcx = ccx; gcz = ccz; }
                    else if (sub == 1) { lo = rng.nextBoolean() ? 0 : 4; hi = rng.nextBoolean() ? 23 : 18; }
                    else if (sub == 2) { fadeMs = fadeMs == 0L ? 500L : 0L; }
                    else { dim = dim == 0 ? -1 : 0; }
                } else {
                    // World change reset (mutate while idle to ensure next sync does a full scan).
                    sm.onWorldChanged(null);
                    world.put(i4199Key(ccx, ccz), rng.nextLong() & 0x00FF_FFFFL);
                    Mc264SeamMask.markColumnDirty(ccx, ccz);
                }
                sm.syncWindow(null, dim, ccx, ccz, minSy, 24, rad, vd, lo, hi, guard, gcx, gcz, fadeMs, step + 1L, sampler);
                i4199RefFullScan(ref, ccx, ccz, rad, vd, lo, hi, guard, gcx, gcz, refSampler);
                check(java.util.Arrays.equals(sm.masksForTest(), ref), "i4199: fuzz parity mismatch at step " + step);
            }
        }
        check(!Mc264SeamMask.isTrackingActiveForTest(), "i4199: fuzz close disables tracking");
    }

    private static void testIssue2059EntityDdaContract() {
        // 1. Bytecode zero-allocation audit on EntityCullBridge DDA sampling methods (runs on 18-JAR CP).
        try (var is = TerrainSwOccluderTest.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/EntityCullBridge.class")) {
            check(is != null, "i2059: EntityCullBridge.class readable");
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            var audited = java.util.Set.of(
                "isAabbVisibleDda", "isFaceXVisibleDda", "isFaceYVisibleDda", "isFaceZVisibleDda",
                "ddaAxisSamples", "ddaFaceSampleCount");
            int found = 0;
            for (var mm : cm.methods()) {
                String mn = mm.methodName().stringValue();
                if (!audited.contains(mn) || mm.code().isEmpty()) continue;
                found++;
                for (var ce : mm.code().get()) {
                    boolean alloc = ce instanceof java.lang.classfile.instruction.NewObjectInstruction
                        || ce instanceof java.lang.classfile.instruction.NewPrimitiveArrayInstruction
                        || ce instanceof java.lang.classfile.instruction.NewReferenceArrayInstruction
                        || ce instanceof java.lang.classfile.instruction.NewMultiArrayInstruction;
                    check(!alloc, "i2059: zero allocation in EntityCullBridge." + mn);
                }
            }
            check(found >= 7, "i2059: audited all DDA sampling methods, got " + found);
        } catch (java.io.IOException ex) {
            throw new AssertionError("i2059: failed reading EntityCullBridge.class", ex);
        }

        // 2. Sample-count math (4x4x4 ghast inflated by 0.15 -> 4.3^3, 6 samples/axis -> 36/72/108).
        check(EntityCullBridge.DDA_SAMPLE_STEP > 0.0 && EntityCullBridge.DDA_SAMPLE_STEP < 1.0,
            "i2059: sample step strictly under 1 block");
        check(EntityCullBridge.ddaFaceSampleCount(8.5, 65.62, 0.5, 6.35, 63.85, 18.35, 10.65, 68.15, 22.65) == 36L,
            "i2059: ghast 1-face count == 36");
        check(EntityCullBridge.ddaFaceSampleCount(0.5, 65.62, 0.5, 6.35, 63.85, 18.35, 10.65, 68.15, 22.65) == 72L,
            "i2059: ghast 2-face count == 72");
        check(EntityCullBridge.ddaFaceSampleCount(0.5, 50.0, 0.5, 6.35, 63.85, 18.35, 10.65, 68.15, 22.65) == 108L,
            "i2059: ghast 3-face count == 108");
        check(EntityCullBridge.ddaFaceSampleCount(8.5, 66.0, 20.5, 6.35, 63.85, 18.35, 10.65, 68.15, 22.65) == 0L,
            "i2059: camera inside box count == 0");
        check(EntityCullBridge.ddaFaceSampleCount(8.5, 66.0, 0.5, 4.35, 61.85, 18.35, 12.65, 70.15, 26.65)
                > EntityCullBridge.MAX_DDA_FACE_SAMPLES,
            "i2059: 8x8x8 exceeds MAX_DDA_FACE_SAMPLES");

        // 3. Huge / non-finite / camera-inside AABBs fail open with 0 rays cast (even with null chunks).
        long r0 = EntityCullBridge.ddaRaysCast();
        var box8 = new net.minecraft.world.phys.AABB(4.5, 62.0, 18.5, 12.5, 70.0, 26.5);
        check(EntityCullBridge.isAabbVisibleDda(null, -4, 24, 8.5, 66.0, 0.5, box8, 8.0, 8.0, 8.0),
            "i2059: 8x8x8 fails open");
        var box16 = new net.minecraft.world.phys.AABB(0.0, 60.0, 18.0, 16.0, 76.0, 34.0);
        check(EntityCullBridge.isAabbVisibleDda(null, -4, 24, 8.5, 66.0, 0.5, box16, 16.0, 16.0, 16.0),
            "i2059: 16x16x16 fails open");
        check(EntityCullBridge.isAabbVisibleDda(null, -4, 24, 8.5, 66.0, 0.5, box8, Double.NaN, 4.0, 4.0),
            "i2059: NaN extent fails open");
        var ghast = new net.minecraft.world.phys.AABB(6.5, 64.0, 18.5, 10.5, 68.0, 22.5);
        check(EntityCullBridge.isAabbVisibleDda(null, -4, 24, 8.5, 66.0, 20.5, ghast, 4.0, 4.0, 4.0),
            "i2059: camera inside AABB fails open");
        check(EntityCullBridge.ddaRaysCast() == r0, "i2059: fail-open cases cast 0 rays");

        // 3b. #3909: Bounded ddaCache admission (no full-clear cliff at 8,193), in-place refresh,
        // mixed-age expiry pruning across 20-bit tick wrap, and camera-hash eviction (18-JAR CP safe).
        {
            int cap = EntityCullBridge.MAX_DDA_CACHE_SIZE;
            int camA = 0x12345;
            int camB = 0x54321;
            long tWrap0 = 0xFFFFFL;
            long tWrap1 = 0x100000L;
            long tWrap2 = 0x100001L;
            EntityCullBridge.clearDdaCache();
            // Fill 0..cap-1: first half at tWrap0 (0xFFFFF), second half at tWrap1 (0x100000, tick20=0).
            int half = cap >>> 1;
            for (int i = 0; i < cap; i++) {
                long t = i < half ? tWrap0 : tWrap1;
                long packed = 1L | 2L | ((t & 0xFFFFFL) << 2) | ((long) camA << 22);
                EntityCullBridge.recordDdaCacheEntry(i, 0L, packed, t);
            }
            // Newcomer beyond cap is not inserted (size stays 8,192); existing key refreshes in place.
            long newPacked = 1L | ((tWrap1 & 0xFFFFFL) << 2) | ((long) camA << 22);
            EntityCullBridge.recordDdaCacheEntry(cap, 0L, newPacked, tWrap1);
            check(EntityCullBridge.ddaCache.size() == cap && EntityCullBridge.ddaCache.get(cap) == 0L,
                "i3909: ddaCache stays capped at MAX_DDA_CACHE_SIZE");
            long prevHalf = EntityCullBridge.ddaCache.get(half);
            long refreshed = 1L | ((tWrap1 & 0xFFFFFL) << 2) | ((long) camA << 22); // visible bit cleared
            EntityCullBridge.recordDdaCacheEntry(half, prevHalf, refreshed, tWrap1);
            check(EntityCullBridge.ddaCache.get(half) == refreshed && EntityCullBridge.ddaCache.size() == cap,
                "i3909: existing entry refreshes in place at capacity");

            // At tWrap1 (age 1 for tWrap0 across 20-bit wrap, age 0 for tWrap1): all 8,192 stay warm.
            EntityCullBridge.maintainDdaCacheForFrame(tWrap1, camA);
            check(EntityCullBridge.ddaCache.size() == cap,
                "i3909: entries with age <= 1 across 20-bit tick wrap stay cached");

            // Trigger overflow again, then advance to tWrap2: tWrap0 (age 2) evicted, tWrap1 (age 1) kept.
            EntityCullBridge.recordDdaCacheEntry(cap + 1, 0L, newPacked, tWrap1);
            EntityCullBridge.maintainDdaCacheForFrame(tWrap2, camA);
            check(EntityCullBridge.ddaCache.size() == half
                && EntityCullBridge.ddaCache.get(0) == 0L
                && EntityCullBridge.ddaCache.get(half) == refreshed,
                "i3909: mixed-age prune evicts expired half and keeps fresh half, got " + EntityCullBridge.ddaCache.size());

            // Newcomers can now be admitted into reclaimed slots without starvation.
            long p2 = 1L | 2L | ((tWrap2 & 0xFFFFFL) << 2) | ((long) camA << 22);
            for (int i = 0; i < half; i++) {
                EntityCullBridge.recordDdaCacheEntry(cap + i, 0L, p2, tWrap2);
            }
            check(EntityCullBridge.ddaCache.size() == cap && EntityCullBridge.ddaCache.get(cap) == p2,
                "i3909: newcomers admitted after expired entries pruned");

            // Quantized camera change at capacity with overflow evicts stale-camera entries.
            EntityCullBridge.recordDdaCacheEntry(cap * 2, 0L, p2, tWrap2);
            EntityCullBridge.maintainDdaCacheForFrame(tWrap2, camB);
            check(EntityCullBridge.ddaCache.isEmpty(),
                "i3909: camera-hash change evicts stale-camera entries on overflow");

            // All-expired fast clear at tick + 2.
            for (int i = 0; i < cap; i++) {
                EntityCullBridge.recordDdaCacheEntry(i, 0L, p2, tWrap2);
            }
            EntityCullBridge.recordDdaCacheEntry(cap, 0L, p2, tWrap2);
            EntityCullBridge.maintainDdaCacheForFrame(tWrap2 + 2L, camA);
            check(EntityCullBridge.ddaCache.isEmpty(),
                "i3909: all-expired saturated cache clears cleanly on tick + 2");
            EntityCullBridge.clearDdaCache();
        }

        // 4. Full-runtime CP voxel-DDA checks with real Blocks.POLISHED_DEEPSLATE / Blocks.AIR.
        boolean hasRuntime = false;
        try {
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("com.mojang.logging.LogUtils");
            hasRuntime = true;
        } catch (ClassNotFoundException ignored) {
            hasRuntime = false;
        }
        if (hasRuntime) {
            try {
                EntityDdaBootstrapChecks.run();
            } catch (Exception ex) {
                throw new AssertionError("i2059: bootstrap DDA checks failed", ex);
            }
        }
    }

    private static final class EntityDdaBootstrapChecks {
        private static final class StubSection extends net.minecraft.world.level.chunk.LevelChunkSection {
            boolean[] solid;
            int solidCount;
            net.minecraft.world.level.block.state.BlockState solidState;
            net.minecraft.world.level.block.state.BlockState airState;

            StubSection() {
                super(null, null);
            }

            void set(int lx, int ly, int lz, boolean isSolid) {
                int idx = (ly << 8) | (lz << 4) | lx;
                if (solid[idx] != isSolid) {
                    solid[idx] = isSolid;
                    solidCount += isSolid ? 1 : -1;
                }
            }

            @Override
            public boolean hasOnlyAir() {
                return solidCount == 0;
            }

            @Override
            public net.minecraft.world.level.block.state.BlockState getBlockState(int lx, int ly, int lz) {
                return solid[(ly << 8) | (lz << 4) | lx] ? solidState : airState;
            }
        }

        private static final class StubChunk extends net.minecraft.world.level.chunk.LevelChunk {
            net.minecraft.world.level.chunk.LevelChunkSection[] secs;

            StubChunk() {
                super(null, null);
            }

            @Override
            public boolean isEmpty() {
                return false;
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunkSection[] getSections() {
                return secs;
            }
        }

        private static final class StubClientChunkCache extends net.minecraft.client.multiplayer.ClientChunkCache {
            java.util.Map<Long, StubChunk> map;

            StubClientChunkCache() {
                super(null, 4);
            }

            @Override
            public net.minecraft.world.level.chunk.LevelChunk getChunk(
                int cx, int cz, net.minecraft.world.level.chunk.status.ChunkStatus status, boolean load
            ) {
                return map.get(Long.valueOf((((long) cx) << 32) | (cz & 0xFFFF_FFFFL)));
            }
        }

        private static void setBlock(
            StubClientChunkCache cache, int minSy, int x, int y, int z, boolean isSolid
        ) {
            long key = (((long) (x >> 4)) << 32) | ((z >> 4) & 0xFFFF_FFFFL);
            StubChunk ch = cache.map.get(Long.valueOf(key));
            StubSection sec = (StubSection) ch.secs[(y >> 4) - minSy];
            sec.set(x & 15, y & 15, z & 15, isSolid);
        }

        private static void fill(
            StubClientChunkCache cache, int minSy,
            int x0, int y0, int z0, int x1, int y1, int z1, boolean isSolid
        ) {
            for (int x = x0; x <= x1; x++) {
                for (int y = y0; y <= y1; y++) {
                    for (int z = z0; z <= z1; z++) {
                        setBlock(cache, minSy, x, y, z, isSolid);
                    }
                }
            }
        }

        static void run() throws Exception {
            net.minecraft.SharedConstants.tryDetectVersion();
            net.minecraft.server.Bootstrap.bootStrap();
            var solidState = net.minecraft.world.level.block.Blocks.POLISHED_DEEPSLATE.defaultBlockState();
            var airState = net.minecraft.world.level.block.Blocks.AIR.defaultBlockState();
            check(solidState.canOcclude() && solidState.isSolidRender(), "i2059/bs: polished_deepslate occludes");

            Class<?> unsafeCls = Class.forName("sun.misc.Unsafe");
            var uf = unsafeCls.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = unsafeCls.getMethod("allocateInstance", Class.class);

            int minSy = -4;
            int secCount = 24;
            StubClientChunkCache cache = (StubClientChunkCache) alloc.invoke(unsafe, StubClientChunkCache.class);
            cache.map = new java.util.HashMap<>();
            for (int cx = -1; cx <= 2; cx++) {
                for (int cz = -1; cz <= 2; cz++) {
                    StubChunk ch = (StubChunk) alloc.invoke(unsafe, StubChunk.class);
                    ch.secs = new net.minecraft.world.level.chunk.LevelChunkSection[secCount];
                    for (int si = 0; si < secCount; si++) {
                        StubSection s = (StubSection) alloc.invoke(unsafe, StubSection.class);
                        s.solid = new boolean[4096];
                        s.solidState = solidState;
                        s.airState = airState;
                        ch.secs[si] = s;
                    }
                    cache.map.put(Long.valueOf((((long) cx) << 32) | (cz & 0xFFFF_FFFFL)), ch);
                }
            }

            // Exact #2059 geometry: camera (8.5, 65.62, 0.5), 4x4x4 ghast at (8.5, 64, 20.5),
            // wall x=1..15, y=60..72, z=17 with 1-block windows at x=7 and x=9 (y=64..71) and pillar at x=8.
            double camX = 8.5, camY = 65.62, camZ = 0.5;
            var ghast = new net.minecraft.world.phys.AABB(6.5, 64.0, 18.5, 10.5, 68.0, 22.5);
            fill(cache, minSy, 1, 60, 17, 15, 72, 17, true);
            fill(cache, minSy, 7, 64, 17, 7, 71, 17, false);
            fill(cache, minSy, 9, 64, 17, 9, 71, 17, false);
            check(EntityCullBridge.isAabbVisibleDda(cache, minSy, secCount, camX, camY, camZ, ghast, 4.0, 4.0, 4.0),
                "i2059/bs: ghast visible through two 1-block windows flanking center pillar");

            // Only left window open -> visible; only right window open -> visible.
            fill(cache, minSy, 9, 64, 17, 9, 71, 17, true);
            check(EntityCullBridge.isAabbVisibleDda(cache, minSy, secCount, camX, camY, camZ, ghast, 4.0, 4.0, 4.0),
                "i2059/bs: ghast visible through left 1-block window only");
            fill(cache, minSy, 7, 64, 17, 7, 71, 17, true);
            fill(cache, minSy, 9, 64, 17, 9, 71, 17, false);
            check(EntityCullBridge.isAabbVisibleDda(cache, minSy, secCount, camX, camY, camZ, ghast, 4.0, 4.0, 4.0),
                "i2059/bs: ghast visible through right 1-block window only");

            // Single 1x1 window at (7, 65, 17) -> visible.
            fill(cache, minSy, 9, 64, 17, 9, 71, 17, true);
            setBlock(cache, minSy, 7, 65, 17, false);
            check(EntityCullBridge.isAabbVisibleDda(cache, minSy, secCount, camX, camY, camZ, ghast, 4.0, 4.0, 4.0),
                "i2059/bs: ghast visible through single 1x1 window");

            // Fully solid wall -> culled (both straight-on and 3-face diagonal view).
            setBlock(cache, minSy, 7, 65, 17, true);
            long beforeGhast = EntityCullBridge.ddaRaysCast();
            check(!EntityCullBridge.isAabbVisibleDda(cache, minSy, secCount, camX, camY, camZ, ghast, 4.0, 4.0, 4.0),
                "i2059/bs: ghast culled behind fully solid wall");
            long ghastRays = EntityCullBridge.ddaRaysCast() - beforeGhast;
            check(ghastRays <= 15L + EntityCullBridge.MAX_DDA_FACE_SAMPLES,
                "i2059/bs: ghast ray count bounded, got " + ghastRays);

            // Diagonal 3-face view behind wider solid wall -> still culled and bounded.
            fill(cache, minSy, 0, 56, 17, 15, 76, 17, true);
            long beforeDiag = EntityCullBridge.ddaRaysCast();
            check(!EntityCullBridge.isAabbVisibleDda(cache, minSy, secCount, 2.5, 60.0, 0.5, ghast, 4.0, 4.0, 4.0),
                "i2059/bs: ghast culled from 3-face diagonal behind solid wall");
            long diagRays = EntityCullBridge.ddaRaysCast() - beforeDiag;
            check(diagRays <= 15L + EntityCullBridge.MAX_DDA_FACE_SAMPLES,
                "i2059/bs: diagonal ghast ray count bounded, got " + diagRays);

            // Normal 0.6x1.8x0.6 mob behind solid wall -> culled in exact 15 rays.
            var mob = new net.minecraft.world.phys.AABB(8.2, 64.0, 20.2, 8.8, 65.8, 20.8);
            long beforeMob = EntityCullBridge.ddaRaysCast();
            check(!EntityCullBridge.isAabbVisibleDda(cache, minSy, secCount, camX, camY, camZ, mob, 0.6, 1.8, 0.6),
                "i2059/bs: 0.6x1.8x0.6 mob culled behind solid wall");
            check(EntityCullBridge.ddaRaysCast() - beforeMob == 15L,
                "i2059/bs: small mob uses exact 15-ray fast path");

            // Huge AABB (8x8x8) behind solid wall -> fails open (visible) with 0 rays.
            var huge = new net.minecraft.world.phys.AABB(4.5, 62.0, 18.5, 12.5, 70.0, 26.5);
            long beforeHuge = EntityCullBridge.ddaRaysCast();
            check(EntityCullBridge.isAabbVisibleDda(cache, minSy, secCount, camX, camY, camZ, huge, 8.0, 8.0, 8.0),
                "i2059/bs: huge 8x8x8 AABB fails open behind solid wall");
            check(EntityCullBridge.ddaRaysCast() == beforeHuge,
                "i2059/bs: huge AABB casts 0 rays");

            // #3449: empty-section skipping parity vs reference single-voxel DDA across
            // negative coords, diagonal ties, boundary targets, unloaded chunks, out-of-height,
            // and MAX_DDA_STEPS.
            StubClientChunkCache wide = (StubClientChunkCache) alloc.invoke(unsafe, StubClientChunkCache.class);
            wide.map = new java.util.HashMap<>();
            for (int cx = -4; cx <= 8; cx++) {
                for (int cz = -4; cz <= 4; cz++) {
                    if (cx == 6 && cz == 2) continue; // unloaded chunk (must fail open)
                    StubChunk ch = (StubChunk) alloc.invoke(unsafe, StubChunk.class);
                    ch.secs = new net.minecraft.world.level.chunk.LevelChunkSection[secCount];
                    for (int si = 0; si < secCount; si++) {
                        StubSection s = (StubSection) alloc.invoke(unsafe, StubSection.class);
                        s.solid = new boolean[4096];
                        s.solidState = solidState;
                        s.airState = airState;
                        ch.secs[si] = s;
                    }
                    wide.map.put(Long.valueOf((((long) cx) << 32) | (cz & 0xFFFF_FFFFL)), ch);
                }
            }
            // Place a solid wall at x=112 (chunk 7) and a negative-coord wall at x=-49 (chunk -4),
            // plus a single boundary voxel at (16, 64, 0) and (32, 80, 32).
            fill(wide, minSy, 112, 56, -8, 112, 72, 8, true);
            fill(wide, minSy, -49, 56, -8, -49, 72, 8, true);
            setBlock(wide, minSy, 16, 64, 0, true);
            setBlock(wide, minSy, 32, 80, 32, true);
            // Long open ray (120 blocks at z=12) and blocked ray (120 blocks at z=0).
            check(EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, 64.5, 12.5, 120.5, 64.5, 12.5),
                "i3449: long open +X ray visible");
            check(!EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, 64.5, 0.5, 120.5, 64.5, 0.5),
                "i3449: long blocked +X ray occluded");
            // Target voxel sitting directly on a solid section boundary is excluded (returns true).
            check(EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, 64.5, 0.5, 16.5, 64.5, 0.5),
                "i3449: solid target voxel on section boundary excluded");
            check(EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, 64.5, 0.5, 16.0, 64.5, 0.5),
                "i3449: exact x=16.0 target boundary excluded");
            // Negative-coordinate long ray.
            check(!EntityCullBridge.isRayClear(wide, minSy, secCount, -0.5, 64.5, 0.5, -55.5, 64.5, 0.5),
                "i3449: negative-X ray hits wall at -49");
            check(EntityCullBridge.isRayClear(wide, minSy, secCount, -0.5, 64.5, 0.5, -48.5, 64.5, 0.5),
                "i3449: negative-X ray stops before wall at -49");
            // Exact 3D diagonal through empty sections hitting (32, 80, 32) or stopping at it.
            check(EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, 48.5, 0.5, 32.5, 80.5, 32.5),
                "i3449: 3D diagonal ending on solid (32,80,32) excluded");
            check(!EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, 48.5, 0.5, 40.5, 88.5, 40.5),
                "i3449: 3D diagonal passing through (32,80,32) occluded");
            // Unloaded chunk (6, 2) after empty air fails open.
            check(EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, 64.5, 36.5, 120.5, 64.5, 36.5),
                "i3449: unloaded chunk fails open");
            // Above build height (y=400) and below build height (y=-100) are open air.
            check(EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, 400.5, 0.5, 120.5, 400.5, 0.5),
                "i3449: above build height open");
            check(EntityCullBridge.isRayClear(wide, minSy, secCount, 0.5, -100.5, 0.5, 120.5, -100.5, 0.5),
                "i3449: below build height open");
            // Randomized parity against single-voxel reference DDA on mixed air/solid/unloaded sections.
            java.util.Random rng = new java.util.Random(3449L);
            for (int b = 0; b < 300; b++) {
                int bx = rng.nextInt(160) - 60;
                int by = rng.nextInt(96) + 16;
                int bz = rng.nextInt(96) - 48;
                if ((bx >> 4) == 6 && (bz >> 4) == 2) continue;
                setBlock(wide, minSy, bx, by, bz, true);
            }
            for (int t = 0; t < 1500; t++) {
                double rx0 = rng.nextDouble() * 140.0 - 55.0;
                double ry0 = rng.nextDouble() * 120.0;
                double rz0 = rng.nextDouble() * 80.0 - 40.0;
                double rx1 = rng.nextDouble() * 140.0 - 55.0;
                double ry1 = rng.nextDouble() * 120.0;
                double rz1 = rng.nextDouble() * 80.0 - 40.0;
                boolean got = EntityCullBridge.isRayClear(wide, minSy, secCount, rx0, ry0, rz0, rx1, ry1, rz1);
                boolean exp = refRayClear(wide, minSy, secCount, rx0, ry0, rz0, rx1, ry1, rz1);
                check(got == exp, "i3449: fuzz parity t=" + t);
            }

            // #3654: exact section-corner/edge/tie parity against the single-voxel DDA.
            StubSection allAir = (StubSection) alloc.invoke(unsafe, StubSection.class);
            allAir.solid = new boolean[4096];
            allAir.solidState = solidState;
            allAir.airState = airState;
            StubSection allSolid = (StubSection) alloc.invoke(unsafe, StubSection.class);
            allSolid.solid = new boolean[4096];
            java.util.Arrays.fill(allSolid.solid, true);
            allSolid.solidCount = 4096;
            allSolid.solidState = solidState;
            allSolid.airState = airState;
            StubChunk airCh = (StubChunk) alloc.invoke(unsafe, StubChunk.class);
            airCh.secs = new net.minecraft.world.level.chunk.LevelChunkSection[]{allAir};
            StubChunk solidCh = (StubChunk) alloc.invoke(unsafe, StubChunk.class);
            solidCh.secs = new net.minecraft.world.level.chunk.LevelChunkSection[]{allSolid};

            StubClientChunkCache cornerCache = (StubClientChunkCache) alloc.invoke(unsafe, StubClientChunkCache.class);
            cornerCache.map = new java.util.HashMap<>();
            for (int cx = -8; cx <= 8; cx++) {
                for (int cz = -8; cz <= 8; cz++) {
                    cornerCache.map.put(Long.valueOf((((long) cx) << 32) | (cz & 0xFFFF_FFFFL)), airCh);
                }
            }

            // Exact #3654 15-sample AABB tangency cases and +/-1e-5 controls.
            int[][] solidSecs = {{-3, -3}, {-4, -1}};
            double[][] centers = {{-71.55, -48.45}, {-72.45, -23.55}};
            boolean[][] expectVis = {{true, true, false}, {false, false, true}};
            double[] shifts = {-1.0e-5, 0.0, 1.0e-5};
            for (int k = 0; k < 2; k++) {
                Long key = Long.valueOf((((long) solidSecs[k][0]) << 32) | (solidSecs[k][1] & 0xFFFF_FFFFL));
                cornerCache.map.put(key, solidCh);
                for (int si = 0; si < shifts.length; si++) {
                    double bx = centers[k][0] + shifts[si];
                    double bz = centers[k][1];
                    var box = new net.minecraft.world.phys.AABB(bx - 0.3, 7.6, bz - 0.3, bx + 0.3, 9.4, bz + 0.3);
                    boolean vis = EntityCullBridge.isAabbVisibleDda(
                        cornerCache, 0, 1, 0.0, 8.5, 0.0, box, box.getXsize(), box.getYsize(), box.getZsize());
                    check(vis == expectVis[k][si], "i3654: case " + k + " shift=" + shifts[si] + " expected " + expectVis[k][si]);
                }
                cornerCache.map.put(key, airCh);
            }

            // Systematic rational-slope 2D section-corner ties across all 4 XZ quadrants and all 4
            // sections touching each exact corner (plus +/-1 ULP and +/-1e-12 perturbations).
            int[][] ratios = {{1, 1}, {2, 1}, {3, 1}, {3, 2}, {4, 3}, {5, 2}, {5, 3}, {5, 4}};
            double[] nudges = {0.0, -1.0e-12, 1.0e-12};
            for (int[] r : ratios) {
                for (int sx : new int[]{-1, 1}) {
                    for (int sz : new int[]{-1, 1}) {
                        int cornerX = sx * r[0] * 16;
                        int cornerZ = sz * r[1] * 16;
                        double tx = sx * r[0] * 24.0;
                        double tz = sz * r[1] * 24.0;
                        int ccx = cornerX >> 4;
                        int ccz = cornerZ >> 4;
                        for (int ox = -1; ox <= 0; ox++) {
                            for (int oz = -1; oz <= 0; oz++) {
                                Long key = Long.valueOf((((long) (ccx + ox)) << 32) | ((ccz + oz) & 0xFFFF_FFFFL));
                                cornerCache.map.put(key, solidCh);
                                for (double nd : nudges) {
                                    double ex = tx + nd;
                                    boolean got = EntityCullBridge.isRayClear(cornerCache, 0, 1, 0.0, 8.5, 0.0, ex, 8.5, tz);
                                    boolean exp = refRayClear(cornerCache, 0, 1, 0.0, 8.5, 0.0, ex, 8.5, tz);
                                    check(got == exp, "i3654: 2D corner r=" + r[0] + ":" + r[1] + " s=" + sx + "," + sz + " o=" + ox + "," + oz + " nd=" + nd);
                                }
                                // 1-ULP nudges on tx and tz, plus endpoint directly on the corner.
                                for (double ex : new double[]{Math.nextDown(tx), Math.nextUp(tx)}) {
                                    boolean got = EntityCullBridge.isRayClear(cornerCache, 0, 1, 0.0, 8.5, 0.0, ex, 8.5, tz);
                                    boolean exp = refRayClear(cornerCache, 0, 1, 0.0, 8.5, 0.0, ex, 8.5, tz);
                                    check(got == exp, "i3654: 2D corner ulp r=" + r[0] + ":" + r[1]);
                                }
                                for (double ex : new double[]{Math.nextDown((double) cornerX), (double) cornerX, Math.nextUp((double) cornerX)}) {
                                    boolean got = EntityCullBridge.isRayClear(cornerCache, 0, 1, 0.0, 8.5, 0.0, ex, 8.5, (double) cornerZ);
                                    boolean exp = refRayClear(cornerCache, 0, 1, 0.0, 8.5, 0.0, ex, 8.5, (double) cornerZ);
                                    check(got == exp, "i3654: endpoint-on-corner r=" + r[0] + ":" + r[1]);
                                }
                                cornerCache.map.put(key, airCh);
                            }
                        }
                    }
                }
            }

            // 3D exact section-corner ties across all 8 octants (including Y section boundary).
            int[][] ratios3 = {{1, 1, 1}, {3, 2, 1}, {2, 3, 2}, {4, 3, 2}};
            StubClientChunkCache c3 = (StubClientChunkCache) alloc.invoke(unsafe, StubClientChunkCache.class);
            c3.map = new java.util.HashMap<>();
            for (int cx = -7; cx <= 7; cx++) {
                for (int cz = -7; cz <= 7; cz++) {
                    StubChunk ch = (StubChunk) alloc.invoke(unsafe, StubChunk.class);
                    ch.secs = new net.minecraft.world.level.chunk.LevelChunkSection[10];
                    java.util.Arrays.fill(ch.secs, allAir);
                    c3.map.put(Long.valueOf((((long) cx) << 32) | (cz & 0xFFFF_FFFFL)), ch);
                }
            }
            for (int[] r : ratios3) {
                for (int sx : new int[]{-1, 1}) {
                    for (int sy : new int[]{-1, 1}) {
                        for (int sz : new int[]{-1, 1}) {
                            int ccx = sx * r[0];
                            int ccy = 5 + sy * r[1];
                            int ccz = sz * r[2];
                            double tx = sx * r[0] * 24.0;
                            double ty = 80.0 + sy * r[1] * 24.0;
                            double tz = sz * r[2] * 24.0;
                            for (int ox = -1; ox <= 0; ox++) {
                                for (int oy = -1; oy <= 0; oy++) {
                                    for (int oz = -1; oz <= 0; oz++) {
                                        StubChunk ch = c3.map.get(Long.valueOf((((long) (ccx + ox)) << 32) | ((ccz + oz) & 0xFFFF_FFFFL)));
                                        int si = ccy + oy;
                                        ch.secs[si] = allSolid;
                                        boolean got = EntityCullBridge.isRayClear(c3, 0, 10, 0.0, 80.0, 0.0, tx, ty, tz);
                                        boolean exp = refRayClear(c3, 0, 10, 0.0, 80.0, 0.0, tx, ty, tz);
                                        check(got == exp, "i3654: 3D corner parity");
                                        ch.secs[si] = allAir;
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        private static boolean refRayClear(
            StubClientChunkCache chunks, int minSy, int secCount,
            double x0, double y0, double z0, double x1, double y1, double z1
        ) {
            int x = net.minecraft.util.Mth.floor(x0);
            int y = net.minecraft.util.Mth.floor(y0);
            int z = net.minecraft.util.Mth.floor(z0);
            int endX = net.minecraft.util.Mth.floor(x1);
            int endY = net.minecraft.util.Mth.floor(y1);
            int endZ = net.minecraft.util.Mth.floor(z1);
            if (x == endX && y == endY && z == endZ) return true;
            double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
            int stepX = dx > 0.0 ? 1 : (dx < 0.0 ? -1 : 0);
            int stepY = dy > 0.0 ? 1 : (dy < 0.0 ? -1 : 0);
            int stepZ = dz > 0.0 ? 1 : (dz < 0.0 ? -1 : 0);
            double tDeltaX = stepX != 0 ? Math.abs(1.0 / dx) : Double.POSITIVE_INFINITY;
            double tDeltaY = stepY != 0 ? Math.abs(1.0 / dy) : Double.POSITIVE_INFINITY;
            double tDeltaZ = stepZ != 0 ? Math.abs(1.0 / dz) : Double.POSITIVE_INFINITY;
            double tMaxX = stepX > 0 ? (x + 1.0 - x0) * tDeltaX : (stepX < 0 ? (x0 - x) * tDeltaX : Double.POSITIVE_INFINITY);
            double tMaxY = stepY > 0 ? (y + 1.0 - y0) * tDeltaY : (stepY < 0 ? (y0 - y) * tDeltaY : Double.POSITIVE_INFINITY);
            double tMaxZ = stepZ > 0 ? (z + 1.0 - z0) * tDeltaZ : (stepZ < 0 ? (z0 - z) * tDeltaZ : Double.POSITIVE_INFINITY);
            for (int step = 0; step < 400; step++) {
                double tNext;
                if (tMaxX < tMaxY) {
                    if (tMaxX < tMaxZ) { tNext = tMaxX; x += stepX; tMaxX += tDeltaX; }
                    else { tNext = tMaxZ; z += stepZ; tMaxZ += tDeltaZ; }
                } else {
                    if (tMaxY < tMaxZ) { tNext = tMaxY; y += stepY; tMaxY += tDeltaY; }
                    else { tNext = tMaxZ; z += stepZ; tMaxZ += tDeltaZ; }
                }
                if (tNext >= 1.0 || (x == endX && y == endY && z == endZ)) return true;
                var ch = chunks.getChunk(x >> 4, z >> 4, net.minecraft.world.level.chunk.status.ChunkStatus.FULL, false);
                if (ch == null || ch.isEmpty()) return true;
                int sIdx = (y >> 4) - minSy;
                var secs = ch.getSections();
                if (sIdx >= 0 && sIdx < secCount && sIdx < secs.length) {
                    var sec = secs[sIdx];
                    if (sec == null) return true;
                    if (!sec.hasOnlyAir()) {
                        var st = sec.getBlockState(x & 15, y & 15, z & 15);
                        if (st.canOcclude() && st.isSolidRender()) return false;
                    }
                }
            }
            return true;
        }
    }

    private static void testIssue3918AirborneEmptySectionCull() {
        // #3918: Bytecode zero-alloc check + null-cache fail-open run on both 18-JAR slim and full CP.
        check(!EntityCullBridge.areAllSectionsLoadedAndNonEmpty(null, -4, 24, 0, -3, 1, 0, -3, 1),
            "i3918: null chunk cache does not section-cull");
        try (var is = TerrainSwOccluderTest.class.getClassLoader()
                .getResourceAsStream("com/marrow/mc264/EntityCullBridge.class")) {
            var cm = java.lang.classfile.ClassFile.of().parse(is.readAllBytes());
            boolean found = false;
            for (var mm : cm.methods()) {
                if (!"areAllSectionsLoadedAndNonEmpty".equals(mm.methodName().stringValue())
                    || mm.code().isEmpty()) {
                    continue;
                }
                found = true;
                for (var ce : mm.code().get()) {
                    boolean alloc = ce instanceof java.lang.classfile.instruction.NewObjectInstruction
                        || ce instanceof java.lang.classfile.instruction.NewPrimitiveArrayInstruction
                        || ce instanceof java.lang.classfile.instruction.NewReferenceArrayInstruction
                        || ce instanceof java.lang.classfile.instruction.NewMultiArrayInstruction;
                    check(!alloc, "i3918: zero allocation in areAllSectionsLoadedAndNonEmpty");
                }
            }
            check(found, "i3918: audited areAllSectionsLoadedAndNonEmpty bytecode");
        } catch (java.io.IOException ex) {
            throw new AssertionError("i3918: failed reading EntityCullBridge.class", ex);
        }

        // Full-runtime CP checks with stubbed ClientChunkCache / LevelChunk / LevelChunkSection.
        try {
            Class.forName("org.slf4j.LoggerFactory");
            Class.forName("io.netty.handler.codec.DecoderException");
        } catch (ClassNotFoundException e) {
            return;
        }
        try {
            Class<?> uc = Class.forName("sun.misc.Unsafe");
            var uf = uc.getDeclaredField("theUnsafe");
            uf.setAccessible(true);
            Object unsafe = uf.get(null);
            var alloc = uc.getMethod("allocateInstance", Class.class);

            final class Sec extends net.minecraft.world.level.chunk.LevelChunkSection {
                boolean air;
                Sec() { super((net.minecraft.world.level.chunk.PalettedContainerFactory) null); }
                @Override public boolean hasOnlyAir() { return air; }
            }
            final class Chk extends net.minecraft.world.level.chunk.LevelChunk {
                net.minecraft.world.level.chunk.LevelChunkSection[] secs;
                boolean empty;
                Chk() { super(null, null); }
                @Override public boolean isEmpty() { return empty; }
                @Override public net.minecraft.world.level.chunk.LevelChunkSection[] getSections() { return secs; }
            }
            final class Cache extends net.minecraft.client.multiplayer.ClientChunkCache {
                int lookups;
                Chk[] grid;
                Cache() { super(null, 1); }
                @Override public net.minecraft.world.level.chunk.LevelChunk getChunk(
                    int x, int z, net.minecraft.world.level.chunk.status.ChunkStatus s, boolean load
                ) {
                    if (load) throw new AssertionError("must not trigger chunk load");
                    lookups++;
                    return (x >= 0 && x <= 1 && z >= 0 && z <= 1) ? grid[x | (z << 1)] : null;
                }
            }
            Sec airSec = (Sec) alloc.invoke(unsafe, Sec.class); airSec.air = true;
            Sec solidSec = (Sec) alloc.invoke(unsafe, Sec.class); solidSec.air = false;
            Chk c00 = (Chk) alloc.invoke(unsafe, Chk.class);
            // minSectionY = -4: index 0 -> sy=-4 (ground, non-empty), index 1 -> sy=-3 (open sky, air), index 2 -> sy=-2 (non-empty).
            c00.secs = new net.minecraft.world.level.chunk.LevelChunkSection[] { solidSec, airSec, solidSec };
            Chk cEmpty = (Chk) alloc.invoke(unsafe, Chk.class);
            cEmpty.empty = true;
            Cache cache = (Cache) alloc.invoke(unsafe, Cache.class);
            cache.grid = new Chk[] { c00, cEmpty, null, null };

            // Open-sky all-air section (sy=-3): must NOT be culled by absence from visibleSectionSet.
            check(!EntityCullBridge.areAllSectionsLoadedAndNonEmpty(cache, -4, 3, 0, -3, 0, 0, -3, 0),
                "i3918: all-air section passes through to downstream checks");
            // Loaded non-empty section (sy=-4): eligible for section culling when absent from visibleSectionSet.
            check(EntityCullBridge.areAllSectionsLoadedAndNonEmpty(cache, -4, 3, 0, -4, 0, 0, -4, 0),
                "i3918: loaded non-empty section remains eligible for section culling");
            // Entity straddling non-empty ground (sy=-4) and all-air sky (sy=-3): must NOT section-cull; 1 chunk lookup.
            cache.lookups = 0;
            check(!EntityCullBridge.areAllSectionsLoadedAndNonEmpty(cache, -4, 3, 0, -4, 0, 0, -3, 0)
                && cache.lookups == 1,
                "i3918: straddling ground+air passes through with 1 chunk lookup");
            // Unloaded (null) chunk and empty chunk: must NOT section-cull.
            check(!EntityCullBridge.areAllSectionsLoadedAndNonEmpty(cache, -4, 3, 5, -4, 5, 5, -4, 5),
                "i3918: unloaded chunk passes through");
            check(!EntityCullBridge.areAllSectionsLoadedAndNonEmpty(cache, -4, 3, 1, -4, 0, 1, -4, 0),
                "i3918: empty chunk passes through");
            // Out-of-range section Y: must NOT section-cull.
            check(!EntityCullBridge.areAllSectionsLoadedAndNonEmpty(cache, -4, 3, 0, -5, 0, 0, -4, 0),
                "i3918: out-of-range section Y passes through");
            // After placing a block in sy=-3 (air -> non-empty), then removing it (non-empty -> air).
            airSec.air = false;
            check(EntityCullBridge.areAllSectionsLoadedAndNonEmpty(cache, -4, 3, 0, -3, 0, 0, -3, 0),
                "i3918: newly non-empty section eligible for section culling");
            airSec.air = true;
            check(!EntityCullBridge.areAllSectionsLoadedAndNonEmpty(cache, -4, 3, 0, -3, 0, 0, -3, 0),
                "i3918: emptied section passes through again after block removal");
        } catch (ReflectiveOperationException ex) {
            throw new AssertionError("i3918: stub setup failed", ex);
        }
    }

    private static void testIssue3938BeMeshEpochTransitions() {
        // #3938: onSectionMeshChanged(oldMesh, newMesh) bumps BE_MESH_EPOCH strictly on
        // empty <-> non-empty transitions, skipping empty -> empty and non-empty -> non-empty.
        ClassLoader cl = TerrainSwOccluderTest.class.getClassLoader();
        java.util.List<Object> oneBe = java.util.Collections.singletonList(null);
        java.util.function.Function<java.util.List<?>, net.minecraft.client.renderer.chunk.SectionMesh> mkMesh = list ->
            (net.minecraft.client.renderer.chunk.SectionMesh) java.lang.reflect.Proxy.newProxyInstance(
                cl, new Class<?>[] { net.minecraft.client.renderer.chunk.SectionMesh.class },
                (p, m, a) -> "getRenderableBlockEntities".equals(m.getName()) ? list : null);
        var emptyA = mkMesh.apply(java.util.List.of());
        var emptyB = mkMesh.apply(java.util.List.of());
        var beA = mkMesh.apply(oneBe);
        var beB = mkMesh.apply(java.util.Arrays.asList(null, null));

        boolean prev = EntityCullBridge.enabled;
        try {
            EntityCullBridge.enabled = true;
            long e0 = EntityCullBridge.beMeshEpochForTest();
            EntityCullBridge.onSectionMeshChanged(emptyA, emptyB);
            EntityCullBridge.onSectionMeshChanged(null, emptyA);
            check(EntityCullBridge.beMeshEpochForTest() == e0, "i3938: empty -> empty does not bump epoch");

            EntityCullBridge.onSectionMeshChanged(emptyA, beA);
            long e1 = EntityCullBridge.beMeshEpochForTest();
            check(e1 == e0 + 1L, "i3938: empty -> non-empty bumps epoch");

            // 40 consecutive remeshes keeping >= 1 renderable BE (e.g. block edits beside a chest,
            // adding a second BE, or replacing a BE): 0 epoch bumps / 0 visible-section rescans.
            for (int i = 0; i < 40; i++) {
                EntityCullBridge.onSectionMeshChanged((i & 1) == 0 ? beA : beB, (i & 1) == 0 ? beB : beA);
            }
            check(EntityCullBridge.beMeshEpochForTest() == e1, "i3938: non-empty -> non-empty does not bump epoch");

            // Removing the last BE bumps epoch so the lingering section leaves visibleSectionsWithBe.
            EntityCullBridge.onSectionMeshChanged(beA, emptyA);
            long e2 = EntityCullBridge.beMeshEpochForTest();
            check(e2 == e1 + 1L, "i3938: non-empty -> empty bumps epoch");

            // Inactive bridge is a no-op.
            EntityCullBridge.enabled = false;
            EntityCullBridge.onSectionMeshChanged(emptyA, beA);
            check(EntityCullBridge.beMeshEpochForTest() == e2, "i3938: inactive bridge does not bump epoch");
        } finally {
            EntityCullBridge.enabled = prev;
        }
    }

    public static void main(String[] args) {
        testInvalidMatricesAndEdgeCases();
        testRandomBoxFuzz();
        testTerraceGridFuzz();
        testLodRendererMathAndShaders();
        testIssue360AtmosphereAndSeamMask();
        testIssue2059EntityDdaContract();
        testIssue3918AirborneEmptySectionCull();
        testIssue3938BeMeshEpochTransitions();
        for (String a : args) {
            if ("--bench".equals(a)) {
                runMicrobench();
            }
        }
        System.out.println("[TerrainSwOccluderTest] OK (" + checks + " checks)");
    }
}
