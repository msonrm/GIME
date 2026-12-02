package com.gime.android.engine

/// 中国語（簡体）の 2 打式双拼 —— 1 打目 = 声母、2 打目 = 韵母で 1 音節。
///
/// 表は msonrm さんの手書きの 2 枚（2026-11-21）。行は日本語のかなテーブルと同じ並び
/// （なし / ← / ↑ / → / ↓ / LB / LB+← / LB+↑ / LB+→ / LB+↓ = `resolveConsonantRow`）、
/// 列はフェイスボタン X=左・Y=上・B=右・A=下 の 4 つ。**RB と RT は英語と同じ**（RB = 行の数字、RT = 0）。
///
/// - 声母は旧注音表と同じ「調音の場所」の行（b p m f / d t n l / g k h / j q x / zh ch sh r / z c s）
/// - 韵母は学校で習う順（単 → 複 → 鼻、続けて i の仲間・u の仲間・ü の仲間）。35 個で全部
///   （ueng は w+eng、zhi の -i は i）
/// - どの音節もちょうど 2 打で、音節の境目が必ず分かる（`xian` 先 / `xi'an` 西安 が曖昧にならない）
///
/// 綴りは PinyinIME の流儀（ü は `v`、ただし üe は `ue`）。組めない組み合わせは `spell` が null を返す。
/// 仕様の正典は `docs/gamepad-mapping.md` の「中国語簡体モード」節。
object Shuangpin {

    /// 零声母（声母なしで韵母から始まる音節: an・ai・yi・wu・yu …）
    const val ZERO = ""

    /// 空韵（zhi chi shi ri zi ci si の -i）。注音では ㄓㄔㄕㄖㄗㄘㄙ を単独で書くので、
    /// その音節を「韵母なし」として打てるように表に置く（LB+↓ の X）。ピンインでは i を押しても同じ
    const val EMPTY_RHYME = "-i"

    /// 空韵を取る声母（そり舌音・舌歯音）
    private val EMPTY_RHYME_INITIALS = setOf("zh", "ch", "sh", "r", "z", "c", "s")

    /// 声母表 [row][col]。col = 0:X(左) 1:Y(上) 2:B(右) 3:A(下)。null = 空き
    val INITIALS: Array<Array<String?>> = arrayOf(
        arrayOf(ZERO, null, null, null),       // なし
        arrayOf("b", "p", "m", "f"),           // ←
        arrayOf("d", "t", "n", "l"),           // ↑
        arrayOf("g", "k", "h", null),          // →
        arrayOf("j", "q", "x", null),          // ↓
        arrayOf("zh", "ch", "sh", "r"),        // LB
        arrayOf("z", "c", "s", null),          // LB+←
        arrayOf("y", "w", null, null),         // LB+↑（ゼロの別名。綴りで考える人向け）
        arrayOf(null, null, null, null),       // LB+→
        arrayOf(null, null, null, null),       // LB+↓
    )

    /// 韵母表 [row][col]。★手書きの表の「r」は `er`（ゼロ + r → er）
    val FINALS: Array<Array<String?>> = arrayOf(
        arrayOf("a", "o", "e", "er"),          // なし
        arrayOf("ai", "ei", "ao", "ou"),       // ←
        arrayOf("an", "en", "ang", "eng"),     // ↑
        arrayOf("i", "ia", "ie", "iao"),       // →
        arrayOf("iu", "ian", "in", "iang"),    // ↓
        arrayOf("ing", "ong", "iong", null),   // LB
        arrayOf("u", "ua", "uo", "uai"),       // LB+←
        arrayOf("ui", "uan", "un", "uang"),    // LB+↑
        arrayOf("ü", "üe", "üan", "ün"),       // LB+→
        arrayOf(EMPTY_RHYME, null, null, null), // LB+↓（空韵）
    )

    /// ビジュアライザに出す声母の札（零声母は字が無いので記号）
    fun initialLabel(initial: String): String = if (initial == ZERO) "∅" else initial

    /// ビジュアライザに出す韵母の札（空韵は字が無いので記号）
    fun finalLabel(final: String): String = if (final == EMPTY_RHYME) "∅" else final

    /// フェイスボタン → 列。RB は文字を持たない（数字）ので null
    fun column(vowel: VowelButton): Int? = when (vowel) {
        VowelButton.I -> 0
        VowelButton.U -> 1
        VowelButton.E -> 2
        VowelButton.O -> 3
        VowelButton.A -> null
    }

    fun initialAt(row: Int, col: Int): String? = INITIALS.getOrNull(row)?.getOrNull(col)

    fun finalAt(row: Int, col: Int): String? = FINALS.getOrNull(row)?.getOrNull(col)

    /// 声母 + 韵母 → PinyinIME の綴り（例: `zh` + `ang` → `zhang`、ゼロ + `in` → `yin`）。
    /// 組めない組み合わせ（`b` + `ü`・`j` + `a` など）は null。
    fun spell(initial: String, final: String): String? {
        if (final == EMPTY_RHYME) {
            return if (initial in EMPTY_RHYME_INITIALS) "${initial}i" else null
        }
        if (final == "er" && initial != ZERO) return null
        val raw = when (initial) {
            ZERO -> zeroSpelling(final)
            // y・w はゼロの別名。y + i の仲間・ü の仲間はゼロと同じ綴り、それ以外は y を前に付ける
            //（y + a = ya、y + ou = you）。★y + u / uan / un は ü として読む（yu・yuan・yun）
            "y" -> {
                val f = UMLAUT_BY_U[final] ?: final
                if (f.startsWith("i") || f.startsWith("ü")) zeroSpelling(f) else "y$f"
            }
            "w" -> if (final.startsWith("u")) zeroSpelling(final) else "w$final"
            // j q x の後の ü は u と綴る。★u / uan / un を押しても ü として読む（ju・juan・jun。
            // 綴りで考える人は u を押す）
            "j", "q", "x" -> initial + (UMLAUT_BY_U[final] ?: final).replace('ü', 'u')
            // n l の後: ü 単独は v（nv・lv）、üe は ue（nue・lue）。★PinyinIME の綴りは lve を持たない
            "n", "l" -> when (final) {
                "ü" -> "${initial}v"
                "üe" -> "${initial}ue"
                else -> if ('ü' in final) null else initial + final
            }
            else -> if ('ü' in final) null else initial + final
        }
        return raw?.takeIf { it in SYLLABLES }
    }

    /// 零声母の綴り（i の仲間 → y、u の仲間 → w、ü の仲間 → yu）
    private fun zeroSpelling(final: String): String = when (final) {
        "i" -> "yi"; "ia" -> "ya"; "ie" -> "ye"; "iao" -> "yao"; "iu" -> "you"
        "ian" -> "yan"; "in" -> "yin"; "iang" -> "yang"; "ing" -> "ying"; "iong" -> "yong"
        "u" -> "wu"; "ua" -> "wa"; "uo" -> "wo"; "uai" -> "wai"; "ui" -> "wei"
        "uan" -> "wan"; "un" -> "wen"; "uang" -> "wang"
        "ong" -> "weng"  // ong = ueng。声母が無いと weng と綴る
        "ü" -> "yu"; "üe" -> "yue"; "üan" -> "yuan"; "ün" -> "yun"
        else -> final    // a o e er ai ei ao ou an en ang eng
    }

    /// j q x y の後で u と書く韵母 → 実際の ü の韵母
    private val UMLAUT_BY_U = mapOf("u" to "ü", "uan" to "üan", "un" to "ün")

    /// PinyinIME が知っている音節（AOSP の辞書の綴り 416 個から感動詞 hm hng m n ng を除いたもの）。
    /// ★PinyinIME は綴りの一覧を辞書の中身から作るので、ここに無い綴りは渡さない
    val SYLLABLES: Set<String> = """
        a ai an ang ao ba bai ban bang bao bei ben beng bi bian biao bie bin bing bo bu ca cai can
        cang cao ce cen ceng cha chai chan chang chao che chen cheng chi chong chou chu chua chuai
        chuan chuang chui chun chuo ci cong cou cu cuan cui cun cuo da dai dan dang dao de dei den
        deng di dia dian diao die ding diu dong dou du duan dui dun duo e ei en eng er fa fan fang
        fei fen feng fiao fo fou fu ga gai gan gang gao ge gei gen geng gong gou gu gua guai guan
        guang gui gun guo ha hai han hang hao he hei hen heng hong hou hu hua huai huan huang hui
        hun huo ji jia jian jiang jiao jie jin jing jiong jiu ju juan jue jun ka kai kan kang kao
        ke kei ken keng kong kou ku kua kuai kuan kuang kui kun kuo la lai lan lang lao le lei leng
        li lia lian liang liao lie lin ling liu lo long lou lu luan lue lun luo lv ma mai man mang
        mao me mei men meng mi mian miao mie min ming miu mo mou mu na nai nan nang nao ne nei nen
        neng ni nian niang niao nie nin ning niu nong nou nu nuan nue nuo nv o ou pa pai pan pang
        pao pei pen peng pi pian piao pie pin ping po pou pu qi qia qian qiang qiao qie qin qing qiong
        qiu qu quan que qun ran rang rao re ren reng ri rong rou ru ruan rui run ruo sa sai san sang
        sao se sen seng sha shai shan shang shao she shei shen sheng shi shou shu shua shuai shuan
        shuang shui shun shuo si song sou su suan sui sun suo ta tai tan tang tao te tei teng ti tian
        tiao tie ting tong tou tu tuan tui tun tuo wa wai wan wang wei wen weng wo wu xi xia xian
        xiang xiao xie xin xing xiong xiu xu xuan xue xun ya yan yang yao ye yi yin ying yo yong you
        yu yuan yue yun za zai zan zang zao ze zei zen zeng zha zhai zhan zhang zhao zhe zhei zhen
        zheng zhi zhong zhou zhu zhua zhuai zhuan zhuang zhui zhun zhuo zi zong zou zu zuan zui zun
        zuo
    """.trimIndent().split(Regex("\\s+")).filter { it.isNotEmpty() }.toSet()

    // MARK: - 注音（繁體・台湾）

    /// 注音で打つときの声母。★y・w は注音に無いので打てない（ゼロ + ㄧ… で打つ）
    fun initialAtZhuyin(row: Int, col: Int): String? =
        initialAt(row, col)?.takeIf { it != "y" && it != "w" }

    /// 注音で打つときの綴り。ピンインの [spell] より厳しい —— 注音の字面で組めない組み合わせは打たせない:
    /// ㄐㄑㄒ + ㄨ の仲間（ピンインでは ju と書くので許していた）、ㄓ… + ㄧ（注音では ㄓ 単独 = 空韵）
    fun spellZhuyin(initial: String, final: String): String? {
        if (initial == "y" || initial == "w") return null
        if (initial in setOf("j", "q", "x") && final.startsWith("u")) return null
        if (initial in EMPTY_RHYME_INITIALS && final == "i") return null
        return spell(initial, final)
    }

    /// 声母 → 注音
    val ZHUYIN_INITIALS: Map<String, String> = mapOf(
        "b" to "ㄅ", "p" to "ㄆ", "m" to "ㄇ", "f" to "ㄈ",
        "d" to "ㄉ", "t" to "ㄊ", "n" to "ㄋ", "l" to "ㄌ",
        "g" to "ㄍ", "k" to "ㄎ", "h" to "ㄏ",
        "j" to "ㄐ", "q" to "ㄑ", "x" to "ㄒ",
        "zh" to "ㄓ", "ch" to "ㄔ", "sh" to "ㄕ", "r" to "ㄖ",
        "z" to "ㄗ", "c" to "ㄘ", "s" to "ㄙ",
    )

    /// 韵母（表の名前）→ 注音
    val ZHUYIN_FINALS: Map<String, String> = mapOf(
        "a" to "ㄚ", "o" to "ㄛ", "e" to "ㄜ", "er" to "ㄦ",
        "ai" to "ㄞ", "ei" to "ㄟ", "ao" to "ㄠ", "ou" to "ㄡ",
        "an" to "ㄢ", "en" to "ㄣ", "ang" to "ㄤ", "eng" to "ㄥ",
        "i" to "ㄧ", "ia" to "ㄧㄚ", "ie" to "ㄧㄝ", "iao" to "ㄧㄠ",
        "iu" to "ㄧㄡ", "ian" to "ㄧㄢ", "in" to "ㄧㄣ", "iang" to "ㄧㄤ",
        "ing" to "ㄧㄥ", "ong" to "ㄨㄥ", "iong" to "ㄩㄥ",
        "u" to "ㄨ", "ua" to "ㄨㄚ", "uo" to "ㄨㄛ", "uai" to "ㄨㄞ",
        "ui" to "ㄨㄟ", "uan" to "ㄨㄢ", "un" to "ㄨㄣ", "uang" to "ㄨㄤ",
        "ü" to "ㄩ", "üe" to "ㄩㄝ", "üan" to "ㄩㄢ", "ün" to "ㄩㄣ",
        EMPTY_RHYME to "∅",
    )

    /// 声調の記号（1 = 第一声は書かない・5 = 軽声）
    fun toneMark(tone: Int): String = when (tone) {
        2 -> "ˊ"; 3 -> "ˇ"; 4 -> "ˋ"; 5 -> "˙"; else -> ""
    }

    /// 声調の札（ビジュアライザ用。第一声も見えるように ˉ を出す）
    fun toneLabel(tone: Int): String = if (tone == 1) "ˉ" else toneMark(tone)

    /// PinyinIME の綴り（`zhang`・`ju`・`lue`・`zhi`）→ 注音（`ㄓㄤ`・`ㄐㄩ`・`ㄌㄩㄝ`・`ㄓ`）
    fun toZhuyin(syllable: String): String {
        ZERO_TO_ZHUYIN[syllable]?.let { return it }
        val initial = listOf("zh", "ch", "sh").firstOrNull { syllable.startsWith(it) }
            ?: syllable.take(1).takeIf { it in ZHUYIN_INITIALS } ?: ""
        val rest = syllable.drop(initial.length)
        val head = ZHUYIN_INITIALS[initial] ?: ""
        val tail = when {
            rest == "i" && initial in EMPTY_RHYME_INITIALS -> ""             // zhi = ㄓ
            initial in setOf("j", "q", "x") && rest.startsWith("u") ->      // ju = ㄐㄩ
                ZHUYIN_FINALS["ü" + rest.drop(1)] ?: ""
            rest == "v" -> "ㄩ"                                              // lv = ㄌㄩ
            rest == "ue" -> "ㄩㄝ"                                           // lue = ㄌㄩㄝ
            else -> ZHUYIN_FINALS[rest] ?: rest
        }
        return head + tail
    }

    /// 零声母の綴り（y / w で始まる・母音で始まる）→ 注音
    private val ZERO_TO_ZHUYIN: Map<String, String> = mapOf(
        "yi" to "ㄧ", "ya" to "ㄧㄚ", "ye" to "ㄧㄝ", "yao" to "ㄧㄠ", "you" to "ㄧㄡ", "yo" to "ㄧㄛ",
        "yan" to "ㄧㄢ", "yin" to "ㄧㄣ", "yang" to "ㄧㄤ", "ying" to "ㄧㄥ", "yong" to "ㄩㄥ",
        "yu" to "ㄩ", "yue" to "ㄩㄝ", "yuan" to "ㄩㄢ", "yun" to "ㄩㄣ",
        "wu" to "ㄨ", "wa" to "ㄨㄚ", "wo" to "ㄨㄛ", "wai" to "ㄨㄞ", "wei" to "ㄨㄟ",
        "wan" to "ㄨㄢ", "wen" to "ㄨㄣ", "wang" to "ㄨㄤ", "weng" to "ㄨㄥ",
        "a" to "ㄚ", "o" to "ㄛ", "e" to "ㄜ", "er" to "ㄦ", "ai" to "ㄞ", "ei" to "ㄟ",
        "ao" to "ㄠ", "ou" to "ㄡ", "an" to "ㄢ", "en" to "ㄣ", "ang" to "ㄤ", "eng" to "ㄥ",
    )
}
