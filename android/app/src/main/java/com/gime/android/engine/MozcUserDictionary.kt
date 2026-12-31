package com.gime.android.engine

import android.content.Context
import com.gime.android.R
import com.gime.android.learn.DatabaseProvider
import com.gime.android.learn.UserWord
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/// Mozc のユーザー辞書。実体は `libhechima.so` の `user_dictionary.db`。
///
/// 一覧・追加・削除は [HechimaNative] の dict API をそのまま使う（直列化もあちら側）。
/// この object が持っているのは **品詞の選択肢**と、**旧 Room からの一度きりの移行**だけ。
object MozcUserDictionary {

    /// UI に並べる品詞（表示する文言 → Mozc へ渡す値）。文言は端末の言語で変わる。
    /// 値は Mozc の `UserDictionary.PosType`
    /// （`protocol/user_dictionary_storage.proto`）。
    val POS_CHOICES: List<Pair<Int, Int>> = listOf(
        R.string.pos_noun to 1,
        R.string.pos_abbreviation to 2,
        R.string.pos_proper_noun to 4,
        R.string.pos_person to 5,
        R.string.pos_family_name to 6,
        R.string.pos_given_name to 7,
        R.string.pos_organization to 8,
        R.string.pos_place to 9,
        R.string.pos_sahen_noun to 10,
        R.string.pos_number to 12,
        R.string.pos_alphabet to 13,
        R.string.pos_symbol to 14,
        R.string.pos_emoticon to 15,
        R.string.pos_adverb to 16,
        R.string.pos_prenoun_adjectival to 17,
        R.string.pos_conjunction to 18,
        R.string.pos_interjection to 19,
        R.string.pos_prefix to 20,
    )

    /// 品詞の表示名（文字列リソースの ID）
    fun posLabel(pos: Int): Int =
        POS_CHOICES.firstOrNull { it.second == pos }?.first ?: R.string.pos_noun

    private const val PREFS = "hechima_migration"
    private const val KEY_DONE = "user_dict_migrated"

    /// 移行の直列化。IME とアプリの画面が同時に立ち上がると両方から呼ばれる。
    /// 1 つずつ通さないと、同じ語が 2 回登録される（Mozc の登録は重複を弾かない）
    private val migrationLock = Mutex()

    /// 旧エンジン（KazumaProject）時代に Room へ登録されたユーザー辞書を、
    /// **一度だけ** Mozc 側へ流し込む。戻り値 = 移した語数。
    ///
    /// Room から消すのは **Mozc に入ったことを確かめた語だけ**。
    /// - よみを Mozc が受け付けない語（漢字を含むよみなど。旧実装では通っていた）は
    ///   Room に残し、辞書の画面で直せるようにする（[leftovers]）
    /// - 保存に失敗したなど、次は入るかもしれない語があれば、次の起動でもう一度試す
    ///
    /// ★品詞は素直には移らない。旧実装の `posIndex` は KazumaProject 独自の並びで、
    /// Mozc の PosType とは体系が違う。対応が明らかなものだけ写し、
    /// 残りは名詞に倒す（ユーザー辞書の語はほとんど名詞なので実害は小さい）。
    ///
    /// 旧エンジンの学習履歴は移さない（読みと語の対ごとのスコアで、Mozc の学習とは形が違う）。
    suspend fun migrateFromLegacyRoom(context: Context): Int = migrationLock.withLock {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.getBoolean(KEY_DONE, false)) return@withLock 0
        try {
            // 画面を閉じても途中で切らない（「登録した」と「Room から消した」の間で止めない）
            withContext(NonCancellable) {
                val db = DatabaseProvider.get(context)
                val dao = db.userWordDao()
                // 前回の途中でプロセスが落ちた場合に備え、もう入っている語は登録し直さない
                val existing = HechimaNative.dictList().map { it.reading to it.word }.toSet()
                var moved = 0
                var retry = false
                for (w in dao.all()) {
                    val result = if ((w.reading to w.word) in existing) {
                        HechimaNative.DictAddResult.ADDED
                    } else {
                        HechimaNative.dictAddResult(w.reading, w.word, legacyPosToMozc(w.posIndex))
                    }
                    when (result) {
                        HechimaNative.DictAddResult.ADDED -> {
                            dao.deleteById(w.id)
                            moved++
                        }
                        HechimaNative.DictAddResult.INVALID_READING -> Unit
                        HechimaNative.DictAddResult.FAILED -> retry = true
                    }
                }
                if (!retry) {
                    db.learnDao().deleteAll()
                    prefs.edit().putBoolean(KEY_DONE, true).apply()
                }
                if (moved > 0) {
                    android.util.Log.i("MozcUserDictionary", "旧ユーザー辞書から $moved 語を移行した")
                }
                moved
            }
        } catch (t: Throwable) {
            android.util.Log.w("MozcUserDictionary", "ユーザー辞書の移行に失敗", t)
            0
        }
    }

    /// 旧ユーザー辞書のうち、よみを Mozc が受け付けず移せなかった語。
    /// 移行が済むまでは空（移している途中の語を「移せなかった」と出さない）
    suspend fun leftovers(context: Context): List<UserWord> = migrationLock.withLock {
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.getBoolean(KEY_DONE, false)) return@withLock emptyList()
        try {
            DatabaseProvider.get(context).userWordDao().all()
        } catch (t: Throwable) {
            android.util.Log.w("MozcUserDictionary", "旧ユーザー辞書を読めない", t)
            emptyList()
        }
    }

    /// 移せなかった語を片付ける（よみを直して登録し直したあと・要らないと言われたとき）
    suspend fun discardLeftover(context: Context, word: UserWord) {
        try {
            DatabaseProvider.get(context).userWordDao().deleteById(word.id)
        } catch (t: Throwable) {
            android.util.Log.w("MozcUserDictionary", "旧ユーザー辞書から消せない", t)
        }
    }

    /// 旧 `posIndex`（名詞/動詞/形容詞/副詞/助動詞/助詞/感動詞/接続詞/接頭詞/記号/連体詞/その他）
    /// → Mozc の PosType。対応が明らかなものだけ。
    private fun legacyPosToMozc(posIndex: Int): Int = when (posIndex) {
        3 -> 16   // 副詞   → ADVERB
        6 -> 19   // 感動詞 → INTERJECTION
        7 -> 18   // 接続詞 → CONJUNCTION
        8 -> 20   // 接頭詞 → PREFIX
        9 -> 14   // 記号   → SYMBOL
        10 -> 17  // 連体詞 → PRENOUN_ADJECTIVAL
        else -> 1 // 名詞（動詞・形容詞等は Mozc 側が活用型まで要求するので倒す）
    }
}
