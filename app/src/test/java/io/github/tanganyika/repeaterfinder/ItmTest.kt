package io.github.tanganyika.repeaterfinder

import org.junit.Assert.assertEquals
import org.junit.Test

class ItmTest {
    /**
     * Each line of itm.txt is a real UK terrain profile and what Coverant's itm.rs makes of it:
     * step (m), aerial heights (m), MHz, 1 = vertical, loss (dB), mode, ground heights.
     */
    @Test
    fun matchesCoverant() {
        val lines = javaClass.getResource("/itm.txt")!!.readText().trim().lines()
        val seen = mutableSetOf<Int>()
        for (line in lines) {
            val f = line.split(' ')
            val z = f[7].split(',').map { it.toDouble() }.toDoubleArray()
            val r = Itm.loss(z, f[0].toDouble(), f[1].toDouble(), f[2].toDouble(), f[3].toDouble(), f[4] == "1")
            val what = line.take(60)
            assertEquals(what, f[5].toDouble(), r.db, 1e-6)
            assertEquals(what, f[6].toInt(), r.mode.ordinal)
            seen += r.mode.ordinal
        }
        assertEquals(84, lines.size)
        assertEquals("every propagation mode should be covered", setOf(0, 1, 2), seen)
    }
}
