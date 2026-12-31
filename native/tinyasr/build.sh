#!/usr/bin/env bash
# Builds the libtinyasr.so files next to this script, so that building the app needs no Rust.
# Needs rustup, Android NDK 28.2 and: rustup target add aarch64-linux-android x86_64-linux-android
# Usage: ANDROID_NDK_HOME=/path/to/ndk ./build.sh
set -euo pipefail
commit=c2e03f26442ab2e4b9e14c3919a85eede2f86d84
here="$(cd "$(dirname "$0")" && pwd)"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
git -C "$work" init -q
git -C "$work" fetch -q --depth 1 --filter=blob:none https://github.com/dkaraush/tinyasr "$commit"
git -C "$work" sparse-checkout set --no-cone /src /include /Cargo.toml /LICENSE
git -C "$work" checkout -q FETCH_HEAD
tools="$(echo "${ANDROID_NDK_HOME:?}"/toolchains/llvm/prebuilt/*/bin)"
for pair in arm64-v8a:aarch64 x86_64:x86_64; do
  abi="${pair%%:*}" arch="${pair##*:}"
  linker="CARGO_TARGET_$(echo "$arch" | tr '[:lower:]' '[:upper:]')_LINUX_ANDROID_LINKER"
  (cd "$work" && env "$linker=$tools/$arch-linux-android24-clang" cargo rustc --release --features c-api \
    --target "$arch-linux-android" --crate-type cdylib -- \
    -C strip=symbols -C link-arg=-Wl,-z,max-page-size=16384 -C link-arg=-Wl,-soname,libtinyasr.so \
    --remap-path-prefix "$work=tinyasr" --remap-path-prefix "$HOME=~")
  mkdir -p "$here/$abi"
  cp "$work/target/$arch-linux-android/release/libtinyasr.so" "$here/$abi/"
done
cp "$work/include/tinyasr.h" "$here/"
cp "$work/LICENSE" "$here/../../app/src/main/assets/licenses/tinyasr.txt"
