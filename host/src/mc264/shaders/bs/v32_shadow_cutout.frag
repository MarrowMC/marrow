#version 450

// Bloodstream v2 Pass 0 alpha-cutout shadow fragment shader for Vertex32 casters (albedo.a < 0.1).
layout(set = 0, binding = 1) uniform sampler2D u1;

layout(location = 0) in vec2 vUv;
layout(location = 1) in float vAlpha;

void main() {
    if (texture(u1, vUv).a * vAlpha < 0.1) {
        discard;
    }
}
