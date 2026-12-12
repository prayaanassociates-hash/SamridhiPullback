package com.example.stocksignals

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

data class Position(val t: String, val entry: Double, val shares: Double)
data class LogEntry(val t: String, val day: Long, val act: String, val px: Double, val hz: String, val res: Double?, val votes: String = "")
data class Change(val day: Long, val kind: String, val t: String, val text: String, val undo: String, val undone: Boolean)
data class Jr(val day: Long, val t: String, val side: String, val px: Double, val qty: Double, val note: String)
data class PAlert(val t: String, val price: Double, val above: Boolean)
data class Ev(val day: Long, val title: String)
/** Pullback paper test: a signal that fired but was not traded, and a daily account snapshot. */
data class PbSkip(val sigDay: Long, val t: String, val ratio: Double, val why: String)
data class PbSnap(val day: Long, val value: Double, val nifty: Double?)

const val NIFTY50 = "RELIANCE.NS,TCS.NS,HDFCBANK.NS,ICICIBANK.NS,INFY.NS,HINDUNILVR.NS,ITC.NS,SBIN.NS,BHARTIARTL.NS," +
    "KOTAKBANK.NS,LT.NS,AXISBANK.NS,ASIANPAINT.NS,MARUTI.NS,SUNPHARMA.NS,TITAN.NS,BAJFINANCE.NS,HCLTECH.NS,NTPC.NS," +
    "ULTRACEMCO.NS,ONGC.NS,M&M.NS,POWERGRID.NS,WIPRO.NS,ADANIENT.NS,JSWSTEEL.NS,TATASTEEL.NS,COALINDIA.NS," +
    "BAJAJFINSV.NS,NESTLEIND.NS,TECHM.NS,GRASIM.NS,HINDALCO.NS,INDUSINDBK.NS,CIPLA.NS,DRREDDY.NS,EICHERMOT.NS," +
    "APOLLOHOSP.NS,BRITANNIA.NS,DIVISLAB.NS,HEROMOTOCO.NS,SBILIFE.NS,BPCL.NS,TATACONSUM.NS,ADANIPORTS.NS," +
    "HDFCLIFE.NS,BAJAJ-AUTO.NS,SHRIRAMFIN.NS,TRENT.NS"

data class JStats(val sells: Int, val wins: Int, val realized: Double, val weekRealized: Double)

/** Realized profit/loss from the journal using average cost. */
fun journalStats(list: List<Jr>): JStats {
    val avg = HashMap<String, Double>(); val qty = HashMap<String, Double>()
    var sells = 0; var wins = 0; var tot = 0.0; var wk = 0.0
    val today = System.currentTimeMillis() / 86_400_000L
    for (e in list) {
        if (e.side == "Buy") {
            val q0 = qty[e.t] ?: 0.0; val a0 = avg[e.t] ?: 0.0
            avg[e.t] = (a0 * q0 + e.px * e.qty) / (q0 + e.qty); qty[e.t] = q0 + e.qty
        } else {
            val a0 = avg[e.t]; val q0 = qty[e.t] ?: 0.0
            if (a0 != null && q0 > 0) {
                val q1 = minOf(q0, e.qty); val pnl = (e.px - a0) * q1
                sells++; if (pnl > 0) wins++
                tot += pnl; if (e.day >= today - 7) wk += pnl
                qty[e.t] = q0 - q1
            }
        }
    }
    return JStats(sells, wins, tot, wk)
}

class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("stock_signals", Context.MODE_PRIVATE)
    private fun dbl(k: String, d: Double) = sp.getString(k, null)?.toDoubleOrNull() ?: d
    private fun arr(k: String): JSONArray = try { JSONArray(sp.getString(k, "[]")) } catch (e: Exception) { JSONArray() }
    private fun <T> readList(k: String, f: (JSONObject) -> T): List<T> {
        val a = arr(k)
        return (0 until a.length()).mapNotNull { try { f(a.getJSONObject(it)) } catch (e: Exception) { null } }
    }
    private fun writeList(k: String, items: List<JSONObject>) {
        val a = JSONArray(); items.forEach { a.put(it) }
        sp.edit().putString(k, a.toString()).apply()
    }
    private fun decPos(s: String) = s.split(";").filter { it.isNotBlank() }.mapNotNull { x ->
        val a = x.split("|")
        val e = a.getOrNull(1)?.toDoubleOrNull(); val q = a.getOrNull(2)?.toDoubleOrNull()
        if (a.size == 3 && e != null && q != null) Position(a[0], e, q) else null
    }
    private fun encPos(v: List<Position>) = v.joinToString(";") { "${it.t}|${it.entry}|${it.shares}" }

    var watchlist: List<String>
        get() = sp.getString("wl", "RELIANCE.NS,TCS.NS,INFY.NS")!!.split(",").filter { it.isNotBlank() }
        set(v) { sp.edit().putString("wl", v.joinToString(",")).apply() }

    var positions: List<Position>
        get() = decPos(sp.getString("pos", "")!!)
        set(v) { sp.edit().putString("pos", encPos(v)).apply() }

    var paperPositions: List<Position>
        get() = decPos(sp.getString("ppos", "")!!)
        set(v) { sp.edit().putString("ppos", encPos(v)).apply() }
    var paperCash: Double
        get() = dbl("pcash", 100000.0)
        set(v) { sp.edit().putString("pcash", v.toString()).apply() }

    var capital: Double
        get() = dbl("cap", 100000.0)
        set(v) { sp.edit().putString("cap", v.toString()).apply() }
    var riskPct: Double
        get() = dbl("risk", 1.0)
        set(v) { sp.edit().putString("risk", v.toString()).apply() }
    /** Cost per side as a fraction (0.001 = 0.1%). */
    var cost: Double
        get() = dbl("cost", 0.001)
        set(v) { sp.edit().putString("cost", v.toString()).apply() }
    /** Pause new buys when realized losses in the last 7 days exceed this % of capital (0 = off). */
    var lossLimit: Double
        get() = dbl("losslim", 5.0)
        set(v) { sp.edit().putString("losslim", v.toString()).apply() }
    var apiKey: String
        get() = sp.getString("akey", "") ?: ""
        set(v) { sp.edit().putString("akey", v.trim()).apply() }
    var model: String
        get() = sp.getString("model", "claude-sonnet-5-5") ?: "claude-sonnet-5-5"
        set(v) { sp.edit().putString("model", v.trim().ifEmpty { "claude-sonnet-5-5" }).apply() }
    var alerts: Boolean
        get() = sp.getBoolean("alerts", false)
        set(v) { sp.edit().putBoolean("alerts", v).apply() }
    var scanList: String
        get() = sp.getString("scan", NIFTY50) ?: NIFTY50
        set(v) { sp.edit().putString("scan", v.trim().ifEmpty { NIFTY50 }).apply() }

    var signalLog: List<LogEntry>
        get() = readList("slog") { o ->
            LogEntry(o.getString("t"), o.getLong("d"), o.getString("a"), o.getDouble("p"), o.getString("h"),
                if (o.has("r")) o.getDouble("r") else null, o.optString("v", ""))
        }
        set(v) {
            writeList("slog", v.takeLast(500).map { e ->
                val o = JSONObject().put("t", e.t).put("d", e.day).put("a", e.act).put("p", e.px).put("h", e.hz).put("v", e.votes)
                e.res?.let { r -> o.put("r", r) }
                o
            })
        }

    fun logSignal(t: String, act: String, px: Double, hz: String, votes: String = "") {
        if (act == "HOLD") return
        val day = System.currentTimeMillis() / 86_400_000L
        val l = signalLog
        if (l.any { it.t == t && it.day == day && it.hz == hz }) return
        signalLog = l + LogEntry(t, day, act, px, hz, null, votes)
    }

    var journal: List<Jr>
        get() = readList("jr") { o -> Jr(o.getLong("d"), o.getString("t"), o.getString("s"), o.getDouble("p"), o.getDouble("q"), o.optString("n")) }
        set(v) {
            writeList("jr", v.takeLast(1000).map { e ->
                JSONObject().put("d", e.day).put("t", e.t).put("s", e.side).put("p", e.px).put("q", e.qty).put("n", e.note)
            })
        }

    var priceAlerts: List<PAlert>
        get() = readList("palerts") { o -> PAlert(o.getString("t"), o.getDouble("p"), o.getBoolean("a")) }
        set(v) { writeList("palerts", v.map { e -> JSONObject().put("t", e.t).put("p", e.price).put("a", e.above) }) }

    var events: List<Ev>
        get() = readList("events") { o -> Ev(o.getLong("d"), o.getString("n")) }
        set(v) { writeList("events", v.map { e -> JSONObject().put("d", e.day).put("n", e.title) }) }

    var selfCorrect: Boolean
        get() = sp.getBoolean("selfcorrect", false)
        set(v) { sp.edit().putBoolean("selfcorrect", v).apply() }

    var changes: List<Change>
        get() = readList("chg") { o -> Change(o.getLong("d"), o.getString("k"), o.getString("t"), o.getString("x"), o.getString("u"), o.getBoolean("n")) }
        set(v) {
            writeList("chg", v.takeLast(100).map { c ->
                JSONObject().put("d", c.day).put("k", c.kind).put("t", c.t).put("x", c.text).put("u", c.undo).put("n", c.undone)
            })
        }
    fun addChange(c: Change) { changes = changes + c }

    /** Per-stock tuned strictness and stop width (set by the monthly re-tune). */
    fun getOv(t: String): Pair<Int, Double>? {
        val a = (sp.getString("ov_$t", null) ?: return null).split("|")
        val th = a.getOrNull(0)?.toIntOrNull(); val sm = a.getOrNull(1)?.toDoubleOrNull()
        return if (th != null && sm != null) th to sm else null
    }
    fun setOv(t: String, th: Int, sm: Double) { sp.edit().putString("ov_$t", "$th|$sm").apply() }
    fun clearOv(t: String) { sp.edit().remove("ov_$t").apply() }
    fun lastRetune(t: String): Long = sp.getLong("rt_$t", 0L)
    fun setLastRetune(t: String, d: Long) { sp.edit().putLong("rt_$t", d).apply() }
    var disabled: Set<String>
        get() = (sp.getString("dis", "") ?: "").split(",").filter { it.isNotBlank() }.toSet()
        set(v) { sp.edit().putString("dis", v.joinToString(",")).apply() }

    var forward: List<FwdEntry>
        get() = readList("fwd") { o ->
            FwdEntry(o.getLong("d"), o.getString("t"), o.getString("a"), o.getDouble("p"), o.getDouble("s"), o.getLong("x"),
                o.getString("h"), o.optString("r"), o.getBoolean("c"),
                if (o.has("ep")) o.getDouble("ep") else null, o.optString("rs"),
                if (o.has("rt")) o.getDouble("rt") else null, if (o.has("ix")) o.getDouble("ix") else null)
        }
        set(v) {
            writeList("fwd", v.map { e ->
                val o = JSONObject().put("d", e.day).put("t", e.t).put("a", e.act).put("p", e.px).put("s", e.stop)
                    .put("x", e.exitDay).put("h", e.hz).put("r", e.rules).put("c", e.closed).put("rs", e.reason)
                e.exitPx?.let { o.put("ep", it) }; e.ret?.let { o.put("rt", it) }; e.idxRet?.let { o.put("ix", it) }
                o
            })
        }
    var ftOn: Boolean
        get() = sp.getBoolean("fton", true)
        set(v) { sp.edit().putBoolean("fton", v).apply() }
    var ftStart: Long
        get() = sp.getLong("ftstart", 0L)
        set(v) { sp.edit().putLong("ftstart", v).apply() }
    var ftUniverse: List<String>
        get() = (sp.getString("ftuni", "") ?: "").split(",").filter { it.isNotBlank() }
        set(v) { sp.edit().putString("ftuni", v.joinToString(",")).apply() }
    var ftParams: Params?
        get() {
            val a = (sp.getString("ftp", null) ?: return null).split("|")
            val hz = runCatching { Horizon.valueOf(a[0]) }.getOrNull() ?: return null
            val th = a.getOrNull(1)?.toIntOrNull(); val sm = a.getOrNull(2)?.toDoubleOrNull()
            return if (th != null && sm != null) Params(hz, th, sm) else null
        }
        set(v) { sp.edit().putString("ftp", if (v == null) null else "${v.hz.name}|${v.threshold}|${v.stopMult}").apply() }
    fun resetForward() { forward = emptyList(); ftParams = null; ftStart = 0L; ftUniverse = emptyList() }

    /** Paper-only pullback rule log (see PullbackTest.kt). */
    var pullback: List<PbEntry>
        get() = readList("pb") { o ->
            PbEntry(o.getLong("sd"), o.getString("t"), o.getDouble("sp"), o.getDouble("rt"),
                if (o.has("ed")) o.getLong("ed") else null, if (o.has("ep")) o.getDouble("ep") else null,
                o.getBoolean("c"), if (o.has("xd")) o.getLong("xd") else null, if (o.has("xp")) o.getDouble("xp") else null,
                o.optString("rs"), if (o.has("rr")) o.getDouble("rr") else null, if (o.has("ix")) o.getDouble("ix") else null)
        }
        set(v) {
            writeList("pb", v.map { e ->
                val o = JSONObject().put("sd", e.sigDay).put("t", e.t).put("sp", e.sigPx).put("rt", e.ratio)
                    .put("c", e.closed).put("rs", e.reason)
                e.entryDay?.let { o.put("ed", it) }; e.entryPx?.let { o.put("ep", it) }
                e.exitDay?.let { o.put("xd", it) }; e.exitPx?.let { o.put("xp", it) }
                e.ret?.let { o.put("rr", it) }; e.idxRet?.let { o.put("ix", it) }
                o
            })
        }
    var pbOn: Boolean
        get() = sp.getBoolean("pbon", true)
        set(v) { sp.edit().putBoolean("pbon", v).apply() }
    var pbStart: Long
        get() = sp.getLong("pbstart", 0L)
        set(v) { sp.edit().putLong("pbstart", v).apply() }
    var pbUniverse: List<String>
        get() = (sp.getString("pbuni", "") ?: "").split(",").filter { it.isNotBlank() }
        set(v) { sp.edit().putString("pbuni", v.joinToString(",")).apply() }
    var pbSkips: List<PbSkip>
        get() = readList("pbskip") { o -> PbSkip(o.getLong("sd"), o.getString("t"), o.getDouble("rt"), o.optString("w")) }
        set(v) { writeList("pbskip", v.takeLast(1000).map { e -> JSONObject().put("sd", e.sigDay).put("t", e.t).put("rt", e.ratio).put("w", e.why) }) }
    var pbSnaps: List<PbSnap>
        get() = readList("pbsnap") { o -> PbSnap(o.getLong("d"), o.getDouble("v"), if (o.has("n")) o.getDouble("n") else null) }
        set(v) { writeList("pbsnap", v.map { e -> JSONObject().put("d", e.day).put("v", e.value).also { o -> e.nifty?.let { n -> o.put("n", n) } } }) }
    fun resetPullback() { pullback = emptyList(); pbStart = 0L; pbUniverse = emptyList(); pbSkips = emptyList(); pbSnaps = emptyList() }

    fun params() = Params(
        runCatching { Horizon.valueOf(sp.getString("hz", "MONTH")!!) }.getOrDefault(Horizon.MONTH),
        sp.getInt("th", 2), dbl("sm", 2.0)
    )
    fun saveParams(p: Params) {
        sp.edit().putString("hz", p.hz.name).putInt("th", p.threshold).putString("sm", p.stopMult.toString()).apply()
    }

    fun lastAction(k: String) = sp.getString("la_$k", "") ?: ""
    fun setLastAction(k: String, v: String) { sp.edit().putString("la_$k", v).apply() }
}
