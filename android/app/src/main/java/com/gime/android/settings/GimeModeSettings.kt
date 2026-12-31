package com.gime.android.settings

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.gime.android.engine.GamepadInputMode

/**
 * 言語モードの有効化および切替順序を SharedPreferences で永続化するストア。
 *
 * - Start ボタンでサイクルする言語モードを取捨選択
 * - サイクル順を並び替え
 * - 最低 1 モードは有効（全 OFF を防ぐガード）
 */
class GimeModeSettings(context: Context) {
    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    /// 有効なモードを切替順序どおりに並べたリスト。Compose observable。
    var enabledModes: List<GamepadInputMode> by mutableStateOf(loadFromPrefs())
        private set

    /// モードを有効化/無効化する。最後の 1 つは無効化できない。
    fun setEnabled(mode: GamepadInputMode, enabled: Boolean) {
        val current = enabledModes
        val updated = if (enabled) {
            if (current.contains(mode)) current
            else current + mode
        } else {
            if (current.size <= 1) current  // safety
            else current.filterNot { it == mode }
        }
        if (updated != current) persist(updated)
    }

    /// 並び順を 1 つ上に移動
    fun moveUp(index: Int) {
        if (index <= 0 || index >= enabledModes.size) return
        val updated = enabledModes.toMutableList().also {
            val tmp = it[index]
            it[index] = it[index - 1]
            it[index - 1] = tmp
        }
        persist(updated)
    }

    /// 並び順を 1 つ下に移動
    fun moveDown(index: Int) {
        if (index < 0 || index >= enabledModes.size - 1) return
        val updated = enabledModes.toMutableList().also {
            val tmp = it[index]
            it[index] = it[index + 1]
            it[index + 1] = tmp
        }
        persist(updated)
    }

    /// 永続化 + in-memory state 反映
    private fun persist(new: List<GamepadInputMode>) {
        enabledModes = new
        prefs.edit()
            .putString(KEY_ENABLED, new.joinToString(SEP) { it.name })
            .apply()
    }

    /// 保存された設定の変化を見張る（別のインスタンスが書いた分も届く）。
    ///
    /// ★IME はアプリの画面とは別に生きているので、アプリで変えた設定はこれで受け取る。
    ///   入力欄を開き直すまで待つ形にすると、試し打ちの欄にフォーカスがあるまま設定を
    ///   変えたときに効かない。
    /// ★SharedPreferences は listener を**弱参照**で持つので、返り値を呼び出し側で保持し、
    ///   終わるときに [stopObserving] へ渡すこと。
    fun observe(onChange: (List<GamepadInputMode>) -> Unit): SharedPreferences.OnSharedPreferenceChangeListener {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == KEY_ENABLED) {
                val modes = loadFromPrefs()
                enabledModes = modes
                onChange(modes)
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        return listener
    }

    fun stopObserving(listener: SharedPreferences.OnSharedPreferenceChangeListener) {
        prefs.unregisterOnSharedPreferenceChangeListener(listener)
    }

    /// 保存済みリストを読み出す。未保存ならデフォルト（全モード）を返す。
    /// 旧版（0.3.0 まで）の中国語 2 モードは名前が違うので、今の同じ字体のモードへ読み替える
    /// （読み替えないと、言語の設定を変えたことのある人だけ中国語が黙って消える）
    private fun loadFromPrefs(): List<GamepadInputMode> {
        val raw = prefs.getString(KEY_ENABLED, null)
        if (raw.isNullOrBlank()) return GamepadInputMode.entries.toList()
        val modes = raw.split(SEP).map { it.trim() }.mapNotNull { name ->
            LEGACY_NAMES[name] ?: runCatching { GamepadInputMode.valueOf(name) }.getOrNull()
        }.distinct()
        return if (modes.isEmpty()) GamepadInputMode.entries.toList() else modes
    }

    companion object {
        private const val PREFS_NAME = "gime_mode_settings"
        private const val KEY_ENABLED = "enabled_modes_ordered"
        private const val SEP = ","

        private val LEGACY_NAMES = mapOf(
            "CHINESE_SIMPLIFIED" to GamepadInputMode.CHINESE,
            "CHINESE_TRADITIONAL" to GamepadInputMode.ZHUYIN,
        )
    }
}
