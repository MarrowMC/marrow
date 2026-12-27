/* Standalone MIT Windows Bedrock Dedicated Server Launcher (`marrow_bds_launcher.exe`).
 *
 * Launches an unmodified `bedrock_server.exe` in a suspended state, injects
 * `marrow_bedrock_server.dll` via `LoadLibraryW`, verifies attachment, resumes BDS,
 * and binds the child to a Job Object so Ctrl-C / parent termination cleans up cleanly.
 *
 * Zero LeviLamina or proprietary PreLoader dependencies.
 */

#include <windows.h>

#include <cstdio>
#include <cstdlib>
#include <filesystem>
#include <string>
#include <vector>

namespace fs = std::filesystem;

namespace {

struct LauncherArgs {
    std::string bds_exe;
    std::string host_dll;
    std::string runtime_dll;
    std::string game_dir;
    std::string world_dir;
    std::string sigs_toml;
    std::string agent_port;
    std::vector<std::string> clots;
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

bool is_reparse_point(const fs::path &p) {
    DWORD attrs = GetFileAttributesW(p.c_str());
    return (attrs != INVALID_FILE_ATTRIBUTES) && ((attrs & FILE_ATTRIBUTE_REPARSE_POINT) != 0);
}

void print_usage() {
    std::fprintf(stderr,
        "usage: marrow_bds_launcher --bds <bedrock_server.exe> --host-dll <marrow_bedrock_server.dll> "
        "--runtime <marrow.dll> [--game-dir <dir>] [--world-dir <dir>] [--sigs <bedrock_sigs.toml>] "
        "[--clot <pack.clot>]... [--agent-port <port>] [--dry-run]\n");
}

bool parse_args(int argc, char **argv, LauncherArgs &out) {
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
        } else if (a == "--bds") {
            if (!next(out.bds_exe)) return false;
        } else if (a == "--host-dll") {
            if (!next(out.host_dll)) return false;
        } else if (a == "--runtime") {
            if (!next(out.runtime_dll)) return false;
        } else if (a == "--game-dir") {
            if (!next(out.game_dir)) return false;
        } else if (a == "--world-dir") {
            if (!next(out.world_dir)) return false;
        } else if (a == "--sigs") {
            if (!next(out.sigs_toml)) return false;
        } else if (a == "--agent-port") {
            if (!next(out.agent_port)) return false;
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
    if (out.bds_exe.empty() || out.host_dll.empty() || out.runtime_dll.empty()) {
        std::fprintf(stderr, "error: --bds, --host-dll, and --runtime are required\n");
        print_usage();
        return false;
    }
    return true;
}

bool inject_dll_into_process(HANDLE hproc, const std::wstring &dll_abs_path) {
    size_t byte_len = (dll_abs_path.size() + 1u) * sizeof(wchar_t);
    void *remote_buf = VirtualAllocEx(hproc, nullptr, byte_len, MEM_COMMIT | MEM_RESERVE, PAGE_READWRITE);
    if (remote_buf == nullptr) {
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
    if (load_lib == nullptr) {
        std::fprintf(stderr, "error: failed to resolve kernel32!LoadLibraryW\n");
        VirtualFreeEx(hproc, remote_buf, 0, MEM_RELEASE);
        return false;
    }

    HANDLE remote_thread = CreateRemoteThread(
        hproc, nullptr, 0,
        reinterpret_cast<LPTHREAD_START_ROUTINE>(load_lib),
        remote_buf, 0, nullptr
    );
    if (remote_thread == nullptr) {
        std::fprintf(stderr, "error: CreateRemoteThread failed (%lu)\n", GetLastError());
        VirtualFreeEx(hproc, remote_buf, 0, MEM_RELEASE);
        return false;
    }

    DWORD wait_rc = WaitForSingleObject(remote_thread, 15000);
    DWORD exit_code = 0;
    GetExitCodeThread(remote_thread, &exit_code);
    CloseHandle(remote_thread);
    VirtualFreeEx(hproc, remote_buf, 0, MEM_RELEASE);

    if (wait_rc != WAIT_OBJECT_0 || exit_code == 0) {
        std::fprintf(stderr, "error: remote LoadLibraryW failed (wait=%lu, mod=0x%lX)\n", wait_rc, exit_code);
        return false;
    }
    return true;
}

} /* namespace */

int main(int argc, char **argv) {
    LauncherArgs args{};
    if (!parse_args(argc, argv, args)) {
        return 2;
    }

    std::error_code ec;
    fs::path bds_path = fs::absolute(fs::path(args.bds_exe), ec);
    fs::path dll_path = fs::absolute(fs::path(args.host_dll), ec);
    fs::path rt_path  = fs::absolute(fs::path(args.runtime_dll), ec);
    fs::path game_dir = args.game_dir.empty() ? bds_path.parent_path() : fs::absolute(fs::path(args.game_dir), ec);
    fs::path world_dir = args.world_dir.empty() ? (game_dir / "worlds" / "Bedrock level")
                                                : fs::absolute(fs::path(args.world_dir), ec);

    if (!fs::exists(dll_path)) {
        std::fprintf(stderr, "error: host DLL not found: %s\n", dll_path.string().c_str());
        return 1;
    }
    if (!fs::exists(rt_path)) {
        std::fprintf(stderr, "error: marrow runtime DLL not found: %s\n", rt_path.string().c_str());
        return 1;
    }
    if (!args.dry_run && !fs::exists(bds_path)) {
        std::fprintf(stderr, "error: bedrock_server.exe not found: %s\n", bds_path.string().c_str());
        return 1;
    }
    if (is_reparse_point(game_dir / "config") || is_reparse_point(game_dir / ".marrow")) {
        std::fprintf(stderr, "error: game_dir/config or .marrow is a reparse point (unsupported by files_ro/cache_io)\n");
        return 1;
    }

    std::string clots_joined;
    for (size_t i = 0; i < args.clots.size(); ++i) {
        if (i > 0) clots_joined.push_back(';');
        clots_joined += fs::absolute(fs::path(args.clots[i]), ec).string();
    }

    if (args.dry_run) {
        std::fprintf(stdout,
            "marrow_bds_launcher: dry-run ok\n"
            "  bds=%s\n  host_dll=%s\n  runtime=%s\n  game_dir=%s\n  world_dir=%s\n",
            bds_path.string().c_str(), dll_path.string().c_str(), rt_path.string().c_str(),
            game_dir.string().c_str(), world_dir.string().c_str());
        return 0;
    }

    /* Configure child environment inherited by suspended bedrock_server.exe. */
    SetEnvironmentVariableW(L"MARROW_BDS_AUTOSTART", L"1");
    SetEnvironmentVariableW(L"MARROW_RUNTIME_DLL", rt_path.c_str());
    SetEnvironmentVariableW(L"MARROW_GAME_DIR", game_dir.c_str());
    SetEnvironmentVariableW(L"MARROW_WORLD_DIR", world_dir.c_str());
    if (!args.sigs_toml.empty()) {
        fs::path sigs = fs::absolute(fs::path(args.sigs_toml), ec);
        SetEnvironmentVariableW(L"MARROW_SIGS_TOML", sigs.c_str());
    }
    if (!clots_joined.empty()) {
        std::wstring wclots = utf8_to_wide(clots_joined);
        SetEnvironmentVariableW(L"MARROW_CLOT_PATHS", wclots.c_str());
    }
    if (!args.agent_port.empty()) {
        std::wstring wport = utf8_to_wide(args.agent_port);
        SetEnvironmentVariableW(L"MARROW_AGENT_PORT", wport.c_str());
    }

    STARTUPINFOW si{};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi{};
    std::wstring cmdline = L"\"" + bds_path.wstring() + L"\"";
    std::wstring cwd = game_dir.wstring();

    if (!CreateProcessW(
            bds_path.c_str(), cmdline.data(), nullptr, nullptr, FALSE,
            CREATE_SUSPENDED, nullptr, cwd.c_str(), &si, &pi)) {
        std::fprintf(stderr, "error: CreateProcessW failed for BDS (%lu)\n", GetLastError());
        return 1;
    }

    HANDLE job = CreateJobObjectW(nullptr, nullptr);
    if (job != nullptr) {
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION jeli{};
        jeli.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        SetInformationJobObject(job, JobObjectExtendedLimitInformation, &jeli, sizeof(jeli));
        AssignProcessToJobObject(job, pi.hProcess);
    }

    char ready_ev_name[64]{};
    std::snprintf(ready_ev_name, sizeof(ready_ev_name), "Local\\MarrowBdsReady_%lu", pi.dwProcessId);
    HANDLE ready_ev = CreateEventA(nullptr, TRUE, FALSE, ready_ev_name);

    if (!inject_dll_into_process(pi.hProcess, dll_path.wstring())) {
        if (ready_ev != nullptr) CloseHandle(ready_ev);
        TerminateProcess(pi.hProcess, 1);
        CloseHandle(pi.hThread);
        CloseHandle(pi.hProcess);
        if (job != nullptr) CloseHandle(job);
        return 1;
    }

    /* Wait for bootstrap thread to finish loading marrow.dll, mounting MBPK virtual packs,
     * and installing BDS hooks BEFORE resuming bedrock_server.exe's main thread. */
    if (ready_ev != nullptr) {
        DWORD wrc = WaitForSingleObject(ready_ev, 30000);
        if (wrc != WAIT_OBJECT_0) {
            std::fprintf(stderr, "[marrow-launcher] warning: timed out waiting for BDS bootstrap signal\n");
        }
        CloseHandle(ready_ev);
    }

    ResumeThread(pi.hThread);
    WaitForSingleObject(pi.hProcess, INFINITE);

    DWORD bds_exit = 0;
    GetExitCodeProcess(pi.hProcess, &bds_exit);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    if (job != nullptr) CloseHandle(job);
    return static_cast<int>(bds_exit);
}
