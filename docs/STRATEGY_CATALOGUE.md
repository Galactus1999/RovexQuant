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

## Existing local CSV research workbench

The Android Strategy Scanner workspace retains the existing offline/local CSV research mode.
The EOD universe scanner is an additional mode, not a replacement. Local CSV analysis remains
available without a backend session and keeps its existing historical-only, non-advisory boundary.

## Current point-in-time limitations

- Bulk history is currently scoped to the active ISIN. It does not yet stitch historical bars
  across an instrument chain when a corporate action or arrangement creates a new ISIN.
  Instruments without sufficient history under the active ISIN are excluded as insufficient
  history; the scanner does not infer or fabricate cross-ISIN continuity.
- Split volume factors use face-value-to / face-value-from only. Bonus volume factors use
  ratio-denominator / (ratio-numerator + ratio-denominator). These are separate action types.
- If any applicable split/bonus factor is missing or invalid, the instrument is excluded from
  signal evaluation. A factor of 1.0 is never silently assumed for an unresolved action.
- A future cross-ISIN chain implementation must use point-in-time identity intervals and
  explicit chain validation before it can contribute historical bars.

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


## Multi-stock daily scanner

The authenticated Android scanner calls `POST /api/v1/research/strategy-scan`.
The backend selects the latest successfully ingested EOD date unless `as_of` is
explicitly supplied, reconstructs the active universe by ISIN, and retrieves up to
60 recent daily bars per security in one bulk query. This covers the current daily
evaluator lookbacks (SMA 20/50 crossover requires at least 51 observations).

Request fields:
- `exchange`: `NSE` or `BSE`
- `strategy_ids`: one to six IDs from the daily-supported set below
- `allow_unadjusted`: opt-in for raw-only history; default false
- `include_context`: include RSI overbought/oversold context, which is not an entry
- `include_trade_to_trade`: opt-in for BE/T series; default false
- `minimum_price`, `minimum_average_turnover`, `max_results`

Daily-supported strategy IDs:
- `trend.sma_crossover`
- `trend.ema_alignment`
- `momentum.rsi_regime`
- `breakout.donchian`
- `breakout.volume_confirmed`
- `mean_reversion.bollinger_reentry`

The route intentionally rejects ORB/VWAP and every other non-daily strategy. They
must use session-aligned intraday candles, not daily EOD bars. The current scanner
returns deterministic signal/state matches, not ranked buy/sell recommendations.
Trend alignment is labelled as a trend state; RSI extremes are labelled context-only.

The response includes point-in-time universe size and coverage, history row count,
eligible instruments, per-strategy signal counts, data exclusion reasons, result
truncation state, provider, quality status and price basis. Results default to
corporate-action-adjusted prices. Mixed adjusted/raw history is always rejected.
The raw-price switch is an explicit research override and its output remains flagged.

The backend currently bounds the universe at 5,000 ISINs, fetches 60 bars per ISIN,
returns at most 2,000 matches and applies a two-requests-per-minute per-process
rate limit. The Android screen requests at most 500 matches. A full universe scan
requires a successfully ingested EOD snapshot and point-in-time symbol-history
coverage; missing or stale securities are counted as exclusions rather than
silently omitted.



## As-of corporate-action and volume normalization

TejHQ's published `adjustment_factor` is cumulative across corporate actions with
an ex-date later than each bar. It therefore includes actions that may occur after
a historical scanner `as_of` date. The scanner must not expose that provider
back-adjustment as if it were frozen at the historical date.

For adjusted histories, the scanner now requires an exact EOD bar on the requested
`as_of` date and its adjustment factor. Every historical OHLC value is divided by
the as-of bar's cumulative factor. This removes the constant contribution from
actions after `as_of`, while retaining split, bonus and dividend adjustments whose
ex-dates fall between each historical bar and `as_of`. The latest close therefore
resolves to the actual close on the scan date, and the minimum-price filter uses
that as-of price. Instruments without an as-of bar or valid as-of factor are
excluded and counted, rather than silently evaluated using stale prices.

Share volume is a separate basis from price. The bulk history query maps split and
bonus actions to the ISIN active immediately before each ex-date, then restates
historical volume to the share-count basis at `as_of`. Dividend actions are
deliberately excluded from volume factors because dividends do not change shares
outstanding. The response retains both normalized `volume` and `raw_volume`,
with `volume_basis=AS_OF_SHARE_COUNT`. Turnover remains the provider's raw traded
turnover; it is not multiplied by a price-adjustment factor.

Raw-only history remains an explicit opt-in and is not described as adjusted.
Mixed price bases are rejected. The scanner's adjusted series label is
`POINT_IN_TIME_ADJUSTED`, distinguishing it from the provider's current
back-adjusted archive.


## Existing simulator validation rules

- Signals use completed bars; backtest entries occur no earlier than the next bar open.
- Donchian channel calculations exclude the current bar.
- Opening-range calculations exclude the breakout bar from the opening range.
- Session VWAP resets at each supplied exchange session key.
- Costs include configurable commission and slippage; stop gaps are filled at the worse of stop
  or opening price before slippage.
- Walk-forward and out-of-sample testing, corporate-action adjustment, survivorship/look-ahead
  checks and liquidity/circuit handling remain required before promotion.
