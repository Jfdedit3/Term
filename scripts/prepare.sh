#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/.."
base="$PWD"
assets="$base/app/src/main/assets/generated"
libs="$base/app/src/main/jniLibs/arm64-v8a"
mkdir -p "$assets" "$libs" "$base/build/upstream"
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
ubuntu=https://cdimages.ubuntu.com/ubuntu-base/releases/24.04/release
cd "$work"
curl --fail --retry 3 -sSLO "$ubuntu/SHA256SUMS"
name="$(awk '$2 ~ /ubuntu-base-24\.04.*-base-arm64\.tar\.gz$/ {sub(/^\*/,"",$2);print $2}' SHA256SUMS | sort -V | tail -1)"
test -n "$name"
curl --fail --retry 3 -sSLO "$ubuntu/$name"
grep -F "$name" SHA256SUMS | sha256sum -c -
gzip -t "$name"
cp "$name" "$assets/ubuntu-rootfs.bin"
test -s "$assets/ubuntu-rootfs.bin"
sha256sum "$assets/ubuntu-rootfs.bin"
ls -lh "$assets/ubuntu-rootfs.bin"
cp SHA256SUMS "$base/build/upstream/ubuntu-SHA256SUMS"
# Build portable PRoot and its loaders from source, not a random binary.
git clone --depth 1 https://github.com/berilevi/proot-static.git proot
cd proot
git rev-parse HEAD | tee "$base/build/upstream/proot-revision.txt"
NDK="$ANDROID_HOME/ndk/28.2.13676358" OUT="$work/proot-build" bash tools/build-static-aarch64.sh
cp dist/aarch64/proot "$libs/libproot.so"
cp dist/aarch64/loader "$libs/libproot_loader.so"
cp dist/aarch64/loader32 "$libs/libproot_loader32.so"
# Publish corresponding source alongside APK for PRoot license compliance.
tar --exclude=.git --exclude=dist -czf "$base/build/upstream/proot-source.tar.gz" .
cd "$work"
npm pack @xterm/xterm@5.5.0 --silent
npm pack @xterm/addon-fit@0.10.0 --silent
tar -xzf xterm-xterm-5.5.0.tgz
cp package/lib/xterm.js "$assets/"
cp package/css/xterm.css "$assets/"
cp package/LICENSE "$assets/xterm-LICENSE"
rm -rf package
tar -xzf xterm-addon-fit-0.10.0.tgz
cp package/lib/addon-fit.js "$assets/"
cp package/LICENSE "$assets/addon-fit-LICENSE"
