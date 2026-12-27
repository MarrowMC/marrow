#include "marrow/bedrock/udp_sideband.hpp"

#include <cstring>

#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
#else
#include <arpa/inet.h>
#include <fcntl.h>
#include <netinet/in.h>
#include <sys/socket.h>
#include <unistd.h>
#endif

namespace marrow::bedrock {

namespace {

#ifdef _WIN32
using UdpSocket = SOCKET;
constexpr UdpSocket kInvalidUdp = INVALID_SOCKET;
void close_udp(UdpSocket s) noexcept {
    if (s != INVALID_SOCKET) closesocket(s);
}
void ensure_wsa() noexcept {
    static bool ok = false;
    if (!ok) {
        WSADATA wsa{};
        if (WSAStartup(MAKEWORD(2, 2), &wsa) == 0) ok = true;
    }
}
bool set_nonblocking(UdpSocket s) noexcept {
    u_long mode = 1;
    return ioctlsocket(s, FIONBIO, &mode) == 0;
}
#else
using UdpSocket = int;
constexpr UdpSocket kInvalidUdp = -1;
void close_udp(UdpSocket s) noexcept {
    if (s >= 0) close(s);
}
void ensure_wsa() noexcept {}
bool set_nonblocking(UdpSocket s) noexcept {
    int flags = fcntl(s, F_GETFL, 0);
    return flags >= 0 && fcntl(s, F_SETFL, flags | O_NONBLOCK) == 0;
}
#endif

inline uint64_t addr_key(uint32_t ipv4_host, uint16_t port_host) noexcept {
    return (static_cast<uint64_t>(ipv4_host) << 16u) | static_cast<uint64_t>(port_host);
}

} /* namespace */

UdpSideband::~UdpSideband() {
    close();
}

bool UdpSideband::open(const std::string &bind_ip, uint16_t port, std::string &err_out) {
    close();
    ensure_wsa();

    UdpSocket s = socket(AF_INET, SOCK_DGRAM, IPPROTO_UDP);
    if (s == kInvalidUdp) {
        err_out = "UdpSideband: socket() failed";
        return false;
    }
    if (!set_nonblocking(s)) {
        close_udp(s);
        err_out = "UdpSideband: non-blocking setup failed";
        return false;
    }

    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_port = htons(port);
    if (bind_ip.empty() || bind_ip == "0.0.0.0") {
        addr.sin_addr.s_addr = htonl(INADDR_ANY);
    } else if (inet_pton(AF_INET, bind_ip.c_str(), &addr.sin_addr) != 1) {
        close_udp(s);
        err_out = "UdpSideband: invalid IPv4 bind address: " + bind_ip;
        return false;
    }

    if (bind(s, reinterpret_cast<const sockaddr *>(&addr), sizeof(addr)) != 0) {
        close_udp(s);
        err_out = "UdpSideband: bind() failed";
        return false;
    }

    sockaddr_in bound{};
    socklen_t blen = sizeof(bound);
    if (getsockname(s, reinterpret_cast<sockaddr *>(&bound), &blen) != 0) {
        close_udp(s);
        err_out = "UdpSideband: getsockname() failed";
        return false;
    }

    sock_ = static_cast<uintptr_t>(s);
    bound_port_ = ntohs(bound.sin_port);
    open_ = true;
    return true;
}

void UdpSideband::close() noexcept {
    if (!open_) return;
    close_udp(static_cast<UdpSocket>(sock_));
    sock_ = static_cast<uintptr_t>(kInvalidUdp);
    bound_port_ = 0;
    open_ = false;
    peers_.clear();
    addr_to_peer_.clear();
}

void UdpSideband::register_peer(uint32_t peer_id, uint32_t ipv4_host_order, uint16_t port_host_order) {
    remove_peer(peer_id);
    UdpPeerEndpoint ep{ipv4_host_order, port_host_order, true};
    peers_[peer_id] = ep;
    addr_to_peer_[addr_key(ipv4_host_order, port_host_order)] = peer_id;
}

void UdpSideband::remove_peer(uint32_t peer_id) {
    auto it = peers_.find(peer_id);
    if (it != peers_.end()) {
        addr_to_peer_.erase(addr_key(it->second.ipv4_host_order, it->second.port_host_order));
        peers_.erase(it);
    }
}

std::vector<uint8_t> UdpSideband::encode_mln1_data(uint8_t op, uint8_t side_tag,
                                                   uint32_t peer_id, uint64_t channel_hash,
                                                   const uint8_t *payload, size_t len) {
    if (len > MLN1_MAX_PAYLOAD) return {};
    std::vector<uint8_t> rec(MLN1_DATA_HDR_BYTES + len, 0u);
    marrow_store_u32_le(rec.data() + 0u, MLN1_MAGIC);
    rec[4] = static_cast<uint8_t>(MLN1_VERSION);
    rec[5] = op;
    rec[6] = side_tag;
    rec[7] = 0u;
    marrow_store_u32_le(rec.data() + 8u, peer_id);
    marrow_store_u32_le(rec.data() + 12u, static_cast<uint32_t>(len));
    marrow_store_u64_le(rec.data() + 16u, channel_hash);
    if (payload != nullptr && len > 0u) {
        std::memcpy(rec.data() + MLN1_DATA_HDR_BYTES, payload, len);
    }
    return rec;
}

bool UdpSideband::push_transport_state(MarrowDualRing *rx_ring, uint8_t side_tag,
                                       uint32_t peer_id, uint8_t transport_mode) {
    if (rx_ring == nullptr) return false;
    uint8_t rec[16]{};
    marrow_store_u32_le(rec + 0u, MLN1_MAGIC);
    rec[4] = static_cast<uint8_t>(MLN1_VERSION);
    rec[5] = static_cast<uint8_t>(MLN1_RX_TRANSPORT);
    rec[6] = side_tag;
    rec[7] = transport_mode;
    marrow_store_u32_le(rec + 8u, peer_id);
    marrow_store_u32_le(rec + 12u, 0u);
    return marrow_dual_ring_try_push(rx_ring, rec, sizeof(rec));
}

size_t UdpSideband::poll(MarrowDualRing *rx_ring, MarrowDualRing *tx_ring, uint8_t side_tag) {
    if (!open_) return 0;
    UdpSocket s = static_cast<UdpSocket>(sock_);
    size_t count = 0;

    /* 1. Drain outbound MLN1_TX_SEND records and transmit UDP datagrams. */
    if (tx_ring != nullptr) {
        uint8_t buf[MLN1_DATA_HDR_BYTES + MLN1_MAX_PAYLOAD];
        for (int iter = 0; iter < 64; ++iter) {
            int32_t rlen = marrow_dual_ring_try_pop(tx_ring, buf, sizeof(buf));
            if (rlen <= 0) break;
            if (static_cast<size_t>(rlen) < MLN1_DATA_HDR_BYTES) continue;
            if (marrow_load_u32_le(buf + 0u) != MLN1_MAGIC || buf[5] != MLN1_TX_SEND) continue;
            uint32_t peer_id = marrow_load_u32_le(buf + 8u);
            uint32_t plen    = marrow_load_u32_le(buf + 12u);
            if (MLN1_DATA_HDR_BYTES + plen > static_cast<size_t>(rlen)) continue;
            auto pit = peers_.find(peer_id);
            if (pit == peers_.end() || !pit->second.valid) continue;

            /* Send wire datagram: [channel_hash:u64 LE][payload] */
            uint8_t dgram[8u + MLN1_MAX_PAYLOAD];
            std::memcpy(dgram, buf + 16u, 8u);
            if (plen > 0u) std::memcpy(dgram + 8u, buf + MLN1_DATA_HDR_BYTES, plen);

            sockaddr_in dst{};
            dst.sin_family = AF_INET;
            dst.sin_addr.s_addr = htonl(pit->second.ipv4_host_order);
            dst.sin_port = htons(pit->second.port_host_order);
            sendto(s, reinterpret_cast<const char *>(dgram),
                   static_cast<int>(8u + plen), 0,
                   reinterpret_cast<const sockaddr *>(&dst), sizeof(dst));
            ++count;
        }
    }

    /* 2. Receive inbound UDP datagrams and push MLN1_RX_DATA records into rx_ring. */
    if (rx_ring != nullptr) {
        uint8_t dgram[8u + MLN1_MAX_PAYLOAD];
        for (int iter = 0; iter < 64; ++iter) {
            sockaddr_in from{};
            socklen_t flen = sizeof(from);
            int n = recvfrom(s, reinterpret_cast<char *>(dgram), static_cast<int>(sizeof(dgram)), 0,
                             reinterpret_cast<sockaddr *>(&from), &flen);
            if (n < 8) break;
            uint32_t ip_h = ntohl(from.sin_addr.s_addr);
            uint16_t pt_h = ntohs(from.sin_port);
            auto ait = addr_to_peer_.find(addr_key(ip_h, pt_h));
            uint32_t peer_id = (ait != addr_to_peer_.end()) ? ait->second : 0u;
            uint64_t ch = marrow_load_u64_le(dgram + 0u);
            size_t plen = static_cast<size_t>(n - 8);
            auto rec = encode_mln1_data(static_cast<uint8_t>(MLN1_RX_DATA), side_tag,
                                        peer_id, ch, dgram + 8u, plen);
            if (!rec.empty() && marrow_dual_ring_try_push(rx_ring, rec.data(), static_cast<uint32_t>(rec.size()))) {
                ++count;
            }
        }
    }

    return count;
}

} /* namespace marrow::bedrock */
