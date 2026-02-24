package com.crypto.api.controller;

import com.crypto.api.dto.ApiResponse;
import com.crypto.api.dto.BacktestParams;
import com.crypto.api.dto.BacktestResult;
import com.crypto.api.dto.EquityPoint;
import com.crypto.api.dto.Trade;
import com.crypto.api.entity.BacktestRun;
import com.crypto.api.entity.BacktestRunTag;
import com.crypto.api.repository.BacktestRunMapper;
import com.crypto.api.repository.BacktestRunTagMapper;
import com.crypto.api.security.CurrentUserContext;
import com.crypto.api.service.BuildInfoService;
import com.crypto.api.service.BacktestRunStore;
import com.crypto.api.service.BacktestService;
import com.crypto.common.entity.KlineData;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.sql.Timestamp;
import java.math.BigDecimal;
import java.security.MessageDigest;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.UUID;

/**
 * 回测接口 v2
 */
@Slf4j
@RestController
@RequestMapping("/api/v2/backtests")
public class BacktestV2Controller {

    private final BacktestService backtestService;
    private final JdbcTemplate clickHouseJdbcTemplate;
    private final BacktestRunStore backtestRunStore;
    private final BacktestRunMapper backtestRunMapper;
    private final BacktestRunTagMapper backtestRunTagMapper;
    private final BuildInfoService buildInfoService;

    public BacktestV2Controller(BacktestService backtestService,
            @Qualifier("clickHouseJdbcTemplate") JdbcTemplate clickHouseJdbcTemplate,
            BacktestRunStore backtestRunStore,
            BacktestRunMapper backtestRunMapper,
            BacktestRunTagMapper backtestRunTagMapper,
            BuildInfoService buildInfoService) {
        this.backtestService = backtestService;
        this.clickHouseJdbcTemplate = clickHouseJdbcTemplate;
        this.backtestRunStore = backtestRunStore;
        this.backtestRunMapper = backtestRunMapper;
        this.backtestRunTagMapper = backtestRunTagMapper;
        this.buildInfoService = buildInfoService;
    }

    @PostMapping("/runs")
    public ApiResponse<Map<String, Object>> createRun(@RequestBody BacktestParams params) {
        try {
            if (params == null) {
                return ApiResponse.badRequest("params is required");
            }
            if (params.getSymbol() == null || params.getSymbol().isBlank()) {
                return ApiResponse.badRequest("symbol is required");
            }
            if (params.getStartTime() <= 0 || params.getEndTime() <= 0
                    || params.getStartTime() >= params.getEndTime()) {
                return ApiResponse.badRequest("invalid time range");
            }
            if (params.getInitialCash() == null) {
                params.setInitialCash(BigDecimal.valueOf(10000));
            }
            params.setInterval(normalizeInterval(params.getInterval()));
            params.setEngineMode(normalizeEngineMode(params.getEngineMode()));
            params.setDataSource(normalizeDataSource(params.getDataSource()));
            BacktestDataMeta dataMeta = new BacktestDataMeta();
            List<KlineData> klines = loadHistoricalKlines(params, dataMeta);
            if (klines.isEmpty()) {
                return ApiResponse.badRequest("No historical data found for the specified period");
            }

            String strategyType = params.getStrategyType() == null ? "MACD" : params.getStrategyType().toUpperCase();
            params.setStrategyType(strategyType);
            String engineMode = dataMeta.engineMode;
            boolean tickMode = "TICK".equalsIgnoreCase(engineMode);
            BacktestResult result;
            if ("RSI".equals(strategyType)) {
                result = tickMode
                        ? backtestService.runRSIBacktestEventDriven(klines, params)
                        : backtestService.runRSIBacktest(klines, params);
            } else {
                result = tickMode
                        ? backtestService.runMACDBacktestEventDriven(klines, params)
                        : backtestService.runMACDBacktest(klines, params);
            }

            String runId = UUID.randomUUID().toString().replace("-", "");
            backtestRunStore.put(runId, result);
            persistRun(runId, params, result, dataMeta);

            Map<String, Object> payload = new HashMap<>();
            payload.put("runId", runId);
            payload.put("status", "COMPLETED");
            payload.put("totalReturn", result.getTotalReturn());
            payload.put("maxDrawdown", result.getMaxDrawdown());
            payload.put("sharpeRatio", result.getSharpeRatio());
            payload.put("sortinoRatio", result.getSortinoRatio());
            payload.put("calmarRatio", result.getCalmarRatio());
            payload.put("profitFactor", result.getProfitFactor());
            payload.put("finalCapital", result.getFinalCapital());
            payload.put("totalFees", result.getTotalFees());
            payload.put("totalSlippage", result.getTotalSlippage());
            payload.put("totalTrades", result.getTotalTrades());
            payload.put("engineMode", dataMeta.engineMode);
            payload.put("dataSource", dataMeta.dataSource);
            payload.put("dataVersion", dataMeta.dataVersion);
            return ApiResponse.success(payload);
        } catch (Exception e) {
            log.error("create v2 backtest run failed", e);
            return ApiResponse.error("Failed to run backtest: " + e.getMessage());
        }
    }

    @GetMapping("/runs/{runId}")
    public ApiResponse<BacktestResult> getRun(@PathVariable String runId) {
        if (!canAccessRun(runId)) {
            return ApiResponse.notFound("run not found: " + runId);
        }
        BacktestResult result = backtestRunStore.get(runId);
        if (result == null) {
            return ApiResponse.notFound("run not found: " + runId);
        }
        return ApiResponse.success(result);
    }

    @GetMapping("/runs/{runId}/trades")
    public ApiResponse<List<Trade>> getRunTrades(@PathVariable String runId) {
        if (!canAccessRun(runId)) {
            return ApiResponse.notFound("run not found: " + runId);
        }
        BacktestResult result = backtestRunStore.get(runId);
        if (result == null) {
            return ApiResponse.notFound("run not found: " + runId);
        }
        return ApiResponse.success(result.getTrades());
    }

    @GetMapping("/runs/{runId}/equity")
    public ApiResponse<List<EquityPoint>> getRunEquity(@PathVariable String runId) {
        if (!canAccessRun(runId)) {
            return ApiResponse.notFound("run not found: " + runId);
        }
        BacktestResult result = backtestRunStore.get(runId);
        if (result == null) {
            return ApiResponse.notFound("run not found: " + runId);
        }
        return ApiResponse.success(result.getEquityCurve());
    }

    @SuppressWarnings("deprecation")
    private List<KlineData> loadHistoricalKlines(BacktestParams params, BacktestDataMeta dataMeta) {
        String engineMode = normalizeEngineMode(params.getEngineMode());
        String dataSource = normalizeDataSource(params.getDataSource());
        String interval = normalizeInterval(params.getInterval());
        dataMeta.engineMode = engineMode;
        dataMeta.dataSource = dataSource;
        dataMeta.interval = interval;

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
        String endStr = com.crypto.common.utils.DateTimeUtil.timestampToString(params.getEndTime());

        String sql = "SELECT " +
                "symbol, `interval`, open_time, open, high, low, close, volume, " +
                "quote_volume, insert_time " +
                "FROM kline_data " +
                "WHERE symbol = ? " +
                "AND open_time >= ? " +
                "AND open_time <= ? " +
                "ORDER BY open_time ASC";

        List<KlineData> bars = clickHouseJdbcTemplate.query(
                sql,
                new Object[] { dbSymbol, startStr, endStr },
                (rs, rowNum) -> {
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
                    if (insertTime != null) {
                        kline.setInsertTime(insertTime.toLocalDateTime());
                    } else {
                        kline.setInsertTime(LocalDateTime.now());
                    }
                    return kline;
                });
        fillDataMeta(dataMeta, bars);
        dataMeta.dataVersion = computeDataVersion(params, dataMeta);
        return bars;
    }

    private String normalizeSymbol(String symbol) {
        if (symbol == null) {
            return null;
        }
        if (symbol.contains("-")) {
            return symbol;
        }
        if (symbol.endsWith("USDT")) {
            return symbol.replace("USDT", "-USDT");
        }
        if (symbol.endsWith("BTC")) {
            return symbol.replace("BTC", "-BTC");
        }
        if (symbol.endsWith("ETH")) {
            return symbol.replace("ETH", "-ETH");
        }
        return symbol;
    }

    private void persistRun(String runId, BacktestParams params, BacktestResult result, BacktestDataMeta dataMeta) {
        try {
            Long tenantId = CurrentUserContext.tenantIdOrDefault();
            Long userId = CurrentUserContext.userIdOrNull();
            LocalDateTime start = toDateTime(params.getStartTime());
            LocalDateTime end = toDateTime(params.getEndTime());
            BigDecimal initialCash = params.getInitialCash() == null
                    ? BigDecimal.valueOf(10000)
                    : params.getInitialCash();
            BigDecimal finalCash = BigDecimal.valueOf(result.getFinalCapital());
            String paramsSnapshot = buildParamsSnapshot(params);
            String dataSnapshot = buildDataSnapshot(params, dataMeta);
            String codeVersion = buildInfoService.getCodeVersion();
            String buildTime = buildInfoService.getBuildTime();
            String paramsHash = computeParamsHash(paramsSnapshot, dataSnapshot, codeVersion);
            if (dataMeta != null) {
                dataMeta.paramsSnapshot = paramsSnapshot;
                dataMeta.dataSnapshot = dataSnapshot;
                dataMeta.codeVersion = codeVersion;
                dataMeta.buildTime = buildTime;
                dataMeta.paramsHash = paramsHash;
            }

            BacktestRun run = BacktestRun.builder()
                    .runId(runId)
                    .tenantId(tenantId)
                    .userId(userId)
                    .strategyType(params.getStrategyType())
                    .symbol(params.getSymbol())
                    .intervalVal(dataMeta.interval)
                    .startTime(start)
                    .endTime(end)
                    .initialCash(initialCash)
                    .finalCash(finalCash)
                    .totalReturn(BigDecimal.valueOf(result.getTotalReturn()))
                    .maxDrawdown(BigDecimal.valueOf(result.getMaxDrawdown()))
                    .sharpeRatio(BigDecimal.valueOf(result.getSharpeRatio()))
                    .paramsJson(paramsSnapshot)
                    .dataSnapshot(dataSnapshot)
                    .codeVersion(codeVersion)
                    .status("SUCCESS")
                    .createdAt(LocalDateTime.now())
                    .updatedAt(LocalDateTime.now())
                    .build();
            backtestRunMapper.insert(run);
            persistRunTags(runId, params, dataMeta);
        } catch (Exception ex) {
            log.warn("Persist backtest run failed: {}", ex.getMessage());
        }
    }

    private void persistRunTags(String runId, BacktestParams params, BacktestDataMeta dataMeta) {
        if (params == null) {
            return;
        }
        try {
            LocalDateTime now = LocalDateTime.now();
            if (dataMeta != null) {
                if (dataMeta.dataVersion != null && !dataMeta.dataVersion.isBlank()) {
                    backtestRunTagMapper.insert(BacktestRunTag.builder()
                            .runId(runId)
                            .tagKey("data_version")
                            .tagValue(dataMeta.dataVersion)
                            .createdAt(now)
                            .build());
                }
                backtestRunTagMapper.insert(BacktestRunTag.builder()
                        .runId(runId)
                        .tagKey("engine_mode")
                        .tagValue(dataMeta.engineMode)
                        .createdAt(now)
                        .build());
                backtestRunTagMapper.insert(BacktestRunTag.builder()
                        .runId(runId)
                        .tagKey("data_source")
                        .tagValue(dataMeta.dataSource)
                        .createdAt(now)
                        .build());
                backtestRunTagMapper.insert(BacktestRunTag.builder()
                        .runId(runId)
                        .tagKey("data_count")
                        .tagValue(String.valueOf(dataMeta.dataCount))
                        .createdAt(now)
                        .build());
                if (dataMeta.rawCount > 0) {
                    backtestRunTagMapper.insert(BacktestRunTag.builder()
                            .runId(runId)
                            .tagKey("raw_count")
                            .tagValue(String.valueOf(dataMeta.rawCount))
                            .createdAt(now)
                            .build());
                }
                if (dataMeta.dataStart != null) {
                    backtestRunTagMapper.insert(BacktestRunTag.builder()
                            .runId(runId)
                            .tagKey("data_start")
                            .tagValue(formatDateTime(dataMeta.dataStart))
                            .createdAt(now)
                            .build());
                }
                if (dataMeta.dataEnd != null) {
                    backtestRunTagMapper.insert(BacktestRunTag.builder()
                            .runId(runId)
                            .tagKey("data_end")
                            .tagValue(formatDateTime(dataMeta.dataEnd))
                            .createdAt(now)
                            .build());
                }
                if (dataMeta.codeVersion != null && !dataMeta.codeVersion.isBlank()) {
                    backtestRunTagMapper.insert(BacktestRunTag.builder()
                            .runId(runId)
                            .tagKey("code_version")
                            .tagValue(dataMeta.codeVersion)
                            .createdAt(now)
                            .build());
                }
                if (dataMeta.buildTime != null && !dataMeta.buildTime.isBlank()) {
                    backtestRunTagMapper.insert(BacktestRunTag.builder()
                            .runId(runId)
                            .tagKey("build_time")
                            .tagValue(dataMeta.buildTime)
                            .createdAt(now)
                            .build());
                }
                if (dataMeta.paramsHash != null && !dataMeta.paramsHash.isBlank()) {
                    backtestRunTagMapper.insert(BacktestRunTag.builder()
                            .runId(runId)
                            .tagKey("params_hash")
                            .tagValue(dataMeta.paramsHash)
                            .createdAt(now)
                            .build());
                }
            }
            if (params.getStrategyParams() != null && !params.getStrategyParams().isEmpty()) {
                String json = com.alibaba.fastjson2.JSON.toJSONString(params.getStrategyParams());
                backtestRunTagMapper.insert(BacktestRunTag.builder()
                        .runId(runId)
                        .tagKey("strategy_params")
                        .tagValue(json)
                        .createdAt(now)
                        .build());
            }
            if (params.getFeeRate() != null) {
                backtestRunTagMapper.insert(BacktestRunTag.builder()
                        .runId(runId)
                        .tagKey("fee_rate")
                        .tagValue(params.getFeeRate().toPlainString())
                        .createdAt(now)
                        .build());
            }
            if (params.getSlippageBps() != null) {
                backtestRunTagMapper.insert(BacktestRunTag.builder()
                        .runId(runId)
                        .tagKey("slippage_bps")
                        .tagValue(String.valueOf(params.getSlippageBps()))
                        .createdAt(now)
                        .build());
            }
            if (params.getPositionSize() != null) {
                backtestRunTagMapper.insert(BacktestRunTag.builder()
                        .runId(runId)
                        .tagKey("position_size")
                        .tagValue(params.getPositionSize().toPlainString())
                        .createdAt(now)
                        .build());
            }
        } catch (Exception ex) {
            log.debug("Persist run tags failed: {}", ex.getMessage());
        }
    }

    private List<TradeTick> loadHistoricalTrades(BacktestParams params) {
        String dbSymbol = normalizeSymbol(params.getSymbol());
        String startStr = com.crypto.common.utils.DateTimeUtil.timestampToString(params.getStartTime());
        String endStr = com.crypto.common.utils.DateTimeUtil.timestampToString(params.getEndTime());
        String sql = "SELECT event_time, price, quantity FROM trade_details " +
                "WHERE symbol = ? AND event_time >= ? AND event_time <= ? ORDER BY event_time ASC";
        return clickHouseJdbcTemplate.query(sql, new Object[] { dbSymbol, startStr, endStr }, (rs, rowNum) -> {
            LocalDateTime eventTime = rs.getTimestamp("event_time").toLocalDateTime();
            BigDecimal price = rs.getBigDecimal("price");
            BigDecimal qty = rs.getBigDecimal("quantity");
            return new TradeTick(eventTime, price, qty);
        });
    }

    private List<KlineData> aggregateTradesToBars(List<TradeTick> ticks, String symbol, String interval) {
        if (ticks == null || ticks.isEmpty()) {
            return List.of();
        }
        int minutes = getMinutesPerBar(interval);
        if (minutes <= 0) {
            minutes = 1;
        }
        List<KlineData> bars = new ArrayList<>();
        TradeTick first = ticks.get(0);
        LocalDateTime barStart = floorToInterval(first.eventTime(), minutes);
        LocalDateTime barEnd = barStart.plusMinutes(minutes);

        BigDecimal open = null;
        BigDecimal high = null;
        BigDecimal low = null;
        BigDecimal close = null;
        BigDecimal volume = BigDecimal.ZERO;
        BigDecimal quoteVolume = BigDecimal.ZERO;
        int trades = 0;

        for (TradeTick tick : ticks) {
            if (tick.eventTime().isAfter(barEnd) || tick.eventTime().isEqual(barEnd)) {
                bars.add(buildBar(symbol, interval, barStart, barEnd, open, high, low, close,
                        volume, quoteVolume, trades));
                barStart = floorToInterval(tick.eventTime(), minutes);
                barEnd = barStart.plusMinutes(minutes);
                open = null;
                high = null;
                low = null;
                close = null;
                volume = BigDecimal.ZERO;
                quoteVolume = BigDecimal.ZERO;
                trades = 0;
            }
            BigDecimal price = tick.price();
            BigDecimal qty = tick.qty();
            if (open == null) {
                open = price;
            }
            close = price;
            high = high == null ? price : high.max(price);
            low = low == null ? price : low.min(price);
            if (qty != null) {
                volume = volume.add(qty);
                if (price != null) {
                    quoteVolume = quoteVolume.add(price.multiply(qty));
                }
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
        if (ticks == null || ticks.isEmpty()) {
            return List.of();
        }
        List<KlineData> bars = new ArrayList<>(ticks.size());
        for (TradeTick tick : ticks) {
            if (tick == null || tick.price() == null) {
                continue;
            }
            BigDecimal price = tick.price();
            BigDecimal qty = tick.qty() == null ? BigDecimal.ZERO : tick.qty();
            LocalDateTime ts = tick.eventTime();
            bars.add(KlineData.builder()
                    .symbol(symbol)
                    .interval("tick")
                    .openTime(ts)
                    .closeTime(ts)
                    .open(price)
                    .high(price)
                    .low(price)
                    .close(price)
                    .volume(qty)
                    .quoteVolume(price.multiply(qty))
                    .trades(1)
                    .insertTime(LocalDateTime.now())
                    .build());
        }
        return bars;
    }

    private KlineData buildBar(String symbol, String interval, LocalDateTime openTime, LocalDateTime closeTime,
            BigDecimal open, BigDecimal high, BigDecimal low, BigDecimal close,
            BigDecimal volume, BigDecimal quoteVolume, int trades) {
        return KlineData.builder()
                .symbol(symbol)
                .interval(interval)
                .openTime(openTime)
                .closeTime(closeTime)
                .open(open)
                .high(high)
                .low(low)
                .close(close)
                .volume(volume)
                .quoteVolume(quoteVolume)
                .trades(trades)
                .insertTime(LocalDateTime.now())
                .build();
    }

    private LocalDateTime floorToInterval(LocalDateTime time, int minutes) {
        long epochSeconds = time.atZone(ZoneId.systemDefault()).toEpochSecond();
        long bucket = (epochSeconds / (minutes * 60L)) * (minutes * 60L);
        return LocalDateTime.ofInstant(java.time.Instant.ofEpochSecond(bucket), ZoneId.systemDefault());
    }

    private int getMinutesPerBar(String interval) {
        if (interval == null) {
            return 1;
        }
        return switch (interval) {
            case "1m" -> 1;
            case "5m" -> 5;
            case "15m" -> 15;
            case "30m" -> 30;
            case "1h" -> 60;
            case "4h" -> 240;
            case "1d" -> 1440;
            default -> 1;
        };
    }

    private void fillDataMeta(BacktestDataMeta meta, List<KlineData> bars) {
        meta.dataCount = bars == null ? 0 : bars.size();
        if (bars == null || bars.isEmpty()) {
            return;
        }
        meta.dataStart = bars.get(0).getOpenTime();
        meta.dataEnd = bars.get(bars.size() - 1).getCloseTime();
    }

    private String computeDataVersion(BacktestParams params, BacktestDataMeta meta) {
        try {
            String seed = String.join("|",
                    safe(params.getSymbol()),
                    safe(meta.interval),
                    safe(meta.dataSource),
                    safe(meta.engineMode),
                    String.valueOf(params.getStartTime()),
                    String.valueOf(params.getEndTime()),
                    String.valueOf(meta.dataCount),
                    String.valueOf(meta.rawCount),
                    String.valueOf(meta.dataStart),
                    String.valueOf(meta.dataEnd));
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hashed) {
                sb.append(String.format("%02x", b));
            }
            return sb.substring(0, 16);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String buildParamsSnapshot(BacktestParams params) {
        if (params == null) {
            return null;
        }
        Map<String, Object> snapshot = new java.util.LinkedHashMap<>();
        snapshot.put("symbol", params.getSymbol());
        snapshot.put("startTime", params.getStartTime());
        snapshot.put("endTime", params.getEndTime());
        snapshot.put("interval", params.getInterval());
        snapshot.put("engineMode", params.getEngineMode());
        snapshot.put("dataSource", params.getDataSource());
        snapshot.put("initialCash", params.getInitialCash());
        snapshot.put("strategyType", params.getStrategyType());
        snapshot.put("strategyParams", params.getStrategyParams());
        snapshot.put("feeRate", params.getFeeRate());
        snapshot.put("slippageBps", params.getSlippageBps());
        snapshot.put("positionSize", params.getPositionSize());
        return com.alibaba.fastjson2.JSON.toJSONString(snapshot);
    }

    private String buildDataSnapshot(BacktestParams params, BacktestDataMeta meta) {
        if (params == null || meta == null) {
            return null;
        }
        Map<String, Object> snapshot = new java.util.LinkedHashMap<>();
        snapshot.put("symbol", params.getSymbol());
        snapshot.put("interval", meta.interval);
        snapshot.put("engineMode", meta.engineMode);
        snapshot.put("dataSource", meta.dataSource);
        snapshot.put("dataCount", meta.dataCount);
        snapshot.put("rawCount", meta.rawCount);
        snapshot.put("dataStart", meta.dataStart == null ? null : formatDateTime(meta.dataStart));
        snapshot.put("dataEnd", meta.dataEnd == null ? null : formatDateTime(meta.dataEnd));
        snapshot.put("dataVersion", meta.dataVersion);
        return com.alibaba.fastjson2.JSON.toJSONString(snapshot);
    }

    private String computeParamsHash(String paramsSnapshot, String dataSnapshot, String codeVersion) {
        try {
            String seed = String.join("|",
                    safe(paramsSnapshot),
                    safe(dataSnapshot),
                    safe(codeVersion));
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hashed = digest.digest(seed.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder();
            for (byte b : hashed) {
                sb.append(String.format("%02x", b));
            }
            return sb.substring(0, 16);
        } catch (Exception e) {
            return "unknown";
        }
    }

    private String formatDateTime(LocalDateTime time) {
        return time == null ? null : time.toString();
    }

    private String normalizeEngineMode(String mode) {
        if (mode == null || mode.isBlank()) {
            return "BAR";
        }
        String normalized = mode.trim().toUpperCase();
        return "TICK".equals(normalized) ? "TICK" : "BAR";
    }

    private String normalizeDataSource(String source) {
        if (source == null || source.isBlank()) {
            return "KLINE";
        }
        String normalized = source.trim().toUpperCase();
        return "TRADE".equals(normalized) ? "TRADE" : "KLINE";
    }

    private String normalizeInterval(String interval) {
        if (interval == null || interval.isBlank()) {
            return "1m";
        }
        return interval.trim();
    }

    private String safe(String value) {
        return value == null ? "" : value;
    }

    private static class BacktestDataMeta {
        private String engineMode;
        private String dataSource;
        private String interval;
        private int dataCount;
        private int rawCount;
        private LocalDateTime dataStart;
        private LocalDateTime dataEnd;
        private String dataVersion;
        private String paramsSnapshot;
        private String dataSnapshot;
        private String codeVersion;
        private String buildTime;
        private String paramsHash;
    }

    private record TradeTick(LocalDateTime eventTime, BigDecimal price, BigDecimal qty) {
    }

    private boolean canAccessRun(String runId) {
        try {
            Long tenantId = CurrentUserContext.tenantIdOrDefault();
            Long userId = CurrentUserContext.userIdOrNull();
            var wrapper = new com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<BacktestRun>();
            wrapper.eq(BacktestRun::getRunId, runId).eq(BacktestRun::getTenantId, tenantId);
            if (!CurrentUserContext.isAdmin()) {
                wrapper.and(qw -> qw.isNull(BacktestRun::getUserId).or().eq(BacktestRun::getUserId, userId));
            }
            return backtestRunMapper.selectOne(wrapper) != null;
        } catch (Exception ex) {
            return false;
        }
    }

    private LocalDateTime toDateTime(long timestamp) {
        return java.time.Instant.ofEpochMilli(timestamp)
                .atZone(java.time.ZoneId.systemDefault())
                .toLocalDateTime();
    }
}
