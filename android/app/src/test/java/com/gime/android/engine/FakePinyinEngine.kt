package com.gime.android.engine

/// テスト用の偽の PinyinIME。小さな語彙で、本物と同じ「候補 0 = 文全体・候補 1 以降 = 確定済みの
/// 位置から先の語・choose で先頭から確定」の振る舞いをする（1 音節 = 1 字）。
///
/// ★本物は**リセットせずに綴りを縮める**と古い結果を残す（開発機で確認）。偽物はそれを
///   黙って許さず落とす —— 呼び方（縮めるときは resetSearch）の検査を兼ねる。
class FakePinyinEngine : PinyinEngine {

    private val words: Map<List<String>, List<String>> = mapOf(
        listOf("ni", "hao") to listOf("你好"),
        listOf("wo", "men") to listOf("我们"),
        listOf("ta", "men") to listOf("他们", "她们"),
        listOf("xue", "xiao") to listOf("学校"),
        listOf("zhong", "guo") to listOf("中国"),
    )
    private val chars: Map<String, List<String>> = mapOf(
        "ni" to listOf("你", "泥"), "hao" to listOf("好", "号"),
        "wo" to listOf("我", "握"), "men" to listOf("们", "门"),
        "ta" to listOf("他", "她"), "zai" to listOf("在", "再"),
        "xue" to listOf("学", "雪"), "xiao" to listOf("小", "校"),
        "zhong" to listOf("中", "种"), "guo" to listOf("国", "过"),
        "za" to listOf("杂", "砸"),
    )

    override val isReady: Boolean = true
    var flushCount = 0
        private set

    private var syllables: List<String>? = null  // null = リセット直後
    private val fixed = mutableListOf<Pair<String, Int>>()  // 確定した語と音節数

    override fun resetSearch() {
        syllables = null
        fixed.clear()
    }

    override fun search(sps: String): Int {
        val next = sps.split("'").filter { it.isNotEmpty() }
        val prev = syllables
        check(prev == null || (next.size >= prev.size && next.subList(0, prev.size) == prev)) {
            "リセットせずに綴りを縮めた / 書き換えた: $prev → $next"
        }
        syllables = next
        return all().size
    }

    private val syl: List<String> get() = syllables ?: emptyList()

    override fun fixedLen(): Int = fixed.sumOf { it.second }

    /// 位置 pos から始まる語（長いものから）+ その音節の字
    private fun lemmasAt(pos: Int): List<Pair<String, Int>> {
        val out = mutableListOf<Pair<String, Int>>()
        for (len in (syl.size - pos) downTo 2) {
            words[syl.subList(pos, pos + len)]?.forEach { out += it to len }
        }
        val s = syl.getOrNull(pos) ?: return out
        (chars[s] ?: listOf(s)).forEach { out += it to 1 }
        return out
    }

    /// 位置 pos から末尾までの最善の文（最長一致）
    private fun best(pos: Int): String {
        var p = pos
        val sb = StringBuilder()
        while (p < syl.size) {
            val (lemma, len) = lemmasAt(p).first()
            sb.append(lemma)
            p += len
        }
        return sb.toString()
    }

    private fun all(): List<String> {
        if (syl.isEmpty()) return emptyList()
        val pos = fixedLen()
        if (pos >= syl.size) return listOf(fixed.joinToString("") { it.first })
        return listOf(fixed.joinToString("") { it.first } + best(pos)) + lemmasAt(pos).map { it.first }
    }

    override fun candidates(start: Int, count: Int): List<String> = all().drop(start).take(count)

    override fun choose(id: Int): Int {
        val pos = fixedLen()
        if (pos >= syl.size) return 1
        if (id == 0) fixed += best(pos) to (syl.size - pos)
        else fixed += lemmasAt(pos)[id - 1]
        return all().size
    }

    override fun cancelLastChoice(): Int {
        fixed.removeLastOrNull()
        return all().size
    }

    override fun flush() {
        flushCount++
    }
}
