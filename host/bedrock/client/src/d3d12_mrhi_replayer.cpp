#include "marrow/bedrock/d3d12_mrhi_replayer.hpp"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>

#ifdef _WIN32
#include <d3dcompiler.h>
#endif

namespace marrow::bedrock {

namespace {

#ifdef _WIN32

/* Exact HLSL port of host/src/mc264/shaders/ui48.vert + ui48.frag matching Marrow's 48-byte
 * instanced quad contract (SDF rounded boxes, shadows, cooldowns, tiled sprites, kit atlas,
 * single-page ASCII & 8x4 tiled 512x512 Unicode uFont, uItem + 2x2 2048x2048 uSprite + glint).
 * Notice: ndc.y = -ndc.y matches D3D12 NDC (+1 = top) and top-down v=0 textures directly. */
const char *kUi48Hlsl = R"HLSL(
cbuffer UiPush : register(b0) {
    float4 viewport; // (logical_w, logical_h, gui_scale, font_tiled_flag)
};

Texture2D<float4> uFont   : register(t0);
Texture2D<float4> uKit    : register(t1);
Texture2D<float4> uItem   : register(t2);
Texture2D<float4> uSprite : register(t3);
SamplerState      sPoint  : register(s0);

struct VSIn {
    uint   vid    : SV_VertexID;
    float4 aRect  : RECT;
    float4 aUv    : UVRECT;
    float4 aColor : COLOR0;
    uint4  aStyle : STYLE;
    float4 aColor1: COLOR1;
    uint4  aAux   : AUX;
    uint4  aClip  : CLIP;
};

struct PSIn {
    float4 pos    : SV_Position;
    float2 vLocal : TEXCOORD0;
    float2 vPos   : TEXCOORD1;
    float2 vUv    : TEXCOORD2;
    nointerpolation float2 vSize   : TEXCOORD3;
    nointerpolation float4 vColor  : TEXCOORD4;
    nointerpolation float4 vColor1 : TEXCOORD5;
    nointerpolation float4 vStyle  : TEXCOORD6;
    nointerpolation float4 vAux    : TEXCOORD7;
    nointerpolation float4 vUvRect : TEXCOORD8;
    nointerpolation float4 vClip   : TEXCOORD9;
};

PSIn VSMain(VSIn i) {
    PSIn o;
    float2 corner = float2(float(i.vid & 1u), float((i.vid >> 1u) & 1u));
    float2 sz = max(i.aRect.zw, float2(0.0, 0.0));
    float2 p = i.aRect.xy + corner * sz;
    float4 style = float4(i.aStyle);
    float4 aux = float4(i.aAux);
    if ((i.aStyle.w & 1u) != 0u && aux.x > 0.0) {
        p.x += (1.0 - corner.y) * aux.x;
    }
    float2 vp = max(viewport.xy, float2(1.0, 1.0));
    float2 ndc = (p / vp) * 2.0 - 1.0;
    ndc.y = -ndc.y;
    o.pos = float4(ndc, 0.0, 1.0);
    o.vLocal = corner * sz;
    o.vPos = p;
    o.vUv = lerp(i.aUv.xy, i.aUv.zw, corner);
    o.vSize = sz;
    o.vColor = i.aColor;
    o.vColor1 = i.aColor1;
    o.vStyle = style;
    o.vAux = aux;
    o.vUvRect = i.aUv;
    o.vClip = float4(i.aClip);
    return o;
}

float sdRoundedBox(float2 p, float2 b, float r) {
    float2 q = abs(p) - b + float2(r, r);
    return min(max(q.x, q.y), 0.0) + length(max(q, float2(0.0, 0.0))) - r;
}

float4 sampleTileNearest(Texture2D<float4> tex, float2 uv, float4 uvRect, int2 tileOrigin, int2 tileSz) {
    uint tw = 0u, th = 0u;
    tex.GetDimensions(tw, th);
    int2 texSz = int2(int(tw), int(th));
    if (texSz.x <= 0 || texSz.y <= 0) return float4(0.0, 0.0, 0.0, 0.0);
    int2 effSz = min(tileSz, texSz);
    float2 fSz = float2(effSz);
    float2 uvLo = min(uvRect.xy, uvRect.zw);
    float2 uvHi = max(uvRect.xy, uvRect.zw);
    int2 tcMin = clamp(int2(floor(uvLo * fSz + 0.5)), int2(0, 0), effSz - int2(1, 1));
    int2 tcMax = clamp(int2(floor(uvHi * fSz + 0.5)) - int2(1, 1), tcMin, effSz - int2(1, 1));
    int2 tc = clamp(int2(floor(uv * fSz)), tcMin, tcMax);
    int2 p = clamp(tileOrigin + tc, int2(0, 0), texSz - int2(1, 1));
    return tex.Load(int3(p, 0));
}

float4 sampleItemOrSprite(float2 uv, float4 uvRect, float4 style, float4 aux) {
    if ((int(aux.y + 0.5) & 1) != 0) {
        int layer = int(style.z + 0.5);
        if (layer < 0 || layer >= 4) return float4(0.0, 0.0, 0.0, 0.0);
        int2 origin = int2((layer & 1) * 2048, (layer >> 1) * 2048);
        return sampleTileNearest(uSprite, uv, uvRect, origin, int2(2048, 2048));
    }
    uint tw = 0u, th = 0u;
    uItem.GetDimensions(tw, th);
    return sampleTileNearest(uItem, uv, uvRect, int2(0, 0), int2(int(tw), int(th)));
}

float4 PSMain(PSIn i) : SV_Target0 {
    float px = max(max(abs(ddx(i.vLocal.x)), abs(ddy(i.vLocal.y))), 0.5 / max(viewport.z, 1.0));
    if (i.vClip.z <= i.vClip.x || i.vClip.w <= i.vClip.y ||
        i.vPos.x < i.vClip.x || i.vPos.y < i.vClip.y ||
        i.vPos.x >= i.vClip.z || i.vPos.y >= i.vClip.w) {
        discard;
    }

    int flags = int(i.vStyle.w + 0.5);

    // FLAG_GLYPH (1): bitmap glyph from uFont (single-page ASCII or 8x4 tiled 512x512 Unicode).
    if ((flags & 1) != 0) {
        float4 gt;
        if (viewport.w >= 0.5) {
            int page = int(i.vStyle.z + 0.5);
            if (page < 0 || page >= 32) discard;
            int2 origin = int2((page & 7) * 512, (page >> 3) * 512);
            gt = sampleTileNearest(uFont, i.vUv, i.vUvRect, origin, int2(512, 512));
        } else {
            gt = uFont.Sample(sPoint, i.vUv);
        }
        if (gt.a <= 0.001) discard;
        return float4(i.vColor.rgb * gt.rgb, i.vColor.a * gt.a);
    }

    // FLAG_SHADOW (32): outer drop shadow (aux0 = spread px).
    if ((flags & 32) != 0) {
        float2 halfSize = i.vSize * 0.5;
        float spread = max(i.vAux.x, 1.0);
        float2 innerHalf = max(halfSize - float2(spread, spread), float2(0.0, 0.0));
        float radius = min(i.vStyle.x, min(innerHalf.x, innerHalf.y));
        float d = sdRoundedBox(i.vLocal - halfSize, innerHalf, radius);
        float t = saturate(1.0 - d / spread);
        float cov = t * t;
        if (cov <= 0.001) discard;
        return float4(i.vColor.rgb, i.vColor.a * cov);
    }

    // FLAG_COOLDOWN (128): clockwise radial sweep from 12 o'clock (aux0 = 0..255).
    if ((flags & 128) != 0) {
        float prog = i.vAux.x / 255.0;
        if (prog <= 0.001) discard;
        float2 p = i.vLocal - i.vSize * 0.5;
        float norm = 0.0;
        if (dot(p, p) > 1.0e-8) {
            float angle = atan2(p.x, -p.y);
            const float TWO_PI = 6.28318530718;
            norm = (angle < 0.0) ? ((angle + TWO_PI) / TWO_PI) : (angle / TWO_PI);
        }
        if (norm > prog) discard;
        return i.vColor;
    }

    // FLAG_TILED (64): repeating sub-rect sprite from uKit (or uItem/uSprite when FLAG_ITEM_TEX set).
    if ((flags & 64) != 0) {
        float2 tile = max(i.vAux.xy, float2(1.0, 1.0));
        float2 uvSpan = i.vUvRect.zw - i.vUvRect.xy;
        float2 localFrac = frac((i.vLocal + float2(0.0, i.vAux.z)) / tile);
        float2 tuv = i.vUvRect.xy + localFrac * uvSpan;
        float4 texel = ((flags & 8) != 0)
            ? sampleItemOrSprite(tuv, i.vUvRect, i.vStyle, i.vAux)
            : uKit.Sample(sPoint, tuv);
        float4 c = texel * i.vColor;
        if (c.a <= 0.001) discard;
        return c;
    }

    // FLAG_KIT_TEX (4): crisp 9-slice pixel-art UI kit atlas quad.
    if ((flags & 4) != 0) {
        float4 c = uKit.Sample(sPoint, i.vUv) * i.vColor;
        if (c.a <= 0.001) discard;
        return c;
    }

    // FLAG_ITEM_TEX (8): item/block icon or sprite with transform & glint.
    if ((flags & 8) != 0) {
        int aux1 = int(i.vAux.y + 0.5);
        int xform = (aux1 >> 1) & 15;
        float2 sampleUv = i.vUv;
        if (xform != 0) {
            float2 st = saturate(i.vLocal / max(i.vSize, float2(1.0e-5, 1.0e-5)));
            int rot = xform & 3;
            float2 uv01 = st;
            if (rot == 1) {
                uv01 = float2(st.y, 1.0 - st.x);
            } else if (rot == 2) {
                uv01 = float2(1.0 - st.x, 1.0 - st.y);
            } else if (rot == 3) {
                uv01 = float2(1.0 - st.y, st.x);
            }
            if ((xform & 4) != 0) uv01.x = 1.0 - uv01.x;
            if ((xform & 8) != 0) uv01.y = 1.0 - uv01.y;
            sampleUv = lerp(i.vUvRect.xy, i.vUvRect.zw, uv01);
        }
        float4 texel = sampleItemOrSprite(sampleUv, i.vUvRect, i.vStyle, i.vAux);
        float4 c = texel * i.vColor;
        if (i.vColor1.a > 0.001 && texel.a > 0.001) {
            float2 guv = i.vLocal / max(i.vSize, float2(1.0, 1.0));
            float ph = i.vAux.x / 255.0;
            float g1 = 0.5 + 0.5 * sin((guv.x + guv.y + ph) * 12.5663706);
            float g2 = 0.5 + 0.5 * sin((guv.x - guv.y - ph * 1.3) * 12.5663706);
            float glint = g1 * g2;
            c.rgb = saturate(c.rgb + i.vColor1.rgb * (i.vColor1.a * glint * glint));
        }
        if (c.a <= 0.001) discard;
        return c;
    }

    // Default: crisp pixel-art box or border with optional gradient (FLAG_GRADIENT = 16).
    float4 baseCol = i.vColor;
    if ((flags & 16) != 0) {
        int gradMode = int(i.vAux.w + 0.5);
        float t = ((gradMode & 1) != 0)
            ? saturate(i.vLocal.x / max(i.vSize.x, 1.0))
            : saturate(i.vLocal.y / max(i.vSize.y, 1.0));
        baseCol = lerp(i.vColor, i.vColor1, t);
    }

    float2 halfSize = i.vSize * 0.5;
    float radius = min(i.vStyle.x, min(halfSize.x, halfSize.y));
    float d = sdRoundedBox(i.vLocal - halfSize, halfSize, radius);
    float aa = max(0.75 * px, 0.25);
    float cov = 0.0;
    if (radius <= 0.001) {
        if ((flags & 2) != 0) {
            float bw = max(i.vStyle.y, 1.0);
            cov = (d <= 0.0 && d > -bw) ? 1.0 : 0.0;
        } else {
            cov = (d <= 0.0) ? 1.0 : 0.0;
        }
    } else if ((flags & 2) != 0) {
        float bw = max(i.vStyle.y, 1.0);
        cov = saturate((1.0 - smoothstep(-aa, aa, d)) - (1.0 - smoothstep(-aa, aa, d + bw)));
    } else {
        cov = 1.0 - smoothstep(-aa, aa, d);
    }
    if (cov <= 0.001) discard;
    return float4(baseCol.rgb, baseCol.a * cov);
}
)HLSL";

/* Pass-2-proven vertical-flip + forward-Z -> reversed-Z (1.0 - d) depth copy shader.
 * Keeps fullscreen.vert UNFLIPPED while making HANDLE_MAIN_DEPTH bottom-up & reversed-Z! */
const char *kDepthNormHlsl = R"HLSL(
cbuffer DepthNormPush : register(b0) {
    float invertZ; // 1.0 when source is forward-Z, 0.0 when already reversed-Z
    float3 _pad;
};

Texture2D<float> srcDepth : register(t0);
SamplerState     sPoint   : register(s0);

struct PSIn {
    float4 pos : SV_Position;
    float2 uv  : TEXCOORD0;
};

PSIn VSMain(uint vid : SV_VertexID) {
    PSIn o;
    float2 p = float2((vid == 1u) ? 3.0 : -1.0, (vid == 2u) ? 3.0 : -1.0);
    o.pos = float4(p, 0.0, 1.0);
    /* Source texture is D3D12 top-down (v=0 top); output is bottom-up for unflipped fullscreen.vert */
    o.uv = float2((p.x + 1.0) * 0.5, (p.y + 1.0) * 0.5);
    return o;
}

float PSMain(PSIn i) : SV_Target0 {
    float d = srcDepth.SampleLevel(sPoint, i.uv, 0);
    return (invertZ > 0.5) ? (1.0 - d) : d;
}
)HLSL";

/* 3D VFX / beam / particle / decal shader matching VfxVert24 (24 B) + FrameUbo256 (b0). */
const char *kVfx24Hlsl = R"HLSL(
cbuffer FrameUbo : register(b0) {
    column_major float4x4 viewProj;
    float4 camPosFov;
    float4 viewportTime;
    float4 camRotRd;
    float4 envPad;
    float4 atmo[8];
};

Texture2D<float4> uTex : register(t0);
SamplerState      sPt  : register(s0);

struct VSIn {
    float3 pos   : POSITION;
    float2 uv    : TEXCOORD0;
    float4 color : COLOR0;
};

struct PSIn {
    float4 pos   : SV_Position;
    float2 uv    : TEXCOORD0;
    float4 color : COLOR0;
};

PSIn VSMain(VSIn i) {
    PSIn o;
    o.pos = mul(viewProj, float4(i.pos, 1.0));
    o.uv = i.uv;
    o.color = i.color;
    return o;
}

float4 PSMain(PSIn i) : SV_Target0 {
    float4 c = uTex.Sample(sPt, i.uv) * i.color;
    if (c.a <= 0.001) discard;
    return c;
}

float4 PSMainDash(PSIn i) : SV_Target0 {
    float t = i.uv.x / max(i.uv.y, 1.0e-5);
    if (frac(t) >= 0.5) discard;
    float4 c = i.color;
    if (c.a <= 0.001) discard;
    return c;
}
)HLSL";

/* 3D World Mesh shader matching Vertex32 (32 B) + FrameUbo256 (b0) + 112 B V32Push (b1). */
const char *kV32Hlsl = R"HLSL(
cbuffer FrameUbo : register(b0) {
    column_major float4x4 viewProj;
    float4 camPosFov;
    float4 viewportTime;
    float4 camRotRd;
    float4 envPad;
    float4 atmo[8];
};

cbuffer V32Push : register(b1) {
    column_major float4x4 model;
    float4 tint;
    float4 uvRect;
    uint4  flags;
};

Texture2D<float4> uTex : register(t0);
SamplerState      sPt  : register(s0);

struct VSIn {
    float3 pos        : POSITION;
    uint   normPacked : NORMAL0;
    float2 uv         : TEXCOORD0;
    float4 color      : COLOR0;
    uint   boneLight  : BLENDINDICES0;
};

struct PSIn {
    float4 pos   : SV_Position;
    float2 uv    : TEXCOORD0;
    float4 color : COLOR0;
};

PSIn VSMain(VSIn i) {
    PSIn o;
    float4 worldPos = mul(model, float4(i.pos, 1.0));
    o.pos = mul(viewProj, worldPos);
    o.uv = uvRect.xy + i.uv * uvRect.zw;
    o.color = i.color * tint;
    return o;
}

float4 PSMain(PSIn i) : SV_Target0 {
    float4 c = uTex.Sample(sPt, i.uv) * i.color;
    if (c.a <= 0.001) discard;
    return c;
}

float4 PSMainDash(PSIn i) : SV_Target0 {
    float t = i.uv.x / max(i.uv.y, 1.0e-5);
    if (frac(t) >= 0.5) discard;
    float4 c = i.color;
    if (c.a <= 0.001) discard;
    return c;
}
)HLSL";

/* Unflipped fullscreen Look-Grade / Volumetric Fog post-pass reading SCENE_COLOR_COPY (t0)
 * + depth texture (t1) + 32 B LookGradePush32 (b0). */
const char *kLookGradeHlsl = R"HLSL(
cbuffer LookGradePush : register(b0) {
    float exposure;
    float saturation;
    float contrast;
    float fogStrength;
    float3 fogRgb;
    float vignette;
};

Texture2D<float4> uSceneColor : register(t0);
Texture2D<float>  uMainDepth  : register(t1);
SamplerState      sPt         : register(s0);

struct PSIn {
    float4 pos : SV_Position;
    float2 uv  : TEXCOORD0;
};

PSIn VSMain(uint vid : SV_VertexID) {
    PSIn o;
    float2 p = float2((vid == 1u) ? 3.0 : -1.0, (vid == 2u) ? 3.0 : -1.0);
    o.pos = float4(p, 0.0, 1.0);
    /* Top-down D3D12 UV matching SCENE_COLOR_COPY (t0) directly (v=0 at top, +1 NDC). */
    o.uv = float2((p.x + 1.0) * 0.5, 1.0 - (p.y + 1.0) * 0.5);
    return o;
}

float4 PSMain(PSIn i) : SV_Target0 {
    float4 sc = uSceneColor.SampleLevel(sPt, i.uv, 0);
    /* uMainDepth is reversed-Z (near=1.0, far=0.0): fog increases as depth approaches 0.0. */
    float revZ = uMainDepth.SampleLevel(sPt, i.uv, 0);
    float3 rgb = sc.rgb * max(exposure, 0.01);
    float luma = dot(rgb, float3(0.2126, 0.7152, 0.0722));
    rgb = lerp(float3(luma, luma, luma), rgb, saturation);
    rgb = (rgb - 0.5) * contrast + 0.5;
    float fogAmt = saturate((1.0 - revZ) * fogStrength);
    rgb = lerp(rgb, fogRgb, fogAmt);
    float2 d = i.uv - float2(0.5, 0.5);
    rgb *= saturate(1.0 - dot(d, d) * vignette);
    return float4(saturate(rgb), sc.a);
}
)HLSL";

inline uint32_t align_up(uint32_t v, uint32_t a) noexcept {
    return (v + a - 1u) & ~(a - 1u);
}

#endif /* _WIN32 */

} /* namespace */

/* ---------------------------------------------------------------------------
 * Portable CPU projection Z-convention math
 * --------------------------------------------------------------------------- */

void convert_forward_z_viewproj_to_reversed_z(const float in_cm[16], float out_cm[16]) noexcept {
    /* Column-major mat4: row 2 (z_clip) becomes (w_clip - z_clip) so z'/w' = 1 - z/w. */
    std::memcpy(out_cm, in_cm, 16u * sizeof(float));
    for (int col = 0; col < 4; ++col) {
        float z_row = in_cm[col * 4 + 2];
        float w_row = in_cm[col * 4 + 3];
        out_cm[col * 4 + 2] = w_row - z_row;
    }
}

bool detect_projection_forward_z(const float proj_cm[16]) noexcept {
    /* For standard RH perspective [0,1] depth:
     * Forward-Z: P[2][2] = -f/(f-n) < 0, P[3][2] = -n*f/(f-n) < 0
     * Reversed-Z: P[2][2] = +n/(f-n) > 0, P[3][2] = +n*f/(f-n) > 0
     * (Also handles LH where sign of P[2][3] is +1: test near vs far clip-z directly.) */
    float near_z_clip = proj_cm[2 * 4 + 2] * (-0.1f) + proj_cm[3 * 4 + 2];
    float near_w_clip = proj_cm[2 * 4 + 3] * (-0.1f) + proj_cm[3 * 4 + 3];
    float far_z_clip  = proj_cm[2 * 4 + 2] * (-100.0f) + proj_cm[3 * 4 + 2];
    float far_w_clip  = proj_cm[2 * 4 + 3] * (-100.0f) + proj_cm[3 * 4 + 3];
    if (std::abs(near_w_clip) < 1e-6f || std::abs(far_w_clip) < 1e-6f) {
        return true;
    }
    return (near_z_clip / near_w_clip) < (far_z_clip / far_w_clip);
}

/* ---------------------------------------------------------------------------
 * Windows Direct3D 12 MRHI Implementation
 * --------------------------------------------------------------------------- */

D3D12MrhiReplayer::~D3D12MrhiReplayer() {
#ifdef _WIN32
    shutdown();
#endif
}

#ifdef _WIN32

bool D3D12MrhiReplayer::verify_swapchain_is_d3d12(IDXGISwapChain *swapchain, std::string &err_out) {
    if (swapchain == nullptr) {
        err_out = "D3D12 MRHI fail-closed: null IDXGISwapChain";
        return false;
    }
    Microsoft::WRL::ComPtr<ID3D12Device> d12;
    HRESULT hr = swapchain->GetDevice(IID_PPV_ARGS(&d12));
    if (FAILED(hr) || !d12) {
        err_out = "D3D12 MRHI fail-closed: Bedrock swapchain is not backed by ID3D12Device "
                  "(D3D11 fallback detected; enable DX12 / Vibrant Visuals in options.txt)";
        return false;
    }
    return true;
}

bool D3D12MrhiReplayer::init_warp(
    uint32_t width, uint32_t height, DXGI_FORMAT rtv_format,
    bool enable_debug_layer, std::string &err_out
) {
    shutdown();
    if (width == 0u || height == 0u) {
        err_out = "Invalid WARP dimensions";
        return false;
    }

    if (enable_debug_layer) {
        Microsoft::WRL::ComPtr<ID3D12Debug> dbg;
        if (SUCCEEDED(D3D12GetDebugInterface(IID_PPV_ARGS(&dbg))) && dbg) {
            dbg->EnableDebugLayer();
            debug_layer_active_ = true;
        }
    }

    Microsoft::WRL::ComPtr<IDXGIFactory4> factory;
    HRESULT hr = CreateDXGIFactory2(debug_layer_active_ ? DXGI_CREATE_FACTORY_DEBUG : 0u,
                                    IID_PPV_ARGS(&factory));
    if (FAILED(hr)) {
        hr = CreateDXGIFactory1(IID_PPV_ARGS(&factory));
    }
    if (FAILED(hr)) {
        err_out = "CreateDXGIFactory failed";
        return false;
    }

    Microsoft::WRL::ComPtr<IDXGIAdapter> warp;
    hr = factory->EnumWarpAdapter(IID_PPV_ARGS(&warp));
    if (FAILED(hr)) {
        err_out = "EnumWarpAdapter failed";
        return false;
    }

    hr = D3D12CreateDevice(warp.Get(), D3D_FEATURE_LEVEL_11_0, IID_PPV_ARGS(&device_));
    if (FAILED(hr)) {
        err_out = "D3D12CreateDevice(WARP) failed";
        return false;
    }

    D3D12_COMMAND_QUEUE_DESC qd{};
    qd.Type = D3D12_COMMAND_LIST_TYPE_DIRECT;
    hr = device_->CreateCommandQueue(&qd, IID_PPV_ARGS(&queue_));
    if (FAILED(hr)) {
        err_out = "CreateCommandQueue failed";
        shutdown();
        return false;
    }

    owns_device_ = true;
    width_ = width;
    height_ = height;
    rtv_format_ = rtv_format;
    set_scene_target(rtv_format, 1u);

    if (!init_core_pipeline_objects(err_out) || !create_offscreen_targets(width, height, rtv_format, err_out)) {
        shutdown();
        return false;
    }
    initialized_ = true;
    return true;
}

bool D3D12MrhiReplayer::attach_live_device(
    ID3D12Device *device, ID3D12CommandQueue *queue,
    uint32_t width, uint32_t height, DXGI_FORMAT rtv_format,
    std::string &err_out
) {
    /* Preserve CPU-staged MRHI textures (uFont/uKit/uItem/uSprite) uploaded before the first
     * RenderDragon Present or across swapchain ResizeBuffers format recreations. */
    shutdown(true);
    if (device == nullptr || queue == nullptr || width == 0u || height == 0u) {
        err_out = "Invalid live D3D12 device/queue parameters";
        return false;
    }
    device_ = device;
    queue_ = queue;
    owns_device_ = false;
    width_ = width;
    height_ = height;
    rtv_format_ = rtv_format;
    set_scene_target(rtv_format, 1u);

    if (!init_core_pipeline_objects(err_out) || !create_offscreen_targets(width, height, rtv_format, err_out)) {
        shutdown();
        return false;
    }
    initialized_ = true;
    return true;
}

bool D3D12MrhiReplayer::init_core_pipeline_objects(std::string &err_out) {
    HRESULT hr = device_->CreateCommandAllocator(D3D12_COMMAND_LIST_TYPE_DIRECT, IID_PPV_ARGS(&cmd_alloc_));
    if (FAILED(hr)) { err_out = "CreateCommandAllocator failed"; return false; }

    hr = device_->CreateCommandList(0, D3D12_COMMAND_LIST_TYPE_DIRECT, cmd_alloc_.Get(), nullptr, IID_PPV_ARGS(&cmd_list_));
    if (FAILED(hr)) { err_out = "CreateCommandList failed"; return false; }
    cmd_list_->Close();

    hr = device_->CreateFence(0, D3D12_FENCE_FLAG_NONE, IID_PPV_ARGS(&fence_));
    if (FAILED(hr)) { err_out = "CreateFence failed"; return false; }
    fence_event_ = CreateEventW(nullptr, FALSE, FALSE, nullptr);
    if (fence_event_ == nullptr) { err_out = "CreateEventW failed"; return false; }

    /* Descriptor heaps: RTV (4), DSV (2), SRV (16 shader-visible), Sampler (4 shader-visible). */
    D3D12_DESCRIPTOR_HEAP_DESC rtv_desc{};
    rtv_desc.NumDescriptors = 4;
    rtv_desc.Type = D3D12_DESCRIPTOR_HEAP_TYPE_RTV;
    if (FAILED(device_->CreateDescriptorHeap(&rtv_desc, IID_PPV_ARGS(&rtv_heap_)))) {
        err_out = "CreateDescriptorHeap(RTV) failed";
        return false;
    }
    rtv_desc_size_ = device_->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_RTV);

    D3D12_DESCRIPTOR_HEAP_DESC dsv_desc{};
    dsv_desc.NumDescriptors = 2;
    dsv_desc.Type = D3D12_DESCRIPTOR_HEAP_TYPE_DSV;
    if (FAILED(device_->CreateDescriptorHeap(&dsv_desc, IID_PPV_ARGS(&dsv_heap_)))) {
        err_out = "CreateDescriptorHeap(DSV) failed";
        return false;
    }

    D3D12_DESCRIPTOR_HEAP_DESC srv_desc{};
    srv_desc.NumDescriptors = 128;
    srv_desc.Type = D3D12_DESCRIPTOR_HEAP_TYPE_CBV_SRV_UAV;
    srv_desc.Flags = D3D12_DESCRIPTOR_HEAP_FLAG_SHADER_VISIBLE;
    if (FAILED(device_->CreateDescriptorHeap(&srv_desc, IID_PPV_ARGS(&srv_heap_)))) {
        err_out = "CreateDescriptorHeap(SRV) failed";
        return false;
    }
    srv_desc_size_ = device_->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_CBV_SRV_UAV);

    D3D12_DESCRIPTOR_HEAP_DESC samp_desc{};
    samp_desc.NumDescriptors = 4;
    samp_desc.Type = D3D12_DESCRIPTOR_HEAP_TYPE_SAMPLER;
    samp_desc.Flags = D3D12_DESCRIPTOR_HEAP_FLAG_SHADER_VISIBLE;
    if (FAILED(device_->CreateDescriptorHeap(&samp_desc, IID_PPV_ARGS(&sampler_heap_)))) {
        err_out = "CreateDescriptorHeap(SAMPLER) failed";
        return false;
    }
    sampler_desc_size_ = device_->GetDescriptorHandleIncrementSize(D3D12_DESCRIPTOR_HEAP_TYPE_SAMPLER);

    /* Populate all 4 MRHI built-in samplers:
     * 0: NEAREST + CLAMP, 1: LINEAR + CLAMP, 2: NEAREST + WRAP, 3: LINEAR + WRAP. */
    const struct {
        D3D12_FILTER filter;
        D3D12_TEXTURE_ADDRESS_MODE addr;
    } kSamplers[4] = {
        {D3D12_FILTER_MIN_MAG_MIP_POINT,  D3D12_TEXTURE_ADDRESS_MODE_CLAMP},
        {D3D12_FILTER_MIN_MAG_MIP_LINEAR, D3D12_TEXTURE_ADDRESS_MODE_CLAMP},
        {D3D12_FILTER_MIN_MAG_MIP_POINT,  D3D12_TEXTURE_ADDRESS_MODE_WRAP},
        {D3D12_FILTER_MIN_MAG_MIP_LINEAR, D3D12_TEXTURE_ADDRESS_MODE_WRAP},
    };
    for (UINT s = 0; s < 4u; ++s) {
        D3D12_SAMPLER_DESC sd{};
        sd.Filter = kSamplers[s].filter;
        sd.AddressU = kSamplers[s].addr;
        sd.AddressV = kSamplers[s].addr;
        sd.AddressW = kSamplers[s].addr;
        sd.MaxLOD = D3D12_FLOAT32_MAX;
        D3D12_CPU_DESCRIPTOR_HANDLE sh = sampler_heap_->GetCPUDescriptorHandleForHeapStart();
        sh.ptr += static_cast<SIZE_T>(s) * sampler_desc_size_;
        device_->CreateSampler(&sd, sh);
    }

    /* Initialize 256 identity mat3x4 bones (12,288 B matching HANDLE_BONES_UBO). */
    bones_identity_.assign(256u * 12u, 0.0f);
    for (size_t b = 0; b < 256u; ++b) {
        bones_identity_[b * 12u + 0u] = 1.0f;
        bones_identity_[b * 12u + 5u] = 1.0f;
        bones_identity_[b * 12u + 10u] = 1.0f;
    }

    /* Compile UI48 root signature (4 root constants + 4 SRV table + 1 Sampler table). */
    D3D12_DESCRIPTOR_RANGE srv_range{};
    srv_range.RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SRV;
    srv_range.NumDescriptors = 4;
    srv_range.BaseShaderRegister = 0;

    D3D12_DESCRIPTOR_RANGE samp_range{};
    samp_range.RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SAMPLER;
    samp_range.NumDescriptors = 1;
    samp_range.BaseShaderRegister = 0;

    D3D12_ROOT_PARAMETER params[3]{};
    params[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
    params[0].Constants.ShaderRegister = 0;
    params[0].Constants.Num32BitValues = 4;
    params[0].ShaderVisibility = D3D12_SHADER_VISIBILITY_ALL;

    params[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
    params[1].DescriptorTable.NumDescriptorRanges = 1;
    params[1].DescriptorTable.pDescriptorRanges = &srv_range;
    params[1].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

    params[2].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
    params[2].DescriptorTable.NumDescriptorRanges = 1;
    params[2].DescriptorTable.pDescriptorRanges = &samp_range;
    params[2].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

    D3D12_ROOT_SIGNATURE_DESC rs_desc{};
    rs_desc.NumParameters = 3;
    rs_desc.pParameters = params;
    rs_desc.Flags = D3D12_ROOT_SIGNATURE_FLAG_ALLOW_INPUT_ASSEMBLER_INPUT_LAYOUT;

    Microsoft::WRL::ComPtr<ID3DBlob> sig_blob, err_blob;
    if (FAILED(D3D12SerializeRootSignature(&rs_desc, D3D_ROOT_SIGNATURE_VERSION_1, &sig_blob, &err_blob))) {
        err_out = "D3D12SerializeRootSignature(ui48) failed";
        return false;
    }
    if (FAILED(device_->CreateRootSignature(0, sig_blob->GetBufferPointer(), sig_blob->GetBufferSize(),
                                            IID_PPV_ARGS(&ui48_root_sig_)))) {
        err_out = "CreateRootSignature(ui48) failed";
        return false;
    }

    /* Compile UI48 VS & PS */
    Microsoft::WRL::ComPtr<ID3DBlob> vs_blob, ps_blob;
    if (FAILED(D3DCompile(kUi48Hlsl, std::strlen(kUi48Hlsl), "ui48.hlsl", nullptr, nullptr,
                          "VSMain", "vs_5_0", 0, 0, &vs_blob, &err_blob))) {
        err_out = std::string("UI48 VS compile failed: ")
                + (err_blob ? static_cast<const char *>(err_blob->GetBufferPointer()) : "");
        return false;
    }
    if (FAILED(D3DCompile(kUi48Hlsl, std::strlen(kUi48Hlsl), "ui48.hlsl", nullptr, nullptr,
                          "PSMain", "ps_5_0", 0, 0, &ps_blob, &err_blob))) {
        err_out = std::string("UI48 PS compile failed: ")
                + (err_blob ? static_cast<const char *>(err_blob->GetBufferPointer()) : "");
        return false;
    }

    D3D12_INPUT_ELEMENT_DESC il[] = {
        {"RECT",   0, DXGI_FORMAT_R32G32B32A32_FLOAT, 0,  0, D3D12_INPUT_CLASSIFICATION_PER_INSTANCE_DATA, 1},
        {"UVRECT", 0, DXGI_FORMAT_R16G16B16A16_UNORM, 0, 16, D3D12_INPUT_CLASSIFICATION_PER_INSTANCE_DATA, 1},
        {"COLOR",  0, DXGI_FORMAT_R8G8B8A8_UNORM,     0, 24, D3D12_INPUT_CLASSIFICATION_PER_INSTANCE_DATA, 1},
        {"STYLE",  0, DXGI_FORMAT_R8G8B8A8_UINT,      0, 28, D3D12_INPUT_CLASSIFICATION_PER_INSTANCE_DATA, 1},
        {"COLOR",  1, DXGI_FORMAT_R8G8B8A8_UNORM,     0, 32, D3D12_INPUT_CLASSIFICATION_PER_INSTANCE_DATA, 1},
        {"AUX",    0, DXGI_FORMAT_R8G8B8A8_UINT,      0, 36, D3D12_INPUT_CLASSIFICATION_PER_INSTANCE_DATA, 1},
        {"CLIP",   0, DXGI_FORMAT_R16G16B16A16_UINT,  0, 40, D3D12_INPUT_CLASSIFICATION_PER_INSTANCE_DATA, 1},
    };

    D3D12_GRAPHICS_PIPELINE_STATE_DESC pso{};
    pso.pRootSignature = ui48_root_sig_.Get();
    pso.VS = {vs_blob->GetBufferPointer(), vs_blob->GetBufferSize()};
    pso.PS = {ps_blob->GetBufferPointer(), ps_blob->GetBufferSize()};
    pso.InputLayout = {il, static_cast<UINT>(sizeof(il) / sizeof(il[0]))};
    pso.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
    pso.NumRenderTargets = 1;
    pso.RTVFormats[0] = rtv_format_;
    pso.SampleDesc.Count = 1;
    pso.SampleMask = UINT_MAX;
    pso.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
    pso.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
    pso.BlendState.RenderTarget[0].BlendEnable = TRUE;
    pso.BlendState.RenderTarget[0].SrcBlend = D3D12_BLEND_SRC_ALPHA;
    pso.BlendState.RenderTarget[0].DestBlend = D3D12_BLEND_INV_SRC_ALPHA;
    pso.BlendState.RenderTarget[0].BlendOp = D3D12_BLEND_OP_ADD;
    pso.BlendState.RenderTarget[0].SrcBlendAlpha = D3D12_BLEND_ONE;
    pso.BlendState.RenderTarget[0].DestBlendAlpha = D3D12_BLEND_INV_SRC_ALPHA;
    pso.BlendState.RenderTarget[0].BlendOpAlpha = D3D12_BLEND_OP_ADD;
    pso.BlendState.RenderTarget[0].RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;

    if (FAILED(device_->CreateGraphicsPipelineState(&pso, IID_PPV_ARGS(&ui48_pso_)))) {
        err_out = "CreateGraphicsPipelineState(ui48) failed";
        return false;
    }

    /* Compile Depth Normalization pipeline (vertical-flip + 1.0 - d for forward-Z -> R32_FLOAT). */
    D3D12_DESCRIPTOR_RANGE dn_srv{};
    dn_srv.RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SRV;
    dn_srv.NumDescriptors = 1;
    dn_srv.BaseShaderRegister = 0;

    D3D12_ROOT_PARAMETER dn_params[3]{};
    dn_params[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
    dn_params[0].Constants.ShaderRegister = 0;
    dn_params[0].Constants.Num32BitValues = 4;
    dn_params[0].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

    dn_params[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
    dn_params[1].DescriptorTable.NumDescriptorRanges = 1;
    dn_params[1].DescriptorTable.pDescriptorRanges = &dn_srv;
    dn_params[1].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

    dn_params[2].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
    dn_params[2].DescriptorTable.NumDescriptorRanges = 1;
    dn_params[2].DescriptorTable.pDescriptorRanges = &samp_range;
    dn_params[2].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

    D3D12_ROOT_SIGNATURE_DESC dn_rs{};
    dn_rs.NumParameters = 3;
    dn_rs.pParameters = dn_params;
    if (FAILED(D3D12SerializeRootSignature(&dn_rs, D3D_ROOT_SIGNATURE_VERSION_1, &sig_blob, &err_blob)) ||
        FAILED(device_->CreateRootSignature(0, sig_blob->GetBufferPointer(), sig_blob->GetBufferSize(),
                                            IID_PPV_ARGS(&depth_norm_root_sig_)))) {
        err_out = "CreateRootSignature(depth_norm) failed";
        return false;
    }

    Microsoft::WRL::ComPtr<ID3DBlob> dn_vs, dn_ps;
    if (FAILED(D3DCompile(kDepthNormHlsl, std::strlen(kDepthNormHlsl), "depth_norm.hlsl", nullptr, nullptr,
                          "VSMain", "vs_5_0", 0, 0, &dn_vs, &err_blob)) ||
        FAILED(D3DCompile(kDepthNormHlsl, std::strlen(kDepthNormHlsl), "depth_norm.hlsl", nullptr, nullptr,
                          "PSMain", "ps_5_0", 0, 0, &dn_ps, &err_blob))) {
        err_out = "DepthNorm shader compile failed";
        return false;
    }

    D3D12_GRAPHICS_PIPELINE_STATE_DESC dn_pso{};
    dn_pso.pRootSignature = depth_norm_root_sig_.Get();
    dn_pso.VS = {dn_vs->GetBufferPointer(), dn_vs->GetBufferSize()};
    dn_pso.PS = {dn_ps->GetBufferPointer(), dn_ps->GetBufferSize()};
    dn_pso.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
    dn_pso.NumRenderTargets = 1;
    dn_pso.RTVFormats[0] = DXGI_FORMAT_R32_FLOAT;
    dn_pso.SampleDesc.Count = 1;
    dn_pso.SampleMask = UINT_MAX;
    dn_pso.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
    dn_pso.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
    dn_pso.BlendState.RenderTarget[0].RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;
    if (FAILED(device_->CreateGraphicsPipelineState(&dn_pso, IID_PPV_ARGS(&depth_norm_pso_)))) {
        err_out = "CreateGraphicsPipelineState(depth_norm) failed";
        return false;
    }

    /* Compile 3D VFX (VfxVert24) Root Signature + Forward-Z / Reversed-Z Alpha & Additive PSOs. */
    {
        D3D12_DESCRIPTOR_RANGE t0{};
        t0.RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SRV;
        t0.NumDescriptors = 1;
        t0.BaseShaderRegister = 0;

        D3D12_ROOT_PARAMETER vp[3]{};
        vp[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_CBV;
        vp[0].Descriptor.ShaderRegister = 0;
        vp[0].ShaderVisibility = D3D12_SHADER_VISIBILITY_ALL;
        vp[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
        vp[1].DescriptorTable.NumDescriptorRanges = 1;
        vp[1].DescriptorTable.pDescriptorRanges = &t0;
        vp[1].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        vp[2].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
        vp[2].DescriptorTable.NumDescriptorRanges = 1;
        vp[2].DescriptorTable.pDescriptorRanges = &samp_range;
        vp[2].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

        D3D12_ROOT_SIGNATURE_DESC rsd{};
        rsd.NumParameters = 3;
        rsd.pParameters = vp;
        rsd.Flags = D3D12_ROOT_SIGNATURE_FLAG_ALLOW_INPUT_ASSEMBLER_INPUT_LAYOUT;
        if (FAILED(D3D12SerializeRootSignature(&rsd, D3D_ROOT_SIGNATURE_VERSION_1, &sig_blob, &err_blob)) ||
            FAILED(device_->CreateRootSignature(0, sig_blob->GetBufferPointer(), sig_blob->GetBufferSize(),
                                                IID_PPV_ARGS(&vfx24_root_sig_)))) {
            err_out = "CreateRootSignature(vfx24) failed";
            return false;
        }

        Microsoft::WRL::ComPtr<ID3DBlob> v_vs, v_ps, v_dash_ps;
        if (FAILED(D3DCompile(kVfx24Hlsl, std::strlen(kVfx24Hlsl), "vfx24.hlsl", nullptr, nullptr,
                              "VSMain", "vs_5_0", 0, 0, &v_vs, &err_blob)) ||
            FAILED(D3DCompile(kVfx24Hlsl, std::strlen(kVfx24Hlsl), "vfx24.hlsl", nullptr, nullptr,
                              "PSMain", "ps_5_0", 0, 0, &v_ps, &err_blob)) ||
            FAILED(D3DCompile(kVfx24Hlsl, std::strlen(kVfx24Hlsl), "vfx24.hlsl", nullptr, nullptr,
                              "PSMainDash", "ps_5_0", 0, 0, &v_dash_ps, &err_blob))) {
            err_out = std::string("Vfx24 shader compile failed: ")
                    + (err_blob ? static_cast<const char *>(err_blob->GetBufferPointer()) : "");
            return false;
        }
        vfx24_vs_blob_ = v_vs;
        vfx24_ps_blob_ = v_ps;
        vfx24_dash_ps_blob_ = v_dash_ps;

        D3D12_INPUT_ELEMENT_DESC vil[] = {
            {"POSITION", 0, DXGI_FORMAT_R32G32B32_FLOAT, 0,  0, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
            {"TEXCOORD", 0, DXGI_FORMAT_R32G32_FLOAT,    0, 12, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
            {"COLOR",    0, DXGI_FORMAT_R8G8B8A8_UNORM,  0, 20, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
        };

        auto make_vfx_pso = [&](bool additive, bool forward_z, Microsoft::WRL::ComPtr<ID3D12PipelineState> &dst) -> bool {
            D3D12_GRAPHICS_PIPELINE_STATE_DESC pd{};
            pd.pRootSignature = vfx24_root_sig_.Get();
            pd.VS = {v_vs->GetBufferPointer(), v_vs->GetBufferSize()};
            pd.PS = {v_ps->GetBufferPointer(), v_ps->GetBufferSize()};
            pd.InputLayout = {vil, 3u};
            pd.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
            pd.NumRenderTargets = 1;
            pd.RTVFormats[0] = rtv_format_;
            pd.DSVFormat = DXGI_FORMAT_D32_FLOAT;
            pd.SampleDesc.Count = 1;
            pd.SampleMask = UINT_MAX;
            pd.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
            pd.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
            pd.DepthStencilState.DepthEnable = TRUE;
            pd.DepthStencilState.DepthWriteMask = D3D12_DEPTH_WRITE_MASK_ZERO;
            pd.DepthStencilState.DepthFunc = forward_z ? D3D12_COMPARISON_FUNC_LESS_EQUAL
                                                       : D3D12_COMPARISON_FUNC_GREATER_EQUAL;
            pd.BlendState.RenderTarget[0].BlendEnable = TRUE;
            pd.BlendState.RenderTarget[0].SrcBlend = D3D12_BLEND_SRC_ALPHA;
            pd.BlendState.RenderTarget[0].DestBlend = additive ? D3D12_BLEND_ONE : D3D12_BLEND_INV_SRC_ALPHA;
            pd.BlendState.RenderTarget[0].BlendOp = D3D12_BLEND_OP_ADD;
            pd.BlendState.RenderTarget[0].SrcBlendAlpha = D3D12_BLEND_ONE;
            pd.BlendState.RenderTarget[0].DestBlendAlpha = D3D12_BLEND_INV_SRC_ALPHA;
            pd.BlendState.RenderTarget[0].BlendOpAlpha = D3D12_BLEND_OP_ADD;
            pd.BlendState.RenderTarget[0].RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;
            return SUCCEEDED(device_->CreateGraphicsPipelineState(&pd, IID_PPV_ARGS(&dst)));
        };

        if (!make_vfx_pso(false, true, vfx24_alpha_fwd_pso_) ||
            !make_vfx_pso(false, false, vfx24_alpha_rev_pso_) ||
            !make_vfx_pso(true, true, vfx24_add_fwd_pso_) ||
            !make_vfx_pso(true, false, vfx24_add_rev_pso_)) {
            err_out = "CreateGraphicsPipelineState(vfx24) failed";
            return false;
        }
    }

    /* Compile 3D World Mesh (Vertex32) Root Signature + Forward-Z / Reversed-Z Opaque PSOs. */
    {
        D3D12_DESCRIPTOR_RANGE t0{};
        t0.RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SRV;
        t0.NumDescriptors = 1;
        t0.BaseShaderRegister = 0;

        D3D12_ROOT_PARAMETER mp[4]{};
        mp[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_CBV;
        mp[0].Descriptor.ShaderRegister = 0;
        mp[0].ShaderVisibility = D3D12_SHADER_VISIBILITY_ALL;
        mp[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
        mp[1].Constants.ShaderRegister = 1;
        mp[1].Constants.Num32BitValues = 28; /* 112 bytes */
        mp[1].ShaderVisibility = D3D12_SHADER_VISIBILITY_ALL;
        mp[2].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
        mp[2].DescriptorTable.NumDescriptorRanges = 1;
        mp[2].DescriptorTable.pDescriptorRanges = &t0;
        mp[2].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        mp[3].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
        mp[3].DescriptorTable.NumDescriptorRanges = 1;
        mp[3].DescriptorTable.pDescriptorRanges = &samp_range;
        mp[3].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

        D3D12_ROOT_SIGNATURE_DESC rsd{};
        rsd.NumParameters = 4;
        rsd.pParameters = mp;
        rsd.Flags = D3D12_ROOT_SIGNATURE_FLAG_ALLOW_INPUT_ASSEMBLER_INPUT_LAYOUT;
        if (FAILED(D3D12SerializeRootSignature(&rsd, D3D_ROOT_SIGNATURE_VERSION_1, &sig_blob, &err_blob)) ||
            FAILED(device_->CreateRootSignature(0, sig_blob->GetBufferPointer(), sig_blob->GetBufferSize(),
                                                IID_PPV_ARGS(&v32_root_sig_)))) {
            err_out = "CreateRootSignature(v32) failed";
            return false;
        }

        Microsoft::WRL::ComPtr<ID3DBlob> m_vs, m_ps;
        if (FAILED(D3DCompile(kV32Hlsl, std::strlen(kV32Hlsl), "v32.hlsl", nullptr, nullptr,
                              "VSMain", "vs_5_0", 0, 0, &m_vs, &err_blob)) ||
            FAILED(D3DCompile(kV32Hlsl, std::strlen(kV32Hlsl), "v32.hlsl", nullptr, nullptr,
                              "PSMain", "ps_5_0", 0, 0, &m_ps, &err_blob))) {
            err_out = std::string("V32 shader compile failed: ")
                    + (err_blob ? static_cast<const char *>(err_blob->GetBufferPointer()) : "");
            return false;
        }

        D3D12_INPUT_ELEMENT_DESC mil[] = {
            {"POSITION",     0, DXGI_FORMAT_R32G32B32_FLOAT, 0,  0, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
            {"NORMAL",       0, DXGI_FORMAT_R32_UINT,        0, 12, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
            {"TEXCOORD",     0, DXGI_FORMAT_R32G32_FLOAT,    0, 16, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
            {"COLOR",        0, DXGI_FORMAT_R8G8B8A8_UNORM,  0, 24, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
            {"BLENDINDICES", 0, DXGI_FORMAT_R32_UINT,        0, 28, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
        };

        auto make_v32_pso = [&](bool forward_z, Microsoft::WRL::ComPtr<ID3D12PipelineState> &dst) -> bool {
            D3D12_GRAPHICS_PIPELINE_STATE_DESC pd{};
            pd.pRootSignature = v32_root_sig_.Get();
            pd.VS = {m_vs->GetBufferPointer(), m_vs->GetBufferSize()};
            pd.PS = {m_ps->GetBufferPointer(), m_ps->GetBufferSize()};
            pd.InputLayout = {mil, 5u};
            pd.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
            pd.NumRenderTargets = 1;
            pd.RTVFormats[0] = rtv_format_;
            pd.DSVFormat = DXGI_FORMAT_D32_FLOAT;
            pd.SampleDesc.Count = 1;
            pd.SampleMask = UINT_MAX;
            pd.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
            pd.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
            pd.DepthStencilState.DepthEnable = TRUE;
            pd.DepthStencilState.DepthWriteMask = D3D12_DEPTH_WRITE_MASK_ALL;
            pd.DepthStencilState.DepthFunc = forward_z ? D3D12_COMPARISON_FUNC_LESS_EQUAL
                                                       : D3D12_COMPARISON_FUNC_GREATER_EQUAL;
            pd.BlendState.RenderTarget[0].RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;
            return SUCCEEDED(device_->CreateGraphicsPipelineState(&pd, IID_PPV_ARGS(&dst)));
        };

        if (!make_v32_pso(true, v32_opaque_fwd_pso_) || !make_v32_pso(false, v32_opaque_rev_pso_)) {
            err_out = "CreateGraphicsPipelineState(v32) failed";
            return false;
        }
    }

    /* Compile Fullscreen Look-Grade / Volumetric Fog Post-Pass (PIPE_LOOK_GRADE). */
    {
        D3D12_DESCRIPTOR_RANGE lg_srv{};
        lg_srv.RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SRV;
        lg_srv.NumDescriptors = 2; /* t0 = SCENE_COLOR_COPY, t1 = HANDLE_MAIN_DEPTH */
        lg_srv.BaseShaderRegister = 0;

        D3D12_ROOT_PARAMETER lp[3]{};
        lp[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
        lp[0].Constants.ShaderRegister = 0;
        lp[0].Constants.Num32BitValues = 8; /* 32 bytes */
        lp[0].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        lp[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
        lp[1].DescriptorTable.NumDescriptorRanges = 1;
        lp[1].DescriptorTable.pDescriptorRanges = &lg_srv;
        lp[1].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        lp[2].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
        lp[2].DescriptorTable.NumDescriptorRanges = 1;
        lp[2].DescriptorTable.pDescriptorRanges = &samp_range;
        lp[2].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

        D3D12_ROOT_SIGNATURE_DESC rsd{};
        rsd.NumParameters = 3;
        rsd.pParameters = lp;
        if (FAILED(D3D12SerializeRootSignature(&rsd, D3D_ROOT_SIGNATURE_VERSION_1, &sig_blob, &err_blob)) ||
            FAILED(device_->CreateRootSignature(0, sig_blob->GetBufferPointer(), sig_blob->GetBufferSize(),
                                                IID_PPV_ARGS(&look_grade_root_sig_)))) {
            err_out = "CreateRootSignature(look_grade) failed";
            return false;
        }

        Microsoft::WRL::ComPtr<ID3DBlob> l_vs, l_ps;
        if (FAILED(D3DCompile(kLookGradeHlsl, std::strlen(kLookGradeHlsl), "look_grade.hlsl", nullptr, nullptr,
                              "VSMain", "vs_5_0", 0, 0, &l_vs, &err_blob)) ||
            FAILED(D3DCompile(kLookGradeHlsl, std::strlen(kLookGradeHlsl), "look_grade.hlsl", nullptr, nullptr,
                              "PSMain", "ps_5_0", 0, 0, &l_ps, &err_blob))) {
            err_out = std::string("LookGrade shader compile failed: ")
                    + (err_blob ? static_cast<const char *>(err_blob->GetBufferPointer()) : "");
            return false;
        }

        D3D12_GRAPHICS_PIPELINE_STATE_DESC pd{};
        pd.pRootSignature = look_grade_root_sig_.Get();
        pd.VS = {l_vs->GetBufferPointer(), l_vs->GetBufferSize()};
        pd.PS = {l_ps->GetBufferPointer(), l_ps->GetBufferSize()};
        pd.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
        pd.NumRenderTargets = 1;
        pd.RTVFormats[0] = rtv_format_;
        pd.SampleDesc.Count = 1;
        pd.SampleMask = UINT_MAX;
        pd.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
        pd.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
        pd.BlendState.RenderTarget[0].RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;
        if (FAILED(device_->CreateGraphicsPipelineState(&pd, IID_PPV_ARGS(&look_grade_pso_)))) {
            err_out = "CreateGraphicsPipelineState(look_grade) failed";
            return false;
        }
    }

    /* Scene depth (1x or multisampled) -> top-down R32_FLOAT Reverse-Z. */
    {
        static constexpr char kDepthRevzHlsl[] = R"(
cbuffer ResolveParams : register(b0) { float4 params; };
#ifdef MSAA
Texture2DMS<float> tDepth : register(t0);
#define LOAD(xy) tDepth.Load(xy, 0)
#else
Texture2D<float> tDepth : register(t0);
#define LOAD(xy) tDepth.Load(int3(xy, 0))
#endif
struct VSOut { float4 pos : SV_Position; };
VSOut VSMain(uint vid : SV_VertexID) {
    VSOut o;
    float2 uv = float2((vid << 1) & 2, vid & 2);
    o.pos = float4(uv * float2(2.0, -2.0) + float2(-1.0, 1.0), 0.0, 1.0);
    return o;
}
float PSMain(VSOut i) : SV_Target0 {
    float d = LOAD(int2(i.pos.xy));
    return (params.x > 0.5) ? (1.0 - d) : d;
}
)";
        D3D12_DESCRIPTOR_RANGE srv{};
        srv.RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SRV;
        srv.NumDescriptors = 1;
        D3D12_ROOT_PARAMETER rp[2]{};
        rp[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_32BIT_CONSTANTS;
        rp[0].Constants.Num32BitValues = 4;
        rp[0].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        rp[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
        rp[1].DescriptorTable.NumDescriptorRanges = 1;
        rp[1].DescriptorTable.pDescriptorRanges = &srv;
        rp[1].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        D3D12_ROOT_SIGNATURE_DESC rsd{};
        rsd.NumParameters = 2;
        rsd.pParameters = rp;
        if (FAILED(D3D12SerializeRootSignature(&rsd, D3D_ROOT_SIGNATURE_VERSION_1, &sig_blob, &err_blob)) ||
            FAILED(device_->CreateRootSignature(0, sig_blob->GetBufferPointer(), sig_blob->GetBufferSize(),
                                                IID_PPV_ARGS(&depth_revz_root_sig_)))) {
            err_out = "CreateRootSignature(depth_revz) failed";
            return false;
        }
        const D3D_SHADER_MACRO msaa_def[] = {{"MSAA", "1"}, {nullptr, nullptr}};
        for (int ms = 0; ms < 2; ++ms) {
            const D3D_SHADER_MACRO *defs = (ms == 1) ? msaa_def : nullptr;
            Microsoft::WRL::ComPtr<ID3DBlob> vs, ps;
            if (FAILED(D3DCompile(kDepthRevzHlsl, std::strlen(kDepthRevzHlsl), "depth_revz.hlsl",
                                  defs, nullptr, "VSMain", "vs_5_0", 0, 0, &vs, &err_blob)) ||
                FAILED(D3DCompile(kDepthRevzHlsl, std::strlen(kDepthRevzHlsl), "depth_revz.hlsl",
                                  defs, nullptr, "PSMain", "ps_5_0", 0, 0, &ps, &err_blob))) {
                err_out = "Depth resolve shader compile failed";
                return false;
            }
            D3D12_GRAPHICS_PIPELINE_STATE_DESC pd{};
            pd.pRootSignature = depth_revz_root_sig_.Get();
            pd.VS = {vs->GetBufferPointer(), vs->GetBufferSize()};
            pd.PS = {ps->GetBufferPointer(), ps->GetBufferSize()};
            pd.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
            pd.NumRenderTargets = 1;
            pd.RTVFormats[0] = DXGI_FORMAT_R32_FLOAT;
            pd.SampleDesc.Count = 1;
            pd.SampleMask = UINT_MAX;
            pd.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
            pd.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
            pd.BlendState.RenderTarget[0].RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;
            if (FAILED(device_->CreateGraphicsPipelineState(&pd, IID_PPV_ARGS(&depth_revz_pso_[ms])))) {
                err_out = "CreateGraphicsPipelineState(depth_revz) failed";
                return false;
            }
        }
    }

    /* Compile shared Post-Pass Root Signature (24 DWORDs) + Fullscreen VS matching SpirvToHlsl PSIn. */
    {
        static constexpr char kPostPassVsHlsl[] = R"(
cbuffer FrameUbo : register(b0) {
    column_major float4x4 viewProj;
    float4 camPosFov;
    float4 viewportTime;
    float4 camRotRd;
    float4 lightEnv;
    float4 atmo[8];
};
struct PSIn {
    float4 sv_pos : SV_Position;
    float2 vUv    : TEXCOORD0;
    nointerpolation float2 vpSize : TEXCOORD1;
};
PSIn VSMain(uint vid : SV_VertexID) {
    PSIn o;
    float2 p = float2((vid == 1u) ? 3.0 : -1.0, (vid == 2u) ? 3.0 : -1.0);
    o.sv_pos = float4(p, 0.0, 1.0);
    o.vUv = (p + 1.0) * 0.5;
    o.vpSize = max(viewportTime.xy, float2(1.0, 1.0));
    return o;
}
)";
        D3D12_DESCRIPTOR_RANGE srv_ranges[6]{};
        D3D12_DESCRIPTOR_RANGE smp_ranges[6]{};
        D3D12_ROOT_PARAMETER pp_params[18]{};

        /* 0: b0 FrameUbo, 1: b1 PushConstants */
        pp_params[0].ParameterType = D3D12_ROOT_PARAMETER_TYPE_CBV;
        pp_params[0].Descriptor.ShaderRegister = 0;
        pp_params[0].ShaderVisibility = D3D12_SHADER_VISIBILITY_ALL;
        pp_params[1].ParameterType = D3D12_ROOT_PARAMETER_TYPE_CBV;
        pp_params[1].Descriptor.ShaderRegister = 1;
        pp_params[1].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;

        /* 2..5: b3..b6 extra mod UBOs */
        for (UINT k = 0; k < 4u; ++k) {
            pp_params[2u + k].ParameterType = D3D12_ROOT_PARAMETER_TYPE_CBV;
            pp_params[2u + k].Descriptor.ShaderRegister = 3u + k;
            pp_params[2u + k].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        }
        /* 6..11: t1..t6 individual SRV tables */
        for (UINT k = 0; k < 6u; ++k) {
            srv_ranges[k].RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SRV;
            srv_ranges[k].NumDescriptors = 1;
            srv_ranges[k].BaseShaderRegister = 1u + k;
            pp_params[6u + k].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
            pp_params[6u + k].DescriptorTable.NumDescriptorRanges = 1;
            pp_params[6u + k].DescriptorTable.pDescriptorRanges = &srv_ranges[k];
            pp_params[6u + k].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        }
        /* 12..17: s1..s6 individual Sampler tables */
        for (UINT k = 0; k < 6u; ++k) {
            smp_ranges[k].RangeType = D3D12_DESCRIPTOR_RANGE_TYPE_SAMPLER;
            smp_ranges[k].NumDescriptors = 1;
            smp_ranges[k].BaseShaderRegister = 1u + k;
            pp_params[12u + k].ParameterType = D3D12_ROOT_PARAMETER_TYPE_DESCRIPTOR_TABLE;
            pp_params[12u + k].DescriptorTable.NumDescriptorRanges = 1;
            pp_params[12u + k].DescriptorTable.pDescriptorRanges = &smp_ranges[k];
            pp_params[12u + k].ShaderVisibility = D3D12_SHADER_VISIBILITY_PIXEL;
        }

        D3D12_ROOT_SIGNATURE_DESC rsd{};
        rsd.NumParameters = 18;
        rsd.pParameters = pp_params;
        if (FAILED(D3D12SerializeRootSignature(&rsd, D3D_ROOT_SIGNATURE_VERSION_1, &sig_blob, &err_blob)) ||
            FAILED(device_->CreateRootSignature(0, sig_blob->GetBufferPointer(), sig_blob->GetBufferSize(),
                                                IID_PPV_ARGS(&post_pass_root_sig_)))) {
            err_out = "CreateRootSignature(post_pass) failed";
            return false;
        }
        if (FAILED(D3DCompile(kPostPassVsHlsl, std::strlen(kPostPassVsHlsl), "post_pass_vs.hlsl",
                              nullptr, nullptr, "VSMain", "vs_5_0", 0, 0, &post_pass_vs_blob_, &err_blob))) {
            err_out = std::string("PostPass VS compile failed: ")
                    + (err_blob ? static_cast<const char *>(err_blob->GetBufferPointer()) : "");
            return false;
        }
    }

    /* Create 1x1 white fallback texture and bind it to SRV slots 0..3 initially. */
    D3D12_HEAP_PROPERTIES def_heap{};
    def_heap.Type = D3D12_HEAP_TYPE_DEFAULT;
    D3D12_RESOURCE_DESC td{};
    td.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    td.Width = 1;
    td.Height = 1;
    td.DepthOrArraySize = 1;
    td.MipLevels = 1;
    td.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    td.SampleDesc.Count = 1;
    if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &td,
                                                D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE,
                                                nullptr, IID_PPV_ARGS(&white_tex_)))) {
        err_out = "CreateCommittedResource(white_tex) failed";
        return false;
    }

    /* Create 256x256 initial item atlas (scalable up to 4096x4096 in live client). */
    td.Width = 256;
    td.Height = 256;
    if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &td,
                                                D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE,
                                                nullptr, IID_PPV_ARGS(&item_atlas_tex_)))) {
        err_out = "CreateCommittedResource(item_atlas) failed";
        return false;
    }

    D3D12_SHADER_RESOURCE_VIEW_DESC sv{};
    sv.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    sv.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
    sv.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
    sv.Texture2D.MipLevels = 1;
    srv_slot_used_.fill(false);
    for (UINT slot = 0; slot < 128u; ++slot) {
        if (slot >= 5u && slot < 16u) continue;
        D3D12_CPU_DESCRIPTOR_HANDLE h = srv_heap_->GetCPUDescriptorHandleForHeapStart();
        h.ptr += static_cast<SIZE_T>(slot) * srv_desc_size_;
        ID3D12Resource *res = (slot == 2u) ? item_atlas_tex_.Get() : white_tex_.Get();
        device_->CreateShaderResourceView(res, &sv, h);
    }
    for (UINT slot = 0; slot < 16u; ++slot) srv_slot_used_[slot] = true;

    const uint8_t white_px[4] = {255, 255, 255, 255};
    if (!upload_texture_rgba8(MRHI_HANDLE_TEX_WHITE, 1u, 1u, white_px, err_out)) {
        return false;
    }

    /* Create 1x1 R32_FLOAT zero (sky) fallback depth texture & clear it to 0.0f for SRV slot 15. */
    {
        D3D12_RESOURCE_DESC fd{};
        fd.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
        fd.Width = 1;
        fd.Height = 1;
        fd.DepthOrArraySize = 1;
        fd.MipLevels = 1;
        fd.Format = DXGI_FORMAT_R32_FLOAT;
        fd.SampleDesc.Count = 1;
        fd.Flags = D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET;
        D3D12_CLEAR_VALUE cv{};
        cv.Format = DXGI_FORMAT_R32_FLOAT;
        if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &fd,
                                                    D3D12_RESOURCE_STATE_RENDER_TARGET,
                                                    &cv, IID_PPV_ARGS(&fallback_revz_depth_tex_)))) {
            err_out = "CreateCommittedResource(fallback_revz_depth) failed";
            return false;
        }
        D3D12_CPU_DESCRIPTOR_HANDLE rtv2 = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
        rtv2.ptr += static_cast<SIZE_T>(2) * rtv_desc_size_;
        device_->CreateRenderTargetView(fallback_revz_depth_tex_.Get(), nullptr, rtv2);
        cmd_alloc_->Reset();
        cmd_list_->Reset(cmd_alloc_.Get(), nullptr);
        const float zc[4] = {0.0f, 0.0f, 0.0f, 0.0f};
        cmd_list_->ClearRenderTargetView(rtv2, zc, 0, nullptr);
        D3D12_RESOURCE_BARRIER fb{};
        fb.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        fb.Transition = {fallback_revz_depth_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                         D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE};
        cmd_list_->ResourceBarrier(1, &fb);
        cmd_list_->Close();
        ID3D12CommandList *lists[] = {cmd_list_.Get()};
        queue_->ExecuteCommandLists(1, lists);
        if (!wait_for_gpu()) {
            err_out = "wait_for_gpu(fallback_revz_depth) failed";
            return false;
        }
        D3D12_SHADER_RESOURCE_VIEW_DESC dsv_srv{};
        dsv_srv.Format = DXGI_FORMAT_R32_FLOAT;
        dsv_srv.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
        dsv_srv.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
        dsv_srv.Texture2D.MipLevels = 1;
        D3D12_CPU_DESCRIPTOR_HANDLE h15 = srv_heap_->GetCPUDescriptorHandleForHeapStart();
        h15.ptr += static_cast<SIZE_T>(15) * srv_desc_size_;
        device_->CreateShaderResourceView(fallback_revz_depth_tex_.Get(), &dsv_srv, h15);
    }

    /* Allocate 3-frame persistent upload rings for live RenderDragon Present (zero per-frame allocs):
     * - UI48 instanced VB (8192 * 48 B = 393 KiB)
     * - 3D FrameUbo256 CBV (256 B) + Post-pass Reverse-Z FrameUbo256 CBV (256 B)
     * - Post-pass PushConstants CBV ring (16 KiB = 64 * 256 B slices)
     * - 3D dynamic VB (2 MiB) + IB (1 MiB)
     * - Shared 64 KiB zeroed dummy UBO for unbound b3..b6 slots */
    constexpr size_t kLiveUiMaxInstances = 8192u;
    constexpr size_t kLive3dVbBytes = 2u * 1024u * 1024u;
    constexpr size_t kLive3dIbBytes = 1u * 1024u * 1024u;
    constexpr size_t kLivePostPcBytes = 16u * 1024u;
    D3D12_HEAP_PROPERTIES up_heap{};
    up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
    auto alloc_mapped_ring_buf = [&](size_t bytes, Microsoft::WRL::ComPtr<ID3D12Resource> &dst,
                                     uint8_t *&mapped_out, const char *name) -> bool {
        D3D12_RESOURCE_DESC bd{};
        bd.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        bd.Width = bytes;
        bd.Height = 1;
        bd.DepthOrArraySize = 1;
        bd.MipLevels = 1;
        bd.SampleDesc.Count = 1;
        bd.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &bd,
                                                    D3D12_RESOURCE_STATE_GENERIC_READ,
                                                    nullptr, IID_PPV_ARGS(&dst)))) {
            err_out = std::string("CreateCommittedResource(") + name + ") failed";
            return false;
        }
        D3D12_RANGE read_none{0, 0};
        void *mp = nullptr;
        if (FAILED(dst->Map(0, &read_none, &mp)) || mp == nullptr) {
            err_out = std::string("Map(") + name + ") failed";
            return false;
        }
        mapped_out = static_cast<uint8_t *>(mp);
        return true;
    };

    for (uint32_t s = 0; s < 3u; ++s) {
        if (!alloc_mapped_ring_buf(kLiveUiMaxInstances * sizeof(Ui48Instance),
                                   live_ui_vb_ring_[s], live_ui_vb_mapped_[s], "live_ui_vb_ring") ||
            !alloc_mapped_ring_buf(sizeof(FrameUbo256),
                                   live_frame_ubo_ring_[s], live_frame_ubo_mapped_[s], "live_frame_ubo_ring") ||
            !alloc_mapped_ring_buf(sizeof(FrameUbo256),
                                   live_post_frame_ubo_ring_[s], live_post_frame_ubo_mapped_[s], "live_post_frame_ubo_ring") ||
            !alloc_mapped_ring_buf(kLivePostPcBytes,
                                   live_post_pc_ring_[s], live_post_pc_mapped_[s], "live_post_pc_ring") ||
            !alloc_mapped_ring_buf(kLive3dVbBytes,
                                   live_3d_vb_ring_[s], live_3d_vb_mapped_[s], "live_3d_vb_ring") ||
            !alloc_mapped_ring_buf(kLive3dIbBytes,
                                   live_3d_ib_ring_[s], live_3d_ib_mapped_[s], "live_3d_ib_ring")) {
            return false;
        }
    }
    {
        uint8_t *dummy_ptr = nullptr;
        if (!alloc_mapped_ring_buf(65536u, dummy_ubo_, dummy_ptr, "dummy_ubo")) {
            return false;
        }
        std::memset(dummy_ptr, 0, 65536u);
        dummy_ubo_->Unmap(0, nullptr);
    }
    live_ui_vb_slot_ = 0u;
    live_ui_vb_cursor_ = 0u;
    live_post_pc_cursor_ = 0u;
    live_3d_vb_cursor_ = 0u;
    live_3d_ib_cursor_ = 0u;
    return true;
}

bool D3D12MrhiReplayer::create_offscreen_targets(uint32_t w, uint32_t h, DXGI_FORMAT fmt, std::string &err_out) {
    D3D12_HEAP_PROPERTIES def_heap{};
    def_heap.Type = D3D12_HEAP_TYPE_DEFAULT;

    D3D12_RESOURCE_DESC rd{};
    rd.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    rd.Width = w;
    rd.Height = h;
    rd.DepthOrArraySize = 1;
    rd.MipLevels = 1;
    rd.Format = fmt;
    rd.SampleDesc.Count = 1;
    rd.Flags = D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET;

    if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &rd,
                                                D3D12_RESOURCE_STATE_RENDER_TARGET,
                                                nullptr, IID_PPV_ARGS(&offscreen_rtv_tex_)))) {
        err_out = "CreateCommittedResource(offscreen_rtv) failed";
        return false;
    }

    device_->CreateRenderTargetView(offscreen_rtv_tex_.Get(), nullptr,
                                    rtv_heap_->GetCPUDescriptorHandleForHeapStart());

    /* Offscreen SCENE_COLOR_COPY texture (same dimensions & format as RTV, bound to SRV slot 10). */
    D3D12_RESOURCE_DESC cpy = rd;
    cpy.Flags = D3D12_RESOURCE_FLAG_NONE;
    if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &cpy,
                                                D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE,
                                                nullptr, IID_PPV_ARGS(&offscreen_copy_tex_)))) {
        err_out = "CreateCommittedResource(offscreen_copy) failed";
        return false;
    }

    /* Offscreen D32_FLOAT depth texture (typeless so it can be bound as both DSV and R32_FLOAT SRV slot 11). */
    D3D12_RESOURCE_DESC dd{};
    dd.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    dd.Width = w;
    dd.Height = h;
    dd.DepthOrArraySize = 1;
    dd.MipLevels = 1;
    dd.Format = DXGI_FORMAT_R32_TYPELESS;
    dd.SampleDesc.Count = 1;
    dd.Flags = D3D12_RESOURCE_FLAG_ALLOW_DEPTH_STENCIL;
    D3D12_CLEAR_VALUE dcv{};
    dcv.Format = DXGI_FORMAT_D32_FLOAT;
    dcv.DepthStencil.Depth = 1.0f;
    if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &dd,
                                                D3D12_RESOURCE_STATE_DEPTH_WRITE,
                                                &dcv, IID_PPV_ARGS(&offscreen_dsv_tex_)))) {
        err_out = "CreateCommittedResource(offscreen_dsv) failed";
        return false;
    }

    D3D12_DEPTH_STENCIL_VIEW_DESC dsvd{};
    dsvd.Format = DXGI_FORMAT_D32_FLOAT;
    dsvd.ViewDimension = D3D12_DSV_DIMENSION_TEXTURE2D;
    device_->CreateDepthStencilView(offscreen_dsv_tex_.Get(), &dsvd,
                                    dsv_heap_->GetCPUDescriptorHandleForHeapStart());

    D3D12_SHADER_RESOURCE_VIEW_DESC sv_col{};
    sv_col.Format = fmt;
    sv_col.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
    sv_col.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
    sv_col.Texture2D.MipLevels = 1;
    D3D12_CPU_DESCRIPTOR_HANDLE h10 = srv_heap_->GetCPUDescriptorHandleForHeapStart();
    h10.ptr += static_cast<SIZE_T>(10) * srv_desc_size_;
    device_->CreateShaderResourceView(offscreen_copy_tex_.Get(), &sv_col, h10);

    D3D12_SHADER_RESOURCE_VIEW_DESC sv_dep{};
    sv_dep.Format = DXGI_FORMAT_R32_FLOAT;
    sv_dep.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
    sv_dep.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
    sv_dep.Texture2D.MipLevels = 1;
    D3D12_CPU_DESCRIPTOR_HANDLE h11 = srv_heap_->GetCPUDescriptorHandleForHeapStart();
    h11.ptr += static_cast<SIZE_T>(11) * srv_desc_size_;
    device_->CreateShaderResourceView(offscreen_dsv_tex_.Get(), &sv_dep, h11);
    return true;
}

bool D3D12MrhiReplayer::wait_for_gpu() noexcept {
    if (!queue_ || !fence_ || fence_event_ == nullptr) return false;
    const uint64_t val = ++fence_value_;
    if (FAILED(queue_->Signal(fence_.Get(), val))) return false;
    if (fence_->GetCompletedValue() < val) {
        if (FAILED(fence_->SetEventOnCompletion(val, fence_event_))) return false;
        WaitForSingleObject(fence_event_, 10000);
    }
    return true;
}

void D3D12MrhiReplayer::shutdown(bool preserve_staged_cpu) noexcept {
    if (initialized_) {
        wait_for_gpu();
    }
    for (uint32_t s = 0; s < 3u; ++s) {
        pending_upload_bufs_[s].clear();
        auto unmap_and_reset = [](Microsoft::WRL::ComPtr<ID3D12Resource> &res, uint8_t *&ptr) {
            if (res) {
                if (ptr != nullptr) {
                    res->Unmap(0, nullptr);
                    ptr = nullptr;
                }
                res.Reset();
            }
        };
        unmap_and_reset(live_ui_vb_ring_[s], live_ui_vb_mapped_[s]);
        unmap_and_reset(live_frame_ubo_ring_[s], live_frame_ubo_mapped_[s]);
        unmap_and_reset(live_post_frame_ubo_ring_[s], live_post_frame_ubo_mapped_[s]);
        unmap_and_reset(live_post_pc_ring_[s], live_post_pc_mapped_[s]);
        unmap_and_reset(live_3d_vb_ring_[s], live_3d_vb_mapped_[s]);
        unmap_and_reset(live_3d_ib_ring_[s], live_3d_ib_mapped_[s]);
    }
    dummy_ubo_.Reset();
    live_scene_copy_tex_.Reset();
    live_scene_copy_w_ = 0u;
    live_scene_copy_h_ = 0u;
    live_scene_copy_fmt_ = DXGI_FORMAT_UNKNOWN;
    fallback_revz_depth_tex_.Reset();
    {
        std::lock_guard<std::mutex> plk(post_mu_);
        for (auto &kv : ringed_ubos_) {
            for (uint32_t s = 0; s < 3u; ++s) {
                if (kv.second.ring[s]) {
                    if (kv.second.mapped[s] != nullptr) {
                        kv.second.ring[s]->Unmap(0, nullptr);
                        kv.second.mapped[s] = nullptr;
                    }
                    kv.second.ring[s].Reset();
                }
            }
            kv.second.dirty_mask = 0x7u;
        }
        if (!preserve_staged_cpu) {
            ringed_ubos_.clear();
        }
        if (preserve_staged_cpu) {
            for (auto &kv : staged_post_passes_) {
                kv.second.psos.clear();
                kv.second.compiled = false;
                kv.second.failed = false;
            }
        } else {
            staged_post_passes_.clear();
            post_passes_compiled_.store(0u, std::memory_order_relaxed);
            last_post_compile_error_.clear();
        }
    }
    {
        std::lock_guard<std::mutex> lk(tex_mu_);
        custom_tex_srv_slot_.clear();
        srv_slot_used_.fill(false);
        if (preserve_staged_cpu) {
            for (auto &kv : staged_textures_) {
                kv.second.gpu_tex.Reset();
                kv.second.gpu_w = 0u;
                kv.second.gpu_h = 0u;
                if (kv.second.sparse_only) {
                    kv.second.pending_subrects = kv.second.replay_subrects;
                    kv.second.dirty = !kv.second.pending_subrects.empty();
                } else {
                    kv.second.dirty = !kv.second.rgba.empty();
                }
            }
        } else {
            staged_textures_.clear();
        }
    }
    live_ui_vb_cursor_ = 0u;
    live_post_pc_cursor_ = 0u;
    live_3d_vb_cursor_ = 0u;
    live_3d_ib_cursor_ = 0u;
    vfx24_pso_cache_.clear();
    vfx24_dash_ps_blob_.Reset();
    vfx24_ps_blob_.Reset();
    vfx24_vs_blob_.Reset();
    post_pass_vs_blob_.Reset();
    post_pass_root_sig_.Reset();
    look_grade_pso_.Reset();
    look_grade_root_sig_.Reset();
    v32_opaque_rev_pso_.Reset();
    v32_opaque_fwd_pso_.Reset();
    v32_root_sig_.Reset();
    vfx24_add_rev_pso_.Reset();
    vfx24_add_fwd_pso_.Reset();
    vfx24_alpha_rev_pso_.Reset();
    vfx24_alpha_fwd_pso_.Reset();
    vfx24_root_sig_.Reset();
    depth_norm_pso_.Reset();
    depth_norm_root_sig_.Reset();
    for (auto &p : depth_revz_pso_) p.Reset();
    depth_revz_root_sig_.Reset();
    ui48_pso_.Reset();
    ui48_root_sig_.Reset();
    item_atlas_tex_.Reset();
    white_tex_.Reset();
    offscreen_dsv_tex_.Reset();
    offscreen_copy_tex_.Reset();
    offscreen_rtv_tex_.Reset();
    sampler_heap_.Reset();
    srv_heap_.Reset();
    dsv_heap_.Reset();
    rtv_heap_.Reset();
    fence_.Reset();
    cmd_list_.Reset();
    cmd_alloc_.Reset();
    queue_.Reset();
    device_.Reset();
    if (fence_event_ != nullptr) {
        CloseHandle(fence_event_);
        fence_event_ = nullptr;
    }
    initialized_ = false;
    owns_device_ = false;
}

bool D3D12MrhiReplayer::upload_texture_rgba8(
    uint64_t handle, uint32_t w, uint32_t h, const uint8_t *rgba, std::string &err_out
) {
    if (!device_ || rgba == nullptr || w == 0u || h == 0u) {
        err_out = "Invalid texture upload parameters";
        return false;
    }
    ID3D12Resource *dst = (handle == MRHI_HANDLE_UI_ITEM) ? item_atlas_tex_.Get() : white_tex_.Get();
    if (dst == nullptr) {
        err_out = "Target texture resource not allocated";
        return false;
    }

    const uint32_t row_pitch = align_up(w * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    const uint64_t upload_bytes = static_cast<uint64_t>(row_pitch) * h;

    D3D12_HEAP_PROPERTIES up_heap{};
    up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
    D3D12_RESOURCE_DESC up_desc{};
    up_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    up_desc.Width = upload_bytes;
    up_desc.Height = 1;
    up_desc.DepthOrArraySize = 1;
    up_desc.MipLevels = 1;
    up_desc.SampleDesc.Count = 1;
    up_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;

    Microsoft::WRL::ComPtr<ID3D12Resource> upload_buf;
    if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &up_desc,
                                                D3D12_RESOURCE_STATE_GENERIC_READ,
                                                nullptr, IID_PPV_ARGS(&upload_buf)))) {
        err_out = "CreateCommittedResource(upload_buf) failed";
        return false;
    }

    uint8_t *mapped = nullptr;
    if (FAILED(upload_buf->Map(0, nullptr, reinterpret_cast<void **>(&mapped)))) {
        err_out = "upload_buf->Map failed";
        return false;
    }
    for (uint32_t y = 0; y < h; ++y) {
        std::memcpy(mapped + static_cast<size_t>(y) * row_pitch,
                    rgba + static_cast<size_t>(y) * w * 4u,
                    static_cast<size_t>(w) * 4u);
    }
    upload_buf->Unmap(0, nullptr);

    cmd_alloc_->Reset();
    cmd_list_->Reset(cmd_alloc_.Get(), nullptr);

    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition.pResource = dst;
    b0.Transition.StateBefore = D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE;
    b0.Transition.StateAfter = D3D12_RESOURCE_STATE_COPY_DEST;
    b0.Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
    cmd_list_->ResourceBarrier(1, &b0);

    D3D12_TEXTURE_COPY_LOCATION src_loc{};
    src_loc.pResource = upload_buf.Get();
    src_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    src_loc.PlacedFootprint.Footprint.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    src_loc.PlacedFootprint.Footprint.Width = w;
    src_loc.PlacedFootprint.Footprint.Height = h;
    src_loc.PlacedFootprint.Footprint.Depth = 1;
    src_loc.PlacedFootprint.Footprint.RowPitch = row_pitch;

    D3D12_TEXTURE_COPY_LOCATION dst_loc{};
    dst_loc.pResource = dst;
    dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;
    dst_loc.SubresourceIndex = 0;

    D3D12_BOX box{0, 0, 0, w, h, 1};
    cmd_list_->CopyTextureRegion(&dst_loc, 0, 0, 0, &src_loc, &box);

    D3D12_RESOURCE_BARRIER b1 = b0;
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_DEST;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE;
    cmd_list_->ResourceBarrier(1, &b1);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    queue_->ExecuteCommandLists(1, lists);
    return wait_for_gpu();
}

bool D3D12MrhiReplayer::bake_item_icon_rgba8(
    uint32_t slot_idx, uint32_t src_w, uint32_t src_h, const uint8_t *src_rgba,
    std::string &err_out
) {
    if (!initialized_ || src_rgba == nullptr || src_w == 0u || src_h == 0u) {
        err_out = "Invalid item icon bake arguments";
        return false;
    }
    /* Nearest-neighbor blit into a 64x64 top-down icon tile inside item_atlas_tex_ (4x4 slots in 256x256). */
    constexpr uint32_t TILE_PX = 64u;
    const uint32_t col = slot_idx % 4u;
    const uint32_t row = (slot_idx / 4u) % 4u;
    std::vector<uint8_t> tile(TILE_PX * TILE_PX * 4u, 0u);
    for (uint32_t y = 0; y < TILE_PX; ++y) {
        uint32_t sy = (y * src_h) / TILE_PX;
        for (uint32_t x = 0; x < TILE_PX; ++x) {
            uint32_t sx = (x * src_w) / TILE_PX;
            std::memcpy(&tile[(y * TILE_PX + x) * 4u],
                        &src_rgba[(sy * src_w + sx) * 4u], 4u);
        }
    }

    const uint32_t row_pitch = align_up(TILE_PX * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    D3D12_HEAP_PROPERTIES up_heap{};
    up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
    D3D12_RESOURCE_DESC up_desc{};
    up_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    up_desc.Width = static_cast<uint64_t>(row_pitch) * TILE_PX;
    up_desc.Height = 1;
    up_desc.DepthOrArraySize = 1;
    up_desc.MipLevels = 1;
    up_desc.SampleDesc.Count = 1;
    up_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;

    Microsoft::WRL::ComPtr<ID3D12Resource> up;
    if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &up_desc,
                                                D3D12_RESOURCE_STATE_GENERIC_READ,
                                                nullptr, IID_PPV_ARGS(&up)))) {
        err_out = "CreateCommittedResource(icon_upload) failed";
        return false;
    }

    uint8_t *mapped = nullptr;
    up->Map(0, nullptr, reinterpret_cast<void **>(&mapped));
    for (uint32_t y = 0; y < TILE_PX; ++y) {
        std::memcpy(mapped + static_cast<size_t>(y) * row_pitch,
                    tile.data() + static_cast<size_t>(y) * TILE_PX * 4u,
                    TILE_PX * 4u);
    }
    up->Unmap(0, nullptr);

    cmd_alloc_->Reset();
    cmd_list_->Reset(cmd_alloc_.Get(), nullptr);

    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition.pResource = item_atlas_tex_.Get();
    b0.Transition.StateBefore = D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE;
    b0.Transition.StateAfter = D3D12_RESOURCE_STATE_COPY_DEST;
    b0.Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
    cmd_list_->ResourceBarrier(1, &b0);

    D3D12_TEXTURE_COPY_LOCATION src_loc{};
    src_loc.pResource = up.Get();
    src_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    src_loc.PlacedFootprint.Footprint.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
    src_loc.PlacedFootprint.Footprint.Width = TILE_PX;
    src_loc.PlacedFootprint.Footprint.Height = TILE_PX;
    src_loc.PlacedFootprint.Footprint.Depth = 1;
    src_loc.PlacedFootprint.Footprint.RowPitch = row_pitch;

    D3D12_TEXTURE_COPY_LOCATION dst_loc{};
    dst_loc.pResource = item_atlas_tex_.Get();
    dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;

    D3D12_BOX box{0, 0, 0, TILE_PX, TILE_PX, 1};
    cmd_list_->CopyTextureRegion(&dst_loc, col * TILE_PX, row * TILE_PX, 0, &src_loc, &box);

    D3D12_RESOURCE_BARRIER b1 = b0;
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_DEST;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE;
    cmd_list_->ResourceBarrier(1, &b1);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    queue_->ExecuteCommandLists(1, lists);
    return wait_for_gpu();
}

bool D3D12MrhiReplayer::process_resource_record(const MarrowMrhiResourceRecord &rec, std::string &err_out) {
    switch (rec.sub_op) {
        case MRHI_RES_CAMERA_OFFSET:
        case MRHI_RES_CAMERA_CTRL: {
            if (rec.payload_len >= 16u) {
                std::memcpy(&cam_override_.yaw_deg, rec.payload + 0u, 4u);
                std::memcpy(&cam_override_.pitch_deg, rec.payload + 4u, 4u);
                std::memcpy(&cam_override_.roll_deg, rec.payload + 8u, 4u);
                std::memcpy(&cam_override_.fov_mul, rec.payload + 12u, 4u);
                cam_override_.active = true;
            }
            return true;
        }
        case MRHI_RES_FAR_PLANE: {
            if (rec.payload_len >= 4u) {
                std::memcpy(&cam_override_.far_plane, rec.payload + 0u, 4u);
            }
            return true;
        }
        case MRHI_RES_CAPTURE_SCREENSHOT: {
            if (rec.payload_len >= 4u) {
                last_screenshot_seq_ = marrow_load_u32_le(rec.payload + 0u);
            }
            return true;
        }
        case MRHI_RES_FOG_OVERRIDE: {
            if (rec.payload_len >= 24u) {
                std::memcpy(&cam_override_.fog_start, rec.payload + 0u, 4u);
                std::memcpy(&cam_override_.fog_end, rec.payload + 4u, 4u);
                std::memcpy(cam_override_.fog_rgba, rec.payload + 8u, 16u);
                cam_override_.fog_active = true;
            }
            return true;
        }
        case MRHI_RES_CLOUD_RANGE: {
            if (rec.payload_len >= 4u) {
                std::memcpy(&cam_override_.cloud_range, rec.payload + 0u, 4u);
            }
            return true;
        }
        case MRHI_RES_CREATE_BUFFER: {
            if (rec.payload_len >= 12u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                uint32_t sz = marrow_load_u32_le(rec.payload + 8u);
                if ((h & 0xF0000000ULL) == static_cast<uint64_t>(MRHI_NS_UBO)) {
                    if (sz > 0u && sz <= 65536u) {
                        uint32_t aligned = align_up(sz, 256u);
                        std::lock_guard<std::mutex> plk(post_mu_);
                        auto it = ringed_ubos_.find(h);
                        if (it != ringed_ubos_.end()) {
                            const uint32_t slot_idx = live_ui_vb_slot_ % 3u;
                            for (uint32_t s = 0; s < 3u; ++s) {
                                if (it->second.ring[s]) {
                                    if (it->second.mapped[s] != nullptr) {
                                        it->second.ring[s]->Unmap(0, nullptr);
                                        it->second.mapped[s] = nullptr;
                                    }
                                    pending_upload_bufs_[slot_idx].push_back(std::move(it->second.ring[s]));
                                }
                            }
                        }
                        RingedUbo u{};
                        u.aligned_size = aligned;
                        u.shadow.assign(aligned, 0u);
                        u.dirty_mask = 0x7u;
                        ringed_ubos_[h] = std::move(u);
                    }
                    return true;
                }
                if (sz <= 64u * 1024u * 1024u) {
                    cpu_buffers_[h].assign(sz, 0u);
                }
            }
            return true;
        }
        case MRHI_RES_WRITE_BUFFER: {
            if (rec.payload_len >= 12u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                uint32_t off = marrow_load_u32_le(rec.payload + 4u);
                uint32_t len = marrow_load_u32_le(rec.payload + 8u);
                size_t avail = rec.payload_len - 12u;
                size_t dlen = std::min<size_t>(static_cast<size_t>(len), avail);
                if ((h & 0xF0000000ULL) == static_cast<uint64_t>(MRHI_NS_UBO)) {
                    std::lock_guard<std::mutex> plk(post_mu_);
                    auto it = ringed_ubos_.find(h);
                    if (it != ringed_ubos_.end() && dlen > 0u &&
                        static_cast<size_t>(off) <= it->second.shadow.size() &&
                        dlen <= it->second.shadow.size() - static_cast<size_t>(off)) {
                        std::memcpy(it->second.shadow.data() + off, rec.payload + 12u, dlen);
                        it->second.dirty_mask = 0x7u;
                    }
                    return true;
                }
                auto &buf = cpu_buffers_[h];
                if (static_cast<size_t>(off) + dlen <= 64u * 1024u * 1024u) {
                    if (buf.size() < static_cast<size_t>(off) + dlen) {
                        buf.resize(static_cast<size_t>(off) + dlen, 0u);
                    }
                    if (dlen > 0u) {
                        std::memcpy(buf.data() + off, rec.payload + 12u, dlen);
                    }
                }
            }
            return true;
        }
        case MRHI_RES_DESTROY_BUFFER: {
            if (rec.payload_len >= 4u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                {
                    std::lock_guard<std::mutex> plk(post_mu_);
                    auto it = ringed_ubos_.find(h);
                    if (it != ringed_ubos_.end()) {
                        const uint32_t slot_idx = live_ui_vb_slot_ % 3u;
                        for (uint32_t s = 0; s < 3u; ++s) {
                            if (it->second.ring[s]) {
                                if (it->second.mapped[s] != nullptr) {
                                    it->second.ring[s]->Unmap(0, nullptr);
                                    it->second.mapped[s] = nullptr;
                                }
                                pending_upload_bufs_[slot_idx].push_back(std::move(it->second.ring[s]));
                            }
                        }
                        ringed_ubos_.erase(it);
                    }
                }
                cpu_buffers_.erase(h);
            }
            return true;
        }
        case MRHI_RES_WORLD_ITEMS:
        case MRHI_RES_WORLD_TEXT:
        case MRHI_RES_UI_ENTITY: {
            ++world_aux_records_seen_;
            return true;
        }
        case MRHI_RES_CREATE_TEXTURE_RGBA8: {
            if (rec.payload_len >= 12u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                uint32_t w = marrow_load_u32_le(rec.payload + 4u);
                uint32_t ht = marrow_load_u32_le(rec.payload + 8u);
                if (w > 0u && ht > 0u && w <= 4096u && ht <= 4096u) {
                    std::lock_guard<std::mutex> lk(tex_mu_);
                    auto &st = staged_textures_[h];
                    st.width = w;
                    st.height = ht;
                    if (h == MRHI_HANDLE_UI_ITEM && w >= 2048u && ht >= 2048u) {
                        /* Sparse atlas: zero 64 MiB CPU shadow buffer; upload 64x64 tiles via subrects. */
                        st.sparse_only = true;
                        st.rgba.clear();
                        st.pending_subrects.clear();
                        st.replay_subrects.clear();
                        st.dirty = true;
                    } else {
                        st.sparse_only = false;
                        st.rgba.assign(static_cast<size_t>(w) * ht * 4u, 0u);
                        st.dirty = true;
                    }
                }
            }
            return true;
        }
        case MRHI_RES_WRITE_TEXTURE_ROWS: {
            if (rec.payload_len >= 12u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                uint32_t y = marrow_load_u32_le(rec.payload + 4u);
                uint32_t rows = marrow_load_u32_le(rec.payload + 8u);
                std::lock_guard<std::mutex> lk(tex_mu_);
                auto it = staged_textures_.find(h);
                if (it != staged_textures_.end() && !it->second.sparse_only &&
                    it->second.width > 0u && y < it->second.height && rows > 0u) {
                    uint32_t copy_rows = std::min<uint32_t>(rows, it->second.height - y);
                    size_t row_bytes = static_cast<size_t>(it->second.width) * 4u;
                    size_t dst_off = static_cast<size_t>(y) * row_bytes;
                    size_t want = static_cast<size_t>(copy_rows) * row_bytes;
                    size_t avail = rec.payload_len - 12u;
                    size_t n = std::min<size_t>(want, avail);
                    if (dst_off + n <= it->second.rgba.size() && n > 0u) {
                        std::memcpy(it->second.rgba.data() + dst_off, rec.payload + 12u, n);
                        it->second.dirty = true;
                    }
                }
            }
            return true;
        }
        case MRHI_RES_WRITE_TEXTURE_SUBRECT: {
            if (rec.payload_len >= 20u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                uint32_t dst_x = marrow_load_u32_le(rec.payload + 4u);
                uint32_t dst_y = marrow_load_u32_le(rec.payload + 8u);
                uint32_t sw = marrow_load_u32_le(rec.payload + 12u);
                uint32_t sh = marrow_load_u32_le(rec.payload + 16u);
                std::lock_guard<std::mutex> lk(tex_mu_);
                auto it = staged_textures_.find(h);
                if (it == staged_textures_.end() && h == MRHI_HANDLE_UI_ITEM) {
                    auto &created = staged_textures_[h];
                    created.width = 4096u;
                    created.height = 4096u;
                    created.sparse_only = true;
                    it = staged_textures_.find(h);
                }
                if (it != staged_textures_.end() && sw > 0u && sh > 0u &&
                    dst_x < it->second.width && dst_y < it->second.height &&
                    dst_x + sw <= it->second.width && dst_y + sh <= it->second.height) {
                    size_t src_row_bytes = static_cast<size_t>(sw) * 4u;
                    size_t avail = rec.payload_len - 20u;
                    size_t need = static_cast<size_t>(sh) * src_row_bytes;
                    if (it->second.sparse_only) {
                        if (avail >= need) {
                            PendingSubrect sr{dst_x, dst_y, sw, sh, {}};
                            sr.rgba.assign(rec.payload + 20u, rec.payload + 20u + need);
                            it->second.replay_subrects.push_back(sr);
                            it->second.pending_subrects.push_back(std::move(sr));
                            it->second.dirty = true;
                        }
                    } else {
                        size_t dst_row_bytes = static_cast<size_t>(it->second.width) * 4u;
                        for (uint32_t row = 0; row < sh; ++row) {
                            size_t soff = static_cast<size_t>(row) * src_row_bytes;
                            if (soff + src_row_bytes > avail) break;
                            size_t doff = static_cast<size_t>(dst_y + row) * dst_row_bytes + static_cast<size_t>(dst_x) * 4u;
                            std::memcpy(it->second.rgba.data() + doff, rec.payload + 20u + soff, src_row_bytes);
                        }
                        it->second.dirty = true;
                    }
                }
            }
            return true;
        }
        case MRHI_RES_DESTROY_TEXTURE: {
            if (rec.payload_len >= 4u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                std::lock_guard<std::mutex> lk(tex_mu_);
                auto sit = custom_tex_srv_slot_.find(h);
                if (sit != custom_tex_srv_slot_.end()) {
                    if (sit->second >= 16 && sit->second < 128) {
                        srv_slot_used_[static_cast<size_t>(sit->second)] = false;
                    }
                    custom_tex_srv_slot_.erase(sit);
                }
                auto it = staged_textures_.find(h);
                if (it != staged_textures_.end()) {
                    if (it->second.gpu_tex) {
                        pending_upload_bufs_[live_ui_vb_slot_ % 3u].push_back(std::move(it->second.gpu_tex));
                    }
                    staged_textures_.erase(it);
                }
            }
            return true;
        }
        case MRHI_RES_BAKE_ITEM_ICON: {
            /* Wire payload (20 B after 4 B sub_op): tex_handle:u32@0, slot:u32@4, reserved:u32@8, item_hash:u64@12 */
            if (rec.payload_len >= 20u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                uint32_t slot = marrow_load_u32_le(rec.payload + 4u);
                uint64_t item_hash = marrow_load_u64_le(rec.payload + 12u);
                if (h == 0ULL) h = MRHI_HANDLE_UI_ITEM;

                constexpr uint32_t kCellPx = 64u;
                constexpr uint32_t kAtlasCols = 64u;
                constexpr uint32_t kAtlasDim = 4096u;
                if (slot < kAtlasCols * kAtlasCols) {
                    uint32_t src_w = 0u, src_h = 0u;
                    std::vector<uint8_t> src_rgba;
                    bool resolved = false;
                    if (icon_resolver_) {
                        resolved = icon_resolver_(item_hash, src_w, src_h, src_rgba) &&
                                   src_w > 0u && src_h > 0u &&
                                   src_rgba.size() >= static_cast<size_t>(src_w) * src_h * 4u;
                    }
                    std::vector<uint8_t> tile(kCellPx * kCellPx * 4u, 0u);
                    if (resolved) {
                        /* Bottom row first: the runtime reads baked icons with v flipped. */
                        for (uint32_t y = 0; y < kCellPx; ++y) {
                            uint32_t sy = ((kCellPx - 1u - y) * src_h) / kCellPx;
                            for (uint32_t x = 0; x < kCellPx; ++x) {
                                uint32_t sx = (x * src_w) / kCellPx;
                                std::memcpy(&tile[(y * kCellPx + x) * 4u],
                                            &src_rgba[(sy * src_w + sx) * 4u], 4u);
                            }
                        }
                    } else {
                        /* Deterministic tinted fallback icon tile when item is absent from packs. */
                        uint8_t r = static_cast<uint8_t>(96u + ((item_hash >> 0u) & 0x7Fu));
                        uint8_t g = static_cast<uint8_t>(96u + ((item_hash >> 8u) & 0x7Fu));
                        uint8_t b = static_cast<uint8_t>(96u + ((item_hash >> 16u) & 0x7Fu));
                        for (uint32_t y = 8u; y < kCellPx - 8u; ++y) {
                            for (uint32_t x = 8u; x < kCellPx - 8u; ++x) {
                                bool border = (x < 12u || x >= kCellPx - 12u || y < 12u || y >= kCellPx - 12u);
                                uint8_t *dst = &tile[(y * kCellPx + x) * 4u];
                                dst[0] = border ? 28u : r;
                                dst[1] = border ? 28u : g;
                                dst[2] = border ? 32u : b;
                                dst[3] = 255u;
                            }
                        }
                    }

                    uint32_t tile_x = (slot % kAtlasCols) * kCellPx;
                    uint32_t tile_y = (slot / kAtlasCols) * kCellPx;
                    {
                        std::lock_guard<std::mutex> lk(tex_mu_);
                        auto &st = staged_textures_[h];
                        if (st.width == 0u || st.height == 0u) {
                            st.width = kAtlasDim;
                            st.height = kAtlasDim;
                            st.sparse_only = true;
                        }
                        if (tile_x + kCellPx <= st.width && tile_y + kCellPx <= st.height) {
                            if (st.sparse_only) {
                                PendingSubrect sr{tile_x, tile_y, kCellPx, kCellPx, std::move(tile)};
                                st.replay_subrects.push_back(sr);
                                st.pending_subrects.push_back(std::move(sr));
                            } else {
                                size_t dst_row = static_cast<size_t>(st.width) * 4u;
                                for (uint32_t row = 0; row < kCellPx; ++row) {
                                    std::memcpy(st.rgba.data() + static_cast<size_t>(tile_y + row) * dst_row
                                                + static_cast<size_t>(tile_x) * 4u,
                                                tile.data() + static_cast<size_t>(row) * kCellPx * 4u,
                                                kCellPx * 4u);
                                }
                            }
                            st.dirty = true;
                        }
                    }
                    baked_item_icons_count_.fetch_add(1u, std::memory_order_relaxed);
                }
            }
            return true;
        }
        case MRHI_RES_CREATE_POST_PASS: {
            /* Payload after 4 B sub_op: handle:u32@0, priority:i32@4, flags:u32@8, push_bytes:u32@12,
             * flen:u32@16, frag_spv[flen]@20 */
            if (rec.payload_len >= 20u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                int32_t prio = marrow_load_i32_le(rec.payload + 4u);
                uint32_t flags = marrow_load_u32_le(rec.payload + 8u);
                uint32_t push_b = marrow_load_u32_le(rec.payload + 12u);
                uint32_t flen = marrow_load_u32_le(rec.payload + 16u);
                if (h >= 16ULL && flen >= 20u && (flen & 3u) == 0u &&
                    static_cast<size_t>(flen) <= rec.payload_len - 20u) {
                    StagedPostPass pp{};
                    pp.handle = h;
                    pp.priority = prio;
                    pp.blend = static_cast<uint8_t>(flags & 0xFFu);
                    pp.reads_depth = (flags & (1u << 8u)) != 0u;
                    pp.binding_layout = static_cast<uint8_t>((flags >> 16u) & 0xFFu);
                    pp.push_bytes = std::min<uint32_t>(push_b, 128u);
                    pp.frag_spv.assign(rec.payload + 20u, rec.payload + 20u + flen);
                    std::lock_guard<std::mutex> plk(post_mu_);
                    staged_post_passes_[h] = std::move(pp);
                }
            }
            return true;
        }
        case MRHI_RES_DESTROY_PIPELINE: {
            if (rec.payload_len >= 4u) {
                uint64_t h = static_cast<uint64_t>(marrow_load_u32_le(rec.payload + 0u));
                std::lock_guard<std::mutex> plk(post_mu_);
                staged_post_passes_.erase(h);
            }
            return true;
        }
        case MRHI_RES_REQUEST_OPAQUE_DEPTH:
        case MRHI_RES_CREATE_MATERIAL_VFX:
            return true;
        default:
            err_out = "Unsupported MRHI resource sub_op";
            return false;
    }
}

void D3D12MrhiReplayer::publish_frame_packet(MrhiFramePacket pkt) {
    uint32_t w = mailbox_write_idx_;
    mailbox_slots_[w] = std::move(pkt);
    uint32_t prev = mailbox_published_.exchange(w, std::memory_order_acq_rel);
    mailbox_has_new_.store(true, std::memory_order_release);
    /* Pick next spare slot that is neither `w` nor `prev`. */
    for (uint32_t s = 0; s < 3u; ++s) {
        if (s != w && s != prev) {
            mailbox_write_idx_ = s;
            break;
        }
    }
}

bool D3D12MrhiReplayer::consume_latest_frame_packet(MrhiFramePacket &out) {
    if (!mailbox_has_new_.exchange(false, std::memory_order_acq_rel)) {
        return false;
    }
    uint32_t idx = mailbox_published_.load(std::memory_order_acquire);
    out = mailbox_slots_[idx];
    return true;
}

int D3D12MrhiReplayer::srv_slot_for_texture_handle(uint64_t handle) noexcept {
    switch (handle) {
        case MRHI_HANDLE_UI_FONT:   return 0;
        case MRHI_HANDLE_UI_KIT:    return 1;
        case MRHI_HANDLE_UI_ITEM:   return 2;
        case MRHI_HANDLE_UI_SPRITE: return 3;
        case MRHI_HANDLE_TEX_WHITE: return 4;
        default:                    return -1;
    }
}

uint32_t D3D12MrhiReplayer::sampler_slot_for_handle(uint64_t handle) noexcept {
    switch (handle) {
        case MRHI_HANDLE_SAMPLER_LINEAR:         return 1u;
        case MRHI_HANDLE_SAMPLER_NEAREST_REPEAT: return 2u;
        case MRHI_HANDLE_SAMPLER_LINEAR_REPEAT:  return 3u;
        case MRHI_HANDLE_SAMPLER_NEAREST:
        default:                                 return 0u;
    }
}

int D3D12MrhiReplayer::allocate_or_get_srv_slot_locked(uint64_t handle) {
    int fixed = srv_slot_for_texture_handle(handle);
    if (fixed >= 0) return fixed;
    auto it = custom_tex_srv_slot_.find(handle);
    if (it != custom_tex_srv_slot_.end()) return it->second;
    for (int s = 16; s < 128; ++s) {
        if (!srv_slot_used_[static_cast<size_t>(s)]) {
            srv_slot_used_[static_cast<size_t>(s)] = true;
            custom_tex_srv_slot_[handle] = s;
            return s;
        }
    }
    return -1;
}

int D3D12MrhiReplayer::find_srv_slot_for_texture_handle(uint64_t handle) const {
    int fixed = srv_slot_for_texture_handle(handle);
    if (fixed >= 0) return fixed;
    std::lock_guard<std::mutex> lk(tex_mu_);
    auto it = custom_tex_srv_slot_.find(handle);
    return (it != custom_tex_srv_slot_.end()) ? it->second : 4; /* slot 4 = white_tex_ fallback */
}

ID3D12PipelineState *D3D12MrhiReplayer::get_or_create_vfx24_pso(
    uint64_t pipe_id, DXGI_FORMAT dsv_fmt, bool forward_z
) {
    if (!device_ || !vfx24_root_sig_ || !vfx24_vs_blob_ || !vfx24_ps_blob_ || !vfx24_dash_ps_blob_) {
        return nullptr;
    }
    uint32_t kind = 0u;
    switch (pipe_id) {
        case MRHI_PIPE_VFX_ALPHA:         kind = 1u; break;
        case MRHI_PIPE_VFX_ADDITIVE:      kind = 2u; break;
        case MRHI_PIPE_DECAL_ALPHA:       kind = 3u; break;
        case MRHI_PIPE_VFX_XRAY:          kind = 4u; break;
        case MRHI_PIPE_VFX_DASH_ALPHA:    kind = 5u; break;
        case MRHI_PIPE_VFX_DASH_ADDITIVE: kind = 6u; break;
        default: return nullptr;
    }
    const bool is_dash = (kind == 5u || kind == 6u);
    if (is_dash && dsv_fmt == DXGI_FORMAT_UNKNOWN) {
        /* Dash pipelines only draw depth-occluded pixels; skip cleanly when no hardware depth is bound. */
        return nullptr;
    }
    const uint64_t key = static_cast<uint64_t>(kind)
                       | (static_cast<uint64_t>(forward_z ? 1u : 0u) << 4u)
                       | (static_cast<uint64_t>(static_cast<uint32_t>(dsv_fmt)) << 8u)
                       | (target_key() << 24u);
    auto it = vfx24_pso_cache_.find(key);
    if (it != vfx24_pso_cache_.end()) {
        return it->second.Get();
    }

    D3D12_INPUT_ELEMENT_DESC vil[] = {
        {"POSITION", 0, DXGI_FORMAT_R32G32B32_FLOAT, 0,  0, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
        {"TEXCOORD", 0, DXGI_FORMAT_R32G32_FLOAT,    0, 12, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
        {"COLOR",    0, DXGI_FORMAT_R8G8B8A8_UNORM,  0, 20, D3D12_INPUT_CLASSIFICATION_PER_VERTEX_DATA, 0},
    };

    const bool additive = (kind == 2u || kind == 6u);
    const bool xray = (kind == 4u);
    const bool decal = (kind == 3u);
    const bool depth_enable = (!xray) && (dsv_fmt != DXGI_FORMAT_UNKNOWN);

    D3D12_GRAPHICS_PIPELINE_STATE_DESC pd{};
    pd.pRootSignature = vfx24_root_sig_.Get();
    pd.VS = {vfx24_vs_blob_->GetBufferPointer(), vfx24_vs_blob_->GetBufferSize()};
    ID3DBlob *ps = is_dash ? vfx24_dash_ps_blob_.Get() : vfx24_ps_blob_.Get();
    pd.PS = {ps->GetBufferPointer(), ps->GetBufferSize()};
    pd.InputLayout = {vil, 3u};
    pd.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
    pd.NumRenderTargets = 1;
    pd.RTVFormats[0] = target_fmt_;
    pd.DSVFormat = dsv_fmt;
    pd.SampleDesc.Count = target_samples_;
    pd.SampleMask = UINT_MAX;
    pd.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
    pd.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
    pd.RasterizerState.MultisampleEnable = target_samples_ > 1u;
    if (decal) {
        pd.RasterizerState.DepthBias = forward_z ? -2 : 2;
        pd.RasterizerState.SlopeScaledDepthBias = forward_z ? -1.0f : 1.0f;
    }
    pd.DepthStencilState.DepthEnable = depth_enable ? TRUE : FALSE;
    pd.DepthStencilState.DepthWriteMask = D3D12_DEPTH_WRITE_MASK_ZERO;
    if (is_dash) {
        pd.DepthStencilState.DepthFunc = forward_z ? D3D12_COMPARISON_FUNC_GREATER
                                                   : D3D12_COMPARISON_FUNC_LESS;
    } else {
        pd.DepthStencilState.DepthFunc = forward_z ? D3D12_COMPARISON_FUNC_LESS_EQUAL
                                                   : D3D12_COMPARISON_FUNC_GREATER_EQUAL;
    }
    pd.BlendState.RenderTarget[0].BlendEnable = TRUE;
    pd.BlendState.RenderTarget[0].SrcBlend = D3D12_BLEND_SRC_ALPHA;
    pd.BlendState.RenderTarget[0].DestBlend = additive ? D3D12_BLEND_ONE : D3D12_BLEND_INV_SRC_ALPHA;
    pd.BlendState.RenderTarget[0].BlendOp = D3D12_BLEND_OP_ADD;
    pd.BlendState.RenderTarget[0].SrcBlendAlpha = D3D12_BLEND_ONE;
    pd.BlendState.RenderTarget[0].DestBlendAlpha = D3D12_BLEND_INV_SRC_ALPHA;
    pd.BlendState.RenderTarget[0].BlendOpAlpha = D3D12_BLEND_OP_ADD;
    pd.BlendState.RenderTarget[0].RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;

    Microsoft::WRL::ComPtr<ID3D12PipelineState> pso;
    if (FAILED(device_->CreateGraphicsPipelineState(&pd, IID_PPV_ARGS(&pso))) || !pso) {
        return nullptr;
    }
    ID3D12PipelineState *raw = pso.Get();
    vfx24_pso_cache_[key] = std::move(pso);
    return raw;
}

size_t D3D12MrhiReplayer::staged_texture_count() const noexcept {
    std::lock_guard<std::mutex> lk(tex_mu_);
    return staged_textures_.size();
}

size_t D3D12MrhiReplayer::ringed_ubo_count() const noexcept {
    std::lock_guard<std::mutex> lk(post_mu_);
    return ringed_ubos_.size();
}

std::string D3D12MrhiReplayer::last_post_compile_error() const {
    std::lock_guard<std::mutex> lk(post_mu_);
    return last_post_compile_error_;
}

void D3D12MrhiReplayer::begin_live_ui_frame() noexcept {
    live_ui_vb_slot_ = (live_ui_vb_slot_ + 1u) % 3u;
    live_ui_vb_cursor_ = 0u;
    live_post_pc_cursor_ = 0u;
    live_3d_vb_cursor_ = 0u;
    live_3d_ib_cursor_ = 0u;
    pending_upload_bufs_[live_ui_vb_slot_].clear();
}

bool D3D12MrhiReplayer::compile_post_ps(StagedPostPass &pp) {
    auto tr = translate_post_pass_spirv_to_hlsl(pp.frag_spv.data(), pp.frag_spv.size(), pp.binding_layout);
    if (!tr.ok) {
        pp.failed = true;
        pp.error = "SpirvToHlsl failed: " + tr.error;
        last_post_compile_error_ = pp.error;
        return false;
    }
    pp.reads_scene_color = tr.reads_scene_color;

    char dbg_name[64]{};
    std::snprintf(dbg_name, sizeof(dbg_name), "post_%llu.hlsl", static_cast<unsigned long long>(pp.handle));
    Microsoft::WRL::ComPtr<ID3DBlob> err_blob;
    HRESULT hr = D3DCompile(
        tr.hlsl.data(), tr.hlsl.size(), dbg_name, nullptr, nullptr,
        "PSMain", "ps_5_0", D3DCOMPILE_OPTIMIZATION_LEVEL3, 0, &pp.ps_blob, &err_blob
    );
    if (FAILED(hr) || !pp.ps_blob) {
        pp.failed = true;
        pp.error = std::string("D3DCompile(ps_5_0) failed: ")
                 + (err_blob ? static_cast<const char *>(err_blob->GetBufferPointer()) : "unknown");
        last_post_compile_error_ = pp.error;
        return false;
    }
    return true;
}

ID3D12PipelineState *D3D12MrhiReplayer::get_or_create_post_pso(StagedPostPass &pp) {
    if (auto it = pp.psos.find(target_key()); it != pp.psos.end()) return it->second.Get();
    if (pp.failed) return nullptr;
    if (!device_ || !post_pass_root_sig_ || !post_pass_vs_blob_ || pp.frag_spv.size() < 20u) {
        return nullptr;
    }
    if (!pp.ps_blob && !compile_post_ps(pp)) return nullptr;

    D3D12_GRAPHICS_PIPELINE_STATE_DESC pd{};
    pd.pRootSignature = post_pass_root_sig_.Get();
    pd.VS = {post_pass_vs_blob_->GetBufferPointer(), post_pass_vs_blob_->GetBufferSize()};
    pd.PS = {pp.ps_blob->GetBufferPointer(), pp.ps_blob->GetBufferSize()};
    pd.PrimitiveTopologyType = D3D12_PRIMITIVE_TOPOLOGY_TYPE_TRIANGLE;
    pd.NumRenderTargets = 1;
    pd.RTVFormats[0] = target_fmt_;
    pd.DSVFormat = DXGI_FORMAT_UNKNOWN;
    pd.SampleDesc.Count = target_samples_;
    pd.SampleMask = UINT_MAX;
    pd.RasterizerState.FillMode = D3D12_FILL_MODE_SOLID;
    pd.RasterizerState.CullMode = D3D12_CULL_MODE_NONE;
    pd.DepthStencilState.DepthEnable = FALSE;
    pd.DepthStencilState.DepthWriteMask = D3D12_DEPTH_WRITE_MASK_ZERO;

    auto &rt0 = pd.BlendState.RenderTarget[0];
    rt0.RenderTargetWriteMask = D3D12_COLOR_WRITE_ENABLE_ALL;
    switch (pp.blend) {
        case 1u: /* Alpha */
            rt0.BlendEnable = TRUE;
            rt0.SrcBlend = D3D12_BLEND_SRC_ALPHA;
            rt0.DestBlend = D3D12_BLEND_INV_SRC_ALPHA;
            rt0.BlendOp = D3D12_BLEND_OP_ADD;
            rt0.SrcBlendAlpha = D3D12_BLEND_ONE;
            rt0.DestBlendAlpha = D3D12_BLEND_INV_SRC_ALPHA;
            rt0.BlendOpAlpha = D3D12_BLEND_OP_ADD;
            break;
        case 2u: /* Premultiplied (Nebbia volumetric fog) */
            rt0.BlendEnable = TRUE;
            rt0.SrcBlend = D3D12_BLEND_ONE;
            rt0.DestBlend = D3D12_BLEND_INV_SRC_ALPHA;
            rt0.BlendOp = D3D12_BLEND_OP_ADD;
            rt0.SrcBlendAlpha = D3D12_BLEND_ONE;
            rt0.DestBlendAlpha = D3D12_BLEND_INV_SRC_ALPHA;
            rt0.BlendOpAlpha = D3D12_BLEND_OP_ADD;
            break;
        case 3u: /* Additive */
            rt0.BlendEnable = TRUE;
            rt0.SrcBlend = D3D12_BLEND_SRC_ALPHA;
            rt0.DestBlend = D3D12_BLEND_ONE;
            rt0.BlendOp = D3D12_BLEND_OP_ADD;
            rt0.SrcBlendAlpha = D3D12_BLEND_ZERO;
            rt0.DestBlendAlpha = D3D12_BLEND_ONE;
            rt0.BlendOpAlpha = D3D12_BLEND_OP_ADD;
            break;
        case 0u: /* Opaque (Vento air distortion) */
        default:
            rt0.BlendEnable = FALSE;
            break;
    }

    Microsoft::WRL::ComPtr<ID3D12PipelineState> pso;
    if (FAILED(device_->CreateGraphicsPipelineState(&pd, IID_PPV_ARGS(&pso))) || !pso) {
        pp.failed = true;
        pp.error = "CreateGraphicsPipelineState(post_pass) failed";
        last_post_compile_error_ = pp.error;
        return nullptr;
    }
    if (!pp.compiled) post_passes_compiled_.fetch_add(1u, std::memory_order_relaxed);
    pp.compiled = true;
    ID3D12PipelineState *raw = pso.Get();
    pp.psos[target_key()] = std::move(pso);
    return raw;
}

D3D12_GPU_VIRTUAL_ADDRESS D3D12MrhiReplayer::resolve_ringed_ubo_gpu_va(uint64_t handle, uint32_t slot) {
    if (!device_ || !dummy_ubo_) return 0u;
    const uint32_t s = slot % 3u;
    std::lock_guard<std::mutex> plk(post_mu_);
    auto it = ringed_ubos_.find(handle);
    if (it == ringed_ubos_.end() || it->second.aligned_size == 0u) {
        return dummy_ubo_->GetGPUVirtualAddress();
    }
    RingedUbo &u = it->second;
    if (!u.ring[s]) {
        D3D12_HEAP_PROPERTIES up_heap{};
        up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
        D3D12_RESOURCE_DESC bd{};
        bd.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        bd.Width = u.aligned_size;
        bd.Height = 1;
        bd.DepthOrArraySize = 1;
        bd.MipLevels = 1;
        bd.SampleDesc.Count = 1;
        bd.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &bd,
                                                    D3D12_RESOURCE_STATE_GENERIC_READ,
                                                    nullptr, IID_PPV_ARGS(&u.ring[s])))) {
            return dummy_ubo_->GetGPUVirtualAddress();
        }
        D3D12_RANGE rn{0, 0};
        void *mp = nullptr;
        if (FAILED(u.ring[s]->Map(0, &rn, &mp)) || mp == nullptr) {
            u.ring[s].Reset();
            return dummy_ubo_->GetGPUVirtualAddress();
        }
        u.mapped[s] = static_cast<uint8_t *>(mp);
        u.dirty_mask |= static_cast<uint8_t>(1u << s);
    }
    if ((u.dirty_mask & static_cast<uint8_t>(1u << s)) != 0u && u.mapped[s] != nullptr) {
        std::memcpy(u.mapped[s], u.shadow.data(), std::min<size_t>(u.shadow.size(), u.aligned_size));
        u.dirty_mask &= static_cast<uint8_t>(~(1u << s));
    }
    return u.ring[s]->GetGPUVirtualAddress();
}

bool D3D12MrhiReplayer::ensure_live_scene_copy_tex(uint32_t w, uint32_t h, DXGI_FORMAT fmt) {
    if (!device_ || !srv_heap_ || w == 0u || h == 0u) return false;
    if (live_scene_copy_tex_ && live_scene_copy_w_ == w && live_scene_copy_h_ == h &&
        live_scene_copy_fmt_ == fmt) {
        return true;
    }
    if (live_scene_copy_tex_) {
        pending_upload_bufs_[live_ui_vb_slot_ % 3u].push_back(std::move(live_scene_copy_tex_));
    }
    D3D12_HEAP_PROPERTIES hp{};
    hp.Type = D3D12_HEAP_TYPE_DEFAULT;
    D3D12_RESOURCE_DESC rd{};
    rd.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    rd.Width = w;
    rd.Height = h;
    rd.DepthOrArraySize = 1;
    rd.MipLevels = 1;
    rd.Format = fmt;
    rd.SampleDesc.Count = 1;
    if (FAILED(device_->CreateCommittedResource(&hp, D3D12_HEAP_FLAG_NONE, &rd,
                                                D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE,
                                                nullptr, IID_PPV_ARGS(&live_scene_copy_tex_)))) {
        return false;
    }
    live_scene_copy_w_ = w;
    live_scene_copy_h_ = h;
    live_scene_copy_fmt_ = fmt;

    D3D12_SHADER_RESOURCE_VIEW_DESC sv{};
    sv.Format = fmt;
    sv.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
    sv.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
    sv.Texture2D.MipLevels = 1;
    D3D12_CPU_DESCRIPTOR_HANDLE h14 = srv_heap_->GetCPUDescriptorHandleForHeapStart();
    h14.ptr += static_cast<SIZE_T>(14) * srv_desc_size_;
    device_->CreateShaderResourceView(live_scene_copy_tex_.Get(), &sv, h14);
    return true;
}

void D3D12MrhiReplayer::sync_dirty_textures_to_cmd_list(ID3D12GraphicsCommandList *cmd_list) {
    if (!initialized_ || !device_ || !srv_heap_ || cmd_list == nullptr) return;
    std::lock_guard<std::mutex> lk(tex_mu_);
    const uint32_t slot_idx = live_ui_vb_slot_ % 3u;

    for (auto &kv : staged_textures_) {
        const uint64_t handle = kv.first;
        StagedTextureRgba8 &st = kv.second;
        if (!st.dirty || st.width == 0u || st.height == 0u) continue;
        if (!st.sparse_only) {
            const size_t expected_bytes = static_cast<size_t>(st.width) * st.height * 4u;
            if (st.rgba.size() < expected_bytes) continue;
        }

        if (!st.gpu_tex || st.gpu_w != st.width || st.gpu_h != st.height) {
            if (st.gpu_tex) {
                pending_upload_bufs_[slot_idx].push_back(std::move(st.gpu_tex));
            }
            D3D12_HEAP_PROPERTIES def_heap{};
            def_heap.Type = D3D12_HEAP_TYPE_DEFAULT;
            D3D12_RESOURCE_DESC td{};
            td.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
            td.Width = st.width;
            td.Height = st.height;
            td.DepthOrArraySize = 1;
            td.MipLevels = 1;
            td.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
            td.SampleDesc.Count = 1;
            if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &td,
                                                        D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE,
                                                        nullptr, IID_PPV_ARGS(&st.gpu_tex)))) {
                continue;
            }
            st.gpu_w = st.width;
            st.gpu_h = st.height;
            const int srv_slot = allocate_or_get_srv_slot_locked(handle);
            if (srv_slot >= 0 && srv_slot < 128) {
                D3D12_SHADER_RESOURCE_VIEW_DESC sv{};
                sv.Format = DXGI_FORMAT_R8G8B8A8_UNORM;
                sv.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
                sv.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
                sv.Texture2D.MipLevels = 1;
                D3D12_CPU_DESCRIPTOR_HANDLE h = srv_heap_->GetCPUDescriptorHandleForHeapStart();
                h.ptr += static_cast<SIZE_T>(srv_slot) * srv_desc_size_;
                device_->CreateShaderResourceView(st.gpu_tex.Get(), &sv, h);
            }
        }

        if (st.sparse_only) {
            if (st.pending_subrects.empty()) {
                st.dirty = false;
                continue;
            }
            D3D12_RESOURCE_BARRIER b0{};
            b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
            b0.Transition = {st.gpu_tex.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                             D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, D3D12_RESOURCE_STATE_COPY_DEST};
            cmd_list->ResourceBarrier(1, &b0);

            D3D12_TEXTURE_COPY_LOCATION dst_loc{};
            dst_loc.pResource = st.gpu_tex.Get();
            dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;
            dst_loc.SubresourceIndex = 0;

            for (const auto &sr : st.pending_subrects) {
                if (sr.w == 0u || sr.h == 0u || sr.x + sr.w > st.width || sr.y + sr.h > st.height) continue;
                const uint32_t rp = align_up(sr.w * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
                const uint64_t ub = static_cast<uint64_t>(rp) * sr.h;
                D3D12_HEAP_PROPERTIES up_heap{};
                up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
                D3D12_RESOURCE_DESC up_desc{};
                up_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
                up_desc.Width = ub;
                up_desc.Height = 1;
                up_desc.DepthOrArraySize = 1;
                up_desc.MipLevels = 1;
                up_desc.SampleDesc.Count = 1;
                up_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;

                Microsoft::WRL::ComPtr<ID3D12Resource> up_buf;
                if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &up_desc,
                                                            D3D12_RESOURCE_STATE_GENERIC_READ,
                                                            nullptr, IID_PPV_ARGS(&up_buf)))) {
                    continue;
                }
                uint8_t *mapped = nullptr;
                D3D12_RANGE read_none{0, 0};
                if (FAILED(up_buf->Map(0, &read_none, reinterpret_cast<void **>(&mapped))) || mapped == nullptr) {
                    continue;
                }
                const size_t srb = static_cast<size_t>(sr.w) * 4u;
                for (uint32_t y = 0; y < sr.h; ++y) {
                    std::memcpy(mapped + static_cast<size_t>(y) * rp,
                                sr.rgba.data() + static_cast<size_t>(y) * srb, srb);
                }
                up_buf->Unmap(0, nullptr);

                D3D12_TEXTURE_COPY_LOCATION src_loc{};
                src_loc.pResource = up_buf.Get();
                src_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
                src_loc.PlacedFootprint.Footprint = {DXGI_FORMAT_R8G8B8A8_UNORM, sr.w, sr.h, 1, rp};
                D3D12_BOX box{0, 0, 0, sr.w, sr.h, 1};
                cmd_list->CopyTextureRegion(&dst_loc, sr.x, sr.y, 0, &src_loc, &box);
                pending_upload_bufs_[slot_idx].push_back(std::move(up_buf));
            }

            D3D12_RESOURCE_BARRIER b1 = b0;
            b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_DEST;
            b1.Transition.StateAfter = D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE;
            cmd_list->ResourceBarrier(1, &b1);

            st.pending_subrects.clear();
            st.dirty = false;
            continue;
        }

        const uint32_t row_pitch = align_up(st.width * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
        const uint64_t up_bytes = static_cast<uint64_t>(row_pitch) * st.height;
        D3D12_HEAP_PROPERTIES up_heap{};
        up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
        D3D12_RESOURCE_DESC up_desc{};
        up_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        up_desc.Width = up_bytes;
        up_desc.Height = 1;
        up_desc.DepthOrArraySize = 1;
        up_desc.MipLevels = 1;
        up_desc.SampleDesc.Count = 1;
        up_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;

        Microsoft::WRL::ComPtr<ID3D12Resource> up_buf;
        if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &up_desc,
                                                    D3D12_RESOURCE_STATE_GENERIC_READ,
                                                    nullptr, IID_PPV_ARGS(&up_buf)))) {
            continue;
        }
        uint8_t *mapped = nullptr;
        D3D12_RANGE read_none{0, 0};
        if (FAILED(up_buf->Map(0, &read_none, reinterpret_cast<void **>(&mapped))) || mapped == nullptr) {
            continue;
        }
        const size_t src_row_bytes = static_cast<size_t>(st.width) * 4u;
        for (uint32_t y = 0; y < st.height; ++y) {
            std::memcpy(mapped + static_cast<size_t>(y) * row_pitch,
                        st.rgba.data() + static_cast<size_t>(y) * src_row_bytes,
                        src_row_bytes);
        }
        up_buf->Unmap(0, nullptr);

        D3D12_RESOURCE_BARRIER b0{};
        b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        b0.Transition = {st.gpu_tex.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                         D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, D3D12_RESOURCE_STATE_COPY_DEST};
        cmd_list->ResourceBarrier(1, &b0);

        D3D12_TEXTURE_COPY_LOCATION src_loc{};
        src_loc.pResource = up_buf.Get();
        src_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
        src_loc.PlacedFootprint.Footprint = {DXGI_FORMAT_R8G8B8A8_UNORM, st.width, st.height, 1, row_pitch};

        D3D12_TEXTURE_COPY_LOCATION dst_loc{};
        dst_loc.pResource = st.gpu_tex.Get();
        dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;
        dst_loc.SubresourceIndex = 0;

        D3D12_BOX box{0, 0, 0, st.width, st.height, 1};
        cmd_list->CopyTextureRegion(&dst_loc, 0, 0, 0, &src_loc, &box);

        D3D12_RESOURCE_BARRIER b1 = b0;
        b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_DEST;
        b1.Transition.StateAfter = D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE;
        cmd_list->ResourceBarrier(1, &b1);

        pending_upload_bufs_[slot_idx].push_back(std::move(up_buf));
        st.dirty = false;
    }
}

bool D3D12MrhiReplayer::render_ui48_into_bound_target(
    ID3D12GraphicsCommandList *cmd_list,
    const Ui48Instance *instances,
    size_t instance_count,
    uint32_t fb_w,
    uint32_t fb_h,
    float logical_w,
    float logical_h,
    float gui_scale,
    float font_tiled_flag
) {
    if (!initialized_ || cmd_list == nullptr || instances == nullptr || instance_count == 0u ||
        fb_w == 0u || fb_h == 0u) {
        return false;
    }
    constexpr size_t kLiveUiMaxInstances = 8192u;
    const uint32_t slot = live_ui_vb_slot_ % 3u;
    if (!live_ui_vb_ring_[slot] || live_ui_vb_mapped_[slot] == nullptr) {
        return false;
    }
    if (live_ui_vb_cursor_ >= kLiveUiMaxInstances) {
        return false;
    }
    const size_t avail = kLiveUiMaxInstances - live_ui_vb_cursor_;
    const size_t count = std::min(instance_count, avail);
    const size_t byte_off = live_ui_vb_cursor_ * sizeof(Ui48Instance);
    const size_t byte_len = count * sizeof(Ui48Instance);
    std::memcpy(live_ui_vb_mapped_[slot] + byte_off, instances, byte_len);
    live_ui_vb_cursor_ += count;

    D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(fb_w), static_cast<float>(fb_h), 0.0f, 1.0f};
    D3D12_RECT sc{0, 0, static_cast<LONG>(fb_w), static_cast<LONG>(fb_h)};
    cmd_list->RSSetViewports(1, &vp);
    cmd_list->RSSetScissorRects(1, &sc);

    ID3D12DescriptorHeap *heaps[] = {srv_heap_.Get(), sampler_heap_.Get()};
    cmd_list->SetDescriptorHeaps(2, heaps);
    cmd_list->SetPipelineState(ui48_pso_.Get());
    cmd_list->SetGraphicsRootSignature(ui48_root_sig_.Get());

    float pc[4] = {logical_w, logical_h, gui_scale, font_tiled_flag};
    cmd_list->SetGraphicsRoot32BitConstants(0, 4, pc, 0);
    cmd_list->SetGraphicsRootDescriptorTable(1, srv_heap_->GetGPUDescriptorHandleForHeapStart());
    cmd_list->SetGraphicsRootDescriptorTable(2, sampler_heap_->GetGPUDescriptorHandleForHeapStart());

    D3D12_VERTEX_BUFFER_VIEW vbv{};
    vbv.BufferLocation = live_ui_vb_ring_[slot]->GetGPUVirtualAddress() + byte_off;
    vbv.SizeInBytes = static_cast<UINT>(byte_len);
    vbv.StrideInBytes = sizeof(Ui48Instance);
    cmd_list->IASetVertexBuffers(0, 1, &vbv);
    cmd_list->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLESTRIP);
    cmd_list->DrawInstanced(4u, static_cast<UINT>(count), 0u, 0u);
    return true;
}

int32_t D3D12MrhiReplayer::replay_mrhi_ui_stream_into_bound_target(
    ID3D12GraphicsCommandList *cmd_list,
    const uint8_t *stream,
    size_t stream_len,
    uint32_t fb_w,
    uint32_t fb_h
) {
    if (!initialized_ || cmd_list == nullptr || stream == nullptr || stream_len < MARROW_MRHI_HEADER_BYTES) {
        return -1;
    }
    struct UiReplayState {
        D3D12MrhiReplayer *self;
        ID3D12GraphicsCommandList *cl;
        uint32_t fb_w;
        uint32_t fb_h;
        uint64_t active_pipe = 0;
        uint64_t bound_vb = 0;
        uint64_t bound_vb_off = 0;
        float    push_vp[4]{1280.0f, 720.0f, 2.0f, 0.0f};
        std::unordered_map<uint64_t, std::vector<uint8_t>> dyn_bufs;
        int32_t  ui_draws = 0;
    };
    UiReplayState st{this, cmd_list, fb_w, fb_h};

    MarrowMrhiCallbacks cb{};
    cb.user = &st;
    cb.write_buffer = [](void *u, uint64_t buf, uint64_t off, uint64_t len,
                         const uint8_t *data, size_t data_len) -> int32_t {
        auto *s = static_cast<UiReplayState *>(u);
        size_t n = std::min<size_t>(static_cast<size_t>(len), data_len);
        if (off + n > 16u * 1024u * 1024u) return -1;
        auto &v = s->dyn_bufs[buf];
        if (v.size() < off + n) v.resize(static_cast<size_t>(off + n), 0u);
        if (n > 0u) std::memcpy(v.data() + off, data, n);
        return 0;
    };
    cb.set_pipeline = [](void *u, uint64_t pipe) -> int32_t {
        static_cast<UiReplayState *>(u)->active_pipe = pipe;
        return 0;
    };
    cb.push_constants = [](void *u, const uint8_t *data, size_t len) -> int32_t {
        auto *s = static_cast<UiReplayState *>(u);
        if (len >= 12u) {
            std::memcpy(s->push_vp, data, std::min<size_t>(len, 16u));
        }
        return 0;
    };
    cb.set_vertex_buffer = [](void *u, uint32_t slot, uint64_t buf, uint64_t off, uint64_t /*len*/) -> int32_t {
        if (slot == 0u) {
            auto *s = static_cast<UiReplayState *>(u);
            s->bound_vb = buf;
            s->bound_vb_off = off;
        }
        return 0;
    };
    cb.draw = [](void *u, uint32_t /*vtx_cnt*/, uint32_t inst_cnt, uint32_t /*first_v*/, uint32_t first_inst) -> int32_t {
        auto *s = static_cast<UiReplayState *>(u);
        if (s->active_pipe != MRHI_PIPE_UI48 || inst_cnt == 0u) return 0;
        const std::vector<uint8_t> *buf_ptr = nullptr;
        auto it = s->dyn_bufs.find(s->bound_vb);
        if (it != s->dyn_bufs.end()) {
            buf_ptr = &it->second;
        } else {
            auto cit = s->self->cpu_buffers_.find(s->bound_vb);
            if (cit != s->self->cpu_buffers_.end()) buf_ptr = &cit->second;
        }
        if (buf_ptr == nullptr) return 0;
        const size_t start = static_cast<size_t>(s->bound_vb_off) + static_cast<size_t>(first_inst) * sizeof(Ui48Instance);
        const size_t need = static_cast<size_t>(inst_cnt) * sizeof(Ui48Instance);
        if (start + need > buf_ptr->size()) return 0;
        float lw = (s->push_vp[0] > 1.0f) ? s->push_vp[0] : static_cast<float>(s->fb_w);
        float lh = (s->push_vp[1] > 1.0f) ? s->push_vp[1] : static_cast<float>(s->fb_h);
        float sc = (s->push_vp[2] > 0.25f) ? s->push_vp[2] : 1.0f;
        if (s->self->render_ui48_into_bound_target(
                s->cl,
                reinterpret_cast<const Ui48Instance *>(buf_ptr->data() + start),
                inst_cnt, s->fb_w, s->fb_h, lw, lh, sc, s->push_vp[3])) {
            ++s->ui_draws;
        }
        return 0;
    };

    int32_t rc = marrow_mrhi_replay_stream(stream, stream_len, &cb);
    return (rc < 0) ? rc : st.ui_draws;
}

int32_t D3D12MrhiReplayer::replay_mrhi_world_stream_into_bound_target(
    ID3D12GraphicsCommandList *cmd_list,
    const FrameUbo256 &frame_ubo,
    bool depth_forward_z,
    DXGI_FORMAT dsv_format,
    const uint8_t *stream,
    size_t stream_len,
    uint32_t fb_w,
    uint32_t fb_h
) {
    if (!initialized_ || cmd_list == nullptr || stream == nullptr || stream_len < MARROW_MRHI_HEADER_BYTES ||
        fb_w == 0u || fb_h == 0u) {
        return -1;
    }
    constexpr size_t kLive3dVbBytes = 2u * 1024u * 1024u;
    constexpr size_t kLive3dIbBytes = 1u * 1024u * 1024u;
    const uint32_t slot = live_ui_vb_slot_ % 3u;
    if (!live_frame_ubo_ring_[slot] || live_frame_ubo_mapped_[slot] == nullptr ||
        !live_3d_vb_ring_[slot] || live_3d_vb_mapped_[slot] == nullptr ||
        !live_3d_ib_ring_[slot] || live_3d_ib_mapped_[slot] == nullptr) {
        return -1;
    }

    std::memcpy(live_frame_ubo_mapped_[slot], &frame_ubo, sizeof(FrameUbo256));
    const size_t stream_vb_base = (live_3d_vb_cursor_ + 255u) & ~size_t{255u};
    const size_t stream_ib_base = (live_3d_ib_cursor_ + 255u) & ~size_t{255u};

    struct WorldReplayState {
        D3D12MrhiReplayer *self;
        ID3D12GraphicsCommandList *cl;
        uint32_t slot;
        uint32_t fb_w;
        uint32_t fb_h;
        DXGI_FORMAT dsv_fmt;
        bool depth_forward_z;
        size_t vb_base;
        size_t ib_base;
        size_t vb_cap;
        size_t ib_cap;
        size_t vb_high = 0;
        size_t ib_high = 0;
        uint64_t active_pipe = 0;
        uint64_t bound_tex_h = MRHI_HANDLE_TEX_WHITE;
        uint64_t bound_samp_h = MRHI_HANDLE_SAMPLER_NEAREST;
        uint64_t bound_vb = 0;
        uint64_t bound_vb_off = 0;
        uint64_t bound_vb_len = 0;
        uint64_t bound_ib = 0;
        DXGI_FORMAT bound_ib_fmt = DXGI_FORMAT_R32_UINT;
        bool state_bound = false;
        int32_t draws = 0;
    };
    WorldReplayState st{
        this, cmd_list, slot, fb_w, fb_h, dsv_format, depth_forward_z,
        stream_vb_base, stream_ib_base,
        (stream_vb_base < kLive3dVbBytes) ? (kLive3dVbBytes - stream_vb_base) : 0u,
        (stream_ib_base < kLive3dIbBytes) ? (kLive3dIbBytes - stream_ib_base) : 0u
    };

    MarrowMrhiCallbacks cb{};
    cb.user = &st;
    cb.write_buffer = [](void *u, uint64_t buf, uint64_t off, uint64_t len,
                         const uint8_t *data, size_t data_len) -> int32_t {
        auto *s = static_cast<WorldReplayState *>(u);
        size_t n = std::min<size_t>(static_cast<size_t>(len), data_len);
        if (n == 0u || data == nullptr) return 0;
        if (buf == MRHI_HANDLE_DYN_VBO) {
            if (off <= s->vb_cap && n <= s->vb_cap - off) {
                std::memcpy(s->self->live_3d_vb_mapped_[s->slot] + s->vb_base + off, data, n);
                if (off + n > s->vb_high) s->vb_high = static_cast<size_t>(off + n);
            }
        } else if (buf == MRHI_HANDLE_DYN_IBO) {
            if (off <= s->ib_cap && n <= s->ib_cap - off) {
                std::memcpy(s->self->live_3d_ib_mapped_[s->slot] + s->ib_base + off, data, n);
                if (off + n > s->ib_high) s->ib_high = static_cast<size_t>(off + n);
            }
        }
        return 0;
    };
    cb.set_pipeline = [](void *u, uint64_t pipe) -> int32_t {
        static_cast<WorldReplayState *>(u)->active_pipe = pipe;
        return 0;
    };
    cb.set_uniform_texture = [](void *u, uint32_t slot_idx, uint64_t view_h, uint64_t sampler_h) -> int32_t {
        if (slot_idx <= 1u) {
            auto *s = static_cast<WorldReplayState *>(u);
            s->bound_tex_h = (view_h != 0u) ? view_h : MRHI_HANDLE_TEX_WHITE;
            s->bound_samp_h = (sampler_h != 0u) ? sampler_h : MRHI_HANDLE_SAMPLER_NEAREST;
        }
        return 0;
    };
    cb.set_vertex_buffer = [](void *u, uint32_t slot_idx, uint64_t buf, uint64_t off, uint64_t len) -> int32_t {
        if (slot_idx == 0u) {
            auto *s = static_cast<WorldReplayState *>(u);
            s->bound_vb = buf;
            s->bound_vb_off = off;
            s->bound_vb_len = len;
        }
        return 0;
    };
    cb.set_index_buffer = [](void *u, uint64_t buf, uint32_t index_type) -> int32_t {
        auto *s = static_cast<WorldReplayState *>(u);
        s->bound_ib = buf;
        s->bound_ib_fmt = (index_type == 0u) ? DXGI_FORMAT_R16_UINT : DXGI_FORMAT_R32_UINT;
        return 0;
    };
    cb.draw_indexed = [](void *u, uint32_t index_count, uint32_t instance_count,
                         uint32_t first_index, int32_t vertex_offset, uint32_t first_instance) -> int32_t {
        auto *s = static_cast<WorldReplayState *>(u);
        if (index_count == 0u || s->bound_vb != MRHI_HANDLE_DYN_VBO || s->bound_ib != MRHI_HANDLE_DYN_IBO) {
            return 0;
        }
        if (s->bound_vb_off >= s->vb_high || s->ib_high == 0u) return 0;
        ID3D12PipelineState *pso = s->self->get_or_create_vfx24_pso(s->active_pipe, s->dsv_fmt, s->depth_forward_z);
        if (pso == nullptr) return 0;

        if (!s->state_bound) {
            D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(s->fb_w), static_cast<float>(s->fb_h), 0.0f, 1.0f};
            D3D12_RECT sc{0, 0, static_cast<LONG>(s->fb_w), static_cast<LONG>(s->fb_h)};
            s->cl->RSSetViewports(1, &vp);
            s->cl->RSSetScissorRects(1, &sc);
            ID3D12DescriptorHeap *heaps[] = {s->self->srv_heap_.Get(), s->self->sampler_heap_.Get()};
            s->cl->SetDescriptorHeaps(2, heaps);
            s->cl->SetGraphicsRootSignature(s->self->vfx24_root_sig_.Get());
            s->cl->SetGraphicsRootConstantBufferView(0, s->self->live_frame_ubo_ring_[s->slot]->GetGPUVirtualAddress());
            s->cl->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
            s->state_bound = true;
        }
        s->cl->SetPipelineState(pso);
        int srv_slot = s->self->find_srv_slot_for_texture_handle(s->bound_tex_h);
        if (srv_slot < 0 || srv_slot >= 128) srv_slot = 4;
        uint32_t samp_slot = sampler_slot_for_handle(s->bound_samp_h);
        D3D12_GPU_DESCRIPTOR_HANDLE srv_gpu = s->self->srv_heap_->GetGPUDescriptorHandleForHeapStart();
        srv_gpu.ptr += static_cast<UINT64>(srv_slot) * s->self->srv_desc_size_;
        D3D12_GPU_DESCRIPTOR_HANDLE samp_gpu = s->self->sampler_heap_->GetGPUDescriptorHandleForHeapStart();
        samp_gpu.ptr += static_cast<UINT64>(samp_slot) * s->self->sampler_desc_size_;
        s->cl->SetGraphicsRootDescriptorTable(1, srv_gpu);
        s->cl->SetGraphicsRootDescriptorTable(2, samp_gpu);

        size_t vb_avail = s->vb_high - static_cast<size_t>(s->bound_vb_off);
        size_t vb_bytes = (s->bound_vb_len > 0u) ? std::min<size_t>(static_cast<size_t>(s->bound_vb_len), vb_avail) : vb_avail;
        D3D12_VERTEX_BUFFER_VIEW vbv{};
        vbv.BufferLocation = s->self->live_3d_vb_ring_[s->slot]->GetGPUVirtualAddress() + s->vb_base + s->bound_vb_off;
        vbv.SizeInBytes = static_cast<UINT>(vb_bytes);
        vbv.StrideInBytes = sizeof(VfxVert24);
        s->cl->IASetVertexBuffers(0, 1, &vbv);

        D3D12_INDEX_BUFFER_VIEW ibv{};
        ibv.BufferLocation = s->self->live_3d_ib_ring_[s->slot]->GetGPUVirtualAddress() + s->ib_base;
        ibv.SizeInBytes = static_cast<UINT>(s->ib_high);
        ibv.Format = s->bound_ib_fmt;
        s->cl->IASetIndexBuffer(&ibv);

        s->cl->DrawIndexedInstanced(index_count, std::max<uint32_t>(1u, instance_count),
                                    first_index, vertex_offset, first_instance);
        ++s->draws;
        return 0;
    };
    cb.draw = [](void *u, uint32_t vertex_count, uint32_t instance_count,
                 uint32_t first_vertex, uint32_t first_instance) -> int32_t {
        auto *s = static_cast<WorldReplayState *>(u);
        if (vertex_count == 0u || s->bound_vb != MRHI_HANDLE_DYN_VBO || s->bound_vb_off >= s->vb_high) {
            return 0;
        }
        ID3D12PipelineState *pso = s->self->get_or_create_vfx24_pso(s->active_pipe, s->dsv_fmt, s->depth_forward_z);
        if (pso == nullptr) return 0;

        if (!s->state_bound) {
            D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(s->fb_w), static_cast<float>(s->fb_h), 0.0f, 1.0f};
            D3D12_RECT sc{0, 0, static_cast<LONG>(s->fb_w), static_cast<LONG>(s->fb_h)};
            s->cl->RSSetViewports(1, &vp);
            s->cl->RSSetScissorRects(1, &sc);
            ID3D12DescriptorHeap *heaps[] = {s->self->srv_heap_.Get(), s->self->sampler_heap_.Get()};
            s->cl->SetDescriptorHeaps(2, heaps);
            s->cl->SetGraphicsRootSignature(s->self->vfx24_root_sig_.Get());
            s->cl->SetGraphicsRootConstantBufferView(0, s->self->live_frame_ubo_ring_[s->slot]->GetGPUVirtualAddress());
            s->cl->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
            s->state_bound = true;
        }
        s->cl->SetPipelineState(pso);
        int srv_slot = s->self->find_srv_slot_for_texture_handle(s->bound_tex_h);
        if (srv_slot < 0 || srv_slot >= 128) srv_slot = 4;
        uint32_t samp_slot = sampler_slot_for_handle(s->bound_samp_h);
        D3D12_GPU_DESCRIPTOR_HANDLE srv_gpu = s->self->srv_heap_->GetGPUDescriptorHandleForHeapStart();
        srv_gpu.ptr += static_cast<UINT64>(srv_slot) * s->self->srv_desc_size_;
        D3D12_GPU_DESCRIPTOR_HANDLE samp_gpu = s->self->sampler_heap_->GetGPUDescriptorHandleForHeapStart();
        samp_gpu.ptr += static_cast<UINT64>(samp_slot) * s->self->sampler_desc_size_;
        s->cl->SetGraphicsRootDescriptorTable(1, srv_gpu);
        s->cl->SetGraphicsRootDescriptorTable(2, samp_gpu);

        size_t vb_avail = s->vb_high - static_cast<size_t>(s->bound_vb_off);
        size_t vb_bytes = (s->bound_vb_len > 0u) ? std::min<size_t>(static_cast<size_t>(s->bound_vb_len), vb_avail) : vb_avail;
        D3D12_VERTEX_BUFFER_VIEW vbv{};
        vbv.BufferLocation = s->self->live_3d_vb_ring_[s->slot]->GetGPUVirtualAddress() + s->vb_base + s->bound_vb_off;
        vbv.SizeInBytes = static_cast<UINT>(vb_bytes);
        vbv.StrideInBytes = sizeof(VfxVert24);
        s->cl->IASetVertexBuffers(0, 1, &vbv);

        s->cl->DrawInstanced(vertex_count, std::max<uint32_t>(1u, instance_count), first_vertex, first_instance);
        ++s->draws;
        return 0;
    };

    int32_t rc = marrow_mrhi_replay_stream(stream, stream_len, &cb);
    if (st.vb_high > 0u) live_3d_vb_cursor_ = stream_vb_base + st.vb_high;
    if (st.ib_high > 0u) live_3d_ib_cursor_ = stream_ib_base + st.ib_high;
    return (rc < 0) ? rc : st.draws;
}

bool D3D12MrhiReplayer::render_mrhi_world_stream_offscreen_and_capture(
    const FrameUbo256 &frame_ubo,
    bool forward_z,
    const Vertex32 *occluder_verts,
    size_t occluder_vert_count,
    const uint8_t *world_stream,
    size_t world_stream_len,
    const float clear_rgba[4],
    std::vector<uint8_t> &out_rgba,
    std::vector<uint8_t> &out_png,
    int32_t &out_draw_calls,
    std::string &err_out
) {
    out_draw_calls = 0;
    if (!initialized_ || !offscreen_rtv_tex_ || !offscreen_dsv_tex_ || world_stream == nullptr) {
        err_out = "D3D12MrhiReplayer world stream offscreen targets not initialized";
        return false;
    }

    D3D12_HEAP_PROPERTIES up_heap{};
    up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
    Microsoft::WRL::ComPtr<ID3D12Resource> ubo_buf, occ_vb, readback_buf;
    if (occluder_vert_count > 0u && occluder_verts != nullptr) {
        auto make_up = [&](const void *data, size_t bytes, Microsoft::WRL::ComPtr<ID3D12Resource> &dst) -> bool {
            D3D12_RESOURCE_DESC bd{};
            bd.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
            bd.Width = std::max<size_t>(bytes, 256u);
            bd.Height = 1; bd.DepthOrArraySize = 1; bd.MipLevels = 1; bd.SampleDesc.Count = 1;
            bd.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
            if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &bd,
                                                        D3D12_RESOURCE_STATE_GENERIC_READ,
                                                        nullptr, IID_PPV_ARGS(&dst)))) return false;
            void *mp = nullptr;
            if (FAILED(dst->Map(0, nullptr, &mp))) return false;
            std::memcpy(mp, data, bytes);
            dst->Unmap(0, nullptr);
            return true;
        };
        if (!make_up(&frame_ubo, sizeof(FrameUbo256), ubo_buf) ||
            !make_up(occluder_verts, occluder_vert_count * sizeof(Vertex32), occ_vb)) {
            err_out = "CreateCommittedResource(world_stream occluder) failed";
            return false;
        }
    }

    const uint32_t row_pitch = align_up(width_ * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    const uint64_t rb_bytes = static_cast<uint64_t>(row_pitch) * height_;
    D3D12_HEAP_PROPERTIES rb_heap{};
    rb_heap.Type = D3D12_HEAP_TYPE_READBACK;
    D3D12_RESOURCE_DESC rb_desc{};
    rb_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    rb_desc.Width = rb_bytes;
    rb_desc.Height = 1; rb_desc.DepthOrArraySize = 1; rb_desc.MipLevels = 1; rb_desc.SampleDesc.Count = 1;
    rb_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
    if (FAILED(device_->CreateCommittedResource(&rb_heap, D3D12_HEAP_FLAG_NONE, &rb_desc,
                                                D3D12_RESOURCE_STATE_COPY_DEST,
                                                nullptr, IID_PPV_ARGS(&readback_buf)))) {
        err_out = "CreateCommittedResource(world_stream readback) failed";
        return false;
    }

    cmd_alloc_->Reset();
    cmd_list_->Reset(cmd_alloc_.Get(), nullptr);

    begin_live_ui_frame();
    sync_dirty_textures_to_cmd_list(cmd_list_.Get());

    D3D12_CPU_DESCRIPTOR_HANDLE rtv = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    D3D12_CPU_DESCRIPTOR_HANDLE dsv = dsv_heap_->GetCPUDescriptorHandleForHeapStart();
    cmd_list_->OMSetRenderTargets(1, &rtv, FALSE, &dsv);
    cmd_list_->ClearRenderTargetView(rtv, clear_rgba, 0, nullptr);
    cmd_list_->ClearDepthStencilView(dsv, D3D12_CLEAR_FLAG_DEPTH, forward_z ? 1.0f : 0.0f, 0, 0, nullptr);

    D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(width_), static_cast<float>(height_), 0.0f, 1.0f};
    D3D12_RECT sc{0, 0, static_cast<LONG>(width_), static_cast<LONG>(height_)};
    cmd_list_->RSSetViewports(1, &vp);
    cmd_list_->RSSetScissorRects(1, &sc);

    if (occ_vb && occluder_vert_count >= 3u) {
        ID3D12DescriptorHeap *heaps[] = {srv_heap_.Get(), sampler_heap_.Get()};
        cmd_list_->SetDescriptorHeaps(2, heaps);
        cmd_list_->SetPipelineState(forward_z ? v32_opaque_fwd_pso_.Get() : v32_opaque_rev_pso_.Get());
        cmd_list_->SetGraphicsRootSignature(v32_root_sig_.Get());
        cmd_list_->SetGraphicsRootConstantBufferView(0, ubo_buf->GetGPUVirtualAddress());
        struct V32PushBlock { float model[16]; float tint[4]; float uv_rect[4]; uint32_t flags[4]; } pb{};
        pb.model[0] = pb.model[5] = pb.model[10] = pb.model[15] = 1.0f;
        pb.tint[0] = pb.tint[1] = pb.tint[2] = pb.tint[3] = 1.0f;
        pb.uv_rect[2] = 1.0f; pb.uv_rect[3] = 1.0f;
        cmd_list_->SetGraphicsRoot32BitConstants(1, 28, &pb, 0);
        D3D12_GPU_DESCRIPTOR_HANDLE white_gpu = srv_heap_->GetGPUDescriptorHandleForHeapStart();
        white_gpu.ptr += static_cast<UINT64>(4) * srv_desc_size_;
        cmd_list_->SetGraphicsRootDescriptorTable(2, white_gpu);
        cmd_list_->SetGraphicsRootDescriptorTable(3, sampler_heap_->GetGPUDescriptorHandleForHeapStart());
        D3D12_VERTEX_BUFFER_VIEW vbv{occ_vb->GetGPUVirtualAddress(),
                                     static_cast<UINT>(occluder_vert_count * sizeof(Vertex32)),
                                     sizeof(Vertex32)};
        cmd_list_->IASetVertexBuffers(0, 1, &vbv);
        cmd_list_->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        cmd_list_->DrawInstanced(static_cast<UINT>(occluder_vert_count), 1u, 0u, 0u);
    }

    int32_t rc = replay_mrhi_world_stream_into_bound_target(
        cmd_list_.Get(), frame_ubo, forward_z, DXGI_FORMAT_D32_FLOAT,
        world_stream, world_stream_len, width_, height_
    );
    if (rc < 0) {
        cmd_list_->Close();
        err_out = "replay_mrhi_world_stream_into_bound_target failed";
        return false;
    }
    out_draw_calls = rc;

    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition = {offscreen_rtv_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                     D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_COPY_SOURCE};
    cmd_list_->ResourceBarrier(1, &b0);

    D3D12_TEXTURE_COPY_LOCATION src_loc{offscreen_rtv_tex_.Get(), D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX, {}};
    D3D12_TEXTURE_COPY_LOCATION dst_loc{};
    dst_loc.pResource = readback_buf.Get();
    dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    dst_loc.PlacedFootprint.Footprint = {rtv_format_, width_, height_, 1, row_pitch};
    cmd_list_->CopyTextureRegion(&dst_loc, 0, 0, 0, &src_loc, nullptr);

    D3D12_RESOURCE_BARRIER b1 = b0;
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_RENDER_TARGET;
    cmd_list_->ResourceBarrier(1, &b1);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    queue_->ExecuteCommandLists(1, lists);
    if (!wait_for_gpu()) {
        err_out = "wait_for_gpu failed during world stream readback";
        return false;
    }

    const uint8_t *mapped = nullptr;
    D3D12_RANGE rr{0, static_cast<SIZE_T>(rb_bytes)};
    if (FAILED(readback_buf->Map(0, &rr, reinterpret_cast<void **>(const_cast<uint8_t **>(&mapped))))) {
        err_out = "world stream readback map failed";
        return false;
    }
    const bool is_bgra = (rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM || rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB);
    out_rgba.resize(static_cast<size_t>(width_) * height_ * 4u);
    for (uint32_t y = 0; y < height_; ++y) {
        const uint8_t *srow = mapped + static_cast<size_t>(y) * row_pitch;
        uint8_t *drow = out_rgba.data() + static_cast<size_t>(y) * width_ * 4u;
        if (!is_bgra) {
            std::memcpy(drow, srow, static_cast<size_t>(width_) * 4u);
        } else {
            for (uint32_t x = 0; x < width_; ++x) {
                drow[x * 4u + 0u] = srow[x * 4u + 2u];
                drow[x * 4u + 1u] = srow[x * 4u + 1u];
                drow[x * 4u + 2u] = srow[x * 4u + 0u];
                drow[x * 4u + 3u] = srow[x * 4u + 3u];
            }
        }
    }
    D3D12_RANGE wn{0, 0};
    readback_buf->Unmap(0, &wn);
    out_png = encode_png_rgba8(width_, height_, out_rgba.data());
    return !out_png.empty();
}

bool D3D12MrhiReplayer::render_vfx3d_and_post_offscreen(
    const FrameUbo256 &frame_ubo,
    bool forward_z,
    const Vertex32 *mesh_verts,
    size_t mesh_vert_count,
    const float mesh_model_cm[16],
    const VfxVert24 *vfx_verts,
    size_t vfx_vert_count,
    bool vfx_additive,
    const LookGradePush32 *post_grade_opt,
    const float clear_rgba[4],
    std::vector<uint8_t> &out_rgba,
    std::vector<uint8_t> &out_png,
    std::string &err_out
) {
    if (!initialized_ || !offscreen_rtv_tex_ || !offscreen_dsv_tex_ || !offscreen_copy_tex_) {
        err_out = "D3D12MrhiReplayer 3D targets not initialized";
        return false;
    }

    D3D12_HEAP_PROPERTIES up_heap{};
    up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
    auto make_upload_buf = [&](const void *data, size_t bytes, Microsoft::WRL::ComPtr<ID3D12Resource> &dst) -> bool {
        D3D12_RESOURCE_DESC bd{};
        bd.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        bd.Width = std::max<size_t>(bytes, 256u);
        bd.Height = 1; bd.DepthOrArraySize = 1; bd.MipLevels = 1; bd.SampleDesc.Count = 1;
        bd.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &bd,
                                                    D3D12_RESOURCE_STATE_GENERIC_READ,
                                                    nullptr, IID_PPV_ARGS(&dst)))) {
            return false;
        }
        void *mp = nullptr;
        if (FAILED(dst->Map(0, nullptr, &mp))) return false;
        std::memcpy(mp, data, bytes);
        dst->Unmap(0, nullptr);
        return true;
    };

    Microsoft::WRL::ComPtr<ID3D12Resource> ubo_buf, mesh_vb, vfx_vb, readback_buf;
    if (!make_upload_buf(&frame_ubo, sizeof(FrameUbo256), ubo_buf)) {
        err_out = "CreateCommittedResource(frame_ubo) failed";
        return false;
    }
    if (mesh_vert_count > 0u && mesh_verts != nullptr) {
        if (!make_upload_buf(mesh_verts, mesh_vert_count * sizeof(Vertex32), mesh_vb)) {
            err_out = "CreateCommittedResource(mesh_vb) failed";
            return false;
        }
    }
    if (vfx_vert_count > 0u && vfx_verts != nullptr) {
        if (!make_upload_buf(vfx_verts, vfx_vert_count * sizeof(VfxVert24), vfx_vb)) {
            err_out = "CreateCommittedResource(vfx_vb) failed";
            return false;
        }
    }

    const uint32_t row_pitch = align_up(width_ * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    const uint64_t rb_bytes = static_cast<uint64_t>(row_pitch) * height_;
    D3D12_HEAP_PROPERTIES rb_heap{};
    rb_heap.Type = D3D12_HEAP_TYPE_READBACK;
    D3D12_RESOURCE_DESC rb_desc{};
    rb_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    rb_desc.Width = rb_bytes;
    rb_desc.Height = 1; rb_desc.DepthOrArraySize = 1; rb_desc.MipLevels = 1; rb_desc.SampleDesc.Count = 1;
    rb_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
    if (FAILED(device_->CreateCommittedResource(&rb_heap, D3D12_HEAP_FLAG_NONE, &rb_desc,
                                                D3D12_RESOURCE_STATE_COPY_DEST,
                                                nullptr, IID_PPV_ARGS(&readback_buf)))) {
        err_out = "CreateCommittedResource(3d_readback) failed";
        return false;
    }

    cmd_alloc_->Reset();
    cmd_list_->Reset(cmd_alloc_.Get(), nullptr);

    D3D12_CPU_DESCRIPTOR_HANDLE rtv = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    D3D12_CPU_DESCRIPTOR_HANDLE dsv = dsv_heap_->GetCPUDescriptorHandleForHeapStart();
    cmd_list_->OMSetRenderTargets(1, &rtv, FALSE, &dsv);
    cmd_list_->ClearRenderTargetView(rtv, clear_rgba, 0, nullptr);
    cmd_list_->ClearDepthStencilView(dsv, D3D12_CLEAR_FLAG_DEPTH, forward_z ? 1.0f : 0.0f, 0, 0, nullptr);

    D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(width_), static_cast<float>(height_), 0.0f, 1.0f};
    D3D12_RECT sc{0, 0, static_cast<LONG>(width_), static_cast<LONG>(height_)};
    cmd_list_->RSSetViewports(1, &vp);
    cmd_list_->RSSetScissorRects(1, &sc);

    ID3D12DescriptorHeap *heaps[] = {srv_heap_.Get(), sampler_heap_.Get()};
    cmd_list_->SetDescriptorHeaps(2, heaps);

    /* 1. Draw opaque Vertex32 world meshes with depth write */
    if (mesh_vb && mesh_vert_count >= 3u) {
        cmd_list_->SetPipelineState(forward_z ? v32_opaque_fwd_pso_.Get() : v32_opaque_rev_pso_.Get());
        cmd_list_->SetGraphicsRootSignature(v32_root_sig_.Get());
        cmd_list_->SetGraphicsRootConstantBufferView(0, ubo_buf->GetGPUVirtualAddress());
        struct V32PushBlock {
            float model[16];
            float tint[4];
            float uv_rect[4];
            uint32_t flags[4];
        } pb{};
        if (mesh_model_cm != nullptr) {
            std::memcpy(pb.model, mesh_model_cm, sizeof(pb.model));
        } else {
            pb.model[0] = pb.model[5] = pb.model[10] = pb.model[15] = 1.0f;
        }
        pb.tint[0] = pb.tint[1] = pb.tint[2] = pb.tint[3] = 1.0f;
        pb.uv_rect[0] = 0.0f; pb.uv_rect[1] = 0.0f; pb.uv_rect[2] = 1.0f; pb.uv_rect[3] = 1.0f;
        cmd_list_->SetGraphicsRoot32BitConstants(1, 28, &pb, 0);
        D3D12_GPU_DESCRIPTOR_HANDLE white_gpu = srv_heap_->GetGPUDescriptorHandleForHeapStart();
        white_gpu.ptr += static_cast<UINT64>(4) * srv_desc_size_;
        cmd_list_->SetGraphicsRootDescriptorTable(2, white_gpu);
        cmd_list_->SetGraphicsRootDescriptorTable(3, sampler_heap_->GetGPUDescriptorHandleForHeapStart());
        D3D12_VERTEX_BUFFER_VIEW vbv{mesh_vb->GetGPUVirtualAddress(),
                                     static_cast<UINT>(mesh_vert_count * sizeof(Vertex32)),
                                     sizeof(Vertex32)};
        cmd_list_->IASetVertexBuffers(0, 1, &vbv);
        cmd_list_->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        cmd_list_->DrawInstanced(static_cast<UINT>(mesh_vert_count), 1u, 0u, 0u);
    }

    /* 2. Draw depth-tested VfxVert24 beams / particles */
    if (vfx_vb && vfx_vert_count >= 3u) {
        ID3D12PipelineState *vpso = vfx_additive
            ? (forward_z ? vfx24_add_fwd_pso_.Get() : vfx24_add_rev_pso_.Get())
            : (forward_z ? vfx24_alpha_fwd_pso_.Get() : vfx24_alpha_rev_pso_.Get());
        cmd_list_->SetPipelineState(vpso);
        cmd_list_->SetGraphicsRootSignature(vfx24_root_sig_.Get());
        cmd_list_->SetGraphicsRootConstantBufferView(0, ubo_buf->GetGPUVirtualAddress());
        D3D12_GPU_DESCRIPTOR_HANDLE white_gpu = srv_heap_->GetGPUDescriptorHandleForHeapStart();
        white_gpu.ptr += static_cast<UINT64>(4) * srv_desc_size_;
        cmd_list_->SetGraphicsRootDescriptorTable(1, white_gpu);
        cmd_list_->SetGraphicsRootDescriptorTable(2, sampler_heap_->GetGPUDescriptorHandleForHeapStart());
        D3D12_VERTEX_BUFFER_VIEW vbv{vfx_vb->GetGPUVirtualAddress(),
                                     static_cast<UINT>(vfx_vert_count * sizeof(VfxVert24)),
                                     sizeof(VfxVert24)};
        cmd_list_->IASetVertexBuffers(0, 1, &vbv);
        cmd_list_->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        cmd_list_->DrawInstanced(static_cast<UINT>(vfx_vert_count), 1u, 0u, 0u);
    }

    /* 3. Optional fullscreen Look-Grade / Volumetric Fog post-pass reading SCENE_COLOR_COPY + D32 depth */
    if (post_grade_opt != nullptr) {
        D3D12_RESOURCE_BARRIER pre[3]{};
        pre[0].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        pre[0].Transition = {offscreen_rtv_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                             D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_COPY_SOURCE};
        pre[1].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        pre[1].Transition = {offscreen_copy_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                             D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, D3D12_RESOURCE_STATE_COPY_DEST};
        pre[2].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        pre[2].Transition = {offscreen_dsv_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                             D3D12_RESOURCE_STATE_DEPTH_WRITE, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE};
        cmd_list_->ResourceBarrier(3, pre);

        cmd_list_->CopyResource(offscreen_copy_tex_.Get(), offscreen_rtv_tex_.Get());

        D3D12_RESOURCE_BARRIER mid[2]{};
        mid[0].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        mid[0].Transition = {offscreen_rtv_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                             D3D12_RESOURCE_STATE_COPY_SOURCE, D3D12_RESOURCE_STATE_RENDER_TARGET};
        mid[1].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        mid[1].Transition = {offscreen_copy_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                             D3D12_RESOURCE_STATE_COPY_DEST, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE};
        cmd_list_->ResourceBarrier(2, mid);

        cmd_list_->OMSetRenderTargets(1, &rtv, FALSE, nullptr);
        cmd_list_->SetPipelineState(look_grade_pso_.Get());
        cmd_list_->SetGraphicsRootSignature(look_grade_root_sig_.Get());
        cmd_list_->SetGraphicsRoot32BitConstants(0, 8, post_grade_opt, 0);
        D3D12_GPU_DESCRIPTOR_HANDLE h10 = srv_heap_->GetGPUDescriptorHandleForHeapStart();
        h10.ptr += static_cast<UINT64>(10) * srv_desc_size_;
        cmd_list_->SetGraphicsRootDescriptorTable(1, h10);
        cmd_list_->SetGraphicsRootDescriptorTable(2, sampler_heap_->GetGPUDescriptorHandleForHeapStart());
        cmd_list_->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        cmd_list_->DrawInstanced(3u, 1u, 0u, 0u);

        D3D12_RESOURCE_BARRIER dback{};
        dback.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        dback.Transition = {offscreen_dsv_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                            D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, D3D12_RESOURCE_STATE_DEPTH_WRITE};
        cmd_list_->ResourceBarrier(1, &dback);
    }

    /* 4. Read back offscreen RTV -> RGBA8 + PNG */
    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition = {offscreen_rtv_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                     D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_COPY_SOURCE};
    cmd_list_->ResourceBarrier(1, &b0);

    D3D12_TEXTURE_COPY_LOCATION src_loc{offscreen_rtv_tex_.Get(), D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX, {}};
    D3D12_TEXTURE_COPY_LOCATION dst_loc{};
    dst_loc.pResource = readback_buf.Get();
    dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    dst_loc.PlacedFootprint.Footprint = {rtv_format_, width_, height_, 1, row_pitch};
    cmd_list_->CopyTextureRegion(&dst_loc, 0, 0, 0, &src_loc, nullptr);

    D3D12_RESOURCE_BARRIER b1 = b0;
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_RENDER_TARGET;
    cmd_list_->ResourceBarrier(1, &b1);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    queue_->ExecuteCommandLists(1, lists);
    if (!wait_for_gpu()) {
        err_out = "wait_for_gpu failed during 3D offscreen pass";
        return false;
    }

    const uint8_t *mapped = nullptr;
    D3D12_RANGE rr{0, static_cast<SIZE_T>(rb_bytes)};
    if (FAILED(readback_buf->Map(0, &rr, reinterpret_cast<void **>(const_cast<uint8_t **>(&mapped))))) {
        err_out = "3d readback map failed";
        return false;
    }
    const bool is_bgra = (rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM || rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB);
    out_rgba.resize(static_cast<size_t>(width_) * height_ * 4u);
    for (uint32_t y = 0; y < height_; ++y) {
        const uint8_t *srow = mapped + static_cast<size_t>(y) * row_pitch;
        uint8_t *drow = out_rgba.data() + static_cast<size_t>(y) * width_ * 4u;
        if (!is_bgra) {
            std::memcpy(drow, srow, static_cast<size_t>(width_) * 4u);
        } else {
            for (uint32_t x = 0; x < width_; ++x) {
                drow[x * 4u + 0u] = srow[x * 4u + 2u];
                drow[x * 4u + 1u] = srow[x * 4u + 1u];
                drow[x * 4u + 2u] = srow[x * 4u + 0u];
                drow[x * 4u + 3u] = srow[x * 4u + 3u];
            }
        }
    }
    D3D12_RANGE wn{0, 0};
    readback_buf->Unmap(0, &wn);
    out_png = encode_png_rgba8(width_, height_, out_rgba.data());
    return !out_png.empty();
}

bool D3D12MrhiReplayer::render_mrhi_ui_streams_offscreen_and_capture(
    const std::vector<std::vector<uint8_t>> &streams,
    const float clear_rgba[4],
    std::vector<uint8_t> &out_rgba,
    std::vector<uint8_t> &out_png,
    int32_t &out_draw_calls,
    std::string &err_out
) {
    out_draw_calls = 0;
    if (!initialized_ || !offscreen_rtv_tex_) {
        err_out = "D3D12MrhiReplayer not initialized";
        return false;
    }

    const uint32_t row_pitch = align_up(width_ * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    const uint64_t rb_bytes = static_cast<uint64_t>(row_pitch) * height_;
    D3D12_HEAP_PROPERTIES rb_heap{};
    rb_heap.Type = D3D12_HEAP_TYPE_READBACK;
    D3D12_RESOURCE_DESC rb_desc{};
    rb_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    rb_desc.Width = rb_bytes;
    rb_desc.Height = 1;
    rb_desc.DepthOrArraySize = 1;
    rb_desc.MipLevels = 1;
    rb_desc.SampleDesc.Count = 1;
    rb_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;

    Microsoft::WRL::ComPtr<ID3D12Resource> readback_buf;
    if (FAILED(device_->CreateCommittedResource(&rb_heap, D3D12_HEAP_FLAG_NONE, &rb_desc,
                                                D3D12_RESOURCE_STATE_COPY_DEST,
                                                nullptr, IID_PPV_ARGS(&readback_buf)))) {
        err_out = "CreateCommittedResource(mrhi_ui_readback) failed";
        return false;
    }

    cmd_alloc_->Reset();
    cmd_list_->Reset(cmd_alloc_.Get(), nullptr);

    begin_live_ui_frame();
    sync_dirty_textures_to_cmd_list(cmd_list_.Get());

    D3D12_CPU_DESCRIPTOR_HANDLE rtv = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    cmd_list_->OMSetRenderTargets(1, &rtv, FALSE, nullptr);
    cmd_list_->ClearRenderTargetView(rtv, clear_rgba, 0, nullptr);

    for (const auto &stream : streams) {
        if (stream.size() < MARROW_MRHI_HEADER_BYTES) continue;
        int32_t dc = replay_mrhi_ui_stream_into_bound_target(
            cmd_list_.Get(), stream.data(), stream.size(), width_, height_
        );
        if (dc > 0) out_draw_calls += dc;
    }

    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition = {offscreen_rtv_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                     D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_COPY_SOURCE};
    cmd_list_->ResourceBarrier(1, &b0);

    D3D12_TEXTURE_COPY_LOCATION src_loc{offscreen_rtv_tex_.Get(), D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX, {}};
    D3D12_TEXTURE_COPY_LOCATION dst_loc{};
    dst_loc.pResource = readback_buf.Get();
    dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    dst_loc.PlacedFootprint.Footprint = {rtv_format_, width_, height_, 1, row_pitch};
    cmd_list_->CopyTextureRegion(&dst_loc, 0, 0, 0, &src_loc, nullptr);

    D3D12_RESOURCE_BARRIER b1 = b0;
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_RENDER_TARGET;
    cmd_list_->ResourceBarrier(1, &b1);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    queue_->ExecuteCommandLists(1, lists);
    if (!wait_for_gpu()) {
        err_out = "wait_for_gpu failed during MRHI UI stream readback";
        return false;
    }

    const uint8_t *mapped = nullptr;
    D3D12_RANGE read_range{0, static_cast<SIZE_T>(rb_bytes)};
    if (FAILED(readback_buf->Map(0, &read_range, reinterpret_cast<void **>(const_cast<uint8_t **>(&mapped))))) {
        err_out = "readback_buf->Map failed";
        return false;
    }

    const bool is_bgra = (rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM || rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB);
    out_rgba.resize(static_cast<size_t>(width_) * height_ * 4u);
    for (uint32_t y = 0; y < height_; ++y) {
        const uint8_t *src_row = mapped + static_cast<size_t>(y) * row_pitch;
        uint8_t *dst_row = out_rgba.data() + static_cast<size_t>(y) * width_ * 4u;
        if (!is_bgra) {
            std::memcpy(dst_row, src_row, static_cast<size_t>(width_) * 4u);
        } else {
            for (uint32_t x = 0; x < width_; ++x) {
                dst_row[x * 4u + 0u] = src_row[x * 4u + 2u];
                dst_row[x * 4u + 1u] = src_row[x * 4u + 1u];
                dst_row[x * 4u + 2u] = src_row[x * 4u + 0u];
                dst_row[x * 4u + 3u] = src_row[x * 4u + 3u];
            }
        }
    }
    D3D12_RANGE write_none{0, 0};
    readback_buf->Unmap(0, &write_none);

    out_png = encode_png_rgba8(width_, height_, out_rgba.data());
    last_screenshot_png_ = out_png;
    return !out_png.empty();
}

bool D3D12MrhiReplayer::render_ui48_offscreen_and_capture(
    const Ui48Instance *instances,
    size_t instance_count,
    float logical_w,
    float logical_h,
    float gui_scale,
    const float clear_rgba[4],
    std::vector<uint8_t> &out_rgba,
    std::vector<uint8_t> &out_png,
    std::string &err_out
) {
    if (!initialized_ || !offscreen_rtv_tex_) {
        err_out = "D3D12MrhiReplayer not initialized";
        return false;
    }

    Microsoft::WRL::ComPtr<ID3D12Resource> vb_res;
    if (instance_count > 0u && instances != nullptr) {
        D3D12_HEAP_PROPERTIES up_heap{};
        up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
        D3D12_RESOURCE_DESC vb_desc{};
        vb_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        vb_desc.Width = instance_count * sizeof(Ui48Instance);
        vb_desc.Height = 1;
        vb_desc.DepthOrArraySize = 1;
        vb_desc.MipLevels = 1;
        vb_desc.SampleDesc.Count = 1;
        vb_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &vb_desc,
                                                    D3D12_RESOURCE_STATE_GENERIC_READ,
                                                    nullptr, IID_PPV_ARGS(&vb_res)))) {
            err_out = "CreateCommittedResource(ui48_vb) failed";
            return false;
        }
        void *mapped = nullptr;
        vb_res->Map(0, nullptr, &mapped);
        std::memcpy(mapped, instances, instance_count * sizeof(Ui48Instance));
        vb_res->Unmap(0, nullptr);
    }

    const uint32_t row_pitch = align_up(width_ * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    const uint64_t rb_bytes = static_cast<uint64_t>(row_pitch) * height_;
    D3D12_HEAP_PROPERTIES rb_heap{};
    rb_heap.Type = D3D12_HEAP_TYPE_READBACK;
    D3D12_RESOURCE_DESC rb_desc{};
    rb_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    rb_desc.Width = rb_bytes;
    rb_desc.Height = 1;
    rb_desc.DepthOrArraySize = 1;
    rb_desc.MipLevels = 1;
    rb_desc.SampleDesc.Count = 1;
    rb_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;

    Microsoft::WRL::ComPtr<ID3D12Resource> readback_buf;
    if (FAILED(device_->CreateCommittedResource(&rb_heap, D3D12_HEAP_FLAG_NONE, &rb_desc,
                                                D3D12_RESOURCE_STATE_COPY_DEST,
                                                nullptr, IID_PPV_ARGS(&readback_buf)))) {
        err_out = "CreateCommittedResource(readback) failed";
        return false;
    }

    cmd_alloc_->Reset();
    cmd_list_->Reset(cmd_alloc_.Get(), ui48_pso_.Get());

    sync_dirty_textures_to_cmd_list(cmd_list_.Get());

    D3D12_CPU_DESCRIPTOR_HANDLE rtv = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    cmd_list_->OMSetRenderTargets(1, &rtv, FALSE, nullptr);
    cmd_list_->ClearRenderTargetView(rtv, clear_rgba, 0, nullptr);

    D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(width_), static_cast<float>(height_), 0.0f, 1.0f};
    D3D12_RECT sc{0, 0, static_cast<LONG>(width_), static_cast<LONG>(height_)};
    cmd_list_->RSSetViewports(1, &vp);
    cmd_list_->RSSetScissorRects(1, &sc);

    if (instance_count > 0u && vb_res) {
        ID3D12DescriptorHeap *heaps[] = {srv_heap_.Get(), sampler_heap_.Get()};
        cmd_list_->SetDescriptorHeaps(2, heaps);
        cmd_list_->SetGraphicsRootSignature(ui48_root_sig_.Get());

        float pc[4] = {logical_w, logical_h, gui_scale, 0.0f};
        cmd_list_->SetGraphicsRoot32BitConstants(0, 4, pc, 0);
        cmd_list_->SetGraphicsRootDescriptorTable(1, srv_heap_->GetGPUDescriptorHandleForHeapStart());
        cmd_list_->SetGraphicsRootDescriptorTable(2, sampler_heap_->GetGPUDescriptorHandleForHeapStart());

        D3D12_VERTEX_BUFFER_VIEW vbv{};
        vbv.BufferLocation = vb_res->GetGPUVirtualAddress();
        vbv.SizeInBytes = static_cast<UINT>(instance_count * sizeof(Ui48Instance));
        vbv.StrideInBytes = sizeof(Ui48Instance);
        cmd_list_->IASetVertexBuffers(0, 1, &vbv);
        cmd_list_->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLESTRIP);
        cmd_list_->DrawInstanced(4u, static_cast<UINT>(instance_count), 0u, 0u);
    }

    /* Transition RTV -> COPY_SOURCE, read back top-down with 256-byte row-pitch alignment. */
    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition.pResource = offscreen_rtv_tex_.Get();
    b0.Transition.StateBefore = D3D12_RESOURCE_STATE_RENDER_TARGET;
    b0.Transition.StateAfter = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b0.Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
    cmd_list_->ResourceBarrier(1, &b0);

    D3D12_TEXTURE_COPY_LOCATION src_loc{};
    src_loc.pResource = offscreen_rtv_tex_.Get();
    src_loc.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;

    D3D12_TEXTURE_COPY_LOCATION dst_loc{};
    dst_loc.pResource = readback_buf.Get();
    dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    dst_loc.PlacedFootprint.Footprint.Format = rtv_format_;
    dst_loc.PlacedFootprint.Footprint.Width = width_;
    dst_loc.PlacedFootprint.Footprint.Height = height_;
    dst_loc.PlacedFootprint.Footprint.Depth = 1;
    dst_loc.PlacedFootprint.Footprint.RowPitch = row_pitch;
    cmd_list_->CopyTextureRegion(&dst_loc, 0, 0, 0, &src_loc, nullptr);

    D3D12_RESOURCE_BARRIER b1 = b0;
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_RENDER_TARGET;
    cmd_list_->ResourceBarrier(1, &b1);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    queue_->ExecuteCommandLists(1, lists);
    if (!wait_for_gpu()) {
        err_out = "wait_for_gpu failed during screenshot readback";
        return false;
    }

    const uint8_t *mapped = nullptr;
    D3D12_RANGE read_range{0, static_cast<SIZE_T>(rb_bytes)};
    if (FAILED(readback_buf->Map(0, &read_range, reinterpret_cast<void **>(const_cast<uint8_t **>(&mapped))))) {
        err_out = "readback_buf->Map failed";
        return false;
    }

    const bool is_bgra = (rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM || rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB);
    out_rgba.resize(static_cast<size_t>(width_) * height_ * 4u);
    for (uint32_t y = 0; y < height_; ++y) {
        const uint8_t *src_row = mapped + static_cast<size_t>(y) * row_pitch;
        uint8_t *dst_row = out_rgba.data() + static_cast<size_t>(y) * width_ * 4u;
        if (!is_bgra) {
            std::memcpy(dst_row, src_row, static_cast<size_t>(width_) * 4u);
        } else {
            for (uint32_t x = 0; x < width_; ++x) {
                dst_row[x * 4u + 0u] = src_row[x * 4u + 2u]; /* R <- B */
                dst_row[x * 4u + 1u] = src_row[x * 4u + 1u]; /* G */
                dst_row[x * 4u + 2u] = src_row[x * 4u + 0u]; /* B <- R */
                dst_row[x * 4u + 3u] = src_row[x * 4u + 3u]; /* A */
            }
        }
    }
    D3D12_RANGE write_none{0, 0};
    readback_buf->Unmap(0, &write_none);

    out_png = encode_png_rgba8(width_, height_, out_rgba.data());
    last_screenshot_png_ = out_png;
    return !out_png.empty();
}

bool D3D12MrhiReplayer::resolve_scene_depth_to_revz(
    ID3D12GraphicsCommandList *cmd_list,
    ID3D12Resource *src_depth_srv,
    DXGI_FORMAT src_srv_fmt,
    uint32_t src_samples,
    bool forward_z,
    D3D12_CPU_DESCRIPTOR_HANDLE dst_revz_rtv,
    uint32_t w,
    uint32_t h
) {
    const bool ms = src_samples > 1u;
    if (!initialized_ || !device_ || !srv_heap_ || !depth_revz_pso_[ms ? 1 : 0] || !depth_revz_root_sig_ ||
        cmd_list == nullptr || src_depth_srv == nullptr || src_srv_fmt == DXGI_FORMAT_UNKNOWN ||
        dst_revz_rtv.ptr == 0u || w == 0u || h == 0u) {
        return false;
    }
    D3D12_SHADER_RESOURCE_VIEW_DESC sv{};
    sv.Format = src_srv_fmt;
    sv.ViewDimension = ms ? D3D12_SRV_DIMENSION_TEXTURE2DMS : D3D12_SRV_DIMENSION_TEXTURE2D;
    sv.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
    if (!ms) sv.Texture2D.MipLevels = 1;
    D3D12_CPU_DESCRIPTOR_HANDLE cpu12 = srv_heap_->GetCPUDescriptorHandleForHeapStart();
    cpu12.ptr += static_cast<SIZE_T>(12) * srv_desc_size_;
    device_->CreateShaderResourceView(src_depth_srv, &sv, cpu12);
    D3D12_GPU_DESCRIPTOR_HANDLE gpu12 = srv_heap_->GetGPUDescriptorHandleForHeapStart();
    gpu12.ptr += static_cast<UINT64>(12) * srv_desc_size_;

    ID3D12DescriptorHeap *heaps[] = {srv_heap_.Get(), sampler_heap_.Get()};
    cmd_list->SetDescriptorHeaps(2, heaps);
    cmd_list->SetPipelineState(depth_revz_pso_[ms ? 1 : 0].Get());
    cmd_list->SetGraphicsRootSignature(depth_revz_root_sig_.Get());
    const float params[4] = {forward_z ? 1.0f : 0.0f, 0.0f, 0.0f, 0.0f};
    cmd_list->SetGraphicsRoot32BitConstants(0, 4, params, 0);
    cmd_list->SetGraphicsRootDescriptorTable(1, gpu12);
    D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(w), static_cast<float>(h), 0.0f, 1.0f};
    D3D12_RECT sc{0, 0, static_cast<LONG>(w), static_cast<LONG>(h)};
    cmd_list->RSSetViewports(1, &vp);
    cmd_list->RSSetScissorRects(1, &sc);
    cmd_list->OMSetRenderTargets(1, &dst_revz_rtv, FALSE, nullptr);
    cmd_list->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    cmd_list->DrawInstanced(3u, 1u, 0u, 0u);
    return true;
}

int32_t D3D12MrhiReplayer::replay_mrhi_post_stream_into_bound_target(
    ID3D12GraphicsCommandList *cmd_list,
    ID3D12Resource *backbuffer_res,
    D3D12_CPU_DESCRIPTOR_HANDLE backbuffer_rtv,
    ID3D12Resource *revz_depth_res_opt,
    const FrameUbo256 &frame_ubo_revz,
    const uint8_t *stream,
    size_t stream_len,
    uint32_t fb_w,
    uint32_t fb_h
) {
    if (!initialized_ || !device_ || !post_pass_root_sig_ || !dummy_ubo_ ||
        cmd_list == nullptr || stream == nullptr || stream_len < MARROW_MRHI_HEADER_BYTES ||
        fb_w == 0u || fb_h == 0u) {
        return -1;
    }
    const uint32_t slot = live_ui_vb_slot_ % 3u;
    if (!live_post_frame_ubo_ring_[slot] || live_post_frame_ubo_mapped_[slot] == nullptr ||
        !live_post_pc_ring_[slot] || live_post_pc_mapped_[slot] == nullptr) {
        return -1;
    }
    std::memcpy(live_post_frame_ubo_mapped_[slot], &frame_ubo_revz, sizeof(FrameUbo256));

    /* Bind SRV slot 15 to the frame's R32_FLOAT Reverse-Z depth texture (or 1x1 zero fallback). */
    ID3D12Resource *depth_srv_res = (revz_depth_res_opt != nullptr)
        ? revz_depth_res_opt
        : fallback_revz_depth_tex_.Get();
    if (depth_srv_res != nullptr) {
        D3D12_SHADER_RESOURCE_VIEW_DESC dsv{};
        dsv.Format = DXGI_FORMAT_R32_FLOAT;
        dsv.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
        dsv.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
        dsv.Texture2D.MipLevels = 1;
        D3D12_CPU_DESCRIPTOR_HANDLE h15 = srv_heap_->GetCPUDescriptorHandleForHeapStart();
        h15.ptr += static_cast<SIZE_T>(15) * srv_desc_size_;
        device_->CreateShaderResourceView(depth_srv_res, &dsv, h15);
    }

    struct PostReplayState {
        D3D12MrhiReplayer *self;
        ID3D12GraphicsCommandList *cl;
        ID3D12Resource *backbuffer;
        D3D12_CPU_DESCRIPTOR_HANDLE rtv;
        uint32_t slot;
        uint32_t fb_w;
        uint32_t fb_h;
        uint64_t active_pipe = 0;
        uint64_t bound_ubos[7]{};
        uint64_t bound_tex[7]{};
        uint64_t bound_samp[7]{};
        uint8_t  push_data[128]{};
        size_t   push_len = 0;
        bool     scene_copy_dirty = true;
        int32_t  draws = 0;
    };
    PostReplayState st{this, cmd_list, backbuffer_res, backbuffer_rtv, slot, fb_w, fb_h};

    MarrowMrhiCallbacks cb{};
    cb.user = &st;
    cb.set_pipeline = [](void *u, uint64_t pipe) -> int32_t {
        auto *s = static_cast<PostReplayState *>(u);
        s->active_pipe = pipe;
        std::memset(s->bound_ubos, 0, sizeof(s->bound_ubos));
        std::memset(s->bound_tex, 0, sizeof(s->bound_tex));
        std::memset(s->bound_samp, 0, sizeof(s->bound_samp));
        s->push_len = 0u;
        return 0;
    };
    cb.set_uniform_buffer = [](void *u, uint32_t bslot, uint64_t buf, uint64_t /*off*/, uint64_t /*len*/) -> int32_t {
        if (bslot < 7u) {
            static_cast<PostReplayState *>(u)->bound_ubos[bslot] = buf;
        }
        return 0;
    };
    cb.set_uniform_texture = [](void *u, uint32_t tslot, uint64_t view_h, uint64_t samp_h) -> int32_t {
        if (tslot < 7u) {
            auto *s = static_cast<PostReplayState *>(u);
            s->bound_tex[tslot] = view_h;
            s->bound_samp[tslot] = samp_h;
        }
        return 0;
    };
    cb.push_constants = [](void *u, const uint8_t *data, size_t len) -> int32_t {
        auto *s = static_cast<PostReplayState *>(u);
        s->push_len = std::min<size_t>(len, 128u);
        if (s->push_len > 0u && data != nullptr) {
            std::memcpy(s->push_data, data, s->push_len);
        }
        return 0;
    };
    cb.draw = [](void *u, uint32_t vtx_cnt, uint32_t inst_cnt, uint32_t first_v, uint32_t first_inst) -> int32_t {
        auto *s = static_cast<PostReplayState *>(u);
        if (vtx_cnt == 0u || inst_cnt == 0u || s->active_pipe == 0u) return 0;

        ID3D12PipelineState *pso = nullptr;
        bool reads_scene_color = false;
        {
            std::lock_guard<std::mutex> plk(s->self->post_mu_);
            auto it = s->self->staged_post_passes_.find(s->active_pipe);
            if (it == s->self->staged_post_passes_.end()) return 0;
            pso = s->self->get_or_create_post_pso(it->second);
            reads_scene_color = it->second.reads_scene_color;
        }
        if (pso == nullptr) return 0;

        constexpr size_t kLivePostPcBytes = 16u * 1024u;
        if (s->self->live_post_pc_cursor_ + 256u > kLivePostPcBytes) return 0;
        const size_t pc_off = s->self->live_post_pc_cursor_;
        s->self->live_post_pc_cursor_ += 256u;
        uint8_t *pc_dst = s->self->live_post_pc_mapped_[s->slot] + pc_off;
        std::memset(pc_dst, 0, 256u);
        if (s->push_len > 0u) {
            std::memcpy(pc_dst, s->push_data, s->push_len);
        }

        if (reads_scene_color && s->scene_copy_dirty && s->backbuffer != nullptr) {
            if (!s->self->ensure_live_scene_copy_tex(s->fb_w, s->fb_h, s->self->target_fmt_)) {
                return 0;
            }
            const bool ms = s->self->target_samples_ > 1u;
            const D3D12_RESOURCE_STATES src_st = ms ? D3D12_RESOURCE_STATE_RESOLVE_SOURCE : D3D12_RESOURCE_STATE_COPY_SOURCE;
            const D3D12_RESOURCE_STATES dst_st = ms ? D3D12_RESOURCE_STATE_RESOLVE_DEST : D3D12_RESOURCE_STATE_COPY_DEST;
            D3D12_RESOURCE_BARRIER pre[2]{};
            pre[0].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
            pre[0].Transition = {s->backbuffer, D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                                 D3D12_RESOURCE_STATE_RENDER_TARGET, src_st};
            pre[1].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
            pre[1].Transition = {s->self->live_scene_copy_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                                 D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE, dst_st};
            s->cl->ResourceBarrier(2, pre);

            if (ms) {
                s->cl->ResolveSubresource(s->self->live_scene_copy_tex_.Get(), 0, s->backbuffer, 0, s->self->target_fmt_);
            } else {
                s->cl->CopyResource(s->self->live_scene_copy_tex_.Get(), s->backbuffer);
            }

            D3D12_RESOURCE_BARRIER post[2]{};
            post[0].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
            post[0].Transition = {s->backbuffer, D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                                  src_st, D3D12_RESOURCE_STATE_RENDER_TARGET};
            post[1].Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
            post[1].Transition = {s->self->live_scene_copy_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                                  dst_st, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE};
            s->cl->ResourceBarrier(2, post);
            s->scene_copy_dirty = false;
        }

        if (s->rtv.ptr != 0u) {
            s->cl->OMSetRenderTargets(1, &s->rtv, FALSE, nullptr);
        }
        D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(s->fb_w), static_cast<float>(s->fb_h), 0.0f, 1.0f};
        D3D12_RECT sc{0, 0, static_cast<LONG>(s->fb_w), static_cast<LONG>(s->fb_h)};
        s->cl->RSSetViewports(1, &vp);
        s->cl->RSSetScissorRects(1, &sc);

        ID3D12DescriptorHeap *heaps[] = {s->self->srv_heap_.Get(), s->self->sampler_heap_.Get()};
        s->cl->SetDescriptorHeaps(2, heaps);
        s->cl->SetGraphicsRootSignature(s->self->post_pass_root_sig_.Get());
        s->cl->SetPipelineState(pso);

        s->cl->SetGraphicsRootConstantBufferView(0, s->self->live_post_frame_ubo_ring_[s->slot]->GetGPUVirtualAddress());
        s->cl->SetGraphicsRootConstantBufferView(1, s->self->live_post_pc_ring_[s->slot]->GetGPUVirtualAddress() + pc_off);
        for (UINT k = 0; k < 4u; ++k) {
            uint64_t uh = s->bound_ubos[3u + k];
            D3D12_GPU_VIRTUAL_ADDRESS va = (uh != 0u)
                ? s->self->resolve_ringed_ubo_gpu_va(uh, s->slot)
                : s->self->dummy_ubo_->GetGPUVirtualAddress();
            s->cl->SetGraphicsRootConstantBufferView(2u + k, va);
        }
        for (UINT k = 0; k < 6u; ++k) {
            uint64_t th = s->bound_tex[1u + k];
            int srv_slot = 4; /* white_tex_ safe default */
            if (th == MRHI_HANDLE_SCENE_COLOR) {
                srv_slot = s->self->live_scene_copy_tex_ ? 14 : 4;
            } else if (th == MRHI_HANDLE_MAIN_DEPTH || th == MRHI_HANDLE_OPAQUE_DEPTH_COPY) {
                srv_slot = 15;
            } else if (th != 0u) {
                srv_slot = s->self->find_srv_slot_for_texture_handle(th);
                if (srv_slot < 0 || srv_slot >= 128) srv_slot = 4;
            }
            D3D12_GPU_DESCRIPTOR_HANDLE sg = s->self->srv_heap_->GetGPUDescriptorHandleForHeapStart();
            sg.ptr += static_cast<UINT64>(srv_slot) * s->self->srv_desc_size_;
            s->cl->SetGraphicsRootDescriptorTable(6u + k, sg);

            uint32_t smp_slot = sampler_slot_for_handle(s->bound_samp[1u + k]);
            D3D12_GPU_DESCRIPTOR_HANDLE smg = s->self->sampler_heap_->GetGPUDescriptorHandleForHeapStart();
            smg.ptr += static_cast<UINT64>(smp_slot) * s->self->sampler_desc_size_;
            s->cl->SetGraphicsRootDescriptorTable(12u + k, smg);
        }

        s->cl->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
        s->cl->DrawInstanced(vtx_cnt, inst_cnt, first_v, first_inst);
        s->scene_copy_dirty = true;
        ++s->draws;
        return 0;
    };

    int32_t rc = marrow_mrhi_replay_stream(stream, stream_len, &cb);
    return (rc < 0) ? rc : st.draws;
}

bool D3D12MrhiReplayer::render_mrhi_post_stream_offscreen_and_capture(
    const FrameUbo256 &frame_ubo_revz,
    const float *revz_depth_top_down_opt,
    const uint8_t *post_stream,
    size_t post_stream_len,
    const float clear_rgba[4],
    std::vector<uint8_t> &out_rgba,
    std::vector<uint8_t> &out_png,
    int32_t &out_draw_calls,
    std::string &err_out
) {
    out_draw_calls = 0;
    if (!initialized_ || !offscreen_rtv_tex_ || post_stream == nullptr) {
        err_out = "D3D12MrhiReplayer post stream offscreen targets not initialized";
        return false;
    }

    Microsoft::WRL::ComPtr<ID3D12Resource> depth_tex, depth_up, readback_buf;
    D3D12_HEAP_PROPERTIES def_heap{};
    def_heap.Type = D3D12_HEAP_TYPE_DEFAULT;
    D3D12_HEAP_PROPERTIES up_heap{};
    up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
    const uint32_t depth_pitch = align_up(width_ * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);

    if (revz_depth_top_down_opt != nullptr) {
        D3D12_RESOURCE_DESC dd{};
        dd.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
        dd.Width = width_;
        dd.Height = height_;
        dd.DepthOrArraySize = 1;
        dd.MipLevels = 1;
        dd.Format = DXGI_FORMAT_R32_FLOAT;
        dd.SampleDesc.Count = 1;
        if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &dd,
                                                    D3D12_RESOURCE_STATE_COPY_DEST,
                                                    nullptr, IID_PPV_ARGS(&depth_tex)))) {
            err_out = "CreateCommittedResource(post offscreen depth) failed";
            return false;
        }
        D3D12_RESOURCE_DESC ubd{};
        ubd.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
        ubd.Width = static_cast<uint64_t>(depth_pitch) * height_;
        ubd.Height = 1; ubd.DepthOrArraySize = 1; ubd.MipLevels = 1; ubd.SampleDesc.Count = 1;
        ubd.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
        if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &ubd,
                                                    D3D12_RESOURCE_STATE_GENERIC_READ,
                                                    nullptr, IID_PPV_ARGS(&depth_up)))) {
            err_out = "CreateCommittedResource(post depth upload) failed";
            return false;
        }
        uint8_t *dm = nullptr;
        depth_up->Map(0, nullptr, reinterpret_cast<void **>(&dm));
        for (uint32_t y = 0; y < height_; ++y) {
            std::memcpy(dm + static_cast<size_t>(y) * depth_pitch,
                        revz_depth_top_down_opt + static_cast<size_t>(y) * width_,
                        static_cast<size_t>(width_) * sizeof(float));
        }
        depth_up->Unmap(0, nullptr);
    }

    const uint32_t row_pitch = align_up(width_ * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    const uint64_t rb_bytes = static_cast<uint64_t>(row_pitch) * height_;
    D3D12_HEAP_PROPERTIES rb_heap{};
    rb_heap.Type = D3D12_HEAP_TYPE_READBACK;
    D3D12_RESOURCE_DESC rb_desc{};
    rb_desc.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    rb_desc.Width = rb_bytes;
    rb_desc.Height = 1; rb_desc.DepthOrArraySize = 1; rb_desc.MipLevels = 1; rb_desc.SampleDesc.Count = 1;
    rb_desc.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;
    if (FAILED(device_->CreateCommittedResource(&rb_heap, D3D12_HEAP_FLAG_NONE, &rb_desc,
                                                D3D12_RESOURCE_STATE_COPY_DEST,
                                                nullptr, IID_PPV_ARGS(&readback_buf)))) {
        err_out = "CreateCommittedResource(post readback) failed";
        return false;
    }

    cmd_alloc_->Reset();
    cmd_list_->Reset(cmd_alloc_.Get(), nullptr);

    begin_live_ui_frame();
    sync_dirty_textures_to_cmd_list(cmd_list_.Get());

    if (depth_tex && depth_up) {
        D3D12_TEXTURE_COPY_LOCATION cs{};
        cs.pResource = depth_up.Get();
        cs.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
        cs.PlacedFootprint.Footprint = {DXGI_FORMAT_R32_FLOAT, width_, height_, 1, depth_pitch};
        D3D12_TEXTURE_COPY_LOCATION cd{depth_tex.Get(), D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX, {}};
        cmd_list_->CopyTextureRegion(&cd, 0, 0, 0, &cs, nullptr);
        D3D12_RESOURCE_BARRIER db{};
        db.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
        db.Transition = {depth_tex.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                         D3D12_RESOURCE_STATE_COPY_DEST, D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE};
        cmd_list_->ResourceBarrier(1, &db);
    }

    D3D12_CPU_DESCRIPTOR_HANDLE rtv = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    cmd_list_->OMSetRenderTargets(1, &rtv, FALSE, nullptr);
    cmd_list_->ClearRenderTargetView(rtv, clear_rgba, 0, nullptr);

    int32_t rc = replay_mrhi_post_stream_into_bound_target(
        cmd_list_.Get(), offscreen_rtv_tex_.Get(), rtv,
        depth_tex ? depth_tex.Get() : nullptr,
        frame_ubo_revz, post_stream, post_stream_len, width_, height_
    );
    if (rc < 0) {
        cmd_list_->Close();
        err_out = "replay_mrhi_post_stream_into_bound_target failed";
        return false;
    }
    out_draw_calls = rc;

    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition = {offscreen_rtv_tex_.Get(), D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES,
                     D3D12_RESOURCE_STATE_RENDER_TARGET, D3D12_RESOURCE_STATE_COPY_SOURCE};
    cmd_list_->ResourceBarrier(1, &b0);

    D3D12_TEXTURE_COPY_LOCATION src_loc{offscreen_rtv_tex_.Get(), D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX, {}};
    D3D12_TEXTURE_COPY_LOCATION dst_loc{};
    dst_loc.pResource = readback_buf.Get();
    dst_loc.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    dst_loc.PlacedFootprint.Footprint = {rtv_format_, width_, height_, 1, row_pitch};
    cmd_list_->CopyTextureRegion(&dst_loc, 0, 0, 0, &src_loc, nullptr);

    D3D12_RESOURCE_BARRIER b1 = b0;
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_RENDER_TARGET;
    cmd_list_->ResourceBarrier(1, &b1);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    queue_->ExecuteCommandLists(1, lists);
    if (!wait_for_gpu()) {
        err_out = "wait_for_gpu failed during post stream readback";
        return false;
    }

    const uint8_t *mapped = nullptr;
    D3D12_RANGE rr{0, static_cast<SIZE_T>(rb_bytes)};
    if (FAILED(readback_buf->Map(0, &rr, reinterpret_cast<void **>(const_cast<uint8_t **>(&mapped))))) {
        err_out = "post stream readback map failed";
        return false;
    }
    const bool is_bgra = (rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM || rtv_format_ == DXGI_FORMAT_B8G8R8A8_UNORM_SRGB);
    out_rgba.resize(static_cast<size_t>(width_) * height_ * 4u);
    for (uint32_t y = 0; y < height_; ++y) {
        const uint8_t *srow = mapped + static_cast<size_t>(y) * row_pitch;
        uint8_t *drow = out_rgba.data() + static_cast<size_t>(y) * width_ * 4u;
        if (!is_bgra) {
            std::memcpy(drow, srow, static_cast<size_t>(width_) * 4u);
        } else {
            for (uint32_t x = 0; x < width_; ++x) {
                drow[x * 4u + 0u] = srow[x * 4u + 2u];
                drow[x * 4u + 1u] = srow[x * 4u + 1u];
                drow[x * 4u + 2u] = srow[x * 4u + 0u];
                drow[x * 4u + 3u] = srow[x * 4u + 3u];
            }
        }
    }
    D3D12_RANGE wn{0, 0};
    readback_buf->Unmap(0, &wn);
    out_png = encode_png_rgba8(width_, height_, out_rgba.data());
    return !out_png.empty();
}

bool D3D12MrhiReplayer::normalize_depth_pass_offscreen(
    uint32_t w, uint32_t h, const float *src_depth_top_down,
    bool src_is_forward_z, std::vector<float> &out_normalized_depth,
    std::string &err_out
) {
    if (!initialized_ || src_depth_top_down == nullptr || w == 0u || h == 0u) {
        err_out = "Invalid depth normalization parameters";
        return false;
    }

    D3D12_HEAP_PROPERTIES def_heap{};
    def_heap.Type = D3D12_HEAP_TYPE_DEFAULT;
    D3D12_HEAP_PROPERTIES up_heap{};
    up_heap.Type = D3D12_HEAP_TYPE_UPLOAD;
    D3D12_HEAP_PROPERTIES rb_heap{};
    rb_heap.Type = D3D12_HEAP_TYPE_READBACK;

    D3D12_RESOURCE_DESC td{};
    td.Dimension = D3D12_RESOURCE_DIMENSION_TEXTURE2D;
    td.Width = w;
    td.Height = h;
    td.DepthOrArraySize = 1;
    td.MipLevels = 1;
    td.Format = DXGI_FORMAT_R32_FLOAT;
    td.SampleDesc.Count = 1;

    Microsoft::WRL::ComPtr<ID3D12Resource> src_tex, dst_tex, up_buf, rb_buf;
    if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &td,
                                                D3D12_RESOURCE_STATE_COPY_DEST,
                                                nullptr, IID_PPV_ARGS(&src_tex)))) {
        err_out = "CreateCommittedResource(src_depth) failed";
        return false;
    }
    td.Flags = D3D12_RESOURCE_FLAG_ALLOW_RENDER_TARGET;
    if (FAILED(device_->CreateCommittedResource(&def_heap, D3D12_HEAP_FLAG_NONE, &td,
                                                D3D12_RESOURCE_STATE_RENDER_TARGET,
                                                nullptr, IID_PPV_ARGS(&dst_tex)))) {
        err_out = "CreateCommittedResource(dst_depth) failed";
        return false;
    }

    const uint32_t row_pitch = align_up(w * 4u, D3D12_TEXTURE_DATA_PITCH_ALIGNMENT);
    const uint64_t buf_bytes = static_cast<uint64_t>(row_pitch) * h;

    D3D12_RESOURCE_DESC bd{};
    bd.Dimension = D3D12_RESOURCE_DIMENSION_BUFFER;
    bd.Width = buf_bytes;
    bd.Height = 1;
    bd.DepthOrArraySize = 1;
    bd.MipLevels = 1;
    bd.SampleDesc.Count = 1;
    bd.Layout = D3D12_TEXTURE_LAYOUT_ROW_MAJOR;

    if (FAILED(device_->CreateCommittedResource(&up_heap, D3D12_HEAP_FLAG_NONE, &bd,
                                                D3D12_RESOURCE_STATE_GENERIC_READ,
                                                nullptr, IID_PPV_ARGS(&up_buf))) ||
        FAILED(device_->CreateCommittedResource(&rb_heap, D3D12_HEAP_FLAG_NONE, &bd,
                                                D3D12_RESOURCE_STATE_COPY_DEST,
                                                nullptr, IID_PPV_ARGS(&rb_buf)))) {
        err_out = "CreateCommittedResource(depth upload/readback) failed";
        return false;
    }

    uint8_t *mapped = nullptr;
    up_buf->Map(0, nullptr, reinterpret_cast<void **>(&mapped));
    for (uint32_t y = 0; y < h; ++y) {
        std::memcpy(mapped + static_cast<size_t>(y) * row_pitch,
                    src_depth_top_down + static_cast<size_t>(y) * w,
                    static_cast<size_t>(w) * sizeof(float));
    }
    up_buf->Unmap(0, nullptr);

    /* Bind src_tex to SRV slot 8 and dst_tex to RTV slot 1 */
    D3D12_SHADER_RESOURCE_VIEW_DESC sv{};
    sv.Format = DXGI_FORMAT_R32_FLOAT;
    sv.ViewDimension = D3D12_SRV_DIMENSION_TEXTURE2D;
    sv.Shader4ComponentMapping = D3D12_DEFAULT_SHADER_4_COMPONENT_MAPPING;
    sv.Texture2D.MipLevels = 1;
    D3D12_CPU_DESCRIPTOR_HANDLE srv_cpu = srv_heap_->GetCPUDescriptorHandleForHeapStart();
    srv_cpu.ptr += static_cast<SIZE_T>(8) * srv_desc_size_;
    device_->CreateShaderResourceView(src_tex.Get(), &sv, srv_cpu);

    D3D12_GPU_DESCRIPTOR_HANDLE srv_gpu = srv_heap_->GetGPUDescriptorHandleForHeapStart();
    srv_gpu.ptr += static_cast<UINT64>(8) * srv_desc_size_;

    D3D12_CPU_DESCRIPTOR_HANDLE rtv_cpu = rtv_heap_->GetCPUDescriptorHandleForHeapStart();
    rtv_cpu.ptr += static_cast<SIZE_T>(1) * rtv_desc_size_;
    device_->CreateRenderTargetView(dst_tex.Get(), nullptr, rtv_cpu);

    cmd_alloc_->Reset();
    cmd_list_->Reset(cmd_alloc_.Get(), depth_norm_pso_.Get());

    D3D12_TEXTURE_COPY_LOCATION copy_src{};
    copy_src.pResource = up_buf.Get();
    copy_src.Type = D3D12_TEXTURE_COPY_TYPE_PLACED_FOOTPRINT;
    copy_src.PlacedFootprint.Footprint.Format = DXGI_FORMAT_R32_FLOAT;
    copy_src.PlacedFootprint.Footprint.Width = w;
    copy_src.PlacedFootprint.Footprint.Height = h;
    copy_src.PlacedFootprint.Footprint.Depth = 1;
    copy_src.PlacedFootprint.Footprint.RowPitch = row_pitch;

    D3D12_TEXTURE_COPY_LOCATION copy_dst{};
    copy_dst.pResource = src_tex.Get();
    copy_dst.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;
    cmd_list_->CopyTextureRegion(&copy_dst, 0, 0, 0, &copy_src, nullptr);

    D3D12_RESOURCE_BARRIER b0{};
    b0.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b0.Transition.pResource = src_tex.Get();
    b0.Transition.StateBefore = D3D12_RESOURCE_STATE_COPY_DEST;
    b0.Transition.StateAfter = D3D12_RESOURCE_STATE_PIXEL_SHADER_RESOURCE;
    b0.Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
    cmd_list_->ResourceBarrier(1, &b0);

    ID3D12DescriptorHeap *heaps[] = {srv_heap_.Get(), sampler_heap_.Get()};
    cmd_list_->SetDescriptorHeaps(2, heaps);
    cmd_list_->SetGraphicsRootSignature(depth_norm_root_sig_.Get());
    float pc[4] = {src_is_forward_z ? 1.0f : 0.0f, 0.0f, 0.0f, 0.0f};
    cmd_list_->SetGraphicsRoot32BitConstants(0, 4, pc, 0);
    cmd_list_->SetGraphicsRootDescriptorTable(1, srv_gpu);
    cmd_list_->SetGraphicsRootDescriptorTable(2, sampler_heap_->GetGPUDescriptorHandleForHeapStart());

    D3D12_VIEWPORT vp{0.0f, 0.0f, static_cast<float>(w), static_cast<float>(h), 0.0f, 1.0f};
    D3D12_RECT sc{0, 0, static_cast<LONG>(w), static_cast<LONG>(h)};
    cmd_list_->RSSetViewports(1, &vp);
    cmd_list_->RSSetScissorRects(1, &sc);
    cmd_list_->OMSetRenderTargets(1, &rtv_cpu, FALSE, nullptr);
    cmd_list_->IASetPrimitiveTopology(D3D_PRIMITIVE_TOPOLOGY_TRIANGLELIST);
    cmd_list_->DrawInstanced(3u, 1u, 0u, 0u);

    D3D12_RESOURCE_BARRIER b1{};
    b1.Type = D3D12_RESOURCE_BARRIER_TYPE_TRANSITION;
    b1.Transition.pResource = dst_tex.Get();
    b1.Transition.StateBefore = D3D12_RESOURCE_STATE_RENDER_TARGET;
    b1.Transition.StateAfter = D3D12_RESOURCE_STATE_COPY_SOURCE;
    b1.Transition.Subresource = D3D12_RESOURCE_BARRIER_ALL_SUBRESOURCES;
    cmd_list_->ResourceBarrier(1, &b1);

    D3D12_TEXTURE_COPY_LOCATION rb_src{};
    rb_src.pResource = dst_tex.Get();
    rb_src.Type = D3D12_TEXTURE_COPY_TYPE_SUBRESOURCE_INDEX;
    D3D12_TEXTURE_COPY_LOCATION rb_dst = copy_src;
    rb_dst.pResource = rb_buf.Get();
    cmd_list_->CopyTextureRegion(&rb_dst, 0, 0, 0, &rb_src, nullptr);

    cmd_list_->Close();
    ID3D12CommandList *lists[] = {cmd_list_.Get()};
    queue_->ExecuteCommandLists(1, lists);
    if (!wait_for_gpu()) {
        err_out = "wait_for_gpu failed during depth normalization";
        return false;
    }

    const uint8_t *rb_ptr = nullptr;
    D3D12_RANGE rr{0, static_cast<SIZE_T>(buf_bytes)};
    rb_buf->Map(0, &rr, reinterpret_cast<void **>(const_cast<uint8_t **>(&rb_ptr)));
    out_normalized_depth.resize(static_cast<size_t>(w) * h);
    for (uint32_t y = 0; y < h; ++y) {
        std::memcpy(out_normalized_depth.data() + static_cast<size_t>(y) * w,
                    rb_ptr + static_cast<size_t>(y) * row_pitch,
                    static_cast<size_t>(w) * sizeof(float));
    }
    D3D12_RANGE wn{0, 0};
    rb_buf->Unmap(0, &wn);
    return true;
}

uint64_t D3D12MrhiReplayer::validation_error_count() const noexcept {
    if (!device_ || !debug_layer_active_) return 0u;
    Microsoft::WRL::ComPtr<ID3D12InfoQueue> iq;
    if (FAILED(device_.As(&iq)) || !iq) return 0u;
    uint64_t errors = 0u;
    const uint64_t total = iq->GetNumStoredMessagesAllowedByRetrievalFilter();
    for (uint64_t i = 0; i < total; ++i) {
        SIZE_T len = 0;
        if (FAILED(iq->GetMessage(i, nullptr, &len)) || len == 0) continue;
        std::vector<uint8_t> mem(len);
        auto *msg = reinterpret_cast<D3D12_MESSAGE *>(mem.data());
        if (SUCCEEDED(iq->GetMessage(i, msg, &len))) {
            if (msg->Severity == D3D12_MESSAGE_SEVERITY_CORRUPTION ||
                msg->Severity == D3D12_MESSAGE_SEVERITY_ERROR) {
                ++errors;
            }
        }
    }
    return errors;
}

#endif /* _WIN32 */

} /* namespace marrow::bedrock */
