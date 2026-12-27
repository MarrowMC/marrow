#!/usr/bin/env bash
# Launches unmodified Linux Minecraft: Bedrock Dedicated Server via LD_PRELOAD
# with the standalone Marrow C++20 Bedrock host (`libmarrow_bedrock_server.so` + `libmarrow.so`).
set -euo pipefail

if [ $# -lt 1 ]; then
    echo "usage: $0 <path/to/bedrock_server> [pack.clot ...]" >&2
    exit 2
fi

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
REPO_ROOT="$(cd "${SCRIPT_DIR}/../.." && pwd)"
BDS_BIN="$(readlink -f "$1")"
shift

HOST_SO="${SCRIPT_DIR}/build/libmarrow_bedrock_server.so"
RUNTIME_SO="${REPO_ROOT}/packages/runtime/build/libmarrow.so"
SIGS_TOML="${SCRIPT_DIR}/bedrock_sigs.toml"
GAME_DIR="$(dirname "${BDS_BIN}")"
WORLD_DIR="${MARROW_WORLD_DIR:-${GAME_DIR}/worlds/Bedrock level}"

if [ ! -f "${HOST_SO}" ]; then
    "${SCRIPT_DIR}/build-bedrock.sh"
fi

CLOTS=""
for c in "$@"; do
    abs_c="$(readlink -f "$c")"
    if [ -n "${CLOTS}" ]; then CLOTS="${CLOTS};${abs_c}"; else CLOTS="${abs_c}"; fi
done

export MARROW_BDS_AUTOSTART=1
export MARROW_RUNTIME_DLL="${RUNTIME_SO}"
export MARROW_GAME_DIR="${GAME_DIR}"
export MARROW_WORLD_DIR="${WORLD_DIR}"
export MARROW_SIGS_TOML="${SIGS_TOML}"
if [ -n "${CLOTS}" ]; then
    export MARROW_CLOT_PATHS="${CLOTS}"
fi

cd "${GAME_DIR}"
exec env LD_LIBRARY_PATH=".:${LD_LIBRARY_PATH:-}" LD_PRELOAD="${HOST_SO}" "${BDS_BIN}"
