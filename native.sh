#!/usr/bin/env bash
set -eu
root=$PWD
out=$root/app/build/generated/native
ndk=${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER=$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin/aarch64-linux-android30-clang
cd rust_core
cargo build --locked --release --target aarch64-linux-android --lib
mkdir -p "$out/libs/arm64-v8a"
cp "${CARGO_TARGET_DIR:-target}"/aarch64-linux-android/release/libfastfiles.so "$out/libs/arm64-v8a/"
cargo run --locked --features cli --bin bindgen -- generate --library "$out/libs/arm64-v8a/libfastfiles.so" --language kotlin --out-dir "$out/kotlin" --no-format
