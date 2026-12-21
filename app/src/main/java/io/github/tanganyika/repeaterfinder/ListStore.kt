package io.github.tanganyika.repeaterfinder

import org.json.JSONException
import java.io.File
import java.io.IOException

/** The repeater list, kept on the phone as it was downloaded; the file's date is the list's date. */
class ListStore(private val dir: File, private val download: (String) -> ByteArray, private val now: () -> Long = System::currentTimeMillis) {
    class Saved(val listings: List<Listing>, val fetchedAt: Long, val imported: Boolean)

    private val api = File(dir, "etcc.json")
    private val csv = File(dir, "ukrepeater.csv")

    /** The copy on the phone, or null if there is none that can be read. */
    fun load(): Saved? = listOf(api, csv).filter { it.exists() }.sortedByDescending { it.lastModified() }.firstNotNullOfOrNull { f ->
        try {
            Saved(parse(f == csv, f.readText()), f.lastModified(), f == csv)
        } catch (e: IOException) {
            null
        }
    }

    fun isOld(s: Saved?): Boolean = s == null || now() - s.fetchedAt !in 0..MAX_AGE_MS

    /** Downloads the list. The copy on the phone is only replaced once the new one has been read. */
    fun refresh(): Saved = save(api, download(URL).toString(Charsets.UTF_8))

    /** Uses a repeaterlist.csv the user downloaded from ukrepeater.net. */
    fun import(text: String): Saved = save(csv, text)

    private fun save(f: File, text: String): Saved {
        val list = parse(f == csv, text)
        dir.mkdirs()
        val part = File(dir, f.name + ".part")
        part.writeText(text)
        part.setLastModified(now())
        if (!part.renameTo(f)) throw IOException("can't save the list")
        (if (f == api) csv else api).delete()
        return Saved(list, now(), f == csv)
    }

    private fun parse(isCsv: Boolean, text: String): List<Listing> {
        val list = try {
            if (isCsv) Listing.parseCsv(text) else Listing.parseApi(text)
        } catch (e: JSONException) {
            throw IOException("the answer wasn't a repeater list", e)
        }
        // a cut-off or empty answer must not replace a good list
        if (list.size < MIN_ENTRIES) throw IOException("the list has only ${list.size} entries")
        return list
    }

    companion object {
        const val URL = "https://api-beta.rsgb.online/all/systems"
        const val CSV_PAGE = "https://ukrepeater.net/csvfiles.html"
        const val MAX_AGE_MS = 30L * 24 * 3600 * 1000
        private const val MIN_ENTRIES = 100
    }
}
