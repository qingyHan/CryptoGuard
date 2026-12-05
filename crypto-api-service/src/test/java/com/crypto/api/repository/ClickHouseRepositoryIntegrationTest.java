package com.crypto.api.repository;

import com.crypto.api.cognition.impl.KlineSourceImpl;
import com.crypto.api.cognition.impl.ModelPredictionSourceImpl;
import com.crypto.api.cognition.outbound.ClickHouseReportArchive;
import com.crypto.api.cognition.outbound.JdbcNarrativeReportStore;
import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ModelDecisionRecord;
import com.crypto.api.dto.ModelSignalOutcomeRecord;
import com.crypto.api.dto.ModelSignalRecord;
import com.crypto.api.service.AlertService;
import com.crypto.api.service.AnalysisService;
import com.crypto.api.service.LiveFeaturePolicy;
import com.crypto.api.service.kpi.PaperTradingKpiQuery;
import com.crypto.api.service.risk.RiskConfigService;
import com.crypto.cognition.caselib.CaseLibraryService;
import com.crypto.cognition.caselib.FeatureVectorizer;
import com.crypto.cognition.caselib.PgvectorClient;
import com.crypto.cognition.caselib.model.CaseAnchor;
import com.crypto.cognition.caselib.model.CaseRecord;
import com.crypto.cognition.caselib.model.CaseOutcome;
import com.crypto.cognition.config.CognitionProperties;
import com.crypto.cognition.evidence.model.CaseReader;
import com.crypto.cognition.evidence.model.CaseReference;
import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.port.outbound.CognitionRequestBudget;
import com.crypto.cognition.report.NarrativeReportResult;
import com.crypto.cognition.report.NarrativeReportType;
import com.crypto.common.analytics.TechnicalFeatureSnapshot;
import com.crypto.common.constants.MarketDataTables;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.model.ExposedPort;
import com.github.dockerjava.api.model.PortBinding;
import com.github.dockerjava.api.model.Ports;
import com.zaxxer.hikari.HikariDataSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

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
    static final GenericContainer<?> CLICKHOUSE = new GenericContainer<>(DockerImageName.parse("clickhouse/clickhouse-server:24.11"))
            .withExposedPorts(8123)
            .withEnv("CLICKHOUSE_DB", "read_contract")
            .withEnv("CLICKHOUSE_USER", "default")
            .withEnv("CLICKHOUSE_PASSWORD", "synthetic-verification-only")
            .withLabel("cryptoguard.purpose", "disposable-read-contract-verification")
            .withCopyFileToContainer(MountableFile.forClasspathResource("clickhouse/verification-limits.xml"),
                    "/etc/clickhouse-server/config.d/verification-limits.xml")
            .withCopyFileToContainer(MountableFile.forClasspathResource("clickhouse/verification-profile.xml"),
                    "/etc/clickhouse-server/users.d/verification-profile.xml")
            .withCreateContainerCmdModifier(command -> command.getHostConfig()
                    .withMemory(512L * 1024 * 1024).withNanoCPUs(1_500_000_000L)
                    .withPortBindings(new PortBinding(Ports.Binding.bindIpAndPort("127.0.0.1", 0), new ExposedPort(8123))))
            .waitingFor(Wait.forHttp("/ping").forStatusCode(200));

    @BeforeAll
    static void createProductionSchema() throws Exception {
        Class.forName("com.clickhouse.jdbc.ClickHouseDriver");
        var resources = new org.springframework.core.io.support.PathMatchingResourcePatternResolver()
                .getResources("classpath*:db/clickhouse/schema-*.sql");
        java.util.TreeMap<String, org.springframework.core.io.Resource> migrations = new java.util.TreeMap<>();
        for (var resource : resources) {
            String filename = java.util.Objects.requireNonNull(resource.getFilename());
            var previous = migrations.putIfAbsent(filename, resource);
            if (previous != null) assertEquals(previous.getContentAsString(StandardCharsets.UTF_8),
                    resource.getContentAsString(StandardCharsets.UTF_8), "Duplicate migration resources must agree");
        }
        assertTrue(migrations.containsKey("schema-v202612010001-market-data-revisions.sql"));
        assertTrue(migrations.containsKey("schema-v202612050001-model-decision-publication.sql"));
        for (var resource : migrations.values()) {
            var result = CLICKHOUSE.execInContainer("clickhouse-client", "--database", "read_contract",
                    "--user", "default", "--password", "synthetic-verification-only", "--multiquery", "--query",
                    resource.getContentAsString(StandardCharsets.UTF_8));
            assertEquals(0, result.getExitCode(), resource.getFilename() + ": " + result.getStderr());
        }
    }

    private final LocalDateTime fixtureMidnight = DateTimeUtil.nowUtc().toLocalDate().minusDays(1).atStartOfDay();
    private long fixtureRevision;

    private String fixtureStamp(int hour, int minute) {
        return fixtureMidnight.plusHours(hour).plusMinutes(minute).format(DATE_TIME_FORMATTER);
    }

    private ClickHouseRepository repository;
    private JdbcTemplate jdbcTemplate;
    private HikariDataSource dataSource;
    private ClickHouseMonitoringTrends monitoringTrends;

    @BeforeEach
    void setUp() {
        HikariDataSource ds = new HikariDataSource();
        dataSource = ds;
        ds.setJdbcUrl("jdbc:clickhouse://" + CLICKHOUSE.getHost() + ":" + CLICKHOUSE.getMappedPort(8123)
                + "/read_contract?serverTimezone=UTC");
        ds.setDriverClassName("com.clickhouse.jdbc.ClickHouseDriver");
        ds.setUsername("default");
        ds.setPassword("synthetic-verification-only");
        ds.setMaximumPoolSize(2);

        jdbcTemplate = new JdbcTemplate(ds);
        monitoringTrends = new ClickHouseMonitoringTrends(jdbcTemplate, ds.getMaximumPoolSize(), Duration.ofSeconds(10));
        repository = new ClickHouseRepository(jdbcTemplate, monitoringTrends);

        fixtureRevision = 0;
        for (String table : jdbcTemplate.queryForList(
                "SELECT name FROM system.tables WHERE database = currentDatabase() AND engine NOT IN ('View', 'MaterializedView')",
                String.class)) {
            jdbcTemplate.execute("TRUNCATE TABLE `" + table.replace("`", "``") + "`");
        }
    }

    @AfterEach
    void closeDataSource() {
        if (monitoringTrends != null) monitoringTrends.close();
        if (dataSource != null) dataSource.close();
    }

    @Test
    void narrativeReportStorageKeepsAudienceWindowCoverageAndAggregationQualification() {
        new com.crypto.api.service.ClickHouseSchemaInitializer(jdbcTemplate).validateSchema();
        var end = DateTimeUtil.nowUtc().withNano(123_000_000);
        var report = NarrativeReportResult.builder().reportId("synthetic-scoped-report")
                .reader(new CaseReader(3, 7, true)).reportType(NarrativeReportType.DAILY)
                .windowStart(end.minusDays(1)).windowEnd(end).generatedAt(end)
                .alertCount(200).truncated(true).aggregationMode(NarrativeReportResult.AggregationMode.DETERMINISTIC_FALLBACK)
                .title("Scoped report").content("Only visible synthetic facts").summary("Aggregation unavailable")
                .severityDistributionJson("{\"CRITICAL\":0,\"HIGH\":200}").build();
        var mapper = new ObjectMapper();
        try (var archive = new ClickHouseReportArchive(dataSource.getJdbcUrl(), dataSource.getUsername(),
                dataSource.getPassword(), mapper)) {
            var store = new JdbcNarrativeReportStore(mock(JdbcTemplate.class), mock(AlertRecordMapper.class),
                    mapper, archive);
            store.save(report, CognitionRequestBudget.start(Duration.ofSeconds(5)));
        }
        var stored = jdbcTemplate.queryForMap("SELECT tenant_id,user_id,tenant_admin,alert_count,truncated,aggregation_mode, "
                + "toString(window_start,'UTC') AS window_start,toString(window_end,'UTC') AS window_end "
                + "FROM cog_narrative_reports WHERE report_id=?", report.getReportId());
        assertEquals(3, ((Number) stored.get("tenant_id")).longValue());
        assertEquals(7, ((Number) stored.get("user_id")).longValue());
        assertEquals(1, ((Number) stored.get("tenant_admin")).intValue());
        assertEquals(200, ((Number) stored.get("alert_count")).intValue());
        assertEquals(1, ((Number) stored.get("truncated")).intValue());
        assertEquals("DETERMINISTIC_FALLBACK", stored.get("aggregation_mode"));
        assertEquals(end.minusDays(1).format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")), stored.get("window_start"));
        assertEquals(end.format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")), stored.get("window_end"));
    }

    private void insertKline(String symbol, String interval,
                             String openTime, String closeTime,
                             double open, double high, double low, double close,
                             double volume) {
        jdbcTemplate.update(
                "INSERT INTO kline_data (symbol, `interval`, open_time, close_time, " +
                        "open, high, low, close, volume, quote_volume, trades, version) VALUES (?,?,?,?,?,?,?,?,?,?,?,?)",
                symbol, interval, openTime, closeTime,
                BigDecimal.valueOf(open), BigDecimal.valueOf(high),
                BigDecimal.valueOf(low), BigDecimal.valueOf(close),
                BigDecimal.valueOf(volume), BigDecimal.valueOf(volume * close), 100, ++fixtureRevision);
    }

    private void insertRecentKline(String symbol, int minutesAgo,
                                   double open, double high, double low, double close,
                                   double volume) {
        LocalDateTime openTime = DateTimeUtil.nowUtc().minusMinutes(minutesAgo);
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
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 1), fixtureStamp(0, 2),
                100500, 102000, 100000, 101500, 12.0);
        insertKline("ETH-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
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
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", fixtureStamp(1, 0), fixtureStamp(1, 1),
                100500, 102000, 100000, 101500, 12.0);

        LocalDateTime start = fixtureMidnight.plusMinutes(30);
        LocalDateTime end = fixtureMidnight.plusHours(2);

        List<KlineData> result = repository.queryKlineData("BTC-USDT", "1m", start, end, null);
        assertEquals(1, result.size(), "Should return only row after 00:30");
    }

    @Test
    @DisplayName("queryLatestKline returns single latest row")
    void queryLatestKline_returnsSingleLatest() {
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 1), fixtureStamp(0, 2),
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
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 1), fixtureStamp(0, 2),
                100500, 102000, 100000, 101500, 12.0);
        insertKline("ETH-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                3500, 3550, 3480, 3520, 50.0);

        List<String> symbols = repository.querySymbolList();
        assertTrue(symbols.size() >= 2, "Should have at least BTC-USDT and ETH-USDT");
        assertTrue(symbols.contains("BTC-USDT"));
        assertTrue(symbols.contains("ETH-USDT"));
    }

    @Test
    @DisplayName("countKlineData returns total row count")
    void countKlineData_returnsCount() {
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                100000, 101000, 99500, 100500, 10.5);
        insertKline("ETH-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                3500, 3550, 3480, 3520, 50.0);

        Long count = repository.countKlineData();
        assertEquals(2L, count);
    }

    @Test
    @DisplayName("countKlineBySymbol returns correct per-symbol count")
    void countKlineBySymbol_returnsCorrectCount() {
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                100000, 101000, 99500, 100500, 10.5);
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 1), fixtureStamp(0, 2),
                100500, 102000, 100000, 101500, 12.0);
        insertKline("ETH-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                3500, 3550, 3480, 3520, 50.0);

        Long btcCount = repository.countKlineBySymbol("BTC-USDT");
        Long ethCount = repository.countKlineBySymbol("ETH-USDT");

        assertEquals(2L, btcCount);
        assertEquals(1L, ethCount);
    }

    @Test
    @DisplayName("normalizeSymbol converts BTCUSDT to BTC-USDT correctly")
    void queryKlineData_normalizesConcatenatedSymbol() {
        insertKline("BTC-USDT", "1m", fixtureStamp(0, 0), fixtureStamp(0, 1),
                100000, 101000, 99500, 100500, 10.5);

        // Query with BTCUSDT (no hyphen) — repository should normalize
        List<KlineData> result = repository.queryKlineData("BTCUSDT", "1m", null, null, 10);
        assertEquals(1, result.size(), "normalizeSymbol should convert BTCUSDT -> BTC-USDT");
    }

    @Test
    @DisplayName("KlineData RowMapper maps all fields correctly")
    void rowMapper_mapsAllFields() {
        insertKline("BTC-USDT", "1m", fixtureStamp(12, 0), fixtureStamp(12, 1),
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
    void compatibilityReadsUseOneWinningBarPerOpenTime() {
        String early = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(12).format(DATE_TIME_FORMATTER);
        String late = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(6).format(DATE_TIME_FORMATTER);
        jdbcTemplate.execute("""
                INSERT INTO kline_data
                (symbol, interval, open_time, close_time, open, high, low, close, volume, quote_volume, trades, insert_time, version)
                SETTINGS optimize_on_insert = 0
                SELECT 'BTC-USDT', '1m', bar_time, bar_time + INTERVAL 1 MINUTE,
                       open, high, low, close, volume, volume * close, 10, bar_time + (180 - revision), revision
                FROM values('bar_time DateTime, open UInt16, high UInt16, low UInt16, close UInt16,
                             volume UInt16, revision UInt16',
                            ('%s', 99, 199, 90, 101, 100, 60),
                            ('%s', 100, 104, 99, 103, 10, 120),
                            ('%s', 103, 200, 80, 105, 200, 60),
                            ('%s', 104, 109, 103, 107, 20, 120))
                """.formatted(early, early, late, late));

        assertEquals(4L, jdbcTemplate.queryForObject("SELECT count() FROM kline_data", Long.class));
        var bars = repository.queryKlineData("BTC-USDT", "1m", null, null, 2);
        assertEquals(List.of(107, 103), bars.stream().map(bar -> bar.getClose().intValue()).toList());
        assertEquals(107, repository.queryLatestKline("BTC-USDT", "1m").getClose().intValue());
        assertEquals(107, repository.queryLatestKlinesBatch(List.of("BTC-USDT"), "1m")
                .get("BTC-USDT").getClose().intValue());
        assertEquals(103, repository.queryKlineByTimeOffset("BTC-USDT", "1m", 10).getClose().intValue());
        assertEquals(100, repository.getOpenPriceBefore("BTC-USDT", 20).intValue());
        assertEquals(100, repository.getOpenPriceBeforeBatch(List.of("BTC-USDT"), 20)
                .get("BTC-USDT").intValue());
        for (var statistics : List.of(repository.query24hStatistics("BTC-USDT"),
                repository.query24hStatisticsBatch(List.of("BTC-USDT")).get("BTC-USDT"))) {
            assertEquals(2, ((Number) statistics.get("kline_count")).intValue());
            assertEquals(30, ((Number) statistics.get("volume_24h")).intValue());
            assertEquals(109, ((Number) statistics.get("high_24h")).intValue());
            assertEquals(99, ((Number) statistics.get("low_24h")).intValue());
        }
    }

    @Test
    void canonicalBatchUsesLatestVersionWithoutLegacyFallback() throws Exception {
        // 使用实际建表合同；canonical 查询不得从旧表替补另一份事实。
        createProductionTable("dws_kline_1m");
        jdbcTemplate.execute("TRUNCATE TABLE dws_kline_1m");
        jdbcTemplate.execute("""
            INSERT INTO dws_kline_1m
            (std_symbol, open_time, close_time, open, high, low, close, volume, quote_volume, trades, version, source_times, source_revisions)
            VALUES
            ('BTC-USDT', now()-60, now(), 100, 110, 90, 101, 10, 1010, 10, 1, [toInt64(toUnixTimestamp(now()-60))*1000], [1]),
            ('BTC-USDT', now()-60, now(), 100, 120, 90, 115, 20, 2300, 20, 2, [toInt64(toUnixTimestamp(now()-60))*1000], [2]),
            ('BTC-USDT', now()-120, now()-60, 99, 101, 98, 100, 30, 3000, 30, 9, [toInt64(toUnixTimestamp(now()-120))*1000], [9]),
            ('ETH-USDT', now()-60, now(), 50, 60, 40, 55, 40, 2200, 40, 1, [toInt64(toUnixTimestamp(now()-60))*1000], [1])
            """);
        ClickHouseKlineRepository canonical = new ClickHouseKlineRepository(jdbcTemplate);
        Map<String, KlineData> rows = canonical.queryLatestCanonicalKlinesBatch(
                List.of("ETHUSDT", "BTCUSDT", "UNKNOWN-USDT"), "1m");
        assertEquals(List.of("ETH-USDT", "BTC-USDT"), List.copyOf(rows.keySet()));
        KlineData btc = rows.get("BTC-USDT");
        assertEquals(0, new BigDecimal("115").compareTo(btc.getClose()));
        assertEquals(0, new BigDecimal("20").compareTo(btc.getVolume()));
        assertEquals(20, btc.getTrades());
        assertEquals("1m", btc.getInterval());
        assertEquals(btc.getCloseTime(), btc.getInsertTime());
        assertEquals(2, canonical.queryCanonicalKlineData("BTC-USDT", "1m", null, null, 10).size());
        assertEquals(0, canonical.queryLatestCanonicalKline("BTC-USDT", "1m").getClose().compareTo(btc.getClose()));
    }

    @Test
    void paperFixedHorizonUsesOneWinningRevisionPerMinute() {
        String entryTime = fixtureStamp(0, 1);
        String exitTime = fixtureStamp(0, 2);
        jdbcTemplate.execute("SYSTEM STOP MERGES dws_kline_1m");
        try {
            insertPaperOutcomeBar(entryTime, exitTime, 125, 115, 130, 10);
            insertPaperOutcomeBar(exitTime, fixtureStamp(0, 3), 112.5, 100, 114, 20);
            insertPaperOutcomeBar(entryTime, exitTime, 100, 90, 120, 7);
            insertPaperOutcomeBar(exitTime, fixtureStamp(0, 3), 150, 80, 160, 19);
            assertEquals(4, jdbcTemplate.queryForObject("SELECT count() FROM dws_kline_1m", Integer.class));

            long entryMs = fixtureMidnight.plusMinutes(1).toInstant(ZoneOffset.UTC).toEpochMilli();
            String facts = """
                    {"decisionTraceId":"paper-revision","accountId":"account-a","signal":"BUY",
                     "feedMode":"REALTIME","dataSource":"REALTIME_KLINE","interval":"1m","lastBarTimestamp":%d}
                    """.formatted(entryMs);
            jdbcTemplate.update("""
                    INSERT INTO cog_kpi_event (event_type, alert_id, symbol, extra_json, event_origin, tenant_id)
                    VALUES ('paper_trading_signal', '', 'BTC-USDT', ?, 'SERVER', 7)
                    """, facts);

            var kpi = new PaperTradingKpiQuery(jdbcTemplate).query(7, "BTC-USDT", null, null, null, "1m", "account-a");
            assertEquals(1L, kpi.getPaperTradingFixedHorizonOutcomeCount());
            assertEquals(0d, kpi.getPaperTradingFixedHorizonHitRate());
            assertEquals(-1000d, kpi.getPaperTradingFixedHorizonAvgAlignedReturnBps());
            assertEquals(2000d, kpi.getPaperTradingFixedHorizonAvgMaeBps());
            assertEquals("MISS", jdbcTemplate.queryForObject("""
                    SELECT outcome_label
                    FROM ads_decision_quality_horizon_fact
                    WHERE tenant_id = 7 AND decision_trace_id = 'paper-revision' AND outcome_horizon_minutes = 1
                    """, String.class));
        } finally {
            jdbcTemplate.execute("SYSTEM START MERGES dws_kline_1m");
        }
    }

    private void insertPaperOutcomeBar(String openTime, String closeTime, double close, double low, double high,
                                       long version) {
        jdbcTemplate.update("""
                INSERT INTO dws_kline_1m (std_symbol, open_time, close_time, open, high, low, close, volume,
                                         quote_volume, trades, source_times, source_revisions, version)
                VALUES ('BTC-USDT', ?, ?, ?, ?, ?, ?, 1, 1, 1, [1], [1], ?)
                """, openTime, closeTime, BigDecimal.valueOf(close), BigDecimal.valueOf(high),
                BigDecimal.valueOf(low), BigDecimal.valueOf(close), version);
    }

    @Test
    void sourceTrendUsesTheWinningMinuteBeforeApplyingTheLimit() throws Exception {
        createProductionTable("ads_source_health_1m");
        jdbcTemplate.execute("TRUNCATE TABLE ads_source_health_1m");
        jdbcTemplate.execute("SYSTEM STOP MERGES ads_source_health_1m");
        try {
            String time = LocalDateTime.now(ZoneOffset.UTC).withNano(0).minusMinutes(1).format(DATE_TIME_FORMATTER);
            jdbcTemplate.execute("""
                    INSERT INTO ads_source_health_1m (ts, global_coverage, status)
                    SETTINGS optimize_on_insert = 0 VALUES
                    ('%s', 1.0, 'HEALTHY'), ('%s', 0.5, 'DEGRADED')
                    """.formatted(time, time));
            assertEquals(2L, jdbcTemplate.queryForObject("SELECT count() FROM ads_source_health_1m", Long.class));

            List<Map<String, Object>> rows = repository.querySourceHealthMetrics(10);

            assertEquals(1, rows.size());
            assertEquals(0.5d, ((Number) rows.getFirst().get("global_coverage")).doubleValue());
            assertEquals("DEGRADED", rows.getFirst().get("status"));
        } finally {
            jdbcTemplate.execute("SYSTEM START MERGES ads_source_health_1m");
        }
    }

    @Test
    void suspectThresholdAndAggregatesUseTheWinningRevision() throws Exception {
        createProductionTable("ads_dq_suspect_events");
        jdbcTemplate.execute("TRUNCATE TABLE ads_dq_suspect_events");
        jdbcTemplate.execute("SYSTEM STOP MERGES ads_dq_suspect_events");
        try {
            LocalDateTime time = LocalDateTime.now(ZoneOffset.UTC).withNano(0).minusMinutes(5);
            String stamp = time.format(DATE_TIME_FORMATTER);
            jdbcTemplate.execute("""
                    INSERT INTO ads_dq_suspect_events (event_id, timestamp, symbol, suspect_source, deviation_sigma, created_at)
                    SETTINGS optimize_on_insert = 0 VALUES
                    ('revised', '%s', 'BTC-USDT', 'binance', 10, '%s'),
                    ('revised', '%s', 'BTC-USDT', 'binance', 1, '%s'),
                    ('current', '%s', 'BTC-USDT', 'binance', 4, '%s')
                    """.formatted(stamp, stamp, stamp, time.plusSeconds(1).format(DATE_TIME_FORMATTER), stamp, stamp));
            assertEquals(3L, jdbcTemplate.queryForObject("SELECT count() FROM ads_dq_suspect_events", Long.class));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT value FROM system.settings WHERE name = 'optimize_move_to_prewhere_if_final'", Integer.class));

            List<Map<String, Object>> events = repository.querySuspectEvents("BTC-USDT", "binance", 3, 24, 10);
            Map<String, Object> summary = repository.querySuspectSummary("BTC-USDT", "binance", 3, 24);
            List<Map<String, Object>> sources = repository.querySuspectSourceSummary("BTC-USDT", 3, 24, 10);

            assertEquals(List.of("current"), events.stream().map(row -> row.get("event_id")).toList());
            assertEquals(1L, ((Number) summary.get("total_events")).longValue());
            assertEquals(4.0d, ((Number) summary.get("avg_deviation_sigma")).doubleValue());
            assertEquals(1, sources.size());
            assertEquals(1L, ((Number) sources.getFirst().get("event_count")).longValue());
            assertEquals(4.0d, ((Number) sources.getFirst().get("avg_deviation_sigma")).doubleValue());
            Map<String, Object> empty = repository.querySuspectSummary("BTC-USDT", "binance", 20, 24);
            assertEquals(0L, ((Number) empty.get("total_events")).longValue());
            assertNull(empty.get("latest_event_at"));
            assertNull(empty.get("avg_deviation_sigma"));
        } finally {
            jdbcTemplate.execute("SYSTEM START MERGES ads_dq_suspect_events");
        }
    }

    @Test
    void modelAndOnChainReadsUseWinningVersionsBeforeLimitingOrAggregating() throws Exception {
        for (String table : List.of("ads_feature_snapshot_1m", "ads_signal_outcome_eval_1m",
                "ads_model_signal_active_1m", "ads_onchain_exchange_flow_1h")) {
            createProductionTable(table);
        }
        LocalDateTime ts = LocalDateTime.now(ZoneOffset.UTC).withNano(0).minusMinutes(10);
        String time = ts.format(DATE_TIME_FORMATTER);
        var bars = featureBars("BTC-USDT", "1m", ts, 1);
        var initial = com.crypto.common.analytics.TechnicalFeatureSnapshotFactory.build(bars, "1m", 120,
                "technical-1m", ts.plusMinutes(1)).snapshot().orElseThrow();
        var last = bars.getLast();
        bars.set(bars.size() - 1, last.toBuilder().high(BigDecimal.valueOf(200)).close(BigDecimal.valueOf(200))
                .sourceVersion(999L).sourceRevisions(Map.of(DateTimeUtil.utcDateTimeToTimestamp(last.getOpenTime()), 999L)).build());
        var correction = com.crypto.common.analytics.TechnicalFeatureSnapshotFactory.build(bars, "1m", 120,
                "technical-1m", ts.plusMinutes(2)).snapshot().orElseThrow();
        FeatureModelRepository models = new FeatureModelRepository(jdbcTemplate);
        models.insertFeatureSnapshots(List.of(correction, initial));
        jdbcTemplate.execute("""
                INSERT INTO ads_signal_outcome_eval_1m
                (std_symbol, signal_ts, model_name, signal, horizon_minutes, evaluated_at,
                 aligned_return_bps, outcome, model_version, feature_version)
                SETTINGS optimize_on_insert = 0
                VALUES ('BTC-USDT', '%s', 'rule', 'BUY', 5, '%s', 10, 'HIT', 'v1', 'technical-1m'),
                       ('BTC-USDT', '%s', 'rule', 'SELL', 5, '%s', -20, 'MISS', 'v1', 'technical-1m')
                """.formatted(time, time, time, ts.plusSeconds(1).format(DATE_TIME_FORMATTER)));
        jdbcTemplate.execute("""
                INSERT INTO ads_model_signal_active_1m (std_symbol, ts, model_name, model_version, feature_version)
                VALUES ('BTC-USDT', '%s', 'rule', 'v1', 'technical-1m')
                """.formatted(time));
        jdbcTemplate.execute("""
                INSERT INTO ads_onchain_exchange_flow_1h (std_symbol, window_start, netflow_usd, updated_at)
                SETTINGS optimize_on_insert = 0
                VALUES ('BTC-USDT', '%s', 100, '%s'),
                       ('BTC-USDT', '%s', 150, '%s')
                """.formatted(time, time, time, ts.plusSeconds(1).format(DATE_TIME_FORMATTER)));

        for (String table : List.of("ads_feature_snapshot_1m", "ads_signal_outcome_eval_1m",
                "ads_onchain_exchange_flow_1h")) {
            assertEquals(2L, jdbcTemplate.queryForObject("SELECT count() FROM " + table, Long.class), table);
        }
        var latestRows = models.queryLatestFeatureSnapshots(List.of("BTC-USDT"));
        assertEquals(1, latestRows.size());
        var latest = latestRows.getFirst();
        assertEquals(0, correction.rsi().compareTo((BigDecimal) latest.get("rsi")));
        assertEquals(0, correction.macdRatio().compareTo((BigDecimal) latest.get("macd_ratio")));
        var snapshots = models.queryFeatureSnapshots(List.of("BTC-USDT"), ts, ts.plusMinutes(1));
        assertEquals(1, snapshots.size());
        assertEquals(0, correction.rsi().compareTo((BigDecimal) snapshots.getFirst().get("rsi")));
        var outcomes = models.querySignalOutcomeEvaluations("BTC-USDT", "rule", 5, 10);
        assertEquals(1, outcomes.size());
        assertEquals("MISS", outcomes.getFirst().get("outcome"));
        var activeOutcomes = models.queryActiveSignalOutcomeEvaluations("BTC-USDT", 5, 10);
        assertEquals(1, activeOutcomes.size());
        assertEquals("MISS", activeOutcomes.getFirst().get("outcome"));
        for (var scorecards : List.of(models.querySignalOutcomeScorecards("BTC-USDT", "rule", 1, 10),
                models.queryActiveSignalOutcomeScorecards("BTC-USDT", 1, 10))) {
            assertEquals(1, scorecards.size());
            var scorecard = scorecards.getFirst();
            assertEquals(1, ((Number) scorecard.get("sample_count")).intValue());
            assertEquals(0, ((Number) scorecard.get("hit_count")).intValue());
            assertEquals(-20, ((Number) scorecard.get("avg_aligned_return_bps")).intValue());
        }
        OnChainAnalyticsRepository onChain = new OnChainAnalyticsRepository(jdbcTemplate);
        var summary = onChain.queryExchangeFlowSummary("BTC-USDT", 1);
        assertEquals(1, ((Number) summary.get("window_count")).intValue());
        assertEquals(150, ((Number) summary.get("netflow_usd")).intValue());

        var secondVersion = new com.crypto.api.dto.ModelSignalOutcomeRecord(
                "BTC-USDT", "1m", ts, "rule", "BUY", BigDecimal.ONE, 5, ts.plusSeconds(2),
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN, BigDecimal.TEN,
                BigDecimal.ZERO, "HIT", "v2", "technical-1m");
        models.insertSignalOutcomeEvaluations(List.of(secondVersion));
        assertEquals(2, models.querySignalOutcomeEvaluations("BTC-USDT", "rule", 5, 10).size());
        assertEquals(2, models.querySignalOutcomeScorecards("BTC-USDT", "rule", 1, 10).size());
        assertTrue(models.existsSignalOutcome("BTC-USDT", "1m", "rule", ts, 5, "v2", "technical-1m"));
        assertFalse(models.existsSignalOutcome("BTC-USDT", "1m", "rule", ts, 5, "v3", "technical-1m"));
        var active = models.queryActiveSignalOutcomeEvaluations("BTC-USDT", 5, 10);
        assertEquals(1, active.size());
        assertEquals("v1", active.getFirst().get("model_version"));
        assertEquals("MISS", active.getFirst().get("outcome"));
        var selected = models.querySignalOutcomeScorecards("BTC-USDT", "rule", 1, 1,
                List.of(new FeatureModelRepository.SignalVersion("rule", "1m", "v1", "technical-1m")));
        assertTrue(selected.isEmpty(), "Historical close-based outcomes do not enter current promotion samples");

        createProductionTable("ads_model_signal_1m");
        jdbcTemplate.execute("""
                INSERT INTO ads_model_signal_1m
                (std_symbol, ts, model_name, signal, score, model_version, feature_version)
                SELECT std_symbol, signal_ts, model_name, signal, score, model_version, feature_version
                FROM ads_signal_outcome_eval_1m FINAL
                """);
        assertTrue(models.querySignalsForOutcomeEvaluation(
                List.of("BTC-USDT"), ts.minusHours(1), ts, 1, List.of(5)).isEmpty());
        assertEquals(java.util.Set.of("v1", "v2"), models.queryModelSignals("BTC-USDT", "rule", 10).stream()
                .map(row -> row.get("model_version")).collect(java.util.stream.Collectors.toSet()));
        LocalDateTime pendingTs = ts.minusMinutes(30);
        jdbcTemplate.update("""
                INSERT INTO ads_model_signal_1m
                (std_symbol, ts, model_name, signal, model_version, feature_version)
                VALUES (?, ?, ?, ?, ?, ?)
                """, "PENDING-USDT", pendingTs.format(DATE_TIME_FORMATTER), "rule", "BUY", "v3", "technical-1m");
        var pending = models.querySignalsForOutcomeEvaluation(
                List.of("BTC-USDT", "PENDING-USDT"), ts.minusHours(1), ts, 1, List.of(5));
        assertEquals(1, pending.size());
        assertEquals("PENDING-USDT", pending.getFirst().get("std_symbol"));
        models.insertSignalOutcomeEvaluations(List.of(new com.crypto.api.dto.ModelSignalOutcomeRecord(
                "PENDING-USDT", "1m", pendingTs, "rule", "BUY", BigDecimal.ONE, 5, ts,
                BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO,
                "NEUTRAL", "v3", "technical-1m")));
        pending = models.querySignalsForOutcomeEvaluation(
                List.of("PENDING-USDT"), ts.minusHours(1), ts, 1, List.of(5, 30));
        assertEquals(1, pending.size());
        assertEquals("v3", pending.getFirst().get("model_version"));
    }

    @Test
    void revisedDecisionsKeepTheirInputsActiveProjectionAndOutcomes() throws Exception {
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource("db/clickhouse/schema-00-layered.sql"))
                .execute(java.util.Objects.requireNonNull(jdbcTemplate.getDataSource()));
        createProductionTable("ads_signal_outcome_eval_1m");
        createProductionTable("ads_model_signal_1m");
        new org.springframework.jdbc.datasource.init.ResourceDatabasePopulator(
                new ClassPathResource("db/clickhouse/schema-v202611110002-model-decision-lineage.sql"))
                .execute(java.util.Objects.requireNonNull(jdbcTemplate.getDataSource()));
        FeatureModelRepository models = new FeatureModelRepository(jdbcTemplate);
        String symbol = "LINEAGE-USDT";
        LocalDateTime decidedAt = LocalDateTime.now(ZoneOffset.UTC).minusMinutes(20).withSecond(30).withNano(100_000_000);
        LocalDateTime featureTs = decidedAt.minusHours(1).withSecond(0).withNano(0);
        LocalDateTime signalTs = decidedAt.withNano(0);
        for (int revision = 1; revision <= 2; revision++) {
            String id = "revision-" + revision;
            var signal = new ModelSignalRecord(symbol, "1m", signalTs,
                    "rule", revision == 1 ? "BUY" : "SELL", new BigDecimal(revision == 1 ? "0.8" : "0.2"),
                    "v1", "f1", featureTs, "rules");
            var candidate = new ModelSignalRecord(symbol, "1m", signalTs,
                    "candidate", "HOLD", new BigDecimal("0.5"), "c1", "f1", featureTs, "training-window");
            var decision = new ModelDecisionRecord(id, "context-" + revision, "{}",
                    decidedAt.plusNanos((revision - 1) * 100_000_000L), "digest-" + revision,
                    "{\"rsi14\":" + (revision * 20) + "}", List.of(signal, candidate), "rule", "LOCKED", "KEEP", "BASELINE");
            models.insertModelDecision(decision);
            models.insertSignalOutcomeEvaluations(List.of(new com.crypto.api.dto.ModelSignalOutcomeRecord(
                    symbol, "1m", signalTs, "rule", signal.signal(), signal.score(), 5, signalTs.plusMinutes(10),
                    BigDecimal.TEN, BigDecimal.TEN, BigDecimal.ZERO, BigDecimal.ZERO, BigDecimal.ZERO, "HIT",
                    "v1", "f1", id, decision.decidedAt(), decision.evaluationTs())));
        }
        assertEquals(0L, jdbcTemplate.queryForObject("SELECT count() FROM ads_model_signal_active_1m WHERE std_symbol = ?", Long.class, symbol));
        var raw = models.queryModelSignals(symbol, null, 10);
        assertEquals(4, raw.size());
        assertEquals(2, raw.stream().map(row -> row.get("decision_id")).distinct().count());
        var active = models.queryActiveModelSignals(symbol, 10);
        assertEquals(2, active.size());
        assertEquals("revision-2", active.getFirst().get("decision_id"));
        assertEquals("context-2", models.queryLatestDecisionContext(symbol, "1m"));
        assertEquals(List.of("{\"rsi14\":20}", "{\"rsi14\":40}"), jdbcTemplate.queryForList(
                "SELECT input_json FROM ads_model_signal_1m FINAL WHERE std_symbol = ? AND active_path = 1 ORDER BY decision_id", String.class, symbol));
        var outcomes = models.queryActiveSignalOutcomeEvaluations(symbol, 5, 10);
        assertEquals(2, outcomes.size());
        assertEquals(2, models.querySignalOutcomeEvaluations(symbol, "rule", 5, 10).size());
        assertEquals(2, ((Number) models.queryActiveSignalOutcomeScorecards(symbol, 1, 10).getFirst().get("sample_count")).intValue());
        var currentScores = models.querySignalOutcomeScorecards(symbol, "rule", 1, 1,
                List.of(new FeatureModelRepository.SignalVersion("rule", "1m", "v1", "f1")));
        assertEquals(1, currentScores.size());
        assertEquals("NEXT_OPEN", currentScores.getFirst().get("price_basis"));
        assertEquals(2, ((Number) currentScores.getFirst().get("sample_count")).intValue());
        assertTrue(models.existsSignalOutcome(symbol, "1m", "rule", signalTs, 5, "v1", "f1", "revision-1"));
        assertFalse(models.existsSignalOutcome(symbol, "1m", "rule", signalTs, 5, "v1", "f1", "missing"));
        var pending = models.querySignalsForOutcomeEvaluation(List.of(symbol), decidedAt.minusHours(1), decidedAt.plusHours(1), 10, List.of(5));
        assertEquals(2, pending.size());
        assertTrue(pending.stream().allMatch(row -> "candidate".equals(row.get("model_name"))));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT uniqExact(decision_trace_id) FROM ads_decision_trace_event WHERE symbol = ? AND signal_source = 'rule'", Long.class, symbol));
        assertEquals(2L, jdbcTemplate.queryForObject(
                "SELECT count() FROM ads_decision_quality_fact WHERE symbol = ? AND decision_source = 'MODEL_SIGNAL' AND signal_source = 'rule'", Long.class, symbol));
        var evidence = new ModelPredictionSourceImpl(models).predictionAt(MarketEvent.builder().symbol(symbol)
                .triggerTime(modelAcknowledgedAt("revision-1")).build());
        assertEquals("BUY", evidence.get("signal"), "A later correction must not appear in an earlier event's evidence");

        var selected = new ModelSignalRecord(symbol, "1m", signalTs, "rule", "BUY",
                BigDecimal.ONE, "v1", "f1", featureTs, "rules");
        var invalid = new ModelSignalRecord(symbol, "1m", signalTs, "candidate", "HOLD",
                new BigDecimal("100000000000000000000"), "c1", "f1", featureTs, "training-window");
        var rejected = new ModelDecisionRecord("rejected", "bad-context", "{}", decidedAt,
                "digest", "{}", List.of(selected, invalid), "rule", "LOCKED", "KEEP", "BASELINE");
        assertThrows(org.springframework.dao.DataAccessException.class, () -> models.insertModelDecision(rejected));
        assertEquals(0L, jdbcTemplate.queryForObject(
                "SELECT count() FROM ads_model_signal_1m WHERE decision_id = 'rejected'", Long.class));
        assertEquals(0L, modelPublicationCount("rejected"));
        assertEquals("context-2", models.queryLatestDecisionContext(symbol, "1m"));
    }

    @Test
    void historicalModelDecisionsRequireTheFirstDatabaseAcknowledgement() {
        var models = new FeatureModelRepository(jdbcTemplate);
        var source = new ModelPredictionSourceImpl(models);
        String symbol = "VISIBILITY-USDT";
        LocalDateTime dayBoundary = databaseModelClock().toLocalDate().minusDays(1).atStartOfDay();
        models.insertModelDecision(modelDecision(symbol, "known", dayBoundary.minusNanos(1_000_000), "BUY"));
        LocalDateTime cutoff = modelAcknowledgedAt("known");
        assertEquals("BUY", modelEvidenceAt(source, symbol, cutoff).get("signal"));

        var delayed = modelDecision(symbol, "delayed", dayBoundary.plusNanos(3_000_000), "SELL");
        assertTrue(delayed.decidedAt().isBefore(cutoff));
        var receiptFailure = new org.springframework.dao.DataAccessResourceFailureException("synthetic acknowledgement failure");
        var failingJdbc = spy(jdbcTemplate);
        doAnswer(call -> { throw receiptFailure; }).when(failingJdbc)
                .update(contains("INSERT INTO ads_model_decision_publication"), any(Object[].class));
        assertSame(receiptFailure, assertThrows(org.springframework.dao.DataAccessException.class,
                () -> new FeatureModelRepository(failingJdbc).insertModelDecision(delayed)));
        assertEquals(0L, modelPublicationCount("delayed"));
        assertEquals(List.of("delayed", "known"), models.queryActiveModelSignals(symbol, 10).stream()
                .map(row -> row.get("decision_id")).toList());
        assertEquals("BUY", modelEvidenceAt(source, symbol, databaseModelClock()).get("signal"));

        assertFalse(models.acknowledgePendingModelDecisions());
        LocalDateTime recoveredAt = modelAcknowledgedAt("delayed");
        assertTrue(recoveredAt.isAfter(cutoff));
        assertEquals("BUY", modelEvidenceAt(source, symbol, cutoff).get("signal"));
        assertEquals("BUY", modelEvidenceAt(source, symbol, recoveredAt.minusNanos(1_000)).get("signal"));
        var recovered = modelEvidenceAt(source, symbol, recoveredAt);
        assertEquals("SELL", recovered.get("signal"));
        assertEquals(delayed.decidedAt().toInstant(ZoneOffset.UTC).toString(), recovered.get("ts"));

        var lostReply = modelDecision(symbol, "lost-reply", dayBoundary.plusNanos(5_000_000), "HOLD");
        var lostReplyJdbc = spy(jdbcTemplate);
        doAnswer(call -> {
            call.callRealMethod();
            throw receiptFailure;
        }).when(lostReplyJdbc).update(contains("INSERT INTO ads_model_decision_publication"), any(Object[].class));
        assertSame(receiptFailure, assertThrows(org.springframework.dao.DataAccessException.class,
                () -> new FeatureModelRepository(lostReplyJdbc).insertModelDecision(lostReply)));
        LocalDateTime firstReceipt = modelAcknowledgedAt("lost-reply");
        assertEquals("HOLD", modelEvidenceAt(source, symbol, firstReceipt).get("signal"));
        assertFalse(models.acknowledgePendingModelDecisions());
        models.insertModelDecision(lostReply);
        assertEquals(1L, modelPublicationCount("lost-reply"));
        assertEquals(firstReceipt, modelAcknowledgedAt("lost-reply"));

        var future = modelDecision(symbol, "future-decision", databaseModelClock().plusMinutes(5), "BUY");
        models.insertModelDecision(future);
        assertEquals("HOLD", modelEvidenceAt(source, symbol, modelAcknowledgedAt("future-decision")).get("signal"));

        String oldSymbol = "LEGACY-VISIBILITY-USDT";
        jdbcTemplate.update("""
                INSERT INTO ads_model_signal_1m (std_symbol, ts, model_name, signal, decision_id, active_path)
                VALUES (?, ?, 'rule', 'SELL', 'legacy', 1)
                """, oldSymbol, dayBoundary.format(DATE_TIME_FORMATTER));
        assertFalse(models.acknowledgePendingModelDecisions());
        assertEquals(1, models.queryActiveModelSignals(oldSymbol, 10).size());
        assertEquals(0L, modelPublicationCount("legacy"));
        assertTrue(modelEvidenceAt(source, oldSymbol, databaseModelClock()).isEmpty());
    }

    private static ModelDecisionRecord modelDecision(String symbol, String id, LocalDateTime decidedAt, String signal) {
        LocalDateTime at = decidedAt.truncatedTo(ChronoUnit.MILLIS);
        var row = new ModelSignalRecord(symbol, "1m", at.withNano(0), "rule", signal, new BigDecimal("0.5"),
                "v1", "f1", at.withNano(0).minusMinutes(2), "rules");
        return new ModelDecisionRecord(id, "context-" + id, "{}", at, "digest-" + id, "{}",
                List.of(row), "rule", "LOCKED", "KEEP", "BASELINE");
    }

    private static Map<String, Object> modelEvidenceAt(ModelPredictionSourceImpl source, String symbol, LocalDateTime cutoff) {
        return source.predictionAt(MarketEvent.builder().symbol(symbol).triggerTime(cutoff).build());
    }

    private LocalDateTime modelAcknowledgedAt(String id) {
        return utcMicros(jdbcTemplate.queryForObject("""
                SELECT toUnixTimestamp64Micro(min(acknowledged_at)) FROM ads_model_decision_publication WHERE decision_id = ?
                """, Long.class, id));
    }

    private long modelPublicationCount(String id) {
        return jdbcTemplate.queryForObject("SELECT count() FROM ads_model_decision_publication WHERE decision_id = ?", Long.class, id);
    }

    private LocalDateTime databaseModelClock() {
        return utcMicros(jdbcTemplate.queryForObject("SELECT toUnixTimestamp64Micro(now64(6, 'UTC'))", Long.class));
    }

    private static LocalDateTime utcMicros(long micros) {
        return LocalDateTime.ofEpochSecond(micros / 1_000_000, (int) (micros % 1_000_000) * 1_000, ZoneOffset.UTC);
    }

    @Test
    void publishedFeaturesKeepMeasuredZerosAndHistoricalReadsWhileLiveConfluenceRejectsOldInputs() throws Exception {
        createProductionTable("ads_feature_snapshot_1m");
        LocalDateTime now = com.crypto.common.utils.DateTimeUtil.nowUtc().withSecond(0).withNano(0);
        FeatureModelRepository models = new FeatureModelRepository(jdbcTemplate);
        models.insertFeatureSnapshots(List.of(
                featureMeasurement("BTC-USDT", "1m", now.minusMinutes(1), 1),
                featureMeasurement("BTC-USDT", "5m", now.minusMinutes(5), 5),
                featureMeasurement("ETH-USDT", "1m", now.minusDays(1), 1)));

        var measured = models.queryLatestFeatureSnapshots(List.of("BTC-USDT"));
        assertEquals(2, measured.size());
        for (Map<String, Object> row : measured) {
            assertEquals(0, ((BigDecimal) row.get("vol")).signum());
            assertEquals(0, ((BigDecimal) row.get("macd_ratio")).signum());
            assertEquals(0, ((BigDecimal) row.get("realized_volatility_20")).signum());
        }
        assertEquals(1, models.queryLatestFeatureSnapshots(List.of("ETH-USDT")).size());
        AnalysisService analysis = new AnalysisService(repository, models, mock(AlertService.class), mock(RiskConfigService.class),
                new LiveFeaturePolicy(new ModelProperties(), Clock.systemUTC()));
        assertEquals(2, analysis.getMultiTimeframeConfluence("BTC-USDT").get("availableCount"));
        Map<String, Object> old = analysis.getMultiTimeframeConfluence("ETH-USDT");
        assertEquals(0, old.get("availableCount"));
        assertEquals("INSUFFICIENT_DATA", old.get("status"));
        assertNull(old.get("confidence"));
        assertNull(old.get("latestTs"));
    }

    @Test
    void releaseSchemaPassesTheReadOnlyApplicationStartupValidation() {
        new com.crypto.api.service.ClickHouseSchemaInitializer(jdbcTemplate).validateSchema();
    }

    @Test
    void eventEvidenceKeepsTheEarlierPublishedInputWhenACorrectionArrivesLater() throws Exception {
        LocalDateTime latest = DateTimeUtil.nowUtc().withSecond(0).withNano(0).minusMinutes(1);
        java.util.ArrayList<KlineData> bars = new java.util.ArrayList<>();
        for (int index = 0; index < 120; index++) {
            LocalDateTime open = latest.minusMinutes(119L - index);
            BigDecimal price = BigDecimal.valueOf(100L + index);
            bars.add(KlineData.builder().symbol("EVENT-USDT").interval("1m").sourceVersion((long) index + 1)
                    .openTime(open).closeTime(open.plusMinutes(1)).open(price).high(price).low(price).close(price)
                    .volume(BigDecimal.ONE).quoteVolume(price).trades(1).build());
        }
        var initial = com.crypto.common.analytics.TechnicalFeatureSnapshotFactory.build(bars, "1m", 120,
                "technical-1m", DateTimeUtil.nowUtc()).snapshot().orElseThrow();
        FeatureModelRepository models = new FeatureModelRepository(jdbcTemplate);
        models.insertFeatureSnapshots(List.of(initial));
        LocalDateTime eventTime = jdbcTemplate.queryForObject(
                "SELECT available_at FROM v_ads_feature_snapshot_current WHERE std_symbol='EVENT-USDT'",
                (row, number) -> row.getObject(1, LocalDateTime.class));
        assertNotNull(eventTime);
        bars.set(0, bars.getFirst().toBuilder().sourceVersion(999L).build());
        // An explicit later calculation time makes the temporal boundary independent of machine speed.
        var correction = com.crypto.common.analytics.TechnicalFeatureSnapshotFactory.build(bars, "1m", 120,
                "technical-1m", eventTime.plusSeconds(1)).snapshot().orElseThrow();
        models.insertFeatureSnapshots(List.of(correction));
        var event = com.crypto.cognition.evidence.model.MarketEvent.builder()
                .symbol("EVENT-USDT").triggerTime(eventTime).build();
        var source = new com.crypto.api.cognition.impl.FeatureSourceImpl(models);
        var evidence = source.snapshotAt(event);
        assertEquals(com.crypto.common.analytics.TechnicalFeatureSnapshotFactory.publicationId(initial), evidence.get("fact_id"));
        var laterEvent = com.crypto.cognition.evidence.model.MarketEvent.builder()
                .symbol("EVENT-USDT").triggerTime(eventTime.plusSeconds(1)).build();
        var later = source.snapshotAt(laterEvent);
        assertEquals(com.crypto.common.analytics.TechnicalFeatureSnapshotFactory.publicationId(correction), later.get("fact_id"));
        var controller = internalDataController();
        Map<?, ?> callback = assertInstanceOf(Map.class,
                controller.getFeatureSnapshot("EVENT-USDT", eventTime.toString()));
        assertEquals(evidence.get("fact_id"), callback.get("fact_id"));
        assertEquals(initial.ts(), callback.get("snapshot_time"));
        assertEquals(initial.sourceWindowStart(), callback.get("source_window_start"));
        assertEquals(initial.sourceWindowEnd(), callback.get("source_window_end"));
        assertEquals(initial.closedAt(), callback.get("closed_at"));
        assertEquals(eventTime, callback.get("available_at"));
        assertEquals(initial.lookbackBars(), ((Number) callback.get("lookback_bars")).intValue());
        assertEquals(initial.featureSetHash(), callback.get("feature_set_hash"));
        Map<?, ?> laterCallback = assertInstanceOf(Map.class,
                controller.getFeatureSnapshot("EVENT-USDT", eventTime.plusSeconds(1).toString()));
        assertEquals(later.get("fact_id"), laterCallback.get("fact_id"));
        var before = assertInstanceOf(org.springframework.http.ResponseEntity.class,
                controller.getFeatureSnapshot("EVENT-USDT", eventTime.minusNanos(1_000_000).toString()));
        assertEquals(404, before.getStatusCode().value());
    }

    @Test
    void caseIndexUsesAscendingClosedBarsFromTheRealCanonicalReader() {
        LocalDateTime triggerTime = fixtureMidnight.plusHours(12);
        String symbol = "CASE-USDT";
        var closed = new java.util.ArrayList<KlineData>();
        for (int index = 0; index <= 60; index++) {
            LocalDateTime open = triggerTime.minusMinutes(60L - index);
            BigDecimal price = BigDecimal.valueOf(index == 60 ? 10_000 : 100 + index);
            var bar = KlineData.builder().symbol(symbol).interval("1m").sourceVersion(index + 1L)
                    .openTime(open).closeTime(open.plusMinutes(1).minusNanos(1_000_000))
                    .open(price).high(price).low(price).close(price)
                    .volume(BigDecimal.TEN).quoteVolume(price.multiply(BigDecimal.TEN)).trades(5).build();
            jdbcTemplate.update(com.crypto.common.lineage.MarketDataJdbc.dwsInsert("dws_kline_1m"),
                    statement -> com.crypto.common.lineage.MarketDataJdbc.bindDws(statement, bar));
            if (index < 60) closed.add(bar);
        }
        var source = new KlineSourceImpl(repository);
        var vectorizer = new FeatureVectorizer();
        for (int milliseconds : List.of(0, 59_999)) {
            var event = MarketEvent.builder().eventId("case-order-fixture-" + milliseconds).eventType("PRICE_SURGE")
                    .caseReference(new CaseReference(1, "case-order-fixture-" + milliseconds, 1))
                    .caseOwnerId(7L).caseReader(new CaseReader(1, 7, false))
                    .symbol(symbol).triggerTime(triggerTime.plusNanos(milliseconds * 1_000_000L)).build();
            var returned = source.windowAround(event, 60, 0);
            assertEquals(milliseconds == 0 ? 61 : 60, returned.size());
            assertEquals(triggerTime, returned.getFirst().getOpenTime());
            assertEquals(triggerTime.minusMinutes(milliseconds == 0 ? 60 : 59), returned.getLast().getOpenTime());
            var cases = mock(PgvectorClient.class);
            when(cases.findAnchor(event.getCaseReference())).thenReturn(Optional.empty(),
                    Optional.of(new CaseAnchor(event.getCaseReference(), 7L, symbol, event.getTriggerTime(), event.getEventType(), event.getMessage(), true)));
            when(cases.findSimilarForCase(event.getCaseReference(), event.getCaseReader(), 5)).thenReturn(Optional.of(List.of()));
            assertTrue(caseLibrary(cases).recallTop(event, 5).isEmpty());
            var saved = ArgumentCaptor.forClass(CaseRecord.class);
            verify(cases).saveIfAbsent(saved.capture());
            assertArrayEquals(vectorizer.vectorize(closed.subList(milliseconds == 0 ? 0 : 1, closed.size())),
                    saved.getValue().getFeatureVector(), 1e-12);
            assertEquals(Math.tanh((1d / 158) / 0.20), saved.getValue().getFeatureVector()[0], 1e-12);
            assertEquals(0d, saved.getValue().getFeatureVector()[6], 1e-12);
        }
    }

    @Test
    void caseOutcomesUseTheSame120BarsWithTheStoredInclusiveClose() {
        LocalDateTime trigger = fixtureMidnight.plusHours(3);
        String symbol = "OUTCOME-USDT";
        for (int index = 0; index <= 120; index++) {
            LocalDateTime open = trigger.plusMinutes(index);
            int close = index == 29 ? 95 : index == 119 ? 110 : index == 120 ? 10_000 : 100;
            int high = index == 119 ? 120 : Math.max(100, close);
            int low = index == 20 ? 90 : index == 119 ? 85 : Math.min(100, close);
            var bar = KlineData.builder().symbol(symbol).interval("1m").sourceVersion(index + 1L)
                    .openTime(open).closeTime(open.plusMinutes(1).minusNanos(1_000_000))
                    .open(BigDecimal.valueOf(100)).high(BigDecimal.valueOf(high)).low(BigDecimal.valueOf(low))
                    .close(BigDecimal.valueOf(close)).volume(BigDecimal.TEN)
                    .quoteVolume(BigDecimal.valueOf(close * 10L)).trades(5).build();
            jdbcTemplate.update(com.crypto.common.lineage.MarketDataJdbc.dwsInsert("dws_kline_1m"),
                    statement -> com.crypto.common.lineage.MarketDataJdbc.bindDws(statement, bar));
        }
        var cases = mock(PgvectorClient.class);
        when(cases.findPendingCases(any())).thenReturn(List.of(CaseRecord.builder()
                .caseId("case-outcome-fixture").symbol(symbol).triggerTime(trigger).status("PENDING").build()));
        when(cases.completeOutcome(eq("case-outcome-fixture"), any()))
                .thenReturn(true);
        caseLibrary(cases).backfillPendingCases();
        var values = ArgumentCaptor.forClass(CaseOutcome.class);
        verify(cases).completeOutcome(eq("case-outcome-fixture"), values.capture());
        assertEquals(-0.05, values.getValue().return30m(), 1e-12);
        assertEquals(0.10, values.getValue().return2h(), 1e-12);
        assertEquals(0.10, values.getValue().maxDrawdown30m(), 1e-12);
        assertEquals(35d / 120, values.getValue().maxDrawdown2h(), 1e-12);
        assertEquals(trigger.plusHours(2), values.getValue().windowEnd());
    }

    private CaseLibraryService caseLibrary(PgvectorClient cases) {
        var properties = new CognitionProperties();
        properties.setEnabled(true);
        properties.getCaselib().setEnabled(true);
        return new CaseLibraryService(cases, new FeatureVectorizer(), new KlineSourceImpl(repository), properties,
                (task, action) -> { action.run(); return true; });
    }

    @Test
    void explicitEvidenceWindowsDoNotRoundTheirLowerBoundaryDown() {
        LocalDateTime base = fixtureMidnight.plusHours(3);
        for (int index = 0; index < 2; index++) {
            LocalDateTime time = base.plusSeconds(index);
            jdbcTemplate.update("INSERT INTO dwd_trade_norm "
                    + "(std_symbol, event_time, ingest_time, exchange, event_id, trade_id, qty, price) VALUES (?,?,?,?,?,?,?,?)",
                    "BTC-USDT", time, time, "binance", "trade-" + index, "trade-" + index, 1000, 100);
            jdbcTemplate.update("INSERT INTO dwd_onchain_transfer_norm "
                    + "(std_symbol, block_time, ingest_time, tx_hash, amount_usd) VALUES (?,?,?,?,?)",
                    "BTC-USDT", time, time, "tx-" + index, 100);
            jdbcTemplate.update("INSERT INTO ads_dq_suspect_events "
                    + "(symbol, timestamp, event_id, suspect_source) VALUES (?,?,?,?)",
                    "BTC-USDT", time, "suspect-" + index, "binance");
            LocalDateTime candle = base.plusMinutes(index);
            insertKline("BTC-USDT", "1m", candle.format(DATE_TIME_FORMATTER),
                    candle.plusMinutes(1).format(DATE_TIME_FORMATTER), 1, 1, 1, 1, 1);
            var bar = KlineData.builder().symbol("BTC-USDT").interval("1m")
                    .openTime(candle).closeTime(candle.plusMinutes(1)).sourceVersion((long) index + 1)
                    .sourceRevisions(Map.of(DateTimeUtil.utcDateTimeToTimestamp(candle), (long) index + 1))
                    .open(BigDecimal.ONE).high(BigDecimal.ONE).low(BigDecimal.ONE).close(BigDecimal.ONE)
                    .volume(BigDecimal.ONE).quoteVolume(BigDecimal.ONE).trades(1).build();
            jdbcTemplate.update(com.crypto.common.lineage.MarketDataJdbc.dwsInsert("dws_kline_1m"),
                    statement -> com.crypto.common.lineage.MarketDataJdbc.bindDws(statement, bar));
            jdbcTemplate.update("INSERT INTO ads_model_signal_1m "
                    + "(std_symbol, ts, model_name, signal, model_version, feature_version) VALUES (?,?,?,?,?,?)",
                    "BTC-USDT", candle, "window-fixture", "BUY", "model-v1", "feature-v1");
        }
        var models = new FeatureModelRepository(jdbcTemplate);
        models.insertFeatureSnapshots(List.of(featureMeasurement("BTC-USDT", "1m", base, 1),
                featureMeasurement("BTC-USDT", "1m", base.plusMinutes(1), 1)));
        LocalDateTime lower = base.plusNanos(1);
        LocalDateTime upper = base.plusMinutes(2).plusNanos(1);
        var event = com.crypto.cognition.evidence.model.MarketEvent.builder()
                .symbol("BTC-USDT").triggerTime(base.plusMinutes(1).plusNanos(1)).build();
        assertAll("A timestamp before an explicit lower boundary is outside the requested window",
                () -> assertEquals(1, new com.crypto.api.cognition.impl.TradeSourceImpl(jdbcTemplate)
                        .burstNear(event, 500).size(), "trade window"),
                () -> assertEquals(1, new com.crypto.api.cognition.impl.OnChainEventSourceImpl(new OnChainAnalyticsRepository(jdbcTemplate))
                        .eventsNear(event, java.time.Duration.ofMinutes(1)).size(), "on-chain window"),
                () -> assertEquals(1, new com.crypto.api.cognition.impl.SuspectSourceImpl(repository)
                        .suspectNear(event).size(), "suspect window"),
                () -> assertEquals(1, repository.queryKlineData("BTC-USDT", "1m", lower, upper, 10).size(),
                        "legacy explicit candle range"),
                () -> assertEquals(1, repository.queryCanonicalKlineData("BTC-USDT", "1m", lower, upper, 10).size(),
                        "canonical explicit candle range"),
                () -> assertEquals(1, models.queryFeatureSnapshots(List.of("BTC-USDT"), lower, upper).size(),
                        "feature explicit range"),
                () -> assertEquals(1, models.queryFeatureSnapshots(List.of("BTC-USDT"), base, lower).size(),
                        "exclusive upper bound retains an earlier whole-second feature"),
                () -> assertEquals(1, models.querySignalsForOutcomeEvaluation(List.of("BTC-USDT"), lower, upper, 10).size(),
                        "signal evaluation explicit range"),
                () -> assertEquals(1, models.querySignalsForOutcomeEvaluation(List.of("BTC-USDT"), lower, upper, 10,
                        List.of(5)).size(), "signal evaluation and outcome anti-join share the same range"));
    }

    @Test
    void internalMarketWindowsKeepTheirOrderingCapsUnitsAndWinningFacts() throws Exception {
        LocalDateTime base = fixtureMidnight.plusHours(3);
        String stamp = base.format(DATE_TIME_FORMATTER);
        jdbcTemplate.execute("""
                INSERT INTO dwd_onchain_transfer_norm
                (std_symbol, block_time, ingest_time, tx_hash, amount_usd, source)
                SELECT 'BTC-USDT', toDateTime('%s') + toIntervalSecond(number),
                       toDateTime('%s') + toIntervalSecond(100), concat('tx-', toString(number)), 101-number, 'fixture-chain'
                FROM numbers(101)
                """.formatted(stamp, stamp));
        var transfers = new OnChainAnalyticsRepository(jdbcTemplate);
        var latest = transfers.queryTransferEvents("BTC-USDT", base, base.plusSeconds(100),
                OnChainAnalyticsRepository.TransferOrder.LATEST, 1);
        assertEquals("tx-100", latest.getFirst().getTxHash());
        assertEquals(base.plusSeconds(100), latest.getFirst().getBlockTime());
        var largest = transfers.queryTransferEvents("BTC-USDT", base, base.plusSeconds(100),
                OnChainAnalyticsRepository.TransferOrder.LARGEST_USD, 100);
        assertEquals(100, largest.size());
        assertEquals("tx-0", largest.getFirst().getTxHash());
        assertEquals(101, largest.getFirst().getAmountUsd().intValueExact());
        var event = com.crypto.cognition.evidence.model.MarketEvent.builder()
                .symbol("BTC-USDT").triggerTime(base.plusSeconds(50)).build();
        var eventTransfers = new com.crypto.api.cognition.impl.OnChainEventSourceImpl(transfers)
                .eventsNear(event, java.time.Duration.ofSeconds(50));
        assertEquals(101, eventTransfers.size());
        assertEquals("tx-100", eventTransfers.getFirst().getTxHash());
        var controller = internalDataController();
        Map<?, ?> onchain = assertInstanceOf(Map.class, controller.getOnchain("BTC-USDT",
                base.plusSeconds(50).atOffset(ZoneOffset.UTC).toString(), 50));
        List<?> events = assertInstanceOf(List.class, onchain.get("events"));
        assertEquals(100, events.size());
        Map<?, ?> first = assertInstanceOf(Map.class, events.getFirst());
        assertEquals("tx-0", first.get("tx_hash"));
        assertEquals(base, first.get("event_time"));
        assertEquals(101, ((Number) first.get("value_usd")).intValue());
        assertEquals("fixture-chain", first.get("source"));

        jdbcTemplate.execute("SYSTEM STOP MERGES ads_dq_suspect_events");
        try {
            jdbcTemplate.execute("""
                    INSERT INTO ads_dq_suspect_events (symbol, timestamp, event_id, suspect_source, deviation_sigma, created_at)
                    SETTINGS optimize_on_insert=0 VALUES
                    ('BTC-USDT', '%s', 'same', 'binance', 9, '%s'),
                    ('BTC-USDT', '%s', 'same', 'binance', 0, '%s')
                    """.formatted(stamp, stamp, stamp, base.plusSeconds(1).format(DATE_TIME_FORMATTER)));
            assertEquals(2L, jdbcTemplate.queryForObject("SELECT count() FROM ads_dq_suspect_events", Long.class));
            Map<?, ?> suspect = assertInstanceOf(Map.class,
                    controller.getSuspectEvents("BTC-USDT", base.toString(), base.toString()));
            List<?> suspects = assertInstanceOf(List.class, suspect.get("events"));
            assertEquals(1, suspects.size());
            Map<?, ?> fact = assertInstanceOf(Map.class, suspects.getFirst());
            assertEquals(0, ((Number) fact.get("deviation_sigma")).intValue());
            assertEquals(base, fact.get("event_time"));
            assertEquals("cross_disagree", fact.get("cause"));
            assertTrue(repository.querySuspectEventsBetween("BTC-USDT", base.plusNanos(1), base.plusSeconds(1)).isEmpty());
        } finally {
            jdbcTemplate.execute("SYSTEM START MERGES ads_dq_suspect_events");
        }

        jdbcTemplate.update("INSERT INTO ads_arbitrage_alerts "
                + "(symbol, detected_at, high_exchange, low_exchange, spread_pct) VALUES (?,?,?,?,?)",
                "BTC-USDT", base, "okx", "binance", new BigDecimal("0.004"));
        var arbitrage = repository.queryArbitrageEvidence("BTC-USDT", base, base).getFirst();
        assertEquals(0, new BigDecimal("0.004").compareTo((BigDecimal) arbitrage.get("spread_pct")));
        assertEquals("MEDIUM", arbitrage.get("severity"));
        assertEquals(base.toInstant(ZoneOffset.UTC).toString(), arbitrage.get("alert_time"));
        assertTrue(repository.queryArbitrageEvidence("BTC-USDT", base.plusNanos(1), base.plusSeconds(1)).isEmpty());
        assertTrue(repository.queryArbitrageEvidence("BTC-USDT", base.minusSeconds(1), base.minusNanos(1)).isEmpty());
        var publicList = repository.queryArbitrageAlerts("BTC-USDT", null, null, 48, 10);
        assertEquals(0, new BigDecimal("0.4").compareTo((BigDecimal) publicList.getFirst().get("spread_pct")));
    }

    private com.crypto.api.cognition.sidecar.InternalDataController internalDataController() {
        var models = new FeatureModelRepository(jdbcTemplate);
        return new com.crypto.api.cognition.sidecar.InternalDataController(
                repository, mock(com.crypto.cognition.caselib.CaseLibraryService.class), mock(AlertService.class),
                mock(com.crypto.api.repository.AlertRecordMapper.class),
                mock(com.crypto.api.service.ReleaseGateService.class),
                mock(com.crypto.api.service.DataFlowMonitorService.class),
                mock(com.crypto.api.service.LatencyMonitorService.class),
                mock(com.crypto.api.service.SourceHealthEvidenceService.class),
                mock(com.crypto.cognition.evidence.source.OrderbookSource.class),
                mock(com.crypto.api.service.DqDiagnosisService.class),
                new com.crypto.api.cognition.impl.ModelPredictionSourceImpl(models),
                new com.crypto.api.cognition.impl.FeatureSourceImpl(models), models,
                new OnChainAnalyticsRepository(jdbcTemplate));
    }

    private TechnicalFeatureSnapshot featureMeasurement(String symbol, String timeframe, LocalDateTime ts, int minutes) {
        return com.crypto.common.analytics.TechnicalFeatureSnapshotFactory.build(featureBars(symbol, timeframe, ts, minutes),
                timeframe, 120, "technical-1m", ts.plusMinutes(minutes).plusSeconds(1)).snapshot().orElseThrow();
    }

    private java.util.ArrayList<KlineData> featureBars(String symbol, String timeframe, LocalDateTime ts, int minutes) {
        java.util.ArrayList<KlineData> bars = new java.util.ArrayList<>();
        for (int index = 0; index < 120; index++) {
            LocalDateTime open = ts.minusMinutes((119L - index) * minutes);
            bars.add(KlineData.builder().symbol(symbol).interval(timeframe).sourceVersion(index + 1L)
                    .sourceRevisions(Map.of(DateTimeUtil.utcDateTimeToTimestamp(open), index + 1L))
                    .openTime(open).closeTime(open.plusMinutes(minutes)).open(BigDecimal.valueOf(100))
                    .high(BigDecimal.valueOf(100)).low(BigDecimal.valueOf(100)).close(BigDecimal.valueOf(100))
                    .volume(BigDecimal.ZERO).quoteVolume(BigDecimal.ZERO).trades(0).build());
        }
        return bars;
    }

    @Test
    void historicalStatisticsKeepTheirScopeAndMeasuredZeroAfterReplay() throws Exception {
        createProductionTable("ads_signal_outcome_eval_1m");
        var repository = new FeatureModelRepository(jdbcTemplate);
        assertTrue(repository.queryHistoricalOutcomeStatistics("BTC-USDT", "BUY", 30).isEmpty());
        var records = List.of(
                historicalOutcome("a", "BUY", 30, "HIT", "100", "100"),
                historicalOutcome("b", "BUY", 30, "MISS", "-100", "-100"),
                historicalOutcome("a", "BUY", 60, "HIT", "80", "80"),
                historicalOutcome("sell", "SELL", 30, "HIT", "-100", "100"));
        repository.insertSignalOutcomeEvaluations(records);
        repository.insertSignalOutcomeEvaluations(records);

        var thirty = repository.queryHistoricalOutcomeStatistics("BTC-USDT", "BUY", 30).orElseThrow();
        assertEquals(30, thirty.horizonMinutes());
        assertEquals(2, thirty.sampleCount());
        assertEquals(0.5, thirty.winRate());
        assertEquals(0, thirty.averageAlignedReturn());
        var sixty = repository.queryHistoricalOutcomeStatistics("BTC-USDT", "BUY", 60).orElseThrow();
        assertEquals(60, sixty.horizonMinutes());
        assertEquals(1, sixty.sampleCount());
        assertEquals(0.008, sixty.averageAlignedReturn(), 1e-12);
        assertTrue(repository.queryHistoricalOutcomeStatistics("BTC-USDT", "HOLD", 30).isEmpty());
    }

    /** 构造价格、毛收益与方向收益一致的合成回标，重放时复用同一事实身份。 */
    private ModelSignalOutcomeRecord historicalOutcome(String model, String signal, int horizon,
            String outcome, String rawReturn, String alignedReturn) {
        LocalDateTime at = DateTimeUtil.nowUtc().minusHours(2).withSecond(0).withNano(0);
        BigDecimal entry = new BigDecimal("100");
        BigDecimal returned = new BigDecimal(rawReturn);
        BigDecimal exit = entry.add(returned.movePointLeft(2));
        return new ModelSignalOutcomeRecord("BTC-USDT", "1m", at, model, signal, BigDecimal.ONE,
                horizon, at.plusMinutes(horizon), entry, exit, returned, new BigDecimal(alignedReturn),
                BigDecimal.ZERO, outcome, "brief-v1", "feature-v1", "brief-" + model + "-" + horizon, at, at);
    }

    private void createProductionTable(String table) throws Exception {
        String schema = new ClassPathResource("db/clickhouse/schema-00-layered.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        int start = schema.indexOf("CREATE TABLE IF NOT EXISTS " + table + " (");
        assertTrue(start >= 0, table);
        jdbcTemplate.execute(schema.substring(start, schema.indexOf(';', start) + 1));
        boolean decisionColumnsExist = jdbcTemplate.queryForObject(
                "SELECT count() FROM system.columns WHERE database = currentDatabase() AND table = ? AND name = 'decision_id'",
                Long.class, table) > 0;
        if ("ads_signal_outcome_eval_1m".equals(table) && !decisionColumnsExist) {
            String migration = new ClassPathResource("db/clickhouse/schema-v202611110001-model-outcome-identity.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            int alter = migration.indexOf("ALTER TABLE");
            jdbcTemplate.execute(migration.substring(alter, migration.indexOf(';', alter) + 1));
        }
        if (List.of("ads_model_signal_1m", "ads_signal_outcome_eval_1m").contains(table) && !decisionColumnsExist) {
            String migration = new ClassPathResource("db/clickhouse/schema-v202611110002-model-decision-lineage.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            int alter = migration.indexOf("ALTER TABLE " + table + "\n");
            jdbcTemplate.execute(migration.substring(alter, migration.indexOf(';', alter) + 1));
        }
        if ("ads_model_signal_active_1m".equals(table)) {
            createProductionTable("ads_model_signal_1m");
            String migration = new ClassPathResource("db/clickhouse/schema-v202611110002-model-decision-lineage.sql")
                    .getContentAsString(StandardCharsets.UTF_8);
            int view = migration.indexOf("CREATE OR REPLACE VIEW ads_model_active_decision");
            jdbcTemplate.execute(migration.substring(view, migration.indexOf(';', view) + 1));
        }

    }
}
