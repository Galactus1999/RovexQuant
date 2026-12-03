from datetime import date, datetime, timezone

import pytest

from rovexquant.market_data import eod_store


class _Cursor:
    def __init__(self, rows):
        self.rows = rows

    def fetchall(self):
        return self.rows


class _Connection:
    def __init__(self, rows):
        self.rows = rows
        self.queries = []

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False

    def execute(self, query, params=()):
        self.queries.append((query, params))
        return _Cursor(self.rows)


def test_bulk_point_in_time_history_uses_one_query_and_preserves_adjusted_identity(monkeypatch):
    connection = _Connection([(
        "INE002A01018", "RELIANCE", "EQ", date(2026, 11, 26),
        110.0, 115.5, 108.9, 114.4, 107.8, 1000, 114400.0,
        "tejhq_eod", "MATCHED", datetime(2026, 11, 27, tzinfo=timezone.utc),
        500, "CORPORATE_ACTION_ADJUSTED", 1.1, 0.5,
    )])
    monkeypatch.setattr(eod_store, "connect", lambda: connection)

    rows = eod_store.bulk_point_in_time_history(
        "NSE",
        [{"isin": "INE002A01018"}],
        from_date=date(2026, 1, 1),
        to_date=date(2026, 11, 27),
    )

    assert len(rows) == 1
    assert rows[0]["isin"] == "INE002A01018"
    assert rows[0]["symbol"] == "RELIANCE"
    assert rows[0]["open"] == 110.0
    assert rows[0]["close"] == 114.4
    assert rows[0]["volume"] == 2000
    assert rows[0]["raw_volume"] == 1000
    assert rows[0]["share_adjustment_factor"] == 0.5
    assert rows[0]["volume_basis"] == "AS_OF_SHARE_COUNT"
    assert rows[0]["price_basis"] == "CORPORATE_ACTION_ADJUSTED"
    assert rows[0]["data_mode"] == "END_OF_DAY_POINT_IN_TIME"
    assert len(connection.queries) == 1
    query, params = connection.queries[0]
    assert "unnest(%s::text[])" in query
    assert "market_symbol_history" in query
    assert "market_eod_adjusted_bars" in query
    assert "market_corporate_actions" in query
    assert "share_actions AS" in query
    assert "history.valid_from < ca.ex_date" in query
    assert "ROW_NUMBER() OVER" in query
    assert params == (
        ["INE002A01018"], "NSE", date(2026, 1, 1), date(2026, 11, 27),
        "NSE", date(2026, 1, 1), date(2026, 11, 27), 60,
    )


def test_bulk_point_in_time_history_rejects_duplicate_or_invalid_isin_before_database(monkeypatch):
    monkeypatch.setattr(
        eod_store, "connect",
        lambda: pytest.fail("Database must not be touched for invalid targets"),
    )
    with pytest.raises(eod_store.EodStoreError, match="duplicate ISINs"):
        eod_store.bulk_point_in_time_history(
            "NSE", [{"isin": "INE002A01018"}, {"isin": "INE002A01018"}],
            from_date=date(2026, 1, 1), to_date=date(2026, 1, 31),
        )
    with pytest.raises(eod_store.EodStoreError, match="invalid ISIN"):
        eod_store.bulk_point_in_time_history(
            "NSE", [{"isin": "BAD"}],
            from_date=date(2026, 1, 1), to_date=date(2026, 1, 31),
        )


def test_bulk_point_in_time_history_enforces_bounded_universe_and_history():
    with pytest.raises(eod_store.EodStoreError):
        eod_store.bulk_point_in_time_history(
            "NYSE", [{"isin": "INE002A01018"}],
            from_date=date(2026, 1, 1), to_date=date(2026, 1, 31),
        )
    with pytest.raises(eod_store.EodStoreError):
        eod_store.bulk_point_in_time_history(
            "NSE", [{"isin": "INE002A01018"}],
            from_date=date(2026, 1, 1), to_date=date(2026, 1, 31),
            limit_per_symbol=101,
        )



def test_point_in_time_universe_exposes_raw_close_and_adjustment_factor(monkeypatch):
    as_of = date(2026, 11, 27)
    connection = _Connection([(
        "INE002A01018", "RELIANCE", date(2010, 1, 4), None, "tejhq_symbol_history",
        "EQ", 2500.0, 2250.0, 100000, "MATCHED", 0.9,
        "CORPORATE_ACTION_ADJUSTED", 1,
    )])
    monkeypatch.setattr(eod_store, "connect", lambda: connection)

    result = eod_store.point_in_time_universe("NSE", as_of=as_of)

    member = result["members"][0]
    assert result["members_with_bars"] == 1
    assert member["bar_available"] is True
    assert member["bar_date"] == as_of.isoformat()
    assert member["raw_close"] == 2500.0
    assert member["close"] == 2250.0
    assert member["adjustment_factor"] == 0.9
    assert member["price_basis"] == "CORPORATE_ACTION_ADJUSTED"
    query, params = connection.queries[0]
    assert "a.adjustment_factor" in query
    assert "b.close AS raw_close" in query
    assert "b.exchange='NSE' AND b.series='EQ'" in query
    assert params == ("NSE", as_of, as_of, as_of, 5000)
