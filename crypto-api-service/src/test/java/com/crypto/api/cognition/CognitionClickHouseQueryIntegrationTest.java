package com.crypto.api.cognition;

import com.crypto.cognition.cep.CepRuleDryRunService;
import com.crypto.api.cognition.outbound.ClickHouseCepHistoryReader;
import com.crypto.cognition.sandbox.CounterfactualReplayService;
import com.crypto.common.utils.DateTimeUtil;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.ClickHouseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CEP 历史事实出口与反事实查询在部署同版本 ClickHouse 上的回归测试。
 *
 * <p>FR-01：这两个查询曾把 {@link java.sql.Timestamp} 直接绑定到占位符，ClickHouse JDBC 把它展开为
 * 未加引号的字面量，服务端报语法错误，接口返回 500。Mock JdbcTemplate 的单元测试无法发现这一点。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
@Tag("integration")
@DisplayName("Cognition ClickHouse queries (FR-01)")
@SuppressWarnings({"deprecation"})
class CognitionClickHouseQueryIntegrationTest {

    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final String CEP_RULE = """
            {"schemaVersion":2,"ruleName":"t","symbol":"BTC-USDT","interval":"1m",
             "steps":[{"patternName":"current","conditions":[
               {"conditionType":"PRICE_ABOVE","operator":"GREATER_THAN","value":"120"}]}]}
            """;

    @Container
    static final ClickHouseContainer CLICKHOUSE = new ReviewClickHouseContainer();

    /** 旧版容器库不设置镜像账户；显式联通临时账户，保留 24.11 的网络认证。 */
    private static final class ReviewClickHouseContainer extends ClickHouseContainer {
        private static final String TEST_USER = "cep_review";
        private final String testPassword = java.util.UUID.randomUUID().toString();

        private ReviewClickHouseContainer() {
            super("clickhouse/clickhouse-server:24.11");
            withEnv("CLICKHOUSE_USER", TEST_USER);
            withEnv("CLICKHOUSE_PASSWORD", testPassword);
        }

        @Override
        public String getUsername() {
            return TEST_USER;
        }

        @Override
        public String getPassword() {
            return testPassword;
        }
    }

    private HikariDataSource dataSource;
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void setUp() {
        dataSource = new HikariDataSource();
        dataSource.setJdbcUrl(CLICKHOUSE.getJdbcUrl());
        dataSource.setDriverClassName("com.clickhouse.jdbc.ClickHouseDriver");
        dataSource.setUsername(CLICKHOUSE.getUsername());
        dataSource.setPassword(CLICKHOUSE.getPassword());
        dataSource.setMaximumPoolSize(2);
        jdbcTemplate = new JdbcTemplate(dataSource);

        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS dws_kline_1m (
                std_symbol String,
                open_time DateTime,
                close_time DateTime,
                open Decimal(18, 8),
                high Decimal(18, 8),
                low Decimal(18, 8),
                close Decimal(18, 8),
                volume Decimal(28, 8),
                version UInt64
            ) ENGINE = ReplacingMergeTree(version)
            ORDER BY (std_symbol, open_time)
            """);
        jdbcTemplate.execute("""
            CREATE TABLE IF NOT EXISTS dwd_onchain_transfer_norm (
                tx_hash String,
                log_index UInt32,
                std_symbol String,
                block_time DateTime,
                amount_usd Decimal(24, 8),
                updated_at DateTime DEFAULT now()
            ) ENGINE = ReplacingMergeTree(updated_at)
            ORDER BY (std_symbol, block_time, tx_hash, log_index)
            """);
        jdbcTemplate.execute("TRUNCATE TABLE IF EXISTS dws_kline_1m");
        jdbcTemplate.execute("TRUNCATE TABLE IF EXISTS dwd_onchain_transfer_norm");
    }

    @AfterEach
    void tearDown() {
        if (dataSource != null) {
            dataSource.close();
        }
    }

    private void insertKline(LocalDateTime openTime, double close) {
        jdbcTemplate.update(
                "INSERT INTO dws_kline_1m (std_symbol, open_time, close_time, open, high, low, close, volume, version)"
                        + " VALUES (?,?,?,?,?,?,?,?,?)",
                "BTC-USDT", openTime.format(DATE_TIME), openTime.plusMinutes(1).format(DATE_TIME),
                BigDecimal.valueOf(close), BigDecimal.valueOf(close), BigDecimal.valueOf(close),
                BigDecimal.valueOf(close), BigDecimal.TEN, 1L);
    }

    @Test
    @DisplayName("CEP 试运行能在真实 ClickHouse 上按时间范围读出 K 线并命中")
    void dryRunQueriesRealClickHouse() {
        CepRuleDryRunService service = new CepRuleDryRunService(new ClickHouseCepHistoryReader(jdbcTemplate));
        var empty = service.dryRun(CEP_RULE);
        assertEquals(CepRuleDryRunService.ReplayStatus.INSUFFICIENT_DATA, empty.getStatus());
        org.junit.jupiter.api.Assertions.assertNull(empty.getTriggerFrequencyPerDay());
        LocalDateTime base = DateTimeUtil.nowUtc().truncatedTo(ChronoUnit.MINUTES).minusHours(2);
        insertKline(base, 100);
        insertKline(base.plusMinutes(1), 150);
        // 范围外的数据不应被读入：确认时间条件真的生效，而不是把条件吞掉
        insertKline(DateTimeUtil.nowUtc().minusDays(40), 150);

        CepRuleDryRunService.CepDryRunResult result = service.dryRun(CEP_RULE);

        assertEquals(2, result.getSampleBars());
        assertEquals(1, result.getTotalTriggers());
        assertEquals(2, service.dryRun(CEP_RULE.replace("\"120\"", "\"99.999999999999999999\"")).getTotalTriggers());
        jdbcTemplate.execute("DROP TABLE dws_kline_1m");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> service.dryRun(CEP_RULE));
    }

    @Test
    void cepUsesLatestWholeVersionBeforeMergeAndExcludesFormingBars() {
        LocalDateTime base = DateTimeUtil.nowUtc().truncatedTo(ChronoUnit.MINUTES).minusHours(2);
        jdbcTemplate.execute("SYSTEM STOP MERGES dws_kline_1m");
        try {
            insertKline(base, 150);
            jdbcTemplate.update("INSERT INTO dws_kline_1m VALUES (?,?,?,?,?,?,?,?,?)",
                    "BTC-USDT", base.format(DATE_TIME), base.plusMinutes(1).format(DATE_TIME),
                    BigDecimal.valueOf(100), BigDecimal.valueOf(100), BigDecimal.valueOf(100), BigDecimal.valueOf(100), BigDecimal.TEN, 2L);
            insertKline(base.plusMinutes(1), 150);
            insertKline(DateTimeUtil.nowUtc().truncatedTo(ChronoUnit.MINUTES), 999);
            assertEquals(4, jdbcTemplate.queryForObject("SELECT count() FROM dws_kline_1m", Integer.class));
            var result = new CepRuleDryRunService(new ClickHouseCepHistoryReader(jdbcTemplate)).dryRun(CEP_RULE);
            assertEquals(2, result.getSampleBars());
            assertEquals(1, result.getTotalTriggers());
            assertEquals(base.plusMinutes(2).format(DATE_TIME), result.getMatchedTimes().getFirst());
        } finally {
            jdbcTemplate.execute("SYSTEM START MERGES dws_kline_1m");
        }
    }

    @Test
    @DisplayName("反事实回放能在真实 ClickHouse 上读取链上转账与 K 线")
    void replayQueriesRealClickHouse() {
        LocalDateTime target = DateTimeUtil.nowUtc().truncatedTo(ChronoUnit.MINUTES).minusHours(3);
        for (int i = -30; i <= 30; i++) {
            insertKline(target.plusMinutes(i), 100 + i * 0.1);
        }
        jdbcTemplate.update(
                "INSERT INTO dwd_onchain_transfer_norm (tx_hash, log_index, std_symbol, block_time, amount_usd)"
                        + " VALUES (?,?,?,?,?)",
                "0xabc", 0, "BTC-USDT", target.format(DATE_TIME), new BigDecimal("20000000"));

        CounterfactualReplayService service = new CounterfactualReplayService(jdbcTemplate);
        CounterfactualReplayService.ReplayResult result =
                service.replay("BTC-USDT", target.format(DATE_TIME), "0xabc");

        assertEquals(20_000_000d, result.getExcludedVolumeUsd(), 0.001);
        assertEquals(61, result.getTimestamps().size());
        assertEquals(target.format(DATE_TIME), result.getTimestamps().get(30), "K 线时间必须按 UTC 读回");
        assertTrue(result.getCounterfactualPrices().getLast() < result.getRealPrices().getLast());
    }

    @Test
    @DisplayName("回放找不到指定转账是输入问题，不是服务器错误")
    void replayWithUnknownTransferIsRejectedAsBadInput() {
        LocalDateTime target = DateTimeUtil.nowUtc().truncatedTo(ChronoUnit.MINUTES).minusHours(3);
        insertKline(target, 100);

        CounterfactualReplayService service = new CounterfactualReplayService(jdbcTemplate);

        IllegalArgumentException error = assertThrows(IllegalArgumentException.class,
                () -> service.replay("BTC-USDT", target.format(DATE_TIME), "0xnot-there"));
        assertTrue(error.getMessage().contains("excluded transfer"));
    }

    @Test
    @DisplayName("N-17 非 UTC 的 JVM 上，JdbcTimes 读出的仍是库里的 UTC 时间")
    void utcTimesSurviveANonUtcJvm() {
        java.util.TimeZone original = java.util.TimeZone.getDefault();
        java.util.TimeZone.setDefault(java.util.TimeZone.getTimeZone("Asia/Shanghai"));
        try {
            jdbcTemplate.execute("CREATE TABLE IF NOT EXISTS n17_times (id UInt8, ts DateTime) ENGINE = MergeTree ORDER BY id");
            jdbcTemplate.execute("TRUNCATE TABLE n17_times");
            jdbcTemplate.execute("INSERT INTO n17_times VALUES (1, toDateTime('2026-11-04 08:00:00', 'UTC'))");

            LocalDateTime byName = jdbcTemplate.queryForObject("SELECT ts FROM n17_times WHERE id = 1",
                    (rs, row) -> com.crypto.api.support.JdbcTimes.utcDateTime(rs, "ts"));
            LocalDateTime byIndex = jdbcTemplate.queryForObject("SELECT ts FROM n17_times WHERE id = 1",
                    (rs, row) -> com.crypto.api.support.JdbcTimes.utcDateTime(rs, 1));
            Long millis = jdbcTemplate.queryForObject("SELECT ts FROM n17_times WHERE id = 1",
                    (rs, row) -> com.crypto.api.support.JdbcTimes.utcEpochMillis(rs, "ts"));

            assertEquals(LocalDateTime.of(2026, 11, 4, 8, 0), byName);
            assertEquals(LocalDateTime.of(2026, 11, 4, 8, 0), byIndex);
            assertEquals(java.time.Instant.parse("2026-11-04T08:00:00Z").toEpochMilli(), millis);
            org.junit.jupiter.api.Assertions.assertNull(jdbcTemplate.queryForObject(
                    "SELECT CAST(NULL AS Nullable(DateTime))",
                    (rs, row) -> com.crypto.api.support.JdbcTimes.utcDateTime(rs, 1)));
        } finally {
            java.util.TimeZone.setDefault(original);
        }
    }
}
