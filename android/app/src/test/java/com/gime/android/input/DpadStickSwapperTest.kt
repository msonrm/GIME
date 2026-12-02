package com.gime.android.input

import com.gime.android.input.DpadStickSwapper.Dir
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** 十字キーと左スティックの入れ替え（`DpadStickSwapper`）。 */
class DpadStickSwapperTest {

    private fun stick(x: Float, y: Float) = GamepadSnapshot(leftStickX = x, leftStickY = y)

    @Test
    fun スティックを倒すと十字の1方向になる() {
        val sw = DpadStickSwapper()
        val out = sw.apply(stick(-0.9f, 0.1f))
        assertTrue(out.dpadLeft)
        assertFalse(out.dpadUp || out.dpadDown || out.dpadRight)
        // スティック側は十字の値（何も押していない = 中立）
        assertEquals(0f, out.leftStickX)
        assertEquals(0f, out.leftStickY)
    }

    @Test
    fun 十字を押すとスティックを倒しきった値になる() {
        val sw = DpadStickSwapper()
        val out = sw.apply(GamepadSnapshot(dpadDownKey = true))
        assertEquals(1f, out.leftStickY)
        assertEquals(0f, out.leftStickX)
        assertFalse(out.dpadDown)  // 十字そのものは押していない扱い
        val hat = sw.apply(GamepadSnapshot(dpadLeftHat = true))
        assertEquals(-1f, hat.leftStickX)
        assertFalse(hat.dpadLeft)
    }

    @Test
    fun 倒し始めは0点5を超えるまで押さない() {
        val sw = DpadStickSwapper()
        assertEquals(Dir.NONE, sw.apply(stick(0f, -0.45f)).let { sw.current })
        sw.apply(stick(0f, -0.55f))
        assertEquals(Dir.UP, sw.current)
    }

    @Test
    fun 戻すときは0点3を下回るまで押したまま() {
        // ★境目（0.5 前後）でぶれても行が切れない
        val sw = DpadStickSwapper()
        sw.apply(stick(0f, -0.8f))
        for (y in listOf(-0.45f, -0.55f, -0.35f, -0.48f)) {
            sw.apply(stick(0f, y))
            assertEquals("y=$y", Dir.UP, sw.current)
        }
        sw.apply(stick(0f, -0.25f))
        assertEquals(Dir.NONE, sw.current)
    }

    @Test
    fun 斜めにぶれても向きは簡単には変わらない() {
        // ★押さえたまま斜めにずれるたびに行が変わると、母音を押さえている間に余計な字が出る
        val sw = DpadStickSwapper()
        sw.apply(stick(-0.8f, 0f))  // 左
        sw.apply(stick(-0.6f, -0.65f))  // ほぼ真斜め（上がわずかに勝つ）
        assertEquals(Dir.LEFT, sw.current)
        sw.apply(stick(-0.2f, -0.9f))  // はっきり上
        assertEquals(Dir.UP, sw.current)
    }

    @Test
    fun ボタンと他の軸はそのまま() {
        val sw = DpadStickSwapper()
        val base = GamepadSnapshot(buttonA = true, lb = true, rightStickX = 0.7f, lsClick = true, ltValueKey = 1f)
        val out = sw.apply(base)
        assertTrue(out.buttonA && out.lb && out.lsClick)
        assertEquals(0.7f, out.rightStickX)
        assertEquals(1f, out.ltValue)
    }
}
