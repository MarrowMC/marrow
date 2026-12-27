#ifndef BS_POSED_GLSL
#define BS_POSED_GLSL

// Shared per-instance posed block-scene vertex inputs and helpers for Bloodstream v2.
// Matches Mc264PosedBlockScene's 104-byte VB0 (stepRate = 1); adds ZERO descriptor bindings.
#ifndef MARROW_POSED
#define MARROW_POSED 1
#endif

layout(location = 3) in vec4 MarrowPoseRow0;
layout(location = 4) in vec4 MarrowPoseRow1;
layout(location = 5) in vec4 MarrowPoseRow2;
layout(location = 6) in uvec4 MarrowPoseLight;
layout(location = 7) in uvec4 MarrowPoseMeta;

uint marrow_posed_scene_id() {
    return MarrowPoseMeta.z;
}

uint marrow_posed_instance_id() {
    return MarrowPoseMeta.w;
}

// Column-major (scale * R) linear part of the pose transform.
mat3 marrow_posed_basis() {
    return transpose(mat3(MarrowPoseRow0.xyz, MarrowPoseRow1.xyz, MarrowPoseRow2.xyz));
}

// Maps a section-local position into camera-relative world space (matches bs.viewProj / shadowViewProj).
vec3 marrow_posed_to_camera(vec3 localPos) {
    return vec3(
        dot(MarrowPoseRow0.xyz, localPos) + MarrowPoseRow0.w,
        dot(MarrowPoseRow1.xyz, localPos) + MarrowPoseRow1.w,
        dot(MarrowPoseRow2.xyz, localPos) + MarrowPoseRow2.w
    );
}

// Unpacks canonical 0xRRGGBBAA tint_rgba into [0, 1].
vec4 marrow_posed_tint() {
    uint t = MarrowPoseMeta.x;
    return vec4(
        float((t >> 24u) & 0xFFu),
        float((t >> 16u) & 0xFFu),
        float((t >> 8u) & 0xFFu),
        float(t & 0xFFu)
    ) * (1.0 / 255.0);
}

// Unpacks one eased (block, sky) corner stored as 0..240 into normalized [0, 1] (matching BsTerrainVertex.light).
vec2 marrowPosedUnpackCorner01(uint packed16) {
    return clamp(vec2(float(packed16 & 0xFFu), float((packed16 >> 8u) & 0xFFu)) * (1.0 / 240.0), vec2(0.0), vec2(1.0));
}

// Trilinearly blends the 2x2x2 CPU-sampled world light cube with baked scene-local light (max block, min sky).
vec2 marrowPosedBlendLight01(vec3 localPos, vec2 bakedLight01) {
    uint lb = MarrowPoseMeta.y;
    vec3 bMin = vec3(float(lb & 31u), float((lb >> 5u) & 31u), float((lb >> 10u) & 31u));
    vec3 bMax = vec3(float((lb >> 15u) & 31u), float((lb >> 20u) & 31u), float((lb >> 25u) & 31u));
    vec3 t = clamp((localPos - bMin) / max(bMax - bMin, vec3(0.001)), vec3(0.0), vec3(1.0));
    vec2 c000 = marrowPosedUnpackCorner01(MarrowPoseLight.x & 0xFFFFu);
    vec2 c100 = marrowPosedUnpackCorner01(MarrowPoseLight.x >> 16u);
    vec2 c010 = marrowPosedUnpackCorner01(MarrowPoseLight.y & 0xFFFFu);
    vec2 c110 = marrowPosedUnpackCorner01(MarrowPoseLight.y >> 16u);
    vec2 c001 = marrowPosedUnpackCorner01(MarrowPoseLight.z & 0xFFFFu);
    vec2 c101 = marrowPosedUnpackCorner01(MarrowPoseLight.z >> 16u);
    vec2 c011 = marrowPosedUnpackCorner01(MarrowPoseLight.w & 0xFFFFu);
    vec2 c111 = marrowPosedUnpackCorner01(MarrowPoseLight.w >> 16u);
    vec2 c00 = mix(c000, c100, t.x);
    vec2 c10 = mix(c010, c110, t.x);
    vec2 c01 = mix(c001, c101, t.x);
    vec2 c11 = mix(c011, c111, t.x);
    vec2 w = mix(mix(c00, c10, t.y), mix(c01, c11, t.y), t.z);
    return vec2(max(bakedLight01.x, w.x), min(bakedLight01.y, w.y));
}

#endif // BS_POSED_GLSL