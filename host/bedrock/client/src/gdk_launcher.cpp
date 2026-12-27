/* Standalone MIT Windows GDK Bedrock Client Launcher (`marrow_gdk_launcher.exe`).
 *
 * Supports three clean launch modes for unmodified Minecraft: Bedrock Edition (Windows GDK):
 * 1. `--aumid <aumid>` (default `Microsoft.MinecraftUWP_8wekyb3d8bbwe!Game`): launches the
 *    installed Store/GDK FullTrust package via Windows COM `IApplicationActivationManager`
 *    so Xbox/GDK package identity stays 100% intact, writes `%TEMP%\marrow_gdk_bootstrap.ini`,
 *    injects `marrow_bedrock_client.dll`, and waits for host attachment.
 * 2. `--attach-pid <pid>` or `--attach-running`: attaches to an already-running
 *    `Minecraft.Windows.exe` process cleanly.
 * 3. `--client <Minecraft.Windows.exe>`: launches a standalone unpacked GDK binary suspended,
 *    injects `marrow_bedrock_client.dll`, waits for bootstrap, and resumes.
 *
 * Zero LeviLauncher or closed-source PreLoader dependencies.
 */

#include "marrow/bedrock/gdk_client_spi.hpp"

#include <windows.h>
#include <objbase.h>
#include <shellapi.h>
#include <shobjidl_core.h>
#include <tlhelp32.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <filesystem>
#include <fstream>
#include <string>
#include <vector>

namespace fs = std::filesystem;

namespace {

struct GdkLauncherArgs {
    std::string client_exe;
    std::string aumid;
    DWORD       attach_pid = 0;
    bool        attach_running = false;
    bool        wait_for_exit = false;
    std::string host_dll;
    std::string runtime_dll;
    std::string instance_dir;
    std::string world_dir;
    std::string sigs_toml;
    std::string vanilla_rp_dir;
    std::string agent_port;
    std::string connect_addr;
    std::vector<std::string> clots;
    bool hidden = false;
    bool dry_run = false;
};

std::wstring utf8_to_wide(const std::string &s) {
    if (s.empty()) return {};
    int need = MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, s.c_str(), -1, nullptr, 0);
    if (need <= 0) return {};
    std::wstring w(static_cast<size_t>(need), L'\0');
    MultiByteToWideChar(CP_UTF8, MB_ERR_INVALID_CHARS, s.c_str(), -1, w.data(), need);
    if (!w.empty() && w.back() == L'\0') w.pop_back();
    return w;
}

void print_usage() {
    std::fprintf(stderr,
        "usage: marrow_gdk_launcher [--aumid <aumid> | --client <Minecraft.Windows.exe> | --attach-pid <pid> | --attach-running]\n"
        "  --host-dll <marrow_bedrock_client.dll> --runtime <marrow.dll> --instance-dir <dir>\n"
        "  [--world-dir <dir>] [--sigs <bedrock_sigs.toml>] [--vanilla-rp <dir>]\n"
        "  [--clot <pack.clot>]... [--agent-port <port>] [--hidden] [--connect <host:port>] [--wait] [--dry-run]\n");
}

bool parse_args(int argc, char **argv, GdkLauncherArgs &out) {
    for (int i = 1; i < argc; ++i) {
        std::string a = argv[i];
        auto next = [&](std::string &dst) -> bool {
            if (i + 1 >= argc) return false;
            dst = argv[++i];
            return true;
        };
        if (a == "-h" || a == "--help") {
            print_usage();
            return false;
        } else if (a == "--client") {
            if (!next(out.client_exe)) return false;
        } else if (a == "--aumid") {
            if (!next(out.aumid)) return false;
        } else if (a == "--attach-pid") {
            std::string ps;
            if (!next(ps)) return false;
            out.attach_pid = static_cast<DWORD>(std::strtoul(ps.c_str(), nullptr, 10));
        } else if (a == "--attach-running") {
            out.attach_running = true;
        } else if (a == "--wait") {
            out.wait_for_exit = true;
        } else if (a == "--host-dll") {
            if (!next(out.host_dll)) return false;
        } else if (a == "--runtime") {
            if (!next(out.runtime_dll)) return false;
        } else if (a == "--instance-dir") {
            if (!next(out.instance_dir)) return false;
        } else if (a == "--world-dir") {
            if (!next(out.world_dir)) return false;
        } else if (a == "--sigs") {
            if (!next(out.sigs_toml)) return false;
        } else if (a == "--vanilla-rp") {
            if (!next(out.vanilla_rp_dir)) return false;
        } else if (a == "--agent-port") {
            if (!next(out.agent_port)) return false;
        } else if (a == "--connect") {
            if (!next(out.connect_addr)) return false;
        } else if (a == "--hidden") {
            out.hidden = true;
        } else if (a == "--clot") {
            std::string c;
            if (!next(c)) return false;
            out.clots.push_back(std::move(c));
        } else if (a == "--dry-run") {
            out.dry_run = true;
        } else {
            std::fprintf(stderr, "error: unknown argument: %s\n", a.c_str());
            print_usage();
            return false;
        }
    }
    if (out.client_exe.empty() && out.aumid.empty() && out.attach_pid == 0 && !out.attach_running) {
        out.aumid = "Microsoft.MinecraftUWP_8wekyb3d8bbwe!Game";
    }
    if (out.host_dll.empty() || out.runtime_dll.empty() || out.instance_dir.empty()) {
        std::fprintf(stderr, "error: --host-dll, --runtime, and --instance-dir are required\n");
        print_usage();
        return false;
    }
    return true;
}

DWORD find_running_minecraft_pid() {
    HANDLE snap = CreateToolhelp32Snapshot(TH32CS_SNAPPROCESS, 0);
    if (snap == INVALID_HANDLE_VALUE) return 0;
    PROCESSENTRY32W pe{};
    pe.dwSize = sizeof(pe);
    DWORD found = 0;
    if (Process32FirstW(snap, &pe)) {
        do {
            if (_wcsicmp(pe.szExeFile, L"Minecraft.Windows.exe") == 0) {
                found = pe.th32ProcessID;
                break;
            }
        } while (Process32NextW(snap, &pe));
    }
    CloseHandle(snap);
    return found;
}

std::string format_bootstrap_ini(
    DWORD pid,
    const std::string &runtime_dll,
    const std::string &instance_dir,
    const std::string &world_dir,
    const std::string &sigs_toml,
    const std::string &vanilla_rp_dir,
    const std::string &clots_joined,
    const std::string &agent_port,
    bool hidden
) {
    std::string out;
    out.reserve(1024);
    out += "pid=" + std::to_string(pid) + "\n";
    out += "runtime_dll=" + runtime_dll + "\n";
    out += "instance_dir=" + instance_dir + "\n";
    out += "world_dir=" + world_dir + "\n";
    out += "sigs_toml=" + sigs_toml + "\n";
    out += "vanilla_rp_dir=" + vanilla_rp_dir + "\n";
    out += "clot_paths=" + clots_joined + "\n";
    out += "agent_port=" + agent_port + "\n";
    out += std::string("hidden=") + (hidden ? "1" : "0") + "\n";
    return out;
}

HANDLE create_bootstrap_shm(DWORD pid, const std::string &content) {
    char shm_name[64]{};
    std::snprintf(shm_name, sizeof(shm_name), "Local\\MarrowGdkBootstrap_%lu", pid);
    const DWORD bytes = static_cast<DWORD>(content.size() + 1u);
    HANDLE shm = CreateFileMappingA(INVALID_HANDLE_VALUE, nullptr, PAGE_READWRITE, 0, bytes, shm_name);
    if (shm == nullptr) return nullptr;
    void *view = MapViewOfFile(shm, FILE_MAP_WRITE, 0, 0, bytes);
    if (view == nullptr) {
        CloseHandle(shm);
        return nullptr;
    }
    std::memcpy(view, content.c_str(), bytes);
    UnmapViewOfFile(view);
    return shm;
}

bool write_bootstrap_ini(const std::string &content, std::string &out_ini_path) {
    char tmp_dir[MAX_PATH]{};
    DWORD n = GetTempPathA(MAX_PATH, tmp_dir);
    if (n == 0 || n >= MAX_PATH) return false;
    out_ini_path = std::string(tmp_dir) + "marrow_gdk_bootstrap.ini";
    std::ofstream ofs(out_ini_path, std::ios::binary | std::ios::trunc);
    if (!ofs) return false;
    ofs.write(content.data(), static_cast<std::streamsize>(content.size()));
    return static_cast<bool>(ofs);
}

bool launch_minecraft_connect_uri(const std::string &host_port) {
    if (host_port.empty()) return false;
    std::string host = host_port;
    std::string port = "19132";
    size_t colon = host_port.rfind(':');
    if (colon != std::string::npos && colon + 1u < host_port.size()) {
        host = host_port.substr(0, colon);
        port = host_port.substr(colon + 1u);
    }
    std::string uri = "minecraft://connect/?serverUrl=" + host + "&serverPort=" + port;
    std::wstring wuri = utf8_to_wide(uri);
    HINSTANCE res = ShellExecuteW(nullptr, L"open", wuri.c_str(), nullptr, nullptr, SW_SHOWNOACTIVATE);
    return reinterpret_cast<uintptr_t>(res) > 32u;
}

bool activate_store_gdk_app(const std::string &aumid, DWORD &out_pid) {
    out_pid = 0;
    HRESULT hr = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    bool com_inited = SUCCEEDED(hr);
    IApplicationActivationManager *aam = nullptr;
    hr = CoCreateInstance(CLSID_ApplicationActivationManager, nullptr, CLSCTX_LOCAL_SERVER,
                          IID_PPV_ARGS(&aam));
    if (FAILED(hr) || aam == nullptr) {
        std::fprintf(stderr, "error: CoCreateInstance(ApplicationActivationManager) failed (0x%08lX)\n",
                     static_cast<unsigned long>(hr));
        if (com_inited) CoUninitialize();
        return false;
    }

    std::wstring waumid = utf8_to_wide(aumid);
    DWORD pid = 0;
    hr = aam->ActivateApplication(waumid.c_str(), nullptr, AO_NONE, &pid);
    aam->Release();
    if (com_inited) CoUninitialize();

    if (FAILED(hr) || pid == 0) {
        std::fprintf(stderr, "error: ActivateApplication('%s') failed (0x%08lX)\n",
                     aumid.c_str(), static_cast<unsigned long>(hr));
        return false;
    }
    out_pid = pid;
    return true;
}

bool inject_dll(HANDLE hproc, const std::wstring &dll_abs_path) {
    size_t byte_len = (dll_abs_path.size() + 1u) * sizeof(wchar_t);
    void *remote_buf = VirtualAllocEx(hproc, nullptr, byte_len, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    if (!remote_buf) {
        std::fprintf(stderr, "error: VirtualAllocEx failed (%lu)\n", GetLastError());
        return false;
    }
    SIZE_T written = 0;
    if (!WriteProcessMemory(hproc, remote_buf, dll_abs_path.c_str(), byte_len, &written) || written != byte_len) {
        std::fprintf(stderr, "error: WriteProcessMemory failed (%lu)\n", GetLastError());
        VirtualFreeEx(hproc, remote_buf, 0, MEM_RELEASE);
        return false;
    }
    HMODULE k32 = GetModuleHandleW(L"kernel32.dll");
    FARPROC load_lib = k32 ? GetProcAddress(k32, "LoadLibraryW") : nullptr;
    if (!load_lib) {
        VirtualFreeEx(hproc, remote_buf, 0, MEM_RELEASE);
        return false;
    }
    HANDLE th = CreateRemoteThread(hproc, nullptr, 0,
                                   reinterpret_cast<LPTHREAD_START_ROUTINE>(load_lib),
                                   remote_buf, 0, nullptr);
    if (!th) {
        std::fprintf(stderr, "error: CreateRemoteThread failed (%lu)\n", GetLastError());
        VirtualFreeEx(hproc, remote_buf, 0, MEM_RELEASE);
        return false;
    }
    DWORD wrc = WaitForSingleObject(th, 15000);
    DWORD mod = 0;
    GetExitCodeThread(th, &mod);
    CloseHandle(th);
    VirtualFreeEx(hproc, remote_buf, 0, MEM_RELEASE);
    if (wrc != WAIT_OBJECT_0 || mod == 0) {
        std::fprintf(stderr, "error: remote LoadLibraryW failed (wait=%lu, mod=0x%lX)\n", wrc, mod);
        return false;
    }
    return true;
}

} /* namespace */

int main(int argc, char **argv) {
    GdkLauncherArgs args{};
    if (!parse_args(argc, argv, args)) return 2;

    std::error_code ec;
    fs::path host_dll     = fs::absolute(fs::path(args.host_dll), ec);
    fs::path runtime_dll  = fs::absolute(fs::path(args.runtime_dll), ec);
    fs::path instance_dir = fs::absolute(fs::path(args.instance_dir), ec);
    /* Without --world-dir every world gets its own folder for mod data. */
    fs::path world_dir    = args.world_dir.empty() ? fs::path() : fs::absolute(fs::path(args.world_dir), ec);
    std::string sigs_abs  = args.sigs_toml.empty() ? "" : fs::absolute(fs::path(args.sigs_toml), ec).string();
    std::string rp_abs    = args.vanilla_rp_dir.empty() ? "" : fs::absolute(fs::path(args.vanilla_rp_dir), ec).string();

    if (!fs::exists(host_dll)) {
        std::fprintf(stderr, "error: client host DLL not found: %s\n", host_dll.string().c_str());
        return 1;
    }
    if (!fs::exists(runtime_dll)) {
        std::fprintf(stderr, "error: marrow runtime DLL not found: %s\n", runtime_dll.string().c_str());
        return 1;
    }

    std::string err;
    if (!marrow::bedrock::validate_gdk_instance_no_reparse_children(instance_dir.string(), err)) {
        std::fprintf(stderr, "error: %s\n", err.c_str());
        return 1;
    }
    fs::create_directories(instance_dir, ec);
    if (!marrow::bedrock::ensure_bedrock_options_dx12((instance_dir / "options.txt").string(), err)) {
        std::fprintf(stderr, "error: %s\n", err.c_str());
        return 1;
    }

    if (args.dry_run) {
        std::fprintf(stdout,
            "marrow_gdk_launcher: dry-run ok\n"
            "  mode=%s\n  host_dll=%s\n  runtime=%s\n  instance_dir=%s\n  dx12_options=ready\n",
            !args.client_exe.empty() ? args.client_exe.c_str()
                : (args.attach_pid != 0 ? "attach-pid"
                : (args.attach_running ? "attach-running" : args.aumid.c_str())),
            host_dll.string().c_str(), runtime_dll.string().c_str(), instance_dir.string().c_str());
        return 0;
    }

    std::string clots_joined;
    for (size_t i = 0; i < args.clots.size(); ++i) {
        if (i > 0) clots_joined.push_back(';');
        clots_joined += fs::absolute(fs::path(args.clots[i]), ec).string();
    }

    /* Mode 1/2: Store AUMID Activation or Attach to running Minecraft.Windows.exe */
    if (args.client_exe.empty()) {
        DWORD pid = args.attach_pid;
        if (args.attach_running && pid == 0) {
            pid = find_running_minecraft_pid();
            if (pid == 0) {
                std::fprintf(stderr, "error: no running Minecraft.Windows.exe process found\n");
                return 1;
            }
        }
        if (pid == 0) {
            DWORD act_pid = 0;
            if (!activate_store_gdk_app(args.aumid, act_pid)) {
                return 1;
            }
            /* Microsoft Store GDK packages first start transient gamelaunchhelper.exe, which
             * spawns the real Minecraft.Windows.exe and exits. Wait until Minecraft.Windows.exe
             * is actually live before injecting marrow_bedrock_client.dll. */
            auto is_minecraft_exe = [](DWORD p) -> bool {
                HANDLE hp = OpenProcess(PROCESS_QUERY_LIMITED_INFORMATION, FALSE, p);
                if (hp == nullptr) return false;
                wchar_t buf[MAX_PATH]{};
                DWORD sz = MAX_PATH;
                bool ok = QueryFullProcessImageNameW(hp, 0, buf, &sz) != FALSE;
                CloseHandle(hp);
                if (!ok) return false;
                std::wstring path(buf, sz);
                auto slash = path.find_last_of(L"\\/");
                std::wstring base = (slash == std::wstring::npos) ? path : path.substr(slash + 1);
                return _wcsicmp(base.c_str(), L"Minecraft.Windows.exe") == 0;
            };
            if (is_minecraft_exe(act_pid)) {
                pid = act_pid;
            } else {
                std::fprintf(stdout, "[marrow-gdk-launcher] activated %s bootstrapper (pid=%lu), waiting for Minecraft.Windows.exe...\n",
                             args.aumid.c_str(), act_pid);
                for (int tries = 0; tries < 150 && pid == 0; ++tries) {
                    Sleep(100);
                    pid = find_running_minecraft_pid();
                }
                if (pid == 0) {
                    std::fprintf(stderr, "error: timed out waiting for Minecraft.Windows.exe after Store activation\n");
                    return 1;
                }
            }
            std::fprintf(stdout, "[marrow-gdk-launcher] resolved Minecraft.Windows.exe (pid=%lu)\n", pid);
        } else {
            std::fprintf(stdout, "[marrow-gdk-launcher] attaching to Minecraft.Windows.exe (pid=%lu)\n", pid);
        }

        std::string bootstrap_text = format_bootstrap_ini(
            pid, runtime_dll.string(), instance_dir.string(), world_dir.string(),
            sigs_abs, rp_abs, clots_joined, args.agent_port, args.hidden
        );
        /* Publish bootstrap config via per-PID Local shared memory (immune to %TEMP%
         * mismatches between launcher shell and UWP-activated Minecraft.Windows.exe)
         * and also write the legacy INI file fallback. */
        HANDLE bootstrap_shm = create_bootstrap_shm(pid, bootstrap_text);
        std::string ini_path;
        bool wrote_ini = write_bootstrap_ini(bootstrap_text, ini_path);
        if (bootstrap_shm == nullptr && !wrote_ini) {
            std::fprintf(stderr, "error: failed to publish GDK bootstrap config\n");
            return 1;
        }

        HANDLE hproc = OpenProcess(
            PROCESS_CREATE_THREAD | PROCESS_QUERY_INFORMATION | PROCESS_VM_OPERATION |
            PROCESS_VM_WRITE | PROCESS_VM_READ | SYNCHRONIZE,
            FALSE, pid
        );
        if (hproc == nullptr) {
            std::fprintf(stderr, "error: OpenProcess(pid=%lu) failed (%lu)\n", pid, GetLastError());
            if (bootstrap_shm != nullptr) CloseHandle(bootstrap_shm);
            return 1;
        }

        char ready_ev_name[64]{};
        std::snprintf(ready_ev_name, sizeof(ready_ev_name), "Local\\MarrowGdkReady_%lu", pid);
        HANDLE ready_ev = CreateEventA(nullptr, TRUE, FALSE, ready_ev_name);

        if (!inject_dll(hproc, host_dll.wstring())) {
            if (ready_ev != nullptr) CloseHandle(ready_ev);
            if (bootstrap_shm != nullptr) CloseHandle(bootstrap_shm);
            CloseHandle(hproc);
            return 1;
        }

        if (ready_ev != nullptr) {
            DWORD wrc = WaitForSingleObject(ready_ev, 30000);
            if (wrc != WAIT_OBJECT_0) {
                std::fprintf(stderr, "[marrow-gdk-launcher] warning: timed out waiting for GDK bootstrap event\n");
            }
            CloseHandle(ready_ev);
        }
        if (bootstrap_shm != nullptr) {
            CloseHandle(bootstrap_shm);
        }

        std::fprintf(stdout,
            "[marrow-gdk-launcher] Marrow GDK host attached (pid=%lu, hidden=%s)\n"
            "  control.json: %s\n  log: %s\n  overlay hotkey: F9\n",
            pid, args.hidden ? "true" : "false",
            (instance_dir / ".marrow" / "control.json").string().c_str(),
            (instance_dir / ".marrow" / "gdk_host.log").string().c_str());

        if (!args.connect_addr.empty()) {
            if (launch_minecraft_connect_uri(args.connect_addr)) {
                std::fprintf(stdout, "[marrow-gdk-launcher] dispatched minecraft://connect to %s\n",
                             args.connect_addr.c_str());
            } else {
                std::fprintf(stderr, "[marrow-gdk-launcher] warning: failed to dispatch minecraft://connect to %s\n",
                             args.connect_addr.c_str());
            }
        }

        if (args.wait_for_exit) {
            WaitForSingleObject(hproc, INFINITE);
        }
        CloseHandle(hproc);
        return 0;
    }

    /* Mode 3: Direct suspended CreateProcessW launch for unpacked/dev binaries */
    fs::path client_exe = fs::absolute(fs::path(args.client_exe), ec);
    if (!fs::exists(client_exe)) {
        std::fprintf(stderr, "error: Minecraft.Windows.exe not found: %s\n", client_exe.string().c_str());
        return 1;
    }

    SetEnvironmentVariableW(L"MARROW_GDK_AUTOSTART", L"1");
    SetEnvironmentVariableW(L"MARROW_RUNTIME_DLL", runtime_dll.c_str());
    SetEnvironmentVariableW(L"MARROW_GAME_DIR", instance_dir.c_str());
    SetEnvironmentVariableW(L"MARROW_WORLD_DIR", world_dir.c_str());
    if (!sigs_abs.empty()) {
        std::wstring ws = utf8_to_wide(sigs_abs);
        SetEnvironmentVariableW(L"MARROW_SIGS_TOML", ws.c_str());
    }
    if (!rp_abs.empty()) {
        std::wstring wrp = utf8_to_wide(rp_abs);
        SetEnvironmentVariableW(L"MARROW_BEDROCK_RP_DIR", wrp.c_str());
    }
    if (!clots_joined.empty()) {
        std::wstring wc = utf8_to_wide(clots_joined);
        SetEnvironmentVariableW(L"MARROW_CLOT_PATHS", wc.c_str());
    }
    if (!args.agent_port.empty()) {
        std::wstring wp = utf8_to_wide(args.agent_port);
        SetEnvironmentVariableW(L"MARROW_AGENT_PORT", wp.c_str());
    }
    if (args.hidden) {
        SetEnvironmentVariableW(L"MARROW_GDK_HIDDEN", L"1");
    }

    STARTUPINFOW si{};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi{};
    std::wstring cmdline = L"\"" + client_exe.wstring() + L"\"";
    std::wstring cwd = client_exe.parent_path().wstring();

    if (!CreateProcessW(client_exe.c_str(), cmdline.data(), nullptr, nullptr, FALSE,
                        CREATE_SUSPENDED, nullptr, cwd.c_str(), &si, &pi)) {
        std::fprintf(stderr, "error: CreateProcessW failed for GDK client (%lu)\n", GetLastError());
        return 1;
    }

    char ready_ev_name[64]{};
    std::snprintf(ready_ev_name, sizeof(ready_ev_name), "Local\\MarrowGdkReady_%lu", pi.dwProcessId);
    HANDLE ready_ev = CreateEventA(nullptr, TRUE, FALSE, ready_ev_name);

    if (!inject_dll(pi.hProcess, host_dll.wstring())) {
        if (ready_ev != nullptr) CloseHandle(ready_ev);
        TerminateProcess(pi.hProcess, 1);
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
        return 1;
    }

    if (ready_ev != nullptr) {
        WaitForSingleObject(ready_ev, 30000);
        CloseHandle(ready_ev);
    }

    ResumeThread(pi.hThread);
    WaitForSingleObject(pi.hProcess, INFINITE);
    DWORD rc = 0;
    GetExitCodeProcess(pi.hProcess, &rc);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return static_cast<int>(rc);
}
