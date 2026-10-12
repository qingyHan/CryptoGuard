package com.crypto.api.repository;

import com.crypto.common.entity.KlineData;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.ClickHouseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import com.zaxxer.hikari.HikariDataSource;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * ClickHouseRepository 集成测试
 *
 * <p>使用 Testcontainers 启动真实 ClickHouse 实例进行测试，
 * 验证 SQL 查询和 RowMapper 与 ClickHouse 实际行为一致。
 *
 * <p>标记为 "integration" Tag，CI 中可选择性跳过。
 */
@Testcontainers(disabledWithoutDocker = true)
@Tag("integration")
@DisplayName("ClickHouseRepository Integration Tests")
@SuppressWarnings({"deprecation"})
class ClickHouseRepositoryIntegrationTest {

    private static final DateTimeFormatter DATE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    @Container
        static final ClickHouseContainer CLICKHOUSE = new ClickHouseContainer("clickhouse/clickhouse-server:23.8");

    private ClickHouseRepository repository;
    private JdbcTemplate jdbcTemplate;
    private HikariDataSource dataSource;

    @BeforeEach
    void setUp() {
        HikariDataSource ds = new HikariDataSource();
        dataSource = ds;
        ds.setJdbcUrl(CLICKHOUSE.getJdbcUrl());
        ds.setDriverClassName("com.clickhouse.jdbc.ClickHouseDriver");
        ds.setUsername(CLICKHOUSE.getUsername());
        ds.setPassword(CLICKHOUSE.getPassword());
        ds.setMaximumPoolSize(2);

        jdbcTemplate = new JdbcTemplate(ds);
        repository = new ClickHouseRepository(jdbcTemplate);

        // Create tables
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS kline_data (
                symbol String,
                `interval` String,
                open_time DateTime,
                close_time DateTime,
                open Decimal(18, 8),
                high Decimal(18, 8),
                low Decimal(18, 8),
                close Decimal(18, 8),
                volume Decimal(18, 8),
                quote_volume Decimal(20, 8),
                trades UInt32,
                insert_time DateTime DEFAULT now()
            ) ENGINE = MergeTree()
            ORDER BY (symbol, `interval`, open_time)
            """);

        // Clear data
        jdbcTemplate.execute("TRUNCATE TABLE IF EXISTS kline_data");
    }

    @AfterEach
    void closeDataSource() {
        if (dataSource != null) dataSource.close();
    }

    private void insertKline(String symbol, String interval,
                             String openTime, String closeTime,
                             double open, double high, double low, double close,
                             double volume) {
        jdbcTemplate.update(
                "INSERT INTO kline_data (symbol, `interval`, open_time, close_time, " +
                        "open, high, low, close, volume, quote_volume, trades) VALUES (?,?,?,?,?,?,?,?,?,?,?)",
                symbol, interval, openTime, closeTime,
                BigDecimal.valueOf(open), BigDecimal.valueOf(high),
                BigDecimal.valueOf(low), BigDecimal.valueOf(close),
                BigDecimal.valueOf(volume), BigDecimal.valueOf(volume * close), 100);
    }

    private void insertRecentKline(String symbol, int minutesAgo,
                                   double open, double high, double low, double close,
                                   double volume) {
        LocalDateTime openTime = LocalDateTime.now().minusMinutes(minutesAgo);
        LocalDateTime closeTime = openTime.plusMinutes(1);
        insertKline(
                symbol,
                "1m",
                openTime.format(DATE_TIME_FORMATTER),
                closeTime.format(DATE_TIME_FORMATTER),
                open,
                high,
                low,
                close,
                volume);
    }

    @Test
    @DisplayName("queryKlineData returns correct rows ordered by open_time DESC")
    void queryKlineData_returnsOrderedRows() {
        insertKline("BTC-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", "2025-01-01 00:01:00", "2025-01-01 00:02:00",
                100500, 102000, 100000, 101500, 12.0);
        insertKline("ETH-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                3500, 3550, 3480, 3520, 50.0);

        List<KlineData> result = repository.queryKlineData("BTC-USDT", "1m", null, null, 10);

        assertEquals(2, result.size(), "Should return exactly 2 BTC-USDT rows");
        // DESC order: latest first
        assertTrue(result.get(0).getCloseTime().isAfter(result.get(1).getCloseTime())
                || result.get(0).getCloseTime().isEqual(result.get(1).getCloseTime()));
        assertEquals("BTC-USDT", result.get(0).getSymbol());
    }

    @Test
    @DisplayName("queryKlineData filters by time range")
    void queryKlineData_filtersTimeRange() {
        insertKline("BTC-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", "2025-01-01 01:00:00", "2025-01-01 01:01:00",
                100500, 102000, 100000, 101500, 12.0);

        LocalDateTime start = LocalDateTime.of(2025, 1, 1, 0, 30, 0);
        LocalDateTime end = LocalDateTime.of(2025, 1, 1, 2, 0, 0);

        List<KlineData> result = repository.queryKlineData("BTC-USDT", "1m", start, end, null);
        assertEquals(1, result.size(), "Should return only row after 00:30");
    }

    @Test
    @DisplayName("queryLatestKline returns single latest row")
    void queryLatestKline_returnsSingleLatest() {
        insertKline("BTC-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", "2025-01-01 00:01:00", "2025-01-01 00:02:00",
                100500, 102000, 100000, 101500, 12.0);

        KlineData latest = repository.queryLatestKline("BTC-USDT", "1m");
        assertNotNull(latest);
        assertEquals(0, latest.getClose().compareTo(new BigDecimal("101500.00000000")));
    }

    @Test
    @DisplayName("queryLatestKline returns null for missing symbol")
    void queryLatestKline_returnsNullForMissing() {
        KlineData result = repository.queryLatestKline("NONEXIST-USDT", "1m");
        assertNull(result);
    }

    @Test
    @DisplayName("querySymbolList returns distinct symbols")
    void querySymbolList_returnsDistinct() {
        insertKline("BTC-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", "2025-01-01 00:01:00", "2025-01-01 00:02:00",
                100500, 102000, 100000, 101500, 12.0);
        insertKline("ETH-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                3500, 3550, 3480, 3520, 50.0);

        List<String> symbols = repository.querySymbolList();
        assertTrue(symbols.size() >= 2, "Should have at least BTC-USDT and ETH-USDT");
        assertTrue(symbols.contains("BTC-USDT"));
        assertTrue(symbols.contains("ETH-USDT"));
    }

    @Test
    @DisplayName("countKlineData returns total row count")
    void countKlineData_returnsCount() {
        insertKline("BTC-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                100000, 101000, 99500, 100500, 10.5);
        insertKline("ETH-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                3500, 3550, 3480, 3520, 50.0);

        Long count = repository.countKlineData();
        assertEquals(2L, count);
    }

    @Test
    @DisplayName("countKlineBySymbol returns correct per-symbol count")
    void countKlineBySymbol_returnsCorrectCount() {
        insertKline("BTC-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", "2025-01-01 00:01:00", "2025-01-01 00:02:00",
                100500, 102000, 100000, 101500, 12.0);
        insertKline("ETH-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                3500, 3550, 3480, 3520, 50.0);

        Long btcCount = repository.countKlineBySymbol("BTC-USDT");
        Long ethCount = repository.countKlineBySymbol("ETH-USDT");

        assertEquals(2L, btcCount);
        assertEquals(1L, ethCount);
    }

    @Test
    @DisplayName("normalizeSymbol converts BTCUSDT to BTC-USDT correctly")
    void queryKlineData_normalizesConcatenatedSymbol() {
        insertKline("BTC-USDT", "1m", "2025-01-01 00:00:00", "2025-01-01 00:01:00",
                100000, 101000, 99500, 100500, 10.5);

        // Query with BTCUSDT (no hyphen) — repository should normalize
        List<KlineData> result = repository.queryKlineData("BTCUSDT", "1m", null, null, 10);
        assertEquals(1, result.size(), "normalizeSymbol should convert BTCUSDT -> BTC-USDT");
    }

    @Test
    @DisplayName("KlineData RowMapper maps all fields correctly")
    void rowMapper_mapsAllFields() {
        insertKline("BTC-USDT", "1m", "2025-01-01 12:00:00", "2025-01-01 12:01:00",
                100000, 101000, 99500, 100500, 10.5);

        KlineData kline = repository.queryLatestKline("BTC-USDT", "1m");
        assertNotNull(kline);
        assertEquals("BTC-USDT", kline.getSymbol());
        assertEquals("1m", kline.getInterval());
        assertNotNull(kline.getOpenTime());
        assertNotNull(kline.getCloseTime());
        assertTrue(kline.getOpen().compareTo(BigDecimal.ZERO) > 0);
        assertTrue(kline.getHigh().compareTo(kline.getLow()) >= 0);
        assertTrue(kline.getVolume().compareTo(BigDecimal.ZERO) > 0);
    }

    @Test
    @DisplayName("query24hStatisticsBatch returns grouped rows for recent symbols")
    void query24hStatisticsBatch_returnsGroupedRows() {
        insertRecentKline("BTC-USDT", 4, 60000, 61000, 59500, 60500, 12.5);
        insertRecentKline("BTC-USDT", 2, 60500, 62000, 60400, 61800, 15.0);
        insertRecentKline("ETH-USDT", 3, 3000, 3150, 2980, 3100, 55.0);

        Map<String, Map<String, Object>> result = repository.query24hStatisticsBatch(List.of("BTC-USDT", "ETH-USDT"));

        assertEquals(2, result.size());
        assertTrue(result.containsKey("BTC-USDT"));
        assertTrue(result.containsKey("ETH-USDT"));
        assertEquals(0, ((BigDecimal) result.get("BTC-USDT").get("high_24h")).compareTo(new BigDecimal("62000.00000000")));
        assertEquals(0, ((BigDecimal) result.get("ETH-USDT").get("low_24h")).compareTo(new BigDecimal("2980.00000000")));
    }

    @Test
    @DisplayName("getOpenPriceBeforeBatch returns earliest recent open per symbol")
    void getOpenPriceBeforeBatch_returnsEarliestRecentOpen() {
        insertRecentKline("BTC-USDT", 4, 60000, 61000, 59500, 60500, 12.5);
        insertRecentKline("BTC-USDT", 1, 60500, 62000, 60400, 61800, 15.0);
        insertRecentKline("ETH-USDT", 3, 3000, 3150, 2980, 3100, 55.0);

        Map<String, BigDecimal> result = repository.getOpenPriceBeforeBatch(List.of("BTC-USDT", "ETH-USDT"), 5);

        assertEquals(2, result.size());
        assertEquals(0, result.get("BTC-USDT").compareTo(new BigDecimal("60000.00000000")));
        assertEquals(0, result.get("ETH-USDT").compareTo(new BigDecimal("3000.00000000")));
    }

    @Test
    @DisplayName("queryLatestKlinesBatch returns latest row per symbol")
    void queryLatestKlinesBatch_returnsLatestRowPerSymbol() {
        insertRecentKline("BTC-USDT", 4, 60000, 61000, 59500, 60500, 12.5);
        insertRecentKline("BTC-USDT", 1, 60500, 62000, 60400, 61800, 15.0);
        insertRecentKline("ETH-USDT", 3, 3000, 3150, 2980, 3100, 55.0);
        insertRecentKline("ETH-USDT", 1, 3100, 3200, 3090, 3180, 61.0);

        Map<String, KlineData> result = repository.queryLatestKlinesBatch(List.of("BTC-USDT", "ETH-USDT"), "1m");

        assertEquals(2, result.size());
        assertEquals(0, result.get("BTC-USDT").getClose().compareTo(new BigDecimal("61800.00000000")));
        assertEquals(0, result.get("ETH-USDT").getClose().compareTo(new BigDecimal("3180.00000000")));
    }

    @Test
    void canonicalBatchUsesLatestVersionWithoutLegacyFallback() throws Exception {
        // 使用实际建表合同，严格模式保证 canonical 查询失败不会被旧表兜底掩盖。
        String schema = Files.readString(Path.of("..", "docker", "clickhouse", "init", "schema-00-layered.sql"));
        int start = schema.indexOf("CREATE TABLE IF NOT EXISTS dws_kline_1m (");
        jdbcTemplate.execute(schema.substring(start, schema.indexOf(';', start) + 1));
        jdbcTemplate.execute("TRUNCATE TABLE dws_kline_1m");
        jdbcTemplate.execute("""
            INSERT INTO dws_kline_1m
            (std_symbol, open_time, close_time, open, high, low, close, volume, quote_volume, trades, version)
            VALUES
            ('BTC-USDT', now()-60, now(), 100, 110, 90, 101, 10, 1010, 10, 1),
            ('BTC-USDT', now()-60, now(), 100, 120, 90, 115, 20, 2300, 20, 2),
            ('BTC-USDT', now()-120, now()-60, 99, 101, 98, 100, 30, 3000, 30, 9),
            ('ETH-USDT', now()-60, now(), 50, 60, 40, 55, 40, 2200, 40, 1)
            """);
        ClickHouseKlineRepository strict = new ClickHouseKlineRepository(jdbcTemplate, true);
        Map<String, KlineData> rows = strict.queryLatestCanonicalKlinesBatch(
                List.of("ETHUSDT", "BTCUSDT", "UNKNOWN-USDT"), "1m");
        assertEquals(List.of("ETH-USDT", "BTC-USDT"), List.copyOf(rows.keySet()));
        KlineData btc = rows.get("BTC-USDT");
        assertEquals(0, new BigDecimal("115").compareTo(btc.getClose()));
        assertEquals(0, new BigDecimal("20").compareTo(btc.getVolume()));
        assertEquals(20, btc.getTrades());
        assertEquals("1m", btc.getInterval());
        assertEquals(btc.getCloseTime(), btc.getInsertTime());
        assertEquals(2, strict.queryCanonicalKlineData("BTC-USDT", "1m", null, null, 10).size());
        assertEquals(0, strict.queryLatestCanonicalKline("BTC-USDT", "1m").getClose().compareTo(btc.getClose()));
    }
}
