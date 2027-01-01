#version 450

// Round 5x5-texel snowflake. Writes depth so the bokeh pass can blur flakes by distance.
layout(location = 0) in vec2 vCell;
layout(location = 1) flat in vec3 vColor;
layout(location = 0) out vec4 outHdr;

void main() {
    vec2 texel = floor(vCell + 0.5);
    if (dot(texel, texel) > 5.0) discard;
    outHdr = vec4(vColor, 1.0);
}
