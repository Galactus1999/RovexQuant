import pytest

from rovexquant.strategies.catalogue import all_strategy_definitions, strategy_catalogue_payload
from rovexquant.strategies.registry import default_registry


def test_catalogue_contains_122_unique_strategy_definitions():
    definitions = all_strategy_definitions()
    assert len(definitions) == 122
    assert len({item.strategy_id for item in definitions}) == 122
    assert len({item.name for item in definitions}) == 122


def test_catalogue_covers_all_twelve_strategy_families():
    assert {item.family for item in all_strategy_definitions()} == {
        "trend", "momentum", "breakout", "mean_reversion", "volatility", "volume",
        "price_action", "intraday", "relative_strength", "fundamental", "stat_arb", "portfolio",
    }


def test_only_registered_implementations_are_marked_implemented():
    registered = {item.metadata.strategy_id for item in default_registry().all()}
    catalogue = {item.strategy_id: item.execution_status for item in all_strategy_definitions()}
    assert registered == {key for key, status in catalogue.items() if status == "IMPLEMENTED"}
    assert len(registered) == 8


def test_every_catalogue_entry_explains_formula_use_benefit_and_data():
    for item in strategy_catalogue_payload():
        assert item["formula"].strip()
        assert item["use_case"].strip()
        assert item["benefit"].strip()
        assert item["required_fields"]
        assert item["validation_status"] == "NOT_VALIDATED"


def test_catalogue_api_exposes_research_status_and_is_not_misleading():
    from fastapi.testclient import TestClient
    from rovexquant.api.main import app

    response = TestClient(app).get("/api/v1/strategies")
    assert response.status_code == 200
    payload = response.json()
    assert len(payload) == 122
    assert all("execution_status" in item and "validation_status" in item for item in payload)
    assert sum(item["execution_status"] == "IMPLEMENTED" for item in payload) == 8
    assert all(item["validation_status"] == "NOT_VALIDATED" for item in payload)
