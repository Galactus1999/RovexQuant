from __future__ import annotations

import base64
import hashlib
import os
from datetime import date, datetime, timedelta, timezone
from uuid import uuid4
from datetime import date, datetime, timezone
from uuid import uuid4

import psycopg
import pytest
from alembic import command
from alembic.config import Config
from cryptography.fernet import Fernet, InvalidToken

from rovexquant.db.schema import EXPECTED_SCHEMA_REVISION
from rovexquant.market_data import eod_store
from rovexquant.market_data import upstox_credentials as vault

pytestmark = pytest.mark.integration
TEST_VAULT_KEY = base64.urlsafe_b64encode(
    hashlib.sha256(b"RovexQuant Phase 1 PostgreSQL integration test key only").digest()
)
LEGACY_CIPHERTEXT = Fernet(TEST_VAULT_KEY).encrypt(b"legacy-ciphertext-preservation-probe")
DALALOS_CIPHERTEXT = Fernet(TEST_VAULT_KEY).encrypt(b"obsolete-dalalos-api-key")


@pytest.fixture
def migrated_postgres(monkeypatch):
    database_url = os.getenv("QUANT_TOKEN_TEST_DATABASE_URL", "").strip()
    if not database_url:
        pytest.skip("QUANT_TOKEN_TEST_DATABASE_URL is not configured")

    monkeypatch.setenv("QUANT_ENV", "test")
    monkeypatch.setenv("QUANT_TOKEN_DATABASE_SSLMODE", "disable")
    monkeypatch.setenv("QUANT_TOKEN_MIGRATION_DATABASE_URL", database_url)
    monkeypatch.setenv("QUANT_TOKEN_DATABASE_URL", database_url)
    monkeypatch.setenv("QUANT_MARKET_DATABASE_URL", database_url)
    monkeypatch.setenv("QUANT_TOKEN_STORAGE_MODE", "postgresql")
    monkeypatch.setenv("QUANT_TOKEN_ENCRYPTION_KEY", TEST_VAULT_KEY.decode())

    # Simulate a pre-migration install. The baseline must adopt this table and
    # preserve its existing encrypted bytes rather than recreate or truncate it.
    with psycopg.connect(database_url, sslmode="disable") as connection:
        connection.execute(
            "CREATE TABLE IF NOT EXISTS provider_tokens "
            "(provider TEXT PRIMARY KEY, encrypted_token BYTEA NOT NULL, updated_at BIGINT NOT NULL)"
        )
        connection.execute(
            "INSERT INTO provider_tokens(provider, encrypted_token, updated_at) "
            "VALUES (%s, %s, %s) ON CONFLICT(provider) DO UPDATE "
            "SET encrypted_token=EXCLUDED.encrypted_token, updated_at=EXCLUDED.updated_at",
            ("phase1-legacy-migration-probe", LEGACY_CIPHERTEXT, 1),
        )
        version_table = connection.execute(
            "SELECT to_regclass('alembic_version')"
        ).fetchone()[0]
        current_revision = None
        if version_table:
            revision_row = connection.execute(
                "SELECT version_num FROM alembic_version"
            ).fetchone()
            current_revision = revision_row[0] if revision_row else None
        if current_revision not in {
            "0009_remove_dalalos_credential",
            "0010_scanner_action_indexes",
        }:
            connection.execute(
                "INSERT INTO provider_tokens(provider, encrypted_token, updated_at) "
                "VALUES (%s, %s, %s) ON CONFLICT(provider) DO UPDATE "
                "SET encrypted_token=EXCLUDED.encrypted_token, updated_at=EXCLUDED.updated_at",
                ("mcp:dalalos", DALALOS_CIPHERTEXT, 1),
            )

    config = Config("alembic.ini")
    command.upgrade(config, "head")
    command.upgrade(config, "head")  # A second upgrade must be a no-op.

    yield database_url

    with psycopg.connect(database_url, sslmode="disable") as connection:
        connection.execute(
            "DELETE FROM provider_tokens WHERE provider IN (%s, %s)",
            ("upstox", "phase1-rollback-probe"),
        )
        connection.execute(
            "UPDATE provider_tokens SET encrypted_token=%s, updated_at=%s, expires_at=NULL "
            "WHERE provider=%s",
            (LEGACY_CIPHERTEXT, 1, "phase1-legacy-migration-probe"),
        )


def test_postgres_migration_creates_and_records_expected_schema(migrated_postgres):
    assert len(EXPECTED_SCHEMA_REVISION) <= 32
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        revision = connection.execute(
            "SELECT version_num FROM alembic_version"
        ).fetchone()
        retired_credential = connection.execute(
            "SELECT provider FROM provider_tokens WHERE provider=%s",
            ("mcp:dalalos",),
        ).fetchone()
        columns = {
            row[0]
            for row in connection.execute(
                """
                SELECT column_name
                FROM information_schema.columns
                WHERE table_schema = current_schema()
                  AND table_name = 'provider_tokens'
                """
            ).fetchall()
        }

    assert revision == (EXPECTED_SCHEMA_REVISION,)
    assert retired_credential is None
    assert columns == {"provider", "encrypted_token", "updated_at", "expires_at"}


def test_postgres_vault_round_trip_is_encrypted_and_schema_verified(migrated_postgres):
    token = "postgres-integration-token-123456789"

    vault.validate_storage_configuration()
    vault.validate_postgres_schema()
    vault.store_upstox_analytics_token(token)

    assert vault.get_upstox_analytics_token() == token
    assert vault.upstox_analytics_status()["connected"] is True

    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        stored = connection.execute(
            "SELECT encrypted_token FROM provider_tokens WHERE provider = %s",
            ("upstox",),
        ).fetchone()[0]

    assert token.encode() not in bytes(stored)


def test_postgres_vault_replaces_and_expires_credentials(migrated_postgres):
    first = "postgres-first-token-123456789"
    second = "postgres-second-token-123456789"
    vault.store_upstox_analytics_token(first)
    vault.store_upstox_analytics_token(second)

    assert vault.get_upstox_analytics_token() == second

    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        connection.execute(
            "UPDATE provider_tokens SET expires_at = 1 WHERE provider = %s",
            ("upstox",),
        )

    assert vault.get_upstox_analytics_token() is None
    assert vault.upstox_analytics_status()["connected"] is False



def test_postgres_startup_rejects_schema_revision_mismatch(migrated_postgres):
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        connection.execute(
            "UPDATE alembic_version SET version_num = %s",
            ("unknown_revision",),
        )

    try:
        with pytest.raises(vault.UpstoxCredentialError, match="revision does not match"):
            vault.validate_postgres_schema()
    finally:
        with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
            connection.execute(
                "UPDATE alembic_version SET version_num = %s",
                (EXPECTED_SCHEMA_REVISION,),
            )

def test_postgres_baseline_adopts_legacy_vault_without_rewriting_ciphertext(migrated_postgres):
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        row = connection.execute(
            "SELECT encrypted_token, expires_at FROM provider_tokens WHERE provider=%s",
            ("phase1-legacy-migration-probe",),
        ).fetchone()
    assert row == (LEGACY_CIPHERTEXT, None)
    assert Fernet(TEST_VAULT_KEY).decrypt(bytes(row[0])) == b"legacy-ciphertext-preservation-probe"


def test_postgres_vault_transaction_rolls_back_partial_changes(migrated_postgres):
    with pytest.raises(RuntimeError, match="force transaction rollback"):
        with vault._connect() as connection:
            connection.execute(
                "INSERT INTO provider_tokens(provider, encrypted_token, updated_at, expires_at) "
                "VALUES (%s, %s, %s, %s)",
                ("phase1-rollback-probe", b"must-not-commit", 1, None),
            )
            raise RuntimeError("force transaction rollback")
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        row = connection.execute(
            "SELECT provider FROM provider_tokens WHERE provider=%s",
            ("phase1-rollback-probe",),
        ).fetchone()
    assert row is None


def test_postgres_vault_key_rotation_is_atomic_and_new_key_decrypts(migrated_postgres, monkeypatch):
    old_key = TEST_VAULT_KEY
    new_key = Fernet.generate_key()
    token = "postgres-key-rotation-token-123456789"
    monkeypatch.setenv("QUANT_TOKEN_ENCRYPTION_KEY", old_key.decode())
    vault.store_upstox_analytics_token(token)

    assert vault.rotate_provider_token_encryption_key(
        old_key.decode(), new_key.decode()
    ) >= 1

    monkeypatch.setenv("QUANT_TOKEN_ENCRYPTION_KEY", new_key.decode())
    assert vault.get_upstox_analytics_token() == token
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        encrypted = connection.execute(
            "SELECT encrypted_token FROM provider_tokens WHERE provider=%s",
            ("upstox",),
        ).fetchone()[0]
    assert Fernet(new_key).decrypt(bytes(encrypted)).decode() == token
    with pytest.raises(InvalidToken):
        Fernet(old_key).decrypt(bytes(encrypted))


def test_postgres_vault_key_rotation_wrong_old_key_rolls_back(migrated_postgres, monkeypatch):
    token = "postgres-rotation-rollback-token-123456"
    wrong_old_key = Fernet.generate_key()
    new_key = Fernet.generate_key()
    monkeypatch.setenv("QUANT_TOKEN_ENCRYPTION_KEY", TEST_VAULT_KEY.decode())
    vault.store_upstox_analytics_token(token)

    with pytest.raises(vault.UpstoxCredentialError, match="verify the old key"):
        vault.rotate_provider_token_encryption_key(
            wrong_old_key.decode(), new_key.decode()
        )

    assert vault.get_upstox_analytics_token() == token


def test_postgres_market_eod_migration_creates_provenance_tables(migrated_postgres):
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        tables = {
            row[0] for row in connection.execute(
                """
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = current_schema()
                  AND table_name IN ('market_eod_bars', 'market_ingestion_runs', 'market_ingestion_jobs', 'market_historical_backfill_runs', 'market_historical_backfill_days', 'market_reconciliation_reports', 'market_reconciliation_diffs', 'market_eod_adjusted_bars', 'market_corporate_actions', 'market_symbol_history', 'market_derived_backfill_runs', 'macro_observations', 'macro_ingestion_runs', 'intelligence_ingestion_runs', 'intelligence_events', 'intelligence_event_sources', 'intelligence_issuer_aliases', 'intelligence_event_issuers')
                """
            ).fetchall()
        }
        bar_columns = {
            row[0] for row in connection.execute(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = current_schema() AND table_name = 'market_eod_bars'
                """
            ).fetchall()
        }
    assert tables == {"market_eod_bars", "market_ingestion_runs", "market_ingestion_jobs", "market_historical_backfill_runs", "market_historical_backfill_days", "market_reconciliation_reports", "market_reconciliation_diffs", "market_eod_adjusted_bars", "market_corporate_actions", "market_symbol_history", "market_derived_backfill_runs", "macro_observations", "macro_ingestion_runs", "intelligence_ingestion_runs", "intelligence_events", "intelligence_event_sources", "intelligence_issuer_aliases", "intelligence_event_issuers"}
    assert {
        "exchange", "trading_date", "symbol", "series", "open", "high",
        "low", "close", "volume", "isin", "trades", "provider", "data_mode",
        "quality_status", "source_retrieved_at",
    }.issubset(bar_columns)

    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        corporate_indexes = {
            row[0] for row in connection.execute(
                "SELECT indexname FROM pg_indexes WHERE schemaname=current_schema() AND tablename='market_corporate_actions'"
            ).fetchall()
        }
        symbol_indexes = {
            row[0] for row in connection.execute(
                "SELECT indexname FROM pg_indexes WHERE schemaname=current_schema() AND tablename='market_symbol_history'"
            ).fetchall()
        }
    assert "ix_market_corporate_actions_exchange_date_type" in corporate_indexes
    assert "ix_market_symbol_history_exchange_symbol_valid_from" in symbol_indexes


def test_postgres_market_ingestion_queue_has_lease_and_retry_contract(migrated_postgres):
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        columns = {
            row[0] for row in connection.execute(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = current_schema()
                  AND table_name = 'market_ingestion_jobs'
                """
            ).fetchall()
        }
        indexes = {
            row[0] for row in connection.execute(
                """
                SELECT indexname FROM pg_indexes
                WHERE schemaname = current_schema()
                  AND tablename = 'market_ingestion_jobs'
                """
            ).fetchall()
        }
    assert {"run_id", "status", "attempt_count", "available_at", "lease_owner",
            "lease_expires_at", "heartbeat_at", "last_error"}.issubset(columns)
    assert {"ix_market_ingestion_jobs_claim", "ix_market_ingestion_jobs_lease"}.issubset(indexes)


def test_postgres_ingestion_worker_recovers_expired_lease_and_reconciles_commit(migrated_postgres):
    from uuid import uuid4
    from rovexquant.market_data.eod_ingestion import claim_next_ingestion_job

    run_id = uuid4()
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        connection.execute(
            """
            INSERT INTO market_ingestion_runs
                (run_id, provider, exchange, status, started_at)
            VALUES (%s, 'tejhq_eod_test', 'NSE', 'RUNNING', NOW())
            """,
            (run_id,),
        )
        connection.execute(
            """
            INSERT INTO market_ingestion_jobs (run_id, exchange, status)
            VALUES (%s, 'NSE', 'QUEUED')
            """,
            (run_id,),
        )

    first = claim_next_ingestion_job("worker-a")
    assert first == {"run_id": str(run_id), "exchange": "NSE"}
    assert claim_next_ingestion_job("worker-b") is None

    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        connection.execute(
            "UPDATE market_ingestion_jobs SET lease_expires_at=NOW() - INTERVAL '1 second' WHERE run_id=%s",
            (run_id,),
        )

    recovered = claim_next_ingestion_job("worker-b")
    assert recovered == first

    # Simulate the worker dying after the EOD transaction commits but before
    # its queue acknowledgement; the next poll must reconcile, not re-run.
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        connection.execute(
            "UPDATE market_ingestion_runs SET status='SUCCEEDED', completed_at=NOW() WHERE run_id=%s",
            (run_id,),
        )

    assert claim_next_ingestion_job("worker-c") is None
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        job = connection.execute(
            "SELECT status, attempt_count, lease_owner FROM market_ingestion_jobs WHERE run_id=%s",
            (run_id,),
        ).fetchone()
        connection.execute("DELETE FROM market_ingestion_runs WHERE run_id=%s", (run_id,))

    assert job == ("SUCCEEDED", 2, None)


def test_postgres_ai_research_archive_migration_creates_bounded_history_table(migrated_postgres):
    with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
        columns = {
            row[0] for row in connection.execute(
                """
                SELECT column_name FROM information_schema.columns
                WHERE table_schema = current_schema()
                  AND table_name = 'ai_research_runs'
                """
            ).fetchall()
        }
        indexes = {
            row[0] for row in connection.execute(
                """
                SELECT indexname FROM pg_indexes
                WHERE schemaname = current_schema()
                  AND tablename = 'ai_research_runs'
                """
            ).fetchall()
        }
    assert {
        "run_id", "task_type", "provider_id", "model", "status",
        "request_hash", "request_payload", "response_payload", "token_usage",
        "cost_usd", "cost_status", "fallback_used", "source_refs",
        "verification", "created_at", "completed_at",
    }.issubset(columns)
    assert {
        "ix_ai_research_runs_created",
        "ix_ai_research_runs_task_created",
        "ix_ai_research_runs_provider_created",
    }.issubset(indexes)


def test_postgres_bulk_history_normalizes_split_and_bonus_volume_to_as_of(migrated_postgres):
    from rovexquant.market_data.eod_store import bulk_point_in_time_history

    suffix = uuid4().hex[:8].upper()
    symbol = f"QX{suffix}"
    isin = f"IN{suffix}00"
    retrieved_at = datetime(2026, 1, 3, tzinfo=timezone.utc)
    source_hash = "a" * 64
    try:
        with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
            connection.execute(
                """
                INSERT INTO market_symbol_history
                    (exchange, isin, symbol, valid_from, valid_to, trading_days,
                     provider, source_sha256, source_retrieved_at)
                VALUES ('NSE', %s, %s, DATE '2010-01-01', NULL, 1000,
                        'tejhq_symbol_history', %s, %s)
                """,
                (isin, symbol, source_hash, retrieved_at),
            )
            connection.execute(
                """
                INSERT INTO market_corporate_actions
                    (action_id, exchange, symbol, isin, company_name, ex_date,
                     action_type, ratio_num, ratio_den, face_value_from,
                     face_value_to, raw_subject, provider, source_sha256,
                     source_retrieved_at)
                VALUES (%s, 'NSE', %s, %s, 'Scanner integration probe',
                        DATE '2026-01-02', 'split', 1, 1, 10, 2,
                        'combined 5:1 split and 1:1 bonus probe',
                        'tejhq_hf_parquet', %s, %s)
                """,
                (uuid4(), symbol, isin, source_hash, retrieved_at),
            )
            bars = [
                (date(2026, 1, 1), 990.0, 1010.0, 980.0, 1000.0, 990.0, 1000, 1_000_000.0, 0.09, 90.0),
                (date(2026, 1, 2), 99.0, 101.0, 98.0, 100.0, 90.0, 10_000, 1_000_000.0, 0.9, 90.0),
            ]
            for trading_date, opening, high, low, close, previous_close, volume, turnover, factor, adjusted_close in bars:
                connection.execute(
                    """
                    INSERT INTO market_eod_bars
                        (exchange, trading_date, symbol, series, isin, company_name,
                         open, high, low, close, previous_close, volume, trades,
                         turnover, provider, data_mode, quality_status, source_retrieved_at)
                    VALUES ('NSE', %s, %s, 'EQ', %s, 'Scanner integration probe',
                            %s, %s, %s, %s, %s, %s, 100, %s,
                            'scanner_integration_test', 'END_OF_DAY',
                            'VERIFIED_SOURCE', %s)
                    """,
                    (trading_date, symbol, isin, opening, high, low, close,
                     previous_close, volume, turnover, retrieved_at),
                )
                connection.execute(
                    """
                    INSERT INTO market_eod_adjusted_bars
                        (exchange, trading_date, symbol, series, isin, adjusted_close,
                         adjustment_factor, provider, source_sha256, source_retrieved_at)
                    VALUES ('NSE', %s, %s, 'EQ', %s, %s, %s,
                            'tejhq_hf_parquet', %s, %s)
                    """,
                    (trading_date, symbol, isin, adjusted_close, factor,
                     source_hash, retrieved_at),
                )

        result = bulk_point_in_time_history(
            "NSE",
            [{"isin": isin}],
            from_date=date(2026, 1, 1),
            to_date=date(2026, 1, 2),
            limit_per_symbol=60,
        )
        assert len(result) == 2
        before, after = result
        assert before["raw_volume"] == 1_000
        assert before["share_adjustment_factor"] == pytest.approx(0.1)
        assert before["volume"] == 10_000
        assert after["raw_volume"] == 10_000
        assert after["share_adjustment_factor"] == pytest.approx(1.0)
        assert after["volume"] == 10_000
        assert before["price_basis"] == "CORPORATE_ACTION_ADJUSTED"
        assert before["adjustment_factor"] == pytest.approx(0.09)
        assert after["adjustment_factor"] == pytest.approx(0.9)
    finally:
        with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
            connection.execute("DELETE FROM market_eod_adjusted_bars WHERE exchange='NSE' AND symbol=%s", (symbol,))
            connection.execute("DELETE FROM market_eod_bars WHERE exchange='NSE' AND symbol=%s", (symbol,))
            connection.execute("DELETE FROM market_corporate_actions WHERE exchange='NSE' AND symbol=%s", (symbol,))
            connection.execute("DELETE FROM market_symbol_history WHERE exchange='NSE' AND symbol=%s", (symbol,))


def test_postgres_bulk_history_normalizes_split_and_bonus_and_fails_closed(migrated_postgres, monkeypatch):
    monkeypatch.setenv("QUANT_MARKET_DATABASE_URL", migrated_postgres)
    now = datetime.now(timezone.utc)
    bar_date = date(2026, 11, 25)
    ex_date = date(2026, 11, 26)
    cases = [
        {
            "action_type": "split",
            "face_value_from": 10,
            "face_value_to": 2,
            "ratio_num": 1,
            "ratio_den": 1,
            "expected_factor": 0.2,
            "expected_volume": 5000,
            "valid": True,
        },
        {
            "action_type": "bonus",
            "face_value_from": None,
            "face_value_to": None,
            "ratio_num": 1,
            "ratio_den": 1,
            "expected_factor": 0.5,
            "expected_volume": 2000,
            "valid": True,
        },
        {
            "action_type": "split",
            "face_value_from": None,
            "face_value_to": None,
            "ratio_num": None,
            "ratio_den": None,
            "expected_factor": None,
            "expected_volume": None,
            "valid": False,
        },
    ]
    targets = []
    symbols = []
    action_symbols = []
    isins = []
    for case in cases:
        isin = "IN" + uuid4().hex[:10].upper()
        symbol = "SCN" + uuid4().hex[:8].upper()
        targets.append({"isin": isin})
        symbols.append(symbol)
        action_symbol = f"OLD{symbol}" if case["action_type"] == "bonus" else symbol
        action_symbols.append(action_symbol)
        isins.append(isin)

    try:
        with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
            for case, target, symbol, action_symbol in zip(cases, targets, symbols, action_symbols):
                isin = target["isin"]
                source_hash = "a" * 64
                connection.execute(
                    """
                    INSERT INTO market_symbol_history(
                        exchange, isin, symbol, valid_from, valid_to, trading_days,
                        provider, source_sha256, source_retrieved_at
                    ) VALUES ('NSE', %s, %s, %s, NULL, 1, 'scanner-integration', %s, %s)
                    """,
                    (isin, symbol, bar_date - timedelta(days=30), source_hash, now),
                )
                connection.execute(
                    """
                    INSERT INTO market_eod_bars(
                        exchange, trading_date, symbol, series, isin, company_name,
                        open, high, low, close, previous_close, volume, trades, turnover,
                        provider, data_mode, quality_status, source_retrieved_at
                    ) VALUES (
                        'NSE', %s, %s, 'EQ', %s, 'Scanner integration fixture',
                        100, 110, 90, 105, 98, 1000, 10, 105000,
                        'scanner-integration', 'END_OF_DAY', 'VERIFIED_SOURCE', %s
                    )
                    """,
                    (bar_date, symbol, isin, now),
                )
                connection.execute(
                    """
                    INSERT INTO market_eod_adjusted_bars(
                        exchange, trading_date, symbol, series, isin, adjusted_close,
                        adjustment_factor, provider, source_sha256, source_retrieved_at
                    ) VALUES ('NSE', %s, %s, 'EQ', %s, 115.5, 1.1,
                              'tejhq_hf_parquet', %s, %s)
                    """,
                    (bar_date, symbol, isin, "b" * 64, now),
                )
                connection.execute(
                    """
                    INSERT INTO market_corporate_actions(
                        action_id, exchange, symbol, isin, company_name, ex_date,
                        record_date, action_type, ratio_num, ratio_den, cash_amount,
                        face_value_from, face_value_to, raw_subject, provider,
                        source_sha256, source_retrieved_at
                    ) VALUES (%s, 'NSE', %s, %s, 'Scanner integration fixture', %s,
                              NULL, %s, %s, %s, NULL, %s, %s, %s,
                              'tejhq_hf_parquet', %s, %s)
                    """,
                    (
                        uuid4(), action_symbol, isin, ex_date, case["action_type"],
                        case["ratio_num"], case["ratio_den"], case["face_value_from"],
                        case["face_value_to"], f"scanner fixture {symbol}", "c" * 64, now,
                    ),
                )

        rows = eod_store.bulk_point_in_time_history(
            "NSE", targets, from_date=bar_date - timedelta(days=1), to_date=ex_date,
            limit_per_symbol=60,
        )
        by_isin = {row["isin"]: row for row in rows}
        assert len(by_isin) == 3
        for case, target in zip(cases, targets):
            row = by_isin[target["isin"]]
            assert row["share_adjustment_valid"] is case["valid"]
            assert row["share_adjustment_factor"] == case["expected_factor"]
            assert row["volume"] == case["expected_volume"]
            if not case["valid"]:
                assert row["volume_basis"] == "UNRESOLVED_SHARE_ACTION"
    finally:
        with psycopg.connect(migrated_postgres, sslmode="disable") as connection:
            connection.execute(
                "DELETE FROM market_corporate_actions WHERE symbol = ANY(%s)",
                (action_symbols,),
            )
            connection.execute(
                "DELETE FROM market_eod_adjusted_bars WHERE symbol = ANY(%s)",
                (symbols,),
            )
            connection.execute(
                "DELETE FROM market_eod_bars WHERE symbol = ANY(%s)",
                (symbols,),
            )
            connection.execute(
                "DELETE FROM market_symbol_history WHERE isin = ANY(%s)",
                (isins,),
            )
