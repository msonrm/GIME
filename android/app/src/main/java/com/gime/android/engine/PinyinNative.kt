package com.gime.android.engine

import android.content.Context
import java.io.File

/// ピンイン → 漢字の変換エンジンの境界。実体は [PinyinNative]（AOSP PinyinIME の JNI）で、
/// テストでは偽物に差し替える（`ChineseComposer` はこの面だけを使う）。
///
/// エンジンは**状態を持つ**（直近の探索・部分確定）。呼び出しはすべて同じスレッドから行うこと
/// （GIME では入力イベントのスレッド。PinyinIME は 1 回の探索が数 ms なので非同期にしない）。
interface PinyinEngine {
    /// 変換できる状態か（.so と辞書が読めたか）
    val isReady: Boolean

    /// 探索をまっさらにする（部分確定も捨てる）
    fun resetSearch()

    /// 綴り（`ni'hao`）で探索する。戻り値 = 候補数。
    /// ★リセットしない —— 前回の綴りを**伸ばしただけ**なら部分確定が保たれる。
    ///   ★**縮めるときは先に [resetSearch]**（しないと古い結果が残る。開発機で確認済み）
    fun search(sps: String): Int

    /// 候補 [start, start + count)。候補 0 は**常に文全体**（部分確定した字も含む）
    fun candidates(start: Int, count: Int): List<String>

    /// 候補を選んで先頭から確定する。戻り値 = 選んだ後の候補数（全部確定したら 1）
    fun choose(id: Int): Int

    /// 直前の [choose] を取り消す。戻り値 = 候補数
    fun cancelLastChoice(): Int

    /// 確定した字数（＝音節数）
    fun fixedLen(): Int

    /// 学習（ユーザー辞書）をファイルに書く。学習は文全体を確定し終えたときに入る
    fun flush()
}

/// libgime_pinyin.so（AOSP PinyinIME + labo の `pinyin-native/jni/gime_pinyin_jni.cc`）への JNI 束ね。
///
/// .so と辞書は git に入れず、`android/scripts/build-pinyin-native.sh` が毎回ソースから焼いて
/// `jniLibs/<abi>/` と `assets/pinyin/` に置く。**無ければ中国語のモードを出さないだけ**で、
/// ほかのモードは動く（`build-pinyin-native.sh` を回さずにビルドしたとき）。
///
/// ★PinyinIME は**プロセスに辞書を 1 つしか開けない**（C++ の大域変数 1 つ）。簡体と注音は
///   [engine] が返す別々の窓口から使い、窓口は呼ばれたときに自分の辞書が開いていなければ開き直す
///   （モードを切り替えたときだけ起きる。学習は閉じる前にファイルへ書く）。
object PinyinNative {

    /// 辞書。学習（ユーザー辞書）も辞書ごとに別のファイル
    enum class Dict(val asset: String, val userFile: String) {
        /// 簡体（AOSP + HanLP + 補足）
        SIMPLIFIED("pinyin/dict_pinyin.dat", "pinyin_user.dat"),
        /// 注音・繁體（小麥注音のデータ）
        ZHUYIN("pinyin/dict_zhuyin.dat", "zhuyin_user.dat"),
    }

    /// 注音の候補を並べ替える字の声調の表（assets）
    private const val ZHUYIN_TONES_ASSET = "pinyin/zhuyin_tones.tsv"

    /// .so がロードできたか
    @Volatile
    var loaded: Boolean = false
        private set

    init {
        try {
            System.loadLibrary("gime_pinyin")
            loaded = true
        } catch (_: Throwable) {
            loaded = false
        }
    }

    /// 写し終えた辞書のパス（辞書ファイル, 学習のファイル）
    private val paths = mutableMapOf<Dict, Pair<String, String>>()

    /// いま開いている辞書
    private var current: Dict? = null

    /// その辞書のモードを出せるか（.so があり、辞書が APK に入っている）。辞書は開かない
    fun isAvailable(context: Context, dict: Dict): Boolean {
        if (!loaded) return false
        return try {
            context.assets.open(dict.asset).close()
            true
        } catch (_: Throwable) {
            false
        }
    }

    /// 辞書を使える状態にする（開くのは最初に使われたとき）。★PinyinIME はファイルのパスで開くので、
    /// assets から内部ストレージへ写す（アプリを入れ直したときだけ写し直す）。IO スレッドで呼ぶこと
    fun prepare(context: Context, dict: Dict): Boolean {
        if (!loaded) return false
        return try {
            val dir = File(context.noBackupFilesDir, "pinyin").apply { mkdirs() }
            val name = dict.asset.substringAfterLast('/')
            val file = File(dir, name)
            val installed = context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
            if (!file.exists() || file.lastModified() < installed) {
                val tmp = File(dir, "$name.tmp")
                context.assets.open(dict.asset).use { input -> tmp.outputStream().use { input.copyTo(it) } }
                if (!tmp.renameTo(file)) return false
            }
            synchronized(this) { paths[dict] = file.path to File(dir, dict.userFile).path }
            true
        } catch (_: Throwable) {
            false
        }
    }

    /// 注音の字の声調の表（字 → {綴り+声調}）。無ければ null（並べ替えをしないだけ）
    fun loadZhuyinTones(context: Context): Map<Char, Set<String>>? = try {
        context.assets.open(ZHUYIN_TONES_ASSET).bufferedReader().useLines { lines ->
            lines.mapNotNull { line ->
                val tab = line.indexOf('\t')
                if (tab != 1) null else line[0] to line.substring(2).split(' ').toSet()
            }.toMap()
        }
    } catch (_: Throwable) {
        null
    }

    /// 自分の辞書が開いていなければ開き直す（呼び元が this で同期していること）
    private fun ensure(dict: Dict): Boolean {
        if (current == dict) return true
        val p = paths[dict] ?: return false
        if (current != null) {
            nativeFlush()  // 前の辞書の学習を書いてから閉じる
            nativeClose()
            current = null
        }
        if (nativeOpen(p.first, p.second)) current = dict
        return current == dict
    }

    /// その辞書の窓口。呼び出しは全部この object で直列化する
    fun engine(dict: Dict): PinyinEngine = object : PinyinEngine {
        override val isReady: Boolean get() = synchronized(this@PinyinNative) { paths.containsKey(dict) }

        override fun resetSearch() = synchronized(this@PinyinNative) {
            if (current == dict) nativeResetSearch()
        }

        override fun search(sps: String): Int = synchronized(this@PinyinNative) {
            if (ensure(dict)) nativeSearch(sps) else 0
        }

        override fun candidates(start: Int, count: Int): List<String> = synchronized(this@PinyinNative) {
            if (ensure(dict)) nativeCandidates(start, count).toList() else emptyList()
        }

        override fun choose(id: Int): Int = synchronized(this@PinyinNative) {
            if (ensure(dict)) nativeChoose(id) else 0
        }

        override fun cancelLastChoice(): Int = synchronized(this@PinyinNative) {
            if (ensure(dict)) nativeCancelLastChoice() else 0
        }

        override fun fixedLen(): Int = synchronized(this@PinyinNative) {
            if (current == dict) nativeFixedLen() else 0
        }

        override fun flush() = synchronized(this@PinyinNative) {
            if (current == dict) nativeFlush()
        }
    }

    // MARK: - native（gime_pinyin_jni.cc）

    private external fun nativeOpen(sysDict: String, userDict: String): Boolean
    private external fun nativeClose()
    private external fun nativeSearch(sps: String): Int
    private external fun nativeResetSearch()
    private external fun nativeCandidates(start: Int, count: Int): Array<String>
    private external fun nativeChoose(id: Int): Int
    private external fun nativeCancelLastChoice(): Int
    private external fun nativeFixedLen(): Int
    private external fun nativeSplStart(): IntArray
    private external fun nativeFlush(): Boolean
}
