package com.example.stocksignals

import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

data class MlResult(val prob: Double, val validated: Boolean, val acc: Double, val base: Double, val nTest: Int, val days: Int)

/**
 * Small on-device logistic-regression model: probability that the close is higher N days from now.
 * It is trained on the first 70% of history and only trusted if it beats a naive guess on the unseen last 30%.
 */
object Ml {
    private const val NF = 9
    fun days(h: Horizon) = when (h) { Horizon.WEEK -> 5; Horizon.MONTH -> 20; Horizon.QUARTER -> 60 }

    private fun features(cs: List<Candle>): Array<DoubleArray?> {
        val n = cs.size
        val c = DoubleArray(n) { cs[it].c }; val v = DoubleArray(n) { cs[it].v }
        val s20 = sma(c, 20); val s50 = sma(c, 50); val rsi = calcRsi(c, 14)
        val e1 = ema(c, 12); val e2 = ema(c, 26); val mac = DoubleArray(n) { e1[it] - e2[it] }; val sg = ema(mac, 9)
        val vAvg = sma(v, 20)
        val ret = DoubleArray(n) { if (it == 0) 0.0 else c[it] / c[it - 1] - 1 }
        return Array(n) { i ->
            if (i < 60 || rsi[i].isNaN() || s50[i].isNaN() || s20[i].isNaN()) null else {
                var m = 0.0; for (j in i - 19..i) m += ret[j]; m /= 20
                var vv = 0.0; for (j in i - 19..i) vv += (ret[j] - m) * (ret[j] - m)
                val rv = if (vAvg[i].isNaN() || vAvg[i] <= 0) 1.0 else min(v[i] / vAvg[i], 3.0)
                doubleArrayOf(
                    c[i] / c[i - 5] - 1, c[i] / c[i - 10] - 1, c[i] / c[i - 20] - 1,
                    c[i] / s20[i] - 1, c[i] / s50[i] - 1, (rsi[i] - 50) / 50,
                    (mac[i] - sg[i]) / c[i], sqrt(vv / 20), rv
                )
            }
        }
    }

    private class Model(val mu: DoubleArray, val sd: DoubleArray, val w: DoubleArray, val b: Double) {
        fun p(x: DoubleArray): Double {
            var z = b; for (k in 0 until NF) z += w[k] * (x[k] - mu[k]) / sd[k]
            return 1 / (1 + exp(-z))
        }
    }

    private fun fit(xs: List<DoubleArray>, ys: IntArray): Model {
        val m = xs.size; val mu = DoubleArray(NF); val sd = DoubleArray(NF)
        for (k in 0 until NF) {
            mu[k] = xs.sumOf { it[k] } / m
            val s = sqrt(xs.sumOf { (it[k] - mu[k]) * (it[k] - mu[k]) } / m)
            sd[k] = if (s < 1e-9) 1.0 else s
        }
        val z = xs.map { x -> DoubleArray(NF) { (x[it] - mu[it]) / sd[it] } }
        val w = DoubleArray(NF); var b = 0.0
        repeat(400) {
            val gw = DoubleArray(NF); var gb = 0.0
            for (i in 0 until m) {
                var s = b; for (k in 0 until NF) s += w[k] * z[i][k]
                val e = 1 / (1 + exp(-s)) - ys[i]
                for (k in 0 until NF) gw[k] += e * z[i][k]
                gb += e
            }
            for (k in 0 until NF) w[k] -= 0.1 * (gw[k] / m + 0.02 * w[k])
            b -= 0.1 * gb / m
        }
        return Model(mu, sd, w, b)
    }

    fun run(cs: List<Candle>, hz: Horizon): MlResult? {
        val n = cs.size; val d = days(hz)
        if (n < 250) return null
        val f = features(cs)
        val idx = (0 until n - d).filter { f[it] != null }
        if (idx.size < 120) return null
        val split = (idx.size * 0.7).toInt()
        val testIdx = idx.subList(split, idx.size)
        val trainIdx = idx.subList(0, split).filter { it + d < idx[split] }  // no label may look into the test period
        if (trainIdx.size < 60 || testIdx.size < 40) return null
        fun y(i: Int) = if (cs[i + d].c > cs[i].c) 1 else 0
        val m1 = fit(trainIdx.map { f[it]!! }, IntArray(trainIdx.size) { y(trainIdx[it]) })
        var correct = 0; var up = 0
        for (i in testIdx) {
            val yy = y(i); if ((m1.p(f[i]!!) >= 0.5) == (yy == 1)) correct++; up += yy
        }
        val acc = correct.toDouble() / testIdx.size
        val upRate = up.toDouble() / testIdx.size
        val base = max(upRate, 1 - upRate)
        val m2 = fit(idx.map { f[it]!! }, IntArray(idx.size) { y(idx[it]) })
        val last = f[n - 1] ?: return null
        return MlResult(m2.p(last), acc >= base + 0.05, acc, base, testIdx.size, d)
    }
}

fun mlReason(r: MlResult?): Reason? {
    if (r == null) return null
    val v = if (!r.validated) 0 else if (r.prob >= 0.6) 1 else if (r.prob <= 0.4) -1 else 0
    fun p(d: Double) = "${(d * 100).roundToInt()}%"
    val note = "${p(r.prob)} chance of a higher price in ${r.days} days; on unseen data it was right ${p(r.acc)} of the time " +
        "vs ${p(r.base)} for a naive guess" +
        if (r.validated) " (weak evidence, treat with care)" else " (not better than guessing on this stock, so it is ignored)"
    return Reason("ML model (${r.days}-day outlook)", v, note, "ML")
}
