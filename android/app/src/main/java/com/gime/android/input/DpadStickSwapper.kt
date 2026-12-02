package com.gime.android.input

import kotlin.math.abs

/**
 * 十字キーと左スティックの役割を入れ替える（設定「十字キーと左スティックを入れ替える」）。
 *
 * ★Joy-Con・Xbox・Switch Pro コントローラーは**左が「スティックが上・十字が下」、右が
 *   「ボタンが上・スティックが下」**で、左右の高さがずれている。GIME の基本の所作は
 *   「左の十字（子音の行）と右のフェイスボタン（母音）を同時に押す」なので、左の親指が低く
 *   右の親指が高い構えになって打ちにくい（2026-11-21 に Joy-Con で実感）。左の十字と
 *   左スティックを入れ替えると、行と母音が左右とも上の段に揃う。右は入れ替えない
 *   （母音は ABXY + RB の 5 つを素早く打ち分けるので、スティックでは代わりにならない）。
 *
 * IME がゲームパッドの状態を受け取る入口で、`GamepadInputManager` に渡す前にかける。
 * 入力の処理本体は変えないので、どの言語モードでも同じように効く。
 *
 * - 十字 → スティック: 押している方向に倒しきった値
 * - スティック → 十字: 倒れている方向を十字の 1 方向にする。★ヒステリシス付き —— 境目で
 *   ぶれるたびに行が変わると、母音を押さえている間に余計な字が出る（行の切替 = 別の字）
 *
 * 状態（いまどの向きか）を持つので、IME の入力ごとに 1 つ使い続ける。
 */
class DpadStickSwapper(
    /// これを超えて倒れたら、その向きを押した扱いにする
    private val pressThreshold: Float = 0.5f,
    /// 押した向きは、その向きの成分がこれを下回るまで押したまま
    private val releaseThreshold: Float = 0.3f,
    /// 押している向きから別の向きへ移るには、別の向きの成分がこれだけ上回る必要がある（斜めのぶれ対策）
    private val switchMargin: Float = 0.25f,
) {
    enum class Dir { NONE, UP, DOWN, LEFT, RIGHT }

    /// いまスティックが十字としてどの向きを押しているか
    var current: Dir = Dir.NONE
        private set

    fun reset() {
        current = Dir.NONE
    }

    fun apply(s: GamepadSnapshot): GamepadSnapshot {
        val x = s.leftStickX
        val y = s.leftStickY  // Android は上が負
        current = nextDir(x, y)

        // 十字（キー由来と HAT 由来の OR）→ スティック
        val stickX = when {
            s.dpadLeft -> -1f
            s.dpadRight -> 1f
            else -> 0f
        }
        val stickY = when {
            s.dpadUp -> -1f
            s.dpadDown -> 1f
            else -> 0f
        }
        return s.copy(
            dpadUpKey = current == Dir.UP,
            dpadDownKey = current == Dir.DOWN,
            dpadLeftKey = current == Dir.LEFT,
            dpadRightKey = current == Dir.RIGHT,
            dpadUpHat = false,
            dpadDownHat = false,
            dpadLeftHat = false,
            dpadRightHat = false,
            leftStickX = stickX,
            leftStickY = stickY,
        )
    }

    /// 向きの成分（その向きへどれだけ倒れているか。逆向きなら負）
    private fun component(dir: Dir, x: Float, y: Float): Float = when (dir) {
        Dir.UP -> -y
        Dir.DOWN -> y
        Dir.LEFT -> -x
        Dir.RIGHT -> x
        Dir.NONE -> 0f
    }

    /// 一番大きく倒れている向き（成分が pressThreshold を超えていれば）
    private fun dominant(x: Float, y: Float): Dir {
        val ax = abs(x)
        val ay = abs(y)
        if (maxOf(ax, ay) <= pressThreshold) return Dir.NONE
        // 同値（真斜め）は縦勝ち（GamepadSnapshot の HAT と同じ規約）
        return if (ay >= ax) {
            if (y < 0) Dir.UP else Dir.DOWN
        } else {
            if (x < 0) Dir.LEFT else Dir.RIGHT
        }
    }

    private fun nextDir(x: Float, y: Float): Dir {
        val held = current
        if (held == Dir.NONE) return dominant(x, y)
        val mine = component(held, x, y)
        if (mine < releaseThreshold) return dominant(x, y)
        // 押したまま。別の向きがはっきり上回ったときだけ移る
        val other = dominant(x, y)
        if (other != Dir.NONE && other != held && component(other, x, y) > mine + switchMargin) return other
        return held
    }
}
