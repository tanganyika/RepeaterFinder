package io.github.tanganyika.repeaterfinder

import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/** The radio and antenna at this end. */
data class Station(
    val powerW: Double,
    val heightM: Double,
    /** dBi in free space, up to 300 MHz and above it */
    val gainLow: Double,
    val gainHigh: Double,
    /** feeder, or the body next to a hand portable (dB) */
    val lossDb: Double,
)

/** Margins over what each receiver needs (dB); [work] is null for a station that only transmits. */
data class Margins(val hear: Double, val work: Double?) {
    /** The worse direction: what a contact depends on. */
    val both get() = min(hear, work ?: hear)
}

data class Prediction(
    val distanceKm: Double,
    val bearing: Double,
    /** null if it couldn't be worked out; see [problem] */
    val margins: Margins? = null,
    val problem: String? = null,
    val lossDb: Double = 0.0,
    val mode: Itm.Mode = Itm.Mode.LINE_OF_SIGHT,
    /** least clearance of the line of sight, as a part of the first Fresnel zone; negative = blocked */
    val clearance: Double = 0.0,
    val blockedAtKm: Double = 0.0,
    val spot: Pair<Double, Double>? = null,
)

/** How likely a path is, from its margin: Coverant's wording, steps and colours. */
enum class Chance(val from: Double, val label: String, val colour: Long) {
    VERY_LIKELY(30.0, "very likely", 0xFF15803D),
    LIKELY(20.0, "likely", 0xFF15803D),
    GOOD(12.0, "good", 0xFF65A30D),
    FAIR(5.0, "fair", 0xFFD97706),
    MARGINAL(0.0, "marginal", 0xFFD97706),
    NEEDS_A_LIFT(-10.0, "needs a lift", 0xFFB91C1C),
    OUT_OF_REACH(Double.NEGATIVE_INFINITY, "out of reach", 0xFF787882),
    ;

    companion object {
        fun of(margin: Double) = entries.first { margin >= it.from }
    }
}

/**
 * Coverant's station check (stations.rs and link.rs): Longley-Rice over the terrain profile to
 * the highest ground in the square the repeater is in, both ways, against what each receiver
 * needs. The repeater's own ERP, antenna height and polarisation are used where the list has
 * them; the rest are Coverant's assumptions about the other station.
 */
class Predictor(private val terrain: Terrain) {
    /** Works out one path. [extraLossDb] allows for trees, buildings and local noise. */
    fun predict(lat: Double, lon: Double, me: Station, l: Listing, extraLossDb: Double): Prediction {
        val (d0, b0) = Geo.distanceBearing(lat, lon, l.area.lat, l.area.lon)
        val rough = Prediction(d0 / 1000, b0)
        if (l.txMhz !in 20.0..20_000.0) {
            return rough.copy(problem = "Longley-Rice doesn't cover ${Listing.bandLabel(l.band)}")
        }
        return try {
            path(lat, lon, me, l, extraLossDb, terrain.highest(l.area))
        } catch (e: NoTerrain) {
            rough.copy(problem = "No terrain on the phone for this path yet")
        }
    }

    /** The middle result over the square the repeater is in, in case it isn't on the highest ground. */
    fun typicalSpot(lat: Double, lon: Double, me: Station, l: Listing, extraLossDb: Double): Margins? = try {
        terrain.landSpots(l.area).mapNotNull { path(lat, lon, me, l, extraLossDb, it).margins }.sortedBy { it.both }.let { it.getOrNull(it.size / 2) }
    } catch (e: NoTerrain) {
        null
    }

    private fun path(lat: Double, lon: Double, me: Station, l: Listing, extraLossDb: Double, spot: Pair<Double, Double>): Prediction {
        val (dist, bearing) = Geo.distanceBearing(lat, lon, spot.first, spot.second)
        val p = Prediction(dist / 1000, bearing, spot = spot)
        // Coverant refuses paths under 50 m; if you can see the mast you can work it
        if (dist < 50) return p.copy(margins = Margins(60.0, if (l.rxMhz > 0) 60.0 else null), clearance = 1.0)
        val mid = Geo.destination(lat, lon, bearing, dist / 2).first
        val n = (dist / (Geo.metresPerPx(mid, Terrain.ZOOM) * 0.75)).toInt().coerceIn(50, 4000)
        val xi = dist / n
        val z = terrain.profile(lat, lon, bearing, xi, n)
        val hMe = max(me.heightM, 0.5)
        val hIt = max(l.antennaHeightM ?: ASSUMED_HEIGHT_M, 0.5)

        val down = Itm.loss(z, xi, hMe, hIt, l.txMhz, !l.horizontal)
        // the input is usually close to the output; a cross-band one needs its own sum
        val up = when {
            l.rxMhz !in 20.0..20_000.0 -> null
            abs(l.rxMhz - l.txMhz) < 0.05 * l.txMhz -> down
            else -> Itm.loss(z, xi, hMe, hIt, l.rxMhz, !l.horizontal)
        }

        val topMe = z[0] + hMe
        val topIt = z[n] + hIt
        val bulge = dist / (2 * K * Geo.EARTH_R)
        val elevMe = Math.toDegrees(atan((topIt - topMe) / dist - bulge))
        val elevIt = Math.toDegrees(atan((topMe - topIt) / dist - bulge))
        fun gain(f: Double) = if (f < 300) me.gainLow else me.gainHigh
        // everything between the two aerials' main lobes, apart from the path itself
        fun other(f: Double) = pattern(elevMe, beamwidth(gain(f))) + pattern(elevIt, beamwidth(THEIR_GAIN)) +
            extraLossDb + if (l.horizontal) CROSS_POLAR_DB else 0.0

        val need = requiredDbm(l)
        val erp = l.erpDbw ?: if (l.kind == Kind.GATEWAY) 7.0 else 14.0
        val hear = erp + 30 + DIPOLE_DBI - down.db - other(l.txMhz) + gain(l.txMhz) - me.lossDb - need
        val work = up?.let {
            10 * log10(max(me.powerW, 1e-3) * 1000) - me.lossDb + gain(l.rxMhz) - it.db - other(l.rxMhz) + THEIR_GAIN - THEIR_FEEDER_DB - need
        }

        var clearance = Double.POSITIVE_INFINITY
        var at = 0.0
        val lambda = 299.792458 / l.txMhz
        for (k in 1 until n) {
            val x = k * xi
            val ground = z[k] + x * (dist - x) / (2 * K * Geo.EARTH_R)
            val c = (topMe + (topIt - topMe) * x / dist - ground) / max(sqrt(lambda * x * (dist - x) / dist), 0.01)
            if (c < clearance) {
                clearance = c
                at = x
            }
        }
        return p.copy(margins = Margins(hear, work), lossDb = down.db, mode = down.mode, clearance = clearance, blockedAtKm = at / 1000)
    }

    companion object {
        private const val K = 4.0 / 3.0
        private const val DIPOLE_DBI = 2.15
        private const val NOISE_FIGURE_DB = 6.0
        // Coverant's guess at a station it knows nothing about
        private const val THEIR_GAIN = 4.5
        private const val THEIR_FEEDER_DB = 1.0
        /** the middle of the heights the list does give */
        const val ASSUMED_HEIGHT_M = 10.0
        /** everyone here is assumed to have a vertical aerial */
        private const val CROSS_POLAR_DB = 15.0

        /** Thermal noise in the bandwidth, plus the noise figure, plus the signal to noise ratio needed. */
        fun requiredDbm(l: Listing): Double {
            val (hz, snr) = when {
                l.kind == Kind.BEACON -> 500.0 to 6.0
                RadioMode.TV in l.modes -> l.bandwidthKhz * 1000 to 10.0
                RadioMode.FM in l.modes || l.modes.none { it.digitalVoice } -> 11000.0 to 12.0
                else -> 9000.0 to 10.0
            }
            return -174.0 + 10 * log10(hz) + NOISE_FIGURE_DB + snr
        }

        /** Vertical beamwidth of an omni aerial (degrees), through Coverant's presets. */
        fun beamwidth(gain: Double): Double {
            val g = doubleArrayOf(2.15, 4.5, 6.0, 8.0)
            val b = doubleArrayOf(78.0, 40.0, 30.0, 16.0)
            if (gain <= g[0]) return b[0]
            for (i in 1 until g.size) if (gain <= g[i]) return b[i - 1] + (b[i] - b[i - 1]) * (gain - g[i - 1]) / (g[i] - g[i - 1])
            return b.last()
        }

        /** Loss away from the main lobe (dB). */
        fun pattern(elevation: Double, beamwidth: Double) = min(12 * (elevation / beamwidth).pow(2), 20.0)
    }
}
