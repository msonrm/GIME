package com.gime.android.ime

import android.content.Context
import android.graphics.Color as AndroidColor
import android.util.Log
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.TextView
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.gime.android.settings.ImeUiSettings
import com.gime.android.ui.CandidateOverlay
import com.gime.android.ui.DpadDisplay
import com.gime.android.ui.GimeTheme

/**
 * GIME IME の InputView。
 *
 * 構造（Column、上から下へ）:
 *   1. CandidateOverlay (透過 bg) … composing 中のみ縦幅を持つ。
 *      この領域は `onComputeInsets` で contentTopInsets の上に配置され、
 *      アプリの入力欄を押し上げないフローティング表示になる。
 *   2. Compact バー (固定高、不透明) … ▾/▸ トグルとモードチップ等を載せる。
 *      compact バーの top y を Service に通知し、contentTopInsets として使う。
 *   3. 展開時のみ: フルビジュアライザ (不透明、D-pad 等)。展開時は contentTopInsets
 *      を compact バー top のままにすることで、候補オーバーレイは引き続き浮く。
 *
 * Material You 対応: Android 12+ なら壁紙由来のダイナミックカラーを適用。
 * システムのダーク/ライトモードにも自動追随する。
 */
class GimeInputView(
    context: Context,
    private val service: GimeInputMethodService,
) : FrameLayout(context) {

    companion object {
        private const val TAG = "GimeInputView"
    }

    /// compact バーの top y（この View 内ローカル座標）。
    /// Compose の onGloballyPositioned で更新し、Service がこの View の
    /// getLocationInWindow と合成して Insets/touchableRegion の計算に使う。
    @Volatile
    var compactBarTopInViewPx: Int = 0
        private set

    /// 候補オーバーレイの現時点の描画高さ（px, この View ローカル）。
    /// composing が無ければ 0。Service が touchableRegion 計算で使う。
    @Volatile
    var overlayHeightPx: Int = 0
        private set

    init {
        // 背景は透明。Compose 側の Surface が不透明領域（compact バー + 展開時の
        // ビジュアライザ）だけを塗り、オーバーレイ領域は背景を透過させる。
        setBackgroundColor(AndroidColor.TRANSPARENT)
        try {
            setupComposeContent()
        } catch (t: Throwable) {
            Log.e(TAG, "Compose setup failed, falling back to TextView", t)
            setupTextFallback()
        }
    }

    private fun setupComposeContent() {
        val composeView = ComposeView(context).apply {
            setViewCompositionStrategy(
                ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
            )
        }

        // ★画面いっぱいの高さ（2026-11-21〜）。IME の窓自体を全画面にし（Service の
        //   onConfigureWindow）、バーと D-pad は下に寄せ、上の空き（透明・タッチは素通り）に
        //   候補を置く。候補をカーソルのそばへ出すための土台
        addView(
            composeView,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.MATCH_PARENT,
            )
        )

        composeView.setContent {
            GimeTheme {
                val imeSettings = remember { ImeUiSettings(context) }
                var compact by remember { mutableStateOf(imeSettings.compactMode) }
                val sidePadding = sideInset()

                Column(
                    modifier = Modifier.fillMaxSize(),
                ) {
                    // 1. 候補オーバーレイ（透過レイヤー）。バーより上の空き全部を持つ。
                    //    ★候補は選んでいる文節の真下に置く（PC の IME と同じ）。下に入らなければ
                    //    文節の上へ反転し、右端で止める（へちまと同じ）。相手のアプリが文字の
                    //    位置を返さないときはバーの真上・左寄せ。
                    val anchor = service.focusedSegmentRect
                    val marginPx = with(androidx.compose.ui.platform.LocalDensity.current) { (12.dp + sidePadding).roundToPx() }
                    val gapPx = with(androidx.compose.ui.platform.LocalDensity.current) { 4.dp.roundToPx() }
                    androidx.compose.ui.layout.Layout(
                        content = {
                            Box(
                                modifier = Modifier.onGloballyPositioned { coords ->
                                    overlayHeightPx = coords.size.height
                                    service.onLayoutUpdated()
                                },
                            ) {
                                CandidateOverlay(
                                    inputManager = service.inputManager,
                                )
                            }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                    ) { measurables, constraints ->
                        val popup = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
                        val w = constraints.maxWidth
                        val h = constraints.maxHeight
                        layout(w, h) {
                            val maxX = (w - popup.width - marginPx).coerceAtLeast(marginPx)
                            if (anchor == null) {
                                popup.place(marginPx, h - popup.height - gapPx)
                            } else {
                                var y = anchor.bottom.toInt() + gapPx
                                if (y + popup.height > h) y = anchor.top.toInt() - gapPx - popup.height
                                y = y.coerceIn(0, (h - popup.height).coerceAtLeast(0))
                                val x = anchor.left.toInt().coerceIn(marginPx, maxX)
                                popup.place(x, y)
                            }
                        }
                    }

                    // 2〜3. バーとビジュアライザ（不透明）。★地の色はこのまとまりに塗り、
                    //    ナビゲーションバーの余白（navigationBarsPadding）は**その内側**で取る。
                    //    IME の窓は画面の下端（ナビゲーションバーの裏）まで伸びていて、帯の地は透明。
                    //    以前は余白を外側で取っていたので、余白が透明のまま相手のアプリが透けて見え、
                    //    IME の下に別の色の帯が出ていた（Gboard は地を下端まで塗っている。2026-11-21）
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp))
                            .background(com.gime.android.ui.panelColor())
                            .navigationBarsPadding()
                            .padding(horizontal = sidePadding),
                    ) {
                    // 2. Compact バー（常時表示）
                    //    ここが IME の「見かけの上端」。ここより下は contentTopInsets で
                    //    アプリ側に IME 占有領域として報告する。
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .onGloballyPositioned { coords ->
                                // Compose root（＝ ComposeView）座標系での top y を保存。
                                // ComposeView はこの FrameLayout の (0,0) に addView されるので、
                                // そのまま View 座標系の y として使える。
                                compactBarTopInViewPx = coords.positionInRoot().y.toInt()
                                service.onLayoutUpdated()
                            },
                        color = com.gime.android.ui.panelColor(),
                        contentColor = MaterialTheme.colorScheme.onSurface,
                    ) {
                        CompactTitleBar(
                            modeLabel = service.inputManager.currentMode.label,
                            isConnected = service.inputManager.isConnected,
                            compact = compact,
                            onOpenSettings = { service.openSettings() },
                            onToggleCompact = {
                                compact = !compact
                                imeSettings.compactMode = compact
                                service.onLayoutUpdated()
                            },
                            // ★段の見出しは畳んでも出したまま（畳むと D-pad が消えるので唯一の手がかり）
                            trailing = { com.gime.android.ui.RowIndicator(service.inputManager) },
                        )
                    }

                    // 3. 展開時のみ、フルビジュアライザ（D-pad, モード情報など）
                    if (!compact) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = com.gime.android.ui.panelColor(),
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 8.dp),
                            ) {
                                // 候補/composing は既にオーバーレイレイヤーで描画済みなので
                                // ここでは展開部分の中核である DpadDisplay だけを直接呼び出す。
                                // （GamepadVisualizer 全体を呼ぶと候補行が二重描画されてしまう）
                                DpadDisplay(
                                    inputManager = service.inputManager,
                                    swapDpadAndLeftStick = service.swapDpadAndLeftStick,
                                )
                            }
                        }
                    }
                    }
                }
            }
        }
    }

    private fun setupTextFallback() {
        val tv = TextView(context).apply {
            text = context.getString(com.gime.android.R.string.ime_compose_failed)
            setTextColor(AndroidColor.WHITE)
            setBackgroundColor(AndroidColor.parseColor("#202020"))
            setPadding(32, 32, 32, 32)
        }
        addView(
            tv,
            LayoutParams(
                LayoutParams.MATCH_PARENT,
                LayoutParams.WRAP_CONTENT,
            )
        )
    }

    /// 互換 API（サービスからの呼び出しを維持）。Compose の observable
    /// state による自動再描画に任せるため no-op。
    fun updateStatus() {
        // no-op
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (service.handleMotionEvent(event)) {
            return true
        }
        return super.onGenericMotionEvent(event)
    }
}

/// 横向きのカメラ穴を避ける左右の余白。★穴は片側にしか無いが、左右とも同じだけ空ける
/// （片側だけだと絵の中心がずれる。Gboard も両側を空けている）。縦向きでは 0
@androidx.compose.runtime.Composable
private fun sideInset(): androidx.compose.ui.unit.Dp {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
    val cutout = WindowInsets.displayCutout
    return with(density) { maxOf(cutout.getLeft(this, direction), cutout.getRight(this, direction)).toDp() }
}

/// IME 内 compact タイトルバー。
/// ▾/▸ で compact 切替、× は出さない（IME はキーボードスイッチャで切替えるのが筋）。
@androidx.compose.runtime.Composable
private fun CompactTitleBar(
    modeLabel: String,
    isConnected: Boolean,
    compact: Boolean,
    onOpenSettings: () -> Unit,
    onToggleCompact: () -> Unit,
    trailing: @androidx.compose.runtime.Composable () -> Unit = {},
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            // 歯車 = GIME アプリの設定（言語・コントローラー）を開く。★押せる範囲は ▾ と同じ 28dp
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(RoundedCornerShape(14.dp))
                    .clickable(onClick = onOpenSettings),
                contentAlignment = Alignment.Center,
            ) {
                androidx.compose.material3.Icon(
                    painter = androidx.compose.ui.res.painterResource(com.gime.android.R.drawable.ic_gime_settings),
                    contentDescription = androidx.compose.ui.res.stringResource(com.gime.android.R.string.ime_open_settings),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp),
                )
            }
            com.gime.android.ui.HeaderChip(modeLabel)
            if (!isConnected) {
                Text(
                    text = androidx.compose.ui.res.stringResource(com.gime.android.R.string.controller_not_connected),
                    fontSize = 10.sp,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            trailing()
            TitleIconButton(
                label = if (compact) "▾" else "▴", // ▾ expand / ▴ collapse
                onClick = onToggleCompact,
            )
        }
    }
}

@androidx.compose.runtime.Composable
private fun TitleIconButton(
    label: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(28.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceContainerHighest)
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Text(label, fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurface)
    }
}

