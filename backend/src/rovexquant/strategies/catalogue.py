"""Versioned strategy research catalogue.

Catalogue membership is not a claim of executable logic or profitability. Only
strategies marked IMPLEMENTED have deterministic evaluators in the current registry.
"""
from dataclasses import asdict, dataclass

@dataclass(frozen=True, slots=True)
class StrategyDefinition:
    strategy_id: str
    name: str
    family: str
    horizon: str
    formula: str
    use_case: str
    benefit: str
    required_fields: tuple[str, ...]
    execution_status: str
    validation_status: str = "NOT_VALIDATED"

# Family descriptions are deliberately explicit; strategy-specific formulae are
# listed per entry. Research-only entries cannot be mistaken for live signals.
_FAMILY = {
    "trend": ("Use to identify directional persistence and define trend regime.",
              "Can reduce counter-trend entries and provide systematic trend exits."),
    "momentum": ("Use to rank or time securities by price strength and acceleration.",
                 "Helps distinguish persistent relative strength from isolated price moves."),
    "breakout": ("Use to detect price escaping a previously defined trading range.",
                 "Can identify new directional moves; volume and liquidity filters reduce weak setups."),
    "mean_reversion": ("Use to identify statistically extended prices that may revert.",
                       "Provides objective stretch and re-entry levels; avoid blindly fading strong trends."),
    "volatility": ("Use to identify compression, expansion and changing risk regimes.",
                   "Improves timing and volatility-aware sizing rather than predicting direction alone."),
    "volume": ("Use to confirm price moves with participation and buying/selling pressure.",
               "Can help separate broad participation from low-volume price excursions."),
    "price_action": ("Use to classify completed-candle structures near meaningful levels.",
                     "Provides transparent price-based context without opaque model inference."),
    "intraday": ("Use with session-aligned intraday candles and exchange trading hours.",
                 "Targets intraday structure; requires correct session resets and time-of-day baselines."),
    "relative_strength": ("Use to compare a stock, sector or industry against a benchmark or peers.",
                          "Helps identify leadership and rotation rather than absolute price rises."),
    "fundamental": ("Use point-in-time financial statements and valuation data, not OHLCV alone.",
                    "Adds business quality, valuation and earnings context to price-based research."),
    "stat_arb": ("Use synchronized histories and statistically tested relationships between instruments.",
                 "Can isolate relative-value behaviour; relationships can break and need ongoing tests."),
    "portfolio": ("Use portfolio returns, covariance, holdings and explicit risk budgets.",
                  "Controls aggregate risk and concentration; it is not a single-stock entry signal."),
}

_ROWS = [
# id | name | family | horizon | formula | required fields
("trend.sma_crossover","SMA crossover","trend","swing","SMA(fast) crosses SMA(slow)","close"),
("trend.ema_alignment","EMA crossover","trend","swing","EMA(fast) crosses EMA(slow)","close"),
("trend.golden_cross","Golden Cross","trend","positional","SMA50 crosses above SMA200","close"),
("trend.death_cross","Death Cross","trend","positional","SMA50 crosses below SMA200","close"),
("trend.triple_ema","Triple EMA alignment","trend","swing","EMA9 > EMA21 > EMA50 (reverse for bearish)","close"),
("trend.macd_crossover","MACD crossover","trend","swing","EMA12-EMA26 crosses EMA9(MACD)","close"),
("trend.macd_zero_line","MACD zero-line","trend","swing","MACD crosses zero","close"),
("trend.adx_directional","ADX directional trend","trend","swing","ADX14 threshold with +DI/-DI direction","high,low,close"),
("trend.supertrend","Supertrend","trend","swing","ATR bands with direction-flipping trailing band","high,low,close"),
("trend.ichimoku","Ichimoku Cloud","trend","positional","Tenkan/Kijun and price vs cloud","high,low,close"),
("trend.parabolic_sar","Parabolic SAR","trend","swing","Price crosses accelerating SAR","high,low"),
("trend.aroon","Aroon trend","trend","swing","AroonUp vs AroonDown over lookback","high,low"),
("momentum.rsi_regime","RSI 50 momentum","momentum","swing","RSI14 crosses/holds above 50","close"),
("momentum.rsi_40_80","RSI 40-80 trend regime","momentum","swing","RSI remains in 40-80 bullish regime","close"),
("momentum.rsi_divergence","RSI divergence","momentum","swing","Price and RSI swing-pivot directions diverge","close"),
("momentum.stochastic_cross","Stochastic crossover","momentum","swing","%K crosses %D","high,low,close"),
("momentum.stoch_rsi","Stochastic RSI","momentum","swing","Stochastic transform of RSI crosses threshold","close"),
("momentum.roc","Rate of Change","momentum","swing","100*(close/close[n]-1)","close"),
("momentum.return_1m","One-month momentum","momentum","positional","21-session total return","close"),
("momentum.return_3m","Three-month momentum","momentum","positional","63-session total return","close"),
("momentum.return_6m","Six-month momentum","momentum","positional","126-session total return","close"),
("momentum.return_12m","Twelve-month momentum","momentum","positional","252-session total return","close"),
("momentum.relative","Relative momentum","momentum","positional","Stock return minus benchmark return","close,benchmark_close"),
("momentum.dual","Dual momentum","momentum","positional","Absolute return filter plus cross-sectional rank","close,benchmark_close"),
("breakout.donchian","Donchian breakout","breakout","swing","Close crosses prior N-bar high/low","high,low,close"),
("breakout.52_week_high","52-week high breakout","breakout","positional","Close exceeds prior 252-session high","high,close"),
("intraday.opening_range","Opening Range Breakout","breakout","intraday","Completed opening range break","timestamp,high,low,close,session"),
("breakout.previous_day_high","Previous-day high breakout","breakout","intraday","Intraday close crosses prior session high","timestamp,high,close,session"),
("breakout.previous_day_low","Previous-day low breakdown","breakout","intraday","Intraday close crosses prior session low","timestamp,low,close,session"),
("breakout.nr4","NR4 breakout","breakout","swing","Break of narrowest true range in last four bars","high,low,close"),
("breakout.nr7","NR7 breakout","breakout","swing","Break of narrowest true range in last seven bars","high,low,close"),
("breakout.inside_bar","Inside-bar breakout","breakout","swing","Break above/below prior mother-bar range","high,low,close"),
("breakout.bollinger","Bollinger breakout","breakout","swing","Close crosses upper/lower Bollinger band","close"),
("breakout.keltner","Keltner breakout","breakout","swing","Close crosses EMA +/- ATR channel","high,low,close"),
("breakout.darvas_box","Darvas Box","breakout","swing","Confirmed box resistance/support break","high,low,close"),
("breakout.pivot","Pivot resistance breakout","breakout","intraday","Close breaks calculated pivot resistance/support","high,low,close"),
("mean_reversion.bollinger_reentry","Bollinger re-entry","mean_reversion","swing","Close returns inside previously breached 2SD band","close"),
("mean_reversion.bollinger_percent_b","Bollinger %B","mean_reversion","swing","(close-lower)/(upper-lower)","close"),
("mean_reversion.rsi_oversold","RSI oversold recovery","mean_reversion","swing","RSI crosses back above oversold threshold","close"),
("mean_reversion.rsi_overbought","RSI overbought reversal","mean_reversion","swing","RSI crosses back below overbought threshold","close"),
("mean_reversion.zscore","Rolling Z-score reversal","mean_reversion","swing","(price-rolling_mean)/rolling_std","close"),
("mean_reversion.ma_deviation","Moving-average deviation","mean_reversion","swing","Percentage deviation from rolling mean","close"),
("mean_reversion.vwap","VWAP reversion","mean_reversion","intraday","Session price deviation from VWAP and re-entry","high,low,close,volume,session"),
("mean_reversion.rsi2","RSI-2 reversal","mean_reversion","swing","2-period RSI extreme and recovery","close"),
("mean_reversion.connors_rsi","Connors RSI","mean_reversion","swing","Composite RSI(price, streak, percentile rank)","close"),
("mean_reversion.williams_r","Williams %R","mean_reversion","swing","-100*(highest_high-close)/(high-low range)","high,low,close"),
("mean_reversion.cci","CCI reversal","mean_reversion","swing","(typical_price-SMA)/(0.015*MAD)","high,low,close"),
("mean_reversion.keltner","Keltner channel reversion","mean_reversion","swing","Price excursion and return inside EMA/ATR channel","high,low,close"),
("volatility.bollinger_squeeze","Bollinger Squeeze","volatility","swing","Bollinger bandwidth falls to rolling low percentile","close"),
("volatility.ttm_squeeze","TTM Squeeze","volatility","swing","Bollinger bands contract inside Keltner channel","high,low,close"),
("volatility.atr_expansion","ATR expansion","volatility","swing","ATR14 / rolling ATR baseline rises above threshold","high,low,close"),
("volatility.atr_contraction","ATR contraction","volatility","swing","ATR14 / rolling ATR baseline falls below threshold","high,low,close"),
("volatility.historical_breakout","Historical volatility breakout","volatility","swing","Rolling stdev(log returns) crosses threshold","close"),
("volatility.chaikin","Chaikin volatility","volatility","swing","ROC of EMA(high-low)","high,low"),
("volatility.adjusted_momentum","Volatility-adjusted momentum","volatility","positional","Return divided by ATR or realized volatility","high,low,close"),
("volatility.parkinson","Parkinson volatility","volatility","positional","sqrt(mean(log(high/low)^2)/(4*ln(2)))","high,low"),
("volatility.garman_klass","Garman-Klass volatility","volatility","positional","OHLC range-based variance estimator","open,high,low,close"),
("volatility.regime","Volatility regime switching","volatility","positional","Rolling volatility percentile/regime classification","close"),
("volume.relative","Relative volume","volume","swing","Current volume / prior-window average volume","volume"),
("breakout.volume_confirmed","Volume-confirmed breakout","volume","swing","Donchian breakout plus relative volume threshold","high,low,close,volume"),
("volume.obv_trend","OBV trend","volume","swing","OBV slope or moving-average alignment","close,volume"),
("volume.obv_divergence","OBV divergence","volume","swing","Price and OBV pivot directions diverge","high,low,close,volume"),
("volume.chaikin_money_flow","Chaikin Money Flow","volume","swing","Sum(money-flow multiplier*volume)/sum(volume)","high,low,close,volume"),
("volume.accumulation_distribution","Accumulation/Distribution","volume","swing","Cumulative money-flow volume","high,low,close,volume"),
("volume.mfi","Money Flow Index","volume","swing","Positive/negative typical-price money flow ratio","high,low,close,volume"),
("volume.force_index","Force Index","volume","swing","Price change * volume, optionally smoothed","close,volume"),
("volume.ease_of_movement","Ease of Movement","volume","swing","Midpoint change * range / volume","high,low,volume"),
("volume.delivery_percent","Delivery percentage","volume","positional","Deliverable quantity / traded quantity","delivery_qty,traded_qty"),
("price_action.bullish_engulfing","Bullish engulfing","price_action","swing","Bull body engulfs prior bear body","open,close"),
("price_action.bearish_engulfing","Bearish engulfing","price_action","swing","Bear body engulfs prior bull body","open,close"),
("price_action.morning_star","Morning star","price_action","swing","Three-candle bearish-to-bullish reversal structure","open,high,low,close"),
("price_action.evening_star","Evening star","price_action","swing","Three-candle bullish-to-bearish reversal structure","open,high,low,close"),
("price_action.hammer","Hammer","price_action","swing","Long lower wick relative to body near support","open,high,low,close"),
("price_action.shooting_star","Shooting star","price_action","swing","Long upper wick relative to body near resistance","open,high,low,close"),
("price_action.three_white_soldiers","Three white soldiers","price_action","swing","Three consecutive strong bullish candles","open,high,low,close"),
("price_action.three_black_crows","Three black crows","price_action","swing","Three consecutive strong bearish candles","open,high,low,close"),
("price_action.pin_bar","Pin bar","price_action","swing","Wick/body ratio and close-location test","open,high,low,close"),
("price_action.inside_bar","Inside bar","price_action","swing","Current high/low inside previous range","high,low"),
("price_action.outside_bar","Outside bar","price_action","swing","Current range engulfs previous range","high,low"),
("price_action.break_retest","Support/resistance break-retest","price_action","swing","Break level then confirmed retest/hold","high,low,close"),
("intraday.session_vwap_cross","Session VWAP cross","intraday","intraday","Close crosses session-reset HLC3 VWAP","high,low,close,volume,session"),
("intraday.vwap_reclaim","VWAP reclaim","intraday","intraday","Price moves from below to above session VWAP","high,low,close,volume,session"),
("intraday.vwap_rejection","VWAP rejection","intraday","intraday","Price tests VWAP and closes back below/above","high,low,close,volume,session"),
("intraday.gap_continuation","Opening gap continuation","intraday","intraday","Opening gap plus trend and participation confirmation","open,close,volume,session"),
("intraday.gap_fill","Gap fill","intraday","intraday","Intraday move closes prior-close opening gap","open,high,low,close,session"),
("intraday.first_hour_breakout","First-hour breakout","intraday","intraday","Break completed first-hour high/low","timestamp,high,low,close,session"),
("intraday.time_of_day_rvol","Time-of-day relative volume","intraday","intraday","Current interval volume / same-time historical baseline","timestamp,volume,session"),
("intraday.value_area_breakout","Value-area breakout","intraday","intraday","Break value-area high/low from volume profile","price,volume_profile"),
("intraday.cpr","Central Pivot Range","intraday","intraday","CPR width, pivot and breakout levels","prior_high,prior_low,prior_close"),
("intraday.orb_vwap","ORB plus VWAP","intraday","intraday","Opening range break confirmed by VWAP side","timestamp,high,low,close,volume,session"),
("relative_strength.nifty","Nifty relative strength","relative_strength","positional","Stock period return minus Nifty period return","close,benchmark_close"),
("relative_strength.sector","Sector relative strength","relative_strength","positional","Stock return relative to sector index","close,sector_close"),
("relative_strength.sector_rotation","Sector rotation","relative_strength","positional","Cross-sector momentum rank and change in rank","sector_returns"),
("relative_strength.industry","Industry momentum","relative_strength","positional","Equal/weighted constituent return aggregation","constituent_returns"),
("relative_strength.cross_sectional","Cross-sectional momentum","relative_strength","positional","Rank eligible universe by trailing return","close"),
("relative_strength.52w_proximity","52-week high proximity","relative_strength","positional","Close / prior 252-session high","high,close"),
("relative_strength.rs_line_breakout","Relative-strength line breakout","relative_strength","positional","Stock/benchmark ratio breaks its rolling high","close,benchmark_close"),
("relative_strength.breadth","Breadth-confirmed breakout","relative_strength","positional","Stock breakout plus market advance/decline breadth","high,low,close,universe_returns"),
("relative_strength.benchmark_regime","Benchmark regime filter","relative_strength","positional","Benchmark close vs long-term moving average","benchmark_close"),
("relative_strength.multi_factor","Multi-factor momentum","relative_strength","positional","Weighted 1/3/6/12-month cross-sectional ranks","close"),
("fundamental.value","Value investing","fundamental","investment","Point-in-time P/E, P/B and EV/EBITDA ranks","fundamentals"),
("fundamental.quality","Quality investing","fundamental","investment","ROE, ROIC, margin and accrual quality","fundamentals"),
("fundamental.growth","Growth investing","fundamental","investment","Sales/EPS growth and acceleration","fundamentals"),
("fundamental.garp","GARP","fundamental","investment","Growth relative to valuation multiple","fundamentals"),
("fundamental.piotroski","Piotroski F-score","fundamental","investment","Nine binary profitability/leverage/efficiency tests","fundamentals"),
("fundamental.magic_formula","Magic Formula","fundamental","investment","EBIT/EV and return-on-capital ranks","fundamentals"),
("fundamental.dividend_yield","Dividend yield","fundamental","investment","Trailing/forward dividend per share / price","fundamentals"),
("fundamental.earnings_momentum","Earnings momentum","fundamental","investment","Point-in-time EPS estimate/reported growth revisions","fundamentals"),
("fundamental.low_leverage","Low leverage","fundamental","investment","Debt/equity and interest-coverage thresholds","fundamentals"),
("fundamental.cashflow_quality","Operating cash-flow quality","fundamental","investment","Cash flow from operations / net income","fundamentals"),
("stat_arb.pairs","Pairs trading","stat_arb","swing","Spread between hedged related securities","synchronized_close"),
("stat_arb.cointegration","Cointegration pairs","stat_arb","swing","Cointegrated residual spread and stationarity tests","synchronized_close"),
("stat_arb.market_neutral","Market-neutral basket","stat_arb","positional","Long/short factor exposure constrained near zero","returns,factor_exposures"),
("stat_arb.beta_neutral","Beta-neutral trading","stat_arb","swing","Hedge ratio from rolling market beta","close,benchmark_close"),
("stat_arb.residual_momentum","Residual momentum","stat_arb","positional","Momentum of factor-model residual returns","returns,factor_returns"),
("stat_arb.spread_zscore","Spread Z-score","stat_arb","swing","Hedged spread deviation / rolling spread SD","synchronized_close"),
("portfolio.risk_parity","Risk parity","portfolio","investment","Weights target equal risk contribution","returns,covariance"),
("portfolio.minimum_variance","Minimum variance","portfolio","investment","Minimize w'Σw subject to constraints","returns,covariance"),
("portfolio.maximum_diversification","Maximum diversification","portfolio","investment","Maximize weighted volatility / portfolio volatility","returns,covariance"),
("portfolio.volatility_target","Volatility targeting","portfolio","investment","Scale exposure to target realized volatility","portfolio_returns"),
("portfolio.atr_sizing","ATR position sizing","portfolio","swing","Quantity = risk budget / (ATR * stop multiple)","capital,atr,price"),
("portfolio.trend_portfolio","Diversified trend portfolio","portfolio","investment","Cross-asset trend signals with volatility risk scaling","returns,trend_signals,covariance"),
]

_IMPLEMENTED = {
    "trend.sma_crossover", "trend.ema_alignment", "momentum.rsi_regime",
    "breakout.donchian", "breakout.volume_confirmed",
    "mean_reversion.bollinger_reentry", "intraday.opening_range",
    "intraday.session_vwap_cross",
}
_DESCRIPTIONS = {
    "trend.sma_crossover": "Fast/slow SMA cross; currently implemented as a research prototype.",
    "trend.ema_alignment": "Fast/slow EMA alignment; currently implemented as a research prototype.",
    "momentum.rsi_regime": "RSI regime context; current implementation reports overbought/oversold, not a standalone entry.",
    "breakout.donchian": "Close-confirmed breakout beyond the prior N-bar channel.",
    "breakout.volume_confirmed": "Prior-channel breakout confirmed by relative volume.",
    "mean_reversion.bollinger_reentry": "Close re-enters a previously breached Bollinger band.",
    "intraday.opening_range": "Breakout after configured completed opening bars.",
    "intraday.session_vwap_cross": "Close crosses session-anchored cumulative HLC3 VWAP.",
}

def all_strategy_definitions() -> tuple[StrategyDefinition, ...]:
    definitions = []
    for strategy_id, name, family, horizon, formula, fields in _ROWS:
        use_case, benefit = _FAMILY[family]
        definitions.append(StrategyDefinition(
            strategy_id=strategy_id,
            name=name,
            family=family,
            horizon=horizon,
            formula=formula,
            use_case=use_case,
            benefit=benefit,
            required_fields=tuple(fields.split(",")),
            execution_status="IMPLEMENTED" if strategy_id in _IMPLEMENTED else "CATALOG_ONLY",
        ))
    return tuple(definitions)

def strategy_catalogue_payload() -> list[dict[str, object]]:
    return [asdict(item) for item in all_strategy_definitions()]
