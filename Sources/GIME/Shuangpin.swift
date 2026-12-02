import Foundation

/// 中国語の 2 打式双拼 —— 1 打目 = 声母、2 打目 = 韵母で 1 音節（注音は 3 打目に声調）。
///
/// ★Android の `engine/Shuangpin.kt` の写し（2026-11-25 移植）。表と綴りの規則は**両方を同時に直す**こと。
/// 仕様の正典は `docs/gamepad-mapping.md` の「中国語簡体モード」「注音（繁體・台湾）モード」節。
///
/// 行は日本語のかなテーブルと同じ並び（なし / ← / ↑ / → / ↓ / LB / LB+← / LB+↑ / LB+→ / LB+↓ =
/// `resolveConsonantRow`）、列はフェイスボタン X=左・Y=上・B=右・A=下 の 4 つ。RB と RT は英語と同じ。
/// 綴りは PinyinIME の流儀（ü は `v`、ただし üe は `ue`）。組めない組み合わせは `spell` が nil を返す。
enum Shuangpin {

    /// 零声母（声母なしで韵母から始まる音節）
    static let zero = ""

    /// 空韵（zhi chi shi ri zi ci si の -i）。注音で ㄓ… を単独で書くために表に置く（LB+↓ の X）
    static let emptyRhyme = "-i"

    /// 空韵を取る声母（そり舌音・舌歯音）
    private static let emptyRhymeInitials: Set<String> = ["zh", "ch", "sh", "r", "z", "c", "s"]

    /// 声母表 [row][col]。col = 0:X(左) 1:Y(上) 2:B(右) 3:A(下)。nil = 空き
    static let initials: [[String?]] = [
        [zero, nil, nil, nil],          // なし
        ["b", "p", "m", "f"],           // ←
        ["d", "t", "n", "l"],           // ↑
        ["g", "k", "h", nil],           // →
        ["j", "q", "x", nil],           // ↓
        ["zh", "ch", "sh", "r"],        // LB
        ["z", "c", "s", nil],           // LB+←
        ["y", "w", nil, nil],           // LB+↑（ゼロの別名。綴りで考える人向け）
        [nil, nil, nil, nil],           // LB+→
        [nil, nil, nil, nil],           // LB+↓
    ]

    /// 韵母表 [row][col]。★手書きの表の「r」は `er`（ゼロ + r → er）
    static let finals: [[String?]] = [
        ["a", "o", "e", "er"],          // なし
        ["ai", "ei", "ao", "ou"],       // ←
        ["an", "en", "ang", "eng"],     // ↑
        ["i", "ia", "ie", "iao"],       // →
        ["iu", "ian", "in", "iang"],    // ↓
        ["ing", "ong", "iong", nil],    // LB
        ["u", "ua", "uo", "uai"],       // LB+←
        ["ui", "uan", "un", "uang"],    // LB+↑
        ["ü", "üe", "üan", "ün"],       // LB+→
        [emptyRhyme, nil, nil, nil],    // LB+↓（空韵）
    ]

    /// ビジュアライザに出す声母の札（零声母は字が無いので記号）
    static func initialLabel(_ initial: String) -> String { initial == zero ? "∅" : initial }

    /// ビジュアライザに出す韵母の札（空韵は字が無いので記号）
    static func finalLabel(_ final: String) -> String { final == emptyRhyme ? "∅" : final }

    /// フェイスボタン → 列。RB は文字を持たない（数字）ので nil
    static func column(_ vowel: VowelButton) -> Int? {
        switch vowel {
        case .i: return 0
        case .u: return 1
        case .e: return 2
        case .o: return 3
        case .a: return nil
        }
    }

    static func initialAt(_ row: Int, _ col: Int) -> String? {
        guard initials.indices.contains(row), (0..<4).contains(col) else { return nil }
        return initials[row][col]
    }

    static func finalAt(_ row: Int, _ col: Int) -> String? {
        guard finals.indices.contains(row), (0..<4).contains(col) else { return nil }
        return finals[row][col]
    }

    /// 声母 + 韵母 → PinyinIME の綴り（`zh` + `ang` → `zhang`、ゼロ + `in` → `yin`）。組めなければ nil
    static func spell(_ initial: String, _ final: String) -> String? {
        if final == emptyRhyme {
            return emptyRhymeInitials.contains(initial) ? initial + "i" : nil
        }
        if final == "er" && initial != zero { return nil }
        let raw: String?
        switch initial {
        case zero:
            raw = zeroSpelling(final)
        case "y":
            // y・w はゼロの別名。y + i / ü の仲間はゼロと同じ綴り、それ以外は y を前に付ける。
            // ★y + u / uan / un は ü として読む（yu・yuan・yun）
            let f = umlautByU[final] ?? final
            raw = (f.hasPrefix("i") || f.hasPrefix("ü")) ? zeroSpelling(f) : "y" + f
        case "w":
            raw = final.hasPrefix("u") ? zeroSpelling(final) : "w" + final
        case "j", "q", "x":
            // j q x の後の ü は u と綴る。★u / uan / un を押しても ü として読む
            raw = initial + (umlautByU[final] ?? final).replacingOccurrences(of: "ü", with: "u")
        case "n", "l":
            // n l の後: ü 単独は v、üe は ue。★PinyinIME の綴りは lve を持たない
            switch final {
            case "ü": raw = initial + "v"
            case "üe": raw = initial + "ue"
            default: raw = final.contains("ü") ? nil : initial + final
            }
        default:
            raw = final.contains("ü") ? nil : initial + final
        }
        guard let s = raw, syllables.contains(s) else { return nil }
        return s
    }

    /// 零声母の綴り（i の仲間 → y、u の仲間 → w、ü の仲間 → yu）
    private static func zeroSpelling(_ final: String) -> String {
        switch final {
        case "i": return "yi"
        case "ia": return "ya"
        case "ie": return "ye"
        case "iao": return "yao"
        case "iu": return "you"
        case "ian": return "yan"
        case "in": return "yin"
        case "iang": return "yang"
        case "ing": return "ying"
        case "iong": return "yong"
        case "u": return "wu"
        case "ua": return "wa"
        case "uo": return "wo"
        case "uai": return "wai"
        case "ui": return "wei"
        case "uan": return "wan"
        case "un": return "wen"
        case "uang": return "wang"
        case "ong": return "weng"  // ong = ueng。声母が無いと weng と綴る
        case "ü": return "yu"
        case "üe": return "yue"
        case "üan": return "yuan"
        case "ün": return "yun"
        default: return final      // a o e er ai ei ao ou an en ang eng
        }
    }

    /// j q x y の後で u と書く韵母 → 実際の ü の韵母
    private static let umlautByU: [String: String] = ["u": "ü", "uan": "üan", "un": "ün"]

    /// PinyinIME が知っている音節（AOSP の辞書の綴り 416 個から感動詞 hm hng m n ng を除いたもの）
    static let syllables: Set<String> = Set("""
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
        """.split(whereSeparator: { $0 == " " || $0 == "\n" }).map(String.init))

    // MARK: - 注音（繁體・台湾）

    /// 注音で打つときの声母。★y・w は注音に無いので打てない（ゼロ + ㄧ… で打つ）
    static func initialAtZhuyin(_ row: Int, _ col: Int) -> String? {
        guard let s = initialAt(row, col), s != "y", s != "w" else { return nil }
        return s
    }

    /// 注音で打つときの綴り。注音の字面で組めない組み合わせは打たせない:
    /// ㄐㄑㄒ + ㄨ の仲間、ㄓ… + ㄧ（注音では ㄓ 単独 = 空韵）
    static func spellZhuyin(_ initial: String, _ final: String) -> String? {
        if initial == "y" || initial == "w" { return nil }
        if ["j", "q", "x"].contains(initial) && final.hasPrefix("u") { return nil }
        if emptyRhymeInitials.contains(initial) && final == "i" { return nil }
        return spell(initial, final)
    }

    /// 声母 → 注音
    static let zhuyinInitials: [String: String] = [
        "b": "ㄅ", "p": "ㄆ", "m": "ㄇ", "f": "ㄈ",
        "d": "ㄉ", "t": "ㄊ", "n": "ㄋ", "l": "ㄌ",
        "g": "ㄍ", "k": "ㄎ", "h": "ㄏ",
        "j": "ㄐ", "q": "ㄑ", "x": "ㄒ",
        "zh": "ㄓ", "ch": "ㄔ", "sh": "ㄕ", "r": "ㄖ",
        "z": "ㄗ", "c": "ㄘ", "s": "ㄙ",
    ]

    /// 韵母（表の名前）→ 注音
    static let zhuyinFinals: [String: String] = [
        "a": "ㄚ", "o": "ㄛ", "e": "ㄜ", "er": "ㄦ",
        "ai": "ㄞ", "ei": "ㄟ", "ao": "ㄠ", "ou": "ㄡ",
        "an": "ㄢ", "en": "ㄣ", "ang": "ㄤ", "eng": "ㄥ",
        "i": "ㄧ", "ia": "ㄧㄚ", "ie": "ㄧㄝ", "iao": "ㄧㄠ",
        "iu": "ㄧㄡ", "ian": "ㄧㄢ", "in": "ㄧㄣ", "iang": "ㄧㄤ",
        "ing": "ㄧㄥ", "ong": "ㄨㄥ", "iong": "ㄩㄥ",
        "u": "ㄨ", "ua": "ㄨㄚ", "uo": "ㄨㄛ", "uai": "ㄨㄞ",
        "ui": "ㄨㄟ", "uan": "ㄨㄢ", "un": "ㄨㄣ", "uang": "ㄨㄤ",
        "ü": "ㄩ", "üe": "ㄩㄝ", "üan": "ㄩㄢ", "ün": "ㄩㄣ",
        emptyRhyme: "∅",
    ]

    /// 声調の記号（1 = 第一声は書かない・5 = 軽声）
    static func toneMark(_ tone: Int) -> String {
        switch tone {
        case 2: return "ˊ"
        case 3: return "ˇ"
        case 4: return "ˋ"
        case 5: return "˙"
        default: return ""
        }
    }

    /// 声調の札（ビジュアライザ用。第一声も見えるように ˉ を出す）
    static func toneLabel(_ tone: Int) -> String { tone == 1 ? "ˉ" : toneMark(tone) }

    /// PinyinIME の綴り（`zhang`・`ju`・`lue`・`zhi`）→ 注音（`ㄓㄤ`・`ㄐㄩ`・`ㄌㄩㄝ`・`ㄓ`）
    static func toZhuyin(_ syllable: String) -> String {
        if let z = zeroToZhuyin[syllable] { return z }
        let initial: String = ["zh", "ch", "sh"].first(where: { syllable.hasPrefix($0) })
            ?? (zhuyinInitials[String(syllable.prefix(1))] != nil ? String(syllable.prefix(1)) : "")
        let rest = String(syllable.dropFirst(initial.count))
        let head = zhuyinInitials[initial] ?? ""
        let tail: String
        if rest == "i" && emptyRhymeInitials.contains(initial) {
            tail = ""                                                   // zhi = ㄓ
        } else if ["j", "q", "x"].contains(initial) && rest.hasPrefix("u") {
            tail = zhuyinFinals["ü" + rest.dropFirst()] ?? ""          // ju = ㄐㄩ
        } else if rest == "v" {
            tail = "ㄩ"                                                 // lv = ㄌㄩ
        } else if rest == "ue" {
            tail = "ㄩㄝ"                                               // lue = ㄌㄩㄝ
        } else {
            tail = zhuyinFinals[rest] ?? rest
        }
        return head + tail
    }

    /// 零声母の綴り（y / w で始まる・母音で始まる）→ 注音
    private static let zeroToZhuyin: [String: String] = [
        "yi": "ㄧ", "ya": "ㄧㄚ", "ye": "ㄧㄝ", "yao": "ㄧㄠ", "you": "ㄧㄡ", "yo": "ㄧㄛ",
        "yan": "ㄧㄢ", "yin": "ㄧㄣ", "yang": "ㄧㄤ", "ying": "ㄧㄥ", "yong": "ㄩㄥ",
        "yu": "ㄩ", "yue": "ㄩㄝ", "yuan": "ㄩㄢ", "yun": "ㄩㄣ",
        "wu": "ㄨ", "wa": "ㄨㄚ", "wo": "ㄨㄛ", "wai": "ㄨㄞ", "wei": "ㄨㄟ",
        "wan": "ㄨㄢ", "wen": "ㄨㄣ", "wang": "ㄨㄤ", "weng": "ㄨㄥ",
        "a": "ㄚ", "o": "ㄛ", "e": "ㄜ", "er": "ㄦ", "ai": "ㄞ", "ei": "ㄟ",
        "ao": "ㄠ", "ou": "ㄡ", "an": "ㄢ", "en": "ㄣ", "ang": "ㄤ", "eng": "ㄥ",
    ]
}
