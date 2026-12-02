package com.gime.android.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ShuangpinTest {

    private fun spell(initial: String, final: String) = Shuangpin.spell(initial, final)

    @Test
    fun 零声母は_y_w_yu_で綴る() {
        assertEquals("yi", spell(Shuangpin.ZERO, "i"))
        assertEquals("you", spell(Shuangpin.ZERO, "iu"))
        assertEquals("yin", spell(Shuangpin.ZERO, "in"))
        assertEquals("wu", spell(Shuangpin.ZERO, "u"))
        assertEquals("wei", spell(Shuangpin.ZERO, "ui"))
        assertEquals("wen", spell(Shuangpin.ZERO, "un"))
        assertEquals("weng", spell(Shuangpin.ZERO, "ong"))
        assertEquals("yu", spell(Shuangpin.ZERO, "ü"))
        assertEquals("yuan", spell(Shuangpin.ZERO, "üan"))
        assertEquals("an", spell(Shuangpin.ZERO, "an"))
        assertEquals("er", spell(Shuangpin.ZERO, "er"))
    }

    @Test
    fun y_w_はゼロの別名() {
        assertEquals("ya", spell("y", "a"))
        assertEquals("ya", spell("y", "ia"))
        assertEquals("you", spell("y", "ou"))
        assertEquals("yong", spell("y", "ong"))
        assertEquals("yu", spell("y", "u"))  // 綴りで考える人は u を押す
        assertEquals("yuan", spell("y", "uan"))
        assertEquals("wo", spell("w", "o"))
        assertEquals("weng", spell("w", "eng"))
        assertEquals("wu", spell("w", "u"))
    }

    @Test
    fun jqx_の後の_ü_は_u() {
        assertEquals("ju", spell("j", "ü"))
        assertEquals("ju", spell("j", "u"))
        assertEquals("jue", spell("j", "üe"))
        assertEquals("quan", spell("q", "üan"))
        assertEquals("quan", spell("q", "uan"))
        assertEquals("xun", spell("x", "un"))
        assertEquals("xiong", spell("x", "iong"))
    }

    @Test
    fun nl_の後_ü_単独は_v_üe_は_ue() {
        assertEquals("lv", spell("l", "ü"))
        assertEquals("nv", spell("n", "ü"))
        assertEquals("lue", spell("l", "üe"))  // ★lve は PinyinIME の綴りに無い
        assertEquals("nue", spell("n", "üe"))
        assertEquals("nu", spell("n", "u"))    // u と ü は別の音節
        assertNull(spell("l", "ün"))
    }

    @Test
    fun 組めない組み合わせは_null() {
        assertNull(spell("b", "ü"))
        assertNull(spell("j", "a"))
        assertNull(spell("b", "er"))
        assertNull(spell("g", "i"))
        assertNull(spell("w", "ong"))
    }

    @Test
    fun ふつうの声母() {
        assertEquals("zhi", spell("zh", "i"))
        assertEquals("zhang", spell("zh", "ang"))
        assertEquals("gong", spell("g", "ong"))
        assertEquals("diu", spell("d", "iu"))
        assertEquals("gui", spell("g", "ui"))
    }

    @Test
    fun 表からすべての音節に届く() {
        val reachable = mutableSetOf<String>()
        for (initial in Shuangpin.INITIALS.flatten().filterNotNull()) {
            for (final in Shuangpin.FINALS.flatten().filterNotNull()) {
                Shuangpin.spell(initial, final)?.let { reachable += it }
            }
        }
        assertEquals(emptySet<String>(), Shuangpin.SYLLABLES - reachable)
    }

    @Test
    fun 表のどの韵母も少なくとも_1_つの声母と組める() {
        val initials = Shuangpin.INITIALS.flatten().filterNotNull()
        for (final in Shuangpin.FINALS.flatten().filterNotNull()) {
            assertTrue(final, initials.any { Shuangpin.spell(it, final) != null })
        }
    }

    @Test
    fun 韵母は_35_個_と空韵() {
        assertEquals(36, Shuangpin.FINALS.flatten().filterNotNull().size)
        assertTrue(Shuangpin.EMPTY_RHYME in Shuangpin.FINALS.flatten())
    }

    @Test
    fun 空韵は_zh_ch_sh_r_z_c_s_だけ() {
        assertEquals("zhi", spell("zh", Shuangpin.EMPTY_RHYME))
        assertEquals("si", spell("s", Shuangpin.EMPTY_RHYME))
        assertNull(spell("b", Shuangpin.EMPTY_RHYME))
        assertNull(spell(Shuangpin.ZERO, Shuangpin.EMPTY_RHYME))
    }

    // MARK: - 注音

    @Test
    fun 注音の綴りはピンインより厳しい() {
        assertEquals("ju", Shuangpin.spellZhuyin("j", "ü"))
        assertNull(Shuangpin.spellZhuyin("j", "u"))       // ㄐㄨ は無い（ピンインの ju は ㄐㄩ）
        assertNull(Shuangpin.spellZhuyin("q", "uan"))
        assertNull(Shuangpin.spellZhuyin("zh", "i"))      // ㄓ は単独（空韵）
        assertEquals("zhi", Shuangpin.spellZhuyin("zh", Shuangpin.EMPTY_RHYME))
        assertNull(Shuangpin.spellZhuyin("y", "a"))       // 注音に y / w は無い
        assertEquals("ya", Shuangpin.spellZhuyin(Shuangpin.ZERO, "ia"))
        assertNull(Shuangpin.initialAtZhuyin(7, 0))       // LB+↑ の y w は出さない
    }

    @Test
    fun 注音の表からもすべての音節に届く() {
        val reachable = mutableSetOf<String>()
        for (initial in Shuangpin.INITIALS.flatten().filterNotNull()) {
            for (final in Shuangpin.FINALS.flatten().filterNotNull()) {
                Shuangpin.spellZhuyin(initial, final)?.let { reachable += it }
            }
        }
        // ★yo（ㄧㄛ・唷 / 喲）だけは届かない。ピンインでは y + o だが、注音に y は無く、韵母表に
        //   ㄧㄛ の欄も無い。間投詞のごく稀な音節なので欄は足さない（2026-11-24）
        assertEquals(setOf("yo"), Shuangpin.SYLLABLES - reachable)
    }

    @Test
    fun ピンインから注音へ() {
        assertEquals("ㄓㄤ", Shuangpin.toZhuyin("zhang"))
        assertEquals("ㄓ", Shuangpin.toZhuyin("zhi"))
        assertEquals("ㄙ", Shuangpin.toZhuyin("si"))
        assertEquals("ㄐㄩ", Shuangpin.toZhuyin("ju"))
        assertEquals("ㄑㄩㄢ", Shuangpin.toZhuyin("quan"))
        assertEquals("ㄌㄩ", Shuangpin.toZhuyin("lv"))
        assertEquals("ㄋㄩㄝ", Shuangpin.toZhuyin("nue"))
        assertEquals("ㄒㄩㄥ", Shuangpin.toZhuyin("xiong"))
        assertEquals("ㄍㄨㄥ", Shuangpin.toZhuyin("gong"))
        assertEquals("ㄧㄡ", Shuangpin.toZhuyin("you"))
        assertEquals("ㄨㄥ", Shuangpin.toZhuyin("weng"))
        assertEquals("ㄦ", Shuangpin.toZhuyin("er"))
        assertEquals("ㄉㄧㄡ", Shuangpin.toZhuyin("diu"))
        assertEquals("ㄍㄨㄟ", Shuangpin.toZhuyin("gui"))
        assertEquals("ㄌㄨㄣ", Shuangpin.toZhuyin("lun"))
    }

    @Test
    fun どの音節も注音だけになる() {
        val zhuyinChars = Regex("^[\u3105-\u3129]+$")
        for (s in Shuangpin.SYLLABLES) {
            assertTrue("$s → ${Shuangpin.toZhuyin(s)}", zhuyinChars.matches(Shuangpin.toZhuyin(s)))
        }
    }
}
