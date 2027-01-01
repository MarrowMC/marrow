#ifndef BS_CANOPY_GLSL
#define BS_CANOPY_GLSL

// The shadow and camera passes evaluate the same two sprays of folded leaves.
// Coordinates are attached to the undeformed face, so the wind moves each spray.
vec3 canopyHash(vec3 p) {
    vec3 h = fract(p * vec3(0.1031, 0.1137, 0.0973));
    h += dot(h, h.yzx + 31.31);
    return fract((h.xxy + h.yzz) * h.zyx);
}

// One bent twig per cell. Evaluate only the nearest leaf on the visible side.
// Return signed coverage, blade position relative to the midrib, and tilt.
vec3 canopyBlade(vec2 p) {
    vec3 seed = canopyHash(vec3(floor(p), 7.0));
    vec2 q = fract(p) - 0.5;
    vec2 axis = normalize(vec2(seed.x - 0.5, 0.21 + 0.4 * seed.y));
    vec2 twig = mat2(axis.y, axis.x, -axis.x, axis.y) * q;
    twig.x += (seed.z - 0.5) * (0.18 - twig.y * twig.y);
    float side = twig.x > 0.0 ? 1.0 : -1.0;
    float lateral = abs(twig.x);
    float row = (twig.y - lateral * (0.34 + 0.32 * seed.y)) * 3.8 + side * 0.21;
    float tilt = fract(floor(row + 0.5) * 0.618 + seed.z + side * 0.13);
    float reach = (0.33 + tilt * 0.15) * (1.0 - smoothstep(0.19, 0.49, twig.y) * 0.73);
    float along = lateral / reach;
    float across = fract(row + 0.5) - 0.5;
    float blade = (1.65 + seed.x * 0.34) * along * (1.0 - along) - abs(across);
    float stem = (0.014 - 0.014 * twig.y - lateral) * 3.8;
    float cover = max(blade, stem);
    // Shorten outer leaf tips and leave openings between sprays.
    cover = min(cover, (0.21 + 0.10 * seed.y - dot(q, q)) * 3.0);
    return vec3(cover, across * 0.68, stem > blade ? 0.02 : tilt);
}

vec3 canopyLeaves(vec2 p) {
    // Interleave two differently scaled sprays. Thin the second in broad gaps.
    vec2 curl = sin(p.yx * vec2(8.0, 13.0) + p * 4.0);
    p += 0.043 * curl;
    vec3 a = canopyBlade(mat2(2.0, 2.0, -2.0, 2.0) * p);
    if (a.x > 0.0) return a;
    vec3 b = canopyBlade(mat2(3.0, -2.0, 2.0, 3.0) * p + 0.5);
    b.x -= 0.28 * smoothstep(0.65, 1.75, curl.x + curl.y);
    b.z *= 0.70;
    return b;
}

float canopyCoverage(vec3 coord, vec3 blade, float alpha) {
    return mix(alpha, clamp(0.5 + blade.x * 4.0, 0.0, 1.0), coord.z);
}

#endif
