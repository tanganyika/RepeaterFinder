package io.github.tanganyika.repeaterfinder

import android.content.SharedPreferences

/** The three kinds of station, starting from Coverant's figures for them. */
enum class Profile(val label: String, val default: Station) {
    HANDHELD("Handheld", Station(powerW = 5.0, heightM = 1.5, gainLow = -5.0, gainHigh = -5.0, lossDb = 4.0)),
    MOBILE("Mobile", Station(powerW = 25.0, heightM = 1.5, gainLow = 3.0, gainHigh = 3.0, lossDb = 1.0)),
    BASE("Base", Station(powerW = 25.0, heightM = 10.0, gainLow = 4.5, gainHigh = 4.5, lossDb = 2.0)),
}

enum class SortBy(val label: String) {
    WORK("Easiest to work"), HEAR("Easiest to hear"), DISTANCE("Nearest"), FREQUENCY("Frequency"), CALLSIGN("Callsign"),
}

/** What to show. An empty set of bands, modes or kinds means all of them. */
data class Filter(
    val bands: Set<String> = emptySet(),
    val modes: Set<RadioMode> = emptySet(),
    val kinds: Set<Kind> = setOf(Kind.REPEATER),
    val hideOffAir: Boolean = true,
    val hideOutOfReach: Boolean = true,
    val sort: SortBy = SortBy.WORK,
    val text: String = "",
) {
    fun accepts(l: Listing) = (kinds.isEmpty() || l.kind in kinds) &&
        (bands.isEmpty() || l.band in bands) &&
        (modes.isEmpty() || l.modes.any { it in modes }) &&
        (!hideOffAir || l.operational) &&
        (text.isBlank() || listOf(l.callsign, l.town, l.locator, l.keeper, Listing.mhz(l.txMhz)).any { it.contains(text.trim(), ignoreCase = true) })

    /** Whether to show something this likely; one that couldn't be worked out always is. */
    fun reaches(p: Prediction): Boolean {
        val m = p.margins ?: return true
        return !hideOutOfReach || (if (sort == SortBy.HEAR) m.hear else m.both) >= Chance.NEEDS_A_LIFT.from
    }

    fun order(): Comparator<Pair<Listing, Prediction>> {
        val near = compareBy<Pair<Listing, Prediction>> { it.second.distanceKm }
        return when (sort) {
            SortBy.WORK -> compareByDescending<Pair<Listing, Prediction>> { it.second.margins?.both ?: -1e9 }.then(near)
            SortBy.HEAR -> compareByDescending<Pair<Listing, Prediction>> { it.second.margins?.hear ?: -1e9 }.then(near)
            SortBy.DISTANCE -> near
            SortBy.FREQUENCY -> compareBy<Pair<Listing, Prediction>> { it.first.txMhz }.then(near)
            SortBy.CALLSIGN -> compareBy<Pair<Listing, Prediction>> { it.first.callsign }.then(near)
        }
    }
}

data class Settings(
    val profile: Profile = Profile.HANDHELD,
    val stations: Map<Profile, Station> = Profile.entries.associateWith { it.default },
    /** Taken off every margin: trees, buildings, local noise. 20 dB fitted what was really heard on 2 m. */
    val extraLossDb: Double = 20.0,
    val rangeKm: Int = 100,
    /** a place typed in, used in place of the phone's own */
    val fixedPlace: String = "",
) {
    val station get() = stations.getValue(profile)
}

/** Settings and filter in shared preferences. */
class Prefs(private val p: SharedPreferences) {
    private inline fun <reified T : Enum<T>> enums(key: String, default: Set<T>): Set<T> =
        p.getStringSet(key, null)?.mapNotNull { n -> enumValues<T>().find { it.name == n } }?.toSet() ?: default

    private inline fun <reified T : Enum<T>> enum(key: String, default: T): T =
        enumValues<T>().find { it.name == p.getString(key, null) } ?: default

    fun settings(): Settings {
        val d = Settings()
        return Settings(
            profile = enum("profile", d.profile),
            stations = Profile.entries.associateWith { s ->
                val v = p.getString("station_${s.name}", null)?.split(' ')?.mapNotNull { it.toDoubleOrNull() }
                if (v?.size == 5) Station(v[0], v[1], v[2], v[3], v[4]) else s.default
            },
            extraLossDb = p.getFloat("extraLoss", d.extraLossDb.toFloat()).toDouble(),
            rangeKm = p.getInt("range", d.rangeKm),
            fixedPlace = p.getString("place", "") ?: "",
        )
    }

    fun save(s: Settings) = p.edit().apply {
        putString("profile", s.profile.name)
        for ((k, v) in s.stations) putString("station_${k.name}", listOf(v.powerW, v.heightM, v.gainLow, v.gainHigh, v.lossDb).joinToString(" "))
        putFloat("extraLoss", s.extraLossDb.toFloat())
        putInt("range", s.rangeKm)
        putString("place", s.fixedPlace)
    }.apply()

    fun filter(): Filter {
        val d = Filter()
        return Filter(
            bands = p.getStringSet("bands", null)?.toSet() ?: d.bands,
            modes = enums("modes", d.modes),
            kinds = enums("kinds", d.kinds),
            hideOffAir = p.getBoolean("hideOffAir", d.hideOffAir),
            hideOutOfReach = p.getBoolean("hideOutOfReach", d.hideOutOfReach),
            sort = enum("sort", d.sort),
        )
    }

    /** The search text isn't kept: finding it still there next week would be a puzzle. */
    fun save(f: Filter) = p.edit().apply {
        putStringSet("bands", f.bands)
        putStringSet("modes", f.modes.map { it.name }.toSet())
        putStringSet("kinds", f.kinds.map { it.name }.toSet())
        putBoolean("hideOffAir", f.hideOffAir)
        putBoolean("hideOutOfReach", f.hideOutOfReach)
        putString("sort", f.sort.name)
    }.apply()
}
