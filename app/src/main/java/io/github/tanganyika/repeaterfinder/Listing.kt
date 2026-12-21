package io.github.tanganyika.repeaterfinder

import org.json.JSONObject
import java.io.IOException
import java.util.Locale
import kotlin.math.abs
import kotlin.math.pow

enum class Kind(val label: String, val single: String) {
    REPEATER("Repeaters", "Repeater"),
    GATEWAY("Gateways", "Gateway"),
    PACKET("Packet & APRS", "Packet or APRS"),
    BEACON("Beacons", "Beacon"),
    TV("TV", "TV"),
    LINK("Links", "Link"),
}

enum class RadioMode(val code: String, val label: String) {
    FM("A", "FM"),
    DMR("M", "DMR"),
    DSTAR("D", "D-STAR"),
    FUSION("F", "Fusion"),
    P25("P", "P25"),
    NXDN("N", "NXDN"),
    M17("7", "M17"),
    TETRA("E", "TETRA"),
    PACKET("X", "Packet"),
    BEACON("B", "CW/data beacon"),
    TV("T", "TV"),
    SSTV("S", "SSTV"),
    ;

    val digitalVoice get() = this in DIGITAL

    companion object {
        private val DIGITAL = setOf(DMR, DSTAR, FUSION, P25, NXDN, M17, TETRA)
        fun of(code: String) = entries.find { it.code == code }
    }
}

/** One repeater, gateway or beacon as the RSGB's ETCC lists it. */
data class Listing(
    val callsign: String,
    val kind: Kind,
    val band: String,
    /** what the repeater sends on and what it listens on (MHz); [rxMhz] is 0 if it only sends */
    val txMhz: Double,
    val rxMhz: Double,
    val modes: List<RadioMode>,
    /** Hz, or null for none */
    val ctcss: Double?,
    val colourCode: Int?,
    val town: String,
    val locator: String,
    val keeper: String,
    /** where it is, as closely as the list says */
    val area: Area,
    val operational: Boolean,
    val reducedOutput: Boolean = false,
    /** effective radiated power (dBW), or null if not given */
    val erpDbw: Double? = null,
    val antennaHeightM: Double? = null,
    val horizontal: Boolean = false,
    val bandwidthKhz: Double = 12.5,
    /** its grid reference and locator name places well apart, so one of them is wrong */
    val doubtfulPlace: Boolean = false,
) {
    val id get() = "$callsign $txMhz $rxMhz ${area.lat} ${area.lon}"
    val modesText get() = modes.joinToString(" ") { it.label }

    /** "+7.6", "−0.6", "simplex" or, for a cross-band or odd one, the input frequency. */
    val shiftText: String
        get() {
            if (rxMhz == 0.0) return "transmits only"
            val d = rxMhz - txMhz
            if (abs(d) < 1e-6) return "simplex"
            if (abs(d) > 60) return "input ${mhz(rxMhz)}"
            return (if (d > 0) "+" else "−") + trim(abs(d), 4) + " MHz"
        }

    val accessText: String
        get() = listOfNotNull(ctcss?.let { "CTCSS ${trim(it, 1)}" }, colourCode?.let { "CC $it" }).joinToString(" · ")

    companion object {
        fun trim(v: Double, places: Int): String {
            val s = String.format(Locale.UK, "%.${places}f", v)
            return if ('.' in s) s.trimEnd('0').trimEnd('.') else s
        }

        /** At least three decimals, more if it needs them: 145.700, 439.4625. */
        fun mhz(v: Double): String {
            val s = trim(v, 6)
            val have = s.substringAfter('.', "").length
            return if (have >= 3) s else String.format(Locale.UK, "%.3f", v)
        }

        /** Lowest band first, whatever this list calls its bands. */
        fun bandOrder(band: String): Double {
            val m = Regex("([0-9.]+)(CM|M|MM|GHZ)").matchEntire(band) ?: return 1e9
            val n = m.groupValues[1].toDouble()
            return when (m.groupValues[2]) { "M" -> 300 / n; "CM" -> 30000 / n; "MM" -> 300000 / n; else -> n * 1000 }
        }

        fun bandLabel(band: String) = when {
            band.endsWith("GHZ") -> band.dropLast(3) + " GHz"
            else -> band.lowercase(Locale.ROOT).replace("cm", " cm").replace(Regex("(?<=[0-9])m"), " m")
        }

        private fun bandName(s: String) = s.trim().uppercase(Locale.ROOT).let { if (it == "70CMS") "70CM" else it }

        private fun title(s: String) =
            s.trim().lowercase(Locale.UK).replace(Regex("\\s+"), " ").replace(Regex("(^|[ /(-])[a-z]")) { it.value.uppercase(Locale.UK) }

        /** The ETCC's API, https://api-beta.rsgb.online/all/systems */
        fun parseApi(text: String): List<Listing> {
            val data = JSONObject(text).getJSONArray("data")
            return (0 until data.length()).mapNotNull { i ->
                val o = data.getJSONObject(i)
                val more = o.optJSONObject("extraDetails")
                val codes = o.optJSONArray("modeCodes")?.let { a -> (0 until a.length()).map { a.getString(it) } } ?: emptyList()
                val locator = o.optString("locator").trim()
                // the grid reference names a 1 km square, the locator one of about 5 km or 100 km
                val square = locatorArea(locator)
                val area = Geo.fromGridRef(more?.optString("ngr") ?: "") ?: square ?: return@mapNotNull null
                val status = o.optString("status").trim().uppercase(Locale.ROOT)
                Listing(
                    callsign = o.optString("repeater").trim(),
                    kind = when (o.optString("type")) {
                        "AG", "DG" -> Kind.GATEWAY
                        "AP", "PX", "PN", "DD" -> Kind.PACKET
                        "BN" -> Kind.BEACON
                        "TV", "ST" -> Kind.TV
                        "RL" -> Kind.LINK
                        else -> Kind.REPEATER // AV, DV, DM, and anything new, so that it isn't hidden
                    },
                    band = bandName(o.optString("band")),
                    txMhz = o.optDouble("tx", 0.0) / 1e6,
                    rxMhz = o.optDouble("rx", 0.0) / 1e6,
                    modes = codes.mapNotNull { RadioMode.of(it.substringBefore(':')) }.distinct().sorted(),
                    ctcss = o.optDouble("ctcss", 0.0).takeIf { it > 0 },
                    colourCode = codes.firstOrNull { it.startsWith("M:") }?.substringAfter(':')?.toIntOrNull(),
                    town = title(o.optString("town")),
                    locator = locator,
                    keeper = o.optString("keeperCallsign").trim(),
                    area = area,
                    operational = status != "NOT OPERATIONAL",
                    reducedOutput = status == "REDUCED OUTPUT",
                    erpDbw = o.optDouble("dbwErp").takeIf { !it.isNaN() },
                    antennaHeightM = more?.optDouble("antennaHeight")?.takeIf { it > 0 },
                    horizontal = more?.optString("polarisation") == "H",
                    bandwidthKhz = o.optDouble("txbw", 12.5).takeIf { it > 0 } ?: 12.5,
                    doubtfulPlace = square != null && Geo.distanceBearing(square.lat, square.lon, area.lat, area.lon).first > 8000,
                ).takeIf { it.callsign.isNotEmpty() && it.txMhz > 0 }
            }.distinct()
        }

        // a 4-character square is too big to guess a path from
        private fun locatorArea(s: String) = if (s.length >= 6) Geo.fromLocator(s) else null

        /** repeaterlist.csv from https://ukrepeater.net/csvfiles.html */
        fun parseCsv(text: String): List<Listing> {
            val rows = csvRows(text)
            val head = rows.firstOrNull()?.map { it.trim().lowercase(Locale.ROOT) } ?: throw IOException("The file is empty")
            fun col(vararg names: String) = head.indexOfFirst { it in names }
            val call = col("repeater", "callsign")
            val tx = col("tx")
            val rx = col("rx")
            val lat = col("lat")
            val lon = col("lon")
            if (minOf(call, tx, rx, lat, lon) < 0) {
                throw IOException("This isn't ukrepeater.net's repeater list: it needs repeater, TX, RX, lat and lon columns")
            }
            val band = col("band")
            val modes = col("modes")
            val loc = col("qthr", "locator")
            val where = col("where")
            val tone = col("ctcss/cc")
            val keeper = col("keeper")
            return rows.drop(1).mapNotNull { r ->
                fun get(i: Int) = r.getOrNull(i)?.trim() ?: ""
                val la = get(lat).toDoubleOrNull() ?: return@mapNotNull null
                val lo = get(lon).toDoubleOrNull() ?: return@mapNotNull null
                val t = get(tx).toDoubleOrNull() ?: return@mapNotNull null
                val m = get(modes).mapNotNull { RadioMode.of(it.toString()) }.distinct().sorted()
                // one column for both: colour codes are whole numbers up to 15, tones have a decimal
                val code = get(tone).toIntOrNull()?.takeIf { it in 0..15 }
                // the position is rounded to as many places as it has, sometimes on purpose
                val places = maxOf(get(lat).substringAfter('.', "").length, get(lon).substringAfter('.', "").length)
                val size = 10.0.pow(-places)
                Listing(
                    callsign = get(call), kind = Kind.REPEATER, band = bandName(get(band)), txMhz = t,
                    rxMhz = get(rx).toDoubleOrNull() ?: 0.0, modes = m,
                    ctcss = if (code == null) get(tone).toDoubleOrNull()?.takeIf { it > 0 } else null,
                    colourCode = code?.takeIf { RadioMode.DMR in m }, town = title(get(where)), locator = get(loc),
                    keeper = get(keeper), area = Area(la, lo, size, size), operational = true,
                ).takeIf { it.callsign.isNotEmpty() && t > 0 }
            }.distinct()
        }

        private fun csvRows(text: String): List<List<String>> {
            val rows = mutableListOf<List<String>>()
            var row = mutableListOf<String>()
            val field = StringBuilder()
            var quoted = false
            val s = text.removePrefix("\uFEFF")
            var i = 0
            fun endField() { row.add(field.toString()); field.clear() }
            while (i < s.length) {
                val c = s[i]
                when {
                    c == '"' && quoted && s.getOrNull(i + 1) == '"' -> { field.append('"'); i++ }
                    c == '"' -> quoted = !quoted
                    c == ',' && !quoted -> endField()
                    c == '\r' && !quoted -> {}
                    c == '\n' && !quoted -> { endField(); rows.add(row); row = mutableListOf() }
                    else -> field.append(c)
                }
                i++
            }
            endField()
            rows.add(row)
            return rows.filter { r -> r.any { it.isNotBlank() } }
        }
    }
}
