package io.github.qiu9011.ciyu.lyrics

import org.junit.Assert.*
import org.junit.Test

class LrcTest {
    @Test fun halfSecondAndNumericEntry() {
        val doc = Lrc.parse("[00:12.000]甲\n[00:15.100]乙")
        val earlier = doc.shift(1,-500,true)
        assertEquals("[00:11.500]甲\n[00:14.600]乙", earlier.encode())
        assertEquals("[00:11.500]甲\n[00:15.100]乙", earlier.shift(1,500,false).encode())
        assertEquals(83400L, readTime("01:23.4"))
        assertEquals(83400L, readTime("83.4"))
        assertEquals(83400L, readTime("01:23:40"))
        assertThrows(IllegalArgumentException::class.java) { readTime("00:60.1") }
    }

    @Test fun linkedLinesAndExtendedTime() {
        val src = "[ti:实验]\n[offset:+100]\n[00:12.000]<00:12.000>你<00:12.300>好\n[00:12]Hello\n[00:12]Ni hao\n"
        val doc = Lrc.parse(src)
        assertEquals(1,doc.rows.size)
        val moved = doc.shift(0,500,false).encode()
        assertEquals("[ti:实验]\n[00:12.400]<00:12.400>你<00:12.700>好\n[00:12.400]Hello\n[00:12.400]Ni hao\n",moved)
        assertEquals(moved,Lrc.parse(moved).encode())
    }

    @Test fun multipleTagsAndUntimedLines() {
        val doc = Lrc.parse("[ar:清音]\n[00:01][00:09]重唱\n[00:04]第二行\n未打点")
        assertEquals(listOf(1000L,4000L,9000L,null),doc.rows.map { it.ms })
        assertTrue(doc.edit(3,doc.rows[3].move(10300)).encode().endsWith("[00:10.300]未打点"))
    }

    @Test fun invalidShiftsBlocked() {
        val doc = Lrc.parse("[00:00.1]甲\n[00:01.0]乙")
        assertThrows(IllegalArgumentException::class.java) { doc.shift(0,-500,true).encode() }
        assertThrows(IllegalArgumentException::class.java) { doc.shift(1,-950,false).encode() }
        assertThrows(IllegalArgumentException::class.java) { doc.encode(999) }
        assertThrows(IllegalArgumentException::class.java) { Lrc.parse("[00:02]<00:01>甲").encode() }
    }

    @Test fun codePointsAndTimingArePreserved() {
        val t = syllables("林🌙间",1000,4000)
        assertEquals(listOf(1000L,2000L,3000L),t.map { it.ms })
        assertEquals("林🌙间",t.joinToString("") { it.text })
        assertEquals("林🌙间",plain("<00:01>林<00:02>🌙<00:03>间"))
        assertEquals("abc",syllables("a<00:03>b<00:04>c",0,4000).joinToString("") { it.text })
    }

    @Test fun earlyWordTimeCanBeRepairedAfterOffset() {
        val doc = Lrc.parse("[offset:200]\n[00:00.100]<00:00.100>早")
        assertThrows(IllegalArgumentException::class.java) { doc.encode() }
        assertEquals("[00:00.400]<00:00.400>早", doc.shift(0, 500, true).encode())
        assertThrows(IllegalArgumentException::class.java) { Lrc.parse("[00:89]错误").encode() }
    }
}
