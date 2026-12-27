/* Loopback-only (127.0.0.1, ephemeral port 0) authenticated Agent HTTP control server
 * for native Bedrock hosts (MIT, zero third-party deps, Winsock2 + POSIX sockets).
 *
 * Writes `<game_dir>/.marrow/control.json` using `marrow_agent_write_control_json` with a
 * CSPRNG 32-byte hex Bearer token and enforces constant-time token verification (`401` on
 * missing or invalid `Authorization: Bearer <token>`).
 */

#ifndef MARROW_BEDROCK_AGENT_HTTP_SERVER_HPP
#define MARROW_BEDROCK_AGENT_HTTP_SERVER_HPP

#include "marrow_host_core.h"

#include <atomic>
#include <cstdint>
#include <functional>
#include <string>
#include <thread>
#include <vector>

namespace marrow::bedrock {

struct AgentHttpResponse {
    int status_code = 200;
    std::string content_type = "application/json";
    std::vector<uint8_t> body;
};

struct AgentHttpCallbacks {
    std::function<std::string()> get_state_json;
    std::function<std::string()> get_tree_json;
    std::function<std::string()> get_bench_json;
    std::function<std::string(const std::string &query)> get_logs_json;
    std::function<AgentHttpResponse(const std::string &body_json)> post_act;
    std::function<AgentHttpResponse(const std::string &body_json)> post_wait;
    std::function<std::vector<uint8_t>()> get_screenshot_png;
};

class AgentHttpServer {
public:
    AgentHttpServer() = default;
    ~AgentHttpServer();

    AgentHttpServer(const AgentHttpServer &) = delete;
    AgentHttpServer &operator=(const AgentHttpServer &) = delete;

    /* Binds 127.0.0.1:<port_hint> (0 = ephemeral), generates CSPRNG token, writes
     * `<game_dir>/.marrow/control.json` if game_dir is non-empty, and starts accept thread. */
    bool start(const std::string &game_dir,
               uint16_t port_hint,
               AgentHttpCallbacks callbacks,
               std::string &err_out);

    void stop() noexcept;

    bool running() const noexcept { return running_.load(std::memory_order_acquire); }
    uint16_t port() const noexcept { return port_; }
    const std::string &token() const noexcept { return token_; }
    const std::string &control_json_path() const noexcept { return control_json_path_; }

private:
    void accept_loop();
    void handle_client(uintptr_t sock_handle);

    std::atomic<bool> running_{false};
    uintptr_t listen_sock_ = static_cast<uintptr_t>(~uintptr_t{0});
    uint16_t port_ = 0;
    std::string token_;
    std::string control_json_path_;
    AgentHttpCallbacks callbacks_;
    std::thread worker_;
};

/* Generates a lowercase hex string from OS CSPRNG (`BCryptGenRandom` / `/dev/urandom`). */
std::string generate_csprng_hex_token(size_t num_bytes = 32);

/* Constant-time string equality check for Bearer token verification. */
bool constant_time_str_eq(const std::string &a, const std::string &b) noexcept;

} /* namespace marrow::bedrock */

#endif /* MARROW_BEDROCK_AGENT_HTTP_SERVER_HPP */
