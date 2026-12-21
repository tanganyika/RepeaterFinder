package io.github.tanganyika.repeaterfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class ListingTest {
    private fun api(vararg o: String) = Listing.parseApi("""{"data":[${o.joinToString()}]}""")

    @Test
    fun api() {
        val l = api(
            """{"id":997,"type":"AV","status":"OPERATIONAL","keeperCallsign":"G8GQJ","town":"BRILL","modeCodes":["A"],"tx":145700000,"repeater":"GB3VA","rx":145100000,"ctcss":118.8,"txbw":12.5,"band":"2M","locator":"IO91LT","dbwErp":14,"extraDetails":{"ngr":"SP6513","antennaHeight":0,"polarisation":"V"}}""",
            """{"id":1,"type":"DM","status":"NOT OPERATIONAL","keeperCallsign":"M0UKB","town":"KING'S LYNN","modeCodes":["A","D","M:5","F","P","N"],"tx":439675000,"repeater":"GB7BL","rx":430675000,"ctcss":0,"txbw":12.5,"band":"70CMS","locator":"IO84VV","dbwErp":11.4,"extraDetails":{"ngr":"NY8456","antennaHeight":8,"polarisation":"H"}}""",
            """{"id":2,"type":"AV","status":"OPERATIONAL","town":"JERSEY","modeCodes":["A"],"tx":145637500,"repeater":"GB3GJ","rx":145037500,"ctcss":71.9,"band":"2M","locator":"IN89WE","dbwErp":14,"extraDetails":null}""",
            """{"id":3,"type":"AV","status":"OPERATIONAL","town":"NOWHERE","modeCodes":["A"],"tx":145637500,"repeater":"GB3XX","rx":145037500,"band":"2M","locator":"IO91","extraDetails":null}""",
        )
        assertEquals(listOf("GB3VA", "GB7BL", "GB3GJ"), l.map { it.callsign })
        val (va, bl, gj) = l
        assertEquals(145.7, va.txMhz, 1e-9)
        assertEquals("−0.6 MHz", va.shiftText)
        assertEquals("CTCSS 118.8", va.accessText)
        assertNull("0 means it isn't known", va.antennaHeightM)
        assertEquals(51.82, va.area.lat, 0.01)
        assertEquals("70CM", bl.band)
        assertEquals("CC 5", bl.accessText)
        assertEquals("King's Lynn", bl.town)
        assertTrue(!bl.operational && bl.horizontal)
        assertEquals(1 / 24.0, gj.area.dlat, 1e-9)
    }

    @Test
    fun csv() {
        val l = Listing.parseCsv(
            "\"repeater\",\"band\",\"channel\",\"TX\",\"RX\",\"Modes\",\"QTHR\",\"where\",\"region\",\"ctcss/cc\",\"keeper\",\"lat\",\"lon\",\r\n" +
                "2E0CJT,70CM,DVU12,439.150000,430.150000,M,IO93,BARNSLEY,NOR,9,2E0CJT,53.5,-1.4,\r\n" +
                "GB3VA,2M,RV56,145.700000,145.100000,A,IO91LT,BRILL,SE,118.8,G8GQJ,51.819,-1.05,\r\n" +
                "GB3VA,2M,RV56,145.700000,145.100000,A,IO91LT,BRILL,SE,118.8,G8GQJ,51.819,-1.05,\r\n",
        )
        assertEquals("the same line twice is one repeater", 2, l.size)
        assertEquals(9, l[0].colourCode)
        assertNull(l[0].ctcss)
        assertEquals(0.1, l[0].area.dlat, 1e-9)
        assertEquals(118.8, l[1].ctcss!!, 1e-9)
        assertEquals(0.001, l[1].area.dlat, 1e-9)
        assertThrows(IOException::class.java) { Listing.parseCsv("<html>Just a moment...</html>") }
        assertThrows(IOException::class.java) { Listing.parseCsv("") }
    }

    @Test
    fun words() {
        assertEquals("145.700", Listing.mhz(145.7))
        assertEquals("439.4625", Listing.mhz(439.4625))
        assertEquals(listOf("10M", "6M", "2M", "70CM", "23CM", "24GHZ"), listOf("2M", "24GHZ", "23CM", "10M", "70CM", "6M").sortedBy(Listing::bandOrder))
        assertEquals("70 cm", Listing.bandLabel("70CM"))
        assertEquals("2 m", Listing.bandLabel("2M"))
        assertEquals("24 GHz", Listing.bandLabel("24GHZ"))
        assertEquals(Chance.LIKELY, Chance.of(20.0))
        assertEquals(Chance.OUT_OF_REACH, Chance.of(-10.1))
    }
}
