package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.dto.ModelSignalRecord;
import com.crypto.api.repository.ClickHouseRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 模型推理与漂移监控调度器
 */
@Slf4j
@Service
public class ModelInferenceScheduler {

    private final ClickHouseRepository clickHouseRepository;
    private final ModelProperties properties;

    public ModelInferenceScheduler(ClickHouseRepository clickHouseRepository, ModelProperties properties) {
        this.clickHouseRepository = clickHouseRepository;
        this.properties = properties;
    }

    @Scheduled(fixedRateString = "${crypto.model.inferenceIntervalMs:60000}")
    public void runInference() {
        if (!properties.isEnabled()) {
            return;
        }
        List<String> symbols = properties.getSymbols();
        if (symbols == null || symbols.isEmpty()) {
            return;
        }
        List<Map<String, Object>> snapshots = clickHouseRepository.queryLatestFeatureSnapshots(symbols);
        if (snapshots.isEmpty()) {
            return;
        }

        List<ModelSignalRecord> signals = new ArrayList<>();
        for (Map<String, Object> row : snapshots) {
            FeatureSnapshot snapshot = FeatureSnapshot.from(row);
            if (!snapshot.isValid()) {
                continue;
            }

            double baselineScore = computeBaselineScore(snapshot);
            String baselineSignal = toSignal(baselineScore);
            String baselineModel = properties.getBaselineModelName();
            if (!clickHouseRepository.existsModelSignal(snapshot.symbol(), baselineModel, snapshot.ts())) {
                signals.add(new ModelSignalRecord(
                        snapshot.symbol(),
                        snapshot.ts(),
                        baselineModel,
                        baselineSignal,
                        toScore(baselineScore)));
            }

            if (properties.getCanaryRatio() > 0 && isCanary(snapshot)) {
                double canaryScore = computeCanaryScore(snapshot);
                String canarySignal = toSignal(canaryScore);
                String canaryModel = properties.getCanaryModelName();
                if (!clickHouseRepository.existsModelSignal(snapshot.symbol(), canaryModel, snapshot.ts())) {
                    signals.add(new ModelSignalRecord(
                            snapshot.symbol(),
                            snapshot.ts(),
                            canaryModel,
                            canarySignal,
                            toScore(canaryScore)));
                }
            }
        }

        if (!signals.isEmpty()) {
            clickHouseRepository.insertModelSignals(signals);
            log.debug("Model inference wrote {} signals", signals.size());
        }
    }

    @Scheduled(fixedRateString = "${crypto.model.driftIntervalMs:3600000}")
    public void runDriftMonitor() {
        if (!properties.isEnabled()) {
            return;
        }
        List<String> symbols = properties.getSymbols();
        if (symbols == null || symbols.isEmpty()) {
            return;
        }

        int windowMinutes = Math.max(10, properties.getDrift().getWindowMinutes());
        LocalDateTime now = LocalDateTime.now(ZoneId.systemDefault());
        LocalDateTime start = now.minusMinutes(windowMinutes * 2L);
        LocalDateTime split = now.minusMinutes(windowMinutes);

        List<Map<String, Object>> snapshots = clickHouseRepository.queryFeatureSnapshots(symbols, start, now);
        if (snapshots.isEmpty()) {
            return;
        }

        Map<String, List<FeaturePoint>> grouped = groupBySymbol(snapshots);
        List<ModelDriftRecord> driftRecords = new ArrayList<>();

        for (Map.Entry<String, List<FeaturePoint>> entry : grouped.entrySet()) {
            String symbol = entry.getKey();
            List<FeaturePoint> points = entry.getValue();
            DriftStats stats = DriftStats.compute(points, start, split, now);
            if (!stats.valid()) {
                continue;
            }

            double driftScore = stats.driftScore();
            String status = driftStatus(driftScore);
            ModelDriftRecord baselineRecord = new ModelDriftRecord(
                    symbol,
                    now,
                    properties.getBaselineModelName(),
                    toScore(driftScore),
                    toScore(stats.rsiShift()),
                    toScore(stats.macdShift()),
                    toScore(stats.volShift()),
                    status);
            driftRecords.add(baselineRecord);

            if (properties.getCanaryRatio() > 0) {
                ModelDriftRecord canaryRecord = new ModelDriftRecord(
                        symbol,
                        now,
                        properties.getCanaryModelName(),
                        toScore(driftScore),
                        toScore(stats.rsiShift()),
                        toScore(stats.macdShift()),
                        toScore(stats.volShift()),
                        status);
                driftRecords.add(canaryRecord);
            }
        }

        if (!driftRecords.isEmpty()) {
            clickHouseRepository.insertModelDrifts(driftRecords);
            log.debug("Model drift wrote {} records", driftRecords.size());
        }
    }

    private Map<String, List<FeaturePoint>> groupBySymbol(List<Map<String, Object>> rows) {
        Map<String, List<FeaturePoint>> grouped = new HashMap<>();
        for (Map<String, Object> row : rows) {
            FeaturePoint point = FeaturePoint.from(row);
            if (!point.isValid()) {
                continue;
            }
            grouped.computeIfAbsent(point.symbol(), key -> new ArrayList<>()).add(point);
        }
        return grouped;
    }

    private boolean isCanary(FeatureSnapshot snapshot) {
        int bucket = Math.abs(Objects.hash(snapshot.symbol(), snapshot.ts().getDayOfYear(),
                snapshot.ts().getHour(), snapshot.ts().getMinute())) % 1000;
        return bucket < Math.round(properties.getCanaryRatio() * 1000);
    }

    private double computeBaselineScore(FeatureSnapshot snapshot) {
        double rsi = normalizeRsi(snapshot.rsi());
        double macd = normalizeMacd(snapshot.macd());
        double vol = normalizeVol(snapshot.vol());
        double trendBias = trendBias(snapshot.trend());
        double logit = 0.9 * macd + 0.6 * rsi - 0.3 * vol + trendBias;
        return sigmoid(logit);
    }

    private double computeCanaryScore(FeatureSnapshot snapshot) {
        double rsi = normalizeRsi(snapshot.rsi());
        double macd = normalizeMacd(snapshot.macd());
        double vol = normalizeVol(snapshot.vol());
        double trendBias = trendBias(snapshot.trend());
        double nonlinear = Math.tanh(macd * 1.3 + rsi * 0.9) - 0.35 * vol + trendBias;
        double logit = nonlinear + 0.12 * Math.sin(rsi * Math.PI);
        return sigmoid(logit);
    }

    private double normalizeRsi(double rsi) {
        return Math.max(-1.0, Math.min(1.0, (rsi - 50.0) / 50.0));
    }

    private double normalizeMacd(double macd) {
        if (Double.isNaN(macd) || Double.isInfinite(macd)) {
            return 0.0;
        }
        return Math.tanh(macd / 2.0);
    }

    private double normalizeVol(double vol) {
        if (Double.isNaN(vol) || Double.isInfinite(vol)) {
            return 0.0;
        }
        return Math.tanh(vol / 1000.0);
    }

    private double trendBias(String trend) {
        if (trend == null) {
            return 0.0;
        }
        String t = trend.trim().toUpperCase();
        if (t.contains("UP") || t.contains("BULL")) {
            return 0.15;
        }
        if (t.contains("DOWN") || t.contains("BEAR")) {
            return -0.15;
        }
        return 0.0;
    }

    private String toSignal(double score) {
        double buy = properties.getSignal().getBuyThreshold();
        double sell = properties.getSignal().getSellThreshold();
        if (score >= buy) {
            return "BUY";
        }
        if (score <= sell) {
            return "SELL";
        }
        return "HOLD";
    }

    private String driftStatus(double driftScore) {
        double warn = properties.getDrift().getWarnThreshold();
        double alert = properties.getDrift().getAlertThreshold();
        if (driftScore >= alert) {
            return "ALERT";
        }
        if (driftScore >= warn) {
            return "WARNING";
        }
        return "STABLE";
    }

    private BigDecimal toScore(double value) {
        return BigDecimal.valueOf(value).setScale(6, RoundingMode.HALF_UP);
    }

    private double sigmoid(double logit) {
        return 1.0 / (1.0 + Math.exp(-logit));
    }

    private record FeatureSnapshot(String symbol, LocalDateTime ts, double rsi, double macd, double vol, String trend) {
        static FeatureSnapshot from(Map<String, Object> row) {
            String symbol = asString(row.get("std_symbol"));
            LocalDateTime ts = asTime(row.get("latest_ts"));
            if (ts == null) {
                ts = asTime(row.get("ts"));
            }
            double rsi = asDouble(row.get("rsi"));
            double macd = asDouble(row.get("macd"));
            double vol = asDouble(row.get("vol"));
            String trend = asString(row.get("trend"));
            return new FeatureSnapshot(symbol, ts, rsi, macd, vol, trend);
        }

        boolean isValid() {
            return symbol != null && !symbol.isBlank() && ts != null;
        }
    }

    private record FeaturePoint(String symbol, LocalDateTime ts, double rsi, double macd, double vol) {
        static FeaturePoint from(Map<String, Object> row) {
            String symbol = asString(row.get("std_symbol"));
            LocalDateTime ts = asTime(row.get("ts"));
            double rsi = asDouble(row.get("rsi"));
            double macd = asDouble(row.get("macd"));
            double vol = asDouble(row.get("vol"));
            return new FeaturePoint(symbol, ts, rsi, macd, vol);
        }

        boolean isValid() {
            return symbol != null && !symbol.isBlank() && ts != null;
        }
    }

    private record DriftStats(double rsiShift, double macdShift, double volShift, double driftScore, boolean valid) {
        static DriftStats compute(List<FeaturePoint> points, LocalDateTime start, LocalDateTime split,
                LocalDateTime end) {
            List<FeaturePoint> previous = new ArrayList<>();
            List<FeaturePoint> current = new ArrayList<>();
            for (FeaturePoint point : points) {
                if (point.ts().isBefore(split)) {
                    previous.add(point);
                } else if (!point.ts().isBefore(end)) {
                    continue;
                } else {
                    current.add(point);
                }
            }
            if (previous.size() < 10 || current.size() < 10) {
                return new DriftStats(0, 0, 0, 0, false);
            }

            MetricStats prev = MetricStats.from(previous);
            MetricStats cur = MetricStats.from(current);

            double rsiShift = calcShift(prev.rsiMean(), prev.rsiStd(), cur.rsiMean());
            double macdShift = calcShift(prev.macdMean(), prev.macdStd(), cur.macdMean());
            double volShift = calcShift(prev.volMean(), prev.volStd(), cur.volMean());
            double driftScore = (rsiShift + macdShift + volShift) / 3.0;

            return new DriftStats(rsiShift, macdShift, volShift, driftScore, true);
        }

        private static double calcShift(double prevMean, double prevStd, double currentMean) {
            double denom = prevStd > 1e-6 ? prevStd : 1.0;
            return Math.abs(currentMean - prevMean) / denom;
        }
    }

    private record MetricStats(double rsiMean, double rsiStd, double macdMean, double macdStd,
            double volMean, double volStd) {

        static MetricStats from(List<FeaturePoint> points) {
            List<Double> rsi = new ArrayList<>();
            List<Double> macd = new ArrayList<>();
            List<Double> vol = new ArrayList<>();
            for (FeaturePoint point : points) {
                rsi.add(point.rsi());
                macd.add(point.macd());
                vol.add(point.vol());
            }
            return new MetricStats(mean(rsi), std(rsi), mean(macd), std(macd), mean(vol), std(vol));
        }

        private static double mean(List<Double> values) {
            if (values.isEmpty()) {
                return 0.0;
            }
            double sum = 0.0;
            for (double v : values) {
                sum += v;
            }
            return sum / values.size();
        }

        private static double std(List<Double> values) {
            if (values.size() < 2) {
                return 0.0;
            }
            double mean = mean(values);
            double variance = 0.0;
            for (double v : values) {
                double diff = v - mean;
                variance += diff * diff;
            }
            return Math.sqrt(variance / values.size());
        }
    }

    private static String asString(Object value) {
        if (value == null) {
            return null;
        }
        return String.valueOf(value);
    }

    private static double asDouble(Object value) {
        if (value == null) {
            return 0.0;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(value.toString());
        } catch (Exception e) {
            return 0.0;
        }
    }

    private static LocalDateTime asTime(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof LocalDateTime time) {
            return time;
        }
        if (value instanceof java.sql.Timestamp ts) {
            return ts.toLocalDateTime();
        }
        try {
            return LocalDateTime.parse(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }
}
