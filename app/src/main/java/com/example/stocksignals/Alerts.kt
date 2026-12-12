package com.example.stocksignals

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import kotlin.math.max

object Alerts {
    private const val CH = "signals"

    fun notify(ctx: Context, id: Int, title: String, text: String) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ctx.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        if (Build.VERSION.SDK_INT >= 26) {
            ctx.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CH, "Signal alerts", NotificationManager.IMPORTANCE_DEFAULT))
        }
        val n = NotificationCompat.Builder(ctx, CH)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle(title).setContentText(text).setAutoCancel(true).build()
        NotificationManagerCompat.from(ctx).notify(id, n)
    }

    /** Android allows background checks at most every 15 minutes. */
    fun schedule(ctx: Context, on: Boolean) {
        val wm = WorkManager.getInstance(ctx)
        if (on) {
            val req = PeriodicWorkRequestBuilder<AlertWorker>(15, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()).build()
            wm.enqueueUniquePeriodicWork("alerts", ExistingPeriodicWorkPolicy.UPDATE, req)
        } else wm.cancelUniqueWork("alerts")
    }
}

class AlertWorker(ctx: Context, wp: WorkerParameters) : CoroutineWorker(ctx, wp) {
    override suspend fun doWork(): ListenableWorker.Result {
        val st = Store(applicationContext); val p = st.params(); val pos = st.positions; val wl = st.watchlist
        val tickers = (wl + pos.map { it.t } + st.priceAlerts.map { it.t }).distinct()
        var id = 100
        val buys = ArrayList<String>(); val sells = ArrayList<String>(); val near = ArrayList<String>()
        val pa = st.priceAlerts.toMutableList()
        for (t in tickers) {
            try {
                val cs = Repo.candles(t, 0)
                if (cs.size < 130) continue
                val x = Ind(cs, p.hz); val i = x.n - 1; val last = x.c[i]
                val d = x.signal(i, 0, p).dir
                val act = if (d == 1) "BUY" else if (d == -1) "SELL" else "HOLD"
                if (t in wl) { if (act == "BUY") buys.add(t) else if (act == "SELL") sells.add(t) }
                val pv = x.parts(i)
                st.logSignal(t, act, last, p.hz.name, TECH_KEYS.indices.joinToString(",") { k -> "${TECH_KEYS[k]}:${pv[k]}" })
                if (act != st.lastAction(t)) {
                    st.setLastAction(t, act)
                    if (act != "HOLD") Alerts.notify(applicationContext, id++, "$act signal: $t", "Price ${"%.2f".format(last)} (${p.hz.label} view)")
                }
                pos.firstOrNull { it.t == t }?.let { ps ->
                    val stop = max(ps.entry - p.stopMult * x.atr[i], x.chand(i, p)); val tgt = x.target(i, p).first
                    if (last > stop && last <= stop * 1.03) near.add(t)
                    val state = if (last <= stop) "STOP" else if (last >= tgt) "TARGET" else ""
                    if (state != st.lastAction("$t|pos")) {
                        st.setLastAction("$t|pos", state)
                        if (state == "STOP") Alerts.notify(applicationContext, id++, "Stop-loss hit: $t", "Price ${"%.2f".format(last)} is at or below your stop ${"%.2f".format(stop)}")
                        if (state == "TARGET") Alerts.notify(applicationContext, id++, "Target reached: $t", "Price ${"%.2f".format(last)} reached ${"%.2f".format(tgt)}")
                    }
                }
                pa.filter { it.t == t }.forEach { al ->
                    if ((al.above && last >= al.price) || (!al.above && last <= al.price)) {
                        Alerts.notify(applicationContext, id++, "Price alert: $t",
                            "Price ${"%.2f".format(last)} is ${if (al.above) "above" else "below"} ${"%.2f".format(al.price)}")
                        pa.remove(al)
                    }
                }
            } catch (e: Exception) { /* skip this ticker, try again next run */ }
        }
        st.priceAlerts = pa
        try { ForwardTest.record(st); ForwardTest.settle(st) } catch (e: Exception) { }
        try { PullbackTest.record(st); PullbackTest.settle(st) } catch (e: Exception) { }

        val cal = java.util.Calendar.getInstance()
        val today = "${cal.get(java.util.Calendar.YEAR)}-${cal.get(java.util.Calendar.DAY_OF_YEAR)}"
        if (tickers.isNotEmpty() && cal.get(java.util.Calendar.HOUR_OF_DAY) >= 9 && st.lastAction("summary") != today) {
            st.setLastAction("summary", today)
            val sb = StringBuilder("Watchlist: ${buys.size} BUY")
            if (buys.isNotEmpty()) sb.append(" (${buys.take(3).joinToString(", ")})")
            sb.append(", ${sells.size} SELL")
            if (sells.isNotEmpty()) sb.append(" (${sells.take(3).joinToString(", ")})")
            if (near.isNotEmpty()) sb.append(". Near stop-loss: ${near.take(3).joinToString(", ")}")
            Alerts.notify(applicationContext, 900, "Samridhi morning summary", sb.toString())
        }
        return ListenableWorker.Result.success()
    }
}
