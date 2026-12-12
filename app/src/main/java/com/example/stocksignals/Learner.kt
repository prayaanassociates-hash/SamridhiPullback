package com.example.stocksignals

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

val CHECK_LABELS = linkedMapOf(
    "TREND" to "Trend", "MACD" to "Momentum (MACD)", "RSI" to "RSI", "BOLL" to "Bollinger bands",
    "RET" to "Recent return", "VOL" to "Volume", "MKT" to "Market index", "SECTOR" to "Sector",
    "FUND" to "Fundamentals", "NEWS" to "News", "ML" to "ML model"
)

data class CheckStat(val key: String, val n: Int, val right: Int) {
    val rate: Double get() = if (n == 0) 0.0 else right.toDouble() / n
}
data class Wt(val key: String, val w: Double, val n: Int, val right: Int)
data class WeightInfo(val map: Map<String, Double>, val details: List<Wt>, val scope: String)

/** Learns from the saved signal log. Every change is capped, needs enough results, is logged, and can be undone. */
object Learner {
    const val REVIEW_SYSTEM = Ai.SYSTEM + " You are doing a post-mortem on a past stock signal that turned out wrong. " +
        "Use ONLY the facts given. Say which facts point to likely causes (for example a market-wide fall, one large " +
        "single-day move, or a weak check that voted), and clearly say what you cannot know (such as news on that day). " +
        "Give 2 to 4 short bullet points and one suggestion about what to watch for next time."

    @Volatile private var lastEvalAt = 0L

    fun parseVotes(s: String): Map<String, Int> = s.split(",").mapNotNull { p ->
        val a = p.split(":"); val v = a.getOrNull(1)?.toIntOrNull()
        if (a.size == 2 && v != null) a[0] to v else null
    }.toMap()

    fun right(e: LogEntry): Boolean = if (e.act == "BUY") e.res!! > 0 else e.res!! < 0

    /** Fills in the result of every saved signal whose timeline has passed. */
    suspend fun evaluate(store: Store, force: Boolean = false): List<LogEntry> {
        val now = System.currentTimeMillis()
        if (!force && now - lastEvalAt < 600_000) return store.signalLog
        lastEvalAt = now
        val today = now / 86_400_000L
        val updated = ArrayList<LogEntry>()
        for (e in store.signalLog) {
            if (e.res != null) { updated.add(e); continue }
            val hz = runCatching { Horizon.valueOf(e.hz) }.getOrDefault(Horizon.MONTH); val d = Ml.days(hz)
            var res: Double? = null
            if (today - e.day >= d * 7 / 5 + 1) {
                try {
                    val cs = Repo.candles(e.t, 300_000)
                    val i0 = cs.indexOfLast { it.t / 86_400L <= e.day }
                    if (i0 >= 0 && i0 + d < cs.size) res = cs[i0 + d].c / e.px - 1
                } catch (ex: Exception) { }
            }
            updated.add(e.copy(res = res))
        }
        val extra = store.signalLog.filter { f -> updated.none { it.t == f.t && it.day == f.day && it.hz == f.hz } }
        store.signalLog = updated + extra
        return store.signalLog
    }

    fun checkStats(entries: List<LogEntry>): List<CheckStat> {
        val n = HashMap<String, Int>(); val r = HashMap<String, Int>()
        for (e in entries) {
            val res = e.res ?: continue
            for ((k, v) in parseVotes(e.votes)) {
                if (v == 0) continue
                n[k] = (n[k] ?: 0) + 1
                if ((v > 0 && res > 0) || (v < 0 && res < 0)) r[k] = (r[k] ?: 0) + 1
            }
        }
        return CHECK_LABELS.keys.mapNotNull { k -> val c = n[k]; if (c == null) null else CheckStat(k, c, r[k] ?: 0) }
    }

    /** Check weights from the record: this stock if it has 20+ results, else all stocks if 30+. Each check needs 15+ votes. */
    fun learn(store: Store, ticker: String): WeightInfo {
        val none = WeightInfo(emptyMap(), emptyList(), "")
        if (!store.selfCorrect) return none
        val done = store.signalLog.filter { it.res != null }
        val mine = done.filter { it.t == ticker }
        val pool: List<LogEntry>; val scope: String
        if (mine.size >= 20) { pool = mine; scope = ticker } else if (done.size >= 30) { pool = done; scope = "*" } else return none
        val dis = store.disabled
        val map = HashMap<String, Double>(); val det = ArrayList<Wt>()
        for (c in checkStats(pool)) {
            if (c.n < 15 || "$scope|${c.key}" in dis) continue
            val w = (1.0 + (c.rate - 0.5) * 4).coerceIn(0.5, 1.5)
            if (abs(w - 1.0) < 0.1) continue
            map[c.key] = w; det.add(Wt(c.key, w, c.n, c.right))
        }
        return WeightInfo(map, det, scope)
    }

    fun logWeightChanges(store: Store, info: WeightInfo, ticker: String) {
        val day = System.currentTimeMillis() / 86_400_000L
        for (d in info.details) {
            val id = "${info.scope}|${d.key}"
            val last = store.lastAction("lw_$id").toDoubleOrNull() ?: 1.0
            if (abs(d.w - last) >= 0.2) {
                store.setLastAction("lw_$id", d.w.toString())
                val where = if (info.scope == "*") "all your stocks" else info.scope
                store.addChange(Change(day, "WEIGHT", where,
                    "${CHECK_LABELS[d.key] ?: d.key} now counts ${"%.1f".format(d.w)}× on $where: it was right ${d.right} of ${d.n} times.",
                    "W|$id", false))
            }
        }
    }

    /** Hits among the last 10 checked signals on this stock (needs 5+). */
    fun recentRecord(store: Store, ticker: String): Pair<Int, Int>? {
        if (!store.selfCorrect || "disc|$ticker" in store.disabled) return null
        val l = store.signalLog.filter { it.t == ticker && it.res != null }.takeLast(10)
        if (l.size < 5) return null
        return l.count { right(it) } to l.size
    }

    fun logRecord(store: Store, ticker: String, rec: Pair<Int, Int>?) {
        val poor = rec != null && rec.second >= 5 && rec.first.toDouble() / rec.second < 0.4
        val state = store.lastAction("disc_$ticker")
        if (poor && state != "poor") {
            store.setLastAction("disc_$ticker", "poor")
            store.addChange(Change(System.currentTimeMillis() / 86_400_000L, "CONF", ticker,
                "Confidence on $ticker lowered: only ${rec!!.first} of the last ${rec.second} signals were right.", "C|$ticker", false))
        } else if (!poor && state == "poor") store.setLastAction("disc_$ticker", "ok")
    }

    /** Once a month per stock: look for better strictness / stop width, and apply only if it wins on unseen data. */
    suspend fun maybeRetune(store: Store, ticker: String, cs: List<Candle>, base: Params): Boolean {
        if (!store.selfCorrect || cs.size < 250) return false
        val day = System.currentTimeMillis() / 86_400_000L
        if (day - store.lastRetune(ticker) < 30) return false
        store.setLastRetune(ticker, day)
        val ov = store.getOv(ticker)
        val cur = base.copy(threshold = ov?.first ?: base.threshold, stopMult = ov?.second ?: base.stopMult, weights = emptyMap())
        val r = withContext(Dispatchers.Default) { retune(cs, cur, store.cost) } ?: return false
        val changed = r.best.threshold != cur.threshold || r.best.stopMult != cur.stopMult
        if (changed && r.newTest > r.curTest + 0.02 && r.newTrades >= 2) {
            val prev = if (ov == null) "none" else "${ov.first}|${ov.second}"
            store.setOv(ticker, r.best.threshold, r.best.stopMult)
            store.addChange(Change(day, "RETUNE", ticker,
                "Re-tuned $ticker: strictness ±${r.best.threshold}, stop ${r.best.stopMult}× the daily range. On the last 30% of history " +
                    "(not used to choose) it returned ${pc(r.newTest)} vs ${pc(r.curTest)} with the old settings.", "RET|$ticker|$prev", false))
            return true
        }
        store.addChange(Change(day, "KEEP", ticker,
            "Checked settings for $ticker: nothing beat the current ones on unseen data, so nothing changed.", "", false))
        return false
    }

    fun undo(store: Store, c: Change) {
        val p = c.undo.split("|")
        when (p.getOrNull(0)) {
            "RET" -> {
                val t = p.getOrNull(1) ?: return
                val th = p.getOrNull(2)?.toIntOrNull(); val sm = p.getOrNull(3)?.toDoubleOrNull()
                if (th != null && sm != null) store.setOv(t, th, sm) else store.clearOv(t)
            }
            "W" -> store.disabled = store.disabled + c.undo.removePrefix("W|")
            "C" -> store.disabled = store.disabled + "disc|${p.getOrNull(1)}"
        }
        store.changes = store.changes.map { if (it == c) it.copy(undone = true) else it }
    }

    fun reviewFacts(e: LogEntry, cs: List<Candle>, idx: List<Candle>?): String {
        val hz = runCatching { Horizon.valueOf(e.hz) }.getOrDefault(Horizon.MONTH); val d = Ml.days(hz)
        val i0 = cs.indexOfLast { it.t / 86_400L <= e.day }
        if (i0 < 0 || i0 + d >= cs.size) return "Not enough price history around that date."
        val seg = cs.subList(i0, i0 + d + 1)
        val ret = seg.last().c / seg.first().c - 1
        var worst = 0.0; var worstDay = 0
        for (k in 1 until seg.size) {
            val r = seg[k].c / seg[k - 1].c - 1
            if (abs(r) > abs(worst)) { worst = r; worstDay = k }
        }
        var mk = "unavailable"
        if (idx != null) {
            val j0 = idx.indexOfLast { it.t / 86_400L <= e.day }
            if (j0 >= 0 && j0 + d < idx.size) mk = pc(idx[j0 + d].c / idx[j0].c - 1)
        }
        val date = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(e.day * 86_400_000L))
        return buildString {
            appendLine("Signal: ${e.act} ${e.t} at ${"%.2f".format(e.px)} on $date, ${e.hz.lowercase()} view ($d trading days).")
            appendLine("Result: price moved ${pc(ret)} over those $d trading days. Market index over the same period: $mk.")
            appendLine("Biggest one-day move: ${pc(worst)} on trading day $worstDay of $d.")
            appendLine("Range during the period: low ${"%.2f".format(seg.minOf { it.l })}, high ${"%.2f".format(seg.maxOf { it.h })}.")
            appendLine("Checks that voted at the time (1 bullish, -1 bearish, 0 neutral): ${e.votes.ifEmpty { "not recorded" }}")
        }
    }
}
