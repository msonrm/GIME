#!/bin/bash
# AOSP PinyinIME（変換エンジン）を固定コミットで取ってきて patches/ を当てる。
#
#   bash pinyin-native/fetch-src.sh
#
# 置き場 = $PINYINIME_SRC（既定: pinyin-native/.src/PinyinIME。git には入れない）。
# 何度走らせてもよい（毎回 checkout --force で上流の状態に戻してから当て直す）。
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
SRC=${PINYINIME_SRC:-$HERE/.src/PinyinIME}
URL=https://android.googlesource.com/platform/packages/inputmethods/PinyinIME
# 上流の最終コミット（2014-05-14）。上流は止まっているので動かす理由は無い
COMMIT=49aebad1c1cfbbcaa9288ffed5161e79e57c3679

if [ ! -d "$SRC/.git" ]; then
  mkdir -p "$(dirname "$SRC")"
  git clone --quiet "$URL" "$SRC"
fi
git -C "$SRC" checkout --quiet --force "$COMMIT"
git -C "$SRC" clean --quiet -fdx
for p in "$HERE"/patches/*.patch; do
  git -C "$SRC" apply "$p"
  echo "[fetch-src] applied $(basename "$p")"
done
echo "[fetch-src] $SRC @ ${COMMIT:0:12}"
