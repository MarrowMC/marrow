#version 450

// Posed block-scene variant of shadow_terrain.vert (cutout and colored translucent shadows).
#include "bs_common.glsl"
#include "bs_terrain.glsl"

layout(location = 0) in ivec3 ChunkPosition;
layout(location = 1) in float ChunkVisibility;
layout(location = 2) in ivec2 BufferStartOffsets;
#include "bs_posed.glsl"

layout(set = 0, binding = 1) uniform usamplerBuffer u1; // TerrainVertexBuffer (RGBA32_UINT)
layout(set = 0, binding = 2) uniform sampler2D u2;      // matLut (nearest, clamp)

layout(push_constant) uniform ShadowPc {
    uint cascadeIdx;
    uint isColorPass;
    float alphaCutoff;
    float pad;
} pc;

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec3 vTint;
layout(location = 2) flat out uint vMatId;
layout(location = 3) out vec3 vCanopy;

void main() {
    BsTerrainVertex tv = bsDecodeTerrainFull(u1, BufferStartOffsets, gl_VertexIndex);
    vec4 ml = textureLod(u2, clamp(tv.midUv, vec2(0.0), vec2(1.0)), 0.0);
    uint matId = uint(clamp(floor(ml.r * 255.0 + 0.5), 0.0, 255.0));

    vec3 worldRel0 = marrow_posed_to_camera(tv.localPos);
    vec3 wave = bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel0));
    vec3 worldRel = marrow_posed_to_camera(tv.localPos + wave);

    if (pc.isColorPass == 1u) {
        gl_Position = bs.colorShadowViewProj * vec4(worldRel, 1.0);
    } else {
        uint c = min(pc.cascadeIdx, 3u);
        gl_Position = bs.shadowViewProj[c] * vec4(worldRel, 1.0);
    }

    vUv = tv.uv;
    vCanopy = bsCanopyCoord(matId, ChunkPosition, tv, length(worldRel));
    vTint = tv.tint * marrow_posed_tint().rgb;
    vMatId = matId;
}
