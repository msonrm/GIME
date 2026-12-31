#!/usr/bin/env python3
"""GIME Android のアプリアイコンを作る（要 Pillow と numpy）。

    python3 android/scripts/make-launcher-icon.py

十字キーの上下左右に「あ・अ・가・文」、中央に「A」。地は iOS アイコンの網点を全面に広げたもの。
文字はフォントを使わず、下の LETTERS に線の道筋として書いてある（A だけは latin_a が輪郭を作る）。
太さは WEIGHT で変える。角ゴシック風に、線の端は切り落とし、角は尖らせる。

書き出すもの（どれも android/app/src/main/ の下。手で直さず、ここを直して作り直す）:
- res/drawable/ic_launcher_foreground.xml   十字と文字（vector）
- res/drawable/ic_launcher_monochrome.xml   テーマアイコン用。色が 1 色になるので、十字は枠線だけにする
- res/mipmap-*/ic_launcher_background.png   網点（108dp）
- res/mipmap-*/ic_launcher{,_round}.png     アダプティブアイコンを使わない場面のための 48dp
- ic_launcher-playstore.png                 Play Console に上げる 512px

座標は dp（108x108）。見えるのは中央 72dp、どの形でも欠けないのは中央の直径 66dp の円。
PNG の十字と文字は、書き出す vector の pathData をそのまま読んで描く（絵がずれない）。
"""
import re
from pathlib import Path

import numpy as np
from PIL import Image, ImageDraw

MAIN = Path(__file__).resolve().parents[1] / "app/src/main"
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}

RED, PURPLE, MAGENTA, YELLOW, WHITE = "#EB143F", "#A8108C", "#C814A8", "#FFC24A", "#FFFFFF"
WEIGHT = 1.65  # 文字の線の太さ（dp）
PAD, ARM, CORNER = 58, 24, 4  # 十字の長さ・腕の幅・角の丸み

# 文字の線。高さ 1 の枠の中（中心が 0,0）の M / L / C
LETTERS = {
    "a_hira": ["M -.38 -.312 C -.176 -.285 .110 -.300 .315 -.350",
               "M -.088 -.5 C -.127 -.167 -.118 .118 -.022 .405",
               "M .222 -.195 C .135 .135 -.110 .420 -.298 .412 C -.469 .396 -.437 .118 -.176 -.012"
               " C .086 -.118 .437 -.061 .437 .176 C .437 .355 .298 .453 .110 .488"],
    "a_deva": ["M -.475 -.30 C -.371 -.52 .023 -.54 0 -.28 C -.012 -.12 -.139 -.07 -.28 -.07",
               "M -.28 -.07 C -.070 -.07 .081 0 .081 .17 C .081 .54 -.371 .56 -.545 .04",
               "M -.10 -.075 C .03 .055 .200 .075 .371 0",
               "M .371 -.45 L .371 .5", "M .15 -.45 L .60 -.45"],
    "wen_han": ["M -.065 -.54 C -.02 -.47 .02 -.40 .045 -.325",  # 中国語の形。日本語の書体は縦棒
                "M -.5 -.27 L .5 -.27", "M .28 -.27 C .20 .10 -.10 .36 -.48 .45", "M -.28 -.27 C -.18 .10 .12 .36 .48 .45"],
    "ga_hangul": ["M -.46 -.37 L 0 -.37 C 0 -.05 -.16 .17 -.48 .32",
                  "M .27 -.5 L .27 .5", "M .27 -.04 L .53 -.04"],
}
# (文字, 中心 x, 中心 y, 高さ)
PLACES = [("a_hira", 54, 34.4, 14.6), ("a_latin", 54, 54, 13.4), ("wen_han", 73.6, 54, 13.6), ("a_deva", 54, 73.6, 13.4), ("ga_hangul", 34.4, 54, 13.8)]


def fmt(v):
    s = f"{v:.2f}".rstrip("0").rstrip(".")
    return "0" if s == "-0" else s


def path(*cmds):
    return " ".join(c if isinstance(c, str) else f"{fmt(c[0])} {fmt(c[1])}" for c in cmds)


def cross(size, arm, r):
    a, b, k = size / 2, arm / 2, r * .448  # k = 角の丸みを C で描くときの制御点
    out = ["M", (54 - b, 54 - b)]
    for i in range(4):  # 上・右・下・左の腕を 90 度ずつ回して描く
        c, s = (1, 0, -1, 0)[i], (0, 1, 0, -1)[i]
        p = lambda x, y: (54 + x * c - y * s, 54 + x * s + y * c)
        out += ["L", p(-b, -a + r), "C", p(-b, -a + k), p(-b + k, -a), p(-b + r, -a),
                "L", p(b - r, -a), "C", p(b - k, -a), p(b, -a + k), p(b, -a + r), "L", p(b, -b)]
    return path(*out, "Z")


def latin_a(cx, cy, h, w):
    """A の輪郭。足を水平に切り、頂点を平らにするため、線ではなく塗りで描く"""
    foot = .42 * h
    q = w * 1.07  # 斜めの線の横幅
    top = q * .62
    s = (foot - top) / h
    inner = lambda y: foot - q - s * (h / 2 - y)  # 高さ y での内側の x
    apex = h / 2 - (foot - q) / s
    pt = lambda x, y: (cx + x, cy + y)
    legs = path("M", pt(-foot, h / 2), "L", pt(-top, -h / 2), "L", pt(top, -h / 2), "L", pt(foot, h / 2),
                "L", pt(foot - q, h / 2), "L", pt(0, apex), "L", pt(q - foot, h / 2), "Z")
    y0, y1 = .13 * h, .13 * h + w
    bar = path("M", pt(-inner(y0) - .1, y0), "L", pt(inner(y0) + .1, y0),
               "L", pt(inner(y1) + .1, y1), "L", pt(-inner(y1) - .1, y1), "Z")
    return [legs, bar]


def letters(weight, color):
    out = []
    for name, cx, cy, h in PLACES:
        if name == "a_latin":
            out += [("fill", color, 0, d) for d in latin_a(cx, cy, h, weight)]
            continue
        for stroke in LETTERS[name]:
            n = iter(re.findall(r"[MLC]|-?[\d.]+", stroke))
            d = [t if t in "MLC" else (cx + float(t) * h, cy + float(next(n)) * h) for t in n]
            out.append(("stroke", color, weight, path(*d)))
    return out


def foreground(weight=WEIGHT):
    return [("fill", RED, 0, cross(PAD + 2, ARM + 2, CORNER + 1)), ("fill", WHITE, 0, cross(PAD, ARM, CORNER)),
            *letters(weight, PURPLE)]


def monochrome(weight=WEIGHT):
    return [("stroke", WHITE, 1.8, cross(PAD - 1, ARM + 1, CORNER)), *letters(weight, WHITE)]


def vector(paths, note):
    body = ""
    for kind, color, w, d in paths:
        attrs = [f'android:fillColor="{color}"'] if kind == "fill" else [
            f'android:strokeColor="{color}"', f'android:strokeWidth="{fmt(w)}"',
            'android:strokeLineCap="butt"', 'android:strokeLineJoin="miter"']
        body += "    <path\n" + "".join(f"        {a}\n" for a in [*attrs, f'android:pathData="{d}" />'])
    return (f'<?xml version="1.0" encoding="utf-8"?>\n<!-- {note}\n'
            "     android/scripts/make-launcher-icon.py が書き出す。手で直さない -->\n"
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp"\n    android:height="108dp"\n'
            '    android:viewportWidth="108"\n    android:viewportHeight="108">\n' + body + "</vector>\n")


def halftone(px, over=4):
    """網点の地。1dp 角の升目を、位置ごとの割合と Bayer 行列で 4 色に塗り分ける"""
    m = np.zeros((1, 1))
    while len(m) < 8:
        m = np.block([[4 * m, 4 * m + 2], [4 * m + 3, 4 * m + 1]])
    b = np.tile((m + .5) / 64, (14, 14))[:108, :108]
    g = (np.arange(108) + .5 - 54) / 36
    u, v = np.meshgrid(g, g)
    clip = lambda a: np.clip(a, 0, 1)
    white = clip(.30 * (1 - np.hypot(u - .05, v + 1) / .75))
    magenta = clip(.62 - .5 * (u * .75 + v + .75))
    yellow = clip(.75 * (u * .9 - v - .35)) * (1 - magenta)
    rgb = lambda c: [int(c[i:i + 2], 16) for i in (1, 3, 5)]
    out = np.full((108, 108, 3), rgb(RED), np.uint8)
    out[b < white + magenta + yellow] = rgb(YELLOW)
    out[b < white + magenta] = rgb(MAGENTA)
    out[b < white] = rgb(WHITE)
    im = Image.fromarray(out)
    if px % 108 == 0:
        return im.resize((px, px), Image.NEAREST)
    return im.resize((px * over, px * over), Image.NEAREST).resize((px, px), Image.BOX)


def draw(im, paths, scale):
    """vector の pathData（M / L / C / Z だけ）を im に描く。scale = px / dp"""
    for kind, color, w, d in paths:
        t = iter(re.findall(r"[MLCZ]|-?[\d.]+", d))
        pt = lambda first=None: np.array([float(first if first else next(t)), float(next(t))]) * scale
        pts, cmd = [], ""
        for tok in t:
            if tok == "Z":
                pts.append(pts[0])
                continue
            if tok in "MLC":
                cmd, tok = tok, None
            p = pt(tok)
            if cmd == "C":
                q, r, a = pt(), pt(), pts[-1]
                pts += [(1 - s) ** 3 * a + 3 * (1 - s) ** 2 * s * p + 3 * (1 - s) * s * s * q + s ** 3 * r
                        for s in np.linspace(0, 1, 41)[1:]]
            else:
                pts.append(p)
        dr = ImageDraw.Draw(im)
        if kind == "fill":
            dr.polygon([tuple(p) for p in pts], fill=color)
            continue
        # 線は、折れ目を尖らせ（miter）端を切り落とした（butt）帯として、区間ごとの四角で塗る
        p = np.array([q for i, q in enumerate(pts) if i == 0 or np.hypot(*(q - pts[i - 1])) > 1e-6])
        t = np.diff(p, axis=0)
        t /= np.hypot(t[:, 0], t[:, 1])[:, None]
        nrm = np.stack([-t[:, 1], t[:, 0]], 1)
        closed = d.endswith("Z")
        before = np.vstack([nrm[-1:] if closed else nrm[:1], nrm])
        after = np.vstack([nrm, nrm[:1] if closed else nrm[-1:]])
        off = (before + after) / (1 + (before * after).sum(1))[:, None] * w * scale / 2
        for i in range(len(p) - 1):
            dr.polygon([tuple(q) for q in (p[i] + off[i], p[i + 1] + off[i + 1], p[i + 1] - off[i + 1], p[i] - off[i])],
                       fill=color, outline=color)
    return im


def composed(weight=WEIGHT, scale=40):
    return draw(halftone(108 * scale), foreground(weight), scale)


def visible(full, px, shape="square"):
    """見える 72dp を切り出して px 角にする"""
    n = full.width
    im = full.crop((n // 6, n // 6, n * 5 // 6, n * 5 // 6)).resize((px, px), Image.LANCZOS).convert("RGBA")
    if shape != "square":
        k = 8
        m = Image.new("L", (px * k, px * k), 0)
        box = [0, 0, px * k - 1, px * k - 1]
        ImageDraw.Draw(m).ellipse(box, fill=255) if shape == "round" else \
            ImageDraw.Draw(m).rounded_rectangle(box, px * k * .22, fill=255)
        im.putalpha(m.resize((px, px), Image.LANCZOS))
    return im


def main():
    res = MAIN / "res"
    (res / "drawable/ic_launcher_foreground.xml").write_text(vector(
        foreground(), "アダプティブアイコンの前景: 十字キーの上下左右に あ・अ・가・文、中央に A"), encoding="utf-8")
    (res / "drawable/ic_launcher_monochrome.xml").write_text(vector(
        monochrome(), "テーマアイコン用の単色版: 十字は枠線だけにして、文字と見分けられるようにする"), encoding="utf-8")
    full = composed()
    for name, k in DENSITIES.items():
        d = res / f"mipmap-{name}"
        halftone(int(108 * k)).save(d / "ic_launcher_background.png", optimize=True)
        visible(full, int(48 * k), "rounded").save(d / "ic_launcher.png", optimize=True)
        visible(full, int(48 * k), "round").save(d / "ic_launcher_round.png", optimize=True)
    visible(full, 512).save(MAIN / "ic_launcher-playstore.png", optimize=True)


if __name__ == "__main__":
    main()
