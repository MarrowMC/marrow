#include "marrow/bedrock/agent_http_server.hpp"

#include <cstdio>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <sstream>

#ifdef _WIN32
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <bcrypt.h>
#include <process.h>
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
using NativeSocket = SOCKET;
constexpr NativeSocket kInvalidSock = INVALID_SOCKET;
void close_native_sock(NativeSocket s) noexcept {
    if (s != INVALID_SOCKET) closesocket(s);
}
void ensure_winsock_started() noexcept {
    static bool initialized = false;
    if (!initialized) {
        WSADATA wsa{};
        if (WSAStartup(MAKEWORD(2, 2), &wsa) == 0) {
            initialized = true;
        }
    }
}
uint64_t current_pid() noexcept { return static_cast<uint64_t>(GetCurrentProcessId()); }
#else
using NativeSocket = int;
constexpr NativeSocket kInvalidSock = -1;
void close_native_sock(NativeSocket s) noexcept {
    if (s >= 0) close(s);
}
void ensure_winsock_started() noexcept {}
uint64_t current_pid() noexcept { return static_cast<uint64_t>(getpid()); }
#endif

const char *status_phrase(int code) noexcept {
    switch (code) {
        case 200: return "OK";
        case 400: return "Bad Request";
        case 401: return "Unauthorized";
        case 404: return "Not Found";
        case 405: return "Method Not Allowed";
        case 500: return "Internal Server Error";
        default:  return "OK";
    }
}

bool send_all(NativeSocket s, const uint8_t *buf, size_t len) noexcept {
    size_t sent = 0;
    while (sent < len) {
        int n = send(s, reinterpret_cast<const char *>(buf + sent),
                     static_cast<int>(len - sent), 0);
        if (n <= 0) return false;
        sent += static_cast<size_t>(n);
    }
    return true;
}

void write_http_response(NativeSocket s, const AgentHttpResponse &resp) {
    std::ostringstream hdr;
    hdr << "HTTP/1.1 " << resp.status_code << " " << status_phrase(resp.status_code) << "\r\n"
        << "Content-Type: " << resp.content_type << "\r\n"
        << "Content-Length: " << resp.body.size() << "\r\n"
        << "Connection: close\r\n"
        << "\r\n";
    std::string h = hdr.str();
    if (!send_all(s, reinterpret_cast<const uint8_t *>(h.data()), h.size())) return;
    if (!resp.body.empty()) {
        send_all(s, resp.body.data(), resp.body.size());
    }
}

std::string to_lower_ascii(std::string s) {
    for (char &c : s) {
        if (c >= 'A' && c <= 'Z') c = static_cast<char>(c - 'A' + 'a');
    }
    return s;
}

} /* namespace */

std::string generate_csprng_hex_token(size_t num_bytes) {
    std::vector<uint8_t> raw(num_bytes, 0u);
#ifdef _WIN32
    NTSTATUS st = BCryptGenRandom(nullptr, raw.data(), static_cast<ULONG>(raw.size()),
                                  BCRYPT_USE_SYSTEM_PREFERRED_RNG);
    if (st != 0) {
        /* Fallback entropy mix if system RNG unavailable */
        uint64_t seed = static_cast<uint64_t>(GetTickCount64()) ^ (static_cast<uint64_t>(GetCurrentProcessId()) << 32u);
        for (size_t i = 0; i < raw.size(); ++i) {
            seed = seed * 6364136223846793005ULL + 1442695040888963407ULL;
            raw[i] = static_cast<uint8_t>(seed >> 56u);
        }
    }
#else
    std::ifstream ur("/dev/urandom", std::ios::binary);
    if (ur) {
        ur.read(reinterpret_cast<char *>(raw.data()), static_cast<std::streamsize>(raw.size()));
    }
#endif
    static constexpr char HEX[] = "0123456789abcdef";
    std::string out;
    out.reserve(num_bytes * 2u);
    for (uint8_t b : raw) {
        out.push_back(HEX[(b >> 4u) & 0xFu]);
        out.push_back(HEX[b & 0xFu]);
    }
    return out;
}

bool constant_time_str_eq(const std::string &a, const std::string &b) noexcept {
    if (a.size() != b.size()) return false;
    uint8_t diff = 0u;
    for (size_t i = 0; i < a.size(); ++i) {
        diff |= static_cast<uint8_t>(a[i]) ^ static_cast<uint8_t>(b[i]);
    }
    return diff == 0u;
}

AgentHttpServer::~AgentHttpServer() {
    stop();
}

bool AgentHttpServer::start(const std::string &game_dir,
                            uint16_t port_hint,
                            AgentHttpCallbacks callbacks,
                            std::string &err_out) {
    if (running_.load(std::memory_order_acquire)) {
        return true;
    }
    ensure_winsock_started();

    NativeSocket ls = socket(AF_INET, SOCK_STREAM, IPPROTO_TCP);
    if (ls == kInvalidSock) {
        err_out = "AgentHttpServer: socket() failed";
        return false;
    }

    int opt = 1;
    setsockopt(ls, SOL_SOCKET, SO_REUSEADDR, reinterpret_cast<const char *>(&opt), sizeof(opt));

    sockaddr_in addr{};
    addr.sin_family = AF_INET;
    addr.sin_addr.s_addr = htonl(INADDR_LOOPBACK); /* Strictly 127.0.0.1 loopback only */
    addr.sin_port = htons(port_hint);

    if (bind(ls, reinterpret_cast<const sockaddr *>(&addr), sizeof(addr)) != 0) {
        if (port_hint != 0u) {
            addr.sin_port = htons(0u);
            if (bind(ls, reinterpret_cast<const sockaddr *>(&addr), sizeof(addr)) != 0) {
                close_native_sock(ls);
                err_out = "AgentHttpServer: bind(127.0.0.1) failed";
                return false;
            }
        } else {
            close_native_sock(ls);
            err_out = "AgentHttpServer: bind(127.0.0.1:0) failed";
            return false;
        }
    }

    sockaddr_in bound{};
    socklen_t blen = sizeof(bound);
    if (getsockname(ls, reinterpret_cast<sockaddr *>(&bound), &blen) != 0) {
        close_native_sock(ls);
        err_out = "AgentHttpServer: getsockname() failed";
        return false;
    }

    if (listen(ls, 16) != 0) {
        close_native_sock(ls);
        err_out = "AgentHttpServer: listen() failed";
        return false;
    }

    port_ = ntohs(bound.sin_port);
    token_ = generate_csprng_hex_token(32);
    callbacks_ = std::move(callbacks);
    listen_sock_ = static_cast<uintptr_t>(ls);
    control_json_path_.clear();

    if (!game_dir.empty()) {
        std::error_code ec;
        std::filesystem::path ctl_dir = std::filesystem::path(game_dir) / ".marrow";
        std::filesystem::create_directories(ctl_dir, ec);
        control_json_path_ = (ctl_dir / "control.json").string();

        MarrowAgentControlInfo info{};
        info.protocol_version = 1u;
        info.port = port_;
        info.pid = current_pid();
        std::snprintf(info.host, sizeof(info.host), "%s", "127.0.0.1");
        std::snprintf(info.token, sizeof(info.token), "%s", token_.c_str());
        if (!marrow_agent_write_control_json(control_json_path_.c_str(), &info)) {
            close_native_sock(ls);
            listen_sock_ = static_cast<uintptr_t>(kInvalidSock);
            err_out = "AgentHttpServer: failed to write control.json at " + control_json_path_;
            return false;
        }
    }

    running_.store(true, std::memory_order_release);
    worker_ = std::thread([this]() { accept_loop(); });
    return true;
}

void AgentHttpServer::stop() noexcept {
    bool was_running = running_.exchange(false, std::memory_order_acq_rel);
    if (!was_running) return;

    NativeSocket ls = static_cast<NativeSocket>(listen_sock_);
    listen_sock_ = static_cast<uintptr_t>(kInvalidSock);
    close_native_sock(ls);

    if (worker_.joinable()) {
        worker_.join();
    }
    if (!control_json_path_.empty()) {
        std::error_code ec;
        std::filesystem::remove(control_json_path_, ec);
        control_json_path_.clear();
    }
}

void AgentHttpServer::accept_loop() {
    while (running_.load(std::memory_order_acquire)) {
        NativeSocket ls = static_cast<NativeSocket>(listen_sock_);
        if (ls == kInvalidSock) break;

        sockaddr_in cli{};
        socklen_t clen = sizeof(cli);
        NativeSocket cs = accept(ls, reinterpret_cast<sockaddr *>(&cli), &clen);
        if (cs == kInvalidSock) {
            if (!running_.load(std::memory_order_acquire)) break;
            continue;
        }
        handle_client(static_cast<uintptr_t>(cs));
        close_native_sock(cs);
    }
}

void AgentHttpServer::handle_client(uintptr_t sock_handle) {
    NativeSocket cs = static_cast<NativeSocket>(sock_handle);
#ifdef _WIN32
    DWORD timeout_ms = 2000;
    setsockopt(cs, SOL_SOCKET, SO_RCVTIMEO, reinterpret_cast<const char *>(&timeout_ms), sizeof(timeout_ms));
    setsockopt(cs, SOL_SOCKET, SO_SNDTIMEO, reinterpret_cast<const char *>(&timeout_ms), sizeof(timeout_ms));
#endif

    std::string req;
    req.reserve(4096);
    char chunk[2048];
    size_t hdr_end = std::string::npos;
    size_t content_len = 0;

    while (req.size() < 262144u) {
        int n = recv(cs, chunk, static_cast<int>(sizeof(chunk)), 0);
        if (n <= 0) break;
        req.append(chunk, static_cast<size_t>(n));
        if (hdr_end == std::string::npos) {
            hdr_end = req.find("\r\n\r\n");
            if (hdr_end != std::string::npos) {
                std::string headers_lower = to_lower_ascii(req.substr(0, hdr_end));
                size_t cl_pos = headers_lower.find("content-length:");
                if (cl_pos != std::string::npos) {
                    size_t val_start = cl_pos + 15u;
                    size_t line_end = headers_lower.find("\r\n", val_start);
                    std::string val = headers_lower.substr(val_start, line_end - val_start);
                    try {
                        content_len = static_cast<size_t>(std::stoul(val));
                    } catch (...) {
                        content_len = 0;
                    }
                }
            }
        }
        if (hdr_end != std::string::npos && req.size() >= hdr_end + 4u + content_len) {
            break;
        }
    }

    if (hdr_end == std::string::npos) {
        AgentHttpResponse r{400, "application/json", {}};
        std::string msg = "{\"error\":\"bad_request\"}";
        r.body.assign(msg.begin(), msg.end());
        write_http_response(cs, r);
        return;
    }

    std::string header_block = req.substr(0, hdr_end);
    std::string body = (req.size() >= hdr_end + 4u)
        ? req.substr(hdr_end + 4u, content_len)
        : std::string{};

    std::istringstream iss(header_block);
    std::string req_line;
    std::getline(iss, req_line);
    if (!req_line.empty() && req_line.back() == '\r') req_line.pop_back();

    std::istringstream rl(req_line);
    std::string method, target;
    rl >> method >> target;

    /* Verify strict Authorization: Bearer <token> header in constant time. */
    std::string provided_token;
    std::string hline;
    while (std::getline(iss, hline)) {
        if (!hline.empty() && hline.back() == '\r') hline.pop_back();
        size_t colon = hline.find(':');
        if (colon == std::string::npos) continue;
        std::string hk = to_lower_ascii(hline.substr(0, colon));
        if (hk == "authorization") {
            std::string hv = hline.substr(colon + 1u);
            size_t first = hv.find_first_not_of(" \t");
            if (first != std::string::npos) hv = hv.substr(first);
            if (hv.rfind("Bearer ", 0) == 0) {
                provided_token = hv.substr(7u);
            }
        }
    }

    if (provided_token.empty() || !constant_time_str_eq(provided_token, token_)) {
        AgentHttpResponse r{401, "application/json", {}};
        std::string msg = "{\"error\":\"unauthorized\"}";
        r.body.assign(msg.begin(), msg.end());
        write_http_response(cs, r);
        return;
    }

    /* Strip query string for route matching. */
    size_t qpos = target.find('?');
    std::string path = (qpos == std::string::npos) ? target : target.substr(0, qpos);

    auto make_json_resp = [](int code, const std::string &s) -> AgentHttpResponse {
        AgentHttpResponse r{code, "application/json", {}};
        r.body.assign(s.begin(), s.end());
        return r;
    };

    if (method == "GET" && path == "/state") {
        std::string j = callbacks_.get_state_json ? callbacks_.get_state_json() : "{\"ok\":true}";
        write_http_response(cs, make_json_resp(200, j));
        return;
    }
    if (method == "GET" && path == "/tree") {
        std::string j = callbacks_.get_tree_json ? callbacks_.get_tree_json() : "{\"nodes\":[]}";
        write_http_response(cs, make_json_resp(200, j));
        return;
    }
    if (method == "GET" && path == "/bench") {
        std::string j = callbacks_.get_bench_json ? callbacks_.get_bench_json() : "{\"ok\":true,\"mods\":[]}";
        write_http_response(cs, make_json_resp(200, j));
        return;
    }
    if (method == "GET" && path == "/logs") {
        std::string query = (qpos == std::string::npos) ? std::string{} : target.substr(qpos + 1u);
        std::string j = callbacks_.get_logs_json ? callbacks_.get_logs_json(query)
                                                 : "{\"next_seq\":1,\"entries\":[]}";
        write_http_response(cs, make_json_resp(200, j));
        return;
    }
    if (method == "GET" && path == "/screenshot") {
        if (callbacks_.get_screenshot_png) {
            std::vector<uint8_t> png = callbacks_.get_screenshot_png();
            if (!png.empty()) {
                AgentHttpResponse r{200, "image/png", std::move(png)};
                write_http_response(cs, r);
                return;
            }
        }
        write_http_response(cs, make_json_resp(404, "{\"error\":\"no_screenshot\"}"));
        return;
    }
    if (method == "POST" && path == "/act") {
        if (callbacks_.post_act) {
            write_http_response(cs, callbacks_.post_act(body));
        } else {
            write_http_response(cs, make_json_resp(200, "{\"ok\":true}"));
        }
        return;
    }
    if (method == "POST" && path == "/wait") {
        if (callbacks_.post_wait) {
            write_http_response(cs, callbacks_.post_wait(body));
        } else {
            write_http_response(cs, make_json_resp(200, "{\"ok\":true}"));
        }
        return;
    }

    write_http_response(cs, make_json_resp(404, "{\"error\":\"not_found\"}"));
}

} /* namespace marrow::bedrock */
