package com.gime.android.ime

import android.inputmethodservice.InputMethodService
import android.os.SystemClock
import android.util.Log
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.gime.android.engine.GamepadInputMode
import com.gime.android.engine.JapaneseConverter
import com.gime.android.engine.MozcUserDictionary
import com.gime.android.engine.PinyinNative
import com.gime.android.input.GamepadInputManager
import com.gime.android.input.GamepadSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * GIME を Android システム IME として動作させるサービス。
 *
 * Phase A6-6 Step 5 (rev. b):
 * Gemini アドバイス + ComponentActivity の setContent 実装を参考に、
 * LifecycleOwner 等を Service 側で実装し、owner は IME window の decorView に
 * 設定する方式。IME では AbstractInputMethodService.onBind が final なので
 * ServiceLifecycleDispatcher は使えず、生の LifecycleRegistry を
 * handleLifecycleEvent で駆動する。
 */
class GimeInputMethodService :
    InputMethodService(),
    LifecycleOwner,
    ViewModelStoreOwner,
    SavedStateRegistryOwner {

    companion object {
        private const val TAG = "GimeIme"
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    // IME では AbstractInputMethodService.onBind が final のため
    // ServiceLifecycleDispatcher は使えない。生の LifecycleRegistry を
    // handleLifecycleEvent で駆動する。
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateRegistryController = SavedStateRegistryController.create(this)
    private val viewModelStoreInstance = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry
        get() = savedStateRegistryController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = viewModelStoreInstance

    val inputManager = GamepadInputManager()

    /// 言語モードの設定。listener は SharedPreferences が弱参照で持つので、ここで保持する
    private var modeSettings: com.gime.android.settings.GimeModeSettings? = null
    private var modeSettingsListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null
    private var currentSnapshot = GamepadSnapshot()

    /// 機器ごとの軸の値（deviceId → その機器の MotionEvent から作った値）。
    /// ★Joy-Con の L・R は別々の機器として届くので、軸は機器ごとに持って合成する
    ///   （`GamepadSnapshot.mergeAxes`）。1 つの状態へ順に上書きすると、片方が動くたびに
    ///   もう片方のスティックが 0 に戻される
    private val axesByDevice = HashMap<Int, GamepadSnapshot>()

    /// 十字キーと左スティックの役割を入れ替えるか（設定。ビジュアライザも見る）
    var swapDpadAndLeftStick: Boolean by mutableStateOf(false)
        private set
    private val dpadStickSwapper = com.gime.android.input.DpadStickSwapper()
    private var controllerSettings: com.gime.android.settings.ControllerSettings? = null
    private var controllerSettingsListener: android.content.SharedPreferences.OnSharedPreferenceChangeListener? = null

    /// ゲームパッドの状態を入力の処理へ渡す**唯一の入口**。持ち方の設定（入れ替え）はここでかける
    private fun pushSnapshot() {
        val s = if (swapDpadAndLeftStick) dpadStickSwapper.apply(currentSnapshot) else currentSnapshot
        inputManager.updateSnapshot(s)
    }

    /// コントローラーの抜き差しを見張る。外れた機器の軸を捨て（倒したまま切れても
    /// スティックが倒れたまま残らないように）、接続表示を更新する
    private val inputDeviceListener = object : android.hardware.input.InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshConnectedGamepads()
        override fun onInputDeviceChanged(deviceId: Int) = refreshConnectedGamepads()
        override fun onInputDeviceRemoved(deviceId: Int) {
            if (axesByDevice.remove(deviceId) != null) {
                currentSnapshot = GamepadSnapshot.mergeAxes(currentSnapshot, axesByDevice.values)
                pushSnapshot()
            }
            refreshConnectedGamepads()
        }
    }
    private var inputView: GimeInputView? = null

    /// 選んでいる文節の 1 字目の矩形（**この IME の入力ビューの座標**・px）。
    /// 候補ポップアップをその真下に置くのに使う。null = 位置が取れない（変換中でない・
    /// 相手のアプリが文字の位置を返さない）→ 候補はバーの真上に置く
    var focusedSegmentRect: android.graphics.RectF? by mutableStateOf(null)
        private set

    /// 相手のアプリから届いた最新の文字の位置（`requestCursorUpdates` の MONITOR）
    private var lastCursorAnchor: android.view.inputmethod.CursorAnchorInfo? = null

    private var imeComposing = false
    /// 中国語（簡体）・注音のモードを出せるか（libgime_pinyin.so とそれぞれの辞書が APK に入っているか）
    private var chineseAvailable = false
    private var zhuyinAvailable = false
    private var imeComposingText = ""

    override fun onCreate() {
        // SavedStateRegistry は super.onCreate の前に attach / restore する
        // （ComponentActivity の実装順と同じ）。状態は INITIALIZED のままでよい。
        try {
            savedStateRegistryController.performAttach()
            savedStateRegistryController.performRestore(null)
        } catch (t: Throwable) {
            Log.e(TAG, "savedStateRegistry init failed", t)
        }
        super.onCreate()
        // Lifecycle を CREATE → START → RESUME と段階的に進める
        try {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
        } catch (t: Throwable) {
            Log.e(TAG, "lifecycle init failed", t)
        }
        Log.d(TAG, "onCreate")

        val japaneseConverter = JapaneseConverter()
        japaneseConverter.initializeAsync(this, serviceScope) {
            MozcUserDictionary.migrateFromLegacyRoom(applicationContext)
        }
        inputManager.japaneseConverter = japaneseConverter
        inputManager.coroutineScope = serviceScope

        // 中国語（PinyinIME）。★.so と辞書が無ければモードごと出さない。辞書は初回だけ
        //   assets から写すので IO で用意し、できたらエンジンを差し込む（開くのは最初に使われたとき）
        chineseAvailable = PinyinNative.isAvailable(this, PinyinNative.Dict.SIMPLIFIED)
        zhuyinAvailable = PinyinNative.isAvailable(this, PinyinNative.Dict.ZHUYIN)
        if (chineseAvailable || zhuyinAvailable) {
            serviceScope.launch(Dispatchers.IO) {
                val simplified = chineseAvailable &&
                    PinyinNative.prepare(applicationContext, PinyinNative.Dict.SIMPLIFIED)
                val zhuyin = zhuyinAvailable &&
                    PinyinNative.prepare(applicationContext, PinyinNative.Dict.ZHUYIN)
                val tones = if (zhuyin) PinyinNative.loadZhuyinTones(applicationContext) else null
                withContext(Dispatchers.Main) {
                    if (simplified) inputManager.pinyinEngine = PinyinNative.engine(PinyinNative.Dict.SIMPLIFIED)
                    if (zhuyin) inputManager.setZhuyinEngine(PinyinNative.engine(PinyinNative.Dict.ZHUYIN), tones)
                }
            }
        }

        // 永続化された言語モード設定を反映し、以後の変更（アプリの設定画面）も見張る
        val settings = com.gime.android.settings.GimeModeSettings(this)
        inputManager.updateEnabledModes(availableModes(settings.enabledModes))
        modeSettingsListener = settings.observe { inputManager.updateEnabledModes(availableModes(it)) }
        modeSettings = settings

        // 十字キーと左スティックの入れ替え（Joy-Con・Xbox・Pro コン向け）。以後の変更も見張る
        val controller = com.gime.android.settings.ControllerSettings(this)
        swapDpadAndLeftStick = controller.swapDpadAndLeftStick
        controllerSettingsListener = controller.observe { swap ->
            swapDpadAndLeftStick = swap
            dpadStickSwapper.reset()
            pushSnapshot()
        }
        controllerSettings = controller

        wireCallbacks()
        observeComposingState()
        getSystemService(android.hardware.input.InputManager::class.java)
            ?.registerInputDeviceListener(inputDeviceListener, null)
    }

    /// この端末で出せるモードだけにする（中国語・注音は .so と辞書が無ければ出さない）
    private fun availableModes(modes: List<GamepadInputMode>): List<GamepadInputMode> =
        modes.filter {
            when (it) {
                GamepadInputMode.CHINESE -> chineseAvailable
                GamepadInputMode.ZHUYIN -> zhuyinAvailable
                else -> true
            }
        }
            .ifEmpty { listOf(GamepadInputMode.JAPANESE) }

    private fun observeComposingState() {
        serviceScope.launch {
            snapshotFlow { inputManager.isComposing }
                .distinctUntilChanged()
                .collect { nowComposing ->
                    if (!nowComposing && imeComposing) {
                        currentInputConnection?.finishComposingText()
                        imeComposing = false
                        imeComposingText = ""
                    }
                }
        }
        // ★変換に入ったとき・文節を移ったときに、入力欄の装飾を付け直す。
        //   文節の移動（LS←→）は字を変えないので onDirectInsert を通らない。
        //   変換に入る瞬間も、全文の差し替えが isConverting = true より先に届くので素の字になる
        serviceScope.launch {
            snapshotFlow { inputManager.isConverting to inputManager.focusedBunsetsuIndex }
                .distinctUntilChanged()
                .collect { (converting, _) ->
                    if (converting && imeComposing) {
                        currentInputConnection?.setComposingText(styledComposing(imeComposingText), 1)
                    }
                    // 字が変わらなくても、選んでいる文節が変われば矩形は変わる
                    recomputeFocusedSegmentRect()
                }
        }
        // 候補の札が出る・置き場所の字が変わる（中国語の部分確定など）ときも矩形を求め直す
        serviceScope.launch {
            snapshotFlow { inputManager.popupVisible to inputManager.popupAnchorOffset }
                .distinctUntilChanged()
                .collect { recomputeFocusedSegmentRect() }
        }
    }

    /// 変換中の打ちかけに文節の装飾を付ける: 選んでいる文節 = 背景色 + 下線、ほかの文節 = 下線。
    ///
    /// ★「いまどの文節か」はここにしか出ない（2026-11-19 に IME の「変換中：」の行を撤去した）。
    ///   Gboard の日本語入力と同じやり方。装飾をどこまで描くかは相手のアプリ次第。
    /// ★文節の字を繋いだものが `plain` と一致しないとき（状態の食い違い）は素の字を返す。
    private fun styledComposing(plain: String): CharSequence {
        if (!inputManager.isConverting) return plain
        val surfaces = inputManager.bunsetsuCandidates.mapIndexed { i, cands ->
            val idx = inputManager.bunsetsuSelectedIndices.getOrNull(i) ?: 0
            cands.getOrNull(idx)?.surface ?: ""
        }
        if (surfaces.joinToString("") != plain) return plain
        val focused = inputManager.focusedBunsetsuIndex
        val out = android.text.SpannableString(plain)
        var pos = 0
        surfaces.forEachIndexed { i, surface ->
            val end = pos + surface.length
            if (end > pos) {
                out.setSpan(
                    android.text.style.UnderlineSpan(), pos, end,
                    android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                )
                if (i == focused) {
                    out.setSpan(
                        android.text.style.BackgroundColorSpan(focusedSegmentColor()), pos, end,
                        android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE,
                    )
                }
            }
            pos = end
        }
        return out
    }

    /// 選んでいる文節の背景色。壁紙由来のアクセント色（Android 12+）を半透明にして、
    /// 明るいテーマでも暗いテーマでも字が読める濃さにする
    private fun focusedSegmentColor(): Int {
        val base = if (android.os.Build.VERSION.SDK_INT >= 31) {
            getColor(android.R.color.system_accent1_500)
        } else {
            0xFF3F51B5.toInt()
        }
        return (base and 0x00FFFFFF) or (0x55 shl 24)
    }

    override fun onDestroy() {
        try {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        } catch (_: Throwable) {}
        Log.d(TAG, "onDestroy")
        modeSettingsListener?.let { modeSettings?.stopObserving(it) }
        controllerSettingsListener?.let { controllerSettings?.stopObserving(it) }
        getSystemService(android.hardware.input.InputManager::class.java)
            ?.unregisterInputDeviceListener(inputDeviceListener)
        serviceScope.cancel()
        try {
            viewModelStoreInstance.clear()
        } catch (_: Throwable) {}
        super.onDestroy()
    }

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        Log.d(TAG, "onStartInput restarting=$restarting inputType=${attribute?.inputType}")
        checkConnectedGamepads()
    }

    override fun onFinishInput() {
        Log.d(TAG, "onFinishInput")
        imeComposing = false
        imeComposingText = ""
        inputManager.onInputFinished()
        super.onFinishInput()
    }

    override fun onCreateInputView(): View {
        val v = GimeInputView(this, this)
        inputView = v
        // Gemini アドバイス + ComponentActivity 実装を参考に、
        // ComposeView が view tree 探索で見つけられるよう owner を decorView に設定する。
        // ComposeView 自体への設定より確実で、Compose がデフォルトで参照するパス。
        try {
            val decor = window?.window?.decorView
            if (decor != null) {
                decor.setViewTreeLifecycleOwner(this)
                decor.setViewTreeViewModelStoreOwner(this)
                decor.setViewTreeSavedStateRegistryOwner(this)
            }
        } catch (t: Throwable) {
            Log.e(TAG, "decorView owner setup failed", t)
        }
        return v
    }

    /// Compose 側のレイアウト変化を受けてインセットを再計算するためのフック。
    /// InputMethodService 自身が公開している insets 再計算 API は無いので、
    /// view に requestLayout をかけてフレームワーク側の layout → onComputeInsets
    /// の流れに載せる。onGloballyPositioned は layout 中に呼ばれるため、
    /// requestLayout は次フレームに仮予約される（安全）。
    fun onLayoutUpdated() {
        // no-op: onComputeInsets は view の layout 完了後にフレームワークが呼ぶ。
        // 現状値は inputView のフィールドから直接読み取るので、明示的な
        // invalidation は不要。将来ちらつきが出たら requestLayout を追加する。
    }

    /// IME の「見かけの占有領域」を compact バーから下だけに絞り、
    /// 候補オーバーレイ（compact バーの上）はアプリのレイアウトに影響させない。
    /// これで compact モードでは常に compact バー分（約 36dp）しかアプリの
    /// 入力欄を押し上げず、候補が出ても引っ込んでも縦位置は変わらない。
    override fun onComputeInsets(outInsets: InputMethodService.Insets?) {
        if (outInsets == null) {
            super.onComputeInsets(outInsets)
            return
        }
        val view = inputView
        if (view == null || view.width <= 0 || view.height <= 0) {
            super.onComputeInsets(outInsets)
            return
        }

        val barTop = view.compactBarTopInViewPx.coerceIn(0, view.height)

        outInsets.contentTopInsets = barTop
        outInsets.visibleTopInsets = barTop
        // TOUCHABLE_INSETS_CONTENT: contentTopInsets より下の領域だけが touchable。
        // オーバーレイ領域（candidates）は透過で、タッチはアプリ側へ抜ける。
        outInsets.touchableInsets = InputMethodService.Insets.TOUCHABLE_INSETS_CONTENT
    }

    // MARK: - ハードウェアキー受信

    /// IME ビューが表示中（ユーザーが入力欄にフォーカスして GIME を開いている状態）
    /// のときだけゲームパッドイベントを消費する。表示されていないとき
    /// （ゲーム等で入力欄にフォーカスが無い、もしくはユーザーが IME を引っ込めた）
    /// は false を返してイベントをフォアグラウンドのアプリに素通りさせる。
    /// これがないと、GIME を既定 IME に登録するだけでゲーム中もコントローラー
    /// 入力が IME に吸われて操作不能になる。
    private fun shouldHandleGamepad(): Boolean = isInputViewShown()

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && GamepadSnapshot.isGamepad(event.device) && shouldHandleGamepad()) {
            ensureConnected(event.device)
            currentSnapshot = GamepadSnapshot.updateFromKeyEvent(event, pressed = true, currentSnapshot)
            pushSnapshot()
            inputView?.updateStatus()
            return true
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && GamepadSnapshot.isGamepad(event.device) && shouldHandleGamepad()) {
            currentSnapshot = GamepadSnapshot.updateFromKeyEvent(event, pressed = false, currentSnapshot)
            pushSnapshot()
            inputView?.updateStatus()
            return true
        }
        return super.onKeyUp(keyCode, event)
    }

    override fun onGenericMotionEvent(event: MotionEvent?): Boolean {
        if (event != null && shouldHandleGamepad() && handleMotionEvent(event)) {
            inputView?.updateStatus()
            return true
        }
        return super.onGenericMotionEvent(event)
    }

    fun handleMotionEvent(event: MotionEvent): Boolean {
        if (!GamepadSnapshot.isGamepad(event.device)) return false
        if (event.action != MotionEvent.ACTION_MOVE) return false
        ensureConnected(event.device)
        axesByDevice[event.deviceId] = GamepadSnapshot.fromMotionEvent(event, GamepadSnapshot())
        currentSnapshot = GamepadSnapshot.mergeAxes(currentSnapshot, axesByDevice.values)
        pushSnapshot()
        return true
    }

    /// IME が表示・非表示に切り替わるタイミングでスナップショットを初期化する。
    /// これがないと、非表示中に押されたボタンの状態が次に IME が出たとき
    /// （別のチャット欄を開いたとき等）に持ち越されてしまう。
    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        currentSnapshot = GamepadSnapshot()
        axesByDevice.clear()
        dpadStickSwapper.reset()
        pushSnapshot()
        expandInputArea()
        applyNavigationBarAppearance()
        // 候補をカーソルのそばに出すため、入力欄の文字の位置を受け取る（以後の変化も）
        // ★返さないアプリもある（false か、届いても composingTextStart が -1）。そのときは
        //   focusedSegmentRect が null のままで、候補はバーの真上に出る
        currentInputConnection?.requestCursorUpdates(
            android.view.inputmethod.InputConnection.CURSOR_UPDATE_IMMEDIATE or
                android.view.inputmethod.InputConnection.CURSOR_UPDATE_MONITOR
        )
    }

    // MARK: - 画面いっぱいの窓（候補ポップアップの土台）

    /// IME の窓を常に画面いっぱいの高さにする。既定は「全画面入力モードのときだけ MATCH_PARENT、
    /// それ以外は中身の高さ」。★アプリに報告する占有範囲は onComputeInsets（バーの上端）が
    /// 決めるので、窓を大きくしてもアプリの入力欄は押し上げられない。上の空きは透明で、
    /// TOUCHABLE_INSETS_CONTENT によりタッチはアプリへ素通りする
    override fun onConfigureWindow(win: android.view.Window, isFullscreen: Boolean, isCandidatesOnly: Boolean) {
        super.onConfigureWindow(win, isFullscreen, isCandidatesOnly)
        win.setLayout(
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
            android.view.ViewGroup.LayoutParams.MATCH_PARENT,
        )
        // ★横向きでは、既定のままだと窓がカメラ穴の横から始まり、左に相手のアプリが見える隙間が
        //   できる（2027-01-02 の指摘。Gboard も同じ指定で端まで広げている）。中身は
        //   GimeInputView の sideInset で穴を避ける
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            win.attributes = win.attributes.apply {
                layoutInDisplayCutoutMode =
                    android.view.WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
            }
        }
    }

    /// 横向きでも全画面の編集欄（入力欄の写し + 「完了」）を出さない。既定は横向きで必ず出る。
    /// ★あれは画面の半分を占めるキーボードのためのもの。GiME の帯は薄く入力欄は隠れない上に、
    ///   写しが相手のアプリを覆い、候補を文節の真下に出す位置もずれる
    override fun onEvaluateFullscreenMode(): Boolean = false

    /// ナビゲーションバー（IME の下の帯）のアイコンの色を、今のテーマに合わせる。
    ///
    /// ★帯の最小化・地球儀のアイコンは、IME の窓の「明るいナビゲーションバーか」の指定を見て
    ///   システムが黒か白かを決める。何も指定しないと常に白で、明るいテーマでは地に溶けて
    ///   見づらかった（2026-11-21 の指摘。Gboard はテーマに合わせて切り替えている）。
    ///   明るいテーマなら黒いアイコン（APPEARANCE_LIGHT_NAVIGATION_BARS を立てる）
    private fun applyNavigationBarAppearance() {
        val win = window?.window ?: return
        val night = (resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
        androidx.core.view.WindowCompat.getInsetsController(win, win.decorView)
            .isAppearanceLightNavigationBars = !night
    }

    /// 入力ビューを入れる枠（`android.R.id.inputArea`）を、窓の残りの高さいっぱいに広げる。
    /// 枠は縦並びの LinearLayout の中にあり、既定は中身の高さ = 窓の上端に張り付いてしまう
    private fun expandInputArea() {
        val area = window?.window?.findViewById<View>(android.R.id.inputArea) ?: return
        val lp = area.layoutParams
        if (lp is android.widget.LinearLayout.LayoutParams && lp.weight != 1f) {
            lp.height = 0
            lp.weight = 1f
            area.layoutParams = lp
        }
    }

    /// 相手のアプリから届いた文字の位置を覚え、選んでいる文節の矩形を計算し直す
    /// 帯の歯車: GIME アプリを開き、設定（言語・コントローラー）の位置まで送る。
    /// ★IME から Activity を開くので NEW_TASK が要る。開いていれば前に出して送り直すだけ（SINGLE_TOP → onNewIntent）
    fun openSettings() {
        val intent = android.content.Intent(this, com.gime.android.MainActivity::class.java)
            .addFlags(
                android.content.Intent.FLAG_ACTIVITY_NEW_TASK or
                    android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP,
            )
            .putExtra(com.gime.android.MainActivity.EXTRA_SHOW_SETTINGS, true)
        startActivity(intent)
    }

    /// 入力欄の選択が変わった。★選択があるかだけを入力マネージャへ渡す（LS↓ を再変換にするかの判断と、
    ///   ビジュアライザの札）。字そのものは使う瞬間に `getSelectedText` で読む
    override fun onUpdateSelection(
        oldSelStart: Int, oldSelEnd: Int, newSelStart: Int, newSelEnd: Int,
        candidatesStart: Int, candidatesEnd: Int,
    ) {
        super.onUpdateSelection(oldSelStart, oldSelEnd, newSelStart, newSelEnd, candidatesStart, candidatesEnd)
        inputManager.onSelectionChanged(newSelStart >= 0 && newSelStart != newSelEnd)
    }

    /// 範囲選択の動かない端（入力欄の中の絶対位置。-1 = まだ選び始めていない）。
    /// ★選択の両端のどちらが起点かは入力欄からは分からない（`setSelection` は小さい方から渡す）ので、ここで覚える
    private var selectionAnchor = -1

    /// 範囲選択の動く端を 1 字（`horizontal`）か 1 行（`vertical`。改行で区切った行）動かす。
    /// 選択が無ければカーソルの位置から選び始める。タッチで作った選択なら、先頭を起点にして後ろの端を動かす
    private fun moveSelectionFocus(horizontal: Int, vertical: Int) {
        val ic = currentInputConnection ?: return
        val req = android.view.inputmethod.ExtractedTextRequest().apply { hintMaxChars = 200_000 }
        val et = ic.getExtractedText(req, 0) ?: return
        val text = et.text ?: return
        val base = et.startOffset
        if (et.selectionStart < 0 || et.selectionEnd < 0) return
        val lo = minOf(et.selectionStart, et.selectionEnd)
        val hi = maxOf(et.selectionStart, et.selectionEnd)
        val a = selectionAnchor - base
        val anchor = when {
            lo == hi -> lo
            a == lo || a == hi -> a
            else -> lo
        }
        var focus = if (lo == hi) lo else if (anchor == lo) hi else lo
        if (horizontal < 0 && focus > 0) {
            focus -= if (focus >= 2 && Character.isSurrogatePair(text[focus - 2], text[focus - 1])) 2 else 1
        } else if (horizontal > 0 && focus < text.length) {
            focus += if (focus + 1 < text.length && Character.isSurrogatePair(text[focus], text[focus + 1])) 2 else 1
        }
        if (vertical != 0) {
            val lineStart = text.lastIndexOf('\n', focus - 1) + 1
            val col = focus - lineStart
            focus = if (vertical < 0) {
                if (lineStart == 0) 0 else {
                    val prevStart = text.lastIndexOf('\n', lineStart - 2) + 1
                    prevStart + minOf(col, lineStart - 1 - prevStart)
                }
            } else {
                val nl = text.indexOf('\n', focus)
                if (nl < 0) text.length else {
                    val nextStart = nl + 1
                    val nextEnd = text.indexOf('\n', nextStart).let { if (it < 0) text.length else it }
                    nextStart + minOf(col, nextEnd - nextStart)
                }
            }
        }
        selectionAnchor = base + anchor
        ic.setSelection(base + minOf(anchor, focus), base + maxOf(anchor, focus))
    }

    override fun onUpdateCursorAnchorInfo(info: android.view.inputmethod.CursorAnchorInfo?) {
        super.onUpdateCursorAnchorInfo(info)
        lastCursorAnchor = info
        recomputeFocusedSegmentRect()
    }

    /// 選んでいる文節の 1 字目の矩形を、入力ビューの座標で求める（取れなければカーソルの位置）。
    ///
    /// 打ちかけ（`composingText`）は文節の字を繋いだもの（`styledComposing` と同じ前提）なので、
    /// 選んでいる文節の先頭 = 打ちかけの開始 + それより前の文節の字数。届いた矩形は相手の
    /// 入力欄の座標で、`matrix` が画面の座標へ写す。そこから入力ビューの画面上の位置を引く。
    /// ★1 字目だけを使う —— 文節が行をまたいでも、置き場所が 2 行に割れない
    private fun recomputeFocusedSegmentRect() {
        val info = lastCursorAnchor
        val view = inputView
        if (info == null || view == null || !inputManager.popupVisible) {
            focusedSegmentRect = null
            return
        }
        val composingStart = info.composingTextStart
        // 日本語 = 選んでいる文節の頭、中国語 = 部分確定していない所の頭
        val offset = inputManager.popupAnchorOffset
        val local = (if (composingStart >= 0) info.getCharacterBounds(composingStart + offset) else null)
            // ★文字の位置を返さず、カーソル位置だけを返すアプリがある（Google ドキュメント =
            //   composingTextStart が常に -1・insertionMarker だけ届く。2026-11-21 に実測）。
            //   そのときは文節の代わりにカーソル（打ちかけの末尾）の真下に出す
            ?: info.insertionMarkerHorizontal.takeIf { !it.isNaN() }?.let { x ->
                android.graphics.RectF(x, info.insertionMarkerTop, x + 1f, info.insertionMarkerBottom)
            }
        if (local == null) {
            focusedSegmentRect = null
            return
        }
        val screen = android.graphics.RectF(local)
        info.matrix.mapRect(screen)
        val loc = IntArray(2)
        view.getLocationOnScreen(loc)
        screen.offset(-loc[0].toFloat(), -loc[1].toFloat())
        focusedSegmentRect = screen
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        currentSnapshot = GamepadSnapshot()
        axesByDevice.clear()
        dpadStickSwapper.reset()
        pushSnapshot()
        super.onFinishInputView(finishingInput)
    }

    // MARK: - InputConnection 出力配線

    private fun wireCallbacks() {
        inputManager.onDirectInsert = { text, replaceCount ->
            val nowComposing = inputManager.isComposing

            // --- InputConnection 側（常に書く：GIME 自身の編集欄も含めて反映） ---
            val ic = currentInputConnection
            if (ic != null) {
                ic.beginBatchEdit()
                if (nowComposing) {
                    val newComposing = if (replaceCount >= imeComposingText.length) {
                        text
                    } else {
                        imeComposingText.dropLast(replaceCount) + text
                    }
                    ic.setComposingText(styledComposing(newComposing), 1)
                    imeComposingText = newComposing
                    imeComposing = true
                } else {
                    if (imeComposing) {
                        ic.finishComposingText()
                        imeComposing = false
                        imeComposingText = ""
                    }
                    if (replaceCount > 0) {
                        ic.deleteSurroundingText(replaceCount, 0)
                    }
                    if (text.isNotEmpty()) {
                        ic.commitText(text, 1)
                    }
                }
                ic.endBatchEdit()
            }
        }

        inputManager.onFinalizeComposing = {
            val ic = currentInputConnection
            if (ic != null && imeComposing) {
                ic.finishComposingText()
            }
            imeComposing = false
            imeComposingText = ""
        }

        inputManager.onDeleteBackward = {
            val ic = currentInputConnection
            val wasComposing = imeComposing

            if (ic != null) {
                if (wasComposing) {
                    val newBuffer = inputManager.hiraganaBuffer
                    if (newBuffer.isEmpty() && !inputManager.isConverting) {
                        ic.setComposingText("", 1)
                        ic.finishComposingText()
                        imeComposing = false
                        imeComposingText = ""
                    } else {
                        ic.setComposingText(newBuffer, 1)
                        imeComposingText = newBuffer
                    }
                } else {
                    val selected = ic.getSelectedText(0)
                    if (selected != null && selected.isNotEmpty()) {
                        ic.commitText("", 1)
                    } else {
                        ic.deleteSurroundingText(1, 0)
                    }
                }
            }
        }

        inputManager.onCursorMove = { offset ->
            val ic = currentInputConnection
            if (ic != null) {
                val key = if (offset > 0) KeyEvent.KEYCODE_DPAD_RIGHT else KeyEvent.KEYCODE_DPAD_LEFT
                val steps = kotlin.math.abs(offset)
                repeat(steps) {
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                    ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
                }
            }
        }

        // 範囲選択（日本語の RT+LS）。★Shift+矢印キーは使わない —— EditText は矢印キーの Shift の印を見ず
        //   （`ArrowKeyMovementMethod` は**入力欄が覚えている** Shift キーの状態で選択を決める）、
        //   送ってもただのカーソル移動になった（GIME の試し打ち・Google アプリ・Chrome で実機確認）。
        //   本文と選択を引いて、動く端を自分で動かし `setSelection` で指定する
        inputManager.onSelectMove = { offset -> moveSelectionFocus(horizontal = offset, vertical = 0) }
        inputManager.onSelectMoveVertical = { direction -> moveSelectionFocus(horizontal = 0, vertical = direction) }
        inputManager.onGetSelectedText = { currentInputConnection?.getSelectedText(0) }

        inputManager.onCursorMoveVertical = { direction ->
            val ic = currentInputConnection
            if (ic != null) {
                val key = if (direction > 0) KeyEvent.KEYCODE_DPAD_DOWN else KeyEvent.KEYCODE_DPAD_UP
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                ic.sendKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
        }

        inputManager.onConfirmOrNewline = {
            val ic = currentInputConnection
            val info = currentInputEditorInfo
            val action = info?.imeOptions?.and(EditorInfo.IME_MASK_ACTION) ?: EditorInfo.IME_ACTION_NONE
            val noEnterAction = (info?.imeOptions?.and(EditorInfo.IME_FLAG_NO_ENTER_ACTION) ?: 0) != 0
            val hasNoAction = noEnterAction ||
                action == EditorInfo.IME_ACTION_NONE ||
                action == EditorInfo.IME_ACTION_UNSPECIFIED
            if (ic != null) {
                if (hasNoAction) {
                    ic.commitText("\n", 1)
                } else {
                    ic.performEditorAction(action)
                }
            }
        }

        inputManager.onGetLastCharacter = {
            currentInputConnection?.getTextBeforeCursor(1, 0)?.lastOrNull()
        }

        inputManager.onCtrlEnter = {
            // Slack/Discord/X/ChatGPT 等で「Ctrl+Enter で送信」する用途。
            val ic = currentInputConnection
            if (ic != null) {
                val meta = KeyEvent.META_CTRL_ON or KeyEvent.META_CTRL_LEFT_ON
                ic.sendKeyEvent(KeyEvent(
                    SystemClock.uptimeMillis(), SystemClock.uptimeMillis(),
                    KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0, meta,
                ))
                ic.sendKeyEvent(KeyEvent(
                    SystemClock.uptimeMillis(), SystemClock.uptimeMillis(),
                    KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER, 0, meta,
                ))
            }
        }
    }

    // MARK: - ヘルパー

    private fun ensureConnected(device: InputDevice?) {
        if (!inputManager.isConnected && device != null) {
            inputManager.onGamepadConnected(device.name ?: "Gamepad")
        }
    }

    private fun checkConnectedGamepads() {
        val deviceIds = InputDevice.getDeviceIds()
        for (id in deviceIds) {
            val device = InputDevice.getDevice(id) ?: continue
            if (GamepadSnapshot.isGamepad(device)) {
                if (!inputManager.isConnected) {
                    inputManager.onGamepadConnected(device.name ?: "Gamepad")
                }
                return
            }
        }
    }

    /// 抜き差しのたびに接続表示を合わせる。★以前は「つながった」しか見ておらず、
    /// コントローラーが切れても「接続中」のままだった
    private fun refreshConnectedGamepads() {
        val anyGamepad = InputDevice.getDeviceIds().any { id ->
            InputDevice.getDevice(id)?.let { !it.isVirtual && GamepadSnapshot.isGamepad(it) } == true
        }
        if (anyGamepad) checkConnectedGamepads() else if (inputManager.isConnected) inputManager.onGamepadDisconnected()
    }
}
