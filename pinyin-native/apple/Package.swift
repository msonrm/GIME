// swift-tools-version: 6.0
//
// GIME iOS に PinyinIME を載せられるかの**偵察用**パッケージ（アプリには繋いでいない）。
// CI（.github/workflows/gime-ios-pinyin.yml）が iOS シミュレータで「你好」を変換して確かめる。
//
// 上流のソースと辞書は git に入れない。先に `bash pinyin-native/apple/assemble.sh` が
// Sources/PinyinIME/upstream/ と Tests/PinyinIMETests/Dicts/ に置く。
// ★GIME は Swift Playgrounds でのビルドをやめた（2026-11-25）ので、C++ のターゲットを持ってよい。
import PackageDescription

let package = Package(
    name: "GimePinyinProbe",
    platforms: [.iOS(.v18), .macOS(.v14)],
    products: [
        .library(name: "PinyinIME", targets: ["PinyinIME"]),
    ],
    targets: [
        .target(
            name: "PinyinIME",
            path: "Sources/PinyinIME",
            cxxSettings: [
                .headerSearchPath("upstream/include"),
                .headerSearchPath("upstream/stub"),
                // 上流の assert は開発用（Android の .so と同じく外す）
                .define("NDEBUG"),
            ]
        ),
        .testTarget(
            name: "PinyinIMETests",
            dependencies: ["PinyinIME"],
            path: "Tests/PinyinIMETests",
            resources: [.copy("Dicts")]  // ★「Resources」という名前だと iOS の署名がバンドルを受け付けない
        ),
    ],
    cxxLanguageStandard: .gnucxx17
)
