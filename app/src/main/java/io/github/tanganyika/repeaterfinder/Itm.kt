package io.github.tanganyika.repeaterfinder

import kotlin.math.*

/**
 * Longley-Rice Irregular Terrain Model (ITM) 1.2.2, point-to-point mode: a line by line port of
 * Coverant's itm.rs (itself a port of the NTIA/ITS reference), with Coverant's default ground
 * and climate: average ground, maritime temperate over land, medians for time and situation.
 * ItmTest compares it with results from the Rust code; keep the two the same.
 */
object Itm {
    enum class Mode(val label: String) {
        LINE_OF_SIGHT("line of sight"),
        DIFFRACTION("diffraction over the terrain"),
        TROPOSCATTER("troposcatter"),
    }

    class Loss(val db: Double, val mode: Mode)

    private const val THIRD = 1.0 / 3.0
    private const val EPS = 15.0
    private const val SGM = 0.005
    private const val ENS0 = 301.0

    // Rust's max and min ignore a NaN; Kotlin's return it
    private fun mx(a: Double, b: Double) = if (a.isNaN()) b else if (b.isNaN()) a else max(a, b)
    private fun mn(a: Double, b: Double) = if (a.isNaN()) b else if (b.isNaN()) a else min(a, b)

    private class Complex(val re: Double, val im: Double) {
        operator fun plus(o: Complex) = Complex(re + o.re, im + o.im)
        operator fun minus(o: Complex) = Complex(re - o.re, im - o.im)
        operator fun times(k: Double) = Complex(re * k, im * k)
        operator fun div(o: Complex): Complex {
            val n = o.sq()
            return Complex((re * o.re + im * o.im) / n, (im * o.re - re * o.im) / n)
        }
        fun sq() = re * re + im * im
        fun abs() = hypot(re, im)
        fun sqrt(): Complex {
            val r = abs()
            val a = sqrt((r + re) / 2)
            return Complex(a, if (im < 0) -sqrt((r - re) / 2) else sqrt((r - re) / 2))
        }
    }

    /** The standard normal deviate exceeded with probability [q]. */
    fun qerfi(q: Double): Double {
        val x = 0.5 - q
        val t = sqrt(-2.0 * ln(mx(0.5 - abs(x), 0.000001)))
        val v = t - ((0.010328 * t + 0.802853) * t + 2.515516698) / (((0.001308 * t + 0.189269) * t + 1.432788) * t + 1.0)
        return if (x < 0) -v else v
    }

    private fun dim(x: Double, y: Double) = if (x > y) x - y else 0.0

    private fun aknfe(v2: Double) = if (v2 < 5.76) 6.02 + 9.11 * sqrt(v2) - 1.27 * v2 else 12.953 + 4.343 * ln(v2)

    private fun fht(x: Double, pk: Double): Double {
        if (x < 200.0) {
            val w = -ln(pk)
            return if (pk < 1e-5 || x * w.pow(3) > 5495.0) {
                if (x > 1.0) 17.372 * ln(x) - 117.0 else -117.0
            } else {
                2.5e-5 * x * x / pk - 8.686 * w - 15.0
            }
        }
        val f = 0.05751 * x - 4.343 * ln(x)
        if (x >= 2000.0) return f
        val w = 0.0134 * x * exp(-0.005 * x)
        return (1.0 - w) * f + w * (17.372 * ln(x) - 117.0)
    }

    private val H0A = doubleArrayOf(25.0, 80.0, 177.0, 395.0, 705.0)
    private val H0B = doubleArrayOf(24.0, 45.0, 68.0, 80.0, 105.0)

    private fun h0f(r: Double, et: Double): Double {
        var it = et.toInt()
        var q = 0.0
        if (it <= 0) it = 1 else if (it >= 5) it = 5 else q = et - it
        val x = (1.0 / r).pow(2)
        val h = 4.343 * ln((H0A[it - 1] * x + H0B[it - 1]) * x + 1.0)
        return if (q == 0.0) h else (1.0 - q) * h + q * 4.343 * ln((H0A[it] * x + H0B[it]) * x + 1.0)
    }

    private fun ahd(td: Double) = when {
        td <= 10e3 -> 133.4 + 0.332e-3 * td - 4.343 * ln(td)
        td <= 70e3 -> 104.6 + 0.212e-3 * td - 1.086 * ln(td)
        else -> 71.8 + 0.157e-3 * td + 2.171 * ln(td)
    }

    private fun curv(c1: Double, c2: Double, x1: Double, x2: Double, x3: Double, de: Double) =
        (c1 + c2 / (1.0 + ((de - x2) / x3).pow(2))) * (de / x1).pow(2) / (1.0 + (de / x1).pow(2))

    /** Least squares line through z[0..last] between x1 and x2: its height at each end. */
    private fun zlsq1(z: DoubleArray, last: Int, xi: Double, x1: Double, x2: Double): Pair<Double, Double> {
        val xn = last.toDouble()
        var xa = dim(x1 / xi, 0.0).toInt().toDouble()
        var xb = xn - dim(xn, x2 / xi).toInt().toDouble()
        if (xb <= xa) {
            xa = dim(xa, 1.0)
            xb = xn - dim(xn, xb + 1.0)
        }
        var ja = xa.toInt()
        val jb = xb.toInt()
        val n = jb - ja
        xa = xb - xa
        var x = -0.5 * xa
        xb += x
        var a = 0.5 * (z[ja] + z[jb])
        var b = 0.5 * (z[ja] - z[jb]) * x
        for (i in 2..n) {
            ja++
            x += 1.0
            a += z[ja]
            b += z[ja] * x
        }
        a /= xa
        b = b * 12.0 / ((xa * xa + 2.0) * xa)
        return a - b * xb to a + b * (xn - xb)
    }

    /** Interdecile range of the terrain heights between x1 and x2 (delta h). */
    private fun dlthx(z: DoubleArray, last: Int, xi: Double, x1: Double, x2: Double): Double {
        var xa = x1 / xi
        var xb = x2 / xi
        if (xb - xa < 2.0) return 0.0
        val ka = (0.1 * (xb - xa + 8.0)).toInt().coerceIn(4, 25)
        val n = 10 * ka - 5
        val kb = n - ka + 1
        val sn = (n - 1).toDouble()
        val s = DoubleArray(n)
        xb = (xb - xa) / sn
        var k = (xa + 1.0).toInt()
        xa -= k
        for (j in 0 until n) {
            while (xa > 0.0 && k < last) {
                xa -= 1.0
                k++
            }
            s[j] = z[k] + (z[k] - z[k - 1]) * xa
            xa += xb
        }
        val (z0, z1) = zlsq1(s, n - 1, 1.0, 0.0, sn)
        var line = z0
        val slope = (z1 - z0) / sn
        for (j in 0 until n) {
            s[j] -= line
            line += slope
        }
        s.sortDescending()
        return (s[ka - 1] - s[kb - 1]) / (1.0 - 0.8 * exp(-(x2 - x1) / 50.0e3))
    }

    private fun alos(d: Double, dh: Double, he0: Double, he1: Double, zgnd: Complex, wn: Double, emd: Double, aed: Double, wls: Double): Double {
        val q0 = (1.0 - 0.8 * exp(-d / 50e3)) * dh
        val s = 0.78 * q0 * exp(-(q0 / 16.0).pow(0.25))
        val h = he0 + he1
        val sps = h / sqrt(d * d + h * h)
        val spsc = Complex(sps, 0.0)
        var r = (spsc - zgnd) / (spsc + zgnd) * exp(-mn(wn * s * sps, 10.0))
        val m = r.sq()
        if (m < 0.25 || m < sps) r *= sqrt(sps / m)
        val a = emd * d + aed
        var q = wn * he0 * he1 * 2.0 / d
        if (q > 1.57) q = 3.14 - 2.4649 / q
        val c = Complex(cos(q), -sin(q)) + r
        return (-4.343 * ln(c.sq()) - a) * wls + a
    }

    /** Basic transmission loss over the ground heights [z], [xi] m apart, between antennas [hg0] and [hg1] m above each end. */
    fun loss(z: DoubleArray, xi: Double, hg0: Double, hg1: Double, fmhz: Double, vertical: Boolean): Loss {
        val last = z.size - 1
        val dist = last * xi
        val wn = fmhz / 47.7

        // qlrps
        val ja = (3.0 + 0.1 * last).toInt()
        val jb = last - ja + 6
        var zsys = 0.0
        var cnt = 0
        for (i in ja - 1 until jb) {
            zsys += z[(i - 2).coerceIn(0, last)]
            cnt++
        }
        zsys /= max(cnt, 1)
        val ens = if (zsys != 0.0) ENS0 * exp(-zsys / 9460.0) else ENS0
        val gme = 157e-9 * (1.0 - 0.04665 * exp(ens / 179.3))
        val zq = Complex(EPS, 376.62 * SGM / wn)
        var zgnd = (zq - Complex(1.0, 0.0)).sqrt()
        if (vertical) zgnd /= zq

        // hzns
        val za = z[0] + hg0
        val zb = z[last] + hg1
        val qc = 0.5 * gme
        var the1 = (zb - za) / dist
        var the0 = the1 - qc * dist
        the1 = -the1 - qc * dist
        var dl0 = dist
        var dl1 = dist
        var clear = true
        var sa = 0.0
        var sb = dist
        for (i in 1 until last) {
            sa += xi
            sb -= xi
            val q = z[i] - (qc * sa + the0) * sa - za
            if (q > 0.0) {
                the0 += q / sa
                dl0 = sa
                clear = false
            }
            if (!clear) {
                val p = z[i] - (qc * sb + the1) * sb - zb
                if (p > 0.0) {
                    the1 += p / sb
                    dl1 = sb
                }
            }
        }

        // qlrpfl
        val xl0 = mn(15.0 * hg0, 0.1 * dl0)
        val xl1 = dist - mn(15.0 * hg1, 0.1 * dl1)
        val dh = dlthx(z, last, xi, xl0, xl1)
        var he0: Double
        var he1: Double
        if (dl0 + dl1 > 1.5 * dist) {
            val (a, b) = zlsq1(z, last, xi, xl0, xl1)
            he0 = hg0 + dim(z[0], a)
            he1 = hg1 + dim(z[last], b)
            fun horizon(h: Double) = sqrt(2.0 * h / gme) * exp(-0.07 * sqrt(dh / mx(h, 5.0)))
            dl0 = horizon(he0)
            dl1 = horizon(he1)
            val q = dl0 + dl1
            if (q <= dist) {
                val k = (dist / q).pow(2)
                he0 *= k
                he1 *= k
                dl0 = horizon(he0)
                dl1 = horizon(he1)
            }
            val q0 = sqrt(2.0 * he0 / gme)
            the0 = (0.65 * dh * (q0 / dl0 - 1.0) - 2.0 * he0) / q0
            val q1 = sqrt(2.0 * he1 / gme)
            the1 = (0.65 * dh * (q1 / dl1 - 1.0) - 2.0 * he1) / q1
        } else {
            he0 = hg0 + dim(z[0], zlsq1(z, last, xi, xl0, 0.9 * dl0).first)
            he1 = hg1 + dim(z[last], zlsq1(z, last, xi, dist - 0.9 * dl1, xl1).second)
        }

        // lrprop
        val dlsa = sqrt(2.0 * he0 / gme) + sqrt(2.0 * he1 / gme)
        val dla = dl0 + dl1
        val tha = mx(the0 + the1, -dla * gme)

        // adiff
        val wd1 = sqrt(1.0 + (he0 * he1 - hg0 * hg1) / (hg0 * hg1 + 10.0))
        val xd1 = dla + tha / gme
        val rough = (1.0 - 0.8 * exp(-dlsa / 50e3)) * dh
        val afo = mn(2.171 * ln(1.0 + 4.77e-4 * hg0 * hg1 * wn * rough * 0.78 * exp(-(rough / 16.0).pow(0.25))), 15.0)
        val qk = 1.0 / zgnd.abs()
        var aht = 20.0
        var xht = 0.0
        for (j in 0..1) {
            val dl = if (j == 0) dl0 else dl1
            val a = 0.5 * dl * dl / (if (j == 0) he0 else he1)
            val wa = (a * wn).pow(THIRD)
            val pk = qk / wa
            val q = (1.607 - pk) * 151.0 * wa * dl / a
            xht += q
            aht += fht(q, pk)
        }
        fun adiff(d: Double): Double {
            val th = tha + d * gme
            val ds = d - dla
            val q = 0.0795775 * wn * ds * th * th
            val ad = aknfe(q * dl0 / (ds + dl0)) + aknfe(q * dl1 / (ds + dl1))
            val wa = (ds / th * wn).pow(THIRD)
            val x = (1.607 - qk / wa) * 151.0 * wa * th + xht
            val ar = 0.05751 * x - 4.343 * ln(x) - aht
            val w = (wd1 + xd1 / d) * mn((1.0 - 0.8 * exp(-d / 50e3)) * dh * wn, 6283.2)
            val wd = 25.1 / (25.1 + sqrt(w))
            return ar * wd + (1.0 - wd) * ad + afo
        }
        val xae = (wn * gme * gme).pow(-THIRD)
        val d3 = mx(dlsa, 1.3787 * xae + dla)
        val d4 = d3 + 2.7574 * xae
        val a3 = adiff(d3)
        val emd = (adiff(d4) - a3) / (d4 - d3)
        val aed = a3 - emd * d3

        var aref: Double
        val mode: Mode
        if (dist < dlsa) {
            val wls = 0.021 / (0.021 + wn * dh / mx(dlsa, 10e3))
            val d2 = dlsa
            val a2 = aed + d2 * emd
            var d0 = 1.908 * wn * he0 * he1
            val d1: Double
            if (aed >= 0.0) {
                d0 = mn(d0, 0.5 * dla)
                d1 = d0 + 0.25 * (dla - d0)
            } else {
                d1 = mx(-aed / emd, 0.25 * dla)
            }
            val a1 = alos(d1, dh, he0, he1, zgnd, wn, emd, aed, wls)
            var wq = false
            var ak1 = 0.0
            var ak2 = 0.0
            if (d0 < d1) {
                val a0 = alos(d0, dh, he0, he1, zgnd, wn, emd, aed, wls)
                val q = ln(d2 / d0)
                ak2 = mx(((d2 - d0) * (a1 - a0) - (d1 - d0) * (a2 - a0)) / ((d2 - d0) * ln(d1 / d0) - (d1 - d0) * q), 0.0)
                wq = aed >= 0.0 || ak2 > 0.0
                if (wq) {
                    ak1 = (a2 - a0 - ak2 * q) / (d2 - d0)
                    if (ak1 < 0.0) {
                        ak1 = 0.0
                        ak2 = dim(a2, a0) / q
                        if (ak2 == 0.0) ak1 = emd
                    }
                }
            }
            if (!wq) {
                ak1 = dim(a2, a1) / (d2 - d1)
                ak2 = 0.0
                if (ak1 == 0.0) ak1 = emd
            }
            aref = a2 - ak1 * d2 - ak2 * ln(d2) + ak1 * dist + ak2 * ln(dist)
            mode = Mode.LINE_OF_SIGHT
        } else {
            val ad = abs(dl0 - dl1)
            val rr = if (dl0 < dl1) he0 / he1 else he1 / he0
            val etq = (5.67e-6 * ens - 2.32e-3) * ens + 0.031
            var h0s = -15.0
            fun ascat(d: Double): Double {
                if (h0s <= 15.0) {
                    val th = the0 + the1 + d * gme
                    val r1 = 2.0 * wn * th * he0
                    val r2 = 2.0 * wn * th * he1
                    if (r1 < 0.2 && r2 < 0.2) return 1001.0
                    val s0 = (d - ad) / (d + ad)
                    val ss = mx(s0, 0.1)
                    val q = mn(mx(rr / s0, 0.1), 10.0)
                    val z0 = (d - ad) * (d + ad) * th * 0.25 / d
                    val et = (etq * exp(-mn(z0 / 8.0e3, 1.7).pow(6.0)) + 1.0) * z0 / 1.7556e3
                    val ett = mx(et, 1.0)
                    var h = (h0f(r1, ett) + h0f(r2, ett)) * 0.5
                    h += mn(h, (1.38 - ln(ett)) * ln(ss) * ln(q) * 0.49)
                    h = dim(h, 0.0)
                    if (et < 1.0) {
                        h = et * h + (1.0 - et) * 4.343 *
                            ln(((1.0 + 1.4142 / r1) * (1.0 + 1.4142 / r2)).pow(2) * (r1 + r2) / (r1 + r2 + 2.8284))
                    }
                    if (h > 15.0 && h0s >= 0.0) h = h0s
                    h0s = h
                }
                val th = tha + d * gme
                return ahd(th * d) + 4.343 * ln(47.7 * wn * th.pow(4)) - 0.1 * (ens - 301.0) * exp(-th * d / 40e3) + h0s
            }
            val d5 = dla + 200e3
            val a6 = ascat(d5 + 200e3)
            val a5 = ascat(d5)
            val ems: Double
            val aes: Double
            val dx: Double
            if (a5 < 1000.0) {
                ems = (a6 - a5) / 200e3
                dx = mx(dlsa, mx(dla + 0.3 * xae * ln(47.7 * wn), (a5 - aed - ems * d5) / (emd - ems)))
                aes = (emd - ems) * dx + aed
            } else {
                ems = emd
                aes = aed
                dx = 10.0e6
            }
            if (dist > dx) {
                aref = aes + ems * dist
                mode = Mode.TROPOSCATTER
            } else {
                aref = aed + emd * dist
                mode = Mode.DIFFRACTION
            }
        }
        aref = mx(aref, 0.0)

        // avar, for the maritime temperate climate over land and mdvar 12
        // (in which the spread over places plays no part for a single path)
        val zt = qerfi(0.5)
        val zc = qerfi(0.5)
        val dexa = sqrt(18e6 * he0) + sqrt(18e6 * he1) + (575.7e12 / wn).pow(THIRD)
        val de = if (dist < dexa) 130e3 * dist / dexa else 130e3 + dist - dexa
        val vmd = curv(-0.39, 2.86, 141.7e3, 315.9e3, 167.4e3, de)
        val sgtm = curv(6.86, 10.38, 187.8e3, 169.6e3, 108.9e3, de)
        val sgtp = curv(8.58, 13.97, 216.0e3, 152.0e3, 122.7e3, de)
        val sgtd = sgtp * 1.518
        val tgtd = (sgtp - sgtd) * 1.282
        val vs0 = (5.0 + 3.0 * exp(-de / 100e3)).pow(2)
        val sgt = if (zt < 0.0) sgtm else if (zt <= 1.282) sgtp else sgtd + tgtd / zt
        val vs = vs0 + (sgt * zt).pow(2) / (7.8 + zc * zc)
        var avar = aref - vmd - sgt * zt - sqrt(vs) * zc
        if (avar < 0.0) avar = avar * (29.0 - avar) / (29.0 - 10.0 * avar)
        return Loss(avar + freeSpace(fmhz, dist), mode)
    }

    fun freeSpace(fmhz: Double, distM: Double) = 32.45 + 20.0 * log10(fmhz) + 20.0 * log10(mx(distM, 1.0) / 1000.0)
}
