#version 450

// Posed block-scene variant of terrain_gbuf.vert (104 B/instance VB0, zero extra bindings).
#include "bs_common.glsl"
#include "bs_terrain.glsl"

layout(location = 0) in ivec3 ChunkPosition;
layout(location = 1) in float ChunkVisibility;
layout(location = 2) in ivec2 BufferStartOffsets;
#include "bs_posed.glsl"

layout(set = 0, binding = 1) uniform usamplerBuffer u1; // TerrainVertexBuffer (RGBA32_UINT)
layout(set = 0, binding = 2) uniform sampler2D u2;      // matLut (nearest, clamp)

layout(location = 0) out vec2 vUv;
layout(location = 1) out vec4 vTintAo;
layout(location = 2) out vec2 vLight;
layout(location = 3) out vec3 vWorldRel;
layout(location = 4) flat out vec3 vGeoNormal;
layout(location = 5) flat out vec4 vTangent;
layout(location = 6) flat out vec4 vUvBounds;
layout(location = 7) flat out vec4 vMatData;
layout(location = 8) out vec3 vCanopy;

void main() {
    BsTerrainVertex tv = bsDecodeTerrainFull(u1, BufferStartOffsets, gl_VertexIndex);
    tv.light = marrowPosedBlendLight01(tv.localPos, tv.light);
    vec4 ml = textureLod(u2, clamp(tv.midUv, vec2(0.0), vec2(1.0)), 0.0);
    uint matId = uint(clamp(floor(ml.r * 255.0 + 0.5), 0.0, 255.0));

    // Unbake vanilla CardinalLighting using the unrotated scene-local normal.
    float vanillaAo = bsUnbakeCardinalAo(tv.brightness, tv.geoNormal, matId);

    vec3 worldRel0 = marrow_posed_to_camera(tv.localPos);
    vec3 wave = bsEvalTerrainWave(matId, ChunkPosition, tv.blockBase, tv.bakedPos, tv.geoNormal, length(worldRel0));
    vec3 worldRel = marrow_posed_to_camera(tv.localPos + wave);
    mat3 basis = marrow_posed_basis();

    gl_Position = bs.viewProj * vec4(worldRel, 1.0);
    vUv = tv.uv;
    vCanopy = bsCanopyCoord(matId, ChunkPosition, tv, length(worldRel));
    vTintAo = vec4(tv.tint * marrow_posed_tint().rgb, vanillaAo);
    vLight = tv.light;
    vWorldRel = worldRel;
    vGeoNormal = safeNormalize(basis * tv.geoNormal, vec3(0.0, 1.0, 0.0));
    vTangent = vec4(safeNormalize(basis * tv.tangent.xyz, vec3(1.0, 0.0, 0.0)), tv.tangent.w);
    vUvBounds = vec4(tv.uvMin, tv.uvMax);
    vMatData = vec4(float(matId), ml.g, ml.b, ml.a);
}
