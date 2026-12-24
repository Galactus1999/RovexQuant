from datetime import date

import pytest
from fastapi.testclient import TestClient

from rovexquant.api.main import app
from rovexquant.auth import issue_app_session
from rovexquant.research import router as research_router
from rovexquant.security.request_controls import rate_limiter

client = TestClient(app)


@pytest.fixture(autouse=True)
def reset_process_local_rate_limiter():
    rate_limiter.clear()
    yield
    rate_limiter.clear()


def _bars():
    rows = []
    for index in range(70):
        close = 100.0 + index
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
            "price_basis": "CORPORATE_ACTION_ADJUSTED",
            "adjustment_factor": 1.0,
            "share_adjustment_factor": 1.0,
            "share_adjustment_valid": True,
            "raw_volume": 100000 + index,
        })
    return rows


def _headers(monkeypatch):
    monkeypatch.setenv("QUANT_APP_USERNAME", "scanner-test")
    monkeypatch.setenv("QUANT_APP_PASSWORD", "scanner-test-password")
    monkeypatch.setenv("QUANT_APP_SESSION_SIGNING_KEY", "scanner-test-session-signing-key-32-bytes")
    token, _ = issue_app_session("scanner-test", "scanner-test-password")
    return {"Authorization": f"Bearer {token}"}


def test_strategy_scan_endpoint_requires_authenticated_session():
    response = client.post(
        "/api/v1/research/strategy-scan",
        json={"strategy_ids": ["trend.ema_alignment"]},
    )
    assert response.status_code == 401


def test_strategy_scan_endpoint_uses_pit_universe_and_bulk_adjusted_history(monkeypatch):
    headers = _headers(monkeypatch)
    monkeypatch.setattr(research_router, "latest_successful_eod_date", lambda exchange: date(2026, 3, 11))
    monkeypatch.setattr(research_router, "point_in_time_universe", lambda exchange, as_of, limit: {
        "total_members": 1,
        "returned_members": 1,
        "members_with_bars": 1,
        "coverage_fraction": 1.0,
        "members": [{
            "isin": "INE002A01018", "symbol": "RELIANCE", "series": "EQ",
            "bar_available": True, "adjustment_factor": 1.0,
        }],
    })
    monkeypatch.setattr(research_router, "bulk_point_in_time_history", lambda *args, **kwargs: _bars())

    response = client.post(
        "/api/v1/research/strategy-scan",
        headers=headers,
        json={"strategy_ids": ["trend.ema_alignment"], "max_results": 50},
    )
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["universe_total_members"] == 1
    assert payload["history_rows_received"] == 70
    assert payload["data_mode"] == "END_OF_DAY"
    assert payload["universe_method"] == "POINT_IN_TIME_ISIN_IDENTITY"
    assert payload["price_basis_policy"] == "POINT_IN_TIME_ADJUSTED_ONLY"
    assert payload["volume_basis_policy"] == "SPLIT_BONUS_ADJUSTED_TO_AS_OF_DATE_OR_EXCLUDED_ON_INCOMPLETE_ACTION_DATA"
    assert payload["results"]
    assert payload["results"][0]["symbol"] == "RELIANCE"
    assert payload["results"][0]["price_basis"] == "POINT_IN_TIME_ADJUSTED"
    assert payload["results"][0]["volume_basis"] == "AS_OF_SHARE_COUNT"
    assert payload["results"][0]["raw_volume"] == payload["results"][0]["volume"]


def test_strategy_scan_rejects_intraday_strategy_before_database_access(monkeypatch):
    headers = _headers(monkeypatch)
    monkeypatch.setattr(
        research_router, "latest_successful_eod_date",
        lambda exchange: (_ for _ in ()).throw(AssertionError("DB date lookup must not run")),
    )
    response = client.post(
        "/api/v1/research/strategy-scan",
        headers=headers,
        json={"strategy_ids": ["intraday.session_vwap_cross"]},
    )
    assert response.status_code == 422
    assert "does not support" in response.json()["detail"]


def test_strategy_scan_excludes_unresolved_share_action_history(monkeypatch):
    headers = _headers(monkeypatch)
    bars = _bars()
    bars[0]["share_adjustment_valid"] = False
    monkeypatch.setattr(research_router, "latest_successful_eod_date", lambda exchange: date(2026, 3, 11))
    monkeypatch.setattr(research_router, "point_in_time_universe", lambda exchange, as_of, limit: {
        "total_members": 1,
        "returned_members": 1,
        "members_with_bars": 1,
        "coverage_fraction": 1.0,
        "members": [{
            "isin": "INE002A01018", "symbol": "RELIANCE", "series": "EQ",
            "bar_available": True, "adjustment_factor": 1.0,
        }],
    })
    monkeypatch.setattr(research_router, "bulk_point_in_time_history", lambda *args, **kwargs: bars)

    response = client.post(
        "/api/v1/research/strategy-scan",
        headers=headers,
        json={"strategy_ids": ["breakout.volume_confirmed"], "max_results": 50},
    )
    assert response.status_code == 200, response.text
    payload = response.json()
    assert payload["results"] == []
    assert payload["eligible_with_valid_history"] == 0
    assert payload["exclusions"]["UNRESOLVED_SHARE_ADJUSTMENT"] == 1
