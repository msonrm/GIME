# GiME — Gamepad IME

iPad / Android + ゲームパッドで日本語・英語・韓国語・**Devanagari**・**中国語（簡体字・注音）**を入力できる実験的アプリ。

日本語は iPad 版が [AzooKey](https://github.com/azooKey/AzooKeyKanaKanjiConverter)、Android 版が [Mozc](https://github.com/google/mozc)、中国語は両方とも [AOSP PinyinIME](https://android.googlesource.com/platform/packages/inputmethods/PinyinIME) を利用。どちらもゲームパッド入力を直接受け取り、自前のパイプラインで日本語入力を実現する。

- **iPad 版**: `Sources/GIME/` / Swift Playgrounds or Xcode でビルド
- **Android 版**: `android/` / Android Studio でビルド、または [Releases](https://github.com/msonrm/GIME/releases) から署名済み APK をダウンロード
  - Android アプリ名: **GIME**（applicationId: `com.msonrm.gime`）
  - Android 9 以上（64 ビット端末）
  - システム IME として任意アプリに入力

## 特徴

- **6モード対応**: 日本語（かな漢字変換）・英語（T9 ベース）・韓国語（2ボル式ハングル合成）・**Devanagari**（varnamala 時計回り）・中国語簡体字（2 打式双拼）・注音（繁體・台湾。声調まで 3 打）
- **フリック風ゲームパッド入力**: 左手（D-pad + LB）で子音行、右手（フェイスボタン + RB）で母音を同時押しで入力
- **かな漢字変換**: KeyLogicKit の InputManager による辞書ベース変換
- **ビジュアライザ**: モード別の動的レイヤー切替表示
- **キーボードフォールバック**: ハードウェアキーボード（ローマ字 US 配列）入力にも対応

## 要件

- iPadOS 18.0+
- Swift 6.1+
- ゲームパッド（MFi / Xbox / PlayStation（DualSense）/ Switch（Proコントローラー）等）

## インストール

Swift Playgrounds または Xcode で開く:

```
git clone https://github.com/msonrm/GIME.git
open GIME
```

## 入力モード

Start ボタンでモードをサイクルする（日本語 → 英語 → 韓国語 → Devanagari → 拼音 → 注音 → 日本語。設定で有効化と並べ替えができる。拼音・注音は、iPad 版では最初はオフ、Android 版では最初からオン）。

### 日本語モード

| 左手（子音行） | 右手（母音） |
|---|---|
| ニュートラル = あ行 | RB = あ段 |
| D-pad ← = か行 | X = い段 |
| D-pad ↑ = さ行 | Y = う段 |
| D-pad → = た行 | B = え段 |
| D-pad ↓ = な行 | A = お段 |
| LB = は行 | |
| LB + D-pad = ま/や/ら/わ行 | |

拗音（LT）、ん（RT）、濁点トグル（右スティック ↑）、句読点（右スティック ↓）で補助入力。

### 英語モード

T9 ベース。D-pad + LB で行選択、フェイスボタン + RB で列選択。LT で Shift / SmartCaps / CapsLock の3段階シフト。

### 韓国語モード

2ボル式ベース。子音（D-pad + LB）と母音（フェイスボタン）の同時押しで音節入力。받침は子音単独入力で追加。RT シフトで y系母音。

### 拼音モード（中国語簡体）

**2 打式双拼**: 1 打目で声母、2 打目で韵母を打ち、1 音節になる（全拼のすべての音節を打てる）。
左手（D-pad + LB）で行、右手（X / Y / B / A）で列 —— 日本語モードと同じ形。打ったピンインを
AOSP PinyinIME で漢字に変換し、文単位の候補から選ぶ（途中までの部分確定もできる）。例:

- 你好 = ↑+B (n) → →+X (i) → →+B (h) → ←+B (ao) → L3

声母表・韵母表と操作の全体は [`docs/gamepad-mapping.md`](docs/gamepad-mapping.md) の「中国語簡体モード」。
変換エンジンと辞書のビルドは [`pinyin-native/README.md`](pinyin-native/README.md)。

### 注音モード（繁體・台湾）

簡体と同じ表を注音記号の札で使い、**声母 → 韵母 → 声調**の 3 打で 1 音節（声調は必須）。声調は
フェイスボタンの左から時計回り（X = 第一声 / Y = ˊ / B = ˇ / A = ˋ）、軽声 ˙ は RB。
辞書は [小麥注音（McBopomofo）](https://github.com/openvanilla/McBopomofo) のデータ（MIT）から組んだ繁體の辞書で、
軟體・資訊・網路 など台湾の語彙が出る。PinyinIME は声調を持たないので、打った声調と合う候補を前に出す。

- 你好 = ↑+B (ㄋ) → →+X (ㄧ) → B (ˇ) → →+B (ㄏ) → ←+B (ㄠ) → B (ˇ) → L3

詳細は [`docs/gamepad-mapping.md`](docs/gamepad-mapping.md) の「注音（繁體・台湾）モード」。

> 以前の简拼（頭文字だけ）・注音首モードは 2026-08 に外した（辞書のライセンスが CC BY-SA / LGPL だったため）。
> 今の中国語モードはコピーレフトを含まない（PinyinIME と HanLP が Apache 2.0、読みのデータと小麥注音が MIT）。

### Devanagari モード（iOS / Android 両対応、Phase A9）

Sanskrit / Hindi / Marathi / Nepali 等を gamepad で直接打鍵。**varnamala（वर्णमाला）朗唱順を時計回りに配置** した layout で、Devanagari ネイティブが朗唱と指の動きを同期させて blind typing できる。

- **LS 方向 (toggle latch) → varga**: ↑क →च ↓ट ←त 中立प
- **D-pad ↑→↓← → varga 内 stop**: 無気無声 / 有気無声 / 無気有声 / 有気有声
- **LB → 現 varga の鼻音**: ङ/ञ/ण/न/म（LS latch に動的追随）
- **Face buttons (Y/B/A/X) → 母音**: अ/इ/उ/ए、LT + A = ऋ、RB = ओ、LT + RB = nukta ़
- **RT tap → halant ्** / **RT + LS → カーソル移動** / **LT + RT → visarga ः**
- **RS ↑ → anusvara ं ↔ chandrabindu ँ** / **RS → → 長母音 post-shift** (a→ā, e→ai, o→au 等)
- **L3 (LS click) → 非 varga サブレイヤー one-shot**: D-pad で य/र/ल/व（LT OFF）/ श/ष/स/ह（LT ON）
- **合成モデル**: ITRANS / Google Hindi IME と同じく conjunct は halant を明示（`नम` を `न्म` にしないため）

検証済み: `सत्यमेव जयते` / `ओम्` / `नमः` / `अतः` / `दुःख`

詳細設計: [`docs/gime-brahmic-expansion-memo.md`](docs/gime-brahmic-expansion-memo.md)

### テキスト操作モード

Back ボタン（idle 時）でトグル。文単位のナビゲーション・選択・並べ替えを行う。モード中は通常の文字入力を受け付けない。

| 操作 | アクション |
|------|-----------|
| Back ボタン | テキスト操作モード解除 |
| 左スティック ←/↑ | 前の文頭へカーソル移動 |
| 左スティック →/↓ | 次の文末へカーソル移動 |
| RB + 左スティック ←→ | 1文字ずつカーソル移動 |
| RB + 左スティック ↑↓ | 1行ずつカーソル移動 |
| RT + 左スティック ←/↑ | 文を前へ入れ替え |
| RT + 左スティック →/↓ | 文を後ろへ入れ替え |
| D-pad → | スマート選択 拡大（括弧内→括弧含む→文） |
| D-pad ← | スマート選択 縮小 |
| D-pad ↑ | 文単位選択: 後方に伸ばす |
| D-pad ↓ | 文単位選択: 前方に伸ばす |

## アーキテクチャ

```
GCController
  → GamepadSnapshot（Sendable な値型）
  → GamepadInputManager（モード別処理）
  → 日本語:     GamepadResolver → InputManager（かな漢字変換）
    英語:       T9 テーブル → 直接テキスト挿入
    韓国語:     KoreanComposer → 直接テキスト挿入
    拼音: 双拼の表 → ChineseComposer → PinyinIME → 候補選択
    注音: 同じ表 + 声調 → ChineseComposer（声調で並べ替え）→ PinyinIME（繁體の辞書）→ 候補選択
```

## ファイル構成

| ファイル | 役割 |
|----------|------|
| `App.swift` | @main、IMETextView + GamepadVisualizer の配置 |
| `GamepadResolver.swift` | かな/英語/韓国語テーブル、アクション enum |
| `GamepadInputManager.swift` | GCController → 入力パイプライン（4モード） |
| `KoreanComposer.swift` | ハングル音節合成エンジン（2ボル式） |
| `GamepadVisualizerView.swift` | SwiftUI ビジュアライザ |

詳細仕様は [SPEC.md](Sources/GIME/SPEC.md) を参照。

## 将来構想

- **カメラモード**: iPad のカメラで Hand Pose Detection を行い、空箱を持った手のジェスチャーでゲームパッド入力を代替するバーチャルコントローラー（プロトタイプ実装済み）
- **Apple Vision Pro 対応**: ハンドトラッキングで同じ入力パイプラインを visionOS に移植
- **AR Box Keyboard**: 空箱の表面にキーボードレイアウトを AR オーバーレイで投影する仮想キーボード — [コンセプト文書](docs/ar-box-keyboard-concept.md)

## Acknowledgements

- [KeyLogicKit](https://github.com/msonrm/KeyLogicKit) — IME エンジンライブラリ (MIT License, Copyright (c) 2026 Narumi Masao)
- [AzooKeyKanaKanjiConverter](https://github.com/azooKey/AzooKeyKanaKanjiConverter) — かな漢字変換エンジン (MIT License, Copyright (c) 2023 Miwa / Ensan)

詳細は [ACKNOWLEDGEMENTS.md](ACKNOWLEDGEMENTS.md) を参照してください。

## ライセンス

MIT License — Copyright (c) 2026 Narumi Masao

詳細は [LICENSE](LICENSE) を参照してください。
