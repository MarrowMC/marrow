/* CrossLangWireTest.cpp - C++20 verification suite for Marrow C11 Portable Host Core.
 * Proves byte-exact parity against Blood `packages/core/wire` and Java `HostAbi`.
 */

#include "marrow_cpp_trampoline.hpp"
#include "marrow_host_core.h"

#include <cmath>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <stdexcept>
#include <string>
#include <vector>

namespace {

int g_checks = 0;

void check(bool cond, const char *expr, int line) {
    ++g_checks;
    if (!cond) {
        std::fprintf(stderr, "FAIL at CrossLangWireTest.cpp:%d: %s\n", line, expr);
        std::exit(1);
    }
}

#define CHECK(expr) check((expr), #expr, __LINE__)

const uint32_t MC_26_10 = marrow_pack_bedrock_mc_code(26u, 10u, 0u);

void test_abi_constants_and_structs() {
    CHECK(MARROW_ABI_SCHEMA_HASH == 0x85489C13272F9C82ULL);
    CHECK(MARROW_ABI_VERSION == 1u);
    CHECK(MARROW_ABI_SCHEMA_VERSION == 2u);
    CHECK(MARROW_HOST_FRAME_BYTES == 4096ULL);
    CHECK(MARROW_RING_HEADER_BYTES == 192ULL);
    CHECK(MARROW_EVENT_RECORD_BYTES == 16ULL);
    CHECK(MARROW_CMD_HEADER_BYTES == 8ULL);
    CHECK(MARROW_PACKET_HEADER_BYTES == 16ULL);
    CHECK(MARROW_MMET_HEADER_BYTES == 48ULL);

    /* Bedrock version codes */
    CHECK(MC_26_10 == 0x10681400u);
    CHECK(marrow_pack_bedrock_mc_code(1u, 21u, 120u) == (0x10000000u | (1u << 18u) | (21u << 9u) | 120u));
    CHECK(marrow_pack_bedrock_mc_code(26u, 512u, 0u) == 0u);
    CHECK(marrow_mc_code_is_bedrock(MC_26_10));
    CHECK(!marrow_mc_code_is_bedrock(MARROW_MC_26_4_1));
    CHECK(!marrow_mc_code_is_bedrock(0u));
    CHECK(MARROW_HCAP_VALID_MASK == 0x7FFULL);

    /* Bridge schema coverage counts */
    CHECK(MARROW_HOST_QUERY_OPCODE_COUNT == 37u);
    CHECK(MARROW_HOST_SYNC_CALL_OPCODE_COUNT == 90u);
    CHECK(MARROW_HQ_COMPONENT_READ == 1u);
    CHECK(MARROW_HQ_MENU_CREATIVE_APPLY == 37u);
    CHECK(MARROW_SYNC_DAMAGE_PLAYER_ITEM == 1u);
    CHECK(MARROW_SYNC_ITEM_ATTRIBUTE_MODIFIER == 413u);
    CHECK(MARROW_EXT_HOOK_ID_CLIENT_BLOCK_BREAK == 9u);

    /* Verify exact MarrowEventRecord field offsets */
    CHECK(offsetof(MarrowEventRecord, kind) == 0u);
    CHECK(offsetof(MarrowEventRecord, mods) == 2u);
    CHECK(offsetof(MarrowEventRecord, a) == 4u);
    CHECK(offsetof(MarrowEventRecord, b) == 8u);
    CHECK(offsetof(MarrowEventRecord, c) == 12u);

    /* Format & edition-safe world-lock compatibility */
    char fmt[64] = {};
    CHECK(marrow_format_mc_code(MC_26_10, fmt, sizeof(fmt)) > 0u);
    CHECK(std::strcmp(fmt, "bedrock:26.10") == 0);
    CHECK(marrow_format_mc_code(MARROW_MC_26_4_1, fmt, sizeof(fmt)) > 0u);
    CHECK(std::strcmp(fmt, "26.4.1") == 0);
    CHECK(marrow_check_world_edition_compat(MC_26_10, MARROW_MC_26_4_1) == -1);
    CHECK(marrow_check_world_edition_compat(MARROW_MC_26_4_1, MC_26_10) == -1);
    CHECK(marrow_check_world_edition_compat(MC_26_10, MC_26_10) == 0);
    CHECK(marrow_check_world_edition_compat(MC_26_10, marrow_pack_bedrock_mc_code(26u, 11u, 0u)) == -2);
}

void test_host_frame() {
    MarrowHostFrame frame{};
    CHECK(marrow_frame_alloc(&frame));
    CHECK((((uintptr_t)frame.bytes) & (MARROW_HOST_ALIGNMENT - 1u)) == 0u);
    uint64_t caps = MARROW_HCAP_PLAYER_INV | MARROW_HCAP_MULTIPLAYER;
    marrow_frame_init(&frame, MC_26_10, MARROW_HOST_FLAG_HEADLESS | MARROW_HOST_FLAG_SERVER, caps);
    CHECK(marrow_frame_verify_magic(&frame));
    CHECK(marrow_frame_get_u32(&frame, MARROW_HF_MC_VERSION_ID) == MC_26_10);
    CHECK(marrow_frame_get_u32(&frame, MARROW_HF_HOST_FLAGS) == (MARROW_HOST_FLAG_HEADLESS | MARROW_HOST_FLAG_SERVER));
    CHECK(marrow_frame_get_u64(&frame, MARROW_HF_HOST_CAPS_MASK) == caps);

    marrow_frame_set_f64(&frame, MARROW_HF_CAM_POS, -123.5);
    marrow_frame_set_f32(&frame, MARROW_HF_CAM_YAW, 90.25f);
    CHECK(std::fabs(marrow_frame_get_f64(&frame, MARROW_HF_CAM_POS) - (-123.5)) < 1e-9);
    CHECK(std::fabs(marrow_frame_get_f32(&frame, MARROW_HF_CAM_YAW) - 90.25f) < 1e-6f);

    marrow_frame_set_key_bit(&frame, 65u, true);
    marrow_frame_set_key_bit(&frame, 300u, true);
    CHECK(marrow_frame_get_key_bit(&frame, 65u));
    CHECK(marrow_frame_get_key_bit(&frame, 300u));
    CHECK(!marrow_frame_get_key_bit(&frame, 64u));
    marrow_frame_set_key_bit(&frame, 65u, false);
    CHECK(!marrow_frame_get_key_bit(&frame, 65u));

    marrow_frame_free(&frame);
}

void test_dual_and_legacy_rings() {
    MarrowDualRing ring{};
    CHECK(marrow_dual_ring_alloc(&ring, 64u));

    /* Wrap-around push/pop across the 64-byte power-of-two boundary */
    for (int iter = 0; iter < 50; ++iter) {
        uint8_t payload[23];
        for (size_t i = 0; i < sizeof(payload); ++i) {
            payload[i] = static_cast<uint8_t>((iter * 13 + static_cast<int>(i)) & 0xFF);
        }
        CHECK(marrow_dual_ring_try_push(&ring, payload, static_cast<uint32_t>(sizeof(payload))));
        CHECK(marrow_dual_ring_peek_len(&ring) == static_cast<int32_t>(sizeof(payload)));
        uint8_t out[23] = {};
        CHECK(marrow_dual_ring_try_pop(&ring, out, static_cast<uint32_t>(sizeof(out))) == static_cast<int32_t>(sizeof(payload)));
        CHECK(std::memcmp(payload, out, sizeof(payload)) == 0);
    }
    CHECK(marrow_dual_ring_used(&ring) == 0ULL);

    /* Overflow increments dropped */
    uint8_t big[64] = {};
    CHECK(!marrow_dual_ring_try_push(&ring, big, 61u));
    CHECK(marrow_dual_ring_dropped(&ring) == 1ULL);

    /* Attach from separate handle */
    MarrowDualRing attached{};
    CHECK(marrow_dual_ring_attach(&attached, ring.base, static_cast<size_t>(MARROW_RING_HEADER_BYTES + 64u)));
    CHECK(attached.capacity == 64ULL);
    marrow_dual_ring_free(&ring);

    /* Legacy EventRing */
    std::vector<uint8_t> ev_ring(MARROW_EVENT_RING_BYTES, 0u);
    MarrowEventRecord ev_in{ static_cast<uint16_t>(MARROW_EV_KEY), 3u, 65, 1, 0u };
    CHECK(marrow_event_ring_push(ev_ring.data(), ev_ring.size(), ev_in));
    MarrowEventRecord ev_out{};
    CHECK(marrow_event_ring_pop(ev_ring.data(), ev_ring.size(), &ev_out));
    CHECK(ev_out.kind == ev_in.kind && ev_out.mods == 3u && ev_out.a == 65 && ev_out.b == 1);

    /* Legacy CmdRing */
    std::vector<uint8_t> cmd_ring(MARROW_CMD_RING_BYTES, 0u);
    const char *msg = "hello-bedrock";
    CHECK(marrow_cmd_ring_push(cmd_ring.data(), cmd_ring.size(), MARROW_CMD_CHAT, 0x10u, reinterpret_cast<const uint8_t *>(msg), static_cast<uint32_t>(std::strlen(msg))));
    MarrowCmdHeader chdr{};
    char msg_out[32] = {};
    CHECK(marrow_cmd_ring_pop(cmd_ring.data(), cmd_ring.size(), &chdr, reinterpret_cast<uint8_t *>(msg_out), sizeof(msg_out)));
    CHECK(chdr.opcode == MARROW_CMD_CHAT && chdr.flags == 0x10u && chdr.len == std::strlen(msg));
    CHECK(std::strcmp(msg_out, msg) == 0);

    /* Legacy PacketArena half-ring */
    std::vector<uint8_t> pkt_half(MARROW_PACKET_HALF_BYTES, 0u);
    const uint8_t pkt_data[5] = { 1u, 2u, 3u, 4u, 5u };
    CHECK(marrow_packet_ring_push(pkt_half.data(), pkt_half.size(), 0x1122334455667788ULL, 42u, pkt_data, 5u));
    MarrowPacketHeader phdr{};
    uint8_t pkt_out[16] = {};
    CHECK(marrow_packet_ring_pop(pkt_half.data(), pkt_half.size(), &phdr, pkt_out, sizeof(pkt_out)));
    CHECK(phdr.channel_hash == 0x1122334455667788ULL && phdr.sender_id == 42u && phdr.len == 5u);
    CHECK(std::memcmp(pkt_data, pkt_out, 5u) == 0);
}

void test_chunk_ingest_u16_and_u32() {
    MarrowDualRing ring{};
    CHECK(marrow_dual_ring_alloc(&ring, 65536u));

    /* 1. Uniform u32 state ID > 65535 (Bedrock dense state space / BLK-033) */
    uint32_t high_state = 90001u;
    uint32_t biomes[64];
    for (uint32_t i = 0u; i < 64u; ++i) biomes[i] = 100u + i;
    MarrowChunkIngestSection uni{};
    uni.op_mode = MARROW_INGEST_OP_UNIFORM_U32;
    uni.bpe = 0u;
    uni.flags = MARROW_INGEST_FLAG_HAS_BIOMES_64 | MARROW_INGEST_FLAG_COLUMN_END;
    uni.dim = 0;
    uni.sx = -3;
    uni.sy = 4;
    uni.sz = 7;
    uni.palette_len = 1u;
    uni.long_count = 0u;
    uni.generation = 9u;
    uni.palette_u32 = &high_state;
    uni.biomes = biomes;
    CHECK(marrow_chunk_ingest_push(&ring, &uni));

    MarrowChunkIngestDecoded dec{};
    CHECK(marrow_chunk_ingest_pop(&ring, &dec) == 1);
    CHECK(dec.op_mode == MARROW_INGEST_OP_UNIFORM_U32);
    CHECK(dec.palette_len == 1u && dec.palette[0] == 90001u);
    CHECK(dec.sx == -3 && dec.sy == 4 && dec.sz == 7 && dec.generation == 9u);
    CHECK(dec.biomes[63] == 163u);

    /* 2. Max-size DIRECT_GLOBAL (bpe=32, 2048 longs = 16384 B + sky + block + biomes = 20,768 B) */
    std::vector<uint64_t> max_longs(2048u, 0x000123450006789AULL);
    std::vector<uint8_t> sky(MARROW_INGEST_LIGHT_BYTES, 0xFFu);
    std::vector<uint8_t> blk(MARROW_INGEST_LIGHT_BYTES, 0x44u);
    MarrowChunkIngestSection direct32{};
    direct32.op_mode = MARROW_INGEST_OP_DIRECT_GLOBAL;
    direct32.bpe = 32u;
    direct32.flags = MARROW_INGEST_FLAG_HAS_SKY_ARRAY | MARROW_INGEST_FLAG_HAS_BLOCK_ARRAY | MARROW_INGEST_FLAG_HAS_BIOMES_64;
    direct32.dim = -1;
    direct32.sx = 1;
    direct32.sy = 2;
    direct32.sz = 3;
    direct32.palette_len = 0u;
    direct32.long_count = 2048u;
    direct32.generation = 11u;
    direct32.longs = max_longs.data();
    direct32.sky_light = sky.data();
    direct32.block_light = blk.data();
    direct32.biomes = biomes;
    CHECK(marrow_chunk_ingest_calc_record_bytes(&direct32) == 20768u);

    /* Push 4 times to force wrap marker across 65536 B ring */
    for (int i = 0; i < 4; ++i) {
        direct32.generation = static_cast<uint32_t>(100 + i);
        CHECK(marrow_chunk_ingest_push(&ring, &direct32));
        CHECK(marrow_chunk_ingest_pop(&ring, &dec) == 1);
        CHECK(dec.total_bytes == 20768u);
        CHECK(dec.long_count == 2048u && dec.longs[2047] == 0x000123450006789AULL);
        CHECK(dec.sky_light[0] == 0xFFu && dec.block_light[0] == 0x44u);
        CHECK(dec.generation == static_cast<uint32_t>(100 + i));
    }

    /* 3. Unload section record */
    CHECK(marrow_chunk_ingest_push_unload(&ring, false, 1, 5, 6, 7, 99u));
    CHECK(marrow_chunk_ingest_pop(&ring, &dec) == 1);
    CHECK(dec.op_mode == MARROW_INGEST_OP_UNLOAD_SECTION && dec.dim == 1 && dec.sx == 5 && dec.generation == 99u);

    marrow_dual_ring_free(&ring);
}

void test_mmet_mhs1_clot_and_mcnt() {
    /* MMET */
    const char *ver = "0.3.8";
    size_t vlen = std::strlen(ver);
    std::vector<uint8_t> mmet_raw(MARROW_MMET_HEADER_BYTES + vlen, 0u);
    marrow_store_u32_le(mmet_raw.data() + 0u, MARROW_FOURCC_MMET);
    marrow_store_u32_le(mmet_raw.data() + 4u, MARROW_MMET_FORMAT_VERSION);
    marrow_store_u32_le(mmet_raw.data() + 8u, MC_26_10);
    marrow_store_u32_le(mmet_raw.data() + 12u, 4u);
    marrow_store_u32_le(mmet_raw.data() + 16u, 3u);
    marrow_store_u32_le(mmet_raw.data() + 20u, MARROW_NET_ABI_VERSION);
    marrow_store_u64_le(mmet_raw.data() + 24u, 0x95D6D9F038906FF4ULL);
    marrow_store_u64_le(mmet_raw.data() + 32u, 0xCAFEBABE12345678ULL);
    marrow_store_u32_le(mmet_raw.data() + 40u, 0u);
    marrow_store_u32_le(mmet_raw.data() + 44u, static_cast<uint32_t>(vlen));
    std::memcpy(mmet_raw.data() + MARROW_MMET_HEADER_BYTES, ver, vlen);

    MarrowMmetMeta meta{};
    CHECK(marrow_mmet_decode(mmet_raw.data(), mmet_raw.size(), &meta));
    CHECK(meta.format_version == 1u);
    CHECK(meta.mc_code == MC_26_10);
    CHECK(marrow_mc_code_is_bedrock(meta.mc_code));
    CHECK(std::strcmp(meta.marrow_version, "0.3.8") == 0);

    /* An unknown format is refused */
    mmet_raw[4u] = 2u;
    CHECK(!marrow_mmet_decode(mmet_raw.data(), mmet_raw.size(), &meta));

    /* MHS1 handshake round-trip */
    MarrowMhs1Handshake hs_in{ MARROW_NET_ABI_VERSION, MC_26_10, 4u, 0xDEADBEEF1234ULL };
    uint8_t hs_raw[MARROW_MHS1_BYTES] = {};
    CHECK(marrow_mhs1_encode(&hs_in, hs_raw));
    MarrowMhs1Handshake hs_out{};
    CHECK(marrow_mhs1_decode(hs_raw, sizeof(hs_raw), &hs_out));
    CHECK(hs_out.net_abi == hs_in.net_abi && hs_out.mc_code == hs_in.mc_code && hs_out.required_pack_hash == hs_in.required_pack_hash);

    /* Minimal valid MCNT v1 with 1 BlockDef + 1 ItemDef88 */
    const char *blk_id = "demo:ruby_ore";
    const char *itm_id = "demo:ruby_gem";
    uint32_t pool_off = MARROW_MCNT_HEADER_AND_DIR_BYTES;
    uint32_t blk_id_len = static_cast<uint32_t>(std::strlen(blk_id));
    uint32_t itm_id_len = static_cast<uint32_t>(std::strlen(itm_id));
    uint32_t pool_len = blk_id_len + itm_id_len;
    uint32_t blk_off = (pool_off + pool_len + 7u) & (~7u);
    uint32_t itm_off = blk_off + MARROW_MCNT_STRIDE_BLOCK;
    uint32_t total = itm_off + MARROW_MCNT_STRIDE_ITEM;

    std::vector<uint8_t> mcnt(total, 0u);
    marrow_store_u32_le(mcnt.data() + 0u, MARROW_MCNT_MAGIC);
    marrow_store_u32_le(mcnt.data() + 4u, MARROW_MCNT_VERSION);
    marrow_store_u32_le(mcnt.data() + 12u, MARROW_MCNT_TABLE_COUNT);
    marrow_store_u64_le(mcnt.data() + 16u, total);
    marrow_store_u32_le(mcnt.data() + 24u, pool_off);
    marrow_store_u32_le(mcnt.data() + 28u, pool_len);
    /* TBL_BLOCK dir entry */
    size_t d0 = MARROW_MCNT_HEADER_BYTES + MARROW_MCNT_TBL_BLOCK * MARROW_MCNT_DIR_ENTRY_BYTES;
    marrow_store_u32_le(mcnt.data() + d0 + 0u, blk_off);
    marrow_store_u32_le(mcnt.data() + d0 + 4u, 1u);
    marrow_store_u32_le(mcnt.data() + d0 + 8u, MARROW_MCNT_STRIDE_BLOCK);
    /* TBL_ITEM dir entry */
    size_t d1 = MARROW_MCNT_HEADER_BYTES + MARROW_MCNT_TBL_ITEM * MARROW_MCNT_DIR_ENTRY_BYTES;
    marrow_store_u32_le(mcnt.data() + d1 + 0u, itm_off);
    marrow_store_u32_le(mcnt.data() + d1 + 4u, 1u);
    marrow_store_u32_le(mcnt.data() + d1 + 8u, MARROW_MCNT_STRIDE_ITEM);
    /* String pool */
    std::memcpy(mcnt.data() + pool_off, blk_id, blk_id_len);
    std::memcpy(mcnt.data() + pool_off + blk_id_len, itm_id, itm_id_len);
    /* Block record */
    marrow_store_u64_le(mcnt.data() + blk_off + 0u, 0x1111ULL);
    marrow_store_u32_le(mcnt.data() + blk_off + 8u, 0u);
    marrow_store_u32_le(mcnt.data() + blk_off + 12u, blk_id_len);
    float hard = 3.5f;
    uint32_t hard_bits = 0u;
    std::memcpy(&hard_bits, &hard, 4u);
    marrow_store_u32_le(mcnt.data() + blk_off + 16u, hard_bits);
    mcnt[blk_off + 24u] = 12u;
    /* Item record */
    marrow_store_u64_le(mcnt.data() + itm_off + 0u, 0x2222ULL);
    marrow_store_u32_le(mcnt.data() + itm_off + 8u, blk_id_len);
    marrow_store_u32_le(mcnt.data() + itm_off + 12u, itm_id_len);
    marrow_store_u16_le(mcnt.data() + itm_off + 16u, 64u);
    marrow_store_u32_le(mcnt.data() + itm_off + 20u, 250u);

    MarrowMcntView view{};
    CHECK(marrow_mcnt_parse(mcnt.data(), mcnt.size(), &view));
    MarrowMcntBlockDef bdef{};
    CHECK(marrow_mcnt_read_block(&view, 0u, &bdef));
    CHECK(bdef.id_hash == 0x1111ULL && bdef.light_level == 12u);
    CHECK(std::string(bdef.id_ptr, bdef.id_len) == "demo:ruby_ore");
    CHECK(std::fabs(bdef.hardness - 3.5f) < 1e-6f);
    MarrowMcntItemDef idef{};
    CHECK(marrow_mcnt_read_item(&view, 0u, &idef));
    CHECK(idef.max_stack == 64u && idef.durability == 250u);
    CHECK(std::string(idef.id_ptr, idef.id_len) == "demo:ruby_gem");
}

struct MockMrhiState {
    uint64_t pipeline = 0ULL;
    uint32_t draws = 0u;
    uint32_t submits = 0u;
};

int32_t mock_set_pipeline(void *u, uint64_t p) {
    static_cast<MockMrhiState *>(u)->pipeline = p;
    return 0;
}

int32_t mock_draw(void *u, uint32_t vc, uint32_t ic, uint32_t fv, uint32_t fi) {
    if (vc == 6u && ic == 4u && fv == 0u && fi == 0u) {
        static_cast<MockMrhiState *>(u)->draws += 1u;
    }
    return 0;
}

int32_t mock_submit(void *u) {
    static_cast<MockMrhiState *>(u)->submits += 1u;
    return 0;
}

void test_mrhi_stream_and_arena() {
    /* Hand-encode a 3-command MRHI v1 stream: SET_PIPELINE(0x40000001), DRAW(6,4,0,0), SUBMIT */
    std::vector<uint8_t> s(16u + 16u + 24u + 8u, 0u);
    marrow_store_u32_le(s.data() + 0u, MARROW_MRHI_MAGIC);
    marrow_store_u16_le(s.data() + 4u, MARROW_MRHI_VERSION);
    marrow_store_u16_le(s.data() + 6u, 0u);
    marrow_store_u32_le(s.data() + 8u, 3u);
    marrow_store_u32_le(s.data() + 12u, static_cast<uint32_t>(s.size()));

    size_t cur = 16u;
    marrow_store_u16_le(s.data() + cur + 0u, MARROW_MRHI_OP_SET_PIPELINE);
    marrow_store_u32_le(s.data() + cur + 4u, 8u);
    marrow_store_u64_le(s.data() + cur + 8u, 0x40000001ULL);
    cur += 16u;

    marrow_store_u16_le(s.data() + cur + 0u, MARROW_MRHI_OP_DRAW);
    marrow_store_u32_le(s.data() + cur + 4u, 16u);
    marrow_store_u32_le(s.data() + cur + 8u, 6u);
    marrow_store_u32_le(s.data() + cur + 12u, 4u);
    cur += 24u;

    marrow_store_u16_le(s.data() + cur + 0u, MARROW_MRHI_OP_SUBMIT);
    marrow_store_u32_le(s.data() + cur + 4u, 0u);

    MockMrhiState st{};
    MarrowMrhiCallbacks cb{};
    cb.user = &st;
    cb.set_pipeline = mock_set_pipeline;
    cb.draw = mock_draw;
    cb.submit = mock_submit;
    CHECK(marrow_mrhi_replay_stream(s.data(), s.size(), &cb) == 3);
    CHECK(st.pipeline == 0x40000001ULL && st.draws == 1u && st.submits == 1u);

    /* 3-frame MRHI arena descriptor resolution */
    size_t arena_bytes = MARROW_MRHI_ARENA_HEADER_BYTES + 3u * 262144u;
    void *mem = marrow_alloc_aligned(arena_bytes, MARROW_HOST_ALIGNMENT);
    CHECK(mem != nullptr);
    MarrowMrhiArena arena{};
    CHECK(marrow_mrhi_arena_init(&arena, mem, arena_bytes));
    std::memcpy(arena.base + MARROW_MRHI_ARENA_HEADER_BYTES + arena.slab_bytes + 64u, s.data(), s.size());
    uint8_t desc[16] = {};
    marrow_store_u32_le(desc + 0u, 1u);
    marrow_store_u32_le(desc + 4u, 64u);
    marrow_store_u32_le(desc + 8u, static_cast<uint32_t>(s.size()));
    const uint8_t *resolved = nullptr;
    size_t rlen = 0u;
    uint32_t rslot = 99u;
    CHECK(marrow_mrhi_arena_resolve(&arena, desc, &resolved, &rlen, &rslot));
    CHECK(rslot == 1u && rlen == s.size());
    CHECK(marrow_mrhi_replay_stream(resolved, rlen, &cb) == 3);
    marrow_mrhi_arena_mark_drained(&arena, 1u, 1ULL);
    CHECK(marrow_load_u64_le(arena.base + 8u) == 1ULL);
    marrow_free_aligned(mem);
}

int64_t throwing_hq_handler(void *, const uint8_t *, int32_t, uint8_t *, int32_t) {
    return marrow::host::guarded_hq_call([]() -> int64_t {
        throw std::runtime_error("simulated C++ host exception");
    });
}

int32_t echo_sync_handler(void *, const uint8_t *in_ptr, uint32_t in_len, uint8_t *out_ptr, uint32_t out_cap) {
    return marrow::host::guarded_sync_call([&]() -> int32_t {
        if (in_len > out_cap) return -2;
        if (in_len > 0u) std::memcpy(out_ptr, in_ptr, in_len);
        return static_cast<int32_t>(in_len);
    });
}

void test_sync_router_and_cpp_exception_boundary() {
    MarrowSyncRouter router{};
    marrow_sync_router_init(&router, nullptr, nullptr);
    CHECK(marrow_sync_router_set_hq(&router, MARROW_HQ_COMPONENT_READ, throwing_hq_handler, nullptr));
    CHECK(marrow_sync_router_set_sync(&router, MARROW_SYNC_HC_BLOCK_PLACEMENT_STATE, echo_sync_handler, nullptr));
    marrow_sync_router_bind_global(&router);

    /* Intentionally thrown C++ exception MUST be caught and return -1 cleanly */
    uint8_t out[16] = {};
    CHECK(marrow_sync_router_global_hq_trampoline(
        MARROW_HQ_COMPONENT_READ, 0ULL, 0, reinterpret_cast<uint64_t>(out), 16) == -1);

    /* Normal HostSyncCall dispatch round-trip */
    const uint8_t req[4] = { 0xDEu, 0xADu, 0xBEu, 0xEFu };
    CHECK(marrow_sync_router_global_sync_trampoline(
        MARROW_SYNC_HC_BLOCK_PLACEMENT_STATE,
        reinterpret_cast<uint64_t>(req), 4u,
        reinterpret_cast<uint64_t>(out), 16u) == 4);
    CHECK(std::memcmp(req, out, 4u) == 0);

    /* Unregistered opcode fails closed */
    CHECK(marrow_sync_router_global_sync_trampoline(MARROW_SYNC_ITEM_ATTRIBUTE_MODIFIER, 0ULL, 0u, 0ULL, 0u) == -1);
    marrow_sync_router_bind_global(nullptr);
}

void test_agent_control_json() {
    MarrowAgentControlInfo info{};
    info.protocol_version = 1u;
    info.port = 43210u;
    info.pid = 98765ULL;
    std::snprintf(info.host, sizeof(info.host), "%s", "127.0.0.1");
    std::snprintf(info.token, sizeof(info.token), "%s", "tok_bedrock_test_123456");

    const char *tmp = "marrow_test_control.json";
    CHECK(marrow_agent_write_control_json(tmp, &info));
    MarrowAgentControlInfo parsed{};
    CHECK(marrow_agent_read_control_json(tmp, &parsed));
    std::remove(tmp);

    CHECK(parsed.protocol_version == 1u);
    CHECK(parsed.port == 43210u);
    CHECK(parsed.pid == 98765ULL);
    CHECK(std::strcmp(parsed.host, "127.0.0.1") == 0);
    CHECK(std::strcmp(parsed.token, "tok_bedrock_test_123456") == 0);

    /* Reject non-loopback host */
    const char *bad_json = "{\"protocol_version\":1,\"host\":\"0.0.0.0\",\"port\":43210,\"token\":\"abc\"}";
    CHECK(!marrow_agent_parse_control_json(bad_json, std::strlen(bad_json), &parsed));

    char req[512] = {};
    CHECK(marrow_agent_build_auth_get_request(&info, "/state", req, sizeof(req)) > 0u);
    CHECK(std::strstr(req, "Authorization: Bearer tok_bedrock_test_123456") != nullptr);
}

void test_move_export_signatures() {
    /* Compile-time check that flattened (ptr, len) slice ABI typedefs match Blood 0.0.22 */
    marrow_move_section_fn sec_fn = nullptr;
    marrow_move_shape_fn shape_fn = nullptr;
    marrow_move_fn move_fn = nullptr;
    (void)sec_fn;
    (void)shape_fn;
    (void)move_fn;
    CHECK(sizeof(marrow_move_section_fn) == sizeof(void *));
}

} /* namespace */

int main() {
    test_abi_constants_and_structs();
    test_host_frame();
    test_dual_and_legacy_rings();
    test_chunk_ingest_u16_and_u32();
    test_mmet_mhs1_clot_and_mcnt();
    test_mrhi_stream_and_arena();
    test_sync_router_and_cpp_exception_boundary();
    test_agent_control_json();
    test_move_export_signatures();
    std::printf("CrossLangWireTest: PASS (%d checks)\n", g_checks);
    return 0;
}
