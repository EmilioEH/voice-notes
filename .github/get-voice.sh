#!/usr/bin/env bash
# Builds Phonon's engine (app/src/main/rust/phonon) for the app: arm64-v8a for phones, x86_64 for the
# emulator's checks. usage: get-voice.sh abi
set -euo pipefail
abi=$1
cd "$(dirname "$0")/../app/src/main/rust/phonon"
ndk=${ANDROID_NDK_LATEST_HOME:-$(ls -d "$ANDROID_HOME"/ndk/*/ | sort -V | tail -1)}
bin=${ndk%/}/toolchains/llvm/prebuilt/linux-x86_64/bin
# The app installs from Android 10 (29). Google asks for 16 KB pages; the engine picks its fast paths when it's
# built, so a phone's chip features are named here, as for the app's other engines.
flags="-C strip=symbols -C link-arg=-Wl,-z,max-page-size=16384"
case $abi in
  arm64-v8a) rust=aarch64-linux-android; flags="$flags -C target-cpu=generic -C target-feature=+dotprod,+fp16" ;;
  x86_64) rust=x86_64-linux-android; flags="$flags -C target-cpu=x86-64-v2" ;;
  *) echo "unknown abi $abi"; exit 1 ;;
esac
rustup target add $rust >/dev/null 2>&1
up=$(echo $rust | tr 'a-z-' 'A-Z_')
export CARGO_TARGET_${up}_LINKER="$bin/${rust}29-clang" CC_${rust//-/_}="$bin/${rust}29-clang" AR_${rust//-/_}="$bin/llvm-ar" RUSTFLAGS="$flags"
cargo build --release --locked --lib --target $rust 2>&1 | tail -4
out=../../jniLibs/$abi; rm -rf ../../jniLibs; mkdir -p $out
cp target/$rust/release/libvox_phonon.so $out/; ls -l $out
