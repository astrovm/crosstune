#!/bin/sh
# Makes what the iOS app needs of the bridge: the core built for iPhones and for their simulator, in one framework, and the
# Swift that calls it. Both go to bridge/target/ios, where apps/ios/project.yml looks for them.
set -eu
cd "$(dirname "$0")"

# What Japanese is read with goes inside the app.
../core/dictionaries.sh

export IPHONEOS_DEPLOYMENT_TARGET=16.4
built=${CARGO_TARGET_DIR:-target}
out=target/ios
swift=$out/swift
phone=aarch64-apple-ios
simulator=aarch64-apple-ios-sim

# Only the kind of library an app links, as the others need Apple's linker for each. The simulator's is never downloaded, so it
# goes without what makes it small, which takes most of the time.
build() { cargo rustc --locked --release --lib --crate-type staticlib --target "$1"; }
build $phone
CARGO_PROFILE_RELEASE_LTO=false CARGO_PROFILE_RELEASE_CODEGEN_UNITS=16 build $simulator

rm -rf $out
cargo run --locked --features bindgen --bin bindgen -- "$built/$phone/release/libcrosstune_bridge.a" $swift \
  --swift-sources --headers --modulemap --module-name crosstune_bridgeFFI --modulemap-filename module.modulemap
mkdir $out/headers
mv $swift/*.h $swift/module.modulemap $out/headers

xcodebuild -create-xcframework -output $out/CrosstuneBridge.xcframework \
  -library "$built/$phone/release/libcrosstune_bridge.a" -headers $out/headers \
  -library "$built/$simulator/release/libcrosstune_bridge.a" -headers $out/headers
