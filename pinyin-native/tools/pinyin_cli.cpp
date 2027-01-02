// 開発機で PinyinIME の変換を確かめる CLI。
//
//   pinyin_cli <dict.dat>                     … 標準入力の 1 行 = ピンイン 1 本、候補を並べる
//   pinyin_cli <dict.dat> --golden <tsv>      … 「ピンイン<TAB>期待する 1 位」を照合。外れたら exit 1
//
// ★ユーザー辞書（学習）は毎回まっさらにする。学習は黙って検査の入力になるので、
//   一時ファイルを消してから開く。
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

#include <string>

#include "pinyinime.h"  // 上流の jni/include（-I で渡す）

using namespace ime_pinyin;

namespace {

std::string to_utf8(const char16 *s) {
    std::string out;
    for (; *s; ++s) {
        unsigned c = *s;
        if (c < 0x80) {
            out += static_cast<char>(c);
        } else if (c < 0x800) {
            out += static_cast<char>(0xC0 | (c >> 6));
            out += static_cast<char>(0x80 | (c & 63));
        } else {
            out += static_cast<char>(0xE0 | (c >> 12));
            out += static_cast<char>(0x80 | ((c >> 6) & 63));
            out += static_cast<char>(0x80 | (c & 63));
        }
    }
    return out;
}

// 候補 i を UTF-8 で返す（無ければ空）
std::string candidate(size_t i) {
    char16 buf[64];
    if (im_get_candidate(i, buf, 63) == nullptr) return std::string();
    return to_utf8(buf);
}

// 件数より先の番号を引いて何か返ったら、その数（0 が正しい）。
// ★GIME は件数を見ずに 40 件まで引くので、ここが漏れると前の探索の残骸が候補に出る（patches/0002）
int leaked(size_t n) {
    int count = 0;
    char16 buf[64];
    for (size_t i = n > 0 ? n : 1; i < n + 64; ++i) {
        if (im_get_candidate(i, buf, 63) != nullptr) ++count;
    }
    return count;
}

size_t search(const char *sps) {
    im_reset_search();
    return im_search(sps, strlen(sps));
}

void chomp(char *line) {
    line[strcspn(line, "\r\n")] = 0;
}

int run_list() {
    char line[256];
    while (fgets(line, sizeof line, stdin)) {
        chomp(line);
        if (!*line) continue;
        const size_t n = search(line);
        printf("%-28s", line);
        for (size_t i = 0; i < n && i < 8; ++i) printf(" %s", candidate(i).c_str());
        printf("\n");
    }
    return 0;
}

int run_golden(const char *path) {
    FILE *fp = fopen(path, "r");
    if (fp == nullptr) {
        fprintf(stderr, "[pinyin_cli] ゴールデンが開けない: %s\n", path);
        return 2;
    }
    char line[512];
    int total = 0;
    int failed = 0;
    int leaks = 0;
    while (fgets(line, sizeof line, fp)) {
        chomp(line);
        if (!*line || line[0] == '#') continue;
        char *tab = strchr(line, '\t');
        if (tab == nullptr) continue;
        *tab = 0;
        const char *sps = line;
        const char *want = tab + 1;
        ++total;
        const size_t n = search(sps);
        const std::string got = n > 0 ? candidate(0) : std::string();
        if (got != want) {
            ++failed;
            printf("NG  %-28s want=%s got=%s\n", sps, want, got.c_str());
        }
        // 探索の直後と、文全体を確定した後（候補の配列が空になる）の両方で確かめる
        int leak = leaked(n);
        if (n > 0) leak += leaked(im_choose(0));
        if (leak > 0) {
            ++leaks;
            printf("NG  %-28s 候補は %zu 件なのに、その先を引くと %d 件返った\n", sps, n, leak);
        }
    }
    fclose(fp);
    printf("[pinyin_cli] golden: %d/%d 一致\n", total - failed, total);
    printf("[pinyin_cli] 件数より先を返した綴り: %d/%d\n", leaks, total);
    return failed == 0 && leaks == 0 && total > 0 ? 0 : 1;
}

}  // namespace

int main(int argc, char *argv[]) {
    if (argc != 2 && !(argc == 4 && strcmp(argv[2], "--golden") == 0)) {
        fprintf(stderr, "usage: %s <dict.dat> [--golden <tsv>]\n", argv[0]);
        return 2;
    }
    char user_dict[] = "/tmp/pinyin_cli_user_XXXXXX";
    const int fd = mkstemp(user_dict);
    if (fd >= 0) close(fd);
    unlink(user_dict);  // 名前だけ借りる（まっさらな学習で開く）

    if (!im_open_decoder(argv[1], user_dict)) {
        fprintf(stderr, "[pinyin_cli] 辞書が開けない: %s\n", argv[1]);
        return 2;
    }
    im_set_max_lens(64, 32);
    const int rc = argc == 4 ? run_golden(argv[3]) : run_list();
    im_close_decoder();
    unlink(user_dict);
    return rc;
}
