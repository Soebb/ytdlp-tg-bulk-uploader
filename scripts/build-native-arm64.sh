#!/usr/bin/env bash
set -Eeuo pipefail

ROOT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
WORK_DIR="${ROOT_DIR}/.native-build"
ARTIFACT_DIR="${ROOT_DIR}/artifacts"
ABI="arm64-v8a"
ANDROID_API=26
OPENSSL_COMMIT="938b2b47eb2a7c2d12fd0f23aa14b560249883ca"
ZLIB_COMMIT="51b7f2abdade71cd9bb0e7a373ef2610ec6f9daf"
BOT_API_COMMIT="5df614c91dab8662cfbb24a501ec89949fdcfebb"
TDLIB_SUBMODULE_COMMIT="f10611ee1f03f91ddae8185483a1ccfd3d664668"

: "${ANDROID_HOME:?ANDROID_HOME must point to the Android SDK}"
NDK_VERSION="${ANDROID_NDK_VERSION:-23.2.8568313}"
NDK_DIR="${ANDROID_HOME}/ndk/${NDK_VERSION}"
TOOLCHAIN="${NDK_DIR}/build/cmake/android.toolchain.cmake"

if [[ ! -f "${TOOLCHAIN}" ]]; then
  echo "Android NDK toolchain not found: ${TOOLCHAIN}" >&2
  exit 2
fi

mkdir -p "${WORK_DIR}" "${ARTIFACT_DIR}"
exec > >(tee "${ARTIFACT_DIR}/native-arm64-build.log") 2>&1

echo "== Configuration =="
echo "ABI=${ABI}"
echo "ANDROID_API=${ANDROID_API}"
echo "NDK_VERSION=${NDK_VERSION}"
echo "BOT_API_COMMIT=${BOT_API_COMMIT}"
echo "TDLIB_SUBMODULE_COMMIT=${TDLIB_SUBMODULE_COMMIT}"
echo "OPENSSL_COMMIT=${OPENSSL_COMMIT}"
echo "ZLIB_COMMIT=${ZLIB_COMMIT}"
cmake --version
"${NDK_DIR}/toolchains/llvm/prebuilt/linux-x86_64/bin/clang++" --version

export ANDROID_NDK_ROOT="${NDK_DIR}"
export ANDROID_NDK_HOME="${NDK_DIR}"
export PATH="${NDK_DIR}/toolchains/llvm/prebuilt/linux-x86_64/bin:${PATH}"

# 1) Build static OpenSSL for Android ARM64.
OPENSSL_SRC="${WORK_DIR}/openssl"
OPENSSL_PREFIX="${WORK_DIR}/prefix/openssl"
if [[ ! -d "${OPENSSL_SRC}/.git" ]]; then
  mkdir -p "${OPENSSL_SRC}"
  git -C "${OPENSSL_SRC}" init
  git -C "${OPENSSL_SRC}" remote add origin https://github.com/openssl/openssl.git
fi
git -C "${OPENSSL_SRC}" fetch --depth 1 origin "${OPENSSL_COMMIT}"
git -C "${OPENSSL_SRC}" checkout --detach "${OPENSSL_COMMIT}"
pushd "${OPENSSL_SRC}"
./Configure android-arm64 no-shared -D__ANDROID_API__=${ANDROID_API} --prefix="${OPENSSL_PREFIX}" --openssldir="${OPENSSL_PREFIX}/ssl"
make -j"$(nproc)"
make install_sw
popd

# 2) Build static zlib for Android ARM64.
ZLIB_SRC="${WORK_DIR}/zlib"
ZLIB_PREFIX="${WORK_DIR}/prefix/zlib"
if [[ ! -d "${ZLIB_SRC}/.git" ]]; then
  mkdir -p "${ZLIB_SRC}"
  git -C "${ZLIB_SRC}" init
  git -C "${ZLIB_SRC}" remote add origin https://github.com/madler/zlib.git
fi
git -C "${ZLIB_SRC}" fetch --depth 1 origin "${ZLIB_COMMIT}"
git -C "${ZLIB_SRC}" checkout --detach "${ZLIB_COMMIT}"
cmake -S "${ZLIB_SRC}" -B "${WORK_DIR}/zlib-build" \
  -DCMAKE_TOOLCHAIN_FILE="${TOOLCHAIN}" \
  -DANDROID_ABI="${ABI}" \
  -DANDROID_PLATFORM="android-${ANDROID_API}" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX="${ZLIB_PREFIX}" \
  -DZLIB_BUILD_EXAMPLES=OFF \
  -DBUILD_SHARED_LIBS=OFF
cmake --build "${WORK_DIR}/zlib-build" --parallel "$(nproc)"
cmake --install "${WORK_DIR}/zlib-build"

# 3) Fetch the exact upstream Bot API revision, including its pinned TDLib submodule.
BOT_API_SRC="${WORK_DIR}/telegram-bot-api"
if [[ ! -d "${BOT_API_SRC}/.git" ]]; then
  mkdir -p "${BOT_API_SRC}"
  git -C "${BOT_API_SRC}" init
  git -C "${BOT_API_SRC}" remote add origin https://github.com/tdlib/telegram-bot-api.git
fi
git -C "${BOT_API_SRC}" fetch --depth 1 origin "${BOT_API_COMMIT}"
git -C "${BOT_API_SRC}" checkout --detach "${BOT_API_COMMIT}"
git -C "${BOT_API_SRC}" submodule sync --recursive
git -C "${BOT_API_SRC}" submodule update --init --recursive --depth 1
ACTUAL_TD_SHA="$(git -C "${BOT_API_SRC}/td" rev-parse HEAD)"
if [[ "${ACTUAL_TD_SHA}" != "${TDLIB_SUBMODULE_COMMIT}" ]]; then
  echo "Unexpected TDLib submodule revision: ${ACTUAL_TD_SHA}" >&2
  exit 3
fi

# 4) Generate TDLib's protocol and MIME sources with host tools first.
# TDLib intentionally skips running code generators during cross-compilation.
cmake -S "${BOT_API_SRC}/td" -B "${WORK_DIR}/td-host-generators" \
  -DCMAKE_BUILD_TYPE=Release \
  -DTD_GENERATE_SOURCE_FILES=ON \
  -DTD_ENABLE_PCH=OFF
cmake --build "${WORK_DIR}/td-host-generators" --target prepare_cross_compiling --parallel 2

# 5) Cross-compile the complete official server, not just TDLib.
# The Android toolchain's restricted find-root modes can make FindOpenSSL
# ignore a custom prefix. Pass the exact target paths to avoid silently
# configuring TDLib without OpenSSL (which skips tddb and its public headers).
OPENSSL_INCLUDE="${OPENSSL_PREFIX}/include"
OPENSSL_CRYPTO="${OPENSSL_PREFIX}/lib/libcrypto.a"
OPENSSL_SSL="${OPENSSL_PREFIX}/lib/libssl.a"
ZLIB_INCLUDE="${ZLIB_PREFIX}/include"
ZLIB_LIBRARY="${ZLIB_PREFIX}/lib/libz.a"

for required in "${OPENSSL_INCLUDE}/openssl/ssl.h" "${OPENSSL_CRYPTO}" "${OPENSSL_SSL}" "${ZLIB_INCLUDE}/zlib.h" "${ZLIB_LIBRARY}"; do
  if [[ ! -e "${required}" ]]; then
    echo "Missing Android dependency artifact: ${required}" >&2
    exit 5
  fi
done

cmake -S "${BOT_API_SRC}" -B "${WORK_DIR}/bot-api-build" \
  -DCMAKE_TOOLCHAIN_FILE="${TOOLCHAIN}" \
  -DANDROID_ABI="${ABI}" \
  -DANDROID_PLATFORM="android-${ANDROID_API}" \
  -DCMAKE_BUILD_TYPE=Release \
  -DCMAKE_INSTALL_PREFIX="${WORK_DIR}/install" \
  -DOPENSSL_ROOT_DIR="${OPENSSL_PREFIX}" \
  -DOPENSSL_INCLUDE_DIR="${OPENSSL_INCLUDE}" \
  -DOPENSSL_CRYPTO_LIBRARY="${OPENSSL_CRYPTO}" \
  -DOPENSSL_SSL_LIBRARY="${OPENSSL_SSL}" \
  -DOPENSSL_USE_STATIC_LIBS=TRUE \
  -DZLIB_ROOT="${ZLIB_PREFIX}" \
  -DZLIB_INCLUDE_DIR="${ZLIB_INCLUDE}" \
  -DZLIB_LIBRARY="${ZLIB_LIBRARY}" \
  -DZLIB_USE_STATIC_LIBS=ON \
  -DCMAKE_EXE_LINKER_FLAGS="-Wl,-z,max-page-size=16384" \
  -DTD_ENABLE_PCH=OFF

grep -E '^(OPENSSL_(INCLUDE_DIR|CRYPTO_LIBRARY|SSL_LIBRARY)|ZLIB_(INCLUDE_DIR|LIBRARY)):' "${WORK_DIR}/bot-api-build/CMakeCache.txt"

cmake --build "${WORK_DIR}/bot-api-build" --target telegram-bot-api --parallel 2
cmake --install "${WORK_DIR}/bot-api-build"

BIN="${WORK_DIR}/install/bin/telegram-bot-api"
if [[ ! -f "${BIN}" ]]; then
  echo "Expected server executable not found: ${BIN}" >&2
  exit 4
fi

LLVM_BIN="${NDK_DIR}/toolchains/llvm/prebuilt/linux-x86_64/bin"
cp "${BIN}" "${ARTIFACT_DIR}/telegram-bot-api-arm64-v8a"
# The first successful link contains large DWARF debug sections. Remove them
# from the distributable copy; keep the installed build untouched for diagnosis.
"${LLVM_BIN}/llvm-strip" --strip-all "${ARTIFACT_DIR}/telegram-bot-api-arm64-v8a"
"${LLVM_BIN}/llvm-readelf" -h "${ARTIFACT_DIR}/telegram-bot-api-arm64-v8a" | tee "${ARTIFACT_DIR}/elf-header.txt"
"${LLVM_BIN}/llvm-readelf" -d "${ARTIFACT_DIR}/telegram-bot-api-arm64-v8a" | tee "${ARTIFACT_DIR}/elf-dynamic.txt"
ls -lh "${ARTIFACT_DIR}/telegram-bot-api-arm64-v8a"
echo "NATIVE_BUILD_RESULT=PASS"
