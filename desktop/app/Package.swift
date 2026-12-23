// swift-tools-version: 6.0
// OpenAir macOS client. Builds with Command Line Tools only (no Xcode):
//   swift build && swift test
import Foundation
import PackageDescription

// OPENAIR_PRODUCTION=1 builds the version for everyone: it asks before every
// risky step. Without it, the test version asks only before it pays.
let production = ProcessInfo.processInfo.environment["OPENAIR_PRODUCTION"] == "1"
let v5: [SwiftSetting] = [.swiftLanguageMode(.v5)] + (production ? [.define("PRODUCTION")] : [])

// With Command Line Tools only, swift-testing's Testing.framework lives outside
// the default search path. Add it only when xcode-select points at Command Line
// Tools and the framework is present (no-op under full Xcode).
let cltFrameworks = "/Library/Developer/CommandLineTools/Library/Developer/Frameworks"
func selectedDeveloperDir() -> String? {
    let task = Process()
    task.executableURL = URL(fileURLWithPath: "/usr/bin/xcode-select")
    task.arguments = ["-p"]
    let pipe = Pipe()
    task.standardOutput = pipe
    task.standardError = FileHandle.nullDevice
    do {
        try task.run()
    } catch {
        return nil
    }
    let data = pipe.fileHandleForReading.readDataToEndOfFile()
    task.waitUntilExit()
    guard task.terminationStatus == 0, let path = String(data: data, encoding: .utf8) else { return nil }
    return URL(fileURLWithPath: path.trimmingCharacters(in: .whitespacesAndNewlines)).resolvingSymlinksInPath().path
}
let cltDeveloperDir = URL(fileURLWithPath: "/Library/Developer/CommandLineTools").resolvingSymlinksInPath().path
let hasCLTTesting = selectedDeveloperDir() == cltDeveloperDir
    && FileManager.default.fileExists(atPath: cltFrameworks + "/Testing.framework")
// The CLT copy of _Testing_Foundation ships without a module, so the
// Testing+Foundation cross-import overlay is turned off.
let testSwift: [SwiftSetting] = v5 + (hasCLTTesting
    ? [.unsafeFlags(["-F", cltFrameworks, "-Xfrontend", "-disable-cross-import-overlays"])] : [])
let testLink: [LinkerSetting] = hasCLTTesting ? [.unsafeFlags(["-F", cltFrameworks, "-Xlinker", "-rpath", "-Xlinker", cltFrameworks])] : []

let package = Package(
    name: "OpenAir",
    platforms: [.macOS(.v14)],
    products: [
        .library(name: "OpenAirCore", targets: ["OpenAirCore"]),
        .library(name: "OpenAirClient", targets: ["OpenAirClient"]),
        .executable(name: "OpenAirApp", targets: ["OpenAirApp"]),
        .executable(name: "openair-client", targets: ["openair-client"]),
        .executable(name: "FixtureApp", targets: ["FixtureApp"]),
    ],
    targets: [
        // Pure Foundation: protocol, parser, mapping, event planning, kill switch.
        .target(name: "OpenAirCore", swiftSettings: v5),
        // macOS frameworks: capture, audio, executor, input tap, overlay, session.
        .target(
            name: "OpenAirClient",
            dependencies: ["OpenAirCore"],
            swiftSettings: v5,
            linkerSettings: [
                .linkedFramework("ScreenCaptureKit"),
                .linkedFramework("AVFoundation"),
                .linkedFramework("Speech"),
                .linkedFramework("ApplicationServices"),
                .linkedFramework("AppKit"),
                .linkedFramework("Carbon"),
                .linkedFramework("CoreAudio"),
                .linkedFramework("AudioToolbox"),
                .linkedFramework("ServiceManagement"),
            ]
        ),
        .executableTarget(
            name: "OpenAirApp",
            dependencies: ["OpenAirCore", "OpenAirClient"],
            swiftSettings: v5,
            linkerSettings: [.linkedFramework("Carbon"), .linkedFramework("Security")]
        ),
        .executableTarget(name: "openair-client", dependencies: ["OpenAirCore", "OpenAirClient"], swiftSettings: v5),
        .executableTarget(name: "FixtureApp", swiftSettings: v5),
        .testTarget(name: "OpenAirAppTests", dependencies: ["OpenAirApp"], swiftSettings: testSwift, linkerSettings: testLink),
        .testTarget(name: "OpenAirCoreTests", dependencies: ["OpenAirCore"], swiftSettings: testSwift, linkerSettings: testLink),
        .testTarget(
            name: "OpenAirClientTests", dependencies: ["OpenAirCore", "OpenAirClient"],
            swiftSettings: testSwift, linkerSettings: testLink),
    ]
)
