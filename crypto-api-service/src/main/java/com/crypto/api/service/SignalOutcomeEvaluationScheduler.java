package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ModelSignalOutcomeRecord;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.entity.KlineData;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * 信号后验评估调度器
 *
 * <p>为 ads_model_signal_1m 生成未来收益评估，补齐 signal -> outcome 闭环。</p>
 */
@Slf4j
@Service
public class SignalOutcomeEvaluationScheduler {

    private static final String OUTCOME_EVAL_JOB_NAME = "signal-outcome-evaluation";
    private static final BigDecimal BPS_MULTIPLIER = new BigDecimal("10000");
    private static final DateTimeFormatter CLICKHOUSE_TIME_FORMATTER = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private final FeatureModelRepository featureModelRepository;
    private final ClickHouseRepository clickHouseRepository;
    private final ModelProperties properties;
    private final ScheduledJobCoordinator scheduledJobCoordinator;

    public SignalOutcomeEvaluationScheduler(FeatureModelRepository featureModelRepository,
            ClickHouseRepository clickHouseRepository,
            ModelProperties properties,
            ScheduledJobCoordinator scheduledJobCoordinator) {
        this.featureModelRepository = featureModelRepository;
        this.clickHouseRepository = clickHouseRepository;
        this.properties = properties;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
    }

    @Scheduled(fixedRateString = "${crypto.model.outcomeEvalIntervalMs:300000}")
    public void runOutcomeEvaluation() {
        scheduledJobCoordinator.run(OUTCOME_EVAL_JOB_NAME, this::runOutcomeEvaluationInternal);
    }

    void runOutcomeEvaluationInternal() {
        if (!properties.isEnabled() || !properties.getOutcome().isEnabled()) {
            return;
        }
        List<String> symbols = properties.getSymbols();
        if (symbols == null || symbols.isEmpty()) {
            return;
        }
        List<Integer> horizons = normalizeHorizons(properties.getOutcome().getHorizonMinutes());
        if (horizons.isEmpty()) {
            return;
        }

        LocalDateTime now = DateTimeUtil.nowUtc();
        LocalDateTime signalStart = now.minusHours(Math.max(1, properties.getOutcome().getLookbackHours()));
        LocalDateTime signalEnd = now.minusMinutes(horizons.getFirst());
        if (!signalStart.isBefore(signalEnd)) {
            return;
        }

        List<Map<String, Object>> signalRows = featureModelRepository.querySignalsForOutcomeEvaluation(
                symbols,
                signalStart,
                signalEnd,
                properties.getOutcome().getBatchLimit());
        if (signalRows.isEmpty()) {
            return;
        }

        List<SignalCandidate> candidates = signalRows.stream()
                .map(SignalCandidate::from)
                .filter(Objects::nonNull)
                .toList();
        if (candidates.isEmpty()) {
            return;
        }

        int maxHorizon = horizons.getLast();
        Map<String, NavigableCloseSeries> closeSeriesBySymbol = buildCloseSeries(candidates, maxHorizon);
        if (closeSeriesBySymbol.isEmpty()) {
            return;
        }

        List<ModelSignalOutcomeRecord> outcomes = new ArrayList<>();
        for (SignalCandidate candidate : candidates) {
            NavigableCloseSeries closeSeries = closeSeriesBySymbol.get(candidate.stdSymbol());
            if (closeSeries == null) {
                continue;
            }
            for (int horizonMinutes : horizons) {
                if (candidate.ts().plusMinutes(horizonMinutes).isAfter(now)) {
                    continue;
                }
                if (featureModelRepository.existsSignalOutcome(
                        candidate.stdSymbol(), candidate.timeframe(), candidate.modelName(), candidate.ts(), horizonMinutes)) {
                    continue;
                }
                BigDecimal entryPrice = closeSeries.closeAt(candidate.ts());
                BigDecimal exitPrice = closeSeries.closeAt(candidate.ts().plusMinutes(horizonMinutes));
                if (!isUsablePrice(entryPrice) || !isUsablePrice(exitPrice)) {
                    continue;
                }

                BigDecimal returnBps = computeReturnBps(entryPrice, exitPrice);
                BigDecimal alignedReturnBps = computeAlignedReturnBps(candidate.signal(), returnBps);
                String outcome = determineOutcome(candidate.signal(), returnBps, properties.getOutcome().getNeutralThresholdBps());
                outcomes.add(new ModelSignalOutcomeRecord(
                        candidate.stdSymbol(),
                        candidate.timeframe(),
                        candidate.ts(),
                        candidate.modelName(),
                        candidate.signal(),
                        candidate.score(),
                        horizonMinutes,
                        now,
                        entryPrice,
                        exitPrice,
                        returnBps,
                        alignedReturnBps,
                        outcome));
            }
        }

        if (!outcomes.isEmpty()) {
            featureModelRepository.insertSignalOutcomeEvaluations(outcomes);
            log.info("Signal outcome evaluation wrote {} records from {} candidate signals",
                    outcomes.size(), candidates.size());
        }
    }

    private Map<String, NavigableCloseSeries> buildCloseSeries(List<SignalCandidate> candidates, int maxHorizonMinutes) {
        Map<String, LocalDateTime> minTsBySymbol = new LinkedHashMap<>();
        Map<String, LocalDateTime> maxTsBySymbol = new LinkedHashMap<>();
        for (SignalCandidate candidate : candidates) {
            minTsBySymbol.merge(candidate.stdSymbol(), candidate.ts(), (left, right) -> left.isBefore(right) ? left : right);
            LocalDateTime horizonEnd = candidate.ts().plusMinutes(maxHorizonMinutes);
            maxTsBySymbol.merge(candidate.stdSymbol(), horizonEnd, (left, right) -> left.isAfter(right) ? left : right);
        }

        Map<String, NavigableCloseSeries> result = new LinkedHashMap<>();
        for (String symbol : minTsBySymbol.keySet()) {
            List<KlineData> klines = clickHouseRepository.queryCanonicalKlineData(
                    symbol,
                    "1m",
                    minTsBySymbol.get(symbol),
                    maxTsBySymbol.get(symbol),
                    null);
            if (klines == null || klines.isEmpty()) {
                continue;
            }
            result.put(symbol, NavigableCloseSeries.from(klines));
        }
        return result;
    }

    private List<Integer> normalizeHorizons(List<Integer> horizonMinutes) {
        if (horizonMinutes == null || horizonMinutes.isEmpty()) {
            return List.of();
        }
        return horizonMinutes.stream()
                .filter(Objects::nonNull)
                .map(Integer::intValue)
                .filter(value -> value > 0)
                .distinct()
                .sorted(Comparator.naturalOrder())
                .toList();
    }

    private boolean isUsablePrice(BigDecimal price) {
        return price != null && price.compareTo(BigDecimal.ZERO) > 0;
    }

    private BigDecimal computeReturnBps(BigDecimal entryPrice, BigDecimal exitPrice) {
        return exitPrice.subtract(entryPrice)
                .divide(entryPrice, 8, RoundingMode.HALF_UP)
                .multiply(BPS_MULTIPLIER)
                .setScale(4, RoundingMode.HALF_UP);
    }

    private BigDecimal computeAlignedReturnBps(String signal, BigDecimal returnBps) {
        if (returnBps == null) {
            return BigDecimal.ZERO;
        }
        String normalizedSignal = signal == null ? "" : signal.trim().toUpperCase();
        return switch (normalizedSignal) {
            case "BUY" -> returnBps;
            case "SELL" -> returnBps.negate();
            case "HOLD" -> returnBps.abs().negate();
            default -> BigDecimal.ZERO;
        };
    }

    private String determineOutcome(String signal, BigDecimal returnBps, double neutralThresholdBps) {
        if (returnBps == null) {
            return "NEUTRAL";
        }
        BigDecimal threshold = BigDecimal.valueOf(Math.max(0.0, neutralThresholdBps));
        String normalizedSignal = signal == null ? "" : signal.trim().toUpperCase();
        return switch (normalizedSignal) {
            case "BUY" -> {
                if (returnBps.compareTo(threshold) >= 0) {
                    yield "HIT";
                }
                if (returnBps.compareTo(threshold.negate()) <= 0) {
                    yield "MISS";
                }
                yield "NEUTRAL";
            }
            case "SELL" -> {
                if (returnBps.compareTo(threshold.negate()) <= 0) {
                    yield "HIT";
                }
                if (returnBps.compareTo(threshold) >= 0) {
                    yield "MISS";
                }
                yield "NEUTRAL";
            }
            case "HOLD" -> returnBps.abs().compareTo(threshold) <= 0 ? "HIT" : "MISS";
            default -> "NEUTRAL";
        };
    }

    private record SignalCandidate(String stdSymbol, String timeframe, LocalDateTime ts, String modelName, String signal, BigDecimal score) {
        private static SignalCandidate from(Map<String, Object> row) {
            if (row == null) {
                return null;
            }
            Object symbol = row.get("std_symbol");
            Object timeframe = row.get("timeframe");
            Object ts = row.get("ts");
            Object modelName = row.get("model_name");
            Object signal = row.get("signal");
            if (!(symbol instanceof String stdSymbol) || stdSymbol.isBlank()
                    || !(modelName instanceof String model) || model.isBlank()
                    || !(signal instanceof String signalValue) || signalValue.isBlank()) {
                return null;
            }
            LocalDateTime signalTs = toLocalDateTime(ts);
            if (signalTs == null) {
                return null;
            }
            String signalTimeframe = timeframe == null || String.valueOf(timeframe).isBlank()
                    ? "1m" : String.valueOf(timeframe).trim();
            return new SignalCandidate(stdSymbol, signalTimeframe, signalTs, model, signalValue, toBigDecimal(row.get("score")));
        }
    }

    private record NavigableCloseSeries(TreeMap<LocalDateTime, BigDecimal> closeByOpenTime) {
        private static NavigableCloseSeries from(List<KlineData> klines) {
            TreeMap<LocalDateTime, BigDecimal> series = new TreeMap<>();
            for (KlineData kline : klines) {
                if (kline.getOpenTime() != null && kline.getClose() != null) {
                    series.put(kline.getOpenTime(), kline.getClose());
                }
            }
            return new NavigableCloseSeries(series);
        }

        private BigDecimal closeAt(LocalDateTime ts) {
            return closeByOpenTime.get(ts);
        }
    }

    private static LocalDateTime toLocalDateTime(Object value) {
        if (value instanceof LocalDateTime localDateTime) {
            return localDateTime;
        }
        if (value instanceof java.sql.Timestamp timestamp) {
            return timestamp.toLocalDateTime();
        }
        if (value == null) {
            return null;
        }
        try {
            String text = value.toString().trim().replace("T", " ");
            return LocalDateTime.parse(text, CLICKHOUSE_TIME_FORMATTER);
        } catch (Exception ignored) {
            return null;
        }
    }

    private static BigDecimal toBigDecimal(Object value) {
        if (value instanceof BigDecimal bigDecimal) {
            return bigDecimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue()).setScale(6, RoundingMode.HALF_UP);
        }
        if (value == null) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(value.toString());
        } catch (Exception ex) {
            return BigDecimal.ZERO;
        }
    }
}
