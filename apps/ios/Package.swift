// swift-tools-version: 6.0
// What the iOS app needs from iOS itself, whatever draws its screens: CrosstuneNative is what apps/src/native.ts asks
// for, and CrosstuneShare is the share extension. App/ and ShareExtension/ have what goes in their bundles.

import PackageDescription

let package = Package(
  name: "CrosstuneIOS",
  defaultLocalization: "en",
  platforms: [.iOS("16.4")],
  products: [
    .library(name: "CrosstuneNative", targets: ["CrosstuneNative"]),
    .library(name: "CrosstuneShare", targets: ["CrosstuneShare"]),
  ],
  targets: [
    .target(name: "CrosstuneNative"),
    .target(name: "CrosstuneShare", resources: [.process("Resources")]),
    .testTarget(name: "CrosstuneNativeTests", dependencies: ["CrosstuneNative"]),
    .testTarget(name: "CrosstuneShareTests", dependencies: ["CrosstuneShare"]),
  ]
)
