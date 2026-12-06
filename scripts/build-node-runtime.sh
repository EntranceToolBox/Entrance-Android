#!/usr/bin/env bash
set -euo pipefail

if [[ $# -ne 3 ]]; then
    echo 'Usage: build-node-runtime.sh NDK_DIRECTORY OUTPUT_DIRECTORY ANDROID_API' >&2
    exit 2
fi

project_dir="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)"
source_dir="$project_dir/vendor/nodejs-mobile"
ndk_dir="$(cd -- "$1" && pwd)"
mkdir -p "$2"
output_dir="$(cd -- "$2" && pwd)"
api_level="$3"

if [[ ! -f "$source_dir/android-configure" ]]; then
    echo 'Run git submodule update --init --recursive to check out Node.js Mobile.' >&2
    exit 1
fi

python="$(command -v python3.11)" || {
    echo 'Python 3.11 is required to build Node.js Mobile.' >&2
    exit 1
}
export PATH="$(dirname "$python"):$PATH"

revision="$(git -C "$source_dir" rev-parse HEAD)"
ndk_revision="$(sed -n 's/^Pkg.Revision = //p' "$ndk_dir/source.properties")"
work_dir="$(dirname "$output_dir")/source-$revision-ndk-$ndk_revision-api-$api_level"
if [[ ! -d "$work_dir" ]]; then
    candidate="$(mktemp -d "$work_dir.XXXXXXXX")"
    trap 'rm -rf -- "$candidate"' EXIT
    git -C "$source_dir" archive "$revision" | tar -xf - -C "$candidate"
    mv "$candidate" "$work_dir"
    trap - EXIT
fi

cd "$work_dir"
utf16_patch="$project_dir/scripts/patches/v8-char16-t.patch"
if ! patch --dry-run --force --reverse -p1 -d deps/v8 -i "$utf16_patch" >/dev/null 2>&1; then
    patch --force -p1 -d deps/v8 -i "$utf16_patch"
fi

case "$(uname -s)" in
    Linux) host_os=linux ;;
    Darwin) host_os=darwin ;;
    *) echo 'Building Node.js Mobile requires Linux or macOS.' >&2; exit 1 ;;
esac
toolchain="$ndk_dir/toolchains/llvm/prebuilt/$host_os-x86_64"
export CC="$toolchain/bin/aarch64-linux-android$api_level-clang"
export CXX="$toolchain/bin/aarch64-linux-android$api_level-clang++"
export CC_host="$(command -v gcc)" CXX_host="$(command -v g++)"
export GYP_DEFINES="target_arch=arm64 v8_target_arch=arm64 android_target_arch=arm64 host_os=$host_os OS=android ANDROID_NDK_ROOT='$ndk_dir' ANDROID_NDK_SYSROOT='$toolchain/sysroot'"
./configure --dest-cpu=arm64 --dest-os=android --openssl-no-asm --with-intl=none \
    --cross-compiling --shared
make -j "${NODE_MOBILE_JOBS:-8}" PYTHON="$python" out/Makefile
make -C out -j "${NODE_MOBILE_JOBS:-8}" BUILDTYPE=Release libnode.so
bash tools/copy_libnode_headers.sh android

library=out/Release/libnode.so
if [[ ! -f "$library" ]]; then
    library=out/Release/lib.target/libnode.so
fi
mkdir -p "$output_dir/bin/arm64-v8a" "$output_dir/include/node"
cp "$library" "$output_dir/bin/arm64-v8a/libnode.so"
rsync -a --delete out_android/libnode/include/node/ "$output_dir/include/node/"
