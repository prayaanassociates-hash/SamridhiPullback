package com.example.stocksignals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.max
import kotlin.math.sqrt

/**
 * One paper trade of the fixed pullback rule.
 * sigDay = the day of the last candle when the signal appeared. The entry is the NEXT candle's open,
 * filled in by settle() once that candle exists, exactly as in the backtest.
 */
data class PbEntry(
    val sigDay: Long, val t: String, val sigPx: Double, val ratio: Double,
    val entryDay: Long? = null, val entryPx: Double? = null,
    val closed: Boolean = false, val exitDay: Long? = null, val exitPx: Double? = null,
    val reason: String = "", val ret: Double? = null, val idxRet: Double? = null
)

/**
 * Paper-only forward test of ONE fixed rule (never tuned, never reweighted):
 *   signal : 50-day average above 200-day average, close above 200-day average, close 3%+ below 20-day average
 *   entry  : next trading day's open
 *   exit   : open after the 42nd trading day held, or after a close 8% below the highest close since entry
 *   limits : at most 5 open trades; stocks ranked by deepest dip first
 *   costs  : 0.2% per side
 * Tested before on 2016-2021 (tuning years), 2022 onwards and 2009-2015. It never beat holding a basket of
 * the same stocks, so this is evidence gathering only, not advice.
 */
object PullbackTest {
    private val mutex = Mutex()
    const val MAX_OPEN = 5
    const val HOLD_DAYS = 42
    const val TRAIL = 0.08
    const val COST = 0.002
    const val DIP = 0.03
    private fun today() = System.currentTimeMillis() / 86_400_000L

    const val RULES = "Pullback: 50-day avg above 200-day avg, price 3%+ below 20-day avg. Buy next open, " +
        "sell after 42 trading days or an 8% fall from the peak close. Max 5 open. Costs 0.2% per side."

    const val START_CAPITAL = 100_000.0

    /** Drops today's still-forming daily candle (NSE closes 15:30 IST) so signals use finished closes only. */
    private fun completeCandles(cs: List<Candle>): List<Candle> {
        if (cs.isEmpty()) return cs
        val ist = System.currentTimeMillis() + 19_800_000L
        val istDay = ist / 86_400_000L
        val minutes = ((ist % 86_400_000L) / 60_000L).toInt()
        return if (cs.last().t / 86_400L == istDay && minutes < 945) cs.dropLast(1) else cs
    }

    /** Background check about every 6 hours, independent of the alerts switch. */
    fun schedule(ctx: Context, on: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        if (on) {
            val req = PeriodicWorkRequestBuilder<PullbackWorker>(6, TimeUnit.HOURS)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            wm.enqueueUniquePeriodicWork("pullback", ExistingPeriodicWorkPolicy.KEEP, req)
        } else wm.cancelUniqueWork("pullback")
    }

    /** Paper account: each trade gets 1/5 of the account value (open trades counted at cost). No leverage. */
    data class Account(val start: Double, val realized: Double, val value: Double, val open: Int)
    data class Fill(val amount: Double, val shares: Int, val pnl: Double?)

    fun account(list: List<PbEntry>): Pair<Account, Map<String, Fill>> {
        val trades = list.filter { it.entryPx != null && it.entryDay != null }.sortedBy { it.entryDay }
        val fills = LinkedHashMap<String, Fill>(); val allocs = ArrayList<Pair<PbEntry, Double>>()
        for (e in trades) {
            val ed = e.entryDay!!
            val doneBefore = allocs.filter { (x, a) -> x.closed && (x.exitDay ?: Long.MAX_VALUE) <= ed }
            val realizedBefore = doneBefore.sumOf { (x, a) -> a * (x.ret ?: 0.0) }
            val equity = START_CAPITAL + realizedBefore
            val openAmt = allocs.filter { (x, _) -> !(x.closed && (x.exitDay ?: Long.MAX_VALUE) <= ed) }.sumOf { it.second }
            val amount = minOf(equity - openAmt, equity / MAX_OPEN).coerceAtLeast(0.0)
            val shares = (amount / (e.entryPx!! * (1 + COST))).toInt()
            val used = shares * e.entryPx * (1 + COST)
            allocs.add(e to used)
            fills["${e.t}|${e.sigDay}"] = Fill(used, shares, if (e.closed && e.ret != null) used * e.ret else null)
        }
        val realized = fills.values.sumOf { it.pnl ?: 0.0 }
        return Account(START_CAPITAL, realized, START_CAPITAL + realized, trades.count { !it.closed }) to fills
    }

    suspend fun record(store: Store): Int = mutex.withLock {
        if (!store.pbOn) return@withLock 0
        if (store.pbStart == 0L) { store.pbStart = today(); store.pbUniverse = NIFTY50.split(",").filter { it.isNotBlank() } }
        val day = today(); val list = store.pullback.toMutableList()
        val open = list.count { !it.closed }
        val slots = (MAX_OPEN - open).coerceAtLeast(0)
        val skippedBefore = store.pbSkips
        val found = ArrayList<PbEntry>()
        for (t in store.pbUniverse) {
            if (list.any { it.t == t && !it.closed }) continue
            try {
                val cs = completeCandles(Repo.candles(t, 120_000))
                if (cs.size < 210) continue
                val sigDay = cs.last().t / 86_400L
                if (sigDay < day - 4) continue                       // stale data: skip
                if (list.any { it.t == t && it.sigDay == sigDay }) continue
                if (skippedBefore.any { it.t == t && it.sigDay == sigDay }) continue
                val c = DoubleArray(cs.size) { cs[it].c }
                val i = c.size - 1
                val s20 = sma(c, 20)[i]; val s50 = sma(c, 50)[i]; val s200 = sma(c, 200)[i]
                if (s20.isNaN() || s50.isNaN() || s200.isNaN()) continue
                if (s50 > s200 && c[i] > s200 && c[i] <= s20 * (1 - DIP)) found.add(PbEntry(sigDay, t, c[i], c[i] / s20))
            } catch (e: Exception) { }
        }
        val ranked = found.sortedBy { it.ratio }
        val picks = ranked.take(slots)
        val left = ranked.drop(slots)
        if (left.isNotEmpty())
            store.pbSkips = skippedBefore + left.map { PbSkip(it.sigDay, it.t, it.ratio, "all $MAX_OPEN slots were taken") }
        if (picks.isNotEmpty()) store.pullback = list + picks
        picks.size
    }

    suspend fun settle(store: Store) = mutex.withLock {
        val out = store.pullback.map { e ->
            if (e.closed) e else try { settleOne(e) ?: e } catch (ex: Exception) { e }
        }
        store.pullback = out
        try { snapshot(store, out) } catch (e: Exception) { }
    }

    /** One snapshot per day: account value at the latest prices (open trades marked, after exit costs) and the NIFTY. */
    private suspend fun snapshot(store: Store, list: List<PbEntry>) {
        if (store.pbStart == 0L) return
        val (acct, fills) = account(list)
        var unreal = 0.0
        for (e in list) {
            if (e.closed || e.entryPx == null) continue
            val f = fills["${e.t}|${e.sigDay}"] ?: continue
            val last = try { Repo.candles(e.t, 300_000).last().c } catch (x: Exception) { continue }
            unreal += f.shares * (last * (1 - COST) - e.entryPx * (1 + COST))
        }
        val nifty = try { Repo.candles("^NSEI", 600_000).last().c } catch (x: Exception) { null }
        val day = today()
        store.pbSnaps = store.pbSnaps.filter { it.day != day } + PbSnap(day, acct.value + unreal, nifty)
    }

    data class CurveStats(val accountRet: Double, val niftyRet: Double?, val worstFall: Double, val checkedDays: Int)

    fun curve(snaps: List<PbSnap>): CurveStats? {
        if (snaps.isEmpty()) return null
        var peak = START_CAPITAL; var worst = 0.0
        for (s in snaps) { peak = max(peak, s.value); worst = minOf(worst, s.value / peak - 1) }
        val n0 = snaps.firstOrNull { it.nifty != null }?.nifty; val n1 = snaps.lastOrNull { it.nifty != null }?.nifty
        val nr = if (n0 != null && n1 != null && n0 > 0) n1 / n0 - 1 else null
        return CurveStats(snaps.last().value / START_CAPITAL - 1, nr, worst, snaps.size)
    }

    fun skipsCsv(list: List<PbSkip>): String = buildString {
        appendLine("signal_date,stock,dip_ratio_to_20day_avg,why_not_traded")
        list.forEach { appendLine("${date(it.sigDay)},${it.t},${"%.4f".format(it.ratio)},${it.why}") }
    }

    fun snapsCsv(list: List<PbSnap>): String = buildString {
        appendLine("date,account_value,nifty_close")
        list.forEach { appendLine("${date(it.day)},${"%.2f".format(it.value)},${it.nifty?.let { n -> "%.2f".format(n) } ?: ""}") }
    }

    fun monthKey(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

    private suspend fun settleOne(e: PbEntry): PbEntry? {
        val cs = Repo.candles(e.t, 300_000)
        val i0 = cs.indexOfLast { it.t / 86_400L <= e.sigDay }
        if (i0 < 0 || i0 + 1 >= cs.size) return null                   // entry candle not here yet
        val ei = i0 + 1
        val entryPx = cs[ei].o
        var peak = entryPx; var exitIdx = -1; var reason = ""
        for (k in ei until cs.size) {
            peak = max(peak, cs[k].c)
            val held = k - ei + 1
            val timeUp = held >= HOLD_DAYS; val trailHit = cs[k].c < peak * (1 - TRAIL)
            if (timeUp || trailHit) {
                if (k + 1 < cs.size) { exitIdx = k + 1; reason = if (trailHit) "stop" else "time" }
                break                                                  // exit candle not here yet: stay open
            }
        }
        if (exitIdx < 0) return e.copy(entryDay = cs[ei].t / 86_400L, entryPx = entryPx)
        val exitPx = cs[exitIdx].o
        val eDay = cs[ei].t / 86_400L; val xDay = cs[exitIdx].t / 86_400L
        val idx = try { Repo.candles(Api.marketSymbol(e.t), 600_000) } catch (x: Exception) { null }
        var ir: Double? = null
        if (idx != null) {
            val j0 = idx.indexOfLast { it.t / 86_400L <= eDay }
            val j1 = idx.indexOfLast { it.t / 86_400L <= xDay }
            if (j0 >= 0 && j1 > j0) ir = idx[j1].o / idx[j0].o - 1
        }
        val ret = exitPx * (1 - COST) / (entryPx * (1 + COST)) - 1
        return e.copy(entryDay = eDay, entryPx = entryPx, closed = true, exitDay = xDay, exitPx = exitPx,
            reason = reason, ret = ret, idxRet = ir)
    }

    fun stats(list: List<PbEntry>): FwdStats? {
        val l = list.filter { it.closed && it.ret != null && it.idxRet != null }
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

    private fun date(d: Long?) = if (d == null) "" else SimpleDateFormat("yyyy-MM-dd", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(d * 86_400_000L))

    fun csv(list: List<PbEntry>): String = buildString {
        fun pct(v: Double?) = if (v == null) "" else "%.2f".format(v * 100)
        appendLine("signal_date,stock,entry_date,entry_price,status,exit_date,exit_price,exit_reason,result_after_costs_pct,index_pct,excess_pct")
        list.forEach { e ->
            val ex = if (e.ret != null && e.idxRet != null) e.ret - e.idxRet else null
            appendLine("${date(e.sigDay)},${e.t},${date(e.entryDay)},${e.entryPx?.let { "%.2f".format(it) } ?: ""}," +
                "${if (e.closed) "closed" else "open"},${date(e.exitDay)},${e.exitPx?.let { "%.2f".format(it) } ?: ""}," +
                "${e.reason},${pct(e.ret)},${pct(e.idxRet)},${pct(ex)}")
        }
    }
}


class PullbackWorker(ctx: Context, wp: WorkerParameters) : CoroutineWorker(ctx, wp) {
    override suspend fun doWork(): ListenableWorker.Result {
        val st = Store(applicationContext)
        try {
            val added = PullbackTest.record(st)
            PullbackTest.settle(st)
            if (added > 0) Alerts.notify(applicationContext, 300, "Paper trade recorded",
                "$added new pullback paper buy(s). Bought at the next open. Paper only.")
            val month = PullbackTest.monthKey()
            val old = System.currentTimeMillis() / 86_400_000L - st.pbStart >= 28
            if (st.pbStart > 0 && old && st.pullback.isNotEmpty() && st.lastAction("pbremind") != month && st.lastAction("pbcopied") != month) {
                st.setLastAction("pbremind", month)
                Alerts.notify(applicationContext, 301, "Back up your paper log",
                    "Open Insights > Forward test > Pullback rule and tap the Copy buttons. Paste into a note or sheet.")
            }
        } catch (e: Exception) { }
        return ListenableWorker.Result.success()
    }
}

private fun pbDay(d: Long): String =
    SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(d * 86_400_000L))

/** Shown at the bottom of the Forward test screen. */
@Composable
fun PullbackSection(store: Store) {
    val clip = LocalClipboardManager.current
    val ctx = LocalContext.current
    var list by remember { mutableStateOf(store.pullback) }
    var skips by remember { mutableStateOf(store.pbSkips) }
    var snaps by remember { mutableStateOf(store.pbSnaps) }
    var on by remember { mutableStateOf(store.pbOn) }
    var confirm by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try { PullbackTest.record(store); PullbackTest.settle(store) } catch (e: Exception) { }
        list = store.pullback; skips = store.pbSkips; snaps = store.pbSnaps
    }
    val st = PullbackTest.stats(list)
    val cv = PullbackTest.curve(snaps)
    val (acct, fills) = PullbackTest.account(list)
    val daysRun = if (store.pbStart > 0) System.currentTimeMillis() / 86_400_000L - store.pbStart else 0L

    Text("Pullback rule (paper only)", fontSize = 20.sp, fontWeight = FontWeight.Bold)
    Muted(PullbackTest.RULES, 12)
    Muted("This rule is fixed and is never retuned. In past tests it made money per trade but did not beat simply " +
        "holding a basket of the same stocks, and its worst falls were deeper. Treat it as evidence gathering, not advice.", 11)
    GCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (store.pbStart > 0) Muted("Running for $daysRun days · ${list.count { it.closed }} finished, ${list.count { !it.closed }} open · " +
                "stocks: Nifty 50 list", 12)
            else Muted("Starts the first time the app opens.", 12)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Record new signals", Modifier.weight(1f), fontSize = 14.sp)
                Switch(checked = on, onCheckedChange = { on = it; store.pbOn = it; PullbackTest.schedule(ctx, it) })
            }
        }
    }
    GCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Paper account (automatic)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            StatGrid(listOf(
                "Started with" to "₹${f2(acct.start)}",
                "Value now" to "₹${f2(acct.value)}",
                "Profit/loss (closed)" to "${if (acct.realized >= 0) "+" else ""}₹${f2(acct.realized)}",
                "Open trades" to "${acct.open}"
            ) + (if (cv == null) emptyList() else listOf(
                "Value at latest prices" to "₹${f2(snaps.last().value)}",
                "Worst fall so far" to pc(cv.worstFall),
                "Account since start" to "${if (cv.accountRet >= 0) "+" else ""}${pc(cv.accountRet)}",
                "NIFTY since start" to (cv.niftyRet?.let { "${if (it >= 0) "+" else ""}${pc(it)}" } ?: "n/a")
            )))
            if (cv != null) Muted("Checked on ${cv.checkedDays} separate days in $daysRun days. Gaps mean the app did not run those days.", 11)
            Muted("Fully automatic: it spots the signal, buys at the next open, and sells by the rule, with no taps from you. " +
                "Each trade uses 1/5 of the account. Open trades are counted at cost. Fake money, real prices.", 11)
        }
    }
    GCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Results so far", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (st == null) Muted("No finished trades yet. A trade finishes about 42 trading days after entry, or sooner if the 8% trailing stop is hit.", 13)
            else {
                StatGrid(listOf(
                    "Finished trades" to "${st.n}", "Win rate" to pc(st.win), "Average result" to pc(st.avg),
                    "NIFTY, same days" to pc(st.avgIdx),
                    "Average vs NIFTY" to "${if (st.excess >= 0) "+" else ""}${pc(st.excess)}",
                    "Beat NIFTY" to pc(st.beat), "Worst trade" to pc(st.worst)
                ))
                val lo = st.lo; val hi = st.hi
                if (lo != null && hi != null) Muted("95% range for the average vs NIFTY: ${pc(lo)} to ${pc(hi)}", 12)
                val verdict = when {
                    st.n < 30 || daysRun < 180 -> "Too early to conclude. Aim for 30+ finished trades over 6 to 12 months."
                    lo != null && lo > 0 -> "So far it has beaten NIFTY by more than luck would explain. Keep testing before using real money."
                    hi != null && hi < 0 -> "So far it has lagged NIFTY by more than luck would explain."
                    else -> "Not conclusive: the range includes zero, so it may be luck either way."
                }
                Text(verdict, fontWeight = FontWeight.SemiBold, fontSize = 14.sp, color = Amber)
            }
            Muted("Trades overlap and move together, so the real uncertainty is larger than the range shows. Entry is the next day's open, not a guaranteed fill.", 11)
        }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = list.isNotEmpty(), onClick = {
            clip.setText(AnnotatedString(PullbackTest.csv(list))); copied = true; store.setLastAction("pbcopied", PullbackTest.monthKey())
        }) { Text("Trades CSV") }
        OutlinedButton(enabled = snaps.isNotEmpty(), onClick = {
            clip.setText(AnnotatedString(PullbackTest.snapsCsv(snaps))); copied = true; store.setLastAction("pbcopied", PullbackTest.monthKey())
        }) { Text("Daily account CSV") }
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(enabled = skips.isNotEmpty(), onClick = {
            clip.setText(AnnotatedString(PullbackTest.skipsCsv(skips))); copied = true; store.setLastAction("pbcopied", PullbackTest.monthKey())
        }) { Text("Skipped signals CSV") }
        OutlinedButton(onClick = { confirm = !confirm }) { Text("Start over") }
    }
    Muted("Everything is stored only on this phone. Copy the CSVs about once a month; a reminder appears if you forget. Uninstalling or clearing app data erases the log.", 11)
    if (copied) Muted("Copied. Paste it into a spreadsheet to study it yourself.", 12)
    if (confirm) {
        Text("This erases the pullback log only. The main forward test is not touched.", color = Red, fontSize = 13.sp)
        OutlinedButton(onClick = { store.resetPullback(); list = store.pullback; confirm = false; copied = false }) { Text("Yes, erase") }
    }
    if (skips.isNotEmpty()) {
        Text("Signals not traded: ${skips.size}", fontWeight = FontWeight.Bold, fontSize = 15.sp)
        Muted("These fired while all ${PullbackTest.MAX_OPEN} slots were taken. They are kept so you can see what the account missed.", 11)
        skips.reversed().take(10).forEach { k -> Muted("${pbDay(k.sigDay)} · ${k.t} · ${k.why}", 12) }
    }
    list.reversed().take(40).forEach { e ->
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Column(Modifier.weight(1f)) {
                Text("BUY ${e.t}" + (e.entryPx?.let { " @ ${f2(it)}" } ?: ""), fontWeight = FontWeight.SemiBold, color = Green)
                val fl = fills["${e.t}|${e.sigDay}"]
                Muted("signal ${pbDay(e.sigDay)}" + (if (e.entryPx == null) " · waiting for next open" else "") +
                    (if (fl != null) " · ${fl.shares} shares, ₹${f2(fl.amount)}" else ""), 12)
            }
            val r = e.ret
            if (!e.closed || r == null) Muted("open", 12) else Column(horizontalAlignment = Alignment.End) {
                val rs = fills["${e.t}|${e.sigDay}"]?.pnl
                Text("${if (r >= 0) "+" else ""}${pc(r)}" + (if (rs != null) " (${if (rs >= 0) "+" else ""}₹${f2(rs)})" else "") +
                    (if (e.reason == "stop") " (stop)" else ""),
                    color = if (r > 0) Green else Red, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                e.idxRet?.let { Muted("NIFTY ${if (it >= 0) "+" else ""}${pc(it)}", 11) }
            }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
    }
}
