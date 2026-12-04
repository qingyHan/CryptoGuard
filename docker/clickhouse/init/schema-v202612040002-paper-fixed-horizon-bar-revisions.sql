-- 模拟盘固定窗口回放按整根分钟线版本取胜，避免入场和结算的多个物理版本组合成重复后验。
CREATE OR REPLACE VIEW ads_paper_trading_fixed_horizon_outcome_1m AS
WITH canonical_bars AS (
    SELECT std_symbol, open_time, close, low, high
    FROM dws_kline_1m FINAL
)
SELECT
    base.tenant_id,
    base.decision_trace_id,
    base.symbol,
    base.account_id,
    base.feed_mode,
    base.signal,
    base.signal_source,
    base.strategy_type,
    base.timeframe,
    base.horizon_minutes,
    base.decision_trigger_ts_ms,
    base.entry_time,
    base.exit_time,
    base.entry_price,
    base.exit_price,
    base.return_bps,
    multiIf(
        base.signal = 'BUY',
        base.return_bps,
        base.signal = 'SELL',
        -base.return_bps,
        base.signal = 'HOLD',
        -abs(base.return_bps),
        0.0
    ) AS aligned_return_bps,
    multiIf(
        base.signal = 'BUY',
        round(greatest(base.entry_price - base.path_low, 0.0) / base.entry_price * 10000, 4),
        base.signal = 'SELL',
        round(greatest(base.path_high - base.entry_price, 0.0) / base.entry_price * 10000, 4),
        base.signal = 'HOLD',
        round(greatest(abs(base.path_high - base.entry_price), abs(base.entry_price - base.path_low)) / base.entry_price * 10000, 4),
        0.0
    ) AS max_adverse_excursion_bps,
    multiIf(
        base.signal = 'BUY' AND base.return_bps > 0,
        'HIT',
        base.signal = 'BUY' AND base.return_bps < 0,
        'MISS',
        base.signal = 'SELL' AND base.return_bps < 0,
        'HIT',
        base.signal = 'SELL' AND base.return_bps > 0,
        'MISS',
        base.signal = 'HOLD' AND base.return_bps = 0,
        'HIT',
        base.signal = 'HOLD',
        'MISS',
        'NEUTRAL'
    ) AS outcome_label,
    'FIXED_HORIZON' AS outcome_mode,
    'MAX_ADVERSE_EXCURSION' AS risk_metric_type,
    'DERIVED' AS outcome_provenance,
    base.exit_time + INTERVAL 1 MINUTE AS evaluated_at
FROM (
    SELECT
        signal.tenant_id,
        signal.decision_trace_id,
        signal.symbol,
        signal.account_id,
        signal.feed_mode,
        signal.signal,
        signal.signal_source,
        signal.strategy_type,
        signal.timeframe,
        1 AS horizon_minutes,
        signal.decision_trigger_ts_ms,
        entry.open_time AS entry_time,
        exit.open_time AS exit_time,
        toFloat64(entry.close) AS entry_price,
        toFloat64(exit.close) AS exit_price,
        least(toFloat64(entry.low), toFloat64(exit.low)) AS path_low,
        greatest(toFloat64(entry.high), toFloat64(exit.high)) AS path_high,
        round((toFloat64(exit.close) - toFloat64(entry.close)) / toFloat64(entry.close) * 10000, 4) AS return_bps
    FROM ads_decision_trace_event signal
    INNER JOIN canonical_bars entry
        ON entry.std_symbol = signal.symbol
        AND entry.open_time = toDateTime(intDiv(signal.last_bar_ts_ms, 1000))
    INNER JOIN canonical_bars exit
        ON exit.std_symbol = signal.symbol
        AND exit.open_time = entry.open_time + INTERVAL 1 MINUTE
    WHERE signal.decision_source = 'PAPER_TRADING'
      AND signal.event_role = 'SUGGESTION'
      AND signal.feed_mode = 'REALTIME'
      AND signal.data_source = 'REALTIME_KLINE'
      AND signal.last_bar_ts_ms IS NOT NULL
      AND modulo(signal.last_bar_ts_ms, 60000) = 0
      AND signal.timeframe = '1m'
      AND signal.signal IN ('BUY', 'SELL', 'HOLD')
      AND entry.close > 0
      AND exit.close > 0
) base;
