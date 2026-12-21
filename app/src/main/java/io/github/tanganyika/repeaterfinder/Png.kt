package io.github.tanganyika.repeaterfinder

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.IOException
import java.util.zip.DataFormatException
import java.util.zip.Inflater
import kotlin.math.abs

/**
 * Just enough PNG for elevation tiles: 8-bit RGB or RGBA, not interlaced. Android's own
 * decoder may colour-manage the pixels, which would change the heights hidden in them.
 */
object Png {
    /** Calls [pixel] with the index and the red, green and blue of every pixel of a [size]-square image. */
    inline fun read(bytes: ByteArray, size: Int, pixel: (Int, Int, Int, Int) -> Unit) {
        val (raw, bpp) = unpack(bytes, size)
        val stride = size * bpp
        for (y in 0 until size) for (x in 0 until size) {
            val i = y * stride + x * bpp
            pixel(y * size + x, raw[i].toInt() and 255, raw[i + 1].toInt() and 255, raw[i + 2].toInt() and 255)
        }
    }

    /** The unfiltered pixels and the bytes in each. */
    fun unpack(bytes: ByteArray, size: Int): Pair<ByteArray, Int> {
        val input = DataInputStream(bytes.inputStream())
        if (input.readLong() != -0x76afb1b8f2f5e5f6L) throw IOException("not a PNG")
        var bpp = 0
        val data = ByteArrayOutputStream(bytes.size)
        while (true) {
            val len = input.readInt()
            val type = input.readInt()
            if (len < 0 || len > bytes.size) throw IOException("damaged PNG")
            val body = ByteArray(len).also { input.readFully(it) }
            input.readInt() // checksum
            when (type) {
                0x49484452 -> { // IHDR
                    val h = DataInputStream(body.inputStream())
                    if (h.readInt() != size || h.readInt() != size) throw IOException("unexpected image size")
                    val depth = h.readByte().toInt()
                    bpp = when (h.readByte().toInt()) { 2 -> 3; 6 -> 4; else -> 0 }
                    if (depth != 8 || bpp == 0 || body[12].toInt() != 0) throw IOException("unexpected kind of PNG")
                }
                0x49444154 -> data.write(body) // IDAT
                0x49454e44 -> break // IEND
            }
        }
        if (bpp == 0) throw IOException("damaged PNG")
        val stride = size * bpp
        val packed = ByteArray((stride + 1) * size)
        val inflater = Inflater()
        try {
            inflater.setInput(data.toByteArray())
            var n = 0
            while (n < packed.size) {
                val k = inflater.inflate(packed, n, packed.size - n)
                if (k == 0) throw IOException("damaged PNG")
                n += k
            }
        } catch (e: DataFormatException) {
            throw IOException("damaged PNG", e)
        } finally {
            inflater.end()
        }
        val out = ByteArray(stride * size)
        for (y in 0 until size) {
            val filter = packed[y * (stride + 1)].toInt()
            for (x in 0 until stride) {
                val i = y * stride + x
                val left = if (x >= bpp) out[i - bpp].toInt() and 255 else 0
                val up = if (y > 0) out[i - stride].toInt() and 255 else 0
                val corner = if (x >= bpp && y > 0) out[i - stride - bpp].toInt() and 255 else 0
                val guess = when (filter) {
                    0 -> 0
                    1 -> left
                    2 -> up
                    3 -> (left + up) / 2
                    4 -> {
                        val p = left + up - corner
                        val a = abs(p - left)
                        val b = abs(p - up)
                        val c = abs(p - corner)
                        if (a <= b && a <= c) left else if (b <= c) up else corner
                    }
                    else -> throw IOException("damaged PNG")
                }
                out[i] = (packed[y * (stride + 1) + 1 + x] + guess).toByte()
            }
        }
        return out to bpp
    }
}
