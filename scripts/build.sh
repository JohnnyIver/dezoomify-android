#!/usr/bin/env bash
# Builds the APK: fetches the original Dezoomify at a pinned commit, applies the
# small patch from patches/, cross-compiles its CLI for Android arm64 and runs Gradle.
set -euo pipefail

UPSTREAM_URL="https://github.com/dezoomify/dezoomify.git"
UPSTREAM_COMMIT="8fb2fa7c799a7a5dbe35f5fb8fd364022caf8aeb"
API=24

here="$(cd "$(dirname "$0")/.." && pwd)"
upstream="$here/upstream"

: "${ANDROID_HOME:?defina ANDROID_HOME (Android SDK)}"
: "${JAVA_HOME:?defina JAVA_HOME (JDK 17)}"
NDK="${ANDROID_NDK_HOME:-$(ls -d "$ANDROID_HOME"/ndk/* | tail -1)}"
BIN="$NDK/toolchains/llvm/prebuilt/linux-x86_64/bin"

if [ ! -d "$upstream/.git" ]; then
  git clone "$UPSTREAM_URL" "$upstream"
fi
git -C "$upstream" fetch --quiet origin "$UPSTREAM_COMMIT" || true
git -C "$upstream" checkout --quiet --force "$UPSTREAM_COMMIT"
git -C "$upstream" reset --quiet --hard "$UPSTREAM_COMMIT"
git -C "$upstream" apply "$here"/patches/*.patch

# build.rs of the native crate needs the Node workspace (esbuild).
(cd "$upstream" && pnpm install --frozen-lockfile)

export CC_aarch64_linux_android="$BIN/aarch64-linux-android$API-clang"
export AR_aarch64_linux_android="$BIN/llvm-ar"
export CARGO_TARGET_AARCH64_LINUX_ANDROID_LINKER="$BIN/aarch64-linux-android$API-clang"
export ANDROID_NDK_HOME="$NDK"
export PATH="$BIN:$PATH"

(cd "$upstream" && rustup target add aarch64-linux-android && cargo build --release -p dezoomify-cli --target aarch64-linux-android)

out="$here/android/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$out"
cp "$upstream/target/aarch64-linux-android/release/dezoomify-cli" "$out/libdezoomify.so"
"$BIN/llvm-strip" "$out/libdezoomify.so" || true

echo "sdk.dir=$ANDROID_HOME" > "$here/android/local.properties"
(cd "$here/android" && ./gradlew --no-daemon assembleRelease)

mkdir -p "$here/dist"
cp "$here/android/app/build/outputs/apk/release/app-release.apk" "$here/dist/Dezoomify.apk"
echo "APK: $here/dist/Dezoomify.apk"
