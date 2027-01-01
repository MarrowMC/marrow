#ifndef BS_NOISE_GLSL
#define BS_NOISE_GLSL

// Procedural hashes, 2-tap Worley caustics, raindrop ripples, Vogel disk,
// Nyquist-clamped water waves, 2D cloud shadows, and panoramic Aurora Borealis curtains.
// Requires bs_common.glsl included first.

float bsHash12(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * 0.1031);
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.x + p3.y) * p3.z);
}

vec2 bsHash22(vec2 p) {
    vec3 p3 = fract(vec3(p.xyx) * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yzx + 33.33);
    return fract((p3.xx + p3.yz) * p3.zy);
}

float bsHash13(vec3 p3) {
    p3 = fract(p3 * 0.1031);
    p3 += dot(p3, p3.zyx + 31.32);
    return fract((p3.x + p3.y) * p3.z);
}

vec3 bsHash33(vec3 p3) {
    p3 = fract(p3 * vec3(0.1031, 0.1030, 0.0973));
    p3 += dot(p3, p3.yxz + 33.33);
    return fract((p3.xxy + p3.yxx) * p3.zyx);
}

// Vogel disk sample in unit circle, rotated by `phi`.
vec2 vogelDisk(int idx, int count, float phi) {
    float r = sqrt((float(idx) + 0.5) / max(float(count), 1.0));
    float theta = float(idx) * BS_GOLDEN_ANGLE + phi;
    return vec2(cos(theta), sin(theta)) * r;
}

// Animated 2-layer concentric raindrop ripple gradient (dx, dz) in world XZ meters.
vec2 evalRainRippleLayer(vec2 uv, float t, float seed) {
    vec2 cell = floor(uv);
    vec2 f = fract(uv) - 0.5;
    vec2 rnd = bsHash22(cell + seed);
    float phase = fract(t * (0.95 + 0.35 * rnd.x) + rnd.y);
    vec2 center = (rnd - 0.5) * 0.55;
    vec2 d = f - center;
    float dist = length(d);
    float radius = phase * 0.48;
    float ring = dist - radius;
    float env = exp(-ring * ring * 260.0) * (1.0 - phase) * (1.0 - phase) * smoothstep(0.0, 0.04, dist);
    float wave = cos(ring * 58.0) * env;
    return (d / max(dist, 1e-4)) * wave;
}

vec2 evalRainRipples(vec2 worldXz, float timeSec) {
    vec2 r0 = evalRainRippleLayer(worldXz * 1.65, timeSec * 1.15, 11.3);
    vec2 r1 = evalRainRippleLayer(worldXz * 2.15 + vec2(3.7, 8.1), timeSec * 1.32, 47.9);
    return (r0 + r1 * 0.75) * 0.55;
}

// Ultra-fast 2-tap dual-layer scrolling Worley caustics using baked tileable noiseTex.g
// (noiseTex.g = inverted Worley F1 fBm, periods 6/12/24 -> 1.0 - g peaks on crisp cell ridges!).
float bsCausticScalar(sampler2D noiseTex, vec2 p0, vec2 p1) {
    float w0 = 1.0 - textureLod(noiseTex, p0, 0.0).g;
    float w1 = 1.0 - textureLod(noiseTex, p1, 0.0).g;
    // Crisp intersecting caustic web filaments with soft luminous shimmer.
    float r0 = smoothstep(0.30, 0.76, w0);
    float r1 = smoothstep(0.30, 0.76, w1);
    float ridge = r0 * r0 * 0.48 + r1 * r1 * 0.48 + r0 * r1 * 1.35;
    return ridge * ridge * 0.62 + ridge * 0.25;
}

vec3 evalCausticsFast(sampler2D noiseTex, vec2 xz, float timeSec, float dispersion) {
    const mat2 rot = mat2(0.80, -0.60, 0.60, 0.80);
    vec2 p0 = xz * 0.088 + vec2(timeSec * 0.016, -timeSec * 0.011);
    vec2 p1 = (rot * xz) * 0.118 + vec2(-timeSec * 0.013, timeSec * 0.015);
    if (dispersion <= 0.005) {
        return vec3(bsCausticScalar(noiseTex, p0, p1));
    }
    vec2 off = vec2(dispersion * 0.0055, dispersion * 0.0035);
    return vec3(
        bsCausticScalar(noiseTex, p0 + off, p1 - off),
        bsCausticScalar(noiseTex, p0, p1),
        bsCausticScalar(noiseTex, p0 - off, p1 + off)
    );
}

// Nyquist-clamped, domain-warped golden-angle animated wave normal (2..6 octaves by quality profile).
// Pairs comparable low-frequency base swells that fade together so mid/far water never collapses
// into a 2-wave diamond lattice or a single planar diagonal stripe, and outputs removed wave-slope
// variance so callers can fold filtered waves into specular roughness.
vec3 evalWaterWaveNormal(
    sampler2D noiseTex,
    vec2 worldXz,
    float timeSec,
    float waveAmp,
    float pixelFootprintM,
    int waterMode,
    int maxOctaves,
    out float filteredSlopeVar
) {
    filteredSlopeVar = 0.0;
    if (isnan(waveAmp) || isinf(waveAmp) || waveAmp <= 0.001) return vec3(0.0, 1.0, 0.0);

    float fp = (isnan(pixelFootprintM) || isinf(pixelFootprintM)) ? 0.005 : clamp(pixelFootprintM, 0.005, 64.0);
    float baseFreq = (waterMode == WATER_WOODBLOCK) ? 0.46 : ((waterMode == WATER_REALISTIC) ? 0.36 : 0.48);
    float baseAmp = ((waterMode == WATER_STYLIZED || waterMode == WATER_ANIME) ? 0.044
                  : ((waterMode == WATER_ICY) ? 0.030 : 0.048)) * 1.12;

    // Three balanced, closely spaced base swells (0..2) plus three crisp ripple octaves (3..5).
    const float kFreqMul[6]  = float[6](1.00, 1.23, 1.54, 2.45, 3.90, 6.20);
    const float kAmpMul[6]   = float[6](0.62, 0.56, 0.48, 0.34, 0.23, 0.15);
    const float kSpeedMul[6] = float[6](1.00, 1.13, 1.27, 1.52, 1.82, 2.18);
    const mat2 gRot = mat2(-0.73736888, -0.67549029, 0.67549029, -0.73736888);

    int octaves = clamp(maxOctaves, 2, 6);
    if (waterMode == WATER_ANIME || waterMode == WATER_WOODBLOCK) octaves = min(octaves, 4);

    // Couple the Nyquist fade of the base swells to the shortest active base swell so they soften
    // together instead of dropping down to a 2-wave cross-hatch or a lone octave-0 stripe.
    int baseCount = min(octaves, 3);
    float refSwellLambda = BS_TWO_PI / max(baseFreq * kFreqMul[baseCount - 1], 1e-4);
    float swellNyquist = smoothstep(fp * 2.8, fp * 8.0, refSwellLambda);

    // Low-frequency 2D domain warp with exact integer divisors of CAM_MOD_ANCHOR_STEP (4096 m)
    // so there are no seams when camPosMod recenters. Skip taps once all waves are filtered out.
    vec2 warp = vec2(0.0);
    float warpAmt = (waterMode == WATER_WOODBLOCK) ? 0.45 : 1.0;
    if (swellNyquist > 0.002) {
        vec2 warpUv0 = worldXz * (1.0 / 128.0) + vec2(timeSec * 0.0018, -timeSec * 0.0013);
        if (maxOctaves <= 2) {
            warp = textureLod(noiseTex, warpUv0, 0.0).rg - 0.5;
        } else {
            float wx = textureLod(noiseTex, warpUv0, 0.0).r - 0.5;
            vec2 warpUv1 = worldXz * (1.0 / 64.0) + vec2(0.37 - timeSec * 0.0014, 0.71 + timeSec * 0.0019);
            float wz = textureLod(noiseTex, warpUv1, 0.0).r - 0.5;
            warp = vec2(wx, wz);
        }
    }
    vec2 p = worldXz + warp * ((3.6 / max(baseFreq, 0.1)) * warpAmt);

    vec2 grad = vec2(0.0);
    float removedVar = 0.0;
    vec2 dir = vec2(0.86, 0.51);
    for (int i = 0; i < octaves; i++) {
        float freq = baseFreq * kFreqMul[i];
        float amp = baseAmp * kAmpMul[i];
        float wavelength = BS_TWO_PI / max(freq, 1e-4);
        float nyquist = (i < baseCount) ? swellNyquist : smoothstep(fp * 2.8, fp * 8.0, wavelength);
        removedVar += (0.25 * amp * amp) * max(1.0 - nyquist * nyquist, 0.0);
        if (nyquist > 0.002) {
            float phaseWarp = dot(warp, vec2(-dir.y, dir.x)) * (2.2 * warpAmt);
            float env = mix(1.0, 0.78 + 0.44 * clamp(0.5 + dot(warp, dir), 0.0, 1.0), warpAmt);
            float phase = dot(p, dir) * freq + phaseWarp + timeSec * (1.28 * kSpeedMul[i]);
            float s = sin(phase);
            float c = cos(phase);
            float sharp = 0.38 + s * (0.36 + 0.26 * s); // fast exp(s-1) fit, zero SFU exp!
            grad += dir * (c * sharp * amp * env * nyquist);
            p += dir * (c * amp * 0.55);
        }
        dir = gRot * dir;
    }

    // Gentle close-range tileable micro-ripple (1/8 m^-1 divides 4096 m evenly).
    float microFade = 1.0 - smoothstep(0.06, 0.45, fp);
    if (microFade > 0.01 && waterMode != WATER_WOODBLOCK && maxOctaves >= 5) {
        vec2 nuv = p * (1.0 / 8.0) + vec2(timeSec * 0.024, -timeSec * 0.018);
        float n0 = textureLod(noiseTex, nuv, 0.0).b;
        float nx = textureLod(noiseTex, nuv + vec2(0.008, 0.0), 0.0).b;
        float nz = textureLod(noiseTex, nuv + vec2(0.0, 0.008), 0.0).b;
        grad += vec2(nx - n0, nz - n0) * (0.24 * microFade);
    }

    float safeAmp = min(waveAmp, 4.0);
    filteredSlopeVar = clamp(removedVar * safeAmp * safeAmp, 0.0, 0.25);
    grad *= safeAmp;
    return safeNormalize(vec3(-grad.x, 1.0, -grad.y), vec3(0.0, 1.0, 0.0));
}

// Cumulus density for one CLOUD_VOXEL column; shared by the cloud march and its ground shadow.
const float VOXEL_CLOUD_CELL = 12.0;
float voxelCloudDensity(sampler2D noiseTex, vec2 cell) {
    float n0 = textureLod(noiseTex, (cell + 0.5) * vec2(0.0046, 0.0055), 0.0).r;
    float n1 = textureLod(noiseTex, (cell + 0.5) * 0.027 + vec2(0.41, 0.73), 0.0).r;
    return clamp(n0 * 0.76 + n1 * 0.24, 0.0, 1.0);
}

// Fast 2D analytical drifting cloud shadow factor (calibrated to normalized noiseTex.r [0, 1] period 4).
float evalCloudShadow2D(
    sampler2D noiseTex,
    vec3 worldPosMod,
    vec3 lightDir,
    float timeSec,
    float cloudDensity,
    float coverage,
    int cloudMode,
    float rain
) {
    if (cloudMode == CLOUD_OFF || cloudDensity <= 0.01 || lightDir.y <= 0.05) {
        return 1.0;
    }
    bool cellClouds = cloudMode == CLOUD_BLOCKY || cloudMode == CLOUD_VOXEL;
    float cloudY = cellClouds ? 235.0 : 380.0;
    float dy = max(cloudY - worldPosMod.y, 20.0);
    vec2 hitXz = worldPosMod.xz + lightDir.xz * (dy / max(lightDir.y, 0.26));
    vec2 wind = vec2(timeSec * 4.5, timeSec * 1.6);
    float effCov = clamp(coverage * (0.65 + 0.40 * cloudDensity) + rain * 0.32, 0.0, 0.94);
    if (cellClouds) {
        float cellXz = (cloudMode == CLOUD_VOXEL) ? VOXEL_CLOUD_CELL : 32.0;
        vec2 cell = floor((hitXz + wind * 0.6) / cellXz);
        float n = (cloudMode == CLOUD_VOXEL)
            ? voxelCloudDensity(noiseTex, cell)
            : textureLod(noiseTex, (cell + 0.5) * vec2(0.0115, 0.0205), 0.0).r;
        float th = clamp(0.84 - effCov * 0.54, 0.30, 0.74);
        float occ = smoothstep(th - 0.03, th + 0.06, n);
        return mix(1.0, 0.66, occ * clamp(cloudDensity, 0.0, 1.0));
    }
    vec2 uv = (hitXz + wind) * 0.00018;
    float n = textureLod(noiseTex, uv, 0.0).r;
    float thresh = clamp(0.84 - effCov * 0.56, 0.24, 0.78);
    float occ = smoothstep(thresh, thresh + 0.24, n);
    float strength = (cloudMode == CLOUD_STORM) ? 0.45 : 0.34;
    return mix(1.0, 1.0 - strength, occ * clamp(cloudDensity, 0.0, 1.2));
}

// Panoramic multi-curtain animated Aurora Borealis:
// emerald-green (#18ff9c) -> electric-cyan (#22d8ff) -> magenta-violet (#a84dff) vertical rays.
// Smoothly overlapping, temporally jittered slices eliminate all horizontal step banding!
vec3 evalAurora(sampler2D noiseTex, vec3 rayDir, float timeSec, float strength, int steps, float jitter) {
    if (strength <= 0.005 || rayDir.y <= 0.035) {
        return vec3(0.0);
    }
    float horizFade = smoothstep(0.035, 0.14, rayDir.y) * (1.0 - smoothstep(0.74, 0.98, rayDir.y) * 0.40);
    vec3 accum = vec3(0.0);
    int nSteps = clamp(steps, 1, 16);
    float invSteps = 1.0 / float(nSteps);
    float t = timeSec * 0.055;
    float invY = 1.0 / (rayDir.y + 0.24);

    // Linear-space vivid oxygen/nitrogen emission palette.
    const vec3 colEmerald = vec3(0.02, 1.50, 0.40); // #18ff9c
    const vec3 colCyan    = vec3(0.04, 0.92, 1.40); // #22d8ff
    const vec3 colViolet  = vec3(0.72, 0.12, 1.48); // #a84dff

    for (int i = 0; i < nSteps; i++) {
        float h = (float(i) + jitter) * invSteps; // 0 = bright emerald lower rim, 1 = violet crown
        // Tighter altitude span + softer ribbon Gaussian so adjacent slices overlap seamlessly!
        float alt = mix(0.95, 1.62, h);
        vec2 p = rayDir.xz * (alt * invY);

        float warp = textureLod(noiseTex, p * 0.09 + vec2(t * 0.26, -t * 0.13), 0.0).r - 0.5;
        float q1 = p.y * 0.68 + p.x * 0.26 + sin(p.x * 0.80 + warp * 4.2 + t * 1.3) * 0.72 + warp * 1.4;
        float q2 = p.x * 0.58 - p.y * 0.44 + cos(p.y * 0.70 - warp * 3.8 - t * 1.05 + 1.7) * 0.68;

        float b1 = abs(fract(q1 * 0.26 + 0.5) - 0.5);
        float b2 = abs(fract(q2 * 0.22 + 0.2) - 0.5);
        float ribbon1 = exp(-b1 * b1 * 72.0);
        float ribbon2 = exp(-b2 * b2 * 64.0) * 0.70;

        // Fine vertical ray striations aligned strictly along the curtain (no h-offset drift!).
        float rayCoord = p.x * 0.65 + p.y * 0.42 + warp * 0.75;
        float rays = textureLod(noiseTex, vec2(rayCoord * 0.52 + t * 0.16, 0.23), 0.0).b;
        float streak = smoothstep(0.22, 0.84, rays);

        // Continuous smooth vertical falloff: crisp luminous lower edge, feathery violet crown.
        float vProf = smoothstep(0.0, 0.22, h) * (1.0 - h) * (1.0 - h * 0.35);

        vec3 c = (h < 0.42)
            ? mix(colEmerald, colCyan, h * (1.0 / 0.42))
            : mix(colCyan, colViolet, (h - 0.42) * (1.0 / 0.58));

        accum += c * ((ribbon1 + ribbon2) * (0.28 + 1.45 * streak) * vProf);
    }

    return accum * (invSteps * 2.55 * horizFade * strength);
}

#endif // BS_NOISE_GLSL