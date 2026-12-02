#!/bin/bash
# GIME 中国語の変換エンジン（AOSP PinyinIME）と辞書を焼いて、Gradle が拾える場所に置く。
#
#   bash android/scripts/build-pinyin-native.sh
#
# 置き場:
#   app/src/main/jniLibs/<abi>/libgime_pinyin.so   … 変換エンジン + JNI（363KB 前後）
#   app/src/main/assets/pinyin/dict_pinyin.dat     … 簡体の辞書（1.4MB 前後）
#   app/src/main/assets/pinyin/dict_zhuyin.dat     … 注音（繁體）の辞書（2.9MB 前後）+ zhuyin_tones.tsv（字の声調）
#
# どちらも git には入れない（.gitignore 済み）。mozc（fetch-hechima-native.sh）と違って
# **Release を介さず毎回ソースから焼く** —— 依存が無く 1 分かからないので、古い成果物を
# 掴む余地を残さない。中身と手順は pinyin-native/README.md（公開ミラー msonrm/GIME にも載る）。
#
# 開発機（aarch64 の Linux）でも CI（x86_64）でも走る（pinyin-native/build-android.sh 参照）。
# 環境変数:
#   ANDROID_NDK  … NDK のルート（既定 = $ANDROID_HOME か ~/Android/Sdk の ndk/28.2.13676358）
#   PINYIN_ABIS  … 空白区切りの ABI（既定 = "arm64-v8a x86_64"）
#
# ★.so が無ければアプリは中国語モードを出さないだけで、ビルドも他のモードも動く。
set -e
HERE=$(cd "$(dirname "$0")" && pwd)
LABO=$(cd "$HERE/../.." && pwd)
APP="$HERE/../app"
NATIVE="$LABO/pinyin-native"
[ -d "$NATIVE" ] || { echo "[build-pinyin-native] pinyin-native/ が無い（android/ と同じ階層に置く）: $NATIVE" >&2; exit 1; }

SDK=${ANDROID_HOME:-$HOME/Android/Sdk}
export ANDROID_NDK=${ANDROID_NDK:-$SDK/ndk/28.2.13676358}
ABIS=${PINYIN_ABIS:-"arm64-v8a x86_64"}

bash "$NATIVE/fetch-src.sh"
bash "$NATIVE/build-dict.sh"
mkdir -p "$APP/src/main/assets/pinyin"
cp "$NATIVE/dist/dict_pinyin.dat" "$APP/src/main/assets/pinyin/dict_pinyin.dat"
# 注音（繁體）の辞書と、声調で候補を並べ替えるための字の声調の表
cp "$NATIVE/dist/dict_zhuyin.dat" "$APP/src/main/assets/pinyin/dict_zhuyin.dat"
cp "$NATIVE/dist/zhuyin_tones.tsv" "$APP/src/main/assets/pinyin/zhuyin_tones.tsv"
for abi in $ABIS; do
  ANDROID_ABI=$abi bash "$NATIVE/build-android.sh"
  mkdir -p "$APP/src/main/jniLibs/$abi"
  cp "$NATIVE/dist-android/$abi/libgime_pinyin.so" "$APP/src/main/jniLibs/$abi/"
done
echo "[build-pinyin-native] 置いた: assets/pinyin/dict_pinyin.dat と jniLibs/{$(echo $ABIS | tr ' ' ',')}/libgime_pinyin.so"
