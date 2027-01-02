# pinyin-native — GIME 中国語（簡体）の変換エンジンと辞書

GIME Android の中国語モード（2 打の双拼 → ピンイン → 漢字）の変換部分。
**AOSP PinyinIME**（旧 Google 拼音）の C++ エンジンを NDK で焼き、辞書を新しい語彙で組み直したもの。
打ち方そのもの（ボタン → ピンイン）は Kotlin 側（`android/`）で、ここはピンインより後ろだけを持つ。
打ち方の仕様は `docs/gamepad-mapping.md` の「中国語簡体モード」節。

`hechima-wasm/`（mozc）と同じ立ち位置だが、**成果物を Release に置かない**。依存が無く 1 分かからずに
焼けるので、アプリのビルドのたびにソースから作る（`android/scripts/build-pinyin-native.sh`）。

## 使い方

```bash
bash pinyin-native/fetch-src.sh                    # 上流を固定コミットで取り、patches/ を当てる
bash pinyin-native/build-dict.sh                   # 辞書を組み立て → dist/dict_pinyin.dat、ゴールデンで照合
ANDROID_NDK=~/Android/Sdk/ndk/28.2.13676358 \
  ANDROID_ABI=arm64-v8a bash pinyin-native/build-android.sh   # → dist-android/<ABI>/libgime_pinyin.so と pinyin_cli

bash android/scripts/build-pinyin-native.sh        # 上の 3 つを回してアプリの jniLibs / assets に置く
```

開発機で変換を眺める:

```bash
echo "wo'men'yi'qi'qu'chi'fan'ba" | pinyin-native/.cache/bin/pinyin_cli pinyin-native/dist/dict_pinyin.dat
```

端末で照合する（.so と同じコンパイラ・同じフラグで焼いた CLI）:

```bash
adb push pinyin-native/dist-android/arm64-v8a/pinyin_cli pinyin-native/dist/dict_pinyin.dat \
  pinyin-native/tests/golden.tsv /data/local/tmp/gime-pinyin/
adb shell 'cd /data/local/tmp/gime-pinyin && ./pinyin_cli dict_pinyin.dat --golden golden.tsv'
```

### ★aarch64 の開発機でも .so が焼ける

Google は linux-aarch64 版の NDK を配っていない（mozc の `link_android.sh` が CI 専用なのはこのため）。
しかし NDK の **sysroot（ヘッダと .a / .so）と compiler-rt はホストに依存しない**ので、ホストの clang 19 と
`ld.lld-19` に渡せば焼ける（NDK r28 の clang も 19）。`build-android.sh` は NDK の clang が実行できなければ
自動でこちらに倒れる。足りなかったのは `libunwind.a`（resource-dir の `lib/linux/<arch>/`）だけ。
mozc で同じことができないのは、abseil / protobuf の大きなビルドまで要るから。

2026-11-21 に、開発機で焼いた `pinyin_cli` が **Pixel 10 の上でゴールデン 29/29** を出した（辞書の md5 も一致）。

## 構成

| パス | 中身 |
|---|---|
| `fetch-src.sh` | 上流 `platform/packages/inputmethods/PinyinIME` を `49aebad1c1cf`（2014-05-14・上流の最終）で取る |
| `patches/0001-dictlist-save-uint32.patch` | ★**上流の辞書ビルダは 64 ビット環境で読めない辞書を書く**のを直す（保存は `sizeof(size_t)`、読み込みは `uint32`。差がちょうど 76 バイト = 19 個 × 4） |
| `patches/0002-matrixsearch-candidate-range.patch` | ★**上流の `im_get_candidate` は番号の範囲を見ない**のを直す（下の「エンジンの振る舞い」） |
| `stub/cutils/log.h` | 上流が唯一外に依存する `<cutils/log.h>` を空のマクロで塞ぐ |
| `jni/gime_pinyin_jni.cc` | 自前の JNI（Kotlin = `com.gime.android.engine.PinyinNative`）。上流の JNI は Java のクラス名が AOSP 固定なので使わない |
| `tools/merge_dict.py` | 原文辞書の組み立て（下の「辞書」） |
| `tools/supplement.txt` | 自前の補足語彙（どの資料にも無い新しい語） |
| `tools/dictbuilder_main.cpp` | 原文 → バイナリ辞書（上流のビルダの出力先を引数にしただけ） |
| `tools/pinyin_cli.cpp` | 照合 CLI。`--golden` で「ピンイン → 期待する 1 位」を照合。**学習は毎回まっさら** |
| `tests/golden.tsv` | ゴールデン（基本・多音字・ü の綴り・HanLP から足した語・補足） |

## 辞書

AOSP の辞書は 2010 年ごろの語彙で、**微信が無い**（智能手机・二维码・支付宝はある）。新しい語を足す。
**どれもコピーレフトではない**（GIME は 2026-08 に中国語を外したとき、CC-CEDICT〈CC-BY-SA〉と
libchewing〈LGPL〉が配布物から消えたのが実体だった。その状態を保つ）。

| 役割 | 資料（コミット固定） | ライセンス |
|---|---|---|
| 土台 | AOSP PinyinIME `jni/data/rawdict_utf16_65105_freq.txt` | Apache 2.0（repo の `MODULE_LICENSE_APACHE2` + `NOTICE`。辞書単体の出典表記は無い） |
| 語彙と頻度 | [HanLP](https://github.com/hankcs/HanLP) 1.x `CoreNatureDictionary.txt`（15.3 万語） | Apache 2.0。★**製品説明に HanLP のリンクと授権を載せる**のが条件 |
| 語の読み | [phrase-pinyin-data](https://github.com/mozillazg/phrase-pinyin-data) `pinyin.txt` / HanLP `pinyin/pinyin.txt` | MIT / Apache 2.0 |
| 字の読み | [pinyin-data](https://github.com/mozillazg/pinyin-data) `pinyin.txt` | MIT |
| 補足 | `tools/supplement.txt` | GIME 自前 |

組み方: AOSP の原文はそのまま（多音字の**字ごとの読み分けの頻度**はここにしか無い）→ HanLP にしかない
2〜4 字の語を足す（頻度は共通語の比の中央値 ≒ 6.575 倍で AOSP の尺度へ）→ 補足を足す（HanLP より優先）。
2026-11-21 時点で 65,105 → 84,066 語・1.4MB。

### ★知っておくこと

- **phrase-pinyin-data は repo が MIT 表示でも、`cc_cedict.txt` / `large_pinyin.txt` / `zdic_*.txt` の中身は
  CC-BY-SA や汉典の抜き出し**。読むのは `pinyin.txt` だけ。しかも `pinyin.txt` は**語彙リストではなく**
  「多音字を含む語の読み表」（「今天」すら無い）なので、読みにだけ使う
- ★**PinyinIME は綴りの一覧を辞書の中身から作る**。AOSP に無い綴りを持ち込むと探索が壊れる ——
  phrase-pinyin-data の「从略 cóng lüè」が `lve` を持ち込み、`lv'xing` で `matrixsearch.cpp` の assert が
  落ちた。PinyinIME の綴りは **ü 単独 = `lv` `nv`、üe = `lue` `nue`**。`merge_dict.py` は üe を直したうえで、
  AOSP に無い綴りを持つ語を足さない（補足リストなら止める）
- ★**上流の assert は開発機の CLI で生かしたまま照合する**。`.so` は AOSP の release ビルドと同じく
  `-DNDEBUG` で焼くので、端末では黙って壊れた探索になる。上の綴りの汚染はこれで見つかった
- ビルダは **5 字以上の語**と、**頻度 60 未満の複数字語**を黙って捨てる。HanLP から足した 10.7 万語のうち
  残るのは 1.9 万語。躺平は HanLP にあるが頻度が低くて落ちる → 補足リストで拾っている
- rime-pinyin-simp（Apache 2.0）は**中身が PinyinIME の辞書そのもの**（ヘッダに "Derived from android open
  source project"）。rime-ice / rime-frost / libpinyin は GPL-3、wordfreq と OpenSubtitles の頻度表はデータが CC-BY-SA

## 注音（繁體・台湾）の辞書

`dist/dict_zhuyin.dat`（2026-11-24 時点で 16.3 万語・2.9MB）と、字の声調の表 `dist/zhuyin_tones.tsv`。
`tools/merge_zhuyin.py` が **小麥注音（openvanilla/McBopomofo, MIT）** の `Source/Data/` から組み立てる
（コミット固定。`build-dict.sh` の `MCBPMF`）。

- 資料: `BPMFBase.txt`（字・注音・ピンイン）/ `BPMFMappings.txt`（語・注音）/ `phrase.occ`（出現回数）/
  `heterophony{1,2,3}.list`（多音字の主・第二・第三の読み）。頻度は**小麥注音の開発者が自前で維持している
  コーパス**から数えたもの（wiki「詞庫開發說明」）。libchewing（LGPL）由来という記述はどこにも無い
- 多音字の頻度は小麥注音の `main_compiler.py` と同じ割り振り（主 = 全部 / 第二 ≒ 2 割 / 第三 ≒ 4 分 / ほか = ごく低い）
- 出現 0 回の語も残す（語は PinyinIME の足切り 60 を下限に）。手で整えた語彙を落とさない
- ★**有効字の一覧（AOSP の `valid_utf16.txt`）は使わない**（簡体寄りで繁體の字を捨てる）。`dictbuilder` に `-` を渡す
- ★**PinyinIME は声調を持たない**。声調は `zhuyin_tones.tsv`（字 → `hao3 hao4` のような綴り+声調）に出し、
  GIME 側（`ChineseComposer`）が打った声調と合う候補を前に出す。★表は**読みの順位を持たない**（主な読みも
  ごく稀な読みも同じ「合う」）。小麥注音の主な読みが字典と違う字がある（嗎 = ㄇㄚ）が、それも小麥注音に従う
- ゴールデン = `tests/golden_zhuyin.tsv`（軟體・資訊・網路・計程車・我想去台北 など）

## エンジンの振る舞い（JNI を使う側が知っておくこと）

開発機で確かめた（`gime_pinyin_jni.cc` の冒頭にも書いてある）:

- 入力は ASCII の綴りで、**音節を `'` で区切ると結果が変わる**（`xian` 先 / `xi'an` 西安）。
  GIME の 2 打式は音節の境目を必ず知っているので、常に区切って渡す
- 候補 0 は**常に文全体**（部分確定した字も含む）。候補 1 以降は、確定済みの位置から先の語
- ★**件数（`im_search` の戻り値）より先の番号を引くと NULL**（patches/0002）。上流は範囲を見ず、前の探索の
  残骸や並べ替えの作業領域を字として返していた。GIME は件数を見ずに 40 件まで引くので、候補の少ない音節
  （ㄘㄚ = 8 件など）で**空白・ハングル・関係ない字**が候補に出た（2027-01）。1 位だけのゴールデンでは見えない
  → `pinyin_cli --golden` が綴りごとに「件数より先は返らない」も確かめる
- `im_choose` で先頭から部分確定していく。`fixed_len` = 確定した字数（＝音節数）
- 学習は**文全体を確定し終えたとき**に入り、`im_flush_cache` でユーザー辞書のファイルに書かれる
  （確定 → 開き直すと 1 位が入れ替わるのを確認）
- 綴りは 40 字まで（`kMaxSearchSteps`。区切りの `'` も数える）≒ 10 音節

## iOS（偵察・2026-11-25）

`apple/` = GIME iOS に載せられるかを確かめる SPM パッケージ（**アプリには繋いでいない**）。
CI = `.github/workflows/gime-ios-pinyin.yml`（`pinyin-native/**` を触る PR で走る）。

- C の窓口 `apple/Sources/PinyinIME/include/gime_pinyin.h` = JNI と同じ関数・同じ意味（Swift は C++ を直接呼べない）
- 上流のソースと辞書は `apple/assemble.sh` が毎回コピーする（SPM はパッケージの外を読めない）
- **結果（PR #841）**: 辞書は macOS のホスト（Apple clang 17）でも焼けてゴールデン 29/29・17/17。
  iOS シミュレータで 你好・微信・軟體・部分確定と音節の位置が通り、実機（arm64）向けもコンパイルが通る
- ★**辞書の md5 は Linux と macOS で違う**（大きさ・語数・ゴールデンは同じ）。ビルダが `qsort` で並べるので、
  同じ順位の語の並びが C ライブラリで変わる。中身の差ではない
- ★SPM の資源を `Resources` という名前のフォルダで `.copy` すると、iOS の署名が「bundle format unrecognized」で落ちる
- **2026-11-25 に GIME iOS に繋いだ**: `project.yml` の `packages:` が `pinyin-native/apple` を参照し、GIME が
  `PinyinIME` を使う（辞書はアプリに同梱）。★なので **iOS のビルドは xcodegen の前に fetch-src → build-dict → assemble が要る**

## ライセンス

上流の PinyinIME と、ここのパッチ・JNI・ツールは Apache 2.0。辞書は上の表の資料の組み合わせ。
アプリのライセンス画面には PinyinIME（AOSP）と HanLP の Apache 2.0、phrase-pinyin-data と pinyin-data の MIT を載せる。
