# Samridhi Pullback (separate app: installs next to the original Samridhi, does not replace it)

Tabs: Analyze, Watchlist, Portfolio, Backtest.

## What it does
- BUY / HOLD / SELL on ~1 week, ~1 month or ~3 month timelines.
- Technical score: trend, MACD, RSI, Bollinger bands, recent return, volume.
- Safety filters: ADX (ignore choppy markets), weekly-trend filter (no buys against a falling weekly trend),
  2-day confirmation, minimum reward-to-risk for buys.
- Context score: market index trend, fundamentals (earnings growth, debt, P/E), news headline sentiment,
  your own view slider, earnings-date warning.
- Risk plan: ATR stop-loss, trailing stop, target, reward-to-risk, position-size calculator.
- Watchlist ranked by score; Portfolio with P/L, stops, targets and exit status.
- Alerts (notifications) for BUY/SELL flips, stop hit and target reached (checked about every 15 minutes).
- Backtest with trades, win rate, average win/loss, drawdown vs buy-and-hold, costs included, and a
  "tune for this stock" option that checks the chosen settings on unseen data.

## Build and install
1. Install Android Studio (developer.android.com/studio).
2. File > Open > this Samridhi folder. Accept prompts to download Gradle and Android SDK 34.
   Wait for the Gradle sync to finish.
3. Run on a phone with USB debugging, or Build > Build APK(s) and install the APK.

## Honest limits
- Prices come from Yahoo's unofficial public endpoints: usually delayed, can change or rate-limit.
  Fundamentals need a Yahoo "crumb" request and may be unavailable; the app then skips that factor.
- Sector trend is not included (market index only). News sentiment is a rough keyword count.
- Background alerts and the watchlist use price signals only; the Analyze tab adds the full context.
- For true real-time prices replace Api.chart() in Data.kt with a broker API (Zerodha Kite Connect,
  Upstox, Angel One SmartAPI, Dhan, Alpaca, Polygon). Keep returning List<Candle>.

Educational tool, not financial advice.

## Get an APK without installing Android Studio (GitHub Actions)
1. Create a free GitHub account and a new repository.
2. Upload the contents of this folder (app, gradle, build.gradle.kts, settings.gradle.kts, gradle.properties).
3. In the repository choose Add file > Create new file, name it `.github/workflows/build.yml`, paste in build.yml, commit.
4. Open the Actions tab, wait for "Build APK" to finish (about 5 minutes), open the run, download `Samridhi-debug-apk`.
5. Unzip it, copy app-debug.apk to your phone, open it, and allow "Install unknown apps" when asked.

## AI features (added in 2.1)
- AI tab: chat with Claude about the stock open on the Analyze tab. It answers only from the app's numbers.
  Needs your own API key (console.anthropic.com); paste it in the AI tab. Stored on the phone only.
  The model name is editable in the same box in case Anthropic retires or renames models.
- AI news score: with a key saved, headlines are scored by Claude (replaces the keyword count). Without a key the keyword score is used.
- ML model: a small on-device model estimates the chance the price is higher in 5 / 20 / 60 days (matching the timeline).
  It is trained on the first 70% of history and used in the score only when it beats a naive guess on the unseen last 30%.
  Otherwise it is shown but ignored. It is not part of the backtest.
- Never publish this app with your key inside. For a shared app, put the key on your own server instead.

## Look and feel (2.2)
Restyled in the spirit of popular Indian investing apps: white background, teal-green accent, big price header with
green/red change, area chart with 1W/1M/3M pills, flat bordered cards, key-number grid, watchlist rows with mini
trend lines, holdings summary on the Portfolio tab. Light and dark modes. No third-party logos or names are used.

## Clear-direction features (2.3)
- Analyze: "What to do now" verdict with confidence, entry/stop/target/size, 1W/1M/3M agreement, levels to watch
  with one-tap price alerts, a "don't chase" filter (no buys after +8% in 5 days), weekly loss-limit pause.
- Markets: Watchlist (+ price alerts), Scanner (Nifty 50 by default, editable), Calendar (results, ex-dividend, your own events).
- Portfolio: Holdings with hold/add/trim/exit advice and concentration warnings, Paper trading, Journal with win rate.
- Insights: Backtest, Track record (every signal the app gave is saved and checked later).
- Sector trend added to the context score. Morning summary notification (needs alerts on).

## Real-time prices (not built)
Needs a broker or data-vendor API key, which I can't test from here. All price loading goes through Api.chart() in Data.kt;
replace its body with your provider's call (Upstox, Zerodha Kite Connect, Angel One SmartAPI, Dhan, Alpaca, Polygon)
and return candles in ascending time order. RBI policy dates are not built in; add them in Markets > Calendar.

## Self-correction (2.4)
- Every saved signal records which checks voted (trend, MACD, RSI, Bollinger, return, volume, market, sector, fundamentals, news, ML).
- Insights > Track record shows how often each check has been right, overall and for the open stock.
- Reweighting: once a stock has 20+ checked results (or 30+ overall) and a check has 15+ votes, its weight moves between 0.5x and 1.5x.
- Confidence discount: if fewer than 4 of the last 10 signals on a stock were right, confidence is lowered and the plan warns you.
- Monthly re-tune per stock (when you open it): strictness and stop width change only if they also win on the unseen last 30% of history.
- Every change is listed in plain words with an Undo button; one switch turns self-correction off.
- "Why was this wrong?" asks Claude to review the recorded facts (needs your key in the AI tab).
- The backtest and chart markers use the unweighted rules.

## Forward test (2.5)
Insights > Forward test records every BUY/SELL signal as it happens, with entry price, planned stop and planned exit date,
then settles it after costs and compares it with NIFTY (S&P 500 for non-Indian stocks) over the same days. Rules and the
stock list are frozen when the test starts, so nothing can be fitted afterwards. It records when the app is opened, and in
the background if alerts are on. Self-correction is now OFF by default so the rules stay fixed while testing.

## Pullback paper rule (2.6)
Insights > Forward test now ends with a second, separate paper log for one FIXED rule: the 50-day average above the 200-day
average, price 3%+ below its 20-day average, buy the next open, sell after 42 trading days or an 8% fall from the peak close,
at most 5 open, 0.2% costs per side, Nifty 50 list. It is never tuned. In past tests (2009-2015, 2016-2021, 2022 onwards) it was
profitable per trade but did not beat holding a basket of the same stocks, and its worst falls were deeper. Paper only, not advice.

### Automatic paper account (2.6.1)
The pullback log now runs a fake ₹1,00,000 account by itself. About every 6 hours (even with alerts off, if Android allows it) and
whenever the app opens, it checks the Nifty 50 list on FINISHED daily candles only, buys at the next open, sells by the rule, and
updates the account. Each trade uses 1/5 of the account; open trades count at cost. A notification appears when a paper buy is
recorded. Android may delay background work to save battery, so a missed day is possible; the entry price is always the real open.

### Fuller logging (2.6.2)
- Signals that fired while all 5 slots were taken are saved ("Signals not traded") instead of being dropped.
- One account snapshot per day (value at latest prices, NIFTY close) gives a daily curve, the worst fall so far, and account vs NIFTY since start.
- Three CSV buttons: Trades, Daily account, Skipped signals. A monthly notification reminds you to copy them, because the log lives only on the phone.
