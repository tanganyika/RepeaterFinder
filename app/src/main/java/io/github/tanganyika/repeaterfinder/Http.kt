package io.github.tanganyika.repeaterfinder

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

object Http {
    private const val LIMIT = 16 shl 20

    /** Downloads a file, trying twice in case the connection is lost. */
    fun get(url: String): ByteArray = try {
        once(url)
    } catch (e: Refused) {
        throw e
    } catch (e: IOException) {
        once(url)
    }

    class Refused(code: Int) : IOException("the server answered $code")

    private fun once(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 8000
            c.readTimeout = 20000
            c.setRequestProperty("User-Agent", "RepeaterFinder/${BuildConfig.VERSION_NAME} (Android; amateur radio)")
            if (c.responseCode != 200) throw Refused(c.responseCode)
            val out = ByteArrayOutputStream()
            c.inputStream.use { input ->
                val buf = ByteArray(16384)
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                    if (out.size() > LIMIT) throw IOException("the file is too big")
                }
            }
            return out.toByteArray()
        } finally {
            c.disconnect()
        }
    }
}
