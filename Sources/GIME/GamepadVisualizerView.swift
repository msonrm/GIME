import SwiftUI

/// ゲームパッドビジュアライザ（SwiftUI）
/// Web 版 GamepadVisualizer.tsx の Swift 移植
struct GamepadVisualizerView: View {
    let gamepadInput: GamepadInputManager

    @State private var showSettings = false
    @State private var isCollapsed = false
    /// 本体が使える横幅。regular のうち広い画面（iPad フル幅）だけ `large` を選ぶのに使う。
    @State private var availableWidth: CGFloat = 0

    /// iPhone など狭幅では spacing / padding を詰めてはみ出しを防ぐ
    @Environment(\.horizontalSizeClass) private var horizontalSizeClass

    private var isCompactWidth: Bool {
        horizontalSizeClass == .compact
    }

    /// レイアウト寸法。iPad (regular) と iPhone (compact) で別セット。
    /// 中段の合計幅 = stickOuter + spacing + dpadCell*3 + spacing + faceCell*3 + spacing + stickOuter
    /// 親ビュー側の余白 (`.padding([.horizontal, .top])` ≈ 16pt × 2) と本体の outerPadding
    /// (compact 8pt × 2) を含めて iPhone SE (375pt) でも収まるよう compact を絞っている。
    /// compact: 44 + 4 + 38*3 + 4 + 38*3 + 4 + 44 = 328pt + padding 16+32 = 376pt → ギリギリ。
    /// regular: 60 + 24 + 52*3 + 24 + 48*3 + 24 + 60 = 492pt → iPad では余裕。
    private struct VizMetrics {
        let dpadCell: CGFloat
        let faceCell: CGFloat
        let stickOuter: CGFloat
        let stickCell: CGFloat
        let stickGap: CGFloat
        let shoulderMinW: CGFloat
        let shoulderMinH: CGFloat
        let columnSpacing: CGFloat
        let outerPadding: CGFloat
        let dpadFontSize: CGFloat
        /// 英語の十字配置（1 マスに 4 字）専用。★1 字ぶんの dpad と**同じ大きさにはできない**
        /// （4 字が ±cell×0.25 で並ぶので、cell の半分に収まる大きさが上限）。
        let crossFontSize: CGFloat
        let faceFontSize: CGFloat
        let shoulderFontSize: CGFloat
        let shoulderNameFontSize: CGFloat
        let stickFontSize: CGFloat

        static let regular = VizMetrics(
            dpadCell: 52, faceCell: 48,
            stickOuter: 60, stickCell: 18, stickGap: 2,
            shoulderMinW: 52, shoulderMinH: 44,
            columnSpacing: 24, outerPadding: 16,
            dpadFontSize: 18, crossFontSize: 13, faceFontSize: 16,
            shoulderFontSize: 16, shoulderNameFontSize: 10,
            // ★スティックのラベルは実機（iPad）で読めなかったので 9 → 13.5（1.5 倍）。
            //   dpad 13 / face 16 の間に収まるので浮かない。compact（iPhone）は据え置き。
            stickFontSize: 13.5
        )
        static let compact = VizMetrics(
            dpadCell: 38, faceCell: 38,
            stickOuter: 44, stickCell: 13, stickGap: 1,
            shoulderMinW: 42, shoulderMinH: 36,
            columnSpacing: 4, outerPadding: 6,
            dpadFontSize: 14, crossFontSize: 11, faceFontSize: 13,
            shoulderFontSize: 12, shoulderNameFontSize: 9,
            stickFontSize: 8
        )
        /// iPad のフル幅など、横幅に余裕があるとき。
        /// ★実機の指摘（2026-10）: フェイスボタンだけ大きく、スティック・D-pad・肩が小さかった。
        ///   原因は 2 つ: ① `dpadFontSize` が**英語の十字配置（1 マスに 4 字）に合わせた 13**
        ///   のまま 1 字の D-pad にも使われていた ② スティックは**セルが 18pt**で、
        ///   フォントを上げても `minimumScaleFactor` で縮められていた（セルから広げる必要がある）。
        /// 合計幅 = 104 + 24 + (60*3+8) + 24 + (56*3+8) + 24 + 104 = 644pt
        static let large = VizMetrics(
            dpadCell: 60, faceCell: 56,
            stickOuter: 104, stickCell: 32, stickGap: 2,
            shoulderMinW: 64, shoulderMinH: 52,
            columnSpacing: 24, outerPadding: 16,
            dpadFontSize: 24, crossFontSize: 15, faceFontSize: 22,
            shoulderFontSize: 22, shoulderNameFontSize: 12,
            stickFontSize: 20
        )
    }

    /// `large` に必要な横幅（合計幅 644 + 本体の余白 16×2 に少し余裕）。
    private static let largeMinWidth: CGFloat = 690

    private var m: VizMetrics {
        if isCompactWidth { return .compact }
        return availableWidth >= Self.largeMinWidth ? .large : .regular
    }

    /// スティックの役割（左 / 右）。レイアウト・ラベル解決の分岐に使用。
    private enum StickRole { case left, right }

    private var mode: GamepadInputMode { gamepadInput.currentMode }

    private var isLTPressed: Bool {
        gamepadInput.pressedButtons.contains("LT")
    }

    private var dpad: DpadLabels {
        switch mode {
        case .japanese:
            return gamepadInput.activeLayer == .lb ? dpadLabelsLB : dpadLabelsBase
        case .english:
            return gamepadInput.activeLayer == .lb ? englishDpadLabelsLB : englishDpadLabelsBase
        case .korean:
            return gamepadInput.activeLayer == .lb ? koreanDpadLabelsLB : koreanDpadLabelsBase
        case .devanagari:
            // 非 varga サブレイヤー中 / 通常（varga 時計回り）で表示を切替。
            // 非 varga: L3 の巡回で semivowel (य र ल व) / sibilant (श ष स ह)。
            //   ★D-pad に出る字そのものが「いまどちらの層か」の表示を兼ねる。
            // 通常: LS 方向で varga を選び、D-pad が varga 内 stop を表示
            let chars: [String]
            switch gamepadInput.devaNonVargaLayer {
            case .semivowel:
                chars = devaNonVargaDisplayChars(sibilant: false)
            case .sibilant:
                chars = devaNonVargaDisplayChars(sibilant: true)
            case .off:
                chars = devaVargaDisplayChars(resolveDevaVarga(gamepadInput.devaLsDir))
            }
            // [center, left, up, right, down]
            return DpadLabels(
                center: chars[0], left: chars[1], up: chars[2], right: chars[3], down: chars[4]
            )
        case .chinese, .zhuyin:
            // 韵母待ち = その行の頭の韵母 1 つ（声母待ちは十字の並び = `chineseCrossChars`）
            let offset = gamepadInput.activeLayer == .lb ? 5 : 0
            return DpadLabels(
                center: chineseRowHead(0 + offset), left: chineseRowHead(1 + offset),
                up: chineseRowHead(2 + offset), right: chineseRowHead(3 + offset),
                down: chineseRowHead(4 + offset)
            )
        }
    }

    // MARK: - 中国語（拼音・注音）の札

    private var isZhuyin: Bool { mode == .zhuyin }

    /// 声母を待っているか（十字キーを英語と同じ十字の並びにする）
    private var chineseInitialStage: Bool {
        mode.isChinese && !gamepadInput.chineseExpectingFinal && !gamepadInput.chineseExpectingTone
    }

    private func chineseInitialAt(_ row: Int, _ col: Int) -> String? {
        isZhuyin ? Shuangpin.initialAtZhuyin(row, col) : Shuangpin.initialAt(row, col)
    }

    /// 声母の札（注音なら ㄅ…、ピンインなら b…。零声母は ∅）
    private func chineseInitialLabel(_ initial: String) -> String {
        isZhuyin ? (Shuangpin.zhuyinInitials[initial] ?? Shuangpin.initialLabel(initial))
            : Shuangpin.initialLabel(initial)
    }

    /// 韵母の札（注音なら ㄧㄢ…、ピンインなら ian…。空韵は ∅）
    private func chineseFinalLabel(_ final: String) -> String {
        isZhuyin ? (Shuangpin.zhuyinFinals[final] ?? final) : Shuangpin.finalLabel(final)
    }

    /// その行の声母 4 つ（X 左・Y 上・B 右・A 下。打てない欄は空）
    private func chineseInitialCells(_ row: Int) -> [String] {
        (0..<4).map { col in chineseInitialAt(row, col).map { chineseInitialLabel($0) } ?? "" }
    }

    /// 韵母待ちの十字キーの札 = その行の頭の韵母。★ang / iong / ㄧㄢ は 4 つ並べるとマスに収まらない
    ///   （日本語の「か行」と同じ作り。選べる 4 つはフェイスボタンに出る）
    private func chineseRowHead(_ row: Int) -> String {
        if gamepadInput.chineseExpectingTone { return "" }
        guard let head = Shuangpin.finalAt(row, 0) else { return "" }
        return chineseFinalLabel(head)
    }

    /// 声母待ちの十字の並び。声母が 1 つだけの行（ゼロ）は中央に 1 つ（`chineseCrossCenter`）
    private func chineseCrossChars(row: Int) -> (left: String, up: String, right: String, down: String) {
        let cells = chineseInitialCells(row)
        if cells.filter({ !$0.isEmpty }).count <= 1 { return (left: "", up: "", right: "", down: "") }
        return (left: cells[0], up: cells[1], right: cells[2], down: cells[3])
    }

    private func chineseCrossCenter(row: Int) -> String {
        let present = chineseInitialCells(row).filter { !$0.isEmpty }
        return present.count == 1 ? present[0] : ""
    }

    /// 押しても何も出ないフェイスボタン（[X, Y, B, A]）。韵母待ちで、打ちかけの声母と組めない韵母を薄くする
    private var faceDimmed: [Bool] {
        guard mode.isChinese, gamepadInput.chineseExpectingFinal,
              let pending = gamepadInput.chinesePendingInitial else { return [false, false, false, false] }
        return (0..<4).map { col in
            guard let final = Shuangpin.finalAt(gamepadInput.activeRow, col) else { return true }
            let s = isZhuyin ? Shuangpin.spellZhuyin(pending, final) : Shuangpin.spell(pending, final)
            return s == nil
        }
    }

    private var isRTPressed: Bool {
        gamepadInput.pressedButtons.contains("RT")
    }

    /// 英語がいずれかのシフト状態にあるか（次の 1 字 / 継続 / 固定）。
    private var isEnglishShifted: Bool {
        gamepadInput.englishCapsLock
            || gamepadInput.englishSmartCaps
            || gamepadInput.englishShiftNext
    }

    /// 英語シフト状態を表す SF Symbol。無シフト or 他モードなら nil。
    ///
    /// ★段の見出しの**左（外側）**に付ける。Higgins は `⇧` `△` `▲` の文字で出しているが、
    ///   iOS には専用のグリフがあるのでそちらを使う（意味は 1 対 1 で対応）。
    /// - `shift`（線） = 次の 1 字だけ大文字
    /// - `shift.fill`（塗り） = 大文字が続く（空白・記号で解ける）
    /// - `capslock.fill` = 大文字固定（LT 長押し）
    private var englishShiftSymbol: String? {
        guard mode == .english else { return nil }
        if gamepadInput.englishCapsLock { return "capslock.fill" }
        if gamepadInput.englishSmartCaps { return "shift.fill" }
        if gamepadInput.englishShiftNext { return "shift" }
        return nil
    }

    private var englishShiftLabel: String {
        if gamepadInput.englishCapsLock { return "大文字固定" }
        if gamepadInput.englishSmartCaps { return "大文字が続く" }
        if gamepadInput.englishShiftNext { return "次の 1 字だけ大文字" }
        return ""
    }

    /// 英語シフト状態を反映したフェイスボタン文字
    private var faceChars: [String] {
        switch mode {
        case .japanese: return kanaTable[gamepadInput.activeRow]
        case .english:
            let row = englishTable[gamepadInput.activeRow]
            if isEnglishShifted {
                return row.map { $0.uppercased() }
            }
            return row
        case .korean: return isRTPressed ? koreanVowelCharsShifted : koreanVowelCharsBase
        case .devanagari:
            // [RB, X, Y, B, A] = [ओ/़, ए, अ, इ, उ]。LT+A は ऋ (拡張母音)。
            // RB の表示は rbLabel で個別に上書きするため、ここでは a 位置に अ を置く。
            let aChar = isLTPressed ? "ऋ" : "उ"  // A (u-slot) は LT で ऋ
            return ["अ", "ए", "अ", "इ", aChar]
        case .chinese, .zhuyin:
            // [RB, X, Y, B, A]。声母待ち = 声母表、韵母待ち = 韵母表（RB = 行の数字）、
            // 声調待ち（注音）= [軽声, 第一声, 第二声, 第三声, 第四声]（左から時計回り）
            if gamepadInput.chineseExpectingTone {
                return [Shuangpin.toneLabel(5)] + (1...4).map { Shuangpin.toneLabel($0) }
            }
            let row = gamepadInput.activeRow
            let digit = englishTable.indices.contains(row) ? englishTable[row][0] : ""
            let cells: [String] = gamepadInput.chineseExpectingFinal
                ? (0..<4).map { col in Shuangpin.finalAt(row, col).map { chineseFinalLabel($0) } ?? "" }
                : chineseInitialCells(row)
            return [digit] + cells
        }
    }

    /// いま左手で選んでいる段の見出し。**折りたたみ時も展開時も出す。**
    ///
    /// ★Higgins / zenmai の「右下の箱」と同じ役割。ビジュアライザを最小化すると
    ///   D-pad の表示が消えるので、これが唯一の手がかりになる。
    /// - 日本語: あ段の字（あ か さ た な は ま や ら わ）
    /// - 英語: その行のフェイスボタン 4 つ（abc / pqrs / @#-_）
    /// - 韓国語: その行の子音（ㅇ ㄱ ㄴ …）
    /// - Devanagari: 現 LS latch の組の頭の字（प क च ट त）
    private var rowIndicator: String {
        let row = gamepadInput.activeRow
        switch mode {
        case .japanese:
            guard row < kanaTable.count else { return "" }
            return kanaTable[row].first ?? ""
        case .english:
            guard row < englishTable.count else { return "" }
            let chars = englishTable[row].dropFirst().filter { !$0.isEmpty }.joined()
            // ★シフト中は見出しも大文字にする —— **打つ前に大文字かどうかが分かる**。
            return isEnglishShifted ? chars.uppercased() : chars
        case .korean:
            guard row < koreanRowNames.count else { return "" }
            return koreanRowNames[row]
        case .devanagari:
            let varga = resolveDevaVarga(gamepadInput.devaLsDir)
            return String(devaVargaConsonants[varga.rawValue][0])
        case .chinese, .zhuyin:
            // 声母待ち = その行の声母（bpmf・ㄅㄆㄇㄈ / 2 字なら頭: zh）、韵母待ち = 打ちかけの声母 + その行の頭の韵母、
            // 注音の声調待ち = 声調を待っている音節（ㄏㄠ）。★畳んでも残るので「いまどの表か」がここで分かる
            if let syllable = gamepadInput.chinesePendingSyllable { return Shuangpin.toZhuyin(syllable) }
            if let pending = gamepadInput.chinesePendingInitial {
                return chineseInitialLabel(pending) + "+" + chineseRowHead(row)
            }
            let labels = chineseInitialCells(row).filter { !$0.isEmpty }
            if !labels.isEmpty && labels.allSatisfy({ $0.count == 1 }) { return labels.joined() }
            return labels.first ?? ""
        }
    }

    private var lbLabel: String {
        if mode == .devanagari {
            // 現 LS latch の varga の鼻音を表示（常時発火）
            let varga = resolveDevaVarga(gamepadInput.devaLsDir)
            return String(devaVargaConsonants[varga.rawValue][4])
        }
        if gamepadInput.activeLayer == .lb { return "●" }
        switch mode {
        case .japanese: return "は〜"
        case .english: return "pqrs〜"
        case .korean: return "ㅁ〜"
        case .devanagari: return ""
        case .chinese: return gamepadInput.chineseExpectingFinal ? "ing〜" : "zh〜"
        case .zhuyin:
            if gamepadInput.chineseExpectingTone { return "" }
            return gamepadInput.chineseExpectingFinal ? "ㄧㄥ〜" : "ㄓ〜"
        }
    }

    private var ltLabel: String {
        switch mode {
        case .english:
            if gamepadInput.englishCapsLock { return "CAPS" }
            if gamepadInput.englishSmartCaps { return "Caps" }
            if gamepadInput.englishShiftNext { return "Shift" }
            return "shift"
        case .korean:
            if gamepadInput.koreanJamoLock { return "LOCK" }    // 持続モード（長押しで toggle）
            if gamepadInput.koreanSmartJamo { return "자모" }   // 一時モード（空白/句読点で解除）
            return "ㅇ"                                          // 通常: 単押しで ㅇ받침
        case .japanese: return "拗音"
        // ★LT は「土着でない音にする」シフト（LT+RB = nukta / LT+RS↑ = candra /
        //   LT+A = ऋ / LT+RT = visarga）。単押しでは何も出ないので、出る字ではなく
        //   **役割**をラベルにする（Higgins と同じ "Shift"）。
        case .devanagari: return "Shift"
        case .chinese, .zhuyin: return ""  // 使わない
        }
    }

    private var rbLabel: String {
        if mode == .devanagari {
            // LT 併用で nukta、単独で ओ
            return isLTPressed ? "़" : "ओ"
        }
        return faceChars[0]
    }

    private var rtLabel: String {
        switch mode {
        case .english: return "0"
        case .korean: return "ㅑㅕ"
        case .japanese: return "ん"
        case .devanagari: return isLTPressed ? "ः" : "्⇆"  // LT+RT=visarga、RT 単=halant、RT+LS=cursor
        case .chinese, .zhuyin: return "0"
        }
    }

    private var modeBadgeColor: Color {
        switch mode {
        case .japanese: return .pink
        case .english: return .green
        case .korean: return .indigo
        case .devanagari: return .orange
        case .chinese: return .red
        case .zhuyin: return .teal
        }
    }

    // MARK: - 右スティックラベル

    private var rStickUpLabel: String {
        switch mode {
        case .japanese: return "濁点"
        case .english: return "'"
        case .korean:
            // 자모 모드: ↑ = 直前子音 평→격→경 サイクル
            return gamepadInput.isKoreanJamoMode ? "ㄱㅋㄲ" : "ㅋㅌ"
        // ★LT 併用で candra（ॉ ॅ）。単独は anusvara ↔ chandrabindu の巡回。
        case .devanagari: return isLTPressed ? "ॉॅ" : "ंँ"
        case .chinese, .zhuyin: return ""
        }
    }

    private var rStickDownLabel: String {
        switch mode {
        case .japanese: return "、。␣"
        case .english: return "␣.,"
        case .korean: return "␣.?…"   // ␣ . ? , 『 』の 6 段
        case .devanagari: return "␣।,॥"
        case .chinese, .zhuyin: return "，。？！"
        }
    }

    private var rStickLeftLabel: String { "⌫" }

    private var rStickRightLabel: String {
        switch mode {
        case .japanese: return "ー"
        case .english: return "/"
        case .korean:
            // 자모 모드: → = 直前 jamo の連打（연타）
            return gamepadInput.isKoreanJamoMode ? "연타" : "ㅘㅝ"
        case .devanagari: return "ा"  // 短母音 → 長母音 post-shift（schwa 状態では ा を追加）
        case .chinese, .zhuyin: return "、"
        }
    }

    var body: some View {
        VStack(spacing: 8) {
            // ヘッダー: 言語バッジ（左）+ 折りたたみ/設定（右）
            HStack {
                Text(mode.label)
                    .font(.system(size: 14, weight: .semibold))
                    .padding(.horizontal, 12)
                    .padding(.vertical, 4)
                    .background(modeBadgeColor)
                    .foregroundStyle(.white)
                    .clipShape(Capsule())
                    .accessibilityLabel("入力モード: \(mode.label)")

                Spacer()

                // 英語のシフト状態。★見出しの左（外側）に付ける。
                if let symbol = englishShiftSymbol {
                    Image(systemName: symbol)
                        .font(.system(size: 14, weight: .semibold))
                        .foregroundStyle(modeBadgeColor)
                        .accessibilityLabel(englishShiftLabel)
                }

                // いま選んでいる段。★最小化しても残るので、畳んだままでも打てる。
                //   色と形は言語バッジと揃える。
                if !rowIndicator.isEmpty {
                    Text(rowIndicator)
                        .font(.system(size: 14, weight: .semibold))
                        .padding(.horizontal, 12)
                        .padding(.vertical, 4)
                        .background(modeBadgeColor)
                        .foregroundStyle(.white)
                        .clipShape(Capsule())
                        .accessibilityLabel("選択中の段: \(rowIndicator)")
                }

                Button {
                    withAnimation(.easeInOut(duration: 0.2)) {
                        isCollapsed.toggle()
                    }
                } label: {
                    Image(systemName: isCollapsed ? "chevron.up" : "chevron.down")
                        .font(.system(size: 14, weight: .medium))
                        .foregroundStyle(.secondary)
                }
                .accessibilityLabel(isCollapsed ? "ビジュアライザを展開" : "ビジュアライザを折りたたむ")

                Button {
                    showSettings = true
                } label: {
                    Image(systemName: "gearshape.fill")
                        .font(.system(size: 18))
                        .foregroundStyle(.secondary)
                }
                .accessibilityLabel("設定")
            }
            .padding(.horizontal, 4)

            if !isCollapsed {
                // Android 版と同じ 2 段構造:
                //  上段: [LB][LT] ─── [RT][RB]
                //  ★トリガー（LT/RT）を内側に置く。実機ではショルダーの下にトリガーが
                //    あり、2 次元に潰すときは「中央に近いほど押しやすい」に合わせた方が
                //    指の感覚と揃う（Higgins / zenmai も同じ並び）。
                //  中段: [LS] [D-pad] [Face] [RS]
                // 中央プレビュー（旧）と下段テキストヒント（旧）は廃止。
                // LS/RS は内部 3×3 グリッドに方向別ラベルを直接表示する。
                VStack(spacing: 6) {
                    // 上段: ショルダー
                    HStack(alignment: .center) {
                        HStack(spacing: 4) {
                            shoulderButton(
                                char: lbLabel,
                                name: "LB",
                                pressed: gamepadInput.pressedButtons.contains("LB")
                            )
                            shoulderButton(
                                char: ltLabel,
                                name: "LT",
                                pressed: gamepadInput.pressedButtons.contains("LT")
                            )
                        }
                        Spacer()
                        HStack(spacing: 4) {
                            shoulderButton(
                                char: rtLabel,
                                name: "RT",
                                pressed: gamepadInput.pressedButtons.contains("RT")
                            )
                            shoulderButton(
                                char: rbLabel,
                                name: "RB",
                                pressed: gamepadInput.pressedButtons.contains("RB")
                            )
                        }
                    }

                    // 中段: LS | D-pad | Face | RS（等幅で中央寄せ）
                    HStack(alignment: .center, spacing: m.columnSpacing) {
                        stickGrid(role: .left)
                            .accessibilityElement(children: .contain)
                            .accessibilityLabel("左スティック")
                        dpadGrid
                        faceButtonGrid
                        stickGrid(role: .right)
                            .accessibilityElement(children: .contain)
                            .accessibilityLabel("右スティック")
                    }
                }
                .padding(m.outerPadding)
                .background(.background, in: RoundedRectangle(cornerRadius: 16))
            }
        }
        // ★折りたたみ中も幅は測る（展開した瞬間に寸法が跳ねないように）。
        .onGeometryChange(for: CGFloat.self) { $0.size.width } action: { availableWidth = $0 }
        .sheet(isPresented: $showSettings) {
            GamepadSettingsSheet(
                gamepadInput: gamepadInput
            )
        }
    }

    // MARK: - D-pad グリッド

    /// 英語モード: 十字キーのフェイスボタン対応文字（X=左, Y=上, B=右, A=下）
    private func englishDpadCrossChars(row: Int) -> (left: String, up: String, right: String, down: String) {
        let r = englishTable[row]
        let caps = gamepadInput.englishCapsLock || gamepadInput.englishSmartCaps || gamepadInput.englishShiftNext
        func t(_ s: String) -> String { caps ? s.uppercased() : s }
        return (left: t(r[1]), up: t(r[2]), right: t(r[3]), down: t(r[4]))
    }

    /// 英語/中国語モード共通: D-pad の十字文字を取得
    private func crossCharsForCurrentMode(row: Int) -> (left: String, up: String, right: String, down: String) {
        if mode == .english {
            return englishDpadCrossChars(row: row)
        }
        if mode.isChinese {
            return chineseCrossChars(row: row)
        }
        let r = englishTable[row]
        return (left: r[1], up: r[2], right: r[3], down: r[4])
    }

    private var dpadGrid: some View {
        // ★中国語の声母待ちも英語と同じ十字（そのマスの声母 4 つを X 左・Y 上・B 右・A 下に）
        let useCrossLayout = mode == .english || chineseInitialStage
        /// 十字の中央に置く 1 字（中国語の声母が 1 つだけの行 = ゼロ）
        func center(_ row: Int) -> String { mode.isChinese ? chineseCrossCenter(row: row) : "" }
        let offset = gamepadInput.activeLayer == .lb ? 5 : 0
        let cell = m.dpadCell

        return Grid(horizontalSpacing: 4, verticalSpacing: 4) {
            GridRow {
                Color.clear.frame(width: cell, height: cell)
                if useCrossLayout {
                    dpadButtonCross(chars: crossCharsForCurrentMode(row: 2 + offset), center: center(2 + offset), pressed: gamepadInput.pressedButtons.contains("dpadUp"))
                } else {
                    dpadButton(label: dpad.up, pressed: gamepadInput.pressedButtons.contains("dpadUp"))
                }
                Color.clear.frame(width: cell, height: cell)
            }
            GridRow {
                if useCrossLayout {
                    dpadButtonCross(chars: crossCharsForCurrentMode(row: 1 + offset), center: center(1 + offset), pressed: gamepadInput.pressedButtons.contains("dpadLeft"))
                } else {
                    dpadButton(label: dpad.left, pressed: gamepadInput.pressedButtons.contains("dpadLeft"))
                }
                if useCrossLayout {
                    dpadButtonCross(chars: crossCharsForCurrentMode(row: 0 + offset), center: center(0 + offset), pressed: false)
                        .opacity(0.5)
                } else {
                    Text(dpad.center)
                        .font(.system(size: m.dpadFontSize))
                        .foregroundStyle(.quaternary)
                        .frame(width: cell, height: cell)
                        .background(.fill.quaternary, in: RoundedRectangle(cornerRadius: 8))
                }
                if useCrossLayout {
                    dpadButtonCross(chars: crossCharsForCurrentMode(row: 3 + offset), center: center(3 + offset), pressed: gamepadInput.pressedButtons.contains("dpadRight"))
                } else {
                    dpadButton(label: dpad.right, pressed: gamepadInput.pressedButtons.contains("dpadRight"))
                }
            }
            GridRow {
                Color.clear.frame(width: cell, height: cell)
                if useCrossLayout {
                    dpadButtonCross(chars: crossCharsForCurrentMode(row: 4 + offset), center: center(4 + offset), pressed: gamepadInput.pressedButtons.contains("dpadDown"))
                } else {
                    dpadButton(label: dpad.down, pressed: gamepadInput.pressedButtons.contains("dpadDown"))
                }
                Color.clear.frame(width: cell, height: cell)
            }
        }
    }

    // MARK: - フェイスボタングリッド

    private var faceButtonGrid: some View {
        let cell = m.faceCell
        // [X, Y, B, A]。中国語の韵母待ちで、打ちかけの声母と組めない韵母を薄くする
        let dim = faceDimmed
        return Grid(horizontalSpacing: 4, verticalSpacing: 4) {
            GridRow {
                Color.clear.frame(width: cell, height: cell)
                faceButton(label: faceChars[2], pressed: gamepadInput.pressedButtons.contains("Y"), dimmed: dim[1])
                Color.clear.frame(width: cell, height: cell)
            }
            GridRow {
                faceButton(label: faceChars[1], pressed: gamepadInput.pressedButtons.contains("X"), dimmed: dim[0])
                Color.clear.frame(width: cell, height: cell)
                faceButton(label: faceChars[3], pressed: gamepadInput.pressedButtons.contains("B"), dimmed: dim[2])
            }
            GridRow {
                Color.clear.frame(width: cell, height: cell)
                faceButton(label: faceChars[4], pressed: gamepadInput.pressedButtons.contains("A"), dimmed: dim[3])
                Color.clear.frame(width: cell, height: cell)
            }
        }
    }

    // MARK: - スティックグリッド (3x3、Android 版 StickIndicator と同等)

    /// LS / RS の方向別ロール（latch 視認・cursor / 特殊アクションの矢印太さ等）を
    /// 内部 3×3 グリッドで表現する。Android 版の StickIndicator に倣う。
    private func stickGrid(role: StickRole) -> some View {
        let outer = m.stickOuter
        let cell = m.stickCell
        let pressed: Bool = role == .left
            ? gamepadInput.pressedButtons.contains("LS")
            : gamepadInput.pressedButtons.contains("RS")

        // Devanagari の非 varga モード中は LS 方向に意味がないので物理 dir / latch
        // を抑止する（方向セルが無意味にハイライトされるのを防ぐ）。
        let suppressLs = role == .left && mode == .devanagari && gamepadInput.devaNonVargaActive
        let physDir: GamepadInputManager.StickDirection = {
            if suppressLs { return .neutral }
            return role == .left ? gamepadInput.leftStickDirection : gamepadInput.rightStickDirection
        }()
        // Devanagari の LS latch を保持表示（物理 neutral でも latch 残存）。
        let latchDir: GamepadInputManager.StickDirection = {
            guard role == .left, mode == .devanagari, !gamepadInput.devaNonVargaActive else {
                return .neutral
            }
            switch gamepadInput.devaLsDir {
            case .up: return .up
            case .down: return .down
            case .left: return .left
            case .right: return .right
            case .neutral: return .neutral
            }
        }()
        let centerLabel = stickCenterLabel(role: role)

        return ZStack {
            Circle()
                .fill(Color(.systemGray6))
                .frame(width: outer, height: outer)
            VStack(spacing: m.stickGap) {
                HStack(spacing: m.stickGap) {
                    Color.clear.frame(width: cell, height: cell)
                    stickCell(label: cellLabel(role: role, dir: .up),
                              isActive: physDir == .up || latchDir == .up)
                    Color.clear.frame(width: cell, height: cell)
                }
                HStack(spacing: m.stickGap) {
                    stickCell(label: cellLabel(role: role, dir: .left),
                              isActive: physDir == .left || latchDir == .left)
                    stickCell(label: centerLabel, isActive: pressed)
                    stickCell(label: cellLabel(role: role, dir: .right),
                              isActive: physDir == .right || latchDir == .right)
                }
                HStack(spacing: m.stickGap) {
                    Color.clear.frame(width: cell, height: cell)
                    stickCell(label: cellLabel(role: role, dir: .down),
                              isActive: physDir == .down || latchDir == .down)
                    Color.clear.frame(width: cell, height: cell)
                }
            }
        }
        .frame(width: outer, height: outer)
    }

    /// 1 セルの背景。活性時は accentColor 系でハイライト（Android の primaryContainer 相当）。
    private func stickCell(label: String, isActive: Bool) -> some View {
        let cell = m.stickCell
        return ZStack {
            if isActive {
                Circle().fill(Color.accentColor.opacity(0.85))
            }
            Text(label)
                .font(.system(size: m.stickFontSize, weight: .semibold))
                .foregroundStyle(isActive ? Color.white : Color.secondary)
                .lineLimit(1)
                .minimumScaleFactor(0.5)
        }
        .frame(width: cell, height: cell)
    }

    private func cellLabel(role: StickRole, dir: GamepadInputManager.StickDirection) -> String {
        switch role {
        case .left: return lsDirectionLabel(dir)
        case .right: return rsDirectionLabel(dir)
        }
    }

    /// LS 方向別の役割ラベル。GamepadInputManager の LS 処理ロジックと対応。
    /// カーソル系は細い ↑↓←→、特殊アクション系は太い ⇧⇩⇦⇨ で視覚的に区別する。
    private func lsDirectionLabel(_ dir: GamepadInputManager.StickDirection) -> String {
        if dir == .neutral { return "" }
        // Devanagari
        if mode == .devanagari {
            if gamepadInput.devaNonVargaActive { return "" }
            if isRTPressed { return cursorArrowLabel(dir) }
            switch dir {
            case .up: return "क"
            case .right: return "च"
            case .down: return "ट"
            case .left: return "त"
            case .neutral: return ""
            }
        }
        let im = gamepadInput.inputManager
        let isConverting = im.state == .selecting || im.state == .previewing
        // 日本語 / 変換中: 全方向が特殊アクション
        if mode == .japanese && isConverting {
            switch dir {
            case .up: return "⇧"
            case .down: return "⇩"
            case .left: return "⇦"
            case .right: return "⇨"
            case .neutral: return ""
            }
        }
        // 中国語 / 打ちかけ中: ↑↓ = 候補、←→ = ページ
        if mode.isChinese && gamepadInput.chineseComposing {
            switch dir {
            case .up: return "⇧"
            case .down: return "⇩"
            case .left: return "⇦"
            case .right: return "⇨"
            case .neutral: return ""
            }
        }
        // 日本語 / 未変換バッファあり: ↓ だけ特殊（変換）、他はカーソル
        if mode == .japanese && !im.isEmpty {
            if dir == .down { return "⇩" }
            return cursorArrowLabel(dir)
        }
        return cursorArrowLabel(dir)
    }

    private func cursorArrowLabel(_ dir: GamepadInputManager.StickDirection) -> String {
        switch dir {
        case .up: return "↑"
        case .down: return "↓"
        case .left: return "←"
        case .right: return "→"
        case .neutral: return ""
        }
    }

    /// RS 方向別の役割ラベル。代表 1 字に短縮（旧 rStickXxxLabel は複数文字を含むため
    /// 3×3 セルでは縮めて表示する）。
    private func rsDirectionLabel(_ dir: GamepadInputManager.StickDirection) -> String {
        switch mode {
        case .japanese:
            switch dir {
            case .up: return "゛"
            case .down: return "、"
            case .left: return "⌫"
            case .right: return "ー"
            case .neutral: return ""
            }
        case .english:
            switch dir {
            case .up: return "'"
            case .down: return "␣"
            case .left: return "⌫"
            case .right: return "/"
            case .neutral: return ""
            }
        case .korean:
            // 자모 모드: ↑ 평격경 cycle / → 直前 jamo 連打
            if gamepadInput.isKoreanJamoMode {
                switch dir {
                case .up: return "ㅋ"
                case .down: return "␣"
                case .left: return "⌫"
                case .right: return "↻"
                case .neutral: return ""
                }
            }
            switch dir {
            case .up: return "ㅋ"
            case .down: return "␣"
            case .left: return "⌫"
            case .right: return "ㅘ"
            case .neutral: return ""
            }
        case .devanagari:
            switch dir {
            case .up: return "ं"
            case .down: return "␣"
            case .left: return "⌫"
            case .right: return "ा"
            case .neutral: return ""
            }
        case .chinese, .zhuyin:
            switch dir {
            case .down: return "，"
            case .left: return "⌫"
            case .right: return "、"
            case .up, .neutral: return ""
            }
        }
    }

    /// スティック中央セルのラベル（クリック時の動作）。
    /// - LS / Devanagari + RT 押下: ↵ (改行)
    /// - LS / Devanagari + 非 varga モード: ✻
    /// - LS / Devanagari + 通常: 現在 latch している varga 代表子音
    /// - LS / 日本語 (変換中・未変換あり): ✓
    /// - LS / 中国語 (候補表示中): ✓
    /// - LS / その他: ↵
    /// - RS: ✕
    private func stickCenterLabel(role: StickRole) -> String {
        switch role {
        case .right: return "✕"
        case .left:
            switch mode {
            case .devanagari:
                if isRTPressed { return "↵" }
                if gamepadInput.devaNonVargaActive { return "✻" }
                let varga = resolveDevaVarga(gamepadInput.devaLsDir)
                return String(devaVargaConsonants[varga.rawValue][0])
            case .japanese:
                let im = gamepadInput.inputManager
                let isConverting = im.state == .selecting || im.state == .previewing
                return (isConverting || !im.isEmpty) ? "✓" : "↵"
            case .chinese, .zhuyin:
                return gamepadInput.chineseComposing ? "✓" : "↵"
            default:
                return "↵"
            }
        }
    }

    // MARK: - ボタンコンポーネント

    private static let buttonShadow: Color = .black.opacity(0.15)

    private func shoulderButton(char: String, name: String, pressed: Bool) -> some View {
        VStack(spacing: 1) {
            Text(char)
                .font(.system(size: m.shoulderFontSize, weight: .bold))
            Text(name)
                .font(.system(size: m.shoulderNameFontSize))
                .foregroundStyle(pressed ? .white.opacity(0.6) : .secondary)
        }
        .frame(minWidth: m.shoulderMinW, minHeight: m.shoulderMinH)
        .background(pressed ? Color.accentColor : Color(.systemGray5), in: RoundedRectangle(cornerRadius: 8))
        .foregroundStyle(pressed ? .white : .primary)
        .shadow(color: Self.buttonShadow, radius: 2, y: 1)
        .accessibilityElement(children: .combine)
        .accessibilityLabel("\(name): \(char)")
        .accessibilityValue(pressed ? "押下中" : "")
    }

    private func faceButton(label: String, pressed: Bool, dimmed: Bool = false) -> some View {
        Text(label)
            .font(.system(size: m.faceFontSize, weight: .bold))
            // ★中国語の韵母（iang・ㄧㄢ）は 4 字まであるので、収まらなければ縮める
            .lineLimit(1)
            .minimumScaleFactor(0.5)
            .padding(.horizontal, 2)
            .opacity(dimmed && !pressed ? 0.3 : 1)
            .frame(width: m.faceCell, height: m.faceCell)
            .background(pressed ? Color.accentColor : Color(.systemGray5), in: Circle())
            .foregroundStyle(pressed ? .white : .primary)
            .shadow(color: Self.buttonShadow, radius: 2, y: 1)
            .accessibilityLabel(label)
            .accessibilityValue(pressed ? "押下中" : "")
    }

    /// 英語モード: フェイスボタン位置に文字を十字配置した D-pad ボタン
    private func dpadButtonCross(chars: (left: String, up: String, right: String, down: String),
                                 center: String = "", pressed: Bool) -> some View {
        let cell = m.dpadCell
        let off = cell * 0.25
        return ZStack {
            if !center.isEmpty {
                Text(center).font(.system(size: m.dpadFontSize, weight: .bold))
            }
            if !chars.up.isEmpty {
                Text(chars.up).offset(y: -off)
            }
            if !chars.left.isEmpty {
                Text(chars.left).offset(x: -off)
            }
            if !chars.right.isEmpty {
                Text(chars.right).offset(x: off)
            }
            if !chars.down.isEmpty {
                Text(chars.down).offset(y: off)
            }
        }
        .font(.system(size: m.crossFontSize, weight: .bold))
        .frame(width: cell, height: cell)
        .background(pressed ? Color.accentColor : Color(.systemGray5).opacity(0.7), in: RoundedRectangle(cornerRadius: 8))
        .foregroundStyle(pressed ? .white : .secondary)
        .shadow(color: Self.buttonShadow, radius: 2, y: 1)
        .accessibilityElement(children: .combine)
        .accessibilityLabel([center, chars.up, chars.left, chars.right, chars.down].filter { !$0.isEmpty }.joined(separator: " "))
        .accessibilityValue(pressed ? "押下中" : "")
    }

    private func dpadButton(label: String, pressed: Bool) -> some View {
        Text(label)
            .font(.system(size: m.dpadFontSize, weight: .bold))
            .lineLimit(1)
            .minimumScaleFactor(0.5)
            .frame(width: m.dpadCell, height: m.dpadCell)
            .background(pressed ? Color.accentColor : Color(.systemGray5).opacity(0.7), in: RoundedRectangle(cornerRadius: 8))
            .foregroundStyle(pressed ? .white : .secondary)
            .shadow(color: Self.buttonShadow, radius: 2, y: 1)
            .accessibilityLabel(label)
            .accessibilityValue(pressed ? "押下中" : "")
    }
}

// MARK: - 設定シート

/// ビジュアライザ設定シート（言語サイクル設定）
private struct GamepadSettingsSheet: View {
    let gamepadInput: GamepadInputManager

    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                // 言語サイクル設定セクション
                Section {
                    ForEach(gamepadInput.availableModes, id: \.self) { mode in
                        Toggle(isOn: Binding(
                            get: { gamepadInput.enabledModes.contains(mode) },
                            set: { enabled in
                                if enabled {
                                    gamepadInput.enabledModes.append(mode)
                                } else {
                                    if gamepadInput.enabledModes.count > 1 {
                                        gamepadInput.enabledModes.removeAll { $0 == mode }
                                    }
                                }
                            }
                        )) {
                            Text(mode.settingsLabel)
                        }
                        .disabled(
                            gamepadInput.enabledModes.contains(mode) && gamepadInput.enabledModes.count <= 1
                        )
                    }
                } header: {
                    Text("Start ボタンの言語切替")
                }

                Section {
                    ForEach(gamepadInput.enabledModes, id: \.self) { mode in
                        Text(mode.settingsLabel)
                    }
                    .onMove { source, destination in
                        gamepadInput.enabledModes.move(fromOffsets: source, toOffset: destination)
                    }
                } header: {
                    Text("切替順序")
                } footer: {
                    Text("ハンドルをドラッグして切り替え順を変更できます。")
                }
                // このアプリについて
                Section {
                    VStack(alignment: .leading, spacing: 4) {
                        Text("GiME")
                            .font(.headline)
                        Text(Self.versionString)
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        Text("© 2024-2026 Masao Narumi")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                    }
                    .accessibilityElement(children: .combine)
                } header: {
                    Text("このアプリについて")
                }

                // オープンソースライセンス
                Section {
                    DisclosureGroup("AzooKeyKanaKanjiConverter") {
                        Text("MIT License — Copyright (c) 2023 Miwa / Ensan")
                            .font(.caption)
                            .foregroundStyle(.secondary)
                        DisclosureGroup("ライセンス全文") {
                            Text(Self.mitLicenseText)
                                .font(.system(size: 10, design: .monospaced))
                                .foregroundStyle(.secondary)
                        }
                        .font(.caption)
                    }
                    .font(.subheadline)
                    // 中国語（拼音・注音）の変換エンジンと辞書。★HanLP は「製品説明に HanLP のリンクと授権を載せる」のが条件
                    ForEach(Self.chineseLicenses, id: \.title) { entry in
                        DisclosureGroup(entry.title) {
                            Text(entry.subtitle)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                            Text(entry.body)
                                .font(.caption)
                                .foregroundStyle(.secondary)
                        }
                        .font(.subheadline)
                    }
                } header: {
                    Text("オープンソースライセンス")
                }
            }
            .environment(\.editMode, .constant(.active))
            .navigationTitle("設定")
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .confirmationAction) {
                    Button("完了") { dismiss() }
                }
            }
        }
        .presentationDetents([.medium, .large])
    }

    // MARK: - 定数

    private static var versionString: String {
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "—"
        let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "—"
        return "v\(version) (\(build))"
    }

    private struct LicenseEntry {
        let title: String
        let subtitle: String
        let body: String
    }

    /// Android の設定画面（`SettingsSections.kt`）と同じ 4 件
    private static let chineseLicenses: [LicenseEntry] = [
        LicenseEntry(
            title: "PinyinIME（Android Open Source Project）",
            subtitle: "Apache License 2.0 — Copyright 2009 The Android Open Source Project",
            body: "中国語のピンイン → 漢字変換エンジンと基本辞書（platform/packages/inputmethods/PinyinIME）。エンジンを自前でコンパイルし、辞書は下の資料の語彙を足して組み直しています。"
        ),
        LicenseEntry(
            title: "HanLP",
            subtitle: "Apache License 2.0 — https://github.com/hankcs/HanLP",
            body: "中国語辞書の語彙と頻度（CoreNatureDictionary）と、語の読み（pinyin.txt）。"
        ),
        LicenseEntry(
            title: "小麥注音（McBopomofo）",
            subtitle: "MIT License — Copyright (c) 2011-2026 Mengjuei Hsieh et al.",
            body: "注音（繁體）の辞書の語彙・読み・頻度（openvanilla/McBopomofo の Source/Data）。PinyinIME 用に組み直しています。"
        ),
        LicenseEntry(
            title: "pinyin-data / phrase-pinyin-data",
            subtitle: "MIT License — Copyright (c) 2016 / 2017 mozillazg",
            body: "中国語辞書の字と語の読み（mozillazg/pinyin-data・mozillazg/phrase-pinyin-data の pinyin.txt）。"
        ),
    ]

    private static let mitLicenseText = """
        MIT License

        Copyright (c) 2023 Miwa / Ensan

        Permission is hereby granted, free of charge, to any person obtaining a copy \
        of this software and associated documentation files (the "Software"), to deal \
        in the Software without restriction, including without limitation the rights \
        to use, copy, modify, merge, publish, distribute, sublicense, and/or sell \
        copies of the Software, and to permit persons to whom the Software is \
        furnished to do so, subject to the following conditions:

        The above copyright notice and this permission notice shall be included in all \
        copies or substantial portions of the Software.

        THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR \
        IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY, \
        FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE \
        AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER \
        LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, \
        OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE \
        SOFTWARE.
        """
}
