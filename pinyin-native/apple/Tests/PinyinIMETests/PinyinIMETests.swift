import Foundation
import PinyinIME
import XCTest

/// iOS（シミュレータ）で PinyinIME の辞書を開き、変換の 1 位を確かめる。
/// ★辞書は 1 プロセスに 1 つしか開けないので、テストごとに開いて閉じる（並列にしない）
final class PinyinIMETests: XCTestCase {

    private func dictPath(_ name: String) throws -> String {
        let url = try XCTUnwrap(
            Bundle.module.url(forResource: name, withExtension: "dat", subdirectory: "Dicts"),
            "\(name).dat が同梱されていない（assemble.sh を先に走らせる）"
        )
        return url.path
    }

    /// 学習は黙って検査の入力になるので、毎回まっさらなユーザー辞書で開く
    private func open(_ name: String) throws {
        let user = FileManager.default.temporaryDirectory
            .appendingPathComponent("\(name)_user_\(UUID().uuidString).dat").path
        XCTAssertTrue(gime_pinyin_open(try dictPath(name), user), "\(name) が開けない")
    }

    private func candidate(_ index: Int) -> String? {
        var buf = [UInt16](repeating: 0, count: 64)
        let len = gime_pinyin_candidate(index, &buf, buf.count)
        guard len >= 0 else { return nil }
        return String(utf16CodeUnits: buf, count: Int(len))
    }

    private func first(_ spelling: String) -> String? {
        gime_pinyin_reset_search()
        guard gime_pinyin_search(spelling) > 0 else { return nil }
        return candidate(0)
    }

    override func tearDown() {
        gime_pinyin_close()
        super.tearDown()
    }

    func test簡体_你好() throws {
        try open("dict_pinyin")
        XCTAssertEqual(first("ni'hao"), "你好")
        XCTAssertEqual(first("wei'xin"), "微信")  // HanLP から足した語
    }

    func test注音_你好と台湾の語彙() throws {
        try open("dict_zhuyin")
        XCTAssertEqual(first("ni'hao"), "你好")
        XCTAssertEqual(first("ruan'ti"), "軟體")
    }

    /// 件数より先の番号は「無い」が返る（★上流は範囲を見ず、前の探索の残骸を字として返していた。
    /// GIME は件数を見ずに 40 件まで引くので、空白やハングルが候補に出る。patches/0002）
    func test件数より先の候補は返らない() throws {
        try open("dict_zhuyin")
        XCTAssertNotNil(first("zhong'guo"))  // 先に候補の多い探索をして残骸を作る
        gime_pinyin_reset_search()
        let count = Int(gime_pinyin_search("ca"))  // 擦・嚓… 数えるほどしかない音節
        XCTAssertGreaterThan(count, 1)
        XCTAssertLessThan(count, 40)
        XCTAssertNotNil(candidate(count - 1))
        for index in count..<(count + 64) {
            XCTAssertNil(candidate(index), "候補 \(index)（件数 \(count)）")
        }
    }

    /// 部分確定と音節の位置（GIME の打ちかけが頼る 2 つ）が iOS でも同じに返る
    func test部分確定() throws {
        try open("dict_pinyin")
        gime_pinyin_reset_search()
        XCTAssertGreaterThan(gime_pinyin_search("ni'hao"), 1)
        var starts = [UInt16](repeating: 0, count: 8)
        XCTAssertEqual(gime_pinyin_spl_start(&starts, starts.count), 3)
        XCTAssertEqual(Array(starts.prefix(3)), [0, 3, 6])
        // 候補 1 以降 = 先頭からの語。1 つ選ぶと確定した字数が増える
        let pick = try XCTUnwrap(candidate(1))
        _ = gime_pinyin_choose(1)
        XCTAssertEqual(gime_pinyin_fixed_len(), pick.count)
    }
}
