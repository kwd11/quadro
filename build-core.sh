#!/usr/bin/env bash
# Builds the Rust core for Android and regenerates its Kotlin bindings.
set -euo pipefail
cd "$(dirname "$0")/si-core"
: "${ANDROID_HOME:?set ANDROID_HOME}"
export ANDROID_NDK_HOME="${ANDROID_NDK_HOME:-$ANDROID_HOME/ndk/28.2.13676358}"
args=(); for t in ${TARGETS:-arm64-v8a}; do args+=(-t "$t"); done
cargo ndk "${args[@]}" -P 33 -o ../app/src/main/jniLibs build --release --lib
cargo build
cargo run --bin uniffi-bindgen -- generate --library target/debug/libsi_core.so --language kotlin --no-format --out-dir ../app/src/main/java
