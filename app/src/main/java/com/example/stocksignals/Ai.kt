package com.example.stocksignals

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Calls the Claude API directly from the phone with the user's own key (personal use only). */
object Ai {
    const val SYSTEM = "You are a careful stock-analysis assistant inside a personal trading-signals app. " +
        "Use ONLY the data in CURRENT DATA for facts about this stock; if something is not in the data, say what is missing. " +
        "Explain in plain, simple language for a non-expert. Never promise returns and never say a stock will definitely rise or fall. " +
        "Always mention the main risks. You are not a financial advisor. Keep answers under 180 words unless asked for more."

    private const val NEWS_SYSTEM = "You score news sentiment for one stock over the next days to weeks. " +
        "Reply with ONLY a JSON object like {\"score\": 0, \"summary\": \"one short sentence\"}. " +
        "score is an integer from -2 (clearly very negative for this company) to 2 (clearly very positive); " +
        "use 0 for neutral, mixed or unrelated headlines. Ignore headlines that are not about this company."

    private fun post(key: String, model: String, system: String, msgs: List<Pair<String, String>>, maxTokens: Int): String {
        val arr = JSONArray()
        msgs.forEach { arr.put(JSONObject().put("role", it.first).put("content", it.second)) }
        val body = JSONObject().put("model", model).put("max_tokens", maxTokens).put("system", system).put("messages", arr)
        val conn = (URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"; doOutput = true
            setRequestProperty("content-type", "application/json")
            setRequestProperty("x-api-key", key)
            setRequestProperty("anthropic-version", "2023-06-01")
            connectTimeout = 15_000; readTimeout = 60_000
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) {
                error(runCatching { JSONObject(txt).getJSONObject("error").getString("message") }.getOrDefault("HTTP $code"))
            }
            val content = JSONObject(txt).getJSONArray("content")
            val sb = StringBuilder()
            for (i in 0 until content.length()) {
                val b = content.getJSONObject(i)
                if (b.optString("type") == "text") sb.append(b.getString("text"))
            }
            return sb.toString()
        } finally {
            conn.disconnect()
        }
    }

    suspend fun chat(key: String, model: String, system: String, msgs: List<Pair<String, String>>): String =
        withContext(Dispatchers.IO) { post(key, model, system, msgs, 700) }

    /** AI-scored headlines. Returns null on any failure so the caller falls back to the keyword score. */
    suspend fun newsSentiment(key: String, model: String, ticker: String, titles: List<String>): Reason? =
        withContext(Dispatchers.IO) {
            try {
                val user = "Ticker: $ticker\nHeadlines:\n" + titles.take(10).joinToString("\n") { "- $it" }
                val txt = post(key, model, NEWS_SYSTEM, listOf("user" to user), 200)
                val j = JSONObject(txt.substring(txt.indexOf('{'), txt.lastIndexOf('}') + 1))
                val s = j.getInt("score")
                val v = if (s >= 2) 1 else if (s <= -2) -1 else 0
                Reason("News (AI)", v, j.optString("summary", "AI-scored headlines") + " (AI score $s of ±2)", "NEWS")
            } catch (e: Exception) { null }
        }
}

fun snapshotText(ticker: String, a: Analysis, headlines: List<String>, pos: Position?): String = buildString {
    appendLine("Stock: $ticker. Price ${"%.2f".format(a.last)} (${"%+.2f".format(a.chg)}% today).")
    appendLine("App decision: ${a.action}. Total score ${a.total}." + (a.note?.let { " Note: $it" } ?: ""))
    appendLine("Score parts (value: name, note):")
    a.reasons.forEach { appendLine("- ${it.value}: ${it.name}, ${it.note}") }
    appendLine("Safety filters:")
    a.filters.forEach { appendLine("- $it") }
    a.warnings.forEach { appendLine("Warning: $it") }
    appendLine("Risk plan: stop for a new buy ${"%.2f".format(a.stopNew)}, trailing stop for holders ${"%.2f".format(a.trail)}, " +
        "target ${"%.2f".format(a.target)}, reward-to-risk ${"%.1f".format(a.rr)}, typical daily range (ATR) ${"%.2f".format(a.atr)}.")
    if (pos != null) appendLine("The user holds ${pos.shares.toLong()} shares bought at ${pos.entry}.")
    if (headlines.isNotEmpty()) { appendLine("Recent headlines:"); headlines.take(8).forEach { appendLine("- $it") } }
}
