package com.rovexquant.app.data.remote

import com.rovexquant.app.data.model.MarketDepthLevel
import com.rovexquant.app.data.model.MarketOhlc
import com.rovexquant.app.data.model.MarketTick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketStreamStatusTest {
    private fun tick(quality: String, key: String = "NSE_INDEX|Nifty 50", price: Double = 25_000.0) = MarketTick(
        instrumentKey = key, lastPrice = price, previousClose = 24_900.0, changePercent = 0.40,
        exchangeTimestamp = "2026-11-23T10:30:00Z", receivedAt = "2026-11-23T17:59:42Z", quality = quality
    )

    @Test fun staleSnapshotNeverClaimsLiveData() {
        assertEquals("Connected · stale market snapshot", marketStreamStatusForQuotes(listOf(tick("STALE"))))
    }

    @Test fun validQuoteCanMarkStreamLive() {
        assertEquals("Live · Upstox V3", marketStreamStatusForQuotes(listOf(tick("VALID"))))
    }

    @Test fun emptySnapshotRemainsWaitingForQuotes() {
        assertEquals("Connected · waiting for verified quotes", marketStreamStatusForQuotes(emptyList()))
    }

    @Test fun latestTickWinsWhenDashboardBatchIsCoalesced() {
        val merged = linkedMapOf<String, MarketTick>()
        mergeLatestMarketTicks(merged, listOf(tick("VALID"), tick("VALID", "NSE_EQ|RELIANCE", 1_250.0)))
        mergeLatestMarketTicks(merged, listOf(tick("VALID", price = 25_010.0)))
        assertEquals(2, merged.size)
        assertEquals(25_010.0, merged["NSE_INDEX|Nifty 50"]?.lastPrice ?: 0.0, 0.0)
        assertEquals(1_250.0, merged["NSE_EQ|RELIANCE"]?.lastPrice ?: 0.0, 0.0)
    }

    @Test fun coalescingRetainsEveryInstrumentButOnlyItsLatestSnapshot() {
        val merged = linkedMapOf<String, MarketTick>()
        mergeLatestMarketTicks(merged, listOf(tick("VALID"), tick("VALID", "NSE_EQ|RELIANCE", 1_250.0), tick("VALID", price = 25_005.0)))
        assertEquals(setOf("NSE_INDEX|Nifty 50", "NSE_EQ|RELIANCE"), merged.keys)
        assertTrue(merged.values.all { it.quality == "VALID" })
    }

    @Test fun sparseLtpcUpdateRetainsLastFullFeedSnapshotAndItsTimestamp() {
        val full = tick("VALID").copy(
            feedMode = "fullFeed",
            fullFeedReceivedAt = "2026-11-23T10:30:00Z",
            averageTradedPrice = 24_990.0,
            volumeTradedToday = 1_250_000L,
            openInterest = 50_000.0,
            aggregatedOhlc = listOf(MarketOhlc("A5", 100.0, 105.0, 99.0, 104.0, 275L, "2026-11-23T09:15:00Z"))
        )
        val sparse = tick("VALID", price = 25_010.0).copy(feedMode = "ltpc")
        val merged = mergeMarketTick(full, sparse)
        assertEquals(25_010.0, merged.lastPrice, 0.0)
        assertEquals(24_990.0, merged.averageTradedPrice ?: 0.0, 0.0)
        assertEquals(1_250_000L, merged.volumeTradedToday)
        assertEquals(50_000.0, merged.openInterest ?: 0.0, 0.0)
        assertEquals("2026-11-23T10:30:00Z", merged.fullFeedReceivedAt)
        assertEquals("A5", merged.aggregatedOhlc.single().interval)
    }

    @Test fun newFullFeedObservationRefreshesFullFeedTimestampAndValues() {
        val previous = tick("VALID").copy(feedMode = "fullFeed", fullFeedReceivedAt = "2026-11-23T10:30:00Z", averageTradedPrice = 24_990.0)
        val incoming = tick("VALID", price = 25_020.0).copy(feedMode = "fullFeed", averageTradedPrice = 25_000.0, receivedAt = "2026-11-23T10:31:00Z")
        val merged = mergeMarketTick(previous, incoming)
        assertEquals(25_000.0, merged.averageTradedPrice ?: 0.0, 0.0)
        assertEquals("2026-11-23T10:31:00Z", merged.fullFeedReceivedAt)
    }

    @Test fun authoritativeFullFeedSnapshotCanClearPreviouslyObservedDepth() {
        val previous = tick("VALID").copy(feedMode = "fullFeed", marketDepth = listOf(MarketDepthLevel(100.0, 10L, 101.0, 12L)))
        val incoming = tick("VALID", price = 25_010.0).copy(
            feedMode = "fullFeed",
            marketDepthPresent = true
        )
        assertTrue(mergeMarketTick(previous, incoming).marketDepth.isEmpty())
    }
    @Test fun liveI1SnapshotsAggregateIntoFiveMinuteBarsWithoutDoubleCountingVolume() {
        val aggregator = LiveCandleAggregator()
        fun tick(timestamp: String, open: Double, high: Double, low: Double, close: Double, volume: Long) =
            MarketTick(
                instrumentKey = "NSE_EQ|RELIANCE",
                lastPrice = close,
                previousClose = 100.0,
                changePercent = 0.0,
                exchangeTimestamp = timestamp,
                receivedAt = timestamp,
                quality = "VALID",
                feedMode = "fullFeed",
                ohlc = listOf(MarketOhlc("I1", open, high, low, close, volume, timestamp))
            )

        aggregator.update(tick("2026-11-23T09:15:00Z", 100.0, 102.0, 99.0, 101.0, 100L))
        aggregator.update(tick("2026-11-23T09:16:00Z", 101.0, 104.0, 100.0, 103.0, 150L))
        val updateSameMinute = tick("2026-11-23T09:16:00Z", 101.0, 105.0, 100.0, 104.0, 175L)
        val bars = aggregator.update(updateSameMinute)

        val fiveMinute = bars.first { it.interval == "A5" }
        assertEquals(100.0, fiveMinute.open, 0.0)
        assertEquals(105.0, fiveMinute.high, 0.0)
        assertEquals(99.0, fiveMinute.low, 0.0)
        assertEquals(104.0, fiveMinute.close, 0.0)
        assertEquals(275L, fiveMinute.volume)
    }

    @Test fun liveCandleAggregatorDoesNotInventBarsWithoutOfficialOneMinuteSource() {
        val aggregator = LiveCandleAggregator()
        val tick = MarketTick(
            instrumentKey = "NSE_EQ|RELIANCE",
            lastPrice = 100.0,
            previousClose = 99.0,
            changePercent = 1.0,
            exchangeTimestamp = "2026-11-23T09:15:00Z",
            receivedAt = "2026-11-23T09:15:00Z",
            quality = "VALID",
            feedMode = "ltpc"
        )
        assertTrue(aggregator.update(tick).isEmpty())
    }

    @Test fun hourlyAggregationIsAnchoredToNseSessionOpenAt0915() {
        val aggregator = LiveCandleAggregator()
        fun tick(timestamp: String, close: Double) = MarketTick(
            instrumentKey = "NSE_EQ|RELIANCE",
            lastPrice = close,
            previousClose = 100.0,
            changePercent = 0.0,
            exchangeTimestamp = timestamp,
            receivedAt = timestamp,
            quality = "VALID",
            feedMode = "fullFeed",
            ohlc = listOf(MarketOhlc("I1", close, close, close, close, 10L, timestamp))
        )
        aggregator.update(tick("2026-11-23T03:45:00Z", 100.0))
        val bars = aggregator.update(tick("2026-11-23T04:15:00Z", 110.0))
        val hourly = bars.first { it.interval == "A60" }
        assertEquals("2026-11-23T03:45:00Z", hourly.timestamp)
        assertEquals(100.0, hourly.open, 0.0)
        assertEquals(110.0, hourly.close, 0.0)
        assertEquals(20L, hourly.volume)
    }

    @Test fun sparseFullFeedWithoutDepthFieldRetainsPreviousOrderBook() {
        val previous = tick("VALID").copy(
            feedMode = "fullFeed",
            marketDepth = listOf(MarketDepthLevel(100.0, 10L, 101.0, 12L)),
            marketDepthPresent = true
        )
        val sparse = tick("VALID", price = 25_010.0).copy(feedMode = "fullFeed")
        val merged = mergeMarketTick(previous, sparse)
        assertEquals(1, merged.marketDepth.size)
        assertEquals(100.0, merged.marketDepth.single().bidPrice ?: 0.0, 0.0)
    }

    @Test fun sparseFullFeedWithoutOhlcFieldRetainsPreviousCandleSnapshot() {
        val previous = tick("VALID").copy(
            feedMode = "fullFeed",
            ohlc = listOf(MarketOhlc("I1", 100.0, 102.0, 99.0, 101.0, 10L, "2026-11-23T09:15:00Z")),
            ohlcPresent = true
        )
        val sparse = tick("VALID", price = 25_010.0).copy(feedMode = "fullFeed")
        val merged = mergeMarketTick(previous, sparse)
        assertEquals("I1", merged.ohlc.single().interval)
    }

}
