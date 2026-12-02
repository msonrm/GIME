import Foundation

/// 変換エンジン（PinyinIME）の窓口。実機では `PinyinNative` の辞書ごとの窓口を入れる。
///
/// ★Android の `engine/PinyinNative.kt` の `PinyinEngine` と同じ約束。
protocol PinyinEngine: AnyObject {
    /// 探索をまっさらにする（部分確定も捨てる）
    func resetSearch()
    /// 綴り（`ni'hao`）で探索する。戻り値 = 候補数。
    /// ★リセットしない —— 伸ばしただけなら部分確定が保たれる。★**縮めるときは先に resetSearch**
    @discardableResult func search(_ spelling: String) -> Int
    /// 候補 [start, start + count)。候補 0 は**常に文全体**（部分確定した字も含む）
    func candidates(_ start: Int, _ count: Int) -> [String]
    /// 候補を選んで先頭から確定する。戻り値 = 選んだ後の候補数
    @discardableResult func choose(_ id: Int) -> Int
    /// 直前の choose を取り消す
    @discardableResult func cancelLastChoice() -> Int
    /// 部分確定した字数（＝音節数）
    func fixedLen() -> Int
    /// 学習をファイルに書く
    func flush()
}

/// 中国語の打ちかけ —— 双拼の打鍵を音節に組み、`PinyinEngine` で漢字の候補を引く。
/// 簡体（ピンイン）と注音（繁體・台湾）の両方をこの 1 本で持つ。
///
/// ★Android の `engine/ChineseComposer.kt` の写し（2026-11-25 移植）。**振る舞いを変えるときは両方を直す**。
///
/// ```
/// ピンイン: 声母待ち ──声母──▶ 韵母待ち ──韵母──▶ 声母待ち（音節が 1 つ増え、候補を引き直す）
/// 注音:     声母待ち ──声母──▶ 韵母待ち ──韵母──▶ 声調待ち ──声調──▶ 声母待ち（★声調は必須）
/// ```
///
/// - 入力欄に出す打ちかけ = 部分確定した漢字 + 残りの音節 + 打ちかけの声母（/ 韵母）
/// - 候補 0 は**文全体**（部分確定した字は除いて見せる）。候補 1 以降は確定済みの位置から先の語
/// - 取り消し = **最後の操作を 1 つ戻す**（声母・韵母・声調・部分確定のどれでも）
/// - ★注音の声調は PinyinIME に渡らない。`tones`（字 → 「綴り+声調」）で打った声調と合う候補を前に出す
/// - ★エンジンは綴りを**縮める**とき古い結果を残すので、縮める・書き換えるときはリセットして引き直し、
///   部分確定は覚えておいた語を候補から探して選び直す（`searchFromScratch`）
final class ChineseComposer {

    enum StrikeResult: Equatable {
        /// 表の空き・組めない組み合わせ。何も変わらない
        case ignored
        case initial
        case final
        /// 注音: 声調まで打って音節が 1 つ増えた
        case tone
        /// 綴りが長くなりすぎたので、それまでの文を全部確定した（入力欄へ出す）
        case overflowed(String)
    }

    private enum Action { case initial, final, tone, choose }

    static let pageSize = 5
    static let maxCandidates = 40
    /// 綴りの上限（PinyinIME の kMaxSearchSteps。区切りの ' も数える）
    static let maxSpelling = 40

    private let engine: PinyinEngine
    /// 注音（繁體）か。true なら声調が必須・y / w を打てない・見せ方が注音
    let zhuyin: Bool
    /// 字 → その字の「綴り+声調」（`好` → {hao3, hao4}）
    private let tones: [Character: Set<String>]?

    init(engine: PinyinEngine, zhuyin: Bool = false, tones: [Character: Set<String>]? = nil) {
        self.engine = engine
        self.zhuyin = zhuyin
        self.tones = tones
    }

    private var syllables: [String] = []
    private var syllableInitials: [String] = []
    private var syllableTones: [Int] = []
    /// 部分確定した語（順に）。★リセット後にこれを**文字列で**探して選び直す
    private var chosen: [String] = []
    private var history: [Action] = []
    /// 直前の打鍵が同時押しで打ち直せるか
    private var refinable = false

    /// 打ちかけの声母（nil = 声母待ち。零声母は空文字）
    private(set) var pendingInitial: String?
    /// 注音: 韵母まで打って声調を待っている音節
    private(set) var pendingSyllable: String?
    private var fullSentence = ""
    private(set) var candidates: [String] = []
    /// 見せる候補の i 番目がエンジンの何番か（注音は声調で並べ替える）
    private var engineIds: [Int] = []
    private(set) var selectedIndex = 0
    private(set) var fixedLen = 0

    var expectingFinal: Bool { pendingInitial != nil && pendingSyllable == nil }
    var expectingTone: Bool { pendingSyllable != nil }
    var isComposing: Bool { !syllables.isEmpty || pendingInitial != nil }
    var canRefine: Bool { refinable }
    /// エンジンに渡す綴り（打ち終えた音節だけ）
    var spelling: String { syllables.joined(separator: "'") }

    /// 打ちかけの頭の、部分確定した字（候補の札はこの後ろに出す）
    var fixedText: String { String(fullSentence.prefix(fixedLen)) }

    /// 入力欄に出す打ちかけ
    var composingText: String {
        let fixed = fixedText
        if zhuyin {
            var rest = ""
            if fixedLen < syllables.count {
                for i in fixedLen..<syllables.count {
                    rest += Shuangpin.toZhuyin(syllables[i]) + Shuangpin.toneMark(syllableTones[i])
                }
            }
            let pending = pendingSyllable.map { Shuangpin.toZhuyin($0) }
                ?? pendingInitial.flatMap { Shuangpin.zhuyinInitials[$0] } ?? ""
            return fixed + rest + pending
        }
        let rest = syllables.dropFirst(fixedLen).joined(separator: "'")
        let pending = pendingInitial.flatMap { $0.isEmpty ? nil : $0 }
        let tail: String
        if let p = pending {
            tail = rest.isEmpty ? p : rest + "'" + p
        } else {
            tail = rest
        }
        return fixed + tail
    }

    private func initialAt(_ row: Int, _ col: Int) -> String? {
        zhuyin ? Shuangpin.initialAtZhuyin(row, col) : Shuangpin.initialAt(row, col)
    }

    private func spell(_ initial: String, _ final: String) -> String? {
        zhuyin ? Shuangpin.spellZhuyin(initial, final) : Shuangpin.spell(initial, final)
    }

    /// 行 × 列の 1 打。声母待ちなら声母表、韵母待ちなら韵母表を引く（声調待ちでは空振り）
    func strike(row: Int, col: Int) -> StrikeResult {
        let result: StrikeResult
        if expectingTone {
            result = .ignored
        } else if expectingFinal {
            if let final = Shuangpin.finalAt(row, col) {
                result = strikeFinal(final)
            } else {
                result = .ignored
            }
        } else if let initial = initialAt(row, col) {
            pendingInitial = initial
            history.append(.initial)
            result = .initial
        } else {
            result = .ignored
        }
        // ★空振りなら打ち直しの対象も無くす（直後の同時押しが**その前の音節**を書き換えないように）
        refinable = result != .ignored
        return result
    }

    /// 注音の声調（1〜4・5 = 軽声）。声調待ちでなければ空振り
    func strikeTone(_ tone: Int) -> StrikeResult {
        refinable = false
        guard let syllable = pendingSyllable, let initial = pendingInitial, (1...5).contains(tone) else {
            return .ignored
        }
        let overflowed = takeOverflow(syllable)
        syllables.append(syllable)
        syllableInitials.append(initial)
        syllableTones.append(tone)
        pendingInitial = nil
        pendingSyllable = nil
        history.append(.tone)
        searchExtend()
        if let o = overflowed { return .overflowed(o) }
        return .tone
    }

    /// 同時押しの差し替え: 直前の 1 打を、同じ列・新しい行で打ち直す。打ち直せなければ元のまま
    func refineLastStrike(row: Int, col: Int) -> Bool {
        guard refinable else { return false }
        switch history.last {
        case .initial:
            guard let initial = initialAt(row, col) else { return false }
            pendingInitial = initial
            return true
        case .final:
            guard let final = Shuangpin.finalAt(row, col) else { return false }
            if zhuyin {
                guard let initial = pendingInitial, let s = spell(initial, final) else { return false }
                pendingSyllable = s
            } else {
                guard let initial = syllableInitials.last, let s = spell(initial, final) else { return false }
                syllables[syllables.count - 1] = s
                searchFromScratch()
            }
            return true
        default:
            return false
        }
    }

    private func strikeFinal(_ final: String) -> StrikeResult {
        guard let initial = pendingInitial, let syllable = spell(initial, final) else { return .ignored }
        if zhuyin {
            pendingSyllable = syllable
            history.append(.final)
            return .final
        }
        let overflowed = takeOverflow(syllable)
        syllables.append(syllable)
        syllableInitials.append(initial)
        pendingInitial = nil
        history.append(.final)
        searchExtend()
        if let o = overflowed { return .overflowed(o) }
        return .final
    }

    /// 音節を足すと綴りがエンジンの上限を超えるなら、それまでの文を確定して返す
    private func takeOverflow(_ syllable: String) -> String? {
        let next = syllables.isEmpty ? syllable : spelling + "'" + syllable
        guard next.count > Self.maxSpelling else { return nil }
        let keepInitial = pendingInitial
        let keepSyllable = pendingSyllable
        let committed = commitAll()
        pendingInitial = keepInitial
        pendingSyllable = keepSyllable
        history.append(.initial)
        if zhuyin { history.append(.final) }
        return committed
    }

    /// 最後の操作を 1 つ戻す。打ちかけが無ければ false（呼び元が入力欄の字を消す）
    func backspace() -> Bool {
        refinable = false
        guard let last = history.popLast() else { return false }
        switch last {
        case .initial:
            pendingInitial = nil
        case .final:
            if zhuyin {
                pendingSyllable = nil
            } else {
                syllables.removeLast()
                pendingInitial = syllableInitials.removeLast()
                searchFromScratch()
            }
        case .tone:
            pendingSyllable = syllables.removeLast()
            pendingInitial = syllableInitials.removeLast()
            syllableTones.removeLast()
            searchFromScratch()
        case .choose:
            engine.cancelLastChoice()
            _ = chosen.popLast()
            refreshCandidates()
        }
        return true
    }

    /// 候補を 1 つ動かす（端で回る）
    func moveSelection(_ delta: Int) {
        guard !candidates.isEmpty else { return }
        let n = candidates.count
        selectedIndex = ((selectedIndex + delta) % n + n) % n
    }

    /// ページを動かす（選択はそのページの先頭へ。端で回る）
    func movePage(_ delta: Int) {
        guard !candidates.isEmpty else { return }
        let pages = pageCount
        let page = ((selectedIndex / Self.pageSize + delta) % pages + pages) % pages
        selectedIndex = page * Self.pageSize
    }

    var pageCount: Int { (candidates.count + Self.pageSize - 1) / Self.pageSize }
    var pageIndex: Int { selectedIndex / Self.pageSize }
    var visibleCandidates: [String] {
        guard !candidates.isEmpty else { return [] }
        let start = pageIndex * Self.pageSize
        return Array(candidates[start..<min(start + Self.pageSize, candidates.count)])
    }
    var selectedIndexInWindow: Int { selectedIndex - pageIndex * Self.pageSize }

    /// 選んでいる候補で確定する。文全体が確定したらその字を返して打ちかけを終える。
    /// 途中までの確定なら nil（残りで候補を引き直してある）
    func commitSelected() -> String? {
        refinable = false
        if syllables.isEmpty {
            clear()
            return ""
        }
        guard engineIds.indices.contains(selectedIndex) else { return commitAll() }
        let engineId = engineIds[selectedIndex]
        if engineId == 0 { return commitAll() }
        let lemma = candidates[selectedIndex]
        engine.choose(engineId)
        refreshCandidates()
        if fixedLen < syllables.count {
            chosen.append(lemma)
            history.append(.choose)
            return nil
        }
        return finish()
    }

    /// 打ちかけを全部確定する（候補 0 = 文全体）。打ち終えた音節が無ければ空文字
    func commitAll() -> String {
        refinable = false
        if syllables.isEmpty {
            clear()
            return ""
        }
        engine.choose(0)
        refreshCandidates()
        return finish()
    }

    /// 打ちかけを捨てる
    func cancel() {
        clear()
    }

    private func finish() -> String {
        // ★エンジンが候補を返さないときは綴りのまま出す。黙って消さない
        let text = fullSentence.isEmpty ? syllables.joined() : fullSentence
        engine.flush()  // 学習を書く（文全体を確定し終えたときに入る）
        clear()
        return text
    }

    private func clear() {
        chosen.removeAll()
        history.removeAll()
        syllables.removeAll()
        syllableInitials.removeAll()
        syllableTones.removeAll()
        pendingInitial = nil
        pendingSyllable = nil
        refinable = false
        engine.resetSearch()
        fullSentence = ""
        candidates = []
        engineIds = []
        selectedIndex = 0
        fixedLen = 0
    }

    /// 綴りを伸ばしただけのとき（リセットしない = 部分確定が保たれる）
    private func searchExtend() {
        engine.search(spelling)
        refreshCandidates()
    }

    /// 綴りが縮んだ・書き換わったとき（★リセットしないと古い結果が残る）
    private func searchFromScratch() {
        engine.resetSearch()
        if !syllables.isEmpty {
            engine.search(spelling)
            for (i, lemma) in chosen.enumerated() {
                let found = engine.candidates(1, Self.maxCandidates).firstIndex(of: lemma)
                guard let f = found, engine.fixedLen() < syllables.count else {
                    // 選び直せない（普通は起きない）。ここから先の確定は捨てる
                    for _ in 0..<(chosen.count - i) {
                        chosen.removeLast()
                        if let idx = history.lastIndex(of: .choose) { history.remove(at: idx) }
                    }
                    break
                }
                engine.choose(f + 1)
            }
        } else {
            chosen.removeAll()
            history.removeAll { $0 == .choose }
        }
        refreshCandidates()
    }

    private func refreshCandidates() {
        selectedIndex = 0
        if syllables.isEmpty {
            fixedLen = 0
            fullSentence = ""
            candidates = []
            engineIds = []
            return
        }
        fixedLen = engine.fixedLen()
        let all = engine.candidates(0, Self.maxCandidates)
        fullSentence = all.first ?? ""
        let shown: [String] = all.isEmpty ? [] : [String(fullSentence.dropFirst(fixedLen))] + all.dropFirst()
        // 注音: 打った声調と合う候補を前へ（合わない候補は消さずに後ろへ。それぞれの中の順はエンジンのまま）
        let ids = Array(shown.indices)
        let ordered: [Int]
        if tones == nil {
            ordered = ids
        } else {
            ordered = ids.filter { tonesMatch(shown[$0]) } + ids.filter { !tonesMatch(shown[$0]) }
        }
        engineIds = ordered
        candidates = ordered.map { shown[$0] }
    }

    /// 候補（確定済みの位置から始まる字）が、打った声調と合うか。表に無い字は合うとみなす
    private func tonesMatch(_ candidate: String) -> Bool {
        guard let table = tones else { return true }
        for (k, ch) in candidate.enumerated() {
            let pos = fixedLen + k
            if pos >= syllables.count { break }
            guard let readings = table[ch] else { continue }
            if !readings.contains("\(syllables[pos])\(syllableTones[pos])") { return false }
        }
        return true
    }
}
