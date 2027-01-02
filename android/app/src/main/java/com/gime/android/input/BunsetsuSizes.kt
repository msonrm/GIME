package com.gime.android.input

/// 文節の伸縮で Mozc に渡す区切り（先頭からの各文節のよみ文字数）。
///
/// [focused] 番目の文節を [offset] 字だけ伸縮し、そこまでの区切りだけを返す（後ろは Mozc に任せる）。
/// 縮めて 0 字になる・伸ばすと文の端を越えるときは null。字数は Mozc に合わせてコードポイントで数える。
internal fun resizedBunsetsuSizes(readings: List<String>, focused: Int, offset: Int): List<Int>? {
    if (focused !in readings.indices) return null
    val sizes = readings.map { it.codePointCount(0, it.length) }
    val size = sizes[focused] + offset
    if (size < 1 || size > sizes.drop(focused).sum()) return null
    return sizes.take(focused) + size
}
