package com.gime.android.ui

import android.view.inputmethod.EditorInfo
import android.widget.EditText
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gime.android.R
import com.gime.android.engine.JapaneseConverter

/// 準備の状態。`MainActivity` が resume・フォーカス復帰・コントローラーの抜き差しのたびに読み直す
data class SetupState(
    /// GIME がシステムの設定で有効になっているか
    val imeEnabled: Boolean = false,
    /// いま使う入力方法が GIME か
    val imeSelected: Boolean = false,
    /// 接続中のコントローラーの名前
    val controllers: List<String> = emptyList(),
)

/**
 * GIME のメイン画面 = 設定。
 *
 * ★アプリ単体のエディタ + 独立したビジュアライザは 2026-11-19 に撤去した。ゲームパッドを
 *   受けるのは IME だけで、この画面はゲームパッドに触らない。試し打ちの欄も**普通の入力欄**で、
 *   システムの IME として GIME が呼ばれる（＝ほかのアプリで打つのと同じ道を通る）。
 *
 * 並び: 準備 → 試し打ち → 言語 → 辞書 → このアプリについて / ライセンス。
 * ★試し打ちを上の方に置くのは、IME が出ると画面が縮む（adjustResize）ので、欄が下にあると
 *   IME に隠れるから。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MainScreen(
    setup: SetupState,
    converter: JapaneseConverter,
    onOpenImeSettings: () -> Unit,
    onPickIme: () -> Unit,
    /// IME の帯の歯車から開かれた回数。増えるたびに設定（言語・コントローラー）の位置まで送る
    showSettingsRequest: Int = 0,
) {
    var showDictionary by rememberSaveable { mutableStateOf(false) }
    val scroll = rememberScrollState()
    /// 設定の節（言語）の上端。スクロールする中身の中での位置
    var settingsTop by remember { mutableStateOf(-1) }
    var handledRequest by rememberSaveable { mutableStateOf(0) }
    LaunchedEffect(showSettingsRequest, settingsTop) {
        if (showSettingsRequest > handledRequest) showDictionary = false
        if (showSettingsRequest > handledRequest && settingsTop >= 0) {
            scroll.animateScrollTo(settingsTop)
            handledRequest = showSettingsRequest
        }
    }
    if (showDictionary) {
        BackHandler { showDictionary = false }
        DictionaryScreen(converter = converter, onClose = { showDictionary = false })
        return
    }

    Scaffold(
        topBar = { CenterAlignedTopAppBar(title = { Text(stringResource(R.string.app_name)) }) },
        // 横向きのカメラ穴の下に中身を潜らせない（既定は上下のバーしか見ない）
        contentWindowInsets = ScaffoldDefaults.contentWindowInsets.union(WindowInsets.displayCutout),
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                // ★Android 15 以降は adjustResize でも窓が縮まないので、IME の分は自分で空ける
                .imePadding()
                .padding(horizontal = 16.dp)
                .verticalScroll(scroll),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            SetupSection(setup, onOpenImeSettings, onPickIme)
            TrialSection(setup)
            Column(
                modifier = Modifier.onGloballyPositioned { settingsTop = it.positionInParent().y.toInt() },
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                ModeSettingsSections()
                ControllerSettingsSection()
            }
            DictionarySection(onOpen = { showDictionary = true })
            AboutSections()
            Spacer(Modifier.height(24.dp))
        }
    }
}

// MARK: - 準備

@Composable
private fun SetupSection(
    setup: SetupState,
    onOpenImeSettings: () -> Unit,
    onPickIme: () -> Unit,
) {
    SectionHeader(stringResource(R.string.setup_header))
    SectionCard {
        SetupRow(
            title = stringResource(R.string.setup_enable_title),
            done = setup.imeEnabled,
            actionLabel = stringResource(R.string.setup_enable_action),
            actionEnabled = true,
            onAction = onOpenImeSettings,
        )
        SetupRow(
            title = stringResource(R.string.setup_select_title),
            done = setup.imeSelected,
            actionLabel = stringResource(R.string.setup_select_action),
            // 有効になっていない IME は切替の一覧に出ない
            actionEnabled = setup.imeEnabled,
            onAction = onPickIme,
        )
        HorizontalDivider(modifier = Modifier.padding(horizontal = 12.dp))
        // ★名前は見出しの**下**に置く。横に並べると、機器の名前が長いとき
        //   （"Sony Interactive Entertainment DualSense Wireless Controller"）に幅を全部取り、
        //   weight の見出しが幅 0 に潰れて 1 字ずつ縦に折り返した（Pixel 10 で実測）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(stringResource(R.string.controller_header))
            Text(
                text = if (setup.controllers.isEmpty()) stringResource(R.string.controller_not_connected) else setup.controllers.joinToString("\n"),
                fontSize = 13.sp,
                color = if (setup.controllers.isEmpty()) MaterialTheme.colorScheme.error
                        else MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SetupRow(
    title: String,
    done: Boolean,
    actionLabel: String,
    actionEnabled: Boolean,
    onAction: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp)
            .heightIn(min = 44.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(title, modifier = Modifier.weight(1f))
        if (done) {
            Text(
                stringResource(R.string.setup_done),
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                fontSize = 13.sp,
            )
        } else {
            FilledTonalButton(onClick = onAction, enabled = actionEnabled) { Text(actionLabel) }
        }
    }
}

// MARK: - 試し打ち

/// ★試し打ちの欄は Compose の TextField ではなく**素の EditText**。
///   IME が変換中の文節に付ける装飾（選んでいる文節の背景色）を、Compose の入力欄は描かない
///   （span を落とす）。Chrome・Google アプリ・Keep では描かれるのに、ここだけ見えなかった
///   （Pixel 10 で実測）。ほかのアプリで打つのと同じ見え方にするため、相手として一番多い形に揃える。
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun TrialSection(setup: SetupState) {
    SectionHeader(stringResource(R.string.trial_header))
    val colors = MaterialTheme.colorScheme
    val textColor = colors.onSurface.toArgb()
    val hintColor = colors.onSurfaceVariant.toArgb()
    val density = LocalDensity.current
    val pad = with(density) { 16.dp.roundToPx() }
    // IME が出たら（高さが変わっても）打つ欄を見える所へ送る。横向きは縦が短く、隠れやすい
    val requester = remember { BringIntoViewRequester() }
    var focused by remember { mutableStateOf(false) }
    val imeBottom = WindowInsets.ime.getBottom(density)
    LaunchedEffect(focused, imeBottom) {
        if (focused && imeBottom > 0) requester.bringIntoView()
    }
    AndroidView(
        factory = { context ->
            EditText(context).apply {
                // 横向きの全画面の編集欄を、ほかのキーボードでも出させない（試し打ちの欄そのものを見せる）
                imeOptions = imeOptions or EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_FLAG_NO_FULLSCREEN
                setOnFocusChangeListener { _, has -> focused = has }
                id = android.view.View.generateViewId()  // 回転などで中身を保持する
                hint = context.getString(R.string.trial_hint)
                textSize = 18f
                minLines = 4
                gravity = android.view.Gravity.TOP or android.view.Gravity.START
                background = null
                setPadding(pad, pad, pad, pad)
            }
        },
        update = { edit ->
            edit.setTextColor(textColor)
            edit.setHintTextColor(hintColor)
        },
        modifier = Modifier
            .fillMaxWidth()
            .bringIntoViewRequester(requester)
            .border(1.dp, colors.outline, RoundedCornerShape(4.dp)),
    )
    if (!setup.imeSelected) {
        Text(
            stringResource(R.string.trial_switch_note),
            fontSize = 12.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 4.dp),
        )
    }
}

// MARK: - 辞書

@Composable
private fun DictionarySection(onOpen: () -> Unit) {
    SectionHeader(stringResource(R.string.dictionary_title))
    SectionCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpen)
                .padding(horizontal = 12.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(stringResource(R.string.dictionary_open), modifier = Modifier.weight(1f))
            Text("▶", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)
        }
    }
}
