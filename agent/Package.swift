// swift-tools-version: 6.0
import PackageDescription

let package = Package(
    name: "HeedAgent",
    platforms: [.macOS(.v14)],
    targets: [
        .target(name: "HeedAgent"),
        .executableTarget(name: "heed-agent", dependencies: ["HeedAgent"]),
        .testTarget(name: "HeedAgentTests", dependencies: ["HeedAgent"]),
    ]
)
