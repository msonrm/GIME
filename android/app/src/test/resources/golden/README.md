# GIME Android ゴールデン

`GamepadGoldenTest`（`src/test/java/com/gime/android/input/`）が読む。
**生のボタン列**を `GamepadInputManager.updateSnapshot(snapshot, now)` に流し、
模擬テキスト欄（素朴なエディタ。`replaceCount` はカーソル直前の字を置き換える）の結果と照合する。
IME の `InputConnection` 越しの振る舞い（composing region）は模していない。

```bash
cd android && ./gradlew :app:testDebugUnitTest
```

web の `web/src/gamepad/golden/*.json` は**派生フレーム**（row / vowel）で書かれていて、
web の状態機械にしか流せない。こちらは**物理ボタン**で書くので、iOS（GCController）や
Higgins にも同じケースを流せる形になっている（まだ流していない）。

## 形式

```json
{
  "cases": [
    {
      "name": "← を押したまま RB で「か」",
      "mode": "JAPANESE",
      "steps": [
        { "press": "dpadLeft" },
        { "press": "rb" },
        { "release": ["rb", "dpadLeft"] }
      ],
      "expect": { "text": "か", "composing": "か", "log": ["ins:か"] }
    }
  ]
}
```

### ケース

| キー | 意味 |
|---|---|
| `name` | テスト名（必須・一意） |
| `mode` | 開始モード（`GamepadInputMode` の名前。省略 = `JAPANESE`） |
| `steps` | 順に適用する手順 |
| `expect` | 最後に照合する値 |
| `skip` | 文字列を書くと理由付きで飛ばす（既知の不具合を記録しておく用） |

### 手順

| 形 | 意味 |
|---|---|
| `{ "press": …, "release": … }` | ボタンを離し・押して 1 フレーム送る（同じ手順に両方書くと同時に起きる） |
| `{ "tap": … }` | 押す 1 フレーム + 離す 1 フレーム |
| `{ "wait": 300 }` | 時刻だけ進める（フレームは送らない） |
| `{ "expect": { … } }` | 途中で照合する |
| `"t": 1000500` | そのフレームの時刻を明示する（省略 = 前のフレーム + 50ms） |

ボタン名は文字列 1 つか配列。押したボタンは離すまで押されたまま。

時刻は 1,000,000ms から始まる（0 から始めると「最後のエッジ = 0」の初期値と
区別できず、LS の debounce などが誤爆する）。

### ボタン名

`dpadUp` `dpadDown` `dpadLeft` `dpadRight` / `a` `b` `x` `y` / `lb` `rb` / `lt` `rt`（値 1.0）/
`start` `back` / `l3` `r3`（スティック押し込み）/
`lsUp` `lsDown` `lsLeft` `lsRight` / `rsUp` `rsDown` `rsLeft` `rsRight`（スティックを倒しきる）

### 照合

| キー | 対象 |
|---|---|
| `text` | テキスト欄の全文 |
| `composing` | `hiraganaBuffer`（日本語の打ちかけ） |
| `mode` | `currentMode` の名前 |
| `log` | ケース開始からのコールバック列（全件一致） |

`log` の語彙:

| 語 | コールバック |
|---|---|
| `ins:か` | `onDirectInsert("か", 0)` |
| `ins:きゃ/1` | `onDirectInsert("きゃ", 1)`（直前 1 字を置き換え） |
| `del` | `onDeleteBackward` |
| `cur:-1` / `curV:1` | `onCursorMove` / `onCursorMoveVertical` |
| `newline` | `onConfirmOrNewline` |
| `ctrlEnter` | `onCtrlEnter` |
| `finalize` | `onFinalizeComposing` |

## 収録していないもの

- **かな漢字変換（LS↓ 以降）**: `JapaneseConverter` が Mozc の native（`libhechima.so`）を
  要るので JVM のテストでは動かない。変換を試すなら converter を差し替えられる継ぎ目が要る
- **トリガーのアナログ値**（ヒステリシス 0.5 / 0.15）: いまは 0 か 1 しか送れない
