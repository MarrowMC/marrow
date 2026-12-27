#include "marrow/bedrock/gdk_client_spi.hpp"
#include "marrow/bedrock/bds_platform_spi.hpp"
#include "marrow/bedrock/image_codec.hpp"
#include "marrow/bedrock/jwt_proto.hpp"

#include <algorithm>
#include <chrono>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>
#include <thread>

#ifdef _WIN32
#include <windows.h>
#include <shellapi.h>
#endif

namespace marrow::bedrock {

namespace fs = std::filesystem;

namespace {

#ifdef _WIN32
/* Rasterizes Bedrock's authentic `data/fonts/Mojangles.ttf` privately via Win32 GDI
 * (zero system font installation, zero external deps) into a crisp 256x256 16x16-cell
 * ASCII+CP437 PNG compatible with Marrow's `ui.mc_font_ascii_hex` (`load_mc_font_ascii`). */
std::vector<uint8_t> rasterize_mojangles_ttf_to_ascii_png(const fs::path &ttf_path) {
    std::error_code ec;
    if (!fs::exists(ttf_path, ec)) return {};
    std::wstring wpath = ttf_path.wstring();
    if (AddFontResourceExW(wpath.c_str(), FR_PRIVATE, nullptr) <= 0) {
        return {};
    }

    constexpr int kDim = 256;
    constexpr int kCell = 16;
    BITMAPINFO bmi{};
    bmi.bmiHeader.biSize = sizeof(BITMAPINFOHEADER);
    bmi.bmiHeader.biWidth = kDim;
    bmi.bmiHeader.biHeight = -kDim; /* top-down DIB */
    bmi.bmiHeader.biPlanes = 1;
    bmi.bmiHeader.biBitCount = 32;
    bmi.bmiHeader.biCompression = BI_RGB;

    HDC hdc = CreateCompatibleDC(nullptr);
    void *bits = nullptr;
    HBITMAP bmp = hdc ? CreateDIBSection(hdc, &bmi, DIB_RGB_COLORS, &bits, nullptr, 0) : nullptr;
    std::vector<uint8_t> png;

    if (hdc && bmp && bits) {
        HGDIOBJ old_bmp = SelectObject(hdc, bmp);
        std::memset(bits, 0, static_cast<size_t>(kDim) * kDim * 4u);

        LOGFONTW lf{};
        lf.lfHeight = -kCell;
        lf.lfWeight = FW_NORMAL;
        lf.lfCharSet = DEFAULT_CHARSET;
        lf.lfOutPrecision = OUT_TT_PRECIS;
        lf.lfClipPrecision = CLIP_DEFAULT_PRECIS;
        lf.lfQuality = NONANTIALIASED_QUALITY;
        lf.lfPitchAndFamily = DEFAULT_PITCH | FF_DONTCARE;
        std::wcsncpy(lf.lfFaceName, L"Mojangles", LF_FACESIZE - 1);

        HFONT hfont = CreateFontIndirectW(&lf);
        if (hfont) {
            HGDIOBJ old_font = SelectObject(hdc, hfont);
            SetBkMode(hdc, TRANSPARENT);
            SetTextColor(hdc, RGB(255, 255, 255));
            SetTextAlign(hdc, TA_LEFT | TA_TOP);

            auto draw_cell = [&](uint32_t cell_code, wchar_t wch) {
                int col = static_cast<int>(cell_code & 15u);
                int row = static_cast<int>(cell_code >> 4u);
                RECT rc{col * kCell, row * kCell, (col + 1) * kCell, (row + 1) * kCell};
                ExtTextOutW(hdc, rc.left, rc.top, ETO_CLIPPED, &rc, &wch, 1u, nullptr);
            };

            for (uint32_t ch = 33u; ch <= 126u; ++ch) {
                draw_cell(ch, static_cast<wchar_t>(ch));
            }
            /* CP437 symbols read by ui.load_mc_font_ascii: degree, plus-minus, superscript 2. */
            draw_cell(0xF8u, L'\u00B0');
            draw_cell(0xF1u, L'\u00B1');
            draw_cell(0xFDu, L'\u00B2');

            GdiFlush();
            SelectObject(hdc, old_font);
            DeleteObject(hfont);

            const uint8_t *src = static_cast<const uint8_t *>(bits);
            std::vector<uint8_t> rgba(static_cast<size_t>(kDim) * kDim * 4u, 0u);
            size_t lit = 0;
            for (size_t i = 0; i < static_cast<size_t>(kDim) * kDim; ++i) {
                uint8_t b = src[i * 4u + 0u];
                uint8_t g = src[i * 4u + 1u];
                uint8_t r = src[i * 4u + 2u];
                if (r > 64u || g > 64u || b > 64u) {
                    rgba[i * 4u + 0u] = 255u;
                    rgba[i * 4u + 1u] = 255u;
                    rgba[i * 4u + 2u] = 255u;
                    rgba[i * 4u + 3u] = 255u;
                    ++lit;
                }
            }
            if (lit > 64u) {
                png = encode_png_rgba8(static_cast<uint32_t>(kDim), static_cast<uint32_t>(kDim), rgba.data());
            }
        }
        SelectObject(hdc, old_bmp);
    }

    if (bmp) DeleteObject(bmp);
    if (hdc) DeleteDC(hdc);
    RemoveFontResourceExW(wpath.c_str(), FR_PRIVATE, nullptr);
    return png;
}
#endif

/* Bedrock 26.71's `font/default8.png` packs 10 rows on a 12-px vertical pitch inside 128x128
 * (ASCII rows 2..7 sit at y = row * 12 + 3, leaving y = 96..127 empty), whereas Marrow's
 * `ui.load_mc_font_ascii` expects Java's standard 16x16 grid (8-px vertical pitch).
 * Repacks Bedrock 12-px-pitch sheets into standard 128x128 8-px-pitch RGBA8 PNG. */
std::vector<uint8_t> normalize_bedrock_default8_png(const uint8_t *png_bytes, size_t len,
                                                    uint32_t &out_w, uint32_t &out_h) {
    out_w = 0u;
    out_h = 0u;
    std::vector<uint8_t> rgba;
    if (!decode_png_rgba8(png_bytes, len, out_w, out_h, rgba) || out_w < 128u || out_h < 128u) {
        return {};
    }
    if (out_w == 128u && out_h == 128u) {
        auto row_lit = [&](uint32_t y) -> size_t {
            size_t cnt = 0;
            for (uint32_t x = 0; x < 128u; ++x) {
                if (rgba[(static_cast<size_t>(y) * 128u + x) * 4u + 3u] > 16u) ++cnt;
            }
            return cnt;
        };
        /* Detect Bedrock 12-px vertical pitch: y=59..62 (gap between row 4 & 5) empty and y=120..127 empty. */
        size_t gap_59_62 = row_lit(59u) + row_lit(60u) + row_lit(61u) + row_lit(62u);
        size_t tail_120_127 = 0;
        for (uint32_t y = 120u; y < 128u; ++y) tail_120_127 += row_lit(y);
        if (gap_59_62 == 0u && tail_120_127 == 0u && row_lit(51u) > 0u && row_lit(89u) > 0u) {
            std::vector<uint8_t> repacked(128u * 128u * 4u, 0u);
            for (uint32_t row = 2u; row <= 7u; ++row) {
                const uint32_t src_y0 = row * 12u + 3u;
                const uint32_t dst_y0 = row * 8u;
                for (uint32_t dy = 0u; dy < 8u && (src_y0 + dy) < 128u; ++dy) {
                    std::memcpy(
                        repacked.data() + static_cast<size_t>(dst_y0 + dy) * 128u * 4u,
                        rgba.data() + static_cast<size_t>(src_y0 + dy) * 128u * 4u,
                        128u * 4u
                    );
                }
            }
            return encode_png_rgba8(128u, 128u, repacked.data());
        }
    }
    return encode_png_rgba8(out_w, out_h, rgba.data());
}

/* Tiny zero-dependency JSON field extractors for loopback Agent HTTP POST /act and /wait. */
void append_utf8(std::string &out, uint32_t cp) {
    if (cp < 0x80u) {
        out.push_back(static_cast<char>(cp));
    } else if (cp < 0x800u) {
        out.push_back(static_cast<char>(0xC0u | (cp >> 6u)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else if (cp < 0x10000u) {
        out.push_back(static_cast<char>(0xE0u | (cp >> 12u)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6u) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    } else {
        out.push_back(static_cast<char>(0xF0u | (cp >> 18u)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 12u) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | ((cp >> 6u) & 0x3Fu)));
        out.push_back(static_cast<char>(0x80u | (cp & 0x3Fu)));
    }
}

/* Reads the four digits after "\\u"; false when they are not all there. */
bool parse_hex4(const std::string &s, size_t at, uint32_t &out) {
    if (at + 4u > s.size()) return false;
    out = 0u;
    for (size_t i = 0; i < 4u; ++i) {
        const char c = s[at + i];
        const int d = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10 : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
        if (d < 0) return false;
        out = (out << 4u) | static_cast<uint32_t>(d);
    }
    return true;
}

/* Finds the value start offset for an object key in a JSON payload, skipping string values so
 * e.g. `"type":"key","key":"G"` matches `"key":"G"` instead of the `"key"` value of `"type"`. */
bool json_find_value_pos(const std::string &json, const char *key, size_t &out_pos) {
    const size_t key_len = std::strlen(key);
    size_t i = 0u;
    while (i < json.size()) {
        if (json[i] != '"') {
            ++i;
            continue;
        }
        const size_t start = i + 1u;
        ++i;
        while (i < json.size() && json[i] != '"') {
            if (json[i] == '\\' && i + 1u < json.size()) ++i;
            ++i;
        }
        if (i >= json.size()) return false;
        const size_t len = i - start;
        ++i; /* past closing quote */
        size_t j = i;
        while (j < json.size() && (json[j] == ' ' || json[j] == '\t' || json[j] == '\r' || json[j] == '\n')) ++j;
        if (j < json.size() && json[j] == ':') {
            if (len == key_len && json.compare(start, len, key) == 0) {
                ++j;
                while (j < json.size() && (json[j] == ' ' || json[j] == '\t' || json[j] == '\r' || json[j] == '\n')) ++j;
                out_pos = j;
                return j < json.size();
            }
        }
    }
    return false;
}

bool json_extract_string(const std::string &json, const char *key, std::string &out) {
    size_t p = 0u;
    if (!json_find_value_pos(json, key, p)) return false;
    if (p >= json.size() || json[p] != '"') return false;
    ++p;
    std::string val;
    while (p < json.size() && json[p] != '"') {
        if (json[p] == '\\' && p + 1u < json.size()) {
            ++p;
            char esc = json[p];
            if (esc == 'n') val.push_back('\n');
            else if (esc == 'r') val.push_back('\r');
            else if (esc == 't') val.push_back('\t');
            else if (esc == 'u') {
                uint32_t cp = 0u, low = 0u;
                if (!parse_hex4(json, p + 1u, cp)) return false;
                p += 4u;
                if (cp >= 0xD800u && cp < 0xDC00u && json.compare(p + 1u, 2u, "\\u") == 0 &&
                    parse_hex4(json, p + 3u, low) && low >= 0xDC00u && low < 0xE000u) {
                    cp = 0x10000u + ((cp - 0xD800u) << 10u) + (low - 0xDC00u);
                    p += 6u;
                }
                append_utf8(val, cp);
            }
            else val.push_back(esc);
        } else {
            val.push_back(json[p]);
        }
        ++p;
    }
    if (p >= json.size()) return false;
    out = std::move(val);
    return true;
}

bool json_extract_double(const std::string &json, const char *key, double &out) {
    size_t p = 0u;
    if (!json_find_value_pos(json, key, p)) return false;
    char *endp = nullptr;
    double v = std::strtod(json.c_str() + p, &endp);
    if (endp == json.c_str() + p || !std::isfinite(v)) return false;
    out = v;
    return true;
}

bool json_extract_bool(const std::string &json, const char *key, bool &out) {
    size_t p = 0u;
    if (!json_find_value_pos(json, key, p)) return false;
    if (json.compare(p, 4u, "true") == 0) { out = true; return true; }
    if (json.compare(p, 5u, "false") == 0) { out = false; return true; }
    return false;
}

#ifdef _WIN32
uint32_t key_name_to_win32_vk(const std::string &name) noexcept {
    if (name.empty()) return 0u;
    std::string k = name;
    for (char &c : k) {
        if (c >= 'a' && c <= 'z') c = static_cast<char>(c - 'a' + 'A');
    }
    if (k.size() == 1u) {
        char c = k[0];
        if ((c >= '0' && c <= '9') || (c >= 'A' && c <= 'Z')) return static_cast<uint32_t>(c);
        if (c == '/') return VK_OEM_2;
        if (c == ' ') return VK_SPACE;
        if (c == '.') return VK_OEM_PERIOD;
        if (c == ',') return VK_OEM_COMMA;
        if (c == '-') return VK_OEM_MINUS;
    }
    if (k.rfind("KEY", 0) == 0 && k.size() == 4u && k[3] >= 'A' && k[3] <= 'Z') {
        return static_cast<uint32_t>(k[3]);
    }
    if (k.rfind("DIGIT", 0) == 0 && k.size() == 6u && k[5] >= '0' && k[5] <= '9') {
        return static_cast<uint32_t>(k[5]);
    }
    if (k[0] == 'F' && k.size() >= 2u && k.size() <= 3u) {
        int fn = std::atoi(k.c_str() + 1);
        if (fn >= 1 && fn <= 24) return static_cast<uint32_t>(VK_F1 + (fn - 1));
    }
    if (k == "ESCAPE" || k == "ESC") return VK_ESCAPE;
    if (k == "ENTER" || k == "RETURN") return VK_RETURN;
    if (k == "SPACE") return VK_SPACE;
    if (k == "TAB") return VK_TAB;
    if (k == "BACKSPACE") return VK_BACK;
    if (k == "DELETE" || k == "DEL") return VK_DELETE;
    if (k == "LEFT" || k == "ARROWLEFT") return VK_LEFT;
    if (k == "RIGHT" || k == "ARROWRIGHT") return VK_RIGHT;
    if (k == "UP" || k == "ARROWUP") return VK_UP;
    if (k == "DOWN" || k == "ARROWDOWN") return VK_DOWN;
    if (k == "SHIFT" || k == "LSHIFT" || k == "LEFTSHIFT") return VK_LSHIFT;
    if (k == "CTRL" || k == "CONTROL" || k == "LCTRL" || k == "LEFTCONTROL") return VK_LCONTROL;
    if (k == "ALT" || k == "LALT" || k == "LEFTALT") return VK_LMENU;
    if (k == "SLASH") return VK_OEM_2;
    return 0u;
}

/* GLFW key code (what mods use) to virtual key; 0 when there is none. */
uint32_t glfw_key_to_win32_vk(int32_t code) noexcept {
    for (uint32_t vk = 1u; vk < 255u; ++vk) {
        if (code > 0 && win32_vk_to_glfw_key(vk) == code) return vk;
    }
    return 0u;
}

std::vector<uint32_t> utf8_code_points(const std::string &text) {
    std::vector<uint32_t> out;
    for (size_t i = 0; i < text.size();) {
        const uint8_t b = static_cast<uint8_t>(text[i]);
        const size_t n = b < 0x80u ? 1u : (b >> 5u) == 0x6u ? 2u : (b >> 4u) == 0xEu ? 3u : (b >> 3u) == 0x1Eu ? 4u : 0u;
        if (n == 0u || i + n > text.size()) {
            ++i;
            continue;
        }
        uint32_t cp = n == 1u ? b : b & (0x7Fu >> n);
        for (size_t k = 1; k < n; ++k) cp = (cp << 6u) | (static_cast<uint8_t>(text[i + k]) & 0x3Fu);
        out.push_back(cp);
        i += n;
    }
    return out;
}

/* Middle of a widget in the UI tree, in GUI units, and its text. */
bool find_widget(const std::string &tree, const std::string &id, double &x, double &y, std::string &label) {
    const size_t at = tree.find("{\"id\":\"" + id + "\"");
    if (id.empty() || at == std::string::npos) return false;
    const size_t bounds = tree.find("\"bounds\":", at);
    if (bounds == std::string::npos) return false;
    json_extract_string(tree.substr(at, bounds - at), "label", label);
    const std::string rect = tree.substr(bounds, 160u);
    double bx = 0.0, by = 0.0, bw = 0.0, bh = 0.0;
    if (!json_extract_double(rect, "x", bx) || !json_extract_double(rect, "y", by) ||
        !json_extract_double(rect, "w", bw) || !json_extract_double(rect, "h", bh) || bw <= 0.0 || bh <= 0.0) {
        return false;
    }
    x = bx + bw * 0.5;
    y = by + bh * 0.5;
    return true;
}

bool is_safe_connect_host(const std::string &h) noexcept {
    if (h.empty() || h.size() > 128u) return false;
    for (char c : h) {
        bool ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') ||
                  (c >= '0' && c <= '9') || c == '.' || c == '-' || c == ':';
        if (!ok) return false;
    }
    return true;
}

bool trigger_bedrock_connect_uri(const std::string &host, uint16_t port) noexcept {
    if (!is_safe_connect_host(host) || port == 0u) return false;
    std::string uri = "minecraft://connect/?serverUrl=" + host + "&serverPort=" + std::to_string(port);
    std::wstring wuri(uri.begin(), uri.end());
    HINSTANCE res = ShellExecuteW(nullptr, L"open", wuri.c_str(), nullptr, nullptr, SW_SHOWNOACTIVATE);
    return reinterpret_cast<uintptr_t>(res) > 32u;
}
#endif

#ifdef _WIN32
/* Packs a full 256-byte FrameUbo matching RenderpearlWorldBridge.java + nebbia_volumetric.frag
 * with live Overworld atmosphere derived from Bedrock's world_day_time, rain_level, and fog medium. */
void populate_frame_ubo_256(
    FrameUbo256 &ubo,
    const GdkClientLiveState &cs,
    uint32_t fb_w,
    uint32_t fb_h,
    float elapsed_sec,
    float partial_tick,
    bool force_reversed_z_vp
) noexcept {
    ubo = FrameUbo256{};
    float vp[16]{};
    for (int col = 0; col < 4; ++col) {
        for (int row = 0; row < 4; ++row) {
            float sum = 0.0f;
            for (int k = 0; k < 4; ++k) {
                sum += cs.proj_cm[k * 4 + row] * cs.view_cm[col * 4 + k];
            }
            vp[col * 4 + row] = sum;
        }
    }
    const bool proj_is_fwd = detect_projection_forward_z(cs.proj_cm);
    if (force_reversed_z_vp && proj_is_fwd) {
        convert_forward_z_viewproj_to_reversed_z(vp, ubo.view_proj);
    } else {
        std::memcpy(ubo.view_proj, vp, sizeof(ubo.view_proj));
    }

    const ClientAtmosphere air = compute_client_atmosphere(cs);
    ubo.cam_pos_fov[0] = static_cast<float>(cs.cam_x);
    ubo.cam_pos_fov[1] = static_cast<float>(cs.cam_y);
    ubo.cam_pos_fov[2] = static_cast<float>(cs.cam_z);
    ubo.cam_pos_fov[3] = cs.fov_deg;
    ubo.viewport_time[0] = static_cast<float>(fb_w);
    ubo.viewport_time[1] = static_cast<float>(fb_h);
    ubo.viewport_time[2] = elapsed_sec;
    ubo.viewport_time[3] = partial_tick;
    ubo.cam_rot_rd[0] = cs.yaw;
    ubo.cam_rot_rd[1] = cs.pitch;
    ubo.cam_rot_rd[2] = air.render_distance;
    ubo.cam_rot_rd[3] = 0.0f;

    /* World light env (bytes 112..127) */
    ubo.light_env[0] = (1.0f - air.daylight) * 0.8f; /* skyDarken */
    ubo.light_env[1] = 0.05f;                        /* ambientFloor */
    ubo.light_env[2] = 0.0f;                         /* nightVision */
    ubo.light_env[3] = 0.5f;                         /* brightness */

    /* Fog, sky & weather (bytes 128..255), in the same units as the Java host */
    std::memcpy(ubo.fog_color, air.fog_color, sizeof(ubo.fog_color));
    std::memcpy(ubo.sky_color_sun, air.sky_color, sizeof(air.sky_color));
    ubo.sky_color_sun[3] = air.sun_angle;
    std::memcpy(ubo.sunrise_color, air.sunrise_color, sizeof(ubo.sunrise_color));

    ubo.fog_ranges[0] = air.fog_start;
    ubo.fog_ranges[1] = air.fog_end;
    ubo.fog_ranges[2] = air.fog_start;
    ubo.fog_ranges[3] = air.fog_end;

    ubo.sky_cloud_rain[0] = air.render_distance;
    ubo.sky_cloud_rain[1] = static_cast<float>(air.cloud_range) * 16.0f;
    ubo.sky_cloud_rain[2] = air.cloud_height;
    ubo.sky_cloud_rain[3] = 1.0f - air.rain; /* rainBrightness: 1 = clear */

    ubo.depth_far_time[0] = air.depth_far;
    ubo.depth_far_time[1] = air.depth_far;
    ubo.depth_far_time[2] = air.day_time01;
    ubo.depth_far_time[3] = air.star_brightness;

    ubo.sun_dir_moon[0] = -std::sin(air.sun_angle);
    ubo.sun_dir_moon[1] =  std::cos(air.sun_angle);
    ubo.sun_dir_moon[2] =  0.0f;
    ubo.sun_dir_moon[3] =  air.moon_angle;

    ubo.atmo_meta[0] = air.cloud_color_argb;
    ubo.atmo_meta[1] = static_cast<uint32_t>(air.render_distance / 16.0f) | (static_cast<uint32_t>(air.cloud_range) << 16u);
    ubo.atmo_meta[2] = air.fog_type;
    ubo.atmo_meta[3] = 0u;
}
#endif

} /* namespace */

bool ensure_bedrock_options_dx12(const std::string &options_txt_path, std::string &err_out) {
    if (options_txt_path.empty()) {
        err_out = "Empty options.txt path";
        return false;
    }
    fs::path p(options_txt_path);
    std::vector<std::string> lines;
    bool found_dx12 = false;
    if (fs::exists(p)) {
        std::ifstream ifs(p);
        std::string line;
        while (std::getline(ifs, line)) {
            if (!line.empty() && line.back() == '\r') line.pop_back();
            if (line.rfind("gfx_d3d12_enabled:", 0) == 0) {
                lines.push_back("gfx_d3d12_enabled:1");
                found_dx12 = true;
            } else {
                lines.push_back(std::move(line));
            }
        }
    }
    if (!found_dx12) {
        lines.push_back("gfx_d3d12_enabled:1");
    }

    std::error_code ec;
    if (p.has_parent_path()) fs::create_directories(p.parent_path(), ec);
    fs::path tmp = p;
    tmp += ".tmp";
    {
        std::ofstream ofs(tmp, std::ios::binary | std::ios::trunc);
        if (!ofs) {
            err_out = "Failed to open options.txt temp file: " + tmp.string();
            return false;
        }
        for (const auto &l : lines) {
            ofs << l << "\n";
        }
        if (!ofs) {
            err_out = "Failed to write options.txt";
            return false;
        }
    }
    fs::rename(tmp, p, ec);
    if (ec) {
        fs::remove(p, ec);
        ec.clear();
        fs::rename(tmp, p, ec);
        if (ec) {
            err_out = "Failed to replace options.txt: " + ec.message();
            return false;
        }
    }
    return true;
}

std::string bytes_to_lower_hex(const uint8_t *data, size_t len) {
    static constexpr char kHex[] = "0123456789abcdef";
    std::string out;
    out.resize(len * 2u);
    for (size_t i = 0; i < len; ++i) {
        out[i * 2u + 0u] = kHex[(data[i] >> 4u) & 0xFu];
        out[i * 2u + 1u] = kHex[data[i] & 0xFu];
    }
    return out;
}

bool validate_gdk_instance_no_reparse_children(const std::string &instance_dir, std::string &err_out) {
    if (instance_dir.empty()) return true;
#ifdef _WIN32
    fs::path root(instance_dir);
    for (const char *child : {"config", ".marrow"}) {
        fs::path cp = root / child;
        DWORD attrs = GetFileAttributesW(cp.c_str());
        if (attrs != INVALID_FILE_ATTRIBUTES && (attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0) {
            err_out = std::string("GDK instance child directory is a reparse point (MSYS_FILES_ERR_SYMLINK): ")
                    + cp.string();
            return false;
        }
    }
#else
    (void)err_out;
#endif
    return true;
}

GdkClientHost::~GdkClientHost() {
    stop();
}

void GdkClientHost::log_diag(const std::string &msg) const {
    std::lock_guard<std::mutex> lk(log_mu_);
    std::fprintf(stderr, "[marrow-gdk] %s\n", msg.c_str());
    if (!log_file_path_.empty()) {
        std::ofstream ofs(log_file_path_, std::ios::binary | std::ios::app);
        if (ofs) {
            ofs << "[marrow-gdk] " << msg << "\n";
        }
    }
}

void GdkClientHost::build_overlay_quads(
    uint32_t fb_w, uint32_t fb_h, float gui_scale,
    bool draw_status_pill, bool draw_fallback_modal,
    std::vector<Ui48Instance> &out_quads
) const {
    out_quads.clear();
    const float sc = (gui_scale > 0.25f) ? gui_scale : 1.0f;
    const float lw = static_cast<float>(fb_w) / sc;
    const float lh = static_cast<float>(fb_h) / sc;
    const uint16_t clip_x1 = static_cast<uint16_t>(std::min<float>(lw, 65535.0f));
    const uint16_t clip_y1 = static_cast<uint16_t>(std::min<float>(lh, 65535.0f));

    auto push_rect = [&](float x, float y, float w, float h,
                         uint8_t r, uint8_t g, uint8_t b, uint8_t a) {
        Ui48Instance q{};
        q.rect[0] = x; q.rect[1] = y; q.rect[2] = w; q.rect[3] = h;
        q.color[0] = r; q.color[1] = g; q.color[2] = b; q.color[3] = a;
        q.clip[0] = 0u; q.clip[1] = 0u; q.clip[2] = clip_x1; q.clip[3] = clip_y1;
        out_quads.push_back(q);
    };

    /* Subtle top-left Marrow Bedrock active status badge when no live mod HUD stream is active. */
    if (draw_status_pill && status_pill_visible_.load(std::memory_order_relaxed)) {
        push_rect(8.0f, 8.0f, 118.0f, 16.0f, 14u, 18u, 24u, 200u);
        push_rect(8.0f, 8.0f, 4.0f, 16.0f, 46u, 213u, 115u, 255u);
        push_rect(12.0f, 23.0f, 114.0f, 1.0f, 46u, 213u, 115u, 140u);
    }

    if (!draw_fallback_modal) return;
    bool modal_open = false;
    {
        std::lock_guard<std::mutex> lk(overlay_mu_);
        modal_open = overlay_.has_active_screen();
    }
    if (modal_open) {
        const float pw = std::min<float>(340.0f, lw - 32.0f);
        const float ph = std::min<float>(210.0f, lh - 32.0f);
        const float px = (lw - pw) * 0.5f;
        const float py = (lh - ph) * 0.5f;
        /* Fallback backdrop when an overlay screen is open without live MRHI UI output */
        push_rect(0.0f, 0.0f, lw, lh, 6u, 8u, 12u, 128u);
        push_rect(px - 2.0f, py - 2.0f, pw + 4.0f, ph + 4.0f, 46u, 213u, 115u, 220u);
        push_rect(px, py, pw, ph, 18u, 22u, 30u, 242u);
        push_rect(px, py, pw, 26.0f, 28u, 36u, 48u, 255u);
        push_rect(px + 12.0f, py + 40.0f, pw - 24.0f, 28.0f, 34u, 44u, 58u, 235u);
        push_rect(px + 12.0f, py + 76.0f, pw - 24.0f, 28.0f, 34u, 44u, 58u, 235u);
        push_rect(px + 12.0f, py + 112.0f, pw - 24.0f, 28.0f, 34u, 44u, 58u, 235u);
    }
}

void GdkClientHost::request_toggle_workbench() {
    bool open = false;
    {
        std::lock_guard<std::mutex> lk(overlay_mu_);
        open = overlay_.has_active_screen();
    }
    if (open) {
        pending_builtin_action_.store(2u, std::memory_order_release);
    } else {
        pending_builtin_action_.store(1u, std::memory_order_release);
    }
}

void GdkClientHost::request_close_builtin_screen() {
    pending_builtin_action_.store(2u, std::memory_order_release);
}

void GdkClientHost::toggle_hud_hidden() {
    bool next = !hud_hidden_.load(std::memory_order_relaxed);
    hud_hidden_.store(next, std::memory_order_relaxed);
    pending_hud_hidden_dirty_.store(true, std::memory_order_release);
}

void GdkClientHost::set_window_hidden(bool hidden) noexcept {
#ifdef _WIN32
    rd_hook_.set_window_hidden(hidden);
#else
    (void)hidden;
#endif
}

bool GdkClientHost::is_window_hidden() const noexcept {
#ifdef _WIN32
    return rd_hook_.is_window_hidden();
#else
    return false;
#endif
}

std::string GdkClientHost::current_ui_tree_json() {
    if (!started_ || !runtime_) return "{\"nodes\":[]}";
    if (cfg_.headless_warp) {
        std::lock_guard<std::timed_mutex> lk(dispatch_mu_);
        return runtime_->query_ui_tree_json();
    }
    std::unique_lock<std::mutex> lk(tree_mu_);
    uint64_t before = tree_seq_;
    want_tree_json_.store(true, std::memory_order_release);
    tree_cv_.wait_for(lk, std::chrono::milliseconds(250), [&]() { return tree_seq_ > before; });
    return cached_tree_json_;
}

void GdkClientHost::toggle_demo_overlay() {
    request_toggle_workbench();
}

void GdkClientHost::flush_pending_ui_actions_locked() {
    if (!runtime_) return;
    if (pending_hud_hidden_dirty_.exchange(false, std::memory_order_acq_rel)) {
        const bool hidden = hud_hidden_.load(std::memory_order_relaxed);
        marrow_lib_set_config_str(&runtime_->runtime_lib(), true, "hud.hidden", hidden ? "true" : "false");
        log_diag(std::string("HUD hidden toggled: ") + (hidden ? "true" : "false"));
    }
    uint32_t act = pending_builtin_action_.exchange(0u, std::memory_order_acq_rel);
    if (act == 1u) {
        /* Open real Marrow built-in Mod Workbench (SCREEN_WORKBENCH = 0xFF01).
         * Keep HF_MC_SCREEN_OPEN clear on this tick so rt_builtin_ui_tick opens it even
         * from the Bedrock title screen or pause menu. */
        pending_workbench_open_.store(true, std::memory_order_release);
        marrow_frame_set_u32(&runtime_->host_frame(), MARROW_HF_MC_SCREEN_OPEN, 0u);
        int32_t rc = marrow_lib_set_config_str(&runtime_->runtime_lib(), true, "marrow.ctl.ui.open_builtin", "0xFF01");
        if (rc == 0) {
            log_diag("Requested Marrow built-in Mod Workbench (0xFF01) via F9");
        } else {
            pending_workbench_open_.store(false, std::memory_order_release);
            std::lock_guard<std::mutex> lk(overlay_mu_);
            overlay_.push_screen(0xFF01u, "Marrow Bedrock Overlay", false, true, true);
            log_diag("Fallback MarrowOverlayScene opened (rc=" + std::to_string(rc) + ")");
        }
    } else if (act == 2u) {
        pending_workbench_open_.store(false, std::memory_order_release);
        marrow_lib_set_config_str(&runtime_->runtime_lib(), true, "marrow.ctl.ui.open_builtin", "close");
        {
            std::lock_guard<std::mutex> lk(overlay_mu_);
            overlay_.close_all();
        }
        uint32_t shown = marrow_frame_get_u32(&runtime_->host_frame(), MARROW_HF_MC_SCREEN_OPEN);
        marrow_frame_set_u32(&runtime_->host_frame(), MARROW_HF_MC_SCREEN_OPEN, shown & ~4u);
        log_diag("Closed Marrow built-in Mod Workbench");
    }
}

void GdkClientHost::sync_live_client_state_locked(uint64_t tick, bool publish_rings) {
    if (!runtime_) return;
    GdkClientLiveState cs{};
    const bool has_cs = (spi_ != nullptr) && spi_->get_live_client_state(cs);
    const float player_yaw = cs.yaw;
    const float player_pitch = cs.pitch;
#ifdef _WIN32
    if (!publish_rings && has_cs && has_frame_cam_) { /* render step: the camera this frame is drawn with */
        cs.x += frame_cam_.cam[0] - cs.cam_x;
        cs.y += frame_cam_.cam[1] - cs.cam_y;
        cs.z += frame_cam_.cam[2] - cs.cam_z;
        cs.cam_x = frame_cam_.cam[0];
        cs.cam_y = frame_cam_.cam[1];
        cs.cam_z = frame_cam_.cam[2];
        cs.yaw = frame_cam_.yaw;
        cs.pitch = frame_cam_.pitch;
        cs.fov_deg = frame_cam_.fov_deg;
        std::memcpy(cs.view_cm, frame_cam_.view_cm, sizeof(cs.view_cm));
        std::memcpy(cs.proj_cm, frame_cam_.proj_cm, sizeof(cs.proj_cm));
        cs.has_camera_matrices = true;
    }
#endif
    if (has_cs) {
        in_world_.store(cs.in_world, std::memory_order_relaxed);
        vanilla_menu_open_.store(cs.vanilla_menu_open, std::memory_order_relaxed);
    }

    bool modal_open = false;
    {
        std::lock_guard<std::mutex> lk(overlay_mu_);
        modal_open = overlay_.has_active_screen();
    }

    auto &f = runtime_->host_frame();
    if (has_cs) {
        last_cam_state_ = cs;
        if (cs.in_world) {
            const double cx = cs.has_camera_matrices ? cs.cam_x : cs.x;
            const double cy = cs.has_camera_matrices ? cs.cam_y : (cs.y + 1.62);
            const double cz = cs.has_camera_matrices ? cs.cam_z : cs.z;
            marrow_frame_set_u64(&f, MARROW_HF_LOCAL_PLAYER_ENTITY, cs.player_entity_id);
            marrow_frame_set_i32(&f, MARROW_HF_DIMENSION_ID, cs.dim);
            marrow_frame_set_f64(&f, MARROW_HF_CAM_POS + 0u, cx);
            marrow_frame_set_f64(&f, MARROW_HF_CAM_POS + 8u, cy);
            marrow_frame_set_f64(&f, MARROW_HF_CAM_POS + 16u, cz);
            marrow_frame_set_f32(&f, MARROW_HF_CAM_YAW, cs.yaw);
            marrow_frame_set_f32(&f, MARROW_HF_CAM_PITCH, cs.pitch);
            marrow_frame_set_f32(&f, MARROW_HF_FOV_DEG, cs.fov_deg);
            marrow_frame_set_i32(&f, MARROW_HF_PLAYER_BLOCK_POS + 0u, static_cast<int32_t>(std::floor(cs.x)));
            marrow_frame_set_i32(&f, MARROW_HF_PLAYER_BLOCK_POS + 4u, static_cast<int32_t>(std::floor(cs.y)));
            marrow_frame_set_i32(&f, MARROW_HF_PLAYER_BLOCK_POS + 8u, static_cast<int32_t>(std::floor(cs.z)));
            marrow_frame_set_u32(&f, MARROW_HF_TARGET_BLOCK_ID, cs.target_kind == 1u ? cs.target_block_state_id : 0u);
            if (f.bytes != nullptr) {
                f.bytes[MARROW_HF_TARGET_BLOCK_FACE] = cs.target_kind == 1u ? cs.target_face : 255u;
            }
            marrow_frame_set_u64(&f, MARROW_HF_TARGET_ENTITY_ID, cs.target_kind == 2u ? cs.target_entity : 0ULL);
            if (cs.has_camera_matrices && f.bytes != nullptr) {
                std::memcpy(f.bytes + MARROW_HF_GBUFFER_MV, cs.view_cm, 16u * sizeof(float));
                std::memcpy(f.bytes + MARROW_HF_GBUFFER_PROJ, cs.proj_cm, 16u * sizeof(float));
            }
            constexpr float kDegToRad = 3.14159265358979323846f / 180.0f;
            audio_.set_listener(cx, cy, cz, cs.yaw * kDegToRad);
        } else {
            marrow_frame_set_u64(&f, MARROW_HF_LOCAL_PLAYER_ENTITY, 0ULL);
            marrow_frame_set_i32(&f, MARROW_HF_DIMENSION_ID, 0);
            marrow_frame_set_f64(&f, MARROW_HF_CAM_POS + 0u, 0.0);
            marrow_frame_set_f64(&f, MARROW_HF_CAM_POS + 8u, 0.0);
            marrow_frame_set_f64(&f, MARROW_HF_CAM_POS + 16u, 0.0);
            marrow_frame_set_u32(&f, MARROW_HF_TARGET_BLOCK_ID, 0u);
            if (f.bytes != nullptr) {
                f.bytes[MARROW_HF_TARGET_BLOCK_FACE] = 255u;
            }
            marrow_frame_set_u64(&f, MARROW_HF_TARGET_ENTITY_ID, 0ULL);
        }
        if (cs.in_world != last_audio_connected_) {
            last_audio_connected_ = cs.in_world;
            if (!cs.in_world) {
                audio_.push_reset_all();
            }
            marrow_lib_set_config_str(&runtime_->runtime_lib(), true,
                                      "marrow.audio.connected",
                                      cs.in_world ? "true" : "false");
        }
    }

    if (has_cs) runtime_->publish_client_view(cs);

    const bool playing = has_cs && cs.in_world && !cs.vanilla_menu_open;
    const bool free_cursor = modal_open || (playing && input_.mod_wants_cursor());
#ifdef _WIN32
    if (!cfg_.headless_warp) rd_hook_.set_cursor_free(free_cursor);
#endif
    const bool grabbed = playing && !free_cursor;
    input_.set_cursor_grabbed(grabbed);
    marrow_frame_set_u32(&f, MARROW_HF_CURSOR_GRABBED, input_.cursor_grab_word());
    if (grabbed && !was_in_control_) load_key_bindings(); /* a menu just closed: the controls may have changed */
    was_in_control_ = grabbed;
    if (has_cs) input_.note_player(player_yaw, player_pitch, grabbed, &f);

    uint32_t screen_bits = 0u;
    if (modal_open) {
        /* Bit 0 (any screen open) | Bit 2 (RT_MC_SCREEN_MARROW = 4) */
        screen_bits = 1u | 4u;
    } else if (has_cs && cs.vanilla_menu_open && !pending_workbench_open_.load(std::memory_order_acquire)) {
        screen_bits = 1u;
    }
    marrow_frame_set_u32(&f, MARROW_HF_MC_SCREEN_OPEN, screen_bits);

    if (publish_rings && has_cs) {
        if (cs.in_world && !was_in_world_) {
            log_diag("Joined a world (dimension " + std::to_string(cs.dim) + ")");
            sim_world_game_time_ = 0u;
            spi_->on_client_world_joined();
            runtime_->on_client_world_joined(cs.dim, cs.world_id);
        } else if (cs.in_world && cs.dim != last_dim_) {
            log_diag("Entered dimension " + std::to_string(cs.dim));
            runtime_->on_client_dimension_changed(cs.dim);
        } else if (!cs.in_world && was_in_world_) {
            log_diag("Left the world");
            runtime_->on_client_world_left();
        }
        was_in_world_ = cs.in_world;
        last_dim_ = cs.dim;
        if (cs.in_world && !cs.vanilla_menu_open) {
            ++sim_world_game_time_;
        }
        uint64_t gtime = (cs.world_game_time > 0ULL && !cs.vanilla_menu_open)
            ? cs.world_game_time
            : sim_world_game_time_;
        uint64_t dtime = (cs.world_day_time > 0ULL || cs.world_game_time > 0ULL)
            ? cs.world_day_time
            : (sim_world_game_time_ % 24000ULL);
        runtime_->publish_world_metadata(
            cs.in_world ? cs.dim : 0,
            gtime,
            dtime,
            cs.rain_level,
            cs.thunder_level
        );
        runtime_->publish_entity_and_player_mirror(static_cast<uint32_t>(tick));
    }
}

void GdkClientHost::load_key_bindings() {
#ifdef _WIN32
    if (cfg_.headless_warp) return;
    /* The game keeps one options.txt per signed-in user; the one in use was written last. */
    wchar_t roaming[MAX_PATH]{};
    if (GetEnvironmentVariableW(L"APPDATA", roaming, MAX_PATH) == 0u) return;
    std::error_code ec;
    fs::path newest;
    fs::file_time_type newest_time{};
    for (fs::directory_iterator it(fs::path(roaming) / "Minecraft Bedrock" / "Users", ec), end; !ec && it != end;
         it.increment(ec)) {
        std::error_code file_ec;
        const fs::path file = it->path() / "games" / "com.mojang" / "minecraftpe" / "options.txt";
        const fs::file_time_type written = fs::last_write_time(file, file_ec);
        if (!file_ec && (newest.empty() || written > newest_time)) {
            newest = file;
            newest_time = written;
        }
    }
    if (newest.empty() || (newest == options_path_ && newest_time == options_time_)) return;
    std::ifstream in(newest, std::ios::binary);
    if (!in) return;
    const std::string text((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    ActionBindings bindings;
    bindings.apply_options(text);
    input_.set_bindings(std::move(bindings));
    options_path_ = newest;
    options_time_ = newest_time;
#endif
}

std::vector<uint8_t> GdkClientHost::capture_screenshot_png() {
#ifdef _WIN32
    if (cfg_.headless_warp && mrhi_.is_initialized()) {
        std::vector<Ui48Instance> quads;
        build_overlay_quads(cfg_.viewport_w, cfg_.viewport_h, cfg_.gui_scale, true, true, quads);
        const float clear[4] = {0.06f, 0.08f, 0.12f, 1.0f};
        std::vector<uint8_t> rgba, png;
        std::string err;
        float sc = (cfg_.gui_scale > 0.25f) ? cfg_.gui_scale : 1.0f;
        if (mrhi_.render_ui48_offscreen_and_capture(
                quads.data(), quads.size(),
                static_cast<float>(cfg_.viewport_w) / sc,
                static_cast<float>(cfg_.viewport_h) / sc,
                sc, clear, rgba, png, err)) {
            return png;
        }
        return {};
    }
    if (rd_hook_.is_attached()) {
        uint64_t before = rd_hook_.presented_frames();
        rd_hook_.request_screenshot();
        for (int i = 0; i < 50; ++i) {
            if (rd_hook_.presented_frames() > before) {
                auto png = rd_hook_.latest_screenshot_png();
                if (!png.empty()) return png;
            }
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        return rd_hook_.latest_screenshot_png();
    }
#endif
    return {};
}

bool GdkClientHost::start(const GdkClientConfig &cfg, std::string &err_out) {
    if (started_) return true;
    cfg_ = cfg;
    last_frame_ns_ = 0;
    start_frame_ns_ = static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch()
        ).count()
    );
    sim_world_game_time_ = 0;
    last_audio_connected_ = false;
    render_frames_.store(0u, std::memory_order_relaxed);
    world_draws_replayed_.store(0u, std::memory_order_relaxed);
    post_draws_replayed_.store(0u, std::memory_order_relaxed);
    last_cam_state_ = GdkClientLiveState{};
    frame_ui_streams_.clear();
    frame_world_streams_.clear();
    frame_post_streams_.clear();
    last_live_ui_streams_.clear();
    last_live_world_streams_.clear();
    last_live_post_streams_.clear();
    was_in_control_ = false;
    was_in_world_ = false;
    in_world_.store(false, std::memory_order_relaxed);
    vanilla_menu_open_.store(true, std::memory_order_relaxed);
    hud_hidden_.store(false, std::memory_order_relaxed);
    pending_hud_hidden_dirty_.store(false, std::memory_order_relaxed);
    pending_builtin_action_.store(0u, std::memory_order_relaxed);
    pending_workbench_open_.store(false, std::memory_order_relaxed);
    live_w_.store(cfg_.viewport_w, std::memory_order_relaxed);
    live_h_.store(cfg_.viewport_h, std::memory_order_relaxed);

#ifdef _WIN32
    /* Auto-discover Bedrock's built-in vanilla resource pack next to Minecraft.Windows.exe
     * when the caller did not specify one explicitly. */
    if (cfg_.bedrock_vanilla_rp_dir.empty()) {
        wchar_t exe_buf[MAX_PATH]{};
        DWORD n = GetModuleFileNameW(nullptr, exe_buf, MAX_PATH);
        if (n > 0 && n < MAX_PATH) {
            fs::path cand = fs::path(exe_buf).parent_path() / "data" / "resource_packs" / "vanilla";
            std::error_code ec;
            if (fs::exists(cand / "manifest.json", ec) || fs::exists(cand / "font" / "default8.png", ec)) {
                cfg_.bedrock_vanilla_rp_dir = cand.string();
            }
        }
    }
#endif

    if (!cfg_.instance_dir.empty()) {
        std::error_code ec;
        fs::path mdir = fs::path(cfg_.instance_dir) / ".marrow";
        fs::create_directories(mdir, ec);
        log_file_path_ = (mdir / "gdk_host.log").string();
    }
    log_diag("Starting standalone GdkClientHost");

    if (!validate_gdk_instance_no_reparse_children(cfg_.instance_dir, err_out)) {
        return false;
    }

    if (!cfg_.instance_dir.empty()) {
        fs::path opt = fs::path(cfg_.instance_dir) / "options.txt";
        if (!ensure_bedrock_options_dx12(opt.string(), err_out)) {
            return false;
        }
    }

    input_.set_viewport(static_cast<int32_t>(cfg_.viewport_w),
                        static_cast<int32_t>(cfg_.viewport_h),
                        cfg_.gui_scale);

    /* Allocate MAU1 audio + MAM1 mic rings and start standalone audio mixer. */
    if (!marrow_dual_ring_alloc(&audio_ring_, 131072u) ||
        !marrow_dual_ring_alloc(&mic_ring_, 65536u)) {
        err_out = "Failed to allocate audio/mic DualSpscRings";
        stop();
        return false;
    }
    audio_.start(cfg_.headless_warp, &audio_ring_, &mic_ring_);

#ifdef _WIN32
    if (cfg_.headless_warp) {
        if (!mrhi_.init_warp(cfg_.viewport_w, cfg_.viewport_h, DXGI_FORMAT_R8G8B8A8_UNORM, true, err_out)) {
            stop();
            return false;
        }
    } else if (cfg_.enable_renderdragon_hook) {
        /* Install D3D12/DXGI RTV+DSV hooks BEFORE loading .clot mods or fonts so we never miss
         * RenderDragon's initial scene target creation when many mods are loaded. */
        RenderDragonHookCallbacks rd_cb{};
        rd_cb.on_log = [this](const std::string &m) { log_diag("[rd] " + m); };
        rd_cb.on_attached = [this](ID3D12Device *dev, ID3D12CommandQueue *q, HWND /*hwnd*/,
                                   uint32_t w, uint32_t h, DXGI_FORMAT fmt) {
            live_d3d12_device_ = dev;
            live_d3d12_queue_ = q;
            live_w_.store(w, std::memory_order_relaxed);
            live_h_.store(h, std::memory_order_relaxed);
            input_.set_viewport(static_cast<int32_t>(w), static_cast<int32_t>(h), cfg_.gui_scale);
            std::string merr;
            if (!mrhi_.attach_live_device(dev, q, w, h, fmt, merr)) {
                log_diag("D3D12MrhiReplayer attach_live_device failed: " + merr);
            } else {
                log_diag("D3D12MrhiReplayer attached cleanly to live RenderDragon D3D12 device");
            }
        };
        rd_cb.on_resize = [this](uint32_t w, uint32_t h, DXGI_FORMAT fmt) {
            live_w_.store(w, std::memory_order_relaxed);
            live_h_.store(h, std::memory_order_relaxed);
            input_.set_viewport(static_cast<int32_t>(w), static_cast<int32_t>(h), cfg_.gui_scale);
            if (live_d3d12_device_ != nullptr && live_d3d12_queue_ != nullptr &&
                mrhi_.is_initialized() && mrhi_.rtv_format() != fmt) {
                std::string merr;
                mrhi_.attach_live_device(live_d3d12_device_, live_d3d12_queue_, w, h, fmt, merr);
            }
        };
        rd_cb.on_recent_cameras = [this](GdkCameraSample *out, size_t cap) -> size_t {
            return (started_.load(std::memory_order_acquire) && spi_) ? spi_->recent_client_cameras(out, cap) : 0u;
        };
        rd_cb.on_prepare_frame = [this](uint32_t w, uint32_t h, const GdkCameraSample *cam) -> uint32_t {
            return prepare_live_frame(w, h, cam);
        };
        rd_cb.on_resolve_depth = [this](ID3D12GraphicsCommandList *cl, ID3D12Resource *src, DXGI_FORMAT srv_fmt,
                                        uint32_t samples, bool fwd_z, D3D12_CPU_DESCRIPTOR_HANDLE dst,
                                        uint32_t w, uint32_t h) -> bool {
            return mrhi_.resolve_scene_depth_to_revz(cl, src, srv_fmt, samples, fwd_z, dst, w, h);
        };
        rd_cb.on_render_world = [this](const RenderDragonScene &scene) { render_live_world(scene); };
        rd_cb.on_render_post = [this](const RenderDragonScene &scene) { render_live_post(scene); };
        rd_cb.on_render_overlay = [this](ID3D12GraphicsCommandList *cl, uint32_t w, uint32_t h, DXGI_FORMAT /*fmt*/) {
            if (!started_.load(std::memory_order_acquire) || !mrhi_.is_initialized()) return;
            begin_live_gpu_frame(cl);

            bool drew_mod_ui = false;
            for (const auto &s : last_live_ui_streams_) {
                if (s.size() >= MARROW_MRHI_HEADER_BYTES) {
                    if (mrhi_.replay_mrhi_ui_stream_into_bound_target(cl, s.data(), s.size(), w, h) > 0) {
                        drew_mod_ui = true;
                    }
                }
            }
            std::vector<Ui48Instance> quads;
            build_overlay_quads(w, h, cfg_.gui_scale, !drew_mod_ui, !drew_mod_ui, quads);
            if (!quads.empty()) {
                float sc = (cfg_.gui_scale > 0.25f) ? cfg_.gui_scale : 1.0f;
                mrhi_.render_ui48_into_bound_target(
                    cl, quads.data(), quads.size(), w, h,
                    static_cast<float>(w) / sc, static_cast<float>(h) / sc, sc
                );
            }
        };
        rd_cb.on_wndproc = [this](HWND /*hwnd*/, UINT msg, WPARAM wp, LPARAM lp) -> bool {
            if (!started_.load(std::memory_order_acquire) || !runtime_) return false;
            if (msg == WM_KEYDOWN && wp == VK_F9 && ((lp & (1LL << 30)) == 0)) {
                request_toggle_workbench();
                return true;
            }
            bool modal = false;
            uint32_t modal_sid = 0u;
            {
                std::lock_guard<std::mutex> lk(overlay_mu_);
                modal = overlay_.has_active_screen();
                if (const auto *top = overlay_.top()) modal_sid = top->screen_id;
            }
            const bool mod_screen = !modal && input_.mod_wants_cursor() &&
                                    in_world_.load(std::memory_order_relaxed) &&
                                    !vanilla_menu_open_.load(std::memory_order_relaxed);
            const bool capture_all = modal || mod_screen;
            if (capture_all) {
                if (modal && msg == WM_KEYDOWN && wp == VK_ESCAPE && ((lp & (1LL << 30)) == 0) && modal_sid >= 0xFF00u) {
                    request_close_builtin_screen();
                    return true;
                }
                if (msg == WM_SETCURSOR) {
                    SetCursor(LoadCursorW(nullptr, reinterpret_cast<LPCWSTR>(IDC_ARROW)));
                    return true;
                }
                /* Block raw mouse camera deltas while Marrow's modal or mod screen is open. */
                if (msg == WM_INPUT) {
                    return true;
                }
            } else if (msg == WM_KEYDOWN && wp == VK_F1 && ((lp & (1LL << 30)) == 0) &&
                       in_world_.load(std::memory_order_relaxed) &&
                       !vanilla_menu_open_.load(std::memory_order_relaxed)) {
                toggle_hud_hidden();
                /* Return false so Bedrock also toggles its own native HUD on F1. */
            }
            const bool is_key_down = (msg == WM_KEYDOWN || msg == WM_SYSKEYDOWN);
            const bool is_key_up   = (msg == WM_KEYUP   || msg == WM_SYSKEYUP);
            const bool is_btn_down = (msg == WM_LBUTTONDOWN || msg == WM_RBUTTONDOWN || msg == WM_MBUTTONDOWN);
            const bool is_btn_up   = (msg == WM_LBUTTONUP   || msg == WM_RBUTTONUP   || msg == WM_MBUTTONUP);
            const bool is_sync_input = is_key_down || is_key_up || is_btn_down || is_btn_up ||
                                       msg == WM_CHAR || msg == WM_MOUSEWHEEL;
            const uint32_t vk = static_cast<uint32_t>(wp & 0xFFu);
            const int btn = (msg == WM_RBUTTONDOWN || msg == WM_RBUTTONUP) ? 1
                          : (msg == WM_MBUTTONDOWN || msg == WM_MBUTTONUP) ? 2 : 0;
            const bool key_seen_before = (is_key_down || is_key_up) && input_.is_key_seen_by_game(vk);
            const bool btn_seen_before = (is_btn_down || is_btn_up) && input_.is_button_seen_by_game(btn);

            bool consumed = input_.handle_wndproc_message(
                static_cast<uint32_t>(msg), static_cast<uint64_t>(wp), static_cast<int64_t>(lp),
                capture_all, &runtime_->host_frame()
            );

            /* Match Java's Mc264Adapter.dispatchInput: dispatch HOOK_INPUT synchronously on input
             * messages so mods calling Core.cancel_event() swallow Escape/Enter/clicks BEFORE Bedrock
             * opens its Pause Menu, Chat, or Marketplace underneath. */
            if (is_sync_input) {
                std::unique_lock<std::timed_mutex> lk(dispatch_mu_, std::chrono::milliseconds(50));
                if (lk.owns_lock() && input_.flush_events(runtime_->client_event_ring())) {
                    const uint32_t out_in = runtime_->dispatch_hook(MARROW_HOOK_INPUT);
                    input_.apply_input_out_flags(out_in);
                    if (!consumed && (out_in & MARROW_OUT_CANCEL_EVENT) != 0u) {
                        if (is_key_down) {
                            if (!key_seen_before) {
                                input_.mark_key_suppressed(vk);
                                consumed = true;
                            }
                        } else if (is_key_up) {
                            if (!key_seen_before) consumed = true;
                        } else if (is_btn_down) {
                            if (!btn_seen_before) {
                                input_.mark_button_suppressed(btn);
                                consumed = true;
                            }
                        } else if (is_btn_up) {
                            if (!btn_seen_before) consumed = true;
                        } else {
                            consumed = true;
                        }
                    }
                }
            }

            if (!consumed && !capture_all && input_.wants_input_capture() &&
                (msg == WM_LBUTTONDOWN || msg == WM_LBUTTONUP ||
                 msg == WM_RBUTTONDOWN || msg == WM_RBUTTONUP)) {
                consumed = true;
            }
            return consumed;
        };
        if (cfg_.start_hidden) {
            rd_hook_.set_window_hidden(true);
        }
        std::string rd_err;
        if (!rd_hook_.install(std::move(rd_cb), rd_err)) {
            log_diag("Warning: RenderDragon D3D12 hook install failed (continuing non-overlay): " + rd_err);
        }
    }
#endif

    BdsSpiConfig spi_cfg{};
    spi_cfg.target = PlatformTarget::WindowsGdk;
    spi_cfg.mc_version_code = BEDROCK_HOST_MC_CODE;
    spi_cfg.version_key = BEDROCK_HOST_SIGS_VERSION;
    spi_cfg.server_dir = cfg_.instance_dir;
    spi_cfg.world_dir = cfg_.world_dir;
    spi_cfg.sigs_toml_path = cfg_.sigs_toml_path;
    spi_ = std::make_unique<StandaloneBdsPlatformSpi>(std::move(spi_cfg));
    runtime_ = std::make_unique<BedrockHostRuntime>(*spi_);

#ifdef _WIN32
    mrhi_.set_item_icon_resolver(
        [this](uint64_t item_hash, uint32_t &out_w, uint32_t &out_h, std::vector<uint8_t> &out_rgba) -> bool {
            return runtime_ && runtime_->assets().resolve_item_icon_rgba8(item_hash, out_w, out_h, out_rgba);
        }
    );
#endif

    BedrockHostConfig rt_cfg{};
    rt_cfg.marrow_lib_path = cfg_.marrow_lib_path;
    rt_cfg.game_dir = cfg_.instance_dir;
    rt_cfg.world_dir = cfg_.world_dir;
    rt_cfg.clot_paths = cfg_.clot_paths;
    rt_cfg.is_server = false;
    rt_cfg.headless = cfg_.headless_warp;
    rt_cfg.enable_agent_http = cfg_.enable_agent_http;
    rt_cfg.agent_http_port = cfg_.agent_http_port;
    rt_cfg.mc_version_code = BEDROCK_HOST_MC_CODE;
    rt_cfg.vanilla_rp_dir = cfg_.bedrock_vanilla_rp_dir;
    rt_cfg.on_client_tick_cb = [this](uint64_t tick, float pt) { on_client_tick(tick, pt); };
    rt_cfg.on_mrhi_submit = [this](uint16_t flags, const uint8_t *stream, size_t len) {
        if (stream == nullptr || len < MARROW_MRHI_HEADER_BYTES) return;
        if ((flags & MARROW_MRHI_SUBMIT_FLAG_POST_GUI) != 0u) {
            frame_ui_streams_.emplace_back(stream, stream + len);
        } else if ((flags & MARROW_MRHI_SUBMIT_FLAG_COPY_SCENE_COLOR) != 0u) {
            frame_post_streams_.emplace_back(stream, stream + len);
        } else {
            frame_world_streams_.emplace_back(stream, stream + len);
        }
    };
    rt_cfg.on_mrhi_resource = [this](const MarrowMrhiResourceRecord &rec) {
        std::string rerr;
        mrhi_.process_resource_record(rec, rerr);
    };
    rt_cfg.on_open_screen = [this](uint32_t screen_id, bool open, const std::string &title) {
        pending_workbench_open_.store(false, std::memory_order_release);
        {
            std::lock_guard<std::mutex> lk(overlay_mu_);
            if (open) {
                overlay_.push_screen(screen_id, title.empty() ? "Marrow Screen" : title, false, true, true);
            } else {
                overlay_.pop_screen();
            }
        }
#ifdef _WIN32
        if (open) {
            ClipCursor(nullptr);
        }
#endif
        if (open) {
            log_diag("Marrow screen opened: screen_id=" + std::to_string(screen_id));
        } else {
            log_diag("Marrow screen closed");
        }
    };
    rt_cfg.screenshot_provider = [this]() { return capture_screenshot_png(); };
    rt_cfg.tree_provider = [this]() { return current_ui_tree_json(); };
    rt_cfg.bench_provider = [this]() -> std::string {
        if (!started_ || !runtime_) return "{\"ok\":true,\"mods\":[]}";
        if (cfg_.headless_warp) {
            std::lock_guard<std::timed_mutex> lk(dispatch_mu_);
            return runtime_->build_agent_bench_json();
        }
        std::unique_lock<std::mutex> lk(bench_mu_);
        uint64_t before = bench_seq_;
        want_bench_json_.store(true, std::memory_order_release);
        bench_cv_.wait_for(lk, std::chrono::milliseconds(250), [&]() { return bench_seq_ > before; });
        return cached_bench_json_;
    };
    rt_cfg.on_log = [this](const HostLogLine &line) { log_diag(format_log_line(line)); };
    rt_cfg.extra_state_json = [this]() -> std::string {
        bool open = false;
        std::string chunks;
        {
            std::lock_guard<std::mutex> lk(overlay_mu_);
            open = overlay_.has_active_screen();
            chunks = chunk_status_;
        }
        GdkClientLiveState cs{};
        bool has_cs = (spi_ != nullptr) && spi_->get_live_client_state(cs);
        std::ostringstream oss;
        oss << "\"in_world\":" << (in_world_.load(std::memory_order_relaxed) ? "true" : "false")
            << ",\"vanilla_menu_open\":" << (vanilla_menu_open_.load(std::memory_order_relaxed) ? "true" : "false")
            << ",\"window_hidden\":" << (is_window_hidden() ? "true" : "false")
            << ",\"overlay_open\":" << (open ? "true" : "false")
            << ",\"hud_hidden\":" << (is_hud_hidden() ? "true" : "false")
            << ",\"gui_scale\":" << cfg_.gui_scale
            << ",\"chunks\":" << chunks
            << ",\"sky\":{\"day_time\":" << cs.world_day_time
            << ",\"rain\":" << cs.rain_level << ",\"thunder\":" << cs.thunder_level
            << ",\"fog_type\":" << cs.camera_fog_type << ",\"from_game\":" << (cs.has_fog ? "true" : "false")
            << ",\"fog\":[" << cs.fog_color[0] << "," << cs.fog_color[1] << "," << cs.fog_color[2]
            << "],\"fog_range\":[" << cs.fog_start << "," << cs.fog_end << "]}"
            << ",\"viewport\":[" << live_w_.load(std::memory_order_relaxed)
            << "," << live_h_.load(std::memory_order_relaxed) << "]";
#ifdef _WIN32
        oss << ",\"presented_frames\":" << rd_hook_.presented_frames()
            << ",\"rd_attached\":" << (rd_hook_.is_attached() ? "true" : "false")
            << ",\"scene_passes\":" << rd_hook_.scene_passes()
            << ",\"input_isolated\":" << (rd_hook_.input_isolated() ? "true" : "false")
            << ",\"world_draws_replayed\":" << world_draws_replayed_.load(std::memory_order_relaxed)
            << ",\"post_draws_replayed\":" << post_draws_replayed_.load(std::memory_order_relaxed)
            << ",\"post_passes_compiled\":" << mrhi_.post_passes_compiled()
            << ",\"ringed_ubos\":" << mrhi_.ringed_ubo_count();
#endif
        oss << ",\"audio_streams\":" << audio_.active_stream_count()
            << ",\"audio_mixed_frames\":" << audio_.total_mixed_frames()
            << ",\"wasapi_active\":" << (audio_.wasapi_active() ? "true" : "false")
            << ",\"gdk_ontick_count\":" << client_ticks_.load(std::memory_order_relaxed);
        if (has_cs && cs.in_world) {
            const double cx = cs.has_camera_matrices ? cs.cam_x : cs.x;
            const double cy = cs.has_camera_matrices ? cs.cam_y : (cs.y + 1.62);
            const double cz = cs.has_camera_matrices ? cs.cam_z : cs.z;
            oss << ",\"dim\":" << cs.dim
                << ",\"cam\":[" << cx << "," << cy << "," << cz << "]"
                << ",\"yaw\":" << cs.yaw
                << ",\"pitch\":" << cs.pitch
                << ",\"fov_deg\":" << cs.fov_deg
                << ",\"has_camera_matrices\":" << (cs.has_camera_matrices ? "true" : "false")
                << ",\"target\":{\"kind\":" << static_cast<unsigned>(cs.target_kind)
                << ",\"face\":" << static_cast<unsigned>(cs.target_face)
                << ",\"block\":[" << cs.target_bx << "," << cs.target_by << "," << cs.target_bz << "]"
                << ",\"state\":" << cs.target_block_state_id << "}";
        }
        return oss.str();
    };
    rt_cfg.wait_handler = [this](const std::string &body) -> AgentHttpResponse {
        double frames_d = 1.0;
        double ms_d = 0.0;
        double timeout_d = 10000.0;
        bool has_frames = json_extract_double(body, "frames", frames_d);
        bool has_ms = json_extract_double(body, "ms", ms_d);
        json_extract_double(body, "timeout_ms", timeout_d);
        uint64_t timeout_ms = static_cast<uint64_t>(std::clamp(timeout_d, 50.0, 30000.0));

        if (has_ms && !has_frames) {
            uint64_t sleep_ms = static_cast<uint64_t>(std::clamp(ms_d, 1.0, 30000.0));
            std::this_thread::sleep_for(std::chrono::milliseconds(sleep_ms));
        } else {
            uint64_t wait_n = static_cast<uint64_t>(std::clamp(frames_d, 1.0, 600.0));
            auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(timeout_ms);
#ifdef _WIN32
            if (!cfg_.headless_warp && rd_hook_.is_attached()) {
                uint64_t target = rd_hook_.presented_frames() + wait_n;
                while (rd_hook_.presented_frames() < target && std::chrono::steady_clock::now() < deadline) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(8));
                }
            } else
#endif
            {
                uint64_t target = client_ticks() + wait_n;
                while (client_ticks() < target && std::chrono::steady_clock::now() < deadline) {
                    std::this_thread::sleep_for(std::chrono::milliseconds(8));
                }
            }
        }
        std::ostringstream oss;
        oss << "{\"ok\":true,\"in_world\":" << (in_world_.load(std::memory_order_relaxed) ? "true" : "false")
            << ",\"vanilla_menu_open\":" << (vanilla_menu_open_.load(std::memory_order_relaxed) ? "true" : "false")
            << ",\"window_hidden\":" << (is_window_hidden() ? "true" : "false")
            << ",\"client_ticks\":" << client_ticks();
#ifdef _WIN32
        oss << ",\"presented_frames\":" << rd_hook_.presented_frames();
#endif
        oss << "}";
        std::string s = oss.str();
        AgentHttpResponse r{200, "application/json", {}};
        r.body.assign(s.begin(), s.end());
        return r;
    };
    rt_cfg.act_handler = [this](const std::string &body) -> AgentHttpResponse {
        std::string type;
        json_extract_string(body, "type", type);
        bool action_ok = true;
        std::string detail = type.empty() ? "noop" : type;

        if (type == "mod_reload") {
            double slot_d = -1.0;
            std::string rel_path;
            bool has_slot = json_extract_double(body, "slot", slot_d);
            bool has_path = json_extract_string(body, "path", rel_path);
            if (!has_slot || slot_d < 0.0 || slot_d >= 256.0 || !has_path ||
                !BedrockHostRuntime::is_safe_dev_rel_path(rel_path)) {
                std::string bad = "{\"ok\":false,\"error\":\"invalid slot or unsafe mod_reload path\"}";
                AgentHttpResponse r{400, "application/json", {}};
                r.body.assign(bad.begin(), bad.end());
                return r;
            }
            uint32_t slot = static_cast<uint32_t>(slot_d);
            if (cfg_.headless_warp || !rd_hook_.is_attached()) {
                std::string rerr;
                bool rok = false;
                {
                    std::lock_guard<std::timed_mutex> dlk(dispatch_mu_);
                    rok = runtime_ && runtime_->reload_mod_slot(slot, rel_path, rerr);
                }
                std::string msg = rok
                    ? ("{\"ok\":true,\"slot\":" + std::to_string(slot) + ",\"message\":\"reloaded\"}")
                    : ("{\"ok\":false,\"error\":\"" + rerr + "\"}");
                AgentHttpResponse r{rok ? 200 : 400, "application/json", {}};
                r.body.assign(msg.begin(), msg.end());
                return r;
            }
            auto req = std::make_shared<PendingClientReload>();
            req->slot = slot;
            req->rel_path = rel_path;
            {
                std::lock_guard<std::mutex> rlk(reload_mu_);
                pending_reload_ = req;
            }
            std::unique_lock<std::mutex> rlk(reload_mu_);
            bool finished = reload_cv_.wait_for(rlk, std::chrono::milliseconds(3000),
                                                [&]() { return req->done; });
            if (!finished) {
                std::string err = "{\"ok\":false,\"error\":\"mod_reload timed out waiting for render frame\"}";
                AgentHttpResponse r{500, "application/json", {}};
                r.body.assign(err.begin(), err.end());
                return r;
            }
            std::string msg = req->ok
                ? ("{\"ok\":true,\"slot\":" + std::to_string(slot) + ",\"message\":\"reloaded\"}")
                : ("{\"ok\":false,\"error\":\"" + req->error + "\"}");
            AgentHttpResponse r{req->ok ? 200 : 400, "application/json", {}};
            r.body.assign(msg.begin(), msg.end());
            return r;
        }
        if (type == "toggle_overlay" || body.find("toggle_overlay") != std::string::npos) {
            toggle_demo_overlay();
        } else if (type == "set_config") {
            std::string key, value;
            action_ok = json_extract_string(body, "key", key) && json_extract_string(body, "value", value);
            if (action_ok) runtime_->queue_config(std::move(key), std::move(value));
        } else if (type == "toggle_hud") {
            toggle_hud_hidden();
        } else if (type == "hide_badge" || body.find("hide_badge") != std::string::npos) {
            status_pill_visible_.store(false, std::memory_order_relaxed);
        } else if (type == "show_badge" || body.find("show_badge") != std::string::npos) {
            status_pill_visible_.store(true, std::memory_order_relaxed);
#ifdef _WIN32
        } else if (type == "window_hide") {
            set_window_hidden(true);
        } else if (type == "frame_trace") {
            const fs::path out = fs::path(cfg_.instance_dir) / ".marrow" / "dev" / "frame_trace.txt";
            detail = "frame_trace:" + out.generic_string();
            rd_hook_.request_frame_trace(out.string());
        } else if (type == "window_show") {
            set_window_hidden(false);
        } else if (type == "connect") {
            std::string host = "127.0.0.1";
            double port_d = 19142.0;
            json_extract_string(body, "host", host);
            json_extract_double(body, "port", port_d);
            uint16_t port = static_cast<uint16_t>(std::clamp(port_d, 1.0, 65535.0));
            action_ok = trigger_bedrock_connect_uri(host, port);
            detail = "connect:" + host + ":" + std::to_string(port);
            log_diag(std::string("POST /act ") + detail + (action_ok ? " ok" : " failed"));
        } else if (type == "key") {
            std::string key_name;
            std::string act = "tap";
            double hold_ms_d = 0.0;
            json_extract_string(body, "key", key_name);
            json_extract_string(body, "action", act);
            json_extract_double(body, "hold_ms", hold_ms_d);
            if (key_name == "F9" || key_name == "f9") {
                toggle_demo_overlay();
            } else if (key_name == "F1" || key_name == "f1") {
                toggle_hud_hidden();
                rd_hook_.post_synthetic_key(VK_F1, 0);
            } else {
                double code = 0.0;
                uint32_t vk = key_name_to_win32_vk(key_name);
                if (key_name.empty() && json_extract_double(body, "code", code)) {
                    vk = glfw_key_to_win32_vk(static_cast<int32_t>(code));
                }
                if (vk != 0u) {
                    if (act == "down") {
                        action_ok = rd_hook_.post_synthetic_key(vk, 1);
                    } else if (act == "up") {
                        action_ok = rd_hook_.post_synthetic_key(vk, 2);
                    } else if (hold_ms_d > 0.0) {
                        action_ok = rd_hook_.post_synthetic_key(vk, 1);
                        std::this_thread::sleep_for(std::chrono::milliseconds(
                            static_cast<uint64_t>(std::clamp(hold_ms_d, 10.0, 5000.0))));
                        rd_hook_.post_synthetic_key(vk, 2);
                    } else {
                        action_ok = rd_hook_.post_synthetic_key(vk, 0);
                    }
                } else {
                    action_ok = false;
                }
            }
        } else if (type == "slot") {
            double slot_d = 0.0;
            if (json_extract_double(body, "slot", slot_d)) {
                int s = static_cast<int>(std::clamp(slot_d, 0.0, 8.0));
                action_ok = rd_hook_.post_synthetic_key(static_cast<uint32_t>('1' + s), 0);
            } else {
                action_ok = false;
            }
        } else if (type == "look") {
            double dx = 0.0, dy = 0.0;
            json_extract_double(body, "dx", dx);
            json_extract_double(body, "dy", dy);
            action_ok = rd_hook_.post_synthetic_look(static_cast<int>(dx), static_cast<int>(dy));
        } else if (std::string id; (type == "click" || type == "text") && json_extract_string(body, "id", id)) {
            /* Like on Java, a widget can be named. The click is a real one: it only works if the widget can be hit. */
            const double scale = static_cast<double>(cfg_.gui_scale);
            double wx = 0.0, wy = 0.0;
            std::string value, before;
            action_ok = find_widget(current_ui_tree_json(), id, wx, wy, before) &&
                        (type == "click" || json_extract_string(body, "value", value) ||
                         json_extract_string(body, "text", value));
            if (action_ok) {
                const int32_t px = static_cast<int32_t>(std::llround(wx * scale));
                const int32_t py = static_cast<int32_t>(std::llround(wy * scale));
                /* Widgets see the cursor one frame before the click; keep the click inside Marrow UI
                 * instead of injecting a raw GameInput press into Bedrock behind it. */
                rd_hook_.post_synthetic_mouse_move(px, py);
                current_ui_tree_json();
                action_ok = rd_hook_.post_synthetic_click(px, py, 0, 1, true, false);
                std::this_thread::sleep_for(std::chrono::milliseconds(35));
                rd_hook_.post_synthetic_click(px, py, 0, 2, false, false);
            }
            if (action_ok && type == "text") {
                for (int i = 0; i < 20 && !input_.wants_text_input(); ++i) current_ui_tree_json();
                action_ok = input_.wants_text_input();
                if (action_ok) { /* replaces what is there */
                    rd_hook_.post_synthetic_key(VK_END, 0);
                    current_ui_tree_json();
                    for (size_t n = utf8_code_points(before).size(); n > 0u; --n) rd_hook_.post_synthetic_key(VK_BACK, 0);
                    current_ui_tree_json();
                    for (uint32_t cp : utf8_code_points(value)) rd_hook_.post_synthetic_char(cp);
                }
            }
        } else if (type == "scroll") {
            double x_d = static_cast<double>(live_w_.load(std::memory_order_relaxed)) * 0.5;
            double y_d = static_cast<double>(live_h_.load(std::memory_order_relaxed)) * 0.5;
            double dy_d = 0.0;
            json_extract_double(body, "x", x_d);
            json_extract_double(body, "y", y_d);
            const int32_t px = static_cast<int32_t>(std::llround(x_d));
            const int32_t py = static_cast<int32_t>(std::llround(y_d));
            action_ok = json_extract_double(body, "dy", dy_d) && rd_hook_.post_synthetic_mouse_move(px, py) &&
                        rd_hook_.post_synthetic_scroll(px, py, static_cast<float>(dy_d));
        } else if (type == "click" || type == "mouse_move") {
            double x_d = static_cast<double>(live_w_.load(std::memory_order_relaxed)) * 0.5;
            double y_d = static_cast<double>(live_h_.load(std::memory_order_relaxed)) * 0.5;
            bool logical = false;
            std::string btn_s = "left";
            std::string act = "click";
            double hold_ms_d = 0.0;
            bool has_x = json_extract_double(body, "x", x_d);
            bool has_y = json_extract_double(body, "y", y_d);
            json_extract_bool(body, "logical", logical);
            json_extract_string(body, "button", btn_s);
            json_extract_string(body, "action", act);
            json_extract_double(body, "hold_ms", hold_ms_d);
            if (logical) {
                x_d *= static_cast<double>(cfg_.gui_scale);
                y_d *= static_cast<double>(cfg_.gui_scale);
            }
            int32_t px = static_cast<int32_t>(std::llround(x_d));
            int32_t py = static_cast<int32_t>(std::llround(y_d));
            if (type == "mouse_move") {
                action_ok = rd_hook_.post_synthetic_mouse_move(px, py);
            } else {
                int btn = (btn_s == "right") ? 1 : (btn_s == "middle" ? 2 : 0);
                bool move_first = has_x || has_y;
                if (act == "down") {
                    action_ok = rd_hook_.post_synthetic_click(px, py, btn, 1, move_first);
                } else if (act == "up") {
                    action_ok = rd_hook_.post_synthetic_click(px, py, btn, 2, move_first);
                } else if (hold_ms_d > 0.0) {
                    action_ok = rd_hook_.post_synthetic_click(px, py, btn, 1, move_first);
                    std::this_thread::sleep_for(std::chrono::milliseconds(
                        static_cast<uint64_t>(std::clamp(hold_ms_d, 10.0, 5000.0))));
                    rd_hook_.post_synthetic_click(px, py, btn, 2, false);
                } else {
                    action_ok = rd_hook_.post_synthetic_click(px, py, btn, 1, move_first);
                    std::this_thread::sleep_for(std::chrono::milliseconds(35));
                    rd_hook_.post_synthetic_click(px, py, btn, 2, false);
                }
            }
        } else if (type == "text" || type == "type_text") {
            std::string txt;
            if (json_extract_string(body, "text", txt)) {
                for (uint32_t cp : utf8_code_points(txt)) rd_hook_.post_synthetic_char(cp);
            } else {
                action_ok = false;
            }
        } else if (type == "quit") {
            action_ok = rd_hook_.post_close_window();
#endif
        } else if (body.find("\"F9\"") != std::string::npos) {
            toggle_demo_overlay();
        }

        bool open = false;
        {
            std::lock_guard<std::mutex> lk(overlay_mu_);
            open = overlay_.has_active_screen();
        }
        std::ostringstream oss;
        oss << "{\"ok\":" << (action_ok ? "true" : "false")
            << ",\"action\":\"" << detail << "\""
            << ",\"overlay_open\":" << (open ? "true" : "false")
            << ",\"window_hidden\":" << (is_window_hidden() ? "true" : "false")
            << ",\"in_world\":" << (in_world_.load(std::memory_order_relaxed) ? "true" : "false")
            << ",\"client_ticks\":" << client_ticks() << "}";
        std::string resp_s = oss.str();
        AgentHttpResponse r{action_ok ? 200 : 400, "application/json", {}};
        r.body.assign(resp_s.begin(), resp_s.end());
        return r;
    };

    if (!runtime_->start(rt_cfg, err_out)) {
        log_diag("BedrockHostRuntime start failed: " + err_out);
        stop();
        return false;
    }

    if (auto *bds_spi = dynamic_cast<StandaloneBdsPlatformSpi *>(spi_.get())) {
        std::string hooked, unhooked;
        for (const auto &h : bds_spi->resolved_hook_ids()) {
            if (!hooked.empty()) hooked += ", ";
            hooked += h;
        }
        for (const auto &u : bds_spi->unresolved_hook_ids()) {
            if (!unhooked.empty()) unhooked += ", ";
            unhooked += u;
        }
        log_diag("GDK binary hooks resolved=[" + hooked + "] unresolved=[" + unhooked + "]");
    }

    /* Register MAU1/MAM1 rings with runtime and start disconnected until world join. */
    marrow_lib_register_ring_desc(&runtime_->runtime_lib(), MARROW_CFG_AUDIO_CMD_RING,
                                  audio_ring_.base, MARROW_RING_HEADER_BYTES + audio_ring_.capacity);
    marrow_lib_register_ring_desc(&runtime_->runtime_lib(), MARROW_CFG_AUDIO_MIRROR_RING,
                                  mic_ring_.base, MARROW_RING_HEADER_BYTES + mic_ring_.capacity);
    marrow_lib_set_config_str(&runtime_->runtime_lib(), true, "marrow.audio.connected", "false");

    /* Wire MarrowOverlayScene callbacks to Win32InputBridge. */
    OverlaySceneHooks oh{};
    oh.set_cursor_grabbed = [this](bool grabbed) { input_.set_cursor_grabbed(grabbed); };
    oh.release_all_held_keys = [this]() {
        if (runtime_) {
            input_.release_all_keys(&runtime_->host_frame());
        }
    };
    overlay_.set_hooks(std::move(oh));

    /* Auto-load Bedrock ASCII bitmap font:
     * 1. Bedrock's authentic `data/fonts/Mojangles.ttf` rasterized at 256x256 (16x16 cells + CP437 symbols)
     * 2. Fallback: `font/default8.png` (loose or from `__brarchive/font.brarchive`), automatically
     *    repacking Bedrock's 12-px row pitch into standard 16x16 8-px cells
     * Plus `texts/en_US.lang` -> MLC2 localization when non-empty. */
    bool font_pushed = false;
    if (!cfg_.bedrock_vanilla_rp_dir.empty()) {
        runtime_->assets().set_vanilla_rp_dir(cfg_.bedrock_vanilla_rp_dir);
#ifdef _WIN32
        {
            fs::path mojangles_ttf = fs::path(cfg_.bedrock_vanilla_rp_dir).parent_path().parent_path() / "fonts" / "Mojangles.ttf";
            auto png = rasterize_mojangles_ttf_to_ascii_png(mojangles_ttf);
            if (!png.empty() && push_vanilla_ascii_font_png(png.data(), png.size())) {
                font_pushed = true;
                log_diag("Rasterized Bedrock Mojangles.ttf to 256x256 ASCII font PNG (" + std::to_string(png.size()) + " B)");
            }
        }
#endif
        if (!font_pushed) {
            std::vector<uint8_t> font_bytes;
            if (runtime_->assets().read_vanilla_rp_file("font/default8.png", font_bytes) && !font_bytes.empty()) {
                uint32_t fw = 0, fh = 0;
                auto norm_png = normalize_bedrock_default8_png(font_bytes.data(), font_bytes.size(), fw, fh);
                if (!norm_png.empty() && push_vanilla_ascii_font_png(norm_png.data(), norm_png.size())) {
                    font_pushed = true;
                    log_diag("Loaded normalized vanilla font/default8.png (" + std::to_string(fw) + "x" +
                             std::to_string(fh) + ", " + std::to_string(norm_png.size()) + " B)");
                }
            }
        }
        std::vector<uint8_t> lang_bytes;
        if (runtime_->assets().read_vanilla_rp_file("texts/en_US.lang", lang_bytes) && !lang_bytes.empty()) {
            std::string lang_txt(reinterpret_cast<const char *>(lang_bytes.data()), lang_bytes.size());
            auto kv = BedrockAssetTranslator::parse_bedrock_lang_to_java_keys(lang_txt);
            if (!kv.empty()) {
                runtime_->publish_host_locale_mlc2("en_us", kv);
            }
        }
    }
#ifdef _WIN32
    if (!font_pushed && !cfg_.headless_warp) {
        wchar_t exe_buf[MAX_PATH]{};
        DWORD n = GetModuleFileNameW(nullptr, exe_buf, MAX_PATH);
        if (n > 0 && n < MAX_PATH) {
            fs::path mojangles_ttf = fs::path(exe_buf).parent_path() / "data" / "fonts" / "Mojangles.ttf";
            auto png = rasterize_mojangles_ttf_to_ascii_png(mojangles_ttf);
            if (!png.empty() && push_vanilla_ascii_font_png(png.data(), png.size())) {
                log_diag("Rasterized exe-relative Mojangles.ttf to 256x256 ASCII font PNG (" + std::to_string(png.size()) + " B)");
            }
        }
    }
#endif

    started_.store(true, std::memory_order_release);

    log_diag("GdkClientHost started (agent_port=" + std::to_string(runtime_->agent_http_port()) + ")");
    return true;
}

void GdkClientHost::stop() noexcept {
    started_.store(false, std::memory_order_release);
#ifdef _WIN32
    rd_hook_.uninstall();
    live_d3d12_device_ = nullptr;
    live_d3d12_queue_ = nullptr;
#endif
    {
        std::lock_guard<std::mutex> lk(overlay_mu_);
        overlay_.close_all();
    }
    if (runtime_) {
        runtime_->stop();
        runtime_.reset();
    }
    spi_.reset();
#ifdef _WIN32
    mrhi_.shutdown();
#endif
    audio_.stop();
    marrow_dual_ring_free(&audio_ring_);
    marrow_dual_ring_free(&mic_ring_);
}

#ifdef _WIN32
void GdkClientHost::begin_live_gpu_frame(ID3D12GraphicsCommandList *cl) {
    if (frame_gpu_begun_) return;
    mrhi_.begin_live_ui_frame();
    mrhi_.sync_dirty_textures_to_cmd_list(cl);
    frame_gpu_begun_ = true;
}

uint32_t GdkClientHost::prepare_live_frame(uint32_t w, uint32_t h, const GdkCameraSample *cam) {
    if (!mrhi_.is_initialized()) return 0u;
    frame_gpu_begun_ = false;
    has_frame_cam_ = (cam != nullptr);
    if (cam != nullptr) frame_cam_ = *cam;

    if (started_.load(std::memory_order_acquire) && runtime_) {
        /* Mods build their draws relative to the camera, so they must run once for every frame. A client
         * tick on the main thread can hold the lock for a moment; if it takes too long, the previous
         * draws are shown again from where the camera is now. */
        std::unique_lock<std::timed_mutex> lk(dispatch_mu_, std::chrono::milliseconds(8));
        if (lk.owns_lock()) {
            step_render_frame_locked(w, h, false);
            last_live_ui_streams_ = std::move(frame_ui_streams_);
            last_live_world_streams_ = std::move(frame_world_streams_);
            last_live_post_streams_ = std::move(frame_post_streams_);
            frame_ui_streams_.clear();
            frame_world_streams_.clear();
            frame_post_streams_.clear();
            if (has_frame_cam_) stream_cam_ = frame_cam_;
        }
    } else if (started_.load(std::memory_order_acquire)) {
        MrhiFramePacket latest{};
        if (mrhi_.consume_latest_frame_packet(latest)) {
            last_live_ui_streams_ = std::move(latest.ui_streams);
            if (!latest.ui_stream.empty()) last_live_ui_streams_.push_back(std::move(latest.ui_stream));
            last_live_world_streams_.clear();
            if (!latest.world_stream.empty()) last_live_world_streams_.push_back(std::move(latest.world_stream));
            last_live_post_streams_.clear();
            if (!latest.post_stream.empty()) last_live_post_streams_.push_back(std::move(latest.post_stream));
            if (has_frame_cam_) stream_cam_ = frame_cam_;
        }
    }
    if (!started_.load(std::memory_order_acquire) || !has_frame_cam_ || !in_world_.load(std::memory_order_relaxed)) {
        return 0u;
    }
    return (!last_live_world_streams_.empty() ? kSceneWorkWorld : 0u) |
           (!last_live_post_streams_.empty() ? kSceneWorkPost : 0u);
}

void GdkClientHost::fill_live_frame_ubo(const RenderDragonScene &scene, bool reversed_z, FrameUbo256 &out) {
    GdkClientLiveState cs = last_cam_state_; /* time of day, weather, medium */
    cs.cam_x = stream_cam_.cam[0];
    cs.cam_y = stream_cam_.cam[1];
    cs.cam_z = stream_cam_.cam[2];
    cs.yaw = frame_cam_.yaw;
    cs.pitch = frame_cam_.pitch;
    cs.fov_deg = frame_cam_.fov_deg;
    std::memcpy(cs.view_cm, frame_cam_.view_cm, sizeof(cs.view_cm));
    std::memcpy(cs.proj_cm, frame_cam_.proj_cm, sizeof(cs.proj_cm));
    /* The draws are relative to the camera they were built for: shift them if this frame's differs. */
    for (int row = 0; row < 3; ++row) {
        float shift = 0.0f;
        for (int k = 0; k < 3; ++k) {
            shift += cs.view_cm[k * 4 + row] * static_cast<float>(stream_cam_.cam[k] - frame_cam_.cam[k]);
        }
        cs.view_cm[12 + row] += shift;
    }
    const float elapsed_s = (last_frame_ns_ > start_frame_ns_)
        ? static_cast<float>(static_cast<double>(last_frame_ns_ - start_frame_ns_) * 1.0e-9)
        : 0.0f;
    populate_frame_ubo_256(out, cs, scene.width, scene.height, elapsed_s, 0.0f, reversed_z);
}

void GdkClientHost::render_live_world(const RenderDragonScene &scene) {
    begin_live_gpu_frame(scene.cl);
    mrhi_.set_scene_target(scene.color_format, scene.samples);
    FrameUbo256 ubo{};
    fill_live_frame_ubo(scene, !scene.depth_forward_z, ubo);
    for (const auto &s : last_live_world_streams_) {
        if (s.size() < MARROW_MRHI_HEADER_BYTES) continue;
        const int32_t drawn = mrhi_.replay_mrhi_world_stream_into_bound_target(
            scene.cl, ubo, scene.depth_forward_z, scene.dsv_format,
            s.data(), s.size(), scene.width, scene.height
        );
        if (drawn > 0) world_draws_replayed_.fetch_add(static_cast<uint64_t>(drawn), std::memory_order_relaxed);
    }
}

void GdkClientHost::render_live_post(const RenderDragonScene &scene) {
    begin_live_gpu_frame(scene.cl);
    mrhi_.set_scene_target(scene.color_format, scene.samples);
    FrameUbo256 ubo{};
    fill_live_frame_ubo(scene, true, ubo);
    const uint64_t compiled_before = mrhi_.post_passes_compiled();
    for (const auto &s : last_live_post_streams_) {
        if (s.size() < MARROW_MRHI_HEADER_BYTES) continue;
        const int32_t drawn = mrhi_.replay_mrhi_post_stream_into_bound_target(
            scene.cl, scene.color, scene.rtv, scene.revz_depth, ubo,
            s.data(), s.size(), scene.width, scene.height
        );
        if (drawn > 0) post_draws_replayed_.fetch_add(static_cast<uint64_t>(drawn), std::memory_order_relaxed);
    }
    if (mrhi_.post_passes_compiled() > compiled_before) {
        log_diag("Compiled SPIR-V post pass(es): total=" + std::to_string(mrhi_.post_passes_compiled()));
    }
    const std::string perr = mrhi_.last_post_compile_error();
    if (!perr.empty() && perr != last_logged_post_error_) {
        last_logged_post_error_ = perr;
        log_diag("Post-pass compile error: " + perr);
    }
}
#endif

void GdkClientHost::step_render_frame_locked(uint32_t cur_w, uint32_t cur_h, bool publish_mailbox) {
    const uint64_t fidx = render_frames_.fetch_add(1u, std::memory_order_relaxed) + 1u;
    const uint64_t now_ns = static_cast<uint64_t>(
        std::chrono::duration_cast<std::chrono::nanoseconds>(
            std::chrono::steady_clock::now().time_since_epoch()
        ).count()
    );
    float dt_sec = 0.0166667f;
    if (!cfg_.headless_warp && last_frame_ns_ != 0u && now_ns > last_frame_ns_) {
        double raw = static_cast<double>(now_ns - last_frame_ns_) * 1.0e-9;
        if (raw >= 0.0005 && raw <= 0.25) {
            dt_sec = static_cast<float>(raw);
        } else if (raw > 0.25) {
            dt_sec = 0.25f;
        }
    }
    last_frame_ns_ = now_ns;

    auto &f = runtime_->host_frame();
    marrow_frame_set_u64(&f, MARROW_HF_FRAME_INDEX, fidx);
    marrow_frame_set_u64(&f, MARROW_HF_WALL_TIME_NS, now_ns);
    marrow_frame_set_f32(&f, MARROW_HF_DT_SEC, dt_sec);
    marrow_frame_set_u32(&f, MARROW_HF_FB_WIDTH, cur_w);
    marrow_frame_set_u32(&f, MARROW_HF_FB_HEIGHT, cur_h);
    marrow_frame_set_u32(&f, MARROW_HF_WIN_WIDTH, cur_w);
    marrow_frame_set_u32(&f, MARROW_HF_WIN_HEIGHT, cur_h);
    marrow_frame_set_f32(&f, MARROW_HF_GUI_SCALE, cfg_.gui_scale);
    sync_live_client_state_locked(client_ticks_.load(std::memory_order_relaxed), false);

    frame_ui_streams_.clear();
    frame_world_streams_.clear();
    frame_post_streams_.clear();

    runtime_->flush_pending_net_hooks();

    if (input_.flush_events(runtime_->client_event_ring())) {
        uint32_t out_in = runtime_->dispatch_hook(MARROW_HOOK_INPUT);
        input_.apply_input_out_flags(out_in);
    }

    runtime_->dispatch_hook(MARROW_HOOK_FRAME_BEGIN);
    if (in_world_.load(std::memory_order_relaxed)) {
        runtime_->dispatch_hook(MARROW_HOOK_WORLD_RENDER_INSTANCED);
        runtime_->dispatch_hook(MARROW_HOOK_WORLD_POST);
    }
    const uint32_t out_hud = runtime_->dispatch_hook(MARROW_HOOK_HUD_2D);
    input_.apply_hud_out_flags(out_hud);
    if (want_tree_json_.exchange(false, std::memory_order_acq_rel)) {
        std::string snap = runtime_->query_ui_tree_json();
        {
            std::lock_guard<std::mutex> tlk(tree_mu_);
            cached_tree_json_ = std::move(snap);
            ++tree_seq_;
        }
        tree_cv_.notify_all();
    }
    if (want_bench_json_.exchange(false, std::memory_order_acq_rel)) {
        std::string snap = runtime_->build_agent_bench_json();
        {
            std::lock_guard<std::mutex> blk(bench_mu_);
            cached_bench_json_ = std::move(snap);
            ++bench_seq_;
        }
        bench_cv_.notify_all();
    }
    {
        std::shared_ptr<PendingClientReload> req;
        {
            std::lock_guard<std::mutex> rlk(reload_mu_);
            req = std::move(pending_reload_);
        }
        if (req) {
            std::string rerr;
            bool rok = runtime_->reload_mod_slot(req->slot, req->rel_path, rerr);
            log_diag("mod_reload slot=" + std::to_string(req->slot) + " path=" + req->rel_path +
                     (rok ? " ok" : (" err=" + rerr)));
            {
                std::lock_guard<std::mutex> rlk(reload_mu_);
                req->ok = rok;
                req->error = std::move(rerr);
                req->done = true;
            }
            reload_cv_.notify_all();
        }
    }
    runtime_->dispatch_hook(MARROW_HOOK_FRAME_END);
    runtime_->drain_commands();

    if (publish_mailbox) {
        MrhiFramePacket pkt{};
        pkt.frame_index = fidx;
        pkt.width = cur_w;
        pkt.height = cur_h;
        pkt.gui_scale = cfg_.gui_scale;
        pkt.ui_streams = std::move(frame_ui_streams_);
        if (!frame_world_streams_.empty()) pkt.world_stream = std::move(frame_world_streams_.back());
        if (!frame_post_streams_.empty()) pkt.post_stream = std::move(frame_post_streams_.back());
        frame_ui_streams_.clear();
        frame_world_streams_.clear();
        frame_post_streams_.clear();
        mrhi_.publish_frame_packet(std::move(pkt));
    }
}

void GdkClientHost::on_client_tick(uint64_t tick, float partial_tick) {
    if (!started_ || !runtime_) return;
    std::lock_guard<std::timed_mutex> lk(dispatch_mu_);
    runtime_->client_vfx().reset_tick_budget();
    runtime_->apply_queued_config();
    client_ticks_.store(tick, std::memory_order_relaxed);

    const uint32_t cur_w = live_w_.load(std::memory_order_relaxed);
    const uint32_t cur_h = live_h_.load(std::memory_order_relaxed);
    auto &f = runtime_->host_frame();
    marrow_frame_set_f32(&f, MARROW_HF_PARTIAL_TICK, partial_tick);
    marrow_frame_set_u32(&f, MARROW_HF_FB_WIDTH, cur_w);
    marrow_frame_set_u32(&f, MARROW_HF_FB_HEIGHT, cur_h);
    marrow_frame_set_u32(&f, MARROW_HF_WIN_WIDTH, cur_w);
    marrow_frame_set_u32(&f, MARROW_HF_WIN_HEIGHT, cur_h);
    marrow_frame_set_f32(&f, MARROW_HF_GUI_SCALE, cfg_.gui_scale);
    flush_pending_ui_actions_locked();
    sync_live_client_state_locked(tick, true);
    if (spi_ != nullptr && in_world_.load(std::memory_order_relaxed)) {
        spi_->pump_client_world_ingest(tick);
        std::string status = spi_->client_chunk_status();
        std::lock_guard<std::mutex> olk(overlay_mu_);
        chunk_status_ = std::move(status);
    }
    runtime_->flush_pending_net_hooks();

    if (input_.flush_events(runtime_->client_event_ring())) {
        uint32_t out_in = runtime_->dispatch_hook(MARROW_HOOK_INPUT);
        input_.apply_input_out_flags(out_in);
    }

    runtime_->dispatch_hook(MARROW_HOOK_CLIENT_TICK);
    runtime_->drain_commands();

    /* In headless WARP (no live RenderDragon Present), step the render frame synchronously here. */
    if (cfg_.headless_warp || !rd_hook_.is_attached()) {
        step_render_frame_locked(cur_w, cur_h, true);
    }
}

std::string GdkClientHost::decorate_login_client_jwt(const std::string &raw_client_json) const {
    std::string injected = inject_marrow_proto_into_client_json(raw_client_json, MARROW_BEDROCK_PROTO_VERSION);
    if (injected.empty()) return {};
    return build_client_jwt("{\"alg\":\"ES384\"}", injected);
}

bool GdkClientHost::push_vanilla_ascii_font_png(const uint8_t *png_bytes, size_t len) {
    if (!runtime_ || png_bytes == nullptr || len == 0u) return false;
    std::string hex = bytes_to_lower_hex(png_bytes, len);
    return marrow_lib_set_config_str(&runtime_->runtime_lib(), true, "ui.mc_font_ascii_hex", hex.c_str()) == 0;
}

} /* namespace marrow::bedrock */
