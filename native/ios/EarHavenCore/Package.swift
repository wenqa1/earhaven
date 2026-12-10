// swift-tools-version: 5.9
import PackageDescription

let package = Package(
    name: "EarHavenCore",
    // macOS is used for host-side tests of the platform-independent targets.
    platforms: [.iOS("16.2"), .macOS(.v12)],
    products: [
        .library(name: "EarHavenDomain", targets: ["EarHavenDomain"]),
        .library(name: "EarHavenData", targets: ["EarHavenData"]),
    ],
    targets: [
        .target(name: "EarHavenDomain"),
        .target(name: "EarHavenData", dependencies: ["EarHavenDomain"]),
        .testTarget(name: "EarHavenCoreTests", dependencies: ["EarHavenDomain", "EarHavenData"]),
    ]
)
