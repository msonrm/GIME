package com.gime.android.engine

/// 中国語の打ちかけ —— 双拼の打鍵を音節に組み、[PinyinEngine] で漢字の候補を引く。
/// 簡体（ピンイン）と注音（繁體・台湾）の両方をこの 1 本で持つ。
///
/// ```
/// ピンイン: 声母待ち ──声母──▶ 韵母待ち ──韵母──▶ 声母待ち（音節が 1 つ増え、候補を引き直す）
/// 注音:     声母待ち ──声母──▶ 韵母待ち ──韵母──▶ 声調待ち ──声調──▶ 声母待ち（★声調は必須）
/// ```
///
/// - 入力欄に出す打ちかけ = 部分確定した漢字 + 残りの音節 + 打ちかけの声母（/ 韵母）。
///   ピンインは `'` 区切り（`她们zai'x`）、注音は声調の記号付き（`她們ㄗㄞˋㄒ`。第一声は書かない）。
///   零声母は字が無いので出ない（ビジュアライザが韵母表に替わるのが合図）
/// - 候補 0 は**文全体**（部分確定した字は除いて見せる）。候補 1 以降は確定済みの位置から先の語
/// - 確定（LS）= 選んでいる候補で先頭から確定。文全体が確定したら入力欄へ出して終わる
///   （学習はこのときに入る）。途中までなら残りで候補を引き直す
/// - 取り消し（RS←）= **最後の操作を 1 つ戻す**（声母・韵母・声調・部分確定のどれでも）。
///   ★部分確定のあとに打ち足してから戻すと、戻るのは打ち足した方（先に確定した語ではない）
/// - ★注音の声調は PinyinIME に渡らない（エンジンは声調を持たない）。[tones]（字 → 「綴り+声調」）で
///   **打った声調と合う候補を前に出す**（合わない候補は消さずに後ろへ）
///
/// エンジンを呼ぶのは**綴りが変わったときだけ**で、同じスレッドから同期で呼ぶ（PinyinIME は数 ms）。
/// ★エンジンは綴りを**縮める**とき古い結果を残すので、縮める・書き換えるときはリセットしてから
///   引き直し、部分確定は覚えておいた語を候補から探して選び直す（[searchFromScratch]）。
class ChineseComposer(
    private val engine: PinyinEngine,
    /// 注音（繁體）か。true なら声調が必須・y / w を打てない・見せ方が注音
    val zhuyin: Boolean = false,
    /// 字 → その字の「綴り+声調」（`好` → {hao3, hao4}）。注音の候補の並べ替えに使う
    private val tones: Map<Char, Set<String>>? = null,
) {

    /// 打ち終えた音節（PinyinIME の綴り）と、それぞれの声母（韵母を戻すときに声母待ちへ戻すため）・声調（注音）
    private val syllables = mutableListOf<String>()
    private val syllableInitials = mutableListOf<String>()
    private val syllableTones = mutableListOf<Int>()

    /// 部分確定した語（順に）。★探索をリセットしたあと、これを**文字列で**探して選び直す
    /// （番号で覚えると、後ろの音節が変わったときに候補の並びがずれる）
    private val chosen = mutableListOf<String>()

    /// 操作の履歴。取り消しはここから 1 つずつ戻す。
    /// ★ある音節を覆う部分確定は、その音節より**後に**積まれるので、後ろから戻せば
    ///   音節を戻す時点でそれを覆う確定はもう無い（選び直しが失敗しない）
    private enum class Action { INITIAL, FINAL, TONE, CHOOSE }
    private val history = mutableListOf<Action>()

    /// 直前の打鍵が同時押しで打ち直せるか（空振り・確定・取り消し・声調のあとは打ち直さない）
    private var refinable = false

    /// 打ちかけの声母（null = 声母待ち。零声母は [Shuangpin.ZERO] = 空文字）
    var pendingInitial: String? = null
        private set

    /// 注音: 韵母まで打って声調を待っている音節（PinyinIME の綴り）
    var pendingSyllable: String? = null
        private set

    /// エンジンの候補 0（文全体・部分確定した字を含む）
    private var fullSentence: String = ""

    /// 見せる候補（候補 0 = 文全体は部分確定した字を除いた残り）。★注音では声調で並べ替えてある
    var candidates: List<String> = emptyList()
        private set

    /// 見せる候補の i 番目がエンジンの何番か（並べ替えの写し。ピンインでは 0, 1, 2, …）
    private var engineIds: List<Int> = emptyList()

    /// 選んでいる候補（見せる候補の番号）
    var selectedIndex: Int = 0
        private set

    /// 部分確定した字数（＝音節数）
    var fixedLen: Int = 0
        private set

    /// 韵母待ちか（ビジュアライザは韵母表を出す）
    val expectingFinal: Boolean get() = pendingInitial != null && pendingSyllable == null

    /// 声調待ちか（注音のみ。ビジュアライザは声調の表を出す）
    val expectingTone: Boolean get() = pendingSyllable != null

    val isComposing: Boolean get() = syllables.isNotEmpty() || pendingInitial != null

    /// 打ち終えた音節の数
    val syllableCount: Int get() = syllables.size

    /// エンジンに渡す綴り（打ち終えた音節だけ。打ちかけの声母は渡さない —— 渡すと简拼として
    /// 次の字を先読みし、部分確定がその声母まで食う）
    val spelling: String get() = syllables.joinToString("'")

    /// 入力欄に出す打ちかけ
    val composingText: String
        get() {
            val fixed = fullSentence.take(fixedLen)
            if (zhuyin) {
                val rest = (fixedLen until syllables.size).joinToString("") {
                    Shuangpin.toZhuyin(syllables[it]) + Shuangpin.toneMark(syllableTones[it])
                }
                val pending = pendingSyllable?.let { Shuangpin.toZhuyin(it) }
                    ?: pendingInitial?.let { Shuangpin.ZHUYIN_INITIALS[it] } ?: ""
                return fixed + rest + pending
            }
            val rest = syllables.drop(fixedLen).joinToString("'")
            val pending = pendingInitial?.takeIf { it.isNotEmpty() }
            val tail = when {
                pending == null -> rest
                rest.isEmpty() -> pending
                else -> "$rest'$pending"
            }
            return fixed + tail
        }

    /// 同時押しの差し替えの対象（直前の 1 打）があるか。無ければ新しい 1 打として打つ
    val canRefine: Boolean get() = refinable

    /// 打鍵の結果
    sealed class StrikeResult {
        /// 表の空き・組めない組み合わせ。何も変わらない
        data object Ignored : StrikeResult()
        data object Initial : StrikeResult()
        data object Final : StrikeResult()
        /// 注音: 声調まで打って音節が 1 つ増えた
        data object Tone : StrikeResult()
        /// 綴りが長くなりすぎたので、それまでの文を全部確定した（[committed] を入力欄へ出す）。
        /// いま打った音節は新しい打ちかけの 1 つ目になっている
        data class Overflowed(val committed: String) : StrikeResult()
    }

    private fun initialAt(row: Int, col: Int) =
        if (zhuyin) Shuangpin.initialAtZhuyin(row, col) else Shuangpin.initialAt(row, col)

    private fun spell(initial: String, final: String) =
        if (zhuyin) Shuangpin.spellZhuyin(initial, final) else Shuangpin.spell(initial, final)

    /// 行 × 列の 1 打。声母待ちなら声母表、韵母待ちなら韵母表を引く。
    /// ★注音の声調待ちでは何もしない（声調は [strikeTone] で打つ）
    fun strike(row: Int, col: Int): StrikeResult {
        val result = when {
            expectingTone -> StrikeResult.Ignored
            expectingFinal -> {
                val final = Shuangpin.finalAt(row, col)
                if (final == null) StrikeResult.Ignored else strikeFinal(final)
            }
            else -> {
                val initial = initialAt(row, col)
                if (initial == null) StrikeResult.Ignored else {
                    pendingInitial = initial
                    history += Action.INITIAL
                    StrikeResult.Initial
                }
            }
        }
        // ★空振りなら打ち直しの対象も無くす（でないと、直後の同時押しの差し替えが
        //   **その前の音節**を書き換える）
        refinable = result != StrikeResult.Ignored
        return result
    }

    /// 注音の声調（1〜4・5 = 軽声）。声調待ちでなければ空振り
    fun strikeTone(tone: Int): StrikeResult {
        refinable = false
        val syllable = pendingSyllable ?: return StrikeResult.Ignored
        val initial = pendingInitial ?: return StrikeResult.Ignored
        if (tone !in 1..5) return StrikeResult.Ignored
        val overflowed = takeOverflow(syllable)
        syllables += syllable
        syllableInitials += initial
        syllableTones += tone
        pendingInitial = null
        pendingSyllable = null
        history += Action.TONE
        searchExtend()
        return if (overflowed != null) StrikeResult.Overflowed(overflowed) else StrikeResult.Tone
    }

    /// 同時押しの差し替え: 直前の 1 打を、同じ列・新しい行で打ち直す（フェイスボタンが先に入り、
    /// 十字キー / LB が後から来たとき）。打ち直せなければ元のまま
    fun refineLastStrike(row: Int, col: Int): Boolean {
        if (!refinable) return false
        return when (history.lastOrNull()) {
            Action.INITIAL -> {
                val initial = initialAt(row, col) ?: return false
                pendingInitial = initial
                true
            }
            Action.FINAL -> {
                val final = Shuangpin.finalAt(row, col) ?: return false
                if (zhuyin) {
                    // 注音: 声調を待っている音節の韵母を打ち直す（まだエンジンに渡していない）
                    pendingSyllable = spell(pendingInitial ?: return false, final) ?: return false
                } else {
                    // ピンイン: 直前の音節の韵母を打ち直す（声母はそのまま）
                    val syllable = spell(syllableInitials.last(), final) ?: return false
                    syllables[syllables.lastIndex] = syllable
                    searchFromScratch()
                }
                true
            }
            else -> false
        }
    }

    private fun strikeFinal(final: String): StrikeResult {
        val initial = pendingInitial ?: return StrikeResult.Ignored
        val syllable = spell(initial, final) ?: return StrikeResult.Ignored
        if (zhuyin) {
            // 注音: 音節は声調まで打って初めて決まる
            pendingSyllable = syllable
            history += Action.FINAL
            return StrikeResult.Final
        }
        val overflowed = takeOverflow(syllable)
        syllables += syllable
        syllableInitials += initial
        pendingInitial = null
        history += Action.FINAL
        searchExtend()
        return if (overflowed != null) StrikeResult.Overflowed(overflowed) else StrikeResult.Final
    }

    /// 音節を足すと綴りがエンジンの上限を超えるなら、それまでの文を確定して返す（打ちかけは空になる）
    private fun takeOverflow(syllable: String): String? {
        val next = if (syllables.isEmpty()) syllable else "$spelling'$syllable"
        if (next.length <= MAX_SPELLING) return null
        val keepInitial = pendingInitial
        val keepSyllable = pendingSyllable
        val committed = commitAll()
        pendingInitial = keepInitial
        pendingSyllable = keepSyllable
        history += Action.INITIAL
        if (zhuyin) history += Action.FINAL
        return committed
    }

    /// 最後の操作を 1 つ戻す。打ちかけが無ければ false（呼び元が入力欄の字を消す）
    fun backspace(): Boolean {
        refinable = false
        when (history.removeLastOrNull()) {
            Action.INITIAL -> pendingInitial = null
            Action.FINAL -> {
                if (zhuyin) {
                    pendingSyllable = null
                } else {
                    syllables.removeAt(syllables.lastIndex)
                    pendingInitial = syllableInitials.removeAt(syllableInitials.lastIndex)
                    searchFromScratch()
                }
            }
            Action.TONE -> {
                pendingSyllable = syllables.removeAt(syllables.lastIndex)
                pendingInitial = syllableInitials.removeAt(syllableInitials.lastIndex)
                syllableTones.removeAt(syllableTones.lastIndex)
                searchFromScratch()
            }
            Action.CHOOSE -> {
                engine.cancelLastChoice()
                chosen.removeLastOrNull()
                refreshCandidates()
            }
            null -> return false
        }
        return true
    }

    /// 候補を 1 つ動かす（端で回る）
    fun moveSelection(delta: Int) {
        if (candidates.isEmpty()) return
        val n = candidates.size
        selectedIndex = ((selectedIndex + delta) % n + n) % n
    }

    /// ページを動かす（選択はそのページの先頭へ。端で回る）
    fun movePage(delta: Int) {
        if (candidates.isEmpty()) return
        val pages = pageCount
        val page = ((selectedIndex / PAGE_SIZE + delta) % pages + pages) % pages
        selectedIndex = page * PAGE_SIZE
    }

    val pageCount: Int get() = (candidates.size + PAGE_SIZE - 1) / PAGE_SIZE
    val pageIndex: Int get() = selectedIndex / PAGE_SIZE
    val visibleCandidates: List<String>
        get() {
            if (candidates.isEmpty()) return emptyList()
            val start = pageIndex * PAGE_SIZE
            return candidates.subList(start, minOf(start + PAGE_SIZE, candidates.size))
        }
    val selectedIndexInWindow: Int get() = selectedIndex - pageIndex * PAGE_SIZE

    /// 選んでいる候補で確定する。文全体が確定したらその字を返して打ちかけを終える。
    /// 途中までの確定なら null（残りで候補を引き直してある）
    fun commitSelected(): String? {
        refinable = false
        if (syllables.isEmpty()) {
            clear()
            return ""
        }
        val engineId = engineIds.getOrNull(selectedIndex) ?: return commitAll()
        if (engineId == 0) return commitAll()
        val lemma = candidates.getOrNull(selectedIndex) ?: return null
        engine.choose(engineId)
        refreshCandidates()
        if (fixedLen < syllables.size) {
            chosen += lemma
            history += Action.CHOOSE
            return null
        }
        return finish()
    }

    /// 打ちかけを全部確定する（候補 0 = 文全体）。句読点・モード切替・綴りの上限で使う。
    /// 打ち終えた音節が無ければ空文字（打ちかけの声母・韵母は捨てる）
    fun commitAll(): String {
        refinable = false
        if (syllables.isEmpty()) {
            clear()
            return ""
        }
        engine.choose(0)
        refreshCandidates()
        return finish()
    }

    /// 打ちかけを捨てる
    fun cancel() {
        clear()
    }

    private fun finish(): String {
        // ★エンジンが候補を返さない（辞書がまだ開いていない等）ときは綴りのまま出す。黙って消さない
        val text = fullSentence.ifEmpty { syllables.joinToString("") }
        engine.flush()  // 学習を書く（文全体を確定し終えたときに入る）
        clear()
        return text
    }

    private fun clear() {
        chosen.clear()
        history.clear()
        syllables.clear()
        syllableInitials.clear()
        syllableTones.clear()
        pendingInitial = null
        pendingSyllable = null
        refinable = false
        engine.resetSearch()
        fullSentence = ""
        candidates = emptyList()
        engineIds = emptyList()
        selectedIndex = 0
        fixedLen = 0
    }

    /// 綴りを伸ばしただけのとき（リセットしない = 部分確定が保たれる）
    private fun searchExtend() {
        engine.search(spelling)
        refreshCandidates()
    }

    /// 綴りが縮んだ・書き換わったとき（★リセットしないと古い結果が残る）。
    /// 部分確定は捨てずに、覚えておいた語を候補から探して選び直す
    private fun searchFromScratch() {
        engine.resetSearch()
        if (syllables.isNotEmpty()) {
            engine.search(spelling)
            for ((i, lemma) in chosen.withIndex()) {
                val found = engine.candidates(1, MAX_CANDIDATES).indexOf(lemma)
                if (found < 0 || engine.fixedLen() >= syllables.size) {
                    // 選び直せない（取り消しは後ろから戻すので普通は起きない）。ここから先の確定は捨てる
                    val dropped = chosen.size - i
                    repeat(dropped) {
                        chosen.removeAt(chosen.lastIndex)
                        history.removeAt(history.lastIndexOf(Action.CHOOSE))
                    }
                    break
                }
                engine.choose(found + 1)
            }
        } else {
            chosen.clear()
            history.removeAll { it == Action.CHOOSE }
        }
        refreshCandidates()
    }

    private fun refreshCandidates() {
        selectedIndex = 0
        if (syllables.isEmpty()) {
            fixedLen = 0
            fullSentence = ""
            candidates = emptyList()
            engineIds = emptyList()
            return
        }
        fixedLen = engine.fixedLen()
        val all = engine.candidates(0, MAX_CANDIDATES)
        fullSentence = all.firstOrNull() ?: ""
        val shown = if (all.isEmpty()) emptyList() else listOf(fullSentence.drop(fixedLen)) + all.drop(1)
        // 注音: 打った声調と合う候補を前へ（合わない候補は消さずに後ろへ。それぞれの中の順はエンジンのまま）
        val ids = shown.indices.toList()
        val ordered = if (tones == null) ids else {
            val (match, rest) = ids.partition { tonesMatch(shown[it]) }
            match + rest
        }
        engineIds = ordered
        candidates = ordered.map { shown[it] }
    }

    /// 候補（確定済みの位置から始まる字）が、打った声調と合うか。表に無い字は合うとみなす
    private fun tonesMatch(candidate: String): Boolean {
        val table = tones ?: return true
        for ((k, ch) in candidate.withIndex()) {
            val pos = fixedLen + k
            if (pos >= syllables.size) break
            val readings = table[ch] ?: continue
            if ("${syllables[pos]}${syllableTones[pos]}" !in readings) return false
        }
        return true
    }

    companion object {
        /// 1 ページの候補数（日本語と同じ）
        const val PAGE_SIZE = 5
        /// 引く候補の数（5 件 × 8 ページ。日本語と同じ）
        const val MAX_CANDIDATES = 40
        /// 綴りの上限（PinyinIME の kMaxSearchSteps。区切りの ' も数える）
        const val MAX_SPELLING = 40
    }
}
