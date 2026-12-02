#!/bin/bash
# GIME 中国語の辞書（PinyinIME のバイナリ辞書）を組み立てて、ゴールデンで照合する。
#
#   bash pinyin-native/fetch-src.sh      # 先に 1 回
#   bash pinyin-native/build-dict.sh     # → pinyin-native/dist/dict_pinyin.dat
#
# 開発機（aarch64 の Linux）でも CI（x86_64 の Linux・macOS）でも走る。ホストの C++ コンパイラだけで足りる
# （NDK は要らない）。★辞書はアーキテクチャに依存しない（リトルエンディアン・固定幅の型だけ）。
#
# 資料はコミットを固定して取る（README の「辞書」節）。キャッシュ = .cache/data/。
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
SRC=${PINYINIME_SRC:-$HERE/.src/PinyinIME}
CACHE=$HERE/.cache
OUT=${OUT_DIR:-$HERE/dist}
CXX=${CXX:-c++}
[ -f "$SRC/jni/include/pinyinime.h" ] || { echo "[build-dict] 先に fetch-src.sh を走らせてください: $SRC" >&2; exit 1; }
mkdir -p "$CACHE/data" "$CACHE/bin" "$OUT"
# macOS（CI の iOS 偵察）には md5sum が無いことがある
md5sum() { if command -v md5sum >/dev/null; then command md5sum "$@"; else md5 -r "$@"; fi; }

# --- 資料（コミット固定） ---
HANLP=dadd5c76a53eb05cc84720628b89e4a334d5d753          # hankcs/HanLP 1.x（Apache 2.0）
PHRASE=4afa3226ce53c9138b939e83c3bb294dbe0da511         # mozillazg/phrase-pinyin-data（MIT）
CHARPY=fe29ad32bdf352b31a02b9936e537f575432e9a6         # mozillazg/pinyin-data（MIT）
MCBPMF=649bb975a1b12bc04729b9fa91958fd452eb003f         # openvanilla/McBopomofo（MIT）— 注音（繁體）の辞書
fetch() {  # <保存名> <URL>
  [ -s "$CACHE/data/$1" ] || curl -fsSL -o "$CACHE/data/$1" "$2"
}
fetch "hanlp-core-$HANLP.txt"   "https://raw.githubusercontent.com/hankcs/HanLP/$HANLP/data/dictionary/CoreNatureDictionary.txt"
fetch "hanlp-pinyin-$HANLP.txt" "https://raw.githubusercontent.com/hankcs/HanLP/$HANLP/data/dictionary/pinyin/pinyin.txt"
fetch "phrase-$PHRASE.txt"      "https://raw.githubusercontent.com/mozillazg/phrase-pinyin-data/$PHRASE/pinyin.txt"
fetch "char-$CHARPY.txt"        "https://raw.githubusercontent.com/mozillazg/pinyin-data/$CHARPY/pinyin.txt"
for f in BPMFBase.txt BPMFMappings.txt phrase.occ heterophony1.list heterophony2.list heterophony3.list; do
  fetch "mcbpmf-$MCBPMF-$f" "https://raw.githubusercontent.com/openvanilla/McBopomofo/$MCBPMF/Source/Data/$f"
done

# --- ホスト用のツール（ビルダ・照合 CLI） ---
SHARE=(dictbuilder dictlist dicttrie lpicache matrixsearch mystdlib ngram pinyinime
       searchutility spellingtable spellingtrie splparser sync userdict utf16char utf16reader)
SHARE_SRC=()
for s in "${SHARE[@]}"; do SHARE_SRC+=("$SRC/jni/share/$s.cpp"); done
CXXFLAGS=(-O2 -w -I "$HERE/stub" -I "$SRC/jni/include")
# ★ビルダは ___BUILD_MODEL___ 付きで焼く（save_dict が有効になる）。照合 CLI は付けない（本番と同じ）
"$CXX" "${CXXFLAGS[@]}" -D___BUILD_MODEL___ -o "$CACHE/bin/dictbuilder" \
  "$HERE/tools/dictbuilder_main.cpp" "${SHARE_SRC[@]}" -lpthread
"$CXX" "${CXXFLAGS[@]}" -o "$CACHE/bin/pinyin_cli" \
  "$HERE/tools/pinyin_cli.cpp" "${SHARE_SRC[@]}" -lpthread

# --- 原文辞書の組み立て → バイナリ化 ---
python3 -I "$HERE/tools/merge_dict.py" \
  --aosp "$SRC/jni/data/rawdict_utf16_65105_freq.txt" \
  --hanlp-core "$CACHE/data/hanlp-core-$HANLP.txt" \
  --hanlp-pinyin "$CACHE/data/hanlp-pinyin-$HANLP.txt" \
  --phrase-pinyin "$CACHE/data/phrase-$PHRASE.txt" \
  --char-pinyin "$CACHE/data/char-$CHARPY.txt" \
  --supplement "$HERE/tools/supplement.txt" \
  --out "$CACHE/rawdict_utf16.txt"
rm -f "$OUT/dict_pinyin.dat"  # 古い成果物を照合しないよう、消してから作る
"$CACHE/bin/dictbuilder" "$CACHE/rawdict_utf16.txt" "$SRC/jni/data/valid_utf16.txt" \
  "$OUT/dict_pinyin.dat" > "$CACHE/dictbuilder.log"
grep -h "lemma num" "$CACHE/dictbuilder.log" | sed 's/^/[build-dict] /'

# --- 照合 ---
"$CACHE/bin/pinyin_cli" "$OUT/dict_pinyin.dat" --golden "$HERE/tests/golden.tsv"
ls -l "$OUT/dict_pinyin.dat" | awk '{print "[build-dict] " $5 " bytes  " $9}'
md5sum "$OUT/dict_pinyin.dat" | sed 's/^/[build-dict] md5 /'

# --- 注音（繁體・台湾）の辞書 + 字の声調の表 ---
# ★有効字の一覧（AOSP の valid_utf16.txt）は簡体寄りなので使わない（`-`）
M="$CACHE/data/mcbpmf-$MCBPMF"
python3 -I "$HERE/tools/merge_zhuyin.py" \
  --base "$M-BPMFBase.txt" --mappings "$M-BPMFMappings.txt" --occ "$M-phrase.occ" \
  --hetero1 "$M-heterophony1.list" --hetero2 "$M-heterophony2.list" --hetero3 "$M-heterophony3.list" \
  --aosp "$SRC/jni/data/rawdict_utf16_65105_freq.txt" \
  --out "$CACHE/rawdict_zhuyin_utf16.txt" --tones "$OUT/zhuyin_tones.tsv"
rm -f "$OUT/dict_zhuyin.dat"
"$CACHE/bin/dictbuilder" "$CACHE/rawdict_zhuyin_utf16.txt" - "$OUT/dict_zhuyin.dat" > "$CACHE/dictbuilder_zhuyin.log"
grep -h "lemma num" "$CACHE/dictbuilder_zhuyin.log" | sed 's/^/[build-dict] 注音: /'
"$CACHE/bin/pinyin_cli" "$OUT/dict_zhuyin.dat" --golden "$HERE/tests/golden_zhuyin.tsv"
ls -l "$OUT/dict_zhuyin.dat" "$OUT/zhuyin_tones.tsv" | awk '{print "[build-dict] " $5 " bytes  " $9}'
md5sum "$OUT/dict_zhuyin.dat" | sed 's/^/[build-dict] md5 /'
