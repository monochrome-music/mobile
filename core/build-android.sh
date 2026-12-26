#!/bin/bash
set -euo pipefail
export PATH="$HOME/.cargo/bin:$PATH"
CORE="$(cd "$(dirname "$0")" && pwd)"
export RUSTFLAGS="${RUSTFLAGS:-} --remap-path-prefix=$HOME=/h --remap-path-prefix=$HOME/.cargo=/cargo --remap-path-prefix=$HOME/.rustup=/rustup --remap-path-prefix=$CORE=/core"
export CFLAGS="${CFLAGS:-} -ffile-prefix-map=$HOME=/h" CXXFLAGS="${CXXFLAGS:-} -ffile-prefix-map=$HOME=/h"
OUT="${1:-$CORE/../android/app/build/generated/monocore}"
SDK="${ANDROID_HOME:-${ANDROID_SDK_ROOT:-$HOME/Library/Android/sdk}}"
if [ -z "${ANDROID_NDK_HOME:-}" ]; then
  ANDROID_NDK_HOME="$(ls -d "$SDK"/ndk/* | sort -V | tail -1)"
  export ANDROID_NDK_HOME
fi
cd "$CORE"
mkdir -p "$OUT/jniLibs" "$OUT/kotlin"
cargo ndk --platform 26 -t arm64-v8a -t armeabi-v7a -t x86_64 -o "$OUT/jniLibs" build --release -p mono_core
cargo build -p mono_core
case "$(uname)" in Darwin) LIB=libmono_core.dylib ;; *) LIB=libmono_core.so ;; esac
cargo run -q -p uniffi-bindgen -- generate --library "target/debug/$LIB" --language kotlin --no-format --out-dir "$OUT/kotlin"
