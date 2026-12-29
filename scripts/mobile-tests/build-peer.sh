#!/bin/bash
set -euo pipefail
repo="$(cd "$(dirname "$0")/../.." && pwd -P)"
: "${ETROOT:?Set ETROOT to the EasyTier v2.7.0 checkout}"
cd "$ETROOT"
export CARGO_TARGET_DIR="${CARGO_TARGET_DIR:-$repo/.local/et-target}"
export CARGO_BUILD_JOBS="${CARGO_BUILD_JOBS:-2}"
export CARGO_PROFILE_DEV_DEBUG=0 CARGO_PROFILE_DEV_INCREMENTAL=false
export RUSTUP_TOOLCHAIN="${RUSTUP_TOOLCHAIN:-1.95.0}"
nice -n 15 cargo build --locked -p easytier-ios --target aarch64-apple-darwin
mkdir -p "$repo/.local/et-target"
xcrun clang "$repo/scripts/mobile-tests/et-peer.c" "$CARGO_TARGET_DIR/aarch64-apple-darwin/debug/libeasytier_ios.a" \
  -framework SystemConfiguration -framework CoreFoundation -framework Security -lresolv -lz -lc++ -o "$repo/.local/et-target/peer"
