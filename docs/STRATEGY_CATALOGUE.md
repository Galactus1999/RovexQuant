# RovexQuant strategy catalogue

This catalogue contains 122 research hypotheses across 12 families. Catalogue membership is
not an implementation claim, a profitability claim, or an instruction to trade.

## API contract

`GET /api/v1/strategies` returns all definitions with:
- `strategy_id`, `name`, `family`, `horizon`
- `formula`: concise deterministic calculation/condition
- `use_case` and `benefit`
- `required_fields`: minimum input fields (not a guarantee that a provider supplies them)
- `execution_status`: `IMPLEMENTED` only when a matching evaluator exists in the registry;
  otherwise `CATALOG_ONLY`
- `validation_status`: initially `NOT_VALIDATED`; never infer validation from implementation.

## Current execution boundary

Eight pre-existing prototypes are implemented: SMA crossover, EMA alignment, RSI regime,
Donchian breakout, volume-confirmed breakout, Bollinger re-entry, opening-range breakout and
session VWAP cross. They are not thereby proven profitable or production validated. The
remaining 114 entries are research catalogue definitions only and must not generate signals.

## Families and strategy use

| Family | Typical use | Benefit / limitation |
|---|---|---|
| Trend | Directional persistence and exits | Helps avoid counter-trend entries; lags in ranges |
| Momentum | Strength and acceleration ranking | Finds persistent leaders; vulnerable to reversals |
| Breakout | Range escape and new price discovery | Finds expansion; false breakouts require filters |
| Mean reversion | Statistically extended prices | Defines objective extremes; dangerous in strong trends |
| Volatility | Compression, expansion and risk regimes | Supports timing and sizing; does not predict direction alone |
| Volume | Participation and money-flow confirmation | Distinguishes activity; delivery/volume definitions matter |
| Price action | Completed-candle structures | Transparent context; patterns need level/regime confirmation |
| Intraday | Session-aligned structure | Captures intraday behaviour; requires correct session boundaries |
| Relative strength | Stock/sector/benchmark comparison | Finds leadership and rotation; requires synchronized data |
| Fundamental | Point-in-time financial quality/value/growth | Adds business context; requires reliable historical fundamentals |
| Statistical arbitrage | Hedged relationships and residuals | Isolates relative value; correlations/cointegration can break |
| Portfolio | Covariance, allocation and risk budgets | Controls aggregate risk; needs portfolio-level data |

## Data and execution constraints

- Daily technical strategies require validated OHLCV and enough history for their longest lookback.
- Intraday strategies require timestamped, session-aware candles; session VWAP must reset at the
  exchange session boundary. Time-of-day relative volume needs historical same-interval baselines.
- Delivery strategies require official deliverable quantity and traded quantity fields.
- Fundamental strategies require point-in-time financial statements, corporate actions and
  survivorship-aware security identity.
- Statistical arbitrage requires synchronized, corporate-action-consistent series.
- Portfolio strategies require holdings/returns/covariance and explicit constraints.
- Missing fields are unavailable, not zero. A strategy with unavailable inputs must return a
  structured data-unavailable status, never a fabricated signal.

## Validation gate before promotion

A catalogue entry must not be marked validated until it passes:
1. Unit tests against hand-calculated reference cases and warm-up boundaries.
2. No-look-ahead and completed-bar tests.
3. Point-in-time universe and corporate-action checks.
4. Survivorship and delisting checks.
5. Walk-forward and untouched out-of-sample evaluation.
6. Realistic Indian transaction costs, taxes/levies, spread, slippage and liquidity constraints.
7. Multiple-testing / selection-bias controls and stability analysis across regimes.
8. Performance reporting including trade count, expectancy, profit factor, drawdown, turnover,
   exposure, tail losses and benchmark-relative results.

The current long-only backtester does not model market impact, partial fills, queue position,
instrument-specific levies, short borrow or derivatives margin. Do not describe results as live
or production trading performance.

## Reference material

- Upstox Historical Candle V3: https://upstox.com/developer/api-documentation/v3/get-historical-candle-data/
- NSE reports and deliverable data: https://www.nseindia.com/all-reports
- TA-Lib indicator reference: https://ta-lib.github.io/function.html
