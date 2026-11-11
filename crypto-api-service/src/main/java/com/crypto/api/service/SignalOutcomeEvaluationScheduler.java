package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ModelSignalOutcomeRecord;
import com.crypto.api.repository.ClickHouseRepository;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.FixedHorizonOutcomeCalculator;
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
import java.util.Optional;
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

    private final FeatureModelRepository featureModelRepository;
    private final ClickHouseRepository clickHouseRepository;
    private final ModelProperties properties;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final FixedHorizonOutcomeCalculator outcomeCalculator = new FixedHorizonOutcomeCalculator();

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
                properties.getOutcome().getBatchLimit(), horizons);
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
        Map<String, NavigableKlineSeries> klineSeriesBySymbol = buildKlineSeries(candidates, maxHorizon);
        if (klineSeriesBySymbol.isEmpty()) {
            return;
        }

        List<ModelSignalOutcomeRecord> outcomes = new ArrayList<>();
        for (SignalCandidate candidate : candidates) {
            NavigableKlineSeries klineSeries = klineSeriesBySymbol.get(candidate.stdSymbol());
            if (klineSeries == null) {
                continue;
            }
            for (int horizonMinutes : horizons) {
                if (candidate.evaluationTs().plusMinutes(horizonMinutes).isAfter(now)) {
                    continue;
                }
                if (featureModelRepository.existsSignalOutcome(
                        candidate.stdSymbol(), candidate.timeframe(), candidate.modelName(), candidate.ts(), horizonMinutes,
                        candidate.modelVersion(), candidate.featureVersion(), candidate.decisionId())) {
                    continue;
                }
                List<KlineData> path = klineSeries.between(candidate.evaluationTs(), candidate.evaluationTs().plusMinutes(horizonMinutes));
                Optional<FixedHorizonOutcomeCalculator.FixedHorizonOutcome> evaluatedOutcome = candidate.decisionId().isBlank()
                        ? outcomeCalculator.evaluate(candidate.signal(), candidate.evaluationTs(), horizonMinutes, path,
                                properties.getOutcome().getNeutralThresholdBps())
                        : outcomeCalculator.evaluateFromOpen(candidate.signal(), candidate.evaluationTs(), horizonMinutes, path,
                                properties.getOutcome().getNeutralThresholdBps());
                if (evaluatedOutcome.isEmpty()) {
                    continue;
                }
                FixedHorizonOutcomeCalculator.FixedHorizonOutcome outcome = evaluatedOutcome.get();

                outcomes.add(new ModelSignalOutcomeRecord(
                        candidate.stdSymbol(),
                        candidate.timeframe(),
                        candidate.ts(),
                        candidate.modelName(),
                        candidate.signal(),
                        candidate.score(),
                        horizonMinutes,
                        now,
                        outcome.entryPrice(),
                        outcome.exitPrice(),
                        outcome.returnBps(),
                        outcome.alignedReturnBps(),
                        outcome.maxAdverseExcursionBps(),
                        outcome.outcome(), candidate.modelVersion(), candidate.featureVersion(), candidate.decisionId(),
                        candidate.decidedAt(), candidate.evaluationTs()));
            }
        }

        if (!outcomes.isEmpty()) {
            featureModelRepository.insertSignalOutcomeEvaluations(outcomes);
            log.info("Signal outcome evaluation wrote {} records from {} candidate signals",
                    outcomes.size(), candidates.size());
        }
    }

    private Map<String, NavigableKlineSeries> buildKlineSeries(List<SignalCandidate> candidates, int maxHorizonMinutes) {
        Map<String, LocalDateTime> minTsBySymbol = new LinkedHashMap<>();
        Map<String, LocalDateTime> maxTsBySymbol = new LinkedHashMap<>();
        for (SignalCandidate candidate : candidates) {
            minTsBySymbol.merge(candidate.stdSymbol(), candidate.evaluationTs(), (left, right) -> left.isBefore(right) ? left : right);
            LocalDateTime horizonEnd = candidate.evaluationTs().plusMinutes(maxHorizonMinutes);
            maxTsBySymbol.merge(candidate.stdSymbol(), horizonEnd, (left, right) -> left.isAfter(right) ? left : right);
        }

        Map<String, NavigableKlineSeries> result = new LinkedHashMap<>();
        for (Map.Entry<String, LocalDateTime> entry : minTsBySymbol.entrySet()) {
            String symbol = entry.getKey();
            List<KlineData> klines = clickHouseRepository.queryCanonicalKlineData(
                    symbol,
                    "1m",
                    entry.getValue(),
                    maxTsBySymbol.get(symbol),
                    null);
            if (klines == null || klines.isEmpty()) {
                continue;
            }
            result.put(symbol, NavigableKlineSeries.from(klines));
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

    private record SignalCandidate(String stdSymbol, String timeframe, LocalDateTime ts,
            String modelName, String signal, BigDecimal score, String modelVersion, String featureVersion,
            String decisionId, LocalDateTime decidedAt, LocalDateTime evaluationTs) {
        private static SignalCandidate from(Map<String, Object> row) {
            if (row == null) {
                return null;
            }
            Object symbol = row.get("std_symbol");
            Object timeframe = row.get("timeframe");
            Object ts = row.get("ts");
            Object modelName = row.get("model_name");
            Object signal = row.get("signal");
            Object modelVersion = row.get("model_version");
            Object featureVersion = row.get("feature_version");
            if (!(symbol instanceof String stdSymbol) || stdSymbol.isBlank()
                    || !(modelName instanceof String model) || model.isBlank()
                    || !(signal instanceof String signalValue) || signalValue.isBlank()
                    || !(modelVersion instanceof String version) || version.isBlank()
                    || !(featureVersion instanceof String feature) || feature.isBlank()) {
                return null;
            }
            LocalDateTime signalTs = toLocalDateTime(ts);
            if (signalTs == null) {
                return null;
            }
            String signalTimeframe = timeframe == null || String.valueOf(timeframe).isBlank()
                    ? "1m" : String.valueOf(timeframe).trim();
            String decisionId = row.get("decision_id") == null ? "" : row.get("decision_id").toString();
            LocalDateTime decidedAt = toLocalDateTime(row.get("decided_at"));
            LocalDateTime evaluationTs = toLocalDateTime(row.get("evaluation_ts"));
            if (!decisionId.isBlank() && (decidedAt == null || evaluationTs == null || !evaluationTs.isAfter(decidedAt))) {
                return null;
            }
            return new SignalCandidate(stdSymbol, signalTimeframe, signalTs, model, signalValue,
                    toBigDecimal(row.get("score")), version, feature, decisionId,
                    decidedAt == null ? signalTs : decidedAt, evaluationTs == null ? signalTs : evaluationTs);
        }
    }

    private record NavigableKlineSeries(TreeMap<LocalDateTime, KlineData> byOpenTime) {
        private static NavigableKlineSeries from(List<KlineData> klines) {
            TreeMap<LocalDateTime, KlineData> series = new TreeMap<>();
            for (KlineData kline : klines) {
                if (kline.getOpenTime() != null) {
                    series.put(kline.getOpenTime(), kline);
                }
            }
            return new NavigableKlineSeries(series);
        }

        private List<KlineData> between(LocalDateTime start, LocalDateTime end) {
            return new ArrayList<>(byOpenTime.subMap(start, true, end, true).values());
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
            return LocalDateTime.parse(value.toString().trim().replace(' ', 'T'), DateTimeFormatter.ISO_LOCAL_DATE_TIME);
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
