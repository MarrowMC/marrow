/* Portable zero-dependency TGA decoder & standard PNG RGBA8 encoder shared by
 * D3D12MrhiReplayer (item icon bake & screenshot capture) and BedrockAssetTranslator
 * (on-the-fly Bedrock .tga -> canonical Java .png translation for Data.read_data_resource).
 */

#ifndef MARROW_BEDROCK_IMAGE_CODEC_HPP
#define MARROW_BEDROCK_IMAGE_CODEC_HPP

#include <cstddef>
#include <cstdint>
#include <vector>

namespace marrow::bedrock {

/* Decodes an uncompressed (type 2) or RLE-compressed (type 10) 24/32-bit TGA image into
 * top-down tightly packed RGBA8 pixels. */
bool decode_tga_rgba8(const uint8_t *data, size_t len, uint32_t &out_w, uint32_t &out_h,
                      std::vector<uint8_t> &out_rgba);

/* Decodes a standard non-interlaced PNG image (color types 0/2/3/4/6, bit depths 1/2/4/8/16,
 * PLTE + tRNS, RFC 1951 DEFLATE stored/fixed/dynamic Huffman) into top-down RGBA8 pixels. */
bool decode_png_rgba8(const uint8_t *data, size_t len, uint32_t &out_w, uint32_t &out_h,
                      std::vector<uint8_t> &out_rgba);

/* Auto-detects PNG or TGA bytes and decodes into top-down RGBA8 pixels. */
bool decode_image_rgba8(const uint8_t *data, size_t len, uint32_t &out_w, uint32_t &out_h,
                        std::vector<uint8_t> &out_rgba);

/* Encodes top-down tightly packed RGBA8 pixels into a spec-compliant PNG byte buffer
 * (stored DEFLATE + real IEEE CRC32 & Adler-32). */
std::vector<uint8_t> encode_png_rgba8(uint32_t width, uint32_t height, const uint8_t *rgba);

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_IMAGE_CODEC_HPP */
