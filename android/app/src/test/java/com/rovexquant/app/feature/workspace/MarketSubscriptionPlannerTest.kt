package com.rovexquant.app.feature.workspace

import com.rovexquant.app.data.model.MarketEquityInstrument
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketSubscriptionPlannerTest {
    private fun equity(symbol: String): MarketEquityInstrument {
        val isin = when (symbol) {
            "RELIANCE" -> "INE002A01018"
            "TCS" -> "INE040A01034"
            else -> error("Add a fixture ISIN for $symbol")
        }
        return MarketEquityInstrument(
            instrumentKey = "NSE_EQ|$isin",
            name = symbol,
            tradingSymbol = symbol,
            isin = isin
        )
    }

    @Test
    fun fullFeedKeepsEveryResolvedIndexAndOnlySelectedEquities() {
        val indices = linkedMapOf(
            "NIFTY 50" to "NSE_INDEX|Nifty 50",
            "NIFTY BANK" to "NSE_INDEX|Nifty Bank",
            "NIFTY IT" to "NSE_INDEX|Nifty IT",
            "NIFTY AUTO" to "NSE_INDEX|Nifty Auto"
        )
        val selected = setOf("NSE_EQ|IN0000000001", "NSE_EQ|IN0000000002")
        val subscriptions = buildMarketSubscriptions(
            mode = "full",
            resolvedIndices = indices,
            equities = listOf(equity("RELIANCE"), equity("TCS")),
            fullFeedInstrumentKeys = selected
        )
        assertEquals(indices.values.toSet() + selected, subscriptions.toSet())
        assertEquals(6, subscriptions.size)
    }

    @Test
    fun ltpcKeepsBroadEquityUniverseAndAllResolvedIndices() {
        val indices = mapOf(
            "NIFTY 50" to "NSE_INDEX|Nifty 50",
            "NIFTY BANK" to "NSE_INDEX|Nifty Bank",
            "NIFTY IT" to "NSE_INDEX|Nifty IT"
        )
        val equities = listOf(
            equity("RELIANCE"),
            equity("TCS")
        )
        val subscriptions = buildMarketSubscriptions(
            mode = "ltpc",
            resolvedIndices = indices,
            equities = equities,
            fullFeedInstrumentKeys = emptySet()
        )
        assertTrue(subscriptions.containsAll(indices.values))
        // Three resolved indices plus two broad-universe equities.
        assertEquals(5, subscriptions.size)
    }

    @Test
    fun fullFeedEquityCapacityReservesSlotsForEveryIndexBenchmark() {
        assertEquals(1_998, maxFullFeedEquityCount(2))
        assertEquals(1_980, maxFullFeedEquityCount(20))
        assertEquals(0, maxFullFeedEquityCount(2_001))
    }
}
