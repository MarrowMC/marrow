package com.marrow.mc264;

import com.marrow.hostcore.BszpBundle;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipRunner;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipUniforms;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;

public final class BloodstreamZipPlayerUniformTest {
    private static int checks;

    private BloodstreamZipPlayerUniformTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    private static ByteBuffer write(int typeTag, String... names) {
        List<BszpBundle.UniformField> fields = new ArrayList<>();
        for (int i = 0; i < names.length; i++) {
            fields.add(new BszpBundle.UniformField(names[i], typeTag, false, false, 2, i * 4, 4, 1, 0, null, List.of()));
        }
        BloodstreamZipUniforms u = new BloodstreamZipUniforms();
        int size = names.length * 4;
        ByteBuffer dst = ByteBuffer.allocateDirect(size).order(ByteOrder.LITTLE_ENDIAN);
        u.writeBlock(dst, 0, u.compileBlock(fields, size), new BloodstreamZipUniforms.DrawContext());
        return dst;
    }

    private static void testPlayerValuesReachTheShader() {
        String[] names = {
            "currentPlayerHealth", "maxPlayerHealth",
            "currentPlayerHunger", "maxPlayerHunger",
            "currentPlayerAir", "maxPlayerAir",
            "currentPlayerArmor", "maxPlayerArmor"
        };
        float[] want = { 1.0f, 20.0f, 1.0f, 20.0f, 1.0f, 300.0f, 0.0f, 50.0f };
        ByteBuffer got = write(BszpBundle.TYPE_FLOAT, names);
        for (int i = 0; i < names.length; i++) {
            check(got.getFloat(i * 4) == want[i], names[i] + " is " + got.getFloat(i * 4) + ", expected " + want[i]);
        }
    }

    private static void testCameraFlagsReachTheShader() {
        ByteBuffer got = write(BszpBundle.TYPE_BOOL, "firstPersonCamera", "isSpectator");
        check(got.getInt(0) == 1, "firstPersonCamera is true in first person");
        check(got.getInt(4) == 0, "isSpectator is false for a normal player");
    }

    private static void testDistantTerrainUniformsAndProjection() {
        BloodstreamZipUniforms u = new BloodstreamZipUniforms();
        u.setDistantTerrainClip(0.05f, 8192.0f);
        u.setLodSeamUniforms(new float[] { 10.5f, -4.0f, 22.25f, 1.0f, 24.0f, 12.0f, 0.0f, 0.0f });

        List<BszpBundle.UniformField> fields = List.of(
            new BszpBundle.UniformField("dhNearPlane", BszpBundle.TYPE_FLOAT, false, false, 2, 0, 4, 1, 0, null, List.of()),
            new BszpBundle.UniformField("dhNearClipDistance", BszpBundle.TYPE_FLOAT, false, false, 2, 4, 4, 1, 0, null, List.of()),
            new BszpBundle.UniformField("dhFarPlane", BszpBundle.TYPE_FLOAT, false, false, 2, 8, 4, 1, 0, null, List.of()),
            new BszpBundle.UniformField("dhFarClipDistance", BszpBundle.TYPE_FLOAT, false, false, 2, 12, 4, 1, 0, null, List.of()),
            new BszpBundle.UniformField("dhRenderDistance", BszpBundle.TYPE_INT, false, false, 2, 16, 4, 1, 0, null, List.of()),
            new BszpBundle.UniformField("marrow_LodFogParams", BszpBundle.TYPE_VEC4, false, false, 2, 32, 16, 1, 0, null, List.of()),
            new BszpBundle.UniformField("marrow_LodFogMisc", BszpBundle.TYPE_VEC4, false, false, 2, 48, 16, 1, 0, null, List.of()),
            new BszpBundle.UniformField("marrow_LodSeamOriginRel", BszpBundle.TYPE_VEC4, false, false, 2, 64, 16, 1, 0, null, List.of()),
            new BszpBundle.UniformField("marrow_LodSeamParams", BszpBundle.TYPE_VEC4, false, false, 2, 80, 16, 1, 0, null, List.of()),
            new BszpBundle.UniformField("dhProjection", BszpBundle.TYPE_MAT4, false, false, 1, 96, 64, 1, 16, null, List.of()),
            new BszpBundle.UniformField("dhProjectionInverse", BszpBundle.TYPE_MAT4, false, false, 2, 160, 64, 1, 16, null, List.of()),
            new BszpBundle.UniformField("dhPreviousProjection", BszpBundle.TYPE_MAT4, false, false, 2, 224, 64, 1, 16, null, List.of())
        );
        ByteBuffer dst = ByteBuffer.allocateDirect(288).order(ByteOrder.LITTLE_ENDIAN);
        u.writeBlock(dst, 0, u.compileBlock(fields, 288), new BloodstreamZipUniforms.DrawContext());
        check(dst.getFloat(0) == 0.05f && dst.getFloat(4) == 0.05f, "dhNearPlane/dhNearClipDistance");
        check(dst.getFloat(8) == 8192.0f && dst.getFloat(12) == 8192.0f, "dhFarPlane/dhFarClipDistance");
        check(dst.getInt(16) == 8192, "dhRenderDistance int");
        check(dst.getFloat(32) == 128.0f && dst.getFloat(36) == 192.0f, "marrow_LodFogParams");
        check(dst.getFloat(56) == 1.0f && dst.getFloat(60) == 8192.0f, "marrow_LodFogMisc alpha + dhFar");
        check(dst.getFloat(64) == 10.5f && dst.getFloat(68) == -4.0f
            && dst.getFloat(72) == 22.25f && dst.getFloat(76) == 1.0f, "marrow_LodSeamOriginRel");
        check(dst.getFloat(80) == 24.0f && dst.getFloat(84) == 12.0f, "marrow_LodSeamParams");
        check(dst.getFloat(96) == u.gbufferProjection.m00(), "dhProjection m00");
        check(dst.getFloat(160) == u.gbufferProjectionInverse.m00(), "dhProjectionInverse m00");
        check(dst.getFloat(224) == u.gbufferPreviousProjection.m00(), "dhPreviousProjection m00");

        // dhRenderDistance as float + clearLodSeamUniforms.
        u.clearLodSeamUniforms();
        List<BszpBundle.UniformField> f2 = List.of(
            new BszpBundle.UniformField("dhRenderDistance", BszpBundle.TYPE_FLOAT, false, false, 2, 0, 4, 1, 0, null, List.of()),
            new BszpBundle.UniformField("marrow_LodSeamOriginRel", BszpBundle.TYPE_VEC4, false, false, 2, 16, 16, 1, 0, null, List.of())
        );
        ByteBuffer dst2 = ByteBuffer.allocateDirect(32).order(ByteOrder.LITTLE_ENDIAN);
        u.writeBlock(dst2, 0, u.compileBlock(f2, 32), new BloodstreamZipUniforms.DrawContext());
        check(dst2.getFloat(0) == 8192.0f, "dhRenderDistance float");
        check(dst2.getFloat(28) == 0.0f, "clearLodSeamUniforms disables w");

        // Reversed-Z [1..0] -> GL [-1..1] -> forward-Z [0..1] matches z_fwd = 1 - z_rev.
        Matrix4f revZ = new Matrix4f().setPerspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 8192.0f, 0.05f, true);
        Matrix4f glP = new Matrix4f();
        Matrix4f fwdP = new Matrix4f();
        BloodstreamZipUniforms.reverseZToGlProjection(revZ, glP);
        BloodstreamZipUniforms.glToForwardZProjection(glP, fwdP);
        for (float z : new float[] { -0.05f, -10.0f, -500.0f, -8192.0f }) {
            Vector4f pr = revZ.transform(new Vector4f(0.0f, 0.0f, z, 1.0f));
            Vector4f pf = fwdP.transform(new Vector4f(0.0f, 0.0f, z, 1.0f));
            float zr = pr.z / pr.w;
            float zf = pf.z / pf.w;
            check(Math.abs((1.0f - zr) - zf) < 1.0e-5f, "forward-Z round-trip at z=" + z + " (" + zr + " vs " + zf + ")");
        }

        // Shared LodVertex16 layout & seam/UBO helpers.
        var vbs = Mc264LodRenderer.lodVertexBuffers();
        var abs = Mc264LodRenderer.lodAttribBindings();
        check(vbs.size() == 2 && vbs.get(0).stride() == 16 && vbs.get(1).stride() == 32 && vbs.get(1).stepRate() == 1,
            "lodVertexBuffers layout");
        check(abs.size() == 3 && abs.get(0).format() == GpuFormat.RGBA32_UINT
            && abs.get(1).format() == GpuFormat.RGBA32_FLOAT && abs.get(2).format() == GpuFormat.RGBA32_UINT,
            "lodAttribBindings layout");
        try (Mc264LodRenderer lr = new Mc264LodRenderer()) {
            float[] seam8 = new float[8];
            check(!lr.fillSeamUniforms(new Vec3(10.0, 64.0, 20.0), seam8) && seam8[3] == 0.0f, "inactive seam mask");
            lr.seamMaskForTest().setWindowForTest(1L, 0, 1000, -1000, -4, 24, 12);
            // originCx = 1000 - 64 = 936 -> 14976; minSecY = -4 -> -64; originCz = -1064 -> -17024.
            check(lr.fillSeamUniforms(new Vec3(15000.5, 64.0, -17000.25), seam8), "active seam mask");
            check(seam8[0] == 24.5f && seam8[1] == 128.0f && seam8[2] == 23.75f && seam8[3] == 1.0f
                && seam8[4] == 24.0f && seam8[5] == 12.0f, "seam uniform f64 subtraction");
            ByteBuffer ubo = ByteBuffer.allocate(Mc264LodRenderer.FRAME_UBO_BYTES).order(ByteOrder.LITTLE_ENDIAN);
            lr.writeForwardZFrameUbo(ubo, fwdP, null, new Vec3(15000.5, 64.0, -17000.25));
            check(ubo.position() == Mc264LodRenderer.FRAME_UBO_BYTES, "forward-Z UBO size");
            check(ubo.getFloat(0) == fwdP.m00() && ubo.getFloat(128 + 12) == 1.0f, "forward-Z UBO contents");
        }

        // Default blend: dh_terrain opaque (null), dh_water TRANSLUCENT (parsed via BszpBundle.parse).
        BszpBundle dhBundle = BszpBundle.parse(buildMinimalDhBundle());
        BszpBundle.Pass dt = dhBundle.passes().get(0);
        BszpBundle.Pass dw = dhBundle.passes().get(1);
        check(BloodstreamZipRunner.defaultBlendForPass(dt) == null, "dh_terrain default blend is opaque");
        check(BloodstreamZipRunner.defaultBlendForPass(dw) == BlendFunction.TRANSLUCENT, "dh_water default blend is TRANSLUCENT");
    }

    private static void putStr(ByteBuffer b, String s) {
        byte[] raw = s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        b.putInt(raw.length);
        b.put(raw);
    }

    private static byte[] buildMinimalDhBundle() {
        ByteBuffer b = ByteBuffer.allocate(2048).order(ByteOrder.LITTLE_ENDIAN);
        b.putInt(BszpBundle.BSZP_MAGIC);
        b.putInt(BszpBundle.BSZP_VERSION);
        b.putInt(0); // total_bytes patched below
        b.putInt(BszpBundle.FLAG_HAS_DH_TERRAIN | BszpBundle.FLAG_HAS_DH_WATER);
        b.putInt(2); // pass_count
        b.putInt(0); b.putInt(0); b.putInt(0);
        putStr(b, "dh-blend");
        putStr(b, "");
        b.putInt(1024); b.putFloat(128f); b.putFloat(0f); b.putFloat(2f); b.putFloat(0.8f);
        b.putFloat(600f); b.putFloat(200f); b.putFloat(10f); b.putFloat(1f); b.putInt(64);
        for (int i = 0; i < 16; i++) b.putShort((short) BszpBundle.FMT_RGBA8);
        b.putShort((short) 0xFFFF);
        b.putShort((short) 0);
        for (int i = 0; i < 16; i++) { b.putFloat(0f); b.putFloat(0f); b.putFloat(0f); b.putFloat(1f); }
        b.putShort((short) BszpBundle.FMT_RGBA8);
        b.putShort((short) BszpBundle.FMT_RGBA8);
        for (int i = 0; i < 16; i++) { b.put((byte) BszpBundle.SIZE_FULL); b.put((byte) 0); b.put((byte) 0); b.put((byte) 0); b.putInt(0); b.putInt(0); }
        for (String name : new String[] { "dh_terrain", "dh_water" }) {
            putStr(b, name);
            b.put((byte) BszpBundle.KIND_GBUFFER);
            b.put((byte) BszpBundle.VERTEX_MODE_LOD_V16);
            b.put((byte) 1);
            b.put((byte) 0);
            for (int i = 1; i < 8; i++) b.put((byte) -1);
            b.putShort((short) 0);
            b.put((byte) BszpBundle.BLEND_DEFAULT);
            b.putShort((short) 0); b.putShort((short) 0); b.putShort((short) 0); b.putShort((short) 0);
            b.put((byte) BszpBundle.ALPHA_OFF);
            b.putFloat(0f);
            b.putInt(-1); b.putInt(0); b.put((byte) 0);
            b.put((byte) BszpBundle.DRAW_NONE); b.putInt(-1); b.putInt(0); b.put((byte) 0);
            b.putInt(-1); b.putInt(-1); b.putInt(0); b.put((byte) 0);
            b.putInt(0); b.putInt(0); b.putInt(0); b.putInt(0);
            putStr(b, "#version 450\nvoid main() {}\n");
            putStr(b, "#version 450\nvoid main() {}\n");
        }
        int len = b.position();
        b.putInt(8, len);
        byte[] out = new byte[len];
        b.position(0);
        b.get(out);
        return out;
    }

    public static void main(String[] args) {
        testPlayerValuesReachTheShader();
        testCameraFlagsReachTheShader();
        testDistantTerrainUniformsAndProjection();
        System.out.println("[BloodstreamZipPlayerUniformTest] PASS (" + checks + " checks)");
    }
}
