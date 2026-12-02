"""GIME 注音（繁體・台湾）の原文辞書と、字の声調の表を組み立てる。

    python3 -I merge_zhuyin.py --base BPMFBase.txt --mappings BPMFMappings.txt --occ phrase.occ \
        --hetero1 heterophony1.list --hetero2 heterophony2.list --hetero3 heterophony3.list \
        --aosp <rawdict_utf16_65105_freq.txt> --out <rawdict_zhuyin_utf16.txt> --tones <zhuyin_tones.tsv>

資料 = 小麥注音（openvanilla/McBopomofo）の `Source/Data/`（MIT。頻度は小麥注音の開発者が自前で
維持しているコーパスから数えたもの。wiki「詞庫開發說明」）。

- 字: BPMFBase.txt（字 注音 ピンイン 鍵 文字コード）。ピンインの列は PinyinIME と同じ綴り（nv3 / lue4）
- 語: BPMFMappings.txt（語 注音…）。注音 → ピンインは字の表から引く
- 頻度: phrase.occ（出現回数）。**多音字の割り振りは小麥注音の main_compiler.py と同じ**:
  主な読み（heterophony1）= 全部、第二（2）≒ 2 割、第三（3）≒ 4 分、どの表にも無い読み = ごく低い
- 出現 0 回の語は 0.5 回として残す（小麥注音の frequency_builder と同じ）。★PinyinIME のビルダは
  頻度 60 未満の複数字語を捨てるので、語は 60 を下限にする（手で整えた語彙を落とさない）

★PinyinIME は声調を持たない。声調は `--tones` の表（字 → 「綴り+声調」の一覧）に出し、
  GIME 側で候補の並べ替えに使う。
★AOSP に無い綴りは足さない（PinyinIME は綴りの一覧を辞書から作るので、持ち込むと探索が壊れる。
  merge_dict.py と同じ守り）。
"""
import argparse
import re

TONE_MARKS = {"ˊ": 2, "ˇ": 3, "ˋ": 4, "˙": 5}
HAN = re.compile(r"^[㐀-䶿一-鿿豈-﫿]+$")
MAX_WORD = 4            # PinyinIME のビルダは 5 字以上を捨てる
MIN_WORD_FREQ = 60.0    # PinyinIME のビルダの足切り（複数字語）
RARE_FACTOR = 1e-4      # どの heterophony 表にも無い多音字の読み
H2_FACTOR = 10 ** -0.69314718055994   # 小麥注音は log10 の頻度から ln(2) を引いている = 実効 ×0.2
H3_FACTOR = H2_FACTOR ** 2
TOP_FREQ = 4828294.50885  # AOSP の「的」の頻度。尺度をこれに合わせる


def split_tone(bpmf: str):
    """注音 1 音節 → (声調なしの注音, 声調 1-5)"""
    if bpmf and bpmf[-1] in TONE_MARKS:
        return bpmf[:-1], TONE_MARKS[bpmf[-1]]
    return bpmf, 1


def read_hetero(path):
    out = {}
    with open(path, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) >= 2:
                out.setdefault(parts[0], parts[1])
    return out


def main():
    ap = argparse.ArgumentParser()
    for name in ("base", "mappings", "occ", "hetero1", "hetero2", "hetero3", "aosp", "out", "tones"):
        ap.add_argument(f"--{name}", required=True)
    a = ap.parse_args()

    # AOSP の綴り（PinyinIME が知っている音節）
    spellings = set()
    with open(a.aosp, encoding="utf-16") as f:
        for line in f:
            spellings.update(line.split()[3:])

    occ = {}
    with open(a.occ, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) == 2:
                occ[parts[0]] = float(parts[1])

    h1, h2, h3 = read_hetero(a.hetero1), read_hetero(a.hetero2), read_hetero(a.hetero3)

    # 字: 読み・声調・注音 → ピンインの対応
    bpmf2py = {}
    char_readings = {}  # 字 -> [(注音+声調, 綴り, 声調)]
    with open(a.base, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) < 3 or not HAN.match(parts[0]) or len(parts[0]) != 1:
                continue
            ch, bpmf = parts[0], parts[1]
            py = re.sub(r"[0-9]", "", parts[2])
            toneless, tone = split_tone(bpmf)
            bpmf2py.setdefault(toneless, py)
            char_readings.setdefault(ch, []).append((bpmf, py, tone))

    top = max((occ.get(c, 0.0) for c in char_readings), default=1.0)
    scale = TOP_FREQ / top

    entries = {}   # (語, 綴りの並び) -> 頻度
    tones = {}     # 字 -> {綴り+声調}
    rejected = 0

    def put(word, syllables, freq):
        nonlocal rejected
        if not all(s in spellings for s in syllables):
            rejected += 1
            return
        key = (word, tuple(syllables))
        entries[key] = max(entries.get(key, 0.0), freq)

    for ch, readings in char_readings.items():
        base = occ.get(ch, 0.0)
        for bpmf, py, tone in readings:
            if ch not in h1 or h1[ch] == bpmf:
                f = base
            elif h2.get(ch) == bpmf:
                f = base * H2_FACTOR
            elif h3.get(ch) == bpmf:
                f = base * H3_FACTOR
            else:
                f = base * RARE_FACTOR
            put(ch, [py], max(f * scale, 0.5))
            if py in spellings:
                tones.setdefault(ch, set()).add(f"{py}{tone}")

    missing = 0
    with open(a.mappings, encoding="utf-8") as f:
        for line in f:
            parts = line.split()
            if len(parts) < 3:
                continue
            word, sylls = parts[0], parts[1:]
            if not HAN.match(word) or len(word) != len(sylls) or len(word) > MAX_WORD:
                continue
            py = []
            for s in sylls:
                p = bpmf2py.get(split_tone(s)[0])
                if p is None:
                    break
                py.append(p)
            if len(py) != len(sylls):
                missing += 1
                continue
            freq = max(occ.get(word, 0.0), 0.5) * scale
            put(word, py, max(freq, MIN_WORD_FREQ))

    with open(a.out, "w", encoding="utf-16-le", newline="\n") as f:
        f.write("﻿")
        for (word, sylls), freq in sorted(entries.items()):
            f.write(f"{word} {freq:.6f} 0 {' '.join(sylls)}\n")
    with open(a.tones, "w", encoding="utf-8") as f:
        for ch in sorted(tones):
            f.write(f"{ch}\t{' '.join(sorted(tones[ch]))}\n")

    words = sum(1 for (w, _) in entries if len(w) > 1)
    print(f"[merge_zhuyin] scale={scale:.3f} 字={len(entries) - words} 語={words}"
          f" 綴りが AOSP に無くて見送り={rejected} 注音を引けず見送り={missing} 声調の表={len(tones)} 字")


if __name__ == "__main__":
    main()
