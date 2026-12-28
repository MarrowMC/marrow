package com.marrow.mc264;

import com.marrow.mc264.bloodstream.zip.BloodstreamZipUniforms;
import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/** View bobbing must not turn the sky, neither for zip shaderpacks nor for the built-in Looks. */
public final class BloodstreamViewBobbingTest {
    private static final float DEG = (float) Math.PI / 180.0f;
    private static int checks;

    private BloodstreamViewBobbingTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static Matrix4f plain() {
        return new Matrix4f().setPerspective(70.0f * DEG, 16.0f / 9.0f, 1024.0f, 0.05f, true);
    }

    /** The same steps as {@code GameRenderer.bobView}. */
    private static Matrix4f bob(float bob, float walk) {
        float s = (float) Math.sin(walk);
        float c = (float) Math.cos(walk);
        return new Matrix4f()
            .translate(s * bob * 0.5f, -Math.abs(c * bob), 0.0f)
            .rotateZ(s * bob * 3.0f * DEG)
            .rotateX(Math.abs((float) Math.cos(walk - 0.2f) * bob) * 5.0f * DEG);
    }

    private static Matrix4f view(float yaw, float pitch) {
        return new Matrix4f().rotateX(pitch * DEG).rotateY(yaw * DEG);
    }

    private static Vector3f unproject(Matrix4f inv, float x, float y, float depth) {
        Vector4f p = inv.transform(new Vector4f(x, y, depth, 1.0f));
        return new Vector3f(p.x / p.w, p.y / p.w, p.z / p.w);
    }

    private static float angleDeg(Vector3f a, Vector3f b) {
        return (float) Math.toDegrees(Math.atan2(new Vector3f(a).cross(b).length(), a.dot(b)));
    }

    private static void testSplitMovesTheBobIntoTheModelView() {
        Matrix4f effects = new Matrix4f();
        check(BloodstreamZipUniforms.splitViewEffects(plain(), plain(), effects), "split without bobbing");
        check(effects.equals(new Matrix4f(), 0.0f), "no bobbing gives exactly identity");
        for (int i = 0; i < 64; i++) {
            Matrix4f want = bob(0.1f, i * 0.2f);
            Matrix4f drawn = plain().mul(want);
            check(BloodstreamZipUniforms.splitViewEffects(drawn, plain(), effects), "split " + i);
            check(effects.equals(want, 2.0e-5f), "effects " + i + "\n" + effects + want);
            check(plain().mul(effects).equals(drawn, 5.0e-5f), "plain * effects draws at the same place " + i);
        }
        check(!BloodstreamZipUniforms.splitViewEffects(plain(), new Matrix4f().zero(), effects), "no inverse");
        check(effects.equals(new Matrix4f(), 0.0f), "identity after a failed split");
    }

    /** The math of {@code eyeWorldRel} and {@code reconstructRayDir} in {@code bs_common.glsl}. */
    private static void testSkyRayIgnoresTheOffsetOfTheBob() {
        float worstOld = 0.0f;
        for (int i = 0; i < 64; i++) {
            Matrix4f view = view(i * 23.0f, i % 7 * 12.0f - 36.0f);
            Matrix4f bob = bob(0.1f, i * 0.2f);
            Matrix4f inv = plain().mul(bob).mul(view).translateLocal(0.0011f, -0.0007f, 0.0f).invert();
            Vector3f eye = new Vector3f(inv.m20(), inv.m21(), inv.m22()).div(inv.m23());
            Vector3f wantEye = new Matrix4f(bob).mul(view).invert().transformPosition(new Vector3f());
            check(eye.distance(wantEye) < 1.0e-4f, "eye " + eye + " " + wantEye);
            for (float x = -0.9f; x <= 0.9f; x += 0.6f) {
                // The direction to the same pixel far away is the true one: 0.1 blocks do not matter there.
                Vector3f want = unproject(inv, x, 0.4f, 1.0e-4f).sub(eye);
                Vector3f mid = unproject(inv, x, 0.4f, 0.5f);
                worstOld = Math.max(worstOld, angleDeg(mid, want));
                check(angleDeg(new Vector3f(mid).sub(eye), want) < 0.05f, "sky ray " + i + " " + x);
            }
        }
        check(worstOld > 10.0f, "the old ray without the eye offset was wrong by " + worstOld + " degrees");
    }

    /** #2083: camPosMod XZ must stay continuous across 0, 4096, and back-and-forth walking at the recenter boundary. */
    private static void testCamPosModAnchorStaysContinuousAcrossOrigin() {
        // Crossing Z = 0 <-> Z = -1 (and X = 0 <-> X = -1) in both directions never wraps by 4096.
        double anchor = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(0.5, 0.0, true, false);
        check(anchor == 0.0, "i2083: spawn near origin uses anchor 0");
        double[] walk = { 0.5, 0.01, 0.0, -0.0, -0.0001, -0.5, -1.2, -0.0001, 0.0001, 0.5 };
        float prev = (float) (walk[0] - anchor);
        for (int i = 1; i < walk.length; i++) {
            anchor = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(walk[i], anchor, false, false);
            float cur = (float) (walk[i] - anchor);
            check(anchor == 0.0, "i2083: anchor stays 0 at " + walk[i]);
            check(Math.abs((cur - prev) - (walk[i] - walk[i - 1])) < 1.0e-5,
                "i2083: continuous across origin step " + i + " (" + prev + " -> " + cur + ")");
            prev = cur;
        }

        // Crossing +/-4096 and +/-8192 while walking also stays continuous.
        for (double b : new double[] { 4096.0, -4096.0, 8192.0, -8192.0 }) {
            double a0 = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(b - 0.01, 0.0, false, false);
            double a1 = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(b + 0.01, a0, false, false);
            check(a0 == 0.0 && a1 == 0.0, "i2083: no wrap at " + b);
        }

        // Hysteresis: after recentering past 16384, stepping back and forth does not flip.
        double aFar = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(16384.01, 0.0, false, false);
        check(aFar == 16384.0, "i2083: recenters to 16384 (got " + aFar + ")");
        double aBack = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(16383.99, aFar, false, false);
        double aFwd = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(16384.01, aBack, false, false);
        check(aBack == 16384.0 && aFwd == 16384.0, "i2083: hysteresis prevents flip at recenter boundary");

        // Short teleport keeps anchor; far spawn/teleport anchors to a 4096 multiple with bounded float32 offset.
        check(com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(500.0, 0.0, false, true) == 0.0,
            "i2083: short teleport keeps anchor");
        double aMil = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(1_000_000.25, 0.0, false, true);
        check(aMil % 4096.0 == 0.0 && Math.abs(1_000_000.25 - aMil) <= 2048.0,
            "i2083: far teleport aligns to 4096 within 2048 (got " + aMil + ")");
        double aMilStep = com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(aMil - 0.01, aMil, false, false);
        check(aMilStep == aMil, "i2083: crossing far anchor stays continuous");

        // Non-finite input guard.
        check(com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(Double.NaN, 4096.0, false, false) == 0.0,
            "i2083: NaN cam returns 0");
        check(com.marrow.mc264.bloodstream.BloodstreamEngine.updateCamModAnchor(10.0, Double.NaN, false, false) == 0.0,
            "i2083: NaN anchor resets to 0");
    }

    public static void main(String[] args) {
        testSplitMovesTheBobIntoTheModelView();
        testSkyRayIgnoresTheOffsetOfTheBob();
        testCamPosModAnchorStaysContinuousAcrossOrigin();
        System.out.println("BloodstreamViewBobbingTest OK (" + checks + " checks)");
    }
}