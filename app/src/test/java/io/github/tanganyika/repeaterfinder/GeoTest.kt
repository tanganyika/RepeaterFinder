package io.github.tanganyika.repeaterfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class GeoTest {
    private fun near(lat: Double, lon: Double, a: Area?, metres: Double) {
        assertNotNull(a)
        assertEquals(0.0, Geo.distanceBearing(lat, lon, a!!.lat, a.lon).first, metres)
    }

    @Test
    fun gridReferences() {
        near(56.79685, -5.003508, Geo.fromGridRef("NN 16667 71285"), 20.0) // Ben Nevis
        near(51.4779, -0.0015, Geo.fromGridRef("TQ 389 773"), 100.0) // Greenwich
        near(54.1803, -5.9208, Geo.fromGridRef("IJ 358 277"), 150.0) // Slieve Donard, on the Irish Grid
        assertEquals(Geo.fromGridRef("SU2076"), Geo.fromGridRef("su 20 76"))
        assertEquals(1000.0, Math.toRadians(Geo.fromGridRef("SU2076")!!.dlat) * Geo.EARTH_R, 0.01)
        for (bad in listOf("", "SU", "SU207", "SU 20 7", "AA1234", "123456")) assertNull(bad, Geo.fromGridRef(bad))
    }

    @Test
    fun locators() {
        near(52.229, 0.125, Geo.fromLocator("JO02bf"), 500.0)
        assertEquals("JO02bf", Geo.toLocator(52.229, 0.125))
        assertNull(Geo.fromLocator("I065PE"))
        assertNull(Geo.fromLocator("ZZ99"))
    }

    @Test
    fun places() {
        near(52.2, -0.12, Geo.parsePlace(" 52.2, -0.12 "), 1.0)
        assertNotNull(Geo.parsePlace("IO91wm"))
        assertNotNull(Geo.parsePlace("TL 450 585"))
        assertNull("too big to start a path from", Geo.parsePlace("IO91"))
        assertNull(Geo.parsePlace("Cambridge"))
        assertNull(Geo.parsePlace("99, 0"))
    }

    @Test
    fun bearings() {
        val (la, lo) = Geo.destination(52.0, 0.0, 70.0, 50_000.0)
        val (d, b) = Geo.distanceBearing(52.0, 0.0, la, lo)
        assertEquals(50_000.0, d, 0.01)
        assertEquals(70.0, b, 1e-6)
        assertEquals("N", Geo.compass(350.0))
        assertEquals("SW", Geo.compass(225.0))
    }
}
