#version 450

// Bloodstream v2 Pass 1 (4-MRT G-buffer + opaqueDepth) fragment shader for Vertex32 instances.
// Compiled twice: default (opaque, early_fragment_tests, zero discard) and -DV32_CUTOUT (albedo.a < 0.1).
#ifndef V32_CUTOUT
layout(early_fragment_tests) in;
#endif
#define BS_NO_FRAME_UBO
#include "bs_common.glsl"

layout(set = 0, binding = 1) uniform sampler2D u1;

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec3 vNormal;
layout(location = 2) in vec4 vTint;
layout(location = 3) flat in uint vFlags;
layout(location = 4) flat in vec4 vLightMat; // (blk, sky, emissive, ao)

layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

void main() {
    vec4 albedo = texture(u1, vUv) * vTint;
#ifdef V32_CUTOUT
    if (albedo.a < 0.1) {
        discard;
    }
#endif
    vec3 n = safeNormalize(vNormal, vec3(0.0, 1.0, 0.0));
    if (!gl_FrontFacing) {
        n = -n;
    }
    // MESH_FLAG_UNSHADED = 1 << 4 (16): emit as full-bright emissive entity surface.
    if ((vFlags & 16u) != 0u) {
        outGbuf0 = vec4(bsSaturate3(albedo.rgb), 1.0);
        outGbuf1 = vec4(octEncode(n), 0.35, LAYER_ENTITY);
        outGbuf2 = vec4(max(vLightMat.x, 0.8), max(vLightMat.y, 0.8), 0.0, max(vLightMat.z, 0.95));
        outGbuf3 = vec4(float(MAT_EMISSIVE_ENTITY) * (1.0 / 255.0), 0.0, 0.0, 6.0 / 7.0);
        return;
    }
    // Neutral diffuse material matching block_gbuf.frag.
    uint matId = vLightMat.z > 0.01 ? MAT_EMISSIVE_ENTITY : MAT_ENTITY;
    outGbuf0 = vec4(bsSaturate3(albedo.rgb), clamp(vLightMat.w, 0.0, 1.0));
    outGbuf1 = vec4(octEncode(n), 0.72, LAYER_ENTITY);
    outGbuf2 = vec4(clamp(vLightMat.xy, vec2(0.0), vec2(1.0)), 0.0, clamp(vLightMat.z, 0.0, 1.0));
    outGbuf3 = vec4(float(matId) * (1.0 / 255.0), 0.0, 0.25, encodeFlatFace(n));
}
