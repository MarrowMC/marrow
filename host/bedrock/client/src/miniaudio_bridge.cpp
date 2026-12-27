#include "marrow/bedrock/miniaudio_bridge.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstring>

#ifdef _WIN32
#include <windows.h>
#include <audioclient.h>
#include <mmdeviceapi.h>
#include <wrl/client.h>
#endif

namespace marrow::bedrock {

namespace {

constexpr size_t kMaxStreams = 32u;
constexpr size_t kMaxQueuedSamples = 96000u; /* 2 seconds @ 48 kHz */
constexpr float  kPiF = 3.14159265358979323846f;

float load_f32_le(const uint8_t *p) noexcept {
    uint32_t bits = marrow_load_u32_le(p);
    float v = 0.0f;
    std::memcpy(&v, &bits, 4);
    return v;
}

double load_f64_le(const uint8_t *p) noexcept {
    uint64_t bits = marrow_load_u64_le(p);
    double v = 0.0;
    std::memcpy(&v, &bits, 8);
    return v;
}

} /* namespace */

MiniaudioBridge::~MiniaudioBridge() {
    stop();
}

bool MiniaudioBridge::start(bool headless, MarrowDualRing *audio_ring, MarrowDualRing *mic_ring) {
    if (running_.load(std::memory_order_acquire)) return true;
    headless_ = headless;
    audio_ring_ = audio_ring;
    mic_ring_ = mic_ring;
    wasapi_active_.store(false, std::memory_order_relaxed);
    running_.store(true, std::memory_order_release);
    if (!headless_) {
        pump_thread_ = std::thread(&MiniaudioBridge::pump_loop, this);
    }
    return true;
}

void MiniaudioBridge::stop() noexcept {
    running_.store(false, std::memory_order_release);
    if (pump_thread_.joinable()) {
        pump_thread_.join();
    }
    wasapi_active_.store(false, std::memory_order_relaxed);
    std::lock_guard<std::mutex> lk(mu_);
    streams_.clear();
}

void MiniaudioBridge::set_listener(double x, double y, double z, float yaw_rad) noexcept {
    if (!std::isfinite(x) || !std::isfinite(y) || !std::isfinite(z) || !std::isfinite(yaw_rad)) return;
    std::lock_guard<std::mutex> lk(mu_);
    listener_x_ = x;
    listener_y_ = y;
    listener_z_ = z;
    listener_yaw_ = yaw_rad;
}

void MiniaudioBridge::push_stream_progress(uint32_t stream_id, uint64_t played_total) {
    if (mic_ring_ == nullptr || stream_id == 0u) return;
    uint8_t rec[20]{};
    marrow_store_u32_le(rec + 0u, MAM1_MAGIC);
    marrow_store_u32_le(rec + 4u, static_cast<uint32_t>(AudioMirrorOp::StreamProgress));
    marrow_store_u32_le(rec + 8u, stream_id);
    marrow_store_u64_le(rec + 12u, played_total);
    marrow_dual_ring_try_push(mic_ring_, rec, sizeof(rec));
}

bool MiniaudioBridge::push_reset_all() {
    {
        std::lock_guard<std::mutex> lk(mu_);
        streams_.clear();
    }
    if (mic_ring_ == nullptr) return false;
    uint8_t rec[8]{};
    marrow_store_u32_le(rec + 0u, MAM1_MAGIC);
    marrow_store_u32_le(rec + 4u, static_cast<uint32_t>(AudioMirrorOp::ResetAll));
    return marrow_dual_ring_try_push(mic_ring_, rec, sizeof(rec));
}

void MiniaudioBridge::apply_mau1_record(const uint8_t *rec, size_t len) {
    if (rec == nullptr || len < 8u) return;
    if (marrow_load_u32_le(rec + 0u) != MAU1_MAGIC) return;
    uint32_t op = marrow_load_u32_le(rec + 4u);

    std::lock_guard<std::mutex> lk(mu_);
    switch (static_cast<AudioCmdOp>(op)) {
        case AudioCmdOp::StreamOpen: {
            if (len != 12u) return;
            uint32_t sid = marrow_load_u32_le(rec + 8u);
            if (sid == 0u) return;
            if (streams_.find(sid) == streams_.end() && streams_.size() >= kMaxStreams) return;
            AudioStreamState st{};
            st.stream_id = sid;
            st.relative = true;
            st.gain = 1.0f;
            streams_[sid] = std::move(st);
            break;
        }
        case AudioCmdOp::StreamWrite: {
            if (len < 16u) return;
            uint32_t sid = marrow_load_u32_le(rec + 8u);
            uint32_t count = marrow_load_u32_le(rec + 12u);
            if (sid == 0u || count > 4096u || 16u + static_cast<size_t>(count) * 2u != len) return;
            auto it = streams_.find(sid);
            if (it == streams_.end()) return;
            for (uint32_t i = 0; i < count; ++i) {
                int16_t s = static_cast<int16_t>(marrow_load_u16_le(rec + 16u + static_cast<size_t>(i) * 2u));
                if (it->second.pcm_fifo.size() < kMaxQueuedSamples) {
                    it->second.pcm_fifo.push_back(s);
                }
            }
            break;
        }
        case AudioCmdOp::StreamPlace: {
            if (len != 44u) return;
            uint32_t sid = marrow_load_u32_le(rec + 8u);
            double x = load_f64_le(rec + 12u);
            double y = load_f64_le(rec + 20u);
            double z = load_f64_le(rec + 28u);
            float gain = load_f32_le(rec + 36u);
            uint32_t rel = marrow_load_u32_le(rec + 40u);
            if (sid == 0u || rel > 1u || !std::isfinite(x) || !std::isfinite(y) ||
                !std::isfinite(z) || !std::isfinite(gain)) {
                return;
            }
            auto it = streams_.find(sid);
            if (it == streams_.end()) return;
            it->second.pos_x = x;
            it->second.pos_y = y;
            it->second.pos_z = z;
            it->second.gain = std::clamp(gain, 0.0f, 4.0f);
            it->second.relative = (rel != 0u);
            break;
        }
        case AudioCmdOp::StreamClose: {
            if (len != 12u) return;
            uint32_t sid = marrow_load_u32_le(rec + 8u);
            streams_.erase(sid);
            break;
        }
        case AudioCmdOp::CloseAll: {
            streams_.clear();
            break;
        }
        case AudioCmdOp::StreamSpread: {
            if (len != 16u) return;
            uint32_t sid = marrow_load_u32_le(rec + 8u);
            float spread = load_f32_le(rec + 12u);
            if (sid == 0u || !std::isfinite(spread)) return;
            auto it = streams_.find(sid);
            if (it == streams_.end()) return;
            it->second.spread_deg = std::clamp(spread, 0.0f, 180.0f);
            break;
        }
        case AudioCmdOp::StreamCategory: {
            if (len != 16u) return;
            uint32_t sid = marrow_load_u32_le(rec + 8u);
            uint32_t cat = marrow_load_u32_le(rec + 12u);
            if (sid == 0u || cat >= 10u) return;
            auto it = streams_.find(sid);
            if (it == streams_.end()) return;
            it->second.category = cat;
            break;
        }
        case AudioCmdOp::MicOpen: {
            if (mic_ring_ != nullptr) {
                uint8_t mrec[12]{};
                marrow_store_u32_le(mrec + 0u, MAM1_MAGIC);
                marrow_store_u32_le(mrec + 4u, static_cast<uint32_t>(AudioMirrorOp::MicState));
                marrow_store_u32_le(mrec + 8u, 3u); /* MIC_FAILED when capture device absent */
                marrow_dual_ring_try_push(mic_ring_, mrec, sizeof(mrec));
            }
            break;
        }
        case AudioCmdOp::MicClose: {
            if (mic_ring_ != nullptr) {
                uint8_t mrec[12]{};
                marrow_store_u32_le(mrec + 0u, MAM1_MAGIC);
                marrow_store_u32_le(mrec + 4u, static_cast<uint32_t>(AudioMirrorOp::MicState));
                marrow_store_u32_le(mrec + 8u, 0u); /* MIC_CLOSED */
                marrow_dual_ring_try_push(mic_ring_, mrec, sizeof(mrec));
            }
            break;
        }
        default:
            break;
    }
}

size_t MiniaudioBridge::drain_and_mix_stereo(int16_t *out_interleaved_lr, size_t frame_count) {
    if (audio_ring_ != nullptr) {
        std::vector<uint8_t> tmp(16384u);
        for (int i = 0; i < 256; ++i) {
            int32_t n = marrow_dual_ring_try_pop(audio_ring_, tmp.data(), static_cast<uint32_t>(tmp.size()));
            if (n <= 0) break;
            apply_mau1_record(tmp.data(), static_cast<size_t>(n));
        }
    }

    if (out_interleaved_lr == nullptr || frame_count == 0u) return 0u;
    std::vector<float> acc_l(frame_count, 0.0f);
    std::vector<float> acc_r(frame_count, 0.0f);
    std::vector<std::pair<uint32_t, uint64_t>> progress_updates;

    {
        std::lock_guard<std::mutex> lk(mu_);
        /* Right-handed Minecraft listener basis (yaw=0 -> South +Z, right -> West -X). */
        const double right_x = -std::cos(static_cast<double>(listener_yaw_));
        const double right_z = -std::sin(static_cast<double>(listener_yaw_));

        for (auto &kv : streams_) {
            auto &st = kv.second;
            if (st.pcm_fifo.empty()) continue;

            float gain_l = st.gain * 0.70710678f;
            float gain_r = st.gain * 0.70710678f;
            if (!st.relative) {
                double dx = st.pos_x - listener_x_;
                double dy = st.pos_y - listener_y_;
                double dz = st.pos_z - listener_z_;
                double dist = std::sqrt(dx * dx + dy * dy + dz * dz);
                float atten = 1.0f / (1.0f + static_cast<float>(std::max(0.0, dist - 1.0)) * 0.12f);
                float pan = (dist > 1e-4)
                    ? static_cast<float>(std::clamp((dx * right_x + dz * right_z) / dist, -1.0, 1.0))
                    : 0.0f;
                /* Spread narrows directional pan smoothly toward centered stereo as spread -> 180 deg. */
                float spread_t = std::clamp(st.spread_deg / 180.0f, 0.0f, 1.0f);
                pan *= (1.0f - spread_t);
                float angle = (pan + 1.0f) * 0.25f * kPiF;
                gain_l = st.gain * atten * std::cos(angle);
                gain_r = st.gain * atten * std::sin(angle);
            }

            const size_t avail = std::min(frame_count, st.pcm_fifo.size());
            for (size_t i = 0; i < avail; ++i) {
                float s = static_cast<float>(st.pcm_fifo.front()) / 32768.0f;
                st.pcm_fifo.pop_front();
                acc_l[i] += s * gain_l;
                acc_r[i] += s * gain_r;
            }
            st.played_total += static_cast<uint64_t>(avail);
            if (st.played_total > st.last_reported_played) {
                st.last_reported_played = st.played_total;
                progress_updates.emplace_back(st.stream_id, st.played_total);
            }
        }
    }

    for (const auto &upd : progress_updates) {
        push_stream_progress(upd.first, upd.second);
    }

    for (size_t i = 0; i < frame_count; ++i) {
        float l = std::clamp(acc_l[i], -1.0f, 1.0f);
        float r = std::clamp(acc_r[i], -1.0f, 1.0f);
        out_interleaved_lr[i * 2u + 0u] = static_cast<int16_t>(l * 32767.0f);
        out_interleaved_lr[i * 2u + 1u] = static_cast<int16_t>(r * 32767.0f);
    }

    total_mixed_frames_.fetch_add(frame_count, std::memory_order_relaxed);
    return frame_count;
}

bool MiniaudioBridge::push_mic_samples(const int16_t *samples, size_t count) {
    if (mic_ring_ == nullptr || samples == nullptr || count == 0u || count > 4096u) return false;
    std::vector<uint8_t> rec(12u + count * 2u, 0u);
    marrow_store_u32_le(rec.data() + 0u, MAM1_MAGIC);
    marrow_store_u32_le(rec.data() + 4u, static_cast<uint32_t>(AudioMirrorOp::MicPcm));
    marrow_store_u32_le(rec.data() + 8u, static_cast<uint32_t>(count));
    for (size_t i = 0; i < count; ++i) {
        marrow_store_u16_le(rec.data() + 12u + i * 2u, static_cast<uint16_t>(samples[i]));
    }
    return marrow_dual_ring_try_push(mic_ring_, rec.data(), static_cast<uint32_t>(rec.size()));
}

size_t MiniaudioBridge::active_stream_count() const {
    std::lock_guard<std::mutex> lk(mu_);
    return streams_.size();
}

void MiniaudioBridge::pump_loop() {
#ifdef _WIN32
    HRESULT co_hr = CoInitializeEx(nullptr, COINIT_MULTITHREADED);
    const bool com_init = SUCCEEDED(co_hr);

    Microsoft::WRL::ComPtr<IMMDeviceEnumerator> enumerator;
    Microsoft::WRL::ComPtr<IMMDevice> device;
    Microsoft::WRL::ComPtr<IAudioClient> audio_client;
    Microsoft::WRL::ComPtr<IAudioRenderClient> render_client;
    UINT32 wasapi_buf_frames = 0;
    bool use_wasapi = false;

    if (SUCCEEDED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL,
                                   IID_PPV_ARGS(&enumerator))) && enumerator &&
        SUCCEEDED(enumerator->GetDefaultAudioEndpoint(eRender, eConsole, &device)) && device &&
        SUCCEEDED(device->Activate(__uuidof(IAudioClient), CLSCTX_ALL, nullptr,
                                   reinterpret_cast<void **>(audio_client.GetAddressOf()))) && audio_client) {
        WAVEFORMATEX wfx{};
        wfx.wFormatTag = WAVE_FORMAT_PCM;
        wfx.nChannels = 2;
        wfx.nSamplesPerSec = MARROW_AUDIO_SAMPLE_RATE;
        wfx.wBitsPerSample = 16;
        wfx.nBlockAlign = static_cast<WORD>(wfx.nChannels * (wfx.wBitsPerSample / 8));
        wfx.nAvgBytesPerSec = wfx.nSamplesPerSec * wfx.nBlockAlign;

        const DWORD flags = AUDCLNT_STREAMFLAGS_AUTOCONVERTPCM | AUDCLNT_STREAMFLAGS_SRC_DEFAULT_QUALITY;
        constexpr REFERENCE_TIME kBufDur100ns = 400000; /* 40 ms */
        if (SUCCEEDED(audio_client->Initialize(AUDCLNT_SHAREMODE_SHARED, flags, kBufDur100ns, 0, &wfx, nullptr)) &&
            SUCCEEDED(audio_client->GetBufferSize(&wasapi_buf_frames)) && wasapi_buf_frames > 0u &&
            SUCCEEDED(audio_client->GetService(IID_PPV_ARGS(&render_client))) && render_client &&
            SUCCEEDED(audio_client->Start())) {
            use_wasapi = true;
            wasapi_active_.store(true, std::memory_order_relaxed);
        }
    }

    if (use_wasapi) {
        while (running_.load(std::memory_order_acquire)) {
            UINT32 padding = 0;
            if (FAILED(audio_client->GetCurrentPadding(&padding))) {
                break;
            }
            UINT32 avail = (wasapi_buf_frames > padding) ? (wasapi_buf_frames - padding) : 0u;
            if (avail > 0u) {
                BYTE *dst = nullptr;
                if (SUCCEEDED(render_client->GetBuffer(avail, &dst)) && dst != nullptr) {
                    drain_and_mix_stereo(reinterpret_cast<int16_t *>(dst), static_cast<size_t>(avail));
                    render_client->ReleaseBuffer(avail, 0);
                }
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(8));
        }
        audio_client->Stop();
        wasapi_active_.store(false, std::memory_order_relaxed);
    }

    render_client.Reset();
    audio_client.Reset();
    device.Reset();
    enumerator.Reset();
    if (com_init) {
        CoUninitialize();
    }
#endif

    /* Fallback real-time 48 kHz software drain (480 frames / 10 ms) if WASAPI is unavailable or disconnected. */
    std::vector<int16_t> mix_buf(960u * 2u, 0);
    auto last_t = std::chrono::steady_clock::now();
    while (running_.load(std::memory_order_acquire)) {
        std::this_thread::sleep_for(std::chrono::milliseconds(10));
        auto now = std::chrono::steady_clock::now();
        auto dt_us = std::chrono::duration_cast<std::chrono::microseconds>(now - last_t).count();
        last_t = now;
        size_t frames = static_cast<size_t>(std::clamp<int64_t>((dt_us * 48) / 1000, 1, 960));
        drain_and_mix_stereo(mix_buf.data(), frames);
    }
}

} /* namespace marrow::bedrock */
