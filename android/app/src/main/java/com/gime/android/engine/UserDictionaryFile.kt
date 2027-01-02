package com.gime.android.engine

import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.Charset

/// ユーザー辞書のテキスト（TSV）を読む。1 行 = `よみ<TAB>語<TAB>品詞[<TAB>コメント]`。
///
/// Google 日本語入力 / Mozc の書き出しの形。品詞は Mozc の名前（名詞・固有名詞・動詞一段…）で、
/// 無い・知らない名前（Gboard の書き出しは 3 列目が `ja-JP`）は名詞にする。
/// 空行と `#` で始まる行は飛ばす。よみの正規化・検証と重複の判定はエンジンの仕事（ここではしない）。
object UserDictionaryFile {

    /// 読んだ 1 語。[line] はファイルの行番号（1 始まり。読めなかった行を伝えるのに使う）
    data class Entry(val line: Int, val reading: String, val word: String, val pos: Int)

    /// [malformed] = 列が足りないなど、語として読めなかった行の番号
    data class Parsed(val entries: List<Entry>, val malformed: List<Int>)

    private const val NOUN = 1

    /// Mozc の品詞の名前。並びが `UserDictionary.PosType` の値（1 = 名詞 …）
    private val POS_NAMES = listOf(
        "品詞なし", "名詞", "短縮よみ", "サジェストのみ", "固有名詞", "人名", "姓", "名", "組織", "地名",
        "名詞サ変", "名詞形動", "数", "アルファベット", "記号", "顔文字", "副詞", "連体詞", "接続詞", "感動詞",
        "接頭語", "助数詞", "接尾一般", "接尾人名", "接尾地名", "動詞ワ行五段", "動詞カ行五段", "動詞サ行五段",
        "動詞タ行五段", "動詞ナ行五段", "動詞マ行五段", "動詞ラ行五段", "動詞ガ行五段", "動詞バ行五段",
        "動詞ハ行四段", "動詞一段", "動詞カ変", "動詞サ変", "動詞ザ変", "動詞ラ変", "形容詞", "終助詞",
        "句読点", "独立語", "抑制単語",
    )

    /// 品詞の名前 → Mozc の値。知らない名前は名詞
    fun posOf(name: String): Int = POS_NAMES.indexOf(name.trim()).takeIf { it > 0 } ?: NOUN

    /// Mozc の値 → 品詞の名前（動詞など、追加フォームの選択肢に無い品詞の表示に使う）
    fun posName(pos: Int): String? = POS_NAMES.getOrNull(pos)

    fun parse(bytes: ByteArray): Parsed = parse(decode(bytes))

    fun parse(text: String): Parsed {
        val entries = mutableListOf<Entry>()
        val malformed = mutableListOf<Int>()
        text.removePrefix("\uFEFF").lineSequence().forEachIndexed { i, line ->
            if (line.isBlank() || line.startsWith("#")) return@forEachIndexed
            val cols = line.split('\t')
            val reading = cols[0].trim()
            val word = cols.getOrElse(1) { "" }.trim()
            if (reading.isEmpty() || word.isEmpty()) {
                malformed += i + 1
            } else {
                entries += Entry(i + 1, reading, word, posOf(cols.getOrElse(2) { "" }))
            }
        }
        return Parsed(entries, malformed)
    }

    /// エンジンの一括登録に渡す形（`よみ<TAB>語<TAB>品詞の値` を改行で区切る）
    fun toEngineTsv(entries: List<Entry>): String =
        entries.joinToString("") { "${it.reading}\t${it.word}\t${it.pos}\n" }

    /// UTF-8 → だめなら Shift_JIS。UTF-16 は BOM があるときだけ（MS-IME の書き出し）
    private fun decode(bytes: ByteArray): String {
        fun startsWith(vararg b: Int) =
            bytes.size >= b.size && b.indices.all { bytes[it] == b[it].toByte() }
        if (startsWith(0xFF, 0xFE) || startsWith(0xFE, 0xFF)) return String(bytes, Charsets.UTF_16)
        return try {
            Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
        } catch (_: CharacterCodingException) {
            String(bytes, Charset.forName("windows-31j"))
        }
    }
}
