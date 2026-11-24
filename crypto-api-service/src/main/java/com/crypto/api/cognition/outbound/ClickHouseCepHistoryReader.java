package com.crypto.api.cognition.outbound;

import com.crypto.cognition.port.outbound.CepHistoryReader;
import com.crypto.common.cep.CepMetricSeries;
import com.crypto.common.cep.CepRuleDefinition;
import com.crypto.common.utils.DateTimeUtil;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/** CEP 历史事实出口；最新整行版本，禁止静默换源或返回部分查询。 */
@Repository
public class ClickHouseCepHistoryReader implements CepHistoryReader {
    private static final Map<String, String> TABLES = Map.of(
            "1m", "dws_kline_1m", "5m", "dws_kline_5m", "15m", "dws_kline_15m", "1h", "dws_kline_1h");
    private final JdbcTemplate jdbc;

    public ClickHouseCepHistoryReader(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<CepMetricSeries.Bar> read(CepRuleDefinition rule, LocalDateTime fromOpenInclusive,
                                          LocalDateTime untilOpenExclusive) {
        rule.validate();
        long spanMinutes = Duration.between(fromOpenInclusive, untilOpenExclusive).toMinutes();
        if (spanMinutes < 1 || spanMinutes > (30L * 1440 + 3L * CepRuleDefinition.MAX_WINDOW_MINUTES)) {
            throw new IllegalArgumentException("CEP history range exceeds bounded replay and warmup");
        }
        long maximumRows = spanMinutes / rule.intervalMinutes() + 1;
        String sql = "SELECT open_time, tupleElement(latest,1) AS open, tupleElement(latest,2) AS high, "
                + "tupleElement(latest,3) AS low, tupleElement(latest,4) AS close, tupleElement(latest,5) AS volume "
                + "FROM (SELECT open_time, argMax(tuple(open,high,low,close,volume), version) AS latest FROM "
                + TABLES.get(rule.interval())
                + " WHERE std_symbol = ? AND open_time >= toDateTime(?, 'UTC') AND open_time < toDateTime(?, 'UTC')"
                + " GROUP BY open_time) ORDER BY open_time ASC LIMIT ?";
        List<CepMetricSeries.Bar> bars = jdbc.query(sql, (rs, index) -> new CepMetricSeries.Bar(
                DateTimeUtil.utcDateTimeToInstant(rs.getObject("open_time", LocalDateTime.class)).toEpochMilli(),
                rs.getBigDecimal("open"), rs.getBigDecimal("high"), rs.getBigDecimal("low"),
                rs.getBigDecimal("close"), rs.getBigDecimal("volume")),
                rule.symbol(), DateTimeUtil.format(fromOpenInclusive), DateTimeUtil.format(untilOpenExclusive), maximumRows);
        if (bars.size() >= maximumRows) {
            throw new IllegalStateException("CEP history cannot be accepted as a complete aligned range");
        }
        return List.copyOf(bars);
    }
}
