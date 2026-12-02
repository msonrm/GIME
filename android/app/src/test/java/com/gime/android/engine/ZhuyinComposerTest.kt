package com.gime.android.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/// 注音（繁體）の打ちかけ: 声母 → 韵母 → 声調の 3 打。変換は偽のエンジン（語彙は簡体だが仕組みは同じ）
class ZhuyinComposerTest {

    private val engine = FakePinyinEngine()

    /// 字の声調（偽物）: 你 = 第三声、泥 = 第二声、好 = 第三声、号 = 第四声
    private val tones: Map<Char, Set<String>> = mapOf(
        '你' to setOf("ni3"), '泥' to setOf("ni2"),
        '好' to setOf("hao3"), '号' to setOf("hao4"),
    )
    private val c = ChineseComposer(engine, zhuyin = true, tones = tones)

    private fun posOf(table: Array<Array<String?>>, s: String): Pair<Int, Int> {
        for ((row, cells) in table.withIndex()) {
            val col = cells.indexOf(s)
            if (col >= 0) return row to col
        }
        error("表に無い: $s")
    }

    private fun initial(s: String) = posOf(Shuangpin.INITIALS, s).let { (r, col) -> c.strike(r, col) }
    private fun final(s: String) = posOf(Shuangpin.FINALS, s).let { (r, col) -> c.strike(r, col) }

    /// 「声母 韵母 声調」を 1 音節ずつ打つ
    private fun syllable(initial: String, final: String, tone: Int) {
        initial(initial)
        final(final)
        c.strikeTone(tone)
    }

    @Test
    fun 声母_韵母_声調の_3_打で_1_音節() {
        initial("n")
        assertEquals("ㄋ", c.composingText)
        final("i")
        assertEquals("ㄋㄧ", c.composingText)
        assertTrue(c.expectingTone)
        assertEquals("", c.spelling)  // 声調を打つまでエンジンに渡さない
        c.strikeTone(3)
        assertEquals("ㄋㄧˇ", c.composingText)
        syllable("h", "ao", 3)
        assertEquals("ㄋㄧˇㄏㄠˇ", c.composingText)
        assertEquals("ni'hao", c.spelling)
        assertEquals("你好", c.candidates[0])
        assertEquals("你好", c.commitSelected())
        assertFalse(c.isComposing)
    }

    @Test
    fun 第一声は書かない_軽声は点() {
        syllable("m", "a", 1)
        assertEquals("ㄇㄚ", c.composingText)
        syllable("m", "a", 5)
        assertEquals("ㄇㄚㄇㄚ˙", c.composingText)
    }

    @Test
    fun 声調待ちのあいだ表の打鍵は空振り() {
        initial("n")
        final("i")
        assertEquals(ChineseComposer.StrikeResult.Ignored, c.strike(1, 0))
        assertTrue(c.expectingTone)
    }

    @Test
    fun 戻すのは声調_韵母_声母の順() {
        syllable("n", "i", 3)
        assertTrue(c.backspace())
        assertEquals("ㄋㄧ", c.composingText)
        assertTrue(c.expectingTone)
        assertTrue(c.backspace())
        assertEquals("ㄋ", c.composingText)
        assertTrue(c.expectingFinal)
        assertTrue(c.backspace())
        assertFalse(c.isComposing)
    }

    @Test
    fun 打った声調と合う候補が前に来る() {
        // エンジンの並び: [0] 你（文全体）[1] 你 [2] 泥。第二声なら 泥 が先頭
        syllable("n", "i", 2)
        assertEquals("泥", c.candidates[0])
        assertEquals("泥", c.commitSelected())
    }

    @Test
    fun 声調が合えばエンジンの並びのまま() {
        syllable("n", "i", 3)
        assertEquals(listOf("你", "你", "泥"), c.candidates)
    }

    @Test
    fun 注音では_y_w_を打てない() {
        val (r, col) = posOf(Shuangpin.INITIALS, "y")
        assertEquals(ChineseComposer.StrikeResult.Ignored, c.strike(r, col))
    }

    @Test
    fun ㄓ_ㄗ_は空韵で打つ() {
        syllable("z", Shuangpin.EMPTY_RHYME, 4)
        assertEquals("zi", c.spelling)
        assertEquals("ㄗˋ", c.composingText)
    }

    @Test
    fun 声調待ちのあいだ韵母を打ち直せる() {
        initial("n")
        val (r0, col) = posOf(Shuangpin.FINALS, "a")
        c.strike(r0, col)
        assertEquals("ㄋㄚ", c.composingText)
        // 後から → が来て i に（中立 X = a → → + X = i）
        assertTrue(c.refineLastStrike(3, col))
        assertEquals("ㄋㄧ", c.composingText)
        assertTrue(c.expectingTone)
    }
}
