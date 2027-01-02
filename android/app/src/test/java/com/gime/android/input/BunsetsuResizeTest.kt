package com.gime.android.input

import com.gime.android.engine.JapaneseConverter
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/// 変換中の RT+LS←→（文節の伸縮）。生のボタン列を流して、入力欄の字と文節の区切りを見る。
/// 変換は偽物: 「いうえお」を 2 字 + 残りに割り、候補は「よみ+1」「よみ+2」「よみ」の 3 つ
class BunsetsuResizeTest {
    private val engine = FakeConverter()
    private val h = Harness()
    private val m get() = h.manager

    private class FakeConverter : JapaneseConverter() {
        @Volatile var slow = 0L
        @Volatile var learned: Pair<List<String>, List<String>>? = null
        override val isReady get() = true

        private fun result(readings: List<String>) = BunsetsuResult(
            readings = readings,
            candidates = readings.map { r -> listOf(r + "1", r + "2", r).map { Candidate(it, r, 0) } },
        )

        override suspend fun convertBunsetsu(reading: String, nPerBunsetsu: Int) =
            result(listOf(reading.take(2), reading.drop(2)).filter { it.isNotEmpty() })

        override suspend fun convertWithSizes(reading: String, sizes: List<Int>): BunsetsuResult? {
            delay(slow)
            var pos = 0
            val out = sizes.map { n -> reading.substring(pos, pos + n).also { pos += n } }
            return result((out + reading.substring(pos)).filter { it.isNotEmpty() })
        }

        override suspend fun recordLearning(readings: List<String>, surfaces: List<String>) {
            learned = readings to surfaces
        }
    }

    private fun step(key: String, vararg names: String) =
        h.apply(JsonObject(mapOf(key to JsonArray(names.map { JsonPrimitive(it) }))), key)
    private fun tap(vararg names: String) = step("tap", *names)

    private fun waitFor(what: String, cond: () -> Boolean) {
        val end = System.nanoTime() + 3_000_000_000
        while (!cond()) {
            assertTrue("$what にならない: ${m.bunsetsuReadings} / ${h.text}", System.nanoTime() < end)
            Thread.sleep(2)
        }
    }

    /// 打ちかけ「いうえお」（あ行 = 十字なし + フェイスボタン）を変換した状態から始める
    @Before
    fun convert() {
        m.japaneseConverter = engine
        m.coroutineScope = CoroutineScope(Dispatchers.Unconfined)
        for (b in listOf("x", "y", "b", "a")) tap(b)
        assertEquals("いうえお", m.hiraganaBuffer)
        tap("lsDown")
        waitFor("変換") { m.isConverting }
        assertEquals(listOf("いう", "えお"), m.bunsetsuReadings)
    }

    @Test
    fun stretchAndShrink() {
        step("press", "rt")
        tap("lsRight")
        waitFor("伸ばす") { m.bunsetsuReadings == listOf("いうえ", "お") }
        waitFor("字に反映") { h.text.toString() == "いうえ1お1" }
        tap("lsLeft"); waitFor("縮める") { m.bunsetsuReadings == listOf("いう", "えお") }
        tap("lsLeft"); waitFor("もう 1 字縮める") { m.bunsetsuReadings == listOf("い", "うえお") }
        waitFor("字に反映") { h.text.toString() == "い1うえお1" }
    }

    /// ★RT を離しても「ん」が出て変換が確定しない
    @Test
    fun releasingRtInsertsNothing() {
        step("press", "rt")
        tap("lsRight")
        waitFor("伸ばす") { h.text.toString() == "いうえ1お1" }
        step("release", "rt")
        assertEquals("いうえ1お1", h.text.toString())
        assertTrue(m.isConverting)
        assertEquals("範囲選択に化けない", emptyList<String>(), h.log.filter { it.startsWith("sel") })
    }

    /// 手前の文節で選んだ候補は残る。確定すると、切り直した区切りで学習する
    @Test
    fun keepsEarlierChoiceAndLearnsNewBoundary() {
        tap("lsDown")                       // 1 つ目の文節 = 2 番目の候補
        tap("lsRight")                      // RT なし = 文節の移動
        assertEquals(1, m.focusedBunsetsuIndex)
        step("press", "rt")
        tap("lsLeft")
        waitFor("縮める") { h.text.toString() == "いう2え1お1" }
        assertEquals(1, m.focusedBunsetsuIndex)
        step("release", "rt")
        tap("l3")
        waitFor("学習") { engine.learned != null }
        assertEquals(listOf("いう", "え", "お") to listOf("いう2", "え1", "お1"), engine.learned)
    }

    /// 変換が遅くても、続けて倒した分が抜けない
    @Test
    fun rapidFlicksAreQueued() {
        engine.slow = 40
        step("press", "rt")
        tap("lsRight"); tap("lsRight"); tap("lsLeft")
        waitFor("3 回分") { m.bunsetsuReadings == listOf("いうえ", "お") && h.log.size >= 4 }
        Thread.sleep(150)
        assertEquals(listOf("いうえ", "お"), m.bunsetsuReadings)
        assertEquals("いうえ1お1", h.text.toString())
    }

    /// 変換し直している間に確定したら、古い結果で書き換えない
    @Test
    fun commitWhileResizing() {
        engine.slow = 60
        step("press", "rt")
        tap("lsRight")
        tap("l3")
        Thread.sleep(150)
        assertEquals("いう1えお1", h.text.toString())
        assertTrue(!m.isConverting)
    }

    @Test
    fun sizes() {
        val r = listOf("きょうは", "いしゃに", "いく")
        assertEquals(listOf(5), resizedBunsetsuSizes(r, 0, 1))
        assertEquals(listOf(4, 3), resizedBunsetsuSizes(r, 1, -1))
        assertNull("文の端は越えない", resizedBunsetsuSizes(r, 2, 1))
        assertNull("0 字にはしない", resizedBunsetsuSizes(listOf("い", "く"), 0, -1))
        assertNull(resizedBunsetsuSizes(emptyList(), 0, 1))
    }
}
