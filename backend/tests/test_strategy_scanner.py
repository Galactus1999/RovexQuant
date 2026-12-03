from datetime import date

from rovexquant.strategies.scanner import scan_daily_universe


def _bars(count=70, *, basis="CORPORATE_ACTION_ADJUSTED", signal_shape="rising"):
    rows = []
    for index in range(count):
        close = 100.0 + index if signal_shape == "rising" else 100.0
        rows.append({
            "isin": "INE002A01018",
            "symbol": "RELIANCE",
            "series": "EQ",
            "date": date(2026, 1, 1).fromordinal(date(2026, 1, 1).toordinal() + index).isoformat(),
            "open": close - 0.5,
            "high": close + 1.0,
            "low": close - 1.0,
            "close": close,
            "volume": 100000 + index,
            "turnover": close * (100000 + index),
            "quality_status": "MATCHED",
            "price_basis": basis,
        })
    return rows


def test_daily_scanner_evaluates_registered_strategies_and_returns_source_basis():
    bars = _bars()
    result = scan_daily_universe(
        [{"isin": "INE002A01018", "symbol": "RELIANCE", "series": "EQ"}],
        bars,
        strategy_ids=["trend.ema_alignment", "momentum.rsi_regime"],
        as_of=date.fromisoformat(bars[-1]["date"]),
        include_context=True,
    )
    assert result["eligible_with_valid_history"] == 1
    assert result["data_mode"] == "END_OF_DAY"
    assert result["results"]
    assert all(item["price_basis"] == "CORPORATE_ACTION_ADJUSTED" for item in result["results"])


def test_daily_scanner_does_not_silently_use_raw_prices_or_mixed_basis():
    member = [{"isin": "INE002A01018", "symbol": "RELIANCE", "series": "EQ"}]
    raw = _bars(basis="RAW_CLOSE")
    result = scan_daily_universe(
        member, raw, strategy_ids=["trend.ema_alignment"],
        as_of=date.fromisoformat(raw[-1]["date"]),
    )
    assert result["results"] == []
    assert result["exclusions"]["unadjusted_history_excluded"] == 1

    mixed = _bars()
    mixed[-1]["price_basis"] = "RAW_CLOSE"
    result = scan_daily_universe(
        member, mixed, strategy_ids=["trend.ema_alignment"],
        as_of=date.fromisoformat(mixed[-1]["date"]),
        allow_unadjusted=True,
    )
    assert result["results"] == []
    assert result["exclusions"]["MIXED_PRICE_BASIS"] == 1


def test_daily_scanner_rejects_future_duplicate_and_intraday_strategies():
    member = [{"isin": "INE002A01018", "symbol": "RELIANCE", "series": "EQ"}]
    bars = _bars()
    with_future = bars + [{**bars[-1], "date": "2027-01-01"}]
    result = scan_daily_universe(
        member, with_future, strategy_ids=["trend.ema_alignment"],
        as_of=date.fromisoformat(bars[-1]["date"]),
    )
    assert result["results"] == []
    assert result["exclusions"]["future_history"] == 1

    with_duplicate = bars + [bars[-1]]
    result = scan_daily_universe(
        member, with_duplicate, strategy_ids=["trend.ema_alignment"],
        as_of=date.fromisoformat(bars[-1]["date"]),
    )
    assert result["results"] == []
    assert result["exclusions"]["NON_CHRONOLOGICAL_OR_DUPLICATE_BARS"] == 1

    try:
        scan_daily_universe(
            member, bars, strategy_ids=["intraday.session_vwap_cross"],
            as_of=date.fromisoformat(bars[-1]["date"]),
        )
    except ValueError as error:
        assert "does not support" in str(error)
    else:
        raise AssertionError("Daily EOD scanner must reject intraday strategy IDs")


def test_daily_scanner_excludes_stale_and_blocking_quality_data():
    member = [{"isin": "INE002A01018", "symbol": "RELIANCE", "series": "EQ"}]
    bars = _bars()
    result = scan_daily_universe(
        member, bars, strategy_ids=["trend.ema_alignment"],
        as_of=date(2027, 1, 1),
    )
    assert result["results"] == []
    assert result["exclusions"]["stale_history"] == 1

    bars = _bars()
    bars[-1]["quality_status"] = "ADJUSTMENT_PENDING"
    result = scan_daily_universe(
        member, bars, strategy_ids=["trend.ema_alignment"],
        as_of=date.fromisoformat(bars[-1]["date"]),
    )
    assert result["results"] == []
    assert result["exclusions"]["BLOCKING_DATA_QUALITY_ADJUSTMENT_PENDING"] == 1


def test_daily_scanner_supports_regular_bse_series_and_marks_trend_as_state():
    bars = _bars()
    for bar in bars:
        bar["series"] = "B"
    result = scan_daily_universe(
        [{"isin": "INE002A01018", "symbol": "RELIANCE", "series": "B"}],
        bars,
        strategy_ids=["trend.ema_alignment"],
        as_of=date.fromisoformat(bars[-1]["date"]),
    )
    assert result["eligible_with_valid_history"] == 1
    assert result["results"][0]["signal_kind"] == "TREND_STATE"
    assert result["results"][0]["provider"] is None


def test_daily_scanner_prefers_point_in_time_member_series_over_older_bar_series():
    bars = _bars()
    for bar in bars:
        bar["series"] = "BE"
    result = scan_daily_universe(
        [{"isin": "INE002A01018", "symbol": "RELIANCE", "series": "EQ"}],
        bars,
        strategy_ids=["trend.ema_alignment"],
        as_of=date.fromisoformat(bars[-1]["date"]),
    )
    assert result["eligible_with_valid_history"] == 1
    assert result["results"]


def test_daily_scanner_keeps_eligible_count_out_of_exclusion_reasons():
    bars = _bars()
    result = scan_daily_universe(
        [{"isin": "INE002A01018", "symbol": "RELIANCE", "series": "EQ"}],
        bars,
        strategy_ids=["trend.ema_alignment"],
        as_of=date.fromisoformat(bars[-1]["date"]),
    )
    assert result["eligible_with_valid_history"] == 1
    assert "eligible_with_valid_history" not in result["exclusions"]
