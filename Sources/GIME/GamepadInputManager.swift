import GameController
import Observation
import KeyLogicKit

/// ゲームパッドのボタン・スティック状態のスナップショット（Sendable）
/// GCExtendedGamepad は non-Sendable なので、コールバック内で値を詰め替えてから MainActor に渡す
struct GamepadSnapshot: Sendable {
    var dpadUp = false
    var dpadDown = false
    var dpadLeft = false
    var dpadRight = false
    var buttonA = false
    var buttonB = false
    var buttonX = false
    var buttonY = false
    var lb = false
    var rb = false
    var ltValue: Float = 0
    var rtValue: Float = 0
    var start = false
    var back = false
    var lsClick = false
    var rsClick = false
    var rightStickX: Float = 0
    var rightStickY: Float = 0
    var leftStickX: Float = 0
    var leftStickY: Float = 0

    init() {}

    init(_ gp: GCExtendedGamepad) {
        // D-pad 同士は排他的に扱う（対角入力時は軸値が大きい方向を採用）。
        // isPressed を OR するとアナログ十字キーや finger-slide 時に
        // 隣接方向が同時に true となり、resolveConsonantRow の優先順位で
        // 意図しない row（例: LB+↓ で → が混入 → ら行「る」）が選ばれる。
        let dpX = gp.dpad.xAxis.value
        let dpY = gp.dpad.yAxis.value
        let dpAbsX = abs(dpX)
        let dpAbsY = abs(dpY)
        let dpDominant = max(dpAbsX, dpAbsY) > 0.5
        dpadUp    = dpDominant && dpAbsY >= dpAbsX && dpY > 0
        dpadDown  = dpDominant && dpAbsY >= dpAbsX && dpY < 0
        dpadLeft  = dpDominant && dpAbsX > dpAbsY && dpX < 0
        dpadRight = dpDominant && dpAbsX > dpAbsY && dpX > 0
        buttonA = gp.buttonA.isPressed
        buttonB = gp.buttonB.isPressed
        buttonX = gp.buttonX.isPressed
        buttonY = gp.buttonY.isPressed
        lb = gp.leftShoulder.isPressed
        rb = gp.rightShoulder.isPressed
        ltValue = gp.leftTrigger.value
        rtValue = gp.rightTrigger.value
        start = gp.buttonMenu.isPressed
        back = gp.buttonOptions?.isPressed ?? false
        lsClick = gp.leftThumbstickButton?.isPressed ?? false
        rsClick = gp.rightThumbstickButton?.isPressed ?? false
        rightStickX = gp.rightThumbstick.xAxis.value
        rightStickY = gp.rightThumbstick.yAxis.value
        leftStickX = gp.leftThumbstick.xAxis.value
        leftStickY = gp.leftThumbstick.yAxis.value
    }
}

/// ゲームパッド入力を管理し、GamepadResolver → InputManager パイプラインを駆動する
@MainActor
@Observable
final class GamepadInputManager {
    // MARK: - Public State

    private(set) var gamepadName: String?
    var isConnected: Bool { gamepadName != nil }
    private(set) var activeRow: Int = 0
    private(set) var activeVowel: VowelButton?
    private(set) var previewChar: String?
    private(set) var activeLayer: ActiveLayer = .base
    private(set) var pressedButtons: Set<String> = []
    private(set) var leftStickDirection: StickDirection = .neutral
    private(set) var rightStickDirection: StickDirection = .neutral
    private(set) var currentMode: GamepadInputMode = .japanese

    /// Start ボタンでサイクルする言語の順序（配列の順序で切り替わる）。★中国語は既定ではオフ
    var enabledModes: [GamepadInputMode] = GamepadInputMode.defaultEnabled

    /// この端末で使えるモード（★中国語は辞書が入っているビルドだけ）
    let availableModes: [GamepadInputMode] = GamepadInputMode.allCases.filter { mode in
        switch mode {
        case .chinese: return PinyinNative.isAvailable(.simplified)
        case .zhuyin: return PinyinNative.isAvailable(.zhuyin)
        default: return true
        }
    }

    // MARK: - 中国語（拼音・注音）の打ちかけ（`ChineseComposer` の写し。SwiftUI が見張るのはこちら）

    /// 打ちかけがあるか（入力欄に打ちかけの字が出ている）
    private(set) var chineseComposing = false
    /// 韵母待ちか（ビジュアライザは韵母表を出す）
    private(set) var chineseExpectingFinal = false
    /// 注音: 声調待ちか（ビジュアライザは声調の表を出す）
    private(set) var chineseExpectingTone = false
    /// 打ちかけの声母（韵母と組めるかを薄く見せるのに使う）
    private(set) var chinesePendingInitial: String?
    /// 注音: 声調を待っている音節（PinyinIME の綴り）
    private(set) var chinesePendingSyllable: String?
    private(set) var chineseVisibleCandidates: [String] = []
    private(set) var chineseSelectedInWindow = 0
    private(set) var chinesePageCount = 0
    private(set) var chinesePageIndex = 0
    /// 候補の札を置く位置 = カーソルから何字（UTF-16）戻った所か（部分確定していない所の頭）
    private(set) var chineseAnchorBack = 0

    enum ActiveLayer { case base, lb }

    enum StickDirection {
        case neutral, up, down, left, right
    }

    /// デバッグログ出力コールバック
    var debugLog: ((String) -> Void)?

    /// カーソル移動コールバック（idle 時の左スティック左右）
    /// - Parameter offset: 移動量（負=左、正=右）
    var onCursorMove: ((_ offset: Int) -> Void)?

    /// カーソル上下移動コールバック（左スティック上下）
    /// - Parameter direction: 負=上、正=下
    var onCursorMoveVertical: ((_ direction: Int) -> Void)?

    /// 削除コールバック（idle 時の右スティック←）
    var onDeleteBackward: (() -> Void)?

    /// 直接テキスト挿入コールバック（英語モード用、IME バイパス）
    /// - Parameters:
    ///   - text: 挿入する文字列
    ///   - replaceCount: 置換する直前の文字数（0 = 追加）
    var onDirectInsert: ((_ text: String, _ replaceCount: Int) -> Void)?

    /// Start+Back 同時押しコールバック（テキスト全文を共有）
    var onShareText: (() -> Void)?

    /// idle 時の LS 押下（`.confirmOrNewline` → 改行分岐）を横取りするコールバック。
    /// `true` を返すと標準の改行挿入をスキップする。
    /// （VRChat OSC 撤去に伴い現在は未使用。idle LS を外部で横取りする拡張点として残す。）
    var onIdleConfirm: (() -> Bool)?

    // MARK: - Dependencies

    let inputManager: InputManager

    // MARK: - Private State

    private let chordWindow: TimeInterval = 0.300
    private let doubleTapWindow: TimeInterval = 0.400
    private let stickThreshold: Float = 0.5
    // LS クリックの debounce。DualSense 等の機械式スティックボタンは
    // Bluetooth 経由でチャタリングが起きやすく、単押しが 2 回の落ちエッジとして
    // 観測されることがある。この時間内の 2 回目以降の立ち下がりは無視する。
    // 当初 0.120 で導入したが実機で 2 度押し化が頻発するため 0.250 に拡張。
    // 意図的な double-tap には LS を使っていないので副作用なし。
    private let lsDebounceInterval: TimeInterval = 0.250

    private var eagerChar: String?
    private var eagerCharLen: Int = 0
    private var eagerTime: TimeInterval = 0
    private var prevRow: Int = 0
    private var prevVowel: VowelButton?
    private var prevConsonantCount: Int = 0

    private var rtDuringLT = false
    private var rtUsed = false
    private var prevLT = false
    private var prevRT = false

    // R🕹↓ 多段タップ（全言語共通）
    private var rStickDownLastTime: TimeInterval = 0
    /// RT 単押しの巡回（ん → を → んを → ん）。
    ///
    /// ★**仕様は `docs/gamepad-mapping.md` に前からあった**（「RT 連打」の行）。
    ///   実装だけが追いついていなかった —— 日本語の「ん」は連続せず、「んを」はあるが
    ///   「をん」は無い、という言語側の事実に対応した巡回。
    /// 前の出力を**差し替える**形なので、RS↓ の句読点サイクルと同じ多段タップ窓で
    /// 「続けて押したか」を判定する。★別入力（かな・拗音・濁点・スティック等）が
    /// 入ったら巡回は切れる —— 窓だけだと直前に打った別の字を差し替えてしまう。
    ///   切るのは `executeAction()` の入口 1 点（+ 句読点の onDirectInsert 直呼び）。
    private let rtCycleChars = ["ん", "を", "んを"]
    private var rtCycleIndex: Int = 0
    private var rtCycleLastTime: TimeInterval = 0
    private var rStickDownTapCount: Int = 0

    private var prevRStickUp = false
    private var prevRStickDown = false
    private var prevRStickLeft = false
    private var prevRStickRight = false

    private var prevLStickUp = false
    private var prevLStickDown = false
    private var prevLStickLeft = false
    private var prevLStickRight = false


    private var prevRB = false
    private var prevLB = false
    private var prevDpadUp = false
    private var prevDpadDown = false
    private var prevDpadLeft = false
    private var prevDpadRight = false
    private var prevBack = false
    private var startBackComboFired = false
    private var prevLS = false
    private var prevRS = false
    private var prevStart = false

    // LS 立ち下がりエッジの最終発火時刻（チャタリング除去用）
    private var lastLsEdgeTime: TimeInterval = 0

    // 英語モード状態（ビジュアライザから参照可能）
    private(set) var englishShiftNext = false
    private(set) var englishCapsLock = false
    private(set) var englishSmartCaps = false
    private var englishLTHolding = false
    private var ltPressTime: TimeInterval = 0
    private let longPressThreshold: TimeInterval = 0.500

    // 韓国語モード状態
    private var koreanComposer = KoreanComposer()
    private var allReleasedSinceSyllable = true  // 音節入力後に全ボタンリリース済みか
    private var patchimRollbackCoda: Int?  // 받침適用前のcoda値（巻き戻し用）
    private var patchimRollbackActive = false  // 巻き戻し可能な받침が適用中か

    // 韓国語 자모 모드（子音・母音単体入力）
    /// 持続モード: LT 長押しでトグル。明示的に exit するまで維持される。
    private(set) var koreanJamoLock: Bool = false
    /// 一時モード: LT 2連続短押しで ON。空白/句読点/削除/カーソル/LS/モード切替で自動 OFF。
    private(set) var koreanSmartJamo: Bool = false
    /// 자모 모드中か（Lock or Smart）
    var isKoreanJamoMode: Bool { koreanJamoLock || koreanSmartJamo }

    // 韓国語 LT 長押し・2連続タップ検出（英語モードと対称構造）
    private var koreanLTHolding = false
    private var koreanLTPressTime: TimeInterval = 0
    private var lastKoreanLTReleaseTime: TimeInterval = 0
    /// LT 押下時点で ㅇ받침 条件を満たしていたか。LT 保持中に他ボタンが絡んだら破棄
    private var koreanLTShortTapEligible = false

    // 자모 모드内部: 直前 emit した jamo の追跡
    /// 直前 emit した jamo 文字（右スティック → の連打用 + ↑ のサイクル用）
    private var lastJamoText: String?
    /// 直前 emit が子音ならその onset index、母音なら nil
    private var lastJamoOnsetIndex: Int?
    /// 子音 chord の eager output + chord window refine 用
    private var jamoEagerText: String?
    private var jamoEagerLen: Int = 0
    private var jamoEagerTime: TimeInterval = 0
    /// LB 単独押下中フラグ。LB を「修飾子」として扱うため、LB press edge では
    /// 即時 emit せず、このフラグを立てて D-pad 方向入力を待つ。
    /// - D-pad 方向エッジが来たら: フラグ解除、D-pad 側で row(LB 込み) を emit
    /// - LB release edge で立ったままなら: そこで ㅁ (row 5) を emit
    private var jamoLbOnlyPending: Bool = false

    // Devanagari モード状態
    private var devanagariComposer = DevanagariComposer()
    /// 非 varga サブレイヤーの層。L3 (LS クリック) で巡回し、1 子音 emit で off に戻る。
    ///
    ///     off ──L3──▶ semivowel (य र ल व) ──L3──▶ sibilant (श ष स ह) ──L3──▶ off
    ///
    /// ★**時間窓を持たない**。「素早く 2 回」ではなく「2 回押せば sibilant」であり、
    ///   打鍵の速さに依存しない。同じ理由でプラットフォーム間にずれる定数も生まない。
    /// ★LT はこの層に関与しない。LT の意味は「土着でない音」で揃えてある
    ///   （LT+RB = nukta / LT+RS↑ = candra / LT+A = ऋ / LT+RT = visarga）。
    ///   श ष स ह は日常語の芯なので、そこに混ぜない。
    enum DevaNonVargaLayer {
        case off
        case semivowel
        case sibilant
    }
    private(set) var devaNonVargaLayer: DevaNonVargaLayer = .off

    /// 非 varga サブレイヤー中か。層の区別が要らない箇所（LS の抑止・可視化）向け。
    var devaNonVargaActive: Bool { devaNonVargaLayer != .off }
    /// LS の latched 方向（varga 選択）。LS と D-pad は物理的に左親指で同時操作
    /// できないため、LS 方向はラッチで保持する。前置シフト方式:
    ///  - LS を方向 X に倒す (first push) → latch = X
    ///  - LS を離す（中立）→ latch は保持（次の左手側入力まで）
    ///  - 同じ方向 X を再度倒す → toggle off (latch = neutral)
    ///  - 別方向 Y に倒す → latch = Y
    ///  - 左手側出力（D-pad 子音 / LB 鼻音）発火 → latch = neutral（自動消費）
    /// これにより、毎回 `LS方向flick → D-pad押下` の同じリズムになり、
    /// 「今どの段にラッチ中か」をユーザーが意識せずブラインドで打鍵できる。
    /// 同段子音を連続で打つ場合は LS を flick し直す必要がある。
    private(set) var devaLsDir: DevaLsDirection = .neutral

    /// 現在の Devanagari composing buffer（ビジュアライザで参照）
    var devanagariComposingBuffer: String { devanagariComposer.currentBuffer }

    // Devanagari 内部状態
    /// D-pad 前回方向（devanagari の stop 変化検知用）
    private var prevDevaDpadDir: DevaDpadDir = .none
    /// 前回のフェイスボタン（母音エッジ検出）
    private var prevDevaFace: VowelButton?
    /// LS の前回物理方向（edge 検出用）
    private var prevDevaRawLsDir: DevaLsDirection = .neutral
    /// RT 押下中にカーソル移動を発火したか（release 時に halant を抑止するフラグ）
    private var devaRtUsedForCursor: Bool = false

    // 中国語の内部状態。★エンジンと辞書は最初に中国語のモードで打ったときに開く（起動を遅くしない）
    private let pinyin = PinyinNative()
    @ObservationIgnored private var simplifiedComposerStore: ChineseComposer?
    @ObservationIgnored private var zhuyinComposerStore: ChineseComposer?
    /// 入力欄に出している打ちかけの字数（UTF-16。次の差し替えで消す数）
    @ObservationIgnored private var chineseComposingLen = 0
    @ObservationIgnored private var chineseStrikeTime: TimeInterval = 0

    // MARK: - Init

    init(inputManager: InputManager) {
        self.inputManager = inputManager
        setupControllerObservation()
    }

    // MARK: - GCController 接続監視

    private nonisolated func setupControllerObservation() {
        NotificationCenter.default.addObserver(
            forName: .GCControllerDidConnect,
            object: nil, queue: .main
        ) { [weak self] notification in
            guard let controller = notification.object as? GCController else { return }
            self?.attachGamepad(controller)
        }
        NotificationCenter.default.addObserver(
            forName: .GCControllerDidDisconnect,
            object: nil, queue: .main
        ) { [weak self] _ in
            Task { @MainActor [weak self] in
                self?.gamepadName = nil
                self?.pressedButtons = []
            }
        }
        if let controller = GCController.controllers().first {
            attachGamepad(controller)
        }
    }

    private nonisolated func attachGamepad(_ controller: GCController) {
        let name = controller.vendorName ?? controller.productCategory
        Task { @MainActor [weak self] in self?.gamepadName = name }

        controller.extendedGamepad?.valueChangedHandler = { [weak self] gp, _ in
            let snapshot = GamepadSnapshot(gp)
            Task { @MainActor [weak self] in self?.handleSnapshot(snapshot) }
        }
    }

    // MARK: - メイン入力処理

    private func handleSnapshot(_ gp: GamepadSnapshot) {
        let now = ProcessInfo.processInfo.systemUptime

        let consonant = ConsonantState(
            dpadUp: gp.dpadUp,
            dpadDown: gp.dpadDown,
            dpadLeft: gp.dpadLeft,
            dpadRight: gp.dpadRight,
            lb: gp.lb
        )
        let vowel = resolveVowel(gp)
        let vowelNow = vowel != nil
        let ltNow = gp.ltValue > stickThreshold
        let rtNow = gp.rtValue > stickThreshold
        let lbNow = gp.lb

        let row = resolveConsonantRow(consonant)

        // 右スティック方向の解決（入力処理と UI 状態更新の両方で使用）
        let rsX = gp.rightStickX
        let rsY = gp.rightStickY
        let rsAbsX = abs(rsX)
        let rsAbsY = abs(rsY)
        let rsDominant = max(rsAbsX, rsAbsY) > stickThreshold
        let rStickRight = rsDominant && rsAbsX > rsAbsY && rsX > 0
        let rStickLeft  = rsDominant && rsAbsX > rsAbsY && rsX < 0
        let rStickUp    = rsDominant && rsAbsY >= rsAbsX && rsY > 0
        let rStickDown  = rsDominant && rsAbsY >= rsAbsX && rsY < 0

        // --- UI 状態更新（値が変わったときだけ代入し、@Observable の不要な通知を避ける） ---
        if activeRow != row { activeRow = row }
        if activeVowel != vowel { activeVowel = vowel }
        let layer: ActiveLayer = lbNow ? .lb : .base
        if activeLayer != layer { activeLayer = layer }
        updatePressedButtons(gp, rStickUp: rStickUp, rStickDown: rStickDown,
                             rStickLeft: rStickLeft, rStickRight: rStickRight)

        // プレビュー文字（モード別テーブル）
        let v = vowel?.rawValue ?? 0
        let newPreview: String?
        switch currentMode {
        case .japanese:
            newPreview = vowelNow ? kanaTable[row][v] : nil
        case .english:
            if vowelNow {
                let char = englishTable[row][v]
                if char.isEmpty { newPreview = nil }
                else if englishCapsLock || englishSmartCaps || englishShiftNext { newPreview = char.uppercased() }
                else { newPreview = char }
            } else {
                newPreview = nil
            }
        case .korean:
            if vowelNow {
                let onsetIdx = koreanOnsetForRow[row]
                let nucleusIdx = rtNow ? koreanNucleusShifted[v] : koreanNucleusBase[v]
                let code = 0xAC00 + (onsetIdx * 21 + nucleusIdx) * 28
                newPreview = String(Character(UnicodeScalar(code)!))
            } else if ltNow {
                newPreview = "ㅇ"
            } else if lbNow || gp.dpadUp || gp.dpadDown || gp.dpadLeft || gp.dpadRight {
                newPreview = koreanRowNames[row]
            } else {
                newPreview = nil
            }
        case .devanagari:
            // Devanagari は独自レイヤーのため既存の activeRow/vowel 経由のプレビューは出さない。
            // ビジュアライザ側で devaLsDir / devaNonVargaActive を見て描画する。
            newPreview = nil
        case .chinese, .zhuyin:
            newPreview = nil
        }
        if previewChar != newPreview { previewChar = newPreview }

        // === 左スティック方向の解決（テキスト操作モードと通常モードの両方で使用） ===
        let lsX = gp.leftStickX
        let lsY = gp.leftStickY
        let lAbsX = abs(lsX)
        let lAbsY = abs(lsY)
        let lMaxAxis = max(lAbsX, lAbsY)
        let lDominant: String? = lMaxAxis > stickThreshold ? (lAbsX > lAbsY ? "x" : "y") : nil

        let lStickRight = lDominant == "x" && lsX > 0
        let lStickLeft = lDominant == "x" && lsX < 0
        let lStickUp = lDominant == "y" && lsY > 0
        let lStickDown = lDominant == "y" && lsY < 0

        // 左スティック方向の UI 状態更新
        let lDir: StickDirection = {
            if lStickUp { return .up }
            if lStickDown { return .down }
            if lStickLeft { return .left }
            if lStickRight { return .right }
            return .neutral
        }()
        if leftStickDirection != lDir { leftStickDirection = lDir }

        // 右スティック方向の UI 状態更新（既に rStickUp 等は計算済み）
        let rDir: StickDirection = {
            if rStickUp { return .up }
            if rStickDown { return .down }
            if rStickLeft { return .left }
            if rStickRight { return .right }
            return .neutral
        }()
        if rightStickDirection != rDir { rightStickDirection = rDir }

        // === モード別の文字入力・トリガー処理 ===
        switch currentMode {
        case .japanese:
            handleJapaneseInput(gp, row: row, vowel: vowel, ltNow: ltNow, rtNow: rtNow, now: now)
        case .english:
            handleEnglishInput(gp, row: row, vowel: vowel, ltNow: ltNow, rtNow: rtNow, now: now)
        case .korean:
            handleKoreanInput(gp, row: row, vowel: vowel, ltNow: ltNow, rtNow: rtNow, now: now)
        case .devanagari:
            handleDevanagariInput(
                gp: gp, ltNow: ltNow, rtNow: rtNow,
                rStickUp: rStickUp, rStickDown: rStickDown,
                rStickLeft: rStickLeft, rStickRight: rStickRight,
                lStickUp: lStickUp, lStickDown: lStickDown,
                lStickLeft: lStickLeft, lStickRight: lStickRight,
                now: now
            )
        case .chinese, .zhuyin:
            handleChineseInput(gp, row: row, vowel: vowel, rtNow: rtNow, rStickRight: rStickRight, now: now)
        }

        // === 右スティック（共通: ← バックスペース） ===
        if rStickLeft && !prevRStickLeft {
            if currentMode == .devanagari {
                // Devanagari: composer の buffer を 1 文字 backspace し
                // 表示も 1 文字削除。composer 側が state を再計算する。
                if let out = devanagariComposer.backspace() {
                    emitInsert(out.text, out.replaceCount)
                } else {
                    emitDelete()
                }
            } else if currentMode.isChinese {
                // 中国語: 打ちかけがあれば最後の操作を 1 つ戻す（部分確定・声調・韵母・声母のどれでも）
                if chineseComposer?.backspace() == true { chineseUpdateComposing() } else { emitDelete() }
            } else {
                executeAction(.deleteBack)
            }
        }

        switch currentMode {
        case .japanese:
            if rStickUp && !prevRStickUp { executeAction(.toggleDakuten) }
            if rStickRight && !prevRStickRight { executeAction(.longVowel) }
        case .english:
            if rStickUp && !prevRStickUp { emitInsert("'", 0) }
            if rStickRight && !prevRStickRight {
                emitInsert("/", 0)
                englishSmartCaps = false
            }
        case .korean:
            if isKoreanJamoMode {
                // 자모 모드: ↑ = 直前子音を 평→격→경 サイクル, → = 直前 jamo の連打
                if rStickUp && !prevRStickUp { handleJamoOnsetCycle() }
                if rStickRight && !prevRStickRight { handleJamoRepeat() }
            } else {
                // ↑ 子音サイクル（平音→激音→濃音）
                if rStickUp && !prevRStickUp { handleKoreanOnsetCycle() }
                // → 複合母音（ㅏ/ㅓ付加: ㅗ→ㅘ, ㅜ→ㅝ）
                if rStickRight && !prevRStickRight { handleKoreanVowelAddAEo() }
            }
        case .devanagari:
            // Devanagari の RS ↑ (anusvara) / RS → (long shift) は handleDevanagariInput() 内で処理
            break
        case .chinese, .zhuyin:
            // RS → (、) は handleChineseInput() 内で処理。RS ↑ は使わない
            break
        }

        // R🕹↓ 句読点・空白（全言語共通の多段タップ）
        if rStickDown && !prevRStickDown {
            // ★ここは onDirectInsert 直呼びで executeAction を通らないので個別に切る。
            rtCycleLastTime = 0
            // 言語別の前処理
            if currentMode == .korean {
                commitKoreanComposer()
                releaseKoreanSmartJamo()
            }
            if currentMode == .english { englishSmartCaps = false }

            // 多段タップ判定
            if (now - rStickDownLastTime) < doubleTapWindow {
                rStickDownTapCount += 1
            } else {
                rStickDownTapCount = 0
            }
            rStickDownLastTime = now

            // 言語別の句読点サイクル
            switch currentMode {
            case .japanese:
                // 読点(、) → 句点(。) → 空白
                switch rStickDownTapCount {
                case 0:
                    if !inputManager.isEmpty { _ = inputManager.confirmAll() }
                    onDirectInsert?("、", 0)
                case 1: onDirectInsert?("。", 1)
                default:
                    // ★全角空白（Higgins に合わせた。日本語の文中に置くのは全角）
                    onDirectInsert?("\u{3000}", 1)
                    rStickDownTapCount = 0
                    rStickDownLastTime = 0
                }
            case .english:
                // 空白 → ピリオド(.) → カンマ(,)
                switch rStickDownTapCount {
                case 0: onDirectInsert?(" ", 0)
                case 1: onDirectInsert?(".", 1)
                default:
                    onDirectInsert?(",", 1)
                    rStickDownTapCount = 0
                    rStickDownLastTime = 0
                }
            case .korean:
                // 空白 → . → ? → , → 『 → 』（Higgins に合わせた）
                switch rStickDownTapCount {
                case 0: onDirectInsert?(" ", 0)
                case 1: onDirectInsert?(".", 1)
                case 2: onDirectInsert?("?", 1)
                case 3: onDirectInsert?(",", 1)
                case 4: onDirectInsert?("『", 1)
                default:
                    onDirectInsert?("』", 1)
                    rStickDownTapCount = 0
                    rStickDownLastTime = 0
                }
            case .devanagari:
                // ␣ → । (danda) → ॥ (double danda)
                switch rStickDownTapCount {
                case 0:
                    // cluster を確定してから空白
                    devanagariComposer.commit()
                    onDirectInsert?(" ", 0)
                case 1: onDirectInsert?("।", 1)
                case 2: onDirectInsert?(",", 1)
                default:
                    onDirectInsert?("॥", 1)
                    rStickDownTapCount = 0
                    rStickDownLastTime = 0
                }
            case .chinese, .zhuyin:
                // 句読点は文の区切りなので、打ちかけを文全体で確定してから出す。
                // ★確定は emitInsert を通るので巡回が切れる（punctBreak）—— 時刻が 0 に戻ると
                //   次の ↓ が 1 段目からやり直しになる。確定のあとで時刻を戻す（Android で踏んだ穴）
                if rStickDownTapCount == 0 && chineseComposing {
                    chineseCommitAll()
                    rStickDownTapCount = 0
                    rStickDownLastTime = now
                }
                // ， → 。 → ？ → ！（全角。中国語の文中に置くのは全角）
                switch rStickDownTapCount {
                case 0: onDirectInsert?("，", 0)
                case 1: onDirectInsert?("。", 1)
                case 2: onDirectInsert?("？", 1)
                default:
                    onDirectInsert?("！", 1)
                    rStickDownTapCount = 0
                    rStickDownLastTime = 0
                }
            }
        }

        // === 左スティック（方向の解決は上で実施済み） ===
        // Devanagari モードでは LS 方向は varga 選択（latch）またはカーソル移動（RT+LS）に
        // 使うので、この共通経路は一切通さない。handleDevanagariInput() が処理済み。
        if currentMode == .devanagari {
            // no-op
        } else if currentMode.isChinese && chineseComposing {
            // 中国語の打ちかけ中: 上下で候補、左右でページ（カーソルは動かさない）
            if let c = chineseComposer {
                var moved = false
                if lStickDown && !prevLStickDown { c.moveSelection(1); moved = true }
                if lStickUp && !prevLStickUp { c.moveSelection(-1); moved = true }
                if lStickLeft && !prevLStickLeft { c.movePage(-1); moved = true }
                if lStickRight && !prevLStickRight { c.movePage(1); moved = true }
                if moved { syncChineseState() }
            }
        } else if currentMode == .english || currentMode == .korean || currentMode.isChinese {
            // 英語/韓国語: 常にカーソル移動（上下左右）
            let lstickEdge = (lStickRight && !prevLStickRight) ||
                (lStickLeft && !prevLStickLeft) ||
                (lStickUp && !prevLStickUp) ||
                (lStickDown && !prevLStickDown)
            if currentMode == .korean && lstickEdge {
                // カーソル移動の前に韓国語の合成状態を確定 + Smart Jamo 解除
                commitKoreanComposer()
                releaseKoreanSmartJamo()
            }
            if lStickRight && !prevLStickRight { emitCursor(1) }
            if lStickLeft && !prevLStickLeft { emitCursor(-1) }
            if lStickUp && !prevLStickUp { emitCursorVertical(-1) }
            if lStickDown && !prevLStickDown { emitCursorVertical(1) }
        } else if inputManager.isEmpty {
            // 日本語 idle: 上下左右カーソル移動
            if lStickRight && !prevLStickRight { executeAction(.cursorRight) }
            if lStickLeft && !prevLStickLeft { executeAction(.cursorLeft) }
            if lStickUp && !prevLStickUp { emitCursorVertical(-1) }
            if lStickDown && !prevLStickDown { emitCursorVertical(1) }
        } else {
            if lStickDown && !prevLStickDown { executeAction(.convert) }
            if lStickUp && !prevLStickUp { executeAction(.prevCandidate) }
            if lStickRight && !prevLStickRight { executeAction(.expandSegment) }
            if lStickLeft && !prevLStickLeft { executeAction(.shrinkSegment) }
        }

        // --- 前フレーム状態更新（共通: スティック・D-pad） ---
        prevRStickUp = rStickUp
        prevRStickDown = rStickDown
        prevRStickLeft = rStickLeft
        prevRStickRight = rStickRight
        prevLStickUp = lStickUp
        prevLStickDown = lStickDown
        prevLStickLeft = lStickLeft
        prevLStickRight = lStickRight

        // === Back=スペース, LS=確定/改行, RS=キャンセル ===
        if prevBack && !gp.back && !startBackComboFired {
            // 全モード共通: スペース挿入（日本語は IME 経由、それ以外は onDirectInsert）
            if currentMode == .japanese {
                executeAction(.space)
            } else {
                if currentMode == .korean {
                    commitKoreanComposer()
                    releaseKoreanSmartJamo()
                }
                if currentMode.isChinese { chineseCommitAll() }
                emitInsert(" ", 0)
            }
        }
        // DualSense 等のチャタリング対策として lsDebounceInterval 以内の
        // 再落ちエッジは無視する（Android 版と同じ方針）。
        if prevLS && !gp.lsClick && now >= lastLsEdgeTime + lsDebounceInterval {
            lastLsEdgeTime = now
            if currentMode == .devanagari {
                if gp.rtValue > stickThreshold {
                    // RT 押下中の LS click = 改行。
                    // RT+LS 方向はカーソル移動、RT+LS click はその拡張で改行を割当。
                    // RT 解放時の halant 発火は `devaRtUsedForCursor` で抑止。
                    executeAction(.confirmOrNewline)
                    devaRtUsedForCursor = true
                } else {
                    // 非 varga サブレイヤーをトグル。
                    // 注意: composer は commit しない。cluster 途中で子音クラスを
                    // 切替える必要がある（例: स्त्य = sibilant → varga → semivowel）
                    // ので、halant 自動挿入を効かせるには state 保持が必須。
                    switch devaNonVargaLayer {
                    case .off: devaNonVargaLayer = .semivowel
                    case .semivowel: devaNonVargaLayer = .sibilant
                    case .sibilant: devaNonVargaLayer = .off
                    }
                    // L3 click は LS 状態のリセットを兼ねる: トグル前後で latch が
                    // 温存されると「押し込み中に傾けた方向が次の click まで残る」
                    // 「傾けた状態で 2 回 click すると latch だけ残る」等が起きて
                    // 直感に反するため、毎 click で NEUTRAL に戻す。
                    // prevDevaRawLsDir は触らない（押し込み中に LS を傾けっぱなしの
                    // 場合、リセット直後に同方向で再 latch されてしまうため）。
                    devaLsDir = .neutral
                }
            } else if currentMode.isChinese && chineseComposing {
                // 選んでいる候補で確定。文全体が決まったら入力欄へ、途中までなら残りを続ける
                if let text = chineseComposer?.commitSelected() {
                    chineseFinish(text)
                } else {
                    chineseUpdateComposing()
                }
            } else {
                executeAction(.confirmOrNewline)
            }
        }
        if prevRS && !gp.rsClick {
            if currentMode.isChinese && chineseComposing {
                // 打ちかけ（ピンイン・注音・部分確定した字とも）を全部捨てる
                chineseComposer?.cancel()
                chineseFinish("")
            } else {
                executeAction(.cancel)
            }
        }

        // === Start+Back 同時押し=テキスト共有, Start 単体=モード切替 ===
        let startBackCombo = gp.start && gp.back
        if startBackCombo && !startBackComboFired {
            startBackComboFired = true
            onShareText?()
        }
        if !gp.start && !gp.back {
            startBackComboFired = false
        }

        if prevStart && !gp.start && !startBackComboFired {
            if !inputManager.isEmpty {
                _ = inputManager.confirmAll()
            }
            // 中国語の打ちかけは文全体（候補 0）で確定する。★ピンイン・注音のまま残さない
            if currentMode.isChinese { chineseCommitAll() }
            currentMode = currentMode.next(enabledModes: enabledModes)
            eagerChar = nil
            englishShiftNext = false
            englishCapsLock = false
            englishSmartCaps = false
            rStickDownTapCount = 0
            rStickDownLastTime = 0
            rtCycleIndex = 0
            rtCycleLastTime = 0
            commitKoreanComposer()
            // モード切替で 자모 모드も全リセット（Lock も解除）
            koreanJamoLock = false
            koreanSmartJamo = false
            resetJamoState()
            koreanLTHolding = false
            koreanLTShortTapEligible = false
            // Devanagari もリセット
            devanagariComposer.commit()
            devaNonVargaLayer = .off
            devaLsDir = .neutral
            prevDevaDpadDir = .none
            prevDevaFace = nil
            prevDevaRawLsDir = .neutral
            devaRtUsedForCursor = false
        }

        // --- 前フレーム状態更新 ---
        prevRow = row
        prevVowel = vowelNow ? vowel : nil
        prevLT = ltNow
        prevRT = rtNow
        prevRB = gp.rb
        prevLB = gp.lb
        prevDpadUp = gp.dpadUp
        prevDpadDown = gp.dpadDown
        prevDpadLeft = gp.dpadLeft
        prevDpadRight = gp.dpadRight
        prevBack = gp.back
        prevLS = gp.lsClick
        prevRS = gp.rsClick
        prevStart = gp.start
    }

    // MARK: - 日本語入力

    private func handleJapaneseInput(_ gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
                                     ltNow: Bool, rtNow: Bool, now: TimeInterval) {
        let vowelNow = vowel != nil
        let v = vowel?.rawValue ?? 0
        let consonantCount = [gp.dpadUp, gp.dpadDown, gp.dpadLeft, gp.dpadRight, gp.lb]
            .filter { $0 }.count

        if vowelNow {
            let char = kanaTable[row][v]
            let rowChanged = row != prevRow
            let vowelChanged = vowel != prevVowel

            if prevVowel == nil {
                // confirmAllAsPrefix で同期的に挿入するため、常に eagerChar を設定
                executeAction(.kana(char))
                eagerChar = char
                eagerCharLen = 1
                eagerTime = now
            } else if rowChanged || vowelChanged {
                let consonantReleased = rowChanged && consonantCount < prevConsonantCount
                if !consonantReleased {
                    if eagerChar != nil && (now - eagerTime) < chordWindow {
                        executeAction(.kana(char, replaceCount: eagerCharLen))
                    } else {
                        executeAction(.kana(char))
                    }
                    eagerChar = char
                    eagerCharLen = 1
                    eagerTime = now
                }
            }
        }
        if prevVowel != nil && !vowelNow {
            eagerChar = nil
        }
        prevConsonantCount = consonantCount

        // LT: 拗音後置シフト / LT+RT=っ
        if ltNow && !prevLT { rtDuringLT = false }
        if ltNow && rtNow { rtDuringLT = true; rtUsed = true }
        if !ltNow && prevLT {
            if rtDuringLT {
                executeAction(.kana("っ"))
            } else {
                executeAction(.youon)
            }
            rtDuringLT = false
        }

        // RT 単押し → ん。★続けて押すと を → んを → ん と回る。
        if rtNow && !prevRT { rtUsed = false }
        // ★★**RT と LT が両方押されていれば「使った」**（2026-11-19）。韓国語の
        //   `if rtNow && vowelNow { rtUsed = true }` と同じ形 —— これが無いと、LT を握ったまま
        //   RT を押したフレームで、上の LT+RT が立てた印を押下エッジのリセットが打ち消し、
        //   **LT を先に離すと「っ」の後に「ん」が出る**。Android のゴールデンで発見。
        //   ★Android は「っ」後 300ms の抑止があって RT を長く握ったときだけ出たが、
        //   **こちらには抑止が無い**ので、LT を先に離せば毎回出ていたはず（実機未確認）
        if ltNow && rtNow { rtUsed = true }
        if !rtNow && prevRT {
            if !rtUsed && !ltNow {
                let continuing = (now - rtCycleLastTime) < doubleTapWindow
                // 続けて押したときだけ、前回の出力を消してから次を出す。
                let replaceCount = continuing ? rtCycleChars[rtCycleIndex].count : 0
                rtCycleIndex = continuing ? (rtCycleIndex + 1) % rtCycleChars.count : 0
                executeAction(.kana(rtCycleChars[rtCycleIndex], replaceCount: replaceCount))
                rtCycleLastTime = now
            }
            rtUsed = false
        }
    }

    // MARK: - 英語入力

    private func handleEnglishInput(_ gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
                                    ltNow: Bool, rtNow: Bool, now: TimeInterval) {
        let vowelNow = vowel != nil
        let v = vowel?.rawValue ?? 0
        let consonantCount = [gp.dpadUp, gp.dpadDown, gp.dpadLeft, gp.dpadRight, gp.lb]
            .filter { $0 }.count

        if vowelNow {
            var char = englishTable[row][v]
            guard !char.isEmpty else { return }

            // シフト適用
            if englishCapsLock || englishSmartCaps || englishShiftNext {
                char = char.uppercased()
                if englishShiftNext { englishShiftNext = false }
            }

            let rowChanged = row != prevRow
            let vowelChanged = vowel != prevVowel

            if prevVowel == nil {
                emitInsert(char, 0)
                eagerChar = char
                eagerCharLen = 1
                eagerTime = now
            } else if rowChanged || vowelChanged {
                let consonantReleased = rowChanged && consonantCount < prevConsonantCount
                if !consonantReleased {
                    if eagerChar != nil && (now - eagerTime) < chordWindow {
                        emitInsert(char, eagerCharLen)
                    } else {
                        emitInsert(char, 0)
                    }
                    eagerChar = char
                    eagerCharLen = 1
                    eagerTime = now
                }
            }
        }
        if prevVowel != nil && !vowelNow {
            eagerChar = nil
        }
        prevConsonantCount = consonantCount

        // LT 押下開始: 時刻記録
        if ltNow && !prevLT {
            ltPressTime = now
            englishLTHolding = true
        }

        // LT 押下中: 長押し閾値到達でリアルタイムに Caps Lock 切替
        if ltNow && englishLTHolding && (now - ltPressTime) >= longPressThreshold {
            englishCapsLock.toggle()
            englishSmartCaps = false
            englishShiftNext = false
            englishLTHolding = false  // 1回だけ発火
        }

        // LT リリース: 短押しは巡回（長押しは押下中に処理済み）
        if !ltNow && prevLT {
            if englishLTHolding {
                // ★**単押しは巡回する**（Higgins に合わせた。スマホのシフトキーと同じ回り方）:
                //
                //     無し ──▶ Shift（次の 1 字だけ）──▶ Caps（大文字が続く）──▶ 無し
                //
                // ★**どの状態からも単押し 1 回で抜けられる** —— CAPS（長押しで入る固定）中も
                //   単押しで解除に倒れる。
                // ★**時間窓を持たない**。旧実装は「400ms 以内の 2 度押し」で Caps に入って
                //   いたが、打鍵の速さに依存するうえ、L3 の層巡回や RT の巡回と規律が揃わない。
                if englishCapsLock || englishSmartCaps {
                    englishCapsLock = false
                    englishSmartCaps = false
                    englishShiftNext = false
                } else if englishShiftNext {
                    englishShiftNext = false
                    englishSmartCaps = true
                } else {
                    englishShiftNext = true
                }
            }
            englishLTHolding = false
        }

        // RT: 数字「0」入力
        if rtNow && !prevRT { rtUsed = false }
        if !rtNow && prevRT {
            if !rtUsed && !ltNow {
                emitInsert("0", 0)
            }
            rtUsed = false
        }
    }

    // MARK: - 韓国語入力

    /// 韓国語の合成状態を確定し、관련 transient フラグをまとめてリセットする。
    /// `koreanComposer.commit()` を直接呼ぶ代わりに常にこれを使う。
    private func commitKoreanComposer() {
        koreanComposer.commit()
        patchimRollbackActive = false
        patchimRollbackCoda = nil
        allReleasedSinceSyllable = true
    }

    /// 자모 모드の内部状態（eager / 連打基準 / LB 修飾子保留）をクリアする。
    private func resetJamoState() {
        lastJamoText = nil
        lastJamoOnsetIndex = nil
        jamoEagerText = nil
        jamoLbOnlyPending = false
    }

    /// 「jamo 連打の流れを断ち切る」アクション（空白・句読点・削除・カーソル
    /// 移動・改行・モード切替）で Smart Jamo を解除する。Lock はそのまま維持。
    /// Lock 中の連打 tracking もここでリセットされるので呼ぶだけでよい。
    private func releaseKoreanSmartJamo() {
        if koreanSmartJamo {
            koreanSmartJamo = false
        }
        resetJamoState()
    }

    /// LT 長押し → Jamo Lock トグル。
    /// ON 時は composing を確定、Smart Jamo は明示的にクリア（Lock 優先）。
    private func toggleKoreanJamoLock() {
        if koreanJamoLock {
            koreanJamoLock = false
            koreanSmartJamo = false
            resetJamoState()
        } else {
            commitKoreanComposer()
            koreanJamoLock = true
            koreanSmartJamo = false
            resetJamoState()
        }
    }

    /// LT 2連続短押し → Smart Jamo トグル。
    /// Lock が ON の間は no-op（Lock を優先、exit は長押しに統一）。
    private func toggleKoreanSmartJamo() {
        if koreanJamoLock { return }
        if koreanSmartJamo {
            koreanSmartJamo = false
            resetJamoState()
        } else {
            commitKoreanComposer()
            koreanSmartJamo = true
            resetJamoState()
        }
    }

    private func handleKoreanInput(_ gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
                                   ltNow: Bool, rtNow: Bool, now: TimeInterval) {
        let vowelNow = vowel != nil
        let v = vowel?.rawValue ?? 0
        let consonantCount = [gp.dpadUp, gp.dpadDown, gp.dpadLeft, gp.dpadRight, gp.lb]
            .filter { $0 }.count
        let dpadActive = consonantCount > 0
        let prevDpadActive = prevConsonantCount > 0

        // === LT 処理（자모 モード切替 + ㅇ받침）===
        // 英語モードと対称: 長押し=Jamo Lock トグル、2連続短押し=Smart Jamo トグル、
        // 単押し=ㅇ받침（条件満たす時のみ）。合成/자모 両モードで共通処理。
        handleKoreanLT(vowelNow: vowelNow, dpadActive: dpadActive, ltNow: ltNow, now: now)

        // === 자모 モード中は合成をバイパスして子音/母音単体入力 ===
        // ※ 右スティック ↑→ の自모-mode 専用処理は handleSnapshot 側で分岐済み。
        if isKoreanJamoMode {
            handleKoreanJamoInput(gp: gp, row: row, vowel: vowel, rtNow: rtNow, now: now)
            // composer 系の state を触らずに早期 return。母音同時押し合成パスを skip。
            prevConsonantCount = consonantCount
            return
        }

        // === 받침巻き戻し: 母音が来たら直前の받침を取り消す ===
        // LB が先に到着して誤ったパッチムが適用された場合、
        // 母音到着で新音節と判断し、パッチムを元に戻す。
        // ★**겹받침も戻す**（戻し先は 1 つ目の받침）。以前は「겹받침は明示的に 2 回の받침
        //   入力で作るので分解しない」と除外していたが、その前提が成り立たない:
        //   巻き戻せる状態は**子音を押している間しか続かない**（離すと
        //   `patchimRollbackActive` が落ちる）ので、ここに来るのは**その子音が次の音節の
        //   頭だった**ときだけ。意図した겹받침は必ず一度離すので、戻して困る場面が無い。
        //   除外していたせいで `우울해요` が `우욿해요` になっていた（Higgins 実機）。
        // ★「戻せる」は**成功した받침のあとだけ**立つ（`inputPatchim` が .added を返した
        //   ときだけ）。不成立の組み合わせで立てると、前の音節の받침まで消える。
        if vowelNow && patchimRollbackActive {
            koreanComposer.revertCoda(to: patchimRollbackCoda)
            if let onset = koreanComposer.currentOnset,
               let nucleus = koreanComposer.currentNucleus {
                let coda = koreanComposer.currentCoda ?? 0
                let code = 0xAC00 + (onset * 21 + nucleus) * 28 + coda
                if let scalar = UnicodeScalar(code) {
                    emitInsert(String(Character(scalar)), 1)
                }
            }
            patchimRollbackActive = false
        }

        // === 子音+母音 同時押し → 音節入力 ===
        // RT 同時押しで y系母音
        if vowelNow {
            let onsetIdx = koreanOnsetForRow[row]
            let nucleusIdx = rtNow ? koreanNucleusShifted[v] : koreanNucleusBase[v]

            let rowChanged = row != prevRow
            let vowelChanged = vowel != prevVowel
            // ★★**RT が「あとから」着いたときも作り直す**（2026-09-04・実機の指摘）。
            //   ★RT は母音の**層の切替**（ㅡ→ㅣ / ㅓ→ㅔ / ㅗ→ㅛ …）なので、面ボタンを
            //     押したままなら**同じ音節を差し替える**のが筋。
            //   ★★これが無いと **RB が先・RT が後**のときに `으` が出たまま作り直されず、
            //     RT を離したところで「単押し」と見なされて **ㅣ が足され `의`** になる。
            //   ★**離したときは作り直さない**（指を離す順は自由であってほしい）。
            let rtPressed = rtNow && !prevRT

            if prevVowel == nil {
                let output = koreanComposer.inputSyllable(onset: onsetIdx, nucleus: nucleusIdx)
                emitInsert(output.text, output.replaceCount)
                eagerChar = output.text
                eagerCharLen = 1
                eagerTime = now
                allReleasedSinceSyllable = false
                if rtNow { rtUsed = true }
            } else if rowChanged || vowelChanged || rtPressed {
                let consonantReleased = rowChanged && consonantCount < prevConsonantCount
                if !consonantReleased {
                    let output = koreanComposer.inputSyllable(onset: onsetIdx, nucleus: nucleusIdx)
                    // ★RT が着いただけなら**時間窓を見ない** —— 母音のボタンは離れて
                    //   いないので、間が空いても同じ音節の差し替えであることは確か。
                    if rtPressed && !rowChanged && !vowelChanged {
                        emitInsert(output.text, eagerCharLen)
                    } else if eagerChar != nil && (now - eagerTime) < chordWindow {
                        emitInsert(output.text, eagerCharLen)
                    } else {
                        emitInsert(output.text, output.replaceCount)
                    }
                    eagerChar = output.text
                    eagerCharLen = 1
                    eagerTime = now
                    allReleasedSinceSyllable = false
                    if rtNow { rtUsed = true }
                }
            }
        }
        if prevVowel != nil && !vowelNow {
            eagerChar = nil
        }
        // ボタンリリース検出（prevConsonantCount 更新前に判定）
        let consonantReleasing = dpadActive && consonantCount < prevConsonantCount
        prevConsonantCount = consonantCount

        // === 받침入力（即時適用+巻き戻し方式） ===
        // 音節入力後に全ボタンリリースを経てから받침入力を受け付ける。
        // D-pad エッジで받침を即適用し、row が変われば巻き戻して再適用する。
        // ボタンリリースで確定（巻き戻しを停止）。母音が来たら巻き戻す（上で処理済み）。

        // 全ボタンリリース検出
        let allReleased = !dpadActive && !vowelNow && !ltNow
        if allReleased {
            allReleasedSinceSyllable = true
            patchimRollbackActive = false
        }

        // ボタンリリースで받침確定（chord 解体中の誤巻き戻しを防止）
        if consonantReleasing && patchimRollbackActive {
            patchimRollbackActive = false
        }

        // D-pad エッジ → 받침即適用（or row変更で巻き戻して再適用）
        if !vowelNow && dpadActive && koreanComposer.isComposing {
            if !prevDpadActive && allReleasedSinceSyllable {
                // 新規エッジ（全リリース後）→ 받침を即適用
                let prevCoda = koreanComposer.currentCoda
                let codaIdx = koreanCodaForRow[row]
                if case .added(let output) = koreanComposer.inputPatchim(codaIndex: codaIdx, codaRow: row) {
                    emitInsert(output.text, output.replaceCount)
                    patchimRollbackCoda = prevCoda
                    patchimRollbackActive = true
                    allReleasedSinceSyllable = false
                }
            } else if row != prevRow && patchimRollbackActive {
                // row が変わった（LB→LB+↑ 等）→ 巻き戻して再適用
                koreanComposer.revertCoda(to: patchimRollbackCoda)
                let codaIdx = koreanCodaForRow[row]
                if case .added(let output) = koreanComposer.inputPatchim(codaIndex: codaIdx, codaRow: row) {
                    emitInsert(output.text, output.replaceCount)
                }
            }
        }

        // LT 処理は handleKoreanLT() に集約済み（ㅇ받침は release edge で発火）。

        // === RT: 単押しリリースで複合母音（ㅣ付加）、同時押しは y系（上で処理済み） ===
        // ★★**RT と母音が両方押されていれば「使った」**（2026-09-04）。
        //   ★これが無いと、押下エッジのリセットが**母音側で立てた印を後ろから
        //     打ち消す** —— 離したときに「単押しだった」と見なされ ㅣ が余計に足される。
        //     実測（Higgins）: `여`（RT + □ = ㅕ）が **`예`**（ㅕ + ㅣ）になっていた。
        //   ★★**Android には既に入っていた**（`if (rtNow && vowelNow) rtUsed = true`）——
        //     iOS と web と Higgins に伝わっていなかった。**順序に依存しない**ぶん
        //     「リセットを前に出す」より確か。
        if rtNow && !prevRT { rtUsed = false }
        if rtNow && vowelNow { rtUsed = true }
        if !rtNow && prevRT {
            if !rtUsed && !ltNow {
                handleKoreanVowelAddI()
            }
            rtUsed = false
        }
    }

    // MARK: - 韓国語ヘルパー

    /// 받침入力（겹받침・上書き対応）
    private func handleKoreanPatchim(codaIndex: Int, codaRow: Int) {
        guard case .added(let output) = koreanComposer.inputPatchim(codaIndex: codaIndex, codaRow: codaRow) else { return }
        emitInsert(output.text, output.replaceCount)
    }

    /// 子音サイクル（平音→激音→濃音→平音）
    /// 子音サイクル（받침があれば받침を、なければ초성をサイクル）
    private func handleKoreanOnsetCycle() {
        // 받침があれば받침をサイクル
        if let currentCoda = koreanComposer.currentCoda,
           let nextCoda = koreanCodaCycle[currentCoda],
           let output = koreanComposer.modifyCoda(to: nextCoda) {
            emitInsert(output.text, output.replaceCount)
            return
        }
        // なければ초성をサイクル
        guard let currentOnset = koreanComposer.currentOnset,
              let nextOnset = koreanOnsetCycle[currentOnset],
              let output = koreanComposer.modifyOnset(to: nextOnset) else { return }
        emitInsert(output.text, output.replaceCount)
    }

    /// 複合母音（ㅣ付加: ㅏ→ㅐ, ㅓ→ㅔ, ㅗ→ㅚ 等）
    private func handleKoreanVowelAddI() {
        guard let currentNucleus = koreanComposer.currentNucleus,
              let newNucleus = koreanNucleusAddI[currentNucleus],
              let output = koreanComposer.modifyNucleus(to: newNucleus) else { return }
        emitInsert(output.text, output.replaceCount)
    }

    /// 複合母音（ㅏ/ㅓ付加: ㅗ→ㅘ, ㅜ→ㅝ 等）
    private func handleKoreanVowelAddAEo() {
        guard let currentNucleus = koreanComposer.currentNucleus,
              let newNucleus = koreanNucleusAddAEo[currentNucleus],
              let output = koreanComposer.modifyNucleus(to: newNucleus) else { return }
        emitInsert(output.text, output.replaceCount)
    }

    // MARK: - 韓国語 LT 処理（ㅇ받침 + 자모 모드切替）

    /// 韓国語モードの LT ボタン処理。
    ///
    /// - 長押し（≥ longPressThreshold）: Jamo Lock トグル。ㅇ받침は発火しない。
    /// - 2連続短押し（≤ doubleTapWindow）: Smart Jamo トグル。
    ///   ※ 1 回目の短押しでは ㅇ받침 / ㅇ jamo が発火する副作用あり（ユーザー合意済み）。
    /// - 単独短押し: ㅇ받침（条件を満たす時のみ）/ 자모 모드中は ㅇ jamo。
    ///   release edge で発火する。
    private func handleKoreanLT(vowelNow: Bool, dpadActive: Bool, ltNow: Bool, now: TimeInterval) {
        // 押下エッジ: タイマー開始 + ㅇ받침適格性を capture
        if ltNow && !prevLT {
            koreanLTPressTime = now
            koreanLTHolding = true
            // 押下時点で ㅇ받침 の条件を満たしていたか
            // （後の他ボタン絡みで破棄される可能性あり）
            koreanLTShortTapEligible = !vowelNow && !dpadActive &&
                allReleasedSinceSyllable &&
                !isKoreanJamoMode &&
                koreanComposer.isComposing &&
                koreanComposer.currentCoda == nil
        }

        // 保持中に他ボタンが絡んだら短押し ㅇ받침 を破棄
        if ltNow && koreanLTHolding && (vowelNow || dpadActive) {
            koreanLTShortTapEligible = false
        }

        // 長押し閾値到達: Jamo Lock トグル。ㅇ받침は発火させない（holding を consume）
        if ltNow && koreanLTHolding && (now - koreanLTPressTime) >= longPressThreshold {
            toggleKoreanJamoLock()
            koreanLTHolding = false
            koreanLTShortTapEligible = false
        }

        // リリースエッジ: 短押し（長押し未達）の処理
        if !ltNow && prevLT {
            if koreanLTHolding {
                let sinceLastRelease = now - lastKoreanLTReleaseTime
                if sinceLastRelease < doubleTapWindow {
                    // 2 回目の短押し → Smart Jamo トグル
                    // 1 回目で発火した ㅇ받침 / ㅇ jamo はテキストに残る（許容された副作用）
                    toggleKoreanSmartJamo()
                } else if isKoreanJamoMode {
                    // 자모 모드中: LT 単押し = ㅇ 互換 jamo 単体出力。
                    // Row 0 (ㅇ) は D-pad/LB のどれも押さない位置なので
                    // 通常の chord 経路では入力不可。LT にその役割を与える。
                    let jamoChar = koreanCompatJamoOnset(11)  // ㅇ
                    emitInsert(jamoChar, 0)
                    lastJamoText = jamoChar
                    lastJamoOnsetIndex = 11
                    jamoEagerText = nil
                } else if koreanLTShortTapEligible {
                    // 音節合成中: ㅇ받침
                    let codaIdx = koreanCodaForRow[0]  // ㅇ
                    let prevCoda = koreanComposer.currentCoda
                    if case .added(let output) = koreanComposer.inputPatchim(codaIndex: codaIdx, codaRow: 0) {
                        patchimRollbackCoda = prevCoda
                        patchimRollbackActive = true
                        emitInsert(output.text, output.replaceCount)
                        allReleasedSinceSyllable = false
                    }
                }
            }
            koreanLTHolding = false
            koreanLTShortTapEligible = false
            lastKoreanLTReleaseTime = now
        }
    }

    // MARK: - 韓国語 자모 모드（子音・母音単体入力モード）

    /// 자모 모드中の入力処理。
    ///
    /// - D-pad 方向キー単独: 子音単体（互換 Jamo）。eager + chord window で refine。
    /// - LB 単独: 押下エッジでは emit せず、release edge で ㅁ を emit（修飾子扱い）。
    /// - LB + D-pad: D-pad 側で row(LB 込み) を解決して emit。
    /// - フェイスボタン単独: 母音単体（基本層 / RT シフト層）。
    /// - 右スティック ↑→ は handleSnapshot 側で振り分け済み。
    private func handleKoreanJamoInput(gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
                                       rtNow: Bool, now: TimeInterval) {
        let vowelNow = vowel != nil

        // D-pad 方向キーのみのアクティビティ（LB を含まない）。LB は修飾子扱いなので
        // 方向キー edge でのみ emit する。
        let dpadDirActive = gp.dpadUp || gp.dpadDown || gp.dpadLeft || gp.dpadRight
        let prevDpadDirActive = prevDpadUp || prevDpadDown || prevDpadLeft || prevDpadRight
        let dpadDirChanged = (gp.dpadUp != prevDpadUp) ||
            (gp.dpadDown != prevDpadDown) ||
            (gp.dpadLeft != prevDpadLeft) ||
            (gp.dpadRight != prevDpadRight)
        let lbAdded = gp.lb && !prevLB
        let lbReleased = !gp.lb && prevLB

        // --- LB 修飾子処理（「LB 単独 = ㅁ」は LB release 時に遅延発火）---
        // LB press edge (まだ方向キー無し) → 単独ペンディング
        if lbAdded && !dpadDirActive {
            jamoLbOnlyPending = true
        }
        // 保持中に方向キーが入ったらペンディング解除（D-pad 側で emit に委ねる）
        if gp.lb && dpadDirActive {
            jamoLbOnlyPending = false
        }
        // LB release edge: 方向キーを一度も押さずに離された → ㅁ を emit
        if lbReleased && jamoLbOnlyPending {
            let onsetIdx = koreanOnsetForRow[5]  // ㅁ
            let jamoChar = koreanCompatJamoOnset(onsetIdx)
            emitInsert(jamoChar, 0)
            lastJamoText = jamoChar
            lastJamoOnsetIndex = onsetIdx
            jamoEagerText = nil
            jamoLbOnlyPending = false
        }
        if lbReleased {
            jamoLbOnlyPending = false
        }

        // --- 子音 D-pad 方向キー: 押下エッジ or swap/lbAdded で emit ---
        // LB 単独の emit は上で処理済み。ここでは方向キーが絡む場合のみ扱う。
        if dpadDirActive {
            let onsetIdx = koreanOnsetForRow[row]
            let jamoChar = koreanCompatJamoOnset(onsetIdx)
            if !prevDpadDirActive {
                // 方向キーの新規押下（LB が先行していても row は LB 込みで解決済み）
                emitInsert(jamoChar, 0)
                jamoEagerText = jamoChar
                jamoEagerLen = (jamoChar as NSString).length
                jamoEagerTime = now
                lastJamoText = jamoChar
                lastJamoOnsetIndex = onsetIdx
            } else if dpadDirChanged || lbAdded {
                // 方向キー swap、あるいは D-pad 保持中に LB 後着 → chord refine。
                // （LB 単独リリースや他の row 変化では refine しない: 直前の選択を尊重）
                let elapsed = now - jamoEagerTime
                if elapsed < chordWindow, jamoEagerText != nil {
                    emitInsert(jamoChar, jamoEagerLen)
                } else {
                    emitInsert(jamoChar, 0)
                }
                jamoEagerText = jamoChar
                jamoEagerLen = (jamoChar as NSString).length
                jamoEagerTime = now
                lastJamoText = jamoChar
                lastJamoOnsetIndex = onsetIdx
            }
        }
        // 方向キー全リリースで eager 確定
        if !dpadDirActive && prevDpadDirActive {
            jamoEagerText = nil
        }

        // --- 母音: フェイスボタンのエッジで emit（単独 jamo なので chord 不要）---
        if vowelNow, prevVowel == nil {
            let v = vowel!.rawValue
            let nucleusIdx = rtNow ? koreanNucleusShifted[v] : koreanNucleusBase[v]
            let jamoChar = koreanCompatJamoNucleus(nucleusIdx)
            emitInsert(jamoChar, 0)
            lastJamoText = jamoChar
            lastJamoOnsetIndex = nil
            // 母音が来たら子音 eager は終了
            jamoEagerText = nil
        }
    }

    /// 자모 모드: 直前 emit した jamo を 1 字追加（ㅋㅋㅋㅋ 連打用）。
    /// handleSnapshot の右スティック → の분岐から呼ばれる。
    private func handleJamoRepeat() {
        guard let last = lastJamoText else { return }
        emitInsert(last, 0)
        // lastJamoText / lastJamoOnsetIndex はそのまま（連打続行可能）。
        // ↑ サイクルを直後に押した場合も直前字母を対象にする。
        jamoEagerText = nil  // 連打は chord refine の対象外
    }

    /// 자모 모드: 直前子音を 평→격→경 サイクル。
    /// handleSnapshot の右スティック ↑ の分岐から呼ばれる。
    private func handleJamoOnsetCycle() {
        guard let lastOnset = lastJamoOnsetIndex,
              let lastLen = lastJamoText.map({ ($0 as NSString).length }),
              lastLen > 0,
              let nextOnset = koreanOnsetCycle[lastOnset] else { return }
        let newChar = koreanCompatJamoOnset(nextOnset)
        emitInsert(newChar, lastLen)
        lastJamoText = newChar
        lastJamoOnsetIndex = nextOnset
        // まだ子音が押されたままなら eager も連動させる
        if jamoEagerText != nil {
            jamoEagerText = newChar
            jamoEagerLen = (newChar as NSString).length
        }
    }
    // MARK: - Devanagari 入力

    /// Devanagari モードの入力処理。
    ///
    /// レイヤー設計（varnamala 時計回り）:
    /// - LS 方向 → varga 選択 (↑क →च ↓ट ←त 中立प)
    /// - D-pad 方向 → varga 内 stop (↑1st →2nd ↓3rd ←4th)
    /// - LB 単独 → 現 varga の鼻音
    /// - Face button → 母音（Y=a, B=i, A=u, X=e）
    ///   合成中なら matra、そうでなければ independent vowel（composer が自動判定）
    /// - RT → halant（明示的 schwa 終端）
    /// - RT + LS → カーソル移動（LS 方向を latch ではなく cursor として扱う）
    /// - LT + RT → visarga (ः)
    /// - RB → ओ（単押し）/ LT+RB → nukta ़
    /// - LT + face → 拡張母音（LT+A=ऋ）
    /// - RS ↑ → anusvara ↔ chandrabindu トグル
    /// - RS → → 長母音 post-shift（直前 matra / 独立母音を長形に）
    /// - L3 (LS クリック) → 非 varga サブレイヤーをトグル（ここでは LS click は
    ///   handleSnapshot 側で処理済み。本関数内では扱わない）
    ///
    /// 各 edge で composer 経由で onDirectInsert を呼ぶ。chord 処理は composer 側の
    /// 「子音→matra は schwa 置換」「halant 明示」で吸収される。
    private func handleDevanagariInput(
        gp: GamepadSnapshot,
        ltNow: Bool, rtNow: Bool,
        rStickUp: Bool, rStickDown: Bool, rStickLeft: Bool, rStickRight: Bool,
        lStickUp: Bool, lStickDown: Bool, lStickLeft: Bool, lStickRight: Bool,
        now: TimeInterval
    ) {
        // --- RT press edge: カーソル使用フラグを先にリセット ---
        // LS handling より前に行うことで、同一フレームで RT press + LS edge が
        // 起きた時でも正しく cursor move → rtUsedForCursor=true の順で処理される。
        if rtNow && !prevRT {
            devaRtUsedForCursor = false
        }

        // --- LS 方向 → varga (toggle-latched) or カーソル移動（RT 押下中）---
        //  - RT 押下中: LS エッジはカーソル移動として解釈（latch 更新しない）
        //  - RT 非押下: latch 更新（edge 時に同方向なら toggle off、別方向なら latch）
        let rawLsDir: DevaLsDirection
        if lStickUp { rawLsDir = .up }
        else if lStickRight { rawLsDir = .right }
        else if lStickDown { rawLsDir = .down }
        else if lStickLeft { rawLsDir = .left }
        else { rawLsDir = .neutral }

        let lsPushEdge = rawLsDir != .neutral && rawLsDir != prevDevaRawLsDir
        if rtNow {
            if lsPushEdge {
                switch rawLsDir {
                case .left:  emitCursor(-1)
                case .right: emitCursor(1)
                case .up:    emitCursorVertical(-1)
                case .down:  emitCursorVertical(1)
                case .neutral: break
                }
                devaRtUsedForCursor = true
            }
        } else if lsPushEdge {
            devaLsDir = (devaLsDir == rawLsDir) ? .neutral : rawLsDir
        }
        let varga = resolveDevaVarga(devaLsDir)

        // --- D-pad 方向（現在）---
        let dpadDir: DevaDpadDir
        if gp.dpadUp { dpadDir = .up }
        else if gp.dpadRight { dpadDir = .right }
        else if gp.dpadDown { dpadDir = .down }
        else if gp.dpadLeft { dpadDir = .left }
        else { dpadDir = .none }
        // 「前回と違う非 none 方向」= 新規押下エッジ（方向 swap も含む）
        let dpadEdge = dpadDir != .none && dpadDir != prevDevaDpadDir

        // --- LB edge（鼻音）---
        let lbEdge = gp.lb && !prevLB

        // --- Face button（Devanagari 独自配置: RB は別扱いなので除外）---
        let face: VowelButton?
        if gp.buttonY { face = .u }          // Y (上) = a
        else if gp.buttonB { face = .e }     // B (右) = i
        else if gp.buttonA { face = .o }     // A (下) = u
        else if gp.buttonX { face = .i }     // X (左) = e
        else { face = nil }
        let faceEdge = face != nil && face != prevDevaFace

        // === 子音 emission ===
        if dpadEdge {
            var consonant: Character?
            switch devaNonVargaLayer {
            case .semivowel, .sibilant:
                if let nvIdx = resolveDevaNonVargaIndex(dpadDir) {
                    consonant = devaNonVargaLayer == .sibilant
                        ? devaNonVargaSibilant[nvIdx]
                        : devaNonVargaSemivowel[nvIdx]
                }
            case .off:
                if let stopIdx = resolveDevaStopIndex(dpadDir) {
                    consonant = devaVargaConsonants[varga.rawValue][stopIdx]
                }
            }
            if let c = consonant {
                let out = devanagariComposer.inputConsonant(c)
                emitInsert(out.text, out.replaceCount)
                // 非 varga サブレイヤーは 1 文字入力で自動 OFF（one-shot）。
                // 連続 2 文字非 varga が必要な場合は L3 を再度押す。
                if devaNonVargaLayer != .off {
                    devaNonVargaLayer = .off
                }
                // 前置シフト: 左手側出力で LS latch を消費してリセット。
                // 次の子音は再度 LS を flick して指定する。
                devaLsDir = .neutral
            }
        }

        // === 鼻音（LB 単独）emission ===
        // LB は常に「現 LS 方向の varga 鼻音」を発火（非 varga 状態に無関係）。
        if lbEdge {
            let nasal = devaVargaConsonants[varga.rawValue][4]
            let out = devanagariComposer.inputConsonant(nasal)
            emitInsert(out.text, out.replaceCount)
            // 前置シフト: 左手側出力で LS latch を消費してリセット。
            devaLsDir = .neutral
        }

        // === 母音 emission ===
        // 合成中（子音直後）なら matra、そうでなければ independent vowel。
        // composer.inputMatra() が nil を返したら independent を試す。
        // LT 同時押しで拡張母音 (LT+A=ṛ)。ओ は RB 単押しに昇格したので LT+Y は通常 अ。
        if faceEdge, let face {
            let matra = ltNow
                ? (devaFaceVowelMatraLT[face] ?? devaFaceVowelMatra[face])
                : devaFaceVowelMatra[face]
            let indep = ltNow
                ? (devaFaceVowelIndependentLT[face] ?? devaFaceVowelIndependent[face])
                : devaFaceVowelIndependent[face]
            if let matra, let indep {
                if let matraOut = devanagariComposer.inputMatra(matra) {
                    emitInsert(matraOut.text, matraOut.replaceCount)
                } else {
                    let out = devanagariComposer.inputIndependentVowel(indep)
                    emitInsert(out.text, out.replaceCount)
                }
            }
        }

        // === LT + RT 同時押し: visarga (ः) ===
        // 両トリガーが held 状態に遷移したフレームで visarga を emit。
        // halant 発火を抑止するため devaRtUsedForCursor を true にする。
        let bothTriggersHeld = ltNow && rtNow
        let bothTriggersWerePrevHeld = prevLT && prevRT
        if bothTriggersHeld && !bothTriggersWerePrevHeld {
            if let out = devanagariComposer.inputVisarga() {
                emitInsert(out.text, out.replaceCount)
                devaRtUsedForCursor = true
            }
        }

        // === RT release edge: カーソル使用していなければ halant を emit ===
        if !rtNow && prevRT {
            if !devaRtUsedForCursor {
                if let out = devanagariComposer.inputHalant() {
                    emitInsert(out.text, out.replaceCount)
                }
            }
            devaRtUsedForCursor = false
        }

        // === RB edge: ओ（単押し）/ nukta（LT 同時押し）===
        // ओ は Hindi で頻出なので RB 単押しに配置。nukta は稀なので LT+RB。
        if gp.rb && !prevRB {
            if ltNow {
                if let out = devanagariComposer.inputNukta() {
                    emitInsert(out.text, out.replaceCount)
                }
            } else {
                if let matraOut = devanagariComposer.inputMatra("ो") {
                    emitInsert(matraOut.text, matraOut.replaceCount)
                } else {
                    let out = devanagariComposer.inputIndependentVowel("ओ")
                    emitInsert(out.text, out.replaceCount)
                }
            }
        }

        // === RS ↑: anusvara ↔ chandrabindu トグル / LT 同時押しで candra（ॉ ॅ）===
        // ★同じ RS↑ に置いたのは、ं ँ ॉ ॅ が**どれも行の上に付く印**だから
        //   （名前でも揃う ―― चन्द्रबिन्दु = candra + bindu）。
        // ★ただし**同じ巡回には混ぜない**: anusvara は末尾へ足す操作で「もう一度で外れる」が
        //   成り立つが、candra は母音記号の**置換**なので戻り先が無い。
        //   LT の修飾層（LT+RB = nukta / LT+RT = visarga）に揃えて 1 打鍵で出す。
        if rStickUp && !prevRStickUp {
            if ltNow {
                if let out = devanagariComposer.applyCandra() {
                    emitInsert(out.text, out.replaceCount)
                }
            } else if let out = devanagariComposer.toggleAnusvara() {
                emitInsert(out.text, out.replaceCount)
            }
        }

        // === RS →: 長母音 post-shift（直前 matra / 独立母音を長形に）===
        if rStickRight && !prevRStickRight {
            if let out = devanagariComposer.applyLongShift() {
                emitInsert(out.text, out.replaceCount)
            }
        }

        // --- 次フレーム用 state 保存 ---
        prevDevaDpadDir = dpadDir
        prevDevaFace = face
        prevDevaRawLsDir = rawLsDir
    }
    // MARK: - 中国語（拼音・注音）入力

    /// いまのモードの打ちかけ。★最初に使うときにエンジン・辞書・声調の表を用意する
    private var chineseComposer: ChineseComposer? {
        switch currentMode {
        case .chinese:
            guard availableModes.contains(.chinese) else { return nil }
            if simplifiedComposerStore == nil {
                simplifiedComposerStore = ChineseComposer(engine: pinyin.engine(.simplified))
            }
            return simplifiedComposerStore
        case .zhuyin:
            guard availableModes.contains(.zhuyin) else { return nil }
            if zhuyinComposerStore == nil {
                zhuyinComposerStore = ChineseComposer(
                    engine: pinyin.engine(.zhuyin), zhuyin: true, tones: PinyinNative.loadZhuyinTones()
                )
            }
            return zhuyinComposerStore
        default:
            return nil
        }
    }

    /// 1 打目 = 声母、2 打目 = 韵母（`Shuangpin` の表）。注音は 3 打目に声調。左手（十字キー + LB）で行、
    /// 右手（X / Y / B / A）で列。RB = 行の数字・RT = 0（英語と同じ。打ちかけ中は無視）。RS→ = 、。
    ///
    /// ★Android の `handleChineseInput` の写し。同時押しの扱いは日本語と同じ: フェイスボタンを押した瞬間に
    ///   打ち、`chordWindow` 内に十字キー / LB が後から加わったら同じ列・新しい行で**打ち直す**。
    private func handleChineseInput(_ gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
                                    rtNow: Bool, rStickRight: Bool, now: TimeInterval) {
        let c = chineseComposer
        let consonantCount = [gp.dpadUp, gp.dpadDown, gp.dpadLeft, gp.dpadRight, gp.lb]
            .filter { $0 }.count

        if let c, let vowel, let col = Shuangpin.column(vowel) {
            let rowChanged = row != prevRow
            let vowelChanged = vowel != prevVowel
            let consonantReleased = rowChanged && consonantCount < prevConsonantCount
            let dpadDirSwap = rowChanged && consonantCount > 0 && consonantCount == prevConsonantCount
            if c.expectingTone {
                // 注音の声調待ち: フェイスボタンを新しく押したら声調（行は見ない。左から時計回りに
                // X = 第一声・Y = 第二声・B = 第三声・A = 第四声。RB = 軽声は下）
                if prevVowel == nil || vowelChanged {
                    chineseApply(c.strikeTone(col + 1), now: now)
                } else if rowChanged && !consonantReleased && !dpadDirSwap
                            && now - chineseStrikeTime < chordWindow && c.canRefine {
                    // 韵母を打った直後に十字キー / LB が加わった = 韵母の打ち直し（声調待ちのまま）
                    if c.refineLastStrike(row: row, col: col) { chineseUpdateComposing() }
                    chineseStrikeTime = now
                }
            } else if prevVowel == nil || vowelChanged || dpadDirSwap {
                chineseApply(c.strike(row: row, col: col), now: now)
            } else if consonantReleased {
                // 何もしない
            } else if rowChanged {
                if now - chineseStrikeTime < chordWindow && c.canRefine {
                    if c.refineLastStrike(row: row, col: col) { chineseUpdateComposing() }
                    chineseStrikeTime = now
                } else {
                    // 窓の外、または直前の 1 打が空振りだった（例: 中立で Y = 空き → 後から ←）
                    chineseApply(c.strike(row: row, col: col), now: now)
                }
            }
        }

        // RB: 行の数字（英語と同じ）。打ちかけ中は無視。★注音の声調待ちでは軽声
        if vowel == .a && prevVowel != .a {
            if let c, c.expectingTone {
                chineseApply(c.strikeTone(5), now: now)
            } else if !chineseComposing, englishTable.indices.contains(row) {
                emitInsert(englishTable[row][0], 0)
            }
        }
        // RT: 0（英語と同じ）。打ちかけ中は無視
        if rtNow && !prevRT && !chineseComposing {
            emitInsert("0", 0)
        }
        // RS→: 顿号「、」
        if rStickRight && !prevRStickRight {
            if chineseComposing { chineseCommitAll() }
            emitInsert("、", 0)
        }

        prevConsonantCount = consonantCount
    }

    /// 打鍵の結果を入力欄へ反映する
    private func chineseApply(_ r: ChineseComposer.StrikeResult, now: TimeInterval) {
        switch r {
        case .ignored:
            return
        case .overflowed(let committed):
            // 綴りの上限を超えた: それまでの文を確定してから、新しい打ちかけを出す
            chineseFinishText(committed)
            chineseUpdateComposing()
        default:
            chineseUpdateComposing()
        }
        chineseStrikeTime = now
    }

    /// 打ちかけの見た目を入力欄へ反映する（composer を動かしたあとに呼ぶ）
    private func chineseUpdateComposing() {
        guard let c = chineseComposer else { return }
        if c.isComposing {
            chineseComposing = true
            let text = c.composingText
            emitInsert(text, chineseComposingLen)
            chineseComposingLen = text.utf16.count
            let back = chineseComposingLen - c.fixedText.utf16.count
            if chineseAnchorBack != back { chineseAnchorBack = back }
            syncChineseState()
        } else {
            chineseFinish("")
        }
    }

    /// 打ちかけを確定の字に差し替えて終える（空文字なら打ちかけを消すだけ）
    private func chineseFinish(_ text: String) {
        chineseFinishText(text)
        syncChineseState()
    }

    private func chineseFinishText(_ text: String) {
        if chineseComposing {
            emitInsert(text, chineseComposingLen)
        } else if !text.isEmpty {
            emitInsert(text, 0)
        }
        chineseComposingLen = 0
        chineseComposing = false
        if chineseAnchorBack != 0 { chineseAnchorBack = 0 }
    }

    /// 打ちかけを文全体（候補 0）で確定する。打ちかけが無ければ何もしない
    private func chineseCommitAll() {
        guard let c = chineseComposer else { return }
        guard chineseComposing || c.isComposing else { return }
        chineseFinish(c.commitAll())
    }

    /// `ChineseComposer` の状態を SwiftUI が見張る写しへ移す（値が変わったときだけ代入する）
    private func syncChineseState() {
        let c = chineseComposer
        let expectingFinal = c?.expectingFinal ?? false
        let expectingTone = c?.expectingTone ?? false
        let pendingInitial = c?.pendingInitial
        let pendingSyllable = c?.pendingSyllable
        let visible = c?.visibleCandidates ?? []
        let selected = c?.selectedIndexInWindow ?? 0
        let pages = c?.pageCount ?? 0
        let page = c?.pageIndex ?? 0
        if chineseExpectingFinal != expectingFinal { chineseExpectingFinal = expectingFinal }
        if chineseExpectingTone != expectingTone { chineseExpectingTone = expectingTone }
        if chinesePendingInitial != pendingInitial { chinesePendingInitial = pendingInitial }
        if chinesePendingSyllable != pendingSyllable { chinesePendingSyllable = pendingSyllable }
        if chineseVisibleCandidates != visible { chineseVisibleCandidates = visible }
        if chineseSelectedInWindow != selected { chineseSelectedInWindow = selected }
        if chinesePageCount != pages { chinesePageCount = pages }
        if chinesePageIndex != page { chinesePageIndex = page }
    }

    // MARK: - 出力の入口（句読点の巡回を切る）

    /// RS↓ の句読点の巡回（空白 → . → ? …）を切る。
    ///
    /// ★窓（`doubleTapWindow`）は押すたびに延びるので、時間だけで続きを判定すると
    ///   「空白 → 字を打つ → 窓の中でもう一度 ↓」で 2 段目が発火し、**いま打った字を
    ///   食う**。韓国語は 5 段あるので連打すると `'` 側まで進む（Higgins 実機で発覚）。
    /// ★**入れたあとに覚え直す**形にしてある —— 句読点の経路だけが生の
    ///   `onDirectInsert` を呼び、それ以外の出力は下の `emit*` を通って必ずここで切れる。
    ///   呼ぶ場所を数え上げる形にすると、いつか 1 つ忘れる。
    private func punctBreak() {
        rStickDownTapCount = 0
        rStickDownLastTime = 0
    }

    private func emitInsert(_ text: String, _ replaceCount: Int) {
        punctBreak()
        onDirectInsert?(text, replaceCount)
    }

    private func emitDelete() {
        punctBreak()
        onDeleteBackward?()
    }

    private func emitCursor(_ offset: Int) {
        punctBreak()
        onCursorMove?(offset)
    }

    private func emitCursorVertical(_ direction: Int) {
        punctBreak()
        onCursorMoveVertical?(direction)
    }

    // MARK: - アクション実行

    private func executeAction(_ action: GamepadAction) {
        punctBreak()
        // ★RT の巡回は「別入力が入ったら切れる」（`docs/gamepad-mapping.md` の仕様）。
        //   ここで一括して落とし、RT 自身の経路だけが呼び出し後に now を入れ直す。
        //   かな・拗音・濁点・長音・スティック操作が全部この 1 点を通るので漏れない。
        rtCycleLastTime = 0
        switch action {
        case .kana(let char, let replaceCount):
            // selecting/previewing 中に新しい文字を打ったら、現在の候補を confirmedPrefix に
            // 蓄えて composition を維持する。unmarkText() を経由しないため UIKit の
            // 内部クリーンアップと setMarkedText() の競合が発生しない。
            if replaceCount == 0 && (inputManager.state == .selecting || inputManager.state == .previewing) {
                inputManager.confirmAllAsPrefix()
                inputManager.appendDirectKana(char)
                return
            }
            if replaceCount > 0 {
                inputManager.replaceDirectKana(count: replaceCount, with: char)
            } else {
                inputManager.appendDirectKana(char)
            }
        case .youon:
            applyYouon()
        case .toggleDakuten:
            applyToggleDakuten()
        case .deleteBack:
            if currentMode == .korean {
                commitKoreanComposer()
                releaseKoreanSmartJamo()
            }
            if inputManager.isEmpty {
                // idle 時: UITextView 側で1文字削除
                emitDelete()
            } else {
                _ = inputManager.deleteBackward()
            }
        case .space:
            if !inputManager.isEmpty { _ = inputManager.confirmAll() }
            emitInsert(" ", 0)
        case .cancel:
            _ = inputManager.cancelConversion()
        case .confirmOrNewline:
            if !inputManager.isEmpty {
                let result = inputManager.confirmConversion()
                if case .partial = result {
                    // 部分確定: 残りはまだ composing 中
                }
            } else if onIdleConfirm?() == true {
                // onIdleConfirm が横取りした場合（撤去済み VRChat 用。現在は未使用）
            } else {
                if currentMode == .korean {
                    // 改行の前に韓国語の合成状態を確定 + Smart Jamo 解除
                    commitKoreanComposer()
                    releaseKoreanSmartJamo()
                }
                // 通常状態: 改行
                emitInsert("\n", 0)
            }
        case .longVowel:
            inputManager.appendDirectKana("ー")
        case .convert:
            if inputManager.state == .composing {
                // ★LS↓ 1 回で候補の札を出す（Android 版と同じ）。ライブ変換 OFF の既定では
                //   いったん .previewing（1 位を本文に出すだけ・札なし）に入り、2 回目でやっと札が出ていた
                inputManager.requestConversion(forceSelecting: true)
            } else if inputManager.state == .previewing {
                inputManager.enterSelecting()
            } else if inputManager.state == .selecting {
                inputManager.selectNextCandidate()
            }
        case .nextCandidate:
            if inputManager.state == .previewing {
                inputManager.enterSelecting()
            } else if inputManager.state == .selecting {
                inputManager.selectNextCandidate()
            }
        case .prevCandidate:
            if inputManager.state == .previewing {
                inputManager.enterSelecting()
            } else if inputManager.state == .selecting {
                inputManager.selectPrevCandidate()
            }
        case .expandSegment:
            inputManager.editSegment(count: 1)
        case .shrinkSegment:
            inputManager.editSegment(count: -1)
        case .cursorLeft:
            emitCursor(-1)
        case .cursorRight:
            emitCursor(1)
        }
    }

    // MARK: - 後置シフト

    private func applyYouon() {
        let text = inputManager.rawKanaText
        guard let last = text.last else { return }
        if let replacement = youonPostshiftMap[last] {
            inputManager.replaceDirectKana(count: 1, with: replacement)
        } else {
            inputManager.appendDirectKana("っ")
        }
    }

    private func applyToggleDakuten() {
        let text = inputManager.rawKanaText
        guard let last = text.last else { return }

        if let seion = handakutenReverse[last] {
            inputManager.replaceDirectKana(count: 1, with: String(seion))
            return
        }
        if let seion = dakutenReverse[last] {
            if let handakuten = handakutenMap[seion] {
                inputManager.replaceDirectKana(count: 1, with: String(handakuten))
            } else {
                inputManager.replaceDirectKana(count: 1, with: String(seion))
            }
            return
        }
        if let dakuten = dakutenMap[last] {
            inputManager.replaceDirectKana(count: 1, with: String(dakuten))
        }
    }

    // MARK: - ヘルパー

    private func resolveVowel(_ gp: GamepadSnapshot) -> VowelButton? {
        if gp.rb { return .a }
        if gp.buttonX { return .i }
        if gp.buttonY { return .u }
        if gp.buttonB { return .e }
        if gp.buttonA { return .o }
        return nil
    }

    private func updatePressedButtons(_ gp: GamepadSnapshot,
                                      rStickUp: Bool, rStickDown: Bool,
                                      rStickLeft: Bool, rStickRight: Bool) {
        var buttons: Set<String> = []
        if gp.dpadUp { buttons.insert("dpadUp") }
        if gp.dpadDown { buttons.insert("dpadDown") }
        if gp.dpadLeft { buttons.insert("dpadLeft") }
        if gp.dpadRight { buttons.insert("dpadRight") }
        if gp.lb { buttons.insert("LB") }
        if gp.rb { buttons.insert("RB") }
        if gp.ltValue > stickThreshold { buttons.insert("LT") }
        if gp.rtValue > stickThreshold { buttons.insert("RT") }
        if gp.buttonA { buttons.insert("A") }
        if gp.buttonB { buttons.insert("B") }
        if gp.buttonX { buttons.insert("X") }
        if gp.buttonY { buttons.insert("Y") }
        if gp.start { buttons.insert("Start") }
        if gp.back { buttons.insert("Back") }
        if rStickUp { buttons.insert("rStickUp") }
        if rStickDown { buttons.insert("rStickDown") }
        if rStickLeft { buttons.insert("rStickLeft") }
        if rStickRight { buttons.insert("rStickRight") }
        if gp.lsClick { buttons.insert("LS") }
        if gp.rsClick { buttons.insert("RS") }
        if pressedButtons != buttons { pressedButtons = buttons }
    }
}
