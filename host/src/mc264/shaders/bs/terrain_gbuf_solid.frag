#version 450

// Solid terrain G-buffer fragment shader. No discard, no gl_FragDepth -> full hardware Early-Z.
layout(early_fragment_tests) in;
#define BS_FRAGMENT_STAGE
#include "bs_common.glsl"
#include "bs_terrain.glsl"

layout(set = 0, binding = 3) uniform sampler2D u3; // blockAtlas

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec4 vTintAo;
layout(location = 2) in vec2 vLight;
layout(location = 3) in vec3 vWorldRel;
layout(location = 4) flat in vec3 vGeoNormal;
layout(location = 5) flat in vec4 vTangent;
layout(location = 6) flat in vec4 vUvBounds;
layout(location = 7) flat in vec4 vMatData;

layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

// Periodic value noise and its two slopes. Integer transforms keep the field
// continuous when the camera's low eight block-coordinate bits wrap.
vec3 soilNoise(vec2 p) {
    vec2 f = fract(p);
    vec2 i = mod(floor(p), 256.0);
    vec2 j = mod(i + 1.0, 256.0);
    vec4 h = fract(vec4(i.x, j.x, i.x, j.x) * 0.1031
                 + vec4(i.y, i.y, j.y, j.y) * 0.1733);
    h = fract(h * (h + 23.71) * 19.3);
    vec2 s = f * f * (3.0 - 2.0 * f);
    vec2 row = mix(h.xz, h.yw, s.x);
    vec2 slope = vec2(mix(h.y - h.x, h.w - h.z, s.y), row.y - row.x);
    return vec3(mix(row.x, row.y, s.y), slope * 6.0 * f * (1.0 - f));
}

void canopySoil(float footprint) {
    vec3 world = vWorldRel - bs.camOffset.xyz + vec3(bs.camBlockPos.xyz & ivec3(255));
    vec3 up = vGeoNormal;
    vec3 u = abs(up.x) > 0.5 ? vec3(0, 0, 1) : vec3(1, 0, 0);
    vec3 v = cross(up, u);
    vec2 p = vec2(dot(world, u), dot(world, v));
    float fade = 1.0 - smoothstep(12.0, 30.0, length(vWorldRel));
    float detail = 1.0 - smoothstep(0.005, 0.023, footprint);

    // Sample the sprite's mean pigment once. Preserve biome tint and the
    // distinction between bare soil, wet mud, moss, and living turf.
    vec3 base = textureLod(u3, (vUvBounds.xy + vUvBounds.zw) * 0.5, 4.0).rgb * vTintAo.rgb;
    float turf = smoothstep(0.015, 0.12, base.g - base.b) * smoothstep(-0.035, 0.06, base.g - base.r);
    float moss = soilNoise(mat2(2, 1, -1, 2) * p).x;
    vec3 tuft = soilNoise(mat2(13, -8, 8, 13) * p + moss * 1.6);
    float fibre = soilNoise(mat2(73, 11, -39, 21) * p + tuft.x * 1.8).x;
    float height = moss * 0.36 + tuft.x * 0.64 + (fibre - 0.5) * detail * 0.68;
    vec3 color = base * (0.54 + height * 0.77);
    color *= mix(vec3(1.0), vec3(1.11, 1.0, 0.76), turf * moss);
    vec2 slope = vec2(13.0 * tuft.y - 8.0 * tuft.z, 8.0 * tuft.y + 13.0 * tuft.z) * 0.019;

    if (up.y > 0.5 && turf > 0.1 && detail > 0.0) {
        // Scattered curled leaves in the gaps between moss hummocks.
        vec2 cell = mat2(6, 3, -3, 6) * p;
        vec3 seed = canopyHash(vec3(mod(floor(cell), 256.0), 31.0));
        vec2 q = fract(cell) - 0.5 + (seed.xy - 0.5) * 0.37;
        vec2 axis = safeNormalize2(seed.yz - 0.5, vec2(1, 0));
        float along = dot(q, axis) * (3.4 + seed.x * 2.0);
        float across = dot(q, vec2(-axis.y, axis.x)) + 0.035 * along * along;
        float margin = 0.115 * (1.0 - along * along) - abs(across);
        float coverage = smoothstep(-0.035, 0.02, margin) * smoothstep(0.38, 0.57, seed.z - 0.3 * moss);
        vec3 litter = mix(vec3(0.33, 0.19, 0.09), vec3(0.64, 0.46, 0.21), seed.x);
        color = mix(color, litter * (0.90 + across * 1.5 + fibre * 0.18), coverage * turf * detail);
    }
    vec3 normal = normalize(up - u * slope.x - v * slope.y);
    outGbuf0.rgb = mix(outGbuf0.rgb, bsSaturate3(color), fade);
    outGbuf1.xy = octEncode(normalize(mix(octDecode(outGbuf1.xy), normal, fade)));
    outGbuf1.z = mix(outGbuf1.z, vMatData.y, fade);
}

void main() {
    vec2 px = (bs.atlasInfo.x > 0.5 && bs.atlasInfo.y > 0.5)
        ? bs.atlasInfo.zw
        : (1.0 / max(vec2(textureSize(u3, 0)), vec2(1.0)));
    vec4 tex = bsSampleAtlasCrisp(u3, vUv, px);
    bsEncodeTerrainGbuf(
        u3, tex, vUv, px, vTintAo, vLight, vWorldRel,
        vGeoNormal, vTangent, vUvBounds, vMatData,
        false, true,
        outGbuf0, outGbuf1, outGbuf2, outGbuf3
    );
    if (spStyleMode() == STYLE_CANOPY) {
        float footprint = max(length(dFdx(vWorldRel)), length(dFdy(vWorldRel)));
        if (vMatData.x == float(MAT_DIRT_GRASS) && dot(vWorldRel, vWorldRel) < 900.0) {
            canopySoil(footprint);
        }
    }
}
