package com.crypto.api.cognition.impl;

import com.crypto.cognition.evidence.model.MarketEvent;
import com.crypto.cognition.evidence.source.OrderbookSource;
import com.crypto.common.analytics.OrderBookAnalytics;
import com.crypto.common.constants.RedisKeys;
import com.crypto.common.entity.DepthEvent;
import com.crypto.common.entity.OrderBookLevel;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 读取 Redis 最新真实 top-N 盘口，不以成交价或随机档位填补证据缺口。
 * 只证明快照在本次读取和事件锚点附近有效；Redis 不保存历史可见时间，不能证明 AS_OF。
 */
@Service
public class OrderbookSourceImpl implements OrderbookSource {
    private static final String EXCHANGE = "binance";
    private static final BigDecimal ONE_PCT = new BigDecimal("0.01");
    private final StringRedisTemplate redis;
    private final ObjectMapper objectMapper;
    private final long freshnessMs;
    private final Clock clock;

    @Autowired
    public OrderbookSourceImpl(StringRedisTemplate redis, ObjectMapper objectMapper,
                              @Value("${crypto.cognition.orderbook.freshness-ms:15000}") long freshnessMs) {
        this(redis, objectMapper, freshnessMs, Clock.systemUTC());
    }

    OrderbookSourceImpl(StringRedisTemplate redis, ObjectMapper objectMapper, long freshnessMs, Clock clock) {
        if (freshnessMs <= 0) throw new IllegalArgumentException("盘口新鲜度必须为正数");
        this.redis = redis;
        this.objectMapper = objectMapper;
        this.freshnessMs = freshnessMs;
        this.clock = clock;
    }

    @Override
    public Map<String, Object> latestNear(MarketEvent trigger) {
        if (trigger == null || trigger.getSymbol() == null || trigger.getSymbol().isBlank()) {
            return Map.of();
        }
        String symbol = trigger.getSymbol();
        // 读取结束后冻结检索时刻，避免将读取期间刚到达的最新快照误判为未来数据。
        // 基础设施异常交给调用边界处理，不能被降级成无数据或伪造盘口。
        String json = redis.opsForValue().get(RedisKeys.buildDepthSnapshotKey(EXCHANGE, symbol));
        long retrievedAt = clock.millis();
        long anchor = trigger.getTriggerTime() == null ? retrievedAt
                : trigger.getTriggerTime().toInstant(ZoneOffset.UTC).toEpochMilli();
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("symbol", symbol);
        result.put("exchange", EXCHANGE);
        result.put("source", "redis/depth-snapshot/" + EXCHANGE);
        result.put("provenance", "OBSERVED");
        result.put("synthetic", false);
        result.put("retrievedAt", iso(retrievedAt));
        result.put("anchorAt", iso(anchor));
        result.put("availableAt", null);
        result.put("qualityScope", "TOP_N_STRUCTURE_AND_REQUEST_TIME");
        result.put("freshnessLimitMs", freshnessMs);
        if (anchor > retrievedAt) return unavailable(result, "future_anchor");

        if (json == null || json.isBlank()) return unavailable(result, "no_snapshot");
        DepthEvent depth;
        try {
            depth = objectMapper.readValue(json, DepthEvent.class);
        } catch (JsonProcessingException invalid) {
            return unavailable(result, "invalid_snapshot");
        }
        if (depth == null) return unavailable(result, "invalid_snapshot");
        if (!symbol.equals(depth.getSymbol()) || !EXCHANGE.equals(depth.getExchange())) {
            return unavailable(result, "scope_mismatch");
        }
        if (!depth.isUsableSnapshot()) return unavailable(result, "invalid_snapshot");
        String timeSource = depth.getEventTimeSource();
        result.put("timeSource", timeSource == null ? "UNKNOWN" : timeSource);
        if (!"EXCHANGE".equals(timeSource) && !"RECEIVED".equals(timeSource)) {
            return unavailable(result, "unknown_time_source");
        }
        Long received = depth.getIngestTime();
        long snapshotTime = depth.getEventTime();
        if (received == null || received <= 0 || snapshotTime > received
                || ("RECEIVED".equals(timeSource) && snapshotTime != received)) {
            return unavailable(result, "invalid_time");
        }
        result.put("observedAt", "EXCHANGE".equals(timeSource) ? iso(snapshotTime) : null);
        result.put("receivedAt", iso(received));
        if (received > retrievedAt) return unavailable(result, "future_snapshot");
        if (snapshotTime > anchor || received > anchor) return unavailable(result, "snapshot_after_anchor");
        if (retrievedAt - snapshotTime > freshnessMs || anchor - snapshotTime > freshnessMs) {
            return unavailable(result, "stale_snapshot");
        }
        result.put("available", true);
        result.put("qualityStatus", "PASSED");
        result.put("timestamp", snapshotTime);
        // 旧别名仅表示快照时钟，不表示历史可见性；消费者必须同时读取 timeSource。
        result.put("asOf", snapshotTime);
        result.put("staleness", retrievedAt - snapshotTime);
        result.put("lastUpdateId", depth.getLastUpdateId());
        result.put("bids", toPairs(depth.getBids()));
        result.put("asks", toPairs(depth.getAsks()));
        result.put("basePrice", depth.midPrice());
        result.put("liquidity", liquidityMetrics(depth));
        return result;
    }

    private static Map<String, Object> unavailable(Map<String, Object> result, String reason) {
        result.put("available", false);
        result.put("qualityStatus", "REJECTED");
        result.put("missingReason", reason);
        return result;
    }

    private static String iso(long epochMs) {
        return Instant.ofEpochMilli(epochMs).toString();
    }

    /** 保留十进制精度，JSON 序列化由现有 Jackson 合同统一处理。 */
    private static List<List<BigDecimal>> toPairs(List<OrderBookLevel> levels) {
        return levels.stream().map(level -> List.of(level.getPrice(), level.getQuantity())).toList();
    }

    private static Map<String, Object> liquidityMetrics(DepthEvent depth) {
        return Map.of(
                "spread", OrderBookAnalytics.spread(depth),
                "relativeSpread", OrderBookAnalytics.relativeSpread(depth),
                "imbalance1pct", OrderBookAnalytics.imbalance(depth, ONE_PCT),
                "bidDepth1pct", OrderBookAnalytics.depthWithin(depth, OrderBookAnalytics.Side.SELL, ONE_PCT),
                "askDepth1pct", OrderBookAnalytics.depthWithin(depth, OrderBookAnalytics.Side.BUY, ONE_PCT));
    }
}
