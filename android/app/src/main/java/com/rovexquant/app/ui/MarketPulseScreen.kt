package com.rovexquant.app.ui

import com.rovexquant.app.data.model.MarketTick
import com.rovexquant.app.data.model.EodMarketSnapshot
import com.rovexquant.app.data.model.EodStockMove
import com.rovexquant.app.data.model.MarketEquityInstrument
import com.rovexquant.app.data.model.QuantSession
import com.rovexquant.app.data.repository.QuantDataRepository

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.util.Locale
import java.time.Instant
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private data class SectorIndex(val sector: String, val benchmark: String)

private val coreSectorIndices = listOf(
    SectorIndex("Banking", "NIFTY BANK"),
    SectorIndex("Financial Services", "NIFTY FINANCIAL SERVICES"),
    SectorIndex("Information Technology", "NIFTY IT"),
    SectorIndex("Automobiles", "NIFTY AUTO"),
    SectorIndex("Pharma", "NIFTY PHARMA"),
    SectorIndex("Healthcare", "NIFTY HEALTHCARE"),
    SectorIndex("FMCG", "NIFTY FMCG"),
    SectorIndex("Metals", "NIFTY METAL"),
    SectorIndex("Oil & Gas", "NIFTY OIL & GAS"),
    SectorIndex("Realty", "NIFTY REALTY"),
    SectorIndex("Power", "NIFTY POWER"),
    SectorIndex("Media", "NIFTY MEDIA"),
    SectorIndex("PSU Banks", "NIFTY PSU BANK"),
    SectorIndex("Private Banks", "NIFTY PRIVATE BANK"),
    SectorIndex("Consumer Durables", "NIFTY CONSUMER DURABLES"),
    SectorIndex("Capital Goods", "NIFTY CAPITAL GOODS"),
    SectorIndex("Chemicals", "NIFTY CHEMICALS"),
    SectorIndex("Cement", "NIFTY CEMENT"),
    SectorIndex("Telecom", "NIFTY TELECOMMUNICATIONS")
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun MarketPulseScreen(
    ticks: Map<String, MarketTick> = emptyMap(),
    indexKeys: Map<String, String> = emptyMap(),
    equityInstruments: List<MarketEquityInstrument> = emptyList(),
    streamStatus: String = "Not connected",
    session: QuantSession? = null,
    onReconnect: () -> Unit = {},
    eodSnapshot: EodMarketSnapshot? = null,
    eodSnapshotStatus: String = "EOD snapshot not loaded",
    onRefreshEodSnapshot: () -> Unit = {},
    onOpenInstrument: (symbol: String, displayName: String) -> Unit = { _, _ -> },
    repository: QuantDataRepository? = null,
    subscriptionMode: String = "ltpc",
    fullFeedInstrumentKeys: Set<String> = emptySet(),
    onSetSubscriptionMode: (String) -> Unit = {},
    onToggleFullFeedInstrument: (String) -> Unit = {}
) {
    val activeSession = session
    var equitySearch by remember { mutableStateOf("") }
    var equityFilter by remember { mutableStateOf("ALL") }
    var isRefreshing by remember { mutableStateOf(false) }
    var showEodMovers by remember { mutableStateOf(false) }
    var showSectorHeatmap by remember { mutableStateOf(false) }
    var showAllEquities by remember { mutableStateOf(false) }
    var freshnessClock by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showCopilotSheet by rememberSaveable { mutableStateOf(false) }
    var copilotInitialPrompt by rememberSaveable { mutableStateOf("") }
    // Copilot is an interactive workspace, not a peek sheet: always open it expanded.
    val copilotSheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)

    // Freshness only has meaning when at least one live tick exists. Do not
    // keep a periodic state writer alive on the offline/empty dashboard: Compose
    // tests (and other virtual-clock hosts) must be able to reach quiescence.
    // Key on presence, not the changing tick map, so ordinary quote updates do
    // not continually restart the timer.
    LaunchedEffect(ticks.isNotEmpty()) {
        if (ticks.isEmpty()) return@LaunchedEffect
        while (true) {
            freshnessClock = System.currentTimeMillis()
            delay(5_000)
        }
    }
    fun isFresh(tick: MarketTick): Boolean = runCatching {
        Instant.parse(tick.receivedAt).toEpochMilli() >= freshnessClock - 30_000
    }.getOrDefault(false)

    LaunchedEffect(eodSnapshotStatus) {
        val status = eodSnapshotStatus.lowercase()
        isRefreshing = status.startsWith("requesting") ||
            status.startsWith("collecting") || status.contains("queued") ||
            status.contains("still running")
    }

    val visibleEquities = remember(equityInstruments, equitySearch, equityFilter, ticks) {
        val query = equitySearch.trim().uppercase()
        val searched = if (query.isBlank()) equityInstruments else equityInstruments.filter {
            it.tradingSymbol.uppercase().contains(query) || it.name.uppercase().contains(query)
        }
        val filtered = when (equityFilter) {
            "GAINERS" -> searched.filter { ticks[it.instrumentKey]?.changePercent?.let { change -> change > 0.0 } == true }
            "LOSERS" -> searched.filter { ticks[it.instrumentKey]?.changePercent?.let { change -> change < 0.0 } == true }
            else -> searched
        }
        when (equityFilter) {
            "GAINERS" -> filtered.sortedByDescending { ticks[it.instrumentKey]?.changePercent ?: Double.NEGATIVE_INFINITY }
            "LOSERS" -> filtered.sortedBy { ticks[it.instrumentKey]?.changePercent ?: Double.POSITIVE_INFINITY }
            else -> filtered.sortedByDescending { ticks[it.instrumentKey]?.changePercent ?: Double.NEGATIVE_INFINITY }
        }
    }
    val nifty = indexKeys["NIFTY 50"]?.let { ticks[it] }
    val bank = indexKeys["NIFTY BANK"]?.let { ticks[it] }
    val latestTick = listOfNotNull(nifty, bank).maxByOrNull { it.receivedAt }
    val rankedSectors = remember(ticks, indexKeys, freshnessClock) {
        coreSectorIndices.sortedByDescending { sector ->
            indexKeys[sector.benchmark]?.let { ticks[it] }?.let { quote ->
                quote.changePercent.takeIf { quote.quality == "VALID" && isFresh(quote) }
            } ?: Double.NEGATIVE_INFINITY
        }
    }
    val sectorTiles = remember(rankedSectors, ticks, indexKeys, freshnessClock) {
        rankedSectors.map { sector ->
            val quote = indexKeys[sector.benchmark]?.let { ticks[it] }
            val fresh = quote?.let { it.quality == "VALID" && isFresh(it) } == true
            val available = quote?.let {
                it.quality in setOf("VALID", "STALE") &&
                    it.lastPrice.isFinite() && it.lastPrice > 0.0 &&
                    (it.changePercent == null || it.changePercent.isFinite())
            } == true
            SectorHeatmapTile(
                label = sector.sector,
                benchmark = sector.benchmark,
                // Keep the last verified observation visible when the stream is stale.
                // Freshness is a separate status, not a reason to erase the price.
                changePercent = quote?.changePercent?.takeIf { available },
                lastPrice = quote?.lastPrice?.takeIf { available },
                receivedAt = quote?.receivedAt,
                isFresh = fresh,
                isAvailable = available
            )
        }
    }
    val liveSectorCount = sectorTiles.count { it.isFresh && it.isAvailable }
    val lastObservedSectorCount = sectorTiles.count { it.isAvailable && !it.isFresh }
    val unavailableSectorCount = sectorTiles.count { !it.isAvailable }
    val exchangeClock = latestTick?.exchangeTimestamp?.substringAfter("T")?.take(8) ?: "unavailable"
    val receiveClock = latestTick?.receivedAt?.substringAfter("T")?.take(8) ?: "unavailable"

    Box(Modifier.fillMaxSize()) {
    PullToRefreshBox(
        isRefreshing = isRefreshing,
        onRefresh = {
            if (activeSession != null) {
                isRefreshing = true
                onRefreshEodSnapshot()
                onReconnect()
            } else {
                isRefreshing = false
            }
        },
        modifier = Modifier.fillMaxSize()
    ) {
        if (showSectorHeatmap) {
            SectorHeatmapDialog(
                sectors = sectorTiles,
                liveCount = liveSectorCount,
                onDismiss = { showSectorHeatmap = false },
                onSelectSector = { sector ->
                    showSectorHeatmap = false
                    onOpenInstrument(sector.benchmark, sector.benchmark)
                }
            )
        }
        LazyColumn(modifier = Modifier.fillMaxSize().testTag("market.pulse.list"), contentPadding = PaddingValues(start = 18.dp, top = 12.dp, end = 18.dp, bottom = 92.dp), verticalArrangement = Arrangement.spacedBy(13.dp)) {
        item {
            Text("Market Pulse", color = MaterialTheme.colorScheme.onBackground, fontSize = 25.sp, fontWeight = FontWeight.Bold)
        }
        item {
            TerminalCard {
                Text("LIVE FEED CONFIGURATION", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    androidx.compose.material3.FilterChip(
                        selected = subscriptionMode == "ltpc",
                        onClick = { onSetSubscriptionMode("ltpc") },
                        label = { Text("LTPC · all NSE") },
                        modifier = Modifier.weight(1f).testTag("market.feed.mode.ltpc")
                    )
                    androidx.compose.material3.FilterChip(
                        selected = subscriptionMode == "full",
                        onClick = { onSetSubscriptionMode("full") },
                        label = { Text("Full Feed · watchlist") },
                        modifier = Modifier.weight(1f).testTag("market.feed.mode.full")
                    )
                }
                Text(
                    if (subscriptionMode == "full")
                        "Full Feed includes ${indexKeys.values.distinct().size} verified NSE index benchmarks plus equities marked with the Depth button. Selected equities: ${fullFeedInstrumentKeys.size}/${(2_000 - indexKeys.values.distinct().size).coerceAtLeast(0)}."
                    else
                        "LTPC streams the broad NSE universe. Use the Depth button on selected equities to add them to the Full Feed watchlist.",
                    color = Muted,
                    fontSize = 9.sp,
                    lineHeight = 14.sp
                )
            }
        }
        if (activeSession != null && repository != null) {
            item(key = "strategy.playground") {
                StrategyPlayground(
                    session = activeSession,
                    repository = repository,
                    onAskCopilot = { prompt ->
                        copilotInitialPrompt = prompt
                        showCopilotSheet = true
                    }
                )
            }
        }
        item {
            TerminalCard {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Eyebrow("NSE · EOD")
                    StatusPill("END OF DAY", Gold)
                }
                Text(
                    "NSE equity snapshot",
                    modifier = Modifier.testTag("market.eod.snapshot"),
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold
                )
                Text(
                    eodSnapshot?.let { "${it.tradingDate} · ${it.pricedSymbols} stocks" } ?: "—",
                    color = Muted, fontSize = 10.sp, lineHeight = 15.sp
                )
                if (eodSnapshot != null) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        EodBreadthStat("Advances", eodSnapshot.advances, Mint, Modifier.weight(1f))
                        EodBreadthStat("Declines", eodSnapshot.declines, Coral, Modifier.weight(1f))
                        EodBreadthStat("Unchanged", eodSnapshot.unchanged, Muted, Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(5.dp))
                    val moverCount = eodSnapshot.topGainers.size + eodSnapshot.topLosers.size + eodSnapshot.mostActiveByVolume.size
                    if (moverCount > 0) {
                        androidx.compose.material3.TextButton(onClick = { showEodMovers = !showEodMovers }) {
                            Text(if (showEodMovers) "Hide market movers" else "Show market movers")
                        }
                        if (showEodMovers) {
                            if (eodSnapshot.topGainers.isNotEmpty()) {
                                Text("TOP GAINERS", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                eodSnapshot.topGainers.take(5).forEach { EodStockMoveRow(it, positive = true) }
                            }
                            if (eodSnapshot.topLosers.isNotEmpty()) {
                                Text("TOP LOSERS", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                eodSnapshot.topLosers.take(5).forEach { EodStockMoveRow(it, positive = false) }
                            }
                            if (eodSnapshot.mostActiveByVolume.isNotEmpty()) {
                                Text("MOST ACTIVE BY VOLUME", color = Muted, fontSize = 9.sp, fontWeight = FontWeight.Bold)
                                eodSnapshot.mostActiveByVolume.take(5).forEach { EodStockMoveRow(it, positive = null) }
                            }
                        }
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Text(
                        eodSnapshot?.tradingDate ?: if (isRefreshing) "Loading" else "Unavailable",
                        color = if (eodSnapshot == null) Gold else Muted,
                        fontSize = 9.sp,
                        modifier = Modifier.weight(1f)
                    )
                    androidx.compose.material3.TextButton(
                        onClick = onRefreshEodSnapshot,
                        modifier = Modifier.testTag("market.eod.refresh")
                    ) { Text("Refresh") }
                }
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile(
                    "NIFTY 50",
                    nifty?.lastPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—",
                    nifty?.let {
                        if (it.quality == "VALID" && isFresh(it)) "LIVE" else "STALE"
                    } ?: "—",
                    modifier = Modifier.weight(1f).clickable { onOpenInstrument("NIFTY 50", "NIFTY 50") }
                )
                MetricTile(
                    "NIFTY BANK",
                    bank?.lastPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—",
                    bank?.let {
                        if (it.quality == "VALID" && isFresh(it)) "LIVE" else "STALE · ${it.quality}"
                    } ?: "Awaiting verified tick",
                    accent = Cyan,
                    modifier = Modifier.weight(1f).clickable { onOpenInstrument("NIFTY BANK", "NIFTY BANK") }
                )
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                MetricTile(
                    "Adv / Decl",
                    eodSnapshot?.let { "${it.advances} / ${it.declines}" } ?: "— / —",
                    eodSnapshot?.let { "${it.unchanged} unchanged" } ?: "—",
                    accent = Gold,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        item {
            TerminalCard {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(
                            "Sector performance",
                            color = MaterialTheme.colorScheme.onBackground,
                            fontSize = 19.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.testTag("market.sector.heading")
                        )
                        Text(
                            "$liveSectorCount live · $lastObservedSectorCount last observed · $unavailableSectorCount unavailable",
                            color = Muted,
                            fontSize = 10.sp
                        )
                    }
                    StatusPill("3D MAP", Cyan)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "Explore sector-index price moves in a heatmap. Each tile shows the latest fresh index quote, not constituent breadth or contribution.",
                    color = Muted,
                    fontSize = 10.sp,
                    lineHeight = 15.sp
                )
                TextButton(
                    onClick = { showSectorHeatmap = true },
                    modifier = Modifier.fillMaxWidth().testTag("market.sector.heatmap.open")
                ) { Text("Open sector heatmap · ${sectorTiles.size} indices") }
            }
        }
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    "NSE listed equities · ${equityInstruments.size} instruments",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold
                )
                OutlinedTextField(
                    value = equitySearch,
                    onValueChange = { equitySearch = it },
                    modifier = Modifier.fillMaxWidth().testTag("market.equity.search"),
                    singleLine = true,
                    label = { Text("Search symbol or company") }
                )
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("ALL", "GAINERS", "LOSERS").forEach { filter ->
                        androidx.compose.material3.FilterChip(
                            selected = equityFilter == filter,
                            onClick = { equityFilter = filter },
                            label = { Text(filter) },
                            modifier = Modifier.testTag("market.equity.filter.$filter")
                        )
                    }
                }
            }
        }
        if (equityInstruments.isEmpty()) {
            item { EmptyPanel("NSE equities unavailable", "—") }
        }
        items(visibleEquities.take(if (showAllEquities || equitySearch.isNotBlank()) 100 else 12), key = { it.instrumentKey }) { instrument ->
            val quote = ticks[instrument.instrumentKey]
            TerminalCard {
                Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Row(
                        Modifier.fillMaxWidth().clickable { onOpenInstrument(instrument.tradingSymbol, instrument.name) },
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text(instrument.tradingSymbol, color = MaterialTheme.colorScheme.onBackground, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                            Text(instrument.name, color = Muted, fontSize = 9.sp, maxLines = 1)
                            Text(quote?.quality ?: "AWAITING TICK", color = Muted, fontSize = 8.sp)
                        }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            Text(
                                quote?.lastPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—",
                                color = MaterialTheme.colorScheme.onBackground,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.Bold
                            )
                            Text(
                                quote?.changePercent?.let { String.format(Locale.US, "%+.2f%%", it) } ?: "Awaiting data",
                                color = quote?.changePercent?.let { if (it >= 0) Mint else Coral } ?: Muted,
                                fontSize = 9.sp
                            )
                        }
                    }
                    if (subscriptionMode == "full" && instrument.instrumentKey in fullFeedInstrumentKeys) {
                        val fullFresh = quote?.fullFeedReceivedAt?.let { timestamp ->
                            runCatching { Instant.parse(timestamp).toEpochMilli() >= freshnessClock - 30_000 }.getOrDefault(false)
                        } == true
                        val best = quote?.marketDepth?.firstOrNull()
                        val spread = if (best?.bidPrice != null && best.askPrice != null) best.askPrice - best.bidPrice else null
                        Text(
                            if (fullFresh) "FULL FEED · LIVE DEPTH" else "FULL FEED · LAST OBSERVATION STALE",
                            color = if (fullFresh) Mint else Gold,
                            fontSize = 8.sp,
                            fontWeight = FontWeight.Bold
                        )
                        if (best != null) {
                            Text(
                                "Best bid ${best.bidPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—"} × ${best.bidQuantity ?: "—"}   ·   Ask ${best.askPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—"} × ${best.askQuantity ?: "—"}" +
                                    (spread?.let { "   ·   Spread ${String.format(Locale.US, "%.2f", it)}" } ?: ""),
                                color = MaterialTheme.colorScheme.onBackground,
                                fontSize = 9.sp
                            )
                            quote?.marketDepth?.take(5)?.forEachIndexed { levelIndex, level ->
                                Text(
                                    "L${levelIndex + 1}  Bid ${level.bidPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—"} × ${level.bidQuantity ?: "—"}   |   Ask ${level.askPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—"} × ${level.askQuantity ?: "—"}",
                                    color = Muted,
                                    fontSize = 8.sp
                                )
                            }
                        } else {
                            Text("Order-book depth unavailable in the latest observation.", color = Muted, fontSize = 9.sp)
                        }
                        Text(
                            "LTQ ${quote?.lastTradeQuantity ?: "—"}  ·  ATP ${quote?.averageTradedPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—"}  ·  Volume ${quote?.volumeTradedToday ?: "—"}  ·  OI ${quote?.openInterest?.toLong() ?: "—"}",
                            color = Muted,
                            fontSize = 9.sp
                        )
                        Text(
                            "Buy ${quote?.totalBuyQuantity ?: "—"}  ·  Sell ${quote?.totalSellQuantity ?: "—"}  ·  IV ${quote?.impliedVolatility?.let { String.format(Locale.US, "%.2f%%", it * 100.0) } ?: "—"}",
                            color = Muted,
                            fontSize = 9.sp
                        )
                        quote?.ohlc?.firstOrNull { it.interval == "I1" }?.let { candle ->
                            Text(
                                "1m OHLC  O ${String.format(Locale.US, "%.2f", candle.open)}  H ${String.format(Locale.US, "%.2f", candle.high)}  L ${String.format(Locale.US, "%.2f", candle.low)}  C ${String.format(Locale.US, "%.2f", candle.close)}  V ${candle.volume ?: "—"}",
                                color = Muted,
                                fontSize = 9.sp
                            )
                        }
                        quote?.aggregatedOhlc?.forEach { candle ->
                            Text(
                                "${candle.interval.removePrefix("A")}m aggregate  O ${String.format(Locale.US, "%.2f", candle.open)}  H ${String.format(Locale.US, "%.2f", candle.high)}  L ${String.format(Locale.US, "%.2f", candle.low)}  C ${String.format(Locale.US, "%.2f", candle.close)}  V ${candle.volume ?: "—"}",
                                color = Muted,
                                fontSize = 8.sp
                            )
                        }
                        val totalBuy = quote?.totalBuyQuantity
                        val totalSell = quote?.totalSellQuantity
                        if (totalBuy != null && totalSell != null && totalBuy + totalSell > 0L) {
                            val imbalance = (totalBuy - totalSell).toDouble() / (totalBuy + totalSell).toDouble() * 100.0
                            Text(
                                "Order-flow imbalance ${String.format(Locale.US, "%+.1f%%", imbalance)} (buy vs sell quantity)",
                                color = if (imbalance >= 0) Mint else Coral,
                                fontSize = 8.sp
                            )
                        }
                        if (quote?.casEligible != null || quote?.indicativeEquilibriumPrice != null ||
                            quote?.totalImbalanceQuantity != null
                        ) {
                            Text(
                                "CAS ${if (quote?.casEligible == true) "eligible" else "not eligible / unavailable"}  ·  IEP ${quote?.indicativeEquilibriumPrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—"}  ·  Ref ${quote?.referencePrice?.let { String.format(Locale.US, "%.2f", it) } ?: "—"}",
                                color = Muted,
                                fontSize = 8.sp
                            )
                            Text(
                                "IEQ ${quote?.indicativeEquilibriumQuantity ?: "—"}  ·  Imbalance ${quote?.totalImbalanceQuantity ?: "—"}  ·  Market imbalance ${quote?.marketImbalanceQuantity ?: "—"}",
                                color = Muted,
                                fontSize = 8.sp
                            )
                        }
                        quote?.optionGreeks?.let { greeks ->
                            Text(
                                "Greeks  Δ ${greeks.delta ?: "—"}  Γ ${greeks.gamma ?: "—"}  Θ ${greeks.theta ?: "—"}  Vega ${greeks.vega ?: "—"}",
                                color = Muted,
                                fontSize = 8.sp
                            )
                        }
                    }
                    androidx.compose.material3.TextButton(
                        onClick = { onToggleFullFeedInstrument(instrument.instrumentKey) },
                        modifier = Modifier.align(Alignment.End).testTag("market.feed.depth.${instrument.tradingSymbol}")
                    ) {
                        Text(if (instrument.instrumentKey in fullFeedInstrumentKeys) "Remove Depth" else "Add Depth")
                    }
                }
            }
        }
        if (visibleEquities.size > 12 && equitySearch.isBlank()) {
            item {
                androidx.compose.material3.TextButton(onClick = { showAllEquities = !showAllEquities }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (showAllEquities) "Show fewer instruments" else "Load more instruments")
                }
            }
        }
        
        }
    }
    if (activeSession != null && repository != null) {
        FloatingActionButton(
            onClick = {
                copilotInitialPrompt = ""
                showCopilotSheet = true
            },
            modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp),
            containerColor = AiPurple,
            contentColor = Ink
        ) { Text("✦", fontSize = 22.sp, fontWeight = FontWeight.Bold) }
    }
    }
    if (showCopilotSheet && activeSession != null && repository != null) {
        ModalBottomSheet(
            onDismissRequest = { showCopilotSheet = false },
            modifier = Modifier.fillMaxHeight(),
            sheetState = copilotSheetState,
            containerColor = Panel
        ) {
            QuantCopilotSheet(
                session = activeSession,
                repository = repository,
                initialPrompt = copilotInitialPrompt
            )
        }
    }
}

@Composable
private fun SectorMetric(label: String, value: String) {
    Column {
        Text(label, color = Muted, fontSize = 8.sp, letterSpacing = .7.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(3.dp))
        Text(value, color = MaterialTheme.colorScheme.onBackground, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
    }
}


@Composable
private fun EodBreadthStat(label: String, value: Int, color: Color, modifier: Modifier = Modifier) {
    Column(
        modifier = modifier
            .background(Panel, RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp)
    ) {
        Text(value.toString(), color = color, fontSize = 17.sp, fontWeight = FontWeight.Bold)
        Text(label, color = Muted, fontSize = 9.sp)
    }
}

@Composable
private fun EodStockMoveRow(item: EodStockMove, positive: Boolean?) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = androidx.compose.ui.Alignment.CenterVertically
    ) {
        Column(Modifier.weight(1f)) {
            Text(item.symbol, color = MaterialTheme.colorScheme.onBackground, fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
            Text(item.name, color = Muted, fontSize = 9.sp, maxLines = 1)
        }
        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
            Text(
                item.close?.let { "₹" + String.format(Locale.US, "%.2f", it) } ?: "—",
                color = MaterialTheme.colorScheme.onBackground,
                fontSize = 10.sp
            )
            val changeText = item.changePercent?.let {
                (if (it > 0) "+" else "") + String.format(Locale.US, "%.2f%%", it)
            } ?: "Vol. ${item.volume}"
            Text(
                changeText,
                color = when (positive) {
                    true -> Mint
                    false -> Coral
                    null -> Muted
                },
                fontSize = 9.sp,
                fontWeight = FontWeight.Medium
            )
        }
    }
}
