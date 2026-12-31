#!/bin/bash
# リリースの APK / AAB を配る前に中身を確かめる。
#
#   ZIPALIGN=<build-tools>/zipalign bash android/scripts/check-release-artifacts.sh app-release.apk app-release.aab
#
# 見るもの（どれも**ビルドは緑のまま通り**、Play の審査か実機で初めて分かる）:
#   1. 変換エンジンと辞書が入っているか（無くてもアプリは起動し、変換だけが動かない）
#   2. ABI が arm64-v8a と x86_64 だけか（32 ビット用が混ざると、変換できない端末へ配られる）
#   3. 全部の .so が 16 KB ページに対応しているか（Google Play の要件）
#
# 要るもの: unzip・readelf（binutils）。ZIPALIGN は APK の中の並びを見るのに使う（無ければ飛ばす）
set -euo pipefail

ABIS=(arm64-v8a x86_64)
LIBS=(libhechima.so libgime_pinyin.so)
ASSETS=(mozc.data pinyin/dict_pinyin.dat pinyin/dict_zhuyin.dat pinyin/zhuyin_tones.tsv)
PAGE=16384

[ $# -ge 1 ] || { echo "使い方: $0 <app-release.apk> [app-release.aab]" >&2; exit 2; }

TMP=$(mktemp -d)
trap 'rm -rf "$TMP"' EXIT
NG=0
ng() { echo "::error::$*"; NG=1; }

for FILE in "$@"; do
  # AAB は中身が base/ の下にある
  case "$FILE" in
    *.aab) ROOT="base/" ;;
    *)     ROOT="" ;;
  esac
  echo "== $FILE"
  LIST=$(unzip -Z1 "$FILE")
  has() { grep -qxF "$1" <<< "$LIST"; }

  for A in "${ASSETS[@]}"; do
    has "${ROOT}assets/$A" || ng "$FILE: 辞書が入っていない: $A"
  done
  for ABI in "${ABIS[@]}"; do
    for L in "${LIBS[@]}"; do
      has "${ROOT}lib/$ABI/$L" || ng "$FILE: 変換エンジンが入っていない: $ABI/$L"
    done
  done

  FOUND=$(sed -n "s|^${ROOT}lib/\([^/]*\)/.*\.so$|\1|p" <<< "$LIST" | sort -u)
  for ABI in $FOUND; do
    [[ " ${ABIS[*]} " == *" $ABI "* ]] || ng "$FILE: 対象外の ABI が混ざっている: $ABI"
  done

  # .so の LOAD セグメントの並びが 16 KB 以上か
  DIR="$TMP/$(basename "$FILE")"
  mkdir -p "$DIR"
  unzip -q "$FILE" "${ROOT}lib/*" -d "$DIR" || ng "$FILE: .so が 1 つも無い"
  while IFS= read -r SO; do
    MIN=""
    for ALIGN in $(readelf -lW "$SO" | awk '$1 == "LOAD" { print $NF }'); do
      V=$((ALIGN))
      if [ -z "$MIN" ] || [ "$V" -lt "$MIN" ]; then MIN=$V; fi
    done
    if [ -z "$MIN" ] || [ "$MIN" -lt "$PAGE" ]; then
      ng "16 KB ページに対応していない: ${SO#"$DIR/"} (並び = ${MIN:-不明})"
    else
      echo "  16 KB OK  ${SO#"$DIR/"}"
    fi
  done < <(find "$DIR" -name '*.so' | sort)

  # APK の中での .so の位置も 16 KB 境界か（AAB は Play が APK を組むときに揃える）
  if [ -z "$ROOT" ]; then
    if [ -n "${ZIPALIGN:-}" ]; then
      "$ZIPALIGN" -c -P 16 4 "$FILE" || ng "$FILE: .so の位置が 16 KB 境界に揃っていない (zipalign -P 16)"
    else
      echo "  (ZIPALIGN が無いので APK の中の並びは見ていない)"
    fi
  fi
done

[ "$NG" = 0 ] || exit 1
echo "確認できた: エンジン・辞書・ABI・16 KB ページ"
