#ifndef MARROW_BEDROCK_CLIENT_ATMOSPHERE_HPP
#define MARROW_BEDROCK_CLIENT_ATMOSPHERE_HPP

#include <cstddef>
#include <cstdint>

#include "marrow/bedrock/bedrock_spi.hpp"

namespace marrow::bedrock {

/* Sky, fog and weather around the camera, as shaders (FrameUbo) and mods (Gpu.atmosphere_info) see them. */
struct ClientAtmosphere {
    float    fog_color[4]{0.0f, 0.0f, 0.0f, 1.0f};
    float    sky_color[3]{};
    float    sunrise_color[4]{};
    float    sun_angle = 0.0f;  /* radians, 0 = noon */
    float    moon_angle = 0.0f; /* radians */
    float    daylight = 1.0f;   /* 0 = night, 1 = day */
    float    star_brightness = 0.0f;
    float    day_time01 = 0.0f;
    float    rain = 0.0f;       /* 0 = clear, 1 = rain */
    float    fog_start = 0.0f;  /* blocks */
    float    fog_end = 0.0f;    /* blocks */
    float    render_distance = 0.0f; /* blocks */
    float    depth_far = 0.0f;  /* blocks */
    float    cloud_height = 192.0f;
    uint32_t cloud_color_argb = 0xFFFFFFFFu;
    uint16_t cloud_range = 16u; /* chunks */
    uint8_t  fog_type = 0u;     /* FOG_TYPE_* */
};

ClientAtmosphere compute_client_atmosphere(const GdkClientLiveState &cs) noexcept;

/* MGM1 records of `marrow.gpu_meta_ring`, byte for byte as the Java host writes them (LodBridgeCodec). */
constexpr uint32_t MGM1_MAGIC = 0x314D474Du;
constexpr uint32_t MGM1_OP_ATMOSPHERE_INFO = 2u;
constexpr uint32_t MGM1_OP_CAMERA_STATE = 4u;
constexpr uint32_t MGM1_OP_CAMERA_MATRICES = 5u;
constexpr size_t   MGM1_ATMOSPHERE_INFO_BYTES = 108u;
constexpr size_t   MGM1_CAMERA_STATE_BYTES = 24u;
constexpr size_t   MGM1_CAMERA_MATRICES_BYTES = 168u;

constexpr uint8_t MGM1_CAMERA_INITIALIZED = 4u;
constexpr uint8_t MGM1_CAMERA_IN_WORLD = 32u;

void encode_mgm1_atmosphere(const ClientAtmosphere &a, uint8_t out[MGM1_ATMOSPHERE_INFO_BYTES]) noexcept;
void encode_mgm1_camera_state(const GdkClientLiveState &cs, uint8_t out[MGM1_CAMERA_STATE_BYTES]) noexcept;
/* All zero (flag "valid" off) while there is no world camera. Mods get reversed depth, as on Java. */
void encode_mgm1_camera_matrices(const GdkClientLiveState &cs, uint8_t out[MGM1_CAMERA_MATRICES_BYTES]) noexcept;

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_CLIENT_ATMOSPHERE_HPP */
