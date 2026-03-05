package com.crypto.api.service;

import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * ClickHouse schema bootstrap for existing volumes.
 * Ensures required ODS/DWD/DWS/ADS tables exist when API starts.
 */
@Slf4j
@Service
public class ClickHouseSchemaInitializer {

    private final JdbcTemplate clickHouseJdbcTemplate;

    public ClickHouseSchemaInitializer(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    @PostConstruct
    @SuppressWarnings("null")
    public void ensureTables() {
        List<String> ddls = List.of(
                "CREATE TABLE IF NOT EXISTS ods_trade_raw (" +
                        "exchange String, " +
                        "source_symbol String, " +
                        "std_symbol String, " +
                        "event_time DateTime, " +
                        "ingest_time DateTime, " +
                        "trade_id String, " +
                        "side String, " +
                        "price Decimal(18, 8), " +
                        "qty Decimal(18, 8), " +
                        "quote_qty Decimal(20, 8), " +
                        "latency_ms UInt32, " +
                        "dq_score Decimal(5, 4), " +
                        "raw_json String" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMMDD(event_time) " +
                        "ORDER BY (std_symbol, event_time) " +
                        "TTL event_time + INTERVAL 30 DAY",
                "CREATE TABLE IF NOT EXISTS dwd_trade_norm (" +
                        "exchange String, " +
                        "source_symbol String, " +
                        "std_symbol String, " +
                        "event_time DateTime, " +
                        "ingest_time DateTime, " +
                        "trade_id String, " +
                        "side String, " +
                        "price Decimal(18, 8), " +
                        "qty Decimal(18, 8), " +
                        "quote_qty Decimal(20, 8), " +
                        "latency_ms UInt32, " +
                        "dq_score Decimal(5, 4)" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMMDD(event_time) " +
                        "ORDER BY (std_symbol, event_time) " +
                        "TTL event_time + INTERVAL 60 DAY",
                "CREATE TABLE IF NOT EXISTS dws_fused_ticker_1s (" +
                        "std_symbol String, " +
                        "fused_price Decimal(18, 8), " +
                        "source_prices Map(String, Decimal(18, 8)), " +
                        "source_weights Map(String, Decimal(10, 6)), " +
                        "confidence Decimal(5, 4), " +
                        "ts DateTime" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMMDD(ts) " +
                        "ORDER BY (std_symbol, ts) " +
                        "TTL ts + INTERVAL 30 DAY",
                "CREATE TABLE IF NOT EXISTS dws_kline_1m (" +
                        "std_symbol String, " +
                        "open_time DateTime, " +
                        "close_time DateTime, " +
                        "open Decimal(18, 8), " +
                        "high Decimal(18, 8), " +
                        "low Decimal(18, 8), " +
                        "close Decimal(18, 8), " +
                        "volume Decimal(18, 8), " +
                        "quote_volume Decimal(20, 8), " +
                        "trades UInt32" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMM(open_time) " +
                        "ORDER BY (std_symbol, open_time) " +
                        "TTL open_time + INTERVAL 90 DAY",
                "CREATE TABLE IF NOT EXISTS ads_feature_snapshot_1m (" +
                        "std_symbol String, " +
                        "ts DateTime, " +
                        "rsi Decimal(10, 4), " +
                        "macd Decimal(10, 6), " +
                        "vol Decimal(18, 8), " +
                        "trend String" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMMDD(ts) " +
                        "ORDER BY (std_symbol, ts) " +
                        "TTL ts + INTERVAL 180 DAY",
                "CREATE TABLE IF NOT EXISTS ads_model_signal_1m (" +
                        "std_symbol String, " +
                        "ts DateTime, " +
                        "model_name String, " +
                        "signal String, " +
                        "score Decimal(8, 6)" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMMDD(ts) " +
                        "ORDER BY (std_symbol, ts) " +
                        "TTL ts + INTERVAL 180 DAY",
                "CREATE TABLE IF NOT EXISTS ads_model_drift_1h (" +
                        "std_symbol String, " +
                        "ts DateTime, " +
                        "model_name String, " +
                        "drift_score Decimal(8, 6), " +
                        "rsi_shift Decimal(8, 6), " +
                        "macd_shift Decimal(8, 6), " +
                        "vol_shift Decimal(8, 6), " +
                        "status String" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMMDD(ts) " +
                        "ORDER BY (std_symbol, ts) " +
                        "TTL ts + INTERVAL 180 DAY",
                "CREATE TABLE IF NOT EXISTS ads_dq_metrics_1m (" +
                        "ts DateTime, " +
                        "avg_score Decimal(6, 4), " +
                        "missing_rate Decimal(8, 6), " +
                        "outlier_rate Decimal(8, 6), " +
                        "coverage Decimal(8, 6), " +
                        "total_events UInt64, " +
                        "outliers UInt64" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMMDD(ts) " +
                        "ORDER BY ts " +
                        "TTL ts + INTERVAL 90 DAY",
                "CREATE TABLE IF NOT EXISTS ads_source_health_1m (" +
                        "ts DateTime, " +
                        "global_coverage Decimal(8, 6), " +
                        "healthy_symbols UInt32, " +
                        "degraded_symbols UInt32, " +
                        "active_symbols UInt32, " +
                        "tracked_symbols UInt32, " +
                        "source_okx_active UInt32, " +
                        "source_binance_active UInt32, " +
                        "source_bybit_active UInt32, " +
                        "status String" +
                        ") ENGINE = MergeTree() " +
                        "PARTITION BY toYYYYMMDD(ts) " +
                        "ORDER BY ts " +
                        "TTL ts + INTERVAL 90 DAY");

        int successCount = 0;
        for (String ddl : ddls) {
            try {
                clickHouseJdbcTemplate.execute(ddl); // NOSONAR ddl is non-null from List
                successCount++;
            } catch (Exception ex) {
                log.warn("ClickHouse ensure table failed: {}", ex.getMessage());
            }
        }
        log.info("ClickHouse schema initializer finished: {}/{} statements applied", successCount, ddls.size());
    }
}
