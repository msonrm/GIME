import Foundation
import PinyinIME

/// AOSP PinyinIME（C++。`pinyin-native/apple/` の SPM パッケージ）の窓口。
///
/// ★Android の `engine/PinyinNative.kt` と同じ作り:
/// - 辞書は**1 プロセスに 1 つしか開けない**（上流の大域変数）。簡体 ⇄ 注音を切り替えると、
///   前の辞書の学習を書いてから閉じて開き直す（`ensure`）。学習は辞書ごとに別のファイル
/// - エンジンは状態を持つので、呼ぶのは 1 か所（`GamepadInputManager` = MainActor）に限る
/// - 辞書（`dict_pinyin.dat` / `dict_zhuyin.dat`）と声調の表はアプリに同梱する。CI が
///   `pinyin-native/build-dict.sh` で毎回焼く（git には入れない）。無ければそのモードを出さない
final class PinyinNative {

    enum Dict {
        case simplified
        case zhuyin

        fileprivate var resource: String {
            switch self {
            case .simplified: return "dict_pinyin"
            case .zhuyin: return "dict_zhuyin"
            }
        }

        fileprivate var userFile: String {
            switch self {
            case .simplified: return "pinyin_user.dat"
            case .zhuyin: return "zhuyin_user.dat"
            }
        }
    }

    private var current: Dict?

    /// その辞書がアプリに入っているか（入っていないビルドでは中国語のモードを出さない）
    static func isAvailable(_ dict: Dict) -> Bool {
        Bundle.main.path(forResource: dict.resource, ofType: "dat") != nil
    }

    /// 注音の候補の並べ替えに使う「字 → 綴り+声調」の表（`zhuyin_tones.tsv`。1 行 = `字<TAB>ma1 ma3`）
    static func loadZhuyinTones() -> [Character: Set<String>]? {
        guard let path = Bundle.main.path(forResource: "zhuyin_tones", ofType: "tsv"),
              let text = try? String(contentsOfFile: path, encoding: .utf8) else { return nil }
        var out: [Character: Set<String>] = [:]
        for line in text.split(separator: "\n") {
            let cols = line.split(separator: "\t", maxSplits: 1)
            guard cols.count == 2, cols[0].count == 1, let ch = cols[0].first else { continue }
            out[ch] = Set(cols[1].split(separator: " ").map(String.init))
        }
        return out
    }

    /// その辞書の窓口
    func engine(_ dict: Dict) -> PinyinEngine {
        Engine(owner: self, dict: dict)
    }

    /// 自分の辞書が開いていなければ開き直す
    fileprivate func ensure(_ dict: Dict) -> Bool {
        if current == dict { return true }
        guard let system = Bundle.main.path(forResource: dict.resource, ofType: "dat"),
              let user = Self.userDictPath(dict) else { return false }
        if current != nil {
            gime_pinyin_flush()  // 前の辞書の学習を書いてから閉じる
            gime_pinyin_close()
            current = nil
        }
        if gime_pinyin_open(system, user) { current = dict }
        return current == dict
    }

    /// 学習の書き先（Application Support/pinyin/）。無ければ作る
    private static func userDictPath(_ dict: Dict) -> String? {
        guard let base = FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask).first else {
            return nil
        }
        let dir = base.appendingPathComponent("pinyin", isDirectory: true)
        try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        return dir.appendingPathComponent(dict.userFile).path
    }
}

/// 辞書 1 つぶんの窓口。呼ぶたびに自分の辞書が開いているかを確かめる
private final class Engine: PinyinEngine {
    private let owner: PinyinNative
    private let dict: PinyinNative.Dict

    init(owner: PinyinNative, dict: PinyinNative.Dict) {
        self.owner = owner
        self.dict = dict
    }

    func resetSearch() {
        guard owner.ensure(dict) else { return }
        gime_pinyin_reset_search()
    }

    func search(_ spelling: String) -> Int {
        guard owner.ensure(dict) else { return 0 }
        return Int(gime_pinyin_search(spelling))
    }

    func candidates(_ start: Int, _ count: Int) -> [String] {
        guard owner.ensure(dict), start >= 0, count > 0 else { return [] }
        var out: [String] = []
        var buf = [UInt16](repeating: 0, count: 64)
        for i in start..<(start + count) {
            let len = gime_pinyin_candidate(i, &buf, buf.count)
            if len < 0 { break }
            out.append(String(utf16CodeUnits: buf, count: Int(len)))
        }
        return out
    }

    func choose(_ id: Int) -> Int {
        guard owner.ensure(dict), id >= 0 else { return 0 }
        return Int(gime_pinyin_choose(id))
    }

    func cancelLastChoice() -> Int {
        guard owner.ensure(dict) else { return 0 }
        return Int(gime_pinyin_cancel_last_choice())
    }

    func fixedLen() -> Int {
        guard owner.ensure(dict) else { return 0 }
        return Int(gime_pinyin_fixed_len())
    }

    func flush() {
        guard owner.ensure(dict) else { return }
        gime_pinyin_flush()
    }
}
