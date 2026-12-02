// 原文辞書（UTF-16 のテキスト）→ PinyinIME のバイナリ辞書。
//
// 上流の jni/command/pinyinime_dictbuilder.cpp は出力先が "../../res/raw/dict_pinyin.dat" に
// 決め打ちなので、出力先を引数で受ける版をここに置く。中身は同じ 2 呼び出し。
//
//   dictbuilder <rawdict_utf16.txt> <valid_utf16.txt | -> <out.dat>
//
// 有効字の一覧に `-` を渡すと一覧を使わない（そのときビルダは GBK の印が 0 の語だけを残す）。
// ★AOSP の一覧は簡体寄りなので、繁體の辞書（注音）は `-` で焼く。
// ★上流のビルダは 64 ビット環境で読めない辞書を書く（patches/0001 で直す）。
// ★ビルダは 5 字以上の語と、頻度 60 未満の複数字語を黙って捨てる（dictbuilder.cpp の
//   read_raw_dict）。足した語が出ないときはまずここを疑う。
#include <stdio.h>

#include "dicttrie.h"  // 上流の jni/include（-I で渡す）

using namespace ime_pinyin;

int main(int argc, char *argv[]) {
    if (argc != 4) {
        fprintf(stderr, "usage: %s <rawdict_utf16.txt> <valid_utf16.txt | -> <out.dat>\n", argv[0]);
        return 2;
    }
    DictTrie *trie = new DictTrie();
    const char *valid = (argv[2][0] == '-' && argv[2][1] == '\0') ? nullptr : argv[2];
    if (!trie->build_dict(argv[1], valid)) {
        fprintf(stderr, "[dictbuilder] build_dict に失敗\n");
        return 1;
    }
    if (!trie->save_dict(argv[3])) {
        fprintf(stderr, "[dictbuilder] save_dict に失敗: %s\n", argv[3]);
        return 1;
    }
    return 0;
}
