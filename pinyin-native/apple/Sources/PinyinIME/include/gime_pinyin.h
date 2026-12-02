// gime_pinyin.h — AOSP PinyinIME を Swift から叩く C の窓口（iOS 用）。
//
// Android の JNI（`jni/gime_pinyin_jni.cc`）と同じ関数を同じ意味で並べる。ここも**変換を一切しない**。
// Swift は C++ を直接呼べないので、上流のヘッダ（C++）はここに出さず、C の型だけで受け渡す。
//
// ★エンジンは**状態を持つ**うえ、辞書は 1 プロセスに 1 つしか開けない（上流の大域変数）。
//   呼ぶ側が 1 か所に集めて直列化すること（Android の `PinyinNative` と同じ作法）。
#pragma once

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/// 辞書を開く（system = 焼いた辞書、user = 学習の書き先。無ければ作られる）。パスは UTF-8
bool gime_pinyin_open(const char *system_dict, const char *user_dict);
void gime_pinyin_close(void);

/// 綴り（`ni'hao` のように ' で音節を区切った ASCII）で探索する。戻り値 = 候補数。
/// ★リセットしない。綴りを縮めるときは先に gime_pinyin_reset_search を呼ぶ（JNI と同じ）
size_t gime_pinyin_search(const char *spelling);
void gime_pinyin_reset_search(void);

/// 候補 index を UTF-16 で buf に書く（終端 0 付き）。戻り値 = 字数。無ければ -1
int gime_pinyin_candidate(size_t index, uint16_t *buf, size_t buf_len);

/// 候補を選んで確定する（候補 0 = 残り全部）。戻り値 = 選んだ後の候補数
size_t gime_pinyin_choose(size_t index);
size_t gime_pinyin_cancel_last_choice(void);
/// 確定した字数（＝音節数）
size_t gime_pinyin_fixed_len(void);
/// 綴りの中の音節の開始位置を out に書く（L 音節なら L+1 個）。戻り値 = 書いた個数
size_t gime_pinyin_spl_start(uint16_t *out, size_t out_len);

/// 学習（ユーザー辞書）をファイルに書く
void gime_pinyin_flush(void);

#ifdef __cplusplus
}
#endif
