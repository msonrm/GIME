package com.gime.android.input

import com.gime.android.engine.GamepadInputMode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized

/**
 * ゲームパッド入力のゴールデンテスト。
 *
 * `src/test/resources/golden/<name>.json` の各ケースを、**生のボタン列**として
 * `GamepadInputManager.updateSnapshot` に流し、模擬テキスト欄の結果と照合する。
 * 形式の正典は `golden/README.md`。
 */
@RunWith(Parameterized::class)
class GamepadGoldenTest(
    @Suppress("unused") private val label: String,
    private val case: JsonObject,
) {
    companion object {
        /// 収録するゴールデン。ファイルを足したらここにも足す
        private val FILES = listOf("japanese", "chinese", "zhuyin")

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun cases(): List<Array<Any>> = FILES.flatMap { file ->
            val path = "golden/$file.json"
            val text = GamepadGoldenTest::class.java.classLoader
                ?.getResourceAsStream(path)
                ?.bufferedReader()
                ?.readText()
                ?: error("ゴールデンが見つからない: $path")
            val root = Json.parseToJsonElement(text).jsonObject
            val cases = root["cases"]?.jsonArray ?: error("$path に cases が無い")
            cases.map { c ->
                val obj = c.jsonObject
                val name = obj["name"]?.jsonPrimitive?.content ?: error("$path: name の無いケース")
                arrayOf("$file / $name", obj)
            }
        }
    }

    @Test
    fun run() {
        case["skip"]?.jsonPrimitive?.content?.let { reason ->
            assumeTrue("skip: $reason", false)
        }
        val h = Harness()
        // 中国語は変換エンジンが要る。本物（JNI）の代わりに小さな語彙の偽物を差し込む
        h.manager.pinyinEngine = com.gime.android.engine.FakePinyinEngine()
        h.manager.setZhuyinEngine(com.gime.android.engine.FakePinyinEngine(), null)
        case["mode"]?.jsonPrimitive?.content?.let { h.switchMode(GamepadInputMode.valueOf(it)) }
        for ((i, step) in (case["steps"]?.jsonArray ?: JsonArray(emptyList())).withIndex()) {
            h.apply(step.jsonObject, "step $i")
        }
        case["expect"]?.jsonObject?.let { h.check(it, "expect") }
    }
}

/**
 * GamepadInputManager を 1 台のテキスト欄につないだ試験台。
 *
 * テキスト欄の振る舞いは素朴な 1 行のエディタ（2026-11-19 に撤去したアプリ単体のエディタと同じ）:
 * `replaceCount` はカーソル直前の字を置き換え、改行は "\n" を入れる。
 */
internal class Harness {
    val manager = GamepadInputManager()
    var text = StringBuilder()
    var cursor = 0
    val log = mutableListOf<String>()

    /// 時刻。0 から始めると「最後のエッジ = 0」の初期値と区別できず debounce が
    /// 誤爆するので、実機の uptime と同じく十分大きな値から始める
    private var now = 1_000_000L
    private val held = mutableSetOf<String>()

    init {
        manager.onDirectInsert = { s, replaceCount ->
            log += if (replaceCount > 0) "ins:$s/$replaceCount" else "ins:$s"
            if (replaceCount > 0 && cursor >= replaceCount) {
                text.replace(cursor - replaceCount, cursor, s)
                cursor = cursor - replaceCount + s.length
            } else {
                text.insert(cursor, s)
                cursor += s.length
            }
        }
        manager.onDeleteBackward = {
            log += "del"
            if (cursor > 0) {
                text.deleteCharAt(cursor - 1)
                cursor -= 1
            }
        }
        manager.onCursorMove = { offset ->
            log += "cur:$offset"
            cursor = (cursor + offset).coerceIn(0, text.length)
        }
        manager.onCursorMoveVertical = { dir -> log += "curV:$dir" }
        manager.onSelectMove = { offset -> log += "sel:$offset" }
        manager.onSelectMoveVertical = { dir -> log += "selV:$dir" }
        manager.onGetLastCharacter = { if (cursor > 0) text[cursor - 1] else null }
        manager.onConfirmOrNewline = {
            log += "newline"
            text.insert(cursor, "\n")
            cursor += 1
        }
        manager.onCtrlEnter = { log += "ctrlEnter" }
        manager.onFinalizeComposing = { log += "finalize" }
    }

    /// 開始モードへ進める。`currentMode` は外から書けないので、実機と同じく Start を押す。
    /// 空のテキスト欄で押すだけなので何も出力しない（log にも残らない）
    fun switchMode(target: GamepadInputMode) {
        repeat(GamepadInputMode.entries.size) {
            if (manager.currentMode == target) return
            apply(JsonObject(mapOf("tap" to JsonPrimitive("start"))), "switchMode")
        }
        assertEquals("開始モードに届かない", target, manager.currentMode)
    }

    fun apply(step: JsonObject, where: String) {
        step["wait"]?.let { now += it.jsonPrimitive.long; return }
        step["expect"]?.let { check(it.jsonObject, where); return }
        step["tap"]?.let { tap ->
            val buttons = names(tap)
            frame(step, pressed = buttons, released = emptyList())
            frame(JsonObject(emptyMap()), pressed = emptyList(), released = buttons)
            return
        }
        frame(step, pressed = names(step["press"]), released = names(step["release"]))
    }

    private fun frame(step: JsonObject, pressed: List<String>, released: List<String>) {
        now = step["t"]?.jsonPrimitive?.long ?: (now + 50)
        held.removeAll(released.toSet())
        held.addAll(pressed)
        manager.updateSnapshot(snapshotOf(held), now)
    }

    private fun names(e: kotlinx.serialization.json.JsonElement?): List<String> = when (e) {
        null -> emptyList()
        is JsonArray -> e.map { it.jsonPrimitive.content }
        is JsonPrimitive -> listOf(e.content)
        else -> error("ボタン名は文字列か配列: $e")
    }

    fun check(expect: JsonObject, where: String) {
        val ctx = "$where\n  log = $log\n  text = ${show(text.toString())}"
        expect["text"]?.let { assertEquals("text ($ctx)", it.jsonPrimitive.content, text.toString()) }
        expect["composing"]?.let {
            assertEquals("composing ($ctx)", it.jsonPrimitive.content, manager.hiraganaBuffer)
        }
        expect["mode"]?.let {
            assertEquals("mode ($ctx)", it.jsonPrimitive.content, manager.currentMode.name)
        }
        expect["log"]?.let { want ->
            assertEquals("log ($ctx)", want.jsonArray.map { it.jsonPrimitive.content }, log)
        }
    }

    private fun show(s: String) = "\"" + s.replace("\n", "\\n").replace("\u3000", "\\u3000") + "\""
}

/// ボタン名の集合をスナップショットに写す。名前の一覧は golden/README.md
private fun snapshotOf(held: Set<String>): GamepadSnapshot {
    val unknown = held - KNOWN_BUTTONS
    require(unknown.isEmpty()) { "未知のボタン名: $unknown" }
    fun axis(neg: String, pos: String) = when {
        neg in held -> -1f
        pos in held -> 1f
        else -> 0f
    }
    return GamepadSnapshot(
        dpadUpKey = "dpadUp" in held,
        dpadDownKey = "dpadDown" in held,
        dpadLeftKey = "dpadLeft" in held,
        dpadRightKey = "dpadRight" in held,
        buttonA = "a" in held,
        buttonB = "b" in held,
        buttonX = "x" in held,
        buttonY = "y" in held,
        lb = "lb" in held,
        rb = "rb" in held,
        ltValueKey = if ("lt" in held) 1f else 0f,
        rtValueKey = if ("rt" in held) 1f else 0f,
        start = "start" in held,
        back = "back" in held,
        lsClick = "l3" in held,
        rsClick = "r3" in held,
        // Android のスティック Y 軸は上が負
        leftStickX = axis("lsLeft", "lsRight"),
        leftStickY = axis("lsUp", "lsDown"),
        rightStickX = axis("rsLeft", "rsRight"),
        rightStickY = axis("rsUp", "rsDown"),
    )
}

private val KNOWN_BUTTONS = setOf(
    "dpadUp", "dpadDown", "dpadLeft", "dpadRight",
    "a", "b", "x", "y", "lb", "rb", "lt", "rt",
    "start", "back", "l3", "r3",
    "lsUp", "lsDown", "lsLeft", "lsRight",
    "rsUp", "rsDown", "rsLeft", "rsRight",
)
