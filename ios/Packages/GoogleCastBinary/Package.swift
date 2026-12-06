// swift-tools-version: 5.7
import PackageDescription

// The unmodified official 4.8.6 dynamic binary already defines GTMSessionFetcher
// classes. Its upstream SPM wrapper also links that module into the application,
// creating duplicate Objective-C classes. Export only the verified binary here.
let package = Package(
    name: "GoogleCastBinary",
    platforms: [.iOS(.v16)],
    products: [.library(name: "GoogleCastDynamic", targets: ["GoogleCast"])],
    targets: [.binaryTarget(
        name: "GoogleCast",
        url: "https://dl.google.com/dl/chromecast/sdk/ios/GoogleCastSDK-ios-4.8.6_dynamic.zip",
        checksum: "55f6c21291a1315c68063f07e7d76225564bff70f2fd38caad135c71d66eb310"
    )]
)
