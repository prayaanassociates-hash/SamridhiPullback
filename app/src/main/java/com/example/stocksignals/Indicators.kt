package com.example.stocksignals

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.sqrt

fun sma(a: DoubleArray, n: Int) = DoubleArray(a.size) { i ->
    if (i < n - 1) Double.NaN else { var s = 0.0; for (j in i - n + 1..i) s += a[j]; s / n }
}

fun ema(a: DoubleArray, n: Int): DoubleArray {
    val k = 2.0 / (n + 1); val o = DoubleArray(a.size); var e = a[0]
    for (i in a.indices) { e = if (i == 0) a[0] else a[i] * k + e * (1 - k); o[i] = e }
    return o
}

fun stdev(a: DoubleArray, n: Int) = DoubleArray(a.size) { i ->
    if (i < n - 1) Double.NaN else {
        var m = 0.0; for (j in i - n + 1..i) m += a[j]; m /= n
        var v = 0.0; for (j in i - n + 1..i) v += (a[j] - m) * (a[j] - m)
        sqrt(v / n)
    }
}

fun calcRsi(a: DoubleArray, n: Int): DoubleArray {
    val o = DoubleArray(a.size) { Double.NaN }; var g = 0.0; var l = 0.0
    for (i in 1 until a.size) {
        val d = a[i] - a[i - 1]; val u = max(d, 0.0); val dn = max(-d, 0.0)
        if (i <= n) {
            g += u / n; l += dn / n
            if (i == n) o[i] = if (l == 0.0) 100.0 else 100 - 100 / (1 + g / l)
        } else {
            g = (g * (n - 1) + u) / n; l = (l * (n - 1) + dn) / n
            o[i] = if (l == 0.0) 100.0 else 100 - 100 / (1 + g / l)
        }
    }
    return o
}

fun calcAtr(h: DoubleArray, l: DoubleArray, c: DoubleArray, n: Int): DoubleArray {
    val o = DoubleArray(c.size) { Double.NaN }
    if (c.size <= n) return o
    val tr = DoubleArray(c.size)
    for (i in 1 until c.size) tr[i] = max(h[i] - l[i], max(abs(h[i] - c[i - 1]), abs(l[i] - c[i - 1])))
    var a = 0.0; for (i in 1..n) a += tr[i]; a /= n; o[n] = a
    for (i in n + 1 until c.size) { a = (a * (n - 1) + tr[i]) / n; o[i] = a }
    return o
}

fun calcAdx(h: DoubleArray, l: DoubleArray, c: DoubleArray, n: Int): DoubleArray {
    val sz = c.size; val out = DoubleArray(sz) { Double.NaN }
    if (sz < 2 * n + 1) return out
    val tr = DoubleArray(sz); val pdm = DoubleArray(sz); val ndm = DoubleArray(sz)
    for (i in 1 until sz) {
        tr[i] = max(h[i] - l[i], max(abs(h[i] - c[i - 1]), abs(l[i] - c[i - 1])))
        val up = h[i] - h[i - 1]; val dn = l[i - 1] - l[i]
        pdm[i] = if (up > dn && up > 0) up else 0.0
        ndm[i] = if (dn > up && dn > 0) dn else 0.0
    }
    var trS = 0.0; var pS = 0.0; var nS = 0.0
    for (i in 1..n) { trS += tr[i]; pS += pdm[i]; nS += ndm[i] }
    val dx = DoubleArray(sz) { Double.NaN }
    fun dxAt(i: Int) {
        val pi = if (trS == 0.0) 0.0 else 100 * pS / trS
        val ni = if (trS == 0.0) 0.0 else 100 * nS / trS
        val s = pi + ni
        dx[i] = if (s == 0.0) 0.0 else 100 * abs(pi - ni) / s
    }
    dxAt(n)
    for (i in n + 1 until sz) {
        trS = trS - trS / n + tr[i]; pS = pS - pS / n + pdm[i]; nS = nS - nS / n + ndm[i]; dxAt(i)
    }
    var a = 0.0; for (i in n until 2 * n) a += dx[i]; a /= n
    out[2 * n - 1] = a
    for (i in 2 * n until sz) { a = (a * (n - 1) + dx[i]) / n; out[i] = a }
    return out
}
