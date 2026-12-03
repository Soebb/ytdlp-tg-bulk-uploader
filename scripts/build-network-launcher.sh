#!/usr/bin/env bash
set -Eeuo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
: "${ANDROID_HOME:?ANDROID_HOME must point to the Android SDK}"
NDK_VERSION="${ANDROID_NDK_VERSION:-23.2.8568313}"
NDK_DIR="${ANDROID_HOME}/ndk/${NDK_VERSION}"
COMPILER="${NDK_DIR}/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android26-clang"
LLVM_READELF="${NDK_DIR}/toolchains/llvm/prebuilt/linux-x86_64/bin/llvm-readelf"
OUTPUT_DIR="${ROOT_DIR}/artifacts"
OUTPUT="${OUTPUT_DIR}/local-bot-api-network-launcher"

test -x "${COMPILER}"
mkdir -p "${OUTPUT_DIR}"

"${COMPILER}" \
  -std=c11 -O2 -Wall -Wextra -Werror \
  -fPIE -pie \
  -Wl,-z,relro,-z,now \
  -Wl,-z,max-page-size=16384 \
  "${ROOT_DIR}/scripts/network-launcher.c" \
  -landroid \
  -o "${OUTPUT}"

"${LLVM_READELF}" -h "${OUTPUT}" | tee "${OUTPUT_DIR}/network-launcher-elf-header.txt"
"${LLVM_READELF}" -d "${OUTPUT}" | tee "${OUTPUT_DIR}/network-launcher-elf-dynamic.txt"
ls -lh "${OUTPUT}"
echo "NETWORK_LAUNCHER_BUILD_RESULT=PASS"
