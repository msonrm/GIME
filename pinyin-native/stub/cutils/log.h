// AOSP の <cutils/log.h> の代わり。上流で使っているのは userdict.cpp の性能ログ 1 か所だけで、
// しかも ___DEBUG_PERF___ のときしか展開されない。ログは出さないので空にする。
#pragma once
#define ALOGD(...) ((void)0)
#define ALOGE(...) ((void)0)
#define ALOGI(...) ((void)0)
#define ALOGW(...) ((void)0)
#define LOGD(...) ((void)0)
#define LOGE(...) ((void)0)
#define LOGI(...) ((void)0)
#define LOGW(...) ((void)0)
