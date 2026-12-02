package com.gime.android.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * コントローラーの持ち方に関わる設定（SharedPreferences）。
 *
 * - [swapDpadAndLeftStick]: 十字キーと左スティックの役割を入れ替える（Joy-Con・Xbox・Pro コン向け。
 *   `input/DpadStickSwapper.kt`）
 *
 * アプリの設定画面が書き、IME が [observe] で見張る（`GimeModeSettings` と同じ形）。
 */
class ControllerSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /// 十字キーと左スティックの役割を入れ替えるか。Compose observable
    var swapDpadAndLeftStick: Boolean by mutableStateOf(prefs.getBoolean(KEY_SWAP, false))
        private set

    fun updateSwapDpadAndLeftStick(value: Boolean) {
        swapDpadAndLeftStick = value
        prefs.edit().putBoolean(KEY_SWAP, value).apply()
    }

    /// 保存された設定の変化を見張る（別のインスタンスが書いた分も届く）。
    /// ★SharedPreferences は listener を弱参照で持つので、返り値を保持して [stopObserving] へ渡すこと
    fun observe(onChange: (swap: Boolean) -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_SWAP) {
                val v = prefs.getBoolean(KEY_SWAP, false)
                swapDpadAndLeftStick = v
                onChange(v)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun stopObserving(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    companion object {
        private const val PREFS_NAME = "gime_controller_settings"
        private const val KEY_SWAP = "swap_dpad_left_stick"
    }
}
