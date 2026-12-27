/* Non-blocking OS UDP sideband transport wired to Marrow's `marrow.lossy_net_rx_ring`
 * and `marrow.lossy_net_tx_ring` (`MLN1` wire records, zero third-party deps).
 */

#ifndef MARROW_BEDROCK_UDP_SIDEBAND_HPP
#define MARROW_BEDROCK_UDP_SIDEBAND_HPP

#include "marrow_host_core.h"

#include <cstddef>
#include <cstdint>
#include <string>
#include <unordered_map>
#include <vector>

namespace marrow::bedrock {

inline constexpr uint32_t MLN1_MAGIC          = 0x314E4C4Du;
inline constexpr uint32_t MLN1_VERSION        = 1u;
inline constexpr uint32_t MLN1_TX_SEND        = 1u;
inline constexpr uint32_t MLN1_RX_DATA        = 1u;
inline constexpr uint32_t MLN1_RX_TRANSPORT   = 2u;
inline constexpr uint32_t MLN1_RX_RESET       = 3u;
inline constexpr size_t   MLN1_DATA_HDR_BYTES = 24u;
inline constexpr size_t   MLN1_MAX_PAYLOAD    = 1200u;

struct UdpPeerEndpoint {
    uint32_t ipv4_host_order = 0;
    uint16_t port_host_order = 0;
    bool     valid = false;
};

class UdpSideband {
public:
    UdpSideband() = default;
    ~UdpSideband();

    UdpSideband(const UdpSideband &) = delete;
    UdpSideband &operator=(const UdpSideband &) = delete;

    /* Opens a non-blocking IPv4 UDP socket bound to `bind_ip:port` (port=0 for ephemeral). */
    bool open(const std::string &bind_ip, uint16_t port, std::string &err_out);
    void close() noexcept;

    bool is_open() const noexcept { return open_; }
    uint16_t bound_port() const noexcept { return bound_port_; }

    /* Associates a logical peer_id with an IPv4:port destination for MLN1 TX/RX routing. */
    void register_peer(uint32_t peer_id, uint32_t ipv4_host_order, uint16_t port_host_order);
    void remove_peer(uint32_t peer_id);

    /* Polls socket RX into `rx_ring` (MLN1_RX_DATA) and drains `tx_ring` (MLN1_TX_SEND) out.
     * Returns count of packets sent + received. */
    size_t poll(MarrowDualRing *rx_ring, MarrowDualRing *tx_ring, uint8_t side_tag = 1u);

    /* Emits an MLN1_RX_TRANSPORT state update record into `rx_ring`. */
    static bool push_transport_state(MarrowDualRing *rx_ring, uint8_t side_tag,
                                     uint32_t peer_id, uint8_t transport_mode);

    /* Encodes one MLN1_TX_SEND / MLN1_RX_DATA record (24 + len bytes). */
    static std::vector<uint8_t> encode_mln1_data(uint8_t op, uint8_t side_tag,
                                                 uint32_t peer_id, uint64_t channel_hash,
                                                 const uint8_t *payload, size_t len);

private:
    bool open_ = false;
    uintptr_t sock_ = static_cast<uintptr_t>(~uintptr_t{0});
    uint16_t bound_port_ = 0;
    std::unordered_map<uint32_t, UdpPeerEndpoint> peers_;
    std::unordered_map<uint64_t, uint32_t> addr_to_peer_;
};

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_UDP_SIDEBAND_HPP */
