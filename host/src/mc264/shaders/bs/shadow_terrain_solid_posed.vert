#version 450

// Posed block-scene variant of shadow_terrain_solid.vert (position-only decode, 0 outputs).
#include "bs_common.glsl"
#include "bs_terrain.glsl"

layout(location = 0) in ivec3 ChunkPosition;
layout(location = 1) in float ChunkVisibility;
layout(location = 2) in ivec2 BufferStartOffsets;
#include "bs_posed.glsl"

layout(set = 0, binding = 1) uniform usamplerBuffer u1; // TerrainVertexBuffer (RGBA32_UINT)

layout(push_constant) uniform ShadowPc {
    uint cascadeIdx;
    uint isColorPass;
    float alphaCutoff;
    float pad;
} pc;

void main() {
    vec3 localPos = bsDecodeTerrainPosOnly(u1, BufferStartOffsets, gl_VertexIndex);
    vec3 worldRel = marrow_posed_to_camera(localPos);
    uint c = min(pc.cascadeIdx, 3u);
    gl_Position = bs.shadowViewProj[c] * vec4(worldRel, 1.0);
}