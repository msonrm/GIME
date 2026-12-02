// gime_pinyin_c.cc — gime_pinyin.h の実装。im_* を 1 対 1 で橋渡しするだけ（JNI 版と同じ）。
#include "gime_pinyin.h"

#include <cstring>

#include "pinyinime.h"  // 上流の jni/include（assemble.sh が upstream/include に置く）

using namespace ime_pinyin;

extern "C" {

bool gime_pinyin_open(const char *system_dict, const char *user_dict) {
    if (system_dict == nullptr || user_dict == nullptr) return false;
    if (!im_open_decoder(system_dict, user_dict)) return false;
    im_set_max_lens(64, 32);
    return true;
}

void gime_pinyin_close(void) {
    im_close_decoder();
}

size_t gime_pinyin_search(const char *spelling) {
    if (spelling == nullptr) return 0;
    return im_search(spelling, strlen(spelling));
}

void gime_pinyin_reset_search(void) {
    im_reset_search();
}

int gime_pinyin_candidate(size_t index, uint16_t *buf, size_t buf_len) {
    if (buf == nullptr || buf_len < 2) return -1;
    // char16 は上流の typedef（unsigned short）= uint16_t と同じ幅
    char16 *got = im_get_candidate(index, reinterpret_cast<char16 *>(buf), buf_len - 1);
    if (got == nullptr) return -1;
    buf[buf_len - 1] = 0;
    int len = 0;
    while (buf[len] != 0) ++len;
    return len;
}

size_t gime_pinyin_choose(size_t index) {
    return im_choose(index);
}

size_t gime_pinyin_cancel_last_choice(void) {
    return im_cancel_last_choice();
}

size_t gime_pinyin_fixed_len(void) {
    return im_get_fixed_len();
}

size_t gime_pinyin_spl_start(uint16_t *out, size_t out_len) {
    const uint16 *starts = nullptr;
    const size_t n = im_get_spl_start_pos(starts);
    if (starts == nullptr || out == nullptr) return 0;
    size_t m = n + 1;
    if (m > out_len) m = out_len;
    for (size_t i = 0; i < m; ++i) out[i] = starts[i];
    return m;
}

void gime_pinyin_flush(void) {
    im_flush_cache();
}

}  // extern "C"
