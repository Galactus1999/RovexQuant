package com.rovexquant.app.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.rovexquant.app.data.model.QuantSession
import com.rovexquant.app.data.model.StrategyCatalogueEntry
import com.rovexquant.app.data.model.StrategyScanRequest
import com.rovexquant.app.data.model.StrategyScanResponse
import com.rovexquant.app.data.repository.QuantDataRepository
import kotlinx.coroutines.launch
import java.util.Locale

private val DAILY_SCANNER_IDS = setOf(
    "trend.sma_crossover",
    "trend.ema_alignment",
    "momentum.rsi_regime",
    "breakout.donchian",
    "breakout.volume_confirmed",
    "mean_reversion.bollinger_reentry"
)

@Composable
fun EodUniverseScannerContent(
    session: QuantSession,
    repository: QuantDataRepository,
    onOpenAi: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var catalogue by remember { mutableStateOf<List<StrategyCatalogueEntry>>(emptyList()) }
    var catalogueLoading by remember { mutableStateOf(false) }
    var catalogueError by remember { mutableStateOf<String?>(null) }
    var search by rememberSaveable { mutableStateOf("") }
    var exchange by rememberSaveable { mutableStateOf("NSE") }
    var selectedStrategyIds by rememberSaveable {
        mutableStateOf(listOf(
            "trend.sma_crossover",
            "trend.ema_alignment",
            "breakout.donchian",
            "breakout.volume_confirmed",
            "mean_reversion.bollinger_reentry"
        ))
    }
    var allowUnadjusted by rememberSaveable { mutableStateOf(false) }
    var includeContext by rememberSaveable { mutableStateOf(false) }
    var includeTradeToTrade by rememberSaveable { mutableStateOf(false) }
    var minimumTurnover by rememberSaveable { mutableStateOf("0") }
    var scanLoading by remember { mutableStateOf(false) }
    var scanError by remember { mutableStateOf<String?>(null) }
    var scanResult by remember { mutableStateOf<StrategyScanResponse?>(null) }
    var expandedStrategy by rememberSaveable { mutableStateOf<String?>(null) }

    LaunchedEffect(session, repository) {
        catalogueLoading = true
        catalogueError = null
        try {
            catalogue = repository.fetchStrategyCatalogue(session)
            if (catalogue.isEmpty()) catalogueError = "The backend returned an empty strategy catalogue."
        } catch (failure: Exception) {
            catalogueError = failure.message ?: "Strategy catalogue could not be loaded."
        } finally {
            catalogueLoading = false
        }
    }

    val filteredCatalogue = catalogue.filter { entry ->
        search.isBlank() || listOf(
            entry.name, entry.family, entry.horizon, entry.formula, entry.useCase
        ).any { it.contains(search, ignoreCase = true) }
    }
    val selectedDailyCount = selectedStrategyIds.count { it in DAILY_SCANNER_IDS }
    val turnoverValue = minimumTurnover.toDoubleOrNull()
    val turnoverValid = turnoverValue != null && turnoverValue.isFinite() && turnoverValue >= 0.0

    LazyColumn(
        modifier = modifier.fillMaxSize().testTag("scanner.eod.list"),
        contentPadding = PaddingValues(horizontal = 18.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            SectionHeading(
                "Quantitative research",
                "Strategy scanner.",
                "Scan the point-in-time listed universe using completed, persisted EOD candles."
            )
        }
        item {
            TerminalCard {
                Eyebrow("Universe scan")
                Spacer(Modifier.height(7.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = exchange == "NSE", onClick = { exchange = "NSE" }, label = { Text("NSE") })
                    FilterChip(selected = exchange == "BSE", onClick = { exchange = "BSE" }, label = { Text("BSE") })
                }
                Spacer(Modifier.height(7.dp))
                Text(
                    "Select daily strategies, then scan all available point-in-time instruments. No fixed watchlist is used.",
                    color = MaterialTheme.colorScheme.onBackground,
                    fontSize = 11.sp,
                    lineHeight = 17.sp
                )
                OutlinedTextField(
                    value = minimumTurnover,
                    onValueChange = { minimumTurnover = it },
                    label = { Text("Minimum average daily turnover (₹)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("scanner.minimum.turnover")
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = allowUnadjusted, onCheckedChange = { allowUnadjusted = it })
                    Spacer(Modifier.width(8.dp))
                    Column(Modifier.weight(1f)) {
                        Text("Allow raw, unadjusted prices", color = MaterialTheme.colorScheme.onBackground, fontSize = 11.sp)
                        Text("Off by default. Mixed adjusted/raw histories are always rejected.", color = Muted, fontSize = 9.sp)
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = includeTradeToTrade, onCheckedChange = { includeTradeToTrade = it })
                    Spacer(Modifier.width(8.dp))
                    Text("Include trade-to-trade series", color = MaterialTheme.colorScheme.onBackground, fontSize = 11.sp)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Switch(checked = includeContext, onCheckedChange = { includeContext = it })
                    Spacer(Modifier.width(8.dp))
                    Text("Include RSI overbought/oversold context (not an entry)", color = MaterialTheme.colorScheme.onBackground, fontSize = 11.sp)
                }
                Spacer(Modifier.height(8.dp))
                Text(
                    "$selectedDailyCount daily strategies selected · ${catalogue.size} catalogue entries loaded",
                    color = Cyan,
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Bold
                )
                Button(
                    onClick = {
                        if (!turnoverValid) {
                            scanError = "Enter a valid non-negative turnover threshold."
                        } else {
                            scope.launch {
                                scanLoading = true
                                scanError = null
                                scanResult = null
                                try {
                                    scanResult = repository.scanStrategies(
                                        session,
                                        StrategyScanRequest(
                                            exchange = exchange,
                                            strategyIds = selectedStrategyIds,
                                            allowUnadjusted = allowUnadjusted,
                                            includeContext = includeContext,
                                            includeTradeToTrade = includeTradeToTrade,
                                            minimumAverageTurnover = turnoverValue ?: 0.0,
                                            maxResults = 500
                                        )
                                    )
                                } catch (failure: Exception) {
                                    scanError = failure.message ?: "Strategy scan failed."
                                } finally {
                                    scanLoading = false
                                }
                            }
                        }
                    },
                    enabled = !scanLoading && selectedDailyCount > 0 && turnoverValid,
                    modifier = Modifier.fillMaxWidth().testTag("scanner.run")
                ) {
                    Text(if (scanLoading) "Scanning universe…" else "Scan $exchange universe")
                }
                if (scanLoading) {
                    Text("Loading point-in-time universe and evaluating completed daily bars. This can take time on a cold backend.", color = Muted, fontSize = 10.sp)
                }
                scanError?.let { EmptyPanel("Scan unavailable", it, Coral) }
            }
        }
        scanResult?.let { result ->
            item {
                TerminalCard {
                    Eyebrow("Completed EOD scan · ${result.asOf}")
                    Spacer(Modifier.height(7.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        ScannerMetric("Point-in-time universe", result.universeTotalMembers.toString())
                        ScannerMetric("Members with history", result.membersWithHistory.toString())
                        ScannerMetric("Eligible history", result.eligibleWithValidHistory.toString())
                        ScannerMetric("Matches", result.matchesTotal.toString())
                    }
                    ScannerMetric(
                        "As-of bar coverage",
                        String.format(Locale.US, "%.1f%%", result.universeCoverageFraction * 100.0)
                    )
                    ScannerMetric("History rows", result.historyRowsReceived.toString())
                    Text("Source: ${result.source}", color = Muted, fontSize = 9.sp)
                    Text("Price basis: ${result.priceBasisPolicy}", color = Muted, fontSize = 9.sp)
                    Text("Volume basis: ${result.volumeBasisPolicy}", color = Muted, fontSize = 9.sp)
                    if (result.resultsTruncated) {
                        Text("Results limited to ${result.matchesReturned}; ${result.matchesTotal} matches existed.", color = Gold, fontSize = 10.sp)
                    }
                    if (result.strategyCounts.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Eyebrow("Strategy evaluation")
                        result.strategyCounts.forEach { (strategyId, counts) ->
                            val summary = counts.entries.sortedBy { it.key }.joinToString(" · ") {
                                "${it.key.replace('_', ' ')} ${it.value}"
                            }
                            Text(
                                "$strategyId — $summary",
                                color = Muted,
                                fontSize = 9.sp,
                                lineHeight = 14.sp
                            )
                        }
                    }
                    if (result.exclusions.isNotEmpty()) {
                        Spacer(Modifier.height(6.dp))
                        Eyebrow("Data exclusions")
                        result.exclusions.entries.sortedByDescending { it.value }.take(8).forEach {
                            ScannerMetric(it.key.replace('_', ' '), it.value.toString())
                        }
                    }
                    if (result.results.isEmpty()) {
                        Spacer(Modifier.height(8.dp))
                        Text(
                            if (result.eligibleWithValidHistory == 0) {
                                "No instruments passed the history, data-quality, price-basis and liquidity filters. Review the exclusion counts before interpreting this scan."
                            } else {
                                "No selected strategy conditions matched the eligible instruments. This is a valid scan result, not a scanner failure."
                            },
                            color = Muted,
                            fontSize = 11.sp,
                            lineHeight = 17.sp
                        )
                    }
                }
            }
            items(result.results, key = { "${it.isin}:${it.strategyId}" }) { match ->
                TerminalCard {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                        Column(Modifier.weight(1f)) {
                            Text(match.symbol, color = MaterialTheme.colorScheme.onBackground, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                            Text(match.strategyId, color = Muted, fontSize = 9.sp)
                        }
                        StatusPill(
                            match.signal.replace('_', ' '),
                            if (match.direction == "BULLISH") Mint else if (match.direction == "BEARISH") Coral else Gold
                        )
                    }
                    ScannerMetric("Close", String.format(Locale.US, "%.2f", match.close))
                    ScannerMetric("Volume (as-of shares)", String.format(Locale.US, "%,d", match.volume))
                    ScannerMetric("Raw traded volume", String.format(Locale.US, "%,d", match.rawVolume))
                    ScannerMetric("Volume basis", match.volumeBasis.replace('_', ' '))
                    match.averageTurnover20?.let {
                        ScannerMetric("20-bar average turnover", String.format(Locale.US, "₹%,.0f", it))
                    }
                    ScannerMetric("Signal type", match.signalKind.replace('_', ' '))
                    ScannerMetric("Price basis", match.priceBasis)
                    ScannerMetric("Provider", match.provider ?: "Unknown")
                    ScannerMetric("Data quality", match.qualityStatus ?: "Unknown")
                    ScannerMetric("Bars evaluated", match.barsUsed.toString())
                    Text("Research condition only · not a buy/sell instruction", color = Muted, fontSize = 9.sp)
                }
            }
        }
        item {
            TerminalCard {
                Eyebrow("Strategy catalogue · ${catalogue.size}")
                Spacer(Modifier.height(5.dp))
                OutlinedTextField(
                    value = search,
                    onValueChange = { search = it },
                    label = { Text("Search strategies, families or formulas") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().testTag("scanner.catalogue.search")
                )
                if (catalogueLoading) {
                    Text("Loading the backend strategy catalogue…", color = Muted, fontSize = 10.sp)
                }
                catalogueError?.let { Text(it, color = Coral, fontSize = 10.sp) }
                Text(
                    "Only six currently implemented daily strategies can be selected for this EOD scan. Intraday, fundamental, statistical and portfolio entries remain separately identified research candidates.",
                    color = Muted,
                    fontSize = 10.sp,
                    lineHeight = 15.sp
                )
            }
        }
        items(filteredCatalogue, key = { it.strategyId }) { strategy ->
            val canScan = strategy.strategyId in DAILY_SCANNER_IDS &&
                strategy.executionStatus == "IMPLEMENTED"
            val selected = strategy.strategyId in selectedStrategyIds
            TerminalCard {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(strategy.name, color = MaterialTheme.colorScheme.onBackground, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
                        Text(
                            "${strategy.family.replace('_', ' ')} · ${strategy.horizon}",
                            color = Muted,
                            fontSize = 9.sp
                        )
                    }
                    if (canScan) {
                        Checkbox(
                            checked = selected,
                            onCheckedChange = { checked ->
                                selectedStrategyIds = if (checked) {
                                    (selectedStrategyIds + strategy.strategyId).distinct().take(6)
                                } else {
                                    selectedStrategyIds - strategy.strategyId
                                }
                            }
                        )
                    } else {
                        StatusPill(
                            if (strategy.executionStatus == "IMPLEMENTED") "Other timeframe" else "Catalogue only",
                            Muted
                        )
                    }
                }
                Text(strategy.formula, color = Cyan, fontSize = 10.sp, lineHeight = 15.sp)
                Text("Use: ${strategy.useCase}", color = MaterialTheme.colorScheme.onBackground, fontSize = 10.sp, lineHeight = 15.sp)
                Text("Benefit: ${strategy.benefit}", color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
                Text(
                    "Data: ${strategy.requiredFields.joinToString()} · ${strategy.validationStatus}",
                    color = Muted,
                    fontSize = 8.sp
                )
                TextButton(
                    onClick = { expandedStrategy = if (expandedStrategy == strategy.strategyId) null else strategy.strategyId }
                ) { Text(if (expandedStrategy == strategy.strategyId) "Hide details" else "Details") }
                if (expandedStrategy == strategy.strategyId) {
                    Text(strategy.description, color = Muted, fontSize = 10.sp, lineHeight = 15.sp)
                    Text("Version: ${strategy.version} · Execution: ${strategy.executionStatus}", color = Muted, fontSize = 9.sp)
                }
            }
        }
        item {
            TextButton(onClick = onOpenAi, modifier = Modifier.fillMaxWidth().testTag("scanner.ai.recovery")) {
                Text("Open Quant AI research")
            }
        }
        item {
            Text(
                "Signals use persisted completed EOD candles and a point-in-time ISIN universe. Raw prices are excluded unless explicitly enabled. No strategy is marked profitable or validated.",
                color = Muted,
                fontSize = 9.sp,
                lineHeight = 14.sp
            )
        }
    }
}

@Composable
private fun ScannerMetric(label: String, value: String) {
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, color = Muted, fontSize = 10.sp)
        Text(value, color = MaterialTheme.colorScheme.onBackground, fontSize = 10.sp, fontWeight = FontWeight.SemiBold)
    }
}
