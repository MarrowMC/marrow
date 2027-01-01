package com.marrow.mc264;

import com.marrow.mc264.bloodstream.BloodstreamEngine;
import java.io.InputStream;
import java.lang.classfile.ClassFile;
import java.lang.classfile.ClassModel;
import java.lang.classfile.CodeElement;
import java.lang.classfile.MethodModel;
import java.lang.classfile.instruction.InvokeInstruction;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.util.LightCoordsUtil;

/**
 * Slim 18-JAR {@code MARROW_MC264_CP}-safe tests for Bloodstream v2 dynamic handheld light
 * (#4175): packed lightmap boosting, camera-relative player-eye light origin, {@code BsLights}
 * trailer encoding, and hook-site bytecode wiring.
 */
public final class BloodstreamHeldLightTest {
    private static int checks;

    private BloodstreamHeldLightTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static void checkNear(float actual, float expected, float eps, String msg) {
        check(Float.isFinite(actual) && Math.abs(actual - expected) <= eps,
            msg + " (got " + actual + ", want " + expected + ")");
    }

    private static Set<String> invokedMethods(String resource, String methodName) throws Exception {
        Set<String> out = new HashSet<>();
        try (InputStream in = BloodstreamHeldLightTest.class.getClassLoader().getResourceAsStream(resource)) {
            check(in != null, "class resource present: " + resource);
            ClassModel cm = ClassFile.of().parse(in.readAllBytes());
            for (MethodModel mm : cm.methods()) {
                if (!methodName.equals(mm.methodName().stringValue())) {
                    continue;
                }
                mm.code().ifPresent(code -> {
                    for (CodeElement el : code) {
                        if (el instanceof InvokeInstruction inv) {
                            out.add(inv.owner().asInternalName() + "." + inv.name().stringValue());
                        }
                    }
                });
            }
        }
        return out;
    }

    private static void testBoostLightCoords() {
        // Inactive / zero / negative held light leaves packed coords bit-identical.
        int dark = LightCoordsUtil.pack(0, 0);
        int caveSky = LightCoordsUtil.pack(3, 11);
        check(BloodstreamEngine.boostLightCoords(dark, 0) == dark, "held=0 leaves dark unchanged");
        check(BloodstreamEngine.boostLightCoords(caveSky, 0) == caveSky, "held=0 leaves caveSky unchanged");
        check(BloodstreamEngine.boostLightCoords(caveSky, -4) == caveSky, "held<0 leaves caveSky unchanged");

        // Torch (14) boosts block light in dark cave and preserves sky light.
        int boostedDark = BloodstreamEngine.boostLightCoords(dark, 14);
        check(LightCoordsUtil.block(boostedDark) == 14 && LightCoordsUtil.sky(boostedDark) == 0,
            "torch boosts (0,0) -> (14,0)");
        int boostedSky = BloodstreamEngine.boostLightCoords(caveSky, 14);
        check(LightCoordsUtil.block(boostedSky) == 14 && LightCoordsUtil.sky(boostedSky) == 11,
            "torch boosts (3,11) -> (14,11)");

        // Smooth sky byte in bits 16..23 is preserved by withBlock.
        int smooth = LightCoordsUtil.smoothPack(32, 185);
        int boostedSmooth = BloodstreamEngine.boostLightCoords(smooth, 12);
        check(LightCoordsUtil.block(boostedSmooth) == 12
                && LightCoordsUtil.smoothSky(boostedSmooth) == 185,
            "smooth sky byte preserved");

        // Never lowers an already-equal or higher block light.
        int bright = LightCoordsUtil.pack(15, 7);
        check(BloodstreamEngine.boostLightCoords(bright, 14) == bright, "does not lower 15 to 14");
        int eq = LightCoordsUtil.pack(10, 4);
        check(BloodstreamEngine.boostLightCoords(eq, 10) == eq, "equal block light unchanged");

        // Clamps held light above 15 to 15.
        int over = BloodstreamEngine.boostLightCoords(LightCoordsUtil.pack(2, 9), 99);
        check(LightCoordsUtil.block(over) == 15 && LightCoordsUtil.sky(over) == 9,
            "held>15 clamped to 15");

        check(BloodstreamEngine.heldBlockLightLevel(null) == 0, "null player returns 0");
        // Fresh BloodstreamEngine is inactive (guarded for slim 18-JAR MARROW_MC264_CP without LogUtils).
        try {
            BloodstreamEngine engine = new BloodstreamEngine();
            check(!engine.isNativeActive(), "fresh engine inactive");
            check(engine.activeHeldBlockLight(null) == 0, "inactive engine returns 0");
        } catch (NoClassDefFoundError | ExceptionInInitializerError ignored) {
            System.out.println("[BloodstreamHeldLightTest] NOTE: skipped BloodstreamEngine.<init> on slim MARROW_MC264_CP");
        }
    }

    private static void testHeldLightRelPosAndUbo() {
        float[] out = new float[3];
        // First-person: eye == cam -> (0, -0.15, 0).
        BloodstreamEngine.computeHeldLightRelPos(100.5, 65.62, -200.25, 100.5, 65.62, -200.25, out);
        checkNear(out[0], 0.0f, 1e-5f, "1p x");
        checkNear(out[1], BloodstreamEngine.HELD_EYE_Y_OFFSET, 1e-5f, "1p y");
        checkNear(out[2], 0.0f, 1e-5f, "1p z");

        // Third-person (F5): camera 4 blocks behind player along +Z -> light sits at (0, -0.15, -4).
        BloodstreamEngine.computeHeldLightRelPos(10.0, 65.62, 20.0, 10.0, 65.62, 24.0, out);
        checkNear(out[0], 0.0f, 1e-5f, "3p x");
        checkNear(out[1], -0.15f, 1e-5f, "3p y");
        checkNear(out[2], -4.0f, 1e-5f, "3p z");

        // Non-finite inputs fall back safely to (0, -0.15, 0).
        BloodstreamEngine.computeHeldLightRelPos(Double.NaN, 65.0, 0.0, 0.0, 65.0, 0.0, out);
        checkNear(out[0], 0.0f, 0.0f, "nan x fallback");
        checkNear(out[1], -0.15f, 1e-5f, "nan y fallback");
        checkNear(out[2], 0.0f, 0.0f, "nan z fallback");
        BloodstreamEngine.computeHeldLightRelPos(1e300, 65.0, 0.0, 0.0, 65.0, 0.0, out);
        checkNear(out[0], 0.0f, 0.0f, "inf x fallback");

        // BsLights.heldLightPos trailer at offset 1008..1023 (total 1024 B).
        check(BloodstreamEngine.HELD_LIGHT_POS_UBO_OFFSET == 1008, "heldLightPos offset 1008");
        ByteBuffer bb = ByteBuffer.allocate(1024).order(ByteOrder.LITTLE_ENDIAN);
        BloodstreamEngine.writeHeldLightPos(bb, 1.25f, -0.15f, -3.5f, 14.0f / 15.0f);
        checkNear(bb.getFloat(1008), 1.25f, 1e-6f, "ubo x");
        checkNear(bb.getFloat(1012), -0.15f, 1e-6f, "ubo y");
        checkNear(bb.getFloat(1016), -3.5f, 1e-6f, "ubo z");
        checkNear(bb.getFloat(1020), 1.0f, 0.0f, "ubo valid=1");

        // Inactive intensity clears valid flag; NaN coordinates sanitize.
        BloodstreamEngine.writeHeldLightPos(bb, Float.NaN, 2.0f, Float.POSITIVE_INFINITY, 0.0f);
        checkNear(bb.getFloat(1008), 0.0f, 0.0f, "ubo nan x");
        checkNear(bb.getFloat(1012), -0.15f, 1e-6f, "ubo nan y");
        checkNear(bb.getFloat(1016), 0.0f, 0.0f, "ubo nan z");
        checkNear(bb.getFloat(1020), 0.0f, 0.0f, "ubo valid=0");
    }

    private static void testHookWiringBytecode() throws Exception {
        Set<String> hands = invokedMethods("com/marrow/mc264/Mc264DetachedCamera.class", "onSubmitHandsHead");
        check(hands.contains("com/marrow/mc264/Mc264Adapter.isBloodstreamNativeActive"),
            "onSubmitHandsHead gates on isBloodstreamNativeActive");
        check(hands.contains("com/marrow/mc264/bloodstream/BloodstreamEngine.heldBlockLightLevel"),
            "onSubmitHandsHead reads heldBlockLightLevel");
        check(hands.contains("com/marrow/mc264/bloodstream/BloodstreamEngine.boostLightCoords"),
            "onSubmitHandsHead calls boostLightCoords");

        Set<String> pose = invokedMethods("com/marrow/mc264/Mc264EntityPose.class", "onExtractRenderState");
        check(pose.contains("com/marrow/mc264/Mc264Adapter.isBloodstreamNativeActive"),
            "onExtractRenderState gates on isBloodstreamNativeActive");
        check(pose.contains("com/marrow/mc264/bloodstream/BloodstreamEngine.heldBlockLightLevel"),
            "onExtractRenderState reads heldBlockLightLevel");
        check(pose.contains("com/marrow/mc264/bloodstream/BloodstreamEngine.boostLightCoords"),
            "onExtractRenderState calls boostLightCoords");
    }

    public static void main(String[] args) throws Exception {
        testBoostLightCoords();
        testHeldLightRelPosAndUbo();
        testHookWiringBytecode();
        System.out.println("BloodstreamHeldLightTest OK (" + checks + " checks)");
    }
}
