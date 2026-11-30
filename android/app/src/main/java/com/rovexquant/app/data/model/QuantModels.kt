package com.rovexquant.app.data.model

data class QuantSession(val baseUrl: String, val accessToken: String)
data class MarketIndexInstrument(val instrumentKey: String, val name: String, val tradingSymbol: String)
data class MarketEquityInstrument(val instrumentKey: String, val name: String, val tradingSymbol: String, val isin: String)
data class NseMcpTool(
    val name: String,
    val description: String,
    val inputSchema: org.json.JSONObject,
    val readOnly: Boolean,
    val requiresConfirmation: Boolean = false,
    val destructive: Boolean = false
)
data class NseMcpCatalog(val server: String, val tools: List<NseMcpTool>, val failure: String? = null)
data class NseMcpResult(val provider: String, val dataMode: String, val expectedDelay: String?, val sourceTimestamp: String?, val resultJson: String)

data class MarketDepthLevel(
    val bidPrice: Double?,
    val bidQuantity: Long?,
    val askPrice: Double?,
    val askQuantity: Long?
)

data class MarketOhlc(
    val interval: String,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Long?,
    val timestamp: String?
)

data class OptionGreeks(
    val delta: Double?,
    val theta: Double?,
    val gamma: Double?,
    val vega: Double?,
    val rho: Double?
)

data class MarketTick(
    val instrumentKey: String,
    val lastPrice: Double,
    val previousClose: Double?,
    val changePercent: Double?,
    val exchangeTimestamp: String?,
    val receivedAt: String,
    val quality: String,
    val lastTradeQuantity: Long? = null,
    val feedMode: String? = null,
    val fullFeedReceivedAt: String? = null,
    val averageTradedPrice: Double? = null,
    val volumeTradedToday: Long? = null,
    val openInterest: Double? = null,
    val impliedVolatility: Double? = null,
    val totalBuyQuantity: Long? = null,
    val totalSellQuantity: Long? = null,
    val indicativeEquilibriumPrice: Double? = null,
    val referencePrice: Double? = null,
    val indicativeEquilibriumQuantity: Long? = null,
    val totalImbalanceQuantity: Long? = null,
    val marketImbalanceQuantity: Long? = null,
    val casEligible: Boolean? = null,
    val marketDepth: List<MarketDepthLevel> = emptyList(),
    val marketDepthPresent: Boolean = false,
    val ohlc: List<MarketOhlc> = emptyList(),
    val ohlcPresent: Boolean = false,
    val aggregatedOhlc: List<MarketOhlc> = emptyList(),
    val optionGreeks: OptionGreeks? = null
)


data class EodMarketSnapshot(
    val provider: String,
    val dataMode: String,
    val exchange: String,
    val marketScope: String,
    val tradingDate: String,
    val totalRows: Int,
    val equitySeriesRows: Int,
    val pricedSymbols: Int,
    val advances: Int,
    val declines: Int,
    val unchanged: Int,
    val topGainers: List<EodStockMove>,
    val topLosers: List<EodStockMove>,
    val mostActiveByVolume: List<EodStockMove>,
    val dataOrigin: String = "POSTGRESQL"
)

data class EodStockMove(
    val symbol: String,
    val name: String,
    val series: String?,
    val close: Double?,
    val previousClose: Double?,
    val change: Double?,
    val changePercent: Double?,
    val volume: Long,
    val turnover: Double?
)


/** Latest ingestion attempt and most recent successful persisted EOD batch. */
data class MarketIngestionStatus(
    val exchange: String,
    val status: String,
    val provider: String? = null,
    val tradingDate: String? = null,
    val rowsReceived: Int = 0,
    val rowsSkipped: Int = 0,
    val rowsUpserted: Int = 0,
    val startedAt: String? = null,
    val completedAt: String? = null,
    val errorCode: String? = null,
    val errorMessage: String? = null,
    val lastSuccessfulTradingDate: String? = null,
    val lastSuccessfulProvider: String? = null,
    val lastSuccessfulRows: Int = 0,
    val lastSuccessfulAt: String? = null
)

/** Provider-backed quote metadata. Missing fundamentals remain null, never imputed. */
data class InstrumentQuoteSnapshot(
    val symbol: String,
    val provider: String,
    val lastPrice: Double?,
    val previousClose: Double?,
    val changePercent: Double?,
    val volume: Long?,
    val yearHigh: Double?,
    val yearLow: Double?,
    val exchangeTimestamp: String?,
    val receivedAt: String,
    val quality: String
)
