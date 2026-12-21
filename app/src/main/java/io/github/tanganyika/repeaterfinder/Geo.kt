package io.github.tanganyika.repeaterfinder

import java.util.Locale
import kotlin.math.*

/** Coordinates and great circles, ported from Coverant's coords.rs and terrain.rs. */
object Geo {
    const val EARTH_R = 6371008.8
    const val TILE = 256.0

    // ---------------------------------------------------------------- web mercator

    fun lonToPx(lon: Double, zoom: Int): Double = (lon + 180.0) / 360.0 * TILE * (1 shl zoom)

    fun latToPx(lat: Double, zoom: Int): Double {
        val s = sin(Math.toRadians(lat.coerceIn(-85.0511, 85.0511)))
        return (0.5 - ln((1.0 + s) / (1.0 - s)) / (4.0 * PI)) * TILE * (1 shl zoom)
    }

    fun metresPerPx(lat: Double, zoom: Int): Double =
        2.0 * PI * EARTH_R * cos(Math.toRadians(lat)) / (TILE * (1 shl zoom))

    // ---------------------------------------------------------------- great circle

    /** Latitude and longitude [distM] metres away on a bearing. */
    fun destination(lat: Double, lon: Double, bearing: Double, distM: Double): Pair<Double, Double> {
        val p1 = Math.toRadians(lat)
        val b = Math.toRadians(bearing)
        val d = distM / EARTH_R
        val sp2 = sin(p1) * cos(d) + cos(p1) * sin(d) * cos(b)
        val p2 = asin(sp2)
        val l2 = Math.toRadians(lon) + atan2(sin(b) * sin(d) * cos(p1), cos(d) - sin(p1) * sin(p2))
        return Math.toDegrees(p2) to (Math.toDegrees(l2) + 540.0).mod(360.0) - 180.0
    }

    /** Great-circle distance (m) and initial bearing (degrees true). */
    fun distanceBearing(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Pair<Double, Double> {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin((p2 - p1) / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        val d = 2.0 * EARTH_R * asin(sqrt(min(a, 1.0)))
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return d to (Math.toDegrees(atan2(y, x)) + 360.0).mod(360.0)
    }

    private val POINTS = listOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")
    fun compass(bearing: Double): String = POINTS[(bearing / 45.0).roundToInt().mod(8)]

    // ---------------------------------------------------------------- maidenhead

    private val LON_DIV = doubleArrayOf(20.0, 2.0, 1 / 12.0, 1 / 120.0, 1 / 2880.0)
    private val LAT_DIV = doubleArrayOf(10.0, 1.0, 1 / 24.0, 1 / 240.0, 1 / 5760.0)
    private val LOCATOR = Regex("[A-R]{2}([0-9]{2}([A-X]{2}([0-9]{2}([A-X]{2})?)?)?)?")

    /** The square a locator names, or null if it isn't one. */
    fun fromLocator(text: String): Area? {
        val s = text.trim().uppercase(Locale.ROOT)
        if (!LOCATOR.matches(s)) return null
        var lon = -180.0
        var lat = -90.0
        val pairs = s.length / 2
        for (i in 0 until pairs) {
            val base = if (i % 2 == 0) 'A' else '0'
            lon += (s[2 * i] - base) * LON_DIV[i]
            lat += (s[2 * i + 1] - base) * LAT_DIV[i]
        }
        val dlat = LAT_DIV[pairs - 1]
        val dlon = LON_DIV[pairs - 1]
        return Area(lat + dlat / 2, lon + dlon / 2, dlat, dlon)
    }

    fun toLocator(lat: Double, lon: Double): String {
        var x = lon + 180.0
        var y = lat + 90.0
        val out = StringBuilder()
        for (i in 0 until 3) {
            val base = if (i % 2 == 0) 'A' else '0'
            val a = (x / LON_DIV[i]).toInt()
            val b = (y / LAT_DIV[i]).toInt()
            x -= a * LON_DIV[i]
            y -= b * LAT_DIV[i]
            out.append(base + a).append(base + b)
        }
        return out.substring(0, 4) + out.substring(4).lowercase(Locale.ROOT)
    }

    // ---------------------------------------------------------------- OS grid

    /** A national grid: its ellipsoid, projection and shift to WGS84 (metres, seconds of arc, parts per million). */
    private class Grid(
        val a: Double, val b: Double, val f0: Double, lat0: Double, lon0: Double, val e0: Double, val n0: Double,
        val tx: Double, val ty: Double, val tz: Double, val rx: Double, val ry: Double, val rz: Double, val ppm: Double,
    ) {
        val lat0 = Math.toRadians(lat0)
        val lon0 = Math.toRadians(lon0)
    }

    private val BRITISH = Grid(
        6377563.396, 6356256.909, 0.9996012717, 49.0, -2.0, 400000.0, -100000.0,
        446.448, -125.157, 542.060, 0.1502, 0.2470, 0.8421, -20.4894,
    )
    private val IRISH = Grid(
        6377340.189, 6356034.447, 1.000035, 53.5, -8.0, 200000.0, 250000.0,
        482.530, -130.596, 564.557, -1.042, -0.214, -0.631, 8.15,
    )
    private const val WGS_A = 6378137.0
    private const val WGS_B = 6356752.314245
    private const val GRID = "ABCDEFGHJKLMNOPQRSTUVWXYZ" // no I
    private val GRIDREF = Regex("([A-Z])([A-HJ-Z])\\s?(\\d+)\\s?(\\d*)")

    private fun Grid.meridionalArc(phi: Double): Double {
        val n = (a - b) / (a + b)
        val n2 = n * n
        val n3 = n2 * n
        val dp = phi - lat0
        val sp = phi + lat0
        val ma = (1.0 + n + 1.25 * n2 + 1.25 * n3) * dp
        val mb = (3.0 * n + 3.0 * n2 + 2.625 * n3) * sin(dp) * cos(sp)
        val mc = (1.875 * n2 + 1.875 * n3) * sin(2 * dp) * cos(2 * sp)
        val md = 35.0 / 24.0 * n3 * sin(3 * dp) * cos(3 * sp)
        return b * f0 * (ma - mb + mc - md)
    }

    /** Easting and northing (m) to WGS84 latitude and longitude. */
    private fun Grid.toLatLon(e: Double, n: Double): Pair<Double, Double> {
        val e2 = 1.0 - (b * b) / (a * a)
        var phi = lat0
        var m = 0.0
        for (i in 0 until 100) {
            phi += (n - n0 - m) / (a * f0)
            m = meridionalArc(phi)
            if (abs(n - n0 - m) < 0.00001) break
        }
        val sp = sin(phi)
        val tp = tan(phi)
        val nu = a * f0 / sqrt(1.0 - e2 * sp * sp)
        val rho = a * f0 * (1.0 - e2) / (1.0 - e2 * sp * sp).pow(1.5)
        val eta2 = nu / rho - 1.0
        val sec = 1.0 / cos(phi)
        val vii = tp / (2.0 * rho * nu)
        val viii = tp / (24.0 * rho * nu.pow(3)) * (5.0 + 3.0 * tp * tp + eta2 - 9.0 * tp * tp * eta2)
        val ix = tp / (720.0 * rho * nu.pow(5)) * (61.0 + 90.0 * tp * tp + 45.0 * tp.pow(4))
        val x = sec / nu
        val xi = sec / (6.0 * nu.pow(3)) * (nu / rho + 2.0 * tp * tp)
        val xii = sec / (120.0 * nu.pow(5)) * (5.0 + 28.0 * tp * tp + 24.0 * tp.pow(4))
        val xiia = sec / (5040.0 * nu.pow(7)) * (61.0 + 662.0 * tp * tp + 1320.0 * tp.pow(4) + 720.0 * tp.pow(6))
        val de = e - e0
        val lat = phi - vii * de.pow(2) + viii * de.pow(4) - ix * de.pow(6)
        val lon = lon0 + x * de - xi * de.pow(3) + xii * de.pow(5) - xiia * de.pow(7)
        return toWgs(lat, lon)
    }

    /** The grid's own latitude and longitude (radians) to WGS84 (degrees). */
    private fun Grid.toWgs(lat: Double, lon: Double): Pair<Double, Double> {
        val ea = 1.0 - (b * b) / (a * a)
        val nu = a / sqrt(1.0 - ea * sin(lat).pow(2))
        val x = nu * cos(lat) * cos(lon)
        val y = nu * cos(lat) * sin(lon)
        val z = (1.0 - ea) * nu * sin(lat)
        val s = 1.0 + ppm * 1e-6
        val ax = Math.toRadians(rx / 3600)
        val ay = Math.toRadians(ry / 3600)
        val az = Math.toRadians(rz / 3600)
        val x2 = tx + s * x - az * y + ay * z
        val y2 = ty + az * x + s * y - ax * z
        val z2 = tz - ay * x + ax * y + s * z
        val ew = 1.0 - (WGS_B * WGS_B) / (WGS_A * WGS_A)
        val p = hypot(x2, y2)
        var la = atan2(z2, p * (1.0 - ew))
        repeat(10) {
            val v = WGS_A / sqrt(1.0 - ew * sin(la).pow(2))
            la = atan2(z2 + ew * v * sin(la), p)
        }
        return Math.toDegrees(la) to Math.toDegrees(atan2(y2, x2))
    }

    /**
     * The square an OS grid reference such as "SU 20 76" names, or null if it isn't one.
     * Irish Grid squares have an I in front, as the ETCC writes them: "IJ 40 76".
     */
    fun fromGridRef(text: String): Area? {
        val m = GRIDREF.matchEntire(text.trim().uppercase(Locale.ROOT).replace(Regex("\\s+"), " ")) ?: return null
        val l1 = GRID.indexOf(m.groupValues[1])
        val l2 = GRID.indexOf(m.groupValues[2])
        val digits = m.groupValues[3] + m.groupValues[4]
        if (digits.length % 2 == 1 || digits.length !in 2..10) return null
        if (m.groupValues[4].isNotEmpty() && m.groupValues[3].length != m.groupValues[4].length) return null
        val half = digits.length / 2
        val size = 10.0.pow(5 - half)
        val irish = m.groupValues[1] == "I"
        val e = (if (irish) l2 % 5 else (l1 - 2).mod(5) * 5 + l2 % 5) * 100000.0 + digits.take(half).toInt() * size + size / 2
        val n = (if (irish) 4 - l2 / 5 else 19 - l1 / 5 * 5 - l2 / 5) * 100000.0 + digits.drop(half).toInt() * size + size / 2
        // what is off the British grid is a typing mistake or another country
        if (e !in 0.0..700000.0 || n !in 0.0..1300000.0) return null
        val (lat, lon) = (if (irish) IRISH else BRITISH).toLatLon(e, n)
        return Area.metres(lat, lon, size)
    }

    private val LATLON = Regex("(-?\\d+(?:\\.\\d+)?)\\s*[, ]\\s*(-?\\d+(?:\\.\\d+)?)")

    /** A place typed as a locator, an OS grid reference or "lat, lon". */
    fun parsePlace(text: String): Area? {
        LATLON.matchEntire(text.trim())?.let {
            val lat = it.groupValues[1].toDouble()
            val lon = it.groupValues[2].toDouble()
            return if (abs(lat) <= 85 && abs(lon) <= 180) Area(lat, lon, 0.0, 0.0) else null
        }
        // "IO91" is a locator too big to use, not a corner of the Irish Grid
        val square = fromLocator(text) ?: return fromGridRef(text)
        return square.takeIf { text.trim().length >= 6 }
    }
}

/** A box somebody or something is in: its centre and full size in degrees. */
data class Area(val lat: Double, val lon: Double, val dlat: Double, val dlon: Double) {
    companion object {
        fun metres(lat: Double, lon: Double, size: Double): Area {
            val d = Math.toDegrees(size / Geo.EARTH_R)
            return Area(lat, lon, d, d / cos(Math.toRadians(lat)))
        }
    }
}
