"""Upstox Market Data Feed V3 WebSocket bridge with server-side Protobuf decoding."""
from __future__ import annotations

import asyncio
from datetime import datetime, timezone
import json
import math
import os
import re
import uuid
from typing import Any

import httpx
import websockets

from rovexquant.market_data import upstox_market_data_pb2


_INSTRUMENT_KEY = re.compile(r"^(?:NSE_INDEX\|[A-Za-z0-9 _&()./-]{1,80}|NSE_EQ\|IN[A-Z0-9]{10})$")


class StreamError(Exception):
    def __init__(self, message: str, *, retryable: bool = False):
        super().__init__(message)
        self.retryable = retryable


def _positive(value: Any) -> float | None:
    try:
        number = float(value)
    except (TypeError, ValueError, OverflowError):
        return None
    return number if number > 0 and number == number and abs(number) != float("inf") else None


def _nonnegative_int(value: Any) -> int | None:
    try:
        number = int(value)
    except (TypeError, ValueError, OverflowError):
        return None
    return number if number >= 0 else None


def _timestamp_ms(value: int) -> str | None:
    if value <= 0:
        return None
    try:
        return datetime.fromtimestamp(value / 1000, tz=timezone.utc).isoformat()
    except (OverflowError, OSError, ValueError):
        return None


def _decode_ohlc(market_ohlc: Any) -> list[dict[str, object]]:
    candles: list[dict[str, object]] = []
    for candle in market_ohlc.ohlc:
        opening, high, low, close = (
            _positive(candle.open), _positive(candle.high),
            _positive(candle.low), _positive(candle.close),
        )
        if None in (opening, high, low, close):
            continue
        if high < max(opening, close) or low > min(opening, close) or high < low:
            continue
        candles.append({
            "interval": candle.interval,
            "open": opening,
            "high": high,
            "low": low,
            "close": close,
            "volume": _nonnegative_int(candle.vol),
            "timestamp": _timestamp_ms(candle.ts),
        })
    return candles


def _decode_depth_quotes(quotes: Any) -> list[dict[str, object]]:
    levels: list[dict[str, object]] = []
    for quote in quotes:
        bid_price, ask_price = _positive(quote.bidP), _positive(quote.askP)
        bid_quantity, ask_quantity = _nonnegative_int(quote.bidQ), _nonnegative_int(quote.askQ)
        if bid_price is None and ask_price is None and not (bid_quantity or ask_quantity):
            continue
        levels.append({
            "bid_price": bid_price,
            "bid_quantity": bid_quantity,
            "ask_price": ask_price,
            "ask_quantity": ask_quantity,
        })
    return levels


def _decode_depth(market_level: Any) -> list[dict[str, object]]:
    return _decode_depth_quotes(market_level.bidAskQuote)


def _decode_greeks(greeks: Any, present: bool) -> dict[str, float] | None:
    if not present:
        return None
    # A zero Greek is a valid model output, not an absent value.
    values = {
        name: float(getattr(greeks, name))
        for name in ("delta", "theta", "gamma", "vega", "rho")
        if math.isfinite(float(getattr(greeks, name)))
    }
    return values or None


def decode_feed_message(payload: bytes) -> dict[str, object]:
    """Decode sparse LTPC, Full Feed, option-Greeks and market-status messages.

    Missing fields stay absent/None; consumers must merge sparse updates with the
    last known snapshot rather than treating omitted fields as zero.
    """
    response = upstox_market_data_pb2.FeedResponse()
    response.ParseFromString(payload)
    received_at = datetime.now(timezone.utc)
    quotes: list[dict[str, object]] = []

    for instrument_key, feed in response.feeds.items():
        kind = feed.WhichOneof("FeedUnion")
        ltpc = None
        full_market = None
        full_index = None
        first_level = None
        if kind == "ltpc":
            ltpc = feed.ltpc
        elif kind == "fullFeed":
            full_kind = feed.fullFeed.WhichOneof("FullFeedUnion")
            if full_kind == "indexFF":
                full_index = feed.fullFeed.indexFF
                ltpc = full_index.ltpc
            elif full_kind == "marketFF":
                full_market = feed.fullFeed.marketFF
                ltpc = full_market.ltpc
        elif kind == "firstLevelWithGreeks":
            first_level = feed.firstLevelWithGreeks
            ltpc = first_level.ltpc

        if ltpc is None:
            continue
        last_price = _positive(ltpc.ltp)
        if last_price is None:
            continue

        exchange_time = _timestamp_ms(ltpc.ltt)
        quality = "TIMESTAMP_UNAVAILABLE" if exchange_time is None else "VALID"
        if exchange_time is not None:
            parsed_time = datetime.fromisoformat(exchange_time)
            age = (received_at - parsed_time).total_seconds()
            if age < -5:
                quality = "FUTURE_TIMESTAMP"
            elif age > 30:
                quality = "STALE"

        previous = _positive(ltpc.cp)
        change = last_price - previous if previous is not None else None
        quote: dict[str, object] = {
            "instrument_key": instrument_key,
            "last_price": last_price,
            "previous_close": previous,
            "net_change": change,
            "change_percent": (change / previous * 100) if change is not None and previous else None,
            "last_trade_quantity": _nonnegative_int(ltpc.ltq),
            "exchange_timestamp": exchange_time,
            "received_at": received_at.isoformat(),
            "quality": quality,
            "feed_mode": kind,
        }

        if ltpc.HasField("iep") and _positive(ltpc.iep.value) is not None:
            quote["indicative_equilibrium_price"] = float(ltpc.iep.value)

        if full_market is not None:
            quote.update({
                "average_traded_price": _positive(full_market.atp),
                "volume_traded_today": _nonnegative_int(full_market.vtt),
                "open_interest": _positive(full_market.oi),
                "implied_volatility": _positive(full_market.iv),
                "total_buy_quantity": _nonnegative_int(full_market.tbq),
                "total_sell_quantity": _nonnegative_int(full_market.tsq),
                "indicative_equilibrium_price": _positive(full_market.iep) or quote.get("indicative_equilibrium_price"),
                "reference_price": _positive(full_market.rp),
                "indicative_equilibrium_quantity": _nonnegative_int(full_market.ieq),
                "total_imbalance_quantity": int(full_market.iiqTotal),
                "market_imbalance_quantity": int(full_market.iiqM),
                "cas_eligible": bool(full_market.casEligible),
                "option_greeks": _decode_greeks(full_market.optionGreeks, full_market.HasField("optionGreeks")),
            })
            # Protobuf message presence distinguishes an unchanged sparse field
            # from an explicitly present empty order book/candle collection.
            if full_market.HasField("marketLevel"):
                quote["market_depth"] = _decode_depth(full_market.marketLevel)
            if full_market.HasField("marketOHLC"):
                quote["ohlc"] = _decode_ohlc(full_market.marketOHLC)
        elif full_index is not None:
            if full_index.HasField("marketOHLC"):
                quote["ohlc"] = _decode_ohlc(full_index.marketOHLC)
        elif first_level is not None:
            quote.update({
                "volume_traded_today": _nonnegative_int(first_level.vtt),
                "open_interest": _positive(first_level.oi),
                "implied_volatility": _positive(first_level.iv),
                "option_greeks": _decode_greeks(first_level.optionGreeks, first_level.HasField("optionGreeks")),
            })
            if first_level.HasField("firstDepth"):
                quote["market_depth"] = _decode_depth_quotes([first_level.firstDepth])
        quotes.append(quote)

    result: dict[str, object] = {
        "type": "market_info" if response.type == upstox_market_data_pb2.market_info else (
            "initial_feed" if response.type == upstox_market_data_pb2.initial_feed else "live_feed"
        ),
        "current_timestamp": response.currentTs,
        "current_timestamp_iso": _timestamp_ms(response.currentTs),
        "quotes": quotes,
    }
    if response.type == upstox_market_data_pb2.market_info:
        result["market_info"] = {
            "segment_status": {
                key: upstox_market_data_pb2.MarketStatus.Name(value)
                for key, value in response.marketInfo.segmentStatus.items()
            },
            "cas_market_status": {
                key: {"status": value.status, "updated_at": _timestamp_ms(value.updatedTime)}
                for key, value in response.marketInfo.casMarketStatus.items()
            },
            "pre_open_session_status": {
                key: {"status": value.status, "updated_at": _timestamp_ms(value.updatedTime)}
                for key, value in response.marketInfo.preOpenSessionStatus.items()
            },
        }
    return result



async def stream_upstox_market_data(client_websocket, instrument_keys: list[str], mode: str = "full") -> None:
    from rovexquant.market_data.upstox_credentials import get_upstox_analytics_token
    token = get_upstox_analytics_token() or os.getenv("UPSTOX_ANALYTICS_TOKEN", "").strip()
    if not token:
        raise StreamError("Upstox Analytics Token is not configured")
    if mode not in {"ltpc", "full"}:
        raise StreamError("Unsupported stream mode")
    maximum_keys = 5000 if mode == "ltpc" else 2000
    if not instrument_keys or len(instrument_keys) > maximum_keys:
        raise StreamError(f"Subscribe to between 1 and {maximum_keys} NSE instruments in {mode} mode")
    if len(set(instrument_keys)) != len(instrument_keys):
        raise StreamError("Duplicate instrument keys are not allowed")
    if any(not _INSTRUMENT_KEY.fullmatch(key) for key in instrument_keys):
        raise StreamError("Only verified NSE index or equity instrument keys are allowed")

    try:
        async with httpx.AsyncClient(timeout=httpx.Timeout(12.0, connect=5.0)) as client:
            response = await client.get(
                "https://api.upstox.com/v3/feed/market-data-feed/authorize",
                headers={"Authorization": f"Bearer {token}", "Accept": "application/json"},
            )
    except httpx.TimeoutException as error:
        raise StreamError("Upstox stream authorization timed out", retryable=True) from error
    except httpx.RequestError as error:
        raise StreamError("Upstox stream authorization service is unreachable", retryable=True) from error
    if response.status_code == 429 or response.status_code >= 500:
        raise StreamError(
            f"Upstox stream authorization temporarily unavailable (HTTP {response.status_code})",
            retryable=True,
        )
    if response.status_code in (401, 403):
        raise StreamError("Upstox rejected the configured Analytics Token")
    if response.status_code != 200:
        raise StreamError(f"Upstox stream authorization failed (HTTP {response.status_code})")
    try:
        authorized_uri = response.json()["data"]["authorized_redirect_uri"]
    except (ValueError, KeyError, TypeError) as error:
        raise StreamError("Upstox did not return an authorized stream URI") from error
    if not isinstance(authorized_uri, str) or not authorized_uri.startswith("wss://"):
        raise StreamError("Upstox returned an invalid secure stream URI")

    async with websockets.connect(
        authorized_uri, open_timeout=12, ping_interval=20, ping_timeout=20,
        close_timeout=5, max_size=1_048_576,
    ) as upstream:
        # Upstox V3 requires the JSON control payload in a WebSocket binary frame.
        subscription = {
            "guid": uuid.uuid4().hex,
            "method": "sub",
            "data": {"mode": mode, "instrumentKeys": instrument_keys},
        }
        await upstream.send(json.dumps(subscription, separators=(",", ":")).encode("utf-8"))

        async def forward_upstream() -> None:
            async for message in upstream:
                if isinstance(message, bytes):
                    await client_websocket.send_json(decode_feed_message(message))
                else:
                    await client_websocket.send_json({"type": "upstream_text", "message": message[:2000]})

        async def watch_client() -> None:
            while True:
                incoming = await client_websocket.receive()
                if incoming.get("type") == "websocket.disconnect":
                    return
                if incoming.get("text"):
                    await client_websocket.send_json({"type": "error", "message": "Reconnect to change subscriptions"})
                    return

        tasks = [asyncio.create_task(forward_upstream()), asyncio.create_task(watch_client())]
        done, pending = await asyncio.wait(tasks, return_when=asyncio.FIRST_COMPLETED)
        for task in pending:
            task.cancel()
        await asyncio.gather(*pending, return_exceptions=True)
        for task in done:
            exception = task.exception()
            if exception:
                raise exception
