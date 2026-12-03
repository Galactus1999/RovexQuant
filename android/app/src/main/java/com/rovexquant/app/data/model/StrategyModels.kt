package com.rovexquant.app.data.model

data class StrategyCatalogueEntry(
    val strategyId: String,
    val name: String,
    val family: String,
    val horizon: String,
    val formula: String,
    val useCase: String,
    val benefit: String,
    val requiredFields: List<String>,
    val executionStatus: String,
    val validationStatus: String,
    val version: String,
    val description: String
)

data class StrategyScanRequest(
    val exchange: String = "NSE",
    val strategyIds: List<String>,
    val allowUnadjusted: Boolean = false,
    val includeContext: Boolean = false,
    val includeTradeToTrade: Boolean = false,
    val minimumPrice: Double = 0.0,
    val minimumAverageTurnover: Double = 0.0,
    val maxResults: Int = 500
)

data class StrategyScanMatch(
    val isin: String,
    val symbol: String,
    val strategyId: String,
    val signal: String,
    val direction: String,
    val signalKind: String,
    val asOf: String,
    val close: Double,
    val volume: Long,
    val rawVolume: Long = volume,
    val volumeBasis: String = "RAW_AS_TRADED",
    val averageTurnover20: Double?,
    val priceBasis: String,
    val provider: String?,
    val qualityStatus: String?,
    val barsUsed: Int
)

data class StrategyScanResponse(
    val exchange: String,
    val asOf: String,
    val universeTotalMembers: Int,
    val universeMembersWithAsOfBars: Int,
    val universeCoverageFraction: Double,
    val historyRowsReceived: Int,
    val universeMembers: Int,
    val membersWithHistory: Int,
    val eligibleWithValidHistory: Int,
    val matchesTotal: Int,
    val matchesReturned: Int,
    val resultsTruncated: Boolean,
    val exclusions: Map<String, Int>,
    val strategyCounts: Map<String, Map<String, Int>>,
    val results: List<StrategyScanMatch>,
    val dataMode: String,
    val source: String,
    val universeMethod: String,
    val executionMode: String,
    val priceBasisPolicy: String,
    val volumeBasisPolicy: String = "RAW_AS_TRADED"
)
