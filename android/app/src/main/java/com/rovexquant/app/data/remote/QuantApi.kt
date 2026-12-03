package com.rovexquant.app.data.remote

import com.rovexquant.app.data.model.AiChatMessage
import com.rovexquant.app.data.model.AiCompletion
import com.rovexquant.app.data.model.AiDailyBar
import com.rovexquant.app.data.model.AiProvider
import com.rovexquant.app.data.model.AiResearchRun
import com.rovexquant.app.data.model.AiBudgetStatus
import com.rovexquant.app.data.model.AiResearchRunDetail
import com.rovexquant.app.data.model.AiTaskRoute
import com.rovexquant.app.data.model.AiStrategyBrief
import com.rovexquant.app.data.model.AiStrategyEvidence
import com.rovexquant.app.data.model.EodMarketSnapshot
import com.rovexquant.app.data.model.EodStockMove
import com.rovexquant.app.data.model.IntelligenceFeed
import com.rovexquant.app.data.model.InstrumentQuoteSnapshot
import com.rovexquant.app.data.model.IntelligenceSource
import com.rovexquant.app.data.model.IssuerMapping
import com.rovexquant.app.data.model.MarketEvent
import com.rovexquant.app.data.model.SectorImpact
import com.rovexquant.app.data.model.MarketIndexInstrument
import com.rovexquant.app.data.model.MarketEquityInstrument
import com.rovexquant.app.data.model.MarketIngestionStatus
import com.rovexquant.app.data.model.MarketHistoryTarget
import com.rovexquant.app.data.model.MarketHistoryBulkResult
import com.rovexquant.app.data.model.MacroResearchSummary
import com.rovexquant.app.data.model.MarketIntegrityDifference
import com.rovexquant.app.data.model.MarketIntegrityStatus
import com.rovexquant.app.data.model.DataHealthItem
import com.rovexquant.app.data.model.MarketDataHealth
import com.rovexquant.app.data.model.MarketReconciliationReport
import com.rovexquant.app.data.model.HistoricalBackfillSummary
import com.rovexquant.app.data.model.DerivedBackfillSummary
import com.rovexquant.app.data.model.MacroSeriesObservation
import com.rovexquant.app.data.model.AmfiNavObservation
import com.rovexquant.app.data.model.EventStudyResult
import com.rovexquant.app.data.model.CorporateActionEvidence
import com.rovexquant.app.data.model.NseMcpCatalog
import com.rovexquant.app.data.model.NseMcpResult
import com.rovexquant.app.data.model.NseMcpTool
import com.rovexquant.app.data.model.QuantSession
import com.rovexquant.app.data.model.TechnicalIndicators
import com.rovexquant.app.data.model.TechnicalIndicatorPeriods
import com.rovexquant.app.data.model.StrategyCatalogueEntry
import com.rovexquant.app.data.model.StrategyScanRequest
import com.rovexquant.app.data.model.StrategyScanMatch
import com.rovexquant.app.data.model.StrategyScanResponse
import com.rovexquant.app.domain.OhlcvBar
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit
import java.time.LocalDate
import java.time.OffsetDateTime
import java.util.Locale

object QuantApi {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
    private val masterHttp = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(35, TimeUnit.SECONDS)
        .callTimeout(45, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    // Render Free services can sleep after 15 minutes and take about a minute
    // to wake. Keep this longer budget limited to slow research/status endpoints;
    // normal interactive quote/auth calls retain their shorter deadlines.
    private val researchHttp = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(90, TimeUnit.SECONDS)
        .callTimeout(105, TimeUnit.SECONDS)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    fun login(baseUrl: String, username: String, password: String): QuantSession {
        val normalized = baseUrl.trim().trimEnd('/')
        require(normalized.startsWith("https://")) { "Use the HTTPS URL of your Quant backend." }
        val body = JSONObject().put("username", username).put("password", password)
        val request = Request.Builder()
            .url("$normalized/api/v1/auth/session")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()
                throw IllegalStateException(detail?.takeIf { it.isNotBlank() } ?: "Login failed (HTTP ${response.code}).")
            }
            val token = JSONObject(text).optString("access_token")
            require(token.isNotBlank()) { "Backend returned no session token." }
            return QuantSession(normalized, token)
        }
    }

    fun validateSession(session: QuantSession): Boolean {
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/auth/session")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        http.newCall(request).execute().use { response ->
            if (response.code == 401 || response.code == 403) return false
            if (!response.isSuccessful) {
                throw IllegalStateException("Session validation unavailable (HTTP ${response.code}).")
            }
            return JSONObject(response.body?.string().orEmpty()).optBoolean("authenticated", false)
        }
    }

    fun fetchNseMcpTools(session: QuantSession, server: String = "both"): List<NseMcpCatalog> {
        require(server in setOf("bhavcopy", "cmmkt", "both")) { "Invalid NSE MCP server." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/research/nse-mcp/tools?server=$server")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) {
                "NSE tool catalogue exceeds the 2 MB mobile safety limit."
            }
            val responseJson = JSONObject(text)
            val catalog = responseJson.optJSONObject("catalog")
                ?: throw IllegalStateException("NSE MCP returned no tool catalogue.")
            val failures = responseJson.optJSONObject("failures")
            val requestedServers = if (server == "both") listOf("bhavcopy", "cmmkt") else listOf(server)
            val discovered = buildList {
                for (serverName in requestedServers) {
                    val records = catalog.optJSONArray(serverName)
                    val tools = buildList {
                        for (index in 0 until (records?.length() ?: 0)) {
                            val item = records?.optJSONObject(index) ?: continue
                            val name = item.optString("name")
                            val schema = item.optJSONObject("input_schema") ?: JSONObject()
                            if (name.isNotBlank()) add(NseMcpTool(
                                name = name,
                                description = item.optString("description"),
                                inputSchema = schema,
                                readOnly = item.optBoolean("read_only", false),
                                requiresConfirmation = item.optBoolean("requires_confirmation", false),
                                destructive = item.optBoolean("destructive", false)
                            ))
                        }
                    }
                    val failure = failures?.optString(serverName)?.takeIf { it.isNotBlank() && it != "null" }
                    add(NseMcpCatalog(serverName, tools, failure))
                }
            }
            return discovered
        }
    }

    fun callNseMcpTool(
        session: QuantSession,
        server: String,
        tool: String,
        argumentsJson: String,
    ): NseMcpResult {
        require(server in setOf("bhavcopy", "cmmkt")) { "Invalid NSE MCP server." }
        require(argumentsJson.toByteArray(Charsets.UTF_8).size <= 32 * 1024) { "Arguments exceed 32 KB." }
        val arguments = try { JSONObject(argumentsJson) } catch (_: Exception) {
            throw IllegalArgumentException("Arguments must be a valid JSON object.")
        }
        val body = JSONObject()
            .put("server", server)
            .put("tool", tool)
            .put("arguments", arguments)
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/research/nse-mcp/call")
            .header("Authorization", "Bearer ${session.accessToken}")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) {
                "NSE response exceeds the 2 MB mobile research limit. Narrow the query and try again."
            }
            val json = JSONObject(text)
            val result = json.optJSONObject("result") ?: JSONObject()
            return NseMcpResult(
                provider = json.optString("provider"),
                dataMode = json.optString("data_mode"),
                expectedDelay = json.optString("expected_delay").takeIf { it.isNotBlank() && it != "null" },
                sourceTimestamp = json.optString("source_timestamp").takeIf { it.isNotBlank() && it != "null" },
                resultJson = result.toString(2)
            )
        }
    }


    fun fetchInstrumentQuote(session: QuantSession, symbol: String): InstrumentQuoteSnapshot? {
        require(symbol.isNotBlank() && symbol.length <= 80) { "Enter a valid NSE instrument name or symbol." }
        val body = JSONObject()
            .put("provider_order", JSONArray().put("upstox"))
            .put("instruments", JSONArray().put(JSONObject().put("symbol", symbol.trim())))
            .toString()
            .toRequestBody("application/json; charset=utf-8".toMediaType())
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market/quotes")
            .header("Authorization", "Bearer ${session.accessToken}")
            .post(body)
            .build()
        http.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 128 * 1024) {
                "Instrument quote snapshot exceeds the 128 KB safety limit."
            }
            val root = JSONObject(text)
            val rows = root.optJSONArray("quotes") ?: return null
            val quote = rows.optJSONObject(0) ?: return null
            fun optionalNumber(key: String): Double? =
                quote.optDouble(key, Double.NaN).takeIf { it.isFinite() && it > 0.0 }
            val high = optionalNumber("year_high")
            val low = optionalNumber("year_low")
            require(high == null || low == null || high >= low) {
                "Market provider returned an invalid 52-week range."
            }
            val volume = quote.optLong("volume", -1L).takeIf { it >= 0L }
            return InstrumentQuoteSnapshot(
                symbol = quote.optString("symbol", symbol),
                provider = quote.optString("provider", root.optString("provider", "unknown")),
                lastPrice = optionalNumber("last_price"),
                previousClose = optionalNumber("previous_close"),
                changePercent = quote.optDouble("change_percent", Double.NaN).takeIf { it.isFinite() },
                volume = volume,
                yearHigh = high,
                yearLow = low,
                exchangeTimestamp = quote.optString("exchange_timestamp").takeIf { it.isNotBlank() && it != "null" },
                receivedAt = quote.optString("received_at", root.optString("received_at")),
                quality = quote.optString("quality", "UNKNOWN")
            )
        }
    }

    fun fetchIntelligenceEvents(
        session: QuantSession,
        query: String,
        timespan: String,
        limit: Int = 30
    ): IntelligenceFeed {
        require(query.isNotBlank() && query.length <= 160) { "Enter a news search query of at most 160 characters." }
        require(timespan in setOf("1d", "3d", "7d")) { "Choose a supported news time window." }
        require(limit in 1..50) { "News result limit is outside the supported range." }
        val encodedQuery = java.net.URLEncoder.encode(query.trim(), Charsets.UTF_8.name())
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/intelligence/events?query=$encodedQuery&timespan=$timespan&limit=$limit")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 1024 * 1024) {
                "Intelligence response exceeds the 1 MB mobile safety limit."
            }
            val json = JSONObject(text)
            val eventRows = json.optJSONArray("events") ?: JSONArray()
            val events = buildList {
                for (index in 0 until eventRows.length()) {
                    val item = eventRows.optJSONObject(index) ?: continue
                    val sourceRows = item.optJSONArray("sources") ?: JSONArray()
                    val impactRows = item.optJSONArray("sector_impacts") ?: JSONArray()
                    val tagRows = item.optJSONArray("event_tags") ?: JSONArray()
                    val issuerRows = item.optJSONArray("issuer_mappings") ?: JSONArray()
                    val sources = buildList {
                        for (sourceIndex in 0 until sourceRows.length()) {
                            val source = sourceRows.optJSONObject(sourceIndex) ?: continue
                            add(IntelligenceSource(
                                domain = source.optString("domain"),
                                url = source.optString("url"),
                                seenAt = source.optString("seen_at"),
                                language = source.optString("language"),
                                sourceCountry = source.optString("source_country"),
                                title = source.optString("title"),
                                summary = source.optString("summary"),
                                provider = source.optString("provider"),
                                evidenceClass = source.optString("evidence_class")
                            ))
                        }
                    }
                    val impacts = buildList {
                        for (impactIndex in 0 until impactRows.length()) {
                            val impact = impactRows.optJSONObject(impactIndex) ?: continue
                            add(SectorImpact(
                                sector = impact.optString("sector"),
                                direction = impact.optString("direction"),
                                mechanism = impact.optString("mechanism")
                            ))
                        }
                    }
                    val tags = buildList {
                        for (tagIndex in 0 until tagRows.length()) {
                            tagRows.optString(tagIndex).takeIf { it.isNotBlank() }?.let(::add)
                        }
                    }
                    val issuerMappings = buildList {
                        for (mappingIndex in 0 until issuerRows.length()) {
                            val mapping = issuerRows.optJSONObject(mappingIndex) ?: continue
                            add(IssuerMapping(
                                exchange = mapping.optString("exchange"),
                                symbol = mapping.optString("symbol"),
                                isin = mapping.optString("isin"),
                                companyName = mapping.optString("company_name"),
                                mappingMethod = mapping.optString("mapping_method"),
                                confidence = mapping.optDouble("confidence", 0.0),
                                evidence = mapping.optString("evidence"),
                                mappingScope = mapping.optString("mapping_scope")
                            ))
                        }
                    }
                    add(MarketEvent(
                        eventId = item.optString("event_id"),
                        headline = item.optString("headline"),
                        eventCategory = item.optString("event_category"),
                        eventTags = tags,
                        sourceArticleCount = item.optInt("source_article_count"),
                        independentSourceCount = item.optInt("independent_source_count"),
                        sources = sources,
                        classificationMethod = item.optString("classification_method"),
                        classificationConfidence = item.optDouble("classification_confidence", 0.0),
                        confidenceSemantics = item.optString("confidence_semantics"),
                        sectorImpacts = impacts,
                        stockMappingStatus = item.optString("stock_mapping_status"),
                        stockMappingNote = item.optString("stock_mapping_note"),
                        impactStatus = item.optString("impact_status"),
                        issuerMappings = issuerMappings
                    ))
                }
            }
            val limitationsJson = json.optJSONArray("limitations") ?: JSONArray()
            val limitations = buildList {
                for (index in 0 until limitationsJson.length()) {
                    limitationsJson.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            return IntelligenceFeed(
                source = json.optString("source"),
                retrievedAt = json.optString("retrieved_at"),
                query = json.optString("query"),
                timespan = json.optString("timespan"),
                articleCount = json.optInt("article_count"),
                eventCount = json.optInt("event_count"),
                events = events,
                limitations = limitations,
                archiveStatus = json.optString("archive_status", "UNAVAILABLE"),
                issuerMasterStatus = json.optString("issuer_master_status", "UNAVAILABLE"),
                mappedEventCount = json.optInt("mapped_event_count")
            )
        }
    }


    fun fetchMarketDataHealth(session: QuantSession, exchange: String = "NSE"): MarketDataHealth {
        require(exchange.uppercase() in setOf("NSE", "BSE")) { "Exchange must be NSE or BSE." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market/data-health?exchange=${exchange.uppercase()}")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(body, response.code))
            require(body.toByteArray(Charsets.UTF_8).size <= 512 * 1024) {
                "Market data health response exceeds the 512 KB safety limit."
            }
            val json = JSONObject(body)
            fun parseItem(item: JSONObject?, fallbackName: String): DataHealthItem {
                val value = item ?: JSONObject()
                return DataHealthItem(
                    name = value.optString("name", fallbackName),
                    status = value.optString("status", "NOT_RUN"),
                    updatedAt = value.optString("updated_at").takeIf { it.isNotBlank() && it != "null" },
                    ageHours = value.optDouble("age_hours", Double.NaN).takeIf { it.isFinite() },
                    freshness = value.optString("freshness", "UNKNOWN"),
                    records = if (value.has("records") && !value.isNull("records")) value.optLong("records") else null,
                    detail = value.optString("detail").takeIf { it.isNotBlank() && it != "null" }
                )
            }
            fun parseItems(key: String): List<DataHealthItem> {
                val array = json.optJSONArray(key) ?: JSONArray()
                return buildList {
                    for (index in 0 until array.length()) {
                        add(parseItem(array.optJSONObject(index), "$key ${index + 1}"))
                    }
                }
            }
            val notesJson = json.optJSONArray("notes") ?: JSONArray()
            val notes = buildList {
                for (index in 0 until notesJson.length()) {
                    notesJson.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            return MarketDataHealth(
                exchange = json.optString("exchange", exchange.uppercase()),
                overallStatus = json.optString("overall_status", "UNKNOWN"),
                generatedAt = json.optString("generated_at"),
                marketDataMode = json.optString("market_data_mode", "END_OF_DAY_ONLY"),
                eod = parseItem(json.optJSONObject("eod"), "EOD"),
                macroProviders = parseItems("macro_providers"),
                intelligence = parseItem(json.optJSONObject("intelligence"), "Intelligence"),
                derivedBackfills = parseItems("derived_backfills"),
                reconciliation = parseItem(json.optJSONObject("reconciliation"), "Reconciliation"),
                notes = notes
            )
        }
    }

    /** Fetches server-authorized Upstox V3 intraday candles; provider credentials stay server-side. */
    fun fetchUpstoxOhlcv(
        session: QuantSession,
        exchange: String,
        symbol: String,
        interval: String,
        from: java.time.LocalDate,
        to: java.time.LocalDate
    ): List<OhlcvBar> {
        require(exchange.equals("NSE", ignoreCase = true)) {
            "Upstox V3 candles are currently supported for NSE only."
        }
        require(interval in setOf("1d", "1m", "5m", "10m", "15m", "30m", "1h", "4h")) {
            "Unsupported chart timeframe."
        }
        require(from <= to) { "Chart start date must not be after its end date." }
        val encodedSymbol = java.net.URLEncoder.encode(symbol.trim(), Charsets.UTF_8.name())
        val url = "${session.baseUrl}/api/v1/app/market/candles" +
            "?exchange=NSE&symbol=$encodedSymbol&interval=$interval&from=$from&to=$to"
        val request = Request.Builder()
            .url(url)
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        researchHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(body, response.code))
            require(body.toByteArray(Charsets.UTF_8).size <= 8 * 1024 * 1024) {
                "Candle response exceeds the 8 MB mobile safety limit."
            }
            val rows = JSONObject(body).optJSONArray("bars")
                ?: throw IllegalStateException("Candle response is missing its bars array.")
            require(rows.length() <= 20_000) { "Candle response exceeds the 20,000-bar limit." }
            return buildList(rows.length()) {
                for (index in 0 until rows.length()) {
                    val row = rows.optJSONObject(index)
                        ?: throw IllegalStateException("Candle ${index + 1} is malformed.")
                    val timestamp = try {
                        java.time.OffsetDateTime.parse(row.getString("timestamp"))
                    } catch (failure: Exception) {
                        throw IllegalStateException("Intraday candle ${index + 1} has an invalid timestamp.", failure)
                    }
                    val bar = OhlcvBar(
                        timestamp = timestamp,
                        open = row.optDouble("open", Double.NaN),
                        high = row.optDouble("high", Double.NaN),
                        low = row.optDouble("low", Double.NaN),
                        close = row.optDouble("close", Double.NaN),
                        volume = row.optLong("volume", -1L)
                    )
                    require(
                        bar.open.isFinite() && bar.high.isFinite() && bar.low.isFinite() &&
                            bar.close.isFinite() && bar.volume >= 0L &&
                            bar.open > 0.0 && bar.high >= maxOf(bar.open, bar.close) &&
                            bar.low <= minOf(bar.open, bar.close) && bar.high >= bar.low
                    ) { "Intraday candle ${index + 1} failed OHLCV validation." }
                    add(bar)
                }
            }
        }
    }

    /**
     * Calls the authenticated deterministic backend indicator engine. Input order is
     * preserved exactly; JSON null warm-up values remain null and every returned
     * array is checked against the requested bar count before reaching the chart.
     */
    fun fetchTechnicalIndicators(
        session: QuantSession,
        bars: List<OhlcvBar>,
        startIndex: Int,
        periods: TechnicalIndicatorPeriods = TechnicalIndicatorPeriods()
    ): TechnicalIndicators {
        require(bars.isNotEmpty() && bars.size <= 10_000) {
            "Indicator calculations require between 1 and 10,000 aligned OHLC bars."
        }
        require(startIndex >= 0) { "Indicator source offset cannot be negative." }
        bars.forEachIndexed { index, bar ->
            require(
                bar.open.isFinite() && bar.open > 0.0 &&
                    bar.high.isFinite() && bar.high > 0.0 &&
                    bar.low.isFinite() && bar.low > 0.0 &&
                    bar.close.isFinite() && bar.close > 0.0 &&
                    bar.high >= maxOf(bar.open, bar.close) &&
                    bar.low <= minOf(bar.open, bar.close) &&
                    bar.high >= bar.low
            ) { "OHLC bar ${index + 1} failed validation before indicator calculation." }
        }

        val close = JSONArray()
        val high = JSONArray()
        val low = JSONArray()
        bars.forEach { bar ->
            close.put(bar.close)
            high.put(bar.high)
            low.put(bar.low)
        }
        val payload = JSONObject()
            .put("close", close)
            .put("high", high)
            .put("low", low)
            .put("sma_period", periods.sma)
            .put("ema_period", periods.ema)
            .put("rsi_period", periods.rsi)
            .put("bollinger_period", periods.bollinger)
            .put("bollinger_deviations", periods.bollingerDeviations)
            .put("atr_period", periods.atr)
            .put("adx_period", periods.adx)
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/research/indicators")
            .header("Authorization", "Bearer ${session.accessToken}")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()

        researchHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(body, response.code))
            require(body.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) {
                "Indicator response exceeds the 2 MB mobile safety limit."
            }
            return parseTechnicalIndicatorsResponse(body, startIndex, bars.size)
        }
    }


    fun fetchStrategyCatalogue(session: QuantSession): List<StrategyCatalogueEntry> {
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/strategies")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        researchHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(body, response.code))
            require(body.toByteArray(Charsets.UTF_8).size <= 512 * 1024) {
                "Strategy catalogue exceeds the 512 KB mobile safety limit."
            }
            val records = JSONArray(body)
            return buildList {
                for (index in 0 until records.length()) {
                    val item = records.optJSONObject(index) ?: continue
                    val fields = item.optJSONArray("required_fields") ?: JSONArray()
                    val requiredFields = buildList {
                        for (fieldIndex in 0 until fields.length()) {
                            fields.optString(fieldIndex).takeIf { it.isNotBlank() }?.let(::add)
                        }
                    }
                    add(StrategyCatalogueEntry(
                        strategyId = item.optString("strategy_id"),
                        name = item.optString("name"),
                        family = item.optString("family"),
                        horizon = item.optString("horizon"),
                        formula = item.optString("formula"),
                        useCase = item.optString("use_case"),
                        benefit = item.optString("benefit"),
                        requiredFields = requiredFields,
                        executionStatus = item.optString("execution_status"),
                        validationStatus = item.optString("validation_status"),
                        version = item.optString("version"),
                        description = item.optString("description")
                    ))
                }
            }
        }
    }

    fun scanStrategies(
        session: QuantSession,
        scan: StrategyScanRequest
    ): StrategyScanResponse {
        require(scan.exchange.uppercase(Locale.ROOT) in setOf("NSE", "BSE")) {
            "Exchange must be NSE or BSE."
        }
        require(scan.strategyIds.isNotEmpty() && scan.strategyIds.size <= 6) {
            "Select between one and six daily strategies."
        }
        require(scan.strategyIds.distinct().size == scan.strategyIds.size) {
            "Duplicate strategy selections are not allowed."
        }
        require(scan.minimumPrice.isFinite() && scan.minimumPrice >= 0.0)
        require(scan.minimumAverageTurnover.isFinite() && scan.minimumAverageTurnover >= 0.0)
        require(scan.maxResults in 1..2000)

        val payload = JSONObject()
            .put("exchange", scan.exchange.uppercase(Locale.ROOT))
            .put("strategy_ids", JSONArray(scan.strategyIds))
            .put("allow_unadjusted", scan.allowUnadjusted)
            .put("include_context", scan.includeContext)
            .put("include_trade_to_trade", scan.includeTradeToTrade)
            .put("minimum_price", scan.minimumPrice)
            .put("minimum_average_turnover", scan.minimumAverageTurnover)
            .put("max_results", scan.maxResults)
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/research/strategy-scan")
            .header("Authorization", "Bearer ${session.accessToken}")
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .build()
        researchHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(body, response.code))
            require(body.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) {
                "Strategy scan response exceeds the 2 MB mobile safety limit."
            }
            val root = JSONObject(body)
            val exclusionsJson = root.optJSONObject("exclusions") ?: JSONObject()
            val exclusions = buildMap {
                val keys = exclusionsJson.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    put(key, exclusionsJson.optInt(key))
                }
            }
            val countsJson = root.optJSONObject("strategy_counts") ?: JSONObject()
            val strategyCounts = buildMap {
                val strategyKeys = countsJson.keys()
                while (strategyKeys.hasNext()) {
                    val strategyId = strategyKeys.next()
                    val counts = countsJson.optJSONObject(strategyId) ?: JSONObject()
                    val values = buildMap {
                        val signalKeys = counts.keys()
                        while (signalKeys.hasNext()) {
                            val key = signalKeys.next()
                            put(key, counts.optInt(key))
                        }
                    }
                    put(strategyId, values)
                }
            }
            val resultsJson = root.optJSONArray("results") ?: JSONArray()
            val results = buildList {
                for (index in 0 until resultsJson.length()) {
                    val item = resultsJson.optJSONObject(index) ?: continue
                    val turnover = if (item.isNull("average_turnover_20")) null
                        else item.optDouble("average_turnover_20", Double.NaN).takeIf { it.isFinite() }
                    add(StrategyScanMatch(
                        isin = item.optString("isin"),
                        symbol = item.optString("symbol"),
                        strategyId = item.optString("strategy_id"),
                        signal = item.optString("signal"),
                        direction = item.optString("direction"),
                        signalKind = item.optString("signal_kind"),
                        asOf = item.optString("as_of"),
                        close = item.optDouble("close"),
                        volume = item.optLong("volume"),
                        rawVolume = item.optLong("raw_volume", item.optLong("volume")),
                        volumeBasis = item.optString("volume_basis", "RAW_AS_TRADED"),
                        averageTurnover20 = turnover,
                        priceBasis = item.optString("price_basis"),
                        provider = item.optString("provider").takeIf { it.isNotBlank() && it != "null" },
                        qualityStatus = item.optString("quality_status").takeIf { it.isNotBlank() && it != "null" },
                        barsUsed = item.optInt("bars_used")
                    ))
                }
            }
            return StrategyScanResponse(
                exchange = root.optString("exchange"),
                asOf = root.optString("as_of"),
                universeTotalMembers = root.optInt("universe_total_members"),
                universeMembersWithAsOfBars = root.optInt("universe_members_with_as_of_bars"),
                universeCoverageFraction = root.optDouble("universe_coverage_fraction"),
                historyRowsReceived = root.optInt("history_rows_received"),
                universeMembers = root.optInt("universe_members"),
                membersWithHistory = root.optInt("members_with_history"),
                eligibleWithValidHistory = root.optInt("eligible_with_valid_history"),
                matchesTotal = root.optInt("matches_total"),
                matchesReturned = root.optInt("matches_returned"),
                resultsTruncated = root.optBoolean("results_truncated"),
                exclusions = exclusions,
                strategyCounts = strategyCounts,
                results = results,
                dataMode = root.optString("data_mode"),
                source = root.optString("source"),
                universeMethod = root.optString("universe_method"),
                executionMode = root.optString("execution_mode"),
                priceBasisPolicy = root.optString("price_basis_policy"),
                volumeBasisPolicy = root.optString("volume_basis_policy", "RAW_AS_TRADED")
            )
        }
    }


    fun fetchEventStudy(
        session: QuantSession,
        symbol: String,
        eventDate: String,
        benchmarkSymbol: String?
    ): EventStudyResult {
        require(symbol.matches(Regex("[A-Za-z0-9&._-]{1,40}"))) { "Enter a valid NSE symbol." }
        require(eventDate.matches(Regex("\\d{4}-\\d{2}-\\d{2}"))) { "Event date must use YYYY-MM-DD." }
        require(benchmarkSymbol == null || benchmarkSymbol.isBlank() ||
            benchmarkSymbol.matches(Regex("[A-Za-z0-9&._-]{1,40}"))) { "Enter a valid benchmark symbol." }
        val benchmarkQuery = benchmarkSymbol?.takeIf { it.isNotBlank() }?.let {
            "&benchmark_symbol=${java.net.URLEncoder.encode(it.trim(), Charsets.UTF_8.name())}"
        }.orEmpty()
        val encodedSymbol = java.net.URLEncoder.encode(symbol.trim().uppercase(), Charsets.UTF_8.name())
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/research/event-study/nse/$encodedSymbol?event_date=$eventDate$benchmarkQuery")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(body, response.code))
            require(body.toByteArray(Charsets.UTF_8).size <= 512 * 1024) {
                "Event-study response exceeds the 512 KB safety limit."
            }
            val json = JSONObject(body)
            val actionJson = json.optJSONArray("corporate_actions") ?: JSONArray()
            val corporateActions = buildList {
                for (index in 0 until actionJson.length()) {
                    val item = actionJson.optJSONObject(index) ?: continue
                    add(CorporateActionEvidence(
                        exDate = item.optString("ex_date"),
                        actionType = item.optString("action_type"),
                        rawSubject = item.optString("raw_subject"),
                        companyName = item.optString("company_name"),
                        ratioNum = item.optLong("ratio_num").takeIf { item.has("ratio_num") && !item.isNull("ratio_num") },
                        ratioDen = item.optLong("ratio_den").takeIf { item.has("ratio_den") && !item.isNull("ratio_den") },
                        cashAmount = item.optDouble("cash_amount", Double.NaN).takeIf { it.isFinite() }
                    ))
                }
            }
            val limitationsJson = json.optJSONArray("limitations") ?: JSONArray()
            val limitations = buildList {
                for (index in 0 until limitationsJson.length()) {
                    limitationsJson.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                }
            }
            fun optionalDouble(key: String): Double? =
                json.optDouble(key, Double.NaN).takeIf { it.isFinite() }
            return EventStudyResult(
                exchange = json.optString("exchange"),
                symbol = json.optString("symbol"),
                eventDate = json.optString("event_date"),
                anchorDate = json.optString("anchor_date"),
                firstPostEventDate = json.optString("first_post_event_date"),
                lastPostEventDate = json.optString("last_post_event_date"),
                preEventReturn = optionalDouble("pre_event_period_return"),
                cumulativeReturn = optionalDouble("cumulative_return"),
                marketAdjustedReturn = optionalDouble("market_adjusted_cumulative_return"),
                cumulativeAbnormalReturn = optionalDouble("cumulative_abnormal_return"),
                benchmarkSymbol = json.optString("benchmark_symbol").takeIf { it.isNotBlank() && it != "null" },
                benchmarkMatches = json.optInt("benchmark_observations_matched"),
                postBarsUsed = json.optInt("post_event_bars_used"),
                method = json.optString("method"),
                priceBasis = json.optString("price_basis", "RAW_OR_MIXED_CLOSE"),
                corporateActions = corporateActions,
                limitations = limitations,
                isin = json.optString("isin").takeIf { it.isNotBlank() && it != "null" },
                symbolAsOfAnchor = json.optString("symbol_as_of_anchor").takeIf { it.isNotBlank() && it != "null" },
                symbolValidFrom = json.optString("symbol_valid_from").takeIf { it.isNotBlank() && it != "null" },
                symbolValidTo = json.optString("symbol_valid_to").takeIf { it.isNotBlank() && it != "null" },
                symbolHistoryProvider = json.optString("symbol_history_provider").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }


    fun fetchMarketIntegrityStatus(session: QuantSession, exchange: String = "NSE"): MarketIntegrityStatus {
        require(exchange.uppercase() in setOf("NSE", "BSE")) { "Exchange must be NSE or BSE." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market/data-integrity?exchange=${exchange.uppercase()}")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        researchHttp.newCall(request).execute().use { response ->
            val body = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(body, response.code))
            require(body.toByteArray(Charsets.UTF_8).size <= 512 * 1024) {
                "Market integrity response exceeds the 512 KB safety limit."
            }
            val json = JSONObject(body)
            val reportJson = json.optJSONObject("latest_report")
            val differencesJson = reportJson?.optJSONArray("differences") ?: JSONArray()
            val differences = buildList {
                for (index in 0 until differencesJson.length()) {
                    val item = differencesJson.optJSONObject(index) ?: continue
                    add(MarketIntegrityDifference(
                        kind = item.optString("kind"),
                        symbol = item.optString("symbol"),
                        series = item.optString("series"),
                        field = item.optString("field").takeIf { it.isNotBlank() && it != "null" },
                        officialValue = item.optString("official_value").takeIf { it.isNotBlank() && it != "null" },
                        storedValue = item.optString("stored_value").takeIf { it.isNotBlank() && it != "null" }
                    ))
                }
            }
            val report = reportJson?.let {
                MarketReconciliationReport(
                    tradingDate = it.optString("trading_date"),
                    status = it.optString("status"),
                    officialRows = it.optInt("official_rows"),
                    referenceRows = it.optInt("reference_rows"),
                    matchedRows = it.optInt("matched_rows"),
                    mismatchRows = it.optInt("mismatch_rows"),
                    missingReferenceRows = it.optInt("missing_reference_rows"),
                    missingOfficialRows = it.optInt("missing_official_rows"),
                    sourceUrl = it.optString("source_url"),
                    differences = differences
                )
            }
            val backfillJson = json.optJSONArray("backfills") ?: JSONArray()
            val backfills = buildList {
                for (index in 0 until backfillJson.length()) {
                    val item = backfillJson.optJSONObject(index) ?: continue
                    add(HistoricalBackfillSummary(
                        year = item.optInt("year"),
                        status = item.optString("status"),
                        rowsSeen = item.optLong("rows_seen"),
                        rowsUpserted = item.optLong("rows_upserted"),
                        completedAt = item.optString("completed_at").takeIf { it.isNotBlank() && it != "null" }
                    ))
                }
            }

            val derivedJson = json.optJSONArray("derived_backfills") ?: JSONArray()
            val derivedBackfills = buildList {
                for (index in 0 until derivedJson.length()) {
                    val item = derivedJson.optJSONObject(index) ?: continue
                    add(DerivedBackfillSummary(
                        year = item.optInt("year"),
                        datasetKind = item.optString("dataset_kind"),
                        status = item.optString("status"),
                        rowsSeen = item.optLong("rows_seen"),
                        rowsUpserted = item.optLong("rows_upserted"),
                        completedAt = item.optString("completed_at").takeIf { it.isNotBlank() && it != "null" }
                    ))
                }
            }
            return MarketIntegrityStatus(
                exchange = json.optString("exchange", exchange.uppercase()),
                status = json.optString("status", "UNKNOWN"),
                latestReport = report,
                backfills = backfills,
                derivedBackfills = derivedBackfills
            )
        }
    }


    fun fetchMacroResearch(session: QuantSession): MacroResearchSummary {
        val errors = mutableListOf<String>()
        fun requestJson(path: String, post: Boolean = false): JSONObject? {
            val builder = Request.Builder()
                .url("${session.baseUrl}${path}")
                .header("Authorization", "Bearer ${session.accessToken}")
            val request = if (post) {
                builder.post("{}".toRequestBody("application/json".toMediaType())).build()
            } else builder.get().build()
            return try {
                researchHttp.newCall(request).execute().use { response ->
                    val body = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        errors += "${path}: ${apiError(body, response.code)}"
                        null
                    } else {
                        require(body.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) {
                            "Macro research response exceeds the 2 MB safety limit."
                        }
                        JSONObject(body)
                    }
                }
            } catch (failure: Exception) {
                errors += "${path}: ${failure.message ?: "provider unavailable"}"
                null
            }
        }

        val refresh = requestJson("/api/v1/app/research/macro/refresh", post = true)
        // Query each provider explicitly. This avoids an unfiltered mixed-provider
        // history response masking a provider-specific read failure or truncation.
        val worldBankHistory = requestJson("/api/v1/app/research/macro/history?provider=WORLD_BANK&limit=2000")
        val rbiHistory = requestJson("/api/v1/app/research/macro/history?provider=RBIH_DBIE_MIRROR&limit=2000")
        val fredHistory = requestJson("/api/v1/app/research/macro/history?provider=FRED&limit=2000")
        val historyResponses = listOfNotNull(worldBankHistory, rbiHistory, fredHistory)
        val historyRows = JSONArray()
        historyResponses.forEach { response ->
            val rows = response.optJSONArray("observations") ?: JSONArray()
            for (index in 0 until rows.length()) historyRows.put(rows.optJSONObject(index))
        }
        val latestBySeries = linkedMapOf<String, JSONObject>()
        val fredSeries = linkedSetOf<String>()
        for (index in 0 until historyRows.length()) {
            val item = historyRows.optJSONObject(index) ?: continue
            val provider = item.optString("provider").uppercase()
            val key = item.optString("series_key")
            if (provider == "FRED") fredSeries += key
            if (provider !in setOf("WORLD_BANK", "RBIH_DBIE_MIRROR", "FRED")) continue
            if (key.isBlank()) continue
            val groupKey = "$provider:$key"
            val prior = latestBySeries[groupKey]
            if (prior == null || item.optString("period") >= prior.optString("period")) {
                latestBySeries[groupKey] = item
            }
        }
        val macroSeries = latestBySeries.values.map { item ->
            val metadata = item.optJSONObject("metadata")
            MacroSeriesObservation(
                key = item.optString("series_key"),
                label = item.optString("label"),
                frequency = item.optString("frequency"),
                unit = item.optString("unit"),
                latestPeriod = item.optString("period").takeIf { it.isNotBlank() && it != "null" },
                latestValue = item.optDouble("value", Double.NaN).takeIf { it.isFinite() },
                source = item.optString("provider").uppercase() + (metadata?.optString("source")?.let { " · $it" } ?: ""),
                provider = item.optString("provider").uppercase()
            )
        }

        val amfi = requestJson("/api/v1/app/research/macro/amfi-nav?limit=10")
        val navRows = amfi?.optJSONArray("observations") ?: JSONArray()
        val navs = buildList {
            for (index in 0 until navRows.length()) {
                val item = navRows.optJSONObject(index) ?: continue
                val nav = item.optDouble("nav", Double.NaN)
                if (!nav.isFinite()) continue
                add(AmfiNavObservation(
                    schemeCode = item.optInt("scheme_code"),
                    schemeName = item.optString("scheme_name"),
                    nav = nav,
                    navDate = item.optString("nav_date")
                ))
            }
        }
        val providerRows = refresh?.optJSONArray("providers") ?: JSONArray()
        val providerStatuses = buildList {
            for (index in 0 until providerRows.length()) {
                val item = providerRows.optJSONObject(index) ?: continue
                val provider = item.optString("provider")
                val status = item.optString("status")
                val rows = item.optInt("rows_seen")
                add(if (rows > 0) "$provider · $status · $rows observations" else "$provider · $status")
                if (status == "FAILED") {
                    errors += "$provider: ${item.optString("error", "refresh failed")}"
                }
                val warnings = item.optJSONArray("warnings") ?: JSONArray()
                for (warningIndex in 0 until warnings.length()) {
                    errors += "$provider: ${warnings.optString(warningIndex)}"
                }
            }
        }
        return MacroResearchSummary(
            retrievedAt = refresh?.optString("retrieved_at")?.takeIf { it != "null" }.orEmpty(),
            worldBankSeries = macroSeries,
            amfiNavCount = amfi?.optInt("result_count") ?: 0,
            amfiExamples = navs,
            // Configuration is a backend runtime property, not proof that at least
            // one FRED observation has already been persisted. A valid key can be
            // configured while the upstream request or DB persistence is failing.
            fredConfigured = (0 until providerRows.length()).asSequence()
                .mapNotNull { providerRows.optJSONObject(it) }
                .firstOrNull { it.optString("provider") == "FRED" }
                ?.optBoolean("configured", false),
            fredSeriesCount = fredSeries.size,
            providerErrors = errors,
            persistedObservationCount = historyResponses.sumOf { it.optInt("count") },
            rbiDbieSeriesCount = latestBySeries.keys.count { it.startsWith("RBIH_DBIE_MIRROR:") },
            providerStatuses = providerStatuses
        )
    }

    fun fetchAiProviders(session: QuantSession): List<AiProvider> {
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/providers")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            val records = JSONObject(text).optJSONArray("providers")
                ?: throw IllegalStateException("AI provider catalogue is unavailable.")
            return buildList {
                for (index in 0 until records.length()) {
                    val item = records.optJSONObject(index) ?: continue
                    val ids = item.optJSONArray("credential_ids") ?: JSONArray()
                    add(AiProvider(
                        providerId = item.optString("provider_id"),
                        configured = item.optBoolean("configured", false),
                        credentialIds = buildList {
                            for (idIndex in 0 until ids.length()) {
                                ids.optString(idIndex).takeIf { it.isNotBlank() }?.let(::add)
                            }
                        }
                    ))
                }
            }
        }
    }


    fun fetchAiTaskRoutes(session: QuantSession): Map<String, AiTaskRoute> {
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/task-routes")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            val routes = JSONObject(text).optJSONObject("routes") ?: JSONObject()
            return buildMap {
                val keys = routes.keys()
                while (keys.hasNext()) {
                    val task = keys.next()
                    val route = routes.optJSONObject(task) ?: continue
                    val provider = route.optString("provider_id")
                    val model = route.optString("model")
                    if (provider.isBlank() || model.isBlank()) continue
                    val fallbackJson = route.optJSONArray("fallback_providers") ?: JSONArray()
                    val fallbacks = buildList {
                        for (index in 0 until fallbackJson.length()) {
                            fallbackJson.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                        }
                    }
                    put(task, AiTaskRoute(provider, model, fallbacks))
                }
            }
        }
    }

    fun fetchAiResearchRuns(session: QuantSession, limit: Int = 20): List<AiResearchRun> {
        require(limit in 1..100) { "Research history limit must be between 1 and 100." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/research/runs?limit=$limit")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 512 * 1024) {
                "AI research history exceeds the 512 KB mobile safety limit."
            }
            val rows = JSONObject(text).optJSONArray("runs") ?: JSONArray()
            return buildList {
                for (index in 0 until rows.length()) {
                    val item = rows.optJSONObject(index) ?: continue
                    val usage = item.optJSONObject("token_usage") ?: JSONObject()
                    val cost = if (item.isNull("cost_usd")) null else item.optDouble("cost_usd").takeIf { it.isFinite() }
                    add(AiResearchRun(
                        runId = item.optString("run_id"),
                        taskType = item.optString("task_type"),
                        providerId = item.optString("provider_id"),
                        model = item.optString("model"),
                        status = item.optString("status"),
                        promptTokens = usage.optLong("prompt_tokens").coerceAtLeast(0L),
                        completionTokens = usage.optLong("completion_tokens").coerceAtLeast(0L),
                        totalTokens = usage.optLong("total_tokens", usage.optLong("reserved_tokens")).coerceAtLeast(0L),
                        costUsd = cost,
                        costStatus = item.optString("cost_status", "NOT_TRACKED"),
                        fallbackUsed = item.optBoolean("fallback_used"),
                        createdAt = item.optString("created_at")
                    ))
                }
            }
        }
    }

    fun fetchAiResearchRun(session: QuantSession, runId: String): AiResearchRunDetail {
        require(runId.length in 1..64 && runId.all { it.isLetterOrDigit() || it == '-' }) {
            "Invalid archived research run identifier."
        }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/research/runs/$runId")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 512 * 1024) {
                "Archived AI research run exceeds the 512 KB mobile safety limit."
            }
            val json = JSONObject(text)
            fun jsonValue(key: String): String {
                val value = json.opt(key)
                return when (value) {
                    null, JSONObject.NULL -> "{}"
                    is JSONObject -> value.toString(2)
                    is JSONArray -> value.toString(2)
                    else -> value.toString()
                }
            }
            val cost = if (json.isNull("cost_usd")) null else json.optDouble("cost_usd").takeIf { it.isFinite() }
            return AiResearchRunDetail(
                runId = json.optString("run_id"),
                taskType = json.optString("task_type"),
                providerId = json.optString("provider_id"),
                model = json.optString("model"),
                status = json.optString("status"),
                requestHash = json.optString("request_hash"),
                requestPayloadJson = jsonValue("request_payload"),
                responsePayloadJson = jsonValue("response_payload"),
                tokenUsageJson = jsonValue("token_usage"),
                costUsd = cost,
                costStatus = json.optString("cost_status", "NOT_TRACKED"),
                fallbackUsed = json.optBoolean("fallback_used"),
                sourceRefsJson = jsonValue("source_refs"),
                verificationJson = jsonValue("verification"),
                createdAt = json.optString("created_at"),
                completedAt = json.optString("completed_at").takeIf { it.isNotBlank() && it != "null" }
            )
        }
    }

    fun fetchAiBudgetStatus(session: QuantSession): AiBudgetStatus {
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/budget")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 64 * 1024) {
                "AI budget response exceeds the 64 KB mobile safety limit."
            }
            val json = JSONObject(text)
            val daily = json.optJSONObject("daily") ?: JSONObject()
            val monthly = json.optJSONObject("monthly") ?: JSONObject()
            fun nullableLong(source: JSONObject, key: String): Long? =
                if (source.isNull(key)) null else source.optLong(key).coerceAtLeast(0L)
            return AiBudgetStatus(
                enabled = json.optBoolean("enabled"),
                dailyUsedTokens = daily.optLong("used_tokens").coerceAtLeast(0L),
                dailyLimitTokens = nullableLong(daily, "limit_tokens"),
                dailyRemainingTokens = nullableLong(daily, "remaining_tokens"),
                monthlyUsedTokens = monthly.optLong("used_tokens").coerceAtLeast(0L),
                monthlyLimitTokens = nullableLong(monthly, "limit_tokens"),
                monthlyRemainingTokens = nullableLong(monthly, "remaining_tokens")
            )
        }
    }

    fun saveAiProviderCredential(session: QuantSession, providerId: String, apiKey: String) {
        require(providerId in setOf("deepseek", "groq", "openrouter", "gemini", "openai")) {
            "Unsupported AI provider."
        }
        require(apiKey.length in 20..4096) { "Provider API key length is invalid." }
        val body = JSONObject().put("api_key", apiKey)
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/providers/$providerId/credential")
            .header("Authorization", "Bearer ${session.accessToken}")
            .put(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
        }
    }

    fun deleteAiProviderCredential(session: QuantSession, providerId: String) {
        require(providerId in setOf("deepseek", "groq", "openrouter", "gemini", "openai")) { "Unsupported AI provider." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/providers/$providerId/credential")
            .header("Authorization", "Bearer ${session.accessToken}")
            .delete()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
        }
    }

    fun saveUpstoxAnalyticsToken(session: QuantSession, token: String) {
        require(token.length in 20..4096) { "Upstox Analytics Token length is invalid." }
        val body = JSONObject().put("token", token)
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/integrations/upstox/analytics-token")
            .header("Authorization", "Bearer ${session.accessToken}")
            .put(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
        }
    }

    fun fetchUpstoxConfigured(session: QuantSession): Boolean {
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/integrations/upstox/status")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            return JSONObject(text).optBoolean("configured", false)
        }
    }


    fun sendAiMessage(
        session: QuantSession,
        providerId: String?,
        model: String?,
        messages: List<AiChatMessage>,
        credentialId: String?,
        fallbackProviders: List<String>,
        taskType: String,
        enabledProviderIds: List<String>
    ): AiCompletion {
        require((providerId.isNullOrBlank() && model.isNullOrBlank()) ||
            (!providerId.isNullOrBlank() && !model.isNullOrBlank())) {
            "Provider and model must be supplied together, or both omitted for server routing."
        }
        require(taskType in setOf("chat", "research", "macro_analysis", "filing_extraction", "claim_verification", "summarization")) {
            "Unsupported AI task type."
        }
        require(messages.isNotEmpty() && messages.size <= 12) { "Keep AI conversations to the latest 12 messages." }
        val boundedMessages = mutableListOf<AiChatMessage>()
        var combinedCharacters = 0
        messages.asReversed().forEach { message ->
            if (boundedMessages.size < 10 && combinedCharacters + message.content.length <= 22_000) {
                boundedMessages.add(message)
                combinedCharacters += message.content.length
            }
        }
        require(boundedMessages.isNotEmpty()) { "Conversation is too large to send safely." }
        val messageArray = JSONArray().apply {
            boundedMessages.asReversed().forEach { message ->
                put(JSONObject().put("role", message.role).put("content", message.content))
            }
        }
        val body = JSONObject()
            .put("messages", messageArray)
            .put("task_type", taskType)
            .put("max_tokens", 1200)
            .put("temperature", 0.2)
            .put("enabled_provider_ids", JSONArray().apply {
                enabledProviderIds.distinct().filter { it in setOf("openai", "gemini", "deepseek", "groq", "openrouter") }
                    .forEach { put(it) }
            })
        if (!providerId.isNullOrBlank()) body.put("provider_id", providerId)
        if (!model.isNullOrBlank()) body.put("model", model)
        if (!credentialId.isNullOrBlank()) body.put("credential_id", credentialId)
        body.put("fallback_providers", JSONArray().apply { fallbackProviders.distinct().take(3).forEach { put(it) } })
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/chat")
            .header("Authorization", "Bearer ${session.accessToken}")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            return parseAiCompletion(JSONObject(text))
        }
    }

    fun requestAiStrategyBrief(
        session: QuantSession,
        providerId: String?,
        model: String?,
        symbol: String,
        exchange: String,
        fromDate: String,
        toDate: String,
        strategyContext: String,
        credentialId: String?,
        fallbackProviders: List<String>,
        automaticTaskRouting: Boolean,
        enabledProviderIds: List<String>
    ): AiStrategyBrief {
        require((providerId.isNullOrBlank() && model.isNullOrBlank()) ||
            (!providerId.isNullOrBlank() && !model.isNullOrBlank())) {
            "Provider and model must be supplied together, or both omitted for automatic selection."
        }
        val body = JSONObject()
            .put("symbol", symbol.trim().uppercase())
            .put("automatic_task_routing", providerId.isNullOrBlank() && model.isNullOrBlank())
            .put("enabled_provider_ids", JSONArray().apply {
                enabledProviderIds.distinct().filter { it in setOf("openai", "gemini", "deepseek", "groq", "openrouter") }
                    .forEach { put(it) }
            })
            .put("exchange", exchange.uppercase())
            .put("from_date", fromDate)
            .put("to_date", toDate)
            .put("strategy_context", strategyContext)
        if (!providerId.isNullOrBlank() && !model.isNullOrBlank()) {
            body.put("provider_id", providerId)
            body.put("model", model)
        }
        if (!credentialId.isNullOrBlank()) body.put("credential_id", credentialId)
        body.put("fallback_providers", JSONArray().apply { fallbackProviders.distinct().take(3).forEach { put(it) } })
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/ai/strategy-brief")
            .header("Authorization", "Bearer ${session.accessToken}")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) {
                "Recovered EOD dataset exceeds the 2 MB mobile response limit."
            }
            val json = JSONObject(text)
            val evidenceJson = json.optJSONObject("evidence") ?: JSONObject()
            val barsJson = json.optJSONArray("bars") ?: JSONArray()
            val limitationsJson = json.optJSONArray("limitations") ?: JSONArray()
            val bars = buildList {
                for (index in 0 until barsJson.length()) {
                    val item = barsJson.optJSONObject(index) ?: continue
                    add(AiDailyBar(
                        date = item.optString("date"),
                        open = item.optDouble("open"),
                        high = item.optDouble("high"),
                        low = item.optDouble("low"),
                        close = item.optDouble("close"),
                        volume = item.optLong("volume")
                    ))
                }
            }
            return AiStrategyBrief(
                provider = json.optString("provider"),
                dataMode = json.optString("data_mode"),
                exchange = json.optString("exchange"),
                symbol = json.optString("symbol"),
                firstTradingDate = json.optString("first_trading_date"),
                latestTradingDate = json.optString("latest_trading_date"),
                receivedAt = json.optString("received_at"),
                barCount = json.optInt("bar_count"),
                evidence = AiStrategyEvidence(
                    latestClose = evidenceJson.optDouble("latest_close"),
                    sma20 = evidenceJson.optionalDouble("sma20"),
                    sma50 = evidenceJson.optionalDouble("sma50"),
                    rsi14 = evidenceJson.optionalDouble("rsi14"),
                    atr14 = evidenceJson.optionalDouble("atr14"),
                    adx14 = evidenceJson.optionalDouble("adx14"),
                    donchianState = evidenceJson.optString("latest_close_vs_donchian"),
                    relativeVolume20 = evidenceJson.optionalDouble("relative_volume_vs_prior_20_sessions"),
                    return21 = evidenceJson.optionalDouble("return_21_sessions_fraction"),
                    return63 = evidenceJson.optionalDouble("return_63_sessions_fraction"),
                    trendContext = evidenceJson.optString("trend_context")
                ),
                bars = bars,
                ai = json.optJSONObject("ai")?.let(::parseAiCompletion),
                aiError = json.optString("ai_error").takeIf { it.isNotBlank() && it != "null" },
                dataRights = json.optString("data_rights"),
                limitations = buildList {
                    for (index in 0 until limitationsJson.length()) {
                        limitationsJson.optString(index).takeIf { it.isNotBlank() }?.let(::add)
                    }
                }
            )
        }
    }

    private fun parseAiCompletion(json: JSONObject) = AiCompletion(
        providerId = json.optString("provider_id"),
        credentialId = json.optString("credential_id").takeIf { it.isNotBlank() && it != "null" },
        model = json.optString("model"),
        content = json.optString("content"),
        fallbackUsed = json.optBoolean("fallback_used", false),
        taskType = json.optString("task_type", "chat"),
        promptTokens = json.optInt("usage_prompt_tokens", json.optJSONObject("usage")?.optInt("prompt_tokens") ?: 0),
        completionTokens = json.optInt("usage_completion_tokens", json.optJSONObject("usage")?.optInt("completion_tokens") ?: 0),
        totalTokens = json.optInt("usage_total_tokens", json.optJSONObject("usage")?.optInt("total_tokens") ?: 0),
        costUsd = json.optJSONObject("cost")?.optDouble("usd")?.takeIf { it.isFinite() }
            ?: json.optDouble("cost_usd", Double.NaN).takeIf { it.isFinite() },
        costStatus = json.optString("cost_status", "UNKNOWN_MODEL_PRICING")
    )

    private fun JSONObject.optionalDouble(key: String): Double? {
        if (!has(key) || isNull(key)) return null
        val value = optDouble(key, Double.NaN)
        return value.takeIf { it.isFinite() }
    }

    private fun apiError(body: String, code: Int): String {
        val detail = runCatching { JSONObject(body).opt("detail") }.getOrNull()
        return when (detail) {
            is String -> detail.take(400)
            is JSONObject -> detail.optString("message").takeIf { it.isNotBlank() }
                ?: "Quant API request failed (HTTP $code)."
            else -> "Quant API request failed (HTTP $code)."
        }
    }


    fun requestMarketIngestion(
        session: QuantSession,
        exchange: String = "nse",
        force: Boolean = false
    ): String {
        require(exchange in setOf("nse", "bse")) { "Unsupported exchange." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market-data/ingestion/collect/$exchange?force=$force")
            .header("Authorization", "Bearer ${session.accessToken}")
            .post("{}".toRequestBody("application/json".toMediaType()))
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            return JSONObject(text).optString("status", "UNKNOWN")
        }
    }

    fun fetchMarketIngestionStatus(
        session: QuantSession,
        exchange: String = "nse"
    ): MarketIngestionStatus {
        require(exchange in setOf("nse", "bse")) { "Unsupported exchange." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market-data/ingestion/status?exchange=$exchange")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            val root = JSONObject(text)
            fun optionalString(key: String): String? =
                root.optString(key).takeIf { it.isNotBlank() && it != "null" }
            return MarketIngestionStatus(
                exchange = root.optString("exchange", exchange.uppercase()),
                status = root.optString("status", "UNKNOWN"),
                provider = optionalString("provider"),
                tradingDate = optionalString("trading_date"),
                rowsReceived = root.optInt("rows_received"),
                rowsSkipped = root.optInt("rows_skipped"),
                rowsUpserted = root.optInt("rows_upserted"),
                startedAt = optionalString("started_at"),
                completedAt = optionalString("completed_at"),
                errorCode = optionalString("error_code"),
                errorMessage = optionalString("error_message"),
                lastSuccessfulTradingDate = optionalString("last_successful_trading_date"),
                lastSuccessfulProvider = optionalString("last_successful_provider"),
                lastSuccessfulRows = root.optInt("last_successful_rows"),
                lastSuccessfulAt = optionalString("last_successful_at")
            )
        }
    }
    fun fetchMarketHistoryBulk(
        session: QuantSession,
        exchange: String,
        targets: List<MarketHistoryTarget>,
        toDate: LocalDate,
        limitPerSymbol: Int = 60
    ): MarketHistoryBulkResult {
        val market = exchange.trim().lowercase(Locale.ROOT)
        require(market in setOf("nse", "bse")) { "Exchange must be NSE or BSE." }
        require(targets.isNotEmpty() && targets.size <= 2_000) {
            "Bulk history supports 1 to 2,000 imported instruments per request."
        }
        require(limitPerSymbol in 1..60) { "Bulk history limit must be between 1 and 60 bars per symbol." }
        val normalized = targets.map {
            val symbol = it.symbol.trim().uppercase(Locale.ROOT)
            require(symbol.matches(Regex("^[A-Z0-9][A-Z0-9&-]{0,29}$"))) {
                "Invalid instrument symbol in bulk history request."
            }
            require(!it.fromDate.isAfter(toDate)) { "Bulk history start date is after the end date." }
            symbol to it.fromDate
        }
        require(normalized.map { it.first }.distinct().size == normalized.size) {
            "Bulk history request contains duplicate symbols."
        }
        val body = JSONObject()
            .put("exchange", market)
            .put("targets", JSONArray().apply {
                normalized.forEach { (symbol, fromDate) ->
                    put(JSONObject().put("symbol", symbol).put("from_date", fromDate.toString()))
                }
            })
            .put("to_date", toDate.toString())
            .put("limit_per_symbol", limitPerSymbol)
        val request = Request.Builder()
            .url(session.baseUrl + "/api/v1/app/market-data/ingestion/history/bulk")
            .header("Authorization", "Bearer " + session.accessToken)
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .build()
        researchHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 12 * 1024 * 1024) {
                "Bulk market history response exceeds the 12 MB mobile safety limit."
            }
            val root = JSONObject(text)
            val rows = root.optJSONArray("bars") ?: JSONArray()
            val grouped = linkedMapOf<String, MutableList<OhlcvBar>>()
            val providers = linkedMapOf<String, String>()
            for (index in 0 until rows.length()) {
                val row = rows.optJSONObject(index) ?: continue
                val symbol = row.optString("symbol").trim().uppercase(Locale.ROOT)
                if (symbol.isBlank()) continue
                val date = LocalDate.parse(row.getString("date"))
                val timestamp = OffsetDateTime.parse(date.toString() + "T00:00:00+05:30")
                val open = row.getDouble("open")
                val high = row.getDouble("high")
                val low = row.getDouble("low")
                val close = row.getDouble("close")
                val volume = row.optLong("volume", 0L)
                require(open > 0.0 && high >= maxOf(open, close) && low <= minOf(open, close) && high >= low) {
                    "Bulk history returned invalid OHLC values for " + symbol
                }
                require(volume >= 0L) { "Bulk history returned negative volume for " + symbol }
                grouped.getOrPut(symbol) { mutableListOf() }.add(
                    OhlcvBar(timestamp, open, high, low, close, volume)
                )
                row.optString("provider").takeIf { it.isNotBlank() }?.let { providers[symbol] = it }
            }
            return MarketHistoryBulkResult(
                barsBySymbol = grouped.mapValues { (_, bars) -> bars.sortedBy { it.timestamp.toInstant() } },
                providersBySymbol = providers
            )
        }
    }

    fun fetchLatestEodMarketSnapshot(
        session: QuantSession,
        exchange: String = "nse",
        limit: Int = 20
    ): EodMarketSnapshot {
        require(exchange in setOf("nse", "bse")) { "Unsupported exchange." }
        require(limit in 1..50) { "Snapshot limit must be between 1 and 50." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market-data/ingestion/snapshot/$exchange?limit=$limit")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            val root = JSONObject(text)
            val summary = root.getJSONObject("summary")
            return EodMarketSnapshot(
                provider = root.optString("provider", "unknown"),
                dataMode = root.optString("data_mode", "END_OF_DAY"),
                exchange = root.optString("exchange", exchange.uppercase()),
                marketScope = root.optString("market_scope", "NSE_EQ"),
                tradingDate = root.optString("trading_date"),
                totalRows = summary.optInt("total_rows"),
                equitySeriesRows = summary.optInt("equity_series_rows"),
                pricedSymbols = summary.optInt("priced_symbols"),
                advances = summary.optInt("advances"),
                declines = summary.optInt("declines"),
                unchanged = summary.optInt("unchanged"),
                topGainers = parseEodStockMoves(summary.optJSONArray("top_gainers")),
                topLosers = parseEodStockMoves(summary.optJSONArray("top_losers")),
                mostActiveByVolume = parseEodStockMoves(summary.optJSONArray("most_active_by_volume"))
            )
        }
    }

    /** Keyless provider fallback when the persistent EOD store is unavailable. */
    fun fetchLatestEodMarketSnapshotDirect(
        session: QuantSession,
        exchange: String = "nse",
        limit: Int = 20
    ): EodMarketSnapshot {
        require(exchange in setOf("nse", "bse")) { "Unsupported exchange." }
        require(limit in 1..50) { "Snapshot limit must be between 1 and 50." }
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market-data/eod/latest/$exchange?max_lookback_days=14&limit=$limit")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            val root = JSONObject(text)
            val summary = root.getJSONObject("summary")
            return EodMarketSnapshot(
                provider = root.optString("provider", "tejhq_eod"),
                dataMode = root.optString("data_mode", "END_OF_DAY"),
                exchange = root.optString("exchange", exchange.uppercase()),
                marketScope = root.optString("market_scope", if (exchange == "nse") "NSE_EQ" else "BSE_EQUITY"),
                tradingDate = root.optString("trading_date"),
                totalRows = summary.optInt("total_rows"),
                equitySeriesRows = summary.optInt("equity_series_rows"),
                pricedSymbols = summary.optInt("priced_symbols"),
                advances = summary.optInt("advances"),
                declines = summary.optInt("declines"),
                unchanged = summary.optInt("unchanged"),
                topGainers = parseEodStockMoves(summary.optJSONArray("top_gainers")),
                topLosers = parseEodStockMoves(summary.optJSONArray("top_losers")),
                mostActiveByVolume = parseEodStockMoves(summary.optJSONArray("most_active_by_volume")),
                dataOrigin = "TEJHQ_API_DIRECT"
            )
        }
    }

    private fun parseEodStockMoves(array: org.json.JSONArray?): List<EodStockMove> {
        if (array == null) return emptyList()
        return buildList {
            for (index in 0 until array.length()) {
                val item = array.optJSONObject(index) ?: continue
                add(
                    EodStockMove(
                        symbol = item.optString("symbol"),
                        name = item.optString("name"),
                        series = if (item.isNull("series")) null else item.optString("series"),
                        close = item.optFiniteDouble("close"),
                        previousClose = item.optFiniteDouble("previous_close"),
                        change = item.optFiniteDouble("change"),
                        changePercent = item.optFiniteDouble("change_pct"),
                        volume = item.optLong("volume"),
                        turnover = item.optFiniteDouble("turnover")
                    )
                )
            }
        }
    }

    private fun JSONObject.optFiniteDouble(name: String): Double? {
        if (isNull(name)) return null
        return optDouble(name, Double.NaN).takeIf { it.isFinite() }
    }


    fun fetchIndexInstruments(session: QuantSession): List<MarketIndexInstrument> {
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market/index-instruments")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) {
                throw IllegalStateException("Unable to load NSE index master (HTTP ${response.code}).")
            }
            val records = JSONObject(text).optJSONArray("instruments")
                ?: throw IllegalStateException("Backend returned no NSE index master.")
            return buildList {
                for (index in 0 until records.length()) {
                    val item = records.optJSONObject(index) ?: continue
                    val key = item.optString("instrument_key")
                    val name = item.optString("name")
                    if (key.startsWith("NSE_INDEX|") && name.isNotBlank()) {
                        add(MarketIndexInstrument(key, name, item.optString("trading_symbol")))
                    }
                }
            }
        }
    }

    fun fetchEquityInstruments(session: QuantSession): List<MarketEquityInstrument> {
        val request = Request.Builder()
            .url("${session.baseUrl}/api/v1/app/market/equity-instruments")
            .header("Authorization", "Bearer ${session.accessToken}")
            .get()
            .build()
        masterHttp.newCall(request).execute().use { response ->
            val text = response.body?.string().orEmpty()
            if (!response.isSuccessful) throw IllegalStateException(apiError(text, response.code))
            require(text.toByteArray(Charsets.UTF_8).size <= 2 * 1024 * 1024) {
                "NSE equity instrument master exceeds the 2 MB mobile safety limit."
            }
            val records = JSONObject(text).optJSONArray("instruments")
                ?: throw IllegalStateException("Backend returned no NSE equity master.")
            return buildList {
                for (index in 0 until records.length()) {
                    val item = records.optJSONObject(index) ?: continue
                    val key = item.optString("instrument_key")
                    val symbol = item.optString("trading_symbol")
                    val name = item.optString("name")
                    val isin = item.optString("isin")
                    if (key.startsWith("NSE_EQ|IN") && symbol.isNotBlank() && name.isNotBlank()
                        && isin.isNotBlank() && key == "NSE_EQ|$isin") {
                        add(MarketEquityInstrument(key, name, symbol, isin))
                    }
                }
            }.sortedBy { it.tradingSymbol }
        }
    }
}
