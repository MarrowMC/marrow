/* Standalone Bedrock Dedicated Server dynamic library entrypoint:
 * - Windows: injected into unmodified `bedrock_server.exe` by `marrow_bds_launcher.exe`
 *   (starts cleanly on a bootstrap thread outside the OS loader lock).
 * - Linux: preloaded into unmodified `bedrock_server` via `LD_PRELOAD=libmarrow_bedrock_server.so`.
 *
 * Permissive MIT standalone bootstrap. Zero LeviLamina or closed-source PreLoader deps.
 */

#include "marrow/bedrock/bds_platform_spi.hpp"
#include "marrow/bedrock/bedrock_host_runtime.hpp"

#include <atomic>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <memory>
#include <mutex>
#include <string>
#include <vector>

#ifdef _WIN32
#include <windows.h>
#define MARROW_BDS_EXPORT extern "C" __declspec(dllexport)
#else
#define MARROW_BDS_EXPORT extern "C" __attribute__((visibility("default")))
#endif

namespace {

std::mutex g_bds_mu;
std::unique_ptr<marrow::bedrock::StandaloneBdsPlatformSpi> g_bds_spi;
std::unique_ptr<marrow::bedrock::BedrockHostRuntime>       g_bds_runtime;
std::atomic<bool> g_bds_running{false};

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
        if (pos > start) {
            out.push_back(joined.substr(start, pos - start));
        }
        if (pos == joined.size()) break;
        start = pos + 1;
    }
    return out;
}

int32_t bootstrap_from_env() {
    std::string rt_dll = read_env_str("MARROW_RUNTIME_DLL");
    if (rt_dll.empty()) {
        return 0; /* Loaded passively (e.g. inspection or manual C API call). */
    }
    std::string game_dir  = read_env_str("MARROW_GAME_DIR");
    std::string world_dir = read_env_str("MARROW_WORLD_DIR");
    std::string sigs_toml = read_env_str("MARROW_SIGS_TOML");
    std::string clots     = read_env_str("MARROW_CLOT_PATHS");

    std::lock_guard<std::mutex> lk(g_bds_mu);
    if (g_bds_running.load(std::memory_order_acquire)) {
        return 0;
    }

    marrow::bedrock::BdsSpiConfig spi_cfg{};
#ifdef _WIN32
    spi_cfg.target = marrow::bedrock::PlatformTarget::WindowsBds;
#else
    spi_cfg.target = marrow::bedrock::PlatformTarget::LinuxBds;
#endif
    spi_cfg.mc_version_code = marrow::bedrock::BEDROCK_HOST_MC_CODE;
    spi_cfg.version_key = marrow::bedrock::BEDROCK_HOST_SIGS_VERSION;
    spi_cfg.server_dir = game_dir;
    spi_cfg.world_dir = world_dir;
    spi_cfg.sigs_toml_path = sigs_toml;
    spi_cfg.require_all_hooks = false;

    auto spi = std::make_unique<marrow::bedrock::StandaloneBdsPlatformSpi>(std::move(spi_cfg));
    auto rt  = std::make_unique<marrow::bedrock::BedrockHostRuntime>(*spi);

    marrow::bedrock::BedrockHostConfig cfg{};
    cfg.marrow_lib_path = rt_dll;
    cfg.game_dir = game_dir;
    cfg.world_dir = world_dir;
    cfg.clot_paths = split_paths(clots);
    cfg.is_server = true;
    cfg.headless = true;
    cfg.enable_agent_http = true;
    cfg.mc_version_code = marrow::bedrock::BEDROCK_HOST_MC_CODE;
    std::string port_s = read_env_str("MARROW_AGENT_PORT");
    if (!port_s.empty()) {
        unsigned long p = std::strtoul(port_s.c_str(), nullptr, 10);
        if (p <= 65535UL) cfg.agent_http_port = static_cast<uint16_t>(p);
    }

    std::string err;
    if (!rt->start(cfg, err)) {
        std::fprintf(stderr, "[marrow-bds] bootstrap failed: %s\n", err.c_str());
        return -1;
    }

    g_bds_spi = std::move(spi);
    g_bds_runtime = std::move(rt);
    g_bds_running.store(true, std::memory_order_release);
    std::fprintf(stderr, "[marrow-bds] Marrow standalone Bedrock server host active (agent port=%u)\n",
                 static_cast<unsigned>(g_bds_runtime->agent_http_port()));
    return 0;
}

} /* namespace */

MARROW_BDS_EXPORT int32_t marrow_bds_bootstrap(
    const char *game_dir,
    const char *world_dir,
    const char *marrow_dll,
    const char *sigs_toml,
    const char *clot_semicolon_list
) {
    if (marrow_dll == nullptr || marrow_dll[0] == '\0') {
        return -2;
    }
    std::lock_guard<std::mutex> lk(g_bds_mu);
    if (g_bds_running.load(std::memory_order_acquire)) {
        return 0;
    }

    marrow::bedrock::BdsSpiConfig spi_cfg{};
#ifdef _WIN32
    spi_cfg.target = marrow::bedrock::PlatformTarget::WindowsBds;
#else
    spi_cfg.target = marrow::bedrock::PlatformTarget::LinuxBds;
#endif
    spi_cfg.mc_version_code = marrow::bedrock::BEDROCK_HOST_MC_CODE;
    spi_cfg.version_key = marrow::bedrock::BEDROCK_HOST_SIGS_VERSION;
    spi_cfg.server_dir = game_dir ? game_dir : "";
    spi_cfg.world_dir  = world_dir ? world_dir : "";
    spi_cfg.sigs_toml_path = sigs_toml ? sigs_toml : "";

    auto spi = std::make_unique<marrow::bedrock::StandaloneBdsPlatformSpi>(std::move(spi_cfg));
    auto rt  = std::make_unique<marrow::bedrock::BedrockHostRuntime>(*spi);

    marrow::bedrock::BedrockHostConfig cfg{};
    cfg.marrow_lib_path = marrow_dll;
    cfg.game_dir = game_dir ? game_dir : "";
    cfg.world_dir = world_dir ? world_dir : "";
    cfg.clot_paths = split_paths(clot_semicolon_list ? clot_semicolon_list : "");
    cfg.is_server = true;
    cfg.headless = true;
    cfg.enable_agent_http = true;

    std::string err;
    if (!rt->start(cfg, err)) {
        std::fprintf(stderr, "[marrow-bds] marrow_bds_bootstrap failed: %s\n", err.c_str());
        return -1;
    }
    g_bds_spi = std::move(spi);
    g_bds_runtime = std::move(rt);
    g_bds_running.store(true, std::memory_order_release);
    return 0;
}

MARROW_BDS_EXPORT void marrow_bds_shutdown(void) {
    std::lock_guard<std::mutex> lk(g_bds_mu);
    if (g_bds_runtime) {
        g_bds_runtime->stop();
        g_bds_runtime.reset();
    }
    g_bds_spi.reset();
    g_bds_running.store(false, std::memory_order_release);
}

MARROW_BDS_EXPORT int32_t marrow_bds_is_running(void) {
    return g_bds_running.load(std::memory_order_acquire) ? 1 : 0;
}

#ifdef _WIN32

namespace {

DWORD WINAPI win_bootstrap_thread(LPVOID /*param*/) {
    bootstrap_from_env();
    /* Signal launcher (if waiting) that hooks, marrow.dll, and MBPK virtual packs are ready. */
    char ev_name[64]{};
    std::snprintf(ev_name, sizeof(ev_name), "Local\\MarrowBdsReady_%lu", GetCurrentProcessId());
    HANDLE ev = OpenEventA(EVENT_MODIFY_STATE, FALSE, ev_name);
    if (ev != nullptr) {
        SetEvent(ev);
        CloseHandle(ev);
    }
    return 0;
}

} /* namespace */

BOOL WINAPI DllMain(HINSTANCE hinst, DWORD reason, LPVOID /*reserved*/) {
    if (reason == DLL_PROCESS_ATTACH) {
        DisableThreadLibraryCalls(hinst);
        if (read_env_str("MARROW_BDS_AUTOSTART") == "1") {
            HANDLE th = CreateThread(nullptr, 0, &win_bootstrap_thread, nullptr, 0, nullptr);
            if (th != nullptr) {
                CloseHandle(th);
            }
        }
    } else if (reason == DLL_PROCESS_DETACH) {
        /* Avoid heavy synchronization if process is terminating abruptly. */
    }
    return TRUE;
}

#else

__attribute__((constructor))
static void linux_bds_preload_init(void) {
    if (read_env_str("MARROW_BDS_AUTOSTART") == "1") {
        bootstrap_from_env();
    }
}

__attribute__((destructor))
static void linux_bds_preload_fini(void) {
    marrow_bds_shutdown();
}

#endif
