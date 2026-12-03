"""Index corporate-action and symbol-history lookups used by the daily scanner.

Revision ID: 0010_scanner_action_lookup_indexes
Revises: 0009_remove_dalalos_credential
"""
from __future__ import annotations

from alembic import op

revision = "0010_scanner_action_lookup_indexes"
down_revision = "0009_remove_dalalos_credential"
branch_labels = None
depends_on = None


def upgrade() -> None:
    op.execute("""
        CREATE INDEX IF NOT EXISTS ix_market_corporate_actions_exchange_date_type
        ON market_corporate_actions (exchange, ex_date, action_type)
    """)
    op.execute("""
        CREATE INDEX IF NOT EXISTS ix_market_symbol_history_exchange_symbol_valid_from
        ON market_symbol_history (exchange, symbol, valid_from DESC, source_retrieved_at DESC)
        INCLUDE (valid_to, isin)
    """)


def downgrade() -> None:
    op.execute("DROP INDEX IF EXISTS ix_market_corporate_actions_exchange_date_type")
    op.execute("DROP INDEX IF EXISTS ix_market_symbol_history_exchange_symbol_valid_from")
