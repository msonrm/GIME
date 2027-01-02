package com.gime.android.input

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gime.android.engine.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/// ゲームパッド入力を管理し、GamepadResolver → テキスト操作パイプラインを駆動する
/// iOS GIME の GamepadInputManager.swift から移植（Android InputDevice ベース）
class GamepadInputManager {

    // MARK: - Public State（Compose で observe 可能）

    var activeRow: Int by mutableStateOf(0)
        private set
    var activeLayer: ActiveLayer by mutableStateOf(ActiveLayer.BASE)
        private set
    var currentMode: GamepadInputMode by mutableStateOf(GamepadInputMode.JAPANESE)
        private set
    var operationMode: GamepadOperationMode by mutableStateOf(GamepadOperationMode.NORMAL)
        private set
    var isConnected: Boolean by mutableStateOf(false)
        private set
    var gamepadName: String? by mutableStateOf(null)
        private set

    // 英語モード状態
    var englishShiftNext: Boolean by mutableStateOf(false)
        private set
    var englishCapsLock: Boolean by mutableStateOf(false)
        private set
    var englishSmartCaps: Boolean by mutableStateOf(false)
        private set

    // 韓国語モード状態（자모 모드: 子音・母音単体入力）
    /// 持続モード (LT 長押しでトグル)
    var koreanJamoLock: Boolean by mutableStateOf(false)
        private set
    /// 一時モード (LT 2連続短押しで ON、空白/句読点/削除等で自動 OFF)
    var koreanSmartJamo: Boolean by mutableStateOf(false)
        private set

    // Devanagari モード状態
    /// 非 varga サブレイヤーの層。L3 (LS クリック) で巡回し、1 子音 emit で OFF に戻る。
    ///
    ///     OFF ──L3──▶ SEMIVOWEL (य र ल व) ──L3──▶ SIBILANT (श ष स ह) ──L3──▶ OFF
    ///
    /// ★**時間窓を持たない**。「素早く 2 回」ではなく「2 回押せば sibilant」であり、
    ///   打鍵の速さに依存しない。同じ理由でプラットフォーム間にずれる定数も生まない。
    /// ★LT はこの層に関与しない。LT の意味は「土着でない音」で揃えてある
    ///   （LT+RB = nukta / LT+RS↑ = candra / LT+A = ऋ / LT+RT = visarga）。
    ///   श ष स ह は日常語の芯なので、そこに混ぜない。
    enum class DevaNonVargaLayer { OFF, SEMIVOWEL, SIBILANT }

    var devaNonVargaLayer: DevaNonVargaLayer by mutableStateOf(DevaNonVargaLayer.OFF)
        private set

    /// 非 varga サブレイヤー中か。層の区別が要らない箇所（LS の抑止・可視化）向け。
    val devaNonVargaActive: Boolean
        get() = devaNonVargaLayer != DevaNonVargaLayer.OFF

    /// LS の latched 方向（varga 選択）。LS と D-pad は物理的に左親指で同時操作
    /// できないため、LS 方向はラッチで保持する。前置シフト方式:
    ///  - LS を方向 X に倒す (first push) → latch = X
    ///  - LS を離す（中立）→ latch は保持（次の左手側入力まで）
    ///  - 同じ方向 X を再度倒す → toggle off (latch = NEUTRAL)
    ///  - 別方向 Y に倒す → latch = Y
    ///  - 左手側出力（D-pad 子音 / LB 鼻音）発火 → latch = NEUTRAL（自動消費）
    /// これにより、毎回 `LS方向flick → D-pad押下` の同じリズムになり、
    /// 「今どの段にラッチ中か」をユーザーが意識せずブラインドで打鍵できる。
    /// 同段子音を連続で打つ場合は LS を flick し直す必要がある。
    var devaLsDir: DevaLsDirection by mutableStateOf(DevaLsDirection.NEUTRAL)
        private set

    // 日本語変換状態（Phase A2.4: 文節編集対応）
    /// 変換前のひらがなバッファ。直近の日本語かな入力の累積。
    var hiraganaBuffer: String by mutableStateOf("")
        private set
    /// 変換中か（候補選択中か）
    var isConverting: Boolean by mutableStateOf(false)
        private set
    /// 各文節のひらがな読み
    var bunsetsuReadings: List<String> by mutableStateOf(emptyList())
        private set
    /// 各文節の候補リスト
    var bunsetsuCandidates: List<List<JapaneseConverter.Candidate>> by mutableStateOf(emptyList())
        private set
    /// 各文節で選択中のインデックス
    var bunsetsuSelectedIndices: List<Int> by mutableStateOf(emptyList())
        private set
    /// フォーカス中の文節 index
    var focusedBunsetsuIndex: Int by mutableStateOf(0)
        private set
    /// 現在テキストフィールドに表示されている surface の文字数（置換用）
    private var currentCandidateLength: Int = 0
    /// 候補表示ウィンドウの先頭（フォーカス中の文節の候補リストに適用）
    var japaneseWindowStart: Int by mutableStateOf(0)
        private set
    /// 1 ページの候補数。★9 件は狭い画面では多すぎる（実機の指摘）。
    /// 5 件 × 8 ページ = 40 件（`JapaneseConverter.MAX_CANDIDATES`）で点列が常に出る
    private val japaneseWindowSize: Int = 5

    /// フォーカス中の文節の候補のページ数（点列の数）
    val japanesePageCount: Int
        get() = (japaneseCandidates.size + japaneseWindowSize - 1) / japaneseWindowSize

    /// いま表示しているページ（0 始まり）
    val japanesePageIndex: Int
        get() = japaneseWindowStart / japaneseWindowSize

    /// フォーカス中の文節の候補リスト（UI 表示用）
    val japaneseCandidates: List<JapaneseConverter.Candidate>
        get() = bunsetsuCandidates.getOrNull(focusedBunsetsuIndex) ?: emptyList()

    /// フォーカス中の文節で選択中のインデックス
    val selectedJapaneseCandidateIndex: Int
        get() = bunsetsuSelectedIndices.getOrNull(focusedBunsetsuIndex) ?: 0

    /// 表示用にウィンドウ内候補を返す（フォーカス中文節のもの）
    val visibleJapaneseCandidates: List<JapaneseConverter.Candidate>
        get() {
            val cands = japaneseCandidates
            if (cands.isEmpty()) return emptyList()
            val end = minOf(japaneseWindowStart + japaneseWindowSize, cands.size)
            return cands.subList(japaneseWindowStart, end)
        }

    /// ウィンドウ内での選択 index
    val japaneseSelectedIndexInWindow: Int
        get() = selectedJapaneseCandidateIndex - japaneseWindowStart

    // 中国語の打ちかけ（`ChineseComposer` の写し。Compose が見張るのはこちら）
    /// 打ちかけがあるか（声母だけ打った状態も含む）
    var chineseComposing: Boolean by mutableStateOf(false)
        private set
    /// 韵母待ちか（ビジュアライザは韵母表を出す）
    var chineseExpectingFinal: Boolean by mutableStateOf(false)
        private set
    /// 打ちかけの声母（韵母待ちのときだけ。零声母は空文字）
    var chinesePendingInitial: String? by mutableStateOf(null)
        private set
    /// 声調待ちか（注音のみ。ビジュアライザは声調の表を出す）
    var chineseExpectingTone: Boolean by mutableStateOf(false)
        private set
    /// 声調を待っている音節（注音のみ。PinyinIME の綴り）
    var chinesePendingSyllable: String? by mutableStateOf(null)
        private set
    var chineseVisibleCandidates: List<String> by mutableStateOf(emptyList())
        private set
    var chineseSelectedInWindow: Int by mutableStateOf(0)
        private set
    var chinesePageCount: Int by mutableStateOf(0)
        private set
    var chinesePageIndex: Int by mutableStateOf(0)
        private set
    /// 部分確定した字数。候補の札は打ちかけのこの字数ぶん後ろ（確定していない所の頭）に出す
    var chineseFixedLen: Int by mutableStateOf(0)
        private set

    // MARK: - 打ちかけと候補の札（言語をまたいだ見え方）

    /// 入力欄に打ちかけ（composing）があるか。★IME はこれで composing を続けるか決める
    val isComposing: Boolean
        get() = hiraganaBuffer.isNotEmpty() || isConverting || chineseComposing

    /// 候補の札を出すか
    val popupVisible: Boolean
        get() = when {
            isChineseMode -> chineseComposing && chineseVisibleCandidates.isNotEmpty()
            else -> isConverting && japaneseCandidates.size > 1
        }

    /// 札に並べる候補（1 ページ分）
    val popupCandidates: List<String>
        get() = if (isChineseMode) chineseVisibleCandidates
        else visibleJapaneseCandidates.map { it.surface }

    val popupSelectedInWindow: Int
        get() = if (isChineseMode) chineseSelectedInWindow
        else japaneseSelectedIndexInWindow

    val popupPageCount: Int
        get() = if (isChineseMode) chinesePageCount else japanesePageCount

    val popupPageIndex: Int
        get() = if (isChineseMode) chinesePageIndex else japanesePageIndex

    /// 札を置く字の位置（打ちかけの先頭からの字数）。日本語 = 選んでいる文節の頭、
    /// 中国語 = 部分確定していない所の頭
    val popupAnchorOffset: Int
        get() = if (isChineseMode) chineseFixedLen
        else bunsetsuCandidates.take(focusedBunsetsuIndex).withIndex().sumOf { (i, cands) ->
            val idx = bunsetsuSelectedIndices.getOrNull(i) ?: 0
            cands.getOrNull(idx)?.surface?.length ?: 0
        }

    // ビジュアライザ用のボタン押下状態（UI が Compose で observe する）
    var btnLB: Boolean by mutableStateOf(false); private set
    var btnRB: Boolean by mutableStateOf(false); private set
    var btnLT: Boolean by mutableStateOf(false); private set
    var btnRT: Boolean by mutableStateOf(false); private set
    var btnLS: Boolean by mutableStateOf(false); private set
    var btnRS: Boolean by mutableStateOf(false); private set
    var btnX: Boolean by mutableStateOf(false); private set
    var btnY: Boolean by mutableStateOf(false); private set
    var btnA: Boolean by mutableStateOf(false); private set
    var btnB: Boolean by mutableStateOf(false); private set

    /// 左スティックの現在の傾倒方向（ビジュアライザ用）。
    /// Devanagari の varga latch は別途 [devaLsDir] で保持しているため、
    /// こちらは「いま物理的に倒しているか」のみを反映する。
    var lStickDir: StickDirection by mutableStateOf(StickDirection.NEUTRAL); private set
    /// 右スティックの現在の傾倒方向（ビジュアライザ用）。
    var rStickDir: StickDirection by mutableStateOf(StickDirection.NEUTRAL); private set

    enum class ActiveLayer { BASE, LB }

    enum class StickDirection { NEUTRAL, UP, DOWN, LEFT, RIGHT }

    /// Start ボタンでサイクルする言語。UI から書き換え可能（Compose observable）。
    /// 永続化は `GimeModeSettings` 側で行い、そのストアから pushed する想定。
    var enabledModes: List<GamepadInputMode> by mutableStateOf(GamepadInputMode.entries.toList())
        private set

    /// 有効モードリストを差し替える。現在モードが無効化された場合、
    /// 先頭のモードに自動遷移する（UI 上から「現在のモードを OFF」した時の救済）。
    fun updateEnabledModes(newList: List<GamepadInputMode>) {
        if (newList.isEmpty()) return
        enabledModes = newList
        if (currentMode !in newList) {
            if (isChineseMode) chineseCommitAll()
            currentMode = newList.first()
            // 切替時のリセット（Start ボタン切替と同じハウスキーピング）
            eagerChar = null
            koreanComposer.commit()
            patchimRollbackActive = false
            allReleasedSinceSyllable = true
            englishSmartCaps = false
            englishShiftNext = false
            englishCapsLock = false
            koreanJamoLock = false
            koreanSmartJamo = false
            resetJamoState()
            devanagariComposer.commit()
            devaNonVargaLayer = DevaNonVargaLayer.OFF
            prevDevaDpadDir = DevaDpadDir.NONE
            prevDevaFace = null
            breakCycles()
        }
    }

    // MARK: - コールバック

    var onDirectInsert: ((text: String, replaceCount: Int) -> Unit)? = null
    var onDeleteBackward: (() -> Unit)? = null
    var onCursorMove: ((offset: Int) -> Unit)? = null
    var onCursorMoveVertical: ((direction: Int) -> Unit)? = null
    /// 範囲選択（日本語の RT+LS）。選択の動く端を 1 字 / 1 行ずつ動かす（= Shift+矢印キー）
    var onSelectMove: ((offset: Int) -> Unit)? = null
    var onSelectMoveVertical: ((direction: Int) -> Unit)? = null
    /// 入力欄でいま選択している字（無ければ null か空）。選択中の LS↓ = 再変換で読む
    var onGetSelectedText: (() -> CharSequence?)? = null

    /// 入力欄に選択（範囲）があるか。IME の `onUpdateSelection` から [onSelectionChanged] で入る。
    /// ★ビジュアライザの札（LS↓ = 再変換）と、LS↓ をカーソル移動にするか再変換にするかの判断に使う
    var hasSelection: Boolean by mutableStateOf(false)
        private set

    fun onSelectionChanged(selected: Boolean) {
        if (hasSelection != selected) hasSelection = selected
    }

    /// 再変換中の元の表記。R3（取り消し）で**元の字に戻す**ために持つ（null = 通常の変換）
    private var reconvertOriginal: String? = null

    /// RT を範囲選択・文節の伸縮（RT+LS）に使ったか。★使ったら離しても「ん」を出さない
    ///   （editor-mock で「文書の端で選択を伸ばすと、選んだ字が『ん』に化ける」を踏んだ —— 動けたかどうかに
    ///   関わらず、向きを入れた時点で立てる）。RT の押下エッジでは消さず、離したときに消す
    private var rtUsedForSelection = false

    /// まだ適用していない文節の伸縮（先頭 = いま変換し直している分）
    private val pendingResizes = ArrayDeque<Int>()

    /// 再変換に入れる選択の長さの上限（字）。Mozc の 1 回の変換に収まる長さに留める
    private val RECONVERT_MAX = 64

    // MARK: - 出力の入口（句読点・RT の巡回を切る）

    /// RS↓ の句読点巡回と RT 単押しの巡回（ん → を → んを）を切る。
    ///
    /// ★窓は押すたびに延びるので、時間だけで「続けて押したか」を見ると、空白を出して字を
    ///   打ち、窓の中でもう一度 ↓ を押したときに 2 段目が発火して**いま打った字を食う**
    ///   （韓国語は 6 段あるので連打すると `』` まで走る。Higgins 実機で発覚）。
    /// ★**入れたあとに覚え直す**形 —— 句読点の経路（と RT 巡回の経路）だけが
    ///   生の `onDirectInsert` / 自前の時刻更新を持ち、それ以外の出力は下の `emit*` を
    ///   通って必ずここで切れる。呼ぶ場所を数え上げる形にすると、いつか 1 つ忘れる。
    private fun breakCycles() {
        rStickDownTapCount = 0
        rStickDownLastTime = 0
        rtCycleLastTime = 0
    }

    private fun emitInsert(text: String, replaceCount: Int) {
        breakCycles()
        onDirectInsert?.invoke(text, replaceCount)
    }

    private fun emitDelete() {
        breakCycles()
        onDeleteBackward?.invoke()
    }

    private fun emitCursor(offset: Int) {
        breakCycles()
        onCursorMove?.invoke(offset)
    }

    private fun emitCursorVertical(direction: Int) {
        breakCycles()
        onCursorMoveVertical?.invoke(direction)
    }

    private fun emitSelect(offset: Int) {
        breakCycles()
        onSelectMove?.invoke(offset)
    }

    private fun emitSelectVertical(direction: Int) {
        breakCycles()
        onSelectMoveVertical?.invoke(direction)
    }
    var onConfirmOrNewline: (() -> Unit)? = null
    /// LT 押下中の LS click で発火。Slack/Discord 等の「Ctrl+Enter で送信」用に IME 経由で
    /// Ctrl+Enter を host アプリへ送る想定。実装側で no-op にしてもよい。
    var onCtrlEnter: (() -> Unit)? = null
    var onConvert: (() -> Unit)? = null
    var onGetLastCharacter: (() -> Char?)? = null

    /// IME 向け: 現在の composing region を確定する合図。
    /// 下線を外してテキストはそのまま残すセマンティクス。
    /// Activity モード（ローカル TextField）では何もしなくて良い。
    var onFinalizeComposing: (() -> Unit)? = null

    // MARK: - Dependencies

    /// 日本語かな漢字変換エンジン。null の場合は変換無効（生かなのみ）。
    var japaneseConverter: JapaneseConverter? = null
    /// 非同期変換用のスコープ。MainActivity から注入する。
    var coroutineScope: CoroutineScope? = null
    private val koreanComposer = KoreanComposer()
    private val devanagariComposer = DevanagariComposer()

    /// 中国語（簡体）のピンイン → 漢字の変換エンジン。null なら簡体モードは打ちかけを作らない。
    /// 実機では `PinyinNative.engine(SIMPLIFIED)`、テストでは偽物を入れる
    var pinyinEngine: PinyinEngine? = null
        set(value) {
            field = value
            simplifiedComposer = value?.let { ChineseComposer(it) }
            syncChineseState()
        }
    private var simplifiedComposer: ChineseComposer? = null

    /// 注音（繁體）の変換エンジンと、候補の並べ替えに使う字の声調の表
    fun setZhuyinEngine(engine: PinyinEngine?, tones: Map<Char, Set<String>>?) {
        zhuyinComposer = engine?.let { ChineseComposer(it, zhuyin = true, tones = tones) }
        syncChineseState()
    }
    private var zhuyinComposer: ChineseComposer? = null

    /// いまのモードの打ちかけ（簡体 / 注音）
    private val chineseComposer: ChineseComposer?
        get() = if (currentMode == GamepadInputMode.ZHUYIN) zhuyinComposer else simplifiedComposer

    /// 中国語のモード（簡体・注音）か
    val isChineseMode: Boolean
        get() = currentMode == GamepadInputMode.CHINESE || currentMode == GamepadInputMode.ZHUYIN
    /// 入力欄に出している中国語の打ちかけの字数（差し替え用）
    private var chineseComposingLen: Int = 0
    /// 直前の打鍵の時刻（同時押しの差し替え用）
    private var chineseStrikeTime: Long = 0

    // MARK: - Private State

    private val stickThreshold: Float = 0.5f
    // トリガー（LT/RT）はヒステリシスを持たせる。
    // アナログ値が閾値付近で揺れたときに press/release が連続発火するのを防ぐ
    private val triggerPressThreshold: Float = 0.5f
    private val triggerReleaseThreshold: Float = 0.15f
    // LT+RT=っ 出力後「ん」発火を抑止する時間（ms）。RT のジッター・バウンド対策
    private val nBlockAfterTsu: Long = 300L
    // LS クリックの debounce。DualSense 等の機械式スティックボタンは
    // Bluetooth 経由でチャタリングが起きやすく、単押しが 2 回の落ちエッジとして
    // 観測されることがある。この時間内の 2 回目以降の立ち下がりは無視する。
    // 当初 120ms で導入したが実機で 2 度押し化が頻発するため 250ms に拡張。
    // 意図的な double-tap には LS を使っていないので副作用なし。
    private val lsDebounceMs: Long = 250L
    // 右スティック↓エッジの debounce。アナログスティックを「中立 ↔ 下倒し」境界で
    // 振動させると、ハード/OS レベルで多重エッジが観測されて rStickDownTapCount が
    // 意図せず急増し、句読点サイクル（、→。→ スペース。2 打目以降は直前の文字を
    // 削除して差し替えるため誤爆が目立つ）が暴走する。前回採用した RS↓ エッジから
    // この時間内の再エッジは無視する。意図的な再タップは rStickTapWindow(700ms) 前提で
    // 十分間隔が空くため副作用なし。
    private val rsDownDebounceMs: Long = 80L
    private val chordWindow: Long = 300L  // ms
    private val doubleTapWindow: Long = 400L
    private val rStickTapWindow: Long = 700L  // アナログスティック往復分を考慮して広め
    private val longPressThreshold: Long = 500L

    // 日本語 eager output
    private var eagerChar: String? = null
    private var eagerCharLen: Int = 0
    private var eagerTime: Long = 0

    private var prevRow: Int = 0
    private var prevVowel: VowelButton? = null
    private var prevConsonantCount: Int = 0

    // トリガー状態
    private var rtDuringLT = false
    private var rtUsed = false
    /// LT+LS click で Ctrl+Enter を発火したフレーム以降、LT release 側の後処理
    /// （拗音後置/Smart Caps/ㅇ받침 等）を抑止するためのフラグ。LT release で消費。
    private var ltConsumedByCtrlEnter = false
    // 「っ」出力後に「ん」発火を抑止する期限（uptimeMillis）
    private var nBlockUntil: Long = 0
    private var prevLT = false
    private var prevRT = false

    // LS 立ち下がりエッジの最終発火時刻（チャタリング除去用）
    private var lastLsEdgeTime: Long = 0

    // 右スティック
    private var rStickDownLastTime: Long = 0
    private var rStickDownTapCount: Int = 0
    /// RT 単押しの巡回（ん → を → んを → ん）。前の出力を**差し替える**形。
    /// 「んを」はあるが「をん」は無い、という日本語の事実に対応した巡回。
    /// 別入力が入ったら切れる（`breakCycles()`）。窓は RS↓ と同じ `doubleTapWindow`。
    private val rtCycleChars = listOf("ん", "を", "んを")
    private var rtCycleIndex: Int = 0
    private var rtCycleLastTime: Long = 0
    // RS↓ debounce 用: 最後に採用した RS↓ 立ち上がりエッジの時刻
    private var lastRsDownEdgeTime: Long = 0
    private var prevRStickUp = false
    private var prevRStickDown = false
    private var prevRStickLeft = false
    private var prevRStickRight = false

    // 左スティック
    private var prevLStickUp = false
    private var prevLStickDown = false
    private var prevLStickLeft = false
    private var prevLStickRight = false

    // ボタン前回状態
    private var prevRB = false
    private var prevLB = false
    private var prevDpadUp = false
    private var prevDpadDown = false
    private var prevDpadLeft = false
    private var prevDpadRight = false
    private var prevBack = false
    private var prevStart = false
    private var prevLS = false
    private var prevRS = false
    private var startBackComboFired = false

    // 英語モード内部
    private var englishLTHolding = false
    private var lastLTReleaseTime: Long = 0
    private var ltPressTime: Long = 0

    // 韓国語モード内部
    private var allReleasedSinceSyllable = true
    private var patchimRollbackCoda: Int? = null
    private var patchimRollbackActive = false

    // 韓国語 LT 長押し・2連続タップ検出（英語モードと対称）
    private var koreanLTHolding = false
    private var koreanLTPressTime: Long = 0
    private var lastKoreanLTReleaseTime: Long = 0
    // LT 押下時点で ㅇ받침 条件を満たしていたか。LT 保持中に他ボタンが絡んだら破棄
    private var koreanLTShortTapEligible = false

    // 자모 모드内部: 直前 emit した jamo（右スティック → の連打用 + ↑ のサイクル用）
    private var lastJamoText: String? = null
    // 直前 emit が子音ならその onset index、母音なら null
    private var lastJamoOnsetIndex: Int? = null
    // 子音 chord の eager output + chord window refine 用
    private var jamoEagerText: String? = null
    private var jamoEagerLen: Int = 0
    private var jamoEagerTime: Long = 0
    // LB 単独押下中フラグ。LB を「修飾子」として扱うため、LB press edge では
    // 即時 emit せず、このフラグを立てて D-pad 方向入力を待つ。
    // - D-pad 方向エッジが来たら: フラグ解除、D-pad 側で row(LB 込み) を emit
    // - LB release edge で立ったままなら: そこで ㅁ (row 5) を emit
    private var jamoLbOnlyPending: Boolean = false

    // Devanagari 内部状態
    /// D-pad 前回方向（devanagari の stop 変化検知用）
    private var prevDevaDpadDir: DevaDpadDir = DevaDpadDir.NONE
    /// 前回のフェイスボタン（母音エッジ検出）
    private var prevDevaFace: VowelButton? = null
    /// LS の前回物理方向（edge 検出用）
    private var prevDevaRawLsDir: DevaLsDirection = DevaLsDirection.NEUTRAL
    /// RT 押下中にカーソル移動を発火したか（release 時に halant を抑止するフラグ）
    private var devaRtUsedForCursor: Boolean = false
    /// LS 押し込み (lsClick) の前回状態は既存の prevLS を使用

    // MARK: - 現在のスナップショット（イベント間で状態を保持）
    private var currentSnapshot = GamepadSnapshot()

    // 前回処理時の「決定に影響する」状態。MotionEvent のノイズで再処理しないために比較に使う
    private var lastRelevantBits: Int = 0

    // MARK: - Public API

    /// コントローラー接続時に呼ぶ
    fun onGamepadConnected(name: String) {
        gamepadName = name
        isConnected = true
    }

    /// コントローラー切断時に呼ぶ
    fun onGamepadDisconnected() {
        gamepadName = null
        isConnected = false
        lastRelevantBits = 0
    }

    /// 決定に影響するボタン・方向・トリガーのビットを1つの Int にパック
    private fun computeRelevantBits(gp: GamepadSnapshot): Int {
        val rsX = gp.rightStickX
        val rsY = gp.rightStickY
        val lsX = gp.leftStickX
        val lsY = gp.leftStickY
        val rsAbsX = kotlin.math.abs(rsX)
        val rsAbsY = kotlin.math.abs(rsY)
        val lsAbsX = kotlin.math.abs(lsX)
        val lsAbsY = kotlin.math.abs(lsY)
        val rsDom = maxOf(rsAbsX, rsAbsY) > stickThreshold
        val lsDom = maxOf(lsAbsX, lsAbsY) > stickThreshold
        var bits = 0
        if (gp.dpadUp) bits = bits or (1 shl 0)
        if (gp.dpadDown) bits = bits or (1 shl 1)
        if (gp.dpadLeft) bits = bits or (1 shl 2)
        if (gp.dpadRight) bits = bits or (1 shl 3)
        if (gp.buttonA) bits = bits or (1 shl 4)
        if (gp.buttonB) bits = bits or (1 shl 5)
        if (gp.buttonX) bits = bits or (1 shl 6)
        if (gp.buttonY) bits = bits or (1 shl 7)
        if (gp.lb) bits = bits or (1 shl 8)
        if (gp.rb) bits = bits or (1 shl 9)
        // LT/RT はヒステリシスの release 閾値を使って bits 化する。
        // 0.15〜0.5 の帯で値が変わる遷移も検知して handleSnapshot に渡すため。
        // （0.5 単一閾値だと handleSnapshot 側の release edge 0.15 を取りこぼす）
        if (gp.ltValue > triggerReleaseThreshold) bits = bits or (1 shl 10)
        if (gp.rtValue > triggerReleaseThreshold) bits = bits or (1 shl 11)
        if (gp.start) bits = bits or (1 shl 12)
        if (gp.back) bits = bits or (1 shl 13)
        if (gp.lsClick) bits = bits or (1 shl 14)
        if (gp.rsClick) bits = bits or (1 shl 15)
        if (rsDom && rsAbsY >= rsAbsX && rsY < 0) bits = bits or (1 shl 16)  // rStickUp
        if (rsDom && rsAbsY >= rsAbsX && rsY > 0) bits = bits or (1 shl 17)  // rStickDown
        if (rsDom && rsAbsX > rsAbsY && rsX < 0) bits = bits or (1 shl 18)   // rStickLeft
        if (rsDom && rsAbsX > rsAbsY && rsX > 0) bits = bits or (1 shl 19)   // rStickRight
        if (lsDom && lsAbsY >= lsAbsX && lsY < 0) bits = bits or (1 shl 20)  // lStickUp
        if (lsDom && lsAbsY >= lsAbsX && lsY > 0) bits = bits or (1 shl 21)  // lStickDown
        if (lsDom && lsAbsX > lsAbsY && lsX < 0) bits = bits or (1 shl 22)   // lStickLeft
        if (lsDom && lsAbsX > lsAbsY && lsX > 0) bits = bits or (1 shl 23)   // lStickRight
        return bits
    }

    /// スナップショットを更新して処理する（KeyEvent / MotionEvent から呼ばれる）
    ///
    /// `now` は単調増加の時刻（ms）。実機では既定値の `SystemClock.uptimeMillis()` を使い、
    /// テストでは時刻を明示して渡す（chord 窓・多段タップ・debounce を決定的に再現するため）。
    fun updateSnapshot(snapshot: GamepadSnapshot, now: Long = SystemClock.uptimeMillis()) {
        val newBits = computeRelevantBits(snapshot)
        // 決定に影響しない変化（アナログ軸の軽微なノイズ等）は早期リターン。
        // ただし LT 長押し判定が進行中のときは時間経過を拾うため処理を続行。
        // 英語・韓国語いずれかの LT-hold が走っていれば閾値判定のために通す。
        val longPressPending = (englishLTHolding || koreanLTHolding) &&
            snapshot.ltValue > triggerReleaseThreshold
        if (newBits == lastRelevantBits && !longPressPending) {
            currentSnapshot = snapshot
            updateVisualState(snapshot)
            return
        }
        lastRelevantBits = newBits
        currentSnapshot = snapshot
        updateVisualState(snapshot)
        handleSnapshot(snapshot, now)
    }

    /// ビジュアライザ用のボタン押下状態を最新化する
    private fun updateVisualState(gp: GamepadSnapshot) {
        btnLB = gp.lb
        btnRB = gp.rb
        btnLT = gp.ltValue > triggerPressThreshold
        btnRT = gp.rtValue > triggerPressThreshold
        btnLS = gp.lsClick
        btnRS = gp.rsClick
        btnX = gp.buttonX
        btnY = gp.buttonY
        btnA = gp.buttonA
        btnB = gp.buttonB
    }

    // MARK: - メイン入力処理

    private fun handleSnapshot(gp: GamepadSnapshot, now: Long) {

        val consonant = ConsonantState(
            dpadUp = gp.dpadUp,
            dpadDown = gp.dpadDown,
            dpadLeft = gp.dpadLeft,
            dpadRight = gp.dpadRight,
            lb = gp.lb,
        )
        val vowel = resolveVowel(gp)
        val vowelNow = vowel != null
        // ヒステリシス: 押下判定は 0.5 超え、離し判定は 0.25 未満
        val ltNow = if (prevLT) gp.ltValue > triggerReleaseThreshold
                    else gp.ltValue > triggerPressThreshold
        val rtNow = if (prevRT) gp.rtValue > triggerReleaseThreshold
                    else gp.rtValue > triggerPressThreshold
        val lbNow = gp.lb

        // 新しい LT press edge ではモード共通で ltConsumedByCtrlEnter をクリアする。
        // Devanagari/Chinese など LT release で flag を消費しないモードを経由したあとの
        // stale 抑止を防ぐ。各モード固有の LT release handler 側でも reset しているが、
        // ここでの reset が安全網となる。
        if (ltNow && !prevLT) {
            ltConsumedByCtrlEnter = false
        }

        val row = resolveConsonantRow(consonant)

        // 右スティック方向
        val rsX = gp.rightStickX
        val rsY = gp.rightStickY
        val rsAbsX = kotlin.math.abs(rsX)
        val rsAbsY = kotlin.math.abs(rsY)
        val rsDominant = maxOf(rsAbsX, rsAbsY) > stickThreshold
        val rStickRight = rsDominant && rsAbsX > rsAbsY && rsX > 0
        val rStickLeft = rsDominant && rsAbsX > rsAbsY && rsX < 0
        // Android Y軸は逆（上が負）
        val rStickUp = rsDominant && rsAbsY >= rsAbsX && rsY < 0
        val rStickDown = rsDominant && rsAbsY >= rsAbsX && rsY > 0

        // 左スティック方向
        val lsX = gp.leftStickX
        val lsY = gp.leftStickY
        val lsAbsX = kotlin.math.abs(lsX)
        val lsAbsY = kotlin.math.abs(lsY)
        val lsDominant = maxOf(lsAbsX, lsAbsY) > stickThreshold
        val lStickRight = lsDominant && lsAbsX > lsAbsY && lsX > 0
        val lStickLeft = lsDominant && lsAbsX > lsAbsY && lsX < 0
        val lStickUp = lsDominant && lsAbsY >= lsAbsX && lsY < 0
        val lStickDown = lsDominant && lsAbsY >= lsAbsX && lsY > 0

        // --- UI 状態更新（D-pad 表示用の最小限のみ）---
        if (activeRow != row) activeRow = row
        val newLayer = if (lbNow) ActiveLayer.LB else ActiveLayer.BASE
        if (activeLayer != newLayer) activeLayer = newLayer

        val newLsDir = when {
            lStickUp -> StickDirection.UP
            lStickDown -> StickDirection.DOWN
            lStickLeft -> StickDirection.LEFT
            lStickRight -> StickDirection.RIGHT
            else -> StickDirection.NEUTRAL
        }
        if (lStickDir != newLsDir) lStickDir = newLsDir
        val newRsDir = when {
            rStickUp -> StickDirection.UP
            rStickDown -> StickDirection.DOWN
            rStickLeft -> StickDirection.LEFT
            rStickRight -> StickDirection.RIGHT
            else -> StickDirection.NEUTRAL
        }
        if (rStickDir != newRsDir) rStickDir = newRsDir

        // --- Start / Back ボタン ---
        val startEdge = gp.start && !prevStart
        val backEdge = gp.back && !prevBack

        // Start+Back 同時押し
        if (gp.start && gp.back && !startBackComboFired) {
            startBackComboFired = true
        }
        if (!gp.start && !gp.back) {
            startBackComboFired = false
        }

        // Start: モード切替
        if (startEdge && !gp.back) {
            // 日本語変換中はモード切替時に確定
            if (currentMode == GamepadInputMode.JAPANESE) {
                resetComposingState()
            }
            // 中国語の打ちかけは文全体（候補 0）で確定する。★ピンインのまま残さない
            if (isChineseMode) chineseCommitAll()
            currentMode = currentMode.next(enabledModes)
            // モード切替時にリセット
            eagerChar = null
            koreanComposer.commit()
            patchimRollbackActive = false
            allReleasedSinceSyllable = true
            // 英語モードの状態もリセット
            englishSmartCaps = false
            englishShiftNext = false
            englishCapsLock = false
            // 韓国語 자모 モードもリセット
            koreanJamoLock = false
            koreanSmartJamo = false
            resetJamoState()
            // Devanagari もリセット
            devanagariComposer.commit()
            devaNonVargaLayer = DevaNonVargaLayer.OFF
            devaLsDir = DevaLsDirection.NEUTRAL
            prevDevaDpadDir = DevaDpadDir.NONE
            prevDevaFace = null
            prevDevaRawLsDir = DevaLsDirection.NEUTRAL
            // rStickDown 多段タップ・RT 巡回もリセット
            breakCycles()
        }

        // Back: 操作モード切替
        if (backEdge && !gp.start) {
            operationMode = when (operationMode) {
                GamepadOperationMode.NORMAL -> GamepadOperationMode.TEXT_OPERATION
                GamepadOperationMode.TEXT_OPERATION -> GamepadOperationMode.NORMAL
            }
        }

        // --- 右スティック ← : 削除（韓国語は合成状態を確定）---
        if (rStickLeft && !prevRStickLeft) {
            run {
                // 日本語変換中は変換をキャンセル、バッファ末尾を削る
                if (currentMode == GamepadInputMode.JAPANESE) {
                    if (isConverting) {
                        cancelConversion()
                    } else if (hiraganaBuffer.isNotEmpty()) {
                        hiraganaBuffer = hiraganaBuffer.dropLast(1)
                        emitDelete()
                    } else {
                        emitDelete()
                    }
                } else if (currentMode == GamepadInputMode.KOREAN) {
                    // 韓国語: 合成中の字を削除する場合、合成状態もクリアしないと
                    // 残ったバッファで次の入力が誤って合成される。
                    // 자모 모드中の削除は Smart Jamo を解除しつつ連打基準もリセット。
                    commitKoreanComposer()
                    releaseKoreanSmartJamo()
                    resetJamoState()
                    emitDelete()
                } else if (currentMode == GamepadInputMode.DEVANAGARI) {
                    // Devanagari: composer の buffer を 1 文字 backspace し
                    // 表示も 1 文字削除。composer backspace が state を再計算する。
                    val out = devanagariComposer.backspace()
                    if (out != null) {
                        emitInsert(out.text, out.replaceCount)
                    } else {
                        emitDelete()
                    }
                } else if (isChineseMode) {
                    // 中国語: 打ちかけがあれば 1 打戻す（部分確定があれば先にそれを 1 つ戻す）
                    if (chineseComposer?.backspace() == true) chineseUpdateComposing() else emitDelete()
                } else {
                    emitDelete()
                }
            }
        }

        // --- 右スティック ↓ : 言語別の句読点サイクル ---
        // アナログスティックのチャタリング対策として rsDownDebounceMs 以内の再エッジは無視する。
        if (rStickDown && !prevRStickDown && now >= lastRsDownEdgeTime + rsDownDebounceMs) {
            lastRsDownEdgeTime = now
            run {
                // 言語別の前処理（iOS と同一）
                when (currentMode) {
                    GamepadInputMode.KOREAN -> {
                        // 合成中の音節を確定して状態リセット
                        koreanComposer.commit()
                    }
                    GamepadInputMode.ENGLISH -> {
                        // smart caps を解除（句読点後の自動大文字化を無効化）
                        englishSmartCaps = false
                    }
                    GamepadInputMode.DEVANAGARI -> {
                        // cluster を確定して next input を新 cluster として扱う
                        devanagariComposer.commit()
                    }
                    else -> {}
                }

                val elapsed = now - rStickDownLastTime
                if (elapsed < rStickTapWindow) {
                    rStickDownTapCount++
                } else {
                    rStickDownTapCount = 1
                }
                rStickDownLastTime = now

                // 言語別のサイクル（iOS と同一）
                when (currentMode) {
                    GamepadInputMode.JAPANESE -> {
                        // 句読点サイクル前に composing を自動確定（句読点は文節境界のため）
                        if (rStickDownTapCount == 1 && (isConverting || hiraganaBuffer.isNotEmpty())) {
                            onFinalizeComposing?.invoke()
                            resetComposingState()
                        }
                        when (rStickDownTapCount) {
                            // 、 → 。 → スペース
                            1 -> onDirectInsert?.invoke("、", 0)
                            2 -> onDirectInsert?.invoke("。", 1)
                            else -> {
                                // ★全角空白（Higgins に合わせた。日本語の文中に置くのは全角）
                                onDirectInsert?.invoke("\u3000", 1)
                                rStickDownTapCount = 0
                                rStickDownLastTime = 0
                            }
                        }
                    }
                    GamepadInputMode.ENGLISH -> when (rStickDownTapCount) {
                        // space → . → ,
                        1 -> onDirectInsert?.invoke(" ", 0)
                        2 -> onDirectInsert?.invoke(".", 1)
                        else -> {
                            onDirectInsert?.invoke(",", 1)
                            rStickDownTapCount = 0
                            rStickDownLastTime = 0
                        }
                    }
                    GamepadInputMode.KOREAN -> {
                        // 句読点やスペースの前に合成中の音節を確定。
                        // 자모 모드の Smart Jamo はここで自動解除（連打の流れを断つ）
                        commitKoreanComposer()
                        releaseKoreanSmartJamo()
                        resetJamoState()
                        when (rStickDownTapCount) {
                            // space → . → ? → , → 『 → 』（Higgins に合わせた 6 段）
                            1 -> onDirectInsert?.invoke(" ", 0)
                            2 -> onDirectInsert?.invoke(".", 1)
                            3 -> onDirectInsert?.invoke("?", 1)
                            4 -> onDirectInsert?.invoke(",", 1)
                            5 -> onDirectInsert?.invoke("『", 1)
                            else -> {
                                onDirectInsert?.invoke("』", 1)
                                rStickDownTapCount = 0
                                rStickDownLastTime = 0
                            }
                        }
                    }
                    GamepadInputMode.DEVANAGARI -> when (rStickDownTapCount) {
                        // Devanagari: ␣ → । (danda) → , → ॥ (double danda)（Higgins に合わせた）
                        1 -> onDirectInsert?.invoke(" ", 0)
                        2 -> onDirectInsert?.invoke("।", 1)
                        3 -> onDirectInsert?.invoke(",", 1)
                        else -> {
                            onDirectInsert?.invoke("॥", 1)
                            rStickDownTapCount = 0
                            rStickDownLastTime = 0
                        }
                    }
                    GamepadInputMode.CHINESE, GamepadInputMode.ZHUYIN -> {
                        // 句読点は文の区切りなので、打ちかけを文全体で確定してから出す。
                        // ★確定は字を送る（emitInsert）ので巡回が切れる（breakCycles）—— 数えたばかりの
                        //   回数が 0 に戻り、最後の段（！で 1 字差し替え）に落ちて確定した字を食う
                        //   （ゴールデンで発見）。確定のあとで回数と時刻を戻す
                        if (rStickDownTapCount == 1 && chineseComposing) {
                            chineseCommitAll()
                            rStickDownTapCount = 1
                            rStickDownLastTime = now
                        }
                        when (rStickDownTapCount) {
                            // ， → 。 → ？ → ！（全角。中国語の文中に置くのは全角）
                            1 -> onDirectInsert?.invoke("，", 0)
                            2 -> onDirectInsert?.invoke("。", 1)
                            3 -> onDirectInsert?.invoke("？", 1)
                            else -> {
                                onDirectInsert?.invoke("！", 1)
                                rStickDownTapCount = 0
                                rStickDownLastTime = 0
                            }
                        }
                    }
                }
            }
        }

        // --- 左スティック: 日本語変換/カーソル移動 ---
        val inJapanese = currentMode == GamepadInputMode.JAPANESE
        val lsEdge = (lStickLeft && !prevLStickLeft) || (lStickRight && !prevLStickRight) ||
            (lStickUp && !prevLStickUp) || (lStickDown && !prevLStickDown)
        when {
            isChineseMode && chineseComposing -> {
                // 中国語の打ちかけ中: 上下で候補、左右でページ（カーソルは動かさない）
                val c = chineseComposer
                if (c != null) {
                    var moved = false
                    if (lStickDown && !prevLStickDown) { c.moveSelection(+1); moved = true }
                    if (lStickUp && !prevLStickUp) { c.moveSelection(-1); moved = true }
                    if (lStickLeft && !prevLStickLeft) { c.movePage(-1); moved = true }
                    if (lStickRight && !prevLStickRight) { c.movePage(+1); moved = true }
                    if (moved) syncChineseState()
                }
            }
            inJapanese && isConverting -> {
                // 変換中: 上下で候補サイクル、左右でフォーカス文節切替
                if (lStickDown && !prevLStickDown) cycleCandidate(+1)
                if (lStickUp && !prevLStickUp) cycleCandidate(-1)
                if (rtNow) {
                    // RT+←→ = 選んでいる文節を縮める・伸ばす（PC の Shift+←→。へちま・Higgins と同じ）
                    // ★RT を離しても「ん」を出さない（出すと変換が確定してしまう）。↑↓ だけのときも同じ
                    if (lsEdge) rtUsedForSelection = true
                    if (lStickLeft && !prevLStickLeft) resizeBunsetsu(-1)
                    if (lStickRight && !prevLStickRight) resizeBunsetsu(+1)
                } else {
                    if (lStickLeft && !prevLStickLeft) focusPrevBunsetsu()
                    if (lStickRight && !prevLStickRight) focusNextBunsetsu()
                }
            }
            inJapanese && rtNow && lsEdge -> {
                // RT+LS: 範囲選択（←→ = 1 字・↑↓ = 1 行）。★editor-mock と同じ割り当て
                // ★選択に入るときは未確定を確定する（範囲を 2 つ同時に持たない）
                if (hiraganaBuffer.isNotEmpty()) {
                    onFinalizeComposing?.invoke()
                    resetComposingState()
                }
                rtUsedForSelection = true
                if (lStickLeft && !prevLStickLeft) emitSelect(-1)
                if (lStickRight && !prevLStickRight) emitSelect(1)
                if (lStickUp && !prevLStickUp) emitSelectVertical(-1)
                if (lStickDown && !prevLStickDown) emitSelectVertical(1)
            }
            inJapanese && hiraganaBuffer.isNotEmpty() -> {
                // 未変換バッファあり: 下で変換開始、上は no-op、左右はバッファ確定してからカーソル移動
                if (lStickDown && !prevLStickDown) startConversion()
                if ((lStickLeft && !prevLStickLeft) || (lStickRight && !prevLStickRight)) {
                    resetComposingState()
                    if (lStickLeft && !prevLStickLeft) emitCursor(-1)
                    if (lStickRight && !prevLStickRight) emitCursor(1)
                }
            }
            else -> {
                // カーソル移動の前に韓国語の合成状態を確定 + Smart Jamo 解除
                val anyLStickEdge = (lStickLeft && !prevLStickLeft) ||
                    (lStickRight && !prevLStickRight) ||
                    (lStickUp && !prevLStickUp) ||
                    (lStickDown && !prevLStickDown)
                if (anyLStickEdge) {
                    if (currentMode == GamepadInputMode.KOREAN) {
                        commitKoreanComposer()
                        releaseKoreanSmartJamo()
                        resetJamoState()
                    }
                }
                // Devanagari モードでは LS 方向は varga 選択に使うので、カーソル移動には使わない。
                // LS 方向入力時はカーソル移動をスキップ（何もしない）。
                if (currentMode != GamepadInputMode.DEVANAGARI) {
                    if (lStickLeft && !prevLStickLeft) emitCursor(-1)
                    if (lStickRight && !prevLStickRight) emitCursor(1)
                    if (lStickUp && !prevLStickUp) emitCursorVertical(-1)
                    if (lStickDown && !prevLStickDown) {
                        // 日本語で選択があれば LS↓ = 再変換（editor-mock と同じ）。それ以外はカーソル下
                        if (!(inJapanese && hasSelection && startReconversion())) emitCursorVertical(1)
                    }
                }
            }
        }

        // --- モード別入力処理 ---
        when (currentMode) {
            GamepadInputMode.JAPANESE -> handleJapaneseInput(gp, row, vowel, ltNow, rtNow, rStickUp, rStickRight, now)
            GamepadInputMode.ENGLISH -> handleEnglishInput(gp, row, vowel, ltNow, rtNow, rStickUp, rStickRight, now)
            GamepadInputMode.KOREAN -> handleKoreanInput(gp, row, vowel, ltNow, rtNow, rStickUp, rStickRight, now)
            GamepadInputMode.DEVANAGARI -> handleDevanagariInput(
                gp, ltNow, rtNow,
                rStickUp, rStickDown, rStickLeft, rStickRight,
                lStickUp, lStickDown, lStickLeft, lStickRight,
                now,
            )
            GamepadInputMode.CHINESE, GamepadInputMode.ZHUYIN ->
                handleChineseInput(gp, row, vowel, rtNow, rStickRight, now)
        }

        // --- LS クリック: 確定/改行（日本語変換中は確定）---
        // DualSense 等のチャタリング対策として lsDebounceMs 以内の再落ちエッジは無視する。
        if (prevLS && !gp.lsClick && now >= lastLsEdgeTime + lsDebounceMs) {
            lastLsEdgeTime = now
            // LT 押下中の LS click = Ctrl+Enter（Slack/Discord 等の「送信」用、お試し実装）。
            // composing 中はまず確定してから Ctrl+Enter を送る。LT release 側の後処理は
            // ltConsumedByCtrlEnter で抑止する。Devanagari の RT+LS click（改行）と
            // 衝突しないよう、RT 同時押し時は通常経路に戻す。
            val ctrlEnterRequested = gp.ltValue > triggerPressThreshold &&
                    !(currentMode == GamepadInputMode.DEVANAGARI && gp.rtValue > triggerPressThreshold)
            if (ctrlEnterRequested) {
                when {
                    currentMode == GamepadInputMode.JAPANESE && isConverting -> commitConversion()
                    currentMode == GamepadInputMode.JAPANESE && hiraganaBuffer.isNotEmpty() -> resetComposingState()
                    currentMode == GamepadInputMode.KOREAN -> {
                        commitKoreanComposer()
                        releaseKoreanSmartJamo()
                        resetJamoState()
                    }
                    isChineseMode && chineseComposing -> chineseCommitAll()
                }
                onCtrlEnter?.invoke()
                ltConsumedByCtrlEnter = true
            } else when {
                currentMode == GamepadInputMode.JAPANESE && isConverting -> {
                    commitConversion()
                }
                currentMode == GamepadInputMode.JAPANESE && hiraganaBuffer.isNotEmpty() -> {
                    // 変換未発動で LS が押された = ひらがなをそのまま確定
                    resetComposingState()
                }
                isChineseMode && chineseComposing -> {
                    // 選んでいる候補で確定。文全体が決まったら入力欄へ、途中までなら残りを続ける
                    val c = chineseComposer
                    val text = c?.commitSelected()
                    if (text != null) chineseFinish(text) else chineseUpdateComposing()
                }
                currentMode == GamepadInputMode.DEVANAGARI -> {
                    if (gp.rtValue > triggerPressThreshold) {
                        // RT 押下中の LS click = 改行。
                        // RT+LS 方向はカーソル移動、RT+LS click はその拡張で改行を割当。
                        // RT 解放時の halant 発火は `devaRtUsedForCursor` で抑止。
                        onConfirmOrNewline?.invoke()
                        devaRtUsedForCursor = true
                    } else {
                        // 通常: 非 varga サブレイヤーを巡回。
                        // 注意: composer は commit しない。cluster 途中で子音クラスを
                        // 切替える必要がある（例: स्त्य = sibilant → varga → semivowel）
                        // ので、halant 自動挿入を効かせるには state 保持が必須。
                        devaNonVargaLayer = when (devaNonVargaLayer) {
                            DevaNonVargaLayer.OFF -> DevaNonVargaLayer.SEMIVOWEL
                            DevaNonVargaLayer.SEMIVOWEL -> DevaNonVargaLayer.SIBILANT
                            DevaNonVargaLayer.SIBILANT -> DevaNonVargaLayer.OFF
                        }
                        // L3 click は LS 状態のリセットを兼ねる: トグル前後で latch が
                        // 温存されると「押し込み中に傾けた方向が次の click まで残る」
                        // 「傾けた状態で 2 回 click すると latch だけ残る」等が起きて
                        // 直感に反するため、毎 click で NEUTRAL に戻す。
                        // prevDevaRawLsDir は触らない（押し込み中に LS を傾けっぱなしの
                        // 場合、リセット直後に同方向で再 latch されてしまうため）。
                        devaLsDir = DevaLsDirection.NEUTRAL
                    }
                }
                else -> {
                    // 改行の前に韓国語の合成状態を確定 + Smart Jamo 解除
                    if (currentMode == GamepadInputMode.KOREAN) {
                        commitKoreanComposer()
                        releaseKoreanSmartJamo()
                        resetJamoState()
                    }
                    onConfirmOrNewline?.invoke()
                }
            }
        }

        // --- RS クリック: composing 全削除（日本語）---
        if (prevRS && !gp.rsClick) {
            when {
                currentMode == GamepadInputMode.JAPANESE && isConverting -> {
                    // 変換中: 表示中の surface を全削除 + composing リセット
                    // ★再変換なら元の表記に戻す（消さない）
                    restoreOrClear(currentCandidateLength)
                }
                currentMode == GamepadInputMode.JAPANESE && hiraganaBuffer.isNotEmpty() -> {
                    // 未変換: テキストフィールド上の原かなも全削除（再変換から戻したよみなら元の表記に戻す）
                    restoreOrClear(hiraganaBuffer.length)
                }
                isChineseMode && chineseComposing -> {
                    // 打ちかけ（ピンイン・部分確定した字とも）を全部捨てる
                    chineseComposer?.cancel()
                    chineseFinish("")
                }
            }
        }

        // --- 前回状態を保存 ---
        prevRow = row
        prevVowel = vowel
        prevLT = ltNow
        prevRT = rtNow
        prevRB = gp.rb
        prevLB = gp.lb
        prevDpadUp = gp.dpadUp
        prevDpadDown = gp.dpadDown
        prevDpadLeft = gp.dpadLeft
        prevDpadRight = gp.dpadRight
        prevRStickUp = rStickUp
        prevRStickDown = rStickDown
        prevRStickLeft = rStickLeft
        prevRStickRight = rStickRight
        prevLStickUp = lStickUp
        prevLStickDown = lStickDown
        prevLStickLeft = lStickLeft
        prevLStickRight = lStickRight
        prevBack = gp.back
        prevStart = gp.start
        prevLS = gp.lsClick
        prevRS = gp.rsClick
    }

    // MARK: - 母音解決

    private fun resolveVowel(gp: GamepadSnapshot): VowelButton? {
        // RB = あ段、フェイスボタン = い/う/え/お段
        if (gp.rb) return VowelButton.A
        if (gp.buttonX) return VowelButton.I
        if (gp.buttonY) return VowelButton.U
        if (gp.buttonB) return VowelButton.E
        if (gp.buttonA) return VowelButton.O
        return null
    }


    // MARK: - 日本語入力

    private fun handleJapaneseInput(
        gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
        ltNow: Boolean, rtNow: Boolean, rStickUp: Boolean, rStickRight: Boolean, now: Long,
    ) {
        val vowelNow = vowel != null

        // 子音ボタンのカウント
        val consonantCount = listOf(gp.dpadUp, gp.dpadDown, gp.dpadLeft, gp.dpadRight, gp.lb)
            .count { it }

        // --- chord: 子音+母音同時押し → かな入力 ---
        //
        // 前提: D-pad 同士（←↑→↓）とフェイスボタン同士（X/Y/B/A）は
        // それぞれ物理的に排他（同時押ししない）。
        // この前提のもと、within-family の切り替え（D-pad 方向変更 or
        // 母音変更）は「前を離して次を押した」= 別々の文字として追記。
        // chord window による置換が発動するのは、異ファミリー要素が
        // 後から追加された場合（例: 母音先行 → D-pad 追加）のみ。
        if (vowelNow) {
            val v = vowel!!.index
            val kana = KANA_TABLE[row][v]
            val rowChanged = row != prevRow
            val vowelChanged = vowel != prevVowel
            val consonantReleased = rowChanged && consonantCount < prevConsonantCount
            // 子音数が同じで row だけ変わった = D-pad 方向内のスワップ
            val dpadDirSwap = rowChanged && consonantCount > 0 &&
                    consonantCount == prevConsonantCount

            when {
                prevVowel == null -> {
                    // 母音の最初の押下: 新規 eager 出力
                    emitKana(kana, 0)
                    eagerChar = kana
                    eagerCharLen = kana.length
                    eagerTime = now
                }
                vowelChanged -> {
                    // 母音が変わった = 前の母音ボタンを離して次を押した（前提）
                    // → 別文字として追記
                    emitKana(kana, 0)
                    eagerChar = kana
                    eagerCharLen = kana.length
                    eagerTime = now
                }
                consonantReleased -> {
                    // 子音リリース: 現在の文字を維持（何もしない）
                }
                dpadDirSwap -> {
                    // D-pad 方向内スワップ（例: ↓→↑）= 前を離して次を押した
                    // → 別文字として追記
                    emitKana(kana, 0)
                    eagerChar = kana
                    eagerCharLen = kana.length
                    eagerTime = now
                }
                rowChanged -> {
                    // 子音が追加された（異ファミリー要素の合成）= chord refinement
                    // window 内なら置換、超過なら新規
                    val elapsed = now - eagerTime
                    if (elapsed < chordWindow) {
                        emitKana(kana, eagerCharLen)
                    } else {
                        emitKana(kana, 0)
                    }
                    eagerChar = kana
                    eagerCharLen = kana.length
                    eagerTime = now
                }
                // else: row も vowel も変わらない → 何もしない
            }
        }

        // --- 全リリース → eager 確定 ---
        if (!vowelNow && prevVowel != null) {
            eagerChar = null
        }

        // --- LT/RT 状態追跡 ---
        if (ltNow && !prevLT) {
            rtDuringLT = false
            // モード切替や Devanagari など、LT release で消費されないパスに残ったゴミ
            // を新しい LT press のたびにクリア（stale flag 防止）。
            ltConsumedByCtrlEnter = false
        }
        if (ltNow && rtNow) { rtDuringLT = true; rtUsed = true }

        // --- LT リリース: 拗音後置シフト / LT+RT=っ ---
        if (!ltNow && prevLT) {
            if (ltConsumedByCtrlEnter) {
                // LT+LS click で Ctrl+Enter として消費済み。拗音後置や「っ」は発火させない。
            } else if (rtDuringLT) {
                // LT+RT → っ（「っ」は LT+RT 専用）
                emitKana("っ", 0)
                // この直後の RT のジッター/バウンドで「ん」が誤発火しないよう、
                // 一定期間「ん」出力を抑止する
                nBlockUntil = now + nBlockAfterTsu
            } else {
                // LT 単独 → 拗音/小書き変換。マッピングがなければ何もしない
                val lastChar = onGetLastCharacter?.invoke()
                val mapped = lastChar?.let { YOUON_POSTSHIFT_MAP[it] }
                if (mapped != null) {
                    emitKana(mapped, 1)
                }
                // マッピングなし or 文字なし → 何もしない（「っ」を出したい場合は LT+RT を使う）
            }
            rtDuringLT = false
            ltConsumedByCtrlEnter = false
        }

        // --- RT リリース: 「ん」（LT中でなく、未消費で、抑止期間外のみ）---
        if (rtNow && !prevRT) { rtUsed = false }
        // ★★**RT と LT が両方押されていれば「使った」**（2026-11-19）。韓国語の
        //   `if (rtNow && vowelNow) rtUsed = true` と同じ形 —— これが無いと、LT を握ったまま
        //   RT を押したフレームで、上の LT+RT が立てた印を押下エッジのリセットが打ち消し、
        //   LT を先に離して RT を後から離すと「っ」の後に「ん」が出る。
        //   ★下の `nBlockUntil`（「っ」後 300ms）が隠していたので、RT を 300ms 超握ったときだけ
        //   表に出た。ゴールデン（`golden/japanese.json`）で発見。**順序に依存しない**形にしてある
        if (ltNow && rtNow) rtUsed = true
        if (!rtNow && prevRT) {
            if (!rtUsed && !rtUsedForSelection && !ltNow && now >= nBlockUntil) {
                val continuing = rtCycleLastTime != 0L && (now - rtCycleLastTime) < doubleTapWindow
                val replaceCount = if (continuing) rtCycleChars[rtCycleIndex].length else 0
                rtCycleIndex = if (continuing) (rtCycleIndex + 1) % rtCycleChars.size else 0
                // emitKana → emitInsert が先に巡回を切るので、時刻はその後に入れ直す
                emitKana(rtCycleChars[rtCycleIndex], replaceCount)
                rtCycleLastTime = now
            }
            rtUsed = false
            rtUsedForSelection = false
        }

        // --- 右スティック→: 長音「ー」 ---
        if (rStickRight && !prevRStickRight) {
            emitKana("ー", 0)
        }

        // --- 右スティック↑: 濁点/半濁点トグル（清音→濁音→半濁音→清音）---
        if (rStickUp && !prevRStickUp) {
            val lastChar = onGetLastCharacter?.invoke()
            if (lastChar != null) {
                val dakuten = DAKUTEN_MAP[lastChar]
                if (dakuten != null) {
                    // 清音→濁音
                    emitKana(dakuten.toString(), 1)
                } else {
                    val fromDakuten = DAKUTEN_REVERSE[lastChar]
                    if (fromDakuten != null) {
                        // 濁音→半濁音（可能なら）or 清音に戻す
                        val handakuten = HANDAKUTEN_MAP[fromDakuten]
                        if (handakuten != null) {
                            emitKana(handakuten.toString(), 1)
                        } else {
                            emitKana(fromDakuten.toString(), 1)
                        }
                    } else {
                        val fromHandakuten = HANDAKUTEN_REVERSE[lastChar]
                        if (fromHandakuten != null) {
                            // 半濁音→清音
                            emitKana(fromHandakuten.toString(), 1)
                        }
                    }
                }
            }
        }

        prevConsonantCount = consonantCount
    }

    // MARK: - 日本語変換（composing / candidate selection）

    /// 日本語かなをテキストフィールドに出力しつつ、composing バッファに反映する。
    /// 変換中の場合は先に候補を確定してから新しいバッファを開始する。
    ///
    /// IME 向けの注意: `hiraganaBuffer` を onDirectInsert より「前」に更新するので、
    /// callback 受け手は `inputManager.hiraganaBuffer` を読めば最新状態を取れる
    /// （これに依存して IME 側が composing region の全文を組み立てる）。
    private fun emitKana(kana: String, replaceCount: Int) {
        if (isConverting) {
            // 変換中に新たなかなが来た = 現候補を確定してから新しいバッファを開始
            onFinalizeComposing?.invoke()
            resetComposingState()
            hiraganaBuffer = kana
            emitInsert(kana, 0)
            return
        }
        // バッファ更新を「先に」実施してから callback を呼ぶ
        if (replaceCount > 0) {
            if (replaceCount <= hiraganaBuffer.length) {
                hiraganaBuffer = hiraganaBuffer.dropLast(replaceCount) + kana
            } else {
                // バッファ不整合。リセットして新規扱い
                hiraganaBuffer = kana
            }
        } else {
            hiraganaBuffer += kana
        }
        emitInsert(kana, replaceCount)
    }

    /// composing バッファとは無関係にテキストを挿入する（確定済みテキストを割り込ませる場合用）。
    /// 呼び出し側でバッファの整合性を考慮すること。
    private fun emitCommitted(text: String) {
        // 変換中なら先に確定
        if (isConverting) resetComposingState()
        hiraganaBuffer = ""
        emitInsert(text, 0)
    }

    /// 現在のひらがなバッファをかな漢字変換（文節分割）し、候補選択モードに入る。
    private fun startConversion() {
        val converter = japaneseConverter ?: return
        val scope = coroutineScope ?: return
        if (hiraganaBuffer.isEmpty() || !converter.isReady) return
        val bufferSnapshot = hiraganaBuffer
        scope.launch {
            val result = withContext(Dispatchers.Default) {
                converter.convertBunsetsu(bufferSnapshot)
            }
            if (hiraganaBuffer != bufferSnapshot) return@launch
            if (result == null || result.size == 0) return@launch

            bunsetsuReadings = result.readings
            bunsetsuCandidates = result.candidates
            bunsetsuSelectedIndices = List(result.size) { 0 }
            focusedBunsetsuIndex = 0
            japaneseWindowStart = 0

            // 全文を組み立てて置換
            val fullSurface = result.candidates.joinToString("") { it.first().surface }
            emitInsert(fullSurface, bufferSnapshot.length)
            currentCandidateLength = fullSurface.length
            isConverting = true
        }
    }

    /// フォーカス中の文節の候補をサイクル。delta=+1 で次、-1 で前。
    private fun cycleCandidate(delta: Int) {
        if (!isConverting) return
        val focused = focusedBunsetsuIndex
        val candidates = bunsetsuCandidates.getOrNull(focused) ?: return
        if (candidates.isEmpty()) return
        val currentIdx = bunsetsuSelectedIndices.getOrNull(focused) ?: 0
        val newIdx = ((currentIdx + delta) % candidates.size + candidates.size) % candidates.size
        bunsetsuSelectedIndices = bunsetsuSelectedIndices.toMutableList().also { it[focused] = newIdx }
        updateTextFieldFromBunsetsu()
        // ウィンドウはページ単位でジャンプ（見通し優先）
        // 選択 index を含むページの先頭にウィンドウを合わせる
        japaneseWindowStart = (newIdx / japaneseWindowSize) * japaneseWindowSize
    }

    /// フォーカスを前の文節に移す
    private fun focusPrevBunsetsu() {
        if (!isConverting) return
        if (focusedBunsetsuIndex <= 0) return
        focusedBunsetsuIndex -= 1
        japaneseWindowStart = 0
    }

    /// フォーカスを次の文節に移す
    private fun focusNextBunsetsu() {
        if (!isConverting) return
        if (focusedBunsetsuIndex >= bunsetsuCandidates.size - 1) return
        focusedBunsetsuIndex += 1
        japaneseWindowStart = 0
    }

    /// 選んでいる文節を [offset] 字（よみ）だけ伸ばす・縮める。
    ///
    /// 手前の文節は、選んだ候補ごとそのまま残す。選んでいる文節とその後ろは変換し直す
    /// （後ろの区切りは Mozc に任せる）。縮めて 0 字・伸ばして文の端を越えるときは何もしない。
    /// ★変換は別スレッドなので、続けて倒した分は溜めておき、1 つずつ順に適用する
    private fun resizeBunsetsu(offset: Int) {
        if (!isConverting) return
        pendingResizes.addLast(offset)
        if (pendingResizes.size > 1) return  // 先に倒した分の処理が、続けて拾う
        val converter = japaneseConverter
        val scope = coroutineScope
        if (converter == null || scope == null) {
            pendingResizes.clear()
            return
        }
        scope.launch {
            try {
                while (isConverting && pendingResizes.isNotEmpty()) {
                    val readings = bunsetsuReadings
                    val focused = focusedBunsetsuIndex
                    val sizes = resizedBunsetsuSizes(readings, focused, pendingResizes.first())
                    val result = sizes?.let {
                        withContext(Dispatchers.Default) { converter.convertWithSizes(readings.joinToString(""), it) }
                    }
                    // 待っているあいだに確定・取り消し・文節の移動があったら、古い結果は捨てる
                    if (!isConverting || bunsetsuReadings !== readings || focusedBunsetsuIndex != focused) return@launch
                    if (result != null && result.size > focused) applyResized(result, focused)
                    pendingResizes.removeFirst()
                }
            } finally {
                pendingResizes.clear()
            }
        }
    }

    private fun applyResized(result: JapaneseConverter.BunsetsuResult, focused: Int) {
        bunsetsuReadings = bunsetsuReadings.take(focused) + result.readings.drop(focused)
        bunsetsuCandidates = bunsetsuCandidates.take(focused) + result.candidates.drop(focused)
        bunsetsuSelectedIndices = bunsetsuSelectedIndices.take(focused) + List(result.size - focused) { 0 }
        japaneseWindowStart = 0
        updateTextFieldFromBunsetsu()
    }

    /// 各文節の現在選択 surface を連結してテキストフィールドに反映
    private fun updateTextFieldFromBunsetsu() {
        val fullSurface = bunsetsuCandidates.mapIndexed { i, cands ->
            val idx = bunsetsuSelectedIndices.getOrNull(i) ?: 0
            cands.getOrNull(idx)?.surface ?: ""
        }.joinToString("")
        emitInsert(fullSurface, currentCandidateLength)
        currentCandidateLength = fullSurface.length
    }

    /// 変換を確定する（候補をそのまま残し、composing 状態をクリア）
    private fun commitConversion() {
        onFinalizeComposing?.invoke()
        recordLearningFromCurrentBunsetsu()
        resetComposingState()
    }

    /// 現在の文節編集状態から確定された 読み→surface のペアを学習データに書き込む。
    /// ひらがなそのまま確定したものは記録しない（LearnRepository.record 側でガード）。
    /// DB 書き込みは Dispatchers.IO で fire-and-forget。UI は阻害しない。
    private fun recordLearningFromCurrentBunsetsu() {
        val converter = japaneseConverter ?: return
        val scope = coroutineScope ?: return
        val readings = bunsetsuReadings
        val selections = bunsetsuSelectedIndices
        val candidates = bunsetsuCandidates
        if (readings.isEmpty()) return

        // 書き込み対象のスナップショットを作ってから非同期で流す。
        // ★確定した文節列を**まるごと 1 回**で渡す。Mozc は文全体を再現して各文節を
        //   表示値の一致で確定する（候補選択 + 文節境界を同時に学習する）ので、
        //   1 ペアずつ渡すと境界が学習されない。旧エンジン向けの 1 ペアずつの書き込みと
        //   全体連結の追加記録は、ファサード側（JapaneseConverter）が引き受ける。
        val pairs = buildList {
            for (i in readings.indices) {
                val reading = readings.getOrNull(i) ?: continue
                val idx = selections.getOrNull(i) ?: 0
                val surface = candidates.getOrNull(i)?.getOrNull(idx)?.surface ?: continue
                add(reading to surface)
            }
        }
        if (pairs.isEmpty()) return
        val learnReadings = pairs.map { it.first }
        val learnSurfaces = pairs.map { it.second }

        scope.launch(Dispatchers.IO) {
            try {
                converter.recordLearning(learnReadings, learnSurfaces)
            } catch (t: Throwable) {
                android.util.Log.w(
                    "GamepadInputManager",
                    "learning write failed: ${learnReadings.joinToString("")}",
                    t,
                )
            }
        }
    }

    /// 変換をキャンセルし、元のひらがなバッファに戻す
    private fun cancelConversion() {
        if (!isConverting) return
        // 候補をひらがなバッファに戻す
        emitInsert(hiraganaBuffer, currentCandidateLength)
        // バッファは残す（再変換を可能にする）
        bunsetsuReadings = emptyList()
        bunsetsuCandidates = emptyList()
        bunsetsuSelectedIndices = emptyList()
        focusedBunsetsuIndex = 0
        currentCandidateLength = 0
        japaneseWindowStart = 0
        isConverting = false
    }

    /// 打ちかけ（変換中の表記 / よみ）を消して終える。★再変換中なら**元の表記に戻す**
    private fun restoreOrClear(shownLength: Int) {
        val original = reconvertOriginal
        if (original != null) {
            emitInsert(original, shownLength)
            onFinalizeComposing?.invoke()
        } else {
            emitInsert("", shownLength)
        }
        resetComposingState()
    }

    /// 選択している字を再変換する（editor-mock の `reconv.c` と同じ流れ）:
    /// 表記 → Mozc の逆変換でよみ → **いつもの変換**に入れる。★打ちかけを出すと選択範囲が置き換わる
    /// （InputConnection.setComposingText は、打ちかけが無いとき選択を消してそこに置く）。
    /// 確定・文節の移動・候補・学習はいつもの道をそのまま通る。
    /// 選択はあるが再変換しない（長すぎ・改行入り・変換器なし）ときも true（カーソルは動かさない）。
    private fun startReconversion(): Boolean {
        val surface = onGetSelectedText?.invoke()?.toString() ?: return false
        if (surface.isEmpty()) return false
        // ★改行をまたぐ・長すぎる選択は入らない（切って再変換すると別の文になる。editor-mock と同じ）
        if (surface.length > RECONVERT_MAX || '\n' in surface) return true
        val converter = japaneseConverter ?: return true
        val scope = coroutineScope ?: return true
        if (!converter.isReady || hiraganaBuffer.isNotEmpty() || isConverting) return true
        scope.launch {
            val yomi = withContext(Dispatchers.Default) { converter.reverseReading(surface) } ?: return@launch
            val result = withContext(Dispatchers.Default) { converter.convertBunsetsu(yomi) } ?: return@launch
            if (result.size == 0) return@launch
            // 待っているあいだに打ち始めていたら入らない
            if (hiraganaBuffer.isNotEmpty() || isConverting) return@launch
            reconvertOriginal = surface
            hiraganaBuffer = yomi
            bunsetsuReadings = result.readings
            bunsetsuCandidates = result.candidates
            bunsetsuSelectedIndices = List(result.size) { 0 }
            focusedBunsetsuIndex = 0
            japaneseWindowStart = 0
            val fullSurface = result.candidates.joinToString("") { it.first().surface }
            emitInsert(fullSurface, 0)
            currentCandidateLength = fullSurface.length
            isConverting = true
        }
        return true
    }

    /// composing 状態を完全リセット（バッファもクリア）
    private fun resetComposingState() {
        reconvertOriginal = null
        hiraganaBuffer = ""
        isConverting = false
        bunsetsuReadings = emptyList()
        bunsetsuCandidates = emptyList()
        bunsetsuSelectedIndices = emptyList()
        focusedBunsetsuIndex = 0
        currentCandidateLength = 0
        japaneseWindowStart = 0
    }

    // MARK: - 中国語入力（2 打式双拼）

    /// 1 打目 = 声母、2 打目 = 韵母（`Shuangpin` の表）。左手（十字キー + LB）で行、
    /// 右手（X / Y / B / A）で列。RB = 行の数字・RT = 0（英語と同じ。打ちかけ中は無視）。
    /// RS→ = 、（打ちかけは文全体で確定してから）。LT は使わない。
    ///
    /// 同時押しの扱いは日本語と同じ: フェイスボタンを押した瞬間に打ち、`chordWindow` 内に
    /// 十字キー / LB が後から加わったら、同じ列・新しい行で**打ち直す**。
    private fun handleChineseInput(
        gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
        rtNow: Boolean, rStickRight: Boolean, now: Long,
    ) {
        val c = chineseComposer
        val consonantCount = listOf(gp.dpadUp, gp.dpadDown, gp.dpadLeft, gp.dpadRight, gp.lb)
            .count { it }

        val col = vowel?.let { Shuangpin.column(it) }
        if (c != null && col != null) {
            val rowChanged = row != prevRow
            val vowelChanged = vowel != prevVowel
            val consonantReleased = rowChanged && consonantCount < prevConsonantCount
            val dpadDirSwap = rowChanged && consonantCount > 0 && consonantCount == prevConsonantCount
            when {
                // 注音の声調待ち: フェイスボタンを新しく押したら声調（行は見ない。左から時計回りに
                // X = 第一声・Y = 第二声・B = 第三声・A = 第四声。RB = 軽声は下）
                c.expectingTone -> {
                    if (prevVowel == null || vowelChanged) {
                        chineseApply(c.strikeTone(col + 1), now)
                    } else if (rowChanged && !consonantReleased && !dpadDirSwap &&
                        now - chineseStrikeTime < chordWindow && c.canRefine) {
                        // 韵母を打った直後に十字キー / LB が加わった = 韵母の打ち直し（声調待ちのまま）
                        if (c.refineLastStrike(row, col)) chineseUpdateComposing()
                        chineseStrikeTime = now
                    }
                }
                prevVowel == null || vowelChanged || dpadDirSwap -> chineseStrike(c, row, col, now)
                consonantReleased -> {}
                rowChanged -> {
                    if (now - chineseStrikeTime < chordWindow && c.canRefine) {
                        if (c.refineLastStrike(row, col)) chineseUpdateComposing()
                        chineseStrikeTime = now
                    } else {
                        // 窓の外、または直前の 1 打が空振りだった（例: 中立で Y = 空き → 後から ←）
                        chineseStrike(c, row, col, now)
                    }
                }
            }
        }

        // RB: 行の数字（英語と同じ）。打ちかけ中は無視。★注音の声調待ちでは軽声
        if (vowel == VowelButton.A && prevVowel != VowelButton.A) {
            when {
                c != null && c.expectingTone -> chineseApply(c.strikeTone(5), now)
                !chineseComposing -> ENGLISH_TABLE.getOrNull(row)?.getOrNull(0)?.let { emitInsert(it, 0) }
            }
        }
        // RT: 0（英語と同じ）。打ちかけ中は無視
        if (rtNow && !prevRT && !chineseComposing) {
            emitInsert("0", 0)
        }
        // RS→: 顿号「、」
        if (rStickRight && !prevRStickRight) {
            if (chineseComposing) chineseCommitAll()
            emitInsert("、", 0)
        }

        prevConsonantCount = consonantCount
    }

    private fun chineseStrike(c: ChineseComposer, row: Int, col: Int, now: Long) {
        chineseApply(c.strike(row, col), now)
    }

    /// 打鍵の結果を入力欄へ反映する
    private fun chineseApply(r: ChineseComposer.StrikeResult, now: Long) {
        when (r) {
            ChineseComposer.StrikeResult.Ignored -> return
            is ChineseComposer.StrikeResult.Overflowed -> {
                // 綴りの上限を超えた: それまでの文を確定してから、新しい打ちかけを出す
                chineseFinishText(r.committed)
                chineseUpdateComposing()
            }
            else -> chineseUpdateComposing()
        }
        chineseStrikeTime = now
    }

    /// 打ちかけの見た目を入力欄へ反映する（composer を動かしたあとに呼ぶ）
    private fun chineseUpdateComposing() {
        val c = chineseComposer ?: return
        if (c.isComposing) {
            // ★先に「打ちかけ中」にしてから字を送る（IME は送られた時点の状態で composing を選ぶ）
            chineseComposing = true
            val text = c.composingText
            emitInsert(text, chineseComposingLen)
            chineseComposingLen = text.length
            syncChineseState()
        } else {
            chineseFinish("")
        }
    }

    /// 打ちかけを確定の字に差し替えて終える（空文字なら打ちかけを消すだけ）
    private fun chineseFinish(text: String) {
        chineseFinishText(text)
        syncChineseState()
    }

    private fun chineseFinishText(text: String) {
        if (chineseComposing) {
            emitInsert(text, chineseComposingLen)
            onFinalizeComposing?.invoke()
        } else if (text.isNotEmpty()) {
            emitInsert(text, 0)
        }
        chineseComposingLen = 0
        chineseComposing = false
    }

    /// 入力欄から離れたとき（IME の onFinishInput）。中国語の打ちかけは黙って捨てる
    /// （送り先がもう無い。残すと次の入力欄で字数のずれた差し替えをしてしまう）
    fun onInputFinished() {
        simplifiedComposer?.cancel()
        zhuyinComposer?.cancel()
        chineseComposing = false
        chineseComposingLen = 0
        syncChineseState()
    }

    /// 打ちかけを文全体（候補 0）で確定する。打ちかけが無ければ何もしない
    private fun chineseCommitAll() {
        val c = chineseComposer ?: return
        if (!chineseComposing && !c.isComposing) return
        chineseFinish(c.commitAll())
    }

    /// `ChineseComposer` の状態を Compose が見張る写しへ移す
    private fun syncChineseState() {
        val c = chineseComposer
        chineseExpectingFinal = c?.expectingFinal ?: false
        chineseExpectingTone = c?.expectingTone ?: false
        chinesePendingSyllable = c?.pendingSyllable
        chinesePendingInitial = c?.pendingInitial
        chineseVisibleCandidates = c?.visibleCandidates ?: emptyList()
        chineseSelectedInWindow = c?.selectedIndexInWindow ?: 0
        chinesePageCount = c?.pageCount ?: 0
        chinesePageIndex = c?.pageIndex ?: 0
        chineseFixedLen = c?.fixedLen ?: 0
    }

    // MARK: - 英語入力

    private fun handleEnglishInput(
        gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
        ltNow: Boolean, rtNow: Boolean,
        rStickUp: Boolean, rStickRight: Boolean, now: Long,
    ) {
        // --- 右スティック↑: アポストロフィ「'」 ---
        if (rStickUp && !prevRStickUp) {
            emitInsert("'", 0)
        }
        // --- 右スティック→: スラッシュ「/」 ---
        if (rStickRight && !prevRStickRight) {
            emitInsert("/", 0)
            englishSmartCaps = false
        }

        val vowelNow = vowel != null

        // LT: 短押し=ShiftNext / ダブルタップ=Smart Caps / 長押し=Caps Lock トグル
        if (ltNow && !prevLT) {
            ltPressTime = now
            englishLTHolding = true
        }

        // 長押し閾値到達中にリアルタイムで Caps Lock 切替（iOS と同挙動）
        if (ltNow && englishLTHolding && (now - ltPressTime) >= longPressThreshold) {
            englishCapsLock = !englishCapsLock
            englishSmartCaps = false
            englishLTHolding = false  // 再発火防止
        }

        if (!ltNow && prevLT) {
            if (ltConsumedByCtrlEnter) {
                // LT+LS click で Ctrl+Enter として消費済み。ShiftNext / SmartCaps は発火させない。
            } else if (englishLTHolding) {
                // 長押し閾値未達 → 短押し判定
                if ((now - lastLTReleaseTime) < doubleTapWindow) {
                    // 短押し2度押し → Smart Caps
                    englishSmartCaps = true
                    englishShiftNext = false
                } else {
                    // 単なる短押し → 次の1文字だけ大文字
                    englishShiftNext = true
                }
            }
            englishLTHolding = false
            lastLTReleaseTime = now
            ltConsumedByCtrlEnter = false
        }

        // 母音ボタンで文字入力
        if (vowelNow && prevVowel == null) {
            val v = vowel!!.index
            var char = ENGLISH_TABLE[row][v]
            if (char.isNotEmpty()) {
                if (englishCapsLock || englishSmartCaps || englishShiftNext) {
                    char = char.uppercase()
                }
                emitInsert(char, 0)
                englishShiftNext = false
                // Smart Caps は文字入力では解除しない（句読点/スペースで自動解除）
            }
        }

        // RT: 数字 0 (ショートカット)
        if (rtNow && !prevRT) {
            emitInsert("0", 0)
        }
    }

    // MARK: - 韓国語入力

    /// 韓国語の合成状態を確定し、transient フラグをリセットする。
    /// 句読点/削除/改行/カーソル移動など、合成の流れを断ち切るアクションの前に呼ぶ。
    private fun commitKoreanComposer() {
        koreanComposer.commit()
        patchimRollbackActive = false
        patchimRollbackCoda = null
        allReleasedSinceSyllable = true
    }

    /// 자모 모드（子音・母音単体入力モード）中か
    private val isKoreanJamoMode: Boolean
        get() = koreanJamoLock || koreanSmartJamo

    /// 자모 모드用の内部状態をクリアする
    private fun resetJamoState() {
        lastJamoText = null
        lastJamoOnsetIndex = null
        jamoEagerText = null
        jamoLbOnlyPending = false
    }

    /// LT 長押し → Jamo Lock トグル。
    /// ON 時は composing を確定、Smart Jamo は明示的にクリア（Lock が優先）
    private fun toggleKoreanJamoLock() {
        if (koreanJamoLock) {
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
    /// Lock が ON の間は no-op（Lock を優先、exit は長押しに統一）
    private fun toggleKoreanSmartJamo() {
        if (koreanJamoLock) return
        if (koreanSmartJamo) {
            koreanSmartJamo = false
            resetJamoState()
        } else {
            commitKoreanComposer()
            koreanSmartJamo = true
            resetJamoState()
        }
    }

    /// 空白・句読点・削除・カーソル移動など、「jamo 連打の流れを断ち切る」
    /// アクションで Smart Jamo を解除する（Lock はそのまま維持）
    private fun releaseKoreanSmartJamo() {
        if (koreanSmartJamo) {
            koreanSmartJamo = false
            resetJamoState()
        }
    }

    private fun handleKoreanInput(
        gp: GamepadSnapshot, row: Int, vowel: VowelButton?,
        ltNow: Boolean, rtNow: Boolean,
        rStickUp: Boolean, rStickRight: Boolean, now: Long,
    ) {
        val vowelNow = vowel != null
        val consonantCount = listOf(gp.dpadUp, gp.dpadDown, gp.dpadLeft, gp.dpadRight, gp.lb).count { it }
        val prevConsonantCountLocal = listOf(prevDpadUp, prevDpadDown, prevDpadLeft, prevDpadRight, prevLB).count { it }
        val dpadActive = consonantCount > 0
        val prevDpadActive = prevConsonantCountLocal > 0

        // === LT 処理（자모 モード切替 + ㅇ받침）===
        // 英語モードと対称: 長押し=Jamo Lock トグル、2連続短押し=Smart Jamo トグル、
        // 単押し=ㅇ받침（条件満たす時のみ）。合成/자모 両モードで共通処理。
        handleKoreanLT(vowelNow, dpadActive, ltNow, now)

        // === 자모 モード中は合成をバイパスして子音/母音単体入力 ===
        if (isKoreanJamoMode) {
            handleKoreanJamoInput(row, vowel, rtNow, rStickUp, rStickRight, now)
            return
        }

        // === (1) 받침巻き戻し: 母音エッジで直前の받침を取り消す ===
        // 誤って patchim と解釈された子音を、母音到着で「新音節の onset」として
        // 再解釈する。
        // ★**겹받침も戻す**（戻し先は 1 つ目の받침）。以前は「겹받침は明示的に 2 回の받침入力で
        //   作るので分解しない」と除外していたが、前提が成り立たない: 巻き戻せる状態は
        //   **子音を押している間しか続かない**（離すと `patchimRollbackActive` が落ちる）ので、
        //   ここに来るのは**その子音が次の音節の頭だった**ときだけ。意図した겹받침は必ず一度
        //   離すので、戻して困る場面が無い。除外していたせいで `우울해요` が `우욿해요` に
        //   なっていた（Higgins 実機）。
        // ★「戻せる」は**成功した받침のあとだけ**立つ（`PatchimResult.Added` のときだけ）。
        //   不成立の組み合わせで立てると、前の音節の받침まで消える。
        if (vowelNow && patchimRollbackActive) {
            koreanComposer.revertCoda(patchimRollbackCoda)
            val onset = koreanComposer.currentOnset
            val nucleus = koreanComposer.currentNucleus
            if (onset != null && nucleus != null) {
                val coda = koreanComposer.currentCoda ?: 0
                val code = 0xAC00 + (onset * 21 + nucleus) * 28 + coda
                emitInsert(code.toChar().toString(), 1)
            }
            patchimRollbackActive = false
        }

        // === (2) 子音+母音 → 音節入力（allReleasedSinceSyllable は要求しない）===
        if (vowelNow) {
            val onsetIdx = KOREAN_ONSET_FOR_ROW[row]
            val v = vowel!!.index
            val nucleusIdx = if (rtNow) KOREAN_NUCLEUS_SHIFTED[v] else KOREAN_NUCLEUS_BASE[v]
            val rowChanged = row != prevRow
            val vowelChanged = vowel != prevVowel
            // ★★**RT が「あとから」着いたときも作り直す**（2026-09-04・実機の指摘）。
            //   ★RT は母音の**層の切替**（ㅡ→ㅣ / ㅓ→ㅔ / ㅗ→ㅛ …）なので、面ボタンを
            //     押したままなら**同じ音節を差し替える**のが筋。
            //   ★★これが無いと **RB が先・RT が後**のときに `으` が出たまま作り直されず、
            //     RT を離したところで「単押し」と見なされて **ㅣ が足され `의`** になる。
            //   ★**離したときは作り直さない**（指を離す順は自由であってほしい）。
            val rtPressed = rtNow && !prevRT

            if (prevVowel == null) {
                // 母音の新規押下 → 新音節開始。eager output として記録
                val output = koreanComposer.inputSyllable(onsetIdx, nucleusIdx)
                emitInsert(output.text, output.replaceCount)
                eagerChar = output.text
                eagerCharLen = output.text.length
                eagerTime = now
                allReleasedSinceSyllable = false
                if (rtNow) rtUsed = true
            } else if (rowChanged || vowelChanged || rtPressed) {
                val consonantReleased = rowChanged && consonantCount < prevConsonantCountLocal
                if (!consonantReleased) {
                    // 母音先行→子音後着 or 母音切替 → 新しい音節で eager を置換
                    val output = koreanComposer.inputSyllable(onsetIdx, nucleusIdx)
                    // ★RT が着いただけなら**時間窓を見ない**（母音のボタンは離れていない）。
                    if (rtPressed && !rowChanged && !vowelChanged) {
                        emitInsert(output.text, eagerCharLen)
                    } else if (eagerChar != null && (now - eagerTime) < chordWindow) {
                        emitInsert(output.text, eagerCharLen)
                    } else {
                        emitInsert(output.text, output.replaceCount)
                    }
                    eagerChar = output.text
                    eagerCharLen = output.text.length
                    eagerTime = now
                    allReleasedSinceSyllable = false
                    if (rtNow) rtUsed = true
                }
            }
        }

        // 母音が全て離されたら eager をクリア（確定扱い）
        if (prevVowel != null && !vowelNow) {
            eagerChar = null
        }

        // === (3) 全リリース / 子音解体の検出 ===
        val allReleased = !dpadActive && !vowelNow && !ltNow
        if (allReleased) {
            allReleasedSinceSyllable = true
            patchimRollbackActive = false
        }
        val consonantReleasing = dpadActive && consonantCount < prevConsonantCountLocal
        // ボタンリリースで 받침 を確定（chord 解体中の誤巻き戻し防止）
        if (consonantReleasing && patchimRollbackActive) {
            patchimRollbackActive = false
        }

        // === (4) 받침入力（即時適用 + 巻き戻し方式）===
        if (!vowelNow && dpadActive && !ltNow && koreanComposer.isComposing) {
            if (!prevDpadActive && allReleasedSinceSyllable) {
                // (a) 全リリース後の最初のエッジ → 받침を即適用
                val prevCoda = koreanComposer.currentCoda
                val codaIdx = KOREAN_CODA_FOR_ROW[row]
                val result = koreanComposer.inputPatchim(codaIdx, row)
                if (result is PatchimResult.Added) {
                    emitInsert(result.output.text, result.output.replaceCount)
                    patchimRollbackCoda = prevCoda
                    patchimRollbackActive = true
                    allReleasedSinceSyllable = false
                }
            } else if (row != prevRow && patchimRollbackActive) {
                // (b) row 変化 → 巻き戻して新しい row で再適用
                koreanComposer.revertCoda(patchimRollbackCoda)
                val codaIdx = KOREAN_CODA_FOR_ROW[row]
                val result = koreanComposer.inputPatchim(codaIdx, row)
                if (result is PatchimResult.Added) {
                    emitInsert(result.output.text, result.output.replaceCount)
                }
            }
        }

        // === (5) LT: handleKoreanLT() で処理済み（ㅇ받침は release edge で発火）===

        // === (6) 右スティック↑: 子音サイクル ===
        if (rStickUp && !prevRStickUp && koreanComposer.isComposing) {
            val currentCoda = koreanComposer.currentCoda
            if (currentCoda != null) {
                val nextCoda = KOREAN_CODA_CYCLE[currentCoda]
                if (nextCoda != null) {
                    val output = koreanComposer.modifyCoda(nextCoda)
                    if (output != null) emitInsert(output.text, output.replaceCount)
                }
            } else {
                val currentOnset = koreanComposer.currentOnset
                if (currentOnset != null) {
                    val nextOnset = KOREAN_ONSET_CYCLE[currentOnset]
                    if (nextOnset != null) {
                        val output = koreanComposer.modifyOnset(nextOnset)
                        if (output != null) emitInsert(output.text, output.replaceCount)
                    }
                }
            }
        }

        // --- RT 単押しリリース: 複合母音（ㅣ付加）---
        if (!rtNow && prevRT && !rtUsed && koreanComposer.isComposing) {
            val nucleus = koreanComposer.currentNucleus
            if (nucleus != null) {
                val newNucleus = KOREAN_NUCLEUS_ADD_I[nucleus]
                if (newNucleus != null) {
                    val output = koreanComposer.modifyNucleus(newNucleus)
                    if (output != null) emitInsert(output.text, output.replaceCount)
                }
            }
        }
        if (rtNow && !prevRT) rtUsed = false
        // ★★**RT と母音が両方押されていれば「使った」。** ★これが無いと押下エッジの
        //   リセットが母音側で立てた印を打ち消し、離したときに ㅣ が余計に足される
        //   （実測: `여`（RT + □ = ㅕ）が `예`（ㅕ + ㅣ）に）。
        //   ★★**ここにしか無かった** —— iOS / labo web / Higgins は同じ穴を抱えたまま
        //   だったので 2026-09-04 に揃えた。**順序に依存しない**のが利点。
        if (rtNow && vowelNow) rtUsed = true

        // --- 右スティック→: 複合母音（ㅏ/ㅓ付加）---
        if (rStickRight && !prevRStickRight && koreanComposer.isComposing) {
            val nucleus = koreanComposer.currentNucleus
            if (nucleus != null) {
                val newNucleus = KOREAN_NUCLEUS_ADD_AEO[nucleus]
                if (newNucleus != null) {
                    val output = koreanComposer.modifyNucleus(newNucleus)
                    if (output != null) emitInsert(output.text, output.replaceCount)
                }
            }
        }
    }

    // MARK: - 韓国語 LT 処理（ㅇ받침 + 자모 モード切替）

    /// 韓国語モードの LT ボタン処理。
    /// - 長押し（≥ longPressThreshold）: Jamo Lock トグル。ㅇ받침は発火しない。
    /// - 2連続短押し（≤ doubleTapWindow）: Smart Jamo トグル。
    ///   ※ 1 回目の短押しでは ㅇ받침 が発火する副作用あり（ユーザー合意済み）。
    /// - 単独短押し: ㅇ받침（条件を満たす時のみ）。release edge で発火。
    private fun handleKoreanLT(
        vowelNow: Boolean,
        dpadActive: Boolean,
        ltNow: Boolean,
        now: Long,
    ) {
        // 押下エッジ: タイマー開始 + ㅇ받침適格性を capture
        if (ltNow && !prevLT) {
            koreanLTPressTime = now
            koreanLTHolding = true
            // 押下時点で ㅇ받침 の条件を満たしていたか（后の他ボタン絡みで破棄される可能性あり）
            koreanLTShortTapEligible = !vowelNow && !dpadActive &&
                allReleasedSinceSyllable &&
                !isKoreanJamoMode &&
                koreanComposer.isComposing &&
                koreanComposer.currentCoda == null
        }

        // 保持中に他ボタンが絡んだら短押し ㅇ받침 を破棄
        if (ltNow && koreanLTHolding && (vowelNow || dpadActive)) {
            koreanLTShortTapEligible = false
        }

        // 長押し閾値到達: Jamo Lock トグル。ㅇ받침 は発火させない（holding を consume）
        if (ltNow && koreanLTHolding && (now - koreanLTPressTime) >= longPressThreshold) {
            toggleKoreanJamoLock()
            koreanLTHolding = false
            koreanLTShortTapEligible = false
        }

        // リリースエッジ: 短押し（長押し未達）の処理
        if (!ltNow && prevLT) {
            if (ltConsumedByCtrlEnter) {
                // LT+LS click で Ctrl+Enter として消費済み。Smart Jamo / 자모 / ㅇ받침 は
                // 発火させない。flag は Japanese 側の LT release ブロックでも消費するが、
                // Korean mode では Japanese 側を通らないのでここでも明示的に reset する。
                ltConsumedByCtrlEnter = false
            } else if (koreanLTHolding) {
                val sinceLastRelease = now - lastKoreanLTReleaseTime
                if (sinceLastRelease < doubleTapWindow) {
                    // 2 回目の短押し → Smart Jamo トグル
                    // 1 回目の短押しで発火した ㅇ받침 / ㅇ jamo はテキストに残る（許容された副作用）
                    toggleKoreanSmartJamo()
                } else if (isKoreanJamoMode) {
                    // 자모 모드中: LT 単押し = ㅇ 互換 jamo 単体出力。
                    // Row 0 (ㅇ) は D-pad/LB のどれも押さない位置なので
                    // 通常の chord 経路で入力不可。LT にその役割を与える。
                    val jamoChar = koreanCompatJamoOnset(11).toString()  // ㅇ
                    emitInsert(jamoChar, 0)
                    lastJamoText = jamoChar
                    lastJamoOnsetIndex = 11
                    jamoEagerText = null
                } else if (koreanLTShortTapEligible) {
                    // 音節合成中: ㅇ받침
                    val codaIdx = KOREAN_CODA_FOR_ROW[0]  // ㅇ
                    val prevCoda = koreanComposer.currentCoda
                    val result = koreanComposer.inputPatchim(codaIdx, 0)
                    if (result is PatchimResult.Added) {
                        patchimRollbackCoda = prevCoda
                        patchimRollbackActive = true
                        emitInsert(result.output.text, result.output.replaceCount)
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
    /// - D-pad / LB / LB+D-pad → 子音単体（互換 Jamo）。eager + chord window で LB 後着補正。
    /// - フェイスボタン単独 → 母音単体（基本層 / RT シフト層）。
    /// - 右スティック → : 直前 emit した jamo を 1 字追加（연타）。
    /// - 右スティック ↑ : 直前 emit が子音ならそれを 평→격→경 サイクル。
    private fun handleKoreanJamoInput(
        row: Int, vowel: VowelButton?, rtNow: Boolean,
        rStickUp: Boolean, rStickRight: Boolean, now: Long,
    ) {
        val vowelNow = vowel != null

        // D-pad 方向キーのみのアクティビティ（LB を含まない）。LB は修飾子扱いなので
        // 方向キー edge でのみ emit する。
        val snap = currentSnapshot
        val dpadDirActive = snap.dpadUp || snap.dpadDown || snap.dpadLeft || snap.dpadRight
        val prevDpadDirActive = prevDpadUp || prevDpadDown || prevDpadLeft || prevDpadRight
        val dpadDirChanged = (snap.dpadUp != prevDpadUp) ||
            (snap.dpadDown != prevDpadDown) ||
            (snap.dpadLeft != prevDpadLeft) ||
            (snap.dpadRight != prevDpadRight)
        val lbAdded = snap.lb && !prevLB
        val lbReleased = !snap.lb && prevLB

        // --- LB 修飾子処理（「LB 単独 = ㅁ」は LB release 時に遅延発火）---
        // LB press edge (まだ方向キー無し) → 単独ペンディング
        if (lbAdded && !dpadDirActive) {
            jamoLbOnlyPending = true
        }
        // 保持中に方向キーが入ったらペンディング解除（D-pad 側で emit に委ねる）
        if (currentSnapshot.lb && dpadDirActive) {
            jamoLbOnlyPending = false
        }
        // LB release edge: 方向キーを一度も押さずに離された → ㅁ を emit
        if (lbReleased && jamoLbOnlyPending) {
            val onsetIdx = KOREAN_ONSET_FOR_ROW[5]  // ㅁ
            val jamoChar = koreanCompatJamoOnset(onsetIdx).toString()
            emitInsert(jamoChar, 0)
            lastJamoText = jamoChar
            lastJamoOnsetIndex = onsetIdx
            jamoEagerText = null
            jamoLbOnlyPending = false
        }
        if (lbReleased) {
            jamoLbOnlyPending = false
        }

        // --- 子音 D-pad 方向キー: 押下エッジ or swap/lbAdded で emit ---
        // LB 単独の emit は上で処理済み。ここでは方向キーが絡む場合のみ扱う。
        if (dpadDirActive) {
            val onsetIdx = KOREAN_ONSET_FOR_ROW[row]
            val jamoChar = koreanCompatJamoOnset(onsetIdx).toString()
            when {
                !prevDpadDirActive -> {
                    // 方向キーの新規押下（LB が先行していても row は LB 込みで解決済み）
                    emitInsert(jamoChar, 0)
                    jamoEagerText = jamoChar
                    jamoEagerLen = jamoChar.length
                    jamoEagerTime = now
                    lastJamoText = jamoChar
                    lastJamoOnsetIndex = onsetIdx
                }
                dpadDirChanged || lbAdded -> {
                    // 方向キー swap、あるいは D-pad 保持中に LB 後着 → chord refine
                    // （LB 単独リリースや他の row 変化では refine しない: 直前の選択を尊重）
                    val elapsed = now - jamoEagerTime
                    if (elapsed < chordWindow && jamoEagerText != null) {
                        emitInsert(jamoChar, jamoEagerLen)
                    } else {
                        emitInsert(jamoChar, 0)
                    }
                    jamoEagerText = jamoChar
                    jamoEagerLen = jamoChar.length
                    jamoEagerTime = now
                    lastJamoText = jamoChar
                    lastJamoOnsetIndex = onsetIdx
                }
            }
        }
        // 方向キー全リリースで eager 確定
        if (!dpadDirActive && prevDpadDirActive) {
            jamoEagerText = null
        }

        // --- 母音: フェイスボタンのエッジで emit（単独 jamo なので chord 不要）---
        if (vowelNow && prevVowel == null) {
            val v = vowel!!.index
            val nucleusIdx = if (rtNow) KOREAN_NUCLEUS_SHIFTED[v] else KOREAN_NUCLEUS_BASE[v]
            val jamoChar = koreanCompatJamoNucleus(nucleusIdx).toString()
            emitInsert(jamoChar, 0)
            lastJamoText = jamoChar
            lastJamoOnsetIndex = null
            // 母音が来たら子音 eager は終了
            jamoEagerText = null
        }

        // --- 右スティック → : 直前 jamo を 1 字追加（ㅋㅋㅋㅋ 連打用）---
        if (rStickRight && !prevRStickRight) {
            val last = lastJamoText
            if (last != null) {
                emitInsert(last, 0)
                // lastJamoText / lastJamoOnsetIndex はそのまま（連打続行可能）
                // ↑ サイクルを直後に押した場合も直前字母を対象にする
                jamoEagerText = null  // 連打は chord refine の対象外
            }
        }

        // --- 右スティック ↑ : 直前子音を 평→격→경 サイクル ---
        if (rStickUp && !prevRStickUp) {
            val lastOnset = lastJamoOnsetIndex
            val lastLen = lastJamoText?.length ?: 0
            if (lastOnset != null && lastLen > 0) {
                val nextOnset = KOREAN_ONSET_CYCLE[lastOnset]
                if (nextOnset != null) {
                    val newChar = koreanCompatJamoOnset(nextOnset).toString()
                    emitInsert(newChar, lastLen)
                    lastJamoText = newChar
                    lastJamoOnsetIndex = nextOnset
                    // まだ子音が押されたままなら eager も連動させる
                    if (jamoEagerText != null) {
                        jamoEagerText = newChar
                        jamoEagerLen = newChar.length
                    }
                }
            }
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
    /// - RB → nukta（直前子音に付加）
    /// - RS ↑ → anusvara ↔ chandrabindu トグル
    /// - RS → → 長母音 post-shift（直前 matra / 独立母音を長形に）
    /// - L3 (LS クリック) → 非 varga サブレイヤーをトグル
    ///   ON の間、D-pad は LT OFF: semivowel (य र ल व) / LT ON: sibilant (श ष स ह)
    ///
    /// 各 edge で composer 経由で onDirectInsert を呼ぶ。chord 処理は composer 側の
    /// 「子音→matra は schwa 置換」「子音→子音は virama 自動挿入」で吸収される。
    private fun handleDevanagariInput(
        gp: GamepadSnapshot,
        ltNow: Boolean, rtNow: Boolean,
        rStickUp: Boolean, rStickDown: Boolean, rStickLeft: Boolean, rStickRight: Boolean,
        lStickUp: Boolean, lStickDown: Boolean, lStickLeft: Boolean, lStickRight: Boolean,
        now: Long,
    ) {
        // --- RT press edge: カーソル使用フラグを先にリセット ---
        // LS handling より前に行うことで、同一フレームで RT press + LS edge が
        // 起きた時でも正しく cursor move → rtUsedForCursor=true の順で処理される。
        if (rtNow && !prevRT) {
            devaRtUsedForCursor = false
        }

        // --- LS 方向 → varga (toggle-latched) or カーソル移動（RT 押下中）---
        // 物理 LS 方向を読む。
        //  - RT 押下中: LS エッジはカーソル移動として解釈（latch 更新しない）
        //  - RT 非押下: latch 更新（edge 時に同方向なら toggle off、別方向なら latch）
        val rawLsDir = when {
            lStickUp -> DevaLsDirection.UP
            lStickRight -> DevaLsDirection.RIGHT
            lStickDown -> DevaLsDirection.DOWN
            lStickLeft -> DevaLsDirection.LEFT
            else -> DevaLsDirection.NEUTRAL
        }
        val lsPushEdge = rawLsDir != DevaLsDirection.NEUTRAL && rawLsDir != prevDevaRawLsDir
        if (rtNow) {
            // RT 押下中: カーソル移動
            if (lsPushEdge) {
                when (rawLsDir) {
                    DevaLsDirection.LEFT -> emitCursor(-1)
                    DevaLsDirection.RIGHT -> emitCursor(1)
                    DevaLsDirection.UP -> emitCursorVertical(-1)
                    DevaLsDirection.DOWN -> emitCursorVertical(1)
                    DevaLsDirection.NEUTRAL -> {}
                }
                devaRtUsedForCursor = true
            }
        } else if (lsPushEdge) {
            // 通常: latch 更新
            devaLsDir = if (devaLsDir == rawLsDir) DevaLsDirection.NEUTRAL else rawLsDir
        }
        val varga = resolveDevaVarga(devaLsDir)

        // --- D-pad 方向（現在）---
        val dpadDir = when {
            gp.dpadUp -> DevaDpadDir.UP
            gp.dpadRight -> DevaDpadDir.RIGHT
            gp.dpadDown -> DevaDpadDir.DOWN
            gp.dpadLeft -> DevaDpadDir.LEFT
            else -> DevaDpadDir.NONE
        }
        // 「前回と違う非 NONE 方向」= 新規押下エッジ（方向 swap も含む）
        val dpadEdge = dpadDir != DevaDpadDir.NONE && dpadDir != prevDevaDpadDir

        // --- LB edge（鼻音）---
        val lbEdge = gp.lb && !prevLB

        // --- Face button（Devanagari 独自配置: RB は nukta に譲るので除外）---
        val face: VowelButton? = when {
            gp.buttonY -> VowelButton.U   // Y (上) = a
            gp.buttonB -> VowelButton.E   // B (右) = i
            gp.buttonA -> VowelButton.O   // A (下) = u
            gp.buttonX -> VowelButton.I   // X (左) = e
            else -> null
        }
        val faceEdge = face != null && face != prevDevaFace

        // === 子音 emission ===
        if (dpadEdge) {
            val consonant: Char? = if (devaNonVargaActive) {
                val nvIdx = resolveDevaNonVargaIndex(dpadDir)
                if (nvIdx != null) {
                    if (devaNonVargaLayer == DevaNonVargaLayer.SIBILANT) {
                        DEVA_NONVARGA_SIBILANT[nvIdx]
                    } else {
                        DEVA_NONVARGA_SEMIVOWEL[nvIdx]
                    }
                } else null
            } else {
                val stopIdx = resolveDevaStopIndex(dpadDir)
                if (stopIdx != null) DEVA_VARGA_CONSONANTS[varga.index][stopIdx] else null
            }
            if (consonant != null) {
                val out = devanagariComposer.inputConsonant(consonant)
                emitInsert(out.text, out.replaceCount)
                // 非 varga サブレイヤーは 1 文字入力で自動 OFF（one-shot）。
                // 連続 2 文字非 varga が必要な場合は L3 を再度押す。
                if (devaNonVargaActive) {
                    devaNonVargaLayer = DevaNonVargaLayer.OFF
                }
                // 前置シフト: 左手側出力で LS latch を消費してリセット。
                // 次の子音は再度 LS を flick して指定する。
                devaLsDir = DevaLsDirection.NEUTRAL
            }
        }

        // === 鼻音（LB 単独）emission ===
        // LB は常に「現 LS 方向の varga 鼻音」を発火（非 varga 状態に無関係）。
        // non-varga 中の LB も varga 鼻音として扱う（LS 方向が 5 varga いずれかを指す）。
        if (lbEdge) {
            val nasal = DEVA_VARGA_CONSONANTS[varga.index][4]
            val out = devanagariComposer.inputConsonant(nasal)
            emitInsert(out.text, out.replaceCount)
            // 前置シフト: 左手側出力で LS latch を消費してリセット。
            devaLsDir = DevaLsDirection.NEUTRAL
        }

        // === 母音 emission ===
        // 合成中（子音直後）なら matra、そうでなければ independent vowel。
        // composer.inputMatra() が null を返したら independent を試す。
        // LT 同時押しで拡張母音 (LT+A=ṛ)。ओ は RB 単押しに昇格したので LT+Y は通常 अ。
        if (faceEdge && face != null) {
            val matra = if (ltNow) (DEVA_FACE_VOWEL_MATRA_LT[face] ?: DEVA_FACE_VOWEL_MATRA[face])
                        else DEVA_FACE_VOWEL_MATRA[face]
            val indep = if (ltNow) (DEVA_FACE_VOWEL_INDEPENDENT_LT[face] ?: DEVA_FACE_VOWEL_INDEPENDENT[face])
                        else DEVA_FACE_VOWEL_INDEPENDENT[face]
            if (matra != null && indep != null) {
                val matraOut = devanagariComposer.inputMatra(matra)
                if (matraOut != null) {
                    emitInsert(matraOut.text, matraOut.replaceCount)
                } else {
                    val out = devanagariComposer.inputIndependentVowel(indep)
                    emitInsert(out.text, out.replaceCount)
                }
            }
        }

        // === LT + RT 同時押し: visarga (ः) ===
        // 両トリガーが held 状態に遷移したフレームで visarga を emit。
        // halant 発火を抑止するため devaRtUsedForCursor を true にする。
        val bothTriggersHeld = ltNow && rtNow
        val bothTriggersWerePrevHeld = prevLT && prevRT
        if (bothTriggersHeld && !bothTriggersWerePrevHeld) {
            val out = devanagariComposer.inputVisarga()
            if (out != null) {
                emitInsert(out.text, out.replaceCount)
                devaRtUsedForCursor = true
            }
        }

        // === RT release edge: カーソル使用していなければ halant を emit ===
        // （RT press edge のリセットは LS handling より前に済ませてある）
        if (!rtNow && prevRT) {
            if (!devaRtUsedForCursor) {
                val out = devanagariComposer.inputHalant()
                if (out != null) emitInsert(out.text, out.replaceCount)
            }
            devaRtUsedForCursor = false
        }

        // === RB edge: ओ（単押し）/ nukta（LT 同時押し）===
        // ओ は Hindi で頻出なので RB 単押しに配置。nukta は稀なので LT+RB。
        if (gp.rb && !prevRB) {
            if (ltNow) {
                val out = devanagariComposer.inputNukta()
                if (out != null) emitInsert(out.text, out.replaceCount)
            } else {
                val matraOut = devanagariComposer.inputMatra('ो')
                if (matraOut != null) {
                    emitInsert(matraOut.text, matraOut.replaceCount)
                } else {
                    val out = devanagariComposer.inputIndependentVowel('ओ')
                    emitInsert(out.text, out.replaceCount)
                }
            }
        }

        // === RS ↑: anusvara ↔ chandrabindu トグル / LT 同時押しで candra（ॉ ॅ）===
        // ★同じ RS↑ に置いたのは、ं ँ ॉ ॅ が**どれも行の上に付く印**だから
        //   （名前でも揃う —— चन्द्रबिन्दु = candra + bindu）。
        // ★ただし**同じ巡回には混ぜない**: anusvara は末尾へ足す操作で「もう一度で外れる」が
        //   成り立つが、candra は母音記号の**置換**なので戻り先が無い。
        if (rStickUp && !prevRStickUp) {
            val out = if (ltNow) devanagariComposer.applyCandra()
                      else devanagariComposer.toggleAnusvara()
            if (out != null) emitInsert(out.text, out.replaceCount)
        }

        // === RS →: 長母音 post-shift（直前 matra / 独立母音を長形に）===
        if (rStickRight && !prevRStickRight) {
            val out = devanagariComposer.applyLongShift()
            if (out != null) emitInsert(out.text, out.replaceCount)
        }

        // --- 次フレーム用 state 保存 ---
        prevDevaDpadDir = dpadDir
        prevDevaFace = face
        prevDevaRawLsDir = rawLsDir
    }

}
