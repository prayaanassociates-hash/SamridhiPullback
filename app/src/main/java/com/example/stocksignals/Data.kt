package com.example.stocksignals

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.CookieHandler
import java.net.CookieManager
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

data class Candle(val t: Long, val o: Double, val h: Double, val l: Double, val c: Double, val v: Double)

data class Fundamentals(
    val pe: Double?, val earningsGrowth: Double?, val debtToEquity: Double?,
    val sector: String?, val nextEarnings: Long?, val exDividend: Long?
)

object Net {
    init { if (CookieHandler.getDefault() == null) CookieHandler.setDefault(CookieManager()) }

    fun get(url: String, ignoreStatus: Boolean = false): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            setRequestProperty("User-Agent", "Mozilla/5.0")
            setRequestProperty("Accept", "application/json,text/plain,*/*")
            connectTimeout = 10_000
            readTimeout = 10_000
        }
        try {
            val code = conn.responseCode
            if (code != 200) { if (ignoreStatus) return ""; error("HTTP $code (check the ticker)") }
            return conn.inputStream.bufferedReader().use { it.readText() }
        } finally {
            conn.disconnect()
        }
    }
}

/**
 * Yahoo Finance public endpoints (unofficial, usually delayed, may change or rate-limit).
 * To use a real-time broker feed, replace chart() and keep returning candles in ascending time order.
 */
object Api {
    private var crumb: String? = null
    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    fun marketSymbol(t: String) = if (t.endsWith(".NS") || t.endsWith(".BO")) "^NSEI" else "^GSPC"

    suspend fun chart(ticker: String): List<Candle> = withContext(Dispatchers.IO) {
        val body = Net.get("https://query1.finance.yahoo.com/v8/finance/chart/${enc(ticker)}?range=2y&interval=1d")
        val res = JSONObject(body).getJSONObject("chart").getJSONArray("result").getJSONObject(0)
        val ts = res.getJSONArray("timestamp")
        val q = res.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0)
        val o = q.getJSONArray("open"); val h = q.getJSONArray("high")
        val l = q.getJSONArray("low"); val c = q.getJSONArray("close"); val v = q.optJSONArray("volume")
        val out = ArrayList<Candle>()
        for (i in 0 until ts.length()) {
            if (c.isNull(i) || o.isNull(i) || h.isNull(i) || l.isNull(i)) continue
            val vol = if (v == null || v.isNull(i)) 0.0 else v.getDouble(i)
            out.add(Candle(ts.getLong(i), o.getDouble(i), h.getDouble(i), l.getDouble(i), c.getDouble(i), vol))
        }
        out
    }

    private fun getCrumb(): String {
        crumb?.let { return it }
        try { Net.get("https://fc.yahoo.com", ignoreStatus = true) } catch (_: Exception) {}
        val c = Net.get("https://query1.finance.yahoo.com/v1/test/getcrumb").trim()
        if (c.isEmpty() || c.contains("<")) error("no crumb")
        crumb = c
        return c
    }

    /** Returns null when Yahoo refuses or the data is unavailable; the app then skips this factor. */
    suspend fun fundamentals(t: String): Fundamentals? = withContext(Dispatchers.IO) {
        try {
            val u = "https://query1.finance.yahoo.com/v10/finance/quoteSummary/${enc(t)}" +
                "?modules=summaryDetail,financialData,assetProfile,calendarEvents&crumb=${enc(getCrumb())}"
            val r = JSONObject(Net.get(u)).getJSONObject("quoteSummary").getJSONArray("result").getJSONObject(0)
            fun raw(m: String, k: String): Double? {
                val o = r.optJSONObject(m)?.optJSONObject(k) ?: return null
                return if (o.has("raw")) o.getDouble("raw") else null
            }
            val ed = r.optJSONObject("calendarEvents")?.optJSONObject("earnings")
                ?.optJSONArray("earningsDate")?.optJSONObject(0)?.optLong("raw", 0L)
            val xd = r.optJSONObject("calendarEvents")?.optJSONObject("exDividendDate")?.optLong("raw", 0L)
            Fundamentals(
                raw("summaryDetail", "trailingPE"), raw("financialData", "earningsGrowth"),
                raw("financialData", "debtToEquity"),
                r.optJSONObject("assetProfile")?.optString("sector"), ed?.takeIf { it > 0 }, xd?.takeIf { it > 0 }
            )
        } catch (e: Exception) { crumb = null; null }
    }

    suspend fun news(t: String): List<String>? = withContext(Dispatchers.IO) {
        try {
            val body = Net.get("https://query2.finance.yahoo.com/v1/finance/search?q=${enc(t)}&newsCount=10&quotesCount=0")
            val arr = JSONObject(body).optJSONArray("news") ?: return@withContext null
            (0 until arr.length()).map { arr.getJSONObject(it).optString("title") }.filter { it.isNotBlank() }
        } catch (e: Exception) { null }
    }
}

object Repo {
    private val cache = HashMap<String, Pair<Long, List<Candle>>>()
    suspend fun candles(t: String, maxAgeMs: Long = 20_000): List<Candle> {
        val e = cache[t]
        if (e != null && System.currentTimeMillis() - e.first < maxAgeMs) return e.second
        val r = Api.chart(t)
        cache[t] = System.currentTimeMillis() to r
        return r
    }
}
