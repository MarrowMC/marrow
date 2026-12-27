#include "marrow/bedrock/image_codec.hpp"
#include "marrow_host_core.h"

#include <algorithm>
#include <array>
#include <cstdlib>
#include <cstring>

namespace marrow::bedrock {

namespace {

uint32_t read_u32_be(const uint8_t *p) noexcept {
    return (static_cast<uint32_t>(p[0]) << 24u)
         | (static_cast<uint32_t>(p[1]) << 16u)
         | (static_cast<uint32_t>(p[2]) << 8u)
         | static_cast<uint32_t>(p[3]);
}

/* Minimal standalone RFC 1951 DEFLATE decompressor (stored, fixed Huffman, dynamic Huffman). */
struct BitReader {
    const uint8_t *data = nullptr;
    size_t len = 0;
    size_t byte_pos = 0;
    uint32_t bit_buf = 0;
    int bit_cnt = 0;

    bool fill(int need) noexcept {
        while (bit_cnt < need) {
            if (byte_pos >= len) return false;
            bit_buf |= static_cast<uint32_t>(data[byte_pos++]) << static_cast<uint32_t>(bit_cnt);
            bit_cnt += 8;
        }
        return true;
    }

    bool read_bits(int n, uint32_t &out) noexcept {
        if (n == 0) { out = 0u; return true; }
        if (!fill(n)) return false;
        out = bit_buf & ((1u << static_cast<uint32_t>(n)) - 1u);
        bit_buf >>= static_cast<uint32_t>(n);
        bit_cnt -= n;
        return true;
    }

    void align_byte() noexcept {
        int drop = bit_cnt & 7;
        bit_buf >>= static_cast<uint32_t>(drop);
        bit_cnt -= drop;
    }
};

struct HuffTable {
    static constexpr int MAX_BITS = 15;
    std::array<uint16_t, MAX_BITS + 1> count{};
    std::vector<uint16_t> symbols;

    bool build(const uint8_t *lengths, int num_syms) {
        count.fill(0u);
        for (int i = 0; i < num_syms; ++i) {
            if (lengths[i] > MAX_BITS) return false;
            ++count[lengths[i]];
        }
        if (count[0] == static_cast<uint16_t>(num_syms)) {
            symbols.clear();
            return true;
        }
        int left = 1;
        for (int b = 1; b <= MAX_BITS; ++b) {
            left <<= 1;
            left -= count[b];
            if (left < 0) return false;
        }
        std::array<uint16_t, MAX_BITS + 1> offs{};
        uint16_t sum = 0;
        for (int b = 1; b <= MAX_BITS; ++b) {
            offs[b] = sum;
            sum = static_cast<uint16_t>(sum + count[b]);
        }
        symbols.assign(sum, 0u);
        for (int s = 0; s < num_syms; ++s) {
            uint8_t l = lengths[s];
            if (l != 0u) {
                symbols[offs[l]++] = static_cast<uint16_t>(s);
            }
        }
        return true;
    }

    bool decode(BitReader &br, uint16_t &out_sym) const noexcept {
        int code = 0;
        int first = 0;
        int index = 0;
        for (int b = 1; b <= MAX_BITS; ++b) {
            uint32_t bit = 0;
            if (!br.read_bits(1, bit)) return false;
            code |= static_cast<int>(bit);
            int cnt = static_cast<int>(count[b]);
            if (code - cnt < first) {
                size_t idx = static_cast<size_t>(index + (code - first));
                if (idx >= symbols.size()) return false;
                out_sym = symbols[idx];
                return true;
            }
            index += cnt;
            first = (first + cnt) << 1;
            code <<= 1;
        }
        return false;
    }
};

bool inflate_zlib(const uint8_t *zdata, size_t zlen, size_t max_out, std::vector<uint8_t> &out) {
    out.clear();
    if (zdata == nullptr || zlen < 6u) return false;
    uint8_t cmf = zdata[0];
    uint8_t flg = zdata[1];
    if ((cmf & 0x0Fu) != 8u || (cmf >> 4u) > 7u) return false;
    if (((static_cast<uint32_t>(cmf) * 256u + flg) % 31u) != 0u) return false;
    if ((flg & 0x20u) != 0u) return false; /* preset dict not used in PNG */

    BitReader br{zdata + 2u, zlen - 2u, 0u, 0u, 0};

    static constexpr uint16_t kLenBase[29] = {
        3,4,5,6,7,8,9,10,11,13,15,17,19,23,27,31,35,43,51,59,67,83,99,115,131,163,195,227,258
    };
    static constexpr uint8_t kLenExt[29] = {
        0,0,0,0,0,0,0,0,1,1,1,1,2,2,2,2,3,3,3,3,4,4,4,4,5,5,5,5,0
    };
    static constexpr uint16_t kDistBase[30] = {
        1,2,3,4,5,7,9,13,17,25,33,49,65,97,129,193,257,385,513,769,
        1025,1537,2049,3073,4097,6145,8193,12289,16385,24577
    };
    static constexpr uint8_t kDistExt[30] = {
        0,0,0,0,1,1,2,2,3,3,4,4,5,5,6,6,7,7,8,8,9,9,10,10,11,11,12,12,13,13
    };
    static constexpr uint8_t kClOrder[19] = {
        16,17,18,0,8,7,9,6,10,5,11,4,12,3,13,2,14,1,15
    };

    HuffTable fixed_lit{}, fixed_dist{};
    {
        uint8_t ll[288]{};
        for (int i = 0; i <= 143; ++i) ll[i] = 8u;
        for (int i = 144; i <= 255; ++i) ll[i] = 9u;
        for (int i = 256; i <= 279; ++i) ll[i] = 7u;
        for (int i = 280; i <= 287; ++i) ll[i] = 8u;
        fixed_lit.build(ll, 288);
        uint8_t dl[32]{};
        for (int i = 0; i < 32; ++i) dl[i] = 5u;
        fixed_dist.build(dl, 32);
    }

    uint32_t bfinal = 0;
    while (bfinal == 0u) {
        uint32_t btype = 0;
        if (!br.read_bits(1, bfinal) || !br.read_bits(2, btype)) return false;
        if (btype == 0u) {
            br.align_byte();
            uint32_t lo = 0, hi = 0;
            if (!br.read_bits(16, lo) || !br.read_bits(16, hi)) return false;
            if ((lo ^ 0xFFFFu) != hi) return false;
            if (out.size() + lo > max_out) return false;
            for (uint32_t i = 0; i < lo; ++i) {
                uint32_t b = 0;
                if (!br.read_bits(8, b)) return false;
                out.push_back(static_cast<uint8_t>(b));
            }
        } else if (btype == 1u || btype == 2u) {
            HuffTable dyn_lit{}, dyn_dist{};
            const HuffTable *lit_tbl = &fixed_lit;
            const HuffTable *dist_tbl = &fixed_dist;

            if (btype == 2u) {
                uint32_t hlit = 0, hdist = 0, hclen = 0;
                if (!br.read_bits(5, hlit) || !br.read_bits(5, hdist) || !br.read_bits(4, hclen)) return false;
                hlit += 257u;
                hdist += 1u;
                hclen += 4u;
                if (hlit > 286u || hdist > 30u) return false;
                uint8_t cl_lens[19]{};
                for (uint32_t i = 0; i < hclen; ++i) {
                    uint32_t v = 0;
                    if (!br.read_bits(3, v)) return false;
                    cl_lens[kClOrder[i]] = static_cast<uint8_t>(v);
                }
                HuffTable cl_tbl{};
                if (!cl_tbl.build(cl_lens, 19)) return false;

                std::vector<uint8_t> lens(hlit + hdist, 0u);
                uint32_t idx = 0;
                while (idx < hlit + hdist) {
                    uint16_t sym = 0;
                    if (!cl_tbl.decode(br, sym)) return false;
                    if (sym < 16u) {
                        lens[idx++] = static_cast<uint8_t>(sym);
                    } else if (sym == 16u) {
                        if (idx == 0u) return false;
                        uint32_t rep = 0;
                        if (!br.read_bits(2, rep)) return false;
                        rep += 3u;
                        uint8_t prev = lens[idx - 1u];
                        if (idx + rep > hlit + hdist) return false;
                        for (uint32_t k = 0; k < rep; ++k) lens[idx++] = prev;
                    } else if (sym == 17u) {
                        uint32_t rep = 0;
                        if (!br.read_bits(3, rep)) return false;
                        rep += 3u;
                        if (idx + rep > hlit + hdist) return false;
                        idx += rep;
                    } else if (sym == 18u) {
                        uint32_t rep = 0;
                        if (!br.read_bits(7, rep)) return false;
                        rep += 11u;
                        if (idx + rep > hlit + hdist) return false;
                        idx += rep;
                    } else {
                        return false;
                    }
                }
                if (!dyn_lit.build(lens.data(), static_cast<int>(hlit))) return false;
                if (!dyn_dist.build(lens.data() + hlit, static_cast<int>(hdist))) return false;
                lit_tbl = &dyn_lit;
                dist_tbl = &dyn_dist;
            }

            while (true) {
                uint16_t sym = 0;
                if (!lit_tbl->decode(br, sym)) return false;
                if (sym < 256u) {
                    if (out.size() >= max_out) return false;
                    out.push_back(static_cast<uint8_t>(sym));
                } else if (sym == 256u) {
                    break;
                } else {
                    if (sym > 285u) return false;
                    uint32_t li = sym - 257u;
                    uint32_t extra = 0;
                    if (!br.read_bits(kLenExt[li], extra)) return false;
                    uint32_t length = kLenBase[li] + extra;

                    uint16_t dsym = 0;
                    if (!dist_tbl->decode(br, dsym) || dsym >= 30u) return false;
                    uint32_t dextra = 0;
                    if (!br.read_bits(kDistExt[dsym], dextra)) return false;
                    uint32_t dist = kDistBase[dsym] + dextra;
                    if (dist == 0u || dist > out.size() || out.size() + length > max_out) return false;
                    for (uint32_t k = 0; k < length; ++k) {
                        out.push_back(out[out.size() - dist]);
                    }
                }
            }
        } else {
            return false;
        }
    }
    return true;
}

uint8_t paeth_predictor(int a, int b, int c) noexcept {
    int p = a + b - c;
    int pa = std::abs(p - a);
    int pb = std::abs(p - b);
    int pc = std::abs(p - c);
    if (pa <= pb && pa <= pc) return static_cast<uint8_t>(a);
    if (pb <= pc) return static_cast<uint8_t>(b);
    return static_cast<uint8_t>(c);
}

uint32_t crc32_ieee(const uint8_t *data, size_t len) noexcept {
    uint32_t crc = 0xFFFFFFFFu;
    for (size_t i = 0; i < len; ++i) {
        crc ^= data[i];
        for (int b = 0; b < 8; ++b) {
            uint32_t mask = static_cast<uint32_t>(-static_cast<int32_t>(crc & 1u));
            crc = (crc >> 1u) ^ (0xEDB88320u & mask);
        }
    }
    return ~crc;
}

uint32_t adler32_calc(const uint8_t *data, size_t len) noexcept {
    uint32_t s1 = 1u;
    uint32_t s2 = 0u;
    for (size_t i = 0; i < len; ++i) {
        s1 = (s1 + data[i]) % 65521u;
        s2 = (s2 + s1) % 65521u;
    }
    return (s2 << 16u) | s1;
}

void push_u32_be(std::vector<uint8_t> &out, uint32_t v) {
    out.push_back(static_cast<uint8_t>((v >> 24u) & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 16u) & 0xFFu));
    out.push_back(static_cast<uint8_t>((v >> 8u) & 0xFFu));
    out.push_back(static_cast<uint8_t>(v & 0xFFu));
}

void push_png_chunk(std::vector<uint8_t> &out, const char type[4], const uint8_t *body, size_t len) {
    push_u32_be(out, static_cast<uint32_t>(len));
    size_t type_off = out.size();
    out.insert(out.end(), type, type + 4);
    if (len > 0u && body != nullptr) {
        out.insert(out.end(), body, body + len);
    }
    uint32_t crc = crc32_ieee(out.data() + type_off, 4u + len);
    push_u32_be(out, crc);
}

} /* namespace */

bool decode_tga_rgba8(
    const uint8_t *data, size_t len, uint32_t &out_w, uint32_t &out_h,
    std::vector<uint8_t> &out_rgba
) {
    out_w = 0;
    out_h = 0;
    out_rgba.clear();
    if (data == nullptr || len < 18u) return false;

    const uint8_t id_len    = data[0];
    const uint8_t cmap_type = data[1];
    const uint8_t img_type  = data[2];
    const uint16_t w        = marrow_load_u16_le(data + 12u);
    const uint16_t h        = marrow_load_u16_le(data + 14u);
    const uint8_t bpp       = data[16];
    const uint8_t desc      = data[17];

    if (cmap_type != 0u || w == 0u || h == 0u || w > 8192u || h > 8192u) return false;
    if (bpp != 24u && bpp != 32u) return false;
    if (img_type != 2u && img_type != 10u) return false;

    const size_t bytes_per_px = bpp / 8u;
    size_t pos = 18u + id_len;
    if (pos > len) return false;

    const size_t pixel_count = static_cast<size_t>(w) * static_cast<size_t>(h);
    std::vector<uint8_t> raw(pixel_count * 4u, 255u);

    auto write_px = [&](size_t idx, const uint8_t *src) {
        raw[idx * 4u + 0u] = src[2]; /* R */
        raw[idx * 4u + 1u] = src[1]; /* G */
        raw[idx * 4u + 2u] = src[0]; /* B */
        raw[idx * 4u + 3u] = (bytes_per_px == 4u) ? src[3] : 255u;
    };

    if (img_type == 2u) {
        if (pos + pixel_count * bytes_per_px > len) return false;
        for (size_t i = 0; i < pixel_count; ++i) {
            write_px(i, data + pos + i * bytes_per_px);
        }
    } else {
        size_t px = 0;
        while (px < pixel_count) {
            if (pos >= len) return false;
            uint8_t pkt = data[pos++];
            size_t run = static_cast<size_t>(pkt & 0x7Fu) + 1u;
            if (px + run > pixel_count) return false;
            if ((pkt & 0x80u) != 0u) {
                if (pos + bytes_per_px > len) return false;
                for (size_t k = 0; k < run; ++k) write_px(px + k, data + pos);
                pos += bytes_per_px;
            } else {
                if (pos + run * bytes_per_px > len) return false;
                for (size_t k = 0; k < run; ++k) write_px(px + k, data + pos + k * bytes_per_px);
                pos += run * bytes_per_px;
            }
            px += run;
        }
    }

    const bool top_origin = (desc & 0x20u) != 0u;
    out_w = w;
    out_h = h;
    out_rgba.resize(pixel_count * 4u);
    for (uint32_t y = 0; y < h; ++y) {
        uint32_t src_y = top_origin ? y : (h - 1u - y);
        std::memcpy(out_rgba.data() + static_cast<size_t>(y) * w * 4u,
                    raw.data() + static_cast<size_t>(src_y) * w * 4u,
                    static_cast<size_t>(w) * 4u);
    }
    return true;
}

bool decode_png_rgba8(
    const uint8_t *data, size_t len, uint32_t &out_w, uint32_t &out_h,
    std::vector<uint8_t> &out_rgba
) {
    out_w = 0;
    out_h = 0;
    out_rgba.clear();
    static constexpr uint8_t kSig[8] = {137, 80, 78, 71, 13, 10, 26, 10};
    if (data == nullptr || len < 33u || std::memcmp(data, kSig, 8u) != 0) return false;

    uint32_t w = 0, h = 0;
    uint8_t bit_depth = 0, color_type = 0, comp = 0, filt = 0, interlace = 0;
    bool have_ihdr = false;
    std::vector<uint8_t> idat;
    std::vector<uint8_t> plte;
    std::vector<uint8_t> trns;

    size_t pos = 8u;
    while (pos + 12u <= len) {
        uint32_t clen = read_u32_be(data + pos);
        const char *ctype = reinterpret_cast<const char *>(data + pos + 4u);
        pos += 8u;
        if (clen > len - pos - 4u) return false;
        const uint8_t *cbody = data + pos;
        pos += clen + 4u; /* skip chunk body + CRC */

        if (std::memcmp(ctype, "IHDR", 4u) == 0) {
            if (clen != 13u) return false;
            w = read_u32_be(cbody + 0u);
            h = read_u32_be(cbody + 4u);
            bit_depth = cbody[8];
            color_type = cbody[9];
            comp = cbody[10];
            filt = cbody[11];
            interlace = cbody[12];
            have_ihdr = true;
        } else if (std::memcmp(ctype, "PLTE", 4u) == 0) {
            plte.assign(cbody, cbody + clen);
        } else if (std::memcmp(ctype, "tRNS", 4u) == 0) {
            trns.assign(cbody, cbody + clen);
        } else if (std::memcmp(ctype, "IDAT", 4u) == 0) {
            if (idat.size() + clen > 32u * 1024u * 1024u) return false;
            idat.insert(idat.end(), cbody, cbody + clen);
        } else if (std::memcmp(ctype, "IEND", 4u) == 0) {
            break;
        }
    }

    if (!have_ihdr || w == 0u || h == 0u || w > 8192u || h > 8192u) return false;
    if (comp != 0u || filt != 0u || interlace != 0u) return false;
    if (bit_depth != 1u && bit_depth != 2u && bit_depth != 4u && bit_depth != 8u && bit_depth != 16u) return false;

    uint32_t channels = 0u;
    switch (color_type) {
        case 0u: channels = 1u; break; /* grayscale */
        case 2u: channels = 3u; if (bit_depth < 8u) return false; break; /* RGB */
        case 3u: channels = 1u; if (bit_depth > 8u || plte.size() < 3u) return false; break; /* indexed */
        case 4u: channels = 2u; if (bit_depth < 8u) return false; break; /* gray + alpha */
        case 6u: channels = 4u; if (bit_depth < 8u) return false; break; /* RGBA */
        default: return false;
    }

    const size_t bits_per_px = static_cast<size_t>(channels) * bit_depth;
    const size_t stride = (static_cast<size_t>(w) * bits_per_px + 7u) / 8u;
    const size_t bpp_filter = std::max<size_t>(1u, bits_per_px / 8u);
    const size_t expected_raw = static_cast<size_t>(h) * (1u + stride);
    if (expected_raw > 128u * 1024u * 1024u) return false;

    std::vector<uint8_t> raw;
    if (!inflate_zlib(idat.data(), idat.size(), expected_raw, raw) || raw.size() < expected_raw) {
        return false;
    }

    std::vector<uint8_t> prev_row(stride, 0u);
    std::vector<uint8_t> cur_row(stride, 0u);
    out_rgba.resize(static_cast<size_t>(w) * h * 4u);

    for (uint32_t y = 0; y < h; ++y) {
        const uint8_t *src = raw.data() + static_cast<size_t>(y) * (1u + stride);
        uint8_t ftype = src[0];
        const uint8_t *sdata = src + 1u;
        for (size_t x = 0; x < stride; ++x) {
            uint8_t raw_b = sdata[x];
            uint8_t a = (x >= bpp_filter) ? cur_row[x - bpp_filter] : 0u;
            uint8_t b = prev_row[x];
            uint8_t c = (x >= bpp_filter) ? prev_row[x - bpp_filter] : 0u;
            switch (ftype) {
                case 0u: cur_row[x] = raw_b; break;
                case 1u: cur_row[x] = static_cast<uint8_t>(raw_b + a); break;
                case 2u: cur_row[x] = static_cast<uint8_t>(raw_b + b); break;
                case 3u: cur_row[x] = static_cast<uint8_t>(raw_b + ((static_cast<int>(a) + static_cast<int>(b)) >> 1)); break;
                case 4u: cur_row[x] = static_cast<uint8_t>(raw_b + paeth_predictor(a, b, c)); break;
                default: return false;
            }
        }

        uint8_t *dst = out_rgba.data() + static_cast<size_t>(y) * w * 4u;
        if (color_type == 6u && bit_depth == 8u) {
            std::memcpy(dst, cur_row.data(), static_cast<size_t>(w) * 4u);
        } else if (color_type == 2u && bit_depth == 8u) {
            const bool has_key = (trns.size() >= 6u);
            const uint8_t kr = has_key ? trns[1] : 0u;
            const uint8_t kg = has_key ? trns[3] : 0u;
            const uint8_t kb = has_key ? trns[5] : 0u;
            for (uint32_t x = 0; x < w; ++x) {
                uint8_t r = cur_row[x * 3u + 0u];
                uint8_t g = cur_row[x * 3u + 1u];
                uint8_t b = cur_row[x * 3u + 2u];
                dst[x * 4u + 0u] = r;
                dst[x * 4u + 1u] = g;
                dst[x * 4u + 2u] = b;
                dst[x * 4u + 3u] = (has_key && r == kr && g == kg && b == kb) ? 0u : 255u;
            }
        } else if (color_type == 3u) {
            const size_t pal_cnt = plte.size() / 3u;
            for (uint32_t x = 0; x < w; ++x) {
                uint32_t idx = 0u;
                if (bit_depth == 8u) {
                    idx = cur_row[x];
                } else {
                    size_t bit_off = static_cast<size_t>(x) * bit_depth;
                    uint8_t byte_v = cur_row[bit_off >> 3u];
                    uint32_t shift = 8u - bit_depth - static_cast<uint32_t>(bit_off & 7u);
                    idx = (byte_v >> shift) & ((1u << bit_depth) - 1u);
                }
                if (idx < pal_cnt) {
                    dst[x * 4u + 0u] = plte[idx * 3u + 0u];
                    dst[x * 4u + 1u] = plte[idx * 3u + 1u];
                    dst[x * 4u + 2u] = plte[idx * 3u + 2u];
                    dst[x * 4u + 3u] = (idx < trns.size()) ? trns[idx] : 255u;
                } else {
                    dst[x * 4u + 0u] = dst[x * 4u + 1u] = dst[x * 4u + 2u] = dst[x * 4u + 3u] = 0u;
                }
            }
        } else if (color_type == 4u && bit_depth == 8u) {
            for (uint32_t x = 0; x < w; ++x) {
                uint8_t g = cur_row[x * 2u + 0u];
                dst[x * 4u + 0u] = g;
                dst[x * 4u + 1u] = g;
                dst[x * 4u + 2u] = g;
                dst[x * 4u + 3u] = cur_row[x * 2u + 1u];
            }
        } else if (color_type == 0u) {
            const uint32_t max_v = (bit_depth == 16u) ? 255u : ((1u << bit_depth) - 1u);
            const bool has_key = (trns.size() >= 2u);
            const uint32_t kgray = has_key ? ((static_cast<uint32_t>(trns[0]) << 8u) | trns[1]) : 0u;
            for (uint32_t x = 0; x < w; ++x) {
                uint32_t raw_g = 0u;
                if (bit_depth == 16u) {
                    raw_g = cur_row[x * 2u];
                } else if (bit_depth == 8u) {
                    raw_g = cur_row[x];
                } else {
                    size_t bit_off = static_cast<size_t>(x) * bit_depth;
                    uint8_t byte_v = cur_row[bit_off >> 3u];
                    uint32_t shift = 8u - bit_depth - static_cast<uint32_t>(bit_off & 7u);
                    raw_g = (byte_v >> shift) & max_v;
                }
                uint8_t g = static_cast<uint8_t>((raw_g * 255u) / max_v);
                dst[x * 4u + 0u] = g;
                dst[x * 4u + 1u] = g;
                dst[x * 4u + 2u] = g;
                dst[x * 4u + 3u] = (has_key && raw_g == kgray) ? 0u : 255u;
            }
        } else if (bit_depth == 16u) {
            for (uint32_t x = 0; x < w; ++x) {
                if (color_type == 6u) {
                    dst[x * 4u + 0u] = cur_row[x * 8u + 0u];
                    dst[x * 4u + 1u] = cur_row[x * 8u + 2u];
                    dst[x * 4u + 2u] = cur_row[x * 8u + 4u];
                    dst[x * 4u + 3u] = cur_row[x * 8u + 6u];
                } else if (color_type == 2u) {
                    dst[x * 4u + 0u] = cur_row[x * 6u + 0u];
                    dst[x * 4u + 1u] = cur_row[x * 6u + 2u];
                    dst[x * 4u + 2u] = cur_row[x * 6u + 4u];
                    dst[x * 4u + 3u] = 255u;
                } else if (color_type == 4u) {
                    uint8_t g = cur_row[x * 4u + 0u];
                    dst[x * 4u + 0u] = g;
                    dst[x * 4u + 1u] = g;
                    dst[x * 4u + 2u] = g;
                    dst[x * 4u + 3u] = cur_row[x * 4u + 2u];
                }
            }
        } else {
            return false;
        }
        prev_row.swap(cur_row);
    }

    out_w = w;
    out_h = h;
    return true;
}

bool decode_image_rgba8(
    const uint8_t *data, size_t len, uint32_t &out_w, uint32_t &out_h,
    std::vector<uint8_t> &out_rgba
) {
    if (data == nullptr || len < 8u) return false;
    static constexpr uint8_t kPngSig[8] = {137, 80, 78, 71, 13, 10, 26, 10};
    if (std::memcmp(data, kPngSig, 8u) == 0) {
        return decode_png_rgba8(data, len, out_w, out_h, out_rgba);
    }
    return decode_tga_rgba8(data, len, out_w, out_h, out_rgba);
}

std::vector<uint8_t> encode_png_rgba8(uint32_t width, uint32_t height, const uint8_t *rgba) {
    if (width == 0u || height == 0u || rgba == nullptr) return {};

    const size_t row_bytes = static_cast<size_t>(width) * 4u;
    std::vector<uint8_t> raw;
    raw.reserve(static_cast<size_t>(height) * (1u + row_bytes));
    for (uint32_t y = 0; y < height; ++y) {
        raw.push_back(0u);
        const uint8_t *row = rgba + static_cast<size_t>(y) * row_bytes;
        raw.insert(raw.end(), row, row + row_bytes);
    }

    std::vector<uint8_t> zbuf;
    zbuf.reserve(raw.size() + (raw.size() / 65535u + 1u) * 5u + 6u);
    zbuf.push_back(0x78u);
    zbuf.push_back(0x01u);
    size_t pos = 0;
    while (pos < raw.size()) {
        size_t chunk = std::min<size_t>(65535u, raw.size() - pos);
        bool final_blk = (pos + chunk == raw.size());
        zbuf.push_back(final_blk ? 0x01u : 0x00u);
        uint16_t len16 = static_cast<uint16_t>(chunk);
        uint16_t nlen16 = static_cast<uint16_t>(~len16);
        zbuf.push_back(static_cast<uint8_t>(len16 & 0xFFu));
        zbuf.push_back(static_cast<uint8_t>((len16 >> 8u) & 0xFFu));
        zbuf.push_back(static_cast<uint8_t>(nlen16 & 0xFFu));
        zbuf.push_back(static_cast<uint8_t>((nlen16 >> 8u) & 0xFFu));
        zbuf.insert(zbuf.end(), raw.begin() + static_cast<ptrdiff_t>(pos),
                    raw.begin() + static_cast<ptrdiff_t>(pos + chunk));
        pos += chunk;
    }
    push_u32_be(zbuf, adler32_calc(raw.data(), raw.size()));

    std::vector<uint8_t> png;
    static const uint8_t kSig[8] = {137, 80, 78, 71, 13, 10, 26, 10};
    png.insert(png.end(), kSig, kSig + 8);

    uint8_t ihdr[13]{};
    ihdr[0] = static_cast<uint8_t>((width >> 24u) & 0xFFu);
    ihdr[1] = static_cast<uint8_t>((width >> 16u) & 0xFFu);
    ihdr[2] = static_cast<uint8_t>((width >> 8u) & 0xFFu);
    ihdr[3] = static_cast<uint8_t>(width & 0xFFu);
    ihdr[4] = static_cast<uint8_t>((height >> 24u) & 0xFFu);
    ihdr[5] = static_cast<uint8_t>((height >> 16u) & 0xFFu);
    ihdr[6] = static_cast<uint8_t>((height >> 8u) & 0xFFu);
    ihdr[7] = static_cast<uint8_t>(height & 0xFFu);
    ihdr[8] = 8u;
    ihdr[9] = 6u;
    push_png_chunk(png, "IHDR", ihdr, sizeof(ihdr));
    push_png_chunk(png, "IDAT", zbuf.data(), zbuf.size());
    push_png_chunk(png, "IEND", nullptr, 0u);
    return png;
}

} /* namespace marrow::bedrock */
