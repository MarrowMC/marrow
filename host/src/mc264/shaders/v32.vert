#version 450
// Slot 0 (per-vertex, stride 32 B, mesh.Vertex32):
layout(location = 0) in vec3 inPos;
layout(location = 1) in vec4 inOctNormTan;
layout(location = 2) in vec2 inUv;
layout(location = 3) in uvec4 inJoints;
layout(location = 4) in vec4 inWeights;

// Slot 1 (per-instance, stride 112 B, stepRate = 1, packed by mrhi_pack_instance_push):
layout(location = 5) in vec4 inModel0;     // model column 0 (billboard basis applied on CPU when flagged)
layout(location = 6) in vec4 inModel1;     // model column 1
layout(location = 7) in vec4 inModel2;     // model column 2
layout(location = 8) in vec4 inModel3;     // model column 3 (camera-relative translation, f64-subtracted on CPU)
layout(location = 9) in vec4 inTint;       // unpacked RGBA8 instance tint
layout(location = 10) in vec4 inUvRect;    // normalized [u0, v0, u1, v1] atlas sub-rectangle
layout(location = 11) in uvec4 inFlagsPad; // x = effective MESH_FLAG_* bitmask, y = packed light_mat[0..3] (blk, sky, em, ao), z = bone_base

layout(set = 0, binding = 0, std140) uniform FrameUbo {
    mat4 viewProj;
    vec4 camPosFov;
    vec4 viewportTimePt;
    vec4 camRotRd;
    vec4 pad; // x = skyDarken (1 - skyFactor), y = ambientFloor, z = nightVision, w = brightness (0 = default)
} u0;

// 256 row-major 3x4 bone matrices (3 vec4 rows per bone = 768 vec4 = 12,288 B).
// Initialized to identity; applied only when MESH_FLAG_SKINNED (bit 0) is set on
// the instance so rigid and skinned Vertex32 meshes share one canonical pipeline.
layout(set = 0, binding = 2, std140) uniform BonesUbo {
    vec4 rows[768];
} u2;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec3 vNormal;
layout(location = 2) out vec4 vTint;
layout(location = 3) out vec3 vWorldRel;
layout(location = 4) flat out uint vFlags;
layout(location = 5) flat out vec4 vWorldLight; // rgb = world light * ao, a = Q3.5 emissive boost

vec3 octDecode(vec2 e) {
    vec3 v = vec3(e.xy, 1.0 - abs(e.x) - abs(e.y));
    if (v.z < 0.0) {
        vec2 s = vec2(v.x >= 0.0 ? 1.0 : -1.0, v.y >= 0.0 ? 1.0 : -1.0);
        v.xy = (1.0 - abs(v.yx)) * s;
    }
    return normalize(v);
}

// Singularity-safe inverse-transpose normal transform for column-major upper-3x3 [c0, c1, c2].
// Uses the cofactor matrix (det(M) * transpose(inverse(M))), flips sign when det(M) < 0 so mirrored
// transforms match transpose(inverse(M)), and falls back without NaN on degenerate/zero-scale inputs.
vec3 transformNormal(vec3 c0, vec3 c1, vec3 c2, vec3 n, vec3 fallback) {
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

float mcLightCurve(float level) {
    return level / (4.0 - 3.0 * level);
}

vec4 evalWorldLight(uint packedLm, vec4 env) {
    float blk = clamp(float(packedLm & 255u) / 240.0, 0.0, 1.0);
    float sky = clamp(float((packedLm >> 8u) & 255u) / 240.0, 0.0, 1.0);
    float em = float((packedLm >> 16u) & 255u) / 32.0;
    float ao = float((packedLm >> 24u) & 255u) / 255.0;
    float skyFactor = 1.0 - clamp(env.x, 0.0, 1.0);
    float ambient = max(0.05, clamp(env.y, 0.0, 1.0));
    float nightVis = clamp(env.z, 0.0, 1.0);
    float brightness = clamp(env.w, 0.0, 1.0);
    float blkB = mcLightCurve(blk);
    float skyB = mcLightCurve(sky) * skyFactor;
    float para = (2.0 * blk - 1.0) * (2.0 * blk - 1.0);
    vec3 blkCol = mix(vec3(1.0, 0.82, 0.62), vec3(1.0), 0.9 * para);
    vec3 col = vec3(max(ambient, nightVis)) + vec3(0.95, 0.97, 1.0) * skyB + blkCol * blkB;
    col = clamp(col, 0.0, 1.0);
    float maxC = max(max(col.r, col.g), col.b);
    if (maxC > 1.0e-4 && brightness > 0.0) {
        float inv = 1.0 - maxC;
        float scaled = 1.0 - inv * inv * inv * inv;
        col = mix(col, col * (scaled / maxC), brightness);
    }
    return vec4(col * ao, em);
}

void main() {
    vec3 ln = octDecode(inOctNormTan.xy);
    vec3 sp = inPos;
    vec3 sn = ln;
    // MESH_FLAG_SKINNED = 1 << 0 (1): apply 4-bone linear-blend skinning only when flagged.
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
        // BonesUbo stores row-major 3x4 matrices; transpose upper-3x3 rows into columns for cofactor.
        sn = transformNormal(
            vec3(sr0.x, sr1.x, sr2.x),
            vec3(sr0.y, sr1.y, sr2.y),
            vec3(sr0.z, sr1.z, sr2.z),
            ln, ln);
    }
    mat4 model = mat4(inModel0, inModel1, inModel2, inModel3);
    vec4 worldRel = model * vec4(sp, 1.0);
    gl_Position = u0.viewProj * worldRel;
    vWorldRel = worldRel.xyz;
    vNormal = transformNormal(inModel0.xyz, inModel1.xyz, inModel2.xyz, sn, sn);
    vUv = mix(inUvRect.xy, inUvRect.zw, inUv);
    vTint = inTint;
    vFlags = inFlagsPad.x;
    // MESH_FLAG_WORLD_LIT = 1 << 7 (128): modulate by instance light_mat[0..3] and FrameUbo sky/ambient.
    vWorldLight = ((inFlagsPad.x & 128u) != 0u) ? evalWorldLight(inFlagsPad.y, u0.pad) : vec4(1.0, 1.0, 1.0, 0.0);
}
