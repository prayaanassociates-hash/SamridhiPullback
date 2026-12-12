package com.example.stocksignals

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.sqrt

/** One paper trade (BUY) or avoid-signal (SELL) recorded by the forward test, with its planned stop and exit date. */
data class FwdEntry(
    val day: Long, val t: String, val act: String, val px: Double, val stop: Double, val exitDay: Long,
    val hz: String, val rules: String, val closed: Boolean = false, val exitPx: Double? = null,
    val reason: String = "", val ret: Double? = null, val idxRet: Double? = null
)

data class FwdStats(
    val n: Int, val win: Double, val avg: Double, val avgIdx: Double, val excess: Double,
    val lo: Double?, val hi: Double?, val beat: Double, val worst: Double
)

/**
 * Forward test: rules, stock list and costs are frozen when it starts. Each day it records the signals as they stand,
 * with no hindsight, then settles them when their exit date passes, after costs and against the market index.
 */
object ForwardTest {
    private val mutex = Mutex()
    private fun today() = System.currentTimeMillis() / 86_400_000L

    fun rulesText(p: Params) =
        "${p.hz.label} view, strictness ±${p.threshold}, stop ${p.stopMult}× daily range, min reward-to-risk ${p.minRR}"

    /** Locks the rules and the stock list the first time it runs. They stay fixed until a new test is started. */
    fun lock(store: Store): Params {
        store.ftParams?.let { return it }
        val p = store.params().copy(weights = emptyMap())
        store.ftParams = p; store.ftStart = today(); store.ftUniverse = store.watchlist
        return p
    }

    suspend fun record(store: Store): Int = mutex.withLock {
        if (!store.ftOn) return@withLock 0
        val p = lock(store); val day = today(); val d = Ml.days(p.hz)
        val list = store.forward.toMutableList(); var added = 0
        for (t in store.ftUniverse) {
            if (list.any { it.t == t && it.day == day }) continue
            try {
                val cs = Repo.candles(t, 120_000)
                if (cs.size < 130 || cs.last().t / 86_400L < day - 4) continue
                val x = Ind(cs, p.hz); val i = x.n - 1
                val dir = x.signal(i, 0, p).dir
                if (dir == 0) continue
                val act = if (dir == 1) "BUY" else "SELL"
                if (list.any { it.t == t && it.act == act && !it.closed }) continue
                val px = x.c[i]
                list.add(FwdEntry(day, t, act, px, if (dir == 1) px - p.stopMult * x.atr[i] else 0.0,
                    day + (d * 7 + 4) / 5, p.hz.name, rulesText(p)))
                added++
            } catch (e: Exception) { }
        }
        if (added > 0) store.forward = list
        added
    }

    suspend fun settle(store: Store) = mutex.withLock {
        val day = today()
        val out = store.forward.map { e ->
            if (e.closed || e.exitDay > day) e else try { settleOne(e, store.cost) ?: e } catch (ex: Exception) { e }
        }
        store.forward = out
    }

    private suspend fun settleOne(e: FwdEntry, cost: Double): FwdEntry? {
        val d = Ml.days(runCatching { Horizon.valueOf(e.hz) }.getOrDefault(Horizon.MONTH))
        val cs = Repo.candles(e.t, 300_000)
        val i0 = cs.indexOfLast { it.t / 86_400L <= e.day }
        if (i0 < 0 || i0 + d >= cs.size) return null
        var exitIdx = i0 + d; var exitPx = cs[exitIdx].c; var reason = "time"
        if (e.act == "BUY") {
            for (k in i0 + 1..i0 + d) {
                if (cs[k].l <= e.stop) { exitIdx = k; exitPx = if (cs[k].o < e.stop) cs[k].o else e.stop; reason = "stop"; break }
            }
        }
        val idx = try { Repo.candles(Api.marketSymbol(e.t), 600_000) } catch (x: Exception) { null }
        var ir: Double? = null
        if (idx != null) {
            val j0 = idx.indexOfLast { it.t / 86_400L <= e.day }
            val j1 = idx.indexOfLast { it.t / 86_400L <= cs[exitIdx].t / 86_400L }
            if (j0 >= 0 && j1 > j0) ir = idx[j1].c / idx[j0].c - 1
        }
        val raw = exitPx / e.px
        val ret = if (e.act == "BUY") raw * (1 - cost) * (1 - cost) - 1 else raw - 1
        return e.copy(closed = true, exitPx = exitPx, reason = reason, ret = ret, idxRet = ir)
    }

    /** BUY paper trades only: average result after costs, versus the market index over the same days. */
    fun stats(list: List<FwdEntry>): FwdStats? {
        val l = list.filter { it.act == "BUY" && it.closed && it.ret != null && it.idxRet != null }
        if (l.isEmpty()) return null
        val n = l.size; val r = l.map { it.ret!! }; val ix = l.map { it.idxRet!! }
        val ex = l.indices.map { r[it] - ix[it] }; val m = ex.average()
        var lo: Double? = null; var hi: Double? = null
        if (n >= 10) {
            val sd = sqrt(ex.sumOf { (it - m) * (it - m) } / (n - 1)); val se = sd / sqrt(n.toDouble())
            lo = m - 1.96 * se; hi = m + 1.96 * se
        }
        return FwdStats(n, r.count { it > 0 }.toDouble() / n, r.average(), ix.average(), m, lo, hi,
            ex.count { it > 0 }.toDouble() / n, r.min())
    }

    fun csv(list: List<FwdEntry>): String {
        fun date(d: Long) = java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US)
            .apply { timeZone = java.util.TimeZone.getTimeZone("UTC") }.format(java.util.Date(d * 86_400_000L))
        fun pct(v: Double?) = if (v == null) "" else "%.2f".format(v * 100)
        return buildString {
            appendLine("date,stock,signal,entry_price,planned_stop,planned_exit_date,status,exit_price,exit_reason,result_after_costs_pct,index_pct,excess_pct,rules")
            list.forEach { e ->
                val ex = if (e.ret != null && e.idxRet != null) e.ret - e.idxRet else null
                appendLine("${date(e.day)},${e.t},${e.act},${"%.2f".format(e.px)},${if (e.stop > 0) "%.2f".format(e.stop) else ""},${date(e.exitDay)}," +
                    "${if (e.closed) "closed" else "open"},${e.exitPx?.let { "%.2f".format(it) } ?: ""},${e.reason},${pct(e.ret)},${pct(e.idxRet)},${pct(ex)},\"${e.rules}\"")
            }
        }
    }
}
