// swift-tools-version: 5.9
import PackageDescription

// iOS-only mirror of https://github.com/k2-fsa/sherpa-onnx v1.13.8 (Apache-2.0, see LICENSE),
// product "sherpa-onnx" (static). It links the same upstream release binaries as that package:
// sherpa-onnx's iOS static xcframework and the onnxruntime-libs 1.28.2 iOS static xcframework.
// sherpa-onnx pins onnxruntime-libs `exact: "1.28.2"`, which resolves to the tag `1.28.2`
// (8ebc5ebf). Do not read the tag `v1.28.2` (5cc3d2e8): its manifest still points at 1.28.1.
//
// Why not the upstream package: SwiftPM fetches every binary target in the graph, whatever
// the platform conditions, and onnxruntime-libs' macOS zips contain dangling symlinks that
// Xcode 27 refuses to extract (csukuangfj/onnxruntime-libs#78). Listing only the iOS
// binaries here keeps those archives out of the graph.
//
// Sources/SherpaOnnx/SherpaOnnx.swift is upstream swift-api-examples/SherpaOnnx.swift at
// v1.13.8 (11afbd009a7f8c08f4bcf2fc1b265d0df4670fbf), unchanged.
//
// To update: take the new URLs and checksums from the iOS static binary targets in upstream
// sherpa-onnx/Package.swift and in the onnxruntime-libs version it pins, copy the matching
// SherpaOnnx.swift, and keep the version in composeApp/build.gradle.kts (Android) in step.
let package = Package(
  name: "SherpaOnnx",
  platforms: [
    .iOS(.v15)
  ],
  products: [
    .library(name: "sherpa-onnx", targets: ["SherpaOnnx"])
  ],
  targets: [
    // Module SherpaOnnxC (the C API), static.
    .binaryTarget(
      name: "SherpaOnnxIOS",
      url:
        "https://github.com/k2-fsa/sherpa-onnx/releases/download/xcframework/sherpa-onnx-v1.13.8-ios-static.xcframework.zip",
      checksum: "6b8e769cb153343270fdccbe92e3b3db0d1c421d67fa0989ab01fdf5b2fcf2de"
    ),
    // Module onnxruntime, static.
    .binaryTarget(
      name: "OnnxruntimeIOS",
      url:
        "https://github.com/csukuangfj/onnxruntime-libs/releases/download/v1.28.2/onnxruntime-ios-static-xcframework-1.28.2.xcframework.zip",
      checksum: "2c2299acbb461d26d4bac4bc85985d40e7c7177ed6072703ae0846d88b0b4599"
    ),
    .target(
      name: "SherpaOnnx",
      dependencies: ["SherpaOnnxIOS", "OnnxruntimeIOS"],
      path: "Sources/SherpaOnnx",
      linkerSettings: [
        .linkedLibrary("c++")
      ]
    ),
  ]
)
