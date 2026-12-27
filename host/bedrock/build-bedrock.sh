#!/usr/bin/env bash
# Builds the standalone C++20 Marrow Bedrock host (`host/bedrock/build`) on Linux/POSIX.
set -euo pipefail
SRC_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
BLD_DIR="${SRC_DIR}/build"
BUILD_TYPE="${1:-Release}"

cmake -S "${SRC_DIR}" -B "${BLD_DIR}" -DCMAKE_BUILD_TYPE="${BUILD_TYPE}"
cmake --build "${BLD_DIR}" --parallel
