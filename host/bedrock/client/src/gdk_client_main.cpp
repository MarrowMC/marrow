/* Standalone Windows GDK Bedrock Client dynamic library entrypoint (`marrow_bedrock_client.dll`).
 *
 * Injected into unmodified `Minecraft.Windows.exe` by `marrow_gdk_launcher.exe` (via Store
 * Activation, attach-by-PID, or direct launch), starts `GdkClientHost` cleanly outside the
 * OS loader lock, and never unloads `marrow.dll` (BLD-001).
 */

#include "marrow/bedrock/gdk_client_spi.hpp"

#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <fstream>
#include <memory>
#include <mutex>
#include <sstream>
#include <string>
#include <unordered_map>
#include <vector>

#include <windows.h>

#define MARROW_GDK_EXPORT extern "C" __declspec(dllexport)

namespace {

std::mutex g_gdk_mu;
std::unique_ptr<marrow::bedrock::GdkClientHost> g_gdk_host;
std::atomic<bool> g_gdk_running{false};

std::string read_env_str(const char *name) {
    const char *v = std::getenv(name);
    return (v != nullptr) ? std::string(v) : std::string();
}

std::vector<std::string> split_paths(const std::string &joined) {
    std::vector<std::string> out;
    if (joined.empty()) return out;
    size_t start = 0;
    while (start <= joined.size()) {
        size_t pos = joined.find(';', start);
        if (pos == std::string::npos) pos = joined.size();
        if (pos > start) out.push_back(joined.substr(start, pos - start));
        if (pos == joined.size()) break;
        start = pos + 1;
    }
    return out;
}

std::string bootstrap_ini_path() {
    char tmp_dir[MAX_PATH]{};
    DWORD n = GetTempPathA(MAX_PATH, tmp_dir);
    if (n == 0 || n >= MAX_PATH) return {};
    return std::string(tmp_dir) + "marrow_gdk_bootstrap.ini";
}

bool parse_bootstrap_stream(std::istream &is, std::unordered_map<std::string, std::string> &kv_out) {
    kv_out.clear();
    std::string line;
    while (std::getline(is, line)) {
        if (!line.empty() && line.back() == '\r') line.pop_back();
        if (line.empty() || line[0] == '#' || line[0] == ';') continue;
        size_t eq = line.find('=');
        if (eq == std::string::npos) continue;
        kv_out[line.substr(0, eq)] = line.substr(eq + 1);
    }
    auto pit = kv_out.find("pid");
    if (pit != kv_out.end() && !pit->second.empty()) {
        unsigned long target_pid = std::strtoul(pit->second.c_str(), nullptr, 10);
        if (target_pid != 0 && target_pid != GetCurrentProcessId()) {
            return false;
        }
    }
    return kv_out.find("runtime_dll") != kv_out.end();
}

bool has_bootstrap_shm() {
    char shm_name[64]{};
    std::snprintf(shm_name, sizeof(shm_name), "Local\\MarrowGdkBootstrap_%lu", GetCurrentProcessId());
    HANDLE shm = OpenFileMappingA(FILE_MAP_READ, FALSE, shm_name);
    if (shm == nullptr) return false;
    CloseHandle(shm);
    return true;
}

bool load_bootstrap_shm(std::unordered_map<std::string, std::string> &kv_out) {
    char shm_name[64]{};
    std::snprintf(shm_name, sizeof(shm_name), "Local\\MarrowGdkBootstrap_%lu", GetCurrentProcessId());
    HANDLE shm = OpenFileMappingA(FILE_MAP_READ, FALSE, shm_name);
    if (shm == nullptr) return false;
    const char *view = static_cast<const char *>(MapViewOfFile(shm, FILE_MAP_READ, 0, 0, 0));
    if (view == nullptr) {
        CloseHandle(shm);
        return false;
    }
    std::string content(view);
    UnmapViewOfFile(view);
    CloseHandle(shm);
    std::istringstream iss(content);
    return parse_bootstrap_stream(iss, kv_out);
}

bool load_bootstrap_ini(std::unordered_map<std::string, std::string> &kv_out) {
    if (load_bootstrap_shm(kv_out)) return true;
    kv_out.clear();
    std::string p = bootstrap_ini_path();
    if (p.empty() || !std::filesystem::exists(p)) return false;
    std::ifstream ifs(p);
    if (!ifs) return false;
    return parse_bootstrap_stream(ifs, kv_out);
}

void signal_gdk_ready_event() {
    char ev_name[64]{};
    std::snprintf(ev_name, sizeof(ev_name), "Local\\MarrowGdkReady_%lu", GetCurrentProcessId());
    HANDLE ev = OpenEventA(EVENT_MODIFY_STATE, FALSE, ev_name);
    if (ev != nullptr) {
        SetEvent(ev);
        CloseHandle(ev);
    }
}

int32_t bootstrap_gdk_auto() {
    marrow::bedrock::GdkClientConfig cfg{};
    bool have_cfg = false;

    std::string rt_dll = read_env_str("MARROW_RUNTIME_DLL");
    if (!rt_dll.empty()) {
        cfg.marrow_lib_path = rt_dll;
        cfg.instance_dir = read_env_str("MARROW_GAME_DIR");
        cfg.world_dir = read_env_str("MARROW_WORLD_DIR");
        cfg.sigs_toml_path = read_env_str("MARROW_SIGS_TOML");
        cfg.bedrock_vanilla_rp_dir = read_env_str("MARROW_BEDROCK_RP_DIR");
        cfg.clot_paths = split_paths(read_env_str("MARROW_CLOT_PATHS"));
        cfg.headless_warp = (read_env_str("MARROW_GDK_WARP") == "1");
        cfg.start_hidden = (read_env_str("MARROW_GDK_HIDDEN") == "1");
        std::string port_s = read_env_str("MARROW_AGENT_PORT");
        if (!port_s.empty()) cfg.agent_http_port = static_cast<uint16_t>(std::strtoul(port_s.c_str(), nullptr, 10));
        have_cfg = true;
    } else {
        std::unordered_map<std::string, std::string> ini;
        if (load_bootstrap_ini(ini)) {
            cfg.marrow_lib_path = ini["runtime_dll"];
            cfg.instance_dir = ini["instance_dir"];
            cfg.world_dir = ini["world_dir"];
            cfg.sigs_toml_path = ini["sigs_toml"];
            cfg.bedrock_vanilla_rp_dir = ini["vanilla_rp_dir"];
            cfg.clot_paths = split_paths(ini["clot_paths"]);
            cfg.headless_warp = (ini["warp"] == "1");
            cfg.start_hidden = (ini["hidden"] == "1");
            if (!ini["agent_port"].empty()) {
                cfg.agent_http_port = static_cast<uint16_t>(std::strtoul(ini["agent_port"].c_str(), nullptr, 10));
            }
            have_cfg = !cfg.marrow_lib_path.empty();
        }
    }

    if (!have_cfg) {
        signal_gdk_ready_event();
        return 0;
    }

    std::lock_guard<std::mutex> lk(g_gdk_mu);
    if (g_gdk_running.load(std::memory_order_acquire)) {
        signal_gdk_ready_event();
        return 0;
    }

    cfg.enable_agent_http = true;
    cfg.enable_renderdragon_hook = !cfg.headless_warp;

    auto host = std::make_unique<marrow::bedrock::GdkClientHost>();
    std::string err;
    if (!host->start(cfg, err)) {
        std::fprintf(stderr, "[marrow-gdk] bootstrap failed: %s\n", err.c_str());
        signal_gdk_ready_event();
        return -1;
    }

    g_gdk_host = std::move(host);
    g_gdk_running.store(true, std::memory_order_release);
    std::fprintf(stderr, "[marrow-gdk] Marrow standalone Windows GDK client host active\n");
    signal_gdk_ready_event();
    return 0;
}

DWORD WINAPI gdk_bootstrap_thread(LPVOID /*param*/) {
    bootstrap_gdk_auto();
    return 0;
}

} /* namespace */

MARROW_GDK_EXPORT int32_t marrow_gdk_bootstrap(
    const char *instance_dir,
    const char *world_dir,
    const char *marrow_dll,
    const char *sigs_toml,
    const char *clot_semicolon_list
) {
    if (marrow_dll == nullptr || marrow_dll[0] == '\0') return -2;
    std::lock_guard<std::mutex> lk(g_gdk_mu);
    if (g_gdk_running.load(std::memory_order_acquire)) return 0;

    marrow::bedrock::GdkClientConfig cfg{};
    cfg.marrow_lib_path = marrow_dll;
    cfg.instance_dir = instance_dir ? instance_dir : "";
    cfg.world_dir = world_dir ? world_dir : "";
    cfg.sigs_toml_path = sigs_toml ? sigs_toml : "";
    cfg.clot_paths = split_paths(clot_semicolon_list ? clot_semicolon_list : "");
    cfg.headless_warp = false;
    cfg.enable_agent_http = true;
    cfg.enable_renderdragon_hook = true;

    auto host = std::make_unique<marrow::bedrock::GdkClientHost>();
    std::string err;
    if (!host->start(cfg, err)) {
        std::fprintf(stderr, "[marrow-gdk] marrow_gdk_bootstrap failed: %s\n", err.c_str());
        return -1;
    }
    g_gdk_host = std::move(host);
    g_gdk_running.store(true, std::memory_order_release);
    return 0;
}

MARROW_GDK_EXPORT void marrow_gdk_shutdown(void) {
    std::lock_guard<std::mutex> lk(g_gdk_mu);
    if (g_gdk_host) {
        g_gdk_host->stop();
        g_gdk_host.reset();
    }
    g_gdk_running.store(false, std::memory_order_release);
}

MARROW_GDK_EXPORT int32_t marrow_gdk_is_running(void) {
    return g_gdk_running.load(std::memory_order_acquire) ? 1 : 0;
}

BOOL WINAPI DllMain(HINSTANCE hinst, DWORD reason, LPVOID /*reserved*/) {
    if (reason == DLL_PROCESS_ATTACH) {
        DisableThreadLibraryCalls(hinst);
        /* Autostart whenever MARROW_GDK_AUTOSTART=1 OR per-PID bootstrap SHM/INI exists. */
        bool should_auto = (read_env_str("MARROW_GDK_AUTOSTART") == "1") || has_bootstrap_shm();
        if (!should_auto) {
            std::unordered_map<std::string, std::string> ini;
            should_auto = load_bootstrap_ini(ini);
        }
        if (should_auto) {
            HANDLE th = CreateThread(nullptr, 0, &gdk_bootstrap_thread, nullptr, 0, nullptr);
            if (th != nullptr) CloseHandle(th);
        }
    }
    return TRUE;
}
