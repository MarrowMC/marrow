#version 450
#include "bs_canopy.glsl"

// Alpha-tested cutout terrain shadow fragment shader (paired with shadow_terrain.vert).
layout(set = 0, binding = 3) uniform sampler2D u3; // blockAtlas

layout(location = 0) in vec2 vUv;
layout(location = 1) in vec3 vTint;
layout(location = 2) flat in uint vMatId;
layout(location = 3) in vec3 vCanopy;

void main() {
    float alpha = texture(u3, vUv).a;
    if (vCanopy.z > 0.0) {
        alpha = canopyCoverage(vCanopy, canopyLeaves(vCanopy.xy), alpha);
    }
    if (alpha < 0.5) {
        discard;
    }
}
