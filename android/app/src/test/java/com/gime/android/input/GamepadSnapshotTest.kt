package com.gime.android.input

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 機器ごとの軸の合成（`GamepadSnapshot.mergeAxes`）。
 * Joy-Con の L と R を 2 台の別機器として受け、1 台のゲームパッドとして扱うための部分。
 */
class GamepadSnapshotTest {

    /// Joy-Con (L) の MotionEvent から作られる値（右スティックは載っていない = 0）
    private fun joyConL(x: Float = 0f, y: Float = 0f) = GamepadSnapshot(leftStickX = x, leftStickY = y)

    /// Joy-Con (R) の MotionEvent から作られる値（左スティックは載っていない = 0）
    private fun joyConR(x: Float = 0f, y: Float = 0f) = GamepadSnapshot(rightStickX = x, rightStickY = y)

    @Test
    fun 両方のスティックが同時に生きる() {
        val merged = GamepadSnapshot.mergeAxes(
            GamepadSnapshot(),
            listOf(joyConL(y = -1f), joyConR(x = 1f)),
        )
        assertEquals(-1f, merged.leftStickY)
        assertEquals(1f, merged.rightStickX)
    }

    @Test
    fun 片方が中立に戻っても_もう片方は消えない() {
        // ★直す前は、L の event が来るたびに右スティックが 0 で上書きされていた。
        //   「後から来た値で上書き」でもたまたま通らないよう、両方の順で確かめる
        for (devices in listOf(listOf(joyConL(), joyConR(y = 1f)), listOf(joyConR(y = 1f), joyConL()))) {
            val merged = GamepadSnapshot.mergeAxes(GamepadSnapshot(), devices)
            assertEquals(1f, merged.rightStickY)
            assertEquals(0f, merged.leftStickY)
        }
    }

    @Test
    fun 同じ軸は大きく倒れている方を取る() {
        val merged = GamepadSnapshot.mergeAxes(
            GamepadSnapshot(),
            listOf(joyConL(x = 0.2f), joyConL(x = -0.9f)),
        )
        assertEquals(-0.9f, merged.leftStickX)
    }

    @Test
    fun ボタンの状態はそのまま残す() {
        val base = GamepadSnapshot(buttonA = true, lb = true, dpadUpKey = true, ltValueKey = 1f)
        val merged = GamepadSnapshot.mergeAxes(base, listOf(joyConL(), joyConR()))
        assertTrue(merged.buttonA)
        assertTrue(merged.lb)
        assertTrue(merged.dpadUp)
        assertEquals(1f, merged.ltValue)
    }

    @Test
    fun HATはどれかが押していれば押している_トリガーは最大値() {
        val merged = GamepadSnapshot.mergeAxes(
            GamepadSnapshot(),
            listOf(
                GamepadSnapshot(dpadLeftHat = true, ltValueAxis = 0.3f),
                GamepadSnapshot(ltValueAxis = 0.8f, rtValueAxis = 0.6f),
            ),
        )
        assertTrue(merged.dpadLeft)
        assertFalse(merged.dpadRight)
        assertEquals(0.8f, merged.ltValueAxis)
        assertEquals(0.6f, merged.rtValueAxis)
    }

    @Test
    fun 機器が無ければ軸はすべて中立() {
        val merged = GamepadSnapshot.mergeAxes(
            GamepadSnapshot(leftStickX = 1f, dpadUpHat = true, rtValueAxis = 1f),
            emptyList(),
        )
        assertEquals(0f, merged.leftStickX)
        assertFalse(merged.dpadUpHat)
        assertEquals(0f, merged.rtValueAxis)
    }
}
