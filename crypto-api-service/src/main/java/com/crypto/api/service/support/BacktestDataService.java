package com.crypto.api.service.support;

import com.crypto.api.dto.BacktestParams;
import com.crypto.api.service.support.BacktestRunPersistenceService.BacktestDataMeta;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.SymbolUtils;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * 回测数据加载服务
 *
 * <p>将 BacktestV2Controller 中的数据查询与转换逻辑（SQL + Bar 聚合）下沉至此服务层，
 * 遵循 A1 架构约定：Controller 只负责请求校验与响应组装，数据访问逻辑不出现在 Controller 中。</p>
 *
 * <h3>职责</h3>
 * <ol>
 *   <li>参数标准化（interval / engineMode / dataSource）</li>
 *   <li>从 ClickHouse 加载 K 线数据或原始成交明细</li>
 *   <li>将成交明细聚合为 Bar 或 Tick 序列</li>
 *   <li>填充 {@link BacktestDataMeta}（数据量、时间范围、版本哈希）</li>
 * </ol>
 */
@Slf4j
@Service
public class BacktestDataService {

    private final JdbcTemplate clickHouseJdbcTemplate;

    public BacktestDataService(@Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate) {
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
    }

    // ── Public API ────────────────────────────────────────────────────────────

    /**
     * 加载历史 K 线数据并标准化入参、填充元信息。
     *
     * @param params   回测参数（此方法会就地标准化 interval/engineMode/dataSource 字段）
     * @param dataMeta 元信息容器（由调用方创建，此方法负责填充）
     * @return 按时间升序排列的 K 线序列
     */
    public List<KlineData> loadHistoricalKlines(BacktestParams params, BacktestDataMeta dataMeta) {
        // Normalize params in-place so the controller and strategy methods see consistent values.
        params.setInterval(normalizeInterval(params.getInterval()));
        params.setEngineMode(normalizeEngineMode(params.getEngineMode()));
        params.setDataSource(normalizeDataSource(params.getDataSource()));

        String engineMode = params.getEngineMode();
        String dataSource = params.getDataSource();
        String interval   = params.getInterval();

        dataMeta.engineMode = engineMode;
        dataMeta.dataSource = dataSource;
        dataMeta.interval   = interval;

        if ("TRADE".equalsIgnoreCase(dataSource)) {
            List<TradeTick> ticks = loadHistoricalTrades(params);
            dataMeta.rawCount = ticks.size();
            List<KlineData> bars;
            if ("TICK".equalsIgnoreCase(engineMode)) {
                dataMeta.interval = "tick";
                bars = convertTicksToBars(ticks, params.getSymbol());
            } else {
                bars = aggregateTradesToBars(ticks, params.getSymbol(), interval);
            }
            fillDataMeta(dataMeta, bars);
            dataMeta.dataVersion = computeDataVersion(params, dataMeta);
            return bars;
        }

        String dbSymbol = normalizeSymbol(params.getSymbol());
        String startStr = com.crypto.common.utils.DateTimeUtil.timestampToString(params.getStartTime());
        String endStr   = com.crypto.common.utils.DateTimeUtil.timestampToString(params.getEndTime());

        String sql = "SELECT symbol, `interval`, open_time, open, high, low, close, volume, " +
                "quote_volume, insert_time " +
                "FROM kline_data " +
                "WHERE symbol = ? AND open_time >= ? AND open_time <= ? " +
                "ORDER BY open_time ASC";

        List<KlineData> bars = clickHouseJdbcTemplate.query(sql, (rs, rowNum) -> {
            KlineData kline = new KlineData();
            kline.setSymbol(rs.getString("symbol"));
            kline.setInterval(rs.getString("interval"));

            Timestamp openTime = rs.getTimestamp("open_time");
            if (openTime != null) {
                kline.setOpenTime(openTime.toLocalDateTime());
                kline.setCloseTime(openTime.toLocalDateTime());
            }

            kline.setOpen(rs.getBigDecimal("open"));
            kline.setHigh(rs.getBigDecimal("high"));
            kline.setLow(rs.getBigDecimal("low"));
            kline.setClose(rs.getBigDecimal("close"));
            kline.setVolume(rs.getBigDecimal("volume"));
            kline.setQuoteVolume(rs.getBigDecimal("quote_volume"));
            kline.setTrades(0);

            Timestamp insertTime = rs.getTimestamp("insert_time");
            kline.setInsertTime(insertTime != null ? insertTime.toLocalDateTime() : LocalDateTime.now());
            return kline;
        }, dbSymbol, startStr, endStr);

        fillDataMeta(dataMeta, bars);
        dataMeta.dataVersion = computeDataVersion(params, dataMeta);
        return bars;
    }

    // ── Normalization helpers (package-visible for controller reuse) ──────────

    public static String normalizeInterval(String interval) {
        if (interval == null || interval.isBlank()) return "1m";
        return interval.trim();
    }

    public static String normalizeEngineMode(String mode) {
        if (mode == null || mode.isBlank()) return "BAR";
        String n = mode.trim().toUpperCase();
        return "TICK".equals(n) ? "TICK" : "BAR";
    }

    public static String normalizeDataSource(String source) {
        if (source == null || source.isBlank()) return "KLINE";
        String n = source.trim().toUpperCase();
        return "TRADE".equals(n) ? "TRADE" : "KLINE";
    }

    // ── Private implementation ────────────────────────────────────────────────

    private List<TradeTick> loadHistoricalTrades(BacktestParams params) {
        String dbSymbol = normalizeSymbol(params.getSymbol());
        String startStr = com.crypto.common.utils.DateTimeUtil.timestampToString(params.getStartTime());
        String endStr   = com.crypto.common.utils.DateTimeUtil.timestampToString(params.getEndTime());
        String sql = "SELECT event_time, price, quantity FROM trade_details " +
                "WHERE symbol = ? AND event_time >= ? AND event_time <= ? ORDER BY event_time ASC";
        return clickHouseJdbcTemplate.query(sql, (rs, rowNum) -> {
            LocalDateTime eventTime = rs.getTimestamp("event_time").toLocalDateTime();
            BigDecimal price = rs.getBigDecimal("price");
            BigDecimal qty   = rs.getBigDecimal("quantity");
            return new TradeTick(eventTime, price, qty);
        }, dbSymbol, startStr, endStr);
    }

    private List<KlineData> aggregateTradesToBars(List<TradeTick> ticks, String symbol, String interval) {
        if (ticks == null || ticks.isEmpty()) return List.of();
        int minutes = getMinutesPerBar(interval);
        if (minutes <= 0) minutes = 1;

        List<KlineData> bars   = new ArrayList<>();
        TradeTick first        = ticks.get(0);
        LocalDateTime barStart = floorToInterval(first.eventTime(), minutes);
        LocalDateTime barEnd   = barStart.plusMinutes(minutes);

        BigDecimal open = null, high = null, low = null, close = null;
        BigDecimal volume = BigDecimal.ZERO, quoteVolume = BigDecimal.ZERO;
        int trades = 0;

        for (TradeTick tick : ticks) {
            if (!tick.eventTime().isBefore(barEnd)) {
                bars.add(buildBar(symbol, interval, barStart, barEnd, open, high, low, close,
                        volume, quoteVolume, trades));
                barStart     = floorToInterval(tick.eventTime(), minutes);
                barEnd       = barStart.plusMinutes(minutes);
                open = null; high = null; low = null; close = null;
                volume = BigDecimal.ZERO; quoteVolume = BigDecimal.ZERO; trades = 0;
            }
            BigDecimal price = tick.price();
            BigDecimal qty   = tick.qty();
            if (open == null) open = price;
            close = price;
            high  = (high == null) ? price : high.max(price);
            low   = (low == null)  ? price : low.min(price);
            if (qty != null) {
                volume = volume.add(qty);
                if (price != null) quoteVolume = quoteVolume.add(price.multiply(qty));
            }
            trades++;
        }
        if (open != null) {
            bars.add(buildBar(symbol, interval, barStart, barEnd, open, high, low, close,
                    volume, quoteVolume, trades));
        }
        return bars;
    }

    private List<KlineData> convertTicksToBars(List<TradeTick> ticks, String symbol) {
        if (ticks == null || ticks.isEmpty()) return List.of();
        List<KlineData> bars = new ArrayList<>(ticks.size());
        for (TradeTick tick : ticks) {
            if (tick == null || tick.price() == null) continue;
            BigDecimal price = tick.price();
            BigDecimal qty   = tick.qty() == null ? BigDecimal.ZERO : tick.qty();
            LocalDateTime ts = tick.eventTime();
            bars.add(KlineData.builder()
                    .symbol(symbol).interval("tick")
                    .openTime(ts).closeTime(ts)
                    .open(price).high(price).low(price).close(price)
                    .volume(qty).quoteVolume(price.multiply(qty))
                    .trades(1).insertTime(LocalDateTime.now())
                    .build());
        }
        return bars;
    }

    private KlineData buildBar(String symbol, String interval,
            LocalDateTime openTime, LocalDateTime closeTime,
            BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
            BigDecimal volume, BigDecimal quoteVolume, int trades) {
        return KlineData.builder()
                .symbol(symbol).interval(interval)
                .openTime(openTime).closeTime(closeTime)
                .open(open).high(high).low(low).close(close)
                .volume(volume).quoteVolume(quoteVolume)
                .trades(trades).insertTime(LocalDateTime.now())
                .build();
    }

    private LocalDateTime floorToInterval(LocalDateTime time, int minutes) {
        long epochSec = time.atZone(ZoneId.systemDefault()).toEpochSecond();
        long bucket   = (epochSec / (minutes * 60L)) * (minutes * 60L);
        return LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(bucket), ZoneId.systemDefault());
    }

    private int getMinutesPerBar(String interval) {
        if (interval == null) return 1;
        return switch (interval) {
            case "1m"  -> 1;
            case "5m"  -> 5;
            case "15m" -> 15;
            case "30m" -> 30;
            case "1h"  -> 60;
            case "4h"  -> 240;
            case "1d"  -> 1440;
            default    -> 1;
        };
    }

    private void fillDataMeta(BacktestDataMeta meta, List<KlineData> bars) {
        meta.dataCount = (bars == null) ? 0 : bars.size();
        if (bars == null || bars.isEmpty()) return;
        meta.dataStart = bars.get(0).getOpenTime();
        meta.dataEnd   = bars.get(bars.size() - 1).getCloseTime();
    }

    private String computeDataVersion(BacktestParams params, BacktestDataMeta meta) {
        try {
            String seed = String.join("|",
                    safe(params.getSymbol()), safe(meta.interval),
                    safe(meta.dataSource), safe(meta.engineMode),
                    String.valueOf(params.getStartTime()), String.valueOf(params.getEndTime()),
                    String.valueOf(meta.dataCount), String.valueOf(meta.rawCount),
                    String.valueOf(meta.dataStart), String.valueOf(meta.dataEnd));
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hashed) sb.append(String.format("%02x", b));
            return sb.substring(0, 16);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private static String normalizeSymbol(String symbol) {
        return SymbolUtils.normalizeSymbol(symbol);
    }

    private static String safe(String value) {
        return value == null ? "" : value;
    }

    /** Value object representing a single raw trade tick. */
    public record TradeTick(LocalDateTime eventTime, BigDecimal price, BigDecimal qty) {}
}
