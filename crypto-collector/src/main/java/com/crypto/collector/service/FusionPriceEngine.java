package com.crypto.collector.service;

import com.crypto.common.constants.SourceConstants;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.RedisTemplate;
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
 * 多源价格融合引擎
 * <p>
 * 从 Redis 中读取各交易所的最新报价，通过加权中位数算法合成融合价格，
 * 并将结果写回 Redis，供下游消费。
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
    private static final Map<String, BigDecimal> SOURCE_BASE_WEIGHTS = SourceConstants.SOURCE_BASE_WEIGHTS;
    private static final BigDecimal DQ_FALLBACK_SCORE = new BigDecimal("0.70");

    private final RedisTemplate<String, Object> redisTemplate;
    private final SourceHealthService sourceHealthService;
    private final FusedTickerClickHouseWriter fusedTickerClickHouseWriter;
    private final Map<String, BigDecimal> lastPublishedPrices = new ConcurrentHashMap<>();

    public FusionPriceEngine(RedisTemplate<String, Object> redisTemplate,
                             SourceHealthService sourceHealthService,
                             FusedTickerClickHouseWriter fusedTickerClickHouseWriter) {
        this.redisTemplate = redisTemplate;
        this.sourceHealthService = sourceHealthService;
        this.fusedTickerClickHouseWriter = fusedTickerClickHouseWriter;
    }

    FusionPriceEngine(RedisTemplate<String, Object> redisTemplate,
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
            String sourceStateKey = String.format("market:source:%s:%s", source, symbol);
            Object raw = redisTemplate.opsForValue().get(sourceStateKey);
            SourceHealthService.SourceQuote quote = toSourceQuote(source, raw);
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
        for (SourceHealthService.SourceQuote q : quotes) {
            sourcePrices.put(q.source(), q.price());
            sourceWeights.put(q.source(), q.weight());
        }

        Instant timestamp = Instant.now();
        Map<String, Object> fusedPayload = new ConcurrentHashMap<>();
        fusedPayload.put("stdSymbol",     symbol);
        fusedPayload.put("fusedPrice",    fusedPrice);
        fusedPayload.put("sourcePrices",  sourcePrices);
        fusedPayload.put("sourceWeights", sourceWeights);
        fusedPayload.put("confidence",    confidence);
        fusedPayload.put("timestamp",     timestamp.toString());

        redisTemplate.opsForValue().set("market:price:fused:" + symbol, fusedPrice,     2, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set("market:fused:"       + symbol, fusedPayload,   2, TimeUnit.MINUTES);
        redisTemplate.opsForValue().set("monitor:dq:avg_score",          avgDq);
        fusedTickerClickHouseWriter.write(new FusedTickerClickHouseWriter.FusedTickerSnapshot(
                symbol, fusedPrice, sourcePrices, sourceWeights, confidence, timestamp));
        publishPriceUpdateIfNeeded(symbol, fusedPrice, confidence, fusedPayload.get("timestamp"));
        return quotes.size();
    }

    // ── Private helpers ───────────────────────────────────────────────────────

    SourceHealthService.SourceQuote toSourceQuote(String source, Object raw) {
        if (!(raw instanceof Map<?, ?> map)) {
            return null;
        }
        BigDecimal price = toBigDecimal(map.get("price"));
        if (price == null || price.compareTo(BigDecimal.ZERO) <= 0) {
            return null;
        }
        BigDecimal dqScore = toBigDecimal(map.get("dqScore"));
        if (dqScore == null || dqScore.compareTo(BigDecimal.ZERO) <= 0) {
            dqScore = DQ_FALLBACK_SCORE;
        }
        BigDecimal base   = SOURCE_BASE_WEIGHTS.getOrDefault(source, BigDecimal.ONE);
        BigDecimal weight = base.multiply(dqScore);
        return new SourceHealthService.SourceQuote(source, price, dqScore, weight);
    }

    BigDecimal weightedMedianPrice(List<SourceHealthService.SourceQuote> quotes) {
        if (quotes == null || quotes.isEmpty()) {
            return BigDecimal.ZERO;
        }
        List<FusionCalculator.WeightedPrice> weights = quotes.stream()
                .map(q -> new FusionCalculator.WeightedPrice(q.price(), q.weight()))
                .toList();
        return FusionCalculator.weightedMedianPrice(weights);
    }

    /**
     * 将任意 Redis 返回值安全转换为 BigDecimal。
     *
     * @param value Redis 返回的原始对象
     * @return 转换结果，失败返回 {@code null}
     */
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

        redisTemplate.convertAndSend(PRICE_CHANNEL, priceUpdate);
    }
}
