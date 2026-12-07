package com.crypto.api.service;

import com.crypto.api.config.ModelProperties;
import com.crypto.api.dto.ModelDecisionRecord;
import com.crypto.api.dto.ModelDriftRecord;
import com.crypto.api.dto.ModelSignalRecord;
import com.crypto.api.repository.FeatureModelRepository;
import com.crypto.api.service.support.ScheduledJobCoordinator;
import com.crypto.common.utils.DateTimeUtil;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static com.crypto.common.utils.MonitoringUtils.toLocalDateTime;

/**
 * 基于规则的特征评分调度器
 *
 * <p>按固定频率读取最新特征快照，通过确定性数学函数（sigmoid / tanh）计算规则评分，
 * 生成 BUY / SELL / HOLD 信号并写入 ClickHouse ads_model_signal_1m 表；
 * 同时检测特征分布漂移（PSI 代理统计），写入 ads_model_drift_1h 表。
 *
 * <p>基线使用经过校验的确定性分数，候选学习模型由 Python sidecar 执行；候选工件
 * 不可用时不会伪造候选信号，也不会把规则分数标成模型结果。
 */
@Slf4j
@Service
public class RuleBasedSignalScheduler {

    private static final ObjectMapper JSON = new ObjectMapper();

    private static final String INFERENCE_JOB_NAME = "rule-based-signal-inference";
    private static final String DRIFT_JOB_NAME = "rule-based-drift-monitor";

    private final FeatureModelRepository featureModelRepository;
    private final ModelProperties properties;
    private final ScheduledJobCoordinator scheduledJobCoordinator;
    private final ModelGateMonitorService modelGateMonitorService;
    private final ModelVersionRegistry modelVersionRegistry;
    private final ModelPredictionClient modelPredictionClient;
    private final LiveFeaturePolicy liveFeaturePolicy;
    // 推断周期消费恢复请求。低频复查也覆盖客户端失去连接后才提交的写入。
    private final AtomicBoolean recoverDecisionPublications = new AtomicBoolean(true);

    @Value("${crypto.model.gate.lookbackHours:72}")
    private int gateLookbackHours;

    /**
     * 候选模型推断端口（可选注入）。模型未就绪时本轮只写基线信号。
     */
    @Autowired
    public RuleBasedSignalScheduler(FeatureModelRepository featureModelRepository,
            ModelProperties properties,
            ScheduledJobCoordinator scheduledJobCoordinator,
            ModelGateMonitorService modelGateMonitorService,
            ModelPredictionClient modelPredictionClient,
            ModelVersionRegistry modelVersionRegistry,
            LiveFeaturePolicy liveFeaturePolicy) {
        this.featureModelRepository = featureModelRepository;
        this.properties = properties;
        this.scheduledJobCoordinator = scheduledJobCoordinator;
        this.modelGateMonitorService = modelGateMonitorService;
        this.modelPredictionClient = modelPredictionClient;
        this.modelVersionRegistry = modelVersionRegistry;
        this.liveFeaturePolicy = liveFeaturePolicy;
    }

    @Scheduled(fixedRateString = "${crypto.model.inferenceIntervalMs:60000}")
    public void runInference() {
        scheduledJobCoordinator.run(INFERENCE_JOB_NAME, this::runInferenceInternal);
    }

    @Scheduled(fixedDelayString = "${crypto.model.decision-publication-recheck:PT15M}")
    public void requestDecisionPublicationRecheck() {
        recoverDecisionPublications.set(true);
    }

    private void runInferenceInternal() {
        if (!properties.isEnabled()) {
            return;
        }
        if (recoverDecisionPublications.getAndSet(false)) {
            try {
                if (featureModelRepository.acknowledgePendingModelDecisions()) {
                    recoverDecisionPublications.set(true);
                }
            } catch (RuntimeException failure) {
                recoverDecisionPublications.set(true);
                throw failure;
            }
        }
        List<String> symbols = properties.getSymbols();
        if (symbols == null || symbols.isEmpty()) {
            return;
        }
        List<Map<String, Object>> snapshots = featureModelRepository.queryLatestFeatureSnapshots(symbols);
        if (snapshots.isEmpty()) {
            return;
        }

        String baselineModel = properties.getBaselineModelName();
        String canaryModel = properties.getCanaryModelName();
        ModelVersionRegistry.InferenceIdentity baselineIdentity = modelVersionRegistry.inferenceIdentity(baselineModel);
        ModelVersionRegistry.InferenceIdentity canaryIdentity = modelVersionRegistry.inferenceIdentity(canaryModel);
        for (Map<String, Object> row : snapshots) {
            FeatureSnapshot snapshot = FeatureSnapshot.from(row);
            if (!snapshot.isValid()) {
                continue;
            }
            if (!snapshot.hasModelFeatures()) {
                log.warn("特征快照缺少新模型输入契约，跳过推断: symbol={}, ts={}",
                        snapshot.symbol(), snapshot.ts());
                continue;
            }
            LocalDateTime now = liveFeaturePolicy.nowUtc();
            if (!liveFeaturePolicy.isCurrent(snapshot.timeframe(), snapshot.ts(), snapshot.closedAt(), snapshot.availableAt(), now)) {
                log.warn("Feature snapshot is outside the live observation window: symbol={}, ts={}",
                        snapshot.symbol(), snapshot.ts());
                continue;
            }

            ModelGateMonitorService.ModelGateSnapshot gateSnapshot =
                    modelGateMonitorService.getCurrentOrEvaluateGate(snapshot.symbol(), Math.max(24, gateLookbackHours));
            String selectedModel = gateSnapshot.selectedModel() == null || gateSnapshot.selectedModel().isBlank()
                    ? baselineModel
                    : gateSnapshot.selectedModel();

            Map<String, Object> input = modelPredictionClient.snapshotPayload(snapshot.toPredictionSnapshot());
            String inputJson = json(input);
            DecisionContext context = decisionContext(snapshot, gateSnapshot, selectedModel, input, baselineIdentity, canaryIdentity);
            if (context.hash().equals(featureModelRepository.queryLatestDecisionContext(snapshot.symbol(), snapshot.timeframe()))) {
                continue;
            }
            BigDecimal baselineScore = toScore(computeBaselineScore(snapshot));
            BigDecimal canaryScore = null;
            boolean canarySelected = canaryModel != null && canaryModel.equalsIgnoreCase(selectedModel);
            if ((properties.getCanaryRatio() > 0 && isCanary(snapshot)) || canarySelected) {
                canaryScore = computeCanaryScore(snapshot, canaryIdentity);
                if (canaryScore == null) {
                    log.warn("Candidate model unavailable: symbol={}, ts={}", snapshot.symbol(), snapshot.ts());
                }
            }
            LocalDateTime decidedAt = liveFeaturePolicy.nowUtc();
            if (!liveFeaturePolicy.isCurrent(snapshot.timeframe(), snapshot.ts(), snapshot.closedAt(), snapshot.availableAt(), decidedAt)) {
                log.warn("Feature snapshot expired during inference: symbol={}, ts={}", snapshot.symbol(), snapshot.ts());
                continue;
            }
            decidedAt = decidedAt.truncatedTo(ChronoUnit.MILLIS);
            LocalDateTime signalTs = decidedAt.truncatedTo(ChronoUnit.SECONDS);
            ModelSignalRecord baselineRecord = signalRecord(snapshot, baselineModel, baselineScore, signalTs, baselineIdentity);
            ModelSignalRecord canaryRecord = canaryScore == null ? null : signalRecord(snapshot, canaryModel, canaryScore, signalTs, canaryIdentity);
            ModelSignalRecord selectedRecord = resolveActiveRecord(selectedModel, baselineRecord, canaryRecord);
            if (selectedRecord == null) {
                continue;
            }
            List<ModelSignalRecord> signals = canaryRecord == null ? List.of(baselineRecord) : List.of(baselineRecord, canaryRecord);
            var decision = new ModelDecisionRecord(
                    UUID.randomUUID().toString(), context.hash(), context.json(), decidedAt, snapshot.snapshotDigest(), inputJson,
                    signals, selectedRecord.modelName(), gateSnapshot.gateStatus(), gateSnapshot.gateAction(), gateSnapshot.recommendationStatus());
            try {
                featureModelRepository.insertModelDecision(decision);
            } catch (RuntimeException failure) {
                recoverDecisionPublications.set(true);
                throw failure;
            }
        }
    }

    private ModelSignalRecord signalRecord(FeatureSnapshot snapshot, String model, BigDecimal score,
            LocalDateTime signalTs, ModelVersionRegistry.InferenceIdentity identity) {
        return new ModelSignalRecord(snapshot.symbol(), snapshot.timeframe(), signalTs, model, toSignal(score), score,
                identity.modelVersion(), snapshot.featureVersion(), snapshot.ts(), identity.trainingWindow());
    }

    private DecisionContext decisionContext(FeatureSnapshot snapshot, ModelGateMonitorService.ModelGateSnapshot gate,
            String selectedModel, Map<String, Object> input,
            ModelVersionRegistry.InferenceIdentity baseline, ModelVersionRegistry.InferenceIdentity canary) {
        Map<String, Object> context = new LinkedHashMap<>();
        Map<String, Object> inputIdentity = new LinkedHashMap<>(input);
        // 同一内容的重新投递可以刷新可用时间，不因此生成新的业务决策。
        inputIdentity.remove("availableAt");
        context.put("input", inputIdentity);
        context.put("featureVersion", snapshot.featureVersion());
        context.put("baselineIdentity", List.of(baseline.modelVersion(), baseline.trainingWindow(), baseline.artifactSha256()));
        context.put("canaryIdentity", List.of(canary.modelVersion(), canary.trainingWindow(), canary.artifactSha256()));
        context.put("baselineModel", properties.getBaselineModelName());
        context.put("canaryModel", properties.getCanaryModelName());
        context.put("canaryRatio", properties.getCanaryRatio());
        context.put("selectedModel", selectedModel);
        context.put("gateStatus", gate.gateStatus());
        context.put("gateAction", gate.gateAction());
        context.put("recommendationStatus", gate.recommendationStatus());
        context.put("buyThreshold", properties.getSignal().getBuyThreshold());
        context.put("sellThreshold", properties.getSignal().getSellThreshold());
        String serialized = json(context);
        try {
            return new DecisionContext(HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(serialized.getBytes(StandardCharsets.UTF_8))), serialized);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 is required for decision identity", ex);
        }
    }

    private record DecisionContext(String hash, String json) {}

    private static String json(Map<String, Object> value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Cannot serialize model decision input", ex);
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
        return null;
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
        SignalFeaturePreprocessor.FeatureVector features = SignalFeaturePreprocessor.fromRaw(
                snapshot.rsi(), snapshot.macdRatio(), snapshot.realizedVolatility20(), snapshot.trend());
        // 这是可解释的业务规则分数，不是学习模型：它只作为模型不可用时的事实层参考，
        // 不应被标记为候选模型预测，也不参与 Python 工件身份校验。
        double score = 0.5d
                + 0.10d * (features.normalizedRsi() - 0.5d)
                + 0.20d * features.normalizedMacdRatio()
                + 0.25d * features.trendBias()
                - 0.05d * features.normalizedRealizedVolatility();
        return Math.max(0.0d, Math.min(1.0d, score));
    }

    /**
     * 候选模型评分；模型未就绪返回空值，调用方不会写入伪造候选信号。
     */
    private BigDecimal computeCanaryScore(FeatureSnapshot snapshot, ModelVersionRegistry.InferenceIdentity identity) {
        ModelPredictionClient client = this.modelPredictionClient;
        if (client == null) {
            return null;
        }
        String artifactDigest = identity.artifactSha256();
        if (artifactDigest == null || artifactDigest.isBlank()) {
            return null;
        }
        String requestId = "prediction-" + artifactDigest.substring(0, 16) + "-" + snapshot.snapshotDigest();
        return client.predict(requestId, artifactDigest, snapshot.toPredictionSnapshot())
                .map(ModelPredictionClient.Prediction::decisionScore)
                .map(this::toScore)
                .orElse(null);
    }

    private String toSignal(BigDecimal score) {
        BigDecimal buy = BigDecimal.valueOf(properties.getSignal().getBuyThreshold());
        BigDecimal sell = BigDecimal.valueOf(properties.getSignal().getSellThreshold());
        if (score.compareTo(buy) >= 0) {
            return "BUY";
        }
        if (score.compareTo(sell) <= 0) {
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

    private BigDecimal toScore(BigDecimal value) {
        return value == null ? null : value.setScale(6, RoundingMode.HALF_UP);
    }

    private record FeatureSnapshot(
            String symbol,
            String timeframe,
            LocalDateTime ts,
            double rsi,
            double macd,
            double vol,
            Double macdRatio,
            Double realizedVolatility20,
            String featureSpecDigest,
            String trend,
            String featureVersion,
            LocalDateTime sourceWindowStart,
            LocalDateTime sourceWindowEnd,
            LocalDateTime closedAt,
            LocalDateTime availableAt,
            int lookbackBars,
            String snapshotDigest,
            String factId) {
        static FeatureSnapshot from(Map<String, Object> row) {
            String symbol = asString(row.get("std_symbol"));
            String timeframe = asString(row.get("timeframe"));
            LocalDateTime ts = toLocalDateTime(row.get("latest_ts"));
            if (ts == null) {
                ts = toLocalDateTime(row.get("ts"));
            }
            double rsi = asDouble(row.get("rsi"));
            double macd = asDouble(row.get("macd"));
            double vol = asDouble(row.get("vol"));
            Double macdRatio = asNullableDouble(row.get("macd_ratio"));
            Double realizedVolatility20 = asNullableDouble(row.get("realized_volatility_20"));
            String featureSpecDigest = asString(row.get("feature_spec_digest"));
            String trend = asString(row.get("trend"));
            String featureVersion = asString(row.get("feature_version"));
            LocalDateTime sourceWindowStart = toLocalDateTime(row.get("source_window_start"));
            LocalDateTime sourceWindowEnd = toLocalDateTime(row.get("source_window_end"));
            LocalDateTime closedAt = toLocalDateTime(row.get("closed_at"));
            LocalDateTime availableAt = toLocalDateTime(row.get("available_at"));
            int lookbackBars = asInt(row.get("lookback_bars"));
            String snapshotDigest = asString(row.get("feature_set_hash"));
            String factId = asString(row.get("fact_id"));
            return new FeatureSnapshot(symbol, timeframe, ts, rsi, macd, vol,
                    macdRatio, realizedVolatility20, featureSpecDigest, trend,
                    featureVersion,
                    sourceWindowStart, sourceWindowEnd, closedAt, availableAt, lookbackBars, snapshotDigest, factId);
        }

        boolean isValid() {
            return symbol != null && !symbol.isBlank() && ts != null;
        }

        boolean hasModelFeatures() {
            return Double.isFinite(rsi)
                    && rsi >= 0.0d && rsi <= 100.0d
                    && Double.isFinite(macd) && Double.isFinite(vol) && vol >= 0.0d
                    && macdRatio != null && Double.isFinite(macdRatio)
                    && realizedVolatility20 != null && Double.isFinite(realizedVolatility20)
                    && realizedVolatility20 >= 0.0d
                    && recognizedTrend(trend)
                    && featureVersion != null && !featureVersion.isBlank()
                    && SignalFeaturePreprocessor.FEATURE_SPEC_DIGEST.equals(featureSpecDigest)
                    && "1m".equals(timeframe)
                    && sourceWindowStart != null
                    && sourceWindowEnd != null
                    && closedAt != null
                    && availableAt != null
                    && lookbackBars == 120
                    && snapshotDigest != null
                    && !snapshotDigest.isBlank()
                    && snapshotDigest.matches("[0-9a-fA-F]{64}")
                    && factId != null && factId.matches("[0-9a-f]{64}")
                    && sourceWindowEnd.equals(closedAt)
                    && !sourceWindowStart.isAfter(ts)
                    && !ts.isAfter(closedAt)
                    && !availableAt.isBefore(closedAt);
        }

        ModelPredictionClient.Snapshot toPredictionSnapshot() {
            double trendBias = switch (trend == null ? "" : trend.toUpperCase(java.util.Locale.ROOT)) {
                case "UP" -> 0.5d;
                case "DOWN" -> -0.5d;
                case "FLAT" -> 0.0d;
                default -> Double.NaN;
            };
            return new ModelPredictionClient.Snapshot(
                    snapshotId(), snapshotDigest, symbol, timeframe, sourceWindowStart, sourceWindowEnd,
                    availableAt, lookbackBars, "VALID", rsi, macdRatio, realizedVolatility20, trendBias);
        }

        String snapshotId() {
            return factId;
        }

        private static boolean recognizedTrend(String value) {
            return "UP".equalsIgnoreCase(value) || "DOWN".equalsIgnoreCase(value)
                    || "FLAT".equalsIgnoreCase(value);
        }
    }

    private record FeaturePoint(String symbol, LocalDateTime ts, double rsi, double macd, double vol) {
        static FeaturePoint from(Map<String, Object> row) {
            String symbol = asString(row.get("std_symbol"));
            LocalDateTime ts = toLocalDateTime(row.get("ts"));
            double rsi = asDouble(row.get("rsi"));
            double macd = asDouble(row.get("macd"));
            double vol = asDouble(row.get("vol"));
            return new FeaturePoint(symbol, ts, rsi, macd, vol);
        }

        boolean isValid() {
            return symbol != null && !symbol.isBlank() && ts != null
                    && Double.isFinite(rsi) && Double.isFinite(macd) && Double.isFinite(vol);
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
            return Double.NaN;
        }
        if (value instanceof Number number) {
            return number.doubleValue();
        }
        try {
            return Double.parseDouble(value.toString());
        } catch (Exception e) {
            return Double.NaN;
        }
    }

    private static int asInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return Integer.parseInt(String.valueOf(value));
        } catch (Exception e) {
            return 0;
        }
    }

    private static Double asNullableDouble(Object value) {
        if (value == null) {
            return null;
        }
        double parsed = asDouble(value);
        return Double.isFinite(parsed) ? parsed : null;
    }
}
