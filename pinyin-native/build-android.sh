#!/bin/bash
# AOSP PinyinIME + gime_pinyin_jni.cc → Android の libgime_pinyin.so
#
#   bash pinyin-native/fetch-src.sh
#   ANDROID_NDK=$ANDROID_HOME/ndk/28.2.13676358 bash pinyin-native/build-android.sh
#   → pinyin-native/dist-android/<ABI>/libgime_pinyin.so
#
# コンパイラは 2 通り:
#   - NDK 同梱の clang（CI = x86_64 の Linux）
#   - ★ホストの clang + NDK の sysroot と実行時ライブラリ（開発機 = aarch64 の Linux）。
#     Google は linux-aarch64 版の NDK を配っていないが、sysroot（ヘッダと .a / .so）と
#     compiler-rt は**ホストに依存しない**ので借りられる。NDK r28 の clang は 19 で、
#     Debian の clang 19 / ld.lld-19 と揃う。mozc（libhechima.so）と違って依存が無いから効く手
#   NDK の clang が実行できなければ自動でホストの clang に倒れる。CLANG= で明示もできる。
#
# 任意:
#   ANDROID_ABI = arm64-v8a（既定）/ x86_64
#   ANDROID_API = 28（GIME Android の minSdk）
#   OUT_DIR     = 出力先（既定: dist-android/<ABI>/）
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
SRC=${PINYINIME_SRC:-$HERE/.src/PinyinIME}
: "${ANDROID_NDK:?ANDROID_NDK (NDK のルート) を設定してください}"
ANDROID_ABI=${ANDROID_ABI:-arm64-v8a}
ANDROID_API=${ANDROID_API:-28}
OUT_DIR=${OUT_DIR:-$HERE/dist-android/$ANDROID_ABI}
[ -f "$SRC/jni/include/pinyinime.h" ] || { echo "[build-android] 先に fetch-src.sh を走らせてください: $SRC" >&2; exit 1; }

case "$ANDROID_ABI" in
  arm64-v8a) TRIPLE=aarch64-linux-android; RT_ARCH=aarch64 ;;
  x86_64)    TRIPLE=x86_64-linux-android;  RT_ARCH=x86_64 ;;
  *) echo "[build-android] 未対応の ABI: $ANDROID_ABI" >&2; exit 1 ;;
esac

PREBUILT=$(ls -d "$ANDROID_NDK"/toolchains/llvm/prebuilt/*/ 2>/dev/null | head -1)
[ -n "$PREBUILT" ] || { echo "[build-android] NDK の prebuilt が見つかりません: $ANDROID_NDK" >&2; exit 1; }
SYSROOT="${PREBUILT}sysroot"
RESOURCE_DIR=$(ls -d "${PREBUILT}"lib/clang/*/ | head -1)

LINK_EXTRA=()
if [ -z "$CLANG" ] && "${PREBUILT}bin/clang++" --version > /dev/null 2>&1; then
  CLANG="${PREBUILT}bin/clang++"
  echo "[build-android] NDK の clang: $CLANG"
else
  CLANG=${CLANG:-clang++}
  LLD=$(command -v ld.lld || command -v ld.lld-19 || true)
  [ -n "$LLD" ] || { echo "[build-android] ld.lld が要ります（apt の lld）" >&2; exit 1; }
  # ホストの clang に NDK の sysroot と compiler-rt（resource-dir）を渡す
  LINK_EXTRA=(--ld-path="$LLD" -resource-dir "$RESOURCE_DIR" --rtlib=compiler-rt
              --unwindlib=libunwind -L "${RESOURCE_DIR}lib/linux/$RT_ARCH")
  echo "[build-android] ホストの clang + NDK sysroot: $("$CLANG" --version | head -1)"
fi

mkdir -p "$OUT_DIR"
SHARE=(dictlist dicttrie lpicache matrixsearch mystdlib ngram pinyinime searchutility
       spellingtable spellingtrie splparser sync userdict utf16char utf16reader)
SOURCES=("$HERE/jni/gime_pinyin_jni.cc")
for s in "${SHARE[@]}"; do SOURCES+=("$SRC/jni/share/$s.cpp"); done

# -DNDEBUG: 上流の assert は開発用（AOSP の release ビルドと同じく外す）。
#   ★外す前に開発機の pinyin_cli（assert 有効）でゴールデンを通すこと —— lv'xing の assert で
#   辞書の綴りの汚染が見つかった（tools/merge_dict.py）
# -static-libstdc++: libc++ を .so に閉じ込める（libc++_shared.so を同梱しない）
"$CLANG" --target="${TRIPLE}${ANDROID_API}" --sysroot="$SYSROOT" \
  -O2 -fPIC -DNDEBUG -w \
  -I "$HERE/stub" -I "$SRC/jni/include" \
  -shared -o "$OUT_DIR/libgime_pinyin.so" \
  "${SOURCES[@]}" \
  -static-libstdc++ -Wl,--gc-sections -Wl,-z,max-page-size=16384 -Wl,--no-undefined -Wl,--strip-all \
  "${LINK_EXTRA[@]}"

# 端末で照合する CLI（libhechima の hechima_cli と同じ役）。.so と同じコンパイラ・同じフラグで焼く:
#   adb push pinyin_cli dict_pinyin.dat golden.tsv /data/local/tmp/
#   adb shell 'cd /data/local/tmp && ./pinyin_cli dict_pinyin.dat --golden golden.tsv'
# ★こちらは -DNDEBUG を付けない（上流の assert を生かしたまま端末で回す）
CLI_SOURCES=("$HERE/tools/pinyin_cli.cpp")
for s in "${SHARE[@]}"; do CLI_SOURCES+=("$SRC/jni/share/$s.cpp"); done
"$CLANG" --target="${TRIPLE}${ANDROID_API}" --sysroot="$SYSROOT" \
  -O2 -fPIE -pie -w \
  -I "$HERE/stub" -I "$SRC/jni/include" \
  -o "$OUT_DIR/pinyin_cli" "${CLI_SOURCES[@]}" \
  -static-libstdc++ -Wl,-z,max-page-size=16384 "${LINK_EXTRA[@]}"

for f in libgime_pinyin.so pinyin_cli; do
  echo "[build-android] $(ls -l "$OUT_DIR/$f" | awk '{print $5}') bytes  $OUT_DIR/$f"
done
