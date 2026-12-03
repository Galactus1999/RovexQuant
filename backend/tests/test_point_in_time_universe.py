from datetime import date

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


def test_point_in_time_universe_exposes_raw_close_and_as_of_adjustment_factor(monkeypatch):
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


def test_point_in_time_universe_marks_missing_as_of_bar_without_inventing_close(monkeypatch):
    as_of = date(2026, 11, 27)
    connection = _Connection([(
        "INE002A01018", "RELIANCE", date(2010, 1, 4), None, "tejhq_symbol_history",
        None, None, None, None, None, None, None, 1,
    )])
    monkeypatch.setattr(eod_store, "connect", lambda: connection)

    result = eod_store.point_in_time_universe("NSE", as_of=as_of)

    member = result["members"][0]
    assert result["total_members"] == 1
    assert result["members_with_bars"] == 0
    assert member["bar_available"] is False
    assert member["bar_date"] is None
    assert member["close"] is None
    assert member["raw_close"] is None
    assert member["adjustment_factor"] is None
