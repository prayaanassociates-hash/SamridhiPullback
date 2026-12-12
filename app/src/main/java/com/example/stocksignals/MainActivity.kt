@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.example.stocksignals

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

val Accent = Color(0xFF00B386)
val Green = Color(0xFF00B386)
val Red = Color(0xFFEB5B3C)
val Amber = Color(0xFFF2A100)
val Blue = Color(0xFF5367FF)

private fun lightScheme() = lightColorScheme(
    primary = Accent, onPrimary = Color.White, background = Color.White, surface = Color.White,
    onSurface = Color(0xFF1F2330), surfaceVariant = Color(0xFFF3F5F7), onSurfaceVariant = Color(0xFF7C7E8C),
    outline = Color(0xFFB8BCC6), outlineVariant = Color(0xFFE6E8EC),
    primaryContainer = Color(0xFFDDF5EE), onPrimaryContainer = Color(0xFF1F2330)
)
private fun darkScheme() = darkColorScheme(
    primary = Accent, onPrimary = Color.White, background = Color(0xFF121418), surface = Color(0xFF121418),
    onSurface = Color(0xFFE8EAF0), surfaceVariant = Color(0xFF1E2127), onSurfaceVariant = Color(0xFF9AA0AE),
    outline = Color(0xFF4A4F5B), outlineVariant = Color(0xFF2A2E36),
    primaryContainer = Color(0xFF123B31), onPrimaryContainer = Color(0xFFE8EAF0)
)
fun Horizon.short() = when (this) { Horizon.WEEK -> "1W"; Horizon.MONTH -> "1M"; Horizon.QUARTER -> "3M" }

fun f2(d: Double) = "%,.2f".format(d)
fun pc(d: Double) = "%.1f%%".format(d * 100)
fun actColor(a: String) = when (a) { "BUY" -> Green; "SELL" -> Red; else -> Amber }

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = if (isSystemInDarkTheme()) darkScheme() else lightScheme()) {
                Surface(Modifier.fillMaxSize()) { App() }
            }
        }
    }
}

@Composable
fun App() {
    val ctx = LocalContext.current
    val store = remember { Store(ctx) }
    var tab by rememberSaveable { mutableStateOf(0) }
    var ticker by rememberSaveable { mutableStateOf("RELIANCE.NS") }
    var params by remember { mutableStateOf(store.params()) }
    var snapshot by remember { mutableStateOf("") }
    LaunchedEffect(Unit) {
        try { ForwardTest.record(store); ForwardTest.settle(store) } catch (e: Exception) { }
        try { PullbackTest.record(store); PullbackTest.settle(store) } catch (e: Exception) { }
        PullbackTest.schedule(ctx, store.pbOn)
    }
    val setParams = { p: Params -> params = p; store.saveParams(p) }
    val tabs = listOf("📈" to "Analyze", "🔍" to "Markets", "💼" to "Portfolio", "🧪" to "Insights", "🤖" to "AI")

    Scaffold(bottomBar = {
        NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
            tabs.forEachIndexed { i, t ->
                NavigationBarItem(selected = tab == i, onClick = { tab = i },
                    icon = { Text(t.first) }, label = { Text(t.second, fontSize = 11.sp) },
                    colors = NavigationBarItemDefaults.colors(selectedTextColor = Accent, indicatorColor = Accent.copy(alpha = 0.14f)))
            }
        }
    }) { pad ->
        Box(Modifier.padding(pad)) {
            when (tab) {
                0 -> AnalyzeTab(ticker, { ticker = it }, params, setParams, store) { snapshot = it }
                1 -> MarketsHub(params, store) { ticker = it; tab = 0 }
                2 -> PortfolioHub(params, store)
                3 -> InsightsHub(ticker, params, setParams, store)
                else -> AiTab(ticker, snapshot, store)
            }
        }
    }
}

// ---------------- small helpers ----------------

@Composable
fun GCard(modifier: Modifier = Modifier, container: Color? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier, shape = RoundedCornerShape(14.dp),
        colors = CardDefaults.cardColors(containerColor = container ?: MaterialTheme.colorScheme.surface),
        border = if (container == null) BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant) else null,
        elevation = CardDefaults.cardElevation(0.dp), content = content
    )
}

@Composable
fun Pill(text: String, selected: Boolean, onClick: () -> Unit) {
    val bg = if (selected) Accent.copy(alpha = 0.14f) else Color.Transparent
    Box(Modifier.clip(RoundedCornerShape(18.dp)).background(bg).clickable { onClick() }.padding(horizontal = 14.dp, vertical = 7.dp)) {
        Text(text, fontSize = 13.sp, fontWeight = FontWeight.SemiBold,
            color = if (selected) Accent else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
fun <T> Chips(items: List<T>, sel: T, label: (T) -> String, onSel: (T) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
        items.forEach { Pill(label(it), it == sel) { onSel(it) } }
    }
}

@Composable
fun ReasonRow(r: Reason) {
    val col = if (r.value > 0) Green else if (r.value < 0) Red else MaterialTheme.colorScheme.outline
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Box(Modifier.padding(top = 6.dp).size(8.dp).clip(CircleShape).background(col))
        Column(Modifier.weight(1f)) {
            Text(r.name, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Muted(r.note, 12)
        }
        Text(if (r.value > 0) "+${r.value}" else "${r.value}", color = col, fontWeight = FontWeight.Bold)
    }
}

@Composable
fun StatGrid(items: List<Pair<String, String>>) {
    items.chunked(2).forEach { row ->
        Row(Modifier.fillMaxWidth().padding(vertical = 6.dp)) {
            row.forEach { (k, v) ->
                Column(Modifier.weight(1f)) { Muted(k, 12); Text(v, fontSize = 15.sp, fontWeight = FontWeight.SemiBold) }
            }
            if (row.size == 1) Spacer(Modifier.weight(1f))
        }
    }
}

@Composable
fun Sparkline(d: List<Double>, color: Color) {
    Canvas(Modifier.width(64.dp).height(28.dp)) {
        if (d.size < 2) return@Canvas
        val mn = d.min(); val mx = d.max(); val r = if (mx - mn > 0) mx - mn else 1.0
        val p = Path()
        d.forEachIndexed { i, v ->
            val px = i * size.width / (d.size - 1); val py = (size.height * (1 - (v - mn) / r)).toFloat()
            if (i == 0) p.moveTo(px, py) else p.lineTo(px, py)
        }
        drawPath(p, color, style = Stroke(3f))
    }
}

@Composable
fun Badge(action: String, size: Int = 30) {
    Box(Modifier.clip(RoundedCornerShape(20.dp)).background(actColor(action)).padding(horizontal = 18.dp, vertical = 6.dp)) {
        Text(action, color = Color.White, fontSize = size.sp, fontWeight = FontWeight.ExtraBold)
    }
}

@Composable
fun NumField(label: String, value: String, onChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value, onValueChange = onChange, singleLine = true, label = { Text(label) },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal), modifier = modifier
    )
}

@Composable
fun Muted(text: String, size: Int = 12) =
    Text(text, fontSize = size.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)

@Composable
fun Page(content: @Composable ColumnScope.() -> Unit) {
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp), content = content
    )
}

// ---------------- Analyze ----------------

@Composable
fun AnalyzeTab(
    ticker: String, onTicker: (String) -> Unit, params: Params, onParams: (Params) -> Unit,
    store: Store, onSnapshot: (String) -> Unit
) {
    var input by remember(ticker) { mutableStateOf(ticker) }
    var adj by rememberSaveable { mutableStateOf(0) }
    var refresh by rememberSaveable { mutableStateOf(60) }
    var cs by remember { mutableStateOf<List<Candle>>(emptyList()) }
    var status by remember { mutableStateOf("Loading…") }
    var ctx by remember { mutableStateOf<List<Reason>>(emptyList()) }
    var warns by remember { mutableStateOf<List<String>>(emptyList()) }
    var ctxStatus by remember { mutableStateOf("") }
    var headlines by remember { mutableStateOf<List<String>>(emptyList()) }
    var ml by remember { mutableStateOf<MlResult?>(null) }
    var mt by remember { mutableStateOf<List<Triple<Horizon, String, Int>>>(emptyList()) }
    var trig by remember { mutableStateOf<Trig?>(null) }
    var ver by remember { mutableStateOf(0) }
    var msg by remember { mutableStateOf("") }
    var watched by remember(ticker) { mutableStateOf(ticker in store.watchlist) }

    LaunchedEffect(ticker) {
        ctx = emptyList(); warns = emptyList(); ctxStatus = "Loading market, fundamentals and news…"
        val idx = try { Repo.candles(Api.marketSymbol(ticker), 600_000) } catch (e: Exception) { null }
        val fu = Api.fundamentals(ticker)
        val nw = Api.news(ticker)
        headlines = nw ?: emptyList()
        val m = marketReason(idx); val fr = fundReason(fu)
        val secIdx = sectorSymbol(ticker, fu?.sector)?.let { try { Repo.candles(it, 600_000) } catch (e: Exception) { null } }
        val sec = sectorReason(secIdx, fu?.sector)
        val aiNews = if (store.apiKey.isNotBlank() && !nw.isNullOrEmpty()) Ai.newsSentiment(store.apiKey, store.model, ticker, nw) else null
        val nr = aiNews ?: newsReason(nw)
        ctx = listOfNotNull(m, sec, fr, nr)
        warns = earningsWarnings(fu)
        fun tick(b: Boolean) = if (b) "✓" else "✗"
        ctxStatus = "Context: market ${tick(m != null)} · sector ${tick(sec != null)} · fundamentals ${tick(fr != null)} · news ${tick(nr != null)}${if (aiNews != null) " (AI)" else ""} " +
            "(✗ means unavailable, so it is left out of the score)"
    }
    LaunchedEffect(ticker, refresh) {
        while (true) {
            try {
                cs = Repo.candles(ticker, 5_000)
                status = "Updated " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + " · data is usually delayed"
            } catch (e: Exception) { status = "Couldn’t load: " + (e.message ?: "network error") }
            delay(refresh * 1000L)
        }
    }
    LaunchedEffect(cs.lastOrNull()?.t, cs.size, params.hz) {
        ml = if (cs.size >= 250) withContext(Dispatchers.Default) { Ml.run(cs, params.hz) } else null
    }
    val mlR = mlReason(ml)
    val info = remember(ticker, ver) { Learner.learn(store, ticker) }
    val ov = remember(ticker, ver) { if (store.selfCorrect) store.getOv(ticker) else null }
    val rec = remember(ticker, ver) { Learner.recentRecord(store, ticker) }
    val pEff = remember(params, ov, info) {
        params.copy(threshold = ov?.first ?: params.threshold, stopMult = ov?.second ?: params.stopMult, weights = info.map)
    }
    val a = remember(cs, pEff, adj, ctx, warns, mlR) {
        if (cs.size >= 130) analyze(cs, pEff, ctx + listOfNotNull(mlR), warns, adj, store.cost) else null
    }
    LaunchedEffect(cs.lastOrNull()?.t, cs.size, pEff, adj, ctx, mlR) {
        if (cs.size >= 130) {
            val cx = ctxScore(ctx + listOfNotNull(mlR), adj, pEff.weights)
            mt = withContext(Dispatchers.Default) { multi(cs, pEff, cx) }
            trig = withContext(Dispatchers.Default) { triggers(cs, pEff, cx) }
        }
    }
    LaunchedEffect(a?.action, ticker, params.hz) { a?.let { store.logSignal(ticker, it.action, it.last, params.hz.name, it.votes) } }
    LaunchedEffect(Unit) { Learner.evaluate(store); ver++ }
    LaunchedEffect(ticker, cs.size, params.hz) { if (cs.size >= 250 && Learner.maybeRetune(store, ticker, cs, params)) ver++ }
    LaunchedEffect(info) { Learner.logWeightChanges(store, info, ticker) }
    LaunchedEffect(rec) { Learner.logRecord(store, ticker, rec) }
    val paused = store.lossLimit > 0 && journalStats(store.journal).weekRealized <= -store.capital * store.lossLimit / 100
    LaunchedEffect(a, headlines, mt) {
        if (a != null) onSnapshot(
            snapshotText(ticker, a, headlines, store.positions.firstOrNull { it.t == ticker }) +
                "Timeline readings: " + mt.joinToString { "${it.first.label} ${it.second}" } + "\n"
        )
    }

    var showInd by rememberSaveable { mutableStateOf(false) }
    Page {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input, onValueChange = { input = it.uppercase() }, singleLine = true,
                placeholder = { Text("Search a stock (India: add .NS or .BO)") }, shape = RoundedCornerShape(26.dp),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Go),
                keyboardActions = KeyboardActions(onGo = { onTicker(input.trim()) }),
                modifier = Modifier.weight(1f)
            )
            Button(onClick = { onTicker(input.trim()) }) { Text("Go") }
        }
        if (a == null) {
            Muted(status, 13)
            Text("Waiting for enough price history (about 130 trading days)…")
        } else {
            val riskPerShare = a.last - a.stopNew
            val shares = if (riskPerShare > 0)
                min(floor(store.capital * store.riskPct / 100 / riskPerShare), floor(store.capital / a.last)) else 0.0
            val chgAbs = a.last - a.last / (1 + a.chg / 100)
            Column {
                Text(ticker, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(f2(a.last), fontSize = 34.sp, fontWeight = FontWeight.ExtraBold)
                Text("${"%+.2f".format(chgAbs)} (${"%+.2f".format(a.chg)}%) today",
                    color = if (a.chg >= 0) Green else Red, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            }
            PriceChart(a, showInd)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Chips(Horizon.values().toList(), params.hz, { it.short() }) { onParams(params.copy(hz = it)) }
                Spacer(Modifier.weight(1f))
                Pill("Indicators", showInd) { showInd = !showInd }
            }
            Muted("▲ buy and ▼ exit mark where this strategy would have acted on this stock", 11)
            if (showInd) {
                Muted("Blue: fast average · Amber: slow average · Dashed: Bollinger bands · RSI below", 11)
                RsiChart(a)
            }

            val vd = verdict(a, mt, shares, trig, paused, rec)
            GCard(
                Modifier.fillMaxWidth(),
                container = actColor(if (paused && a.action == "BUY") "HOLD" else a.action).copy(alpha = 0.10f)
            ) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("What to do now", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    Text(vd.headline, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    vd.plan.forEach { Text("• $it", fontSize = 14.sp) }
                    if (mt.isNotEmpty()) {
                        Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                            mt.forEach { (h, act, _) ->
                                Column { Muted(h.short(), 11); Text(act, color = actColor(act), fontWeight = FontWeight.Bold, fontSize = 13.sp) }
                            }
                        }
                        Muted("${mt.count { it.second == a.action }} of 3 timelines agree with ${a.action}", 12)
                    }
                    if (paused) Text("⛔ Weekly loss limit reached: new buys are paused.", color = Red, fontSize = 13.sp)
                    if (a.action == "HOLD") {
                        trig?.buyAbove?.let { lv ->
                            OutlinedButton(onClick = {
                                store.priceAlerts = store.priceAlerts + PAlert(ticker, lv, true); msg = "Alert set for ${f2(lv)} or higher"
                            }) { Text("Alert me at ${f2(lv)} (bullish)") }
                        }
                        trig?.sellBelow?.let { lv ->
                            OutlinedButton(onClick = {
                                store.priceAlerts = store.priceAlerts + PAlert(ticker, lv, false); msg = "Alert set for ${f2(lv)} or lower"
                            }) { Text("Alert me at ${f2(lv)} (bearish)") }
                        }
                    }
                    Muted("Alerts need the alerts switch on in Portfolio > Holdings. Levels ignore the 2-day confirmation rule.", 11)
                }
            }
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        Badge(a.action, 26)
                        Column {
                            Text("Signal score ${if (a.total > 0) "+" else ""}${a.total}", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Muted("Buy at +${pEff.threshold} or more, sell at −${pEff.threshold} or less · ${params.hz.label} view", 12)
                        }
                    }
                    a.note?.let { Text("ℹ️ $it", fontSize = 13.sp, color = Amber) }
                    a.warnings.forEach { Text(it, fontSize = 13.sp, color = Amber) }
                }
            }
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Why this signal", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    a.reasons.forEach { ReasonRow(it) }
                }
            }
            val notes = ArrayList<String>()
            info.details.forEach {
                notes.add("${CHECK_LABELS[it.key] ?: it.key} counts ${"%.1f".format(it.w)}× (right ${it.right} of ${it.n} times" +
                    (if (info.scope == "*") " across your stocks)" else " on this stock)"))
            }
            ov?.let { notes.add("Settings tuned for this stock: strictness ±${it.first}, stop ${it.second}× the daily range") }
            if (rec != null && rec.second >= 5 && rec.first.toDouble() / rec.second < 0.4)
                notes.add("Confidence lowered: only ${rec.first} of the last ${rec.second} signals on this stock were right")
            if (notes.isNotEmpty()) {
                GCard(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("Self-corrections active", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                        notes.forEach { Muted("• $it", 13) }
                        Muted("See and undo them in Insights > Track record.", 11)
                    }
                }
            }
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Safety filters", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    a.filters.forEach { Muted("• $it", 13) }
                }
            }

            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(16.dp)) {
                    Text("Risk plan", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                    StatGrid(listOf(
                        "Stop-loss (new buy)" to f2(a.stopNew),
                        "Trailing stop (holders)" to f2(a.trail),
                        "Target" to f2(a.target),
                        "Reward-to-risk" to "%.1f".format(a.rr),
                        "Daily range (ATR)" to "${"%.1f".format(a.atr / a.last * 100)}%",
                        "Position size" to "${shares.toLong()} shares"
                    ))
                    Muted("Sized to risk ${store.riskPct}% of ${f2(store.capital)} (about ${f2(shares * a.last)}). Change capital and risk in the Portfolio tab.", 12)
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(modifier = Modifier.weight(1f), onClick = {
                    store.watchlist = if (watched) store.watchlist - ticker else store.watchlist + ticker
                    watched = !watched; msg = if (watched) "Added to watchlist" else "Removed from watchlist"
                }) { Text(if (watched) "★ In watchlist" else "☆ Watchlist") }
                Button(modifier = Modifier.weight(1f), enabled = !paused, onClick = {
                    if (shares > 0) {
                        store.positions = store.positions + Position(ticker, a.last, shares)
                        store.journal = store.journal + Jr(System.currentTimeMillis() / 86_400_000L, ticker, "Buy", a.last, shares, "From the Analyze tab")
                        msg = "Added to Portfolio and Journal"
                    }
                }) { Text(if (paused) "Buys paused" else "I bought this") }
            }
            if (msg.isNotEmpty()) Muted(msg, 13)
        }

        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("Settings", fontWeight = FontWeight.Bold, fontSize = 16.sp)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Refresh", fontSize = 13.sp)
                    Spacer(Modifier.width(8.dp))
                    Chips(listOf(15, 60, 300), refresh, { if (it < 60) "${it}s" else "${it / 60}m" }) { refresh = it }
                }
                Text("Your own view (news you know, sector): ${listOf("very negative", "negative", "neutral", "positive", "very positive")[adj + 2]}", fontSize = 13.sp)
                Slider(value = adj.toFloat(), onValueChange = { adj = it.roundToInt() }, valueRange = -2f..2f, steps = 3)
                Muted(status); Muted(ctxStatus, 11)
            }
        }
        Muted("Educational tool, not financial advice. Indicators describe past prices and often give false signals. Free Yahoo data is usually delayed.", 11)
    }
}

private fun DrawScope.series(d: List<Double>, x: (Int) -> Float, y: (Double) -> Float, c: Color, w: Float, dashed: Boolean = false) {
    val p = Path(); var started = false
    d.forEachIndexed { i, v ->
        if (v.isNaN()) started = false
        else if (!started) { p.moveTo(x(i), y(v)); started = true } else p.lineTo(x(i), y(v))
    }
    drawPath(p, c, style = Stroke(w, pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(8f, 8f)) else null))
}

@Composable
fun PriceChart(a: Analysis, showInd: Boolean) {
    val grey = MaterialTheme.colorScheme.outline
    val lineCol = if (a.close.last() >= a.close.first()) Green else Red
    Canvas(Modifier.fillMaxWidth().height(240.dp)) {
        val vals = (a.close + if (showInd) a.fast + a.slow + a.up + a.lw else emptyList()).filter { !it.isNaN() }
        val mn = vals.min(); val mx = vals.max(); val pad = (mx - mn) * 0.08
        val n = a.close.size
        val x = { i: Int -> i * size.width / (n - 1).coerceAtLeast(1) }
        val y = { v: Double -> (size.height * (1 - (v - (mn - pad)) / ((mx + pad) - (mn - pad)))).toFloat() }
        val area = Path().apply {
            moveTo(x(0), size.height)
            a.close.forEachIndexed { i, v -> lineTo(x(i), y(v)) }
            lineTo(x(n - 1), size.height); close()
        }
        drawPath(area, Brush.verticalGradient(listOf(lineCol.copy(alpha = 0.18f), Color.Transparent)))
        if (showInd) {
            series(a.up, x, y, grey, 2f, true); series(a.lw, x, y, grey, 2f, true)
            series(a.slow, x, y, Amber, 3f); series(a.fast, x, y, Blue, 3f)
        }
        series(a.close, x, y, lineCol, 5f)
        a.buys.forEach { i ->
            val px = x(i); val py = y(a.close[i]) + 10f
            drawPath(Path().apply { moveTo(px, py); lineTo(px - 16f, py + 28f); lineTo(px + 16f, py + 28f); close() }, Green)
        }
        a.sells.forEach { i ->
            val px = x(i); val py = y(a.close[i]) - 10f
            drawPath(Path().apply { moveTo(px, py); lineTo(px - 16f, py - 28f); lineTo(px + 16f, py - 28f); close() }, Red)
        }
    }
}

@Composable
fun RsiChart(a: Analysis) {
    val grey = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().height(80.dp)) {
        val n = a.rsi.size
        val x = { i: Int -> i * size.width / (n - 1).coerceAtLeast(1) }
        val y = { v: Double -> (size.height * (1 - v / 100.0)).toFloat() }
        drawLine(Red, Offset(0f, y(70.0)), Offset(size.width, y(70.0)), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        drawLine(Green, Offset(0f, y(30.0)), Offset(size.width, y(30.0)), 2f, pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
        series(a.rsi, x, y, Blue, 3.5f)
        drawRect(grey, style = Stroke(1.5f))
    }
}

// ---------------- Watchlist ----------------

@Composable
fun WatchlistTab(params: Params, store: Store, onOpen: (String) -> Unit) {
    var list by remember { mutableStateOf(store.watchlist) }
    var input by remember { mutableStateOf("") }
    var rows by remember { mutableStateOf<Map<String, Quick?>>(emptyMap()) }
    var status by remember { mutableStateOf("") }
    var palerts by remember { mutableStateOf(store.priceAlerts) }

    LaunchedEffect(list, params) {
        while (true) {
            status = "Refreshing…"
            for (t in list) {
                val q = try { quick(Repo.candles(t, 20_000), params) } catch (e: Exception) { null }
                rows = rows + (t to q)
            }
            status = "Updated " + SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(Date()) + " · ${params.hz.label} view"
            delay(60_000L)
        }
    }
    Page {
        Text("Watchlist", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedTextField(
                value = input, onValueChange = { input = it.uppercase() }, singleLine = true,
                label = { Text("Add ticker (e.g. HDFCBANK.NS)") }, modifier = Modifier.weight(1f)
            )
            Button(onClick = {
                val t = input.trim()
                if (t.isNotEmpty() && t !in list) { store.watchlist = list + t; list = store.watchlist }
                input = ""
            }) { Text("Add") }
        }
        Muted(status)
        Muted("Ranked by technical score, best first. Tap a stock to open it.")
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        list.sortedByDescending { rows[it]?.score ?: -99 }.forEach { t ->
            val q = rows[t]
            Row(
                Modifier.fillMaxWidth().clickable { onOpen(t) }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Column(Modifier.weight(1f)) {
                    Text(t, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    if (q != null) Text("${q.action} · score ${q.score}", color = actColor(q.action), fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                    else Muted("loading or unavailable", 12)
                }
                if (q != null) {
                    Sparkline(q.spark, if (q.spark.last() >= q.spark.first()) Green else Red)
                    Column(horizontalAlignment = Alignment.End) {
                        Text(f2(q.last), fontWeight = FontWeight.SemiBold)
                        Text("${"%+.2f".format(q.chg)}%", color = if (q.chg >= 0) Green else Red, fontSize = 12.sp)
                    }
                }
                TextButton(onClick = { store.watchlist = list - t; list = store.watchlist }) {
                    Text("✕", color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        }
        if (palerts.isNotEmpty()) {
            Text("Price alerts", fontWeight = FontWeight.Bold, fontSize = 16.sp)
            palerts.forEach { al ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("${al.t} ${if (al.above) "at or above" else "at or below"} ${f2(al.price)}", Modifier.weight(1f), fontSize = 14.sp)
                    TextButton(onClick = { store.priceAlerts = store.priceAlerts - al; palerts = store.priceAlerts }) { Text("✕") }
                }
            }
        }
        Muted("The watchlist score uses price factors only (no news or fundamentals), so open a stock for the full reading.", 11)
    }
}

// ---------------- Portfolio ----------------

data class PosLive(val last: Double, val stop: Double, val target: Double, val status: String)

@Composable
fun PortfolioTab(params: Params, store: Store) {
    val ctx = LocalContext.current
    var pos by remember { mutableStateOf(store.positions) }
    var live by remember { mutableStateOf<Map<String, PosLive>>(emptyMap()) }
    var capital by remember { mutableStateOf(store.capital.toString()) }
    var risk by remember { mutableStateOf(store.riskPct.toString()) }
    var cost by remember { mutableStateOf((store.cost * 100).toString()) }
    var lim by remember { mutableStateOf(store.lossLimit.toString()) }
    var sectors by remember { mutableStateOf<Map<String, String>>(emptyMap()) }
    var alerts by remember { mutableStateOf(store.alerts) }
    var nt by remember { mutableStateOf("") }; var ne by remember { mutableStateOf("") }; var nq by remember { mutableStateOf("") }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }

    LaunchedEffect(pos) {
        for (p in pos) {
            if (p.t !in sectors) Api.fundamentals(p.t)?.sector?.let { sectors = sectors + (p.t to it) }
        }
    }
    LaunchedEffect(pos, params) {
        while (true) {
            for (p in pos) {
                try {
                    val cs = Repo.candles(p.t, 20_000)
                    if (cs.size < 130) continue
                    val x = Ind(cs, params.hz); val i = x.n - 1; val last = x.c[i]
                    val stop = max(p.entry - params.stopMult * x.atr[i], x.chand(i, params))
                    val tgt = x.target(i, params).first
                    val dirNow = x.signal(i, 0, params).dir
                    val st = if (last <= stop) "EXIT: stop hit"
                    else if (dirNow == -1) "EXIT: SELL signal"
                    else if (last >= tgt) "TRIM: target reached, consider booking part of the profit"
                    else if (dirNow == 1) "HOLD / ADD: buy signal still active (keep any one stock under 25% of your portfolio)"
                    else "HOLD"
                    live = live + (p.t to PosLive(last, stop, tgt, st))
                } catch (e: Exception) { }
            }
            delay(60_000L)
        }
    }
    Page {
        Text("Portfolio", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        val invested = pos.sumOf { it.entry * it.shares }
        val current = pos.sumOf { (live[it.t]?.last ?: it.entry) * it.shares }
        val plAll = current - invested
        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row {
                    Column(Modifier.weight(1f)) { Muted("Current value", 12); Text(f2(current), fontSize = 24.sp, fontWeight = FontWeight.ExtraBold) }
                    Column(Modifier.weight(1f)) {
                        Muted("Total returns", 12)
                        Text("${if (plAll >= 0) "+" else ""}${f2(plAll)} (${pc(if (invested > 0) plAll / invested else 0.0)})",
                            color = if (plAll >= 0) Green else Red, fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    }
                }
                Muted("Invested ${f2(invested)}", 12)
            }
        }
        val concern = ArrayList<String>()
        if (current > 0) {
            pos.forEach {
                val w = (live[it.t]?.last ?: it.entry) * it.shares / current
                if (w > 0.30) concern.add("${it.t} is ${"%.0f".format(w * 100)}% of your portfolio (over 30%)")
            }
            val bySector = HashMap<String, Double>()
            pos.forEach { p -> sectors[p.t]?.let { sc -> bySector[sc] = (bySector[sc] ?: 0.0) + (live[p.t]?.last ?: p.entry) * p.shares } }
            bySector.forEach { (sc, v) -> if (v / current > 0.5) concern.add("${"%.0f".format(v / current * 100)}% of your money is in $sc") }
        }
        if (concern.isNotEmpty()) {
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("⚠️ Too concentrated", fontWeight = FontWeight.Bold, color = Amber)
                    concern.forEach { Text(it, fontSize = 13.sp) }
                    Muted("Putting too much in one stock or sector means one bad event can hurt a lot.", 11)
                }
            }
        }
        if (pos.isEmpty()) Muted("No holdings yet. Add one below, or tap “I bought this” on the Analyze tab.")
        pos.forEach { p ->
            val l = live[p.t]
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(verticalAlignment = Alignment.Top) {
                        Column(Modifier.weight(1f)) {
                            Text(p.t, fontWeight = FontWeight.Bold, fontSize = 16.sp)
                            Muted("${p.shares.toLong()} shares · avg ${f2(p.entry)}", 12)
                        }
                        if (l != null) {
                            val pl1 = (l.last - p.entry) * p.shares
                            Column(horizontalAlignment = Alignment.End) {
                                Text(f2(l.last * p.shares), fontWeight = FontWeight.Bold)
                                Text("${if (pl1 >= 0) "+" else ""}${f2(pl1)} (${pc(l.last / p.entry - 1)})",
                                    color = if (pl1 >= 0) Green else Red, fontSize = 12.sp)
                            }
                        }
                    }
                    if (l == null) Muted("loading…", 12) else {
                        Text(l.status, fontWeight = FontWeight.SemiBold, fontSize = 13.sp,
                            color = if (l.status.startsWith("EXIT")) Red else if (l.status.startsWith("TRIM") || l.status.startsWith("HOLD / ADD")) Green else Amber)
                        Muted("Stop ${f2(l.stop)} · Target ${f2(l.target)}", 12)
                    }
                    TextButton(onClick = { store.positions = pos - p; pos = store.positions }) { Text("Remove") }
                }
            }
        }

        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Add a position you already hold", fontWeight = FontWeight.Bold)
                OutlinedTextField(value = nt, onValueChange = { nt = it.uppercase() }, singleLine = true, label = { Text("Ticker") }, modifier = Modifier.fillMaxWidth())
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumField("Buy price", ne, { ne = it }, Modifier.weight(1f)); NumField("Shares", nq, { nq = it }, Modifier.weight(1f))
                }
                Button(onClick = {
                    val e = ne.toDoubleOrNull(); val q = nq.toDoubleOrNull()
                    if (nt.isNotBlank() && e != null && q != null && e > 0 && q > 0) {
                        store.positions = store.positions + Position(nt.trim(), e, q); pos = store.positions; nt = ""; ne = ""; nq = ""
                    }
                }) { Text("Add position") }
            }
        }

        GCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Risk settings", fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    NumField("Capital", capital, { capital = it; it.toDoubleOrNull()?.let { v -> if (v > 0) store.capital = v } }, Modifier.weight(1f))
                    NumField("Risk per trade %", risk, { risk = it; it.toDoubleOrNull()?.let { v -> if (v > 0) store.riskPct = v } }, Modifier.weight(1f))
                }
                NumField("Cost per side % (brokerage + taxes)", cost, { cost = it; it.toDoubleOrNull()?.let { v -> if (v >= 0) store.cost = v / 100 } }, Modifier.fillMaxWidth())
                NumField("Weekly loss limit % of capital (0 = off)", lim, { lim = it; it.toDoubleOrNull()?.let { v -> if (v >= 0) store.lossLimit = v } }, Modifier.fillMaxWidth())
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("Alerts (BUY/SELL flips, stop hit, target reached)")
                        Muted("Checks watchlist, holdings and price alerts every 15 minutes, plus a morning summary after 9 am.", 11)
                    }
                    Switch(checked = alerts, onCheckedChange = {
                        alerts = it; store.alerts = it; Alerts.schedule(ctx, it)
                        if (it && Build.VERSION.SDK_INT >= 33) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    })
                }
            }
        }
        Muted("Educational tool, not financial advice.", 11)
    }
}

// ---------------- Backtest ----------------

@Composable
fun BacktestTab(ticker: String, params: Params, onParams: (Params) -> Unit, store: Store) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf("") }
    var bt by remember { mutableStateOf<Bt?>(null) }
    var tn by remember { mutableStateOf<Tune?>(null) }

    Page {
        Text("Backtest · $ticker", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        Muted("Replays the signals over the last two years: buy at the next open after a confirmed BUY, exit on a confirmed SELL or the trailing ATR stop, minus costs. Change the stock on the Analyze tab.")
        Text("Timeline", fontSize = 13.sp)
        Chips(Horizon.values().toList(), params.hz, { it.short() }) { onParams(params.copy(hz = it)); bt = null }
        Text("Strictness (score needed)", fontSize = 13.sp)
        Chips(listOf(2, 3), params.threshold, { "±$it" }) { onParams(params.copy(threshold = it)); bt = null }
        Text("Stop width (× daily range)", fontSize = 13.sp)
        Chips(listOf(1.5, 2.0, 3.0), params.stopMult, { "$it×" }) { onParams(params.copy(stopMult = it)); bt = null }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = busy.isEmpty(), onClick = {
                scope.launch {
                    busy = "Running…"
                    try {
                        bt = withContext(Dispatchers.Default) {
                            val x = Ind(Repo.candles(ticker, 60_000), params.hz); backtest(x, params, 0, x.n, store.cost)
                        }
                    } catch (e: Exception) { busy = "Failed: " + (e.message ?: "error"); return@launch }
                    busy = ""
                }
            }) { Text("Run backtest") }
            OutlinedButton(enabled = busy.isEmpty(), onClick = {
                scope.launch {
                    busy = "Tuning…"
                    try {
                        tn = withContext(Dispatchers.Default) { tune(Repo.candles(ticker, 60_000), store.cost) }
                        if (tn == null) { busy = "Not enough history or trades to tune"; return@launch }
                    } catch (e: Exception) { busy = "Failed: " + (e.message ?: "error"); return@launch }
                    busy = ""
                }
            }) { Text("Tune for this stock") }
        }
        if (busy.isNotEmpty()) Muted(busy, 13)

        bt?.let { r ->
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Result", fontWeight = FontWeight.Bold)
                    Text("Trades: ${r.trades.size} · Win rate ${pc(r.winRate)}")
                    Text("Average win ${pc(r.avgWin)} · Average loss ${pc(r.avgLoss)}")
                    Text("Strategy return ${pc(r.strat)} vs buy & hold ${pc(r.hold)}")
                    Text("Worst drop from a peak: ${pc(r.maxDd)}")
                    Text("Stopped out: ${r.trades.count { it.stopped }} of ${r.trades.size} trades")
                    Text(if (r.strat > r.hold) "Beat simply holding on this stock." else "Did not beat simply holding on this stock.",
                        color = if (r.strat > r.hold) Green else Amber)
                    Muted("Uses price factors only (news and fundamentals are not available historically). Costs of ${"%.2f".format(store.cost * 100)}% per side are included.", 11)
                }
            }
        }
        tn?.let { t ->
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("Best settings found", fontWeight = FontWeight.Bold)
                    Text("${t.p.hz.label} timeline · strictness ±${t.p.threshold} · stop ${t.p.stopMult}×")
                    Text("First 70% of history (used to choose): ${pc(t.train)}")
                    Text("Last 30% (never used to choose): ${pc(t.test)} vs buy & hold ${pc(t.hold)}, ${t.trades} trades, worst drop ${pc(t.dd)}")
                    Muted("If the last 30% is much worse than the first 70%, the settings were fitted to the past and may not hold up.", 11)
                    Button(onClick = { onParams(t.p); bt = null }) { Text("Use these settings") }
                }
            }
        }
        Muted("Past results do not guarantee future returns. Educational tool, not financial advice.", 11)
    }
}


// ---------------- AI analyst ----------------

@Composable
fun AiTab(ticker: String, snapshot: String, store: Store) {
    val scope = rememberCoroutineScope()
    var hasKey by remember { mutableStateOf(store.apiKey.isNotBlank()) }
    var editing by remember { mutableStateOf(false) }
    var keyInput by remember { mutableStateOf("") }
    var modelInput by remember { mutableStateOf(store.model) }
    var msgs by remember(ticker) { mutableStateOf<List<Pair<String, String>>>(emptyList()) }
    var q by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var err by remember { mutableStateOf("") }

    fun ask(text: String) {
        if (text.isBlank() || busy || snapshot.isBlank()) return
        val h = msgs + ("user" to text.trim())
        msgs = h; q = ""; busy = true; err = ""
        scope.launch {
            try {
                val r = Ai.chat(store.apiKey, store.model, Ai.SYSTEM + "\n\nCURRENT DATA\n" + snapshot, h)
                msgs = msgs + ("assistant" to r)
            } catch (e: Exception) { err = "Couldn’t get an answer: " + (e.message ?: "request failed") }
            busy = false
        }
    }

    Page {
        Text("AI analyst · $ticker", fontSize = 22.sp, fontWeight = FontWeight.Bold)
        if (!hasKey || editing) {
            GCard(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Connect Claude", fontWeight = FontWeight.Bold)
                    Muted("Paste your own API key from console.anthropic.com. It stays on this phone and is sent only to Anthropic. " +
                        "Each question costs a small amount on your account. Don’t share this app with others with your key inside.", 12)
                    OutlinedTextField(value = keyInput, onValueChange = { keyInput = it }, singleLine = true,
                        label = { Text("API key") }, visualTransformation = PasswordVisualTransformation(), modifier = Modifier.fillMaxWidth())
                    OutlinedTextField(value = modelInput, onValueChange = { modelInput = it }, singleLine = true,
                        label = { Text("Model name") }, modifier = Modifier.fillMaxWidth())
                    Button(onClick = {
                        if (keyInput.isNotBlank()) store.apiKey = keyInput
                        store.model = modelInput
                        hasKey = store.apiKey.isNotBlank(); editing = false; keyInput = ""
                    }) { Text("Save") }
                }
            }
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Muted("🔑 Key saved · model ${store.model}", 12)
                TextButton(onClick = { editing = true }) { Text("Change") }
                if (msgs.isNotEmpty()) TextButton(onClick = { msgs = emptyList() }) { Text("Clear chat") }
            }
            if (snapshot.isBlank()) {
                Text("Open a stock on the Analyze tab first. The AI answers from that screen’s numbers.")
            } else {
                if (msgs.isEmpty()) {
                    Muted("Ask about the stock currently open on the Analyze tab.", 13)
                    listOf("Explain this reading in simple words", "What are the biggest risks here?",
                        "What would turn this into a SELL?", "Should I buy now or wait?").forEach {
                        OutlinedButton(onClick = { ask(it) }, modifier = Modifier.fillMaxWidth()) { Text(it) }
                    }
                }
                msgs.forEach { (role, text) ->
                    GCard(
                        Modifier.fillMaxWidth(),
                        container = if (role == "user") MaterialTheme.colorScheme.primaryContainer
                        else MaterialTheme.colorScheme.surfaceVariant
                    ) { Text(text, Modifier.padding(12.dp), fontSize = 14.sp) }
                }
                if (busy) Muted("Thinking…", 13)
                if (err.isNotEmpty()) Text(err, color = Red, fontSize = 13.sp)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(value = q, onValueChange = { q = it }, label = { Text("Ask a question") },
                        modifier = Modifier.weight(1f))
                    Button(enabled = !busy, onClick = { ask(q) }) { Text("Send") }
                }
            }
        }
        Muted("AI answers can be wrong and are not financial advice. The AI only explains the app’s numbers; it cannot predict prices.", 11)
    }
}
