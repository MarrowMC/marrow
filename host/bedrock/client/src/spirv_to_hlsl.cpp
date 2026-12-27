#include "marrow/bedrock/spirv_to_hlsl.hpp"

#include <algorithm>
#include <cmath>
#include <cstdio>
#include <cstring>
#include <iomanip>
#include <set>
#include <sstream>
#include <unordered_map>
#include <unordered_set>
#include <vector>

namespace marrow::bedrock {

namespace {

constexpr uint32_t kSpvMagic = 0x07230203u;

/* SPIR-V opcodes used by GLSL 450 post-pass shaders. */
enum SpvOp : uint16_t {
    OpNop                   = 0,
    OpUndef                 = 1,
    OpExtInstImport         = 11,
    OpExtInst               = 12,
    OpEntryPoint            = 15,
    OpTypeVoid              = 19,
    OpTypeBool              = 20,
    OpTypeInt               = 21,
    OpTypeFloat             = 22,
    OpTypeVector            = 23,
    OpTypeMatrix            = 24,
    OpTypeImage             = 25,
    OpTypeSampler           = 26,
    OpTypeSampledImage      = 27,
    OpTypeArray             = 28,
    OpTypeStruct            = 30,
    OpTypePointer           = 32,
    OpTypeFunction          = 33,
    OpConstantTrue          = 41,
    OpConstantFalse         = 42,
    OpConstant              = 43,
    OpConstantComposite     = 44,
    OpFunction              = 54,
    OpFunctionEnd           = 56,
    OpVariable              = 59,
    OpLoad                  = 61,
    OpStore                 = 62,
    OpAccessChain           = 65,
    OpDecorate              = 71,
    OpMemberDecorate        = 72,
    OpVectorShuffle         = 79,
    OpCompositeConstruct    = 80,
    OpCompositeExtract      = 81,
    OpCompositeInsert       = 82,
    OpCopyObject            = 83,
    OpSampledImage          = 86,
    OpImageSampleImplicitLod = 87,
    OpImageSampleExplicitLod = 88,
    OpImageFetch            = 95,
    OpImage                 = 100,
    OpImageQuerySizeLod     = 103,
    OpImageQuerySize        = 104,
    OpConvertFToU           = 109,
    OpConvertFToS           = 110,
    OpConvertSToF           = 111,
    OpConvertUToF           = 112,
    OpBitcast               = 124,
    OpSNegate               = 126,
    OpFNegate               = 127,
    OpIAdd                  = 128,
    OpFAdd                  = 129,
    OpISub                  = 130,
    OpFSub                  = 131,
    OpIMul                  = 132,
    OpFMul                  = 133,
    OpUDiv                  = 134,
    OpSDiv                  = 135,
    OpFDiv                  = 136,
    OpUMod                  = 137,
    OpSRem                  = 138,
    OpSMod                  = 139,
    OpFRem                  = 140,
    OpFMod                  = 141,
    OpVectorTimesScalar     = 142,
    OpMatrixTimesScalar     = 143,
    OpVectorTimesMatrix     = 144,
    OpMatrixTimesVector     = 145,
    OpMatrixTimesMatrix     = 146,
    OpDot                   = 148,
    OpAny                   = 154,
    OpAll                   = 155,
    OpLogicalEqual          = 164,
    OpLogicalNotEqual       = 165,
    OpLogicalOr             = 166,
    OpLogicalAnd            = 167,
    OpLogicalNot            = 168,
    OpSelect                = 169,
    OpIEqual                = 170,
    OpINotEqual             = 171,
    OpUGreaterThan          = 172,
    OpSGreaterThan          = 173,
    OpUGreaterThanEqual     = 174,
    OpSGreaterThanEqual     = 175,
    OpULessThan             = 176,
    OpSLessThan             = 177,
    OpULessThanEqual        = 178,
    OpSLessThanEqual        = 179,
    OpFOrdEqual             = 180,
    OpFUnordEqual           = 181,
    OpFOrdNotEqual          = 182,
    OpFUnordNotEqual        = 183,
    OpFOrdLessThan          = 184,
    OpFOrdGreaterThan       = 186,
    OpFOrdLessThanEqual     = 188,
    OpFOrdGreaterThanEqual  = 190,
    OpShiftRightLogical     = 194,
    OpShiftRightArithmetic  = 195,
    OpShiftLeftLogical      = 196,
    OpBitwiseOr             = 197,
    OpBitwiseXor            = 198,
    OpBitwiseAnd            = 199,
    OpNot                   = 200,
    OpDPdx                  = 207,
    OpDPdy                  = 208,
    OpFwidth                = 209,
    OpPhi                   = 245,
    OpLoopMerge             = 246,
    OpSelectionMerge        = 247,
    OpLabel                 = 248,
    OpBranch                = 249,
    OpBranchConditional     = 250,
    OpSwitch                = 251,
    OpKill                  = 252,
    OpReturn                = 253,
    OpUnreachable           = 255,
};

enum SpvStorageClass : uint32_t {
    ScUniformConstant = 0,
    ScInput           = 1,
    ScUniform         = 2,
    ScOutput          = 3,
    ScPrivate         = 6,
    ScFunction        = 7,
    ScPushConstant    = 9,
};

enum SpvDecoration : uint32_t {
    DecBlock       = 2,
    DecRowMajor    = 4,
    DecColMajor    = 5,
    DecArrayStride = 6,
    DecBuiltIn     = 11,
    DecLocation    = 30,
    DecBinding     = 33,
    DecDescSet     = 34,
    DecOffset      = 35,
};

enum GlslStd450 : uint32_t {
    GlslRound       = 1,
    GlslRoundEven   = 2,
    GlslTrunc       = 3,
    GlslFAbs        = 4,
    GlslSAbs        = 5,
    GlslFSign       = 6,
    GlslSSign       = 7,
    GlslFloor       = 8,
    GlslCeil        = 9,
    GlslFract       = 10,
    GlslRadians     = 11,
    GlslDegrees     = 12,
    GlslSin         = 13,
    GlslCos         = 14,
    GlslTan         = 15,
    GlslAsin        = 16,
    GlslAcos        = 17,
    GlslAtan        = 18,
    GlslAtan2       = 25,
    GlslPow         = 26,
    GlslExp         = 27,
    GlslLog         = 28,
    GlslExp2        = 29,
    GlslLog2        = 30,
    GlslSqrt        = 31,
    GlslInverseSqrt = 32,
    GlslDeterminant = 33,
    GlslMatrixInverse = 34,
    GlslFMin        = 37,
    GlslUMin        = 38,
    GlslSMin        = 39,
    GlslFMax        = 40,
    GlslUMax        = 41,
    GlslSMax        = 42,
    GlslFClamp      = 43,
    GlslUClamp      = 44,
    GlslSClamp      = 45,
    GlslFMix        = 46,
    GlslStep        = 48,
    GlslSmoothStep  = 49,
    GlslFma         = 50,
    GlslUnpackUnorm4x8 = 64,
    GlslLength      = 66,
    GlslDistance    = 67,
    GlslCross       = 68,
    GlslNormalize   = 69,
    GlslReflect     = 71,
    GlslRefract     = 72,
    GlslMix         = 46,
};

struct SpvInst {
    uint16_t op = 0;
    std::vector<uint32_t> words; /* operands starting at word 1 (excludes opcode/wordcount) */
};

struct SpvType {
    enum class Kind : uint8_t {
        Unknown, Void, Bool, Int, Float, Vector, Matrix, Image, Sampler, SampledImage, Array, Struct, Pointer, Function
    };
    Kind kind = Kind::Unknown;
    uint32_t width = 0;
    bool is_signed = false;
    uint32_t elem_type = 0;
    uint32_t count = 0;       /* vector len, matrix cols, or array len constant ID */
    uint32_t storage_class = 0;
    std::vector<uint32_t> members;
};

struct SpvConst {
    uint32_t type_id = 0;
    bool is_bool = false;
    bool bool_val = false;
    bool is_scalar = false;
    uint32_t raw_u32 = 0;
    std::vector<uint32_t> composite_ids;
};

struct SpvDecor {
    int32_t location = -1;
    int32_t binding = -1;
    int32_t desc_set = -1;
    int32_t builtin = -1;
    bool is_block = false;
    uint32_t array_stride = 0;
};

struct SpvMemberDecor {
    int32_t offset = -1;
    bool row_major = false;
};

struct SpvVar {
    uint32_t id = 0;
    uint32_t ptr_type = 0;
    uint32_t storage_class = 0;
};

struct SpvBlock {
    uint32_t id = 0;
    std::vector<SpvInst> phis;
    std::vector<SpvInst> insts;
    uint32_t loop_merge = 0;
    uint32_t loop_continue = 0;
    uint32_t sel_merge = 0;
    SpvInst term{};
};

std::string fmt_float(float f) {
    if (!std::isfinite(f)) return "0.0";
    char buf[64]{};
    std::snprintf(buf, sizeof(buf), "%.9g", static_cast<double>(f));
    std::string s(buf);
    if (s.find('.') == std::string::npos && s.find('e') == std::string::npos && s.find('E') == std::string::npos) {
        s += ".0";
    }
    return s;
}

class SpvCompiler {
public:
    SpirvToHlslResult compile(const uint8_t *bytes, size_t len, uint8_t binding_layout) {
        SpirvToHlslResult res{};
        binding_layout_ = binding_layout;
        if (bytes == nullptr || len < 20u || (len & 3u) != 0u) {
            res.error = "Invalid SPIR-V buffer size";
            return res;
        }
        const size_t nwords = len / 4u;
        std::vector<uint32_t> words(nwords);
        std::memcpy(words.data(), bytes, len);
        if (words[0] != kSpvMagic) {
            res.error = "Invalid SPIR-V magic header";
            return res;
        }
        bound_ = words[3];
        if (bound_ == 0u || bound_ > 65536u) {
            res.error = "SPIR-V id bound out of range";
            return res;
        }

        /* 1. Decode instructions. */
        size_t i = 5u;
        bool in_func = false;
        uint32_t cur_func_id = 0;
        SpvBlock *cur_blk = nullptr;
        uint32_t entry_func_id = 0;

        while (i < nwords) {
            uint32_t hdr = words[i];
            uint16_t wc = static_cast<uint16_t>(hdr >> 16u);
            uint16_t op = static_cast<uint16_t>(hdr & 0xFFFFu);
            if (wc == 0u || i + wc > nwords) {
                res.error = "Truncated SPIR-V instruction";
                return res;
            }
            SpvInst inst{};
            inst.op = op;
            if (wc > 1u) {
                inst.words.assign(words.begin() + static_cast<ptrdiff_t>(i + 1u),
                                  words.begin() + static_cast<ptrdiff_t>(i + wc));
            }
            i += wc;

            if (!in_func) {
                switch (op) {
                    case OpExtInstImport:
                        if (inst.words.size() >= 2u) {
                            const char *name = reinterpret_cast<const char *>(&inst.words[1]);
                            if (std::strncmp(name, "GLSL.std.450", 12) == 0) {
                                glsl_ext_id_ = inst.words[0];
                            }
                        }
                        break;
                    case OpEntryPoint:
                        if (inst.words.size() >= 2u) {
                            entry_func_id = inst.words[1];
                        }
                        break;
                    case OpDecorate:
                        parse_decorate(inst);
                        break;
                    case OpMemberDecorate:
                        parse_member_decorate(inst);
                        break;
                    case OpTypeVoid:
                    case OpTypeBool:
                    case OpTypeInt:
                    case OpTypeFloat:
                    case OpTypeVector:
                    case OpTypeMatrix:
                    case OpTypeImage:
                    case OpTypeSampler:
                    case OpTypeSampledImage:
                    case OpTypeArray:
                    case OpTypeStruct:
                    case OpTypePointer:
                    case OpTypeFunction:
                        parse_type(inst);
                        break;
                    case OpConstantTrue:
                    case OpConstantFalse:
                    case OpConstant:
                    case OpConstantComposite:
                        parse_const(inst);
                        break;
                    case OpVariable:
                        if (inst.words.size() >= 3u) {
                            SpvVar v{inst.words[1], inst.words[0], inst.words[2]};
                            global_vars_[v.id] = v;
                            global_var_order_.push_back(v.id);
                        }
                        break;
                    case OpFunction:
                        if (inst.words.size() >= 2u) {
                            in_func = true;
                            cur_func_id = inst.words[1];
                            if (entry_func_id == 0u) entry_func_id = cur_func_id;
                        }
                        break;
                    default:
                        break;
                }
            } else {
                if (op == OpFunctionEnd) {
                    in_func = false;
                    cur_blk = nullptr;
                    continue;
                }
                if (cur_func_id != entry_func_id) {
                    continue;
                }
                if (op == OpLabel) {
                    uint32_t bid = inst.words[0];
                    blocks_[bid] = SpvBlock{};
                    blocks_[bid].id = bid;
                    block_order_.push_back(bid);
                    cur_blk = &blocks_[bid];
                    continue;
                }
                if (cur_blk == nullptr) continue;
                if (op == OpVariable) {
                    if (inst.words.size() >= 3u) {
                        SpvVar v{inst.words[1], inst.words[0], inst.words[2]};
                        func_vars_.push_back(v);
                        local_var_map_[v.id] = v;
                    }
                    continue;
                }
                if (op == OpPhi) {
                    cur_blk->phis.push_back(std::move(inst));
                    continue;
                }
                if (op == OpLoopMerge) {
                    cur_blk->loop_merge = inst.words[0];
                    cur_blk->loop_continue = inst.words[1];
                    continue;
                }
                if (op == OpSelectionMerge) {
                    cur_blk->sel_merge = inst.words[0];
                    continue;
                }
                if (op == OpBranch || op == OpBranchConditional || op == OpSwitch ||
                    op == OpKill || op == OpReturn || op == OpUnreachable) {
                    cur_blk->term = std::move(inst);
                    continue;
                }
                cur_blk->insts.push_back(std::move(inst));
            }
        }

        if (block_order_.empty()) {
            res.error = "SPIR-V entry point has no basic blocks";
            return res;
        }

        /* 2. Analyze global bindings, types, and SSA declarations. */
        analyze_globals(res);
        if (!error_.empty()) {
            res.error = error_;
            return res;
        }

        /* 3. Pre-pass: track pointer/image SSA aliases & collect all value SSA IDs to pre-declare. */
        collect_ssa_decls();
        if (!error_.empty()) {
            res.error = error_;
            return res;
        }

        /* 4. Emit HLSL header, helpers, cbuffers, textures/samplers, and PSMain body. */
        std::ostringstream out;
        emit_header(out);
        emit_globals(out);

        out << "struct PSIn {\n"
            << "    float4 sv_pos : SV_Position;\n"
            << "    float2 vUv    : TEXCOORD0;\n"
            << "    nointerpolation float2 vpSize : TEXCOORD1;\n"
            << "};\n\n";

        out << "float4 PSMain(PSIn _in) : SV_Target0 {\n";
        out << "    float4 _out_color = float4(0.0, 0.0, 0.0, 0.0);\n";

        /* Emit local function-scope arrays/variables. */
        for (const auto &fv : func_vars_) {
            uint32_t pointee = deref_type(fv.ptr_type);
            out << "    " << decl_var(pointee, "loc_" + std::to_string(fv.id)) << ";\n";
        }
        /* Pre-declare all non-pointer, non-image SSA variables (zero-initialized). */
        for (uint32_t sid : ssa_decl_order_) {
            uint32_t tid = ssa_types_[sid];
            out << "    " << decl_var(tid, "v_" + std::to_string(sid)) << ";\n";
        }

        /* Emit structured CFG starting at entry block. */
        emitted_blocks_.clear();
        emit_region(out, block_order_[0], 0u, 0u, 0u, 1);

        out << "    return _out_color;\n";
        out << "}\n";

        if (!error_.empty()) {
            res.error = error_;
            return res;
        }

        res.ok = true;
        res.hlsl = out.str();
        return res;
    }

private:
    bool is_rt_flipped_binding(int32_t binding) const noexcept {
        if (binding == 1 || binding == 2) return true;
        if (binding >= 3 && binding <= 6) {
            uint32_t shift = static_cast<uint32_t>((binding - 3) * 2);
            uint32_t kind = (binding_layout_ >> shift) & 3u;
            return kind == 3u; /* OPAQUE_DEPTH */
        }
        return false;
    }

    void parse_decorate(const SpvInst &inst) {
        if (inst.words.size() < 2u) return;
        uint32_t id = inst.words[0];
        uint32_t dec = inst.words[1];
        auto &d = decors_[id];
        if (dec == DecBlock) d.is_block = true;
        else if (dec == DecLocation && inst.words.size() >= 3u) d.location = static_cast<int32_t>(inst.words[2]);
        else if (dec == DecBinding && inst.words.size() >= 3u) d.binding = static_cast<int32_t>(inst.words[2]);
        else if (dec == DecDescSet && inst.words.size() >= 3u) d.desc_set = static_cast<int32_t>(inst.words[2]);
        else if (dec == DecBuiltIn && inst.words.size() >= 3u) d.builtin = static_cast<int32_t>(inst.words[2]);
        else if (dec == DecArrayStride && inst.words.size() >= 3u) d.array_stride = inst.words[2];
    }

    void parse_member_decorate(const SpvInst &inst) {
        if (inst.words.size() < 3u) return;
        uint64_t key = (static_cast<uint64_t>(inst.words[0]) << 32u) | inst.words[1];
        uint32_t dec = inst.words[2];
        auto &md = member_decors_[key];
        if (dec == DecOffset && inst.words.size() >= 4u) md.offset = static_cast<int32_t>(inst.words[3]);
        else if (dec == DecRowMajor) md.row_major = true;
    }

    void parse_type(const SpvInst &inst) {
        if (inst.words.empty()) return;
        uint32_t id = inst.words[0];
        SpvType t{};
        switch (inst.op) {
            case OpTypeVoid: t.kind = SpvType::Kind::Void; break;
            case OpTypeBool: t.kind = SpvType::Kind::Bool; break;
            case OpTypeInt:
                t.kind = SpvType::Kind::Int;
                t.width = inst.words.size() >= 2u ? inst.words[1] : 32u;
                t.is_signed = inst.words.size() >= 3u && inst.words[2] != 0u;
                break;
            case OpTypeFloat:
                t.kind = SpvType::Kind::Float;
                t.width = inst.words.size() >= 2u ? inst.words[1] : 32u;
                break;
            case OpTypeVector:
                t.kind = SpvType::Kind::Vector;
                t.elem_type = inst.words[1];
                t.count = inst.words[2];
                break;
            case OpTypeMatrix:
                t.kind = SpvType::Kind::Matrix;
                t.elem_type = inst.words[1];
                t.count = inst.words[2];
                break;
            case OpTypeImage:
                t.kind = SpvType::Kind::Image;
                t.elem_type = inst.words[1];
                break;
            case OpTypeSampler:
                t.kind = SpvType::Kind::Sampler;
                break;
            case OpTypeSampledImage:
                t.kind = SpvType::Kind::SampledImage;
                t.elem_type = inst.words[1];
                break;
            case OpTypeArray:
                t.kind = SpvType::Kind::Array;
                t.elem_type = inst.words[1];
                t.count = inst.words[2]; /* constant ID */
                break;
            case OpTypeStruct:
                t.kind = SpvType::Kind::Struct;
                for (size_t k = 1u; k < inst.words.size(); ++k) t.members.push_back(inst.words[k]);
                break;
            case OpTypePointer:
                t.kind = SpvType::Kind::Pointer;
                t.storage_class = inst.words[1];
                t.elem_type = inst.words[2];
                break;
            case OpTypeFunction:
                t.kind = SpvType::Kind::Function;
                t.elem_type = inst.words[1];
                break;
            default:
                break;
        }
        types_[id] = std::move(t);
    }

    void parse_const(const SpvInst &inst) {
        if (inst.words.size() < 2u) return;
        uint32_t tid = inst.words[0];
        uint32_t id = inst.words[1];
        SpvConst c{};
        c.type_id = tid;
        if (inst.op == OpConstantTrue) {
            c.is_bool = true; c.bool_val = true; c.is_scalar = true;
        } else if (inst.op == OpConstantFalse) {
            c.is_bool = true; c.bool_val = false; c.is_scalar = true;
        } else if (inst.op == OpConstant && inst.words.size() >= 3u) {
            c.is_scalar = true;
            c.raw_u32 = inst.words[2];
        } else if (inst.op == OpConstantComposite) {
            for (size_t k = 2u; k < inst.words.size(); ++k) c.composite_ids.push_back(inst.words[k]);
        }
        consts_[id] = std::move(c);
    }

    uint32_t deref_type(uint32_t ptr_tid) const {
        auto it = types_.find(ptr_tid);
        if (it != types_.end() && it->second.kind == SpvType::Kind::Pointer) {
            return it->second.elem_type;
        }
        return 0u;
    }

    uint32_t array_len(const SpvType &arr_t) const {
        auto it = consts_.find(arr_t.count);
        if (it != consts_.end() && it->second.is_scalar) return it->second.raw_u32;
        return 1u;
    }

    std::string hlsl_type(uint32_t tid) const {
        auto it = types_.find(tid);
        if (it == types_.end()) return "float";
        const auto &t = it->second;
        switch (t.kind) {
            case SpvType::Kind::Bool:  return "bool";
            case SpvType::Kind::Int:   return t.is_signed ? "int" : "uint";
            case SpvType::Kind::Float: return "float";
            case SpvType::Kind::Vector: {
                std::string base = hlsl_type(t.elem_type);
                return base + std::to_string(t.count);
            }
            case SpvType::Kind::Matrix: {
                auto cit = types_.find(t.elem_type);
                uint32_t rows = (cit != types_.end()) ? cit->second.count : 4u;
                return "float" + std::to_string(rows) + "x" + std::to_string(t.count);
            }
            case SpvType::Kind::Struct:
                return "Struct_" + std::to_string(tid);
            default:
                return "float";
        }
    }

    std::string decl_var(uint32_t tid, const std::string &name) const {
        auto it = types_.find(tid);
        if (it != types_.end() && it->second.kind == SpvType::Kind::Array) {
            uint32_t n = array_len(it->second);
            return hlsl_type(it->second.elem_type) + " " + name + "[" + std::to_string(n) + "]";
        }
        std::string tn = hlsl_type(tid);
        return tn + " " + name + " = (" + tn + ")0";
    }

    bool is_value_type(uint32_t tid) const {
        auto it = types_.find(tid);
        if (it == types_.end()) return false;
        switch (it->second.kind) {
            case SpvType::Kind::Bool:
            case SpvType::Kind::Int:
            case SpvType::Kind::Float:
            case SpvType::Kind::Vector:
            case SpvType::Kind::Matrix:
            case SpvType::Kind::Struct:
            case SpvType::Kind::Array:
                return true;
            default:
                return false;
        }
    }

    bool is_signed_type(uint32_t tid) const {
        auto it = types_.find(tid);
        if (it == types_.end()) return false;
        if (it->second.kind == SpvType::Kind::Int) return it->second.is_signed;
        if (it->second.kind == SpvType::Kind::Vector) return is_signed_type(it->second.elem_type);
        return false;
    }

    bool is_uint_type(uint32_t tid) const {
        auto it = types_.find(tid);
        if (it == types_.end()) return false;
        if (it->second.kind == SpvType::Kind::Int) return !it->second.is_signed;
        if (it->second.kind == SpvType::Kind::Vector) return is_uint_type(it->second.elem_type);
        return false;
    }

    uint32_t vec_dim(uint32_t tid) const {
        auto it = types_.find(tid);
        if (it == types_.end()) return 1u;
        if (it->second.kind == SpvType::Kind::Vector) return it->second.count;
        return 1u;
    }

    uint32_t scalar_elem_type(uint32_t tid) const {
        auto it = types_.find(tid);
        if (it == types_.end()) return tid;
        if (it->second.kind == SpvType::Kind::Vector) return it->second.elem_type;
        return tid;
    }

    void analyze_globals(SpirvToHlslResult &res) {
        for (uint32_t vid : global_var_order_) {
            const auto &v = global_vars_[vid];
            const auto &dec = decors_[vid];
            uint32_t ptype = deref_type(v.ptr_type);
            if (v.storage_class == ScUniformConstant) {
                int32_t b = dec.binding;
                if (b < 0 || b > 7) {
                    error_ = "SPIR-V texture binding out of range (expected 0..7)";
                    return;
                }
                tex_var_binding_[vid] = b;
                res.used_tex_mask |= static_cast<uint8_t>(1u << b);
                if (b == 1) res.reads_scene_color = true;
                if (b == 2) res.reads_main_depth = true;
                if (b >= 3 && b <= 6 && is_rt_flipped_binding(b)) res.reads_opaque_depth = true;
            } else if (v.storage_class == ScUniform) {
                int32_t b = dec.binding;
                if (b < 0 || b > 7) {
                    error_ = "SPIR-V UBO binding out of range (expected 0..7)";
                    return;
                }
                ubo_vars_.push_back({vid, ptype, b, false});
                res.used_ubo_mask |= static_cast<uint8_t>(1u << b);
            } else if (v.storage_class == ScPushConstant) {
                ubo_vars_.push_back({vid, ptype, 1, true});
            } else if (v.storage_class == ScInput) {
                if (dec.builtin == 15) {
                    fragcoord_var_id_ = vid;
                } else if (dec.location == 0) {
                    uv_var_id_ = vid;
                }
            } else if (v.storage_class == ScOutput) {
                if (dec.location == 0 || out_color_var_id_ == 0u) {
                    out_color_var_id_ = vid;
                }
            }
        }
    }

    void collect_ssa_decls() {
        std::unordered_set<uint32_t> seen;
        auto add_ssa = [&](uint32_t tid, uint32_t rid) {
            if (rid == 0u || !is_value_type(tid)) return;
            ssa_types_[rid] = tid;
            if (seen.insert(rid).second) {
                ssa_decl_order_.push_back(rid);
            }
        };
        for (uint32_t bid : block_order_) {
            const auto &blk = blocks_[bid];
            for (const auto &phi : blk.phis) {
                if (phi.words.size() >= 2u) add_ssa(phi.words[0], phi.words[1]);
            }
            for (const auto &inst : blk.insts) {
                if (inst.op == OpStore || inst.op == OpNop) continue;
                if (inst.op == OpAccessChain || inst.op == OpImage || inst.op == OpSampledImage) {
                    if (inst.words.size() >= 2u) ssa_types_[inst.words[1]] = inst.words[0];
                    continue;
                }
                if (inst.words.size() >= 2u) {
                    uint32_t tid = inst.words[0];
                    uint32_t rid = inst.words[1];
                    if (is_value_type(tid)) {
                        add_ssa(tid, rid);
                    } else {
                        ssa_types_[rid] = tid;
                    }
                    if (inst.op == OpExtInst && inst.words.size() >= 4u && inst.words[2] == glsl_ext_id_) {
                        uint32_t ext = inst.words[3];
                        if (ext == GlslMatrixInverse) need_mat4_inv_ = true;
                        if (ext == GlslUnpackUnorm4x8) need_unpack_unorm4x8_ = true;
                    }
                    if (inst.op == OpFMod || inst.op == OpSMod) {
                        need_glsl_mod_ = true;
                    }
                }
            }
        }
    }

    void emit_header(std::ostringstream &out) const {
        out << "// Auto-generated by Marrow SpirvToHlsl (SM 5.0)\n\n";
        if (need_mat4_inv_) {
            out << "float4x4 _marrow_mat4_inv(float4x4 m) {\n"
                << "    float a00 = m[0][0], a01 = m[0][1], a02 = m[0][2], a03 = m[0][3];\n"
                << "    float a10 = m[1][0], a11 = m[1][1], a12 = m[1][2], a13 = m[1][3];\n"
                << "    float a20 = m[2][0], a21 = m[2][1], a22 = m[2][2], a23 = m[2][3];\n"
                << "    float a30 = m[3][0], a31 = m[3][1], a32 = m[3][2], a33 = m[3][3];\n"
                << "    float b00 = a00 * a11 - a01 * a10;\n"
                << "    float b01 = a00 * a12 - a02 * a10;\n"
                << "    float b02 = a00 * a13 - a03 * a10;\n"
                << "    float b03 = a01 * a12 - a02 * a11;\n"
                << "    float b04 = a01 * a13 - a03 * a11;\n"
                << "    float b05 = a02 * a13 - a03 * a12;\n"
                << "    float b06 = a20 * a31 - a21 * a30;\n"
                << "    float b07 = a20 * a32 - a22 * a30;\n"
                << "    float b08 = a20 * a33 - a23 * a30;\n"
                << "    float b09 = a21 * a32 - a22 * a31;\n"
                << "    float b10 = a21 * a33 - a23 * a31;\n"
                << "    float b11 = a22 * a33 - a23 * a32;\n"
                << "    float det = b00 * b11 - b01 * b10 + b02 * b09 + b03 * b08 - b04 * b07 + b05 * b06;\n"
                << "    float invDet = (abs(det) > 1.0e-12) ? (1.0 / det) : 0.0;\n"
                << "    float4x4 r;\n"
                << "    r[0][0] = ( a11 * b11 - a12 * b10 + a13 * b09) * invDet;\n"
                << "    r[0][1] = (-a01 * b11 + a02 * b10 - a03 * b09) * invDet;\n"
                << "    r[0][2] = ( a31 * b05 - a32 * b04 + a33 * b03) * invDet;\n"
                << "    r[0][3] = (-a21 * b05 + a22 * b04 - a23 * b03) * invDet;\n"
                << "    r[1][0] = (-a10 * b11 + a12 * b08 - a13 * b07) * invDet;\n"
                << "    r[1][1] = ( a00 * b11 - a02 * b08 + a03 * b07) * invDet;\n"
                << "    r[1][2] = (-a30 * b05 + a32 * b02 - a33 * b01) * invDet;\n"
                << "    r[1][3] = ( a20 * b05 - a22 * b02 + a23 * b01) * invDet;\n"
                << "    r[2][0] = ( a10 * b10 - a11 * b08 + a13 * b06) * invDet;\n"
                << "    r[2][1] = (-a00 * b10 + a01 * b08 - a03 * b06) * invDet;\n"
                << "    r[2][2] = ( a30 * b04 - a31 * b02 + a33 * b00) * invDet;\n"
                << "    r[2][3] = (-a20 * b04 + a21 * b02 - a23 * b00) * invDet;\n"
                << "    r[3][0] = (-a10 * b09 + a11 * b07 - a12 * b06) * invDet;\n"
                << "    r[3][1] = ( a00 * b09 - a01 * b07 + a02 * b06) * invDet;\n"
                << "    r[3][2] = (-a30 * b03 + a31 * b01 - a32 * b00) * invDet;\n"
                << "    r[3][3] = ( a20 * b03 - a21 * b01 + a22 * b00) * invDet;\n"
                << "    return r;\n"
                << "}\n\n";
        }
        if (need_unpack_unorm4x8_) {
            out << "float4 _marrow_unpack_unorm4x8(uint v) {\n"
                << "    return float4(float(v & 255u), float((v >> 8u) & 255u), float((v >> 16u) & 255u), float((v >> 24u) & 255u)) * (1.0 / 255.0);\n"
                << "}\n\n";
        }
        if (need_glsl_mod_) {
            out << "float  _marrow_fmod(float a, float b)   { return a - b * floor(a / b); }\n"
                << "float2 _marrow_fmod(float2 a, float2 b) { return a - b * floor(a / b); }\n"
                << "float3 _marrow_fmod(float3 a, float3 b) { return a - b * floor(a / b); }\n"
                << "float4 _marrow_fmod(float4 a, float4 b) { return a - b * floor(a / b); }\n"
                << "int    _marrow_smod(int a, int b)       { int r = a % b; return ((r != 0) && ((r < 0) != (b < 0))) ? (r + b) : r; }\n\n";
        }
    }

    uint32_t std140_size(uint32_t tid) const {
        auto it = types_.find(tid);
        if (it == types_.end()) return 4u;
        const auto &t = it->second;
        switch (t.kind) {
            case SpvType::Kind::Bool:
            case SpvType::Kind::Int:
            case SpvType::Kind::Float: return 4u;
            case SpvType::Kind::Vector: return t.count * 4u;
            case SpvType::Kind::Matrix: return t.count * 16u;
            case SpvType::Kind::Array: {
                uint32_t stride = decors_.count(tid) && decors_.at(tid).array_stride > 0u
                    ? decors_.at(tid).array_stride
                    : ((std140_size(t.elem_type) + 15u) & ~15u);
                return stride * array_len(t);
            }
            default: return 16u;
        }
    }

    void emit_globals(std::ostringstream &out) {
        /* Emit cbuffers for Uniform and PushConstant blocks with exact MemberDecorate offsets. */
        for (const auto &uv : ubo_vars_) {
            std::string prefix = uv.is_push ? "pc" : ("u" + std::to_string(uv.binding));
            ubo_var_prefix_[uv.var_id] = prefix;
            out << "cbuffer " << prefix << "_buf : register(b" << uv.binding << ") {\n";
            auto sit = types_.find(uv.struct_tid);
            if (sit != types_.end() && sit->second.kind == SpvType::Kind::Struct) {
                uint32_t cur_off = 0u;
                for (size_t m = 0; m < sit->second.members.size(); ++m) {
                    uint32_t mtid = sit->second.members[m];
                    uint64_t mkey = (static_cast<uint64_t>(uv.struct_tid) << 32u) | static_cast<uint32_t>(m);
                    int32_t want_off = -1;
                    bool is_row_major = false;
                    auto mdit = member_decors_.find(mkey);
                    if (mdit != member_decors_.end()) {
                        want_off = mdit->second.offset;
                        is_row_major = mdit->second.row_major;
                    }
                    std::string mname = prefix + "_m" + std::to_string(m);
                    std::string pack_ann;
                    if (want_off >= 0 && (want_off & 15) == 0) {
                        pack_ann = " : packoffset(c" + std::to_string(want_off / 16) + ")";
                    } else if (want_off >= 0) {
                        static const char *kComp[4] = {"x", "y", "z", "w"};
                        pack_ann = " : packoffset(c" + std::to_string(want_off / 16) + "." + kComp[(want_off / 4) & 3] + ")";
                    }
                    auto mtit = types_.find(mtid);
                    if (mtit != types_.end() && mtit->second.kind == SpvType::Kind::Array) {
                        uint32_t n = array_len(mtit->second);
                        out << "    " << hlsl_type(mtit->second.elem_type) << " " << mname
                            << "[" << n << "]" << pack_ann << ";\n";
                    } else if (mtit != types_.end() && mtit->second.kind == SpvType::Kind::Matrix) {
                        out << "    " << (is_row_major ? "row_major " : "column_major ")
                            << hlsl_type(mtid) << " " << mname << pack_ann << ";\n";
                    } else {
                        out << "    " << hlsl_type(mtid) << " " << mname << pack_ann << ";\n";
                    }
                    if (want_off >= 0) cur_off = static_cast<uint32_t>(want_off) + std140_size(mtid);
                    else cur_off += std140_size(mtid);
                }
            }
            out << "};\n\n";
        }

        /* Emit Texture2D + SamplerState pairs for each declared UniformConstant sampler2D. */
        std::set<int32_t> emitted_tex;
        for (const auto &kv : tex_var_binding_) {
            int32_t b = kv.second;
            if (!emitted_tex.insert(b).second) continue;
            out << "Texture2D<float4> _tex" << b << " : register(t" << b << ");\n"
                << "SamplerState      _smp" << b << " : register(s" << b << ");\n";
        }
        if (!emitted_tex.empty()) out << "\n";
    }

    std::string const_expr(uint32_t cid) const {
        auto it = consts_.find(cid);
        if (it == consts_.end()) return "v_" + std::to_string(cid);
        const auto &c = it->second;
        if (c.is_bool) return c.bool_val ? "true" : "false";
        auto tit = types_.find(c.type_id);
        if (tit == types_.end()) return "0";
        const auto &t = tit->second;
        if (c.is_scalar) {
            if (t.kind == SpvType::Kind::Float) {
                float f = 0.0f;
                std::memcpy(&f, &c.raw_u32, 4);
                return fmt_float(f);
            }
            if (t.kind == SpvType::Kind::Int) {
                if (t.is_signed) {
                    int32_t sv = static_cast<int32_t>(c.raw_u32);
                    if (sv == (-2147483647 - 1)) return "(-2147483647 - 1)";
                    return std::to_string(sv);
                }
                return std::to_string(c.raw_u32) + "u";
            }
            return std::to_string(c.raw_u32);
        }
        if (!c.composite_ids.empty()) {
            std::ostringstream ss;
            ss << hlsl_type(c.type_id) << "(";
            for (size_t k = 0; k < c.composite_ids.size(); ++k) {
                if (k > 0u) ss << ", ";
                ss << const_expr(c.composite_ids[k]);
            }
            ss << ")";
            return ss.str();
        }
        return "(" + hlsl_type(c.type_id) + ")0";
    }

    std::string val_expr(uint32_t id) const {
        if (consts_.count(id)) return const_expr(id);
        return "v_" + std::to_string(id);
    }

    uint32_t type_of(uint32_t id) const {
        auto cit = consts_.find(id);
        if (cit != consts_.end()) return cit->second.type_id;
        auto sit = ssa_types_.find(id);
        if (sit != ssa_types_.end()) return sit->second;
        return 0u;
    }

    struct PtrAccess {
        std::string expr;
        uint32_t    pointee_type = 0;
        bool        is_mat_col = false;
        std::string mat_expr;
        std::string col_expr;
        int32_t     tex_binding = -1;
    };

    PtrAccess resolve_ptr(uint32_t pid) const {
        auto pit = ptr_map_.find(pid);
        if (pit != ptr_map_.end()) return pit->second;
        if (pid == uv_var_id_) return {"_in.vUv", deref_type(global_vars_.at(pid).ptr_type), false, "", "", -1};
        if (pid == fragcoord_var_id_) {
            return {"float4(_in.sv_pos.x, _in.vpSize.y - _in.sv_pos.y, _in.sv_pos.z, _in.sv_pos.w)",
                    deref_type(global_vars_.at(pid).ptr_type), false, "", "", -1};
        }
        if (pid == out_color_var_id_) return {"_out_color", deref_type(global_vars_.at(pid).ptr_type), false, "", "", -1};
        auto tbit = tex_var_binding_.find(pid);
        if (tbit != tex_var_binding_.end()) return {"", deref_type(global_vars_.at(pid).ptr_type), false, "", "", tbit->second};
        auto lvit = local_var_map_.find(pid);
        if (lvit != local_var_map_.end()) {
            return {"loc_" + std::to_string(pid), deref_type(lvit->second.ptr_type), false, "", "", -1};
        }
        auto uvit = ubo_var_prefix_.find(pid);
        if (uvit != ubo_var_prefix_.end()) {
            return {uvit->second, deref_type(global_vars_.at(pid).ptr_type), false, "", "", -1};
        }
        return {"", 0u, false, "", "", -1};
    }

    static std::string ind(int depth) {
        return std::string(static_cast<size_t>(std::max(depth, 0)) * 4u, ' ');
    }

    void emit_phi_copies(std::ostringstream &out, uint32_t pred_blk, uint32_t dst_blk, int depth) {
        auto bit = blocks_.find(dst_blk);
        if (bit == blocks_.end() || bit->second.phis.empty()) return;
        struct CopyPair { uint32_t dst_id; uint32_t tid; std::string src_expr; };
        std::vector<CopyPair> copies;
        for (const auto &phi : bit->second.phis) {
            uint32_t tid = phi.words[0];
            uint32_t rid = phi.words[1];
            for (size_t k = 2u; k + 1u < phi.words.size(); k += 2u) {
                if (phi.words[k + 1u] == pred_blk) {
                    copies.push_back({rid, tid, val_expr(phi.words[k])});
                    break;
                }
            }
        }
        if (copies.empty()) return;
        if (copies.size() == 1u) {
            out << ind(depth) << "v_" << copies[0].dst_id << " = " << copies[0].src_expr << ";\n";
            return;
        }
        /* Parallel-copy safe staging via temporary variables in a nested block. */
        out << ind(depth) << "{\n";
        for (size_t k = 0; k < copies.size(); ++k) {
            out << ind(depth + 1) << hlsl_type(copies[k].tid) << " _pt" << k << " = " << copies[k].src_expr << ";\n";
        }
        for (size_t k = 0; k < copies.size(); ++k) {
            out << ind(depth + 1) << "v_" << copies[k].dst_id << " = _pt" << k << ";\n";
        }
        out << ind(depth) << "}\n";
    }

    void emit_jump_or_subregion(
        std::ostringstream &out, uint32_t from_blk, uint32_t target_blk,
        uint32_t stop_blk, uint32_t loop_merge, uint32_t loop_continue, int depth
    ) {
        if (target_blk == 0u) return;
        emit_phi_copies(out, from_blk, target_blk, depth);
        if (loop_merge != 0u && target_blk == loop_merge) {
            out << ind(depth) << "_brk_" << loop_merge << " = true; break;\n";
            return;
        }
        if (loop_continue != 0u && target_blk == loop_continue) {
            out << ind(depth) << "break;\n";
            return;
        }
        if (target_blk == stop_blk) {
            return;
        }
        emit_region(out, target_blk, stop_blk, loop_merge, loop_continue, depth);
    }

    void emit_region(
        std::ostringstream &out, uint32_t blk_id, uint32_t stop_blk,
        uint32_t loop_merge, uint32_t loop_continue, int depth
    ) {
        while (blk_id != 0u && blk_id != stop_blk && error_.empty()) {
            auto bit = blocks_.find(blk_id);
            if (bit == blocks_.end()) return;
            const auto &blk = bit->second;

            /* Structured loop header? */
            if (blk.loop_merge != 0u) {
                uint32_t lm = blk.loop_merge;
                uint32_t lc = blk.loop_continue;
                out << ind(depth) << "while (true) {\n";
                out << ind(depth + 1) << "bool _brk_" << lm << " = false;\n";
                out << ind(depth + 1) << "do {\n";

                /* Emit loop header body + branch inside `do { ... } while (false);`. */
                for (const auto &inst : blk.insts) {
                    emit_inst(out, inst, depth + 2);
                }
                emit_terminator_in_region(out, blk, (lc == blk_id) ? blk_id : lc, lm, (lc == blk_id) ? blk_id : lc, depth + 2);

                out << ind(depth + 1) << "} while (false);\n";
                out << ind(depth + 1) << "if (_brk_" << lm << ") break;\n";
                if (lc != 0u && lc != blk_id && lc != lm) {
                    emit_region(out, lc, blk_id, lm, 0u, depth + 1);
                }
                out << ind(depth) << "}\n";

                /* Continue linearly after the loop at its merge block! */
                if (lm == stop_blk) return;
                if (loop_merge != 0u && lm == loop_merge) {
                    out << ind(depth) << "_brk_" << loop_merge << " = true; break;\n";
                    return;
                }
                if (loop_continue != 0u && lm == loop_continue) {
                    out << ind(depth) << "break;\n";
                    return;
                }
                blk_id = lm;
                continue;
            }

            /* Normal block (may contain OpSelectionMerge). */
            for (const auto &inst : blk.insts) {
                emit_inst(out, inst, depth);
            }

            if (blk.sel_merge != 0u) {
                uint32_t sm = blk.sel_merge;
                emit_terminator_in_region(out, blk, sm, loop_merge, loop_continue, depth);
                if (sm == stop_blk) return;
                if (loop_merge != 0u && sm == loop_merge) {
                    out << ind(depth) << "_brk_" << loop_merge << " = true; break;\n";
                    return;
                }
                if (loop_continue != 0u && sm == loop_continue) {
                    out << ind(depth) << "break;\n";
                    return;
                }
                blk_id = sm;
                continue;
            }

            /* Plain terminator (OpBranch, OpBranchConditional without merge, OpReturn, OpKill). */
            const auto &term = blk.term;
            if (term.op == OpBranch && !term.words.empty()) {
                uint32_t nxt = term.words[0];
                emit_phi_copies(out, blk.id, nxt, depth);
                if (nxt == stop_blk) return;
                if (loop_merge != 0u && nxt == loop_merge) {
                    out << ind(depth) << "_brk_" << loop_merge << " = true; break;\n";
                    return;
                }
                if (loop_continue != 0u && nxt == loop_continue) {
                    out << ind(depth) << "break;\n";
                    return;
                }
                blk_id = nxt;
                continue;
            }
            emit_terminator_in_region(out, blk, stop_blk, loop_merge, loop_continue, depth);
            return;
        }
    }

    void emit_terminator_in_region(
        std::ostringstream &out, const SpvBlock &blk, uint32_t local_stop,
        uint32_t loop_merge, uint32_t loop_continue, int depth
    ) {
        const auto &term = blk.term;
        if (term.op == OpBranch && !term.words.empty()) {
            emit_jump_or_subregion(out, blk.id, term.words[0], local_stop, loop_merge, loop_continue, depth);
        } else if (term.op == OpBranchConditional && term.words.size() >= 3u) {
            std::string cond = val_expr(term.words[0]);
            uint32_t t_blk = term.words[1];
            uint32_t f_blk = term.words[2];
            out << ind(depth) << "if (" << cond << ") {\n";
            emit_jump_or_subregion(out, blk.id, t_blk, local_stop, loop_merge, loop_continue, depth + 1);
            out << ind(depth) << "} else {\n";
            emit_jump_or_subregion(out, blk.id, f_blk, local_stop, loop_merge, loop_continue, depth + 1);
            out << ind(depth) << "}\n";
        } else if (term.op == OpSwitch && term.words.size() >= 2u) {
            std::string sel = val_expr(term.words[0]);
            uint32_t sel_tid = type_of(term.words[0]);
            bool sel_signed = is_signed_type(sel_tid);
            uint32_t def_blk = term.words[1];
            /* Group literals by target block in order of appearance. */
            std::vector<uint32_t> tgt_order;
            std::unordered_map<uint32_t, std::vector<uint32_t>> tgt_lits;
            for (size_t k = 2u; k + 1u < term.words.size(); k += 2u) {
                uint32_t lit = term.words[k];
                uint32_t tgt = term.words[k + 1u];
                if (tgt == def_blk) continue;
                if (tgt_lits.find(tgt) == tgt_lits.end()) tgt_order.push_back(tgt);
                tgt_lits[tgt].push_back(lit);
            }
            if (tgt_order.empty()) {
                emit_jump_or_subregion(out, blk.id, def_blk, local_stop, loop_merge, loop_continue, depth);
            } else {
                for (size_t idx = 0; idx < tgt_order.size(); ++idx) {
                    uint32_t tgt = tgt_order[idx];
                    out << ind(depth) << (idx == 0u ? "if (" : "} else if (");
                    const auto &lits = tgt_lits[tgt];
                    for (size_t j = 0; j < lits.size(); ++j) {
                        if (j > 0u) out << " || ";
                        out << "(" << sel << " == ";
                        if (sel_signed) out << static_cast<int32_t>(lits[j]);
                        else out << lits[j] << "u";
                        out << ")";
                    }
                    out << ") {\n";
                    emit_jump_or_subregion(out, blk.id, tgt, local_stop, loop_merge, loop_continue, depth + 1);
                }
                out << ind(depth) << "} else {\n";
                emit_jump_or_subregion(out, blk.id, def_blk, local_stop, loop_merge, loop_continue, depth + 1);
                out << ind(depth) << "}\n";
            }
        } else if (term.op == OpKill) {
            out << ind(depth) << "discard; return (float4)0;\n";
        } else if (term.op == OpReturn) {
            out << ind(depth) << "return _out_color;\n";
        }
    }

    std::string mat_col_expr(const std::string &mat, const std::string &col) const {
        return "float4(" + mat + "[0][" + col + "], " + mat + "[1][" + col + "], "
             + mat + "[2][" + col + "], " + mat + "[3][" + col + "])";
    }

    int32_t resolve_tex_binding_from_id(uint32_t id) const {
        auto it = img_binding_map_.find(id);
        if (it != img_binding_map_.end()) return it->second;
        auto git = tex_var_binding_.find(id);
        if (git != tex_var_binding_.end()) return git->second;
        return -1;
    }

    void emit_inst(std::ostringstream &out, const SpvInst &inst, int depth) {
        if (!error_.empty()) return;
        const uint16_t op = inst.op;

        if (op == OpAccessChain && inst.words.size() >= 3u) {
            uint32_t rid = inst.words[1];
            uint32_t base_id = inst.words[2];
            PtrAccess pa = resolve_ptr(base_id);
            uint32_t cur_t = pa.pointee_type;
            bool is_ubo_root = (ubo_var_prefix_.find(base_id) != ubo_var_prefix_.end());

            for (size_t k = 3u; k < inst.words.size(); ++k) {
                uint32_t idx_id = inst.words[k];
                auto tit = types_.find(cur_t);
                if (tit == types_.end()) break;
                const auto &t = tit->second;
                if (t.kind == SpvType::Kind::Struct) {
                    uint32_t mem = 0u;
                    auto cit = consts_.find(idx_id);
                    if (cit != consts_.end() && cit->second.is_scalar) mem = cit->second.raw_u32;
                    if (is_ubo_root && k == 3u) {
                        pa.expr = pa.expr + "_m" + std::to_string(mem);
                    } else {
                        pa.expr = pa.expr + "._m" + std::to_string(mem);
                    }
                    cur_t = (mem < t.members.size()) ? t.members[mem] : 0u;
                } else if (t.kind == SpvType::Kind::Array) {
                    pa.expr = pa.expr + "[" + val_expr(idx_id) + "]";
                    cur_t = t.elem_type;
                } else if (t.kind == SpvType::Kind::Matrix) {
                    /* Column access on column_major float4x4! */
                    pa.is_mat_col = true;
                    pa.mat_expr = pa.expr;
                    pa.col_expr = val_expr(idx_id);
                    cur_t = t.elem_type;
                } else if (t.kind == SpvType::Kind::Vector) {
                    static const char *kSwiz[4] = {".x", ".y", ".z", ".w"};
                    auto cit = consts_.find(idx_id);
                    if (pa.is_mat_col) {
                        std::string row_s = val_expr(idx_id);
                        pa.expr = pa.mat_expr + "[" + row_s + "][" + pa.col_expr + "]";
                        pa.is_mat_col = false;
                    } else if (cit != consts_.end() && cit->second.is_scalar && cit->second.raw_u32 < 4u) {
                        pa.expr += kSwiz[cit->second.raw_u32];
                    } else {
                        pa.expr = pa.expr + "[" + val_expr(idx_id) + "]";
                    }
                    cur_t = t.elem_type;
                }
            }
            pa.pointee_type = cur_t;
            ptr_map_[rid] = std::move(pa);
            return;
        }

        if (op == OpLoad && inst.words.size() >= 3u) {
            uint32_t tid = inst.words[0];
            uint32_t rid = inst.words[1];
            uint32_t ptr_id = inst.words[2];
            PtrAccess pa = resolve_ptr(ptr_id);
            if (pa.tex_binding >= 0) {
                img_binding_map_[rid] = pa.tex_binding;
                return;
            }
            if (!is_value_type(tid)) return;
            if (pa.is_mat_col) {
                out << ind(depth) << "v_" << rid << " = " << mat_col_expr(pa.mat_expr, pa.col_expr) << ";\n";
            } else {
                out << ind(depth) << "v_" << rid << " = " << pa.expr << ";\n";
            }
            return;
        }

        if (op == OpStore && inst.words.size() >= 2u) {
            PtrAccess pa = resolve_ptr(inst.words[0]);
            out << ind(depth) << pa.expr << " = " << val_expr(inst.words[1]) << ";\n";
            return;
        }

        if (op == OpImage && inst.words.size() >= 3u) {
            img_binding_map_[inst.words[1]] = resolve_tex_binding_from_id(inst.words[2]);
            return;
        }
        if (op == OpSampledImage && inst.words.size() >= 3u) {
            img_binding_map_[inst.words[1]] = resolve_tex_binding_from_id(inst.words[2]);
            return;
        }

        if (inst.words.size() < 2u) return;
        uint32_t tid = inst.words[0];
        uint32_t rid = inst.words[1];
        if (!is_value_type(tid)) return;

        auto emit_assign = [&](const std::string &rhs) {
            out << ind(depth) << "v_" << rid << " = " << rhs << ";\n";
        };

        switch (op) {
            case OpCopyObject:
                emit_assign(val_expr(inst.words[2]));
                return;

            case OpCompositeConstruct: {
                std::ostringstream ss;
                ss << hlsl_type(tid) << "(";
                for (size_t k = 2u; k < inst.words.size(); ++k) {
                    if (k > 2u) ss << ", ";
                    ss << val_expr(inst.words[k]);
                }
                ss << ")";
                emit_assign(ss.str());
                return;
            }

            case OpCompositeExtract: {
                uint32_t src_id = inst.words[2];
                uint32_t cur_t = type_of(src_id);
                std::string expr = val_expr(src_id);
                static const char *kSwiz[4] = {".x", ".y", ".z", ".w"};
                for (size_t k = 3u; k < inst.words.size(); ++k) {
                    uint32_t idx = inst.words[k];
                    auto tit = types_.find(cur_t);
                    if (tit == types_.end()) break;
                    if (tit->second.kind == SpvType::Kind::Matrix) {
                        if (k + 1u < inst.words.size()) {
                            uint32_t row = inst.words[++k];
                            expr = expr + "[" + std::to_string(row) + "][" + std::to_string(idx) + "]";
                            auto cit = types_.find(tit->second.elem_type);
                            cur_t = (cit != types_.end()) ? cit->second.elem_type : 0u;
                        } else {
                            expr = mat_col_expr(expr, std::to_string(idx));
                            cur_t = tit->second.elem_type;
                        }
                    } else if (tit->second.kind == SpvType::Kind::Vector && idx < 4u) {
                        expr += kSwiz[idx];
                        cur_t = tit->second.elem_type;
                    } else {
                        expr = expr + "[" + std::to_string(idx) + "]";
                        cur_t = tit->second.elem_type;
                    }
                }
                emit_assign(expr);
                return;
            }

            case OpVectorShuffle: {
                uint32_t v1_id = inst.words[2];
                uint32_t v2_id = inst.words[3];
                uint32_t n1 = vec_dim(type_of(v1_id));
                static const char *kComp[4] = {"x", "y", "z", "w"};
                std::string s1 = val_expr(v1_id);
                std::string s2 = val_expr(v2_id);
                std::ostringstream ss;
                ss << hlsl_type(tid) << "(";
                for (size_t k = 4u; k < inst.words.size(); ++k) {
                    if (k > 4u) ss << ", ";
                    uint32_t ci = inst.words[k];
                    if (ci == 0xFFFFFFFFu) {
                        ss << "0";
                    } else if (ci < n1) {
                        ss << s1 << "." << kComp[ci];
                    } else {
                        ss << s2 << "." << kComp[ci - n1];
                    }
                }
                ss << ")";
                emit_assign(ss.str());
                return;
            }

            case OpImageSampleImplicitLod: {
                int32_t b = resolve_tex_binding_from_id(inst.words[2]);
                std::string uv = val_expr(inst.words[3]);
                if (is_rt_flipped_binding(b)) {
                    uv = "float2((" + uv + ").x, 1.0 - (" + uv + ").y)";
                }
                emit_assign("_tex" + std::to_string(b) + ".Sample(_smp" + std::to_string(b) + ", " + uv + ")");
                return;
            }

            case OpImageSampleExplicitLod: {
                int32_t b = resolve_tex_binding_from_id(inst.words[2]);
                std::string uv = val_expr(inst.words[3]);
                if (is_rt_flipped_binding(b)) {
                    uv = "float2((" + uv + ").x, 1.0 - (" + uv + ").y)";
                }
                std::string lod = (inst.words.size() >= 6u) ? val_expr(inst.words[5]) : "0.0";
                emit_assign("_tex" + std::to_string(b) + ".SampleLevel(_smp" + std::to_string(b) + ", " + uv + ", " + lod + ")");
                return;
            }

            case OpImageQuerySizeLod:
            case OpImageQuerySize: {
                int32_t b = resolve_tex_binding_from_id(inst.words[2]);
                out << ind(depth) << "{ uint _qw = 0u, _qh = 0u; _tex" << b << ".GetDimensions(_qw, _qh); "
                    << "v_" << rid << " = " << hlsl_type(tid) << "(int(_qw), int(_qh)); }\n";
                return;
            }

            case OpImageFetch: {
                int32_t b = resolve_tex_binding_from_id(inst.words[2]);
                std::string coord = val_expr(inst.words[3]);
                std::string lod = (inst.words.size() >= 6u) ? val_expr(inst.words[5]) : "0";
                if (is_rt_flipped_binding(b)) {
                    out << ind(depth) << "{ uint _fw = 0u, _fh = 0u; _tex" << b << ".GetDimensions(_fw, _fh); "
                        << "int2 _fc = " << coord << "; "
                        << "v_" << rid << " = _tex" << b << ".Load(int3(_fc.x, int(_fh) - 1 - _fc.y, " << lod << ")); }\n";
                } else {
                    emit_assign("_tex" + std::to_string(b) + ".Load(int3(" + coord + ", " + lod + "))");
                }
                return;
            }

            case OpConvertFToU:
            case OpConvertFToS:
            case OpConvertSToF:
            case OpConvertUToF:
                emit_assign(hlsl_type(tid) + "(" + val_expr(inst.words[2]) + ")");
                return;

            case OpBitcast: {
                uint32_t src_t = type_of(inst.words[2]);
                auto d_it = types_.find(tid);
                auto s_it = types_.find(src_t);
                auto base_kind = [&](const SpvType &t) {
                    if (t.kind == SpvType::Kind::Vector && types_.count(t.elem_type)) return types_.at(t.elem_type).kind;
                    return t.kind;
                };
                if (d_it != types_.end() && s_it != types_.end()) {
                    auto dk = base_kind(d_it->second);
                    auto sk = base_kind(s_it->second);
                    if (dk == SpvType::Kind::Float && sk == SpvType::Kind::Int) {
                        emit_assign("asfloat(" + val_expr(inst.words[2]) + ")");
                    } else if (dk == SpvType::Kind::Int && sk == SpvType::Kind::Float) {
                        emit_assign((is_signed_type(tid) ? "asint(" : "asuint(") + val_expr(inst.words[2]) + ")");
                    } else {
                        emit_assign(hlsl_type(tid) + "(" + val_expr(inst.words[2]) + ")");
                    }
                } else {
                    emit_assign(hlsl_type(tid) + "(" + val_expr(inst.words[2]) + ")");
                }
                return;
            }

            case OpFNegate:
            case OpSNegate:
                emit_assign("-(" + val_expr(inst.words[2]) + ")");
                return;
            case OpNot:
                emit_assign("~(" + val_expr(inst.words[2]) + ")");
                return;
            case OpLogicalNot:
                emit_assign("!(" + val_expr(inst.words[2]) + ")");
                return;

            case OpIAdd: case OpFAdd: emit_assign("(" + val_expr(inst.words[2]) + " + " + val_expr(inst.words[3]) + ")"); return;
            case OpISub: case OpFSub: emit_assign("(" + val_expr(inst.words[2]) + " - " + val_expr(inst.words[3]) + ")"); return;
            case OpIMul: case OpFMul:
            case OpVectorTimesScalar:
            case OpMatrixTimesScalar:
                emit_assign("(" + val_expr(inst.words[2]) + " * " + val_expr(inst.words[3]) + ")");
                return;
            case OpUDiv: case OpSDiv: case OpFDiv:
                emit_assign("(" + val_expr(inst.words[2]) + " / " + val_expr(inst.words[3]) + ")");
                return;
            case OpUMod: case OpSRem: case OpFRem:
                emit_assign("(" + val_expr(inst.words[2]) + " % " + val_expr(inst.words[3]) + ")");
                return;
            case OpFMod:
                emit_assign("_marrow_fmod(" + val_expr(inst.words[2]) + ", " + val_expr(inst.words[3]) + ")");
                return;
            case OpSMod:
                emit_assign("_marrow_smod(" + val_expr(inst.words[2]) + ", " + val_expr(inst.words[3]) + ")");
                return;
            case OpMatrixTimesVector:
            case OpVectorTimesMatrix:
            case OpMatrixTimesMatrix:
                emit_assign("mul(" + val_expr(inst.words[2]) + ", " + val_expr(inst.words[3]) + ")");
                return;
            case OpDot:
                emit_assign("dot(" + val_expr(inst.words[2]) + ", " + val_expr(inst.words[3]) + ")");
                return;
            case OpAny:
                emit_assign("any(" + val_expr(inst.words[2]) + ")");
                return;
            case OpAll:
                emit_assign("all(" + val_expr(inst.words[2]) + ")");
                return;

            case OpLogicalOr:       emit_assign("(" + val_expr(inst.words[2]) + " || " + val_expr(inst.words[3]) + ")"); return;
            case OpLogicalAnd:      emit_assign("(" + val_expr(inst.words[2]) + " && " + val_expr(inst.words[3]) + ")"); return;
            case OpLogicalEqual:
            case OpIEqual:
            case OpFOrdEqual:
            case OpFUnordEqual:     emit_assign("(" + val_expr(inst.words[2]) + " == " + val_expr(inst.words[3]) + ")"); return;
            case OpLogicalNotEqual:
            case OpINotEqual:
            case OpFOrdNotEqual:
            case OpFUnordNotEqual:  emit_assign("(" + val_expr(inst.words[2]) + " != " + val_expr(inst.words[3]) + ")"); return;
            case OpUGreaterThan:
            case OpSGreaterThan:
            case OpFOrdGreaterThan: emit_assign("(" + val_expr(inst.words[2]) + " > " + val_expr(inst.words[3]) + ")"); return;
            case OpUGreaterThanEqual:
            case OpSGreaterThanEqual:
            case OpFOrdGreaterThanEqual: emit_assign("(" + val_expr(inst.words[2]) + " >= " + val_expr(inst.words[3]) + ")"); return;
            case OpULessThan:
            case OpSLessThan:
            case OpFOrdLessThan:    emit_assign("(" + val_expr(inst.words[2]) + " < " + val_expr(inst.words[3]) + ")"); return;
            case OpULessThanEqual:
            case OpSLessThanEqual:
            case OpFOrdLessThanEqual: emit_assign("(" + val_expr(inst.words[2]) + " <= " + val_expr(inst.words[3]) + ")"); return;

            case OpShiftRightLogical: {
                std::string a = val_expr(inst.words[2]);
                std::string b = val_expr(inst.words[3]);
                if (is_signed_type(type_of(inst.words[2]))) {
                    uint32_t d = vec_dim(tid);
                    std::string ut = (d > 1u) ? ("uint" + std::to_string(d)) : "uint";
                    emit_assign(hlsl_type(tid) + "(" + ut + "(" + a + ") >> " + b + ")");
                } else {
                    emit_assign("(" + a + " >> " + b + ")");
                }
                return;
            }
            case OpShiftRightArithmetic:
                emit_assign("(" + val_expr(inst.words[2]) + " >> " + val_expr(inst.words[3]) + ")");
                return;
            case OpShiftLeftLogical:
                emit_assign("(" + val_expr(inst.words[2]) + " << " + val_expr(inst.words[3]) + ")");
                return;
            case OpBitwiseOr:  emit_assign("(" + val_expr(inst.words[2]) + " | " + val_expr(inst.words[3]) + ")"); return;
            case OpBitwiseXor: emit_assign("(" + val_expr(inst.words[2]) + " ^ " + val_expr(inst.words[3]) + ")"); return;
            case OpBitwiseAnd: emit_assign("(" + val_expr(inst.words[2]) + " & " + val_expr(inst.words[3]) + ")"); return;

            case OpSelect: {
                /* Note: HLSL ternary `(cond ? t : f)` works for BOTH scalar bool AND component-wise boolN! */
                emit_assign("(" + val_expr(inst.words[2]) + " ? " + val_expr(inst.words[3]) + " : " + val_expr(inst.words[4]) + ")");
                return;
            }

            case OpDPdx:   emit_assign("ddx(" + val_expr(inst.words[2]) + ")"); return;
            case OpDPdy:   emit_assign("(-ddy(" + val_expr(inst.words[2]) + "))"); return; /* bottom-up dFdy = -ddy in D3D12! */
            case OpFwidth: emit_assign("fwidth(" + val_expr(inst.words[2]) + ")"); return;

            case OpExtInst: {
                if (inst.words.size() < 4u || inst.words[2] != glsl_ext_id_) {
                    error_ = "Unsupported OpExtInst set";
                    return;
                }
                emit_glsl_ext(out, tid, rid, inst.words[3], inst, depth);
                return;
            }

            default:
                error_ = "Unsupported SPIR-V opcode: " + std::to_string(op);
                return;
        }
    }

    void emit_glsl_ext(std::ostringstream &out, uint32_t /*tid*/, uint32_t rid, uint32_t ext,
                       const SpvInst &inst, int depth) {
        auto arg = [&](size_t idx) -> std::string { return val_expr(inst.words[4u + idx]); };
        auto assign = [&](const std::string &rhs) {
            out << ind(depth) << "v_" << rid << " = " << rhs << ";\n";
        };
        switch (ext) {
            case GlslRound:
            case GlslRoundEven:   assign("round(" + arg(0) + ")"); break;
            case GlslTrunc:       assign("trunc(" + arg(0) + ")"); break;
            case GlslFAbs:
            case GlslSAbs:        assign("abs(" + arg(0) + ")"); break;
            case GlslFSign:
            case GlslSSign:       assign("sign(" + arg(0) + ")"); break;
            case GlslFloor:       assign("floor(" + arg(0) + ")"); break;
            case GlslCeil:        assign("ceil(" + arg(0) + ")"); break;
            case GlslFract:       assign("frac(" + arg(0) + ")"); break;
            case GlslRadians:     assign("radians(" + arg(0) + ")"); break;
            case GlslDegrees:     assign("degrees(" + arg(0) + ")"); break;
            case GlslSin:         assign("sin(" + arg(0) + ")"); break;
            case GlslCos:         assign("cos(" + arg(0) + ")"); break;
            case GlslTan:         assign("tan(" + arg(0) + ")"); break;
            case GlslAsin:        assign("asin(" + arg(0) + ")"); break;
            case GlslAcos:        assign("acos(" + arg(0) + ")"); break;
            case GlslAtan:        assign("atan(" + arg(0) + ")"); break;
            case GlslAtan2:       assign("atan2(" + arg(0) + ", " + arg(1) + ")"); break;
            case GlslPow:         assign("pow(" + arg(0) + ", " + arg(1) + ")"); break;
            case GlslExp:         assign("exp(" + arg(0) + ")"); break;
            case GlslLog:         assign("log(" + arg(0) + ")"); break;
            case GlslExp2:        assign("exp2(" + arg(0) + ")"); break;
            case GlslLog2:        assign("log2(" + arg(0) + ")"); break;
            case GlslSqrt:        assign("sqrt(" + arg(0) + ")"); break;
            case GlslInverseSqrt: assign("rsqrt(" + arg(0) + ")"); break;
            case GlslDeterminant: assign("determinant(" + arg(0) + ")"); break;
            case GlslMatrixInverse: assign("_marrow_mat4_inv(" + arg(0) + ")"); break;
            case GlslFMin: case GlslUMin: case GlslSMin:
                assign("min(" + arg(0) + ", " + arg(1) + ")"); break;
            case GlslFMax: case GlslUMax: case GlslSMax:
                assign("max(" + arg(0) + ", " + arg(1) + ")"); break;
            case GlslFClamp: case GlslUClamp: case GlslSClamp:
                assign("clamp(" + arg(0) + ", " + arg(1) + ", " + arg(2) + ")"); break;
            case GlslFMix:
                assign("lerp(" + arg(0) + ", " + arg(1) + ", " + arg(2) + ")"); break;
            case GlslStep:
                assign("step(" + arg(0) + ", " + arg(1) + ")"); break;
            case GlslSmoothStep:
                assign("smoothstep(" + arg(0) + ", " + arg(1) + ", " + arg(2) + ")"); break;
            case GlslFma:
                assign("mad(" + arg(0) + ", " + arg(1) + ", " + arg(2) + ")"); break;
            case GlslUnpackUnorm4x8:
                assign("_marrow_unpack_unorm4x8(" + arg(0) + ")"); break;
            case GlslLength:
                assign("length(" + arg(0) + ")"); break;
            case GlslDistance:
                assign("distance(" + arg(0) + ", " + arg(1) + ")"); break;
            case GlslCross:
                assign("cross(" + arg(0) + ", " + arg(1) + ")"); break;
            case GlslNormalize:
                assign("normalize(" + arg(0) + ")"); break;
            case GlslReflect:
                assign("reflect(" + arg(0) + ", " + arg(1) + ")"); break;
            case GlslRefract:
                assign("refract(" + arg(0) + ", " + arg(1) + ", " + arg(2) + ")"); break;
            default:
                error_ = "Unsupported GLSL.std.450 instruction: " + std::to_string(ext);
                break;
        }
    }

    struct UboVarInfo {
        uint32_t var_id = 0;
        uint32_t struct_tid = 0;
        int32_t  binding = 0;
        bool     is_push = false;
    };

    uint8_t  binding_layout_ = 0u;
    uint32_t bound_ = 0u;
    uint32_t glsl_ext_id_ = 0u;
    std::string error_;

    std::unordered_map<uint32_t, SpvType>        types_;
    std::unordered_map<uint32_t, SpvConst>       consts_;
    std::unordered_map<uint32_t, SpvDecor>       decors_;
    std::unordered_map<uint64_t, SpvMemberDecor> member_decors_;
    std::unordered_map<uint32_t, SpvVar>         global_vars_;
    std::vector<uint32_t>                        global_var_order_;
    std::vector<SpvVar>                          func_vars_;
    std::unordered_map<uint32_t, SpvVar>         local_var_map_;

    std::unordered_map<uint32_t, SpvBlock>       blocks_;
    std::vector<uint32_t>                        block_order_;
    std::unordered_set<uint32_t>                 emitted_blocks_;

    std::vector<UboVarInfo>                      ubo_vars_;
    std::unordered_map<uint32_t, std::string>    ubo_var_prefix_;
    std::unordered_map<uint32_t, int32_t>        tex_var_binding_;
    uint32_t                                     uv_var_id_ = 0u;
    uint32_t                                     fragcoord_var_id_ = 0u;
    uint32_t                                     out_color_var_id_ = 0u;

    std::unordered_map<uint32_t, uint32_t>       ssa_types_;
    std::vector<uint32_t>                        ssa_decl_order_;
    std::unordered_map<uint32_t, PtrAccess>      ptr_map_;
    std::unordered_map<uint32_t, int32_t>        img_binding_map_;

    bool need_mat4_inv_ = false;
    bool need_unpack_unorm4x8_ = false;
    bool need_glsl_mod_ = false;
};

} /* namespace */

SpirvToHlslResult translate_post_pass_spirv_to_hlsl(
    const uint8_t *spv_bytes,
    size_t spv_len,
    uint8_t binding_layout
) {
    SpvCompiler comp;
    return comp.compile(spv_bytes, spv_len, binding_layout);
}

} /* namespace marrow::bedrock */
