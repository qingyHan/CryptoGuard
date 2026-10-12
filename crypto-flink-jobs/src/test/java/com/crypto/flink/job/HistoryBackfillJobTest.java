package com.crypto.flink.job;

import org.apache.flink.types.Row;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HistoryBackfillJobTest {

    @Test
    void insertSqlShouldTargetCanonicalSchemas() {
        assertEquals(
                "INSERT INTO dws_kline_1m (std_symbol, open_time, close_time, open, high, low, close, volume, quote_volume, trades, version) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                HistoryBackfillJob.INSERT_DWS_SQL);
        assertEquals(
                "INSERT INTO ads_feature_snapshot_1m (std_symbol, ts, rsi, macd, vol, trend) VALUES (?,?,?,?,?,?)",
                HistoryBackfillJob.INSERT_ADS_SQL);
    }

    @Test
    void odsQueryShouldRejectUnsafeSymbolLiteral() {
        assertThrows(IllegalArgumentException.class,
                () -> HistoryBackfillJob.buildOdsQuery("BTC-USDT' OR '1'='1", 1));
    }

    @Test
    void toDwsInsertShouldNormalizeSymbolAndUseCanonicalFields() {
        Timestamp openTime = Timestamp.valueOf("2026-04-16 10:00:00");
        Timestamp closeTime = Timestamp.valueOf("2026-04-16 10:00:59");
        Row row = Row.of(
                "BTCUSDT",
                "1m",
                openTime,
                closeTime,
                new BigDecimal("100.1"),
                new BigDecimal("101.2"),
                new BigDecimal("99.8"),
                new BigDecimal("100.9"),
                new BigDecimal("12.3456789"),
                new BigDecimal("1234.5678901"),
                42);

        HistoryBackfillJob.DwsKlineInsert insert = HistoryBackfillJob.toDwsInsert(row);

        assertNotNull(insert);
        assertEquals("BTC-USDT", insert.stdSymbol());
        assertEquals(openTime, insert.openTime());
        assertEquals(closeTime, insert.closeTime());
        assertEquals(new BigDecimal("12.34567890"), insert.volume());
        assertEquals(new BigDecimal("1234.56789010"), insert.quoteVolume());
        assertEquals(42, insert.trades());
    }

    @Test
    void toAdsInsertShouldReuseSharedFeatureSnapshotLogic() {
        List<BigDecimal> closes = new ArrayList<>();
        for (int i = 0; i < 32; i++) {
            closes.add(new BigDecimal(100 + i));
        }
        Timestamp openTime = Timestamp.valueOf("2026-04-16 10:31:00");
        Row row = Row.of(
                "BTCUSDT",
                "1m",
                openTime,
                Timestamp.valueOf("2026-04-16 10:31:59"),
                new BigDecimal("131"),
                new BigDecimal("132"),
                new BigDecimal("130"),
                new BigDecimal("131"),
                new BigDecimal("88.123456789"),
                new BigDecimal("11500.12345678"));

        HistoryBackfillJob.AdsFeatureInsert insert = HistoryBackfillJob.toAdsInsert(row, closes);

        assertNotNull(insert);
        assertEquals("BTC-USDT", insert.stdSymbol());
        assertEquals(openTime, insert.ts());
        assertEquals(new BigDecimal("88.12345679"), insert.vol());
        assertTrue(insert.rsi().compareTo(new BigDecimal("50")) > 0);
        assertTrue(insert.macd().compareTo(BigDecimal.ZERO) > 0);
        assertEquals("UP", insert.trend());
    }
}
