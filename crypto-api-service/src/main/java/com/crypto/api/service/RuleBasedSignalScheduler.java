package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ActiveModelSignalRecord;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.dto.ModelSignalRecord;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 基于规则的特征评分调度器
 *
 * <p>按固定频率读取最新特征快照，通过确定性数学函数（sigmoid / tanh）计算规则评分，
 * 生成 BUY / SELL / HOLD 信号并写入 ClickHouse ads_model_signal_1m 表；
 * 同时检测特征分布漂移（PSI 代理统计），写入 ads_model_drift_1h 表。
 *
 * <p><strong>注意</strong>：此类名中的"推断"含义为"规则推断"，而非机器学习模型推断。
 * 评分函数使用 sigmoid / tanh，不依赖外部模型文件（ONNX / PMML 等）。
 * 若引入真实 ML 模型，{@link OnnxInferenceService} 在 classpath 存在模型文件时将自动接管
 * {@link #computeCanaryScore} 推断路径；不存在时自动回退到规则评分，无需代码改动。
 */
@Slf4j
@Service
public class RuleBasedSignalScheduler {

    private static final String INFERENCE_JOB_NAME = "rule-based-signal-inference";
    private static final String DRIFT_JOB_NAME = "rule-based-drift-monitor";

    private final FeatureModelRepository featureModelRepository;
    private final ModelProperties properties;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final ModelGateMonitorService modelGateMonitorService;
    private final BaselineWeightProvider baselineWeightProvider;
    private final ModelVersionRegistry modelVersionRegistry;

    @Value("${crypto.model.gate.lookbackHours:72}")
    private int gateLookbackHours;

    /**
     * ONNX 推断端口（可选注入）。若 {@link OnnxInferenceService#isReady()} 为 false
     * 或 Bean 缺失，Canary 评分自动回退到规则引擎。
     */
    @Nullable
    @Autowired(required = false)
    private SignalInferencePort inferencePort;

    public RuleBasedSignalScheduler(FeatureModelRepository featureModelRepository,
            ModelProperties properties,
            ScheduledJobCoordinator scheduledJobCoordinator,
            ModelGateMonitorService modelGateMonitorService,
            BaselineWeightProvider baselineWeightProvider) {
        this.featureModelRepository = featureModelRepository;
        this.properties = properties;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.modelGateMonitorService = modelGateMonitorService;
        this.baselineWeightProvider = baselineWeightProvider;
        this.modelVersionRegistry = new ModelVersionRegistry(properties);
    }

    @Scheduled(fixedRateString = "${crypto.model.inferenceIntervalMs:60000}")
    public void runInference() {
        scheduledJobCoordinator.run(INFERENCE_JOB_NAME, this::runInferenceInternal);
    }

    private void runInferenceInternal() {
        if (!properties.isEnabled()) {
            return;
        }
        List<String> symbols = properties.getSymbols();
        if (symbols == null || symbols.isEmpty()) {
            return;
        }
        List<Map<String, Object>> snapshots = featureModelRepository.queryLatestFeatureSnapshots(symbols);
        if (snapshots.isEmpty()) {
            return;
        }

        List<ModelSignalRecord> signals = new ArrayList<>();
        List<ActiveModelSignalRecord> activeSignals = new ArrayList<>();
        for (Map<String, Object> row : snapshots) {
            FeatureSnapshot snapshot = FeatureSnapshot.from(row);
            if (!snapshot.isValid()) {
                continue;
            }

            ModelGateMonitorService.ModelGateSnapshot gateSnapshot =
                    modelGateMonitorService.getCurrentOrEvaluateGate(snapshot.symbol(), Math.max(24, gateLookbackHours));
            String baselineModel = properties.getBaselineModelName();
            String canaryModel = properties.getCanaryModelName();
            String selectedModel = gateSnapshot == null || gateSnapshot.selectedModel() == null
                    || gateSnapshot.selectedModel().isBlank()
                    ? baselineModel
                    : gateSnapshot.selectedModel();

            double baselineScore = computeBaselineScore(snapshot);
            String baselineSignal = toSignal(baselineScore);
            ModelSignalRecord baselineRecord = new ModelSignalRecord(
                    snapshot.symbol(),
                    snapshot.timeframe(),
                    snapshot.ts(),
                    baselineModel,
                    baselineSignal,
                    toScore(baselineScore),
                    modelVersionRegistry.modelVersion(baselineModel),
                    snapshot.featureVersion(),
                    snapshot.ts(),
                    modelVersionRegistry.trainingWindow(baselineModel));
            if (!featureModelRepository.existsModelSignal(snapshot.symbol(), snapshot.timeframe(), baselineModel, snapshot.ts())) {
                signals.add(baselineRecord);
            }

            ModelSignalRecord canaryRecord = null;
            boolean canarySampled = properties.getCanaryRatio() > 0 && isCanary(snapshot);
            boolean canarySelected = canaryModel != null && canaryModel.equalsIgnoreCase(selectedModel);
            if ((properties.getCanaryRatio() > 0 && canarySampled) || canarySelected) {
                double canaryScore = computeCanaryScore(snapshot);
                String canarySignal = toSignal(canaryScore);
                canaryRecord = new ModelSignalRecord(
                        snapshot.symbol(),
                        snapshot.timeframe(),
                        snapshot.ts(),
                        canaryModel,
                        canarySignal,
                        toScore(canaryScore),
                        modelVersionRegistry.modelVersion(canaryModel),
                        snapshot.featureVersion(),
                        snapshot.ts(),
                        modelVersionRegistry.trainingWindow(canaryModel));
                if (!featureModelRepository.existsModelSignal(snapshot.symbol(), snapshot.timeframe(), canaryModel, snapshot.ts())) {
                    signals.add(canaryRecord);
                }
            }

            ModelSignalRecord activeRecord = resolveActiveRecord(selectedModel, baselineRecord, canaryRecord);
            if (activeRecord == null) {
                continue;
            }
            ActiveModelSignalRecord nextActiveSignal = new ActiveModelSignalRecord(
                    activeRecord.stdSymbol(),
                    activeRecord.timeframe(),
                    activeRecord.ts(),
                    activeRecord.modelName(),
                    activeRecord.signal(),
                    activeRecord.score(),
                    gateSnapshot == null ? "NO_GATE" : gateSnapshot.gateStatus(),
                    gateSnapshot == null ? "HOLD_BASELINE" : gateSnapshot.gateAction(),
                    gateSnapshot == null ? "" : gateSnapshot.recommendationStatus(),
                    DateTimeUtil.nowUtc(),
                    activeRecord.modelVersion(),
                    activeRecord.featureVersion(),
                    activeRecord.featureTs(),
                    activeRecord.trainingWindow());
            Map<String, Object> currentActiveSignal =
                    featureModelRepository.queryLatestActiveModelSignal(snapshot.symbol(), snapshot.timeframe(), snapshot.ts());
            if (sameActiveSignal(currentActiveSignal, nextActiveSignal)) {
                continue;
            }
            activeSignals.add(nextActiveSignal);
        }

        if (!signals.isEmpty()) {
            featureModelRepository.insertModelSignals(signals);
            log.debug("Model inference wrote {} raw signals", signals.size());
        }
        if (!activeSignals.isEmpty()) {
            featureModelRepository.insertActiveModelSignals(activeSignals);
            log.debug("Model inference wrote {} active signals", activeSignals.size());
        }
    }

    private ModelSignalRecord resolveActiveRecord(String selectedModel,
            ModelSignalRecord baselineRecord,
            @Nullable ModelSignalRecord canaryRecord) {
        if (selectedModel != null && !selectedModel.isBlank()) {
            if (baselineRecord != null && selectedModel.equalsIgnoreCase(baselineRecord.modelName())) {
                return baselineRecord;
            }
            if (canaryRecord != null && selectedModel.equalsIgnoreCase(canaryRecord.modelName())) {
                return canaryRecord;
            }
        }
        if (canaryRecord != null && canaryRecord.modelName() != null && canaryRecord.modelName().equalsIgnoreCase(selectedModel)) {
            return canaryRecord;
        }
        return baselineRecord;
    }

    private boolean sameActiveSignal(Map<String, Object> current, ActiveModelSignalRecord next) {
        if (current == null || current.isEmpty() || next == null) {
            return false;
        }
        return sameText(current.get("model_name"), next.modelName())
                && sameText(current.get("timeframe"), next.timeframe())
                && sameText(current.get("signal"), next.signal())
                && sameText(current.get("gate_status"), next.gateStatus())
                && sameText(current.get("gate_action"), next.gateAction())
                && sameText(current.get("recommendation_status"), next.recommendationStatus())
                && sameText(current.get("model_version"), next.modelVersion())
                && sameText(current.get("feature_version"), next.featureVersion())
                && sameText(current.get("training_window"), next.trainingWindow())
                && sameScore(current.get("score"), next.score());
    }

    private boolean sameText(Object left, String right) {
        String leftText = asString(left);
        String rightText = right == null ? "" : right;
        return leftText != null && leftText.trim().equalsIgnoreCase(rightText.trim());
    }

    private boolean sameScore(Object left, BigDecimal right) {
        BigDecimal leftScore = asBigDecimal(left);
        BigDecimal rightScore = right == null ? BigDecimal.ZERO : right;
        return leftScore.compareTo(rightScore) == 0;
    }

    @Scheduled(fixedRateString = "${crypto.model.driftIntervalMs:3600000}")
    public void runDriftMonitor() {
        scheduledJobCoordinator.run(DRIFT_JOB_NAME, this::runDriftMonitorInternal);
    }

    private void runDriftMonitorInternal() {
        if (!properties.isEnabled()) {
            return;
        }
        List<String> symbols = properties.getSymbols();
        if (symbols == null || symbols.isEmpty()) {
            return;
        }

        int windowMinutes = Math.max(10, properties.getDrift().getWindowMinutes());
        LocalDateTime now = DateTimeUtil.nowUtc();
        LocalDateTime driftBucketTs = floorToInterval(now, properties.getDriftIntervalMs());
        LocalDateTime start = driftBucketTs.minusMinutes(windowMinutes * 2L);
        LocalDateTime split = driftBucketTs.minusMinutes(windowMinutes);

        List<Map<String, Object>> snapshots = featureModelRepository.queryFeatureSnapshots(symbols, start, driftBucketTs);
        if (snapshots.isEmpty()) {
            return;
        }

        Map<String, List<FeaturePoint>> grouped = groupBySymbol(snapshots);
        List<ModelDriftRecord> driftRecords = new ArrayList<>();

        for (Map.Entry<String, List<FeaturePoint>> entry : grouped.entrySet()) {
            String symbol = entry.getKey();
            List<FeaturePoint> points = entry.getValue();
            DriftStats stats = DriftStats.compute(points, start, split, driftBucketTs);
            if (!stats.valid()) {
                continue;
            }

            double driftScore = stats.driftScore();
            String status = driftStatus(driftScore);
            String baselineModelName = properties.getBaselineModelName();
            if (!featureModelRepository.existsModelDrift(symbol, baselineModelName, driftBucketTs)) {
                ModelDriftRecord baselineRecord = new ModelDriftRecord(
                        symbol,
                        driftBucketTs,
                        baselineModelName,
                        toScore(driftScore),
                        toScore(stats.rsiShift()),
                        toScore(stats.macdShift()),
                        toScore(stats.volShift()),
                        status);
                driftRecords.add(baselineRecord);
            }

            if (properties.getCanaryRatio() > 0) {
                String canaryModelName = properties.getCanaryModelName();
                if (!featureModelRepository.existsModelDrift(symbol, canaryModelName, driftBucketTs)) {
                    ModelDriftRecord canaryRecord = new ModelDriftRecord(
                            symbol,
                            driftBucketTs,
                            canaryModelName,
                            toScore(driftScore),
                            toScore(stats.rsiShift()),
                            toScore(stats.macdShift()),
                            toScore(stats.volShift()),
                            status);
                    driftRecords.add(canaryRecord);
                }
            }
        }

        if (!driftRecords.isEmpty()) {
            featureModelRepository.insertModelDrifts(driftRecords);
            log.debug("Model drift wrote {} records", driftRecords.size());
        }
    }

    private LocalDateTime floorToInterval(LocalDateTime time, long intervalMs) {
        long safeIntervalMs = Math.max(60_000L, intervalMs);
        long epochMillis = time.atZone(DateTimeUtil.UTC_ZONE).toInstant().toEpochMilli();
        long bucketMillis = (epochMillis / safeIntervalMs) * safeIntervalMs;
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(bucketMillis), DateTimeUtil.UTC_ZONE)
                .withNano(0);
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
        int bucket = Math.abs(Objects.hash(snapshot.symbol(), snapshot.timeframe(), snapshot.ts().getDayOfYear(),
                snapshot.ts().getHour(), snapshot.ts().getMinute())) % 1000;
        return bucket < Math.round(properties.getCanaryRatio() * 1000);
    }

    private double computeBaselineScore(FeatureSnapshot snapshot) {
        double rsi = normalizeRsi(snapshot.rsi());
        double macd = normalizeMacd(snapshot.macd());
        double vol = normalizeVol(snapshot.vol());
        double trendBias = trendBias(snapshot.trend());
        double logit = baselineWeightProvider.computeLogit(rsi, macd, vol, trendBias);
        return sigmoid(logit);
    }

    /**
     * Canary 模型评分：优先使用 ONNX 推断服务，否则回退到非线性规则分数。
     *
     * <p>ONNX 特征向量（v1 schema，见 {@link SignalInferencePort}）：
     * [normalizedRsi, normalizedMacd, normalizedVol, trendBias]
     */
    private double computeCanaryScore(FeatureSnapshot snapshot) {
        double rsi       = normalizeRsi(snapshot.rsi());
        double macd      = normalizeMacd(snapshot.macd());
        double vol       = normalizeVol(snapshot.vol());
        double trendBias = trendBias(snapshot.trend());

        // 提取到局部变量：避免 @Nullable 字段在 null-check 后仍被编译器认为可能为 null
        SignalInferencePort port = this.inferencePort;
        if (port != null && port.isReady()) {
            try {
                float[] features = {
                    (float) rsi,
                    (float) macd,
                    (float) vol,
                    (float) trendBias
                };
                float onnxScore = port.infer(features);
                log.debug("ONNX canary score for {}: {}", snapshot.symbol(), onnxScore);
                return Math.max(0.0, Math.min(1.0, onnxScore));
            } catch (SignalInferencePort.InferenceException e) {
                log.warn("ONNX inference failed for {}, falling back to rule score: {}",
                        snapshot.symbol(), e.getMessage());
            }
        }

        // 规则回退（原非线性评分函数）
        double nonlinear = Math.tanh(macd * 1.3 + rsi * 0.9) - 0.35 * vol + trendBias;
        double logit     = nonlinear + 0.12 * Math.sin(rsi * Math.PI);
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

    private record FeatureSnapshot(
            String symbol,
            String timeframe,
            LocalDateTime ts,
            double rsi,
            double macd,
            double vol,
            String trend,
            String featureVersion) {
        static FeatureSnapshot from(Map<String, Object> row) {
            String symbol = asString(row.get("std_symbol"));
            String timeframe = asString(row.get("timeframe"));
            LocalDateTime ts = asTime(row.get("latest_ts"));
            if (ts == null) {
                ts = asTime(row.get("ts"));
            }
            double rsi = asDouble(row.get("rsi"));
            double macd = asDouble(row.get("macd"));
            double vol = asDouble(row.get("vol"));
            String trend = asString(row.get("trend"));
            String featureVersion = asString(row.get("feature_version"));
            return new FeatureSnapshot(symbol, timeframe == null || timeframe.isBlank() ? "1m" : timeframe, ts, rsi, macd, vol, trend,
                    featureVersion == null || featureVersion.isBlank() ? "technical-1m-v1" : featureVersion);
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

    private static BigDecimal asBigDecimal(Object value) {
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        if (value instanceof Number number) {
            return BigDecimal.valueOf(number.doubleValue()).setScale(6, RoundingMode.HALF_UP);
        }
        if (value == null) {
            return BigDecimal.ZERO;
        }
        try {
            return new BigDecimal(String.valueOf(value)).setScale(6, RoundingMode.HALF_UP);
        } catch (Exception e) {
            return BigDecimal.ZERO;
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
