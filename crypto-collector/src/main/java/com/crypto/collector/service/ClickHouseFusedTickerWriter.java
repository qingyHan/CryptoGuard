package com.crypto.collector.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Comparator;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;

@Slf4j
@Service
@ConditionalOnProperty(prefix = "collector.fusion.clickhouse", name = "enabled", havingValue = "true")
public class ClickHouseFusedTickerWriter implements FusedTickerClickHouseWriter {

    private final JdbcTemplate jdbcTemplate;
    private final Counter writeFailures;
    private final long errorLogIntervalMs;
    private final AtomicLong lastErrorLogAt = new AtomicLong(0L);

    public ClickHouseFusedTickerWriter(
            @Qualifier("collectorClickHouseJdbcTemplate") JdbcTemplate jdbcTemplate,
            MeterRegistry meterRegistry,
            @Value("${collector.fusion.clickhouse.error-log-interval-ms:60000}") long errorLogIntervalMs) {
        this.jdbcTemplate = jdbcTemplate;
        this.writeFailures = Counter.builder("collector.fusion.archive.write.failures")
                .description("融合报价快照写入 ClickHouse 失败的次数")
                .register(meterRegistry);
        this.errorLogIntervalMs = Math.max(1_000L, errorLogIntervalMs);
    }

    @Override
    public void write(FusedTickerSnapshot snapshot) {
        if (snapshot == null || snapshot.stdSymbol() == null || snapshot.stdSymbol().isBlank()
                || snapshot.fusedPrice() == null || snapshot.fusedPrice().compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        String sql = buildInsertSql(snapshot);
        try {
            jdbcTemplate.update(sql);
        } catch (DataAccessException ex) {
            writeFailures.increment();
            long now = System.currentTimeMillis();
            long previous = lastErrorLogAt.get();
            if (now - previous >= errorLogIntervalMs && lastErrorLogAt.compareAndSet(previous, now)) {
                log.warn("融合报价快照归档失败，交易对={}，异常类型={}",
                        snapshot.stdSymbol(), ex.getClass().getSimpleName());
            }
        }
    }

    String buildInsertSql(FusedTickerSnapshot snapshot) {
        Instant ts = snapshot.timestamp() == null ? Instant.now() : snapshot.timestamp();
        return "INSERT INTO dws_fused_ticker_1s "
                + "(std_symbol, fused_price, source_prices, source_weights, confidence, ts) VALUES ("
                + quote(snapshot.stdSymbol()) + ", "
                + decimal128(snapshot.fusedPrice(), 8) + ", "
                + decimalMap(snapshot.sourcePrices(), 8, true) + ", "
                + decimalMap(snapshot.sourceWeights(), 6, false) + ", "
                + "toDecimal32(" + scale(snapshot.confidence(), 4) + ", 4), "
                + "toDateTime(" + ts.getEpochSecond() + ", 'UTC'))";
    }

    private String decimalMap(Map<String, BigDecimal> values, int scale, boolean wideDecimal) {
        if (values == null || values.isEmpty()) {
            return "map()";
        }
        return values.entrySet().stream()
                .sorted(Comparator.comparing(Map.Entry::getKey))
                .map(entry -> quote(entry.getKey()) + ", "
                        + (wideDecimal ? decimal128(entry.getValue(), scale) : decimal64(entry.getValue(), scale)))
                .collect(Collectors.joining(", ", "map(", ")"));
    }

    private String decimal128(BigDecimal value, int scale) {
        return "toDecimal128(" + scale(value, scale) + ", " + scale + ")";
    }

    private String decimal64(BigDecimal value, int scale) {
        return "toDecimal64(" + scale(value, scale) + ", " + scale + ")";
    }

    private String scale(BigDecimal value, int scale) {
        BigDecimal safe = value == null ? BigDecimal.ZERO : value;
        return safe.setScale(scale, RoundingMode.HALF_UP).toPlainString();
    }

    private String quote(String value) {
        String safe = value == null ? "" : value.replace("\\", "\\\\").replace("'", "\\'");
        return "'" + safe + "'";
    }
}
