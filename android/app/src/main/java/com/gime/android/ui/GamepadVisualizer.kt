package com.gime.android.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gime.android.input.GamepadInputManager

// IME（`ime/GimeInputView.kt`）が描くビジュアライザの部品: 候補 / composing・D-pad・
// フェイスボタン・スティック・肩・段の見出し。
//
// ★アプリ単体の画面（エディタ + 独立したビジュアライザ）は 2026-11-19 に撤去した。
//   ゲームパッドを受ける道が IME とアプリの 2 本あった（`GamepadInputManager` の実体・
//   コールバックの配線・イベント処理がそれぞれ別）ので、IME の 1 本に畳んだ。
//   アプリは設定 + 試し打ちの欄（`MainScreen.kt`）で、試し打ちも IME を通る。

/// 変換候補のポップアップ（フォーカス中の文節の 1 ページ分を縦に並べ、下に点列）。
///
/// ★へちまの候補窓と同じ形: 縦並び・番号・選択行を塗る・下に点列。置き場所は
///   `ime/GimeInputView.kt`（選んでいる文節の真下 / 位置が取れなければバーの真上）。
///   相手のアプリの上に浮くので、影と細い枠を付けた札にする。
/// ★「未変換：」「変換中：」の行は 2026-11-19 に撤去した（打ちかけは相手の入力欄に出ている。
///   「いまどの文節か」は入力欄の装飾 `GimeInputMethodService.styledComposing` と、この札の位置が示す）。
/// - 札を出す条件・並べる候補は言語ごとに `GamepadInputManager.popup*` が決める
///   （日本語 = 変換中で候補が 2 つ以上、中国語 = 打ちかけがあり候補が 1 つ以上）
@Composable
fun CandidateOverlay(
    inputManager: GamepadInputManager,
) {
    if (!inputManager.popupVisible) return
    val colors = MaterialTheme.colorScheme
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = colors.surfaceContainer,
        shadowElevation = 6.dp,
        border = androidx.compose.foundation.BorderStroke(0.5.dp, colors.outlineVariant),
    ) {
        Column(
            modifier = Modifier
                .width(IntrinsicSize.Max)
                .widthIn(min = 120.dp, max = 280.dp)
                .padding(vertical = 4.dp),
        ) {
            inputManager.popupCandidates.forEachIndexed { i, cand ->
                val isSelected = i == inputManager.popupSelectedInWindow
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(if (isSelected) colors.primaryContainer else Color.Transparent)
                        .padding(horizontal = 10.dp, vertical = 5.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "${i + 1}",
                        color = if (isSelected) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        fontSize = 12.sp,
                        modifier = Modifier.width(18.dp),
                    )
                    Text(
                        text = cand,
                        color = if (isSelected) colors.onPrimaryContainer else colors.onSurface,
                        fontSize = 18.sp,
                        maxLines = 1,
                    )
                }
            }
            // ページの位置は点列で（へちまの pageDots / iOS の CandidatePopup と同じ）
            if (inputManager.popupPageCount >= 2) {
                CandidatePageDots(
                    pages = inputManager.popupPageCount,
                    page = inputManager.popupPageIndex,
                    modifier = Modifier.padding(start = 10.dp, top = 4.dp, bottom = 4.dp),
                )
            }
        }
    }
}

/// 候補のページ位置の点列。★へちまの `pageDots` と同じ語彙: 全体のページ数と現在地を
/// **数えずに**掴めるようにするためのもの。点が多すぎて数えられない領域（9 ページ以上）では
/// 素直に `n/N` へ倒す。候補は 5 件 × 最大 40 件 = 8 ページなので、通常は常に点で出る。
@Composable
private fun CandidatePageDots(pages: Int, page: Int, modifier: Modifier = Modifier) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    if (pages > 8) {
        Text("${page + 1}/$pages", color = muted, fontSize = 11.sp, modifier = modifier)
        return
    }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(pages) { i ->
            val on = i == page
            Box(
                modifier = Modifier
                    .size(6.dp)
                    .then(
                        if (on) Modifier.background(muted, androidx.compose.foundation.shape.CircleShape)
                        else Modifier.border(
                            1.dp, muted.copy(alpha = 0.55f), androidx.compose.foundation.shape.CircleShape,
                        )
                    ),
            )
        }
    }
}

// D-pad のどの方向が activeRow に対応するか
private fun dpadDirectionForRow(row: Int): Int = when (row) {
    1, 6 -> 1  // left
    2, 7 -> 2  // up
    3, 8 -> 3  // right
    4, 9 -> 4  // down
    else -> 0  // neutral (center)
}

/// パネル（IME の地）の色。★ボタンの [keyColor] と組で使う
@Composable
internal fun panelColor(): Color = MaterialTheme.colorScheme.surfaceContainer

/// ボタン（D-pad / フェイス / スティック / 肩）の地の色。
///
/// ★**Gboard の文字キーと同じ色**（Pixel 10 で Gboard を撮って画素で突き合わせた）:
///   - 明るいテーマ: 地 = `surfaceContainer`、ボタン = `surfaceContainerLowest`（白）。Gboard も地 ≒ (238,238,236)・文字キー = 白
///   - 暗いテーマ: 地 = `surfaceContainer` (24,26,25)、ボタン = `surfaceBright` (42,45,43)。Gboard の文字キーと同じ
///     （コントラスト比 1.26）
/// ★暗いテーマは当初 `surfaceContainerHighest` にして (36,38,37) = 比 1.15 しか無く、見分けにくかった
///   （2026-11-21 の指摘）。★`surfaceVariant` は新しい Material 3 では古い役割名で、Android 14 以降の配色では
///   `surfaceContainerHighest` と**同じ色**が割り当てられている —— 名前を替えても色は変わらなかった。
///   地を `surfaceContainerLowest`（真っ黒）に下げると比 1.51 になるが、ナビゲーションバーの帯と境目が出るので採らず、
///   Gboard に揃えた
@Composable
internal fun keyColor(): Color =
    if (androidx.compose.foundation.isSystemInDarkTheme()) MaterialTheme.colorScheme.surfaceBright
    else MaterialTheme.colorScheme.surfaceContainerLowest

/// フォント本来の ascent/descent 余白を削除し、line height をフォントサイズと
/// 一致させた「縦方向のズレが最小化された」テキストスタイル。
/// ボタンのラベル文字列など、Box の Center に置いたときに上下対称に見えるように
/// 全ボタン系（D-pad / フェイス / スティック / ショルダー / 言語ラベル等）で
/// 共通利用する。`internal` で GimeInputView からも参照可能。
internal fun tightTextStyle(
    fontSize: androidx.compose.ui.unit.TextUnit,
    color: Color,
): TextStyle = TextStyle(
    fontSize = fontSize,
    color = color,
    lineHeight = fontSize,
    // ★字面を箱の中心へ持ち上げる。行の箱はフォントの上端・下端の値で中央に揃うが、
    //   日本語の字面はその中心より下にある —— 実測（Pixel 10・16sp の「あ」）で字面の下端が
    //   箱の下端にほぼ接し、上には 6px 空いていた（札の中で上 20px / 下 14px）。
    //   字の大きさに比例させるので、どの大きさでも同じ割合で直る。
    //   ★0.06 では見出しが上 18 / 下 16、肩・D-pad も 1〜2px 下寄りのままだった → 0.09
    baselineShift = androidx.compose.ui.text.style.BaselineShift(0.09f),
    platformStyle = PlatformTextStyle(includeFontPadding = false),
    lineHeightStyle = LineHeightStyle(
        alignment = LineHeightStyle.Alignment.Center,
        trim = LineHeightStyle.Trim.Both,
    ),
)

/// 統一レイアウトのビジュアライザ本体。
///
/// レイアウト（全モード共通、言語切替で揺れない）:
/// ```
/// [LT][LB]                                  [RB][RT]   ← 上段: ショルダー＋トリガー
/// [LS◯]  [D-pad 5cell]   [Face 4dir]   [RS◯]          ← 中段: スティック + クラスタ
/// R: ↑... ↓... ←... →...                              ← 下段: RS 方向ヒント（参照用）
/// ```
///
/// - D-pad: 中央セルあり 5 セル。中央セルは LS が neutral のとき face buttons が
///   出すデフォルト出力を表示するので、ユーザーはどの方向に倒すと何が出るかを
///   一覧できる。
/// - フェイスボタン: 中央なし 4 方向（X=左 / Y=上 / B=右 / A=下）。
/// - LS / RS: 単一円 + 方向ドット。LS の中央ラベルはスティックの「役割」を表示する
///   （Devanagari の varga 代表子音など）。
/// - Devanagari の LS latch は中立に戻っても primary 色のドットが残る。
/// - ボタン形状: D-pad / ショルダー = 角丸矩形 / フェイスボタン・スティック = 円。
@Composable
fun DpadDisplay(
    inputManager: GamepadInputManager,
    /// 十字キーと左スティックを入れ替えているか。★入れ替えたら絵の並びも入れ替えて、
    /// 子音の行を選ぶ部品（十字の絵）を一番左 = 左スティックの位置に置く
    swapDpadAndLeftStick: Boolean = false,
) {
    val mode = inputManager.currentMode
    val activeRow = inputManager.activeRow
    val isLB = inputManager.activeLayer == GamepadInputManager.ActiveLayer.LB
    val dir = dpadDirectionForRow(activeRow)
    val englishShift = inputManager.englishCapsLock || inputManager.englishSmartCaps || inputManager.englishShiftNext
    val isRT = inputManager.btnRT

    // 現在アクティブな D-pad 方向のフェイスボタン文字（RB ラベル等の動的表示に使用）
    val activeRowFaceChars: Array<String> = getFaceChars(mode, activeRow, englishShift, isRT, inputManager)

    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        // 上段: ショルダー & トリガー
        // 左 [LB][LT]、右 [RT][RB]。★トリガーを内側に置く（iOS / Higgins / zenmai と同じ）。
        //   実機ではショルダーの下にトリガーがあり、2 次元に潰すときは「中央に近いほど
        //   押しやすい」に合わせた方が指の感覚と揃う。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ShoulderChip(label = lbLabel(mode, isLB, inputManager), pressed = inputManager.btnLB)
                ShoulderChip(label = ltLabel(mode, inputManager), pressed = inputManager.btnLT)
            }
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                ShoulderChip(label = rtLabel(mode, inputManager), pressed = inputManager.btnRT)
                ShoulderChip(label = rbLabel(mode, activeRowFaceChars, inputManager), pressed = inputManager.btnRB)
            }
        }

        // 中段: LS | D-pad | Face buttons | RS
        // LS / RS は内部 3×3 グリッドに方向別ラベルを直接表示するので、
        // 下段に分離していたテキストヒントは廃止。
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (swapDpadAndLeftStick) {
                DpadCluster3x3(mode = mode, isLB = isLB, dir = dir, englishShift = englishShift, inputManager = inputManager)
                StickIndicator(role = StickRole.LEFT, mode = mode, inputManager = inputManager)
            } else {
                StickIndicator(role = StickRole.LEFT, mode = mode, inputManager = inputManager)
                DpadCluster3x3(mode = mode, isLB = isLB, dir = dir, englishShift = englishShift, inputManager = inputManager)
            }
            FaceButtons3x3(faceChars = activeRowFaceChars, inputManager = inputManager, dimmed = faceDimmed(inputManager))
            StickIndicator(role = StickRole.RIGHT, mode = mode, inputManager = inputManager)
        }
    }
}

/// D-pad 5 セル（中央あり）。中央セルは LS が neutral のとき face buttons が出す
/// row 0 のチャー、または当該モードの「デフォルト出力」を表示する。
/// LS が他方向のときも 5 セル全体は変わらず、活性セルだけ primaryContainer で
/// ハイライトされる仕組みなので、ユーザーは「どの方向に倒すと何が出るか」を
/// 一覧できる。
@Composable
private fun DpadCluster3x3(
    mode: com.gime.android.engine.GamepadInputMode,
    isLB: Boolean,
    dir: Int,
    englishShift: Boolean,
    inputManager: GamepadInputManager,
) {
    // ★D-pad とフェイスボタンは同じ大きさ（BUTTON_CELL）・同じ字の大きさ（BUTTON_FONT）。
    val cellSize = BUTTON_CELL
    val offset = if (isLB) 5 else 0
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        ClusterCell(mode, 2 + offset, dir == 2, englishShift, inputManager, cellSize)
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            ClusterCell(mode, 1 + offset, dir == 1, englishShift, inputManager, cellSize)
            ClusterCell(mode, 0 + offset, dir == 0, englishShift, inputManager, cellSize)
            ClusterCell(mode, 3 + offset, dir == 3, englishShift, inputManager, cellSize)
        }
        ClusterCell(mode, 4 + offset, dir == 4, englishShift, inputManager, cellSize)
    }
}

/// D-pad / フェイスボタンの 1 マスの大きさ。★2 つを揃える（iOS と同じく「同じ種類の
/// ボタン」に見えるように）。スティック 68dp ×2 と並べて 344dp = Pixel 10 の縦（約 388dp）に収まる。
/// ★36dp だとスティックの字を大きくする余地が無かった（実機の指摘で 1 段階縮めた）
private val BUTTON_CELL = 32.dp

/// D-pad / フェイスボタン / ショルダーの字の大きさ（1 マスに 1 語のとき）。★3 つを揃える
private val BUTTON_FONT = 13.sp

/// スティックの外径・方向セル・字。★字は 9sp では実機で読めなかった（iOS も同じ指摘で
/// 1.5 倍にした）。ラベルはすべて 1 字なので、セル 20dp に 12sp で収まる
private val STICK_OUTER = 68.dp
private val STICK_CELL = 20.dp
private val STICK_FONT = 12.sp

/// 1 つの D-pad セル。英語は 4 文字を十字配置（フェイスボタンの向きと対応）で表示し、
/// 日本語 / 韓国語 / Devanagari は 1 語を中央に表示する。
@Composable
private fun ClusterCell(
    mode: com.gime.android.engine.GamepadInputMode,
    row: Int,
    isActive: Boolean,
    englishShift: Boolean,
    inputManager: GamepadInputManager,
    size: androidx.compose.ui.unit.Dp,
) {
    val chars = getCellChars(mode, row, englishShift, inputManager)
    val bg = if (isActive) MaterialTheme.colorScheme.primaryContainer
             else keyColor()
    val fg = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer
             else MaterialTheme.colorScheme.onSurfaceVariant
    // ★中国語・注音の声母待ちは英語と同じ十字（行の声母 4 つを X 左・Y 上・B 右・A 下に）。
    //   韵母は ang / iong / ㄧㄢ のように長く 32dp に収まらないので、行の頭の 1 つだけ（日本語の「か行」と同じ作り）
    val isSingle = mode != com.gime.android.engine.GamepadInputMode.ENGLISH && chars.size <= 1
    val tightStyle = tightTextStyle(fontSize = 10.sp, color = fg)
    val bigTightStyle = tightTextStyle(fontSize = BUTTON_FONT, color = fg)
    Box(
        modifier = Modifier
            .size(size)
            .background(bg, RoundedCornerShape(8.dp)),
        contentAlignment = Alignment.Center,
    ) {
        if (isSingle) {
            if (chars.isNotEmpty() && chars[0].isNotEmpty()) {
                val style = if (mode == com.gime.android.engine.GamepadInputMode.CHINESE || mode == com.gime.android.engine.GamepadInputMode.ZHUYIN)
                    tightTextStyle(fontSize = labelFontSize(chars[0]), color = fg) else bigTightStyle
                Text(chars[0], style = style)
            }
            return@Box
        }
        // 英語: 4 文字を十字配置（上=row[2]、下=row[4]、左=row[1]、右=row[3]）。
        // 中央（row[0] = RB の数字）は getCellChars が空にしてある（iOS と同じ）。
        // 上下は align(TopCenter/BottomCenter) でセル端に張り付け、
        // padding=0 で物理的に中央セルから離す。
        if (chars.size > 2 && chars[2].isNotEmpty()) {
            Text(chars[2], style = tightStyle, modifier = Modifier.align(Alignment.TopCenter))
        }
        if (chars.size > 4 && chars[4].isNotEmpty()) {
            Text(chars[4], style = tightStyle, modifier = Modifier.align(Alignment.BottomCenter))
        }
        if (chars.size > 1 && chars[1].isNotEmpty()) {
            Text(chars[1], style = tightStyle,
                modifier = Modifier.align(Alignment.CenterStart).padding(start = 2.dp))
        }
        if (chars.size > 3 && chars[3].isNotEmpty()) {
            Text(chars[3], style = tightStyle,
                modifier = Modifier.align(Alignment.CenterEnd).padding(end = 2.dp))
        }
        if (chars.isNotEmpty() && chars[0].isNotEmpty()) {
            Text(chars[0], style = tightStyle)
        }
    }
}

/// D-pad の 1 セル内に表示する文字列を返す。
/// - Japanese: 行の名前 1 語（[か行]）。★iOS と同じ。かなはフェイスボタン側に出る
/// - English: 4 文字の十字配置（[空, left, up, right, down]）。中央の数字は出さない（iOS と同じ）
/// - Korean / Devanagari: 単一文字（[char]）
/// - 該当行が無いときは空配列
private fun getCellChars(
    mode: com.gime.android.engine.GamepadInputMode,
    row: Int,
    englishShift: Boolean,
    inputManager: GamepadInputManager,
): Array<String> {
    return when (mode) {
        com.gime.android.engine.GamepadInputMode.JAPANESE ->
            arrayOf(com.gime.android.engine.ROW_NAMES.getOrElse(row) { "" })
        com.gime.android.engine.GamepadInputMode.ENGLISH -> {
            val r = englishRow(row, englishShift) ?: return emptyArray()
            arrayOf("") + r.drop(1)
        }
        com.gime.android.engine.GamepadInputMode.KOREAN -> {
            val labels = if (row < 5) com.gime.android.engine.KOREAN_DPAD_LABELS_BASE
            else com.gime.android.engine.KOREAN_DPAD_LABELS_LB
            val single = when (row % 5) {
                0 -> labels.center; 1 -> labels.left; 2 -> labels.up
                3 -> labels.right; 4 -> labels.down; else -> ""
            }
            arrayOf(single)
        }
        com.gime.android.engine.GamepadInputMode.DEVANAGARI -> {
            // Devanagari は activeRow を使わず、devaLsDir と devaNonVargaActive で
            // 4 方向の 1 文字を直接決める。row パラメータをそのまま方向 index として使う。
            // 中央セル (row 0 / 5) は LB ショルダー（鼻音）と内容が重複するので空。
            val idx = row % 5
            if (idx == 0) return arrayOf("")
            val all: Array<String> = if (inputManager.devaNonVargaActive) {
                // ★D-pad に出る字そのものが「いまどちらの層か」の表示を兼ねる。
                com.gime.android.engine.devaNonVargaDisplayChars(
                    inputManager.devaNonVargaLayer ==
                        com.gime.android.input.GamepadInputManager.DevaNonVargaLayer.SIBILANT
                )
            } else {
                com.gime.android.engine.devaVargaDisplayChars(
                    com.gime.android.engine.resolveDevaVarga(inputManager.devaLsDir)
                )
            }
            // all は [center, left, up, right, down] 順。row index 1..4 が 4 方向に対応。
            arrayOf(all.getOrElse(idx) { "" })
        }
        com.gime.android.engine.GamepadInputMode.CHINESE, com.gime.android.engine.GamepadInputMode.ZHUYIN -> chineseRowLabels(row, inputManager)
    }
}

/// 中国語・注音の D-pad の札。
/// - 声母待ち = その行の声母を英語と同じ十字に（[中央, X 左, Y 上, B 右, A 下]。打てない欄は空）。
///   声母が 1 つだけの行（ゼロ）は中央に 1 つ
/// - 韵母待ち = その行の頭の韵母 1 つ（a / ai / an / i / iu / ing / u / ui / ü / ∅）
/// - 声調待ち = 無し（行は使わない）
private fun chineseRowLabels(row: Int, m: GamepadInputManager): Array<String> {
    val zhuyin = m.currentMode == com.gime.android.engine.GamepadInputMode.ZHUYIN
    if (m.chineseExpectingTone) return arrayOf("")
    if (m.chineseExpectingFinal) {
        return arrayOf(com.gime.android.engine.Shuangpin.FINALS.getOrNull(row)?.firstOrNull()
            ?.let { finalCellLabel(it, zhuyin) } ?: "")
    }
    val cols = (0 until 4).map { col -> initialAtFor(row, col, zhuyin)?.let { initialCellLabel(it, zhuyin) } ?: "" }
    val present = cols.filter { it.isNotEmpty() }
    if (present.isEmpty()) return arrayOf("")
    if (present.size == 1) return arrayOf(present[0])
    return arrayOf("") + cols
}

private fun initialAtFor(row: Int, col: Int, zhuyin: Boolean): String? =
    if (zhuyin) com.gime.android.engine.Shuangpin.initialAtZhuyin(row, col)
    else com.gime.android.engine.Shuangpin.initialAt(row, col)

/// 声母の札（注音なら ㄅ…、ピンインなら b…。零声母は ∅）
private fun initialCellLabel(initial: String, zhuyin: Boolean): String {
    val shuangpin = com.gime.android.engine.Shuangpin
    return if (zhuyin) shuangpin.ZHUYIN_INITIALS[initial] ?: shuangpin.initialLabel(initial)
    else shuangpin.initialLabel(initial)
}

/// 韵母の札（注音なら ㄧㄢ…、ピンインなら ian…。空韵は ∅）
private fun finalCellLabel(final: String, zhuyin: Boolean): String {
    val shuangpin = com.gime.android.engine.Shuangpin
    return if (zhuyin) shuangpin.ZHUYIN_FINALS[final] ?: final else shuangpin.finalLabel(final)
}

/// 札の字数に合わせた字の大きさ（中国語の韵母 `iang` などを 32dp の円に収める）
private fun labelFontSize(label: String): androidx.compose.ui.unit.TextUnit = when {
    label.length <= 2 -> BUTTON_FONT
    label.length == 3 -> 11.sp
    else -> 9.sp
}

/// 現在アクティブな D-pad 方向でフェイスボタン (X/Y/A/B/RB) を押すと出る文字。
/// RB ラベルの動的表示や、韓国語/Devanagari の母音フェイスボタン表示に使う。
private fun getFaceChars(
    mode: com.gime.android.engine.GamepadInputMode,
    activeRow: Int,
    englishShift: Boolean,
    rtPressed: Boolean,
    inputManager: GamepadInputManager,
): Array<String> {
    return when (mode) {
        com.gime.android.engine.GamepadInputMode.KOREAN ->
            if (rtPressed) com.gime.android.engine.KOREAN_VOWEL_CHARS_SHIFTED
            else com.gime.android.engine.KOREAN_VOWEL_CHARS_BASE
        com.gime.android.engine.GamepadInputMode.DEVANAGARI -> {
            // [center=RB ラベル相当, X=ए, Y=अ, B=इ, A=उ/ऋ]
            // varnamala 時計回り。LT 押下で A 方向 (down) のみ ऋ にシフト。
            val downChar = if (inputManager.btnLT) "ऋ" else "उ"
            arrayOf("", "ए", "अ", "इ", downChar)
        }
        // [RB, X, Y, B, A]。★D-pad の表示（getCellChars）とは別物 —— RB ラベルが [0] を使う
        com.gime.android.engine.GamepadInputMode.JAPANESE ->
            com.gime.android.engine.KANA_TABLE.getOrNull(activeRow) ?: emptyArray()
        com.gime.android.engine.GamepadInputMode.ENGLISH ->
            englishRow(activeRow, englishShift) ?: emptyArray()
        // [RB = 行の数字, X, Y, B, A]。声母待ち = 声母表、韵母待ち = 韵母表、
        // 声調待ち（注音）= [軽声, 第一声, 第二声, 第三声, 第四声]（左から時計回り）
        com.gime.android.engine.GamepadInputMode.CHINESE, com.gime.android.engine.GamepadInputMode.ZHUYIN -> {
            val shuangpin = com.gime.android.engine.Shuangpin
            val zhuyin = mode == com.gime.android.engine.GamepadInputMode.ZHUYIN
            if (inputManager.chineseExpectingTone) {
                arrayOf(shuangpin.toneLabel(5)) + (1..4).map { shuangpin.toneLabel(it) }
            } else {
                val digit = com.gime.android.engine.ENGLISH_TABLE.getOrNull(activeRow)?.getOrNull(0) ?: ""
                val cells = (0 until 4).map { col ->
                    if (inputManager.chineseExpectingFinal) {
                        shuangpin.finalAt(activeRow, col)?.let { finalCellLabel(it, zhuyin) } ?: ""
                    } else {
                        initialAtFor(activeRow, col, zhuyin)?.let { initialCellLabel(it, zhuyin) } ?: ""
                    }
                }
                arrayOf(digit) + cells
            }
        }
    }
}

/// 押しても何も出ないフェイスボタン（[X, Y, B, A]）。中国語の韵母待ちで、打ちかけの声母と
/// 組めない韵母を薄くする（j の後の a・b の後の ü など）。ほかのモードは null
private fun faceDimmed(m: GamepadInputManager): BooleanArray? {
    if (!m.isChineseMode || !m.chineseExpectingFinal) return null
    val pending = m.chinesePendingInitial ?: return null
    val shuangpin = com.gime.android.engine.Shuangpin
    val zhuyin = m.currentMode == com.gime.android.engine.GamepadInputMode.ZHUYIN
    return BooleanArray(4) { col ->
        val final = shuangpin.finalAt(m.activeRow, col)
        final == null || (if (zhuyin) shuangpin.spellZhuyin(pending, final) else shuangpin.spell(pending, final)) == null
    }
}

/// 英語 T9 の 1 行（[数字, X, Y, B, A]）。シフト中は大文字にする
private fun englishRow(row: Int, englishShift: Boolean): Array<String>? {
    val r = com.gime.android.engine.ENGLISH_TABLE.getOrNull(row) ?: return null
    return if (englishShift) r.map { it.uppercase() }.toTypedArray() else r
}

/// フェイスボタン 4 方向（中央なし）。Y=上、X=左、B=右、A=下。
/// 全モード共通で同じレイアウト・サイズを使う。chars が 5 要素未満の場合は空表示。
@Composable
private fun FaceButtons3x3(
    faceChars: Array<String>,
    inputManager: GamepadInputManager,
    /// [X, Y, B, A] のうち薄くするもの（押しても何も出ない）。null なら全部ふつう
    dimmed: BooleanArray? = null,
) {
    val chars = if (faceChars.size >= 5) faceChars else arrayOf("", "", "", "", "")
    val cellSize = BUTTON_CELL
    fun dim(col: Int) = dimmed?.getOrNull(col) == true
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        FaceButton(chars[2], inputManager.btnY, size = cellSize, dimmed = dim(1))
        Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            FaceButton(chars[1], inputManager.btnX, size = cellSize, dimmed = dim(0))
            Spacer(modifier = Modifier.size(cellSize))
            FaceButton(chars[3], inputManager.btnB, size = cellSize, dimmed = dim(2))
        }
        FaceButton(chars[4], inputManager.btnA, size = cellSize, dimmed = dim(3))
    }
}

/// LS / RS の役割識別。center label と方向ドット計算に使う。
private enum class StickRole { LEFT, RIGHT }

/// iOS 版 `rightStickGrid` 風のスティックビジュアライザ。直径 60dp の円の内部に
/// 3×3 グリッドを敷き、上下左右にモード別の役割ラベルを直接表示する。
/// 中央セルはクリック時の動作（確定・取消）を表示し、Devanagari LS のみ
/// 現在 latch している varga の代表子音 (क/च/ट/त/प) を出す。
///
/// 仕様:
///   - 物理的に倒している方向セルは primaryContainer で活性表示。
///   - LS クリック中（btnLS=true）は中央セルが primary で活性表示。
///   - Devanagari の LS latch は物理ドットが neutral に戻っても活性表示が残る。
@Composable
private fun StickIndicator(
    role: StickRole,
    mode: com.gime.android.engine.GamepadInputMode,
    inputManager: GamepadInputManager,
) {
    val outerSize = STICK_OUTER
    val cellSize = STICK_CELL
    val pressed = if (role == StickRole.LEFT) inputManager.btnLS else inputManager.btnRS
    // Devanagari の非 varga モード中は LS 方向に意味がないため、物理 dir も
    // latch 表示も抑止する（方向セルが無意味にハイライトされるのを防ぐ）。
    val suppressLsDirection = role == StickRole.LEFT &&
        mode == com.gime.android.engine.GamepadInputMode.DEVANAGARI &&
        inputManager.devaNonVargaActive
    val dir = when {
        suppressLsDirection -> GamepadInputManager.StickDirection.NEUTRAL
        role == StickRole.LEFT -> inputManager.lStickDir
        else -> inputManager.rStickDir
    }
    // Devanagari の LS latch を「保持表示」として方向セル活性で示す。物理 dir が
    // neutral でも latchDir は残るので、ユーザーは LS から指を離した後も varga
    // 選択状態を視認できる。非 varga モード中は latch 表示も抑止。
    val latchDir: GamepadInputManager.StickDirection = if (
        role == StickRole.LEFT &&
        mode == com.gime.android.engine.GamepadInputMode.DEVANAGARI &&
        !inputManager.devaNonVargaActive
    ) {
        when (inputManager.devaLsDir) {
            com.gime.android.engine.DevaLsDirection.UP -> GamepadInputManager.StickDirection.UP
            com.gime.android.engine.DevaLsDirection.DOWN -> GamepadInputManager.StickDirection.DOWN
            com.gime.android.engine.DevaLsDirection.LEFT -> GamepadInputManager.StickDirection.LEFT
            com.gime.android.engine.DevaLsDirection.RIGHT -> GamepadInputManager.StickDirection.RIGHT
            com.gime.android.engine.DevaLsDirection.NEUTRAL -> GamepadInputManager.StickDirection.NEUTRAL
        }
    } else GamepadInputManager.StickDirection.NEUTRAL

    fun cellLabel(d: GamepadInputManager.StickDirection): String =
        stickDirectionLabel(role, d, mode, inputManager)
    val centerLabel = stickCenterLabel(role, mode, inputManager)

    Box(
        modifier = Modifier
            .size(outerSize)
            .background(
                keyColor(),
                androidx.compose.foundation.shape.CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            // 上行: ↑ のみ
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Spacer(modifier = Modifier.size(cellSize))
                StickCell(
                    label = cellLabel(GamepadInputManager.StickDirection.UP),
                    isActive = dir == GamepadInputManager.StickDirection.UP ||
                               latchDir == GamepadInputManager.StickDirection.UP,
                    size = cellSize,
                )
                Spacer(modifier = Modifier.size(cellSize))
            }
            // 中行: ← center →
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                StickCell(
                    label = cellLabel(GamepadInputManager.StickDirection.LEFT),
                    isActive = dir == GamepadInputManager.StickDirection.LEFT ||
                               latchDir == GamepadInputManager.StickDirection.LEFT,
                    size = cellSize,
                )
                StickCell(
                    label = centerLabel,
                    isActive = pressed,
                    size = cellSize,
                )
                StickCell(
                    label = cellLabel(GamepadInputManager.StickDirection.RIGHT),
                    isActive = dir == GamepadInputManager.StickDirection.RIGHT ||
                               latchDir == GamepadInputManager.StickDirection.RIGHT,
                    size = cellSize,
                )
            }
            // 下行: ↓ のみ
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                Spacer(modifier = Modifier.size(cellSize))
                StickCell(
                    label = cellLabel(GamepadInputManager.StickDirection.DOWN),
                    isActive = dir == GamepadInputManager.StickDirection.DOWN ||
                               latchDir == GamepadInputManager.StickDirection.DOWN,
                    size = cellSize,
                )
                Spacer(modifier = Modifier.size(cellSize))
            }
        }
    }
}

/// スティック内の 1 セル。透明背景でラベルだけ出すと見栄えが寂しいので、活性時は
/// primaryContainer / primary（クリック中）でハイライトする。
@Composable
private fun StickCell(
    label: String,
    isActive: Boolean,
    size: androidx.compose.ui.unit.Dp,
) {
    val bg = if (isActive) MaterialTheme.colorScheme.primaryContainer
             else Color.Transparent
    val fg = if (isActive) MaterialTheme.colorScheme.onPrimaryContainer
             else MaterialTheme.colorScheme.onSurfaceVariant
    Box(
        modifier = Modifier
            .size(size)
            .background(bg, androidx.compose.foundation.shape.CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (label.isNotEmpty()) {
            Text(label, style = tightTextStyle(fontSize = STICK_FONT, color = fg), maxLines = 1)
        }
    }
}

/// スティックの方向セルに表示するラベル。1 文字に短縮することでセル幅 18dp に収める。
/// 「、。␣」などの複数文字ヒントは代表 1 字 （、 等）に絞る。
private fun stickDirectionLabel(
    role: StickRole,
    dir: GamepadInputManager.StickDirection,
    mode: com.gime.android.engine.GamepadInputMode,
    m: GamepadInputManager,
): String {
    if (dir == GamepadInputManager.StickDirection.NEUTRAL) return ""
    return when (role) {
        StickRole.LEFT -> lsDirectionLabel(dir, mode, m)
        StickRole.RIGHT -> rsDirectionLabel(dir, mode, m)
    }
}

/// LS 方向別の役割ラベル。GamepadInputManager の LS 処理ロジックと対応。
///
/// カーソル移動と「特殊アクション（候補/文節/変換）」を視覚的に区別するため、
/// カーソルは細い矢印 (↑↓←→)、特殊アクションは太い矢印 (⇧⇩⇦⇨) を使う。
///
///   - 日本語 / 変換中: 4 方向 = 候補・文節操作 → ⇧⇩⇦⇨
///   - 日本語 / 未変換バッファあり: ↓ = 変換 → ⇩、←→ = カーソル → ←/→
///   - 中国語 / 候補表示中: ↑↓ = 候補サイクル → ⇧/⇩、←→ = カーソル → ←/→
///   - Devanagari / RT 押下中: 4 方向 = カーソル → ↑↓←→
///   - Devanagari / 非 varga モード: 方向に意味なし → 空欄
///   - Devanagari / 通常: 4 方向 = varga 選択（क/च/ट/त）
///   - その他 (英語 / 韓国語 / アイドル日本語 / 中国語候補なし): 4 方向 = カーソル
private fun lsDirectionLabel(
    dir: GamepadInputManager.StickDirection,
    mode: com.gime.android.engine.GamepadInputMode,
    m: GamepadInputManager,
): String {
    if (dir == GamepadInputManager.StickDirection.NEUTRAL) return ""

    // Devanagari は専用のロジック
    if (mode == com.gime.android.engine.GamepadInputMode.DEVANAGARI) {
        // 非 varga モード中は LS 方向に意味なし（D-pad と LT で子音決定）
        if (m.devaNonVargaActive) return ""
        // RT 押下中は LS = カーソル移動
        if (m.btnRT) return cursorArrowLabel(dir)
        // 通常: varga 代表子音
        return when (dir) {
            GamepadInputManager.StickDirection.UP -> "क"
            GamepadInputManager.StickDirection.RIGHT -> "च"
            GamepadInputManager.StickDirection.DOWN -> "ट"
            GamepadInputManager.StickDirection.LEFT -> "त"
            else -> ""
        }
    }

    // 日本語 / 変換中・中国語 / 打ちかけ中: 全方向が特殊アクション → 太い矢印
    // （中国語は ↑↓ = 候補、←→ = ページ）
    if ((mode == com.gime.android.engine.GamepadInputMode.JAPANESE && m.isConverting) ||
        ((mode == com.gime.android.engine.GamepadInputMode.CHINESE || mode == com.gime.android.engine.GamepadInputMode.ZHUYIN) && m.chineseComposing)) {
        return when (dir) {
            GamepadInputManager.StickDirection.UP -> "⇧"
            GamepadInputManager.StickDirection.DOWN -> "⇩"
            GamepadInputManager.StickDirection.LEFT -> "⇦"
            GamepadInputManager.StickDirection.RIGHT -> "⇨"
            else -> ""
        }
    }
    // 日本語 / RT を押している: 範囲選択（点線の矢印 = 選択の端を動かす）
    if (mode == com.gime.android.engine.GamepadInputMode.JAPANESE && m.btnRT) {
        return when (dir) {
            GamepadInputManager.StickDirection.UP -> "⇡"
            GamepadInputManager.StickDirection.DOWN -> "⇣"
            GamepadInputManager.StickDirection.LEFT -> "⇠"
            GamepadInputManager.StickDirection.RIGHT -> "⇢"
            else -> ""
        }
    }
    // 日本語 / 選択あり: ↓ だけ特殊（再変換）、他はカーソル（押した向きの端に畳む）
    if (mode == com.gime.android.engine.GamepadInputMode.JAPANESE && m.hasSelection &&
        m.hiraganaBuffer.isEmpty()) {
        return if (dir == GamepadInputManager.StickDirection.DOWN) "⇩" else cursorArrowLabel(dir)
    }
    // 日本語 / 未変換バッファあり: ↓ だけ特殊（変換）、他はカーソル
    if (mode == com.gime.android.engine.GamepadInputMode.JAPANESE && m.hiraganaBuffer.isNotEmpty()) {
        return when (dir) {
            GamepadInputManager.StickDirection.DOWN -> "⇩"
            else -> cursorArrowLabel(dir)
        }
    }
    // フォールバック: カーソル移動
    return cursorArrowLabel(dir)
}

private fun cursorArrowLabel(dir: GamepadInputManager.StickDirection): String = when (dir) {
    GamepadInputManager.StickDirection.UP -> "↑"
    GamepadInputManager.StickDirection.DOWN -> "↓"
    GamepadInputManager.StickDirection.LEFT -> "←"
    GamepadInputManager.StickDirection.RIGHT -> "→"
    else -> ""
}

/// RS 方向別の役割ラベル。代表 1 字に短縮。
private fun rsDirectionLabel(
    dir: GamepadInputManager.StickDirection,
    mode: com.gime.android.engine.GamepadInputMode,
    m: GamepadInputManager,
): String = when (mode) {
    com.gime.android.engine.GamepadInputMode.JAPANESE -> when (dir) {
        GamepadInputManager.StickDirection.UP -> "゛"
        GamepadInputManager.StickDirection.DOWN -> "、"
        GamepadInputManager.StickDirection.LEFT -> "⌫"
        GamepadInputManager.StickDirection.RIGHT -> "ー"
        GamepadInputManager.StickDirection.NEUTRAL -> ""
    }
    com.gime.android.engine.GamepadInputMode.ENGLISH -> when (dir) {
        GamepadInputManager.StickDirection.UP -> "'"
        GamepadInputManager.StickDirection.DOWN -> "␣"
        GamepadInputManager.StickDirection.LEFT -> "⌫"
        GamepadInputManager.StickDirection.RIGHT -> "/"
        GamepadInputManager.StickDirection.NEUTRAL -> ""
    }
    com.gime.android.engine.GamepadInputMode.KOREAN -> when {
        // 자모 모드では ↑ 평격경 cycle / → 直前 jamo 連打
        m.koreanJamoLock || m.koreanSmartJamo -> when (dir) {
            GamepadInputManager.StickDirection.UP -> "ㅋ"  // 平→격→경 cycle 代表
            GamepadInputManager.StickDirection.DOWN -> "␣"
            GamepadInputManager.StickDirection.LEFT -> "⌫"
            GamepadInputManager.StickDirection.RIGHT -> "↻"  // 連打
            GamepadInputManager.StickDirection.NEUTRAL -> ""
        }
        else -> when (dir) {
            GamepadInputManager.StickDirection.UP -> "ㅋ"
            GamepadInputManager.StickDirection.DOWN -> "␣"
            GamepadInputManager.StickDirection.LEFT -> "⌫"
            GamepadInputManager.StickDirection.RIGHT -> "ㅘ"
            GamepadInputManager.StickDirection.NEUTRAL -> ""
        }
    }
    com.gime.android.engine.GamepadInputMode.DEVANAGARI -> when (dir) {
        GamepadInputManager.StickDirection.UP -> "ं"
        GamepadInputManager.StickDirection.DOWN -> "␣"
        GamepadInputManager.StickDirection.LEFT -> "⌫"
        GamepadInputManager.StickDirection.RIGHT -> "ा"
        GamepadInputManager.StickDirection.NEUTRAL -> ""
    }
    // ↓ = ，→。→？→！ / → = 、 / ↑ は使わない
    com.gime.android.engine.GamepadInputMode.CHINESE, com.gime.android.engine.GamepadInputMode.ZHUYIN -> when (dir) {
        GamepadInputManager.StickDirection.DOWN -> "，"
        GamepadInputManager.StickDirection.LEFT -> "⌫"
        GamepadInputManager.StickDirection.RIGHT -> "、"
        else -> ""
    }
}

/// スティック中央セルのラベル（クリック時の動作）。
///   - LS / Devanagari: ✻（非 varga 中）/ varga 代表子音（varga 中）
///   - LS / 日本語 (変換中・未変換あり): 「✓」（確定 / commitConversion or commit hiragana）
///   - LS / 中国語 (候補表示中): 「✓」（候補確定）
///   - LS / その他 (Japanese idle / Korean / English): 「↵」（改行 / onConfirmOrNewline）
///   - RS: 「✕」（取消 / 全削除）
private fun stickCenterLabel(
    role: StickRole,
    mode: com.gime.android.engine.GamepadInputMode,
    m: GamepadInputManager,
): String = when (role) {
    StickRole.LEFT -> when (mode) {
        com.gime.android.engine.GamepadInputMode.DEVANAGARI -> when {
            // RT 押下中: LS click = 改行
            m.btnRT -> "↵"
            // 非 varga モード: ✻
            m.devaNonVargaActive -> "✻"
            // 通常: 現在 latch している varga 代表子音
            else -> {
                val v = com.gime.android.engine.resolveDevaVarga(m.devaLsDir)
                com.gime.android.engine.DEVA_VARGA_CONSONANTS[v.index][0].toString()
            }
        }
        com.gime.android.engine.GamepadInputMode.JAPANESE ->
            if (m.isConverting || m.hiraganaBuffer.isNotEmpty()) "✓" else "↵"
        com.gime.android.engine.GamepadInputMode.CHINESE, com.gime.android.engine.GamepadInputMode.ZHUYIN ->
            if (m.chineseComposing) "✓" else "↵"
        else -> "↵"
    }
    StickRole.RIGHT -> "✕"  // 取消
}

// iOS 版 GamepadVisualizerView.swift と同じラベル規則

/// LT ラベル: 英語は Shift 状態を 4 段階で表示、韓国語は자모モードを表示
private fun ltLabel(
    mode: com.gime.android.engine.GamepadInputMode,
    m: GamepadInputManager,
): String = when (mode) {
    com.gime.android.engine.GamepadInputMode.JAPANESE -> "拗音"
    com.gime.android.engine.GamepadInputMode.ENGLISH -> when {
        m.englishCapsLock -> "CAPS"
        m.englishSmartCaps -> "Caps"
        m.englishShiftNext -> "Shift"
        else -> "shift"
    }
    com.gime.android.engine.GamepadInputMode.KOREAN -> when {
        m.koreanJamoLock -> "LOCK"      // 持続モード（長押しで toggle）
        m.koreanSmartJamo -> "자모"     // 一時モード（空白/句読点で解除）
        else -> "ㅇ"                     // 通常: 単押しで ㅇ받침
    }
    com.gime.android.engine.GamepadInputMode.DEVANAGARI ->
        // LT は「土着でない音にする」シフト（LT+A = ऋ / LT+RB = nukta /
        // LT+RT = visarga / LT+RS↑ = candra）。非 varga 層の選択には関与しない。
        // ★単押しでは何も出ないので、出る字ではなく**役割**をラベルにする（Higgins と同じ）。
        "Shift"
    com.gime.android.engine.GamepadInputMode.CHINESE, com.gime.android.engine.GamepadInputMode.ZHUYIN -> ""  // 使わない
}

/// LB ラベル: 押下中は ●、そうでなければ別レイヤーの手がかりを表示
/// Devanagari は現 varga の鼻音文字を動的表示（LS latched 状態に追随）
private fun lbLabel(
    mode: com.gime.android.engine.GamepadInputMode,
    isLB: Boolean,
    m: GamepadInputManager,
): String {
    if (isLB) return "●"
    return when (mode) {
        com.gime.android.engine.GamepadInputMode.JAPANESE -> "は〜"
        com.gime.android.engine.GamepadInputMode.ENGLISH -> "pqrs〜"
        com.gime.android.engine.GamepadInputMode.KOREAN -> "ㅁ〜"
        com.gime.android.engine.GamepadInputMode.DEVANAGARI -> {
            val varga = com.gime.android.engine.resolveDevaVarga(m.devaLsDir)
            com.gime.android.engine.DEVA_VARGA_CONSONANTS[varga.index][4].toString()
        }
        com.gime.android.engine.GamepadInputMode.CHINESE -> if (m.chineseExpectingFinal) "ing〜" else "zh〜"
        com.gime.android.engine.GamepadInputMode.ZHUYIN -> when {
            m.chineseExpectingTone -> ""
            m.chineseExpectingFinal -> "ㄧㄥ〜"
            else -> "ㄓ〜"
        }
    }
}

/// RT ラベル: Devanagari は LT 併用時に visarga ः へ動的切替
private fun rtLabel(
    mode: com.gime.android.engine.GamepadInputMode,
    m: GamepadInputManager,
): String = when (mode) {
    com.gime.android.engine.GamepadInputMode.JAPANESE -> "ん"
    com.gime.android.engine.GamepadInputMode.ENGLISH -> "0"
    com.gime.android.engine.GamepadInputMode.KOREAN -> "ㅑㅕ"
    com.gime.android.engine.GamepadInputMode.DEVANAGARI ->
        if (m.btnLT) "ः" else "्⇆"  // halant / LS+RT でカーソル / LT併用で visarga
    com.gime.android.engine.GamepadInputMode.CHINESE, com.gime.android.engine.GamepadInputMode.ZHUYIN -> "0"
}

/// RB ラベル: Devanagari は LT 無しで ओ / LT 併用で nukta ़。他モードは activeRow 流用
private fun rbLabel(
    mode: com.gime.android.engine.GamepadInputMode,
    activeRowFaceChars: Array<String>,
    m: GamepadInputManager,
): String = when (mode) {
    com.gime.android.engine.GamepadInputMode.DEVANAGARI ->
        if (m.btnLT) "़" else "ओ"
    else -> activeRowFaceChars.getOrElse(0) { "RB" }
}

/// フェイスボタン。iOS 版に合わせて円形（CircleShape）。
@Composable
private fun FaceButton(
    label: String,
    pressed: Boolean,
    size: androidx.compose.ui.unit.Dp = 30.dp,
    dimmed: Boolean = false,
) {
    val fg = when {
        pressed -> MaterialTheme.colorScheme.onPrimary
        dimmed -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.3f)
        else -> MaterialTheme.colorScheme.onSurface
    }
    Box(
        modifier = Modifier
            .size(size)
            .background(
                if (pressed) MaterialTheme.colorScheme.primary
                else keyColor(),
                androidx.compose.foundation.shape.CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = tightTextStyle(fontSize = labelFontSize(label), color = fg))
    }
}

/// ショルダー / トリガー。iOS 版に合わせて角丸 8dp の矩形。
/// 空ラベル（中国語 LT 等の機能なしボタン）も他のチップと同じ背景色にして、
/// レイアウトを揃える（旧: surfaceContainerLowest で薄く表示していたが、
/// かえってレイアウトの一貫性が崩れるとの指摘で統一）。
@Composable
private fun ShoulderChip(label: String, pressed: Boolean) {
    val bg = if (pressed) MaterialTheme.colorScheme.primary
             else keyColor()
    val fg = if (pressed) MaterialTheme.colorScheme.onPrimary
             else MaterialTheme.colorScheme.onSurface
    // ★高さは D-pad / フェイスボタンの 1 マスに近づける（22dp では別の種類の部品に見えた）
    Box(
        modifier = Modifier
            .widthIn(min = 48.dp)
            .height(30.dp)
            .background(bg, RoundedCornerShape(8.dp))
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(text = label, style = tightTextStyle(fontSize = BUTTON_FONT, color = fg))
    }
}

// MARK: - 段の見出し

/// いま左手で選んでいる段の見出し。★iOS の `rowIndicator` と同じ（Higgins / zenmai の
/// 「右下の箱」に相当）。IME を畳むと D-pad の表示が消えるので、これが唯一の手がかりになる。
/// - 日本語: あ段の字（あ か さ た な は ま や ら わ）
/// - 英語: その行のフェイスボタンの字（abc / pqrs / @#-_）。シフト中は大文字
/// - 韓国語: その行の子音（ㅇ ㄱ ㄴ …）
/// - Devanagari: 現 LS latch の組の頭の字（क च ट त प）
internal fun rowIndicatorText(m: GamepadInputManager): String {
    val row = m.activeRow
    return when (m.currentMode) {
        com.gime.android.engine.GamepadInputMode.JAPANESE ->
            com.gime.android.engine.KANA_TABLE.getOrNull(row)?.firstOrNull() ?: ""
        com.gime.android.engine.GamepadInputMode.ENGLISH -> {
            val chars = com.gime.android.engine.ENGLISH_TABLE.getOrNull(row)
                ?.drop(1)?.filter { it.isNotEmpty() }?.joinToString("") ?: ""
            // ★シフト中は見出しも大文字にする —— 打つ前に大文字かどうかが分かる
            if (m.englishCapsLock || m.englishSmartCaps || m.englishShiftNext) chars.uppercase() else chars
        }
        com.gime.android.engine.GamepadInputMode.KOREAN ->
            com.gime.android.engine.KOREAN_ROW_NAMES.getOrElse(row) { "" }
        com.gime.android.engine.GamepadInputMode.DEVANAGARI -> {
            val varga = com.gime.android.engine.resolveDevaVarga(m.devaLsDir)
            com.gime.android.engine.DEVA_VARGA_CONSONANTS[varga.index][0].toString()
        }
        // 声母待ち = その行の声母（bpmf）、韵母待ち = 打ちかけの声母 + その行の頭の韵母（zh+an）。
        // ★IME を畳んでも残るので、「いまどちらの表か」はここで分かるようにする
        // 注音の声調待ち = 声調を待っている音節（ㄏㄠ）
        com.gime.android.engine.GamepadInputMode.CHINESE, com.gime.android.engine.GamepadInputMode.ZHUYIN -> {
            val zhuyin = m.currentMode == com.gime.android.engine.GamepadInputMode.ZHUYIN
            val pending = m.chinesePendingInitial
            val syllable = m.chinesePendingSyllable
            // 帯には十字でなく 1 語で（1 字ずつなら並べる: bpmf・ㄅㄆㄇㄈ / 2 字なら頭: zh）
            val labels = chineseRowLabels(row, m).filter { it.isNotEmpty() }
            val head = if (labels.isNotEmpty() && labels.all { it.length == 1 }) labels.joinToString("")
                else labels.firstOrNull() ?: ""
            when {
                syllable != null -> com.gime.android.engine.Shuangpin.toZhuyin(syllable)
                pending == null -> head
                else -> "${initialCellLabel(pending, zhuyin)}+$head"
            }
        }
    }
}

/// 英語のシフト状態の記号。無シフト or 他モードなら null。★Higgins と同じ字:
/// - `⇧` = 次の 1 字だけ大文字
/// - `△` = 大文字が続く（空白・記号で解ける）
/// - `▲` = 大文字固定（LT 長押し）
///
/// iOS は SF Symbols（shift / shift.fill / capslock.fill）で、意味は 1 対 1 で対応する。
internal fun englishShiftGlyph(m: GamepadInputManager): String? {
    if (m.currentMode != com.gime.android.engine.GamepadInputMode.ENGLISH) return null
    return when {
        m.englishCapsLock -> "▲"
        m.englishSmartCaps -> "△"
        m.englishShiftNext -> "⇧"
        else -> null
    }
}

/// ヘッダの札（言語・段の見出し）。★2 つを同じ色と形にする（iOS と同じ）。
@Composable
internal fun HeaderChip(label: String, large: Boolean = false) {
    Box(
        modifier = Modifier
            .height(if (large) 28.dp else 22.dp)
            .widthIn(min = if (large) 36.dp else 0.dp)
            .background(MaterialTheme.colorScheme.primary, RoundedCornerShape(6.dp))
            .padding(horizontal = if (large) 10.dp else 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = tightTextStyle(
                fontSize = if (large) 16.sp else 12.sp,
                color = MaterialTheme.colorScheme.onPrimary,
            ),
        )
    }
}

/// 英語のシフト記号 + 段の見出し。★シフト記号は見出しの**左（外側）**に付ける（iOS と同じ）。
@Composable
internal fun RowIndicator(inputManager: GamepadInputManager) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        englishShiftGlyph(inputManager)?.let { glyph ->
            Text(glyph, style = tightTextStyle(fontSize = 16.sp, color = MaterialTheme.colorScheme.primary))
        }
        val text = rowIndicatorText(inputManager)
        // ★見出しは言語の札より大きくする —— 打つときに目で追うのはこちら（実機の指摘）
        if (text.isNotEmpty()) HeaderChip(text, large = true)
    }
}
