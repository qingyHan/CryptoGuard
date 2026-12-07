package com.crypto.collector.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.constants.SourceConstants;
import com.crypto.common.market.MarketQuotePolicy;
import com.crypto.common.market.QuoteAvailability;
import com.crypto.common.metrics.RollingLongPercentile;
import com.crypto.common.utils.JsonUtil;

import io.micrometer.core.instrument.MeterRegistry;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * 多源价格融合引擎。
 * <p>
 * 从 Redis 读取各交易所报价，以加权中位数合成价格：
 * {@code effectiveWeight = staticBaseWeight × currentDq × rollingDq × deviationTrust}。
 * {@code rollingDq} 由 Flink {@code TrustScoreRollingJob} 以 1 分钟滑动窗口持续更新；
 * {@code deviationTrust} 来自跨源证伪短期热信号，无有效信号时为 1。
 * </p>
 * <p>
 * 综合信任因子不高于阈值的来源不参与价格、覆盖率与质量统计。
 * 滚动信任读取失败时仅该因子回退为 1，当前 DQ 与偏离惩罚仍参与计算；
 * 这不代表原始报价读取失败时可以继续融合。
 * </p>
 * 结果写回 Redis 并交由 ClickHouse 写入器处理；快照生成时间与逐源事件时间分别保留。
 */
@Slf4j
@Service
public class FusionPriceEngine {

    static final String PRICE_CHANNEL = "crypto:price";
    /** 综合信任因子不高于此值的来源不参与融合。 */
    static final BigDecimal TRUST_BLOCK_THRESHOLD = new BigDecimal("0.2");
    /** 信任度缓存未命中或 Redis 故障时的默认信任因子 (静态权重退避防线) */
    static final BigDecimal TRUST_DEFAULT = BigDecimal.ONE;

    private static final Map<String, BigDecimal> SOURCE_BASE_WEIGHTS = SourceConstants.SOURCE_BASE_WEIGHTS;
    private static final String SOURCE_TO_FUSED_P95_KEY = "monitor:latency:source_to_fused:p95";
    private static final int LATENCY_WINDOW_SIZE = 512;

    @Value("${collector.fusion.deviation.sigma-threshold:3.0}")
    private BigDecimal deviationSigmaThreshold = new BigDecimal("3.0");

    @Value("${collector.fusion.deviation.penalty-per-sigma:0.25}")
    private BigDecimal deviationPenaltyPerSigma = new BigDecimal("0.25");

    @Value("${collector.fusion.deviation.max-penalty:0.80}")
    private BigDecimal deviationMaxPenalty = new BigDecimal("0.80");

    @Value("${collector.fusion.deviation.max-signal-age-ms:120000}")
    private long deviationMaxSignalAgeMs = 120_000L;

    private long rollingTrustMaxAgeMs = 300_000L;

    @Value("${collector.fusion.rolling-trust-max-age-ms:300000}")
    void setRollingTrustMaxAgeMs(long value) {
        if (value <= 0) {
            throw new IllegalArgumentException("collector.fusion.rolling-trust-max-age-ms must be positive");
        }
        rollingTrustMaxAgeMs = value;
    }

    private static final DefaultRedisScript<Long> UPDATE_FUSED = new DefaultRedisScript<>();
    static {
        UPDATE_FUSED.setLocation(new ClassPathResource("lua/update-fused-quote.lua"));
        UPDATE_FUSED.setResultType(Long.class);
    }
    private final MarketQuotePolicy quotePolicy;
    private final MeterRegistry registry;
    private final StringRedisTemplate redisTemplate;
    private final SourceHealthService sourceHealthService;
    private final FusedTickerClickHouseWriter fusedTickerClickHouseWriter;
    private final Map<String, Long> lastFusedEventTimes = new ConcurrentHashMap<>();
    private final RollingLongPercentile sourceToFusedLatency =
            new RollingLongPercentile(LATENCY_WINDOW_SIZE);

    @Autowired
    public FusionPriceEngine(StringRedisTemplate redisTemplate,
                             SourceHealthService sourceHealthService,
                             FusedTickerClickHouseWriter fusedTickerClickHouseWriter,
                             MarketQuotePolicy quotePolicy, MeterRegistry registry) {
        this.quotePolicy = quotePolicy;
        this.registry = registry;
        this.redisTemplate = redisTemplate;
        this.sourceHealthService = sourceHealthService;
        this.fusedTickerClickHouseWriter = fusedTickerClickHouseWriter;
    }

    /**
     * 读取各数据源当前报价，计算融合价格并写入 Redis。
     *
     * @param symbol 标准化交易对符号（如 BTC-USDT）
     * @return 参与融合的有效来源数量
     */
    public int updateFusedMarketState(String symbol) {
        long generatedAt = System.currentTimeMillis();
        List<SourceHealthService.SourceQuote> quotes = new ArrayList<>();
        Map<String, Long> sourceValidUntil = new ConcurrentHashMap<>();
        Map<String, Long> sourceEventTimes = new ConcurrentHashMap<>();
        Map<String, RollingTrust> sourceRollingTrust = new ConcurrentHashMap<>();
        for (String source : SOURCE_BASE_WEIGHTS.keySet()) {
            String sourceStateKey = RedisKeys.buildMarketSourceStateKey(source, symbol);
            String raw = redisTemplate.opsForValue().get(sourceStateKey);
            SourceHealthService.SourceQuote quote = toSourceQuote(source, raw, symbol, sourceEventTimes,
                    sourceRollingTrust, sourceValidUntil, generatedAt);
            if (quote != null) {
                quotes.add(quote);
            }
        }
        sourceHealthService.updateSourceCoverageMetrics(symbol, quotes);
        if (quotes.isEmpty()) {
            publishUnavailable(symbol, generatedAt);
            return 0;
        }

        long fusionTimestamp = System.currentTimeMillis();
        recordSourceToFusedLatency(symbol, sourceEventTimes, fusionTimestamp);

        BigDecimal fusedPrice = weightedMedianPrice(quotes);
        BigDecimal avgDq = quotes.stream()
                .map(SourceHealthService.SourceQuote::dqScore)
                .reduce(BigDecimal.ZERO, BigDecimal::add)
                .divide(new BigDecimal(quotes.size()), 8, RoundingMode.HALF_UP);
        int expectedSources = sourceHealthService.expectedSourcesForSymbol(symbol);
        BigDecimal coverage  = sourceHealthService.coverageRatio(quotes.size(), expectedSources);
        BigDecimal confidence = avgDq.multiply(coverage).setScale(4, RoundingMode.HALF_UP);

        Map<String, BigDecimal> sourcePrices  = new ConcurrentHashMap<>();
        Map<String, BigDecimal> sourceWeights = new ConcurrentHashMap<>();
        // 逐源数据质量分：供 api 侧在「按所选源重算置信度」时计算 avgDq，无需回读 market:source:* 键。
        Map<String, BigDecimal> sourceDq      = new ConcurrentHashMap<>();
        Map<String, BigDecimal> sourceTrust   = new ConcurrentHashMap<>();
        for (SourceHealthService.SourceQuote q : quotes) {
            sourcePrices.put(q.source(), q.price());
            sourceWeights.put(q.source(), q.weight());
            sourceDq.put(q.source(), q.dqScore());
            sourceTrust.put(q.source(), q.trustFactor());
        }

        Instant timestamp = Instant.ofEpochMilli(fusionTimestamp);
        Map<String, Object> fusedPayload = new ConcurrentHashMap<>();
        long validUntil = sourceValidUntil.values().stream().mapToLong(Long::longValue).min().orElseThrow();
        fusedPayload.put("generatedAt", generatedAt);
        fusedPayload.put("availability", QuoteAvailability.AVAILABLE);
        fusedPayload.put("validUntil", validUntil);
        fusedPayload.put("stdSymbol",     symbol);
        fusedPayload.put("fusedPrice",    fusedPrice);
        fusedPayload.put("sourcePrices",  sourcePrices);
        fusedPayload.put("sourceWeights", sourceWeights);
        fusedPayload.put("sourceDq",      sourceDq);
        fusedPayload.put("sourceTrust",   sourceTrust);
        fusedPayload.put("sourceRollingTrust", sourceRollingTrust);
        // 快照生成时间与输入事件时间分开，重复融合旧报价不能刷新源数据年龄。
        fusedPayload.put("sourceEventTimes", sourceEventTimes);
        fusedPayload.put("confidence",    confidence);
        fusedPayload.put("connectedSourceCount", quotes.size());
        // 未按用户筛选的快照观察全部支持来源；配置的预期连接数仍只用于覆盖率和置信度。
        fusedPayload.put("selectedSourceCount", SOURCE_BASE_WEIGHTS.size());
        fusedPayload.put("timestamp",     timestamp.toString());
        // 本次融合实际使用的阈值，读方据此说明剔除与降权，不再各自写死
        fusedPayload.put("thresholds", Map.of(
                "exclusionTrust", TRUST_BLOCK_THRESHOLD,
                "deviationSigma", deviationSigmaThreshold,
                "deviationPenaltyPerSigma", deviationPenaltyPerSigma,
                "deviationMaxPenalty", deviationMaxPenalty));

        if (!writeFusedState(symbol, generatedAt, true, validUntil, fusedPayload, fusedPrice)) {
            return 0;
        }
        // 以纯字符串写入（与 missing_rate/outlier_rate 等同口径）：避免 GenericJackson 类型化序列化
        // (["java.math.BigDecimal",..]) 在 api 侧按非 Number 反序列化导致 toDouble 解析失败 → DQ 评分恒 0。
        // 按交易对写入 hash；逐 symbol 调度不能再用单一字符串键互相覆盖。
        redisTemplate.opsForHash().put(RedisKeys.DQ_AVG_SCORE, symbol, avgDq.toPlainString());
        redisTemplate.expire(RedisKeys.DQ_AVG_SCORE, 2, TimeUnit.MINUTES);
        var snapshot = new FusedTickerClickHouseWriter.FusedTickerSnapshot(
                symbol, fusedPrice, sourcePrices, sourceWeights, confidence, timestamp);
        // 通知和归档各自执行。归档异常不可覆盖本轮实时通知的失败原因。
        try {
            publishFusedSnapshot(symbol, fusedPrice, fusedPayload);
        } catch (RuntimeException notificationFailure) {
            try {
                fusedTickerClickHouseWriter.write(snapshot);
            } catch (RuntimeException archiveFailure) {
                if (archiveFailure != notificationFailure) {
                    notificationFailure.addSuppressed(archiveFailure);
                }
            }
            throw notificationFailure;
        }
        fusedTickerClickHouseWriter.write(snapshot);
        return quotes.size();
    }

    /**
     * 将 Redis 中读取的原始行情对象转换为 {@link SourceHealthService.SourceQuote} 结构。
     *
     * @param source 交易所名称
     * @param raw    Redis 原始数据
     * @param symbol 交易对符号
     * @return 合格的 SourceQuote；输入不合格或转换失败时返回 {@code null}
     */
    private SourceHealthService.SourceQuote toSourceQuote(String source, String raw, String symbol,
                                                          Map<String, Long> sourceEventTimes,
                                                          Map<String, RollingTrust> sourceRollingTrust,
                                                          Map<String, Long> sourceValidUntil, long evaluatedAt) {
        if (raw == null) {
            return null;
        }
        try {
            BigDecimal price = null;
            BigDecimal dqScore = null;
            Long eventTime = null;

            Map<String, Object> map = JsonUtil.fromJsonToMap(raw);
            if (!map.isEmpty()) {
                price = toBigDecimal(map.get("price"));
                dqScore = toBigDecimal(map.get("dqScore"));
                eventTime = toLong(map.get("eventTime"));
            }

            var assessment = quotePolicy.assess(eventTime, price, dqScore, evaluatedAt);
            Long storedDeadline = toLong(map.get("validUntil"));
            long deadline = assessment.validUntil() == null ? 0L : assessment.validUntil();
            MarketQuotePolicy.Status status = assessment.status();
            if (assessment.current() && map.containsKey("validUntil")) {
                if (storedDeadline == null) {
                    status = MarketQuotePolicy.Status.INVALID_TIME;
                } else {
                    deadline = Math.min(deadline, storedDeadline);
                    if (deadline <= evaluatedAt) status = MarketQuotePolicy.Status.STALE;
                }
            }
            registry.counter("collector.fusion.quote.qualification", "source", source, "status", status.name()).increment();
            if (status != MarketQuotePolicy.Status.CURRENT) return null;

            BigDecimal baseWeight = SOURCE_BASE_WEIGHTS.get(source);
            if (baseWeight == null) {
                baseWeight = BigDecimal.ZERO;
            }

            // 获取滚动信任因子
            RollingTrust rollingTrust = readRollingTrust(source, symbol);
            sourceRollingTrust.put(source, rollingTrust);
            BigDecimal deviationTrust = readDeviationTrust(source, symbol);
            BigDecimal compositeTrust = rollingTrust.effectiveFactor().multiply(deviationTrust)
                    .max(BigDecimal.ZERO)
                    .min(BigDecimal.ONE);
            if (compositeTrust.compareTo(TRUST_BLOCK_THRESHOLD) <= 0) {
                log.warn("数据源 [{}:{}] 综合信任度 {} 低于阈值 {}，融合权重归零",
                        source, symbol, compositeTrust, TRUST_BLOCK_THRESHOLD);
                // 被阻断的来源不能抬高报价覆盖率或平均质量分。
                return null;
            }
            // 计算有效融合权重
            BigDecimal effectiveWeight = baseWeight.multiply(dqScore).multiply(compositeTrust);
            if (effectiveWeight.signum() <= 0) {
                registry.counter("collector.fusion.quote.zero_weight", "source", source).increment();
                return null;
            }
            sourceEventTimes.put(source, eventTime);
            sourceValidUntil.put(source, deadline);

            return new SourceHealthService.SourceQuote(source, price, dqScore, effectiveWeight, compositeTrust);
        } catch (Exception e) {
            registry.counter("collector.fusion.quote.errors", "source", source).increment();
            log.warn("解析来源报价失败: source={}, symbol={}, type={}", source, symbol, e.getClass().getSimpleName());
            return null;
        }
    }

    /** 只在融合调度真正读取并合成报价后记录 Source→Fused 延迟。 */
    private void recordSourceToFusedLatency(String symbol, Map<String, Long> sourceEventTimes,
                                            long fusionTimestamp) {
        if (sourceEventTimes == null || sourceEventTimes.isEmpty()) {
            return;
        }
        try {
            boolean recorded = false;
            for (Map.Entry<String, Long> entry : sourceEventTimes.entrySet()) {
                String source = entry.getKey();
                Long eventTime = entry.getValue();
                if (eventTime == null) {
                    continue;
                }
                long latencyMs = fusionTimestamp - eventTime;
                if (latencyMs < 0L) {
                    continue;
                }
                String observationKey = symbol + "|" + source;
                Long previousEventTime = lastFusedEventTimes.put(observationKey, eventTime);
                if (previousEventTime == null || previousEventTime.longValue() != eventTime) {
                    sourceToFusedLatency.record(latencyMs);
                    recorded = true;
                }
            }
            if (!recorded) {
                return;
            }
            Long p95 = sourceToFusedLatency.valueAt(0.95d);
            if (p95 != null) {
                redisTemplate.opsForValue().set(SOURCE_TO_FUSED_P95_KEY, String.valueOf(p95),
                        2, TimeUnit.MINUTES);
            }
        } catch (Exception ex) {
            log.debug("Failed to publish source-to-fused latency: {}", ex.getMessage());
        }
    }

    /**
     * 从 Redis 中读取滚动信任评分，并应用安全防线。
     *
     * @param source 交易所名称
     * @param symbol 交易对符号
     * @return 评分资格与实际使用因子；默认因子不等于已验证的满信任
     */
    private RollingTrust readRollingTrust(String source, String symbol) {
        try {
            // Lua 成对写入，读取也必须原子获取，不能拼接不同窗口的评分与时间。
            List<String> snapshot = redisTemplate.opsForValue().multiGet(List.of(
                    RedisKeys.buildTrustScoreKey(source, symbol),
                    RedisKeys.buildTrustScoreEventTimeKey(source, symbol)));
            return qualifyRollingTrust(snapshot, System.currentTimeMillis(), rollingTrustMaxAgeMs);
        } catch (Exception e) {
            registry.counter("collector.fusion.trust.degraded", "factor", "rolling_trust").increment();
            log.warn("滚动信任读取失败，使用默认因子: source={}, symbol={}, type={}",
                    source, symbol, e.getClass().getSimpleName());
            return new RollingTrust("ERROR", null, null, System.currentTimeMillis(), rollingTrustMaxAgeMs,
                    TRUST_DEFAULT);
        }
    }

    static RollingTrust qualifyRollingTrust(List<String> snapshot, long evaluatedAt, long maxAgeMs) {
        String status = "MISSING";
        Long windowEnd = null;
        BigDecimal score = null;
        if (snapshot != null && snapshot.size() == 2 && snapshot.get(0) != null && snapshot.get(1) != null) {
            try {
                score = new BigDecimal(snapshot.get(0));
                windowEnd = Long.parseLong(snapshot.get(1));
                if (score.signum() < 0 || score.compareTo(BigDecimal.ONE) > 0 || windowEnd <= 0 || maxAgeMs <= 0) {
                    status = "INVALID";
                } else if (windowEnd > evaluatedAt) {
                    status = "FUTURE";
                } else {
                    status = evaluatedAt - windowEnd > maxAgeMs ? "STALE" : "CURRENT";
                }
            } catch (NumberFormatException exception) {
                status = "INVALID";
            }
        }
        boolean current = "CURRENT".equals(status);
        return new RollingTrust(status, current ? score : null, windowEnd, evaluatedAt, maxAgeMs,
                current ? score : TRUST_DEFAULT);
    }

    /** 窗口时间和评估时间均为 Unix 毫秒；score 缺失时 effectiveFactor 仅表示降级计算策略。 */
    record RollingTrust(String status, BigDecimal score, Long windowEnd, long evaluatedAt,
                        long maxAgeMs, BigDecimal effectiveFactor) { }

    private BigDecimal readDeviationTrust(String source, String symbol) {
        String key = RedisKeys.buildTrustDeviationKey(source, symbol);
        try {
            String raw = redisTemplate.opsForValue().get(key);
            return deviationTrustFactor(
                    raw,
                    System.currentTimeMillis(),
                    deviationMaxSignalAgeMs,
                    deviationSigmaThreshold,
                    deviationPenaltyPerSigma,
                    deviationMaxPenalty);
        } catch (Exception ex) {
            registry.counter("collector.fusion.trust.degraded", "factor", "deviation_trust").increment();
            log.warn("读取跨源偏离信号失败，保持当前滚动信任分: source={}, symbol={}, type={}",
                    source, symbol, ex.getClass().getSimpleName());
            return BigDecimal.ONE;
        }
    }

    static BigDecimal deviationTrustFactor(
            Object raw,
            long nowMs,
            long maxAgeMs,
            BigDecimal sigmaThreshold,
            BigDecimal penaltyPerSigma,
            BigDecimal maxPenalty) {
        if (raw == null) {
            return BigDecimal.ONE;
        }
        try {
            String[] parts = raw.toString().split("\\|", -1);
            if (parts.length != 2) {
                return BigDecimal.ONE;
            }
            long eventTime = Long.parseLong(parts[0]);
            BigDecimal sigma = new BigDecimal(parts[1]);
            long ageMs = nowMs - eventTime;
            if (eventTime <= 0L || ageMs < -10_000L || ageMs > Math.max(1L, maxAgeMs)
                    || sigma.signum() < 0) {
                return BigDecimal.ONE;
            }
            BigDecimal safeThreshold = sigmaThreshold == null ? new BigDecimal("3.0")
                    : sigmaThreshold.max(BigDecimal.ZERO);
            if (sigma.compareTo(safeThreshold) < 0) {
                return BigDecimal.ONE;
            }
            BigDecimal safePerSigma = penaltyPerSigma == null ? BigDecimal.ZERO
                    : penaltyPerSigma.max(BigDecimal.ZERO).min(BigDecimal.ONE);
            BigDecimal safeMaxPenalty = maxPenalty == null ? BigDecimal.ZERO
                    : maxPenalty.max(BigDecimal.ZERO).min(BigDecimal.ONE);
            BigDecimal penaltyUnits = sigma.subtract(safeThreshold).add(BigDecimal.ONE);
            BigDecimal penalty = penaltyUnits.multiply(safePerSigma).min(safeMaxPenalty);
            return BigDecimal.ONE.subtract(penalty).max(BigDecimal.ZERO);
        } catch (RuntimeException ex) {
            return BigDecimal.ONE;
        }
    }

    /**
     * 计算多源报价的加权中位数价格。
     *
     * @param quotes 数据源报价列表
     * @return 加权中位数价格
     */
    private BigDecimal weightedMedianPrice(List<SourceHealthService.SourceQuote> quotes) {
        if (quotes == null || quotes.isEmpty()) {
            throw new IllegalArgumentException("Weighted median requires qualified quotes");
        }
        // 1. 按价格升序排序
        List<SourceHealthService.SourceQuote> sorted = new ArrayList<>(quotes);
        sorted.sort((q1, q2) -> q1.price().compareTo(q2.price()));

        // 2. 计算总权重
        BigDecimal totalWeight = BigDecimal.ZERO;
        for (SourceHealthService.SourceQuote q : sorted) {
            totalWeight = totalWeight.add(q.weight());
        }

        if (totalWeight.signum() <= 0) {
            throw new IllegalStateException("Qualified quotes must have positive total weight");
        }

        // 4. 计算加权中位数：寻找累计权重达到总权重一半的报价点
        BigDecimal halfWeight = totalWeight.divide(new BigDecimal("2"), 8, RoundingMode.HALF_UP);
        BigDecimal cumulativeWeight = BigDecimal.ZERO;
        for (SourceHealthService.SourceQuote q : sorted) {
            cumulativeWeight = cumulativeWeight.add(q.weight());
            if (cumulativeWeight.compareTo(halfWeight) >= 0) {
                return q.price();
            }
        }

        // 兜底返回最后一个
        return sorted.get(sorted.size() - 1).price();
    }

    public BigDecimal toBigDecimal(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof BigDecimal decimal) {
            return decimal;
        }
        try {
            return new BigDecimal(String.valueOf(value));
        } catch (Exception e) {
            return null;
        }
    }

    private Long toLong(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    private boolean writeFusedState(String symbol, long generatedAt, boolean available, long validUntil,
                                    Map<String, Object> payload, BigDecimal price) {
        Long result;
        try {
            // 不可用标记须覆盖旧计算可能持有的最长有效输入，包含允许的前向时钟偏差。
            long retentionMs = quotePolicy.maxAgeMs() + quotePolicy.maxFutureSkewMs();
            result = redisTemplate.execute(UPDATE_FUSED, List.of(
                    RedisKeys.buildMarketFusedStateKey(symbol), RedisKeys.buildMarketFusedPriceKey(symbol)),
                    String.valueOf(generatedAt), available ? "1" : "0", String.valueOf(validUntil),
                    JsonUtil.toJson(payload), price == null ? "" : price.toPlainString(),
                    String.valueOf(retentionMs));
            if (result == null || (result != 0L && result != 1L && result != 2L)) {
                throw new IllegalStateException("Fused quote update returned no recognized result");
            }
        } catch (RuntimeException failure) {
            registry.counter("collector.fusion.state.errors").increment();
            throw failure;
        }
        if (result == 0L) {
            registry.counter("collector.fusion.state.superseded_or_expired").increment();
            return false;
        }
        return true;
    }

    private void publishUnavailable(String symbol, long generatedAt) {
        Map<String, Object> unavailable = new java.util.LinkedHashMap<>();
        unavailable.put("symbol", symbol);
        unavailable.put("stdSymbol", symbol);
        unavailable.put("source", "fused");
        unavailable.put("generatedAt", generatedAt);
        unavailable.put("availability", QuoteAvailability.UNAVAILABLE);
        unavailable.put("timestamp", Instant.ofEpochMilli(generatedAt).toString());
        if (writeFusedState(symbol, generatedAt, false, 0L, unavailable, null)) {
            redisTemplate.opsForHash().delete(RedisKeys.DQ_AVG_SCORE, symbol);
            registry.counter("collector.fusion.unavailable").increment();
            redisTemplate.convertAndSend(PRICE_CHANNEL, JsonUtil.toJson(unavailable));
        }
    }

    private void publishFusedSnapshot(String symbol,
                                            BigDecimal fusedPrice,
                                            Map<String, Object> fusedPayload) {
        if (symbol == null || symbol.isBlank() || fusedPrice == null || fusedPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        // 已由融合调度限频；同价快照仍可能包含新的来源时间、权重或信任资格。
        // 不在发布前记录去重状态，确保失败后下一轮可以重新发布。
        Map<String, Object> priceUpdate = new ConcurrentHashMap<>(fusedPayload);
        priceUpdate.put("symbol", symbol);
        priceUpdate.put("price", fusedPrice);
        priceUpdate.put("lastPrice", fusedPrice);
        priceUpdate.put("source", "fused");

        redisTemplate.convertAndSend(PRICE_CHANNEL, JsonUtil.toJson(priceUpdate));
    }
}
