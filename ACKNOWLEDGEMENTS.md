# Acknowledgements

GiME は以下のオープンソースソフトウェアを使用しています。

---

## KeyLogicKit

iPadOS 向け IME エンジンライブラリ。外付けキーボードでシステム IME に依存せず日本語入力を実現する。

- **Repository:** https://github.com/msonrm/KeyLogicKit
- **Author:** Narumi Masao
- **License:** MIT License
- **Copyright:** Copyright (c) 2026 Narumi Masao

---

## AzooKeyKanaKanjiConverter

かな漢字変換エンジン。辞書ベースの高品質な変換を提供する。

- **Repository:** https://github.com/azooKey/AzooKeyKanaKanjiConverter
- **Author:** Miwa / Ensan ([@ensan-hcl](https://github.com/ensan-hcl))
- **License:** MIT License
- **Copyright:** Copyright (c) 2023 Miwa / Ensan

```
MIT License

Copyright (c) 2023 Miwa / Ensan

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```

---

## Mozc — GIME Android 版のかな漢字変換エンジンと辞書

GIME Android 版のかな漢字変換は **google/mozc** そのもの。
fcitx-contrib/fcitx5-mozc のビルドを Android NDK でコンパイルした
`libhechima.so` と、上流の辞書 `mozc.data`（`assets/`、約18.9MB）を同梱している。
ラッパー（converter 層だけを叩く薄い C++）は hechima（web / Obsidian 向けの
日本語入力スタック）と共通の 1 本。

> **2026-08-27 まで**は KazumaProject/JapaneseKeyboard（MIT、通称スミレ）の
> converter モジュールを vendor して使っていた（辞書は同じく mozc 由来）。
> 変換基盤を自前の管理下に置くため Mozc へ一本化し、vendor は撤去した。
> 素性の記録は `docs/gime-android-converter-vendor.md`（アーカイブ）に残してある。
Mozc UT 拡張辞書（人名 / 住所 / Web / Wiki / Neologd、CC BY-SA）は同梱していない
（`JapaneseConverter` がロードを無効化しており、assets にも該当ファイルは無い）。
詳細は `docs/gime-android-converter-vendor.md` を参照。

- **Repository:** https://github.com/google/mozc
- **License:** BSD-3-Clause（コード / Copyright 2010-2018 Google Inc.）+
  NAIST License・Public Domain（`src/data/dictionary*` の辞書データ）

```
Copyright 2010-2018, Google Inc.
All rights reserved.

Redistribution and use in source and binary forms, with or without
modification, are permitted provided that the following conditions are
met:

  * Redistributions of source code must retain the above copyright
    notice, this list of conditions and the following disclaimer.
  * Redistributions in binary form must reproduce the above
    copyright notice, this list of conditions and the following disclaimer
    in the documentation and/or other materials provided with the
    distribution.
  * Neither the name of Google Inc. nor the names of its
    contributors may be used to endorse or promote products derived from
    this software without specific prior written permission.

THIS SOFTWARE IS PROVIDED BY THE COPYRIGHT HOLDERS AND CONTRIBUTORS
"AS IS" AND ANY EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT
LIMITED TO, THE IMPLIED WARRANTIES OF MERCHANTABILITY AND FITNESS FOR
A PARTICULAR PURPOSE ARE DISCLAIMED. IN NO EVENT SHALL THE COPYRIGHT
OWNER OR CONTRIBUTORS BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL,
SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES (INCLUDING, BUT NOT
LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES; LOSS OF USE,
DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND ON ANY
THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
(INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE
OF THIS SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.

---

Files: src/data/dictionary*

Copyright 2000, 2001, 2002, 2003 Nara Institute of Science
and Technology.  All Rights Reserved.

Use, reproduction, and distribution of this software is permitted.
Any copy of this software, whether in its original form or modified,
must include both the above copyright notice and the following
paragraphs.

Nara Institute of Science and Technology (NAIST),
the copyright holders, disclaims all warranties with regard to this
software, including all implied warranties of merchantability and
fitness, in no event shall NAIST be liable for
any special, indirect or consequential damages or any damages
whatsoever resulting from loss of use, data or profits, whether in an
action of contract, negligence or other tortuous action, arising out
of or in connection with the use or performance of this software.

A large portion of the dictionary entries
originate from ICOT Free Software.  The following conditions for ICOT
Free Software applies to the current dictionary as well.

Each User may also freely distribute the Program, whether in its
original form or modified, to any third party or parties, PROVIDED
that the provisions of Section 3 ("NO WARRANTY") will ALWAYS appear
on, or be attached to, the Program, which is distributed substantially
in the same form as set out herein and that such intended
distribution, if actually made, will neither violate or otherwise
contravene any of the laws and regulations of the countries having
jurisdiction over the User or the intended distribution itself.

NO WARRANTY

The program was produced on an experimental basis in the course of the
research and development conducted during the project and is provided
to users as so produced on an experimental basis.  Accordingly, the
program is provided without any warranty whatsoever, whether express,
implied, statutory or otherwise.  The term "warranty" used herein
includes, but is not limited to, any warranty of the quality,
performance, merchantability and fitness for a particular purpose of
the program and the nonexistence of any infringement or violation of
any right of any third party.

Each user of the program will agree and understand, and be deemed to
have agreed and understood, that there is no warranty whatsoever for
the program and, accordingly, the entire risk arising from or
otherwise connected with the program is assumed by the user.

Therefore, neither ICOT, the copyright holder, or any other
organization that participated in or was otherwise related to the
development of the program and their respective officials, directors,
officers and other employees shall be held liable for any and all
damages, including, without limitation, general, special, incidental
and consequential damages, arising out of or otherwise in connection
with the use or inability to use the program or any product, material
or result produced or otherwise obtained by using the program,
regardless of whether they have been advised of, or otherwise had
knowledge of, the possibility of such damages at any time during the
project or thereafter.  Each user will be deemed to have agreed to the
foregoing by his or her commencement of use of the program.  The term
"use" as used herein includes, but is not limited to, the use,
modification, copying and distribution of the program and the
production of secondary products from the program.

In the case where the program, whether in its original form or
modified, was distributed or delivered to or received by a user from
any person, organization or entity other than ICOT, unless it makes or
grants independently of ICOT any specific warranty to the user in
writing, such person, organization or entity, will also be exempted
from and not be held liable to the user for any such damages as noted
above as far as the program is concerned.

---

Files: src/data/dictionary*

Public Domain Dataです。使用・変更・配布に関しては一切の制限をつけません。
商品などに組み込むことも自由に行なってください。すでにいくつかの辞書には沖縄辞書が採用されています。
勝手ながら、沖縄辞書に寄贈された辞書も in the Public Domain' 扱いとさせていただきます。
```

## PinyinIME / HanLP / pinyin-data — GIME の中国語（拼音・注音。Android / iOS）

中国語のピンイン → 漢字変換は **AOSP PinyinIME**（旧 Google 拼音）のエンジン。Android 版は NDK で
コンパイルした `libgime_pinyin.so`、iOS 版は同じソースを Swift Package（`pinyin-native/apple/`）で
アプリに静的リンクしている。簡体の辞書は PinyinIME の原文辞書に、HanLP の語彙・頻度と
pinyin-data / phrase-pinyin-data の読み、GIME 自前の補足語彙を足して組み直したもの
（`dict_pinyin.dat`）。組み方は `pinyin-native/README.md`。

- **PinyinIME** — https://android.googlesource.com/platform/packages/inputmethods/PinyinIME
  - **License:** Apache License 2.0（Copyright (C) 2009 The Android Open Source Project）
- **HanLP** — https://github.com/hankcs/HanLP（`data/dictionary/CoreNatureDictionary.txt`・`pinyin/pinyin.txt`）
  - **License:** Apache License 2.0
- **pinyin-data** — https://github.com/mozillazg/pinyin-data
  - **License:** MIT License（Copyright (c) 2016 mozillazg）
- **phrase-pinyin-data** — https://github.com/mozillazg/phrase-pinyin-data（`pinyin.txt` のみ）
  - **License:** MIT License（Copyright (c) 2017 mozillazg）

- **小麥注音（McBopomofo）** — https://github.com/openvanilla/McBopomofo（`Source/Data/` の
  BPMFBase / BPMFMappings / phrase.occ / heterophony*.list。注音〈繁體〉の辞書と、声調で候補を並べ替える字の声調の表）
  - **License:** MIT License（Copyright (c) 2011-2026 Mengjuei Hsieh et al.）

Apache License 2.0 の全文: https://www.apache.org/licenses/LICENSE-2.0
