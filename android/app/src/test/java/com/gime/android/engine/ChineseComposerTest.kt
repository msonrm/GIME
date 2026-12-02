package com.gime.android.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChineseComposerTest {

    private val engine = FakePinyinEngine()
    private val c = ChineseComposer(engine)

    /// 表の中の位置を引く（声母表 / 韵母表）
    private fun posOf(table: Array<Array<String?>>, s: String): Pair<Int, Int> {
        for ((row, cells) in table.withIndex()) {
            val col = cells.indexOf(s)
            if (col >= 0) return row to col
        }
        error("表に無い: $s")
    }

    private fun initial(s: String) = posOf(Shuangpin.INITIALS, s).let { (r, col) -> c.strike(r, col) }
    private fun final(s: String) = posOf(Shuangpin.FINALS, s).let { (r, col) -> c.strike(r, col) }

    /// 「声母 韵母 声母 韵母 …」を打つ
    private fun type(vararg parts: String) {
        parts.forEachIndexed { i, p -> if (i % 2 == 0) initial(p) else final(p) }
    }

    @Test
    fun 你好を打って確定する() {
        type("n", "i", "h", "ao")
        assertEquals("ni'hao", c.spelling)
        assertEquals("ni'hao", c.composingText)
        assertEquals("你好", c.candidates[0])
        assertEquals("你好", c.commitSelected())
        assertFalse(c.isComposing)
        assertEquals(1, engine.flushCount)
    }

    @Test
    fun 打ちかけの声母も入力欄に出る() {
        type("n", "i", "h")
        assertEquals("ni'h", c.composingText)
        assertTrue(c.expectingFinal)
        assertEquals("ni", c.spelling)  // 声母はエンジンに渡さない
    }

    @Test
    fun 零声母は字が出ないが韵母待ちになる() {
        initial(Shuangpin.ZERO)
        assertEquals("", c.composingText)
        assertTrue(c.isComposing)
        assertTrue(c.expectingFinal)
        final("i")
        assertEquals("yi", c.spelling)
    }

    @Test
    fun 組めない韵母は空振りで韵母待ちのまま() {
        initial("b")
        assertEquals(ChineseComposer.StrikeResult.Ignored, final("ü"))
        assertTrue(c.expectingFinal)
        assertEquals("b", c.composingText)
        assertFalse(c.canRefine)
    }

    @Test
    fun 部分確定のあと打ち足してから戻すと_打ち足した方から戻る() {
        type("t", "a", "m", "en", "z", "ai")
        assertEquals("他们在", c.candidates[0])
        // 候補: [0] 他们在 [1] 他们 [2] 她们 …
        c.moveSelection(2)
        assertEquals("她们", c.candidates[c.selectedIndex])
        assertNull(c.commitSelected())
        assertEquals(2, c.fixedLen)
        assertEquals("她们zai", c.composingText)
        assertEquals("在", c.candidates[0])

        type("x", "üe")
        assertEquals("她们zai'xue", c.composingText)

        // 戻す: 韵母 → 声母 → 部分確定 の順（★先に確定した 她们 から戻らない）
        assertTrue(c.backspace())
        assertEquals("她们zai'x", c.composingText)
        assertEquals(2, c.fixedLen)
        assertTrue(c.backspace())
        assertEquals("她们zai", c.composingText)
        assertTrue(c.backspace())
        assertEquals("ta'men'zai", c.composingText)
        assertEquals(0, c.fixedLen)
    }

    @Test
    fun 全部戻したら打ちかけが無くなり_その次は_false() {
        type("n", "i")
        assertTrue(c.backspace())
        assertTrue(c.backspace())
        assertFalse(c.isComposing)
        assertFalse(c.backspace())
    }

    @Test
    fun 同時押しで声母を打ち直す() {
        // 中立で X = 零声母 → 後から ← が来て b に
        val (r0, col) = posOf(Shuangpin.INITIALS, Shuangpin.ZERO)
        c.strike(r0, col)
        assertTrue(c.refineLastStrike(1, col))
        assertEquals("b", c.pendingInitial)
    }

    @Test
    fun 同時押しで韵母を打ち直しても部分確定は残る() {
        type("t", "a", "m", "en", "z", "ai")
        c.moveSelection(2)  // 她们
        assertNull(c.commitSelected())
        type("z", "a")      // 中立 X = a
        assertEquals("她们zai'za", c.composingText)
        // 後から ← が来て ai に打ち直す（リセットして引き直し、她们 を選び直す）
        assertTrue(c.refineLastStrike(1, 0))
        assertEquals("她们zai'zai", c.composingText)
        assertEquals(2, c.fixedLen)
    }

    @Test
    fun 綴りが長すぎたら前の文を確定して新しく始める() {
        var committed: String? = null
        repeat(20) {
            initial("zh")
            val r = final("ong")
            if (r is ChineseComposer.StrikeResult.Overflowed) committed = r.committed
        }
        // zhong = 5 字 + 区切り。7 音節（41 字）で上限 40 を超える
        assertEquals("中".repeat(6), committed?.take(6))
        assertTrue(c.spelling.length <= ChineseComposer.MAX_SPELLING)
        assertTrue(c.isComposing)
    }

    @Test
    fun 声母だけで全部確定すると空文字() {
        initial("n")
        assertEquals("", c.commitAll())
        assertFalse(c.isComposing)
    }

    @Test
    fun 候補のページ() {
        type("n", "i")
        // [0] 你 [1] 你 [2] 泥 —— 1 ページに収まる
        assertEquals(1, c.pageCount)
        c.moveSelection(-1)
        assertEquals(c.candidates.size - 1, c.selectedIndex)
        c.movePage(1)
        assertEquals(0, c.selectedIndex)
    }
}
