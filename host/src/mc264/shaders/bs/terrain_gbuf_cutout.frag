#version 450

// Cutout terrain G-buffer fragment shader (alpha test < 0.5, two-sided foliage normals).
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
layout(location = 8) in vec3 vCanopy;

layout(location = 0) out vec4 outGbuf0;
layout(location = 1) out vec4 outGbuf1;
layout(location = 2) out vec4 outGbuf2;
layout(location = 3) out vec4 outGbuf3;

// Curl the litter in place. The atlas quads still control the extent of each patch.
vec4 fallenLeaves() {
    vec2 world = vWorldRel.xz - bs.camOffset.xz + vec2(bs.camBlockPos.xz & ivec2(255));
    vec2 p = mat2(7, 4, -4, 7) * world;
    vec3 seed = canopyHash(vec3(mod(floor(p), 256.0), 57.0));
    vec2 q = fract(p) - 0.5 + (seed.xy - 0.5) * 0.54;
    vec2 axis = safeNormalize2(seed.yz - 0.5, vec2(1.0, 0.0));
    float along = dot(q, axis) * (2.55 + seed.x);
    float across = dot(q, vec2(-axis.y, axis.x)) + 0.04 * along * along;
    float margin = (0.13 + 0.09 * seed.y) * (1.0 - along * along) - abs(across);
    float vein = 1.0 - smoothstep(0.0, 0.022, abs(across));
    vec3 pigment = mix(vec3(0.30, 0.17, 0.09), vec3(0.64, 0.46, 0.23), seed.z);
    return vec4(pigment * (0.93 + 1.2 * across + 0.17 * vein),
                step(0.0, margin) * step(0.36, seed.x));
}

void main() {
    vec2 px = (bs.atlasInfo.x > 0.5 && bs.atlasInfo.y > 0.5)
        ? bs.atlasInfo.zw
        : (1.0 / max(vec2(textureSize(u3, 0)), vec2(1.0)));
    vec4 tex = bsSampleAtlasCrisp(u3, vUv, px);
    vec3 blade = vec3(0.0);
    if (vCanopy.z > 0.0) {
        blade = canopyLeaves(vCanopy.xy);
        tex.a = canopyCoverage(vCanopy, blade, tex.a);
        float rib = 1.0 - smoothstep(0.006, 0.025, abs(blade.y));
        float pigment = 0.47 + blade.z * 0.35 + rib * 0.08 - abs(blade.y) * 0.21;
        vec3 leaf = pigment * mix(vec3(0.80, 0.94, 1.12), vec3(1.18, 0.99, 0.73), blade.z);
        tex.rgb = mix(tex.rgb, leaf, vCanopy.z);
    } else if (spStyleMode() == STYLE_CANOPY && vMatData.x == float(MAT_DIRT_GRASS)
            && vMatData.w > 0.9 && dot(vWorldRel, vWorldRel) < 324.0) {
        tex = mix(fallenLeaves(), tex, smoothstep(10.0, 18.0, length(vWorldRel)));
    }
    if (tex.a < 0.5) {
        discard;
    }
    // Short plants include flowers. Keep their original cutouts and restrict
    // the blade detail to green biome-tinted sprites.
    if (spStyleMode() == STYLE_CANOPY && vMatData.x == float(MAT_PLANT_SHORT)
            && vTintAo.g > max(vTintAo.r, vTintAo.b) && dot(vWorldRel, vWorldRel) < 144.0) {
        vec2 uv = clamp((vUv - vUvBounds.xy) / max(vUvBounds.zw - vUvBounds.xy, px), 0.0, 1.0);
        float h = 1.0 - uv.y;
        float x = (uv.x - 0.5) * (38.0 - 11.0 * h * h) + 0.8 * h;
        vec3 seed = canopyHash(vec3(floor(x), 19.0, 2.0));
        float fold = fract(x) - 0.5;
        float value = (0.38 + seed.z * 0.35 + h * 0.34) * (1.0 - abs(fold) * 0.58);
        vec3 grass = value * mix(vec3(0.79, 0.94, 0.85), vec3(1.12, 1.02, 0.63), seed.x);
        tex.rgb = mix(grass, tex.rgb, smoothstep(5.0, 12.0, length(vWorldRel)));
    }
    bsEncodeTerrainGbuf(
        u3, tex, vUv, px, vTintAo, vLight, vWorldRel,
        vGeoNormal, vTangent, vUvBounds, vMatData,
        true, gl_FrontFacing,
        outGbuf0, outGbuf1, outGbuf2, outGbuf3
    );
    if (vCanopy.z > 0.0) {
        vec3 n = octDecode(outGbuf1.xy);
        vec3 bend = vTangent.xyz * (blade.z - 0.5)
                  + cross(vGeoNormal, vTangent.xyz) * clamp(blade.y * 3.0, -0.5, 0.5);
        outGbuf1.xy = octEncode(safeNormalize(n + vCanopy.z * bend, n));
    }
}
