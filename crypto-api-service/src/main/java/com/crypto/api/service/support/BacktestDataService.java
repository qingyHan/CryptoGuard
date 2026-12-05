package com.crypto.api.service.support;

import com.crypto.api.config.BacktestLimitsProperties;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.exception.BizCode;
import com.crypto.api.exception.BusinessException;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.service.support.BacktestRunPersistenceService.BacktestDataMeta;
import com.crypto.api.support.JdbcTimes;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import com.crypto.common.utils.SymbolUtils;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;

/**
 * 回测数据加载服务
 *
 * <p>将回测 Controller 中的数据查询与转换逻辑（SQL + Bar 聚合）下沉至此服务层，
     * 遵循架构约定：Controller 只负责请求校验与响应组装，数据访问逻辑不出现在 Controller 中。</p>
 *
 * <h3>职责</h3>
 * <ol>
 * <li>参数标准化（interval / engineMode / dataSource）</li>
 * <li>从 ClickHouse 加载 K 线数据或原始成交明细</li>
 * <li>将成交明细聚合为 Bar 或 Tick 序列</li>
 * <li>填充 {@link BacktestDataMeta}（数据量、时间范围、版本哈希）</li>
 * </ol>
 */
@Slf4j
@Service
public class BacktestDataService {

    private static final String DATA_VERSION_FORMAT = "bars-v1-sha256:";

    private final ClickHouseRepository clickHouseRepository;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final BacktestLimitsProperties limits;

    public BacktestDataService(ClickHouseRepository clickHouseRepository,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            BacktestLimitsProperties limits) {
        this.clickHouseRepository = clickHouseRepository;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.limits = limits;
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
            boolean tick = "TICK".equalsIgnoreCase(engineMode);
            List<TradeTick> ticks = loadHistoricalTrades(params,
                    tick ? limits.getTickMaxRows() : limits.getTradeMaxRows(), tick ? "TICK" : "成交聚合");
            dataMeta.rawCount = ticks.size();
            List<KlineData> bars;
            if (tick) {
                dataMeta.interval = "tick";
                bars = convertTicksToBars(ticks, params.getSymbol());
            } else {
                bars = aggregateTradesToBars(ticks, params.getSymbol(), interval);
            }
            fillDataMeta(dataMeta, bars);
            dataMeta.dataVersion = computeDataVersion(params, dataMeta, bars);
            return bars;
        }

        List<KlineData> bars = clickHouseRepository.queryCanonicalKlineData(
                params.getSymbol(),
                interval,
                DateTimeUtil.timestampToUtcDateTime(params.getStartTime()),
                DateTimeUtil.timestampToUtcDateTime(params.getEndTime()),
                limits.getKlineMaxRows() + 1);
        if (bars.size() > limits.getKlineMaxRows()) {
            throw tooLarge("K 线", "根", limits.getKlineMaxRows(), null);
        }
        bars = new ArrayList<>(bars);
        bars.sort(java.util.Comparator.comparing(KlineData::getOpenTime));

        fillDataMeta(dataMeta, bars);
        dataMeta.dataVersion = computeDataVersion(params, dataMeta, bars);
        return bars;
    }

    // ── Normalization helpers (package-visible for controller reuse) ──────────

    public static String normalizeInterval(String interval) {
        if (interval == null || interval.isBlank()) return "1m";
        return interval.trim();
    }

    public static String normalizeEngineMode(String mode) {
        if (mode == null || mode.isBlank()) return "BAR";
        String n = mode.trim().toUpperCase(Locale.ROOT);
        return "TICK".equals(n) ? "TICK" : "BAR";
    }

    public static String normalizeDataSource(String source) {
        if (source == null || source.isBlank()) return "KLINE";
        String n = source.trim().toUpperCase(Locale.ROOT);
        return "TRADE".equals(n) ? "TRADE" : "KLINE";
    }

    // ── Private implementation ────────────────────────────────────────────────

    private List<TradeTick> loadHistoricalTrades(BacktestParams params, int maxRows, String modeLabel) {
        String dbSymbol = normalizeSymbol(params.getSymbol());
        String startStr = JdbcTimes.clickHouseDateTime64(DateTimeUtil.timestampToUtcDateTime(params.getStartTime()));
        String endStr = JdbcTimes.clickHouseDateTime64(DateTimeUtil.timestampToUtcDateTime(params.getEndTime()));
        // 读 DWD（ReplacingMergeTree 按 event_id 去重，FINAL 保证读到去重后的结果）。legacy trade_details
        // 是普通 MergeTree，Flink at-least-once 重放的重复行会让回测重复成交。
        String where = "FROM dwd_trade_norm FINAL WHERE std_symbol = ? "
                + "AND event_time >= toDateTime64(?, 9, 'UTC') AND event_time <= toDateTime64(?, 9, 'UTC') ";
        // 先计数再载入：超预算时在占用任何内存之前拒绝，避免整段成交进入堆后才失败。
        Long total = clickHouseJdbcTemplate.queryForObject(
                "SELECT count() " + where, Long.class, dbSymbol, startStr, endStr);
        if (total != null && total > maxRows) {
            throw tooLarge(modeLabel + "成交", "笔", maxRows, total);
        }
        // 计数与载入之间仍可能有新成交写入，多取一行用于识别，不做静默截断。
        String sql = "SELECT event_time, price, qty AS quantity " + where +
                "ORDER BY event_time ASC, exchange ASC, event_id ASC LIMIT " + (maxRows + 1);
        List<TradeTick> ticks = clickHouseJdbcTemplate.query(sql, (rs, rowNum) -> {
            // ClickHouse 存 UTC 墙钟，按 LocalDateTime 读取，避免 JVM 默认时区参与换算。
            LocalDateTime eventTime = rs.getObject("event_time", LocalDateTime.class);
            BigDecimal price = rs.getBigDecimal("price");
            BigDecimal qty   = rs.getBigDecimal("quantity");
            return new TradeTick(eventTime, price, qty);
        }, dbSymbol, startStr, endStr);
        if (ticks.size() > maxRows) {
            throw tooLarge(modeLabel + "成交", "笔", maxRows, null);
        }
        return ticks;
    }

    private static BusinessException tooLarge(String what, String unit, int limit, Long actual) {
        String actualText = actual == null ? "超过" + limit + unit : "共 " + actual + " " + unit;
        return new BusinessException(BizCode.BACKTEST_DATA_TOO_LARGE,
                "回测数据量超过上限：该区间的" + what + actualText + "，上限为 " + limit + " " + unit
                        + "。请缩短时间范围，或改用更粗的 K 线周期。");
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
                    .trades(1).insertTime(DateTimeUtil.nowUtc())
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
                .trades(trades).insertTime(DateTimeUtil.nowUtc())
                .build();
    }

    private LocalDateTime floorToInterval(LocalDateTime time, int minutes) {
        long timestamp = DateTimeUtil.utcDateTimeToTimestamp(time);
        long bucketMillis = (timestamp / (minutes * 60_000L)) * (minutes * 60_000L);
        return DateTimeUtil.timestampToUtcDateTime(bucketMillis);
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

    /** 哈希实际送入引擎的有序序列；排除装载时刻，数值不因数据库小数位数改变身份。 */
    private String computeDataVersion(BacktestParams params, BacktestDataMeta meta, List<KlineData> bars) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (var output = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                writeFingerprintField(output, DATA_VERSION_FORMAT);
                writeFingerprintField(output, normalizeSymbol(params.getSymbol()));
                writeFingerprintField(output, meta.interval);
                writeFingerprintField(output, meta.dataSource);
                writeFingerprintField(output, meta.engineMode);
                output.writeLong(params.getStartTime());
                output.writeLong(params.getEndTime());
                output.writeInt(meta.rawCount);
                output.writeInt(bars.size());
                for (KlineData bar : bars) {
                    writeFingerprintField(output, normalizeSymbol(bar.getSymbol()));
                    writeFingerprintField(output, bar.getInterval());
                    writeFingerprintField(output, bar.getOpenTime());
                    writeFingerprintField(output, bar.getCloseTime());
                    writeFingerprintField(output, bar.getOpen());
                    writeFingerprintField(output, bar.getHigh());
                    writeFingerprintField(output, bar.getLow());
                    writeFingerprintField(output, bar.getClose());
                    writeFingerprintField(output, bar.getVolume());
                    writeFingerprintField(output, bar.getQuoteVolume());
                    writeFingerprintField(output, bar.getTrades());
                }
            }
            return DATA_VERSION_FORMAT + HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException | IOException ex) {
            throw new IllegalStateException("Backtest input fingerprint could not be computed", ex);
        }
    }

    /** 长度前缀与独立空值标记避免字段分隔符或缺值形成相同编码。 */
    private static void writeFingerprintField(DataOutputStream output, Object value) throws IOException {
        if (value == null) {
            output.writeInt(-1);
            return;
        }
        String text = value instanceof BigDecimal decimal ? decimal.stripTrailingZeros().toString() : value.toString();
        byte[] encoded = text.getBytes(StandardCharsets.UTF_8);
        output.writeInt(encoded.length);
        output.write(encoded);
    }

    private static String normalizeSymbol(String symbol) {
        return SymbolUtils.normalizeSymbol(symbol);
    }

    /** Value object representing a single raw trade tick. */
    public record TradeTick(LocalDateTime eventTime, BigDecimal price, BigDecimal qty) {}
}
