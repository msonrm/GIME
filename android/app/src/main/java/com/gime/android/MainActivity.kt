package com.gime.android

import android.content.ComponentName
import android.content.Intent
import android.content.res.Configuration
import android.hardware.input.InputManager
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.InputDevice
import android.view.inputmethod.InputMethodManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.view.WindowCompat
import androidx.lifecycle.lifecycleScope
import com.gime.android.engine.JapaneseConverter
import com.gime.android.engine.MozcUserDictionary
import com.gime.android.ime.GimeInputMethodService
import com.gime.android.input.GamepadSnapshot
import com.gime.android.ui.GimeTheme
import com.gime.android.ui.MainScreen
import com.gime.android.ui.SetupState

/// GIME Android メインアクティビティ = 設定画面。
///
/// ★**ゲームパッドのイベントは受けない**（2026-11-19〜）。以前はここでも KeyEvent / MotionEvent を
///   横取りして自前の `GamepadInputManager` に流していたが、IME と 2 本の道になっていたので畳んだ。
///   試し打ちの欄に入力欄のフォーカスがあれば、イベントは IME（`GimeInputMethodService`）が先に受ける。
class MainActivity : ComponentActivity() {

    private var setup by mutableStateOf(SetupState())

    /// IME の帯の歯車から開かれた回数。増えるたびに画面を設定の位置まで送る
    private var showSettingsRequest by mutableStateOf(0)

    companion object {
        /// IME の帯の歯車から開いたとき = 設定（言語・コントローラー）の位置まで送る
        const val EXTRA_SHOW_SETTINGS = "com.gime.android.SHOW_SETTINGS"
    }

    private fun takeShowSettings(intent: Intent?) {
        if (intent?.getBooleanExtra(EXTRA_SHOW_SETTINGS, false) == true) {
            showSettingsRequest += 1
            intent.removeExtra(EXTRA_SHOW_SETTINGS)
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        takeShowSettings(intent)
    }

    /// コントローラーの抜き差しで「準備」の表示を更新する
    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = refreshSetup()
        override fun onInputDeviceRemoved(deviceId: Int) = refreshSetup()
        override fun onInputDeviceChanged(deviceId: Int) = refreshSetup()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        applySystemBarAppearance()

        // 辞書画面（ユーザー辞書・学習の消去）のために Mozc を初期化する。
        // 立ち上がったら、旧エンジン時代に Room へ登録されたユーザー辞書を一度だけ移す
        // （IME 側の起動でも同じ移行が走る。どちらが先でも 1 回で済む）。
        val japaneseConverter = JapaneseConverter()
        japaneseConverter.initializeAsync(this, lifecycleScope) {
            MozcUserDictionary.migrateFromLegacyRoom(applicationContext)
        }

        takeShowSettings(intent)
        setContent {
            GimeTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    MainScreen(
                        setup = setup,
                        converter = japaneseConverter,
                        showSettingsRequest = showSettingsRequest,
                        onOpenImeSettings = {
                            startActivity(
                                Intent(Settings.ACTION_INPUT_METHOD_SETTINGS)
                                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            )
                        },
                        onPickIme = {
                            getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
                        },
                    )
                }
            }
        }
    }

    /// 画面の上（時計・電波）と下のバーのアイコンの色を、今のテーマに合わせる。
    ///
    /// ★Android 15 以降はアプリの地がバーの裏まで広がる。何も指定しないとアイコンは常に白で、
    ///   明るいテーマでは地に溶けて読めない（2026-12-31 の指摘。IME の窓の
    ///   `applyNavigationBarAppearance` と同じ話）。14 以前はバーに濃い色が敷かれるので白のままでよい。
    /// テーマが変わると Activity は作り直される（`configChanges` に uiMode は無い）ので、onCreate の 1 回で足りる
    private fun applySystemBarAppearance() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) return
        val night = (resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        WindowCompat.getInsetsController(window, window.decorView).apply {
            isAppearanceLightStatusBars = !night
            isAppearanceLightNavigationBars = !night
        }
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
        getSystemService(InputManager::class.java)?.registerInputDeviceListener(deviceListener, null)
    }

    override fun onPause() {
        getSystemService(InputManager::class.java)?.unregisterInputDeviceListener(deviceListener)
        super.onPause()
    }

    /// IME の切替ダイアログはアクティビティを pause させないので、閉じて戻ったフォーカスで読み直す
    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) refreshSetup()
    }

    private fun refreshSetup() {
        setup = readSetupState()
    }

    private fun readSetupState(): SetupState {
        val me = ComponentName(this, GimeInputMethodService::class.java)
        val imm = getSystemService(InputMethodManager::class.java)
        val enabled = imm?.enabledInputMethodList?.any { it.component == me } == true
        val current = Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
        val selected = current?.let { ComponentName.unflattenFromString(it) } == me
        val controllers = InputDevice.getDeviceIds().toList()
            .mapNotNull { InputDevice.getDevice(it) }
            .filter { !it.isVirtual && GamepadSnapshot.isGamepad(it) }
            .map { it.name ?: "Gamepad" }
            .distinct()
        return SetupState(imeEnabled = enabled, imeSelected = selected, controllers = controllers)
    }
}
