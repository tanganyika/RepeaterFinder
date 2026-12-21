package io.github.tanganyika.repeaterfinder

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.IOException

class ListStoreTest {
    @get:Rule val tmp = TemporaryFolder()
    private val day = 24 * 3600 * 1000L
    private var now = 1_800_000_000_000L
    private var answer: () -> String = { throw IOException("offline") }

    private fun store() = ListStore(tmp.root, { answer().toByteArray() }, { now })
    private fun api(n: Int) = (1..n).joinToString(",", """{"data":[""", "]}") {
        """{"type":"AV","status":"OPERATIONAL","modeCodes":["A"],"tx":145700000,"rx":145100000,"repeater":"GB3$it","band":"2M","locator":"IO91LT"}"""
    }
    private val csv = "repeater,band,TX,RX,Modes,QTHR,lat,lon\n" + (1..150).joinToString("\n") { "GB7$it,2M,145.7,145.1,A,IO91LT,51.819,-1.05" }

    @Test
    fun ageAndOffline() {
        assertNull(store().load())
        assertTrue(store().isOld(null))
        answer = { api(200) }
        store().refresh()
        assertFalse(store().isOld(store().load()))
        now += 29 * day
        assertFalse(store().isOld(store().load()))
        now += 2 * day
        assertTrue(store().isOld(store().load()))
        // no connection: the refresh fails and the old copy is still there
        answer = { throw IOException("offline") }
        assertThrows(IOException::class.java) { store().refresh() }
        assertEquals(200, store().load()!!.listings.size)
        assertTrue("so that it is tried again next time", store().isOld(store().load()))
    }

    @Test
    fun aBadAnswerDoesNotReplaceTheList() {
        answer = { api(200) }
        store().refresh()
        for (bad in listOf("<html>Just a moment...</html>", api(3), api(200).dropLast(500), "", "{}")) {
            answer = { bad }
            assertThrows(IOException::class.java) { store().refresh() }
            assertEquals(200, store().load()!!.listings.size)
        }
    }

    @Test
    fun csvAndDownloadReplaceEachOther() {
        answer = { api(200) }
        store().refresh()
        assertThrows(IOException::class.java) { store().import("a,b\n1,2") }
        store().import(csv)
        assertTrue(store().load()!!.imported)
        assertEquals(150, store().load()!!.listings.size)
        store().refresh()
        assertFalse(store().load()!!.imported)
    }
}
