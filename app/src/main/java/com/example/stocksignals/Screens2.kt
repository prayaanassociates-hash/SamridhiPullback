@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.stocksignals

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

private fun dayText(day: Long): String =
    SimpleDateFormat("dd MMM yyyy", Locale.getDefault()).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(day * 86_400_000L))

@Composable
fun SubTabs(items: List<String>, sel: Int, onSel: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEachIndexed { i, t -> Pill(t, sel == i) { onSel(i) } }
    }
}

@Composable
fun MarketsHub(params: Params, store: Store, onOpen: (String) -> Unit) {
    var sub by rememberSaveable { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        SubTabs(listOf("Watchlist", "Scanner", "Calendar"), sub) { sub = it }
        Box(Modifier.weight(1f)) {
            when (sub) {
                0 -> WatchlistTab(params, store, onOpen)
                1 -> ScannerTab(params, store, onOpen)
                else -> CalendarTab(store)
            }
        }
    }
}

@Composable
fun PortfolioHub(params: Params, store: Store) {
    var sub by rememberSaveable { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        SubTabs(listOf("Holdings", "Paper trading", "Journal"), sub) { sub = it }
        Box(Modifier.weight(1f)) {
            when (sub) {
                0 -> PortfolioTab(params, store)
                1 -> PaperTab(store)
                else -> JournalTab(store)
            }
        }
    }
}

@Composable
fun InsightsHub(ticker: String, params: Params, onParams: (Params) -> Unit, store: Store) {
    var sub by rememberSaveable { mutableStateOf(0) }
    Column(Modifier.fillMaxSize()) {
        SubTabs(listOf("Forward test", "Backtest", "Track record"), sub) { sub = it }
        Box(Modifier.weight(1f)) {
            when (sub) {
                0 -> ForwardTab(store)
                1 -> BacktestTab(ticker, params, onParams, store)
                else -> RecordTab(store, ticker)
            }
        }
    }
}

@Composable
fun QuoteRow(t: String, q: Quick, onOpen: (String) -> Unit) {
    Row(
        Modifier.fillMaxWidth().clickable { onOpen(t) }.padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(Modifier.weight(1f)) {
            Text(t, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
            Text("${q.action} · score ${q.score}", color = actColor(q.action), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
        }
        Sparkline(q.spark, if (q.spark.last() >= q.spark.first()) Green else Red)
        Column(horizontalAlignment = Alignment.End) {
            Text(f2(q.last), fontWeight = FontWeight.SemiBold)
            Text("${"%+.2f".format(q.chg)}%", color = if (q.chg >= 0) Green else Red, fontSize = 12.sp)
        }
    }
    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
}

// ---------------- Scanner ----------------

@Composable
fun ScannerTab(params: Params, store: Store, onOpen: (String) -> Unit) {
    val scope = rememberCoroutineScope()
    var list by remember { mutableStateOf(store.scanList) }
    var text by remember { mutableStateOf(store.scanList) }
    var editing by remember { mutableStateOf(false) }
    var rows by remember { mutableStateOf<List<Pair<String, Quick>>>(emptyList()) }
    var busy by remember { mutableStateOf("") }

    fun run() {
        scope.launch {
            val syms = list.split(",").map { it.trim() }.filter { it.isNotEmpty() }
            val out = ArrayList<Pair<String, Quick>>(); var done = 0
            busy = "Scanning 0/${syms.size}…"
            for (batch in syms.chunked(6)) {
                val res = coroutineScope {
                    batch.map { s ->
                        async { try { quick(Repo.candles(s, 300_000), params)?.let { s to it } } catch (e: Exception) { null } }
                    }.awaitAll()
                }
                res.filterNotNull().forEach { out.add(it) }
                done += batch.size; busy = "Scanning $done/${syms.size}…"
            }
            rows = out
            busy = if (out.isEmpty()) "No data loaded. Check your connection." else ""
        }
    }

    Page {
        Text("Scanner", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Muted("Scans a list of stocks and shows today's best BUY and SELL candidates (price signals, ${params.hz.label} view). " +
            "The default list is the Nifty 50 and may be out of date; edit it below.", 12)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = busy.isEmpty(), onClick = { run() }) { Text("Scan now") }
            OutlinedButton(onClick = { editing = !editing }) { Text(if (editing) "Close list" else "Edit list") }
        }
        if (editing) {
            OutlinedTextField(
                value = text, onValueChange = { text = it }, label = { Text("Tickers, separated by commas") },
                modifier = Modifier.fillMaxWidth().height(140.dp)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = { store.scanList = text; list = store.scanList; editing = false }) { Text("Save") }
                OutlinedButton(onClick = { text = NIFTY50 }) { Text("Reset to Nifty 50") }
            }
        }
        if (busy.isNotEmpty()) Muted(busy, 13)
        if (rows.isNotEmpty()) {
            val buys = rows.filter { it.second.action == "BUY" }.sortedByDescending { it.second.score }.take(10)
            val sells = rows.filter { it.second.action == "SELL" }.sortedBy { it.second.score }.take(10)
            Text("Top BUY candidates", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (buys.isEmpty()) Muted("None right now.", 13)
            buys.forEach { (t, q) -> QuoteRow(t, q, onOpen) }
            Text("Top SELL / avoid", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            if (sells.isEmpty()) Muted("None right now.", 13)
            sells.forEach { (t, q) -> QuoteRow(t, q, onOpen) }
            Muted("Scanned ${rows.size} stocks. Open one for the full reading with news, fundamentals and your risk plan.", 11)
        }
        Muted("Educational tool, not financial advice.", 11)
    }
}

// ---------------- Calendar ----------------

@Composable
fun CalendarTab(store: Store) {
    var items by remember { mutableStateOf<List<Triple<Long, String, String>>>(emptyList()) }
    var custom by remember { mutableStateOf(store.events) }
    var busy by remember { mutableStateOf(true) }
    var nd by remember { mutableStateOf("") }
    var nt by remember { mutableStateOf("") }
    var err by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        val out = ArrayList<Triple<Long, String, String>>()
        for (t in (store.watchlist + store.positions.map { it.t }).distinct()) {
            val f = Api.fundamentals(t) ?: continue
            f.nextEarnings?.let { out.add(Triple(it / 86_400L, "$t results", "Earnings")) }
            f.exDividend?.let { out.add(Triple(it / 86_400L, "$t ex-dividend date", "Dividend")) }
        }
        items = out; busy = false
    }

    Page {
        Text("Event calendar", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Muted("Results and ex-dividend dates for your watchlist and holdings (when Yahoo provides them), plus events you add yourself.", 12)
        val today = System.currentTimeMillis() / 86_400_000L
        val all = (items + custom.map { Triple(it.day, it.title, "Your event") })
            .filter { it.first in today..(today + 90) }.sortedBy { it.first }
        if (busy) Muted("Loading dates…", 13)
        if (!busy && all.isEmpty()) Muted("Nothing in the next 90 days.", 13)
        all.forEach { (d, title, kind) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Column(Modifier.weight(1f)) {
                    Text(title, fontWeight = FontWeight.SemiBold)
                    Muted("$kind · ${dayText(d)}", 12)
                }
                Text(if (d == today) "today" else "in ${d - today} days", color = if (d - today <= 3) Amber else MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add your own event", fontWeight = FontWeight.Bold)
                Muted("Add things like RBI policy days or budget day. I don't guess dates I can't verify, so enter them from the official calendar.", 12)
                OutlinedTextField(value = nd, onValueChange = { nd = it }, singleLine = true, label = { Text("Date (YYYY-MM-DD)") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(value = nt, onValueChange = { nt = it }, singleLine = true, label = { Text("What happens") }, modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    val d = try {
                        SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.parse(nd.trim())?.time?.div(86_400_000L)
                    } catch (e: Exception) { null }
                    if (d == null || nt.isBlank()) err = "Enter a date like 2026-12-05 and a short name."
                    else { store.events = store.events + Ev(d, nt.trim()); custom = store.events; nd = ""; nt = ""; err = "" }
                }) { Text("Add event") }
                if (err.isNotEmpty()) Text(err, color = Red, fontSize = 13.sp)
                custom.forEach { e ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("${dayText(e.day)} · ${e.title}", Modifier.weight(1f), fontSize = 13.sp)
                        TextButton(onClick = { store.events = store.events - e; custom = store.events }) { Text("✕") }
                    }
                }
            }
        }
        Muted("Dates from Yahoo can be missing or approximate. Check the company's announcement.", 11)
    }
}

// ---------------- Paper trading ----------------

@Composable
fun PaperTab(store: Store) {
    val scope = rememberCoroutineScope()
    var cash by remember { mutableStateOf(store.paperCash) }
    var pos by remember { mutableStateOf(store.paperPositions) }
    var live by remember { mutableStateOf<Map<String, Double>>(emptyMap()) }
    var t by remember { mutableStateOf("") }
    var q by remember { mutableStateOf("") }
    var msg by remember { mutableStateOf("") }

    LaunchedEffect(pos) {
        for (p in pos) { try { live = live + (p.t to Repo.candles(p.t, 30_000).last().c) } catch (e: Exception) { } }
    }

    fun trade(buy: Boolean) {
        scope.launch {
            val sym = t.trim().uppercase(); val n = q.toDoubleOrNull()
            if (sym.isEmpty() || n == null || n <= 0) { msg = "Enter a ticker and a number of shares."; return@launch }
            try {
                val px = Repo.candles(sym, 10_000).last().c
                val old = pos.firstOrNull { it.t == sym }
                if (buy) {
                    val c = px * n * (1 + store.cost)
                    if (c > cash) { msg = "Not enough virtual cash."; return@launch }
                    val np = if (old == null) Position(sym, px, n)
                    else Position(sym, (old.entry * old.shares + px * n) / (old.shares + n), old.shares + n)
                    pos = pos.filter { it.t != sym } + np; cash -= c
                } else {
                    if (old == null || old.shares < n) { msg = "You don't hold that many shares."; return@launch }
                    cash += px * n * (1 - store.cost)
                    val rest = old.shares - n
                    pos = pos.filter { it.t != sym } + (if (rest > 0) listOf(Position(sym, old.entry, rest)) else emptyList())
                }
                store.paperCash = cash; store.paperPositions = pos
                msg = (if (buy) "Bought " else "Sold ") + "${n.toLong()} $sym at ${f2(px)} (virtual money)"
            } catch (e: Exception) { msg = "Couldn’t get a price: " + (e.message ?: "error") }
        }
    }

    Page {
        Text("Paper trading", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Muted("Practise with virtual money at the latest price. Nothing here is a real order.", 12)
        val value = cash + pos.sumOf { (live[it.t] ?: it.entry) * it.shares }
        val pl = value - 100000.0
        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Row {
                    Column(Modifier.weight(1f)) { Muted("Total value", 12); Text(f2(value), fontSize = 24.sp, fontWeight = FontWeight.ExtraBold) }
                    Column(Modifier.weight(1f)) {
                        Muted("Profit / loss", 12)
                        Text("${if (pl >= 0) "+" else ""}${f2(pl)} (${pc(pl / 100000.0)})", color = if (pl >= 0) Green else Red, fontWeight = FontWeight.Bold)
                    }
                }
                Muted("Virtual cash ${f2(cash)} · started with 1,00,000", 12)
            }
        }
        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(value = t, onValueChange = { t = it.uppercase() }, singleLine = true, label = { Text("Ticker") }, modifier = Modifier.fillMaxWidth())
                NumField("Shares", q, { q = it }, Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Button(modifier = Modifier.weight(1f), onClick = { trade(true) }) { Text("Buy") }
                    OutlinedButton(modifier = Modifier.weight(1f), onClick = { trade(false) }) { Text("Sell") }
                }
                if (msg.isNotEmpty()) Muted(msg, 13)
            }
        }
        pos.forEach { p ->
            val last = live[p.t]
            GCard(Modifier.fillMaxWidth()) {
                Row(Modifier.padding(14.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Column(Modifier.weight(1f)) {
                        Text(p.t, fontWeight = FontWeight.Bold)
                        Muted("${p.shares.toLong()} shares · avg ${f2(p.entry)}", 12)
                    }
                    if (last != null) {
                        val d = (last - p.entry) * p.shares
                        Column(horizontalAlignment = Alignment.End) {
                            Text(f2(last * p.shares), fontWeight = FontWeight.Bold)
                            Text("${if (d >= 0) "+" else ""}${f2(d)}", color = if (d >= 0) Green else Red, fontSize = 12.sp)
                        }
                    }
                }
            }
        }
        OutlinedButton(onClick = {
            cash = 100000.0; pos = emptyList(); store.paperCash = cash; store.paperPositions = pos; msg = "Reset to 1,00,000"
        }) { Text("Reset paper account") }
        Muted("Educational tool, not financial advice.", 11)
    }
}

// ---------------- Journal ----------------

@Composable
fun JournalTab(store: Store) {
    var list by remember { mutableStateOf(store.journal) }
    var t by remember { mutableStateOf("") }
    var side by remember { mutableStateOf("Buy") }
    var px by remember { mutableStateOf("") }
    var qty by remember { mutableStateOf("") }
    var note by remember { mutableStateOf("") }
    val st = journalStats(list)

    Page {
        Text("Trade journal", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                StatGrid(listOf(
                    "Closed trades" to "${st.sells}",
                    "Win rate" to if (st.sells > 0) pc(st.wins.toDouble() / st.sells) else "–",
                    "Realized profit / loss" to "${if (st.realized >= 0) "+" else ""}${f2(st.realized)}",
                    "Last 7 days" to "${if (st.weekRealized >= 0) "+" else ""}${f2(st.weekRealized)}"
                ))
                Muted("Uses your average buy price. Weekly loss limit: ${if (store.lossLimit > 0) "${store.lossLimit}% of capital" else "off"} (change in Portfolio > Holdings).", 12)
            }
        }
        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add a trade", fontWeight = FontWeight.Bold)
                OutlinedTextField(value = t, onValueChange = { t = it.uppercase() }, singleLine = true, label = { Text("Ticker") }, modifier = Modifier.fillMaxWidth())
                Chips(listOf("Buy", "Sell"), side, { it }) { side = it }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumField("Price", px, { px = it }, Modifier.weight(1f)); NumField("Shares", qty, { qty = it }, Modifier.weight(1f))
                }
                OutlinedTextField(value = note, onValueChange = { note = it }, singleLine = true, label = { Text("Why? (optional note)") }, modifier = Modifier.fillMaxWidth())
                Button(onClick = {
                    val p = px.toDoubleOrNull(); val q = qty.toDoubleOrNull()
                    if (t.isNotBlank() && p != null && q != null && p > 0 && q > 0) {
                        store.journal = store.journal + Jr(System.currentTimeMillis() / 86_400_000L, t.trim(), side, p, q, note.trim())
                        list = store.journal; t = ""; px = ""; qty = ""; note = ""
                    }
                }) { Text("Save trade") }
            }
        }
        list.withIndex().toList().reversed().forEach { (idx, e) ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text("${e.side} ${e.qty.toLong()} ${e.t} @ ${f2(e.px)}", fontWeight = FontWeight.SemiBold, color = if (e.side == "Buy") Green else Red)
                    Muted(dayText(e.day) + if (e.note.isNotBlank()) " · ${e.note}" else "", 12)
                }
                TextButton(onClick = { store.journal = store.journal.filterIndexed { i, _ -> i != idx }; list = store.journal }) { Text("✕") }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        Muted("Educational tool, not financial advice.", 11)
    }
}

// ---------------- Track record ----------------

@Composable
fun ScoreTable(title: String, pool: List<LogEntry>, weights: Map<String, Double>) {
    val rows = Learner.checkStats(pool)
    Text(title, fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
    if (rows.isEmpty()) Muted("No checked results yet.", 12)
    rows.forEach { c ->
        val col = if (c.n < 15) MaterialTheme.colorScheme.onSurfaceVariant else if (c.rate >= 0.55) Green else if (c.rate <= 0.45) Red else Amber
        Row(Modifier.fillMaxWidth().padding(vertical = 2.dp)) {
            Text(CHECK_LABELS[c.key] ?: c.key, Modifier.weight(1f), fontSize = 13.sp)
            Text("${c.right}/${c.n} · ${pc(c.rate)}" + (weights[c.key]?.let { "  (${"%.1f".format(it)}×)" } ?: ""), color = col, fontSize = 13.sp)
        }
    }
}

@Composable
fun RecordTab(store: Store, ticker: String) {
    val scope = rememberCoroutineScope()
    var log by remember { mutableStateOf(store.signalLog) }
    var busy by remember { mutableStateOf("Checking past signals…") }
    var changes by remember { mutableStateOf(store.changes) }
    var self by remember { mutableStateOf(store.selfCorrect) }
    var why by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var whyBusy by remember { mutableStateOf("") }

    LaunchedEffect(Unit) { log = Learner.evaluate(store, true); busy = "" }

    fun review(e: LogEntry) {
        val key = "${e.t}|${e.day}|${e.hz}"
        if (store.apiKey.isBlank()) { why = why + (key to "Add your Claude key in the AI tab first."); return }
        scope.launch {
            whyBusy = key
            try {
                val cs = Repo.candles(e.t, 300_000)
                val idx = try { Repo.candles(Api.marketSymbol(e.t), 600_000) } catch (x: Exception) { null }
                val ans = Ai.chat(store.apiKey, store.model, Learner.REVIEW_SYSTEM, listOf("user" to "FACTS\n" + Learner.reviewFacts(e, cs, idx)))
                why = why + (key to ans)
            } catch (x: Exception) { why = why + (key to "Couldn’t get an answer: " + (x.message ?: "error")) }
            whyBusy = ""
        }
    }

    Page {
        Text("Track record", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Muted("Every BUY or SELL the app gave you is saved, then checked after its timeline (5, 20 or 60 trading days). " +
            "A BUY counts as right if the price is higher by then, a SELL if it is lower. Costs are ignored here.", 12)
        if (busy.isNotEmpty()) Muted(busy, 13)
        val done = log.filter { it.res != null }
        fun rate(act: String): String {
            val l = done.filter { it.act == act }
            return if (l.isEmpty()) "no results yet" else "${pc(l.count { Learner.right(it) }.toDouble() / l.size)} right (${l.size} checked)"
        }

        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Self-correction", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        Muted("Lets the app learn from its record: weigh checks by how often they were right, lower confidence on stocks it keeps getting wrong, and re-tune settings monthly (only if they win on unseen data).", 12)
                    }
                    Switch(checked = self, onCheckedChange = { self = it; store.selfCorrect = it })
                }
                Muted("It acts only after enough results: 15+ votes per check and 20+ results on a stock (30+ overall). Weights stay between 0.5× and 1.5×, so no check is ever switched off.", 11)
                val recent = changes.takeLast(12).reversed()
                if (recent.isEmpty()) Muted("No self-corrections yet.", 13)
                recent.forEach { c ->
                    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
                        Text("${dayText(c.day)} · ${c.text}", fontSize = 13.sp,
                            color = if (c.undone) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                        if (c.undone) Muted("undone", 11)
                        else if (c.undo.isNotEmpty()) TextButton(onClick = { Learner.undo(store, c); changes = store.changes }) { Text("Undo") }
                    }
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                }
            }
        }

        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Summary", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Text("Signals saved: ${log.size} · checked so far: ${done.size}")
                Text("BUY signals: ${rate("BUY")}")
                Text("SELL signals: ${rate("SELL")}")
                if (done.isNotEmpty()) {
                    val avg = done.map { if (it.act == "BUY") it.res!! else -it.res!! }.average()
                    Text("Average result if you had followed them: ${pc(avg)}")
                }
                Muted("Needs weeks of use to mean anything. Small samples can look great or terrible by luck.", 12)
            }
        }

        val info = remember(done.size, ticker, self) { Learner.learn(store, ticker) }
        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Which checks have been right?", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Muted("Each check votes bullish or bearish. It is right if the price later moved that way. About 50% is a coin flip; grey means fewer than 15 votes. A ×-number is the weight now applied.", 12)
                ScoreTable("All stocks", done, if (info.scope == "*") info.map else emptyMap())
                ScoreTable("$ticker only", done.filter { it.t == ticker }, if (info.scope == ticker) info.map else emptyMap())
            }
        }

        val byStock = done.groupBy { it.t }.filter { it.value.size >= 2 }
        if (byStock.isNotEmpty()) {
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("By stock (2 or more checked)", fontWeight = FontWeight.Bold)
                    byStock.entries.sortedByDescending { it.value.size }.take(10).forEach { (t, l) ->
                        Text("$t: ${l.count { Learner.right(it) }} of ${l.size} right", fontSize = 14.sp)
                    }
                }
            }
        }

        Text("Recent signals", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (log.isEmpty()) Muted("None yet. Open a stock on the Analyze tab, or turn on alerts, and signals will be saved here.", 13)
        log.reversed().take(20).forEach { e ->
            val key = "${e.t}|${e.day}|${e.hz}"
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("${e.act} ${e.t} @ ${f2(e.px)}", fontWeight = FontWeight.SemiBold, color = actColor(e.act))
                    Muted("${dayText(e.day)} · ${e.hz.lowercase()} view", 12)
                }
                val r = e.res
                if (r == null) Muted("pending", 12) else {
                    val ok = Learner.right(e)
                    Text((if (ok) "✓ " else "✗ ") + "${if (r >= 0) "+" else ""}${pc(r)}",
                        color = if (ok) Green else Red, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                }
            }
            if (e.res != null && !Learner.right(e)) {
                TextButton(enabled = whyBusy.isEmpty(), onClick = { review(e) }) { Text(if (whyBusy == key) "Thinking…" else "Why was this wrong?") }
                why[key]?.let { Text(it, fontSize = 13.sp) }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        Muted("The AI review uses only the recorded facts (price moves, market moves, which checks voted). It cannot know the news. Educational tool, not financial advice.", 11)
    }
}


// ---------------- Forward test ----------------

@Composable
fun ForwardTab(store: Store) {
    val clip = LocalClipboardManager.current
    var list by remember { mutableStateOf(store.forward) }
    var busy by remember { mutableStateOf("Updating…") }
    var on by remember { mutableStateOf(store.ftOn) }
    var confirm by remember { mutableStateOf(false) }
    var copied by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        try { ForwardTest.record(store); ForwardTest.settle(store) } catch (e: Exception) { }
        list = store.forward; busy = ""
    }
    val st = ForwardTest.stats(list)
    val locked = store.ftParams
    val daysRun = if (store.ftStart > 0) System.currentTimeMillis() / 86_400_000L - store.ftStart else 0L
    val buys = list.filter { it.act == "BUY" }

    Page {
        Text("Forward test", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Muted("Paper only. Each day the app records the signals exactly as they stand, with the stop and exit date planned at that moment. " +
            "When the exit date passes it settles the result after costs and compares it with the market index (NIFTY for Indian stocks). " +
            "Rules and the stock list are frozen, so there is no hindsight to fit.", 12)
        if (busy.isNotEmpty()) Muted(busy, 13)

        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Frozen setup", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (locked == null) Muted("Starts the first time it records a signal.", 13) else {
                    Text(ForwardTest.rulesText(locked), fontSize = 13.sp)
                    Muted("Stocks tested: ${store.ftUniverse.joinToString(", ")}", 12)
                    Muted("Running for $daysRun days · ${buys.count { it.closed }} paper trades finished, ${buys.count { !it.closed }} open · " +
                        "${list.count { it.act == "SELL" }} avoid-signals logged", 12)
                    Muted("Costs of ${"%.2f".format(store.cost * 100)}% per side are charged on every paper trade.", 12)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Record new signals", Modifier.weight(1f), fontSize = 14.sp)
                    Switch(checked = on, onCheckedChange = { on = it; store.ftOn = it })
                }
            }
        }

        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("Results so far (paper BUY trades)", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                if (st == null) Muted("No finished trades yet. A trade finishes at its planned exit date (5, 20 or 60 trading days) or when its stop is hit.", 13)
                else {
                    StatGrid(listOf(
                        "Finished trades" to "${st.n}",
                        "Win rate" to pc(st.win),
                        "Average result" to pc(st.avg),
                        "NIFTY, same days" to pc(st.avgIdx),
                        "Average vs NIFTY" to "${if (st.excess >= 0) "+" else ""}${pc(st.excess)}",
                        "Beat NIFTY" to pc(st.beat),
                        "Worst trade" to pc(st.worst)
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
                Muted("Trades overlap and move together, so the real uncertainty is larger than the range shows. Entry is the price when recorded, not a guaranteed fill.", 11)
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(enabled = list.isNotEmpty(), onClick = { clip.setText(AnnotatedString(ForwardTest.csv(list))); copied = true }) { Text("Copy as CSV") }
            OutlinedButton(onClick = { confirm = !confirm }) { Text("Start a new test") }
        }
        if (copied) Muted("Copied. Paste it into a spreadsheet to study it yourself.", 12)
        if (confirm) {
            Text("This erases the log and unfreezes the rules and stock list. Only do it if you really want to start over.", color = Red, fontSize = 13.sp)
            Button(onClick = { store.resetForward(); list = store.forward; confirm = false; copied = false }) { Text("Yes, erase and start over") }
        }

        Text("Log", fontWeight = FontWeight.Bold, fontSize = 16.sp)
        if (list.isEmpty()) Muted("Nothing recorded yet. It records once a day when the app is opened (or by the background check if alerts are on). Days it does not run are simply missed.", 13)
        list.reversed().take(40).forEach { e ->
            Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                Column(Modifier.weight(1f)) {
                    Text("${e.act} ${e.t} @ ${f2(e.px)}", fontWeight = FontWeight.SemiBold, color = actColor(e.act))
                    Muted(dayText(e.day) + (if (e.stop > 0) " · stop ${f2(e.stop)}" else "") + " · exit by ${dayText(e.exitDay)}", 12)
                }
                val r = e.ret
                if (!e.closed || r == null) Muted("open", 12) else Column(horizontalAlignment = Alignment.End) {
                    val good = if (e.act == "BUY") r > 0 else r < 0
                    Text((if (e.act == "SELL") "stock " else "") + "${if (r >= 0) "+" else ""}${pc(r)}" + (if (e.reason == "stop") " (stop)" else ""),
                        color = if (good) Green else Red, fontWeight = FontWeight.SemiBold, fontSize = 13.sp)
                    e.idxRet?.let { Muted("NIFTY ${if (it >= 0) "+" else ""}${pc(it)}", 11) }
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        Muted("Educational tool, not financial advice. Keep it on paper until the evidence is clear.", 11)

        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        PullbackSection(store)
    }
}
