#version 450

// Bloodstream v2 Pass 1 (4-MRT G-buffer + opaqueDepth) vertex shader for opt-in opaque/cutout
// Vertex32 instances (MESH_FLAG_PRE_TRANSLUCENT). Uses TAA-jittered bs.viewProj (binding 0,
// BsFrame 1792 B), 4-bone linear-blend skinning (binding 2, BonesUbo), and the singularity-safe
// cofactor inverse-transpose normal transform shared with v32.vert.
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
layout(location = 11) in uvec4 inFlagsPad; // x = MESH_FLAG_*, y = packed light_mat[0..3] (blk, sky, em, ao), z = bone_base

layout(set = 0, binding = 2, std140) uniform BonesUbo {
    vec4 rows[768];
} u2;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec3 vNormal;
layout(location = 2) out vec4 vTint;
layout(location = 3) flat out uint vFlags;
layout(location = 4) flat out vec4 vLightMat; // (blk 0..1, sky 0..1, emissive 0..1, ao 0..1)

vec3 v32OctDecode(vec2 e) {
    vec3 v = vec3(e.xy, 1.0 - abs(e.x) - abs(e.y));
    if (v.z < 0.0) {
        vec2 s = vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
        v.xy = (1.0 - abs(v.yx)) * s;
    }
    return safeNormalize(v, vec3(0.0, 1.0, 0.0));
}

vec3 v32TransformNormal(vec3 c0, vec3 c1, vec3 c2, vec3 n, vec3 fallback) {
    vec3 k0 = cross(c1, c2);
    vec3 k1 = cross(c2, c0);
    vec3 k2 = cross(c0, c1);
    float det = dot(c0, k0);
    vec3 tn = k0 * n.x + k1 * n.y + k2 * n.z;
    if (det < 0.0) {
        tn = -tn;
    }
    float lenSq = dot(tn, tn);
    return lenSq > 1.0e-20 ? tn * inversesqrt(lenSq) : fallback;
}

void main() {
    vec3 ln = v32OctDecode(inOctNormTan.xy);
    vec3 sp = inPos;
    vec3 sn = ln;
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
        sn = v32TransformNormal(
            vec3(sr0.x, sr1.x, sr2.x),
            vec3(sr0.y, sr1.y, sr2.y),
            vec3(sr0.z, sr1.z, sr2.z),
            ln, ln);
    }
    mat4 model = mat4(inModel0, inModel1, inModel2, inModel3);
    vec4 worldRel = model * vec4(sp, 1.0);
    gl_Position = bs.viewProj * worldRel;
    vNormal = v32TransformNormal(inModel0.xyz, inModel1.xyz, inModel2.xyz, sn, sn);
    vUv = mix(inUvRect.xy, inUvRect.zw, inUv);
    vTint = inTint;
    vFlags = inFlagsPad.x;
    // MESH_FLAG_WORLD_LIT = 1 << 7 (128): unpack light_mat[0..3] (blk, sky, emissive Q3.5, ao).
    if ((inFlagsPad.x & 128u) != 0u) {
        uint lm = inFlagsPad.y;
        float blk = clamp(float(lm & 255u) / 240.0, 0.0, 1.0);
        float sky = clamp(float((lm >> 8u) & 255u) / 240.0, 0.0, 1.0);
        float em = clamp(float((lm >> 16u) & 255u) / 32.0, 0.0, 1.0);
        float ao = clamp(float((lm >> 24u) & 255u) / 255.0, 0.0, 1.0);
        vLightMat = vec4(blk, sky, em, ao);
    } else {
        vLightMat = vec4(0.0, 1.0, 0.0, 1.0);
    }
}
