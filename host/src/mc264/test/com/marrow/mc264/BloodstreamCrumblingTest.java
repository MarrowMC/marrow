package com.marrow.mc264;

import com.marrow.hostcore.BszpBundle;
import com.marrow.mc264.bloodstream.BloodstreamPipelines;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipRunner;
import com.marrow.mc264.bloodstream.zip.BloodstreamZipUniforms;
import com.mojang.renderpearl.api.pipeline.BlendFactor;
import com.mojang.renderpearl.api.pipeline.BlendFunction;
import com.mojang.renderpearl.api.pipeline.CompareOp;
import com.mojang.renderpearl.api.pipeline.DepthStencilState;

/** Unit tests for Bloodstream block-breaking ({@code crumbling} / {@code gbuffers_damagedblock}) routing (#4178). */
public final class BloodstreamCrumblingTest {
    private static int checks;

    private BloodstreamCrumblingTest() {}

    private static void check(boolean cond, String msg) {
        checks++;
        if (!cond) {
            throw new AssertionError("FAIL: " + msg);
        }
    }

    public static void main(String[] args) {
        // 1. Crumbling key detection, G-buffer discard, crumbling-pass routing, and shadow exclusion.
        String crumbKey = "pipeline/crumbling|core/rendertype_crumbling";
        String solidKey = "pipeline/entity_solid|core/entity";
        check(BloodstreamPipelines.isCrumblingKey(crumbKey), "crumbling key detected");
        check(BloodstreamPipelines.isCrumblingKey("crumbling|"), "crumbling location-only detected");
        check(!BloodstreamPipelines.isCrumblingKey(null), "null key is not crumbling");
        check(!BloodstreamPipelines.isCrumblingKey(solidKey), "entity_solid is not crumbling");

        check(BloodstreamPipelines.shouldDiscardInGbuffer(crumbKey, false, true),
            "crumbling stays discarded in 4-MRT G-buffer (no independentBlend required)");
        check(BloodstreamPipelines.shouldDiscardInGbuffer("pipeline/entity_shadow|core/entity", true, true),
            "entity_shadow stays discarded in G-buffer");
        check(BloodstreamPipelines.shouldDiscardInGbuffer("pipeline/translucent|core/terrain", false, true),
            "other blended pipelines stay discarded in G-buffer");
        check(!BloodstreamPipelines.shouldDiscardInGbuffer(solidKey, false, false),
            "opaque entity_solid stays kept in G-buffer");

        check(!BloodstreamPipelines.shouldDiscardInCrumblingPass(crumbKey),
            "crumbling passes through in 1-attachment crumbling replay pass");
        check(BloodstreamPipelines.shouldDiscardInCrumblingPass(solidKey),
            "non-crumbling solid pipeline is discarded in crumbling replay pass");
        check(BloodstreamPipelines.shouldDiscardInCrumblingPass("pipeline/entity_cutout|core/entity"),
            "entity_cutout is discarded in crumbling replay pass");
        check(BloodstreamPipelines.shouldDiscardInCrumblingPass(null),
            "null key is discarded in crumbling replay pass");

        check(BloodstreamPipelines.isNonShadowCasterKey(crumbKey), "crumbling must never cast shadows");
        check(!BloodstreamPipelines.isNonShadowCasterKey(solidKey), "opaque entity_solid still casts shadows");

        // 2. Per-frame crumbling latch: idle frame = no replay; mining frame = single replay; resets cleanly.
        try (BloodstreamPipelines bp = new BloodstreamPipelines()) {
            check(!bp.consumeSawCrumbling(), "fresh latch is false (0 replay)");
            bp.resetCrumblingLatch();
            bp.noteGbufferPipelineKey(solidKey);
            check(!bp.consumeSawCrumbling(), "idle frame with only solid draws does not trigger replay");

            bp.resetCrumblingLatch();
            bp.noteGbufferPipelineKey(solidKey);
            bp.noteGbufferPipelineKey(crumbKey);
            bp.noteGbufferPipelineKey(solidKey);
            check(bp.consumeSawCrumbling(), "mining frame latches crumbling replay");
            check(!bp.consumeSawCrumbling(), "consumeSawCrumbling clears latch");

            bp.noteGbufferPipelineKey(crumbKey);
            bp.resetCrumblingLatch();
            check(!bp.consumeSawCrumbling(), "resetCrumblingLatch clears stale latch");
        }

        // 3. External BSZP zip runner: gbuffers_damagedblock blend, stage, fallback, and write count.
        BlendFunction expectedBlend = new BlendFunction(
            BlendFactor.DST_COLOR, BlendFactor.SRC_COLOR, BlendFactor.ONE, BlendFactor.ZERO);
        check(BloodstreamPipelines.BLEND_CRUMBLING.equals(expectedBlend), "BLEND_CRUMBLING matches vanilla 2*src*dst");
        check(expectedBlend.equals(
                BloodstreamZipRunner.defaultBlendForPassName(BszpBundle.KIND_GBUFFER, "gbuffers_damagedblock")),
            "gbuffers_damagedblock defaults to BLEND_CRUMBLING");
        check(BloodstreamZipRunner.defaultBlendForPassName(BszpBundle.KIND_COMPOSITE, "gbuffers_damagedblock") == null,
            "non-gbuffer pass has no default blend");
        check(BloodstreamZipRunner.defaultBlendForPassName(BszpBundle.KIND_GBUFFER, "gbuffers_terrain") == null,
            "gbuffers_terrain stays opaque by default");

        check("dmg".equals(BloodstreamZipRunner.selectCrumblingCandidate(
                "dmg", BszpBundle.VERTEX_MODE_STANDARD, "tex", "basic")),
            "prefers VERTEX_MODE_STANDARD gbuffers_damagedblock");
        check("tex".equals(BloodstreamZipRunner.selectCrumblingCandidate(
                "dmg", BszpBundle.VERTEX_MODE_TERRAIN_PULL_264, "tex", "basic")),
            "skips legacy TERRAIN_PULL_264 gbuffers_damagedblock and falls back to textured");
        check("tex".equals(BloodstreamZipRunner.selectCrumblingCandidate(null, 0, "tex", "basic")),
            "falls back to textured when gbuffers_damagedblock is absent");
        check("basic".equals(BloodstreamZipRunner.selectCrumblingCandidate(null, 0, null, "basic")),
            "falls back to basic when textured is absent");
        check(BloodstreamZipRunner.selectCrumblingCandidate(null, 0, null, null) == null,
            "returns null when no standard fallback exists");

        check(BloodstreamZipRunner.redirectActiveWriteCount(true, true, 3) == 3,
            "dedicated gbuffers_damagedblock keeps all declared drawBuffers");
        check(BloodstreamZipRunner.redirectActiveWriteCount(true, false, 3) == 1,
            "crumbling fallback caps writes to colortex0 so normals/lightmaps are not multiplied");
        check(BloodstreamZipRunner.redirectActiveWriteCount(true, false, 0) == 0,
            "crumbling fallback handles 0 drawBuffers");
        check(BloodstreamZipRunner.redirectActiveWriteCount(false, false, 3) == 3,
            "non-crumbling redirect keeps all declared drawBuffers");

        check(BloodstreamZipRunner.redirectStageForPass("gbuffers_damagedblock", false, false)
                == BloodstreamZipUniforms.STAGE_DESTROY,
            "gbuffers_damagedblock maps to STAGE_DESTROY");
        check(BloodstreamZipRunner.redirectStageForPass("gbuffers_textured_lit", true, false)
                == BloodstreamZipUniforms.STAGE_DESTROY,
            "crumbling fallback maps to STAGE_DESTROY");
        check(BloodstreamZipRunner.redirectStageForPass("gbuffers_textured_lit", false, true)
                == BloodstreamZipUniforms.STAGE_PARTICLES,
            "non-crumbling translucent textured stays STAGE_PARTICLES");

        // 4. Real 26.4.1 RenderPipelines.crumbling(null) contract check (guarded for slim compile-only CP).
        boolean checkedReal = false;
        try {
            com.mojang.blaze3d.pipeline.RenderPipeline rp =
                net.minecraft.client.renderer.pipeline.RenderPipelines.crumbling(null);
            check(rp != null, "RenderPipelines.crumbling(null) non-null");
            check(BloodstreamPipelines.isCrumblingKey(rp.getLocation().getPath()),
                "real crumbling pipeline location matches isCrumblingKey");
            check(rp.getColorTargetStates().size() == 1
                && rp.getColorTargetStates().get(0).blendFunction().isPresent()
                && rp.getColorTargetStates().get(0).blendFunction().get().equals(expectedBlend),
                "real crumbling pipeline blend matches BLEND_CRUMBLING");
            DepthStencilState rds = rp.getDepthStencilState();
            check(rds != null && rds.depthTest() == CompareOp.GREATER_THAN_OR_EQUAL && !rds.writeDepth(),
                "real crumbling pipeline depth state is GREATER_THAN_OR_EQUAL, writeDepth=false");
            checkedReal = true;
        } catch (NoClassDefFoundError | ExceptionInInitializerError ignored) {
            // Slim compile-only classpath may omit transitive runtime classes for RenderPipelines.<clinit>.
        }

        System.out.println("BloodstreamCrumblingTest OK (" + checks + " checks, realPipeline=" + checkedReal + ")");
    }
}