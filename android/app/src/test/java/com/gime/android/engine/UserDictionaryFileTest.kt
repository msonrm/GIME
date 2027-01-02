package com.gime.android.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.Charset

class UserDictionaryFileTest {

    @Test
    fun `よみ・語・品詞の TSV を読む`() {
        val p = UserDictionaryFile.parse("えーあい\tAI\t名詞\nかける\t翔ける\t動詞一段\tコメント\n")
        assertEquals(
            listOf(
                UserDictionaryFile.Entry(1, "えーあい", "AI", 1),
                UserDictionaryFile.Entry(2, "かける", "翔ける", 35),
            ),
            p.entries,
        )
        assertTrue(p.malformed.isEmpty())
    }

    /// 語の中の空白や記号はそのまま（`Kis-My-Ft2`・`Hey! Say! JUMP`・`C#`）
    @Test
    fun `語の中の空白と記号を保つ`() {
        val p = UserDictionaryFile.parse("じゃんぷ\tHey! Say! JUMP\t名詞\nしーしゃーぷ\tC#\t名詞")
        assertEquals(listOf("Hey! Say! JUMP", "C#"), p.entries.map { it.word })
    }

    @Test
    fun `空行とコメントは飛ばし、読めない行は番号で返す`() {
        val p = UserDictionaryFile.parse("# 見出し\n\nよみだけ\nよみ\t\t名詞\nあ\tい\n")
        assertEquals(listOf(UserDictionaryFile.Entry(5, "あ", "い", 1)), p.entries)
        assertEquals(listOf(3, 4), p.malformed)
    }

    @Test
    fun `改行が CRLF でも BOM 付きでも同じ`() {
        val p = UserDictionaryFile.parse("\uFEFFよみ\t語\t地名\r\nあ\tい\t名詞\r\n".toByteArray())
        assertEquals(
            listOf(UserDictionaryFile.Entry(1, "よみ", "語", 9), UserDictionaryFile.Entry(2, "あ", "い", 1)),
            p.entries,
        )
    }

    @Test
    fun `知らない品詞は名詞（Gboard は 3 列目が言語）`() {
        val p = UserDictionaryFile.parse("# Gboard Dictionary version:1\nよみ\t語\tja-JP\n")
        assertEquals(1, p.entries.single().pos)
    }

    @Test
    fun `UTF-16 と Shift_JIS も読む`() {
        val text = "よみ\t漢字\t固有名詞\n"
        val want = listOf(UserDictionaryFile.Entry(1, "よみ", "漢字", 4))
        assertEquals(want, UserDictionaryFile.parse(text.toByteArray(Charsets.UTF_16)).entries)
        assertEquals(want, UserDictionaryFile.parse(("\uFEFF" + text).toByteArray(Charsets.UTF_16LE)).entries)
        assertEquals(want, UserDictionaryFile.parse(text.toByteArray(Charset.forName("windows-31j"))).entries)
    }

    /// Mozc の `user_dictionary_storage.proto` の値と照らす（並びが 1 つずれると全部の品詞が化ける）
    @Test
    fun `品詞の値は Mozc の PosType と同じ`() {
        val want = mapOf("名詞" to 1, "固有名詞" to 4, "名" to 7, "名詞サ変" to 10, "顔文字" to 15, "接頭語" to 20,
            "動詞ワ行五段" to 25, "動詞一段" to 35, "形容詞" to 40, "抑制単語" to 44)
        for ((name, value) in want) {
            assertEquals(name, value, UserDictionaryFile.posOf(name))
            assertEquals(name, UserDictionaryFile.posName(value))
        }
    }

    @Test
    fun `エンジンに渡す形`() {
        val p = UserDictionaryFile.parse("あ\tい\t地名\nう\tえ\n")
        assertEquals("あ\tい\t9\nう\tえ\t1\n", UserDictionaryFile.toEngineTsv(p.entries))
    }
}
