package com.crypto.collector.service;

import com.crypto.common.constants.RedisKeys;
import com.crypto.common.constants.SourceConstants;
import com.crypto.common.utils.JsonUtil;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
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
 * 多源价格融合引擎（动态信任度增强版 3.2）
 * <p>
 * 从 Redis 中读取各交易所的最新报价，通过加权中位数算法合成融合价格，
 * 并将结果写回 Redis，供下游消费。
 * </p>
 *
 * <h3>3.2 动态信任度加权升级</h3>
 * <p>
 * 融合价格计算公式由原来的纯静态权重升级为
 * {@code effectiveWeight = staticBaseWeight × currentDq × rollingDq × deviationTrust}。
 * {@code rollingDq} 由 Flink {@code TrustScoreRollingJob} 以 1 分钟滑动窗口持续更新；
 * {@code deviationTrust} 来自跨源证伪短期热信号，无有效信号时为 1。
 * </p>
 * <p>
 * <strong>安全防线</strong>：
 * <ul>
 *   <li>当某源综合信任因子不高于 0.2 时，物理将其权重降为 0</li>
 *   <li>当 Redis 超时或连接异常时，秒级退回到默认静态权重硬防线</li>
 * </ul>
 * </p>
 *
 * <h3>提取背景（A3）</h3>
 * 原位于 {@code DataCollectorService}，因职责单一且可独立测试，
 * 按 SRP 提取为独立 Spring Bean。
 *
 * @author Qingyang Han
 * @since 2.1.0
 */
@Slf4j
@Service
public class FusionPriceEngine {

    static final String PRICE_CHANNEL = "crypto:price";
    /** 信任度极低阈值——低于此值的数据源将被物理阻断 (3.2 安全防线) */
    static final BigDecimal TRUST_BLOCK_THRESHOLD = new BigDecimal("0.2");
    /** 信任度缓存未命中或 Redis 故障时的默认信任因子 (静态权重退避防线) */
    static final BigDecimal TRUST_DEFAULT = BigDecimal.ONE;

    private static final Map<String, BigDecimal> SOURCE_BASE_WEIGHTS = SourceConstants.SOURCE_BASE_WEIGHTS;
    private static final BigDecimal DQ_FALLBACK_SCORE = new BigDecimal("0.70");

    @Value("${collector.fusion.deviation.sigma-threshold:3.0}")
    private BigDecimal deviationSigmaThreshold = new BigDecimal("3.0");

    @Value("${collector.fusion.deviation.penalty-per-sigma:0.25}")
    private BigDecimal deviationPenaltyPerSigma = new BigDecimal("0.25");

    @Value("${collector.fusion.deviation.max-penalty:0.80}")
    private BigDecimal deviationMaxPenalty = new BigDecimal("0.80");

    @Value("${collector.fusion.deviation.max-signal-age-ms:120000}")
    private long deviationMaxSignalAgeMs = 120_000L;

    private final StringRedisTemplate redisTemplate;
    private final SourceHealthService sourceHealthService;
    private final FusedTickerClickHouseWriter fusedTickerClickHouseWriter;
    private final Map<String, BigDecimal> lastPublishedPrices = new ConcurrentHashMap<>();

    @Autowired
    public FusionPriceEngine(StringRedisTemplate redisTemplate,
                             SourceHealthService sourceHealthService,
                             FusedTickerClickHouseWriter fusedTickerClickHouseWriter) {
        this.redisTemplate = redisTemplate;
        this.sourceHealthService = sourceHealthService;
        this.fusedTickerClickHouseWriter = fusedTickerClickHouseWriter;
    }

    /** 仅用于单元测试：缺省 NoopFusedTickerClickHouseWriter，不进 Spring 容器。 */
    FusionPriceEngine(StringRedisTemplate redisTemplate,
                      SourceHealthService sourceHealthService) {
        this(redisTemplate, sourceHealthService, new NoopFusedTickerClickHouseWriter());
    }

    /**
     * 读取各数据源当前报价，计算融合价格并写入 Redis。
     *
     * @param symbol 标准化交易对符号（如 BTC-USDT）
     * @return 参与融合的有效来源数量
     */
    public int updateFusedMarketState(String symbol) {
        List<SourceHealthService.SourceQuote> quotes = new ArrayList<>();
        for (String source : SOURCE_BASE_WEIGHTS.keySet()) {
            String sourceStateKey = RedisKeys.buildMarketSourceStateKey(source, symbol);
            String raw = redisTemplate.opsForValue().get(sourceStateKey);
            SourceHealthService.SourceQuote quote = toSourceQuote(source, raw, symbol);
            if (quote != null) {
                quotes.add(quote);
            }
        }
        sourceHealthService.updateSourceCoverageMetrics(symbol, quotes);
        if (quotes.isEmpty()) {
            lastPublishedPrices.remove(symbol);
            return 0;
        }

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

        Instant timestamp = Instant.now();
        Map<String, Object> fusedPayload = new ConcurrentHashMap<>();
        fusedPayload.put("stdSymbol",     symbol);
        fusedPayload.put("fusedPrice",    fusedPrice);
        fusedPayload.put("sourcePrices",  sourcePrices);
        fusedPayload.put("sourceWeights", sourceWeights);
        fusedPayload.put("sourceDq",      sourceDq);
        fusedPayload.put("sourceTrust",   sourceTrust);
        fusedPayload.put("confidence",    confidence);
        fusedPayload.put("timestamp",     timestamp.toString());

        redisTemplate.opsForValue().set(
                RedisKeys.buildMarketFusedPriceKey(symbol), fusedPrice.toPlainString(), 2, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set(
                RedisKeys.buildMarketFusedStateKey(symbol), JsonUtil.toJson(fusedPayload), 2, TimeUnit.MINUTES);
        // 以纯字符串写入（与 missing_rate/outlier_rate 等同口径）：避免 GenericJackson 类型化序列化
        // (["java.math.BigDecimal",..]) 在 api 侧按非 Number 反序列化导致 toDouble 解析失败 → DQ 评分恒 0。
        redisTemplate.opsForValue().set(RedisKeys.DQ_AVG_SCORE, avgDq.toPlainString());
        fusedTickerClickHouseWriter.write(new FusedTickerClickHouseWriter.FusedTickerSnapshot(
                symbol, fusedPrice, sourcePrices, sourceWeights, confidence, timestamp));
        publishPriceUpdateIfNeeded(symbol, fusedPrice, confidence, fusedPayload.get("timestamp"));
        return quotes.size();
    }

    /**
     * 将 Redis 中读取的原始行情对象转换为 {@link SourceHealthService.SourceQuote} 结构。
     *
     * @param source 交易所名称
     * @param raw    Redis 原始数据
     * @param symbol 交易对符号
     * @return 转换后的 SourceQuote 对象，如果转换失败则返回 {@code null}
     */
    private SourceHealthService.SourceQuote toSourceQuote(String source, String raw, String symbol) {
        if (raw == null) {
            return null;
        }
        try {
            BigDecimal price = null;
            BigDecimal dqScore = null;

            Map<String, Object> map = JsonUtil.fromJsonToMap(raw);
            if (!map.isEmpty()) {
                price = toBigDecimal(map.get("price"));
                dqScore = toBigDecimal(map.get("dqScore"));
            }

            if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
                return null;
            }
            if (dqScore == null) {
                dqScore = DQ_FALLBACK_SCORE;
            }

            BigDecimal baseWeight = SOURCE_BASE_WEIGHTS.get(source);
            if (baseWeight == null) {
                baseWeight = BigDecimal.ZERO;
            }

            // 获取滚动信任因子
            BigDecimal rollingTrust = readRollingTrust(source, symbol);
            BigDecimal deviationTrust = readDeviationTrust(source, symbol);
            BigDecimal compositeTrust = rollingTrust.multiply(deviationTrust)
                    .max(BigDecimal.ZERO)
                    .min(BigDecimal.ONE);
            if (compositeTrust.compareTo(TRUST_BLOCK_THRESHOLD) <= 0) {
                log.warn("数据源 [{}:{}] 综合信任度 {} 低于阈值 {}，融合权重归零",
                        source, symbol, compositeTrust, TRUST_BLOCK_THRESHOLD);
                compositeTrust = BigDecimal.ZERO;
            }
            // 计算有效融合权重
            BigDecimal effectiveWeight = baseWeight.multiply(dqScore).multiply(compositeTrust);

            return new SourceHealthService.SourceQuote(source, price, dqScore, effectiveWeight, compositeTrust);
        } catch (Exception e) {
            log.warn("解析数据源 [{}:{}] 原始行情数据失败: {}", source, symbol, e.getMessage());
            return null;
        }
    }

    /**
     * 从 Redis 中读取滚动信任评分，并应用安全防线。
     *
     * @param source 交易所名称
     * @param symbol 交易对符号
     * @return 过滤后的动态信任评分
     */
    private BigDecimal readRollingTrust(String source, String symbol) {
        String key = RedisKeys.buildTrustScoreKey(source, symbol);
        try {
            String val = redisTemplate.opsForValue().get(key);
            if (val == null) {
                return TRUST_DEFAULT;
            }
            BigDecimal trust = toBigDecimal(val);
            if (trust == null) {
                return TRUST_DEFAULT;
            }
            return trust.max(BigDecimal.ZERO).min(BigDecimal.ONE);
        } catch (Exception e) {
            log.warn("从 Redis 读取数据源 [{}:{}] 滚动信任评分时发生故障，将秒级退回到默认静态权重硬防线！错误：{}",
                    source, symbol, e.getMessage());
            return TRUST_DEFAULT;
        }
    }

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
            return BigDecimal.ZERO;
        }
        // 1. 按价格升序排序
        List<SourceHealthService.SourceQuote> sorted = new ArrayList<>(quotes);
        sorted.sort((q1, q2) -> q1.price().compareTo(q2.price()));

        // 2. 计算总权重
        BigDecimal totalWeight = BigDecimal.ZERO;
        for (SourceHealthService.SourceQuote q : sorted) {
            totalWeight = totalWeight.add(q.weight());
        }

        // 3. 如果总权重为 0（例如所有源都被物理阻断或权重异常），退避为普通中位数
        if (totalWeight.compareTo(BigDecimal.ZERO) <= 0) {
            log.warn("多源价格融合时所有有效数据源的权重之和为 0，启用无加权普通中位数兜底！");
            int mid = sorted.size() / 2;
            if (sorted.size() % 2 == 1) {
                return sorted.get(mid).price();
            } else {
                return sorted.get(mid - 1).price().add(sorted.get(mid).price())
                        .divide(new BigDecimal("2"), 8, RoundingMode.HALF_UP);
            }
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

    private void publishPriceUpdateIfNeeded(String symbol,
                                            BigDecimal fusedPrice,
                                            BigDecimal confidence,
                                            Object timestamp) {
        if (symbol == null || symbol.isBlank() || fusedPrice == null || fusedPrice.compareTo(BigDecimal.ZERO) <= 0) {
            return;
        }
        BigDecimal previous = lastPublishedPrices.put(symbol, fusedPrice);
        if (previous != null && previous.compareTo(fusedPrice) == 0) {
            return;
        }

        Map<String, Object> priceUpdate = new ConcurrentHashMap<>();
        priceUpdate.put("symbol", symbol);
        priceUpdate.put("price", fusedPrice);
        priceUpdate.put("lastPrice", fusedPrice);
        priceUpdate.put("source", "fused");
        priceUpdate.put("confidence", confidence);
        priceUpdate.put("timestamp", timestamp == null ? Instant.now().toString() : timestamp);

        redisTemplate.convertAndSend(PRICE_CHANNEL, JsonUtil.toJson(priceUpdate));
    }
}
