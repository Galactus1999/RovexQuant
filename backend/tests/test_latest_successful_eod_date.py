from datetime import date

from rovexquant.market_data import eod_store


class _Cursor:
    def __init__(self, row):
        self.row = row

    def fetchone(self):
        return self.row


class _Connection:
    def __init__(self, row):
        self.row = row
        self.queries = []

    def __enter__(self):
        return self

    def __exit__(self, *_):
        return False

    def execute(self, query, params=()):
        self.queries.append((query, params))
        return _Cursor(self.row)


def test_latest_successful_eod_date_uses_only_committed_runs(monkeypatch):
    connection = _Connection((date(2026, 12, 2),))
    monkeypatch.setattr(eod_store, "connect", lambda: connection)
    assert eod_store.latest_successful_eod_date("NSE") == date(2026, 12, 2)
    query, params = connection.queries[0]
    assert "status='SUCCEEDED'" in query
    assert params == ("NSE",)


def test_latest_successful_eod_date_fails_when_no_committed_run(monkeypatch):
    connection = _Connection((None,))
    monkeypatch.setattr(eod_store, "connect", lambda: connection)
    try:
        eod_store.latest_successful_eod_date("NSE")
    except eod_store.EodStoreError as error:
        assert error.status_code == 404
    else:
        raise AssertionError("No successful EOD date must not be guessed")
