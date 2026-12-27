/* End-to-End Integration Test Suite for Marrow Standalone Bedrock Host.
 *
 * Verifies:
 * 1. IDA byte-pattern scanner + RIP-relative resolver + bedrock_sigs.toml parser
 * 2. Live x86_64 inline detour + trampoline + vtable hook install/uninstall
 * 3. DenseBlockRemapper (FNV-1a u32 > 65535), XZY->YZX + 2-layer waterlogging,
 *    ChunkIngestRing u32 op_modes 4/5/6 (> 256 unique states), MBF1/MBX1 tables
 * 4. Bedrock LE disk NBT, 8-byte level.dat, VarInt/ZigZag network NBT, MCP1 <-> mUserData
 * 5. LoginPacket clientData JWT "MarrowProto": 1 negotiation, vanilla safety (0 packets),
 *    0x2FF MRWP custom binary framing, xxh64 parity
 * 6. MBPK v1 + MBCT v1 decoding + virtual BP/RP directory staging & world_packs JSON
 * 7. Non-blocking OS UDP sideband loopback through MLN1 lossy_net rings
 * 8. Authenticated loopback Agent HTTP server (401 invalid token, 200 valid Bearer token)
 * 9. LIVE `marrow.dll` end-to-end execution via BedrockHostRuntime + InMemoryBdsPlatformSpi:
 *    - ABI_SCHEMA_HASH + Bedrock version code, and a pack fused for Java is refused
 *    - 0 traps across HOOK_INIT, REGISTER_CONTENT, WORLD_LOAD, SERVER_TICK, CHUNK_LOAD,
 *      PLAYER_JOIN, XP_ORB, ENTITY_SPAWN, NET_C2S, WORLD_SAVE, SHUTDOWN
 *    - Live HTTP GET /state (200 OK, edition=bedrock, trap_count=0)
 *    - Vanilla-safety S2C broadcast gate (MarrowProto peer receives packet, vanilla gets 0)
 *    - Entity CUSTOM_DATA persistence across simulated BDS restart
 */

#include "marrow/bedrock/agent_http_server.hpp"
#include "marrow/bedrock/bds_platform_spi.hpp"
#include "marrow/bedrock/bedrock_host_runtime.hpp"
#include "marrow/bedrock/block_remapper.hpp"
#include "marrow/bedrock/client_atmosphere.hpp"
#include "marrow/bedrock/engine_block.hpp"
#include "marrow/bedrock/hook_engine.hpp"
#include "marrow/bedrock/image_codec.hpp"
#include "marrow/bedrock/jwt_proto.hpp"
#include "marrow/bedrock/mbpk_loader.hpp"
#include "marrow/bedrock/nbt_codec.hpp"
#include "marrow/bedrock/sig_scanner.hpp"
#include "marrow/bedrock/udp_sideband.hpp"

#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <iostream>
#include <string>
#include <vector>

#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
#else
#include <arpa/inet.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>
#endif

namespace fs = std::filesystem;
using namespace marrow::bedrock;

namespace {

int g_pass = 0;
int g_fail = 0;

#define EXPECT(cond)                                                                      \
    do {                                                                                  \
        if (cond) {                                                                       \
            ++g_pass;                                                                     \
        } else {                                                                          \
            ++g_fail;                                                                     \
            std::fprintf(stderr, "FAIL [%s:%d]: %s\n", __FILE__, __LINE__, #cond);        \
        }                                                                                 \
    } while (0)

/* ---- Test 1: sig_scanner & bedrock_sigs.toml ---- */
void test_sig_scanner_and_toml() {
    const uint8_t hay[] = {
        0x90, 0x48, 0x89, 0x5C, 0x24, 0x08, 0x57, 0x48, 0x83, 0xEC, 0x20, 0xC3,
        0x48, 0x89, 0x5C, 0x24, 0x10, 0x57, 0x48, 0x83, 0xEC, 0x20, 0xC3
    };
    auto pat = compile_ida_pattern("48 89 5C 24 ? 57 48 83 EC 20");
    EXPECT(pat.has_value() && pat->valid());
    const uint8_t *first = scan_bytes(hay, sizeof(hay), *pat);
    EXPECT(first == hay + 1);
    auto all = scan_bytes_all(hay, sizeof(hay), *pat);
    EXPECT(all.size() == 2u && all[0] == 1u && all[1] == 12u);

    /* RIP-relative displacement test */
    uint8_t rip_code[8] = {0xE8, 0x10, 0x00, 0x00, 0x00, 0x90, 0x90, 0x90};
    uintptr_t disp_addr = reinterpret_cast<uintptr_t>(rip_code + 1);
    EXPECT(resolve_rip_relative(disp_addr) == disp_addr + 4u + 0x10u);

    /* Load repository bedrock_sigs.toml if present */
    fs::path sigs_path = fs::path(__FILE__).parent_path().parent_path() / "bedrock_sigs.toml";
    SigTable tbl{};
    std::string err;
    EXPECT(load_sigs_toml_file(sigs_path.string(), tbl, err));
    EXPECT(tbl.schema_version == 1u);
    EXPECT(tbl.find("win_bds", BEDROCK_HOST_SIGS_VERSION, "level_tick") != nullptr);
    EXPECT(tbl.find("win_gdk", BEDROCK_HOST_SIGS_VERSION, "level_tick") != nullptr);
}

/* ---- Test 2: Live x86_64 inline detour + trampoline + vtable hook ---- */
#if defined(_MSC_VER)
__declspec(noinline)
#else
__attribute__((noinline))
#endif
int sample_target_fn(int a, int b) {
    /* Ensure prologue + body is >= 24 bytes so inline 14-byte jump always fits safely. */
    volatile int x = a + 3;
    volatile int y = b * 2;
    volatile int z = (x ^ y) + a + b;
    return static_cast<int>(z - (x ^ y));
}

using SampleFn = int (*)(int, int);
SampleFn g_orig_sample_fn = nullptr;
std::atomic<int> g_detour_hits{0};

int sample_detour_fn(int a, int b) {
    g_detour_hits.fetch_add(1, std::memory_order_relaxed);
    return g_orig_sample_fn(a, b) + 1000;
}

struct SampleVtableObj {
    virtual ~SampleVtableObj() = default;
    virtual int compute(int v) { return v + 7; }
};

using VtableComputeFn = int (*)(SampleVtableObj *, int);
VtableComputeFn g_orig_vtable_compute = nullptr;

int vtable_compute_detour(SampleVtableObj *self, int v) {
    return g_orig_vtable_compute(self, v) + 500;
}

void test_hook_engine() {
    EXPECT(sample_target_fn(4, 5) == 9);
    {
        HookManager hm;
        std::string err;
        uintptr_t tramp = 0;
        bool ok = hm.install_inline(
            reinterpret_cast<uintptr_t>(&sample_target_fn),
            reinterpret_cast<uintptr_t>(&sample_detour_fn),
            &tramp, err
        );
        EXPECT(ok);
        if (ok) {
            g_orig_sample_fn = reinterpret_cast<SampleFn>(tramp);
            EXPECT(sample_target_fn(4, 5) == 1009);
            EXPECT(g_detour_hits.load() == 1);
            EXPECT(hm.active_count() == 1u);
        }
    }
    /* RAII destructor must have restored the original bytes cleanly */
    EXPECT(sample_target_fn(4, 5) == 9);

    /* Vtable hook test (dispatch via volatile base pointer so /O2 cannot devirtualize) */
    SampleVtableObj obj;
    SampleVtableObj *volatile vptr = &obj;
    EXPECT(vptr->compute(10) == 17);
    void **vtable = *reinterpret_cast<void ***>(&obj);
    /* Slot 0 is virtual destructor on MSVC/Itanium (0+1 on Itanium); probe slot 1 on MSVC or 2 on Itanium */
#ifdef _MSC_VER
    const size_t compute_slot = 1u;
#else
    const size_t compute_slot = 2u;
#endif
    {
        HookManager hm;
        std::string err;
        void *orig = nullptr;
        bool ok = hm.install_vtable(&vtable[compute_slot],
                                    reinterpret_cast<void *>(&vtable_compute_detour),
                                    &orig, err);
        EXPECT(ok);
        if (ok) {
            g_orig_vtable_compute = reinterpret_cast<VtableComputeFn>(orig);
            EXPECT(vptr->compute(10) == 517);
        }
    }
    EXPECT(vptr->compute(10) == 17);
}

/* ---- Test 3: DenseBlockRemapper, XZY->YZX, 2-layer waterlogging, u32 ChunkIngestRing ---- */
void test_block_remapper_and_chunk_ingest() {
    DenseBlockRemapper remapper;
    EXPECT(remapper.count() == 1u); /* State 0 = minecraft:air */

    /* Register FNV-1a-style 32-bit runtime IDs well above 65535 */
    constexpr uint32_t WATER_RID = 0x91A2B3C4u;
    constexpr uint32_t STONE_RID = 0xDEADBEEFu;
    constexpr uint32_t KELP_RID  = 0x70012345u;

    uint32_t d_stone = remapper.register_state(STONE_RID, "minecraft:stone", MBF1_SOLID | MBF1_OPAQUE);
    uint32_t d_kelp_dry = remapper.register_state(KELP_RID, "minecraft:kelp", MBF1_REPLACEABLE);
    uint32_t d_kelp_wet = remapper.register_state(KELP_RID, "minecraft:kelp", MBF1_WATERLOGGED | MBF1_LIQUID, 0u, true);
    EXPECT(d_stone == 1u && d_kelp_dry == 2u && d_kelp_wet == 3u);

    /* XZY -> YZX + 2-layer waterlogging transposition */
    uint32_t layer0_xzy[4096]{};
    uint32_t layer1_xzy[4096]{};
    /* Place stone at (x=3, y=5, z=7) and waterlogged kelp at (x=1, y=2, z=3) */
    layer0_xzy[(3u << 8) | (7u << 4) | 5u] = STONE_RID;
    layer0_xzy[(1u << 8) | (3u << 4) | 2u] = KELP_RID;
    layer1_xzy[(1u << 8) | (3u << 4) | 2u] = WATER_RID;

    uint32_t out_yzx[4096]{};
    transcode_bedrock_subchunk_xzy_to_yzx(remapper, layer0_xzy, layer1_xzy, WATER_RID, out_yzx);
    EXPECT(out_yzx[(5u << 8) | (7u << 4) | 3u] == d_stone);
    EXPECT(out_yzx[(2u << 8) | (3u << 4) | 1u] == d_kelp_wet);

    /* Test all three u32 ingest modes (UNIFORM_U32=4, INDIRECT_U32=5, DIRECT_GLOBAL=2 bpe=32 for >256 states) */
    MarrowDualRing ring{};
    EXPECT(marrow_dual_ring_alloc(&ring, 256ULL * 1024ULL));

    /* 1. Uniform u32 (> 65535 state ID) */
    uint32_t uniform_yzx[4096];
    for (int i = 0; i < 4096; ++i) uniform_yzx[i] = 70001u;
    EXPECT(push_yzx_u32_section_to_ingest_ring(&ring, 0, 1, 2, 3, 10u, 0u, uniform_yzx, nullptr, nullptr, nullptr));
    MarrowChunkIngestDecoded dec{};
    EXPECT(marrow_chunk_ingest_pop(&ring, &dec) == 1);
    EXPECT(dec.op_mode == MARROW_INGEST_OP_UNIFORM_U32 && dec.palette[0] == 70001u);

    /* 2. Indirect u32 */
    EXPECT(push_yzx_u32_section_to_ingest_ring(&ring, 0, 1, 2, 3, 11u, 0u, out_yzx, nullptr, nullptr, nullptr));
    EXPECT(marrow_chunk_ingest_pop(&ring, &dec) == 1);
    EXPECT(dec.op_mode == MARROW_INGEST_OP_INDIRECT_U32 && dec.palette_len == 3u);

    /* 3. Direct u32 (> 256 unique states with values > 65535 + sky/block light + biomes -> 20,768 B max path!) */
    uint32_t direct_yzx[4096];
    for (uint32_t i = 0; i < 4096u; ++i) direct_yzx[i] = 70000u + (i % 300u);
    uint8_t sky[2048];
    uint8_t blk[2048];
    uint32_t biomes[64];
    std::memset(sky, 0xFF, sizeof(sky));
    std::memset(blk, 0x33, sizeof(blk));
    for (uint32_t i = 0; i < 64u; ++i) biomes[i] = i + 1u;
    EXPECT(push_yzx_u32_section_to_ingest_ring(&ring, 0, 4, 5, 6, 12u, 0u, direct_yzx, sky, blk, biomes));
    EXPECT(marrow_chunk_ingest_pop(&ring, &dec) == 1);
    EXPECT(dec.op_mode == MARROW_INGEST_OP_DIRECT_GLOBAL && dec.bpe >= 17u);

    /* MBF1 table check */
    auto mbf1 = remapper.build_mbf1_table();
    EXPECT(mbf1.size() == 12u + remapper.count() * 4u);
    EXPECT(marrow_load_u32_le(mbf1.data()) == FOURCC_MBF1);
    EXPECT(std::strcmp(DenseBlockRemapper::mbx1_class_name(MBX1_TRAIT_DOOR), "net.minecraft.world.level.block.DoorBlock") == 0);

    marrow_dual_ring_free(&ring);
}

/* ---- Test 4: Bedrock LE NBT, level.dat, Network VarInt NBT, MCP1 <-> mUserData ---- */
void test_nbt_and_mcp1() {
    NbtCompound root;
    root["LevelName"] = NbtValue::make_string("MarrowBedrockTest");
    root["RandomSeed"] = NbtValue::make_long(-123456789012345LL);
    root["StorageVersion"] = NbtValue::make_int(10);

    auto disk = encode_bedrock_disk_nbt(root);
    auto dec_disk = decode_bedrock_disk_nbt(disk.data(), disk.size());
    EXPECT(dec_disk.has_value());
    EXPECT(std::get<std::string>(dec_disk->at("LevelName").data) == "MarrowBedrockTest");
    EXPECT(std::get<int64_t>(dec_disk->at("RandomSeed").data) == -123456789012345LL);

    auto ldat = encode_bedrock_level_dat(10u, root);
    uint32_t ver = 0;
    NbtCompound dec_ldat;
    EXPECT(decode_bedrock_level_dat(ldat.data(), ldat.size(), ver, dec_ldat));
    EXPECT(ver == 10u && std::get<int32_t>(dec_ldat.at("StorageVersion").data) == 10);

    auto net = encode_bedrock_network_nbt(root);
    auto dec_net = decode_bedrock_network_nbt(net.data(), net.size());
    EXPECT(dec_net.has_value());
    EXPECT(std::get<int64_t>(dec_net->at("RandomSeed").data) == -123456789012345LL);

    /* Lossless MCP1 inside Bedrock ItemStack::mUserData preserving vanilla tags */
    NbtCompound existing;
    existing["Damage"] = NbtValue::make_int(12);
    const uint8_t mcp1[8] = {'M', 'C', 'P', '1', 0x01, 0x02, 0x03, 0x04};
    auto ud = wrap_mcp1_in_bedrock_userdata(mcp1, sizeof(mcp1), &existing);
    auto extracted = extract_mcp1_from_bedrock_userdata(ud.data(), ud.size());
    EXPECT(extracted.has_value() && extracted->size() == sizeof(mcp1));
    EXPECT(std::memcmp(extracted->data(), mcp1, sizeof(mcp1)) == 0);
    auto dec_ud = decode_bedrock_disk_nbt(ud.data(), ud.size());
    EXPECT(dec_ud.has_value() && std::get<int32_t>(dec_ud->at("Damage").data) == 12);
}

/* ---- Test 5: JWT MarrowProto negotiation & vanilla-safe custom packet framing ---- */
void test_jwt_and_custom_packet() {
    std::string vanilla_json = "{\"ClientRandomId\":12345,\"DeviceOS\":7}";
    std::string vanilla_jwt = build_client_jwt("{\"alg\":\"ES384\"}", vanilla_json);
    EXPECT(parse_marrow_proto_from_client_jwt(vanilla_jwt) == 0u);

    std::string marrow_json = inject_marrow_proto_into_client_json(vanilla_json, 1u);
    std::string marrow_jwt = build_client_jwt("{\"alg\":\"ES384\"}", marrow_json);
    EXPECT(parse_marrow_proto_from_client_jwt(marrow_jwt) == 1u);

    const uint8_t msg[] = {0xDE, 0xAD, 0xBE, 0xEF, 0x42};
    uint64_t ch = marrow_id_hash("xptome:sync");
    auto framed = encode_custom_packet_frame(ch, msg, sizeof(msg), 3u);
    auto dec = decode_custom_packet_frame(framed.data(), framed.size());
    EXPECT(dec.has_value() && dec->channel_hash == ch && dec->flags == 3u && dec->payload.size() == sizeof(msg));
    EXPECT(std::memcmp(dec->payload.data(), msg, sizeof(msg)) == 0);
}

/* ---- Test 6: MBPK v1 + MBCT v1 decode & BP/RP virtual staging ---- */
void test_mbpk_and_mbct(const fs::path &tmp_root) {
    /* Construct valid MBPK v1 binary matching packages/game/bedrock_pack/lib.blood */
    const std::string bp_uuid = "11111111-2222-5333-8444-555555555555";
    const std::string rp_uuid = "66666666-7777-5888-8999-aaaaaaaaaaaa";
    const std::string path0 = "manifest.json";
    const std::string body0 = "{\"format_version\":2}";
    const std::string path1 = "texts/en_US.lang";
    const std::string body1 = "tile.test.name=Test\n";

    std::vector<uint8_t> pool;
    auto append_pool = [&](const std::string &s) -> uint32_t {
        uint32_t off = static_cast<uint32_t>(pool.size());
        pool.insert(pool.end(), s.begin(), s.end());
        return off;
    };
    uint32_t bp_off = append_pool(bp_uuid);
    uint32_t rp_off = append_pool(rp_uuid);
    uint32_t p0_off = append_pool(path0);
    uint32_t b0_off = append_pool(body0);
    uint32_t p1_off = append_pool(path1);
    uint32_t b1_off = append_pool(body1);

    std::vector<uint8_t> raw(MBPK_HEADER_BYTES + 2u * MBPK_ENTRY_BYTES, 0u);
    raw.insert(raw.end(), pool.begin(), pool.end());

    marrow_store_u32_le(raw.data() + 0u, FOURCC_MBPK);
    marrow_store_u32_le(raw.data() + 4u, MBPK_VERSION);
    marrow_store_u32_le(raw.data() + 8u, 1u);  /* bp_cnt */
    marrow_store_u32_le(raw.data() + 12u, 1u); /* rp_cnt */
    marrow_store_u32_le(raw.data() + 16u, bp_off);
    marrow_store_u32_le(raw.data() + 20u, rp_off);
    marrow_store_u32_le(raw.data() + 24u, static_cast<uint32_t>(raw.size()));
    marrow_store_u32_le(raw.data() + 28u, 0u);

    uint8_t *e0 = raw.data() + MBPK_HEADER_BYTES;
    marrow_store_u32_le(e0 + 0u, MBPK_KIND_BP);
    marrow_store_u32_le(e0 + 4u, p0_off);
    marrow_store_u32_le(e0 + 8u, static_cast<uint32_t>(path0.size()));
    marrow_store_u32_le(e0 + 12u, b0_off);
    marrow_store_u32_le(e0 + 16u, static_cast<uint32_t>(body0.size()));

    uint8_t *e1 = raw.data() + MBPK_HEADER_BYTES + MBPK_ENTRY_BYTES;
    marrow_store_u32_le(e1 + 0u, MBPK_KIND_RP);
    marrow_store_u32_le(e1 + 4u, p1_off);
    marrow_store_u32_le(e1 + 8u, static_cast<uint32_t>(path1.size()));
    marrow_store_u32_le(e1 + 12u, b1_off);
    marrow_store_u32_le(e1 + 16u, static_cast<uint32_t>(body1.size()));

    VirtualPackMount mount{};
    std::string err;
    EXPECT(decode_mbpk_v1(raw.data(), raw.size(), mount, err));
    EXPECT(mount.bp_uuid == bp_uuid && mount.rp_uuid == rp_uuid);
    EXPECT(mount.bp_files.size() == 1u && mount.rp_files.size() == 1u);

    std::string bp_dir, rp_dir;
    fs::path stage = tmp_root / "packs_stage";
    EXPECT(materialize_virtual_packs_to_dir(mount, stage.string(), bp_dir, rp_dir, err));
    EXPECT(fs::exists(fs::path(bp_dir) / "manifest.json"));
    EXPECT(fs::exists(fs::path(rp_dir) / "texts" / "en_US.lang"));
    EXPECT(write_world_pack_activation_json((tmp_root / "world_packs").string(), bp_uuid, rp_uuid, err));
    EXPECT(fs::exists(tmp_root / "world_packs" / "world_behavior_packs.json"));
    EXPECT(fs::exists(tmp_root / "world_packs" / "world_resource_packs.json"));
}

/* ---- Test 7: Loopback UDP Sideband MLN1 ---- */
void test_udp_sideband() {
    UdpSideband a, b;
    std::string err;
    EXPECT(a.open("127.0.0.1", 0u, err));
    EXPECT(b.open("127.0.0.1", 0u, err));
    a.register_peer(7u, 0x7F000001u, b.bound_port());
    b.register_peer(9u, 0x7F000001u, a.bound_port());

    MarrowDualRing a_rx{}, a_tx{}, b_rx{}, b_tx{};
    EXPECT(marrow_dual_ring_alloc(&a_rx, 16384u) && marrow_dual_ring_alloc(&a_tx, 16384u));
    EXPECT(marrow_dual_ring_alloc(&b_rx, 16384u) && marrow_dual_ring_alloc(&b_tx, 16384u));

    const uint8_t ping[] = {'P', 'I', 'N', 'G', '!'};
    auto rec = UdpSideband::encode_mln1_data(MLN1_TX_SEND, 1u, 7u, 0x1122334455667788ULL, ping, sizeof(ping));
    EXPECT(marrow_dual_ring_try_push(&a_tx, rec.data(), static_cast<uint32_t>(rec.size())));

    EXPECT(a.poll(&a_rx, &a_tx, 1u) >= 1u);
    size_t got = 0;
    for (int i = 0; i < 50 && got == 0; ++i) {
        got = b.poll(&b_rx, &b_tx, 1u);
    }
    EXPECT(got >= 1u);

    uint8_t rx_buf[128]{};
    int32_t n = marrow_dual_ring_try_pop(&b_rx, rx_buf, sizeof(rx_buf));
    EXPECT(n == static_cast<int32_t>(MLN1_DATA_HDR_BYTES + sizeof(ping)));
    EXPECT(marrow_load_u32_le(rx_buf + 0u) == MLN1_MAGIC);
    EXPECT(marrow_load_u32_le(rx_buf + 8u) == 9u);
    EXPECT(std::memcmp(rx_buf + MLN1_DATA_HDR_BYTES, ping, sizeof(ping)) == 0);

    marrow_dual_ring_free(&a_rx);
    marrow_dual_ring_free(&a_tx);
    marrow_dual_ring_free(&b_rx);
    marrow_dual_ring_free(&b_tx);
}

/* Helper: simple raw HTTP GET to 127.0.0.1:<port> */
std::string http_get_loopback(uint16_t port, const std::string &path, const std::string &bearer) {
#ifdef _WIN32
    WSADATA wsa{};
    WSAStartup(MAKEWORD(2, 2), &wsa);
    SOCKET s = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (s == INVALID_SOCKET) return {};
#else
    int s = socket(AF_INET, SOCK_STREAM, 0);
    if (s < 0) return {};
#endif
    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(port);
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK);
    if (connect(s, reinterpret_cast<const sockaddr *>(&addr), sizeof(addr)) != 0) {
#ifdef _WIN32
        closesocket(s);
#else
        close(s);
#endif
        return {};
    }
    std::string req = "GET " + path + " HTTP/1.1\r\nHost: 127.0.0.1\r\n";
    if (!bearer.empty()) req += "Authorization: Bearer " + bearer + "\r\n";
    req += "Connection: close\r\n\r\n";
    send(s, req.data(), static_cast<int>(req.size()), 0);

    std::string resp;
    char buf[1024];
    for (;;) {
        int n = recv(s, buf, sizeof(buf), 0);
        if (n <= 0) break;
        resp.append(buf, static_cast<size_t>(n));
    }
#ifdef _WIN32
    closesocket(s);
#else
    close(s);
#endif
    return resp;
}

/* ---- Test 8: Authenticated Loopback Agent HTTP Server ---- */
void test_agent_http(const fs::path &tmp_root) {
    AgentHttpServer srv;
    AgentHttpCallbacks cb{};
    cb.get_state_json = []() { return "{\"ok\":true,\"edition\":\"bedrock\"}"; };
    std::string err;
    fs::path gdir = tmp_root / "agent_http_game";
    EXPECT(srv.start(gdir.string(), 0u, std::move(cb), err));
    EXPECT(srv.port() != 0u && srv.token().size() == 64u);

    /* Unauthenticated & wrong-token requests must get 401 */
    std::string r_unauth = http_get_loopback(srv.port(), "/state", "");
    EXPECT(r_unauth.find("401") != std::string::npos);
    std::string r_bad = http_get_loopback(srv.port(), "/state", "0000000000000000");
    EXPECT(r_bad.find("401") != std::string::npos);

    /* Read token back from control.json and verify 200 OK */
    MarrowAgentControlInfo info{};
    EXPECT(marrow_agent_read_control_json(srv.control_json_path().c_str(), &info));
    EXPECT(info.port == srv.port());
    std::string r_ok = http_get_loopback(static_cast<uint16_t>(info.port), "/state", info.token);
    EXPECT(r_ok.find("200 OK") != std::string::npos);
    EXPECT(r_ok.find("\"edition\":\"bedrock\"") != std::string::npos);

    srv.stop();
}

/* A pack whose MMET record names a Java version is refused, and the message says how to fix it. */
void test_java_pack_is_refused(const fs::path &tmp_root, const std::string &runtime_dll,
                               const std::vector<std::string> &clot_paths) {
    if (runtime_dll.empty() || clot_paths.empty()) return;
    std::ifstream in(clot_paths[0], std::ios::binary);
    std::vector<uint8_t> clot((std::istreambuf_iterator<char>(in)), std::istreambuf_iterator<char>());
    const uint8_t *mmet = nullptr;
    size_t mmet_len = 0;
    EXPECT(marrow_clot_find_bin_subtable(clot.data(), clot.size(), MARROW_FOURCC_MMET, &mmet, &mmet_len));
    if (mmet == nullptr) return;
    marrow_store_u32_le(clot.data() + (mmet - clot.data()) + 8, MARROW_MC_26_4_1);
    const fs::path java_clot = tmp_root / "java.clot";
    std::ofstream(java_clot, std::ios::binary)
        .write(reinterpret_cast<const char *>(clot.data()), static_cast<std::streamsize>(clot.size()));

    InMemoryBdsPlatformSpi spi((tmp_root / "java_world").string(), 1ULL);
    BedrockHostRuntime rt(spi);
    BedrockHostConfig cfg{};
    cfg.marrow_lib_path = runtime_dll;
    cfg.game_dir = (tmp_root / "java_game").string();
    cfg.clot_paths = {java_clot.string()};
    cfg.enable_agent_http = false;
    std::string err;
    EXPECT(!rt.start(cfg, err));
    EXPECT(err.find("Java 26.4.1") != std::string::npos);
}

/* ---- Test 9: LIVE marrow.dll End-to-End BedrockHostRuntime Test ---- */
void test_live_marrow_runtime(const fs::path &tmp_root, const std::string &runtime_dll,
                              const std::vector<std::string> &clot_paths) {
    if (runtime_dll.empty()) {
        std::printf("[info] MARROW_TEST_RUNTIME_DLL not set; skipping live marrow.dll sub-test\n");
        return;
    }
    fs::path game_dir = tmp_root / "live_game";
    fs::path world_dir = tmp_root / "live_world";
    std::error_code ec;
    fs::create_directories(game_dir, ec);
    fs::create_directories(world_dir, ec);

    {
        InMemoryBdsPlatformSpi spi(world_dir.string(), 0x12345678ULL);
        BedrockHostRuntime rt(spi);

        BedrockHostConfig cfg{};
        cfg.marrow_lib_path = runtime_dll;
        cfg.game_dir = game_dir.string();
        cfg.world_dir = world_dir.string();
        cfg.clot_paths = clot_paths;
        cfg.is_server = true;
        cfg.headless = true;
        cfg.enable_agent_http = true;
        cfg.enable_udp_sideband = true;

        std::string err;
        bool started = rt.start(cfg, err);
        if (!started) {
            std::fprintf(stderr, "live start failed: %s\n", err.c_str());
        }
        EXPECT(started);
        if (!started) return;

        /* Verify HostFrame Bedrock metadata & 0 traps */
        EXPECT(marrow_frame_get_u32(&rt.host_frame(), MARROW_HF_MC_VERSION_ID) == BEDROCK_HOST_MC_CODE);
        EXPECT(rt.stats().last_trap_count == 0u);

        /* Verify live loopback HTTP /state and /bench return 200 OK with edition=bedrock and trap_count=0 */
        std::string http_resp = http_get_loopback(rt.agent_http_port(), "/state", rt.agent_http_token());
        EXPECT(http_resp.find("200 OK") != std::string::npos);
        EXPECT(http_resp.find("\"edition\":\"bedrock\"") != std::string::npos);
        EXPECT(http_resp.find("\"trap_count\":0") != std::string::npos);

        std::string bench_resp = http_get_loopback(rt.agent_http_port(), "/bench", rt.agent_http_token());
        EXPECT(bench_resp.find("200 OK") != std::string::npos);
        EXPECT(bench_resp.find("\"edition\":\"bedrock\"") != std::string::npos);
        EXPECT(bench_resp.find("\"mods\":[") != std::string::npos);

        /* Verify strict .marrow/dev path confinement for mod_reload */
        EXPECT(BedrockHostRuntime::is_safe_dev_rel_path("vitals.dll"));
        EXPECT(BedrockHostRuntime::is_safe_dev_rel_path("sub/mod_a.so"));
        EXPECT(!BedrockHostRuntime::is_safe_dev_rel_path("../escape.dll"));
        EXPECT(!BedrockHostRuntime::is_safe_dev_rel_path("/abs/mod.dll"));
        EXPECT(!BedrockHostRuntime::is_safe_dev_rel_path("C:\\abs\\mod.dll"));
        EXPECT(!BedrockHostRuntime::is_safe_dev_rel_path("evil.exe"));
        std::string bad_reload_err;
        EXPECT(!rt.reload_mod_slot(0u, "../escape.dll", bad_reload_err));
        EXPECT(!bad_reload_err.empty());

        /* Join 1 MarrowProto=1 client (positioned facing a stone wall at z=10) and 1 vanilla client */
        BedrockPlayerState p_marrow{};
        p_marrow.entity_id = 101ULL;
        p_marrow.name = "MarrowClient";
        p_marrow.dim = 0;
        p_marrow.x = 4.5; p_marrow.y = 64.0; p_marrow.z = 2.5;
        p_marrow.yaw = 0.0f; p_marrow.pitch = 0.0f;
        p_marrow.health = 20.0f; p_marrow.max_health = 20.0f;
        std::string marrow_jwt = build_client_jwt("{\"alg\":\"ES384\"}", "{\"MarrowProto\":1}");
        spi.fire_player_join(p_marrow, marrow_jwt);

        BedrockPlayerState p_vanilla{};
        p_vanilla.entity_id = 202ULL;
        p_vanilla.name = "VanillaConsole";
        std::string vanilla_jwt = build_client_jwt("{\"alg\":\"ES384\"}", "{\"DeviceOS\":11}");
        spi.fire_player_join(p_vanilla, vanilla_jwt);

        EXPECT(spi.peer_supports_marrow_proto(101ULL));
        EXPECT(!spi.peer_supports_marrow_proto(202ULL));

        /* Persist entity CUSTOM_DATA before restart */
        const uint8_t blob[] = {'C', 'L', 'M', 'P', 1, 2, 3, 4};
        EXPECT(spi.set_entity_custom_data(9001ULL, "clumps", blob, sizeof(blob)));

        /* Ingest a high-runtime-ID Bedrock subchunk with a solid stone wall at z=10, y=64..79 */
        uint32_t stone_dense = rt.block_remapper().register_state(0x88776655u, "minecraft:stone", MBF1_SOLID | MBF1_OPAQUE);
        EXPECT(stone_dense == 1u);
        uint32_t layer0[4096]{};
        for (int lx = 0; lx < 16; ++lx) {
            for (int ly = 0; ly < 16; ++ly) {
                layer0[(lx << 8) | (10 << 4) | ly] = 0x88776655u;
            }
        }
        rt.on_chunk_subchunk_loaded(0, 0, 4, 0, 1u, layer0, nullptr, 0u);
        EXPECT(rt.stats().chunks_ingested == 1u);

        for (uint64_t t = 1; t <= 5; ++t) {
            spi.fire_tick(t, 0);
        }
        EXPECT(rt.stats().server_ticks == 5u);

        /* If a grapple .clot is mounted, prove full live gameplay round-trip:
         * fire_item_action("grapple:grappling_hook") -> WorldRead.raycast_shapes hits stone wall ->
         * cancels vanilla use -> pushes CMD_ENTITY_SYNC(RT_SYNC_PLAYER_LOCOMOTION) -> pulls player +Z! */
        auto has_clot_named = [&](const char *needle) {
            for (const auto &cp : clot_paths) {
                if (cp.find(needle) != std::string::npos) return true;
            }
            return false;
        };
        const bool has_grapple_clot = has_clot_named("grapple");
        const bool has_clumps_clot  = has_clot_named("clumps");
        const bool has_rch_clot     = has_clot_named("rightclickharvest");
        const bool has_tm_clot      = has_clot_named("torchmaster");

        if (has_grapple_clot) {
            uint64_t hook_hash = marrow_id_hash("grapple:grappling_hook");
            bool cancelled = spi.fire_item_action(101ULL, 0, hook_hash, 0u, 0u, 0, 0, 0, -1, 0ULL, 0u);
            EXPECT(cancelled);
            EXPECT(rt.stats().item_actions == 1u);
            auto p_after_fire = spi.get_player(101ULL);
            EXPECT(p_after_fire.has_value());
            if (p_after_fire.has_value()) {
                EXPECT(p_after_fire->vz > 0.5 && p_after_fire->vy > 0.05 && p_after_fire->vz <= 1.9);
            }
            /* Step another server tick and verify grapple keeps pulling player toward wall */
            spi.set_player_motion(101ULL, 0.0, 0.0, 0.0);
            spi.fire_tick(6u, 0);
            auto p_after_tick = spi.get_player(101ULL);
            EXPECT(p_after_tick.has_value() && p_after_tick->vz > 0.5);
            /* Re-clicking releases the latch cleanly */
            bool rel_cancelled = spi.fire_item_action(101ULL, 0, hook_hash, 0u, 0u, 0, 0, 0, -1, 0ULL, 0u);
            EXPECT(rel_cancelled);
            EXPECT(rt.stats().last_trap_count == 0u);
        }

        /* Clumps live merge-on-spawn + instant batched pickup + orb despawn. */
        if (has_clumps_clot) {
            BedrockXpOrb orbA{};
            orbA.orb_id = 6001ULL;
            orbA.dim = 0;
            orbA.x = 5.0; orbA.y = 64.0; orbA.z = 5.0;
            orbA.value = 7;
            orbA.count = 1;
            orbA.age = 10;
            orbA.health = 5;
            spi.state().upsert_xp_orb(orbA);

            BedrockXpOrb incoming{};
            incoming.orb_id = 0ULL;
            incoming.dim = 0;
            incoming.x = 5.1; incoming.y = 64.0; incoming.z = 5.1;
            incoming.value = 13;
            incoming.count = 1;
            bool merged = spi.fire_xp_orb(1u /*XP_ORB_EV_TRY_MERGE_SPAWN*/, 0, 0ULL, orbA, &incoming);
            EXPECT(merged);

            auto orbA_after = spi.get_xp_orb(6001ULL);
            EXPECT(orbA_after.has_value() && !orbA_after->removed);
            auto p_before_xp = spi.get_player(101ULL);
            int32_t xp_before = p_before_xp.has_value() ? p_before_xp->xp_total : 0;

            bool pickup_cancel = spi.fire_xp_orb(3u /*XP_ORB_EV_PICKUP*/, 0, 101ULL, *orbA_after, nullptr);
            EXPECT(pickup_cancel);
            auto p_after_xp = spi.get_player(101ULL);
            EXPECT(p_after_xp.has_value() && p_after_xp->xp_total == xp_before + 20);
            auto orbA_gone = spi.get_xp_orb(6001ULL);
            EXPECT(orbA_gone.has_value() && orbA_gone->removed);
            EXPECT(rt.stats().last_trap_count == 0u);
        } else {
            BedrockXpOrb orb1{};
            orb1.orb_id = 5001ULL;
            orb1.value = 15;
            orb1.count = 1;
            spi.fire_xp_orb(1u, 0, 101ULL, orb1, nullptr);
            EXPECT(rt.stats().xp_orb_events == 1u);
        }

        /* RightClickHarvest mature wheat replant + loot drop + seed subtraction. */
        if (has_rch_clot) {
            constexpr uint32_t kWheat0Rid = 0x77110000u;
            constexpr uint32_t kWheat7Rid = 0x77110007u;
            uint32_t wheat0_dense = rt.block_remapper().register_plant_state(
                kWheat0Rid, "minecraft:wheat[age=0]", "minecraft:wheat",
                "minecraft:wheat_seeds", "minecraft:wheat_seeds",
                MBX1_PLANT_KIND_CROP, 0u, 7u, 0u, true, false);
            uint32_t wheat7_dense = rt.block_remapper().register_plant_state(
                kWheat7Rid, "minecraft:wheat[age=7]", "minecraft:wheat",
                "minecraft:wheat_seeds", "minecraft:wheat_seeds",
                MBX1_PLANT_KIND_CROP, 7u, 7u, wheat0_dense, true, false);
            EXPECT(wheat0_dense != 0u && wheat7_dense != 0u);

            /* Put mature wheat at (6, 65, 6) inside subchunk (0, 4, 0) and push to ChunkIngestRing. */
            layer0[(6 << 8) | (6 << 4) | 1] = kWheat7Rid;
            spi.state().set_block(0, 6, 65, 6, wheat7_dense);
            rt.on_chunk_subchunk_loaded(0, 0, 4, 0, 2u, layer0, nullptr, 0u);

            uint64_t wheat_hash = marrow_id_hash("minecraft:wheat");
            bool rch_cancel = spi.fire_block_interact(101ULL, 0, 6, 65, 6, 1u /*UP*/, 0u /*MAIN*/, 0u,
                                                      0ULL, wheat_hash, wheat7_dense);
            EXPECT(rch_cancel);
            EXPECT(spi.get_block_state(0, 6, 65, 6) == wheat0_dense);
            auto drops = spi.state().drain_recorded_loot_drops();
            bool dropped_wheat = false;
            for (const auto &d : drops) {
                if (d.item_id == "minecraft:wheat" && d.count == 1) dropped_wheat = true;
            }
            EXPECT(dropped_wheat);
            EXPECT(spi.state().swing_calls() >= 1u);
            EXPECT(rt.stats().last_trap_count == 0u);
        }

        /* Torchmaster Mega Torch blocks hostile zombie spawns, allows cows, and
         * allows zombies again once broken. */
        if (has_tm_clot) {
            uint32_t mt_dense = rt.block_remapper().register_canonical_block(0x70110001u, "torchmaster:megatorch", false);
            rt.block_remapper().register_canonical_block(0x70110002u, "torchmaster:dreadlamp", false);
            rt.block_remapper().register_canonical_block(0x70110003u, "torchmaster:feral_flare_lantern", false);
            rt.block_remapper().register_canonical_block(0x70110004u, "torchmaster:invisible_light", false);
            spi.fire_tick(7u, 0); /* Ensures MBF1/MBX1 + MRG1 + entity categories are loaded */

            uint64_t mt_hash = marrow_id_hash("torchmaster:megatorch");
            spi.state().set_block(0, 20, 65, 20, mt_dense);
            spi.fire_block_place(101ULL, 0, 20, 65, 20, 1u, 0u, 0u, mt_hash, mt_hash, mt_dense);

            bool zombie_blocked = spi.fire_entity_spawn(
                0u /*CHECK*/, 0u /*NATURAL*/, 0u /*MONSTER*/, 0u, 0, 0u,
                marrow_id_hash("minecraft:zombie"), 25.0, 65.0, 25.0);
            EXPECT(zombie_blocked);

            bool cow_blocked = spi.fire_entity_spawn(
                0u /*CHECK*/, 0u /*NATURAL*/, 1u /*CREATURE*/, (1u << 3u) | (1u << 4u), 0, 0u,
                marrow_id_hash("minecraft:cow"), 25.0, 65.0, 25.0);
            EXPECT(!cow_blocked);

            spi.state().set_block(0, 20, 65, 20, 0u);
            spi.fire_block_break(101ULL, 0, 20, 65, 20, 1u, 0u, 0u, 0ULL, mt_hash, mt_dense);

            bool zombie_after_break = spi.fire_entity_spawn(
                0u /*CHECK*/, 0u /*NATURAL*/, 0u /*MONSTER*/, 0u, 0, 0u,
                marrow_id_hash("minecraft:zombie"), 25.0, 65.0, 25.0);
            EXPECT(!zombie_after_break);
            EXPECT(rt.stats().last_trap_count == 0u);
        } else {
            spi.fire_entity_spawn(0u, 0u, 0u, 0u, 0, 0u, marrow_id_hash("minecraft:zombie"), 10.0, 64.0, 10.0);
            EXPECT(rt.stats().entity_spawn_checks == 1u);
        }

        /* Verify mod on_player_join S2C sync packets never reached vanilla player 202ULL,
         * then test explicit vanilla-safety gate on custom S2C packet sending. */
        auto join_s2c = spi.state().drain_recorded_s2c();
        for (const auto &pkt : join_s2c) {
            EXPECT(pkt.player_id == 101ULL);
        }
        const uint8_t s2c_msg[] = {1, 2, 3, 4};
        EXPECT(spi.send_custom_s2c_packet(101ULL, marrow_id_hash("marrow:test"), s2c_msg, sizeof(s2c_msg)));
        EXPECT(!spi.send_custom_s2c_packet(202ULL, marrow_id_hash("marrow:test"), s2c_msg, sizeof(s2c_msg)));
        auto sent = spi.state().drain_recorded_s2c();
        EXPECT(sent.size() == 1u && sent[0].player_id == 101ULL);

        /* Clean shutdown (BLD-001: never unloads marrow.dll) */
        spi.fire_world_save();
        rt.stop();
        EXPECT(rt.stats().last_trap_count == 0u);
    }

    /* Simulated BDS restart: verify entity CUSTOM_DATA persisted on disk */
    {
        InMemoryBdsPlatformSpi spi2(world_dir.string(), 0x12345678ULL);
        auto restored = spi2.get_entity_custom_data(9001ULL, "clumps");
        EXPECT(restored.has_value() && restored->size() == 8u);
        if (restored.has_value()) {
            EXPECT(restored->at(0) == 'C' && restored->at(7) == 4u);
        }
    }
}

/* ---- Test 9: Tier 2 Subsystems (PublishedSlot, Port/Craft, ClientVfx, Tooltip, AssetTranslator) ---- */
void test_tier2_bridges(const fs::path &tmp_root) {
    /* 9A. PublishedSlotTable: publish, hopper insert/extract, CAS reject on pending delta, drain, comparator */
    BedrockPublishedSlotTable pst;
    uint8_t pub_req[72]{}, pub_resp[40]{};
    uint64_t owner = marrow_id_hash("ember");
    uint64_t iron  = marrow_id_hash("minecraft:iron_ingot");
    marrow_store_u64_le(pub_req + 0u, owner);
    marrow_store_i32_le(pub_req + 8u, 0);
    marrow_store_i32_le(pub_req + 12u, 10);
    marrow_store_i32_le(pub_req + 16u, 64);
    marrow_store_i32_le(pub_req + 20u, -5);
    /* SlotSpec @24: item_hash=iron, count=16, limit=64, slot=0, insert_mask=0x3F, extract_mask=0x3F */
    marrow_store_u64_le(pub_req + 24u + 0u, iron);
    marrow_store_u32_le(pub_req + 24u + 32u, 16u);
    marrow_store_u32_le(pub_req + 24u + 36u, 64u);
    marrow_store_u16_le(pub_req + 24u + 40u, 0u);
    pub_req[24u + 44u] = 0x3Fu;
    pub_req[24u + 45u] = 0x3Fu;

    EXPECT(pst.handle_publish_slot(pub_req, sizeof(pub_req), pub_resp, sizeof(pub_resp)) == 40);
    EXPECT(pub_resp[32u] == BedrockPublishedSlotTable::STATUS_OK && marrow_load_u64_le(pub_resp + 0u) == 1u);
    EXPECT(pst.comparator_level(0, 10, 64, -5) >= 4u);

    /* Hopper inserts 16 more -> count becomes 32, seq becomes 2, 1 pending delta */
    EXPECT(pst.hopper_insert(0, 10, 64, -5, 1u, iron, 0u, 16u) == 16u);
    /* Re-publish before draining deltas MUST reject with STATUS_PENDING_DELTAS */
    marrow_store_u64_le(pub_req + 24u + 16u, 2u); /* expected_seq=2 */
    EXPECT(pst.handle_publish_slot(pub_req, sizeof(pub_req), pub_resp, sizeof(pub_resp)) == 40);
    EXPECT(pub_resp[32u] == BedrockPublishedSlotTable::STATUS_PENDING_DELTAS && marrow_load_u32_le(pub_resp + 36u) == 1u);

    /* Drain delta -> verifies exact 56-byte delta record */
    uint8_t drain_req[12]{}, drain_resp[8 + 56]{};
    marrow_store_u64_le(drain_req + 0u, owner);
    marrow_store_u32_le(drain_req + 8u, 1u);
    EXPECT(pst.handle_drain_deltas(drain_req, sizeof(drain_req), drain_resp, sizeof(drain_resp)) == 64);
    EXPECT(marrow_load_u32_le(drain_resp + 0u) == 1u && marrow_load_u32_le(drain_resp + 4u) == 0u);
    EXPECT(marrow_load_i32_le(drain_resp + 8u + 44u) == 16 && marrow_load_u32_le(drain_resp + 8u + 48u) == 32u);

    /* 9B. PortAndCraftBridge: vanilla container transfer + sided redstone + crafting_transmute + CRF1 */
    BedrockPortAndCraftBridge pc;
    VanillaContainerMirror src_c{}, dst_c{};
    src_c.slots.resize(2);
    src_c.slots[0] = BedrockItemStack{iron, 32, 64, 0u, {}};
    dst_c.slots.resize(2);
    pc.set_vanilla_container(0, 1, 64, 1, src_c);
    pc.set_vanilla_container(0, 2, 64, 1, dst_c);

    uint8_t xfer_req[56]{}, xfer_resp[8]{};
    marrow_store_i32_le(xfer_req + 4u, 1); marrow_store_i32_le(xfer_req + 8u, 64); marrow_store_i32_le(xfer_req + 12u, 1);
    marrow_store_i32_le(xfer_req + 20u, 2); marrow_store_i32_le(xfer_req + 24u, 64); marrow_store_i32_le(xfer_req + 28u, 1);
    marrow_store_u16_le(xfer_req + 34u, 0xFFFFu);
    marrow_store_u16_le(xfer_req + 36u, 0xFFFFu);
    marrow_store_u64_le(xfer_req + 40u, iron);
    marrow_store_u32_le(xfer_req + 52u, 12u);
    EXPECT(pc.handle_storage_transfer_ex(xfer_req, sizeof(xfer_req), xfer_resp, sizeof(xfer_resp)) == 8);
    EXPECT(static_cast<int64_t>(marrow_load_u64_le(xfer_resp)) == 12);

    uint8_t rs_req[19]{}, rs_resp[1]{};
    marrow_store_i32_le(rs_req + 4u, 5); rs_req[16u] = 2u; rs_req[17u] = 11u; rs_req[18u] = 9u;
    EXPECT(pc.handle_redstone_set_sided(rs_req, sizeof(rs_req), rs_resp, 1u) == 1 && rs_resp[0] == 1u);
    auto rs_got = pc.get_sided_redstone(0, 5, 0, 0, 2u);
    EXPECT(rs_got.first == 11u && rs_got.second == 9u);

    /* crafting_transmute: preserves input meta_id (42) onto dyed result */
    uint64_t shulker = marrow_id_hash("minecraft:shulker_box");
    uint64_t red_dye = marrow_id_hash("minecraft:red_dye");
    uint64_t red_shulker = marrow_id_hash("minecraft:red_shulker_box");
    BedrockRecipeRule tr{};
    tr.kind = BedrockRecipeRule::Kind::Transmute;
    tr.transmute_input_hash = shulker;
    tr.transmute_material_hash = red_dye;
    tr.result_hash = red_shulker;
    tr.result_count = 1;
    pc.register_recipe(tr);

    uint8_t cr_req[152]{}, cr_resp[168]{};
    cr_req[4u] = 2u; cr_req[5u] = 2u;
    marrow_store_u64_le(cr_req + 8u + 0u, shulker);
    marrow_store_i32_le(cr_req + 8u + 8u, 1);
    marrow_store_u32_le(cr_req + 8u + 12u, 42u); /* meta_id = 42 */
    marrow_store_u64_le(cr_req + 8u + 16u, red_dye);
    marrow_store_i32_le(cr_req + 8u + 24u, 1);
    EXPECT(pc.handle_match_crafting(cr_req, sizeof(cr_req), cr_resp, sizeof(cr_resp)) == 168);
    EXPECT(cr_resp[0] == 1u && marrow_load_u64_le(cr_resp + 8u) == red_shulker && marrow_load_u32_le(cr_resp + 20u) == 42u);

    /* 9C. ClientVfxBridge: particle filter intercept + poll + heightmap + biome_climate + damage/block rings */
    BedrockClientVfxBridge vfx;
    uint64_t leaf_hash = marrow_id_hash("minecraft:cherry_leaves");
    uint8_t f_req[28]{}, f_resp[1]{};
    marrow_store_u32_le(f_req + 0u, 3u); /* mod_slot 3 */
    f_req[4u] = 2u; /* INTERCEPT */
    f_req[5u] = 1u; /* ANIMATE_TICK */
    marrow_store_u16_le(f_req + 6u, 1u);
    marrow_store_u64_le(f_req + 20u, leaf_hash);
    EXPECT(vfx.handle_set_particle_filter(f_req, sizeof(f_req), f_resp, 1u) == 1 && f_resp[0] == 1u);
    EXPECT(vfx.on_vanilla_particle(leaf_hash, 0ULL, 0ULL, 0, 12u, 0xFFAABBFFu, 1u, 1.0, 70.0, 2.0, 0.0, -0.1, 0.0));

    uint8_t poll_req[8]{}, poll_resp[4 + 96]{};
    marrow_store_u32_le(poll_req + 0u, 3u);
    marrow_store_u32_le(poll_req + 4u, 1u);
    EXPECT(vfx.handle_poll_intercepted_particles(poll_req, 8u, poll_resp, sizeof(poll_resp)) == 100);
    EXPECT(marrow_load_u32_le(poll_resp) == 1u && marrow_load_u64_le(poll_resp + 4u + 8u) == leaf_hash);

    vfx.set_heightmap(0, 12, -8, 0u, 73);
    uint8_t hm_req[16]{}, hm_resp[5]{};
    marrow_store_i32_le(hm_req + 4u, 12); marrow_store_i32_le(hm_req + 8u, -8); hm_req[12u] = 0u;
    EXPECT(vfx.handle_heightmap_y(hm_req, 16u, hm_resp, 5u) == 5 && hm_resp[0] == 1u && marrow_load_i32_le(hm_resp + 1u) == 73);

    uint8_t bc_req[16]{}, bc_resp[41]{};
    EXPECT(vfx.handle_biome_climate_at(bc_req, 16u, bc_resp, 41u) == 41 && bc_resp[0] == 1u && marrow_load_i32_le(bc_resp + 9u) == 63);

    /* 9D. TooltipBridge (HQ 14..22) */
    BedrockTooltipBridge tt;
    tt.begin_session(iron, 0u, 5u, 1u, 0, 2, 100, 50, 0u);
    uint8_t tt_ctx[56]{};
    EXPECT(tt.handle_tooltip_context(tt_ctx, 56) == 56 && marrow_load_u64_le(tt_ctx) == iron);
    std::string line_txt = "Stored: 420 XP";
    std::vector<uint8_t> line_req(8u + line_txt.size(), 0u);
    marrow_store_u32_le(line_req.data(), 0xFF55FF55u);
    marrow_store_u16_le(line_req.data() + 6u, static_cast<uint16_t>(line_txt.size()));
    std::memcpy(line_req.data() + 8u, line_txt.data(), line_txt.size());
    uint8_t ok1[1]{};
    EXPECT(tt.handle_tooltip_add_line(line_req.data(), static_cast<int32_t>(line_req.size()), ok1, 1) == 1 && ok1[0] == 1u);
    auto sess = tt.end_session();
    EXPECT(sess.lines.size() == 1u && sess.lines[0].text == line_txt);

    /* 9E. AssetTranslator: Bedrock TGA -> PNG auto-transcoding, en_US.lang -> JSON & MLC2, MRB1, block_class_name */
    fs::path fake_rp = tmp_root / "fake_bedrock_rp";
    fs::create_directories(fake_rp / "textures" / "blocks");
    fs::create_directories(fake_rp / "texts");
    /* Write a 2x2 uncompressed 32-bit TGA for stone.tga */
    std::vector<uint8_t> tga(18u + 16u, 0u);
    tga[2] = 2u; tga[12] = 2u; tga[14] = 2u; tga[16] = 32u; tga[17] = 0x20u;
    for (int i = 0; i < 4; ++i) { tga[18 + i * 4 + 0] = 120; tga[18 + i * 4 + 1] = 120; tga[18 + i * 4 + 2] = 120; tga[18 + i * 4 + 3] = 255; }
    {
        std::ofstream ofs(fake_rp / "textures" / "blocks" / "stone.tga", std::ios::binary);
        ofs.write(reinterpret_cast<const char *>(tga.data()), static_cast<std::streamsize>(tga.size()));
    }
    {
        std::ofstream ofs(fake_rp / "texts" / "en_US.lang", std::ios::binary);
        ofs << "tile.stone.name=Stone\nitem.grapple:grappling_hook.name=Grappling Hook\n";
    }

    BedrockAssetTranslator assets;
    assets.set_vanilla_rp_dir(fake_rp.string());

    /* Query Java canonical minecraft:textures/block/stone.png -> automatically reads stone.tga and returns valid PNG! */
    std::string req_id = "minecraft:textures/block/stone.png";
    std::vector<uint8_t> rd_req(16u + req_id.size(), 0u);
    rd_req[0] = 1u; /* CLIENT domain */
    marrow_store_u16_le(rd_req.data() + 2u, static_cast<uint16_t>(req_id.size()));
    marrow_store_u32_le(rd_req.data() + 12u, 4096u);
    std::memcpy(rd_req.data() + 16u, req_id.data(), req_id.size());
    std::vector<uint8_t> rd_resp(4096u, 0u);
    int64_t rrc = assets.handle_read_resource(rd_req.data(), static_cast<int32_t>(rd_req.size()),
                                              rd_resp.data(), static_cast<int32_t>(rd_resp.size()));
    EXPECT(rrc > 28 && rd_resp[20] == 137u && rd_resp[21] == 'P' && rd_resp[22] == 'N' && rd_resp[23] == 'G');

    /* MLC2 + MRB1 + semantic_block_class_name */
    auto lang_map = BedrockAssetTranslator::parse_bedrock_lang_to_java_keys("tile.stone.name=Stone\nitem.grapple:grappling_hook.name=Grappling Hook\n");
    EXPECT(lang_map["block.minecraft.stone"] == "Stone");
    EXPECT(lang_map["item.grapple.grappling_hook"] == "Grappling Hook");
    auto mlc2 = BedrockAssetTranslator::encode_mlc2_single_locale("en_us", lang_map);
    EXPECT(mlc2.size() > 48u && marrow_load_u32_le(mlc2.data()) == 0x32434C4Du);

    Mrb1RecipeEntry me{};
    me.id = 7u; me.kind = 1u; me.result_hash = iron; me.result_count = 1;
    me.ingredients = {{shulker}};
    auto mrb1 = BedrockAssetTranslator::encode_mrb1_recipes({me});
    EXPECT(mrb1.size() == 24u + 36u + 8u + 8u && marrow_load_u32_le(mrb1.data()) == 0x3142524Du);

    EXPECT(BedrockAssetTranslator::semantic_block_class_name("minecraft:chest") == "net.minecraft.world.level.block.ChestBlock");
    EXPECT(BedrockAssetTranslator::semantic_block_class_name("minecraft:oak_stairs") == "net.minecraft.world.level.block.StairBlock");
}

void test_brarchive_png_decode_and_icon_resolver(const fs::path &tmp_root) {
    /* 1. Pure-C++ PNG encode -> RFC 1951 DEFLATE decode round-trip. */
    constexpr uint32_t W = 17u, H = 13u;
    std::vector<uint8_t> src(W * H * 4u, 0u);
    for (uint32_t y = 0; y < H; ++y) {
        for (uint32_t x = 0; x < W; ++x) {
            size_t o = (static_cast<size_t>(y) * W + x) * 4u;
            src[o + 0u] = static_cast<uint8_t>((x * 15u + y * 3u) & 255u);
            src[o + 1u] = static_cast<uint8_t>((y * 19u + 7u) & 255u);
            src[o + 2u] = static_cast<uint8_t>(((x ^ y) * 11u) & 255u);
            src[o + 3u] = static_cast<uint8_t>((x == 0u && y == 0u) ? 0u : 255u);
        }
    }
    auto png = encode_png_rgba8(W, H, src.data());
    EXPECT(png.size() > 32u);
    uint32_t dw = 0u, dh = 0u;
    std::vector<uint8_t> dst;
    EXPECT(decode_png_rgba8(png.data(), png.size(), dw, dh, dst));
    EXPECT(dw == W && dh == H && dst == src);

    /* 2. Synthetic Bedrock 26.71 .brarchive archive build + list + read + icon resolver. */
    auto build_brarchive = [](const std::vector<std::pair<std::string, std::vector<uint8_t>>> &entries) {
        std::vector<uint8_t> out;
        out.resize(16u + entries.size() * 256u, 0u);
        marrow_store_u64_le(out.data() + 0u, BedrockAssetTranslator::BRARCHIVE_MAGIC);
        marrow_store_u32_le(out.data() + 8u, static_cast<uint32_t>(entries.size()));
        marrow_store_u32_le(out.data() + 12u, 1u);
        uint32_t rel_off = 0u;
        for (size_t i = 0; i < entries.size(); ++i) {
            uint8_t *slot = out.data() + 16u + i * 256u;
            const auto &name = entries[i].first;
            const auto &data = entries[i].second;
            slot[0] = static_cast<uint8_t>(std::min<size_t>(name.size(), 247u));
            std::memcpy(slot + 1u, name.data(), slot[0]);
            marrow_store_u32_le(slot + 248u, rel_off);
            marrow_store_u32_le(slot + 252u, static_cast<uint32_t>(data.size()));
            out.insert(out.end(), data.begin(), data.end());
            rel_off += static_cast<uint32_t>(data.size());
        }
        return out;
    };

    /* Create a 16x16 red icon for apple.png/apple_golden.png and a 16x16 cyan icon for grapple:grappling_hook. */
    std::vector<uint8_t> apple_rgba(16u * 16u * 4u, 0u);
    std::vector<uint8_t> hook_rgba(16u * 16u * 4u, 0u);
    for (size_t i = 0; i < 256u; ++i) {
        apple_rgba[i * 4u + 0u] = 220u; apple_rgba[i * 4u + 1u] = 30u; apple_rgba[i * 4u + 2u] = 45u; apple_rgba[i * 4u + 3u] = 255u;
        hook_rgba[i * 4u + 0u] = 20u;   hook_rgba[i * 4u + 1u] = 210u; hook_rgba[i * 4u + 2u] = 240u; hook_rgba[i * 4u + 3u] = 255u;
    }
    auto apple_png = encode_png_rgba8(16u, 16u, apple_rgba.data());
    auto hook_png = encode_png_rgba8(16u, 16u, hook_rgba.data());
    std::string item_tex_json = "{\"texture_data\":{\"apple\":{\"textures\":\"textures/items/apple\"},\"apple_golden\":{\"textures\":\"textures/items/apple_golden\"}}}";

    fs::path fake_rp = tmp_root / "brarchive_rp";
    std::error_code ec;
    fs::create_directories(fake_rp / "__brarchive" / "textures", ec);
    {
        auto items_arc = build_brarchive({{"apple.png", apple_png}, {"apple_golden.png", apple_png}});
        std::ofstream ofs(fake_rp / "__brarchive" / "textures" / "items.brarchive", std::ios::binary);
        ofs.write(reinterpret_cast<const char *>(items_arc.data()), static_cast<std::streamsize>(items_arc.size()));
    }
    {
        std::vector<uint8_t> jbytes(item_tex_json.begin(), item_tex_json.end());
        auto tex_arc = build_brarchive({{"item_texture.json", jbytes}});
        std::ofstream ofs(fake_rp / "__brarchive" / "textures.brarchive", std::ios::binary);
        ofs.write(reinterpret_cast<const char *>(tex_arc.data()), static_cast<std::streamsize>(tex_arc.size()));
    }

    std::vector<std::string> names;
    EXPECT(BedrockAssetTranslator::list_brarchive_entries((fake_rp / "__brarchive" / "textures" / "items.brarchive").string(), names));
    EXPECT(names.size() == 2u && names[0] == "apple.png");
    std::vector<uint8_t> extracted;
    EXPECT(BedrockAssetTranslator::read_brarchive_entry((fake_rp / "__brarchive" / "textures" / "items.brarchive").string(), "apple.png", extracted));
    EXPECT(extracted == apple_png);

    BedrockAssetTranslator assets;
    assets.set_vanilla_rp_dir(fake_rp.string());

    /* Register a virtual pack mod icon (grapple:grappling_hook) and resolve both mod + vanilla icons! */
    VirtualPackMount vpm{};
    vpm.rp_files.push_back(VirtualPackEntry{"textures/items/grapple/grappling_hook.png", hook_png});
    assets.register_virtual_pack_icons(vpm);

    uint32_t iw = 0u, ih = 0u;
    std::vector<uint8_t> irgba;
    EXPECT(assets.resolve_item_icon_rgba8(marrow_id_hash("grapple:grappling_hook"), iw, ih, irgba));
    EXPECT(iw == 16u && ih == 16u && irgba[0] == 20u && irgba[1] == 210u && irgba[2] == 240u);

    EXPECT(assets.resolve_item_icon_rgba8(marrow_id_hash("minecraft:apple"), iw, ih, irgba));
    EXPECT(iw == 16u && ih == 16u && irgba[0] == 220u && irgba[1] == 30u && irgba[2] == 45u);

    EXPECT(assets.resolve_item_icon_rgba8(marrow_id_hash("minecraft:golden_apple"), iw, ih, irgba));
    EXPECT(iw == 16u && ih == 16u && irgba[0] == 220u && irgba[1] == 30u && irgba[2] == 45u);

    /* 3. When real Mojang Bedrock 26.71 vanilla RP is installed locally, verify authentic extraction! */
    fs::path real_rp = "C:/Program Files/WindowsApps/Microsoft.MinecraftUWP_1.26.7101.0_x64__8wekyb3d8bbwe/data/resource_packs/vanilla";
    if (fs::exists(real_rp / "__brarchive" / "font.brarchive", ec)) {
        BedrockAssetTranslator real_assets;
        real_assets.set_vanilla_rp_dir(real_rp.string());
        std::vector<uint8_t> def8;
        EXPECT(real_assets.read_vanilla_rp_file("font/default8.png", def8));
        EXPECT(def8.size() > 500u);
        uint32_t fw = 0u, fh = 0u;
        std::vector<uint8_t> frgba;
        EXPECT(decode_png_rgba8(def8.data(), def8.size(), fw, fh, frgba));
        EXPECT(fw == 128u && fh == 128u && frgba.size() == 128u * 128u * 4u);

        EXPECT(real_assets.resolve_item_icon_rgba8(marrow_id_hash("minecraft:apple"), iw, ih, irgba));
        EXPECT(iw == 16u && ih == 16u && irgba.size() == 16u * 16u * 4u);
        EXPECT(real_assets.resolve_item_icon_rgba8(marrow_id_hash("minecraft:golden_apple"), iw, ih, irgba));
        EXPECT(iw == 16u && ih == 16u && irgba.size() == 16u * 16u * 4u);
    }
}

void test_engine_block_and_atmosphere() {
    /* Bedrock split lit/unlit block names normalize to unified Java ID + implicit lit property. */
    const auto lamp_off = java_block_identity("minecraft:redstone_lamp");
    EXPECT(lamp_off.java_id == "minecraft:redstone_lamp" && lamp_off.implicit_lit == 0);
    const auto lamp_on = java_block_identity("minecraft:lit_redstone_lamp");
    EXPECT(lamp_on.java_id == "minecraft:redstone_lamp" && lamp_on.implicit_lit == 1);
    const auto furnace_on = java_block_identity("minecraft:lit_furnace");
    EXPECT(furnace_on.java_id == "minecraft:furnace" && furnace_on.implicit_lit == 1);
    const auto torch_off = java_block_identity("minecraft:unlit_redstone_torch");
    EXPECT(torch_off.java_id == "minecraft:redstone_torch" && torch_off.implicit_lit == 0);
    const auto torch_on = java_block_identity("minecraft:redstone_torch");
    EXPECT(torch_on.java_id == "minecraft:redstone_torch" && torch_on.implicit_lit == 1);
    const auto stone = java_block_identity("minecraft:stone");
    EXPECT(stone.java_id == "minecraft:stone" && stone.implicit_lit == -1);

    EXPECT(java_block_props("minecraft:redstone_lamp", {}) == "lit=false");
    EXPECT(java_block_props("minecraft:lit_redstone_lamp", {}) == "lit=true");
    EXPECT(java_block_props("minecraft:oak_log", {{"pillar_axis", 0u}}) == "axis=y");
    EXPECT(java_block_props("minecraft:oak_log", {{"pillar_axis", 1u}}) == "axis=x");
    EXPECT(java_block_props("minecraft:oak_log", {{"pillar_axis", 2u}}) == "axis=z");
    EXPECT(java_block_props("minecraft:campfire", {{"extinguished", 1u}}) == "lit=false");
    EXPECT(java_block_props("minecraft:campfire", {{"extinguished", 0u}}) == "lit=true");

    DenseBlockRemapper rm;
    EngineBlockFacts off_f{};
    off_f.opaque_cube = true;
    off_f.light_emission = 0u;
    off_f.props = java_block_props("minecraft:redstone_lamp", {});
    EngineBlockFacts on_f{};
    on_f.opaque_cube = true;
    on_f.light_emission = 15u;
    on_f.props = java_block_props("minecraft:lit_redstone_lamp", {});
    uint32_t id_off = rm.register_engine_block(lamp_off.java_id, off_f);
    uint32_t id_on  = rm.register_engine_block(lamp_on.java_id, on_f);
    EXPECT(id_off != 0u && id_on != 0u && id_off != id_on);
    EXPECT(rm.entry(id_off)->canonical_id == "minecraft:redstone_lamp[lit=false]");
    EXPECT(rm.entry(id_on)->canonical_id == "minecraft:redstone_lamp[lit=true]");
    EXPECT(rm.entry(id_off)->light_emission == 0u && rm.entry(id_on)->light_emission == 15u);

    /* Client atmosphere computation follows time of day, rain, and engine fog passthrough. */
    GdkClientLiveState day_s{};
    day_s.in_world = true;
    day_s.dim = 0;
    day_s.world_day_time = 6000ULL;
    const ClientAtmosphere day_a = compute_client_atmosphere(day_s);
    GdkClientLiveState night_s = day_s;
    night_s.world_day_time = 18000ULL;
    const ClientAtmosphere night_a = compute_client_atmosphere(night_s);
    EXPECT(day_a.sun_angle != night_a.sun_angle);
    EXPECT(day_a.daylight > 0.9f && night_a.daylight < 0.1f);
    EXPECT(day_a.sky_color[2] > night_a.sky_color[2]);
    GdkClientLiveState rain_s = day_s;
    rain_s.rain_level = 1.0f;
    const ClientAtmosphere rain_a = compute_client_atmosphere(rain_s);
    EXPECT(rain_a.rain > 0.99f && rain_a.fog_color[2] < day_a.fog_color[2]);
    GdkClientLiveState engine_fog_s = day_s;
    engine_fog_s.has_fog = true;
    engine_fog_s.fog_color[0] = 0.25f;
    engine_fog_s.fog_color[1] = 0.04f;
    engine_fog_s.fog_color[2] = 0.03f;
    engine_fog_s.fog_start = 12.0f;
    engine_fog_s.fog_end = 96.0f;
    engine_fog_s.render_distance = 128.0f;
    const ClientAtmosphere engine_a = compute_client_atmosphere(engine_fog_s);
    EXPECT(engine_a.fog_color[0] > engine_a.fog_color[2] && engine_a.fog_start == 12.0f && engine_a.fog_end == 96.0f);
}

void test_calibrated_sigs_toml(const std::string &sigs_path) {
    if (sigs_path.empty()) return;
    SigTable reg;
    std::string err;
    EXPECT(load_sigs_toml_file(sigs_path, reg, err));
    const char *bds_hooks[] = {
        "level_tick", "server_instance_update", "server_level_subtick",
        "dedicated_server_stop", "player_join", "player_leave",
        "login_packet_handle", "subclient_auth", "resource_pack_repo_get",
        "recipes_add_shaped", "server_player_tick_world", "item_use_tx_handle",
        "actor_mark_velocity_dirty", "block_type_registry_lookup",
        "block_type_registry_global_ref", "hashed_string_air_ref",
        "actor_get_attribute",
        "xp_orb_player_touch", "xp_orb_spawn_orbs", "xp_orb_try_merge",
        "spawner_spawn_mob", "spawner_spawn_item",
        "block_legacy_get_state_legacy_data",
        "item_stack_ctor_str", "item_stack_dtor",
        "script_msg_pkt_ctor", "script_msg_pkt_dtor", "script_msg_pkt_read"
    };
    for (const char *h : bds_hooks) {
        const SigEntry *e = reg.find("win_bds", "26_71", h);
        EXPECT(e != nullptr);
        if (e != nullptr) {
            auto pat = compile_ida_pattern(e->pattern);
            EXPECT(pat.has_value() && pat->valid() && pat->bytes.size() >= 16u);
        }
    }
    const char *gdk_hooks[] = {
        "minecraft_game_ontick", "minecraft_game_start_frame", "minecraft_game_end_frame",
        "minecraft_game_update_graphics", "level_tick", "server_instance_update",
        "connection_request_create", "webtoken_create_from_data",
        "json_value_ctor_i64", "json_value_index_cstr", "json_value_assign", "json_value_dtor",
        "ci_is_screen_name", "script_msg_pkt_ctor", "script_msg_pkt_dtor", "script_msg_pkt_read"
    };
    for (const char *h : gdk_hooks) {
        const SigEntry *e = reg.find("win_gdk", "26_71", h);
        EXPECT(e != nullptr);
        if (e != nullptr) {
            auto pat = compile_ida_pattern(e->pattern);
            EXPECT(pat.has_value() && pat->valid() && pat->bytes.size() >= 16u);
        }
    }
}

} /* namespace */

int main(int argc, char **argv) {
    std::string runtime_dll;
    std::string sigs_toml;
    std::vector<std::string> clots;
    if (const char *env_rt = std::getenv("MARROW_TEST_RUNTIME_DLL")) {
        runtime_dll = env_rt;
    }
    if (const char *env_clot = std::getenv("MARROW_TEST_CLOT")) {
        if (env_clot[0] != '\0') clots.push_back(env_clot);
    }
    for (int i = 1; i < argc; ++i) {
        std::string a = argv[i];
        if (a == "--runtime" && i + 1 < argc) {
            runtime_dll = argv[++i];
        } else if (a == "--clot" && i + 1 < argc) {
            clots.push_back(argv[++i]);
        } else if (a == "--sigs" && i + 1 < argc) {
            sigs_toml = argv[++i];
        }
    }

    fs::path tmp_root = fs::temp_directory_path() / "marrow_bedrock_host_int_test";
    std::error_code ec;
    fs::remove_all(tmp_root, ec);
    fs::create_directories(tmp_root, ec);

    test_sig_scanner_and_toml();
    test_calibrated_sigs_toml(sigs_toml);
    test_hook_engine();
    test_block_remapper_and_chunk_ingest();
    test_engine_block_and_atmosphere();
    test_nbt_and_mcp1();
    test_jwt_and_custom_packet();
    test_mbpk_and_mbct(tmp_root);
    test_udp_sideband();
    test_agent_http(tmp_root);
    test_tier2_bridges(tmp_root);
    test_brarchive_png_decode_and_icon_resolver(tmp_root);
    test_java_pack_is_refused(tmp_root, runtime_dll, clots);
    test_live_marrow_runtime(tmp_root, runtime_dll, clots);

    fs::remove_all(tmp_root, ec);

    std::printf("BedrockHostIntegrationTest: %d passed, %d failed\n", g_pass, g_fail);
    return (g_fail == 0) ? 0 : 1;
}
