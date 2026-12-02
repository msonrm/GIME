#!/bin/bash
# 偵察用パッケージ（pinyin-native/apple/）に、上流のソースと辞書を置く。
#
#   bash pinyin-native/fetch-src.sh
#   bash pinyin-native/build-dict.sh
#   bash pinyin-native/apple/assemble.sh
#
# SPM はパッケージの外のソースを読めないので、毎回コピーする（どちらも git には入れない）。
# ★古い成果物を検査しないよう、消してから置く。
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
ROOT=$(cd "$HERE/.." && pwd)
SRC=${PINYINIME_SRC:-$ROOT/.src/PinyinIME}
DIST=${OUT_DIR:-$ROOT/dist}
UP=$HERE/Sources/PinyinIME/upstream
RES=$HERE/Tests/PinyinIMETests/Dicts
[ -f "$SRC/jni/include/pinyinime.h" ] || { echo "[assemble] 先に fetch-src.sh: $SRC" >&2; exit 1; }
[ -f "$DIST/dict_pinyin.dat" ] && [ -f "$DIST/dict_zhuyin.dat" ] || { echo "[assemble] 先に build-dict.sh: $DIST" >&2; exit 1; }

rm -rf "$UP" "$RES"
mkdir -p "$UP/share" "$UP/include" "$UP/stub" "$RES"
# Android の .so と同じ 15 本（dictbuilder.cpp は辞書を焼くときだけ要る）
for s in dictlist dicttrie lpicache matrixsearch mystdlib ngram pinyinime searchutility \
         spellingtable spellingtrie splparser sync userdict utf16char utf16reader; do
  cp "$SRC/jni/share/$s.cpp" "$UP/share/"
done
cp "$SRC/jni/include/"*.h "$UP/include/"
cp -R "$ROOT/stub/." "$UP/stub/"
cp "$DIST/dict_pinyin.dat" "$DIST/dict_zhuyin.dat" "$RES/"
echo "[assemble] upstream $(ls "$UP/share" | wc -l | tr -d ' ') 本 + 辞書 2 つ → $HERE"
