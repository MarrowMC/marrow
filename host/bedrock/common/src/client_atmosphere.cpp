#include "marrow/bedrock/client_atmosphere.hpp"

#include <algorithm>
#include <cmath>
#include <cstring>

#include "marrow_host_core.h"

namespace marrow::bedrock {

namespace {

constexpr float kPi = 3.14159265358979323846f;

float mix(float a, float b, float t) noexcept { return a + (b - a) * t; }

void put_f32(uint8_t *p, float v) noexcept {
    uint32_t bits = 0u;
    if (!std::isfinite(v)) v = 0.0f;
    std::memcpy(&bits, &v, sizeof(bits));
    marrow_store_u32_le(p, bits);
}

void put_f64(uint8_t *p, double v) noexcept {
    uint64_t bits = 0u;
    std::memcpy(&bits, &v, sizeof(bits));
    marrow_store_u64_le(p, bits);
}

} /* namespace */

ClientAtmosphere compute_client_atmosphere(const GdkClientLiveState &cs) noexcept {
    ClientAtmosphere a;
    a.day_time01 = static_cast<float>(cs.world_day_time % 24000ULL) / 24000.0f;
    float frac = a.day_time01 - 0.25f;
    if (frac < 0.0f) frac += 1.0f;
    const float turn = frac + (0.5f - std::cos(frac * kPi) * 0.5f - frac) / 3.0f;
    a.sun_angle = turn * 2.0f * kPi;
    a.moon_angle = std::fmod(a.sun_angle + kPi, 2.0f * kPi);
    const float sun_h = std::cos(a.sun_angle);
    a.daylight = std::clamp(sun_h * 2.0f + 0.5f, 0.0f, 1.0f);
    a.star_brightness = std::clamp((0.5f - a.daylight) * 1.5f, 0.0f, 1.0f);
    a.rain = std::clamp(cs.rain_level, 0.0f, 1.0f);
    a.fog_type = static_cast<uint8_t>(cs.camera_fog_type);

    if (cs.has_fog) { /* what the game itself draws this frame with */
        std::copy(std::begin(cs.fog_color), std::end(cs.fog_color), a.fog_color);
        a.fog_start = cs.fog_start;
        a.fog_end = cs.fog_end;
        a.render_distance = cs.render_distance;
    } else {
        a.fog_color[0] = mix(mix(0.05f, 0.75f, a.daylight), 0.42f, a.rain * 0.55f);
        a.fog_color[1] = mix(mix(0.06f, 0.85f, a.daylight), 0.46f, a.rain * 0.55f);
        a.fog_color[2] = mix(mix(0.11f, 1.00f, a.daylight), 0.52f, a.rain * 0.55f);
        a.render_distance = 192.0f;
        a.fog_start = a.render_distance * 0.85f;
        a.fog_end = a.render_distance;
    }

    /* The game keeps no single sky colour, so this is the plains sky under the same daylight and rain. */
    a.sky_color[0] = mix(mix(0.01f, 0.47f, a.daylight), 0.35f, a.rain * 0.6f);
    a.sky_color[1] = mix(mix(0.02f, 0.65f, a.daylight), 0.39f, a.rain * 0.6f);
    a.sky_color[2] = mix(mix(0.05f, 1.00f, a.daylight), 0.45f, a.rain * 0.6f);

    const float low_sun = std::clamp((0.4f - std::abs(sun_h)) / 0.4f, 0.0f, 1.0f);
    a.sunrise_color[0] = 0.95f;
    a.sunrise_color[1] = 0.48f;
    a.sunrise_color[2] = 0.22f;
    a.sunrise_color[3] = low_sun * low_sun * (1.0f - a.rain * 0.7f);

    a.depth_far = a.render_distance * 4.0f;
    if (cs.has_camera_matrices) { /* depth 1 of a [0,1] projection lies at P[14] / (P[10] + 1) */
        const float below = cs.proj_cm[10] + 1.0f;
        const float far_z = (std::abs(below) > 1e-9f) ? cs.proj_cm[14] / below : 0.0f;
        if (std::isfinite(far_z) && far_z > 16.0f && far_z < 1.0e6f) a.depth_far = far_z;
    }
    return a;
}

void encode_mgm1_atmosphere(const ClientAtmosphere &a, uint8_t out[MGM1_ATMOSPHERE_INFO_BYTES]) noexcept {
    std::memset(out, 0, MGM1_ATMOSPHERE_INFO_BYTES);
    marrow_store_u32_le(out + 0u, MGM1_MAGIC);
    marrow_store_u32_le(out + 4u, MGM1_OP_ATMOSPHERE_INFO);
    uint8_t *p = out + 8u;
    for (size_t i = 0u; i < 4u; ++i) put_f32(p + i * 4u, a.fog_color[i]);
    for (size_t i = 0u; i < 3u; ++i) put_f32(p + 16u + i * 4u, a.sky_color[i]);
    put_f32(p + 28u, a.sun_angle);
    for (size_t i = 0u; i < 4u; ++i) put_f32(p + 32u + i * 4u, a.sunrise_color[i]);
    /* Java has one fog for the air and one for the edge of the world; Bedrock has a single one. */
    put_f32(p + 48u, a.fog_start);
    put_f32(p + 52u, a.fog_end);
    put_f32(p + 56u, a.fog_start);
    put_f32(p + 60u, a.fog_end);
    put_f32(p + 64u, a.render_distance);
    put_f32(p + 68u, static_cast<float>(a.cloud_range) * 16.0f);
    put_f32(p + 72u, a.cloud_height);
    put_f32(p + 76u, 1.0f - a.rain); /* rainBrightness: 1 = clear */
    put_f32(p + 80u, a.depth_far);
    put_f32(p + 84u, a.depth_far);
    marrow_store_u32_le(p + 88u, a.cloud_color_argb);
    marrow_store_u16_le(p + 92u, static_cast<uint16_t>(std::clamp(a.render_distance / 16.0f, 0.0f, 65535.0f)));
    marrow_store_u16_le(p + 94u, a.cloud_range);
    p[96] = a.fog_type;
}

void encode_mgm1_camera_state(const GdkClientLiveState &cs, uint8_t out[MGM1_CAMERA_STATE_BYTES]) noexcept {
    std::memset(out, 0, MGM1_CAMERA_STATE_BYTES);
    marrow_store_u32_le(out + 0u, MGM1_MAGIC);
    marrow_store_u32_le(out + 4u, MGM1_OP_CAMERA_STATE);
    const float fov = std::max(cs.fov_deg, 0.0f);
    put_f32(out + 8u, fov);
    put_f32(out + 12u, fov);
    put_f32(out + 16u, fov);
    uint8_t flags = 0u;
    if (cs.has_camera_matrices) flags |= MGM1_CAMERA_INITIALIZED;
    if (cs.in_world) flags |= MGM1_CAMERA_IN_WORLD;
    out[21] = flags;
}

void encode_mgm1_camera_matrices(const GdkClientLiveState &cs, uint8_t out[MGM1_CAMERA_MATRICES_BYTES]) noexcept {
    std::memset(out, 0, MGM1_CAMERA_MATRICES_BYTES);
    marrow_store_u32_le(out + 0u, MGM1_MAGIC);
    marrow_store_u32_le(out + 4u, MGM1_OP_CAMERA_MATRICES);
    if (!cs.in_world || !cs.has_camera_matrices) return;
    uint8_t *p = out + 8u;
    put_f64(p + 0u, cs.cam_x);
    put_f64(p + 8u, cs.cam_y);
    put_f64(p + 16u, cs.cam_z);
    for (size_t i = 0u; i < 16u; ++i) {
        const bool z_row = (i & 3u) == 2u;
        put_f32(p + 24u + i * 4u, cs.view_cm[i]);
        put_f32(p + 88u + i * 4u, z_row ? cs.proj_cm[i + 1u] - cs.proj_cm[i] : cs.proj_cm[i]);
    }
    marrow_store_u32_le(p + 156u, 1u); /* valid */
}

} /* namespace marrow::bedrock */
