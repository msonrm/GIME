"""GIME 中国語の原文辞書を組み立てる。

    python3 -I merge_dict.py --aosp <rawdict_utf16_65105_freq.txt> \
        --hanlp-core <CoreNatureDictionary.txt> --hanlp-pinyin <pinyin.txt> \
        --phrase-pinyin <phrase-pinyin-data/pinyin.txt> --char-pinyin <pinyin-data/pinyin.txt> \
        --supplement <supplement.txt> --out <rawdict_utf16.txt>

構成（どれもコピーレフトではない。README の「辞書」節を参照）:
  土台   = AOSP PinyinIME の原文辞書（Apache 2.0）。多音字の**字ごとの読み分けの頻度**はここにしか無い
  語彙   = HanLP 1.x CoreNatureDictionary（Apache 2.0）にしかない 2〜4 字の語
  読み   = phrase-pinyin-data の pinyin.txt（MIT）→ HanLP の pinyin.txt（Apache 2.0）→ 字の最頻読み
  補足   = supplement.txt（GIME 自前）。どの資料にも無い新しい語

★phrase-pinyin-data は repo が MIT 表示でも cc_cedict.txt / large_pinyin.txt / zdic_*.txt の中身は
  CC-BY-SA や汉典の抜き出し。**pinyin.txt 以外は読まない**。
★pinyin.txt は語彙リストではなく「多音字を含む語の読み表」（「今天」すら無い）。読みにだけ使う。
"""
import argparse
import re
import statistics
import unicodedata

# HanLP の語を足すときの字数（PinyinIME のビルダは 5 字以上を捨てる）
HAN_WORD = re.compile(r"^[一-鿿]{2,4}$")
# 補足リストの既定の頻度（AOSP の尺度。微信 ≒ 1.0 万、我们 ≒ 17 万）
SUPPLEMENT_DEFAULT_FREQ = 10000.0


def plain(syl: str) -> str:
    """声調記号・声調数字を落とし、ü を v にする（PinyinIME の綴り）。"""
    syl = syl.strip().lower().replace("u:", "v")
    syl = re.sub(r"[0-9]", "", syl)
    decomposed = unicodedata.normalize("NFD", syl.replace("ü", "v"))
    out = "".join(c for c in decomposed if unicodedata.category(c) != "Mn")
    # ★üe は l / n の後でも ue と綴る（PinyinIME の綴りは lue / nue。lve / nve は持たない）
    if out in ("lve", "nve"):
        out = out[0] + "ue"
    return out


def read_aosp(path):
    entries = []  # (word, freq, gbk, [syllable])
    char_best = {}  # 字 -> (freq, 最頻の読み)
    with open(path, encoding="utf-16") as f:
        for line in f:
            parts = line.split()
            if len(parts) < 4:
                continue
            word, freq, gbk, syllables = parts[0], float(parts[1]), parts[2], parts[3:]
            entries.append((word, freq, gbk, syllables))
            if len(word) == 1 and (word not in char_best or freq > char_best[word][0]):
                char_best[word] = (freq, syllables[0])
    return entries, char_best


def read_char_pinyin(path):
    """pinyin-data: `U+4E2D: zhōng,zhòng  # 中`。先頭の読みが最頻。"""
    first = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            m = re.match(r"U\+[0-9A-F]+:\s*([^#]+)#\s*(\S)", line)
            if m:
                first[m.group(2)] = plain(m.group(1).split(",")[0])
    return first


def read_phrase_readings(phrase_path, hanlp_path):
    readings = {}
    with open(phrase_path, encoding="utf-8") as f:  # `一个: yí gè`
        for line in f:
            line = line.split("#")[0].strip()
            if ":" not in line:
                continue
            word, py = (s.strip() for s in line.split(":", 1))
            syllables = [plain(s) for s in py.split()]
            if len(syllables) == len(word):
                readings.setdefault(word, syllables)
    with open(hanlp_path, encoding="utf-8") as f:  # `亭子=ting2,zi5`
        for line in f:
            if "=" not in line:
                continue
            word, py = line.strip().split("=", 1)
            syllables = [plain(s) for s in py.split(",")]
            if len(syllables) == len(word):
                readings.setdefault(word, syllables)
    return readings


def read_hanlp_core(path):
    """`词 词性1 頻度1 [词性2 頻度2 ...]` → 頻度の合計。"""
    freqs = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) < 3:
                continue
            try:
                freqs[parts[0]] = sum(int(x) for x in parts[2::2])
            except ValueError:
                continue
    return freqs


def read_supplement(path):
    """`词<TAB>pin yin[<TAB>頻度]`。# から行末は注記。"""
    out = []
    with open(path, encoding="utf-8") as f:
        for n, line in enumerate(f, 1):
            line = line.split("#")[0].rstrip()
            if not line.strip():
                continue
            cols = line.split("\t")
            word, syllables = cols[0].strip(), cols[1].split()
            freq = float(cols[2]) if len(cols) > 2 and cols[2].strip() else SUPPLEMENT_DEFAULT_FREQ
            if len(syllables) != len(word):
                raise SystemExit(f"supplement {n} 行目: 字数と音節数が合わない: {word} {syllables}")
            out.append((word, freq, [plain(s) for s in syllables]))
    return out


def main():
    ap = argparse.ArgumentParser()
    for name in ("aosp", "hanlp-core", "hanlp-pinyin", "phrase-pinyin", "char-pinyin", "supplement", "out"):
        ap.add_argument(f"--{name}", required=True)
    a = ap.parse_args()

    aosp, char_best = read_aosp(a.aosp)
    aosp_words = {e[0] for e in aosp}
    # ★PinyinIME は**綴りの一覧を辞書の中身から作る**。AOSP に無い綴り（lve など）を持ち込むと
    #   綴りの木が変わって探索が壊れる（lv'xing で matrixsearch.cpp の assert が落ちた）。
    #   足す語は AOSP の綴りだけでできているものに限る
    spellings = {s for e in aosp for s in e[3]}
    rejected = []
    char_first = read_char_pinyin(a.char_pinyin)
    readings = read_phrase_readings(a.phrase_pinyin, a.hanlp_pinyin)
    hanlp = read_hanlp_core(a.hanlp_core)

    # 尺度合わせ: 両方にある複数字語の「AOSP の頻度 / HanLP の頻度」の中央値
    ratios = [freq / hanlp[w] for (w, freq, _, _) in aosp if len(w) > 1 and hanlp.get(w, 0) > 0]
    scale = statistics.median(ratios)

    def reading_of(word):
        if word in readings:
            return readings[word]
        syllables = []
        for c in word:
            if c in char_best:
                syllables.append(char_best[c][1])
            elif c in char_first:
                syllables.append(char_first[c])
            else:
                return None
        return syllables

    extra = []
    for word in sorted(hanlp):  # 出力を決定的にする
        if word in aosp_words or not HAN_WORD.match(word):
            continue
        syllables = reading_of(word)
        if syllables is None:
            continue
        if not all(s in spellings for s in syllables):
            rejected.append((word, syllables))
            continue
        extra.append((word, hanlp[word] * scale, "0", syllables))

    # 補足リストは HanLP から足した語より優先する（躺平のように HanLP にはあるが頻度が低く、
    # ビルダの足切りで落ちる語を拾うため）。AOSP にある語は AOSP のまま
    supplement = []
    supplement_words = set()
    for word, freq, syllables in read_supplement(a.supplement):
        if word in aosp_words:
            continue
        if not all(s in spellings for s in syllables):
            # 補足リストは自前なので、綴りの誤りは黙って捨てずに止める
            raise SystemExit(f"supplement: PinyinIME に無い綴り: {word} {syllables}")
        supplement.append((word, freq, "0", syllables))
        supplement_words.add(word)
    extra = [e for e in extra if e[0] not in supplement_words]

    with open(a.out, "w", encoding="utf-16-le", newline="\n") as f:
        f.write("﻿")  # ビルダは BOM を要求する
        for word, freq, gbk, syllables in aosp + extra + supplement:
            f.write(f"{word} {freq:.6f} {gbk} {' '.join(syllables)}\n")

    kept = sum(1 for e in extra if e[1] >= 60)
    print(
        f"[merge_dict] scale={scale:.3f}（共通語 {len(ratios)}）"
        f" AOSP={len(aosp)} HanLP追加={len(extra)}（うち頻度60以上={kept}）補足={len(supplement)}"
    )
    if rejected:
        sample = " ".join(f"{w}({'/'.join(s)})" for w, s in rejected[:5])
        print(f"[merge_dict] AOSP に無い綴りで見送り={len(rejected)}: {sample}")


if __name__ == "__main__":
    main()
