#version 450

// Vertex-less snow billboards for sunny snowfall. Each vanilla snow column owns two flakes that fall
// through a world-anchored 20 m loop, clipped to the column's roof/ground height.
#include "bs_common.glsl"
#include "bs_atmosphere.glsl"

layout(set = 0, binding = 1, std140) uniform SnowColumns {
    vec4 columns[1024]; // (x, bottomY, z, topY) relative to camBlockPos
} snow;

layout(location = 0) out vec2 vCell;
layout(location = 1) flat out vec3 vColor;

const float LOOP_M = 20.0;

float hash13(vec3 p) {
    p = fract(p * 0.1031);
    p += dot(p, p.zyx + 31.32);
    return fract((p.x + p.y) * p.z);
}

void main() {
    int flake = gl_VertexIndex / 6;
    int corner = gl_VertexIndex % 6;
    vec4 column = snow.columns[flake / 2];
    vec2 worldCol = mod(column.xz + vec2(bs.camBlockPos.xz), 1024.0);
    vec3 seed = vec3(worldCol, float(flake % 2));

    float speed = mix(0.7, 1.3, hash13(seed + 7.0));
    float phase = hash13(seed + 19.0) * 6.2832;
    float camY = float(bs.camBlockPos.y);
    float fall = hash13(seed + 3.0) * LOOP_M - bsTime() * speed;
    vec3 rel;
    rel.x = column.x + hash13(seed + 11.0) + 0.3 * sin(bsTime() * 0.9 + phase);
    rel.y = mod(fall - camY + LOOP_M * 0.5, LOOP_M) - LOOP_M * 0.5;
    rel.z = column.z + hash13(seed + 13.0) + 0.3 * cos(bsTime() * 0.7 + phase);

    vec2 quad = vec2((corner == 1 || corner == 2 || corner == 4) ? 1.0 : -1.0,
                     (corner == 2 || corner == 4 || corner == 5) ? 1.0 : -1.0);
    vec4 clip = bs.viewProj * vec4(rel + bs.camOffset.xyz, 1.0);
    bool visible = rel.y > column.y && rel.y < column.w && clip.w > 0.4;
    float radius = mix(0.014, 0.026, hash13(seed + 23.0));
    vec2 halfNdc = max(radius * vec2(bs.projMat[0][0], abs(bs.projMat[1][1])), 1.5 * bs.viewport.zw * clip.w);
    clip.xy += quad * halfNdc;
    gl_Position = visible ? clip : vec4(0.0, 0.0, -1.0, 1.0);

    vec3 lightDir;
    vec3 light = bsEvalActiveLightIrradiance(lightDir);
    vCell = quad * 2.5;
    vColor = light * 0.16 + bsLuma(light) * vec3(0.05, 0.06, 0.08) + 0.01;
}
