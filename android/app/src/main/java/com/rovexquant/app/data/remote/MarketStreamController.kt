package com.rovexquant.app.data.remote

import android.os.Handler
import android.os.Looper
import com.rovexquant.app.data.model.MarketTick
import com.rovexquant.app.data.model.MarketDepthLevel
import com.rovexquant.app.data.model.MarketOhlc
import com.rovexquant.app.data.model.OptionGreeks
import com.rovexquant.app.data.model.QuantSession
import com.rovexquant.app.data.repository.MarketStream
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

private const val FRAME_QUEUE_CAPACITY = 64
private const val DASHBOARD_COALESCE_MS = 250L

internal fun marketStreamStatusForQuotes(quotes: List<MarketTick>): String {
    if (quotes.isEmpty()) return "Connected · waiting for verified quotes"
    return if (quotes.any { it.quality == "VALID" }) {
        "Live · Upstox V3"
    } else {
        "Connected · stale market snapshot"
    }
}

/** Latest-value merge: tick snapshots are replaceable; they are not durable OHLCV events. */
internal fun mergeLatestMarketTicks(
    destination: MutableMap<String, MarketTick>,
    incoming: List<MarketTick>
) {
    incoming.forEach { tick ->
        val previous = destination[tick.instrumentKey]
        destination[tick.instrumentKey] = if (previous == null) tick else mergeMarketTick(previous, tick)
    }
}

internal fun mergeMarketTick(previous: MarketTick, incoming: MarketTick): MarketTick {
    val isFullObservation = incoming.feedMode == "fullFeed" || incoming.feedMode == "firstLevelWithGreeks"
    return incoming.copy(
        lastTradeQuantity = incoming.lastTradeQuantity ?: previous.lastTradeQuantity,
        averageTradedPrice = incoming.averageTradedPrice ?: previous.averageTradedPrice,
        volumeTradedToday = incoming.volumeTradedToday ?: previous.volumeTradedToday,
        openInterest = incoming.openInterest ?: previous.openInterest,
        impliedVolatility = incoming.impliedVolatility ?: previous.impliedVolatility,
        totalBuyQuantity = incoming.totalBuyQuantity ?: previous.totalBuyQuantity,
        totalSellQuantity = incoming.totalSellQuantity ?: previous.totalSellQuantity,
        indicativeEquilibriumPrice = incoming.indicativeEquilibriumPrice ?: previous.indicativeEquilibriumPrice,
        referencePrice = incoming.referencePrice ?: previous.referencePrice,
        indicativeEquilibriumQuantity = incoming.indicativeEquilibriumQuantity ?: previous.indicativeEquilibriumQuantity,
        totalImbalanceQuantity = incoming.totalImbalanceQuantity ?: previous.totalImbalanceQuantity,
        marketImbalanceQuantity = incoming.marketImbalanceQuantity ?: previous.marketImbalanceQuantity,
        casEligible = incoming.casEligible ?: previous.casEligible,
        marketDepth = if (incoming.marketDepthPresent) incoming.marketDepth else previous.marketDepth,
        marketDepthPresent = incoming.marketDepthPresent || previous.marketDepthPresent,
        ohlc = if (incoming.ohlcPresent) incoming.ohlc else previous.ohlc,
        ohlcPresent = incoming.ohlcPresent || previous.ohlcPresent,
        aggregatedOhlc = incoming.aggregatedOhlc.ifEmpty { previous.aggregatedOhlc },
        optionGreeks = incoming.optionGreeks ?: previous.optionGreeks,
        fullFeedReceivedAt = if (isFullObservation) incoming.receivedAt else previous.fullFeedReceivedAt
    )
}

/**
 * Builds bounded 5m/15m/1h bars from Upstox's live I1 candle snapshots.
 * The I1 row is replaced by timestamp on each update, so cumulative minute
 * volume is never double-counted when Upstox refreshes the same minute.
 */
internal class LiveCandleAggregator(
    private val maxMinuteBarsPerInstrument: Int = 500
) {
    private val minuteBars = mutableMapOf<String, LinkedHashMap<java.time.Instant, MarketOhlc>>()

    init {
        require(maxMinuteBarsPerInstrument in 60..10_000)
    }

    fun update(tick: MarketTick): List<MarketOhlc> {
        val source = tick.ohlc.firstOrNull { it.interval == "I1" } ?: return emptyList()
        val instant = runCatching {
            java.time.Instant.parse(source.timestamp?.replace("+00:00", "Z") ?: return emptyList())
        }.getOrNull() ?: return emptyList()
        val byMinute = minuteBars.getOrPut(tick.instrumentKey) { linkedMapOf() }
        byMinute[instant] = source
        while (byMinute.size > maxMinuteBarsPerInstrument) {
            val oldest = byMinute.keys.minOrNull() ?: break
            byMinute.remove(oldest)
        }
        val ordered = byMinute.entries.sortedBy { it.key }
        val marketZone = java.time.ZoneId.of("Asia/Kolkata")
        val sessionStart = instant.atZone(marketZone).toLocalDate()
            .atTime(9, 15).atZone(marketZone).toInstant()
        val elapsedFromOpen = java.time.Duration.between(sessionStart, instant).seconds
        if (elapsedFromOpen < 0L) return emptyList()
        return listOf(5, 15, 60).mapNotNull { minutes ->
            val bucketSeconds = minutes * 60L
            val bucketStart = sessionStart.plusSeconds(
                (elapsedFromOpen / bucketSeconds) * bucketSeconds
            )
            val members = ordered.filter { (time, _) ->
                time.epochSecond >= bucketStart.epochSecond &&
                    time.epochSecond < bucketStart.epochSecond + bucketSeconds
            }.map { it.value }
            if (members.isEmpty()) null else MarketOhlc(
                interval = "A$minutes",
                open = members.first().open,
                high = members.maxOf { it.high },
                low = members.minOf { it.low },
                close = members.last().close,
                volume = if (members.all { it.volume != null }) members.sumOf { it.volume!! } else null,
                timestamp = bucketStart.toString()
            )
        }
    }

    fun clear() = minuteBars.clear()
}

class MarketStreamController(
    private val session: QuantSession,
    private val onStatus: (String) -> Unit,
    private val onTicks: (List<MarketTick>) -> Unit,
    private val subscriptionMode: String = "ltpc"
) : MarketStream {
    private val client = OkHttpClient.Builder()
        .pingInterval(20, TimeUnit.SECONDS)
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val handler = Handler(Looper.getMainLooper())
    private val supervisor = SupervisorJob()
    private val scope = CoroutineScope(supervisor + Dispatchers.Default)
    private val candleAggregator = LiveCandleAggregator()
    private val droppedFrames = AtomicLong(0)
    private val malformedFrames = AtomicLong(0)
    private val incomingFrames = Channel<String>(
        capacity = FRAME_QUEUE_CAPACITY,
        onBufferOverflow = BufferOverflow.DROP_OLDEST,
        onUndeliveredElement = { droppedFrames.incrementAndGet() }
    )
    private val mutableChartTicks = MutableSharedFlow<List<MarketTick>>(
        replay = 0,
        extraBufferCapacity = 32,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private val mutableDashboardTicks = MutableSharedFlow<List<MarketTick>>(
        replay = 0,
        extraBufferCapacity = 1,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
    private var dashboardCollector: Job? = null
    private var ingestWorker: Job? = null
    @Volatile private var socket: WebSocket? = null
    @Volatile private var stopped = false
    @Volatile private var attempts = 0
    @Volatile private var keys: List<String> = emptyList()
    private val retry = Runnable { connect() }

    override val chartTicks = mutableChartTicks.asSharedFlow()

    override val droppedFrameCount: Long
        get() = droppedFrames.get()

    init {
        dashboardCollector = scope.launch(Dispatchers.Main.immediate) {
            mutableDashboardTicks.collect { ticks ->
                if (!stopped && ticks.isNotEmpty()) onTicks(ticks)
            }
        }
        ingestWorker = scope.launch(Dispatchers.Default) {
            consumeFrames()
        }
    }

    override fun start(instrumentKeys: List<String>) {
        if (stopped) {
            emitStatus("Market stream has been stopped; create a new stream to reconnect")
            return
        }
        keys = instrumentKeys.distinct()
        if (keys.isEmpty()) {
            emitStatus("No verified NSE instruments found")
            return
        }
        val maximumKeys = when (subscriptionMode) {
            "ltpc" -> 5000
            "full" -> 2000
            else -> {
                emitStatus("Unsupported Upstox subscription mode")
                return
            }
        }
        if (keys.size > maximumKeys) {
            emitStatus("Instrument selection exceeds Upstox $subscriptionMode subscription limit ($maximumKeys)")
            return
        }
        connect()
    }

    override fun stop() {
        if (stopped) return
        stopped = true
        handler.removeCallbacks(retry)
        incomingFrames.close()
        socket?.close(1000, "App leaving market screen")
        socket = null
        client.dispatcher.cancelAll()
        client.connectionPool.evictAll()
        scope.cancel()
        candleAggregator.clear()
    }

    private fun emitStatus(value: String) {
        handler.post { if (!stopped) onStatus(value) }
    }

    private fun connect() {
        if (stopped || keys.isEmpty()) return
        emitStatus(if (attempts == 0) "Connecting" else "Reconnecting $attempts")
        val wsUrl = session.baseUrl.replaceFirst("https://", "wss://") + "/api/v1/app/market/stream"
        val request = Request.Builder().url(wsUrl)
            .header("Authorization", "Bearer ${session.accessToken}")
            .build()
        socket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                emitStatus("Connected · awaiting ticks")
                val subscription = JSONObject()
                    .put("instrument_keys", JSONArray(keys))
                    .put("mode", subscriptionMode)
                if (!webSocket.send(subscription.toString())) {
                    emitStatus("Subscription send rejected · reconnecting")
                    webSocket.cancel()
                    scheduleRetry()
                }
            }

            override fun onMessage(webSocket: WebSocket, text: String) {
                if (stopped) return
                // OkHttp callback threads only enqueue. JSON parsing never runs here.
                incomingFrames.trySend(text)
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (stopped) return
                if (response?.code == 401 || response?.code == 403) {
                    emitStatus("Sign in again · session rejected")
                    return
                }
                emitStatus("Stream unavailable")
                scheduleRetry()
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (stopped) return
                if (code == 4401) {
                    emitStatus("Session expired · sign in again")
                    return
                }
                if (code == 4400) return
                scheduleRetry()
            }
        })
    }

    private suspend fun consumeFrames() {
        while (currentCoroutineContext().isActive) {
            val first = incomingFrames.receiveCatching().getOrNull() ?: break
            val latestByInstrument = linkedMapOf<String, MarketTick>()
            processFrame(first, latestByInstrument)

            val deadlineNanos = System.nanoTime() + DASHBOARD_COALESCE_MS * 1_000_000L
            while (currentCoroutineContext().isActive) {
                val remainingNanos = deadlineNanos - System.nanoTime()
                if (remainingNanos <= 0L) break
                val next = withTimeoutOrNull((remainingNanos / 1_000_000L).coerceAtLeast(1L)) {
                    incomingFrames.receiveCatching().getOrNull()
                } ?: break
                processFrame(next, latestByInstrument)
            }

            if (latestByInstrument.isNotEmpty()) {
                mutableDashboardTicks.tryEmit(latestByInstrument.values.toList())
            }
        }
    }

    private fun processFrame(
        frame: String,
        latestByInstrument: MutableMap<String, MarketTick>
    ) {
        try {
            val json = JSONObject(frame)
            when (json.optString("type")) {
                "error" -> {
                    emitStatus(json.optString("message", "Stream error"))
                    return
                }
                "upstream_text" -> {
                    emitStatus("Upstox sent an unexpected text frame; expected binary Protobuf data")
                    return
                }
            }
            if (json.optString("type") == "market_info") {
                val status = json.optJSONObject("market_info")?.optJSONObject("segment_status")
                val equityStatus = status?.optString("NSE_EQ")?.takeIf { it.isNotBlank() && it != "null" }
                val indexStatus = status?.optString("NSE_INDEX")?.takeIf { it.isNotBlank() && it != "null" }
                val summary = listOfNotNull(
                    equityStatus?.let { "NSE_EQ $it" },
                    indexStatus?.let { "NSE_INDEX $it" }
                ).joinToString(" · ")
                emitStatus(if (summary.isNotBlank()) "Exchange status · $summary" else "Exchange status updated")
                return
            }
            val quotes = json.optJSONArray("quotes") ?: return
            val parsedTicks = buildList {
                for (index in 0 until quotes.length()) {
                    val quote = quotes.optJSONObject(index) ?: continue
                    val key = quote.optString("instrument_key")
                    val ltp = quote.optDouble("last_price", Double.NaN)
                    if (key.isBlank() || !ltp.isFinite() || ltp <= 0.0) continue
                    val depthJson = quote.optJSONArray("market_depth")
                    val depth = buildList {
                        if (depthJson != null) for (depthIndex in 0 until depthJson.length()) {
                            val level = depthJson.optJSONObject(depthIndex) ?: continue
                            add(MarketDepthLevel(
                                bidPrice = level.optDouble("bid_price", Double.NaN).takeIf { it.isFinite() && it > 0 },
                                bidQuantity = level.optLong("bid_quantity", -1L).takeIf { it >= 0 },
                                askPrice = level.optDouble("ask_price", Double.NaN).takeIf { it.isFinite() && it > 0 },
                                askQuantity = level.optLong("ask_quantity", -1L).takeIf { it >= 0 }
                            ))
                        }
                    }
                    val ohlcJson = quote.optJSONArray("ohlc")
                    val ohlc = buildList {
                        if (ohlcJson != null) for (candleIndex in 0 until ohlcJson.length()) {
                            val candle = ohlcJson.optJSONObject(candleIndex) ?: continue
                            val open = candle.optDouble("open", Double.NaN)
                            val high = candle.optDouble("high", Double.NaN)
                            val low = candle.optDouble("low", Double.NaN)
                            val close = candle.optDouble("close", Double.NaN)
                            if (!open.isFinite() || !high.isFinite() || !low.isFinite() || !close.isFinite()) continue
                            add(MarketOhlc(
                                interval = candle.optString("interval"),
                                open = open, high = high, low = low, close = close,
                                volume = candle.optLong("volume", -1L).takeIf { it >= 0 },
                                timestamp = candle.optString("timestamp").takeIf { it.isNotBlank() && it != "null" }
                            ))
                        }
                    }
                    val greeksJson = quote.optJSONObject("option_greeks")
                    val greeks = greeksJson?.let {
                        OptionGreeks(
                            delta = it.optDouble("delta", Double.NaN).takeIf { it.isFinite() },
                            theta = it.optDouble("theta", Double.NaN).takeIf { it.isFinite() },
                            gamma = it.optDouble("gamma", Double.NaN).takeIf { it.isFinite() },
                            vega = it.optDouble("vega", Double.NaN).takeIf { it.isFinite() },
                            rho = it.optDouble("rho", Double.NaN).takeIf { it.isFinite() }
                        )
                    }
                    add(MarketTick(
                        instrumentKey = key,
                        lastPrice = ltp,
                        previousClose = quote.optDouble("previous_close", Double.NaN).takeIf { it.isFinite() && it > 0 },
                        changePercent = quote.optDouble("change_percent", Double.NaN).takeIf { it.isFinite() },
                        exchangeTimestamp = quote.optString("exchange_timestamp").takeIf { it.isNotBlank() && it != "null" },
                        receivedAt = quote.optString("received_at"),
                        quality = quote.optString("quality", "UNKNOWN"),
                        lastTradeQuantity = quote.optLong("last_trade_quantity", -1L).takeIf { it >= 0 },
                        feedMode = quote.optString("feed_mode").takeIf { it.isNotBlank() },
                        fullFeedReceivedAt = quote.optString("received_at").takeIf {
                            quote.optString("feed_mode") == "fullFeed" || quote.optString("feed_mode") == "firstLevelWithGreeks"
                        },
                        averageTradedPrice = quote.optDouble("average_traded_price", Double.NaN).takeIf { it.isFinite() && it > 0 },
                        volumeTradedToday = quote.optLong("volume_traded_today", -1L).takeIf { it >= 0 },
                        openInterest = quote.optDouble("open_interest", Double.NaN).takeIf { it.isFinite() && it > 0 },
                        impliedVolatility = quote.optDouble("implied_volatility", Double.NaN).takeIf { it.isFinite() && it > 0 },
                        totalBuyQuantity = quote.optLong("total_buy_quantity", -1L).takeIf { it >= 0 },
                        totalSellQuantity = quote.optLong("total_sell_quantity", -1L).takeIf { it >= 0 },
                        indicativeEquilibriumPrice = quote.optDouble("indicative_equilibrium_price", Double.NaN).takeIf { it.isFinite() && it > 0 },
                        referencePrice = quote.optDouble("reference_price", Double.NaN).takeIf { it.isFinite() && it > 0 },
                        indicativeEquilibriumQuantity = quote.optLong("indicative_equilibrium_quantity", -1L).takeIf { it >= 0 },
                        totalImbalanceQuantity = quote.optLong("total_imbalance_quantity", Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE },
                        marketImbalanceQuantity = quote.optLong("market_imbalance_quantity", Long.MIN_VALUE).takeIf { it != Long.MIN_VALUE },
                        casEligible = if (quote.has("cas_eligible")) quote.optBoolean("cas_eligible") else null,
                        marketDepth = depth,
                        marketDepthPresent = quote.has("market_depth"),
                        ohlc = ohlc,
                        ohlcPresent = quote.has("ohlc"),
                        optionGreeks = greeks
                    ))
                }
            }
            if (parsedTicks.isNotEmpty()) {
                // Chart consumers receive each parsed frame through a bounded flow.
                // Derived bars are built from authoritative I1 candle snapshots.
                val enrichedTicks = parsedTicks.map { tick ->
                    tick.copy(aggregatedOhlc = candleAggregator.update(tick))
                }
                mutableChartTicks.tryEmit(enrichedTicks)
                mergeLatestMarketTicks(latestByInstrument, enrichedTicks)
            }
            if (json.optString("type") == "initial_feed" || json.optString("type") == "live_feed") {
                attempts = 0
                emitStatus(marketStreamStatusForQuotes(parsedTicks))
            }
        } catch (_: Exception) {
            malformedFrames.incrementAndGet()
            emitStatus("Invalid market message")
        }
    }

    private fun scheduleRetry() {
        if (stopped || attempts >= 8) return
        attempts += 1
        val delay = (1000L shl (attempts - 1).coerceAtMost(5)).coerceAtMost(30000L)
        handler.removeCallbacks(retry)
        handler.postDelayed(retry, delay)
    }
}
