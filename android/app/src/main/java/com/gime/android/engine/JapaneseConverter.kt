package com.gime.android.engine

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.File

/// 日本語かな漢字変換エンジンのファサード。
///
/// 実体は自前ビルドの **Mozc**（`libhechima.so` + `mozc.data`）。
/// hechima（web / Obsidian）とラッパーが同じ 1 本なので、変換の中身が
/// プラットフォーム間で食い違わない。
///
/// この層は状態機械を持たない —— 文節と候補を返すだけで、
/// 何を選んでいるか・いつ確定するかは `GamepadInputManager` 側が持つ。
/// （`open` はテストで偽物に差し替えるため。.so は JVM のテストで読めない）
open class JapaneseConverter {

    /// 変換候補
    data class Candidate(
        val surface: String,
        val reading: String,
        val cost: Int,
    )

    /// 文節分割された変換結果
    /// - readings: 各文節のひらがな読み（全部連結すると元の入力に一致）
    /// - candidates: 各文節の n-best 候補
    data class BunsetsuResult(
        val readings: List<String>,
        val candidates: List<List<Candidate>>,
    ) {
        val size: Int get() = readings.size
    }

    @Volatile
    private var ready: Boolean = false

    private val initLock = Mutex()

    open val isReady: Boolean get() = ready

    /// 直近のエラー（UI 表示用）。logcat が取れない環境での診断用。
    var lastError: String? by mutableStateOf(null)
        private set

    companion object {
        private const val MOZC_DATA_ASSET = "mozc.data"

        /// 学習・設定・ユーザー辞書の置き場（filesDir からの相対）。
        private const val PROFILE_DIR = "hechima"

        /// 文節ごとの候補の上限。★1 ページ 5 件 × 8 ページ = 40 件。8 ページは点列で
        /// 数えずに掴める上限（へちまの pageDots と同じ。9 ページ以上は n/N に倒れる）
        const val MAX_CANDIDATES = 40
    }

    /// エンジンを非同期で初期化する。
    ///
    /// [onReady] は初期化に成功した直後（まだ IO ディスパッチャ上）で、このインスタンスにつき一度だけ呼ばれる。
    /// ユーザー辞書の移行など、**エンジンが立っていないと実行できない後始末**に使う。
    fun initializeAsync(
        context: Context,
        scope: CoroutineScope,
        onReady: (suspend () -> Unit)? = null,
    ) {
        val appContext = context.applicationContext
        scope.launch(Dispatchers.IO) {
            val justReady = initLock.withLock {
                if (ready) return@withLock false
                if (initializeMozc(appContext)) {
                    ready = true
                    android.util.Log.i("JapaneseConverter", "mozc engine loaded")
                    true
                } else {
                    android.util.Log.e("JapaneseConverter", "mozc init failed: $lastError")
                    false
                }
            }
            if (justReady) onReady?.invoke()
        }
    }

    /// Mozc を初期化する。成功したら true。失敗理由は [lastError] に残す。
    private suspend fun initializeMozc(context: Context): Boolean {
        if (!HechimaNative.available) {
            lastError = "libhechima.so をロードできない: ${HechimaNative.loadError ?: "?"}"
            return false
        }
        val profile = File(context.filesDir, PROFILE_DIR)
        if (!profile.exists() && !profile.mkdirs()) {
            lastError = "profile ディレクトリを作れない: ${profile.absolutePath}"
            return false
        }
        // 辞書は APK の assets から**コピーせず** mmap したまま読む（noCompress 前提）。
        // エンジンはプロセスに 1 つ。IME とアプリの画面のどちらから来ても、立てるのは最初の 1 回だけ
        val error = HechimaNative.initOnce(profile.absolutePath, context.assets, MOZC_DATA_ASSET)
        if (error != null) {
            lastError = error
            return false
        }
        if (context.applicationInfo.flags and android.content.pm.ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            smokeTest()
        }
        return true
    }

    /// デバッグビルドだけの煙テスト。
    ///
    /// ★「エンジンが load できた」を緑にしない。JNI の文字列往復と JSON の読み解きは
    /// **実際に 1 回変換してみるまで検証されない**（ゲームパッドが要るので通常の操作では
    /// ここまで到達しない）。文節が割れたか・第1候補がよみのエコーでないかまで見る。
    private suspend fun smokeTest() {
        val kana = "きょうはいいてんきですね"
        val segs = HechimaNative.convert(kana, 5)
        if (segs.isEmpty()) {
            android.util.Log.e("JapaneseConverter", "smoke: 変換結果が空")
            return
        }
        val top = segs.first().candidates.firstOrNull()
        val ok = segs.size >= 2 && top != null && top != segs.first().key
        val preview = segs.joinToString("|") { it.candidates.firstOrNull() ?: it.key }
        android.util.Log.i(
            "JapaneseConverter",
            "smoke: ${if (ok) "PASS" else "FAIL"} $kana -> $preview (${segs.size} 文節)",
        )
    }

    // MARK: - 変換

    /// 候補列に「ひらがなそのまま」を必ず含める。
    /// 候補に読み（ひらがな）を必ず含めて返す。`max` を超えないように切るが、
    /// ★**ひらがなは切らない**（足りなければ末尾の 1 件と入れ替える）。
    private fun withKanaFallback(seg: HechimaNative.Segment, max: Int = Int.MAX_VALUE): List<Candidate> {
        val list = seg.candidates.mapIndexed { i, surface ->
            Candidate(surface = surface, reading = seg.key, cost = seg.costs.getOrElse(i) { 0 })
        }
        if (list.any { it.surface == seg.key }) {
            val kept = list.take(max)
            if (kept.any { it.surface == seg.key }) return kept
            return kept.dropLast(1) + list.first { it.surface == seg.key }
        }
        return list.take(max - 1) + Candidate(seg.key, seg.key, Int.MAX_VALUE / 2)
    }

    /// ひらがな読みを変換して候補リストを返す（n-best）。全体を 1 文節に固定して取る。
    suspend fun convert(reading: String, maxCandidates: Int = 30): List<Candidate> {
        if (!ready || reading.isEmpty()) return emptyList()
        val n = reading.codePointCount(0, reading.length)
        val seg = HechimaNative.convertConstrained(reading, n.toString(), maxCandidates)
            .firstOrNull()
            ?: return listOf(Candidate(reading, reading, 0))
        return withKanaFallback(seg)
    }

    /// 文節分割された変換結果を返す。
    ///
    /// 文節ごとの候補は最大 [MAX_CANDIDATES] 件（読みのひらがなを含めて）。
    open suspend fun convertBunsetsu(reading: String, nPerBunsetsu: Int = MAX_CANDIDATES): BunsetsuResult? {
        if (!ready || reading.isEmpty()) return null
        val segs = HechimaNative.convert(reading, nPerBunsetsu)
        if (segs.isEmpty()) return null
        return BunsetsuResult(
            readings = segs.map { it.key },
            candidates = segs.map { withKanaFallback(it, nPerBunsetsu) },
        )
    }

    /// 文節の区切りを指定して変換し直す（文節の伸縮）。[sizes] = 先頭からの各文節のよみ文字数で、
    /// 並びより後ろの区切りは Mozc に任せる。そう区切れないときは null（呼び元は現状維持）。
    open suspend fun convertWithSizes(reading: String, sizes: List<Int>): BunsetsuResult? {
        if (!ready || reading.isEmpty() || sizes.isEmpty()) return null
        val segs = HechimaNative.convertConstrained(reading, sizes.joinToString(","), MAX_CANDIDATES)
        if (segs.isEmpty()) return null
        return BunsetsuResult(
            readings = segs.map { it.key },
            candidates = segs.map { withKanaFallback(it, MAX_CANDIDATES) },
        )
    }

    /// 表記 → よみ（Mozc の逆変換。文節の key を繋ぐ）。逆変換できなければ null。
    ///
    /// ★`hechima_reconvert` は「逆変換で求めたよみを**通常変換した**」結果を返し、繋いだよみを通常変換に
    ///   入れ直すと同じ結果になる（editor-mock で 10 例を実測）。なので再変換は**よみだけ取って**いつもの
    ///   [convertBunsetsu] に入れる（新しい経路を作らない）
    suspend fun reverseReading(surface: String): String? {
        if (!ready || surface.isEmpty()) return null
        val yomi = HechimaNative.reconvert(surface, 1).joinToString("") { it.key }
        return yomi.ifEmpty { null }
    }

    // MARK: - 学習

    /// 確定した文節列をまるごと学習する。
    ///
    /// ★**文全体を 1 回で渡すのが正しい**。Mozc は変換を再現して各文節を表示値の一致で
    /// 確定する（= Mozc 自身の候補選択学習 + 文節境界学習）ので、1 ペアずつ渡すと
    /// 文節境界が学習されない。all-or-nothing なので誤学習もしない。
    open suspend fun recordLearning(readings: List<String>, surfaces: List<String>) {
        if (!ready || readings.isEmpty() || readings.size != surfaces.size) return
        val kana = readings.joinToString("")
        val sizes = readings.joinToString(",") { it.codePointCount(0, it.length).toString() }
        val values = surfaces.joinToString("\t")
        val rc = HechimaNative.learn(kana, sizes, values)
        if (rc != 0) {
            android.util.Log.w("JapaneseConverter", "mozc learn rc=$rc for '$kana'")
        }
    }

    /// 学習を全部消す。
    suspend fun clearLearning(): Boolean = ready && HechimaNative.clearHistory()
}
