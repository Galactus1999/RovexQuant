"""Deterministic, point-in-time daily strategy evaluation across a supplied universe."""
from __future__ import annotations

from collections import Counter, defaultdict
from datetime import date
from math import isfinite
from typing import Any

from rovexquant.strategies.registry import default_registry

_REGISTRY = default_registry()

DAILY_SCANNER_STRATEGIES = frozenset({
    "trend.sma_crossover",
    "trend.ema_alignment",
    "momentum.rsi_regime",
    "breakout.donchian",
    "breakout.volume_confirmed",
    "mean_reversion.bollinger_reentry",
})

_BLOCKING_QUALITY = {
    "STALE", "INCOMPLETE", "GAP_DETECTED", "PROVIDER_DISCONNECTED",
    "ADJUSTMENT_PENDING", "INVALID", "REJECTED",
}


def _validate_bars(bars: list[dict[str, Any]]) -> str | None:
    previous_date: str | None = None
    basis: set[str] = set()
    for bar in bars:
        day = str(bar.get("date") or "")
        if not day or (previous_date is not None and day <= previous_date):
            return "NON_CHRONOLOGICAL_OR_DUPLICATE_BARS"
        previous_date = day
        try:
            values = [float(bar[key]) for key in ("open", "high", "low", "close")]
            volume = int(bar["volume"])
        except (KeyError, TypeError, ValueError, OverflowError):
            return "MISSING_OR_INVALID_OHLCV"
        if not all(isfinite(value) and value > 0 for value in values):
            return "INVALID_OHLC"
        opening, high, low, close = values
        if low > min(opening, close) or high < max(opening, close) or low > high or volume < 0:
            return "INVALID_OHLCV_RANGE"
        quality = str(bar.get("quality_status") or "").upper()
        if quality in _BLOCKING_QUALITY:
            return "BLOCKING_DATA_QUALITY_" + quality
        basis.add(str(bar.get("price_basis") or "UNKNOWN"))
    if len(basis) > 1:
        return "MIXED_PRICE_BASIS"
    return None


def _evaluate(strategy_id: str, bars: list[dict[str, Any]]) -> str:
    strategy = _REGISTRY.get(strategy_id)
    highs = [float(bar["high"]) for bar in bars]
    lows = [float(bar["low"]) for bar in bars]
    closes = [float(bar["close"]) for bar in bars]
    volumes = [float(bar["volume"]) for bar in bars]
    if strategy_id == "trend.sma_crossover":
        return strategy.evaluate(closes)
    if strategy_id == "trend.ema_alignment":
        return strategy.evaluate(closes)
    if strategy_id == "momentum.rsi_regime":
        return strategy.evaluate(closes)
    if strategy_id == "breakout.donchian":
        return strategy.evaluate(highs, lows, closes)[-1]
    if strategy_id == "breakout.volume_confirmed":
        return strategy.evaluate(highs, lows, closes, volumes)[-1]
    if strategy_id == "mean_reversion.bollinger_reentry":
        return strategy.evaluate(closes)[-1]
    raise ValueError("Strategy is not supported by the daily scanner")


def _direction(signal: str) -> tuple[str, str]:
    if signal == "BULLISH_TREND":
        return "BULLISH", "TREND_STATE"
    if signal == "BEARISH_TREND":
        return "BEARISH", "TREND_STATE"
    if signal.startswith("BULLISH"):
        return "BULLISH", "TRIGGER"
    if signal.startswith("BEARISH"):
        return "BEARISH", "TRIGGER"
    if signal == "OVERSOLD_CONTEXT":
        return "BULLISH", "CONTEXT_ONLY"
    if signal == "OVERBOUGHT_CONTEXT":
        return "BEARISH", "CONTEXT_ONLY"
    return "NONE", "NO_SIGNAL"


def scan_daily_universe(
    members: list[dict[str, Any]],
    history_rows: list[dict[str, Any]],
    *,
    strategy_ids: list[str],
    as_of: date,
    allow_unadjusted: bool = False,
    include_context: bool = False,
    include_trade_to_trade: bool = False,
    minimum_price: float = 0.0,
    minimum_average_turnover: float = 0.0,
    max_results: int = 500,
) -> dict[str, Any]:
    """Evaluate supported daily strategies without future bars or silent data substitution."""
    if not strategy_ids or len(strategy_ids) > len(DAILY_SCANNER_STRATEGIES):
        raise ValueError("Select between one and six daily scanner strategies")
    if len(strategy_ids) != len(set(strategy_ids)):
        raise ValueError("Duplicate strategy identifiers are not allowed")
    unsupported = sorted(set(strategy_ids) - DAILY_SCANNER_STRATEGIES)
    if unsupported:
        raise ValueError("Daily EOD scanner does not support: " + ", ".join(unsupported))
    if minimum_price < 0 or minimum_average_turnover < 0 or not 1 <= max_results <= 2000:
        raise ValueError("Invalid scanner filter or result limit")

    grouped: dict[str, list[dict[str, Any]]] = defaultdict(list)
    for row in history_rows:
        grouped[str(row.get("isin") or "")].append(row)
    for bars in grouped.values():
        bars.sort(key=lambda item: str(item.get("date") or ""))

    counters: Counter[str] = Counter()
    strategy_counts: dict[str, Counter[str]] = {
        strategy_id: Counter() for strategy_id in strategy_ids
    }
    matches: list[dict[str, Any]] = []

    for member in members:
        isin = str(member.get("isin") or "")
        symbol = str(member.get("symbol") or "")
        if not isin or not symbol:
            counters["invalid_universe_identity"] += 1
            continue
        bars = grouped.get(isin, [])
        if not bars:
            counters["missing_history"] += 1
            continue
        series = str(bars[-1].get("series") or member.get("series") or "")
        eligible_series = {"EQ", "A", "B"}
        if include_trade_to_trade:
            eligible_series.update({"BE", "T"})
        if series not in eligible_series:
            counters["ineligible_series"] += 1
            continue
        if bars[-1]["date"] > as_of.isoformat():
            counters["future_history"] += 1
            continue
        if (as_of - date.fromisoformat(bars[-1]["date"])).days > 7:
            counters["stale_history"] += 1
            continue
        validation_error = _validate_bars(bars)
        if validation_error:
            counters[validation_error] += 1
            continue
        basis = str(bars[-1].get("price_basis") or "UNKNOWN")
        if basis == "RAW_CLOSE" and not allow_unadjusted:
            counters["unadjusted_history_excluded"] += 1
            continue
        if basis not in {"RAW_CLOSE", "CORPORATE_ACTION_ADJUSTED"}:
            counters["unknown_price_basis"] += 1
            continue
        close = float(bars[-1]["close"])
        if close < minimum_price:
            counters["minimum_price_filter"] += 1
            continue
        turnover_values = [
            float(bar["turnover"]) for bar in bars[-20:]
            if bar.get("turnover") is not None and isfinite(float(bar["turnover"]))
        ]
        average_turnover = (
            sum(turnover_values) / len(turnover_values) if len(turnover_values) == 20 else None
        )
        if minimum_average_turnover > 0 and (
            average_turnover is None or average_turnover < minimum_average_turnover
        ):
            counters["minimum_turnover_filter"] += 1
            continue

        counters["eligible_with_valid_history"] += 1
        for strategy_id in strategy_ids:
            try:
                signal = _evaluate(strategy_id, bars)
            except (ValueError, IndexError, ZeroDivisionError):
                strategy_counts[strategy_id]["evaluation_error"] += 1
                continue
            strategy_counts[strategy_id][signal] += 1
            direction, signal_kind = _direction(signal)
            if signal == "INSUFFICIENT_HISTORY":
                continue
            if signal_kind == "NO_SIGNAL":
                continue
            if signal_kind == "CONTEXT_ONLY" and not include_context:
                continue
            matches.append({
                "isin": isin,
                "symbol": symbol,
                "strategy_id": strategy_id,
                "signal": signal,
                "direction": direction,
                "signal_kind": signal_kind,
                "as_of": bars[-1]["date"],
                "close": close,
                "volume": int(bars[-1]["volume"]),
                "average_turnover_20": average_turnover,
                "price_basis": basis,
                "provider": bars[-1].get("provider"),
                "quality_status": bars[-1].get("quality_status"),
                "bars_used": len(bars),
            })

    matches.sort(key=lambda item: (item["symbol"], item["strategy_id"]))
    total_matches = len(matches)
    return {
        "strategy_ids": strategy_ids,
        "universe_members": len(members),
        "members_with_history": len(grouped),
        "eligible_with_valid_history": counters["eligible_with_valid_history"],
        "matches_total": total_matches,
        "matches_returned": min(total_matches, max_results),
        "results_truncated": total_matches > max_results,
        "exclusions": dict(sorted(counters.items())),
        "strategy_counts": {
            key: dict(sorted(value.items())) for key, value in strategy_counts.items()
        },
        "results": matches[:max_results],
        "data_mode": "END_OF_DAY",
        "universe_method": "POINT_IN_TIME_ISIN_IDENTITY",
        "execution_mode": "COMPLETED_BAR_ONLY",
        "price_basis_policy": "ADJUSTED_ONLY" if not allow_unadjusted else "ADJUSTED_OR_RAW_FLAGGED",
    }
