package com.example.stocksignals

import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

enum class Horizon(
    val label: String, val f: Int, val s: Int, val r: Int, val b: Int, val roc: Int,
    val m1: Int, val m2: Int, val m3: Int, val view: Int
) {
    WEEK("1 week", 5, 15, 7, 10, 5, 6, 13, 5, 45),
    MONTH("1 month", 10, 30, 14, 20, 20, 12, 26, 9, 100),
    QUARTER("3 months", 20, 50, 14, 20, 60, 12, 26, 9, 220)
}

data class Params(
    val hz: Horizon = Horizon.MONTH, val threshold: Int = 2,
    val stopMult: Double = 2.0, val minRR: Double = 1.5,
    val weights: Map<String, Double> = emptyMap()
) { val trailMult: Double get() = stopMult * 1.5 }

data class Reason(val name: String, val value: Int, val note: String, val key: String = "")
data class Sig(val dir: Int, val note: String?)

/** All indicator arrays for one stock and one timeline. Everything is causal (no look-ahead). */
class Ind(val cs: List<Candle>, val h: Horizon) {
    val n = cs.size
    val o = DoubleArray(n) { cs[it].o }
    val hi = DoubleArray(n) { cs[it].h }
    val lo = DoubleArray(n) { cs[it].l }
    val c = DoubleArray(n) { cs[it].c }
    val v = DoubleArray(n) { cs[it].v }
    val f = sma(c, h.f)
    val s = sma(c, h.s)
    private val mid = sma(c, h.b)
    private val sd = stdev(c, h.b)
    val r = calcRsi(c, h.r)
    val up = DoubleArray(n) { mid[it] + 2 * sd[it] }
    val lw = DoubleArray(n) { mid[it] - 2 * sd[it] }
    val hist: DoubleArray = run {
        val e1 = ema(c, h.m1); val e2 = ema(c, h.m2)
        val mac = DoubleArray(n) { e1[it] - e2[it] }
        val sg = ema(mac, h.m3)
        DoubleArray(n) { mac[it] - sg[it] }
    }
    val atr = calcAtr(hi, lo, c, 14)
    val adx = calcAdx(hi, lo, c, 14)
    val vAvg = sma(v, 20)
    val start = maxOf(h.s, h.b, h.roc, h.m2, 60) + 2

    fun parts(i: Int): IntArray {
        val t = if (c[i] > s[i] && f[i] > s[i]) 1 else if (c[i] < s[i] && f[i] < s[i]) -1 else 0
        val m = if (hist[i] > 0 && hist[i] > hist[i - 1]) 1 else if (hist[i] < 0 && hist[i] < hist[i - 1]) -1 else 0
        val rs = if (r[i] < 35) 1 else if (r[i] > 70) -1 else 0
        val bb = if (c[i] < lw[i]) 1 else if (c[i] > up[i]) -1 else 0
        val rt = c[i] / c[i - h.roc] - 1
        val ro = if (rt > 0.02) 1 else if (rt < -0.02) -1 else 0
        val rv = if (vAvg[i].isNaN() || vAvg[i] <= 0) 0.0 else v[i] / vAvg[i]
        val chg = c[i] / c[i - 1] - 1
        val vo = if (rv > 1.3 && chg > 0.005) 1 else if (rv > 1.3 && chg < -0.005) -1 else 0
        return intArrayOf(t, m, rs, bb, ro, vo)
    }

    fun tech(i: Int) = parts(i).sum()

    /** Weekly trend from every 5th daily close: 1 up, -1 down, 0 flat. */
    fun weekly(i: Int): Int {
        val wk = ArrayList<Double>(); var j = i
        while (j >= 0 && wk.size < 40) { wk.add(c[j]); j -= 5 }
        wk.reverse()
        if (wk.size < 12) return 0
        val k = wk.size
        val now = wk.subList(k - 10, k).average(); val prev = wk.subList(k - 11, k - 1).average()
        return if (wk[k - 1] > now && now > prev) 1 else if (wk[k - 1] < now && now < prev) -1 else 0
    }

    fun adxOk(i: Int) = adx[i].isNaN() || adx[i] >= 20

    /** Target price and reward-to-risk for a new buy at day i. */
    fun target(i: Int, p: Params): Pair<Double, Double> {
        val risk = p.stopMult * atr[i]
        var hh = 0.0; for (j in i - 59..i) hh = max(hh, hi[j])
        val gap = (hh - c[i]) / c[i]
        val tgt = if (gap < 0.02) c[i] + 2 * risk else hh
        return tgt to (tgt - c[i]) / risk
    }

    /** Trailing (chandelier) stop: 22-day highest close minus trailMult x ATR. */
    fun chand(j: Int, p: Params): Double {
        var hh = 0.0; for (k in j - 21..j) hh = max(hh, c[k])
        return hh - p.trailMult * atr[j]
    }

    fun dirAt(i: Int, ctx: Int, p: Params): Int {
        val t = weightedTech(parts(i), p.weights) + ctx
        return if (t >= p.threshold) 1 else if (t <= -p.threshold) -1 else 0
    }

    fun signal(i: Int, ctx: Int, p: Params): Sig {
        val d = dirAt(i, ctx, p)
        if (d == 0) return Sig(0, null)
        if (!adxOk(i)) return Sig(0, "Choppy market (ADX ${"%.0f".format(adx[i])} is below 20): signal ignored")
        if (d == 1 && weekly(i) < 0) return Sig(0, "Weekly trend is down: not buying against it")
        if (d == 1) {
            val rr = target(i, p).second
            if (rr < p.minRR) return Sig(0, "Reward-to-risk ${"%.1f".format(rr)} is below ${p.minRR}: skipped")
        }
        if (d == 1 && i >= 5) {
            val ch = c[i] / c[i - 5] - 1
            if (ch > 0.08) return Sig(0, "Already up ${"%.0f".format(ch * 100)}% in 5 days: don't chase, wait for a pullback")
        }
        if (dirAt(i - 1, ctx, p) != d) return Sig(0, "Waiting for a second day to confirm the signal")
        return Sig(d, null)
    }
}

// ---------------- backtest ----------------

data class Trade(val inI: Int, val outI: Int, val inPx: Double, val outPx: Double, val ret: Double, val stopped: Boolean)
data class Bt(
    val trades: List<Trade>, val strat: Double, val hold: Double, val maxDd: Double,
    val winRate: Double, val avgWin: Double, val avgLoss: Double
)

/** Price-factor strategy: enter next open after a confirmed BUY, exit on a confirmed SELL or the trailing ATR stop. */
fun backtest(x: Ind, p: Params, from: Int, to: Int, cost: Double): Bt {
    val startI = max(from, x.start + 1)
    val trades = ArrayList<Trade>()
    var eq = 1.0; var peak = 1.0; var dd = 0.0
    var inPos = false; var entry = 0.0; var stop = 0.0; var inI = 0
    fun close(j: Int, px: Double, stopped: Boolean) {
        trades.add(Trade(inI, j, entry, px, (px / entry) * (1 - cost) * (1 - cost) - 1, stopped))
        eq *= (px / entry) * (1 - cost); inPos = false
    }
    for (j in startI + 1 until to) {
        if (inPos) {
            stop = max(stop, x.chand(j - 1, p))
            if (x.lo[j] <= stop) close(j, if (x.o[j] < stop) x.o[j] else stop, true)
            else if (x.signal(j - 1, 0, p).dir == -1) close(j, x.o[j], false)
        } else if (x.signal(j - 1, 0, p).dir == 1) {
            entry = x.o[j]; stop = entry - p.stopMult * x.atr[j - 1]; inI = j; inPos = true; eq *= (1 - cost)
        }
        val mv = if (inPos) eq * (x.c[j] / entry) else eq
        peak = max(peak, mv); dd = max(dd, (peak - mv) / peak)
    }
    if (inPos) close(to - 1, x.c[to - 1], false)
    val wins = trades.filter { it.ret > 0 }; val losses = trades.filter { it.ret <= 0 }
    return Bt(
        trades, eq - 1, x.c[to - 1] / x.c[startI] - 1, dd,
        if (trades.isEmpty()) 0.0 else wins.size.toDouble() / trades.size,
        if (wins.isEmpty()) 0.0 else wins.map { it.ret }.average(),
        if (losses.isEmpty()) 0.0 else losses.map { it.ret }.average()
    )
}

data class Tune(val p: Params, val train: Double, val test: Double, val hold: Double, val dd: Double, val trades: Int)

/** Picks timeline / strictness / stop width on the first 70% of history, then reports the unseen last 30%. */
fun tune(cs: List<Candle>, cost: Double): Tune? {
    val n = cs.size
    if (n < 250) return null
    val split = (n * 0.7).toInt()
    val inds = Horizon.values().associateWith { Ind(cs, it) }
    var best: Params? = null; var bestSc = -1e9
    for (hz in Horizon.values()) for (th in intArrayOf(2, 3)) for (sm in doubleArrayOf(1.5, 2.0, 3.0)) {
        val p = Params(hz, th, sm)
        val r = backtest(inds.getValue(hz), p, 0, split, cost)
        if (r.trades.size < 2) continue
        val sc = r.strat - 0.5 * r.maxDd
        if (sc > bestSc) { bestSc = sc; best = p }
    }
    val b = best ?: return null
    val x = inds.getValue(b.hz)
    val tr = backtest(x, b, 0, split, cost)
    val te = backtest(x, b, split, n, cost)
    return Tune(b, tr.strat, te.strat, te.hold, te.maxDd, te.trades.size)
}

// ---------------- context factors (market, fundamentals, news) ----------------

fun marketReason(idx: List<Candle>?): Reason? {
    if (idx == null || idx.size < 210) return null
    val c = idx.map { it.c }.toDoubleArray(); val s50 = sma(c, 50); val s200 = sma(c, 200); val i = c.size - 1
    val v = if (c[i] > s50[i] && s50[i] > s200[i]) 1 else if (c[i] < s50[i] && s50[i] < s200[i]) -1 else 0
    return Reason("Market index", v, if (v > 0) "broad market in uptrend" else if (v < 0) "broad market in downtrend" else "market trend mixed", "MKT")
}

fun fundReason(f: Fundamentals?): Reason? {
    if (f == null || (f.pe == null && f.earningsGrowth == null && f.debtToEquity == null)) return null
    var s = 0; val bits = ArrayList<String>()
    f.earningsGrowth?.let {
        if (it > 0.10) { s++; bits.add("earnings growth ${"%.0f".format(it * 100)}%") }
        else if (it < 0) { s--; bits.add("earnings shrinking ${"%.0f".format(it * 100)}%") }
        Unit
    }
    f.debtToEquity?.let { if (it > 200) { s--; bits.add("high debt (D/E ${"%.0f".format(it)})") } }
    f.pe?.let {
        if (it > 50) { s--; bits.add("expensive (P/E ${"%.0f".format(it)})") } else bits.add("P/E ${"%.0f".format(it)}")
    }
    return Reason("Fundamentals", s.coerceIn(-1, 1), if (bits.isEmpty()) "no strong signal" else bits.joinToString(", "), "FUND")
}

private val POS = setOf("beat", "beats", "surge", "surges", "jump", "jumps", "rally", "rallies", "upgrade", "upgrades",
    "record", "growth", "profit", "gains", "gain", "strong", "bullish", "outperform", "soar", "soars", "wins", "raises", "expands", "rises", "rise")
private val NEG = setOf("miss", "misses", "plunge", "plunges", "fall", "falls", "drop", "drops", "downgrade", "downgrades",
    "loss", "losses", "weak", "bearish", "underperform", "probe", "fraud", "lawsuit", "cut", "cuts", "slump", "slumps",
    "warning", "crash", "ban", "default", "falls")

fun newsReason(titles: List<String>?): Reason? {
    if (titles.isNullOrEmpty()) return null
    var score = 0
    titles.forEach { t -> t.lowercase().split(Regex("[^a-z]+")).forEach { w -> if (w in POS) score++ else if (w in NEG) score-- } }
    val v = if (score >= 2) 1 else if (score <= -2) -1 else 0
    return Reason("News headlines", v, "keyword score $score over ${titles.size} headlines (rough)", "NEWS")
}

fun earningsWarnings(f: Fundamentals?): List<String> {
    val ts = f?.nextEarnings ?: return emptyList()
    val days = ((ts * 1000 - System.currentTimeMillis()) / 86_400_000L).toInt()
    return if (days in 0..7) listOf("⚠️ Earnings due in $days day(s): prices can jump either way") else emptyList()
}

// ---------------- live analysis ----------------

data class Analysis(
    val action: String, val note: String?, val total: Int, val last: Double, val chg: Double,
    val reasons: List<Reason>, val filters: List<String>, val warnings: List<String>,
    val stopNew: Double, val trail: Double, val target: Double, val rr: Double, val atr: Double,
    val close: List<Double>, val fast: List<Double>, val slow: List<Double>,
    val up: List<Double>, val lw: List<Double>, val rsi: List<Double>,
    val buys: List<Int>, val sells: List<Int>, val votes: String
)

fun analyze(cs: List<Candle>, p: Params, ctx: List<Reason>, warn: List<String>, adj: Int, cost: Double): Analysis {
    val x = Ind(cs, p.hz); val n = x.n; val i = n - 1
    val pr = x.parts(i)
    val ctxSum = ctxScore(ctx, adj, p.weights)
    val total = weightedTech(pr, p.weights) + ctxSum
    val sg = x.signal(i, ctxSum, p)
    val action = if (sg.dir == 1) "BUY" else if (sg.dir == -1) "SELL" else "HOLD"
    val rt = x.c[i] / x.c[i - p.hz.roc] - 1
    val rv = if (x.vAvg[i] > 0) x.v[i] / x.vAvg[i] else 0.0
    val tr = listOf(
        Reason("Trend (${p.hz.f}/${p.hz.s}-day averages)", pr[0],
            if (pr[0] > 0) "price above both averages: uptrend" else if (pr[0] < 0) "price below both averages: downtrend" else "mixed, no clear direction"),
        Reason("Momentum (MACD)", pr[1],
            if (pr[1] > 0) "positive and strengthening" else if (pr[1] < 0) "negative and weakening" else "flat or fading"),
        Reason("RSI ${"%.0f".format(x.r[i])}", pr[2],
            if (pr[2] > 0) "oversold, bounce possible" else if (pr[2] < 0) "overbought, pullback risk" else "neutral range"),
        Reason("Bollinger bands", pr[3],
            if (pr[3] > 0) "stretched below lower band" else if (pr[3] < 0) "stretched above upper band" else "inside the bands"),
        Reason("${p.hz.roc}-day return ${"%.1f".format(rt * 100)}%", pr[4],
            if (pr[4] > 0) "positive recent performance" else if (pr[4] < 0) "negative recent performance" else "roughly flat"),
        Reason("Volume ${"%.1f".format(rv)}x average", pr[5],
            if (pr[5] > 0) "heavy buying volume" else if (pr[5] < 0) "heavy selling volume" else "normal volume")
    )
    val trK = tr.mapIndexed { k, r -> r.copy(key = TECH_KEYS[k]) }
    val reasons = trK + ctx + if (adj != 0) listOf(Reason("Your own view", adj, "manual adjustment")) else emptyList()
    val wk = x.weekly(i); val (tgt, rr) = x.target(i, p)
    val filters = listOf(
        "Trend strength (ADX ${"%.0f".format(x.adx[i])}): " + if (x.adxOk(i)) "trending, signals allowed" else "choppy, signals ignored",
        "Weekly trend: " + if (wk > 0) "up" else if (wk < 0) "down (no buys)" else "flat",
        "Reward-to-risk ${"%.1f".format(rr)} (a buy needs ${p.minRR})"
    )
    val bt = backtest(x, p.copy(weights = emptyMap()), 0, n, cost)
    val v = min(p.hz.view, n); val o = n - v
    fun cut(a: DoubleArray) = a.toList().subList(o, n)
    return Analysis(
        action, sg.note, total, x.c[i], (x.c[i] / x.c[i - 1] - 1) * 100, reasons, filters, warn,
        x.c[i] - p.stopMult * x.atr[i], x.chand(i, p), tgt, rr, x.atr[i],
        cut(x.c), cut(x.f), cut(x.s), cut(x.up), cut(x.lw), cut(x.r),
        bt.trades.filter { it.inI >= o }.map { it.inI - o }, bt.trades.filter { it.outI >= o }.map { it.outI - o },
        reasons.filter { it.key.isNotEmpty() }.joinToString(",") { "${it.key}:${it.value}" }
    )
}

data class Quick(val action: String, val score: Int, val last: Double, val chg: Double, val spark: List<Double>)

fun quick(cs: List<Candle>, p: Params): Quick? {
    if (cs.size < 130) return null
    val x = Ind(cs, p.hz); val i = x.n - 1; val d = x.signal(i, 0, p).dir
    return Quick(if (d == 1) "BUY" else if (d == -1) "SELL" else "HOLD", x.tech(i), x.c[i], (x.c[i] / x.c[i - 1] - 1) * 100, x.c.takeLast(30))
}


// ---------------- direction helpers: timelines, trigger levels, verdict ----------------

data class Trig(val buyAbove: Double?, val sellBelow: Double?, val weakBelow: Double?)

/** Closing prices at which the score would turn bullish / bearish (ignores the 2-day confirmation). */
fun triggers(cs: List<Candle>, p: Params, ctxSum: Int): Trig {
    val n = cs.size
    if (n < 130) return Trig(null, null, null)
    val last = cs[n - 1]; val avgV = cs.takeLast(20).map { it.v }.average()
    val cur = Ind(cs, p.hz).dirAt(n - 1, ctxSum, p)
    fun dirIf(price: Double): Int {
        val c2 = cs + Candle(last.t + 86_400, last.c, max(last.c, price), min(last.c, price), price, avgV)
        return Ind(c2, p.hz).dirAt(c2.size - 1, ctxSum, p)
    }
    var up: Double? = null; var dn: Double? = null; var weak: Double? = null
    if (cur != 1) for (k in 1..30) { val px = last.c * (1 + 0.005 * k); if (dirIf(px) == 1) { up = px; break } }
    if (cur != -1) for (k in 1..30) { val px = last.c * (1 - 0.005 * k); if (dirIf(px) == -1) { dn = px; break } }
    if (cur == 1) for (k in 1..30) { val px = last.c * (1 - 0.005 * k); if (dirIf(px) < 1) { weak = px; break } }
    return Trig(up, dn, weak)
}

/** The reading on all three timelines, using the same context score. */
fun multi(cs: List<Candle>, p: Params, ctxSum: Int): List<Triple<Horizon, String, Int>> =
    Horizon.values().map { hz ->
        val x = Ind(cs, hz); val i = x.n - 1; val d = x.signal(i, ctxSum, p.copy(hz = hz)).dir
        Triple(hz, if (d == 1) "BUY" else if (d == -1) "SELL" else "HOLD", weightedTech(x.parts(i), p.weights) + ctxSum)
    }

fun sectorSymbol(t: String, sector: String?): String? {
    if (sector.isNullOrBlank()) return null
    val india = t.endsWith(".NS") || t.endsWith(".BO")
    return if (india) when (sector) {
        "Technology" -> "^CNXIT"; "Financial Services" -> "^NSEBANK"; "Healthcare" -> "^CNXPHARMA"
        "Consumer Defensive" -> "^CNXFMCG"; "Consumer Cyclical" -> "^CNXAUTO"; "Basic Materials" -> "^CNXMETAL"
        "Energy", "Utilities" -> "^CNXENERGY"; "Real Estate" -> "^CNXREALTY"; "Industrials" -> "^CNXINFRA"
        "Communication Services" -> "^CNXMEDIA"; else -> null
    } else when (sector) {
        "Technology" -> "XLK"; "Financial Services" -> "XLF"; "Healthcare" -> "XLV"; "Energy" -> "XLE"
        "Consumer Cyclical" -> "XLY"; "Consumer Defensive" -> "XLP"; "Industrials" -> "XLI"
        "Basic Materials" -> "XLB"; "Utilities" -> "XLU"; "Real Estate" -> "XLRE"; "Communication Services" -> "XLC"
        else -> null
    }
}

fun sectorReason(idx: List<Candle>?, sector: String?): Reason? {
    val m = marketReason(idx) ?: return null
    return Reason("Sector ($sector)", m.value,
        if (m.value > 0) "sector index in uptrend" else if (m.value < 0) "sector index in downtrend" else "sector trend mixed", "SECTOR")
}

data class Verdict(val headline: String, val conf: String, val plan: List<String>, val agree: Int, val total: Int)

fun verdict(a: Analysis, mt: List<Triple<Horizon, String, Int>>, shares: Double, tr: Trig?, paused: Boolean, rec: Pair<Int, Int>? = null): Verdict {
    val sign = if (a.action == "BUY") 1 else if (a.action == "SELL") -1 else 0
    val nz = a.reasons.filter { it.value != 0 }
    val agree = if (sign == 0) 0 else nz.count { it.value * sign > 0 }
    val tf = mt.count { it.second == a.action }
    var conf = if (sign == 0) "" else if (agree >= 5 && tf == 3) "High" else if (agree >= 3 && tf >= 2) "Medium" else "Low"
    val poor = sign != 0 && rec != null && rec.second >= 5 && rec.first.toDouble() / rec.second < 0.4
    if (poor) conf = if (conf == "High") "Medium" else "Low"
    fun f(d: Double) = "%,.2f".format(d)
    val plan = ArrayList<String>()
    val head: String
    if (a.action == "BUY" && paused) {
        head = "WAIT: your weekly loss limit is reached, so new buys are paused"
        plan.add("Review your journal, then resume when the week resets.")
    } else if (a.action == "BUY") {
        head = "BUY · $conf confidence: $agree of ${nz.size} checks agree, $tf of 3 timelines say BUY"
        plan.add("Buy around ${f(a.last)}; avoid chasing above ${f(a.last * 1.01)}")
        plan.add("Stop-loss ${f(a.stopNew)}")
        plan.add("Target ${f(a.target)} (reward-to-risk ${"%.1f".format(a.rr)})")
        plan.add("Position size: ${shares.toLong()} shares")
        tr?.weakBelow?.let { plan.add("The buy signal weakens if it closes below ${f(it)}") }
    } else if (a.action == "SELL") {
        head = "SELL / AVOID · $conf confidence: $agree of ${nz.size} checks agree, $tf of 3 timelines say SELL"
        plan.add("Avoid new buys.")
        plan.add("If you hold it: consider exiting, or tighten your stop to ${f(a.trail)}")
    } else {
        head = "WAIT: no clear edge right now" + (a.note?.let { " ($it)" } ?: "")
        tr?.buyAbove?.let { plan.add("Turns bullish if it closes above ${f(it)}") }
        tr?.sellBelow?.let { plan.add("Turns bearish if it closes below ${f(it)}") }
        if (plan.isEmpty()) plan.add("No nearby trigger found. Check again after the next close.")
    }
    if (poor) plan.add("Poor record on this stock: only ${rec!!.first} of the last ${rec.second} signals were right, so be careful.")
    return Verdict(head, conf, plan, agree, nz.size)
}


// ---------------- self-correction helpers ----------------

val TECH_KEYS = listOf("TREND", "MACD", "RSI", "BOLL", "RET", "VOL")

/** Technical score with optional per-check weights learned from the track record. */
fun weightedTech(pr: IntArray, w: Map<String, Double>): Int =
    if (w.isEmpty()) pr.sum() else pr.indices.sumOf { (w[TECH_KEYS[it]] ?: 1.0) * pr[it] }.roundToInt()

fun ctxScore(ctx: List<Reason>, adj: Int, w: Map<String, Double>): Int =
    (ctx.sumOf { (w[it.key] ?: 1.0) * it.value } + adj).roundToInt()

data class Retune(val best: Params, val curTest: Double, val newTest: Double, val newTrades: Int)

/** Tries strictness and stop width on the first 70% of history; reports the current and new settings on the unseen 30%. */
fun retune(cs: List<Candle>, cur: Params, cost: Double): Retune? {
    val n = cs.size
    if (n < 250) return null
    val split = (n * 0.7).toInt(); val x = Ind(cs, cur.hz)
    var best: Params? = null; var bestSc = -1e9
    for (th in intArrayOf(2, 3)) for (sm in doubleArrayOf(1.5, 2.0, 3.0)) {
        val p = cur.copy(threshold = th, stopMult = sm)
        val r = backtest(x, p, 0, split, cost)
        if (r.trades.size < 2) continue
        val sc = r.strat - 0.5 * r.maxDd
        if (sc > bestSc) { bestSc = sc; best = p }
    }
    val b = best ?: return null
    val curTest = backtest(x, cur, split, n, cost).strat
    val te = backtest(x, b, split, n, cost)
    return Retune(b, curTest, te.strat, te.trades.size)
}
