/* SpirvToHlsl: Standalone zero-dependency SPIR-V 1.x -> HLSL Shader Model 5.0 (`ps_5_0`)
 * translator for Marrow Renderpearl fullscreen post-pass fragment shaders on Direct3D 12.
 *
 * Maps Marrow's Vulkan/GLSL 450 post-pass ABI onto D3D12:
 *   - set=0, binding=0 (FrameUbo)      -> cbuffer u0 : register(b0)
 *   - push_constant                    -> cbuffer pc : register(b1)
 *   - set=0, binding=3..6 (UBOs)       -> cbuffer u3..u6 : register(b3..b6)
 *   - set=0, binding=1..6 (sampler2D)  -> Texture2D<float4> t1..t6 : register(t1..t6)
 *                                         SamplerState      s1..s6 : register(s1..s6)
 *   - Location 0 in vec2 vUv           -> bottom-up [0,1] (0=bottom, 1=top)
 *   - BuiltIn FragCoord                -> bottom-up pixel coords (y=0.5 bottom, H-0.5 top)
 *   - Render-target textures (u1 scene color, u2 main depth, and any u3..u6 bound as
 *     OPAQUE_DEPTH) automatically flip V (`1.0 - uv.y`) and texelFetch Y (`H - 1 - y`)
 *     so D3D12 top-down render targets match Renderpearl's bottom-up convention seamlessly.
 *   - Custom mod textures (`MRHI_NS_TEXTURE`) are NOT vertically flipped.
 *
 * Permissive standalone MIT C++20. Zero third-party dependencies.
 */

#ifndef MARROW_BEDROCK_SPIRV_TO_HLSL_HPP
#define MARROW_BEDROCK_SPIRV_TO_HLSL_HPP

#include <cstddef>
#include <cstdint>
#include <string>

namespace marrow::bedrock {

struct SpirvToHlslResult {
    bool        ok = false;
    std::string hlsl;
    std::string error;
    bool        reads_scene_color = false;  /* true if binding 1 (u1) is declared & used */
    bool        reads_main_depth = false;   /* true if binding 2 (u2) is declared & used */
    bool        reads_opaque_depth = false; /* true if any extra binding uses kind=3 */
    uint8_t     used_ubo_mask = 0;          /* bit b set if UBO binding b (0..7) is used */
    uint8_t     used_tex_mask = 0;          /* bit b set if Texture binding b (0..7) is used */
};

/* Translates a SPIR-V fragment shader binary (little-endian uint32 stream) into HLSL SM 5.0
 * with entry point `PSMain`. `binding_layout` is the packed 2-bit-per-slot layout for u3..u6
 * from `MRHI_RES_CREATE_POST_PASS` flags bits 16..23 (0=none, 1=UBO, 2=Texture, 3=OpaqueDepth). */
SpirvToHlslResult translate_post_pass_spirv_to_hlsl(
    const uint8_t *spv_bytes,
    size_t spv_len,
    uint8_t binding_layout = 0u
);

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_SPIRV_TO_HLSL_HPP */
