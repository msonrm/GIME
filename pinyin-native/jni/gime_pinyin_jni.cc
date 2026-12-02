// gime_pinyin_jni.cc — AOSP PinyinIME の変換エンジンを GIME の Kotlin から叩く JNI 層。
//
// Kotlin 側は `com.gime.android.engine.PinyinNative`（object）。
// ここは**変換を一切しない**。im_* を 1 対 1 で橋渡しするだけ。
// 上流の JNI（PinyinDecoderService.cpp）は Java のクラス名が AOSP のものに固定されているので使わない。
//
// ★エンジンは**状態を持つ**（直近の探索・部分確定）うえ、結果を static バッファで返す。
//   Kotlin 側の object が唯一の入口で、全部を直列化する（HechimaNative と同じ作法）。
//
// 知っておくこと（開発機の pinyin_cli と実験で確かめた）:
//   - 候補 0 は**常に文全体**（部分確定した字も含む）。候補 1 以降は確定済みの位置から先の語
//   - nativeFixedLen = 確定した字数（＝音節数）。nativeSplStart = 綴りの中の音節の開始位置
//   - 学習は**文全体を確定し終えたとき**に入り、nativeFlush でファイルに書かれる
//   - 綴りを伸ばすだけならリセット不要（部分確定が保たれる）。縮めるときはリセットしてから
//   - char16 は uint16 なので jchar とそのまま往復できる（UTF-8 を経由しない）

#include <jni.h>

#include <cstring>

#include "pinyinime.h"  // 上流の jni/include

using namespace ime_pinyin;

namespace {

constexpr size_t kCandBufLen = 64;  // 候補 1 つの最大長（kMaxSearchSteps = 40 より大きく）

}  // namespace

extern "C" {

JNIEXPORT jboolean JNICALL
Java_com_gime_android_engine_PinyinNative_nativeOpen(JNIEnv *env, jobject /*thiz*/,
                                                      jstring sysDict, jstring userDict) {
    const char *sys = env->GetStringUTFChars(sysDict, nullptr);  // パスは ASCII
    const char *usr = env->GetStringUTFChars(userDict, nullptr);
    const bool ok = sys != nullptr && usr != nullptr && im_open_decoder(sys, usr);
    if (sys != nullptr) env->ReleaseStringUTFChars(sysDict, sys);
    if (usr != nullptr) env->ReleaseStringUTFChars(userDict, usr);
    if (ok) im_set_max_lens(64, 32);
    return ok ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL
Java_com_gime_android_engine_PinyinNative_nativeClose(JNIEnv *, jobject) {
    im_close_decoder();
}

/// 綴り（`ni'hao` のように ' で音節を区切った ASCII）で探索する。戻り値 = 候補数。
///
/// ★**リセットしない**。前回の綴りを伸ばしただけなら、部分確定（im_choose）を保ったまま
///   続きを探す（她们 を確定したまま `x` → `xue` → `xiao` と伸ばせるのを確認）。
///   ★**縮めるときは先に nativeResetSearch を呼ぶこと** —— リセットせずに `xiao` → `x` と
///   縮めると、古い結果（她们在学校）が残ったままになる（上流は削除に im_delsearch を想定している）。
JNIEXPORT jint JNICALL
Java_com_gime_android_engine_PinyinNative_nativeSearch(JNIEnv *env, jobject, jstring sps) {
    const char *s = env->GetStringUTFChars(sps, nullptr);
    if (s == nullptr) return 0;
    const size_t n = im_search(s, strlen(s));
    env->ReleaseStringUTFChars(sps, s);
    return static_cast<jint>(n);
}

JNIEXPORT void JNICALL
Java_com_gime_android_engine_PinyinNative_nativeResetSearch(JNIEnv *, jobject) {
    im_reset_search();
}

/// 候補 [start, start + count) を返す（取れない分は詰める）。
JNIEXPORT jobjectArray JNICALL
Java_com_gime_android_engine_PinyinNative_nativeCandidates(JNIEnv *env, jobject,
                                                            jint start, jint count) {
    jclass stringClass = env->FindClass("java/lang/String");
    if (start < 0 || count <= 0) return env->NewObjectArray(0, stringClass, nullptr);

    char16 buf[kCandBufLen];
    jstring items[256];
    jsize got = 0;
    for (jint i = 0; i < count && got < 256; ++i) {
        if (im_get_candidate(static_cast<size_t>(start + i), buf, kCandBufLen - 1) == nullptr) break;
        buf[kCandBufLen - 1] = 0;
        size_t len = 0;
        while (buf[len] != 0) ++len;
        items[got++] = env->NewString(reinterpret_cast<const jchar *>(buf), static_cast<jsize>(len));
    }
    jobjectArray out = env->NewObjectArray(got, stringClass, nullptr);
    for (jsize i = 0; i < got; ++i) {
        env->SetObjectArrayElement(out, i, items[i]);
        env->DeleteLocalRef(items[i]);
    }
    return out;
}

/// 候補を選んで確定する（候補 0 = 残り全部）。戻り値 = 選んだ後の候補数（全部確定なら 1）。
JNIEXPORT jint JNICALL
Java_com_gime_android_engine_PinyinNative_nativeChoose(JNIEnv *, jobject, jint id) {
    return static_cast<jint>(im_choose(static_cast<size_t>(id)));
}

JNIEXPORT jint JNICALL
Java_com_gime_android_engine_PinyinNative_nativeCancelLastChoice(JNIEnv *, jobject) {
    return static_cast<jint>(im_cancel_last_choice());
}

JNIEXPORT jint JNICALL
Java_com_gime_android_engine_PinyinNative_nativeFixedLen(JNIEnv *, jobject) {
    return static_cast<jint>(im_get_fixed_len());
}

/// 綴りの中の音節の開始位置（L 音節なら L+1 個。最後は末尾の次）。
JNIEXPORT jintArray JNICALL
Java_com_gime_android_engine_PinyinNative_nativeSplStart(JNIEnv *env, jobject) {
    const uint16 *starts = nullptr;
    const size_t n = im_get_spl_start_pos(starts);
    const jsize len = starts == nullptr ? 0 : static_cast<jsize>(n + 1);
    jintArray out = env->NewIntArray(len);
    if (len > 0) {
        jint tmp[64];
        const jsize m = len < 64 ? len : 64;
        for (jsize i = 0; i < m; ++i) tmp[i] = starts[i];
        env->SetIntArrayRegion(out, 0, m, tmp);
    }
    return out;
}

/// 学習（ユーザー辞書）をファイルに書く。
JNIEXPORT jboolean JNICALL
Java_com_gime_android_engine_PinyinNative_nativeFlush(JNIEnv *, jobject) {
    im_flush_cache();
    return JNI_TRUE;
}

}  // extern "C"
