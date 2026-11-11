package com.crypto.api.tools;

import com.crypto.common.entity.TradeEvent;
import com.crypto.common.utils.JsonUtil;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.testcontainers.containers.ClickHouseContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Objects;

import static com.crypto.api.tools.ReplayValidationTool.CheckStatus.*;
import static com.crypto.api.tools.ReplayValidationTool.Confirmation.CONFIRMED;
import static com.crypto.api.tools.ReplayValidationTool.Confirmation.NOT_CONFIRMED;
import static com.crypto.api.tools.ReplayValidationTool.Confirmation.PENDING;
import static org.junit.jupiter.api.Assertions.*;

@Tag("integration")
@Testcontainers(disabledWithoutDocker = true)
class ReplayValidationToolIntegrationTest {
    @Container
    static final ClickHouseContainer CLICKHOUSE = new ClickHouseContainer("clickhouse/clickhouse-server:24.11");

    private JdbcTemplate jdbc;
    private final LocalDateTime start = LocalDateTime.now(ZoneOffset.UTC).minusHours(1).withSecond(0).withNano(0);

    @BeforeEach
    void setUp() throws Exception {
        String url = CLICKHOUSE.getJdbcUrl();
        var source = new DriverManagerDataSource(url + (url.contains("?") ? "&" : "?") + "serverTimezone=UTC",
                CLICKHOUSE.getUsername(), CLICKHOUSE.getPassword());
        jdbc = new JdbcTemplate(source);
        createTables();
    }

    void createTables() throws Exception {
        new ResourceDatabasePopulator(new ClassPathResource("db/clickhouse/schema-00-layered.sql"))
                .execute(Objects.requireNonNull(jdbc.getDataSource()));
        String schema = new ClassPathResource("db/clickhouse/schema-99-legacy-compatibility.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        int kline = schema.indexOf("CREATE TABLE IF NOT EXISTS kline_data (");
        jdbc.execute(schema.substring(kline, schema.indexOf(';', kline) + 1));
        for (String table : List.of("ods_trade_raw", "dwd_trade_norm", "ads_dq_event_quarantine", "kline_data")) {
            jdbc.execute("TRUNCATE TABLE " + table);
            jdbc.execute("SYSTEM STOP MERGES " + table);
        }
    }

    @Test
    void reconcilesReplayAndQuarantineByCanonicalIdentityAndExposesUnknownOrUnresolved() throws Exception {
        TradeEvent accepted = event("BINANCE", "BTCUSDT", 1);
        TradeEvent rejected = event("BYBIT", "BTCUSDT", 1);
        assertNotEquals(accepted.getEventId(), rejected.getEventId());
        raw(accepted);
        raw(accepted);
        raw(rejected);
        dwd(accepted);
        dwd(accepted);
        quarantine(rejected);
        quarantine(rejected);
        for (String table : List.of("ods_trade_raw", "dwd_trade_norm", "ads_dq_event_quarantine")) {
            jdbc.update("INSERT INTO " + table + " (std_symbol, event_time) VALUES (?,?)", "BTC-USDT", start.plusMinutes(1));
        }

        try (Connection connection = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            var result = ReplayValidationTool.reconcile(connection, "BTC-USDT", start, start.plusMinutes(1));
            assertEquals(new ReplayValidationTool.Reconciliation(3, 0, 0, 0, 2, 1, 1, 0, 0), result);
            assertEquals(PASS, result.status(1));
            quarantine(accepted);
            assertEquals(1, ReplayValidationTool.reconcile(connection, "BTC-USDT", start, start.plusMinutes(1)).bothPaths());

            TradeEvent unresolved = event("OKX", "BTC-USDT", 2);
            raw(unresolved);
            jdbc.update("INSERT INTO dwd_trade_norm (exchange, source_symbol, std_symbol, event_time, event_id) VALUES (?,?,?,?,?)",
                    "WRONG-SOURCE", unresolved.getSourceSymbol(), "BTC-USDT", start, unresolved.getEventId());
            var missing = ReplayValidationTool.reconcile(connection, "BTC-USDT", start, start.plusMinutes(1));
            assertEquals(1, missing.unresolved());
            assertEquals(FAIL, missing.status(0.98));
            dwd(unresolved);
            assertEquals(PASS, ReplayValidationTool.reconcile(connection, "BTC-USDT", start, start.plusMinutes(1)).status(1));
            assertEquals(NO_DATA, ReplayValidationTool.reconcile(connection, "ETH-USDT", start, start.plusMinutes(1)).status(0));

            jdbc.update("INSERT INTO ods_trade_raw (std_symbol, event_time, raw_json) VALUES (?,?,?)", "BTC-USDT", start, "{}");
            assertEquals(UNVERIFIABLE, ReplayValidationTool.reconcile(connection, "BTC-USDT", start, start.plusMinutes(1)).status(0));
            jdbc.update("INSERT INTO dwd_trade_norm (std_symbol, event_time, event_id) VALUES (?,?,?)", "UNKNOWN-DWD", start, "");
            assertEquals(UNVERIFIABLE, ReplayValidationTool.reconcile(connection, "UNKNOWN-DWD", start, start.plusMinutes(1)).status(0));
            jdbc.update("INSERT INTO ads_dq_event_quarantine (std_symbol, event_time, quarantined_at, raw_event_json) VALUES (?,?,?,?)",
                    "UNKNOWN-QUARANTINE", start, start, "{}");
            assertEquals(UNVERIFIABLE, ReplayValidationTool.reconcile(connection, "UNKNOWN-QUARANTINE", start, start.plusMinutes(1)).status(0));
            jdbc.update("INSERT INTO ods_trade_raw (std_symbol, event_time, raw_json) VALUES (?,?,?)",
                    "UNKNOWN-SOURCE", start, JsonUtil.toJson(accepted));
            assertEquals(UNVERIFIABLE, ReplayValidationTool.reconcile(connection, "UNKNOWN-SOURCE", start, start.plusMinutes(1)).status(0));
        }
    }

    @Test
    void confirmsOnlyCompletePostTriggerWindowsUsingWinningKlines() throws Exception {
        LocalDateTime trigger = start.plusSeconds(30);
        kline("BTC-USDT", start, "1000", start);
        kline("BTC-USDT", start.plusMinutes(1), "101", start);
        kline("BTC-USDT", start.plusMinutes(2), "101", start);
        kline("BTC-USDT", start.plusMinutes(3), "1000", start);
        try (Connection connection = Objects.requireNonNull(jdbc.getDataSource()).getConnection()) {
            assertEquals(NOT_CONFIRMED, ReplayValidationTool.AlertAccuracy.confirm(connection, "BTC-USDT", "PRICE_SPIKE",
                    trigger, new BigDecimal("100"), 2, 0.1, start.plusMinutes(4)));
            kline("BTC-USDT", start.plusMinutes(1), "120", start.plusSeconds(1));
            assertEquals(CONFIRMED, ReplayValidationTool.AlertAccuracy.confirm(connection, "BTC-USDT", "PRICE_SPIKE",
                    trigger, new BigDecimal("100"), 2, 0.1, start.plusMinutes(4)));
            assertEquals(PENDING, ReplayValidationTool.AlertAccuracy.confirm(connection, "BTC-USDT", "PRICE_SPIKE",
                    trigger, new BigDecimal("100"), 2, 0.1, start.plusMinutes(2)));
            kline("GAP-USDT", start.plusMinutes(1), "120", start);
            assertEquals(ReplayValidationTool.Confirmation.UNVERIFIABLE, ReplayValidationTool.AlertAccuracy.confirm(connection, "GAP-USDT", "PRICE_SPIKE",
                    trigger, new BigDecimal("100"), 2, 0.1, start.plusMinutes(4)));
        }
    }

    private TradeEvent event(String exchange, String sourceSymbol, long tradeId) {
        var event = TradeEvent.builder().sourceExchange(exchange).sourceSymbol(sourceSymbol).symbol("BTC-USDT")
                .tradeId(tradeId).price(BigDecimal.TEN).quantity(BigDecimal.ONE)
                .eventTime(start.toInstant(ZoneOffset.UTC).toEpochMilli()).tradeTime(start.toInstant(ZoneOffset.UTC).toEpochMilli())
                .isBuyerMaker(false).build();
        event.ensureCanonicalMetadata();
        return event;
    }

    private void raw(TradeEvent event) {
        jdbc.update("INSERT INTO ods_trade_raw (exchange, source_symbol, std_symbol, event_time, raw_json) VALUES (?,?,?,?,?)",
                event.getSourceExchange(), event.getSourceSymbol(), event.getSymbol(), start, JsonUtil.toJson(event));
    }

    private void dwd(TradeEvent event) {
        jdbc.update("INSERT INTO dwd_trade_norm (exchange, source_symbol, std_symbol, event_time, event_id) VALUES (?,?,?,?,?)",
                event.getSourceExchange(), event.getSourceSymbol(), event.getSymbol(), start, event.getEventId());
    }

    private void quarantine(TradeEvent event) {
        jdbc.update("INSERT INTO ads_dq_event_quarantine (exchange, source_symbol, std_symbol, event_time, quarantined_at, raw_event_json) VALUES (?,?,?,?,?,?)",
                event.getSourceExchange(), event.getSourceSymbol(), event.getSymbol(), start, start, JsonUtil.toJson(event));
    }

    private void kline(String symbol, LocalDateTime openTime, String high, LocalDateTime version) {
        jdbc.update("INSERT INTO kline_data (symbol, `interval`, open_time, high, low, insert_time) VALUES (?,?,?,?,?,?)",
                symbol, "1m", openTime, new BigDecimal(high), new BigDecimal("99"), version);
    }
}
