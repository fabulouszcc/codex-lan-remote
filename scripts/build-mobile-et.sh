#!/bin/bash
# Build the same EasyTier v2.7.0 C ABI for the three ARM64 destinations.
# No downloaded archives, machine paths or credentials are included in source.
set -euo pipefail
repo="$(cd "$(dirname "$0")/.." && pwd -P)"
: "${ETROOT:?Set ETROOT to the EasyTier v2.7.0 source checkout}"
cd "$ETROOT"
test -s easytier-contrib/easytier-ios/easytier-ios.h
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$repo/.local/et-target}"
export CARGO_BUILD_JOBS="${CARGO_BUILD_JOBS:-2}"
export CARGO_PROFILE_DEV_DEBUG=0 CARGO_PROFILE_DEV_INCREMENTAL=false
export RUSTUP_TOOLCHAIN="${RUSTUP_TOOLCHAIN:-1.95.0}"
case "${1:-}" in
    iphonesimulator|iphoneos)
        export IPHONEOS_DEPLOYMENT_TARGET=18.0
        export DEVELOPER_DIR="${DEVELOPER_DIR:-/Applications/Xcode.app/Contents/Developer}"
        sdk="$(xcrun --sdk "$1" --show-sdk-path)"
        clang="$(xcrun --find clang)"
        rt="$(dirname "$clang")/../lib/clang"
        rt="$rt/$(ls "$rt" | sort -V | tail -1)/lib/darwin"
        target=aarch64-apple-ios
        variant=ios
        if [[ "$1" == iphonesimulator ]]; then
            target=aarch64-apple-ios-sim
            variant=iossim
            export BINDGEN_EXTRA_CLANG_ARGS_aarch64_apple_ios_sim="--target=arm64-apple-ios18.0-simulator -isysroot $sdk"
        else
            export BINDGEN_EXTRA_CLANG_ARGS_aarch64_apple_ios="--target=arm64-apple-ios18.0 -isysroot $sdk"
        fi
        export CARGO_TARGET_AARCH64_APPLE_IOS_SIM_RUSTFLAGS="-C link-arg=-L$rt -C link-arg=-lclang_rt.$variant"
        export CARGO_TARGET_AARCH64_APPLE_IOS_RUSTFLAGS="$CARGO_TARGET_AARCH64_APPLE_IOS_SIM_RUSTFLAGS"
        dest="$repo/ios/.local/$1"
        ;;
    harmonyos)
        native="${OHOS_NATIVE_HOME:-$HOME/Applications/DevEco-Studio.app/Contents/sdk/default/openharmony/native}"
        tools="$native/llvm/bin"
        target=aarch64-unknown-linux-ohos
        export CC_aarch64_unknown_linux_ohos="$tools/$target-clang"
        export CXX_aarch64_unknown_linux_ohos="$tools/$target-clang++"
        export AR_aarch64_unknown_linux_ohos="$tools/llvm-ar" RANLIB_aarch64_unknown_linux_ohos="$tools/llvm-ranlib"
        export CARGO_TARGET_AARCH64_UNKNOWN_LINUX_OHOS_LINKER="$CC_aarch64_unknown_linux_ohos"
        export CFLAGS_aarch64_unknown_linux_ohos="-fPIC -D__MUSL__=1 -I$native/sysroot/usr/include/aarch64-linux-ohos"
        export BINDGEN_EXTRA_CLANG_ARGS_aarch64_unknown_linux_ohos="--target=aarch64-linux-ohos --sysroot=$native/sysroot $CFLAGS_aarch64_unknown_linux_ohos"
        dest="$repo/harmonyos/.local/arm64-v8a"
        ;;
    *) echo "usage: $0 iphonesimulator|iphoneos|harmonyos" >&2; exit 2;;
esac
profile=debug
args=()
if [[ "${ET_RELEASE:-0}" == 1 ]]; then
    profile=release
    args+=(--release)
    # file!() and C assert strings can retain builder paths even after strip.
    # Remap the source, Cargo cache and generated code before compiling.
    rustpaths=""
    cpaths=""
    for path in "$HOME" "${CARGO_HOME:-$HOME/.cargo}" "$CARGO_TARGET_DIR" "$ETROOT"; do
        [[ "$path" != *[[:space:]]* ]] || { echo "Build release dependencies in paths without whitespace" >&2; exit 2; }
        rustpaths+=" --remap-path-prefix=$path=/build"
        cpaths+=" -ffile-prefix-map=$path=/build"
    done
    if [[ "$1" == harmonyos ]]; then
        export CARGO_TARGET_AARCH64_UNKNOWN_LINUX_OHOS_RUSTFLAGS="${CARGO_TARGET_AARCH64_UNKNOWN_LINUX_OHOS_RUSTFLAGS:-}$rustpaths"
        export CFLAGS_aarch64_unknown_linux_ohos="$CFLAGS_aarch64_unknown_linux_ohos$cpaths"
        export CXXFLAGS_aarch64_unknown_linux_ohos="${CXXFLAGS_aarch64_unknown_linux_ohos:-}$cpaths"
    else
        export CARGO_TARGET_AARCH64_APPLE_IOS_RUSTFLAGS="$CARGO_TARGET_AARCH64_APPLE_IOS_RUSTFLAGS$rustpaths"
        export CARGO_TARGET_AARCH64_APPLE_IOS_SIM_RUSTFLAGS="$CARGO_TARGET_AARCH64_APPLE_IOS_SIM_RUSTFLAGS$rustpaths"
        export TARGET_CFLAGS="${TARGET_CFLAGS:-}$cpaths" TARGET_CXXFLAGS="${TARGET_CXXFLAGS:-}$cpaths"
    fi
fi
nice -n 12 cargo build --locked -p easytier-ios --target "$target" ${args[@]+"${args[@]}"}
mkdir -p "$dest"
cp "$CARGO_TARGET_DIR/$target/$profile/libeasytier_ios.a" "$dest/"
if [[ "$1" != harmonyos ]]; then
    cat > "$dest.xcconfig" <<EOF
SWIFT_ACTIVE_COMPILATION_CONDITIONS[sdk=$1*][arch=arm64] = \$(inherited) CODEX_LAN_ET
SWIFT_OBJC_BRIDGING_HEADER[sdk=$1*][arch=arm64] = EasyTier.h
OTHER_LDFLAGS[sdk=$1*][arch=arm64] = \$(inherited) "\$(SRCROOT)/.local/$1/libeasytier_ios.a" -framework Security -framework SystemConfiguration -framework CoreFoundation -lresolv -lz -lc++
EOF
fi
