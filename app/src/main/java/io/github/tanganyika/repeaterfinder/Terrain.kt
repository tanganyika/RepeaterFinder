package io.github.tanganyika.repeaterfinder

import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.cos
import kotlin.math.floor

/** A tile isn't on the phone and can't be downloaded now. */
class NoTerrain(cause: Throwable?) : IOException("The terrain for this path isn't on the phone", cause)

/**
 * Ground heights from the AWS Terrain Tiles ("Terrarium" PNGs), the data Coverant uses.
 * Each tile is downloaded once and kept in [dir].
 */
class Terrain(private val dir: File, private val download: (String) -> ByteArray) {
    /** Heights in sixteenths of a metre (sea and below-sea land are 0). */
    private class Tile(val h: ShortArray)

    private val memory = object : LinkedHashMap<Long, Tile>(256, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Tile>) = size > MAX_IN_MEMORY
    }
    private val locks = ConcurrentHashMap<Long, Any>()

    /** Set after a download fails, so that one lost connection isn't waited for hundreds of times. */
    @Volatile var offline = false

    private fun key(x: Int, y: Int) = x.toLong() shl 32 or y.toLong()
    private fun file(x: Int, y: Int) = File(dir, "$ZOOM/$x/$y.png")

    fun has(x: Int, y: Int) = file(x, y).exists()

    /** Make sure a tile is on the phone, without reading it. */
    fun store(x: Int, y: Int): ByteArray? {
        val f = file(x, y)
        if (f.exists()) return null
        if (offline) throw NoTerrain(null)
        val bytes = try {
            download("$URL/$ZOOM/$x/$y.png")
        } catch (e: IOException) {
            offline = true
            throw NoTerrain(e)
        }
        Png.unpack(bytes, 256) // a login page from a Wi-Fi hotspot must not be kept as terrain
        f.parentFile?.mkdirs()
        val part = File(f.path + ".part")
        part.writeBytes(bytes)
        if (!part.renameTo(f)) throw IOException("Can't save terrain")
        return bytes
    }

    private fun tile(x: Int, y: Int): Tile {
        val k = key(x, y)
        synchronized(memory) { memory[k] }?.let { return it }
        // one thread fetches a tile; others that want it wait for that one
        synchronized(locks.getOrPut(k) { Any() }) {
            synchronized(memory) { memory[k] }?.let { return it }
            val bytes = store(x, y) ?: file(x, y).readBytes()
            val h = ShortArray(256 * 256)
            try {
                Png.read(bytes, 256) { i, r, g, b ->
                    h[i] = ((r * 256 + g - 32768) * 16 + b / 16).coerceIn(0, 32767).toShort()
                }
            } catch (e: IOException) {
                file(x, y).delete()
                throw e
            }
            return Tile(h).also { synchronized(memory) { memory[k] = it } }
        }
    }

    /** Remembers the last tile, as neighbouring points are nearly always on the same one. */
    private inner class Reader {
        private var k = -1L
        private var t: Tile? = null
        fun at(c: Int, r: Int): Double {
            val want = key(c shr 8, r shr 8)
            if (want != k) {
                t = tile(c shr 8, r shr 8)
                k = want
            }
            return t!!.h[(r and 255) * 256 + (c and 255)] / 16.0
        }
        fun sample(lat: Double, lon: Double): Double {
            val x = Geo.lonToPx(lon, ZOOM) - 0.5
            val y = Geo.latToPx(lat, ZOOM) - 0.5
            val c = floor(x).toInt()
            val r = floor(y).toInt()
            val fx = x - c
            val fy = y - r
            val top = at(c, r) * (1 - fx) + at(c + 1, r) * fx
            val bottom = at(c, r + 1) * (1 - fx) + at(c + 1, r + 1) * fx
            return top * (1 - fy) + bottom * fy
        }
    }

    /** Heights every [step] metres along a bearing, from the start out to [n] steps. */
    fun profile(lat: Double, lon: Double, bearing: Double, step: Double, n: Int): DoubleArray {
        val r = Reader()
        return DoubleArray(n + 1) {
            val (la, lo) = Geo.destination(lat, lon, bearing, it * step)
            r.sample(la, lo)
        }
    }

    /** The highest ground in an area. */
    fun highest(a: Area): Pair<Double, Double> {
        val r = Reader()
        val metres = Math.toRadians(a.dlat) * Geo.EARTH_R
        val n = (metres / 50).toInt().coerceIn(0, 80)
        if (n == 0) return a.lat to a.lon
        var best = a.lat to a.lon
        var top = -1.0
        for (i in 0..n) for (j in 0..n) {
            val la = a.lat + a.dlat * (i.toDouble() / n - 0.5)
            val lo = a.lon + a.dlon * (j.toDouble() / n - 0.5)
            val h = r.sample(la, lo)
            if (h > top) {
                top = h
                best = la to lo
            }
        }
        return best
    }

    /** Heights at a grid of 5 × 5 spots over an area, leaving out the sea. */
    fun landSpots(a: Area): List<Pair<Double, Double>> {
        val r = Reader()
        return (0 until 25).map {
            a.lat + a.dlat * ((it / 5 + 0.5) / 5 - 0.5) to a.lon + a.dlon * ((it % 5 + 0.5) / 5 - 0.5)
        }.filter { r.sample(it.first, it.second) > 0.5 }
    }

    companion object {
        const val ZOOM = 11
        const val URL = "https://s3.amazonaws.com/elevation-tiles-prod/terrarium"
        private const val MAX_IN_MEMORY = 400 // 128 KB each

        /** The tiles covering a circle around a point. */
        fun tilesAround(lat: Double, lon: Double, radiusM: Double): List<Pair<Int, Int>> {
            val dlat = Math.toDegrees(radiusM / Geo.EARTH_R) * 1.02 + 0.002
            val dlon = dlat / cos(Math.toRadians(lat)).coerceAtLeast(0.01)
            fun t(px: Double) = floor(px / 256).toInt()
            return (t(Geo.latToPx(lat + dlat, ZOOM))..t(Geo.latToPx(lat - dlat, ZOOM))).flatMap { y ->
                (t(Geo.lonToPx(lon - dlon, ZOOM))..t(Geo.lonToPx(lon + dlon, ZOOM))).map { x -> x to y }
            }
        }
    }
}
