#version 450

// Bloodstream v2 Pass 0 (shadow cascade atlas) vertex shader for opt-in opaque/cutout Vertex32
// shadow casters (MESH_FLAG_CAST_SHADOW). Uses bs.shadowViewProj[cascadeIdx] (binding 0, BsFrame)
// and 4-bone linear-blend skinning (binding 2, BonesUbo). Compiled without V32_CUTOUT (0 outputs,
// paired with shadow_solid.frag) and with -DV32_CUTOUT (paired with v32_shadow_cutout.frag).
#include "bs_common.glsl"

// Slot 0 (per-vertex, stride 32 B, mesh.Vertex32):
layout(location = 0) in vec3 inPos;
layout(location = 1) in vec4 inOctNormTan;
layout(location = 2) in vec2 inUv;
layout(location = 3) in uvec4 inJoints;
layout(location = 4) in vec4 inWeights;

// Slot 1 (per-instance, stride 112 B, stepRate = 1):
layout(location = 5) in vec4 inModel0;
layout(location = 6) in vec4 inModel1;
layout(location = 7) in vec4 inModel2;
layout(location = 8) in vec4 inModel3;
layout(location = 9) in vec4 inTint;
layout(location = 10) in vec4 inUvRect;
layout(location = 11) in uvec4 inFlagsPad; // x = MESH_FLAG_*, z = bone_base

layout(set = 0, binding = 2, std140) uniform BonesUbo {
    vec4 rows[768];
} u2;

layout(push_constant) uniform ShadowPc {
    uint cascadeIdx;
    uint isColorPass;
    float alphaCutoff;
    float pad;
} pc;

#ifdef V32_CUTOUT
layout(location = 0) out vec2 vUv;
layout(location = 1) out float vAlpha;
#endif

void main() {
    vec3 sp = inPos;
    // MESH_FLAG_SKINNED = 1 << 0 (1).
    if ((inFlagsPad.x & 1u) != 0u) {
        uvec4 ji = ((inJoints + inFlagsPad.z) & 255u) * 3u;
        vec4 sr0 = u2.rows[ji.x] * inWeights.x + u2.rows[ji.y] * inWeights.y
                 + u2.rows[ji.z] * inWeights.z + u2.rows[ji.w] * inWeights.w;
        vec4 sr1 = u2.rows[ji.x + 1u] * inWeights.x + u2.rows[ji.y + 1u] * inWeights.y
                 + u2.rows[ji.z + 1u] * inWeights.z + u2.rows[ji.w + 1u] * inWeights.w;
        vec4 sr2 = u2.rows[ji.x + 2u] * inWeights.x + u2.rows[ji.y + 2u] * inWeights.y
                 + u2.rows[ji.z + 2u] * inWeights.z + u2.rows[ji.w + 2u] * inWeights.w;
        vec4 lp = vec4(inPos, 1.0);
        sp = vec3(dot(sr0, lp), dot(sr1, lp), dot(sr2, lp));
    }
    mat4 model = mat4(inModel0, inModel1, inModel2, inModel3);
    vec4 worldRel = model * vec4(sp, 1.0);
    uint c = min(pc.cascadeIdx, 3u);
    gl_Position = bs.shadowViewProj[c] * worldRel;
#ifdef V32_CUTOUT
    vUv = mix(inUvRect.xy, inUvRect.zw, inUv);
    vAlpha = inTint.a;
#endif
}
