/* MiniaudioBridge: standalone 48 kHz mono i16 PCM spatial audio & mic bridge (`MAU1`/`MAM1`)
 * completely decoupled from Bedrock's proprietary FMOD engine.
 *
 * Implements the exact Marrow `AudioBridgeCodec` wire format (`MAU1` ops 1..9, `MAM1` ops 1..5)
 * with Windows WASAPI 48 kHz stereo shared-mode hardware output and a headless deterministic
 * software mixer for CI/WARP testing (zero third-party binary deps).
 */

#ifndef MARROW_BEDROCK_MINIAUDIO_BRIDGE_HPP
#define MARROW_BEDROCK_MINIAUDIO_BRIDGE_HPP

#include "marrow_host_core.h"

#include <atomic>
#include <cstdint>
#include <deque>
#include <mutex>
#include <thread>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

inline constexpr uint32_t MAU1_MAGIC = 0x3155414Du; /* "MAU1" */
inline constexpr uint32_t MAM1_MAGIC = 0x314D414Du; /* "MAM1" */
inline constexpr uint32_t MARROW_AUDIO_SAMPLE_RATE = 48000u;

enum class AudioCmdOp : uint32_t {
    StreamOpen     = 1, /* 12 B: magic, op, sid */
    StreamWrite    = 2, /* 16 + count*2 B: magic, op, sid, count, i16[count] */
    StreamPlace    = 3, /* 44 B: magic, op, sid, f64 x, f64 y, f64 z, f32 gain, u32 relative */
    StreamClose    = 4, /* 12 B: magic, op, sid */
    MicOpen        = 5, /* 12 + name_len B */
    MicClose       = 6, /* 8 B */
    CloseAll       = 7, /* 8 B */
    StreamSpread   = 8, /* 16 B: magic, op, sid, f32 spread_deg */
    StreamCategory = 9, /* 16 B: magic, op, sid, u32 category (0..9) */
};

enum class AudioMirrorOp : uint32_t {
    StreamProgress = 1, /* 20 B: magic, op, sid, u64 played_total */
    MicState       = 2, /* 12 B: magic, op, state */
    MicPcm         = 3, /* 12 + count*2 B: magic, op, count, i16[count] */
    MicDevices     = 4, /* 12 + sum(2+len) B */
    ResetAll       = 5, /* 8 B: magic, op */
};

struct AudioStreamState {
    uint32_t stream_id = 0;
    double   pos_x = 0.0;
    double   pos_y = 0.0;
    double   pos_z = 0.0;
    float    gain = 1.0f;
    float    spread_deg = 0.0f;
    uint32_t category = 0u;
    bool     relative = true;
    uint64_t played_total = 0;
    uint64_t last_reported_played = 0;
    std::deque<int16_t> pcm_fifo;
};

class MiniaudioBridge {
public:
    MiniaudioBridge() = default;
    ~MiniaudioBridge();

    MiniaudioBridge(const MiniaudioBridge &) = delete;
    MiniaudioBridge &operator=(const MiniaudioBridge &) = delete;

    /* Starts the audio mixer (headless=true skips physical hardware open for CI). */
    bool start(bool headless, MarrowDualRing *audio_ring, MarrowDualRing *mic_ring);
    void stop() noexcept;

    bool is_running() const noexcept { return running_.load(std::memory_order_acquire); }
    bool wasapi_active() const noexcept { return wasapi_active_.load(std::memory_order_relaxed); }

    void set_listener(double x, double y, double z, float yaw_rad) noexcept;

    /* Drains MAU1 commands from `audio_ring_`, mixes `frame_count` stereo i16 frames,
     * and pushes `MAM1_OP_STREAM_PROGRESS` records back to `mic_ring_`. */
    size_t drain_and_mix_stereo(int16_t *out_interleaved_lr, size_t frame_count);

    /* Pushes `MAM1_OP_RESET_ALL` (8 B) and closes all active local streams (world disconnect). */
    bool push_reset_all();

    /* Injects mono 48 kHz i16 mic samples (from hardware capture or test harness) into MAM1 ring. */
    bool push_mic_samples(const int16_t *samples, size_t count);

    size_t active_stream_count() const;
    uint64_t total_mixed_frames() const noexcept { return total_mixed_frames_.load(std::memory_order_relaxed); }

private:
    void apply_mau1_record(const uint8_t *rec, size_t len);
    void push_stream_progress(uint32_t stream_id, uint64_t played_total);
    void pump_loop();

    std::atomic<bool> running_{false};
    std::atomic<bool> wasapi_active_{false};
    std::atomic<uint64_t> total_mixed_frames_{0};
    bool headless_ = true;
    MarrowDualRing *audio_ring_ = nullptr;
    MarrowDualRing *mic_ring_ = nullptr;

    mutable std::mutex mu_;
    double listener_x_ = 0.0;
    double listener_y_ = 0.0;
    double listener_z_ = 0.0;
    float  listener_yaw_ = 0.0f;
    std::unordered_map<uint32_t, AudioStreamState> streams_;
    std::thread pump_thread_;
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_MINIAUDIO_BRIDGE_HPP */
